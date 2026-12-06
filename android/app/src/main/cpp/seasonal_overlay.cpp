// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
#include "seasonal_overlay.hpp"

#if SPEKTRA_SEASONAL_PACK

#include "stb_image.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <exception>
#include <filesystem>
#include <memory>
#include <mutex>
#include <string>
#include <string_view>
#include <system_error>
#include <thread>
#include <unordered_map>
#include <vector>

namespace mobile {
namespace {

struct OverlaySpec {
    const char *id;
    float spill_thresh;
    float spill_strength;
};

constexpr std::array<OverlaySpec, 6> kOverlaySpecs = {{
    {"xmas_doodle",    2.20f, 0.14f},
    {"xmas_heartbeat", 1.90f, 0.20f},
    {"xmas_snow",      2.25f, 0.12f},
    {"ny_wish",        1.90f, 0.20f},
    {"ny_fireworks",   1.85f, 0.22f},
    {"ny_filmroll",    2.10f, 0.15f},
}};

const OverlaySpec *find_overlay_spec(std::string_view id) {
    for (const auto &spec : kOverlaySpecs) {
        if (id == spec.id) return &spec;
    }
    return nullptr;
}

// Inverse HDR companding LUT matching scripts/bake_seasonal_overlays.py.
constexpr float kCompandK = 0.65f;
constexpr float kCompandMaxE = 5.50f;
constexpr float kCompandYMax = kCompandMaxE / (kCompandMaxE + kCompandK);

struct CompandLut {
    std::array<float, 256> entries{};

    CompandLut() {
        entries[0] = 0.f;
        for (int i = 1; i < 256; ++i) {
            const float u = float(i) / 255.f;
            const float y = (u * u) * kCompandYMax;
            entries[size_t(i)] = (y * kCompandK) / std::max(1.f - y, 1e-5f);
        }
    }
};

const std::array<float, 256> &inverse_compand_lut() {
    static const CompandLut lut;
    return lut.entries;
}

struct BakedOverlay {
    int width = 0;
    int height = 0;
    std::vector<uint8_t> rgb;
};

struct OverlayCache {
    std::mutex mutex;
    std::string loaded_dir;
    std::unordered_map<std::string, std::shared_ptr<const BakedOverlay>> entries;

    std::shared_ptr<const BakedOverlay> load(const std::string &resources,
                                             const std::string &key) {
        if (resources.empty() || key.empty()) return nullptr;
        std::lock_guard<std::mutex> lock(mutex);
        if (loaded_dir != resources) {
            entries.clear();
            loaded_dir = resources;
        }
        auto it = entries.find(key);
        if (it != entries.end()) return it->second;

        const auto path = std::filesystem::path(resources) / "seasonal" / (key + ".png");
        int w = 0, h = 0, ch = 0;
        std::shared_ptr<BakedOverlay> loaded;
        if (unsigned char *raw = stbi_load(path.string().c_str(), &w, &h, &ch, 3)) {
            if (w > 0 && h > 0) {
                loaded = std::make_shared<BakedOverlay>();
                loaded->width = w;
                loaded->height = h;
                loaded->rgb.assign(raw, raw + size_t(w) * h * 3);
            }
            stbi_image_free(raw);
        }
        if (entries.size() >= 4) entries.clear();
        entries.emplace(key, loaded);
        return loaded;
    }
};

OverlayCache &overlay_cache() {
    static OverlayCache cache;
    return cache;
}

struct Gamma22Luts {
    static constexpr int kSize = 4096;
    std::array<float, kSize + 1> srgb_to_lin{};
    std::array<float, kSize + 1> lin_to_srgb{};

    Gamma22Luts() {
        for (int i = 0; i <= kSize; ++i) {
            const float x = float(i) / float(kSize);
            srgb_to_lin[i] = std::pow(x, 2.2f);
            lin_to_srgb[i] = std::pow(x, 1.f / 2.2f);
        }
    }

    static float sample(const std::array<float, kSize + 1> &table, float t) {
        if (t <= 0.f) return 0.f;
        if (t >= 1.f) return 1.f;
        const float pos = t * float(kSize);
        const int idx = std::min(int(pos), kSize - 1);
        const float frac = pos - float(idx);
        return table[idx] + (table[idx + 1] - table[idx]) * frac;
    }
};

const Gamma22Luts &gamma22_luts() {
    static const Gamma22Luts luts;
    return luts;
}

template <typename Fn>
void run_rows(uint32_t rows, uint32_t width, Fn fn) {
    const unsigned cores = std::thread::hardware_concurrency();
    const uint32_t workers = std::min<uint32_t>(8, cores ? cores : 1);
    if (uint64_t(rows) * width < 2000000ull || workers <= 1 || rows < 64) {
        for (uint32_t y = 0; y < rows; ++y) fn(y);
        return;
    }
    const uint32_t count = std::min(workers, rows);
    std::atomic<uint32_t> next{0};
    std::exception_ptr first_error;
    std::mutex error_mu;
    auto work = [&] {
        constexpr uint32_t kChunk = 16;
        try {
            for (;;) {
                const uint32_t y0 = next.fetch_add(kChunk, std::memory_order_relaxed);
                if (y0 >= rows) return;
                const uint32_t y1 = std::min(rows, y0 + kChunk);
                for (uint32_t y = y0; y < y1; ++y) fn(y);
            }
        } catch (...) {
            std::lock_guard<std::mutex> lock(error_mu);
            if (!first_error) first_error = std::current_exception();
        }
    };
    std::vector<std::thread> pool;
    pool.reserve(count - 1);
    for (uint32_t i = 1; i < count; ++i) {
        try {
            pool.emplace_back(work);
        } catch (const std::system_error &) {
            break;
        }
    }
    work();
    for (auto &th : pool) th.join();
    if (first_error) std::rethrow_exception(first_error);
}

} // namespace

SeasonalOverlay::SeasonalOverlay(const spk::Json &edits) {
    const std::string raw_id = edits.at("seasonal_overlay").as_string();
    if (find_overlay_spec(raw_id) == nullptr) return;
    overlay_id = raw_id;
    thumb_mode = edits.at("seasonal_thumb_mode").as_bool();
    enabled = true;
}

void SeasonalOverlay::apply(Image16 &image, uint32_t left, uint32_t top, uint32_t width,
                            uint32_t height, const std::string &resources) const {
    if (!enabled || width == 0 || height == 0 || resources.empty()) return;
    if (uint64_t(left) + width > image.width || uint64_t(top) + height > image.height) return;

    const OverlaySpec *spec = find_overlay_spec(overlay_id);
    if (!spec) return;

    const bool landscape = width > height;
    const std::string key = overlay_id + (landscape ? "_l" : "_p");
    const std::shared_ptr<const BakedOverlay> baked = overlay_cache().load(resources, key);
    if (!baked || baked->width <= 0 || baked->height <= 0 || baked->rgb.empty()) return;

    const auto &lut = inverse_compand_lut();
    const auto &gamma_luts = gamma22_luts();
    const int bw = baked->width;
    const int bh = baked->height;
    const uint8_t *src_rgb = baked->rgb.data();

    const float map_w = thumb_mode ? float(std::min(width, height)) : float(width);
    const float map_h = thumb_mode ? float(std::min(width, height)) : float(height);
    const float ox = thumb_mode ? (float(width) - map_w) * 0.5f : 0.f;
    const float oy = thumb_mode ? (float(height) - map_h) * 0.5f : 0.f;
    const float inv_map_w = 1.f / map_w;
    const float inv_map_h = 1.f / map_h;

    const float spill_thresh = spec->spill_thresh;
    const float spill_strength = spec->spill_strength;
    constexpr float kKappa = 0.84f;
    constexpr float kInv65535 = 1.f / 65535.f;

    run_rows(height, width, [&](uint32_t row) {
        const float v = (float(row) + 0.5f - oy) * inv_map_h;
        if (thumb_mode && (v < 0.f || v > 1.f)) return;

        const float fy = std::clamp(v * float(bh) - 0.5f, 0.f, float(bh - 1));
        const int y0 = int(fy);
        const int y1 = std::min(y0 + 1, bh - 1);
        const float ty = fy - float(y0);
        const float wy0 = 1.f - ty;
        const float wy1 = ty;

        const uint8_t *row0 = src_rgb + size_t(y0) * size_t(bw) * 3;
        const uint8_t *row1 = src_rgb + size_t(y1) * size_t(bw) * 3;
        uint16_t *dst_row = &image.rgba[(size_t(top + row) * image.width + left) * 4];

        for (uint32_t col = 0; col < width; ++col) {
            const float u = (float(col) + 0.5f - ox) * inv_map_w;
            if (thumb_mode && (u < 0.f || u > 1.f)) continue;

            const float fx = std::clamp(u * float(bw) - 0.5f, 0.f, float(bw - 1));
            const int x0 = int(fx);
            const int x1 = std::min(x0 + 1, bw - 1);

            const uint8_t *p00 = row0 + size_t(x0) * 3;
            const uint8_t *p10 = row0 + size_t(x1) * 3;
            const uint8_t *p01 = row1 + size_t(x0) * 3;
            const uint8_t *p11 = row1 + size_t(x1) * 3;

            // Fast zero early-out: central untouched region skips decoding & blending completely.
            if ((p00[0] | p00[1] | p00[2] | p10[0] | p10[1] | p10[2]
                 | p01[0] | p01[1] | p01[2] | p11[0] | p11[1] | p11[2]) == 0) {
                continue;
            }

            const float tx = fx - float(x0);
            const float wx0 = 1.f - tx;
            const float wx1 = tx;
            const float w00 = wx0 * wy0;
            const float w10 = wx1 * wy0;
            const float w01 = wx0 * wy1;
            const float w11 = wx1 * wy1;

            float em[3];
            for (int c = 0; c < 3; ++c) {
                em[c] = w00 * lut[p00[c]] + w10 * lut[p10[c]]
                      + w01 * lut[p01[c]] + w11 * lut[p11[c]];
            }

            uint16_t *px = dst_row + size_t(col) * 4;
            float ls[3];
            float et[3];
            for (int c = 0; c < 3; ++c) {
                const float s = std::clamp(float(px[c]) * kInv65535, 0.f, 1.f);
                const float l = Gamma22Luts::sample(gamma_luts.srgb_to_lin, s);
                ls[c] = l;
                const float es = l / (1.f - kKappa * std::min(l, 0.905f));
                et[c] = es + em[c];
            }

            const float ls_mean = (ls[0] + ls[1] + ls[2]) * (1.f / 3.f);
            const float hi_wash = std::clamp((ls_mean - 0.58f) / 0.42f, 0.f, 1.f);
            if (hi_wash > 0.f) {
                const float em_mean = (em[0] + em[1] + em[2]) * (1.f / 3.f);
                for (int c = 0; c < 3; ++c) {
                    const float chroma_shift = em[c] - em_mean * 0.58f;
                    et[c] = std::max(0.f, et[c] + chroma_shift * hi_wash * 0.24f);
                }
            }

            const float em_max = std::max({em[0], em[1], em[2]});
            const float mask_presence = std::clamp(em_max * 0.65f, 0.f, 1.f);
            if (mask_presence > 0.f) {
                const float ex0 = std::max(0.f, et[0] - spill_thresh);
                const float ex1 = std::max(0.f, et[1] - spill_thresh);
                const float ex2 = std::max(0.f, et[2] - spill_thresh);
                const float ex_mean = (ex0 + ex1 + ex2) * (1.f / 3.f);
                if (ex_mean > 0.f) {
                    const float spill = ex_mean * spill_strength * mask_presence;
                    et[0] += spill;
                    et[1] += spill;
                    et[2] += spill;
                }
            }

            for (int c = 0; c < 3; ++c) {
                const float lo = std::clamp(et[c] / (1.f + kKappa * et[c]), 0.f, 1.f);
                const float out_srgb = Gamma22Luts::sample(gamma_luts.lin_to_srgb, lo);
                px[c] = uint16_t(std::lround(std::clamp(out_srgb, 0.f, 1.f) * 65535.f));
            }
        }
    });
}

} // namespace mobile

#endif // SPEKTRA_SEASONAL_PACK
