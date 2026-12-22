// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
// Android scan-side edits. Tone order follows SpektraLab Canvas/Shaders.metal;
// this mobile path grades encoded sRGB, using the sRGB mid-grey pivot.
#include "edit_pipeline.hpp"
#include "film_border.hpp"
#include "seasonal_overlay.hpp"
#include "output.hpp"
#include "platform.hpp"
#include "stb_image.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <bit>
#include <cctype>
#include <cerrno>
#include <cmath>
#include <condition_variable>
#include <cstdio>
#include <cstring>
#include <exception>
#include <filesystem>
#include <fstream>
#include <limits>
#include <mutex>
#include <memory>
#include <stdexcept>
#include <system_error>
#include <thread>
#include <vector>
#include <zlib.h>
#if defined(__ARM_NEON) || defined(__aarch64__)
#include <arm_neon.h>
#endif
#ifndef _WIN32
#include <fcntl.h>
#include <unistd.h>
#endif

namespace mobile {
namespace {
constexpr float pi = 3.14159265358979323846f;
float sat(float x) { return std::clamp(x, 0.f, 1.f); }
float num(const spk::Json &j, const char *k, float def = 0, float lo = -1e6f, float hi = 1e6f) {
    return std::clamp(float(j.at(k).as_double(def)), lo, hi);
}
float smooth(float a, float b, float x) {
    float t = sat((x - a) / (b - a));
    return t * t * (3 - 2 * t);
}
float luma(const float c[3]) { return c[0] * .2126f + c[1] * .7152f + c[2] * .0722f; }
float tonepos(float x) {
    return x <= .4614f ? .5f * x / .4614f : .5f + .5f * (x - .4614f) / (1 - .4614f);
}
struct SilverEdrLut {
    static constexpr int kSize = 4096;
    static constexpr float kLinLow = .05f;
    std::array<float, kSize + 1> srgb_lin{};
    std::array<float, kSize + 1> lin_srgb{};
    std::array<float, kSize + 1> shoulder_scale{};

    SilverEdrLut() {
        constexpr float kShoulder = .40f;
        constexpr float kPaperWhite = .7292f;
        constexpr float kTargetWhite = .96f;
        constexpr float kExtra = kTargetWhite - kPaperWhite;
        constexpr float kPower = 2.3f;
        constexpr float kSlope = 1.f + kExtra * kPower / (kPaperWhite - kShoulder);
        constexpr float kHead = 1.f - kTargetWhite;
        for (int i = 0; i <= kSize; ++i) {
            const float t = float(i) / float(kSize);
            srgb_lin[i] = t <= .040449936f ? t / 12.92f : std::pow((t + .055f) / 1.055f, 2.4f);
            const float yl = kLinLow + t * (1.f - kLinLow);
            lin_srgb[i] = 1.055f * std::pow(yl, 1.f / 2.4f) - .055f;
            const float y = kShoulder + t * (1.f - kShoulder);
            float mapped;
            if (y <= kPaperWhite) {
                const float u = (y - kShoulder) / (kPaperWhite - kShoulder);
                mapped = y + kExtra * std::pow(u, kPower);
            } else {
                mapped = kTargetWhite + kHead * (1.f - std::exp(-kSlope * (y - kPaperWhite) / kHead));
            }
            shoulder_scale[i] = mapped / (y + 1e-10f);
        }
    }

    static float sample(const std::array<float, kSize + 1> &table, float t) {
        const float pos = sat(t) * float(kSize);
        const int idx = std::min(int(pos), kSize - 1);
        const float frac = pos - float(idx);
        return table[idx] + (table[idx + 1] - table[idx]) * frac;
    }

    float to_lin(float v) const { return sample(srgb_lin, v); }

    float to_srgb(float y) const {
        y = sat(y);
        if (y < kLinLow)
            return y <= .0031308f ? 12.92f * y : 1.055f * std::pow(y, 1.f / 2.4f) - .055f;
        return sample(lin_srgb, (y - kLinLow) / (1.f - kLinLow));
    }

    float scale_for(float y) const {
        return sample(shoulder_scale, (y - .40f) / (1.f - .40f));
    }
};

const SilverEdrLut &silver_edr_lut() {
    static const SilverEdrLut lut;
    return lut;
}

// Highlight shoulder expansion for monochrome silver paper (Ilford Multigrade IV RC),
// which has no calibrated upstream edr_tone_map. Leaves shadows/midtones (Y <= 0.40)
// strictly untouched and expands the CAM16-compressed paper white (Y ~ 0.7292, sRGB ~ 222)
// smoothly to Y ~ 0.96 (sRGB ~ 250) with C1 continuity and soft roll-off toward 1.0.
void apply_silver_highlight_edr(float c[3]) {
    if (std::max({c[0], c[1], c[2]}) <= .665f) return;
    const auto &lut = silver_edr_lut();
    constexpr float kShoulder = .40f;
    if (c[0] == c[1] && c[1] == c[2]) {
        const float y = lut.to_lin(c[0]);
        if (y <= kShoulder) return;
        const float out = lut.to_srgb(y * lut.scale_for(y));
        c[0] = c[1] = c[2] = out;
        return;
    }
    const float r = lut.to_lin(c[0]), g = lut.to_lin(c[1]), b = lut.to_lin(c[2]);
    const float y = r * .2126f + g * .7152f + b * .0722f;
    if (y <= kShoulder) return;
    const float scale = lut.scale_for(y);
    c[0] = lut.to_srgb(r * scale);
    c[1] = lut.to_srgb(g * scale);
    c[2] = lut.to_srgb(b * scale);
}

void linear_srgb_to_oklab(float r, float g, float b, float &L, float &a, float &b_out) {
    const float l = std::cbrt(std::max(0.f, 0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b));
    const float m = std::cbrt(std::max(0.f, 0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b));
    const float s = std::cbrt(std::max(0.f, 0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b));
    L = 0.2104542553f * l + 0.7936177850f * m - 0.0040720468f * s;
    a = 1.9779984951f * l - 2.4285922050f * m + 0.4505937099f * s;
    b_out = 0.0259040371f * l + 0.7827717662f * m - 0.8086757660f * s;
}

void oklab_to_linear_srgb(float L, float a, float b_in, float &r, float &g, float &b) {
    const float l_ = L + 0.3963377774f * a + 0.2158037573f * b_in;
    const float m_ = L - 0.1055613458f * a - 0.0638541728f * b_in;
    const float s_ = L - 0.0894841775f * a - 1.2914855480f * b_in;
    const float l = l_ * l_ * l_;
    const float m = m_ * m_ * m_;
    const float s = s_ * s_ * s_;
    r = +4.0767416621f * l - 3.3077115913f * m + 0.2309699292f * s;
    g = -1.2684380046f * l + 2.6097574011f * m - 0.3413193965f * s;
    b = -0.0041960863f * l - 0.7034186147f * m + 1.7076147010f * s;
}

constexpr float kFoliageHueMin = 102.f;
constexpr float kFoliageHueSpan = 70.f; // [102, 172] deg in Oklab

bool sample_foliage_gate(const FoliageGateMap &gate, double sx, double sy, uint32_t w, uint32_t h,
                         float &w_src, float &h_src) {
    const float gx = std::clamp(float((sx + .5) * double(gate.width) / double(w) - .5),
                                0.f, float(gate.width - 1));
    const float gy = std::clamp(float((sy + .5) * double(gate.height) / double(h) - .5),
                                0.f, float(gate.height - 1));
    const uint32_t x0 = uint32_t(gx), y0 = uint32_t(gy);
    const uint32_t x1 = std::min(x0 + 1, gate.width - 1);
    const uint32_t y1 = std::min(y0 + 1, gate.height - 1);
    const float fx = gx - float(x0), fy = gy - float(y0);
    const float w00 = (1.f - fx) * (1.f - fy);
    const float w10 = fx * (1.f - fy);
    const float w01 = (1.f - fx) * fy;
    const float w11 = fx * fy;
    const uint8_t *p00 = &gate.data[(size_t(y0) * gate.width + x0) * 2];
    const uint8_t *p10 = &gate.data[(size_t(y0) * gate.width + x1) * 2];
    const uint8_t *p01 = &gate.data[(size_t(y1) * gate.width + x0) * 2];
    const uint8_t *p11 = &gate.data[(size_t(y1) * gate.width + x1) * 2];
    const float g00 = w00 * p00[0], g10 = w10 * p10[0], g01 = w01 * p01[0], g11 = w11 * p11[0];
    const float gsum = g00 + g10 + g01 + g11;
    if (gsum <= .5f) return false;
    w_src = gsum * (1.f / 255.f);
    const float h_q = (g00 * p00[1] + g10 * p10[1] + g01 * p01[1] + g11 * p11[1]) / gsum;
    h_src = kFoliageHueMin + h_q * (kFoliageHueSpan / 255.f);
    return true;
}

// Source-hue gated Oklab foliage protection (built-in standard alpha=0.78):
// Only pixels whose original scene hue lies in the natural foliage band (Oklab 102..172 deg)
// AND whose film-simulated hue was dragged clockwise toward yellow/mustard are smoothly rotated
// back toward natural green, preserving film luminance, tone curve, skin, yellow flowers & sky.
void apply_foliage_guard_pixel(float c[3], float w_src, float h_src) {
    const auto &lut = silver_edr_lut();
    const float r = lut.to_lin(c[0]);
    const float g = lut.to_lin(c[1]);
    const float b = lut.to_lin(c[2]);
    float L_o, a_o, b_o;
    linear_srgb_to_oklab(r, g, b, L_o, a_o, b_o);
    const float c_o = std::hypot(a_o, b_o);
    if (c_o <= .018f) return;
    const float gate = w_src * smooth(.018f, .050f, c_o);
    if (gate <= 1e-5f) return;
    float h_o = std::atan2(b_o, a_o) * (180.f / pi);
    if (h_o < 0.f) h_o += 360.f;
    float drift = h_o - h_src;
    if (drift > 180.f) drift -= 360.f;
    else if (drift < -180.f) drift += 360.f;
    const float yellow_shift = -(drift + 2.0f);
    if (yellow_shift <= 0.f) return;
    const float rot_deg = std::min(34.0f, 0.78f * yellow_shift) * gate;
    const float rad = rot_deg * (pi / 180.f);
    const float ca = std::cos(rad), sa = std::sin(rad);
    const float scale = 1.f - 0.06f * std::min(1.f, yellow_shift / 35.0f) * gate;
    const float a_new = (a_o * ca - b_o * sa) * scale;
    const float b_new = (a_o * sa + b_o * ca) * scale;
    float r_out, g_out, b_out;
    oklab_to_linear_srgb(L_o, a_new, b_new, r_out, g_out, b_out);
    c[0] = lut.to_srgb(r_out);
    c[1] = lut.to_srgb(g_out);
    c[2] = lut.to_srgb(b_out);
}
inline uint16_t quant(float x) { return uint16_t(sat(x) * 65535.f + .5f); }
inline uint8_t u16_to_u8(uint16_t v) {
    const uint32_t t = uint32_t(v) + 128u;
    return uint8_t((t - (t >> 8)) >> 8);
}
#if defined(__ARM_NEON) || defined(__aarch64__)
inline uint8x8_t u16_to_u8_neon(uint16x8_t v) {
    const uint16x8_t t = vqaddq_u16(v, vdupq_n_u16(128));
    return vshrn_n_u16(vsubq_u16(t, vshrq_n_u16(t, 8)), 8);
}
#endif

// Persistent lightweight worker thread pool for full-size 24-50 MP CPU export loops.
// Workers sleep on a condition variable when idle (0% CPU) and re-entrant / concurrent callers
// fall back to inline execution so nested calls can never deadlock.
class PersistentWorkerPool {
public:
    static PersistentWorkerPool &instance() {
        static PersistentWorkerPool pool;
        return pool;
    }

    uint32_t max_threads() const { return uint32_t(workers_.size()) + 1u; }

    void run(uint32_t count, uint32_t chunk, const std::function<void(uint32_t, uint32_t)> &fn) {
        if (count == 0) return;
        const uint32_t step = std::max<uint32_t>(1u, chunk);
        if (workers_.empty() || count <= step || in_worker_ || busy_.exchange(true, std::memory_order_acquire)) {
            fn(0, count);
            return;
        }
        struct BusyGuard {
            std::atomic<bool> &flag;
            ~BusyGuard() { flag.store(false, std::memory_order_release); }
        } guard{busy_};

        {
            std::lock_guard<std::mutex> lock(mu_);
            task_fn_ = &fn;
            task_count_ = count;
            task_chunk_ = step;
            task_next_.store(0, std::memory_order_relaxed);
            first_error_ = nullptr;
            active_workers_ = uint32_t(workers_.size());
            ++generation_;
        }
        cv_work_.notify_all();

        drain();

        {
            std::unique_lock<std::mutex> lock(mu_);
            cv_done_.wait(lock, [&] { return active_workers_ == 0; });
            task_fn_ = nullptr;
        }
        if (first_error_) {
            std::exception_ptr err = first_error_;
            first_error_ = nullptr;
            std::rethrow_exception(err);
        }
    }

private:
    PersistentWorkerPool() {
        const unsigned cores = std::thread::hardware_concurrency();
        const uint32_t total = std::min<uint32_t>(8u, cores ? cores : 1u);
        if (total <= 1u) return;
        workers_.reserve(total - 1u);
        for (uint32_t i = 1; i < total; ++i) {
            try {
                workers_.emplace_back([this] { worker_loop(); });
            } catch (const std::system_error &) {
                break;
            }
        }
    }

    ~PersistentWorkerPool() {
        {
            std::lock_guard<std::mutex> lock(mu_);
            stop_ = true;
        }
        cv_work_.notify_all();
        for (auto &th : workers_) {
            if (th.joinable()) th.join();
        }
    }

    void drain() {
        const auto *fn = task_fn_;
        const uint32_t count = task_count_;
        const uint32_t step = task_chunk_;
        try {
            for (;;) {
                const uint32_t i0 = task_next_.fetch_add(step, std::memory_order_relaxed);
                if (i0 >= count) return;
                const uint32_t i1 = std::min(count, i0 + step);
                (*fn)(i0, i1);
            }
        } catch (...) {
            std::lock_guard<std::mutex> lock(err_mu_);
            if (!first_error_) first_error_ = std::current_exception();
        }
    }

    void worker_loop() {
        in_worker_ = true;
        uint64_t seen = 0;
        for (;;) {
            {
                std::unique_lock<std::mutex> lock(mu_);
                cv_work_.wait(lock, [&] { return stop_ || generation_ != seen; });
                if (stop_) return;
                seen = generation_;
            }
            drain();
            {
                std::lock_guard<std::mutex> lock(mu_);
                if (--active_workers_ == 0) cv_done_.notify_one();
            }
        }
    }

    std::vector<std::thread> workers_;
    std::mutex mu_;
    std::mutex err_mu_;
    std::condition_variable cv_work_;
    std::condition_variable cv_done_;
    std::atomic<bool> busy_{false};
    std::atomic<uint32_t> task_next_{0};
    const std::function<void(uint32_t, uint32_t)> *task_fn_ = nullptr;
    uint32_t task_count_ = 0;
    uint32_t task_chunk_ = 1;
    uint32_t active_workers_ = 0;
    uint64_t generation_ = 0;
    bool stop_ = false;
    std::exception_ptr first_error_;
    static thread_local bool in_worker_;
};

thread_local bool PersistentWorkerPool::in_worker_ = false;

// Scan-side light added to the developed image. Legacy recipes keep their
// seeded strength-and-shape render; the fixed presets use a placement slot so
// "换一个" always changes the picture without a strength slider.
struct LightLeak {
    enum class Mode { Color, FirstRoll, TopColorGlow, LeaderBurn };
    float amount;
    bool monochrome;
    Mode mode;
    int placement;
    uint32_t seed;

    explicit LightLeak(const spk::Json &edits)
        : amount(num(edits, "light_leak_amount", 0, 0, 100) / 100),
          monochrome(edits.at("light_leak_monochrome").as_bool()),
          mode(Mode::Color),
          placement(std::clamp(edits.at("light_leak_placement").as_int(), 0, 63)),
          seed(0) {
        const auto name = edits.at("light_leak_mode").as_string();
        if (name == "first_roll") mode = Mode::FirstRoll;
        if (name == "top_color_glow") mode = Mode::TopColorGlow;
        if (name == "leader_burn") mode = Mode::LeaderBurn;
        double saved = edits.at("light_leak_seed").as_double();
        if (saved >= 0 && saved <= std::numeric_limits<int32_t>::max())
            seed = static_cast<uint32_t>(saved);
    }

    bool active() const { return amount > 0; }

    void apply(Image16 &out, int left, int top, int width, int height, bool filmBorder) const {
        if (!active()) return;
        if (mode == Mode::TopColorGlow || mode == Mode::LeaderBurn) {
            applyPreset(out, left, top, width, height, filmBorder);
            return;
        }
        // A fixed integer generator keeps stored recipes independent of the
        // platform's standard-library distribution implementations.
        uint32_t state = seed;
        const auto next = [&state]() {
            uint32_t bits = (state += 0x9e3779b9u);
            bits = (bits ^ (bits >> 16)) * 0x21f0aaadu;
            bits = (bits ^ (bits >> 15)) * 0x735a2d97u;
            return float((bits ^ (bits >> 15)) >> 8) / 16777216.f;
        };
        const bool firstRoll = mode == Mode::FirstRoll;
        const int edge = int(next() * (firstRoll ? 2 : 4));
        if (firstRoll) {
            const float widthFraction = .19f + .09f * next();
            const float phase = next() * 2 * pi;
            applyFirstRoll(out, left, top, width, height, filmBorder, edge != 0, widthFraction, phase);
            return;
        }
        // The slider uses a square-root response so low values reach a visible
        // fog earlier while 0/100 stay fixed. The saved seed rebuilds the same
        // shape, and resizing evaluates the normalized profiles at new pixel
        // centers.
        const float strength = std::sqrt(amount);
        const bool sideEdge = edge < 2;  // Left/right, then top/bottom.
        const bool farEdge = (edge & 1) != 0;
        const float center = .08f + .84f * next();
        // A broad, low-frequency veil covers the whole frame. The core stays
        // near the chosen edge, so the leak still has a believable entry point
        // instead of reading as a flat graduated filter.
        const float lateralWidth = .42f + .16f * next();
        const float coreDepth = .26f + .10f * next();
        const float coreWidth = .34f + .12f * next();
        const float fogGreen = .80f + .08f * next();
        const float fogBlue = .68f + .14f * next();
        const uint16_t fogGreen16 = uint16_t(std::lround(fogGreen * 65535));
        const uint16_t fogBlue16 = uint16_t(std::lround(fogBlue * 65535));
        const int outW = int(out.width), outH = int(out.height);
        std::vector<float> veilX(outW), coreX(outW), lateralX(outW), coreAlongX(outW);
        std::vector<float> veilY(outH), coreY(outH), lateralY(outH), coreAlongY(outH);
        for (int x = 0; x < outW; ++x) {
            const float u = (x - left + .5f) / width;
            const float across = farEdge ? 1 - u : u;
            veilX[x] = .08f + .52f * (1 - smooth(0, 1, across));
            coreX[x] = 1 - smooth(0, coreDepth, across);
            lateralX[x] = 1 - .45f * smooth(0, 1, std::fabs(u - center) / lateralWidth);
            coreAlongX[x] = 1 - smooth(0, coreWidth, std::fabs(u - center));
        }
        for (int y = 0; y < outH; ++y) {
            const float v = (y - top + .5f) / height;
            const float across = farEdge ? 1 - v : v;
            veilY[y] = .08f + .52f * (1 - smooth(0, 1, across));
            coreY[y] = 1 - smooth(0, coreDepth, across);
            lateralY[y] = 1 - .45f * smooth(0, 1, std::fabs(v - center) / lateralWidth);
            coreAlongY[y] = 1 - smooth(0, coreWidth, std::fabs(v - center));
        }
        const int xBegin = filmBorder ? 0 : left;
        const int xEnd = filmBorder ? outW : left + int(width);
        const int yBegin = filmBorder ? 0 : top;
        const int yEnd = filmBorder ? outH : top + int(height);
        if (xEnd <= xBegin || yEnd <= yBegin) return;
        for_each_row(uint32_t(yEnd - yBegin), uint32_t(xEnd - xBegin), [&](uint32_t row) {
            const int y = yBegin + int(row);
            for (int x = xBegin; x < xEnd; ++x) {
                const float veil = sideEdge ? veilX[x] * lateralY[y] : veilY[y] * lateralX[x];
                const float core = sideEdge ? coreX[x] * coreAlongY[y] : coreY[y] * coreAlongX[x];
                const float fog = std::min(.86f, strength * (veil + .25f * core));
                auto *pixel = &out.rgba[(size_t(y) * out.width + x) * 4];
                const float floor = std::min({pixel[0], pixel[1], pixel[2]}) / 65535.f;
                const float keep = floor < .97f ? 1.f : std::max(0.f, (1.f - floor) / .03f);
                // Keep deep blacks clean: the veil is most visible over the
                // lit part of the frame, as in the reference scan. The film
                // base lies outside the photo, so it takes the full veil and
                // visibly continues the leak past the gate.
                const bool inside = x >= left && x < left + int(width)
                                 && y >= top && y < top + int(height);
                const float luma = (pixel[0] * .2126f + pixel[1] * .7152f
                                    + pixel[2] * .0722f) / 65535.f;
                const float lift = inside ? smooth(.03f, .38f, luma) : 1.f;
                const float mix = fog * keep * lift;
                pixel[0] = blend(pixel[0], 65535, mix);
                pixel[1] = blend(pixel[1], monochrome ? 65535 : fogGreen16, mix);
                pixel[2] = blend(pixel[2], monochrome ? 65535 : fogBlue16, mix);
            }
        });
    }

    static uint16_t blend(uint16_t from, uint16_t to, float mix) {
        return uint16_t(std::lround(from + (int(to) - from) * mix));
    }

    /**
     * Both presets are drawn from a placement slot so that "换一个" always changes the picture.
     * Colour wash: 32 original arrangements plus 12 crimson, 12 amber and 8 blue-white.
     * Leader burn: 16 arrangements (depth, wave, rim) and it always crosses the frame from the
     * left, the way a partly loaded roll does.
     */
    void applyPreset(Image16 &out, int left, int top, int width, int height,
                     bool filmBorder) const {
        const bool color = mode == Mode::TopColorGlow;
        const int slot = color ? placement : (placement & 15);
        const bool crimson = color && slot >= 32 && slot < 44;
        const bool amber = color && slot >= 44 && slot < 56;
        const bool blueWhite = color && slot >= 56;
        const bool alternate = crimson || amber || blueWhite;
        const int geometry = crimson ? slot - 32 : amber ? slot - 44 : blueWhite ? slot - 56 : slot;
        const bool sideways = color && (geometry & 1) != 0;
        const bool opposite = color && (geometry & 2) != 0;
        const bool mirror = color && (geometry & 4) != 0;
        const bool wide = color && (geometry & 8) != 0;
        const bool cool = color && (slot & 16) != 0;
        static const float kLeaderDepth[4] = {.260f, .335f, .190f, .142f};
        const float depth = kLeaderDepth[slot & 3];
        const bool roughWave = (slot & 4) != 0;
        const bool warmRim = (slot & 8) != 0;
        const float hue[3] = {crimson ? .86f : amber ? 1.f : .47f,
                              crimson ? .052f : amber ? .58f : .69f,
                              crimson ? .075f : amber ? .13f : .94f};
        const float light[3] = {crimson ? 1.f : amber ? 1.f : .89f,
                                crimson ? .25f : amber ? .96f : .95f,
                                crimson ? .18f : amber ? .72f : 1.f};

        int xBegin = filmBorder ? -left : 0;
        int yBegin = filmBorder ? -top : 0;
        int xEnd = filmBorder ? int(out.width) - left : width;
        int yEnd = filmBorder ? int(out.height) - top : height;
        const bool alongY = color && !sideways;
        const int acrossSize = alongY ? height : width;
        const float fade = crimson ? (wide ? .22f : .16f) : amber ? (wide ? .60f : .49f)
            : blueWhite ? .53f : (wide ? .72f : .65f);
        if (color) {
            const int reach = int(std::ceil(fade * acrossSize));
            if (opposite) (alongY ? yBegin : xBegin) = acrossSize - reach;
            else (alongY ? yEnd : xEnd) = reach;
        }

        // The same gradient enters from a camera seam; mirroring moves the
        // warm corner along that seam without altering its color or exposure.
        std::vector<float> corner;
        std::vector<std::array<float, 2>> veil;
        const int start = sideways ? yBegin : xBegin;
        const int end = sideways ? yEnd : xEnd;
        const int span = sideways ? height : width;
        const int depthStart = alongY ? yBegin : xBegin;
        const int depthEnd = alongY ? yEnd : xEnd;
        if (color) {
            const float outer = wide ? .26f : .19f;
            const float glowDepth = wide ? .24f : .205f;
            veil.reserve(depthEnd - depthStart);
            for (int i = depthStart; i < depthEnd; ++i) {
                const float d = ((opposite ? acrossSize - 1 - i : i) + .5f) / acrossSize;
                if (alternate) {
                    const float shoulder = crimson ? .015f : amber ? .055f : .025f;
                    const float coreDepth = crimson ? .036f : amber ? .13f : .20f;
                    veil.push_back({1 - smooth(shoulder, fade, d), 1 - smooth(0, coreDepth, d)});
                } else {
                    veil.push_back({smooth(-.035f, .16f, d) * (1 - smooth(outer, fade, d)),
                                    .94f * (1 - smooth(.005f, glowDepth, d))});
                }
            }
            corner.reserve(end - start);
            for (int i = start; i < end; ++i) {
                const float u = ((mirror ? span - 1 - i : i) + .5f) / span;
                corner.push_back(alternate ? smooth(.06f, .96f, u)
                    : .80f * smooth(.63f, 1, u) + .20f * (1 - smooth(0, .24f, u)));
            }
        }

        constexpr float leaderFeather = .052f;
        if (xEnd <= xBegin || yEnd <= yBegin) return;
        for_each_row(uint32_t(yEnd - yBegin), uint32_t(xEnd - xBegin), [&](uint32_t row) {
            const int y = yBegin + int(row);
            const float v = (y + .5f) / height;
            // The exposed leader crosses from just one end of the film. Its loading depth and
            // the ragged edge of the burn carry the variation instead of a hidden phase shift.
            const float amp1 = roughWave ? .026f : .012f;
            const float amp2 = roughWave ? .014f : .006f;
            const float boundary = color ? 0.f : depth + .045f * (v - .5f)
                + amp1 * std::sin(7 * v + .7f) + amp2 * std::sin(25 * v - 1);
            const int rowEnd = color ? xEnd
                : std::min(xEnd, int(std::ceil((boundary + leaderFeather) * width)));
            auto *pixel = out.rgba.data() + (size_t(y + top) * out.width + left + xBegin) * 4;
            for (int x = xBegin; x < rowEnd; ++x, pixel += 4) {
                float opacity;
                float tint[3];
                if (color) {
                    const auto [warm, pale] = veil[(alongY ? y : x) - depthStart];
                    const float heat = corner[(sideways ? y : x) - start];
                    if (alternate) {
                        opacity = warm * (crimson ? .18f + .63f * heat
                            : amber ? .08f + .66f * heat : .20f + .39f * heat);
                        const float core = pale * (crimson ? .32f : amber ? .74f : .82f);
                        for (int k = 0; k < 3; ++k)
                            tint[k] = opacity * std::lerp(hue[k], light[k], core);
                    } else {
                        const float wash = warm * (.22f + .64f * heat);
                        const float glow = pale * (1 - .40f * heat);
                        const float redWash = wash * (1 - glow);
                        opacity = redWash + glow;
                        tint[0] = redWash * .996f + glow * .997f;
                        tint[1] = redWash * ((cool ? .71f : .58f) - .28f * heat) + glow * .982f;
                        tint[2] = redWash * ((cool ? .63f : .44f) - .32f * heat) + glow * .913f;
                    }
                } else {
                    const float d = (x + .5f) / width - boundary;
                    // Brightest where the leader met the light, thinning towards the frame so the
                    // block reads as a burn instead of a flat cream stripe.
                    const float depthT =
                        std::clamp(((x + .5f) / width) / std::max(boundary, .02f), 0.f, 1.f);
                    // Falloff only over the last third, so the burnt core stays solid.
                    opacity =
                        (1 - smooth(-.006f, leaderFeather, d)) * (1.f - .20f * smooth(.62f, 1.f, depthT));
                    const float yellow = smooth(-.060f, -.010f, d);
                    tint[0] = opacity * std::lerp(.976f, 1.f, yellow);
                    tint[1] = opacity * std::lerp(.947f, warmRim ? .885f : .929f, yellow);
                    tint[2] = opacity * std::lerp(.866f, warmRim ? .075f : .16f, yellow);
                }
                if (opacity <= 0) continue;
                if (monochrome) tint[0] = tint[1] = tint[2] = luma(tint);
                for (int k = 0; k < 3; ++k)
                    pixel[k] = uint16_t(std::lround(pixel[k] * (1 - opacity) + 65535.f * tint[k]));
            }
        });
    }

    void applyFirstRoll(Image16 &out, int left, int top, int width, int height,
                        bool filmBorder, bool fromRight, float widthFraction, float phase) const {
        const float strength = smooth(0, .81f, amount);
        const float feather = .085f;
        const int right = int(out.width) - width - left;
        const int entry = filmBorder ? (fromRight ? right : left) : 0;
        const int opposite = filmBorder ? (fromRight ? left : right) : 0;
        const int yBegin = filmBorder ? -top : 0;
        const int yEnd = filmBorder ? int(out.height) - top : height;
        if (yEnd <= yBegin) return;
        for_each_row(uint32_t(yEnd - yBegin), uint32_t(width), [&](uint32_t row) {
            const int y = yBegin + int(row);
            const float t = (y + .5f) / height;
            const float wave = .012f * std::sin(2 * pi * t + phase)
                             + .005f * std::sin(6 * pi * t - phase);
            const float boundary = widthFraction * (.56f + .44f * amount) + wave;
            const int limit = std::min(width + opposite, int(std::ceil(double(boundary + feather) * width)));
            for (int inward = -entry; inward < limit; ++inward) {
                const float distance = (inward + .5f) / width - boundary;
                const float mix = strength * (1 - smooth(-.012f, feather, distance));
                const float rim = smooth(-.032f, .024f, distance);
                const int x = fromRight ? width - 1 - inward : inward;
                auto *pixel = &out.rgba[(size_t(y + top) * out.width + x + left) * 4];
                const uint16_t green = monochrome ? 65535 : uint16_t(63600 - 8200 * rim);
                const uint16_t blue = monochrome ? 65535 : uint16_t(57500 - 47900 * rim);
                pixel[0] = blend(pixel[0], 65535, mix);
                pixel[1] = blend(pixel[1], green, mix);
                pixel[2] = blend(pixel[2], blue, mix);
            }
        });
    }
};

struct Curve {
    float v[1025];
    bool active = false;
    explicit Curve(const spk::Json &points) {
        std::vector<std::pair<float, float>> p;
        for (const auto &pair : points.items())
            if (pair.items().size() == 2)
                p.emplace_back(sat(pair.items()[0].as_double()), sat(pair.items()[1].as_double()));
        if (p.size() < 2)
            p = {{0, 0}, {1, 1}};
        std::sort(p.begin(), p.end());
        p.erase(std::unique(p.begin(), p.end(),
                            [](auto a, auto b) { return std::fabs(a.first - b.first) < .0001f; }),
                p.end());
        if (p.size() < 2)
            p = {{0, 0}, {1, 1}};
        std::vector<float> d(p.size() - 1), m(p.size());
        for (size_t i = 0; i < d.size(); i++)
            d[i] = (p[i + 1].second - p[i].second) / (p[i + 1].first - p[i].first);
        m.front() = d.front();
        m.back() = d.back();
        for (size_t i = 1; i + 1 < p.size(); i++)
            m[i] = d[i - 1] * d[i] <= 0 ? 0 : 2 * d[i - 1] * d[i] / (d[i - 1] + d[i]);
        for (int i = 0; i <= 1024; i++) {
            float x = i / 1024.f, y;
            auto it = std::upper_bound(p.begin(), p.end(), x,
                                       [](float f, auto a) { return f < a.first; });
            if (it == p.begin())
                y = p.front().second;
            else if (it == p.end())
                y = p.back().second;
            else {
                size_t k = size_t(it - p.begin() - 1);
                float h = p[k + 1].first - p[k].first, t = (x - p[k].first) / h, t2 = t * t,
                      t3 = t2 * t;
                y = (2 * t3 - 3 * t2 + 1) * p[k].second + (t3 - 2 * t2 + t) * h * m[k] +
                    (-2 * t3 + 3 * t2) * p[k + 1].second + (t3 - t2) * h * m[k + 1];
            }
            v[i] = sat(y);
            active |= std::fabs(v[i] - x) > 1e-5f;
        }
    }
    float apply(float x) const {
        float f = sat(x) * 1024;
        int a = std::min(1023, int(f));
        return v[a] + (v[a + 1] - v[a]) * (f - a);
    }
};

// Film-like contrast that preserves detail on BOTH positive and negative pushes:
// - Positive contrast (mul >= 1): normalized power S-curve anchored at 0 and 1, compressing
//   shadows/highlights gently instead of hard-clipping.
// - Negative contrast (mul < 1): bounded inverse-S curve (u + (1 - mul) * sin(2*pi*u) / (2*pi))
//   with exact midtone slope `mul` and finite endpoint slope (<= 1.60), eliminating both the
//   linear grey-veil and the infinite-slope near-black washout of fractional powers.
// Identity when mul == 1.
float soft_contrast(float x, float mul, float pivot) {
    if (x <= 0.f) return 0.f;
    if (x >= 1.f) return x;
    const float u = sat(x <= pivot ? .5f * x / pivot : .5f + .5f * (x - pivot) / (1 - pivot));
    float s;
    if (mul >= 1.f) {
        const float a = std::pow(u, mul), b = std::pow(1 - u, mul);
        s = a / (a + b);
    } else {
        const float k = 1.f - mul;
        s = u + k * std::sin(2.f * pi * u) / (2.f * pi);
    }
    return s <= .5f ? 2 * s * pivot : pivot + (2 * s - 1) * (1 - pivot);
}
// Common-factor highlight shoulder. Used while a positive gain is active, so a
// neutral grade keeps the film's native highlight placement byte for byte.
float highlight_shoulder(float x, float knee) {
    if (x <= knee) return x;
    const float span = 1.f - knee;
    const float over = x - knee;
    return knee + span * over / (over + span);
}
void roll_highlights(float c[3], float knee) {
    const float m = std::max({c[0], c[1], c[2]});
    if (m <= knee) return;
    const float scale = highlight_shoulder(m, knee) / m;
    for (int k = 0; k < 3; k++) c[k] *= scale;
}
// Pull chroma toward luma until every channel fits in [0,1]. Hue is kept.
void limit_chroma(float c[3]) {
    const float mx = std::max({c[0], c[1], c[2]}), mn = std::min({c[0], c[1], c[2]});
    if (mx <= 1.f && mn >= 0.f) return;
    const float l = sat(luma(c));
    float t = 1.f;
    for (int k = 0; k < 3; k++) {
        const float d = c[k] - l;
        if (d > 1e-6f) t = std::min(t, (1.f - l) / d);
        else if (d < -1e-6f) t = std::min(t, l / -d);
    }
    t = sat(t);
    for (int k = 0; k < 3; k++) c[k] = sat(l + (c[k] - l) * t);
}
struct Grade {
    bool enabled = true, curves = false, hsl = false;
    bool has_contrast = false, has_brightness = false, has_sh = false, has_bw = false,
         has_balance = false, has_tone2 = false;
    bool wb_lift = false, tone_lift = false;
    float wb[3], gain, contrast, brightness, shadows, highlights, black, white, saturation,
        vignette, midpoint;
    float wb_gain[3]{}, contrast_mul = 1.f, brightness_exp = 1.f, inv_bw_span = 1.f;
    float vignette_lo = 0.f, vignette_lo2 = 0.f, vignette_inv_span = 1.f;
    float balance[4][3]{}, lum[4]{}, hues[8]{}, sats[8]{}, lights[8]{};
    std::array<float, 4097> contrast_lut{};
    std::array<float, 4097> brightness_lut{};
    Curve rgb, yl, r, g, b;
    explicit Grade(const spk::Json &j)
        : rgb(j.at("curve_rgb")), yl(j.at("curve_luma")), r(j.at("curve_r")), g(j.at("curve_g")),
          b(j.at("curve_b")) {
        enabled = j.at("grade_enabled").as_bool(true);
        float temp = num(j, "grade_temperature", 0, -100, 100) / 100,
              tint = num(j, "grade_tint", 0, -100, 100) / 100;
        wb[0] = 1 + temp * .18f + tint * .06f;
        wb[1] = 1 - tint * .12f;
        wb[2] = 1 - temp * .18f + tint * .06f;
        gain = std::pow(2.f, num(j, "grade_exposure", 0, -5, 5) / 2.2f);
        for (int k = 0; k < 3; ++k) wb_gain[k] = wb[k] * gain;
        wb_lift = gain > 1.f || wb[0] > 1.f || wb[1] > 1.f || wb[2] > 1.f;
        contrast = num(j, "grade_contrast", 0, -50, 50) / 100;
        contrast_mul = 1 + contrast * 1.2f;
        has_contrast = contrast != 0;
        if (has_contrast) {
            for (int i = 0; i <= 4096; ++i)
                contrast_lut[i] = soft_contrast(float(i) / 4096.f, contrast_mul, .4614f);
        }
        brightness = num(j, "grade_brightness", 0, -50, 50) / 100;
        brightness_exp = 1 / (1 + brightness * .8f);
        has_brightness = brightness != 0;
        if (has_brightness) {
            for (int i = 0; i <= 4096; ++i)
                brightness_lut[i] = std::pow(float(i) / 4096.f, brightness_exp);
        }
        shadows = num(j, "grade_shadows", 0, -100, 100) / 100;
        highlights = num(j, "grade_highlights", 0, -100, 100) / 100;
        has_sh = shadows != 0 || highlights != 0;
        black = num(j, "grade_black", 0, 0, 50) / 100;
        white = num(j, "grade_white", 0, 0, 50) / 100;
        has_bw = black != 0 || white != 0;
        inv_bw_span = 1.f / std::max(1 - black - white, .05f);
        saturation = 1 + num(j, "grade_saturation", 0, -100, 100) / 100;
        vignette = num(j, "grade_vignette", 0, -100, 100) / 100;
        midpoint = num(j, "grade_vignette_midpoint", 50, 0, 100) / 100;
        vignette_lo = midpoint * 1.2f;
        vignette_lo2 = vignette_lo * vignette_lo;
        vignette_inv_span = 1.f / std::max(1.5f - vignette_lo, 1e-6f);
        curves = rgb.active || yl.active || r.active || g.active || b.active;
        const char *zones[] = {"master", "shadows", "midtones", "highlights"};
        for (int i = 0; i < 4; i++) {
            std::string root = "balance_" + std::string(zones[i]);
            float h = num(j, (root + "_hue").c_str(), 0, 0, 360) * pi / 180;
            float s = num(j, (root + "_saturation").c_str(), 0, 0, 100) / 400;
            lum[i] = num(j, (root + "_luminance").c_str(), 0, -100, 100) / 400;
            if (std::fabs(lum[i]) > 1e-6f) has_balance = true;
            for (int k = 0; k < 3; k++) {
                balance[i][k] = std::cos(h - k * 2 * pi / 3) * s;
                if (std::fabs(balance[i][k]) > 1e-6f) has_balance = true;
            }
        }
        has_tone2 = std::fabs(saturation - 1.f) > 1e-6f || has_balance;
        tone_lift = saturation > 1.f || lum[0] > 0 || lum[1] > 0 || lum[2] > 0 || lum[3] > 0;
        const char *bands[] = {"red",  "orange", "yellow", "green",
                               "cyan", "blue",   "purple", "magenta"};
        for (int i = 0; i < 8; i++) {
            std::string root = "hsl_" + std::string(bands[i]);
            hues[i] = num(j, (root + "_hue").c_str(), 0, -100, 100) / 100;
            sats[i] = num(j, (root + "_saturation").c_str(), 0, -100, 100) / 100;
            lights[i] = num(j, (root + "_luminance").c_str(), 0, -100, 100) / 100;
            hsl |= hues[i] != 0 || sats[i] != 0 || lights[i] != 0;
        }
    }
    /**
     * True when every grade control is at its neutral value. The export path can then copy the
     * engine result instead of resampling and grading a second full-size 16-bit image.
     */
    bool identity() const {
        if (!enabled) return true;
        if (curves || hsl) return false;
        if (std::fabs(wb[0] - 1) > 1e-6f || std::fabs(wb[1] - 1) > 1e-6f ||
            std::fabs(wb[2] - 1) > 1e-6f) return false;
        if (std::fabs(gain - 1) > 1e-6f || has_contrast || has_brightness || has_sh ||
            has_bw || std::fabs(saturation - 1) > 1e-6f ||
            std::fabs(vignette) > 1e-6f) return false;
        return !has_balance;
    }

    float apply_contrast_lut(float x) const {
        if (x <= 0.f) return 0.f;
        if (x >= 1.f) return x;
        const float pos = x * 4096.f;
        const int idx = std::min(int(pos), 4095);
        const float frac = pos - float(idx);
        return contrast_lut[idx] + (contrast_lut[idx + 1] - contrast_lut[idx]) * frac;
    }

    float apply_brightness_lut(float x) const {
        if (x <= 0.f) return 0.f;
        if (x >= 1.f) return std::pow(x, brightness_exp);
        const float pos = x * 4096.f;
        const int idx = std::min(int(pos), 4095);
        const float frac = pos - float(idx);
        return brightness_lut[idx] + (brightness_lut[idx + 1] - brightness_lut[idx]) * frac;
    }

    void apply(float c[3], float u, float v) const {
        if (!enabled)
            return;
        float graded[3];
        for (int k = 0; k < 3; k++) graded[k] = c[k] * wb_gain[k];
        // Bring any gain overflow back under one before contrast, so the curve
        // works on a bounded signal and keeps its gradient.
        if (wb_lift)
            roll_highlights(graded, .9f);
        for (int k = 0; k < 3; k++) {
            if (has_contrast)
                graded[k] = apply_contrast_lut(graded[k]);
            if (has_brightness)
                graded[k] = apply_brightness_lut(graded[k]);
        }
        for (int k = 0; k < 3; k++) c[k] = graded[k];
        if (has_sh) {
            const float pos = sat(tonepos(luma(c))), ws = (1 - pos) * (1 - pos), wh = pos * pos;
            const float wh_lift = highlights > 0 ? smooth(.45f, .95f, pos) : 0.f;
            const float pos2 = pos * pos;
            const float hi_taper = highlights < 0 ? (1.f - .22f * pos2 * pos2) : 1.f;
            for (int k = 0; k < 3; k++) {
                if (shadows > 0) {
                    // Black-anchored shadow lift: pure black (0) stays 0 instead of turning
                    // milky grey, while shadow detail opens up with preserved saturation.
                    const float cp = std::max(0.f, c[k]);
                    const float anchor = cp / (cp + .055f);
                    c[k] += shadows * .30f * ws * anchor * std::max(0.f, 1 - cp);
                } else if (shadows < 0) {
                    // Multiplicative shadow deepening: avoids hard-clipping dark cloth/foliage to 0.
                    c[k] *= 1.f + shadows * .55f * ws;
                }
                c[k] += highlights > 0
                            ? highlights * .78f * wh_lift * std::max(0.f, 1 - c[k])
                            : highlights * .26f * wh * c[k] * hi_taper;
            }
        }
        if (has_bw) {
            for (int k = 0; k < 3; k++)
                c[k] = (c[k] - black) * inv_bw_span;
        }
        if (has_tone2) {
            const float l = luma(c);
            if (!has_balance) {
                for (int k = 0; k < 3; k++)
                    c[k] = l + (c[k] - l) * saturation;
            } else {
                const float pos = sat(tonepos(l));
                const float ws = (1 - pos) * (1 - pos), wh = pos * pos;
                const float wm = std::max(1 - ws - wh, 0.f);
                const float mul = 1 + lum[0] + lum[1] * ws + lum[2] * wm + lum[3] * wh;
                for (int k = 0; k < 3; k++) {
                    c[k] = l + (c[k] - l) * saturation;
                    c[k] += balance[0][k] + balance[1][k] * ws + balance[2][k] * wm +
                            balance[3][k] * wh;
                    c[k] *= mul;
                }
                if (mul > 1.f)
                    roll_highlights(c, .9f);
            }
            limit_chroma(c);
            if (tone_lift)
                roll_highlights(c, .9f);
        }
        if (hsl) {
            for (int k = 0; k < 3; k++)
                c[k] = sat(c[k]);
            float mx = std::max({c[0], c[1], c[2]}), mn = std::min({c[0], c[1], c[2]}),
                  delta = mx - mn;
            if (delta > 1e-6f) {
                float hue = (mx == c[0]   ? std::fmod((c[1] - c[2]) / delta + 6, 6)
                             : mx == c[1] ? (c[2] - c[0]) / delta + 2
                                          : (c[0] - c[1]) / delta + 4) *
                            60;
                float light = (mx + mn) * .5f,
                      s = delta / std::max(1 - std::fabs(2 * light - 1), .0001f), dh = 0, ds = 0,
                      dl = 0;
                const float centres[] = {0, 30, 60, 120, 180, 240, 285, 330};
                for (int i = 0; i < 8; i++) {
                    float d = std::fabs(hue - centres[i]);
                    d = std::min(d, 360 - d);
                    float weight = std::max(0.f, 1 - d / 50);
                    weight *= weight;
                    dh += hues[i] * weight * 35;
                    ds += sats[i] * weight;
                    dl += lights[i] * weight * .25f;
                }
                hue = std::fmod(hue + dh + 360, 360);
                s = sat(s * (1 + ds));
                light = sat(light + dl);
                float ch = (1 - std::fabs(2 * light - 1)) * s,
                      x = ch * (1 - std::fabs(std::fmod(hue / 60, 2) - 1)), m = light - ch * .5f;
                float q[3]{};
                int sector = int(hue / 60);
                switch (sector) {
                case 0:
                    q[0] = ch;
                    q[1] = x;
                    break;
                case 1:
                    q[0] = x;
                    q[1] = ch;
                    break;
                case 2:
                    q[1] = ch;
                    q[2] = x;
                    break;
                case 3:
                    q[1] = x;
                    q[2] = ch;
                    break;
                case 4:
                    q[0] = x;
                    q[2] = ch;
                    break;
                default:
                    q[0] = ch;
                    q[2] = x;
                }
                for (int k = 0; k < 3; k++)
                    c[k] = q[k] + m;
            }
        }
        if (curves) {
            for (int k = 0; k < 3; k++)
                c[k] = sat(c[k]);
            float y = luma(c), yy = yl.apply(y);
            for (int k = 0; k < 3; k++)
                c[k] = rgb.apply(sat(y > 1e-4f ? c[k] * yy / y : yy));
            c[0] = r.apply(c[0]);
            c[1] = g.apply(c[1]);
            c[2] = b.apply(c[2]);
        }
        if (vignette != 0) {
            const float dx = (u - .5f) * 2, dy = (v - .5f) * 2;
            const float r2 = dx * dx + dy * dy;
            if (r2 > vignette_lo2) {
                const float t = sat((std::sqrt(r2) - vignette_lo) * vignette_inv_span);
                const float f = t * t * (3 - 2 * t);
                const float scale = 1 + vignette * f * .9f;
                for (int k = 0; k < 3; k++)
                    c[k] *= scale;
                if (scale > 1.f)
                    roll_highlights(c, .9f);
            }
        }
    }
};

void rect(Image16 &im, int x, int y, int w, int h, const float c[3], float alpha = 1) {
    int x0 = std::max(x, 0), y0 = std::max(y, 0), x1 = std::min(int(im.width), x + w),
        y1 = std::min(int(im.height), y + h);
    for (int yy = y0; yy < y1; yy++)
        for (int xx = x0; xx < x1; xx++) {
            auto *p = &im.rgba[(size_t(yy) * im.width + xx) * 4];
            for (int k = 0; k < 3; k++)
                p[k] = quant(p[k] / 65535.f * (1 - alpha) + c[k] * alpha);
        }
}
uint64_t glyph(char c) {
    const char *letters = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-./ ";
    static const uint64_t bitmap[] = {
        0x0e11111f111111ULL, 0x1e11111e11111eULL, 0x0e11101010110eULL, 0x1e11111111111eULL,
        0x1f10101e10101fULL, 0x1f10101e101010ULL, 0x0e11101711110fULL, 0x1111111f111111ULL,
        0x0e04040404040eULL, 0x0702020212120cULL, 0x11121418141211ULL, 0x1010101010101fULL,
        0x111b1515111111ULL, 0x11191513111111ULL, 0x0e11111111110eULL, 0x1e11111e101010ULL,
        0x0e11111115120dULL, 0x1e11111e141211ULL, 0x0f10100e01011eULL, 0x1f040404040404ULL,
        0x1111111111110eULL, 0x11111111110a04ULL, 0x11111115151b11ULL, 0x11110a040a1111ULL,
        0x11110a04040404ULL, 0x1f01020408101fULL, 0x0e11131519110eULL, 0x040c040404040eULL,
        0x0e11010204081fULL, 0x1e01010e01011eULL, 0x02060a121f0202ULL, 0x1f10101e01011eULL,
        0x0e10101e11110eULL, 0x1f010204080808ULL, 0x0e11110e11110eULL, 0x0e11110f01010eULL,
        0x0000001f000000ULL, 0x00000000000c0cULL, 0x01010204081010ULL, 0};
    char upper = char(std::toupper(static_cast<unsigned char>(c)));
    const char *p = std::strchr(letters, upper);
    return p ? bitmap[p - letters] : 0;
}
void text(Image16 &im, const std::string &value, int x, int y, int size, const float c[3],
          float opacity) {
    for (char ch : value) {
        uint64_t bits = glyph(ch);
        for (int row = 0; row < 7; row++) {
            int mask = int((bits >> ((6 - row) * 8)) & 31);
            for (int col = 0; col < 5; col++)
                if (mask & (1 << (4 - col)))
                    rect(im, x + col * size, y + row * size, size, size, c, opacity);
        }
        x += 6 * size;
    }
}
// ---- 日期背（quartz date）---------------------------------------------------
// 真实日期背是一排 LED 段把日期曝光到底片上，光在乳剂里散射，所以数字边缘是软
// 的、周围有一圈同色的晕。字形也不是字体，是七段数码管（廉价机型用点阵）。
// Upright date-back segments in glyph coordinates (up from the baseline).
struct SegRect {
    float x0, up, w, hh;
};

constexpr float kDateStroke = .12f;
constexpr float kDateDigitWidth = .54f;
constexpr float kDateTracking = .23f;

float date_advance(char ch) {
    if (ch >= '0' && ch <= '9') return kDateDigitWidth + kDateTracking;
    if (ch == '\'') return .34f;
    if (ch == '.' || ch == ',') return .40f;
    return .55f;
}

void add_seven_seg(const std::string &value, float h, float penX, std::vector<SegRect> &out) {
    static const char *kSeg[10] = {"abcdef", "bc", "abged", "abgcd", "fgbc",
                                   "afgcd", "afgedc", "abc", "abcdefg", "abcdfg"};
    const float w = kDateDigitWidth * h, th = kDateStroke * h, gap = .035f * h;
    float x = penX;
    auto box = [&](float bx, float up, float bw, float bh) {
        out.push_back(SegRect{bx, up, bw, bh});
    };
    for (char ch : value) {
        if (ch == '\'') {
            box(x, .68f * h, th, .25f * h);
        } else if (ch == '.' || ch == ',') {
            box(x, 0, th, th);
        } else if (ch == '1') {
            const float middle = x + (w - th) * .5f;
            box(middle, 0, th, .5f * h - gap * .5f);
            box(middle, .5f * h + gap * .5f, th, .5f * h - gap * .5f);
        } else if (ch >= '0' && ch <= '9') {
            const char *segments = kSeg[ch - '0'];
            const float upper = .5f * (h + th);
            const float upperEnd = std::strchr(segments, 'a') ? h - th * .5f - gap : h;
            const float lower = std::strchr(segments, 'd') ? th * .5f + gap : 0;
            const float lowerLength = .5f * (h - th) - lower;
            for (const char *seg = segments; *seg; ++seg) {
                switch (*seg) {
                    case 'a': box(x + th * .5f, h - th, w - th, th); break;
                    case 'g': box(x + th * .5f, .5f * (h - th), w - th, th); break;
                    case 'd': box(x + th * .5f, 0, w - th, th); break;
                    case 'f': box(x, upper, th, upperEnd - upper); break;
                    case 'b': box(x + w - th, upper, th, upperEnd - upper); break;
                    case 'e': box(x, lower, th, lowerLength); break;
                    case 'c': box(x + w - th, lower, th, lowerLength); break;
                    default: break;
                }
            }
        }
        x += date_advance(ch) * h;
    }
}

float seven_seg_width(const std::string &value, float h) {
    float x = 0;
    for (char ch : value) x += date_advance(ch) * h;
    return std::max(0.f, x - kDateTracking * h);
}

// Intersect the segment rectangle with its four diagonal end cuts.
float date_segment_distance(float x, float y, const SegRect &s) {
    const float dx = std::fabs(x - (s.x0 + s.w * .5f)) - s.w * .5f;
    const float dy = std::fabs(y - (s.up + s.hh * .5f)) - s.hh * .5f;
    const float chamfer = std::min(s.w, s.hh) * .36f;
    return std::max({dx, dy, (dx + dy + chamfer) * .70710678f});
}

/**
 * 单方向盒式模糊，前缀和实现：每行只扫两遍，代价与半径无关。
 * 边缘按「窗口截断后取平均」处理，和原来的 count 归一一致。
 */
// In-place horizontal sliding-window box blur: double accumulators, single-row scratch per chunk.
void box_blur_h_inplace_f32(float *buf, uint32_t w, uint32_t h, int r, int ch) {
    if (r <= 0 || w <= 1 || h == 0 || ch <= 0 || ch > 4) return;
    const size_t row_floats = size_t(w) * size_t(ch);
    auto blur_rows = [&](uint32_t y0, uint32_t y1) {
        std::vector<float> row_in(row_floats);
        for (uint32_t y = y0; y < y1; ++y) {
            float *dst = buf + size_t(y) * row_floats;
            std::memcpy(row_in.data(), dst, row_floats * sizeof(float));
            double acc[4] = {0.0, 0.0, 0.0, 0.0};
            const uint32_t init_end = std::min<uint32_t>(w - 1, uint32_t(r));
            for (uint32_t x = 0; x <= init_end; ++x) {
                const float *p = row_in.data() + size_t(x) * size_t(ch);
                for (int c = 0; c < ch; ++c) acc[c] += p[c];
            }
            for (uint32_t x = 0; x < w; ++x) {
                const int lo = std::max(0, int(x) - r);
                const int hi = std::min(int(w) - 1, int(x) + r);
                const double inv = 1.0 / double(hi - lo + 1);
                float *out_p = dst + size_t(x) * size_t(ch);
                for (int c = 0; c < ch; ++c) out_p[c] = float(acc[c] * inv);
                const int add_x = int(x) + 1 + r;
                if (add_x < int(w)) {
                    const float *ap = row_in.data() + size_t(add_x) * size_t(ch);
                    for (int c = 0; c < ch; ++c) acc[c] += ap[c];
                }
                const int sub_x = int(x) - r;
                if (sub_x >= 0) {
                    const float *sp = row_in.data() + size_t(sub_x) * size_t(ch);
                    for (int c = 0; c < ch; ++c) acc[c] -= sp[c];
                }
            }
        }
    };
    if (uint64_t(w) * h * uint64_t(ch) >= 2000000ull && h >= 64) {
        PersistentWorkerPool::instance().run(h, 16u, blur_rows);
    } else {
        blur_rows(0, h);
    }
}

// Cache-friendly in-place vertical sliding-window box blur: processes disjoint 128-column tiles
// strictly row-by-row so memory accesses stay L1-resident with zero full-image temp buffer.
void box_blur_v_inplace_f32(float *buf, uint32_t w, uint32_t h, int r, int ch) {
    if (r <= 0 || w == 0 || h <= 1 || ch <= 0 || ch > 4) return;
    constexpr uint32_t kTileCols = 128u;
    const uint32_t num_tiles = (w + kTileCols - 1u) / kTileCols;
    const size_t row_floats = size_t(w) * size_t(ch);
    auto blur_tiles = [&](uint32_t t0, uint32_t t1) {
        double acc[kTileCols * 4];
        std::vector<float> ring;
        for (uint32_t t = t0; t < t1; ++t) {
            const uint32_t x0 = t * kTileCols;
            const uint32_t tw = std::min(kTileCols, w - x0);
            const size_t tile_floats = size_t(tw) * size_t(ch);
            const size_t x0_off = size_t(x0) * size_t(ch);
            std::fill_n(acc, tile_floats, 0.0);

            if (uint32_t(r) >= h) {
                for (uint32_t y = 0; y < h; ++y) {
                    const float *src = buf + size_t(y) * row_floats + x0_off;
                    for (size_t i = 0; i < tile_floats; ++i) acc[i] += src[i];
                }
                const double inv = 1.0 / double(h);
                for (uint32_t y = 0; y < h; ++y) {
                    float *dst = buf + size_t(y) * row_floats + x0_off;
                    for (size_t i = 0; i < tile_floats; ++i) dst[i] = float(acc[i] * inv);
                }
                continue;
            }

            const uint32_t ring_rows = uint32_t(r) + 1u;
            const size_t ring_need = size_t(ring_rows) * tile_floats;
            if (ring.size() < ring_need) ring.resize(ring_need);

            const uint32_t init_end = std::min<uint32_t>(h - 1u, uint32_t(r));
            for (uint32_t y = 0; y <= init_end; ++y) {
                const float *src = buf + size_t(y) * row_floats + x0_off;
                for (size_t i = 0; i < tile_floats; ++i) acc[i] += src[i];
            }
            for (uint32_t y = 0; y < h; ++y) {
                const int lo = std::max(0, int(y) - r);
                const int hi = std::min(int(h) - 1, int(y) + r);
                const double inv = 1.0 / double(hi - lo + 1);
                float *row = buf + size_t(y) * row_floats + x0_off;
                float *slot = ring.data() + size_t(y % ring_rows) * tile_floats;
                std::memcpy(slot, row, tile_floats * sizeof(float));
                for (size_t i = 0; i < tile_floats; ++i) row[i] = float(acc[i] * inv);
                const int add_y = int(y) + 1 + r;
                if (add_y < int(h)) {
                    const float *ap = buf + size_t(add_y) * row_floats + x0_off;
                    for (size_t i = 0; i < tile_floats; ++i) acc[i] += ap[i];
                }
                const int sub_y = int(y) - r;
                if (sub_y >= 0) {
                    const float *sp = ring.data() + size_t(uint32_t(sub_y) % ring_rows) * tile_floats;
                    for (size_t i = 0; i < tile_floats; ++i) acc[i] -= sp[i];
                }
            }
        }
    };
    if (uint64_t(w) * h * uint64_t(ch) >= 2000000ull && num_tiles >= 4) {
        PersistentWorkerPool::instance().run(num_tiles, 1u, blur_tiles);
    } else {
        blur_tiles(0, num_tiles);
    }
}

/**
 * 可分离盒式模糊。passes 次同半径的盒式模糊 ≈ 高斯：一次是平顶、在 r 处
 * 硬切；两次是三角，三次已经很像高斯。光晕要的是后者——尾巴一路淡出去，
 * 而不是在某个半径上突然收住。
 */
void blur(std::vector<float> &v, int w, int h, int r, int passes = 1) {
    if (r < 1) return;
    for (int pass = 0; pass < passes; pass++) {
        box_blur_h_inplace_f32(v.data(), w, h, r, 1);
        box_blur_v_inplace_f32(v.data(), w, h, r, 1);
    }
}

void approx_gaussian_f32(std::vector<float> &buf, uint32_t w, uint32_t h, int ch, float sigma) {
    if (sigma < 0.35f) return;
    // 3-pass box blur approximates Gaussian with variance 3*(2r+1)^2/12 ~ sigma^2.
    const int r = std::max(1, int(std::lround(std::sqrt(sigma * sigma * 4.f / 3.f + 0.25f) - 0.5f)));
    for (int pass = 0; pass < 3; ++pass) {
        box_blur_h_inplace_f32(buf.data(), w, h, r, ch);
        box_blur_v_inplace_f32(buf.data(), w, h, r, ch);
    }
}

struct SpatialOptics {
    std::string soft_filter;        // "" | "none" | "black_mist" | "white_mist" | "glimmer" | "bloom"
    int soft_grade = 1;             // 0..4 => 1/8, 1/4, 1/2, 1, 2
    float texture = 0.f;            // -100..+100
    float sharpen = 0.f;            // 0..100
    float sharpen_radius = 1.f;     // 0.5..3.0 px (at 1200px ref)
    float sharpen_mask = 20.f;      // 0..100

    explicit SpatialOptics(const spk::Json &j) {
        soft_filter = j.at("soft_filter").as_string();
        if (soft_filter == "none") soft_filter.clear();
        soft_grade = std::clamp(int(j.at("soft_filter_grade").as_int(1)), 0, 4);
        if (j.at("grade_enabled").as_bool(true)) {
            texture = num(j, "grade_texture", 0.f, -100.f, 100.f);
            sharpen = num(j, "grade_sharpen", 0.f, 0.f, 100.f);
            sharpen_radius = num(j, "grade_sharpen_radius", 1.f, 0.5f, 3.0f);
            sharpen_mask = num(j, "grade_sharpen_mask", 20.f, 0.f, 100.f);
        }
    }

    bool soft_active() const {
        return soft_filter == "black_mist" || soft_filter == "white_mist" ||
               soft_filter == "glimmer" || soft_filter == "bloom";
    }
    bool detail_active() const { return std::fabs(texture) > 0.01f || sharpen > 0.01f; }
    bool active() const { return soft_active() || detail_active(); }
};

void apply_soft_filter(Image16 &out, uint32_t left, uint32_t top, uint32_t w, uint32_t h,
                       const std::string &kind, int grade_idx) {
    if (w < 8 || h < 8) return;
    static constexpr float kGradeMul[5] = {0.22f, 0.36f, 0.54f, 0.76f, 1.00f};
    const float strength = kGradeMul[std::clamp(grade_idx, 0, 4)];
    const uint32_t long_edge = std::max(w, h);
    const uint32_t kMaxGrid = 420;
    const uint32_t gw = long_edge > kMaxGrid
        ? std::max<uint32_t>(16, uint32_t(std::lround(double(w) * kMaxGrid / long_edge))) : w;
    const uint32_t gh = long_edge > kMaxGrid
        ? std::max<uint32_t>(16, uint32_t(std::lround(double(h) * kMaxGrid / long_edge))) : h;

    const auto &lut = silver_edr_lut();
    constexpr float inv65535 = 1.f / 65535.f;
    const bool is_black = (kind == "black_mist");
    const bool is_white = (kind == "white_mist");
    const bool is_glimmer = (kind == "glimmer");

    std::vector<float> glow(size_t(gw) * gh * 3, 0.f);
    for_each_row(gh, gw, [&](uint32_t gy) {
        const uint32_t sy = std::min(h - 1, uint32_t((gy + 0.5f) * float(h) / float(gh)));
        const uint16_t *srow = &out.rgba[(size_t(top + sy) * out.width + left) * 4];
        float *drow = &glow[size_t(gy) * gw * 3];
        for (uint32_t gx = 0; gx < gw; ++gx) {
            const uint32_t sx = std::min(w - 1, uint32_t((gx + 0.5f) * float(w) / float(gw)));
            const uint16_t *p = srow + size_t(sx) * 4;
            const float lr = lut.to_lin(p[0] * inv65535);
            const float lg = lut.to_lin(p[1] * inv65535);
            const float lb = lut.to_lin(p[2] * inv65535);
            const float lum = lr * 0.2126f + lg * 0.7152f + lb * 0.0722f;
            float w_hi = 1.f;
            if (is_black) {
                w_hi = smooth(0.18f, 0.72f, lum);
            } else if (is_glimmer) {
                w_hi = smooth(0.32f, 0.85f, lum);
            } else if (!is_white) {  // bloom
                w_hi = smooth(0.12f, 0.65f, lum);
            } else {  // white_mist: all tones veil + extra highlights
                w_hi = 0.28f + 0.72f * smooth(0.08f, 0.70f, lum);
            }
            drow[size_t(gx) * 3 + 0] = lr * w_hi;
            drow[size_t(gx) * 3 + 1] = lg * w_hi;
            drow[size_t(gx) * 3 + 2] = lb * w_hi;
        }
    });

    const float base_sigma = is_glimmer ? 0.022f : (is_white ? 0.044f : (is_black ? 0.032f : 0.048f));
    const float sigma = std::max(1.5f, base_sigma * float(std::max(gw, gh)) * (0.75f + 0.55f * strength));
    approx_gaussian_f32(glow, gw, gh, 3, sigma);

    const float mix_gain = is_white ? (0.42f * strength)
                         : is_black ? (0.58f * strength)
                         : is_glimmer ? (0.52f * strength)
                                      : (0.72f * strength);
    const float white_veil = is_white ? (0.028f * strength) : 0.f;
    const float warm_r = is_glimmer ? 1.06f : 1.0f;
    const float warm_b = is_glimmer ? 0.94f : 1.0f;

    for_each_row(h, w, [&](uint32_t y) {
        const float gy = std::clamp((y + 0.5f) * float(gh) / float(h) - 0.5f, 0.f, float(gh - 1));
        const uint32_t y0 = uint32_t(gy), y1 = std::min(y0 + 1, gh - 1);
        const float fy = gy - float(y0);
        const float *gr0 = &glow[size_t(y0) * gw * 3];
        const float *gr1 = &glow[size_t(y1) * gw * 3];
        uint16_t *dst = &out.rgba[(size_t(top + y) * out.width + left) * 4];
        for (uint32_t x = 0; x < w; ++x, dst += 4) {
            const float gx = std::clamp((x + 0.5f) * float(gw) / float(w) - 0.5f, 0.f, float(gw - 1));
            const uint32_t x0 = uint32_t(gx), x1 = std::min(x0 + 1, gw - 1);
            const float fx = gx - float(x0);
            float g[3];
            for (int c = 0; c < 3; ++c) {
                const float topv = gr0[size_t(x0) * 3 + c] * (1.f - fx) + gr0[size_t(x1) * 3 + c] * fx;
                const float botv = gr1[size_t(x0) * 3 + c] * (1.f - fx) + gr1[size_t(x1) * 3 + c] * fx;
                g[c] = topv * (1.f - fy) + botv * fy;
            }
            float lr = lut.to_lin(dst[0] * inv65535);
            float lg = lut.to_lin(dst[1] * inv65535);
            float lb = lut.to_lin(dst[2] * inv65535);
            // Filmic screen-like blend preserves shadow density on Black Mist & avoids hard highlight clip.
            const float ar = g[0] * mix_gain * warm_r + white_veil;
            const float ag = g[1] * mix_gain + white_veil;
            const float ab = g[2] * mix_gain * warm_b + white_veil;
            lr = lr + ar * (1.f - 0.72f * sat(lr));
            lg = lg + ag * (1.f - 0.72f * sat(lg));
            lb = lb + ab * (1.f - 0.72f * sat(lb));
            dst[0] = quant(lut.to_srgb(lr));
            dst[1] = quant(lut.to_srgb(lg));
            dst[2] = quant(lut.to_srgb(lb));
        }
    });
}

void apply_detail_sharpen(Image16 &out, uint32_t left, uint32_t top, uint32_t w, uint32_t h,
                          float texture, float sharpen, float radius, float mask_pct) {
    if (w < 4 || h < 4) return;
    constexpr float inv65535 = 1.f / 65535.f;
    const size_t n = size_t(w) * h;
    std::vector<float> luma_buf(n);
    for_each_row(h, w, [&](uint32_t y) {
        const uint16_t *row = &out.rgba[(size_t(top + y) * out.width + left) * 4];
        float *lrow = &luma_buf[size_t(y) * w];
        for (uint32_t x = 0; x < w; ++x, row += 4) {
            lrow[x] = (row[0] * 0.2126f + row[1] * 0.7152f + row[2] * 0.0722f) * inv65535;
        }
    });

    const float scale = std::clamp(float(std::max(w, h)) / 1200.f, 0.5f, 4.0f);
    std::vector<float> blur_fine;
    std::vector<float> blur_med;
    const bool do_sharpen = sharpen > 0.01f;
    const bool do_texture = std::fabs(texture) > 0.01f;

    if (do_sharpen) {
        blur_fine = luma_buf;
        approx_gaussian_f32(blur_fine, w, h, 1, std::max(0.45f, radius * scale));
    }
    if (do_texture) {
        blur_med = luma_buf;
        approx_gaussian_f32(blur_med, w, h, 1, std::max(1.2f, 2.8f * scale));
    }

    const float sh_gain = (sharpen / 100.f) * 1.45f;
    const float tx_gain = (texture / 100.f) * 0.55f;
    const float mask_thresh = (mask_pct / 100.f) * 0.11f;

    for_each_row(h, w, [&](uint32_t y) {
        uint16_t *row = &out.rgba[(size_t(top + y) * out.width + left) * 4];
        const uint32_t ym = y > 0 ? y - 1 : 0;
        const uint32_t yp = y + 1 < h ? y + 1 : h - 1;
        for (uint32_t x = 0; x < w; ++x, row += 4) {
            const size_t idx = size_t(y) * w + x;
            const float Y = luma_buf[idx];
            float dY = 0.f;
            if (do_texture) {
                const float diff = Y - blur_med[idx];
                // Shoulder protection prevents harsh clipping on bright highlights.
                const float prot = 4.f * Y * (1.f - Y);
                dY += diff * tx_gain * (0.35f + 0.65f * prot);
            }
            if (do_sharpen) {
                float edge_w = 1.f;
                if (mask_thresh > 0.001f) {
                    const uint32_t xm = x > 0 ? x - 1 : 0;
                    const uint32_t xp = x + 1 < w ? x + 1 : w - 1;
                    const float gx = luma_buf[size_t(y) * w + xp] - luma_buf[size_t(y) * w + xm];
                    const float gy = luma_buf[size_t(yp) * w + x] - luma_buf[size_t(ym) * w + x];
                    const float grad = std::hypot(gx, gy);
                    edge_w = smooth(mask_thresh * 0.45f, mask_thresh, grad);
                }
                dY += (Y - blur_fine[idx]) * sh_gain * edge_w;
            }
            if (std::fabs(dY) < 1e-6f) continue;
            const float r = row[0] * inv65535;
            const float g = row[1] * inv65535;
            const float b = row[2] * inv65535;
            row[0] = quant(r + dY);
            row[1] = quant(g + dY);
            row[2] = quant(b + dY);
        }
    });
}

struct DateCoverage {
    int ox = 0, oy = 0, w = 0, h = 0;
    std::vector<uint8_t> weight;

    uint8_t sample(int x, int y) const {
        if (weight.empty() || x < ox || y < oy || x >= ox + w || y >= oy + h) return 0;
        return weight[size_t(y - oy) * w + size_t(x - ox)];
    }
};

void date(Image16 &im, const spk::Json &j, int ix, int iy, int iw, int ih,
          DateCoverage *coverage = nullptr) {
    if (!j.at("date_enabled").as_bool())
        return;
    std::string value = j.at("date_text").as_string();
    if (value.empty())
        return;
    const std::string curly = "’";
    for (size_t pos = value.find(curly); pos != std::string::npos; pos = value.find(curly, pos + 1))
        value.replace(pos, curly.size(), 1, '\'');
    value = value.substr(0, 24);
    int size =
        std::max(1, int(std::lround(std::min(iw, ih) * .004f * num(j, "date_size", 1, .5, 3))));
    int inset = std::max(4, int(std::min(iw, ih) * .035f));
    if (iw <= 2 * inset) return;
    float h = 7.f * size;
    float w = seven_seg_width(value, h);
    float avail = float(iw - 2 * inset);
    if (w > avail && w > 1) {
        h *= avail / w;
        w = seven_seg_width(value, h);
    }
    std::string corner = j.at("date_corner").as_string();
    float left = corner.find("left") != std::string::npos;
    float top = corner.find("top") != std::string::npos;
    float x0 = left ? ix + inset : ix + iw - inset - w;
    float baseline = top ? iy + inset + h : iy + ih - inset;

    std::vector<SegRect> segs;
    add_seven_seg(value, h, x0, segs);
    if (segs.empty()) return;

    const bool white_date = j.at("date_color").as_string() == "white";
    // Incandescent LED filament core + 3-stage optical emulsion halation (orange -> crimson red).
    const float c_core[3] = {1.f, white_date ? .96f : .56f, white_date ? .90f : .22f};
    const float c_near[3] = {1.f, white_date ? .93f : .34f, white_date ? .84f : .08f};
    const float c_mid[3]  = {1.f, white_date ? .88f : .20f, white_date ? .76f : .04f};
    const float c_far[3]  = {white_date ? .98f : .96f, white_date ? .82f : .12f,
                             white_date ? .68f : .02f};
    const float strength = num(j, "date_intensity", 1, .1, 2) * .8f;

    // 掩膜：以水印为中心留出远晕余量。最外层 0.62h 做两次盒式模糊，支持域约 1.24h，
    // 缓冲留足 1.45h 保证尾巴一路平滑衰减到零、不出现矩形切边。
    int pad = std::max(8, int(std::ceil(h * 1.45f)));
    int mw = int(std::ceil(w)) + pad * 2 + 3, mh = int(h) + pad * 2 + 3;
    int ox = int(std::floor(x0)) - pad, oy = int(std::floor(baseline - h)) - pad;
    std::vector<float> mask(size_t(mw) * mh, 0.f);

    // Continuous coverage preserves cut ends at export size and anti-aliases the preview.
    for (const SegRect &s : segs) {
        int px0 = std::max(0, int(std::floor(s.x0)) - ox - 1);
        int px1 = std::min(mw - 1, int(std::ceil(s.x0 + s.w)) - ox + 1);
        int py0 = std::max(0, int(std::floor(baseline - s.up - s.hh)) - oy - 1);
        int py1 = std::min(mh - 1, int(std::ceil(baseline - s.up)) - oy + 1);
        for (int py = py0; py <= py1; py++) {
            float iy = float(py + oy) + .5f, up = baseline - iy;
            for (int px = px0; px <= px1; px++) {
                float d = date_segment_distance(float(px + ox) + .5f, up, s);
                float cover = std::clamp(.5f - d, 0.f, 1.f);
                if (cover <= 0.f) continue;
                float &cell = mask[size_t(py) * mw + px];
                cell = std::min(1.f, cell + cover);
            }
        }
    }
    // Only soften the core when the output has enough pixels to keep segment gaps.
    if (kDateStroke * h >= 5.f) blur(mask, mw, mh, 1);

    // 三层乳剂散射 PSF（方案 B · 经典石英日期背）：近晕贴笔画、中晕红橙过渡、远晕宽幅铺开。
    std::vector<float> near_glow = mask;
    blur(near_glow, mw, mh, std::max(1, int(h * .13f)), 2);
    for (float &value : near_glow) value *= 1.45f;
    std::vector<float> mid_glow = mask;
    blur(mid_glow, mw, mh, std::max(2, int(h * .30f)), 2);
    for (float &value : mid_glow) value *= 1.40f;
    std::vector<float> far_glow = mask;
    blur(far_glow, mw, mh, std::max(4, int(h * .62f)), 2);
    for (float &value : far_glow) value *= 1.15f;

    constexpr float kHaloCap = .78f;
    constexpr float inv65535 = 1.f / 65535.f;
    const float core_strength = std::min(1.f, strength * 1.12f);
    if (coverage) {
        coverage->ox = ox;
        coverage->oy = oy;
        coverage->w = mw;
        coverage->h = mh;
        coverage->weight.assign(size_t(mw) * mh, 0);
    }
    for (int py = 0; py < mh; py++) {
        int y = oy + py;
        if (y < 0 || y >= int(im.height)) continue;
        for (int px = 0; px < mw; px++) {
            int x = ox + px;
            if (x < 0 || x >= int(im.width)) continue;
            const size_t i = size_t(py) * mw + px;
            const float core = mask[i];
            const float gn = near_glow[i], gm = mid_glow[i], gf = far_glow[i];
            const float g_raw = gn + gm + gf;
            if (core <= .001f && g_raw <= .002f) continue;
            // Smooth exponential shoulder keeps outer halation luminous without flat-clipping.
            const float halo_e = g_raw > 1e-6f
                ? kHaloCap * (1.f - std::exp(-(g_raw * strength) / kHaloCap)) : 0.f;
            const float inv_g = g_raw > 1e-6f ? 1.f / g_raw : 0.f;
            const float core_a = std::min(1.f, core * core_strength);
            if (coverage) {
                coverage->weight[i] =
                    uint8_t(std::lround(std::clamp(std::max(core, halo_e), 0.f, 1.f) * 255.f));
            }
            auto *p = &im.rgba[(size_t(y) * im.width + x) * 4];
            for (int k = 0; k < 3; k++) {
                const float halo_c = (gn * c_near[k] + gm * c_mid[k] + gf * c_far[k]) * inv_g;
                const float bg = p[k] * inv65535;
                // Screen blend for emitted emulsion halation, then crisp LED filament core on top.
                const float lit = 1.f - (1.f - bg) * (1.f - halo_c * halo_e);
                p[k] = quant(lit * (1.f - core_a) + c_core[k] * core_a);
            }
        }
    }
}
void paper_caption(Image16 &im, const FrameLayout &f, const spk::Json &j, uint32_t ih) {
    if (f.style == "instant") {
        std::string caption = j.at("edge_caption").as_string();
        if (!caption.empty()) {
            int size = std::max(1, int(f.top) / 13);
            float gray[3] = {.22f, .22f, .22f};
            text(im, caption.substr(0, 42), int(f.left), int(f.top + ih + f.bottom / 2), size,
                 gray, 1);
        }
    }
}
} // namespace

Geometry::Geometry(const spk::Json &j, uint32_t sw, uint32_t sh) : source_w(sw), source_h(sh) {
    x = num(j, "geo_x", 0, 0, .999);
    y = num(j, "geo_y", 0, 0, .999);
    w = num(j, "geo_w", 1, .001, 1);
    h = num(j, "geo_h", 1, .001, 1);
    uint32_t left = std::min(sw - 1, uint32_t(std::lround(x * sw))),
             top = std::min(sh - 1, uint32_t(std::lround(y * sh)));
    uint32_t right = std::clamp(uint32_t(std::lround(std::min(1., x + w) * sw)), left + 1, sw),
             bottom = std::clamp(uint32_t(std::lround(std::min(1., y + h) * sh)), top + 1, sh);
    x = double(left);
    y = double(top);
    crop_w = right - left;
    crop_h = bottom - top;
    angle = num(j, "geo_angle", 0, -45, 45) * pi / 180;
    cos_a = std::cos(angle);
    sin_a = std::sin(angle);
    turns = ((j.at("geo_turns").as_int() % 4) + 4) % 4;
    flip_h = j.at("geo_flip_h").as_bool();
    flip_v = j.at("geo_flip_v").as_bool();
    out_w = turns % 2 ? crop_h : crop_w;
    out_h = turns % 2 ? crop_w : crop_h;
    const double abs_cos = std::fabs(cos_a), abs_sin = std::fabs(sin_a);
    fit = std::max(abs_cos + abs_sin * double(crop_h) / crop_w,
                   abs_cos + abs_sin * double(crop_w) / crop_h);
}
void Geometry::sample(uint32_t ox, uint32_t oy, double &sx, double &sy) const {
    double u = (ox + .5) / out_w, v = (oy + .5) / out_h;
    if (flip_h)
        u = 1 - u;
    if (flip_v)
        v = 1 - v;
    double a = u, b = v;
    if (turns == 1) {
        a = v;
        b = 1 - u;
    } else if (turns == 2) {
        a = 1 - u;
        b = 1 - v;
    } else if (turns == 3) {
        a = 1 - v;
        b = u;
    }
    double dx = (a - .5) * crop_w / fit, dy = (b - .5) * crop_h / fit;
    sx = x + crop_w * .5 + cos_a * dx + sin_a * dy - .5;
    sy = y + crop_h * .5 - sin_a * dx + cos_a * dy - .5;
}
namespace {
struct CompositeImage {
    std::string path;
    int64_t mtime = 0;
    uint64_t file_size = 0;
    uint32_t w = 0, h = 0;
    std::unique_ptr<stbi_uc, decltype(&stbi_image_free)> rgb{nullptr, stbi_image_free};
};

std::shared_ptr<CompositeImage> load_composite_cached(const std::string &path) {
    if (path.empty()) return {};
    std::error_code ec;
    const auto fsize = std::filesystem::file_size(path, ec);
    if (ec || fsize == 0) return {};
    const auto mtime = std::filesystem::last_write_time(path, ec).time_since_epoch().count();
    if (ec) return {};
    static std::mutex cache_mu;
    static std::shared_ptr<CompositeImage> cached;
    {
        std::lock_guard<std::mutex> lk(cache_mu);
        if (cached && cached->path == path && cached->mtime == int64_t(mtime)
            && cached->file_size == uint64_t(fsize)) {
            return cached;
        }
    }
    int w = 0, h = 0, ch = 0;
    auto img = std::make_shared<CompositeImage>();
    img->rgb.reset(stbi_load(path.c_str(), &w, &h, &ch, 3));
    if (!img->rgb || w <= 0 || h <= 0) return {};
    img->path = path;
    img->mtime = int64_t(mtime);
    img->file_size = uint64_t(fsize);
    img->w = uint32_t(w);
    img->h = uint32_t(h);
    {
        std::lock_guard<std::mutex> lk(cache_mu);
        cached = img;
    }
    return img;
}

bool composite_active(const spk::Json &edits) {
    const std::string mode = edits.at("composite_mode").as_string();
    return mode == "half_frame";
}

void sample_rgb8_bilinear(const uint8_t *rgb, uint32_t sw, uint32_t sh,
                          float sx, float sy, float out_rgb[3]) {
    const float cx = std::clamp(sx, 0.f, float(sw - 1));
    const float cy = std::clamp(sy, 0.f, float(sh - 1));
    const uint32_t x0 = uint32_t(cx), y0 = uint32_t(cy);
    const uint32_t x1 = std::min(x0 + 1, sw - 1), y1 = std::min(y0 + 1, sh - 1);
    const float fx = cx - float(x0), fy = cy - float(y0);
    const uint8_t *p00 = rgb + (size_t(y0) * sw + x0) * 3;
    const uint8_t *p10 = rgb + (size_t(y0) * sw + x1) * 3;
    const uint8_t *p01 = rgb + (size_t(y1) * sw + x0) * 3;
    const uint8_t *p11 = rgb + (size_t(y1) * sw + x1) * 3;
    const float w00 = (1.f - fx) * (1.f - fy);
    const float w10 = fx * (1.f - fy);
    const float w01 = (1.f - fx) * fy;
    const float w11 = fx * fy;
    constexpr float inv255 = 1.f / 255.f;
    for (int k = 0; k < 3; ++k) {
        out_rgb[k] = (w00 * p00[k] + w10 * p10[k] + w01 * p01[k] + w11 * p11[k]) * inv255;
    }
}

void apply_composite(Image16 &out, uint32_t left, uint32_t top, uint32_t w, uint32_t h,
                     const spk::Json &edits) {
    if (!composite_active(edits) || w < 16 || h < 16) return;
    const std::string second_path = edits.at("composite_second_path").as_string();
    auto second = load_composite_cached(second_path);
    if (!second_path.empty() && !second) throw std::runtime_error("Cannot read half-frame photo");
    const auto &lut = silver_edr_lut();

    const bool swap_sides = edits.at("half_frame_swap").as_bool(false);
    const std::string div_style = edits.at("half_frame_divider").as_string();
    const float ev_l = num(edits, "half_frame_ev_a", 0.f, -2.f, 2.f);
    const float ev_r = num(edits, "half_frame_ev_b", 0.f, -2.f, 2.f);
    const float gain_l = std::pow(2.f, ev_l);
    const float gain_r = std::pow(2.f, ev_r);

    const uint32_t div_w = (div_style == "none") ? 0u : std::max<uint32_t>(2u, uint32_t(std::lround(w * 0.024)));
    const uint32_t slot_w = (w > div_w + 4) ? (w - div_w) / 2u : w / 2u;
    const uint32_t right_x0 = slot_w + div_w;
    const uint32_t right_w = w - right_x0;
    const uint16_t div_val = (div_style == "white") ? uint16_t(62258) : uint16_t(4200);

    auto draw_slot = [&](uint32_t dx0, uint32_t dw, bool use_primary, float gain) {
        if (dw == 0) return;
        const float slot_aspect = float(dw) / float(h);
        const bool has_b = !use_primary && second && second->w > 0 && second->h > 0;
        const uint32_t sw = use_primary ? w : (has_b ? second->w : 0);
        const uint32_t sh = use_primary ? h : (has_b ? second->h : 0);
        float crop_x0 = 0.f, crop_y0 = 0.f, crop_w = float(sw), crop_h = float(sh);
        if (sw > 0 && sh > 0) {
            const float src_aspect = float(sw) / float(sh);
            if (src_aspect > slot_aspect) {
                crop_w = float(sh) * slot_aspect;
                crop_x0 = (float(sw) - crop_w) * 0.5f;
            } else {
                crop_h = float(sw) / slot_aspect;
                crop_y0 = (float(sh) - crop_h) * 0.5f;
            }
        }
        for_each_row(h, dw * 4, [&](uint32_t y) {
            uint16_t *dst_row = &out.rgba[(size_t(top + y) * out.width + left + dx0) * 4];
            const float fy = (float(y) + 0.5f) / float(h);
            // A fills the entire height. Move its centre crop towards the outside
            // in overlap-safe order, avoiding another full 16-bit frame (192 MB at 24 MP).
            const uint16_t *src = dst_row - size_t(dx0) * 4;
            for (uint32_t i = 0; i < dw; ++i) {
                const uint32_t x = use_primary && dx0 ? dw - 1 - i : i;
                const float fx = (float(x) + 0.5f) / float(dw);
                float c[3];
                if (use_primary) {
                    const uint16_t *pixel = src + size_t(x + (w - dw) / 2) * 4;
                    for (int k = 0; k < 3; ++k)
                        c[k] = (w - dw) % 2 ? (pixel[k] + pixel[4 + k]) / 131070.f
                                           : pixel[k] / 65535.f;
                } else if (has_b) {
                    sample_rgb8_bilinear(second->rgb.get(), second->w, second->h,
                                         crop_x0 + fx * crop_w - 0.5f,
                                         crop_y0 + fy * crop_h - 0.5f, c);
                } else {
                    // Refined darkroom unexposed half-frame slot placeholder until frame 2 is picked.
                    const float min_dim = float(std::min(dw, h));
                    const float px = float(x) + 0.5f;
                    const float py = float(y) + 0.5f;
                    const float fdw = float(dw), fh = float(h);
                    // Gentle radial vignette over dark film base + micro 45-deg unexposed hatch
                    const float vx = (fx - 0.5f) * 2.f, vy = (fy - 0.5f) * 2.f;
                    const float vig = std::clamp(1.f - 0.22f * (vx * vx + vy * vy), 0.72f, 1.f);
                    const float base = 0.078f + 0.026f * vig;
                    const float diag = std::fmod(px + py, std::max(10.f, min_dim * 0.048f));
                    const float hatch = (diag < std::max(1.2f, min_dim * 0.005f)) ? 0.011f : 0.f;
                    float r = base + hatch;
                    float g = (base + hatch) * 1.01f;
                    float b = (base + hatch) * 1.06f;

                    // Dashed inner viewfinder frame + 4 warm vermilion corner brackets
                    const float inset = std::max(6.f, min_dim * 0.068f);
                    const float thick = std::max(1.2f, min_dim * 0.0055f);
                    const float corner_arm = std::max(12.f, min_dim * 0.095f);
                    const float dash_period = std::max(10.f, min_dim * 0.048f);
                    const bool in_x = (px >= inset && px <= fdw - inset);
                    const bool in_y = (py >= inset && py <= fh - inset);
                    const bool on_h_edge = in_x && (std::fabs(py - inset) < thick || std::fabs(py - (fh - inset)) < thick);
                    const bool on_v_edge = in_y && (std::fabs(px - inset) < thick || std::fabs(px - (fdw - inset)) < thick);
                    const bool near_corner_x = (px <= inset + corner_arm || px >= fdw - inset - corner_arm);
                    const bool near_corner_y = (py <= inset + corner_arm || py >= fh - inset - corner_arm);
                    if ((on_h_edge && near_corner_x) || (on_v_edge && near_corner_y)) {
                        r = 0.62f; g = 0.22f; b = 0.15f;
                    } else if ((on_h_edge && std::fmod(px, dash_period) < dash_period * 0.52f)
                               || (on_v_edge && std::fmod(py, dash_period) < dash_period * 0.52f)) {
                        r = 0.23f; g = 0.24f; b = 0.27f;
                    }

                    // Centered circular optical '+' emblem (shifted slightly up so guide pill sits cleanly below)
                    const float ecx = fdw * 0.5f;
                    const float ecy = fh * 0.43f;
                    const float erad = std::max(16.f, min_dim * 0.135f);
                    const float edx = px - ecx, edy = py - ecy;
                    const float edist = std::sqrt(edx * edx + edy * edy);
                    const float ring_w = std::max(1.5f, erad * 0.075f);
                    if (edist < erad + ring_w * 0.5f) {
                        if (edist >= erad - ring_w * 0.5f) {
                            // Crisp warm vermilion optical ring
                            r = 0.851f; g = 0.28f; b = 0.17f;
                        } else {
                            // Dark matte inner disc
                            r = 0.125f; g = 0.132f; b = 0.155f;
                            const float arm = erad * 0.42f;
                            const float stroke = std::max(1.5f, erad * 0.085f);
                            if ((std::fabs(edx) < stroke && std::fabs(edy) < arm)
                                || (std::fabs(edy) < stroke && std::fabs(edx) < arm)) {
                                r = 0.93f; g = 0.91f; b = 0.87f;
                            }
                        }
                    } else if (edist < erad * 1.45f) {
                        // Subtle outer warm halo around the emblem
                        const float glow = (1.f - (edist - erad) / (erad * 0.45f));
                        const float g2 = glow * glow * 0.11f;
                        r = std::min(1.f, r + g2 * 0.88f);
                        g = std::min(1.f, g + g2 * 0.26f);
                        b = std::min(1.f, b + g2 * 0.14f);
                    }
                    c[0] = r; c[1] = g; c[2] = b;
                }
                if (std::fabs(gain - 1.f) > 1e-3f && (use_primary || has_b)) {
                    for (int k = 0; k < 3; ++k) {
                        const float lin = lut.to_lin(std::clamp(c[k], 0.f, 1.f)) * gain;
                        c[k] = lut.to_srgb(std::clamp(lin, 0.f, 1.f));
                    }
                }
                dst_row[x * 4 + 0] = quant(c[0]);
                dst_row[x * 4 + 1] = quant(c[1]);
                dst_row[x * 4 + 2] = quant(c[2]);
                dst_row[x * 4 + 3] = 65535;
            }
        });
    };

    if (swap_sides) draw_slot(right_x0, right_w, true, gain_r);
    else draw_slot(0, slot_w, true, gain_l);
    if (div_w > 0) {
        for (uint32_t y = 0; y < h; ++y) {
            uint16_t *dst_row = &out.rgba[(size_t(top + y) * out.width + left + slot_w) * 4];
            for (uint32_t x = 0; x < div_w; ++x) {
                dst_row[x * 4 + 0] = div_val;
                dst_row[x * 4 + 1] = div_val;
                dst_row[x * 4 + 2] = div_val;
                dst_row[x * 4 + 3] = 65535;
            }
        }
    }
    if (swap_sides) draw_slot(0, slot_w, false, gain_l);
    else draw_slot(right_x0, right_w, false, gain_r);
}

bool identity_geometry(const Geometry &geo) {
    return geo.x == 0 && geo.y == 0 && geo.crop_w == geo.source_w && geo.crop_h == geo.source_h &&
           geo.out_w == geo.source_w && geo.out_h == geo.source_h && geo.angle == 0 &&
           geo.turns == 0 && !geo.flip_h && !geo.flip_v;
}
bool date_active(const spk::Json &edits) {
    return edits.at("date_enabled").as_bool() && !edits.at("date_text").as_string().empty();
}
bool identity_non_geometry(const spk::Json &edits, const Grade &grade, bool frame_identity,
                           const LightLeak &leak, const SeasonalOverlay &seasonal,
                           const SpatialOptics &spatial, const FoliageGateMap *foliage_gate) {
    const bool silver_edr = edits.at("silver_highlight_edr").as_bool() && film_strength_ratio(edits) > 0.f;
    const bool guard = !silver_edr && foliage_gate && foliage_gate->active();
    return !silver_edr && !guard && grade.identity() && frame_identity
        && !composite_active(edits) && !date_active(edits) && !leak.active()
        && !seasonal.active() && !spatial.active();
}
}  // namespace

float film_strength_ratio(const spk::Json &edits) {
    return num(edits, "film_strength", 100.f, 0.f, 100.f) / 100.f;
}

bool is_identity_edits(const spk::Json &edits, const FoliageGateMap *foliage_gate) {
    const float strength = film_strength_ratio(edits);
    if (strength > 0.f && strength < 1.f) return false;
    const float gx = num(edits, "geo_x", 0, 0, .999);
    const float gy = num(edits, "geo_y", 0, 0, .999);
    const float gw = num(edits, "geo_w", 1, .001, 1);
    const float gh = num(edits, "geo_h", 1, .001, 1);
    const float ga = num(edits, "geo_angle", 0, -45, 45);
    const int turns = ((edits.at("geo_turns").as_int() % 4) + 4) % 4;
    if (gx != 0.f || gy != 0.f || gw < 1.f || gh < 1.f || ga != 0.f || turns != 0 ||
        edits.at("geo_flip_h").as_bool() || edits.at("geo_flip_v").as_bool()) {
        return false;
    }
    const std::string &edge_style = edits.at("edge_style").as_string();
    const bool frame_identity = edge_style.empty() || edge_style == "none";
    Grade grade(edits);
    LightLeak leak(edits);
    SeasonalOverlay seasonal(edits);
    SpatialOptics spatial(edits);
    return identity_non_geometry(edits, grade, frame_identity, leak, seasonal, spatial, foliage_gate);
}

template <typename ReadLinear>
static FoliageGateMap build_gate(uint32_t width, uint32_t height, const ReadLinear &read_linear) {
    FoliageGateMap map;
    constexpr uint32_t kMaxGateEdge = 2048;
    const uint32_t long_edge = std::max(width, height);
    uint32_t gw = width, gh = height;
    if (long_edge > kMaxGateEdge) {
        const double scale = double(kMaxGateEdge) / double(long_edge);
        gw = std::max<uint32_t>(1, uint32_t(std::lround(width * scale)));
        gh = std::max<uint32_t>(1, uint32_t(std::lround(height * scale)));
    }
    map.width = gw;
    map.height = gh;
    map.data.assign(size_t(gw) * gh * 2, 0);
    const bool exact = (gw == width && gh == height);
    std::atomic<bool> found{false};
    for_each_row(gh, gw * 4, [&](uint32_t gy) {
        const uint32_t sy = exact ? gy : std::min(height - 1, uint32_t((gy + .5) * double(height) / double(gh)));
        uint8_t *dst_row = &map.data[size_t(gy) * gw * 2];
        bool row_has_green = false;
        for (uint32_t gx = 0; gx < gw; ++gx) {
            const uint32_t sx = exact ? gx : std::min(width - 1, uint32_t((gx + .5) * double(width) / double(gw)));
            float r, g, b;
            read_linear(sx, sy, r, g, b);
            float L_s, a_s, b_s;
            linear_srgb_to_oklab(r, g, b, L_s, a_s, b_s);
            const float c_s = std::hypot(a_s, b_s);
            if (c_s <= .018f) continue;
            float h_s = std::atan2(b_s, a_s) * (180.f / pi);
            if (h_s < 0.f) h_s += 360.f;
            if (h_s <= kFoliageHueMin || h_s >= kFoliageHueMin + kFoliageHueSpan) continue;
            const float w_hue = smooth(102.f, 114.f, h_s) * (1.f - smooth(152.f, 172.f, h_s));
            const float w_src = w_hue * smooth(.018f, .055f, c_s);
            const int gq = int(std::lround(sat(w_src) * 255.f));
            if (gq <= 0) continue;
            const int hq = int(std::lround(sat((h_s - kFoliageHueMin) / kFoliageHueSpan) * 255.f));
            dst_row[size_t(gx) * 2] = uint8_t(gq);
            dst_row[size_t(gx) * 2 + 1] = uint8_t(hq);
            row_has_green = true;
        }
        if (row_has_green) found.store(true, std::memory_order_relaxed);
    });
    map.has_green = found.load(std::memory_order_relaxed);
    if (!map.has_green) map.clear();
    return map;
}

FoliageGateMap build_foliage_gate(const float *rgb, uint32_t width, uint32_t height,
                                  bool linear_prophoto) {
    if (!rgb || !width || !height) return {};
    const auto &lut = silver_edr_lut();
    return build_gate(width, height, [&](uint32_t x, uint32_t y, float &r, float &g, float &b) {
        const float *p = rgb + (size_t(y) * width + x) * 3;
        if (linear_prophoto) {
            // Exact SpektraLab ProPhoto RGB -> linear sRGB matrix (Bradford D50 -> D65).
            const float pr = p[0], pg = p[1], pb = p[2];
            r = std::max(0.f,  2.03649172f * pr - 0.73759065f * pg - 0.29925987f * pb);
            g = std::max(0.f, -0.22571798f * pr + 1.22317653f * pg + 0.00272522f * pb);
            b = std::max(0.f, -0.01054513f * pr - 0.13487985f * pg + 1.14521015f * pb);
        } else {
            r = lut.to_lin(p[0]);
            g = lut.to_lin(p[1]);
            b = lut.to_lin(p[2]);
        }
    });
}

FoliageGateMap build_foliage_gate_srgb16(const uint16_t *rgba, uint32_t width, uint32_t height,
                                         uint32_t stride) {
    if (!rgba || !width || !height || stride < width) return {};
    const auto &lut = silver_edr_lut();
    return build_gate(width, height, [&](uint32_t x, uint32_t y, float &r, float &g, float &b) {
        const uint16_t *p = rgba + (size_t(y) * stride + x) * 4;
        constexpr float inv65535 = 1.f / 65535.f;
        r = lut.to_lin(p[0] * inv65535);
        g = lut.to_lin(p[1] * inv65535);
        b = lut.to_lin(p[2] * inv65535);
    });
}

void parallel_for(uint32_t count, uint32_t chunk,
                  const std::function<void(uint32_t, uint32_t)> &fn) {
    PersistentWorkerPool::instance().run(count, chunk, fn);
}

static void analyze_photo(PreviewAnalysis &analysis, const Image16 &image,
                          uint32_t left, uint32_t top, uint32_t width, uint32_t height) {
    auto &data = analysis.data;
    std::fill(data.begin(), data.end(), 0);
    data[0] = int32_t(left);
    data[1] = int32_t(top);
    data[2] = int32_t(width);
    data[3] = int32_t(height);
    for (uint32_t y = 0; y < height; ++y) {
        const auto *pixel = image.rgba.data() + (size_t(y + top) * image.width + left) * 4;
        for (uint32_t x = 0; x < width; ++x, pixel += 4)
            for (size_t c = 0; c < 3; ++c)
                ++data[PreviewAnalysis::bin_offset + PreviewAnalysis::bin_count * c
                       + (uint32_t(pixel[c]) + 128) / 257];
    }
}

static inline void sample_srgb16(const uint16_t *pixels, uint32_t w, uint32_t h,
                                 uint32_t stride, double x, double y, float c[3]) {
    x = std::clamp(x, 0., double(w - 1));
    y = std::clamp(y, 0., double(h - 1));
    const uint32_t x0 = uint32_t(x), y0 = uint32_t(y);
    const auto *p00 = pixels + (size_t(y0) * stride + x0) * 4;
    const float fx = float(x - x0), fy = float(y - y0);
    if (fx == 0.f && fy == 0.f) {
        for (int k = 0; k < 3; ++k) c[k] = p00[k] / 65535.f;
        return;
    }
    const auto *p10 = x0 + 1 < w ? p00 + 4 : p00;
    const auto *p01 = y0 + 1 < h ? p00 + size_t(stride) * 4 : p00;
    const auto *p11 = x0 + 1 < w ? p01 + 4 : p01;
    for (int k = 0; k < 3; ++k) {
        float a = p00[k] * (1 - fx) + p10[k] * fx;
        float b = p01[k] * (1 - fx) + p11[k] * fx;
        c[k] = (a * (1 - fy) + b * fy) / 65535.f;
    }
}

static Image16 apply_edits_impl(const uint16_t *pixels, uint32_t w, uint32_t h, uint32_t stride,
                                const spk::Json &edits, bool transparent_frame,
                                const FoliageGateMap *foliage_gate, const std::string &resources,
                                PreviewAnalysis *analysis, bool analysis_only,
                                DateCoverage *date_cov, const Image16 *original) {
    const float strength = film_strength_ratio(edits);
    const bool blend = original && strength < 1.f;
    if (blend && (!original->width || !original->height ||
                  original->rgba.size() < size_t(original->width) * original->height * 4))
        throw std::runtime_error("Missing original for film strength");
    if (!w || !h || !pixels)
        throw std::runtime_error("No rendered pixels");
    Geometry geo(edits, w, h);
    Grade grade(edits);
    FrameLayout f(geo.out_w, geo.out_h, edits);
    LightLeak leak(edits);
    SeasonalOverlay seasonal(edits);
    SpatialOptics spatial(edits);
    const bool silver_edr = edits.at("silver_highlight_edr").as_bool() && film_strength_ratio(edits) > 0.f;
    const bool guard = !silver_edr && foliage_gate && foliage_gate->active();
    if (uint64_t(f.width) * f.height > 300000000ull)
        throw std::runtime_error("Edited output exceeds 300 megapixels");
    // Keep this predicate in sync with every visual key consumed below. A new overlay or
    // crop field must make identity() false, otherwise the fast path would silently skip it.
    if (!blend && identity_geometry(geo) &&
        identity_non_geometry(edits, grade, f.identity(), leak, seasonal, spatial, foliage_gate)) {
        Image16 out;
        out.width = w;
        out.height = h;
        out.rgba.resize(size_t(w) * h * 4);
        const size_t row_pixels = size_t(w) * 4;
        for_each_row(h, w, [&](uint32_t y) {
            auto *row = &out.rgba[size_t(y) * row_pixels];
            std::memcpy(row, pixels + size_t(y) * stride * 4,
                        row_pixels * sizeof(uint16_t));
            // The slow path always writes opaque output; preserve that for editBitmap inputs
            // that may still carry an alpha channel.
            for (uint32_t x = 0; x < w; x++) row[size_t(x) * 4 + 3] = 65535;
        });
        if (analysis) analyze_photo(*analysis, out, 0, 0, w, h);
        return out;
    }
    Image16 out;
    out.width = f.width;
    out.height = f.height;
    out.rgba.resize(size_t(f.width) * f.height * 4);
    float base[3] = {.008f, .008f, .008f};
    if (f.style == "clean_white" || f.style == "instant")
        base[0] = base[1] = base[2] = .96f;
    else if (f.style == "film_card_white") {
        base[0] = 248.f / 255.f;
        base[1] = 247.f / 255.f;
        base[2] = 244.f / 255.f;
    } else if (f.style == "film_card_black") {
        base[0] = 15.f / 255.f;
        base[1] = 15.f / 255.f;
        base[2] = 18.f / 255.f;
    }
    const uint16_t base_q[4] = {quant(base[0]), quant(base[1]), quant(base[2]), 65535};
    auto fill_span = [&](uint32_t y, uint32_t x_begin, uint32_t x_end) {
        auto *row = &out.rgba[(size_t(y) * out.width + x_begin) * 4];
        for (uint32_t x = x_begin; x < x_end; ++x, row += 4) {
            row[0] = base_q[0];
            row[1] = base_q[1];
            row[2] = base_q[2];
            row[3] = 65535;
        }
    };
    if (!f.identity()) {
        const uint32_t middle_end = f.top + geo.out_h;
        const uint32_t right_begin = f.left + geo.out_w;
        auto fill_row = [&](uint32_t y) {
            if (y < f.top || y >= middle_end) {
                fill_span(y, 0, out.width);
            } else {
                if (f.left > 0) fill_span(y, 0, f.left);
                if (right_begin < out.width) fill_span(y, right_begin, out.width);
            }
        };
        if (uint64_t(out.width) * out.height >= 2000000ull) {
            for_each_row(out.height, out.width, fill_row);
        } else {
            for (uint32_t y = 0; y < out.height; ++y) fill_row(y);
        }
    }
    const bool id_geo = identity_geometry(geo);
    if (id_geo && !blend && !silver_edr && !guard && grade.identity()) {
        const size_t row_values = size_t(w) * 4;
        for_each_row(h, w, [&](uint32_t y) {
            auto *dst = &out.rgba[(size_t(y + f.top) * out.width + f.left) * 4];
            std::memcpy(dst, pixels + size_t(y) * stride * 4, row_values * sizeof(uint16_t));
            for (size_t i = 3; i < row_values; i += 4) dst[i] = 65535;
        });
    } else if (id_geo && !blend) {
        constexpr float inv65535 = 1.f / 65535.f;
        const float inv_w = 1.f / float(w), inv_h = 1.f / float(h);
        const bool grade_active = !grade.identity();
        const bool exact_gate = guard && foliage_gate->width == w && foliage_gate->height == h;
        const bool skip_non_green = !silver_edr && !grade_active && guard;
        for_each_row(h, w, [&](uint32_t y) {
            const float ny = (y + .5f) * inv_h;
            const auto *src = pixels + size_t(y) * stride * 4;
            auto *dst = &out.rgba[(size_t(y + f.top) * out.width + f.left) * 4];
            if (exact_gate) {
                const uint8_t *gate_row = &foliage_gate->data[size_t(y) * w * 2];
                for (uint32_t x = 0; x < w; ++x, src += 4, dst += 4) {
                    const uint8_t gq = gate_row[size_t(x) * 2];
                    if (skip_non_green && gq == 0) {
                        dst[0] = src[0];
                        dst[1] = src[1];
                        dst[2] = src[2];
                        dst[3] = 65535;
                        continue;
                    }
                    float c[3] = {src[0] * inv65535, src[1] * inv65535, src[2] * inv65535};
                    if (silver_edr) apply_silver_highlight_edr(c);
                    if (gq > 0) {
                        apply_foliage_guard_pixel(
                            c, gq * (1.f / 255.f),
                            kFoliageHueMin + gate_row[size_t(x) * 2 + 1] * (kFoliageHueSpan / 255.f));
                    }
                    if (grade_active) grade.apply(c, (x + .5f) * inv_w, ny);
                    dst[0] = quant(c[0]);
                    dst[1] = quant(c[1]);
                    dst[2] = quant(c[2]);
                    dst[3] = 65535;
                }
            } else if (guard) {
                const uint32_t gw = foliage_gate->width, gh = foliage_gate->height;
                const float gy = std::clamp(float((double(y) + .5) * double(gh) / double(h) - .5),
                                            0.f, float(gh - 1));
                const uint32_t y0 = uint32_t(gy);
                const uint32_t y1 = std::min(y0 + 1, gh - 1);
                const float fy = gy - float(y0);
                const float w0y = 1.f - fy;
                const uint8_t *grow0 = &foliage_gate->data[size_t(y0) * gw * 2];
                const uint8_t *grow1 = &foliage_gate->data[size_t(y1) * gw * 2];
                for (uint32_t x = 0; x < w; ++x, src += 4, dst += 4) {
                    const float gx = std::clamp(float((double(x) + .5) * double(gw) / double(w) - .5),
                                                0.f, float(gw - 1));
                    const uint32_t x0 = uint32_t(gx);
                    const uint32_t x1 = std::min(x0 + 1, gw - 1);
                    const float fx = gx - float(x0);
                    const float w00 = (1.f - fx) * w0y, w10 = fx * w0y;
                    const float w01 = (1.f - fx) * fy, w11 = fx * fy;
                    const uint8_t *p00 = grow0 + size_t(x0) * 2;
                    const uint8_t *p10 = grow0 + size_t(x1) * 2;
                    const uint8_t *p01 = grow1 + size_t(x0) * 2;
                    const uint8_t *p11 = grow1 + size_t(x1) * 2;
                    const float g00 = w00 * p00[0], g10 = w10 * p10[0];
                    const float g01 = w01 * p01[0], g11 = w11 * p11[0];
                    const float gsum = g00 + g10 + g01 + g11;
                    if (skip_non_green && gsum <= .5f) {
                        dst[0] = src[0];
                        dst[1] = src[1];
                        dst[2] = src[2];
                        dst[3] = 65535;
                        continue;
                    }
                    float c[3] = {src[0] * inv65535, src[1] * inv65535, src[2] * inv65535};
                    if (silver_edr) apply_silver_highlight_edr(c);
                    if (gsum > .5f) {
                        const float h_q =
                            (g00 * p00[1] + g10 * p10[1] + g01 * p01[1] + g11 * p11[1]) / gsum;
                        apply_foliage_guard_pixel(
                            c, gsum * (1.f / 255.f),
                            kFoliageHueMin + h_q * (kFoliageHueSpan / 255.f));
                    }
                    if (grade_active) grade.apply(c, (x + .5f) * inv_w, ny);
                    dst[0] = quant(c[0]);
                    dst[1] = quant(c[1]);
                    dst[2] = quant(c[2]);
                    dst[3] = 65535;
                }
            } else {
                for (uint32_t x = 0; x < w; ++x, src += 4, dst += 4) {
                    float c[3] = {src[0] * inv65535, src[1] * inv65535, src[2] * inv65535};
                    if (silver_edr) apply_silver_highlight_edr(c);
                    if (grade_active) grade.apply(c, (x + .5f) * inv_w, ny);
                    dst[0] = quant(c[0]);
                    dst[1] = quant(c[1]);
                    dst[2] = quant(c[2]);
                    dst[3] = 65535;
                }
            }
        });
    } else {
        const float inv_w = 1.f / float(geo.out_w), inv_h = 1.f / float(geo.out_h);
        for_each_row(geo.out_h, geo.out_w, [&](uint32_t y) {
            const float ny = (y + .5f) * inv_h;
            auto *dst = &out.rgba[(size_t(y + f.top) * out.width + f.left) * 4];
            for (uint32_t x = 0; x < geo.out_w; x++, dst += 4) {
                double sx = x, sy = y;
                if (!id_geo) geo.sample(x, y, sx, sy);
                sx = std::clamp(sx, 0., double(w - 1));
                sy = std::clamp(sy, 0., double(h - 1));
                float c[3];
                sample_srgb16(pixels, w, h, stride, sx, sy, c);
                if (silver_edr) apply_silver_highlight_edr(c);
                if (guard) {
                    float w_src, h_src;
                    if (sample_foliage_gate(*foliage_gate, sx, sy, w, h, w_src, h_src))
                        apply_foliage_guard_pixel(c, w_src, h_src);
                }
                // Blend the two aligned scans before user grading. Reuse the output pass
                // instead of allocating a second full-size intermediate for large exports.
                if (blend) {
                    float src[3];
                    const double ox = (sx + .5) * original->width / w - .5;
                    const double oy = (sy + .5) * original->height / h - .5;
                    sample_srgb16(original->rgba.data(), original->width, original->height,
                                  original->width, ox, oy, src);
                    for (int k = 0; k < 3; ++k)
                        c[k] = src[k] * (1.f - strength) + c[k] * strength;
                }
                grade.apply(c, (x + .5f) * inv_w, ny);
                dst[0] = quant(c[0]);
                dst[1] = quant(c[1]);
                dst[2] = quant(c[2]);
                dst[3] = 65535;
            }
        });
    }
    apply_composite(out, f.left, f.top, geo.out_w, geo.out_h, edits);
    if (spatial.active()) {
        if (spatial.soft_active()) {
            apply_soft_filter(out, f.left, f.top, geo.out_w, geo.out_h,
                              spatial.soft_filter, spatial.soft_grade);
        }
        if (spatial.detail_active()) {
            apply_detail_sharpen(out, f.left, f.top, geo.out_w, geo.out_h,
                                 spatial.texture, spatial.sharpen,
                                 spatial.sharpen_radius, spatial.sharpen_mask);
        }
    }
    if (seasonal.active()) seasonal.apply(out, f.left, f.top, geo.out_w, geo.out_h, resources);
    // When the caller only wants histogram statistics (opening the histogram panel), apply the
    // light leak strictly inside the photo frame in-place, analyze, and skip all border/date work.
    if (analysis && analysis_only) {
        if (leak.active()) leak.apply(out, f.left, f.top, geo.out_w, geo.out_h, false);
        analyze_photo(*analysis, out, f.left, f.top, geo.out_w, geo.out_h);
        return {};
    }
    // Physical film gates alter the very edge of the photo. Analyze before painting them,
    // applying the same light leak to the undecorated copy when both effects are active.
    const bool film_edge = f.film != FilmBorder::None;
    if (analysis && film_edge) {
        if (leak.active()) {
            auto bare = out;
            leak.apply(bare, f.left, f.top, geo.out_w, geo.out_h, false);
            analyze_photo(*analysis, bare, f.left, f.top, geo.out_w, geo.out_h);
        } else {
            analyze_photo(*analysis, out, f.left, f.top, geo.out_w, geo.out_h);
        }
    }
    if (film_edge) paint_film_base(out, f);
    // The leak exposes the acetate before the perforations and optical lettering are applied.
    leak.apply(out, f.left, f.top, geo.out_w, geo.out_h, f.acetate());
    if (analysis && !film_edge)
        analyze_photo(*analysis, out, f.left, f.top, geo.out_w, geo.out_h);
    paper_caption(out, f, edits, geo.out_h);
    date(out, edits, f.left, f.top, geo.out_w, geo.out_h, date_cov);
    if (f.film != FilmBorder::None) finish_film_border(out, f, edits, transparent_frame);
    if (f.film_card()) finish_film_card(out, f, edits, resources);
    return out;
}

Image16 apply_edits(const uint16_t *pixels, uint32_t w, uint32_t h, uint32_t stride,
                    const spk::Json &edits, bool transparent_frame,
                    const FoliageGateMap *foliage_gate, const std::string &resources,
                    PreviewAnalysis *analysis, bool analysis_only, const Image16 *original) {
    return apply_edits_impl(pixels, w, h, stride, edits, transparent_frame, foliage_gate,
                            resources, analysis, analysis_only, nullptr, original);
}

HdrExportResult apply_edits_hdr_gainmap(const uint16_t *src_sdr, const uint16_t *src_hdr,
                                        uint32_t w, uint32_t h, uint32_t stride,
                                        const spk::Json &edits, double ratio_max,
                                        bool transparent_frame, const FoliageGateMap *foliage_gate,
                                        const std::string &resources, bool synthetic_highlight,
                                        const Image16 *original) {
    if (!src_sdr || !w || !h)
        throw std::runtime_error("No rendered pixels");
    if (!(ratio_max > 1.0))
        throw std::runtime_error("Gain map ratio_max must exceed 1");
    // The original gain map no longer aligns after the two independent slot crops.
    // Use the same edited-luminance shoulder as for positive scans.
    if (composite_active(edits)) synthetic_highlight = true;
    DateCoverage date_cov;
    HdrExportResult result;
    result.sdr = apply_edits_impl(src_sdr, w, h, stride, edits, transparent_frame, foliage_gate,
                                  resources, nullptr, false, &date_cov, original);
    const uint32_t gw = (result.sdr.width + 3) / 4;
    const uint32_t gh = (result.sdr.height + 3) / 4;
    result.gain_width = gw;
    result.gain_height = gh;
    result.gain_gray8.assign(size_t(gw) * gh, 0);
    if (!src_hdr && !synthetic_highlight) return result;

    Geometry geo(edits, w, h);
    Grade grade(edits);
    FrameLayout f(geo.out_w, geo.out_h, edits);
    LightLeak leak(edits);
    SeasonalOverlay seasonal(edits);
    SpatialOptics spatial(edits);
    const bool id_geo = identity_geometry(geo);
    const bool silver_edr = edits.at("silver_highlight_edr").as_bool() && film_strength_ratio(edits) > 0.f;
    const bool guard = !silver_edr && foliage_gate && foliage_gate->active();
    const bool has_date = !date_cov.weight.empty();
    const float strength = original ? film_strength_ratio(edits) : 1.f;
    const bool sdr_photo_unchanged = strength == 1.f && id_geo && !silver_edr && !guard && grade.identity() &&
        !leak.active() && !seasonal.active() && !spatial.active() && !has_date && f.film == FilmBorder::None;
    const auto &lut = silver_edr_lut();
    const double inv_log = 1.0 / std::log(ratio_max);
    constexpr int kLogLutSize = 4096;
    const double ratio_span = ratio_max - 1.0;
    const double inv_ratio_span = double(kLogLutSize) / ratio_span;
    std::array<double, kLogLutSize + 1> log_lut{};
    for (int i = 0; i <= kLogLutSize; ++i) {
        log_lut[i] = std::log(1.0 + ratio_span * (double(i) / double(kLogLutSize))) * inv_log;
    }
    auto ratio_to_log_norm = [&](double r) {
        const double clamped = std::clamp(r, 1.0, ratio_max);
        const double pos = (clamped - 1.0) * inv_ratio_span;
        const int idx = std::min(int(pos), kLogLutSize - 1);
        const double frac = pos - double(idx);
        return log_lut[idx] + (log_lut[idx + 1] - log_lut[idx]) * frac;
    };

    constexpr float inv65535 = 1.f / 65535.f;
    const uint32_t photo_x0 = uint32_t(f.left);
    const uint32_t photo_y0 = uint32_t(f.top);
    const uint32_t photo_x1 = photo_x0 + geo.out_w;
    const uint32_t photo_y1 = photo_y0 + geo.out_h;
    const uint16_t min_dst_code = synthetic_highlight ? uint16_t(53040) : uint16_t(22887);

    for_each_row(gh, gw * 16, [&](uint32_t by) {
        const uint32_t y_base = by * 4;
        const uint32_t y_end = std::min(y_base + 4, result.sdr.height);
        if (y_end <= photo_y0 || y_base >= photo_y1) return;
        uint8_t *row = &result.gain_gray8[size_t(by) * gw];
        for (uint32_t bx = 0; bx < gw; ++bx) {
            const uint32_t x_base = bx * 4;
            const uint32_t x_end = std::min(x_base + 4, result.sdr.width);
            if (x_end <= photo_x0 || x_base >= photo_x1) continue;
            double sum = 0.0;
            int count = 0;
            for (uint32_t y = y_base; y < y_end; ++y) {
                const bool y_in = y >= photo_y0 && y < photo_y1;
                const uint16_t *dst_row = &result.sdr.rgba[size_t(y) * result.sdr.width * 4];
                for (uint32_t x = x_base; x < x_end; ++x) {
                    ++count;
                    if (!y_in || x < photo_x0 || x >= photo_x1) continue;
                    const uint16_t *dst = dst_row + size_t(x) * 4;
                    if (std::max({dst[0], dst[1], dst[2]}) <= min_dst_code) continue;
                    const float dr = lut.to_lin(dst[0] * inv65535);
                    const float dg = lut.to_lin(dst[1] * inv65535);
                    const float db = lut.to_lin(dst[2] * inv65535);
                    const float dst_y = dr * .2126f + dg * .7152f + db * .0722f;
                    const float dst_peak = std::max(dst_y, std::max({dr, dg, db}) * .5f);
                    float ratio = 1.f;
                    if (synthetic_highlight) {
                        // Positive and monochrome scans have no calibrated paper EDR.
                        // Evaluate the highlight shoulder on the edited SDR luminance so
                        // monochrome paper white (post silver_highlight_edr) lifts smoothly
                        // while darkened highlights, midtones, shadows and borders stay 1.0.
                        if (dst_y > .62f) {
                            ratio = 1.f + .95f * smooth(.62f, .98f, dst_y);
                        }
                    } else if (dst_peak > .10f) {
                        float s_y = 0.f, h_y = 0.f;
                        if (id_geo) {
                            const size_t idx = (size_t(y - photo_y0) * stride + (x - photo_x0)) * 4;
                            const auto *hp = src_hdr + idx;
                            h_y = (hp[0] * .2126f + hp[1] * .7152f + hp[2] * .0722f) *
                                  (inv65535 * 4.f);
                            if (h_y <= .0215f) continue;
                            if (sdr_photo_unchanged) {
                                s_y = dst_y;
                            } else {
                                const auto *sp = src_sdr + idx;
                                const float s_lin[3] = {
                                    lut.to_lin(sp[0] * inv65535),
                                    lut.to_lin(sp[1] * inv65535),
                                    lut.to_lin(sp[2] * inv65535),
                                };
                                s_y = luma(s_lin);
                            }
                        } else {
                            double sx, sy;
                            geo.sample(x - photo_x0, y - photo_y0, sx, sy);
                            sx = std::clamp(sx, 0., double(w - 1));
                            sy = std::clamp(sy, 0., double(h - 1));
                            const uint32_t x0 = uint32_t(sx), y0 = uint32_t(sy);
                            const uint32_t x1 = std::min(x0 + 1, w - 1), y1 = std::min(y0 + 1, h - 1);
                            const float fx = float(sx - x0), fy = float(sy - y0);
                            const auto *s00 = src_sdr + (size_t(y0) * stride + x0) * 4;
                            const auto *s10 = src_sdr + (size_t(y0) * stride + x1) * 4;
                            const auto *s01 = src_sdr + (size_t(y1) * stride + x0) * 4;
                            const auto *s11 = src_sdr + (size_t(y1) * stride + x1) * 4;
                            const auto *h00 = src_hdr + (size_t(y0) * stride + x0) * 4;
                            const auto *h10 = src_hdr + (size_t(y0) * stride + x1) * 4;
                            const auto *h01 = src_hdr + (size_t(y1) * stride + x0) * 4;
                            const auto *h11 = src_hdr + (size_t(y1) * stride + x1) * 4;
                            float s_lin[3], h_lin[3];
                            for (int k = 0; k < 3; ++k) {
                                const float sa = s00[k] * (1.f - fx) + s10[k] * fx;
                                const float sb = s01[k] * (1.f - fx) + s11[k] * fx;
                                const float ha = h00[k] * (1.f - fx) + h10[k] * fx;
                                const float hb = h01[k] * (1.f - fx) + h11[k] * fx;
                                s_lin[k] = lut.to_lin((sa * (1.f - fy) + sb * fy) * inv65535);
                                h_lin[k] = (ha * (1.f - fy) + hb * fy) * inv65535 * 4.f;
                            }
                            s_y = luma(s_lin);
                            h_y = luma(h_lin);
                        }
                        // Require highlight luminance above the shadow quantization floor and
                        // suppress ratio where user grading darkened the pixel.
                        if (s_y >= .02f && h_y > s_y + .002f) {
                            const float raw_ratio = std::clamp(h_y / s_y, 1.f, float(ratio_max));
                            const float grade_gate = smooth(.10f, .35f, dst_peak);
                            ratio = 1.f + (raw_ratio - 1.f) * grade_gate;
                        }
                    }
                    // At zero strength the original uses the synthetic highlight shoulder.
                    // Fade the print gain towards that same endpoint with the SDR image.
                    if (!synthetic_highlight && strength < 1.f) {
                        const float base = 1.f + .95f * smooth(.62f, .98f, dst_y);
                        ratio = base + (ratio - base) * strength;
                    }
                    if (ratio > 1.0001f && has_date) {
                        const uint8_t dw = date_cov.sample(int(x), int(y));
                        if (dw > 0) {
                            ratio = 1.f + (ratio - 1.f) * (1.f - dw * (1.f / 255.f));
                        }
                    }
                    if (ratio > 1.0001f) {
                        sum += ratio_to_log_norm(double(ratio));
                    }
                }
            }
            if (sum > 0.0 && count > 0) {
                row[bx] = uint8_t(std::lround(std::clamp(sum / count, 0.0, 1.0) * 255.0));
            }
        }
    });
    return result;
}

spk::Json output_dimensions(uint32_t w, uint32_t h, const spk::Json &edits) {
    Geometry geo(edits, w, h);
    FrameLayout frame(geo.out_w, geo.out_h, edits);
    spk::Json j = spk::Json::object();
    j.set("width", spk::Json(double(frame.width)));
    j.set("height", spk::Json(double(frame.height)));
    return j;
}
static spkhost::Exif extract_exif(const spk::Json &edits) {
    spkhost::Exif exif;
    exif.make = edits.at("source_make").as_string();
    exif.model = edits.at("source_model").as_string();
    exif.datetime_original = edits.at("source_datetime").as_string();
    exif.iso = edits.at("source_iso").as_double();
    exif.aperture = edits.at("source_aperture").as_double();
    exif.shutter_s = edits.at("source_shutter").as_double();
    exif.focal_mm = edits.at("source_focal_mm").as_double();
    const double equivalent = edits.at("source_focal_35mm").as_double();
    if (equivalent >= 1 && equivalent <= std::numeric_limits<uint16_t>::max())
        exif.focal_35mm = uint16_t(std::lround(equivalent));
    return exif;
}

namespace {
class Sha256 {
public:
    void update(const void *data, size_t len) {
        const auto *p = static_cast<const uint8_t *>(data);
        total_bits_ += uint64_t(len) * 8ull;
        if (buf_len_ > 0) {
            const size_t take = std::min(len, 64 - buf_len_);
            std::memcpy(buf_ + buf_len_, p, take);
            buf_len_ += take;
            p += take;
            len -= take;
            if (buf_len_ == 64) {
                compress(buf_);
                buf_len_ = 0;
            }
        }
        while (len >= 64) {
            compress(p);
            p += 64;
            len -= 64;
        }
        if (len > 0) {
            std::memcpy(buf_, p, len);
            buf_len_ = len;
        }
    }

    std::string hex() {
        buf_[buf_len_++] = 0x80;
        if (buf_len_ > 56) {
            std::memset(buf_ + buf_len_, 0, 64 - buf_len_);
            compress(buf_);
            buf_len_ = 0;
        }
        std::memset(buf_ + buf_len_, 0, 56 - buf_len_);
        for (int i = 0; i < 8; ++i)
            buf_[56 + i] = uint8_t(total_bits_ >> (56 - 8 * i));
        compress(buf_);
        static constexpr char kHex[] = "0123456789abcdef";
        std::string out(64, '0');
        for (int i = 0; i < 8; ++i) {
            const uint32_t w = state_[i];
            for (int n = 0; n < 8; ++n)
                out[size_t(i) * 8 + n] = kHex[(w >> (28 - 4 * n)) & 0xFu];
        }
        return out;
    }

private:
    static inline uint32_t rotr(uint32_t x, int n) { return (x >> n) | (x << (32 - n)); }

    void compress(const uint8_t block[64]) {
        static constexpr uint32_t kK[64] = {
            0x428a2f98u, 0x71374491u, 0xb5c0fbcfu, 0xe9b5dba5u, 0x3956c25bu, 0x59f111f1u, 0x923f82a4u, 0xab1c5ed5u,
            0xd807aa98u, 0x12835b01u, 0x243185beu, 0x550c7dc3u, 0x72be5d74u, 0x80deb1feu, 0x9bdc06a7u, 0xc19bf174u,
            0xe49b69c1u, 0xefbe4786u, 0x0fc19dc6u, 0x240ca1ccu, 0x2de92c6fu, 0x4a7484aau, 0x5cb0a9dcu, 0x76f988dau,
            0x983e5152u, 0xa831c66du, 0xb00327c8u, 0xbf597fc7u, 0xc6e00bf3u, 0xd5a79147u, 0x06ca6351u, 0x14292967u,
            0x27b70a85u, 0x2e1b2138u, 0x4d2c6dfcu, 0x53380d13u, 0x650a7354u, 0x766a0abbu, 0x81c2c92eu, 0x92722c85u,
            0xa2bfe8a1u, 0xa81a664bu, 0xc24b8b70u, 0xc76c51a3u, 0xd192e819u, 0xd6990624u, 0xf40e3585u, 0x106aa070u,
            0x19a4c116u, 0x1e376c08u, 0x2748774cu, 0x34b0bcb5u, 0x391c0cb3u, 0x4ed8aa4au, 0x5b9cca4fu, 0x682e6ff3u,
            0x748f82eeu, 0x78a5636fu, 0x84c87814u, 0x8cc70208u, 0x90befffau, 0xa4506cebu, 0xbef9a3f7u, 0xc67178f2u,
        };
        uint32_t w[64];
        for (int i = 0; i < 16; ++i) {
            const int j = i * 4;
            w[i] = (uint32_t(block[j]) << 24) | (uint32_t(block[j + 1]) << 16) |
                   (uint32_t(block[j + 2]) << 8) | uint32_t(block[j + 3]);
        }
        for (int i = 16; i < 64; ++i) {
            const uint32_t s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >> 3);
            const uint32_t s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16] + s0 + w[i - 7] + s1;
        }
        uint32_t a = state_[0], b = state_[1], c = state_[2], d = state_[3];
        uint32_t e = state_[4], f = state_[5], g = state_[6], h = state_[7];
        for (int i = 0; i < 64; ++i) {
            const uint32_t S1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
            const uint32_t ch = (e & f) ^ ((~e) & g);
            const uint32_t t1 = h + S1 + ch + kK[i] + w[i];
            const uint32_t S0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
            const uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
            const uint32_t t2 = S0 + maj;
            h = g; g = f; f = e; e = d + t1;
            d = c; c = b; b = a; a = t1 + t2;
        }
        state_[0] += a; state_[1] += b; state_[2] += c; state_[3] += d;
        state_[4] += e; state_[5] += f; state_[6] += g; state_[7] += h;
    }

    uint32_t state_[8] = {
        0x6a09e667u, 0xbb67ae85u, 0x3c6ef372u, 0xa54ff53au,
        0x510e527fu, 0x9b05688cu, 0x1f83d9abu, 0x5be0cd19u,
    };
    uint8_t buf_[64]{};
    size_t buf_len_ = 0;
    uint64_t total_bits_ = 0;
};

class BufferedSink {
public:
    BufferedSink(const std::filesystem::path &target, bool overwrite, bool hash = false)
        : target_(target), overwrite_(overwrite), is_path_(true), hash_enabled_(hash) {
        namespace fs = std::filesystem;
        std::error_code ec;
        if (!overwrite_ && fs::exists(target_, ec))
            throw std::runtime_error("destination exists: " + spkhost::path_utf8(target_));
        const fs::path dir = target_.has_parent_path() ? target_.parent_path() : fs::path(".");
        if (!fs::is_directory(dir, ec))
            throw std::runtime_error("destination folder does not exist: " + spkhost::path_utf8(dir));
        static std::atomic<unsigned> seq{0};
#ifdef _WIN32
        const int pid = 0;
#else
        const int pid = int(::getpid());
#endif
        partial_ = dir / spkhost::utf8_path("." + spkhost::path_utf8(target_.filename()) +
                                            ".partial-" + std::to_string(pid) + "-" +
                                            std::to_string(seq.fetch_add(1, std::memory_order_relaxed)));
        fp_ = spkhost::open_file(partial_, "wb");
        if (!fp_)
            throw std::runtime_error("cannot create " + spkhost::path_utf8(partial_));
        std::setvbuf(fp_, io_buf_.data(), _IOFBF, io_buf_.size());
    }

    BufferedSink(int fd, bool hash) : is_path_(false), hash_enabled_(hash) {
#ifdef _WIN32
        (void)fd;
        throw std::runtime_error("FD export is unsupported on Windows");
#else
        if (fd < 0) throw std::runtime_error("invalid output file descriptor");
        const int dup_fd = ::fcntl(fd, F_DUPFD_CLOEXEC, 0);
        const int owned = dup_fd >= 0 ? dup_fd : ::dup(fd);
        if (owned < 0) throw std::runtime_error("cannot duplicate output file descriptor");
        if (::lseek(owned, 0, SEEK_SET) == 0) (void)::ftruncate(owned, 0);
        fp_ = ::fdopen(owned, "wb");
        if (!fp_) {
            ::close(owned);
            throw std::runtime_error("cannot open output stream");
        }
        std::setvbuf(fp_, io_buf_.data(), _IOFBF, io_buf_.size());
#endif
    }

    BufferedSink(const BufferedSink &) = delete;
    BufferedSink &operator=(const BufferedSink &) = delete;
    ~BufferedSink() {
        if (fp_) std::fclose(fp_);
        if (is_path_ && !committed_) {
            std::error_code ec;
            std::filesystem::remove(partial_, ec);
        }
    }

    void write(const void *data, size_t n) {
        if (!n) return;
        if (hash_enabled_) sha_.update(data, n);
        bytes_written_ += uint64_t(n);
        if (std::fwrite(data, 1, n, fp_) != n)
            throw std::runtime_error(is_path_ ? ("write failed: " + spkhost::path_utf8(partial_))
                                              : "write failed");
    }
    void put_u8(uint8_t v) { write(&v, 1); }
    void put_be16(uint16_t v) {
        const uint8_t b[2] = {uint8_t(v >> 8), uint8_t(v)};
        write(b, 2);
    }
    void put_be32(uint32_t v) {
        const uint8_t b[4] = {uint8_t(v >> 24), uint8_t(v >> 16), uint8_t(v >> 8), uint8_t(v)};
        write(b, 4);
    }

    uint64_t bytes_written() const { return bytes_written_; }
    std::string sha256_hex() { return hash_enabled_ ? sha_.hex() : std::string(); }

    void commit() {
        if (committed_) return;
        bool ok = std::fflush(fp_) == 0;
        if (std::fclose(fp_) != 0) ok = false;
        fp_ = nullptr;
        if (!ok) {
            if (is_path_) {
                std::error_code ec;
                std::filesystem::remove(partial_, ec);
                throw std::runtime_error("write failed: " + spkhost::path_utf8(partial_));
            }
            throw std::runtime_error("write failed");
        }
        if (!is_path_) {
            committed_ = true;
            return;
        }
        std::error_code ec;
#ifndef _WIN32
        if (!overwrite_) {
            if (::link(partial_.c_str(), target_.c_str()) != 0) {
                if (errno == EEXIST) {
                    std::filesystem::remove(partial_, ec);
                    throw std::runtime_error("destination exists: " + spkhost::path_utf8(target_));
                }
                std::filesystem::rename(partial_, target_, ec);
                if (ec) {
                    std::filesystem::remove(partial_, ec);
                    throw std::runtime_error("rename into place failed: " + spkhost::path_utf8(target_));
                }
            } else {
                std::filesystem::remove(partial_, ec);
            }
            committed_ = true;
            return;
        }
#endif
        std::filesystem::rename(partial_, target_, ec);
        if (ec) {
            std::filesystem::remove(partial_, ec);
            throw std::runtime_error("rename into place failed: " + spkhost::path_utf8(target_));
        }
        committed_ = true;
    }

private:
    std::filesystem::path target_, partial_;
    bool overwrite_ = false, committed_ = false, is_path_ = true, hash_enabled_ = false;
    std::FILE *fp_ = nullptr;
    // Allocate before opening a file or truncating a caller-provided descriptor.
    std::vector<char> io_buf_ = std::vector<char>(256 * size_t(1024));
    Sha256 sha_;
    uint64_t bytes_written_ = 0;
};

class TiffIfdBuilder {
public:
    void ascii(uint16_t tag, const std::string &s) {
        if (s.empty()) return;
        std::vector<uint8_t> v(s.begin(), s.end());
        v.push_back(0);
        add(tag, 2, uint32_t(v.size()), v);
    }
    void shorts(uint16_t tag, const std::vector<uint16_t> &values) {
        std::vector<uint8_t> v;
        v.reserve(values.size() * 2);
        for (uint16_t x : values) {
            v.push_back(uint8_t(x));
            v.push_back(uint8_t(x >> 8));
        }
        add(tag, 3, uint32_t(values.size()), v);
    }
    void longs(uint16_t tag, const std::vector<uint32_t> &values) {
        std::vector<uint8_t> v;
        v.reserve(values.size() * 4);
        for (uint32_t x : values)
            for (int i = 0; i < 4; ++i) v.push_back(uint8_t(x >> (8 * i)));
        add(tag, 4, uint32_t(values.size()), v);
    }
    void rational(uint16_t tag, uint32_t n, uint32_t d) {
        std::vector<uint8_t> v;
        v.reserve(8);
        for (uint32_t x : {n, d})
            for (int i = 0; i < 4; ++i) v.push_back(uint8_t(x >> (8 * i)));
        add(tag, 5, 1, v);
    }
    void undefined(uint16_t tag, const std::vector<uint8_t> &bytes) {
        add(tag, 7, uint32_t(bytes.size()), bytes);
    }
    size_t placeholder(uint16_t tag, uint32_t count) {
        longs(tag, std::vector<uint32_t>(count, 0));
        return entries_.size() - 1;
    }
    void patch(size_t handle, const std::vector<uint32_t> &values) {
        auto &e = entries_[handle];
        e.data.clear();
        for (uint32_t x : values)
            for (int i = 0; i < 4; ++i) e.data.push_back(uint8_t(x >> (8 * i)));
    }
    size_t size() const {
        size_t n = 2 + entries_.size() * 12 + 4;
        for (const auto &e : entries_)
            if (e.data.size() > 4) n += e.data.size() + (e.data.size() & 1);
        return n;
    }
    std::vector<uint8_t> serialize(size_t at) {
        std::sort(entries_.begin(), entries_.end(),
                  [](const E &a, const E &b) { return a.tag < b.tag; });
        std::vector<uint8_t> out;
        auto u16 = [&](uint16_t v) {
            out.push_back(uint8_t(v));
            out.push_back(uint8_t(v >> 8));
        };
        auto u32 = [&](uint32_t v) {
            for (int i = 0; i < 4; ++i) out.push_back(uint8_t(v >> (8 * i)));
        };
        u16(uint16_t(entries_.size()));
        const size_t extra = at + 2 + entries_.size() * 12 + 4;
        std::vector<uint8_t> tail;
        for (const auto &e : entries_) {
            u16(e.tag);
            u16(e.type);
            u32(e.count);
            if (e.data.size() <= 4) {
                std::vector<uint8_t> v = e.data;
                v.resize(4, 0);
                out.insert(out.end(), v.begin(), v.end());
            } else {
                u32(uint32_t(extra + tail.size()));
                tail.insert(tail.end(), e.data.begin(), e.data.end());
                if (tail.size() & 1) tail.push_back(0);
            }
        }
        u32(0);
        out.insert(out.end(), tail.begin(), tail.end());
        return out;
    }

private:
    struct E {
        uint16_t tag, type;
        uint32_t count;
        std::vector<uint8_t> data;
    };
    void add(uint16_t tag, uint16_t type, uint32_t count, const std::vector<uint8_t> &data) {
        entries_.push_back({tag, type, count, data});
    }
    std::vector<E> entries_;
};

void tiff_rational(TiffIfdBuilder &ifd, uint16_t tag, double v, bool reciprocal_when_small) {
    if (!(v > 0.0) || !std::isfinite(v)) return;
    constexpr double kMaxU32 = double(std::numeric_limits<uint32_t>::max());
    if (reciprocal_when_small && v < 1.0) {
        const double denom = std::clamp(1.0 / v, 1.0, kMaxU32);
        ifd.rational(tag, 1u, uint32_t(std::llround(denom)));
    } else {
        const double numer = std::clamp(v * 100.0, 1.0, kMaxU32);
        ifd.rational(tag, uint32_t(std::llround(numer)), 100u);
    }
}

void write_tiff16_streaming(const uint16_t *rgba, uint32_t w, uint32_t h, uint32_t stride,
                            const std::vector<uint8_t> &icc, const spkhost::Exif &exif,
                            BufferedSink &writer) {
    const uint64_t row_bytes = uint64_t(w) * 3 * 2;
    const uint64_t image_bytes = row_bytes * h;
    if (image_bytes > 0xF0000000ull)
        throw std::runtime_error("image too large for a classic TIFF");
    const uint32_t rows_per_strip = uint32_t(
        std::max<uint64_t>(1, std::min<uint64_t>(h, (1u << 20) / std::max<uint64_t>(1, row_bytes))));
    const uint32_t strips = (h + rows_per_strip - 1) / rows_per_strip;
    std::vector<uint32_t> counts(strips);
    for (uint32_t s = 0; s < strips; ++s)
        counts[s] = uint32_t(row_bytes * std::min(rows_per_strip, h - s * rows_per_strip));

    TiffIfdBuilder ifd, exif_ifd;
    ifd.longs(256, {w});
    ifd.longs(257, {h});
    ifd.shorts(258, {16, 16, 16});
    ifd.shorts(259, {1});
    ifd.shorts(262, {2});
    const size_t offsets = ifd.placeholder(273, strips);
    ifd.shorts(274, {1});
    ifd.shorts(277, {3});
    ifd.longs(278, {rows_per_strip});
    ifd.longs(279, counts);
    ifd.rational(282, 72, 1);
    ifd.rational(283, 72, 1);
    ifd.shorts(284, {1});
    ifd.shorts(296, {2});
    ifd.ascii(271, exif.make);
    ifd.ascii(272, exif.model);
    ifd.ascii(305, "SpektraLab");
    if (!icc.empty()) ifd.undefined(34675, icc);
    const size_t exif_pointer = ifd.placeholder(34665, 1);

    exif_ifd.undefined(0x9000, {'0', '2', '3', '2'});
    tiff_rational(exif_ifd, 0x829A, exif.shutter_s, true);
    tiff_rational(exif_ifd, 0x829D, exif.aperture, false);
    if (exif.iso > 0) exif_ifd.shorts(0x8827, {uint16_t(std::min(exif.iso, 65535.0))});
    exif_ifd.ascii(0x9003, exif.datetime_original);
    tiff_rational(exif_ifd, 0x920A, exif.focal_mm, false);
    if (exif.focal_35mm > 0) exif_ifd.shorts(0xA405, {exif.focal_35mm});
    exif_ifd.ascii(0xA434, exif.lens);
    exif_ifd.longs(0xA002, {w});
    exif_ifd.longs(0xA003, {h});

    const size_t ifd_at = 8, exif_at = ifd_at + ifd.size();
    const size_t pixel_at = (exif_at + exif_ifd.size() + 15) & ~size_t(15);
    std::vector<uint32_t> offs(strips);
    for (uint32_t s = 0; s < strips; ++s)
        offs[s] = uint32_t(pixel_at + uint64_t(s) * rows_per_strip * row_bytes);
    ifd.patch(offsets, offs);
    ifd.patch(exif_pointer, {uint32_t(exif_at)});

    std::vector<uint8_t> header = {'I', 'I', 42, 0, 8, 0, 0, 0};
    const auto a = ifd.serialize(ifd_at);
    header.insert(header.end(), a.begin(), a.end());
    const auto b = exif_ifd.serialize(exif_at);
    header.insert(header.end(), b.begin(), b.end());
    if (header.size() > pixel_at)
        throw std::runtime_error("internal TIFF layout error");
    header.resize(pixel_at, 0);

    writer.write(header.data(), header.size());

    constexpr uint32_t kChunkRows = 512;
    const uint32_t chunk_cap_rows = std::min(kChunkRows, h);
    if constexpr (std::endian::native == std::endian::little) {
        std::vector<uint16_t> chunk(size_t(chunk_cap_rows) * w * 3);
        for (uint32_t y0 = 0; y0 < h; y0 += kChunkRows) {
            const uint32_t rows = std::min(kChunkRows, h - y0);
            for_each_row(rows, w, [&](uint32_t ry) {
                const uint16_t *src = rgba + size_t(y0 + ry) * stride * 4;
                uint16_t *dst = &chunk[size_t(ry) * w * 3];
                uint32_t x = 0;
#if defined(__ARM_NEON) || defined(__aarch64__)
                for (; x + 8 <= w; x += 8, src += 32, dst += 24) {
                    const uint16x8x4_t px = vld4q_u16(src);
                    uint16x8x3_t rgb;
                    rgb.val[0] = px.val[0];
                    rgb.val[1] = px.val[1];
                    rgb.val[2] = px.val[2];
                    vst3q_u16(dst, rgb);
                }
#endif
                for (; x < w; ++x, src += 4, dst += 3) {
                    dst[0] = src[0];
                    dst[1] = src[1];
                    dst[2] = src[2];
                }
            });
            writer.write(chunk.data(), size_t(rows) * row_bytes);
        }
    } else {
        std::vector<uint8_t> chunk(size_t(chunk_cap_rows) * row_bytes);
        for (uint32_t y0 = 0; y0 < h; y0 += kChunkRows) {
            const uint32_t rows = std::min(kChunkRows, h - y0);
            for_each_row(rows, w, [&](uint32_t ry) {
                const uint16_t *src = rgba + size_t(y0 + ry) * stride * 4;
                uint8_t *dst = &chunk[size_t(ry) * row_bytes];
                for (uint32_t x = 0; x < w; ++x, src += 4, dst += 6) {
                    dst[0] = uint8_t(src[0]);
                    dst[1] = uint8_t(src[0] >> 8);
                    dst[2] = uint8_t(src[1]);
                    dst[3] = uint8_t(src[1] >> 8);
                    dst[4] = uint8_t(src[2]);
                    dst[5] = uint8_t(src[2] >> 8);
                }
            });
            writer.write(chunk.data(), size_t(rows) * row_bytes);
        }
    }
    writer.commit();
}

void write_png_chunk(BufferedSink &writer, const char type[4], const uint8_t *data, size_t n,
                     uint32_t precomputed_crc = 0, bool has_crc = false) {
    writer.put_be32(uint32_t(n));
    writer.write(type, 4);
    if (n) writer.write(data, n);
    if (!has_crc) {
        uLong crc = crc32(0L, reinterpret_cast<const Bytef *>(type), 4);
        if (n) crc = crc32(crc, data, uInt(n));
        precomputed_crc = uint32_t(crc);
    }
    writer.put_be32(precomputed_crc);
}

void write_png16_streaming(const uint16_t *rgba, uint32_t w, uint32_t h, uint32_t stride,
                           const spkhost::Exif &exif, BufferedSink &writer) {
    static const uint8_t kSig[8] = {137, 80, 78, 71, 13, 10, 26, 10};
    writer.write(kSig, sizeof kSig);
    const uint8_t ihdr[13] = {uint8_t(w >> 24), uint8_t(w >> 16), uint8_t(w >> 8), uint8_t(w),
                              uint8_t(h >> 24), uint8_t(h >> 16), uint8_t(h >> 8), uint8_t(h),
                              16, 2, 0, 0, 0};
    write_png_chunk(writer, "IHDR", ihdr, sizeof ihdr);
    const uint8_t intent = 0;
    write_png_chunk(writer, "sRGB", &intent, 1);
    const auto exif_bytes = spkhost::exif_block(exif, w, h);
    write_png_chunk(writer, "eXIf", exif_bytes.data(), exif_bytes.size());

    constexpr uint32_t kStripeRows = 128;
    const uint32_t num_stripes = (h + kStripeRows - 1) / kStripeRows;
    const unsigned cores = std::thread::hardware_concurrency();
    const uint32_t workers = std::min<uint32_t>(8, cores ? cores : 1);
    const size_t row_payload = size_t(w) * 6;
    const size_t row_bytes = row_payload + 1;

    struct StripeOut {
        std::vector<uint8_t> idat_payload;
        uint32_t crc = 0;
        uLong adler = 1;
        size_t raw_len = 0;
    };

    uLong total_adler = 1;

    const uint32_t max_batch = (uint64_t(w) * h >= 500000ull && workers > 1 && num_stripes > 1)
                                   ? std::min(workers, num_stripes)
                                   : 1;
    std::vector<StripeOut> batch(max_batch);

    for (uint32_t base = 0; base < num_stripes; base += max_batch) {
        const uint32_t count = std::min(max_batch, num_stripes - base);
        for (uint32_t idx = 0; idx < count; ++idx) {
            batch[idx].idat_payload.clear();
            batch[idx].crc = 0;
            batch[idx].adler = 1;
            batch[idx].raw_len = 0;
        }
        auto encode_range = [&](uint32_t i0, uint32_t i1) {
            std::vector<uint8_t> raw, row_be(row_payload);
            for (uint32_t idx = i0; idx < i1; ++idx) {
                const uint32_t s = base + idx;
                const uint32_t y0 = s * kStripeRows;
                const uint32_t rows = std::min(kStripeRows, h - y0);
                const size_t rlen = size_t(rows) * row_bytes;
                raw.resize(rlen);
                for (uint32_t ry = 0; ry < rows; ++ry) {
                    uint8_t *dst = raw.data() + size_t(ry) * row_bytes;
                    const uint16_t *src = rgba + size_t(y0 + ry) * stride * 4;
                    // PNG Filter 1 (Sub, bpp = 6): cut entropy nearly in half for fast level-1 deflate.
                    dst[0] = 1;
                    uint8_t *p = dst + 1;
                    uint8_t *be = row_be.data();
                    uint32_t x = 0;
#if defined(__ARM_NEON) || defined(__aarch64__)
                    for (; x + 8 <= w; x += 8, src += 32) {
                        const uint16x8x4_t px = vld4q_u16(src);
                        uint16x8x3_t rgb_be;
                        rgb_be.val[0] = vreinterpretq_u16_u8(vrev16q_u8(vreinterpretq_u8_u16(px.val[0])));
                        rgb_be.val[1] = vreinterpretq_u16_u8(vrev16q_u8(vreinterpretq_u8_u16(px.val[1])));
                        rgb_be.val[2] = vreinterpretq_u16_u8(vrev16q_u8(vreinterpretq_u8_u16(px.val[2])));
                        vst3q_u16(reinterpret_cast<uint16_t *>(be + size_t(x) * 6), rgb_be);
                    }
#endif
                    for (; x < w; ++x, src += 4) {
                        uint8_t *q = be + size_t(x) * 6;
                        q[0] = uint8_t(src[0] >> 8); q[1] = uint8_t(src[0]);
                        q[2] = uint8_t(src[1] >> 8); q[3] = uint8_t(src[1]);
                        q[4] = uint8_t(src[2] >> 8); q[5] = uint8_t(src[2]);
                    }
                    const size_t first = std::min<size_t>(6, row_payload);
                    std::memcpy(p, be, first);
                    size_t b = 6;
#if defined(__ARM_NEON) || defined(__aarch64__)
                    for (; b + 16 <= row_payload; b += 16) {
                        const uint8x16_t cur = vld1q_u8(be + b);
                        const uint8x16_t prv = vld1q_u8(be + b - 6);
                        vst1q_u8(p + b, vsubq_u8(cur, prv));
                    }
#endif
                    for (; b < row_payload; ++b) p[b] = uint8_t(be[b] - be[b - 6]);
                }

                StripeOut &so = batch[idx];
                so.raw_len = rlen;
                so.adler = adler32(1L, raw.data(), uInt(rlen));

                z_stream zs{};
                if (deflateInit2(&zs, 1, Z_DEFLATED, -15, 8, Z_DEFAULT_STRATEGY) != Z_OK)
                    throw std::runtime_error("PNG16 deflateInit2 failed");
                struct ZGuard {
                    z_stream *s;
                    ~ZGuard() { deflateEnd(s); }
                } z_guard{&zs};

                const bool is_first = (s == 0);
                const bool is_last = (s + 1 == num_stripes);
                const size_t head = is_first ? 2u : 0u;
                const uLong bound = deflateBound(&zs, uLong(rlen)) + 64u;
                so.idat_payload.resize(head + bound);
                if (is_first) {
                    // RFC 1950 zlib header for 32K window / fast deflate (30721 % 31 == 0).
                    so.idat_payload[0] = 0x78;
                    so.idat_payload[1] = 0x01;
                }
                zs.next_in = raw.data();
                zs.avail_in = uInt(rlen);
                zs.next_out = so.idat_payload.data() + head;
                zs.avail_out = uInt(bound);
                const int flush = is_last ? Z_FINISH : Z_SYNC_FLUSH;
                const int status = deflate(&zs, flush);
                if (zs.avail_in != 0 || status != (is_last ? Z_STREAM_END : Z_OK))
                    throw std::runtime_error("PNG16 compression failed");
                so.idat_payload.resize(head + zs.total_out);

                uLong crc = crc32(0L, reinterpret_cast<const Bytef *>("IDAT"), 4);
                crc = crc32(crc, so.idat_payload.data(), uInt(so.idat_payload.size()));
                so.crc = uint32_t(crc);
            }
        };
        if (count <= 1) {
            encode_range(0, count);
        } else {
            PersistentWorkerPool::instance().run(count, 1u, encode_range);
        }

        for (uint32_t idx = 0; idx < count; ++idx) {
            const StripeOut &so = batch[idx];
            write_png_chunk(writer, "IDAT", so.idat_payload.data(), so.idat_payload.size(),
                            so.crc, true);
            total_adler = adler32_combine(total_adler, so.adler, z_off_t(so.raw_len));
        }
    }

    const uint8_t trailer[4] = {
        uint8_t(total_adler >> 24),
        uint8_t(total_adler >> 16),
        uint8_t(total_adler >> 8),
        uint8_t(total_adler),
    };
    write_png_chunk(writer, "IDAT", trailer, sizeof trailer);
    write_png_chunk(writer, "IEND", nullptr, 0);
    writer.commit();
}

struct JpgBitWriter {
    std::vector<uint8_t> out;
    size_t len = 0;
    uint64_t buf = 0;
    int cnt = 0;

    void reserve(size_t bytes) {
        if (out.size() < bytes) out.resize(bytes);
    }

    inline void ensure(size_t extra) {
        if (len + extra > out.size()) {
            const size_t next = std::max(len + extra + 4096u, out.size() + (out.size() >> 1) + 4096u);
            out.resize(next);
        }
    }

    inline void push_byte(uint8_t c) {
        ensure(2);
        out[len++] = c;
        if (c == 0xFF) out[len++] = 0;
    }

    inline void push_raw(uint8_t c) {
        ensure(1);
        out[len++] = c;
    }

    inline void flush32_unchecked() {
        while (cnt >= 32) {
            cnt -= 32;
            const uint32_t w = uint32_t(buf >> cnt);
            uint8_t *p = out.data() + len;
            const uint32_t inv = ~w;
            if (((inv - 0x01010101u) & w & 0x80808080u) == 0u) {
#if defined(__GNUC__) || defined(__clang__)
                const uint32_t be = __builtin_bswap32(w);
                std::memcpy(p, &be, 4);
#else
                p[0] = uint8_t(w >> 24);
                p[1] = uint8_t(w >> 16);
                p[2] = uint8_t(w >> 8);
                p[3] = uint8_t(w);
#endif
                len += 4;
            } else {
                const uint8_t b0 = uint8_t(w >> 24);
                *p++ = b0; if (b0 == 0xFF) *p++ = 0;
                const uint8_t b1 = uint8_t(w >> 16);
                *p++ = b1; if (b1 == 0xFF) *p++ = 0;
                const uint8_t b2 = uint8_t(w >> 8);
                *p++ = b2; if (b2 == 0xFF) *p++ = 0;
                const uint8_t b3 = uint8_t(w);
                *p++ = b3; if (b3 == 0xFF) *p++ = 0;
                len = size_t(p - out.data());
            }
        }
    }

    inline void put_unchecked(uint32_t bits, int n) {
        buf = (buf << n) | bits;
        cnt += n;
        flush32_unchecked();
    }

    inline void put2_unchecked(uint32_t code, int code_len, uint32_t val, int val_len) {
        const int total = code_len + val_len;
        buf = (buf << total) | ((uint64_t(code) << val_len) | val);
        cnt += total;
        flush32_unchecked();
    }

    inline void put(uint32_t bits, int n) {
        ensure(16);
        put_unchecked(bits, n);
    }

    inline void put2(uint32_t code, int code_len, uint32_t val, int val_len) {
        ensure(16);
        put2_unchecked(code, code_len, val, val_len);
    }

    void flush_align() {
        while (cnt >= 8) {
            cnt -= 8;
            push_byte(uint8_t(buf >> cnt));
        }
        if (cnt > 0) {
            const int pad = 8 - cnt;
            push_byte(uint8_t(((buf << pad) | ((1u << pad) - 1u)) & 0xFFu));
        }
        buf = 0;
        cnt = 0;
    }

    std::vector<uint8_t> take() {
        out.resize(len);
        return std::move(out);
    }
};

#if defined(__ARM_NEON) || defined(__aarch64__)
inline void jpg_dct8_vec4(float32x4_t &r0, float32x4_t &r1, float32x4_t &r2, float32x4_t &r3,
                          float32x4_t &r4, float32x4_t &r5, float32x4_t &r6, float32x4_t &r7) {
    const float32x4_t tmp0 = vaddq_f32(r0, r7), tmp7 = vsubq_f32(r0, r7);
    const float32x4_t tmp1 = vaddq_f32(r1, r6), tmp6 = vsubq_f32(r1, r6);
    const float32x4_t tmp2 = vaddq_f32(r2, r5), tmp5 = vsubq_f32(r2, r5);
    const float32x4_t tmp3 = vaddq_f32(r3, r4), tmp4 = vsubq_f32(r3, r4);

    const float32x4_t tmp10 = vaddq_f32(tmp0, tmp3), tmp13 = vsubq_f32(tmp0, tmp3);
    const float32x4_t tmp11 = vaddq_f32(tmp1, tmp2), tmp12 = vsubq_f32(tmp1, tmp2);
    r0 = vaddq_f32(tmp10, tmp11);
    r4 = vsubq_f32(tmp10, tmp11);
    const float32x4_t z1 = vmulq_n_f32(vaddq_f32(tmp12, tmp13), 0.707106781f);
    r2 = vaddq_f32(tmp13, z1);
    r6 = vsubq_f32(tmp13, z1);

    const float32x4_t o10 = vaddq_f32(tmp4, tmp5);
    const float32x4_t o11 = vaddq_f32(tmp5, tmp6);
    const float32x4_t o12 = vaddq_f32(tmp6, tmp7);
    const float32x4_t z5 = vmulq_n_f32(vsubq_f32(o10, o12), 0.382683433f);
    const float32x4_t z2 = vfmaq_n_f32(z5, o10, 0.541196100f);
    const float32x4_t z4 = vfmaq_n_f32(z5, o12, 1.306562965f);
    const float32x4_t z3 = vmulq_n_f32(o11, 0.707106781f);
    const float32x4_t z11 = vaddq_f32(tmp7, z3), z13 = vsubq_f32(tmp7, z3);
    r5 = vaddq_f32(z13, z2);
    r3 = vsubq_f32(z13, z2);
    r1 = vaddq_f32(z11, z4);
    r7 = vsubq_f32(z11, z4);
}

inline void transpose4x4_f32(float32x4_t &a0, float32x4_t &a1, float32x4_t &a2, float32x4_t &a3) {
#if defined(__aarch64__)
    const float32x4_t t0 = vtrn1q_f32(a0, a1);
    const float32x4_t t1 = vtrn2q_f32(a0, a1);
    const float32x4_t t2 = vtrn1q_f32(a2, a3);
    const float32x4_t t3 = vtrn2q_f32(a2, a3);
    a0 = vcombine_f32(vget_low_f32(t0), vget_low_f32(t2));
    a1 = vcombine_f32(vget_low_f32(t1), vget_low_f32(t3));
    a2 = vcombine_f32(vget_high_f32(t0), vget_high_f32(t2));
    a3 = vcombine_f32(vget_high_f32(t1), vget_high_f32(t3));
#else
    const float32x4x2_t p01 = vtrnq_f32(a0, a1);
    const float32x4x2_t p23 = vtrnq_f32(a2, a3);
    a0 = vcombine_f32(vget_low_f32(p01.val[0]), vget_low_f32(p23.val[0]));
    a1 = vcombine_f32(vget_low_f32(p01.val[1]), vget_low_f32(p23.val[1]));
    a2 = vcombine_f32(vget_high_f32(p01.val[0]), vget_high_f32(p23.val[0]));
    a3 = vcombine_f32(vget_high_f32(p01.val[1]), vget_high_f32(p23.val[1]));
#endif
}

inline int32x4_t round_away_zero_f32(float32x4_t v) {
#if defined(__aarch64__)
    return vcvtaq_s32_f32(v);
#else
    const float32x4_t zero = vdupq_n_f32(0.f);
    const float32x4_t bias = vbslq_f32(vcltq_f32(v, zero), vdupq_n_f32(-0.5f), vdupq_n_f32(0.5f));
    return vcvtq_s32_f32(vaddq_f32(v, bias));
#endif
}

inline void jpg_subsample_16x16_to_8x8(const float *src, float *dst) {
    for (int yy = 0; yy < 8; ++yy) {
        const float *r0 = src + yy * 32;
        const float *r1 = r0 + 16;
        const float32x4_t s0 = vaddq_f32(vld1q_f32(r0 + 0),  vld1q_f32(r1 + 0));
        const float32x4_t s1 = vaddq_f32(vld1q_f32(r0 + 4),  vld1q_f32(r1 + 4));
        const float32x4_t s2 = vaddq_f32(vld1q_f32(r0 + 8),  vld1q_f32(r1 + 8));
        const float32x4_t s3 = vaddq_f32(vld1q_f32(r0 + 12), vld1q_f32(r1 + 12));
#if defined(__aarch64__)
        const float32x4_t p0 = vmulq_n_f32(vpaddq_f32(s0, s1), 0.25f);
        const float32x4_t p1 = vmulq_n_f32(vpaddq_f32(s2, s3), 0.25f);
#else
        const float32x2_t a0 = vpadd_f32(vget_low_f32(s0), vget_high_f32(s0));
        const float32x2_t a1 = vpadd_f32(vget_low_f32(s1), vget_high_f32(s1));
        const float32x2_t a2 = vpadd_f32(vget_low_f32(s2), vget_high_f32(s2));
        const float32x2_t a3 = vpadd_f32(vget_low_f32(s3), vget_high_f32(s3));
        const float32x4_t p0 = vmulq_n_f32(vcombine_f32(a0, a1), 0.25f);
        const float32x4_t p1 = vmulq_n_f32(vcombine_f32(a2, a3), 0.25f);
#endif
        vst1q_f32(dst + yy * 8 + 0, p0);
        vst1q_f32(dst + yy * 8 + 4, p1);
    }
}
#else
inline void jpg_dct(float *d0p, float *d1p, float *d2p, float *d3p,
                    float *d4p, float *d5p, float *d6p, float *d7p) {
    const float d0 = *d0p, d1 = *d1p, d2 = *d2p, d3 = *d3p;
    const float d4 = *d4p, d5 = *d5p, d6 = *d6p, d7 = *d7p;
    const float tmp0 = d0 + d7, tmp7 = d0 - d7;
    const float tmp1 = d1 + d6, tmp6 = d1 - d6;
    const float tmp2 = d2 + d5, tmp5 = d2 - d5;
    const float tmp3 = d3 + d4, tmp4 = d3 - d4;
    const float tmp10 = tmp0 + tmp3, tmp13 = tmp0 - tmp3;
    const float tmp11 = tmp1 + tmp2, tmp12 = tmp1 - tmp2;
    *d0p = tmp10 + tmp11;
    *d4p = tmp10 - tmp11;
    const float z1 = (tmp12 + tmp13) * 0.707106781f;
    *d2p = tmp13 + z1;
    *d6p = tmp13 - z1;
    const float o10 = tmp4 + tmp5, o11 = tmp5 + tmp6, o12 = tmp6 + tmp7;
    const float z5 = (o10 - o12) * 0.382683433f;
    const float z2 = o10 * 0.541196100f + z5;
    const float z4 = o12 * 1.306562965f + z5;
    const float z3 = o11 * 0.707106781f;
    const float z11 = tmp7 + z3, z13 = tmp7 - z3;
    *d5p = z13 + z2;
    *d3p = z13 - z2;
    *d1p = z11 + z4;
    *d7p = z11 - z4;
}

inline void jpg_subsample_16x16_to_8x8(const float *src, float *dst) {
    for (int yy = 0, pos = 0; yy < 8; ++yy) {
        for (int xx = 0; xx < 8; ++xx, ++pos) {
            const int j = yy * 32 + xx * 2;
            dst[pos] = (src[j] + src[j + 1] + src[j + 16] + src[j + 17]) * 0.25f;
        }
    }
}
#endif

inline void jpg_calc_bits(int val, uint16_t bits[2]) {
    const int mask = val >> 31;
    const unsigned mag = unsigned((val ^ mask) - mask);
    const uint16_t n = uint16_t(std::bit_width(mag));
    bits[1] = n;
    bits[0] = uint16_t((val + mask) & int((1u << n) - 1u));
}

int jpg_process_du(JpgBitWriter &bw, float *cdu, int du_stride, const float fdtbl[64], int dc,
                   const uint16_t htdc[12][2], const uint16_t htac[256][2]) {
    int du[64];
#if defined(__ARM_NEON) || defined(__aarch64__)
    // Transposed zigzag indices: allows single-transpose 2D AAN DCT (Col -> Transpose -> Row == D^T).
    static constexpr uint8_t kZigZagT[64] = {
        0,  2,  3,  9,  10, 20, 21, 35, 1,  4,  8,  11, 19, 22, 34, 36,
        5,  7,  12, 18, 23, 33, 37, 48, 6,  13, 17, 24, 32, 38, 47, 49,
        14, 16, 25, 31, 39, 46, 50, 57, 15, 26, 30, 40, 45, 51, 56, 58,
        27, 29, 41, 44, 52, 55, 59, 62, 28, 42, 43, 53, 54, 60, 61, 63,
    };
    float32x4_t l0 = vld1q_f32(cdu + 0 * du_stride + 0), r0 = vld1q_f32(cdu + 0 * du_stride + 4);
    float32x4_t l1 = vld1q_f32(cdu + 1 * du_stride + 0), r1 = vld1q_f32(cdu + 1 * du_stride + 4);
    float32x4_t l2 = vld1q_f32(cdu + 2 * du_stride + 0), r2 = vld1q_f32(cdu + 2 * du_stride + 4);
    float32x4_t l3 = vld1q_f32(cdu + 3 * du_stride + 0), r3 = vld1q_f32(cdu + 3 * du_stride + 4);
    float32x4_t l4 = vld1q_f32(cdu + 4 * du_stride + 0), r4 = vld1q_f32(cdu + 4 * du_stride + 4);
    float32x4_t l5 = vld1q_f32(cdu + 5 * du_stride + 0), r5 = vld1q_f32(cdu + 5 * du_stride + 4);
    float32x4_t l6 = vld1q_f32(cdu + 6 * du_stride + 0), r6 = vld1q_f32(cdu + 6 * du_stride + 4);
    float32x4_t l7 = vld1q_f32(cdu + 7 * du_stride + 0), r7 = vld1q_f32(cdu + 7 * du_stride + 4);

    // Pass 1: 8-point column DCT across all 8 columns (4 lanes at a time)
    jpg_dct8_vec4(l0, l1, l2, l3, l4, l5, l6, l7);
    jpg_dct8_vec4(r0, r1, r2, r3, r4, r5, r6, r7);

    // Single in-register 8x8 transpose: 4 quadrants + swap off-diagonal TR <-> BL
    transpose4x4_f32(l0, l1, l2, l3);
    transpose4x4_f32(r0, r1, r2, r3);
    transpose4x4_f32(l4, l5, l6, l7);
    transpose4x4_f32(r4, r5, r6, r7);
    std::swap(r0, l4); std::swap(r1, l5); std::swap(r2, l6); std::swap(r3, l7);

    // Pass 2: 8-point row DCT (now stored along columns -> yields D^T)
    jpg_dct8_vec4(l0, l1, l2, l3, l4, l5, l6, l7);
    jpg_dct8_vec4(r0, r1, r2, r3, r4, r5, r6, r7);

    // Quantize with fdtbl (symmetric in transpose: fdtbl_T[i] == fdtbl_transposed[i]) and scatter.
    alignas(16) int32_t qbuf[64];
    auto quant_row = [&](int row_idx, float32x4_t lo, float32x4_t hi) {
        const int off = row_idx * 8;
        vst1q_s32(qbuf + off + 0, round_away_zero_f32(vmulq_f32(lo, vld1q_f32(fdtbl + off + 0))));
        vst1q_s32(qbuf + off + 4, round_away_zero_f32(vmulq_f32(hi, vld1q_f32(fdtbl + off + 4))));
    };
    quant_row(0, l0, r0); quant_row(1, l1, r1); quant_row(2, l2, r2); quant_row(3, l3, r3);
    quant_row(4, l4, r4); quant_row(5, l5, r5); quant_row(6, l6, r6); quant_row(7, l7, r7);
    uint64_t nz = 0;
    for (int j = 0; j < 64; ++j) {
        const int v = qbuf[j];
        const unsigned zz = kZigZagT[j];
        du[zz] = v;
        nz |= uint64_t(v != 0) << zz;
    }
#else
    static constexpr uint8_t kZigZag[64] = {
        0,  1,  5,  6,  14, 15, 27, 28, 2,  4,  7,  13, 16, 26, 29, 42,
        3,  8,  12, 17, 25, 30, 41, 43, 9,  11, 18, 24, 31, 40, 44, 53,
        10, 19, 23, 32, 39, 45, 52, 54, 20, 22, 33, 38, 46, 51, 55, 60,
        21, 34, 37, 47, 50, 56, 59, 61, 35, 36, 48, 49, 57, 58, 62, 63,
    };
    for (int y = 0; y < 8; ++y) {
        float *row = cdu + y * du_stride;
        jpg_dct(row, row + 1, row + 2, row + 3, row + 4, row + 5, row + 6, row + 7);
    }
    for (int x = 0; x < 8; ++x) {
        float *col = cdu + x;
        jpg_dct(col, col + du_stride, col + du_stride * 2, col + du_stride * 3,
                col + du_stride * 4, col + du_stride * 5, col + du_stride * 6,
                col + du_stride * 7);
    }
    uint64_t nz = 0;
    for (int y = 0, j = 0; y < 8; ++y) {
        const float *row = cdu + y * du_stride;
        for (int x = 0; x < 8; ++x, ++j) {
            const float fv = row[x] * fdtbl[j];
            const int v = int(fv < 0 ? fv - 0.5f : fv + 0.5f);
            const unsigned zz = kZigZag[j];
            du[zz] = v;
            nz |= uint64_t(v != 0) << zz;
        }
    }
#endif
    // Reserve worst-case space for one 8x8 DU (64 coeffs * <=27 bits * 2x 0xFF stuffing < 512 B).
    bw.ensure(512);
    const int diff = std::clamp(du[0] - dc, -2047, 2047);
    if (diff == 0) {
        bw.put_unchecked(htdc[0][0], htdc[0][1]);
    } else {
        uint16_t bits[2];
        jpg_calc_bits(diff, bits);
        bw.put2_unchecked(htdc[bits[1]][0], htdc[bits[1]][1], bits[0], bits[1]);
    }
    const int next_dc = dc + diff;
    nz &= ~1ull;
    if (nz == 0) {
        bw.put_unchecked(htac[0x00][0], htac[0x00][1]);
        return next_dc;
    }
    int prev = 0;
    while (nz) {
        const int idx = std::countr_zero(nz);
        nz &= nz - 1;
        int nrzeroes = idx - prev - 1;
        prev = idx;
        while (nrzeroes >= 16) {
            bw.put_unchecked(htac[0xF0][0], htac[0xF0][1]);
            nrzeroes -= 16;
        }
        uint16_t bits[2];
        jpg_calc_bits(std::clamp(du[idx], -1023, 1023), bits);
        const auto &ac = htac[(nrzeroes << 4) + bits[1]];
        bw.put2_unchecked(ac[0], ac[1], bits[0], bits[1]);
    }
    if (prev != 63) bw.put_unchecked(htac[0x00][0], htac[0x00][1]);
    return next_dc;
}

inline void rgb16_to_ycc8(const uint16_t *p, float *Y, float *U, float *V) {
#if defined(__ARM_NEON) || defined(__aarch64__)
    const uint16x8x4_t px = vld4q_u16(p);
    const uint8x8_t r8 = u16_to_u8_neon(px.val[0]);
    const uint8x8_t g8 = u16_to_u8_neon(px.val[1]);
    const uint8x8_t b8 = u16_to_u8_neon(px.val[2]);
    const uint16x8_t r16 = vmovl_u8(r8);
    const uint16x8_t g16 = vmovl_u8(g8);
    const uint16x8_t b16 = vmovl_u8(b8);
    const float32x4_t c_neg128 = vdupq_n_f32(-128.f);
    auto conv4 = [&](uint16x4_t rc, uint16x4_t gc, uint16x4_t bc, float *yo, float *uo, float *vo) {
        const float32x4_t rf = vcvtq_f32_u32(vmovl_u16(rc));
        const float32x4_t gf = vcvtq_f32_u32(vmovl_u16(gc));
        const float32x4_t bf = vcvtq_f32_u32(vmovl_u16(bc));
        const float32x4_t y = vfmaq_n_f32(
            vfmaq_n_f32(vfmaq_n_f32(c_neg128, rf, 0.29900f), gf, 0.58700f), bf, 0.11400f);
        const float32x4_t u = vfmaq_n_f32(
            vfmaq_n_f32(vmulq_n_f32(rf, -0.16874f), gf, -0.33126f), bf, 0.50000f);
        const float32x4_t v = vfmaq_n_f32(
            vfmaq_n_f32(vmulq_n_f32(rf, 0.50000f), gf, -0.41869f), bf, -0.08131f);
        vst1q_f32(yo, y);
        vst1q_f32(uo, u);
        vst1q_f32(vo, v);
    };
    conv4(vget_low_u16(r16), vget_low_u16(g16), vget_low_u16(b16), Y, U, V);
    conv4(vget_high_u16(r16), vget_high_u16(g16), vget_high_u16(b16), Y + 4, U + 4, V + 4);
#else
    for (int col = 0; col < 8; ++col, p += 4) {
        const float r = float(u16_to_u8(p[0]));
        const float g = float(u16_to_u8(p[1]));
        const float b = float(u16_to_u8(p[2]));
        Y[col] = +0.29900f * r + 0.58700f * g + 0.11400f * b - 128.f;
        U[col] = -0.16874f * r - 0.33126f * g + 0.50000f * b;
        V[col] = +0.50000f * r - 0.41869f * g - 0.08131f * b;
    }
#endif
}

void write_jpeg_streaming(const uint16_t *rgba, uint32_t w, uint32_t h, uint32_t stride,
                          int quality, const std::vector<uint8_t> &icc,
                          const spkhost::Exif &exif, BufferedSink &writer) {
    if (w > 65535u || h > 65535u)
        throw std::runtime_error("JPEG dimensions exceed 65535px limit");
    static constexpr uint8_t kZigZag[64] = {
        0,  1,  5,  6,  14, 15, 27, 28, 2,  4,  7,  13, 16, 26, 29, 42,
        3,  8,  12, 17, 25, 30, 41, 43, 9,  11, 18, 24, 31, 40, 44, 53,
        10, 19, 23, 32, 39, 45, 52, 54, 20, 22, 33, 38, 46, 51, 55, 60,
        21, 34, 37, 47, 50, 56, 59, 61, 35, 36, 48, 49, 57, 58, 62, 63,
    };
    static constexpr uint8_t std_dc_lum_nrcodes[16] = {0,1,5,1,1,1,1,1,1,0,0,0,0,0,0,0};
    static constexpr uint8_t std_dc_lum_values[12] = {0,1,2,3,4,5,6,7,8,9,10,11};
    static constexpr uint8_t std_ac_lum_nrcodes[16] = {0,2,1,3,3,2,4,3,5,5,4,4,0,0,1,0x7d};
    static constexpr uint8_t std_ac_lum_values[162] = {
        0x01,0x02,0x03,0x00,0x04,0x11,0x05,0x12,0x21,0x31,0x41,0x06,0x13,0x51,0x61,0x07,0x22,0x71,0x14,0x32,0x81,0x91,0xa1,0x08,
        0x23,0x42,0xb1,0xc1,0x15,0x52,0xd1,0xf0,0x24,0x33,0x62,0x72,0x82,0x09,0x0a,0x16,0x17,0x18,0x19,0x1a,0x25,0x26,0x27,0x28,
        0x29,0x2a,0x34,0x35,0x36,0x37,0x38,0x39,0x3a,0x43,0x44,0x45,0x46,0x47,0x48,0x49,0x4a,0x53,0x54,0x55,0x56,0x57,0x58,0x59,
        0x5a,0x63,0x64,0x65,0x66,0x67,0x68,0x69,0x6a,0x73,0x74,0x75,0x76,0x77,0x78,0x79,0x7a,0x83,0x84,0x85,0x86,0x87,0x88,0x89,
        0x8a,0x92,0x93,0x94,0x95,0x96,0x97,0x98,0x99,0x9a,0xa2,0xa3,0xa4,0xa5,0xa6,0xa7,0xa8,0xa9,0xaa,0xb2,0xb3,0xb4,0xb5,0xb6,
        0xb7,0xb8,0xb9,0xba,0xc2,0xc3,0xc4,0xc5,0xc6,0xc7,0xc8,0xc9,0xca,0xd2,0xd3,0xd4,0xd5,0xd6,0xd7,0xd8,0xd9,0xda,0xe1,0xe2,
        0xe3,0xe4,0xe5,0xe6,0xe7,0xe8,0xe9,0xea,0xf1,0xf2,0xf3,0xf4,0xf5,0xf6,0xf7,0xf8,0xf9,0xfa,
    };
    static constexpr uint8_t std_dc_chr_nrcodes[16] = {0,3,1,1,1,1,1,1,1,1,1,0,0,0,0,0};
    static constexpr uint8_t std_dc_chr_values[12] = {0,1,2,3,4,5,6,7,8,9,10,11};
    static constexpr uint8_t std_ac_chr_nrcodes[16] = {0,2,1,2,4,4,3,4,7,5,4,4,0,1,2,0x77};
    static constexpr uint8_t std_ac_chr_values[162] = {
        0x00,0x01,0x02,0x03,0x11,0x04,0x05,0x21,0x31,0x06,0x12,0x41,0x51,0x07,0x61,0x71,0x13,0x22,0x32,0x81,0x08,0x14,0x42,0x91,
        0xa1,0xb1,0xc1,0x09,0x23,0x33,0x52,0xf0,0x15,0x62,0x72,0xd1,0x0a,0x16,0x24,0x34,0xe1,0x25,0xf1,0x17,0x18,0x19,0x1a,0x26,
        0x27,0x28,0x29,0x2a,0x35,0x36,0x37,0x38,0x39,0x3a,0x43,0x44,0x45,0x46,0x47,0x48,0x49,0x4a,0x53,0x54,0x55,0x56,0x57,0x58,
        0x59,0x5a,0x63,0x64,0x65,0x66,0x67,0x68,0x69,0x6a,0x73,0x74,0x75,0x76,0x77,0x78,0x79,0x7a,0x82,0x83,0x84,0x85,0x86,0x87,
        0x88,0x89,0x8a,0x92,0x93,0x94,0x95,0x96,0x97,0x98,0x99,0x9a,0xa2,0xa3,0xa4,0xa5,0xa6,0xa7,0xa8,0xa9,0xaa,0xb2,0xb3,0xb4,
        0xb5,0xb6,0xb7,0xb8,0xb9,0xba,0xc2,0xc3,0xc4,0xc5,0xc6,0xc7,0xc8,0xc9,0xca,0xd2,0xd3,0xd4,0xd5,0xd6,0xd7,0xd8,0xd9,0xda,
        0xe2,0xe3,0xe4,0xe5,0xe6,0xe7,0xe8,0xe9,0xea,0xf2,0xf3,0xf4,0xf5,0xf6,0xf7,0xf8,0xf9,0xfa,
    };
    static constexpr uint16_t YDC_HT[12][2] = {
        {0,2},{2,3},{3,3},{4,3},{5,3},{6,3},{14,4},{30,5},{62,6},{126,7},{254,8},{510,9}
    };
    static constexpr uint16_t UVDC_HT[12][2] = {
        {0,2},{1,2},{2,2},{6,3},{14,4},{30,5},{62,6},{126,7},{254,8},{510,9},{1022,10},{2046,11}
    };
    static constexpr uint16_t YAC_HT[256][2] = {
        {10,4},{0,2},{1,2},{4,3},{11,4},{26,5},{120,7},{248,8},{1014,10},{65410,16},{65411,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {12,4},{27,5},{121,7},{502,9},{2038,11},{65412,16},{65413,16},{65414,16},{65415,16},{65416,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {28,5},{249,8},{1015,10},{4084,12},{65417,16},{65418,16},{65419,16},{65420,16},{65421,16},{65422,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {58,6},{503,9},{4085,12},{65423,16},{65424,16},{65425,16},{65426,16},{65427,16},{65428,16},{65429,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {59,6},{1016,10},{65430,16},{65431,16},{65432,16},{65433,16},{65434,16},{65435,16},{65436,16},{65437,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {122,7},{2039,11},{65438,16},{65439,16},{65440,16},{65441,16},{65442,16},{65443,16},{65444,16},{65445,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {123,7},{4086,12},{65446,16},{65447,16},{65448,16},{65449,16},{65450,16},{65451,16},{65452,16},{65453,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {250,8},{4087,12},{65454,16},{65455,16},{65456,16},{65457,16},{65458,16},{65459,16},{65460,16},{65461,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {504,9},{32704,15},{65462,16},{65463,16},{65464,16},{65465,16},{65466,16},{65467,16},{65468,16},{65469,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {505,9},{65470,16},{65471,16},{65472,16},{65473,16},{65474,16},{65475,16},{65476,16},{65477,16},{65478,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {506,9},{65479,16},{65480,16},{65481,16},{65482,16},{65483,16},{65484,16},{65485,16},{65486,16},{65487,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {1017,10},{65488,16},{65489,16},{65490,16},{65491,16},{65492,16},{65493,16},{65494,16},{65495,16},{65496,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {1018,10},{65497,16},{65498,16},{65499,16},{65500,16},{65501,16},{65502,16},{65503,16},{65504,16},{65505,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {2040,11},{65506,16},{65507,16},{65508,16},{65509,16},{65510,16},{65511,16},{65512,16},{65513,16},{65514,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {65515,16},{65516,16},{65517,16},{65518,16},{65519,16},{65520,16},{65521,16},{65522,16},{65523,16},{65524,16},{0,0},{0,0},{0,0},{0,0},{0,0},
        {2041,11},{65525,16},{65526,16},{65527,16},{65528,16},{65529,16},{65530,16},{65531,16},{65532,16},{65533,16},{65534,16},{0,0},{0,0},{0,0},{0,0},{0,0}
    };
    static constexpr uint16_t UVAC_HT[256][2] = {
        {0,2},{1,2},{4,3},{10,4},{24,5},{25,5},{56,6},{120,7},{500,9},{1014,10},{4084,12},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {11,4},{57,6},{246,8},{501,9},{2038,11},{4085,12},{65416,16},{65417,16},{65418,16},{65419,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {26,5},{247,8},{1015,10},{4086,12},{32706,15},{65420,16},{65421,16},{65422,16},{65423,16},{65424,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {27,5},{248,8},{1016,10},{4087,12},{65425,16},{65426,16},{65427,16},{65428,16},{65429,16},{65430,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {58,6},{502,9},{65431,16},{65432,16},{65433,16},{65434,16},{65435,16},{65436,16},{65437,16},{65438,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {59,6},{1017,10},{65439,16},{65440,16},{65441,16},{65442,16},{65443,16},{65444,16},{65445,16},{65446,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {121,7},{2039,11},{65447,16},{65448,16},{65449,16},{65450,16},{65451,16},{65452,16},{65453,16},{65454,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {122,7},{2040,11},{65455,16},{65456,16},{65457,16},{65458,16},{65459,16},{65460,16},{65461,16},{65462,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {249,8},{65463,16},{65464,16},{65465,16},{65466,16},{65467,16},{65468,16},{65469,16},{65470,16},{65471,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {503,9},{65472,16},{65473,16},{65474,16},{65475,16},{65476,16},{65477,16},{65478,16},{65479,16},{65480,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {504,9},{65481,16},{65482,16},{65483,16},{65484,16},{65485,16},{65486,16},{65487,16},{65488,16},{65489,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {505,9},{65490,16},{65491,16},{65492,16},{65493,16},{65494,16},{65495,16},{65496,16},{65497,16},{65498,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {506,9},{65499,16},{65500,16},{65501,16},{65502,16},{65503,16},{65504,16},{65505,16},{65506,16},{65507,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {2041,11},{65508,16},{65509,16},{65510,16},{65511,16},{65512,16},{65513,16},{65514,16},{65515,16},{65516,16},{0,0},{0,0},{0,0},{0,0},{0,0},{0,0},
        {16352,14},{65517,16},{65518,16},{65519,16},{65520,16},{65521,16},{65522,16},{65523,16},{65524,16},{65525,16},{0,0},{0,0},{0,0},{0,0},{0,0},
        {1018,10},{32707,15},{65526,16},{65527,16},{65528,16},{65529,16},{65530,16},{65531,16},{65532,16},{65533,16},{65534,16},{0,0},{0,0},{0,0},{0,0},{0,0}
    };
    static constexpr int YQT[64] = {
        16,11,10,16,24,40,51,61, 12,12,14,19,26,58,60,55,
        14,13,16,24,40,57,69,56, 14,17,22,29,51,87,80,62,
        18,22,37,56,68,109,103,77, 24,35,55,64,81,104,113,92,
        49,64,78,87,103,121,120,101, 72,92,95,98,112,100,103,99
    };
    static constexpr int UVQT[64] = {
        17,18,24,47,99,99,99,99, 18,21,26,66,99,99,99,99,
        24,26,56,99,99,99,99,99, 47,66,99,99,99,99,99,99,
        99,99,99,99,99,99,99,99, 99,99,99,99,99,99,99,99,
        99,99,99,99,99,99,99,99, 99,99,99,99,99,99,99,99
    };
    static constexpr float aasf[8] = {
        1.0f * 2.828427125f, 1.387039845f * 2.828427125f, 1.306562965f * 2.828427125f,
        1.175875602f * 2.828427125f, 1.0f * 2.828427125f, 0.785694958f * 2.828427125f,
        0.541196100f * 2.828427125f, 0.275899379f * 2.828427125f,
    };

    const int q = std::clamp(quality ? quality : 90, 1, 100);
    const bool subsample = q <= 90;
    const int qscale = q < 50 ? 5000 / q : 200 - q * 2;
    uint8_t YTable[64], UVTable[64];
    alignas(16) float fdtbl_Y[64], fdtbl_UV[64];
    for (int i = 0; i < 64; ++i) {
        const int yti = (YQT[i] * qscale + 50) / 100;
        const int uvti = (UVQT[i] * qscale + 50) / 100;
        YTable[kZigZag[i]] = uint8_t(std::clamp(yti, 1, 255));
        UVTable[kZigZag[i]] = uint8_t(std::clamp(uvti, 1, 255));
    }
    for (int row = 0, k = 0; row < 8; ++row) {
        for (int col = 0; col < 8; ++col, ++k) {
#if defined(__ARM_NEON) || defined(__aarch64__)
            // Pre-transpose fdtbl so the single-transpose NEON 2D DCT (yielding D^T) matches YQT[row,col] exactly!
            const int dst_k = col * 8 + row;
#else
            const int dst_k = k;
#endif
            fdtbl_Y[dst_k] = 1.f / (YTable[kZigZag[k]] * aasf[row] * aasf[col]);
            fdtbl_UV[dst_k] = 1.f / (UVTable[kZigZag[k]] * aasf[row] * aasf[col]);
        }
    }

    const uint32_t mcu_w = subsample ? 16u : 8u;
    const uint32_t mcu_h = subsample ? 16u : 8u;
    const uint32_t mcu_cols = (w + mcu_w - 1) / mcu_w;
    const uint32_t mcu_rows = (h + mcu_h - 1) / mcu_h;
    const unsigned cores = std::thread::hardware_concurrency();
    const uint32_t workers = std::min<uint32_t>(8, cores ? cores : 1);

    uint32_t strip_mcu_rows = mcu_rows;
    uint32_t num_stripes = 1;
    uint32_t restart_interval = 0;
    if (uint64_t(w) * h >= 500000ull && workers > 1 && mcu_rows >= 4) {
        const uint32_t max_rows_per_dri = std::max(1u, 65535u / std::max(1u, mcu_cols));
        strip_mcu_rows = std::min(std::max(1u, (mcu_rows + 15u) / 16u), max_rows_per_dri);
        num_stripes = (mcu_rows + strip_mcu_rows - 1) / strip_mcu_rows;
        if (num_stripes > 1) restart_interval = mcu_cols * strip_mcu_rows;
    }

    static const uint8_t kSoiApp0[20] = {
        0xFF, 0xD8,
        0xFF, 0xE0, 0x00, 0x10, 'J', 'F', 'I', 'F', 0x00, 1, 1, 0, 0, 1, 0, 1, 0, 0,
    };
    writer.write(kSoiApp0, sizeof kSoiApp0);

    const auto exif_bytes = spkhost::exif_block(exif, w, h);
    if (exif_bytes.size() + 8 <= 65535) {
        writer.put_u8(0xFF);
        writer.put_u8(0xE1);
        writer.put_be16(uint16_t(exif_bytes.size() + 8));
        writer.write("Exif\0\0", 6);
        writer.write(exif_bytes.data(), exif_bytes.size());
    }
    constexpr size_t kMaxIccChunk = 65519;
    const size_t icc_chunks = (icc.size() + kMaxIccChunk - 1) / kMaxIccChunk;
    for (size_t c = 0; c < icc_chunks; ++c) {
        const size_t at = c * kMaxIccChunk;
        const size_t n = std::min(kMaxIccChunk, icc.size() - at);
        writer.put_u8(0xFF);
        writer.put_u8(0xE2);
        writer.put_be16(uint16_t(n + 16));
        writer.write("ICC_PROFILE", 12);
        writer.put_u8(uint8_t(c + 1));
        writer.put_u8(uint8_t(icc_chunks));
        writer.write(icc.data() + at, n);
    }

    // DQT
    writer.write("\xFF\xDB\x00\x84\x00", 5);
    writer.write(YTable, 64);
    writer.put_u8(1);
    writer.write(UVTable, 64);

    // SOF0
    const uint8_t sof0[19] = {
        0xFF, 0xC0, 0x00, 0x11, 8,
        uint8_t(h >> 8), uint8_t(h), uint8_t(w >> 8), uint8_t(w),
        3, 1, uint8_t(subsample ? 0x22 : 0x11), 0, 2, 0x11, 1, 3, 0x11, 1,
    };
    writer.write(sof0, sizeof sof0);

    // DHT
    writer.write("\xFF\xC4\x01\xA2\x00", 5);
    writer.write(std_dc_lum_nrcodes, 16);
    writer.write(std_dc_lum_values, 12);
    writer.put_u8(0x10);
    writer.write(std_ac_lum_nrcodes, 16);
    writer.write(std_ac_lum_values, 162);
    writer.put_u8(0x01);
    writer.write(std_dc_chr_nrcodes, 16);
    writer.write(std_dc_chr_values, 12);
    writer.put_u8(0x11);
    writer.write(std_ac_chr_nrcodes, 16);
    writer.write(std_ac_chr_values, 162);

    if (restart_interval > 0) {
        const uint8_t dri[6] = {
            0xFF, 0xDD, 0x00, 0x04,
            uint8_t(restart_interval >> 8), uint8_t(restart_interval),
        };
        writer.write(dri, sizeof dri);
    }

    static const uint8_t kSos[14] = {
        0xFF, 0xDA, 0x00, 0x0C, 3, 1, 0, 2, 0x11, 3, 0x11, 0, 0x3F, 0,
    };
    writer.write(kSos, sizeof kSos);

    std::vector<std::vector<uint8_t>> stripe_bytes(num_stripes);

    auto encode_stripe = [&](uint32_t s) {
        const uint32_t mcu_y0 = s * strip_mcu_rows;
        const uint32_t mcu_y1 = std::min(mcu_rows, mcu_y0 + strip_mcu_rows);
        JpgBitWriter bw;
        const size_t approx_pixels = size_t(mcu_y1 - mcu_y0) * mcu_h * w;
        bw.reserve(std::max<size_t>(4096, approx_pixels / 2));

        int dc_y = 0, dc_u = 0, dc_v = 0;
        const uint32_t w_edge = w - 1, h_edge = h - 1;

        if (subsample) {
            for (uint32_t my = mcu_y0; my < mcu_y1; ++my) {
                const uint32_t py = my * 16;
                const bool full_y = (py + 16 <= h);
                for (uint32_t mx = 0; mx < mcu_cols; ++mx) {
                    const uint32_t px = mx * 16;
                    float Y[256], U[256], V[256];
                    if (full_y && px + 16 <= w) {
                        for (uint32_t row = 0, pos = 0; row < 16; ++row, pos += 16) {
                            const uint16_t *p = rgba + (size_t(py + row) * stride + px) * 4;
                            rgb16_to_ycc8(p,      Y + pos,     U + pos,     V + pos);
                            rgb16_to_ycc8(p + 32, Y + pos + 8, U + pos + 8, V + pos + 8);
                        }
                    } else {
                        for (uint32_t row = 0, pos = 0; row < 16; ++row) {
                            const uint32_t cy = std::min(py + row, h_edge);
                            const uint16_t *rowp = rgba + size_t(cy) * stride * 4;
                            for (uint32_t col = 0; col < 16; ++col, ++pos) {
                                const uint32_t cx = std::min(px + col, w_edge);
                                const uint16_t *p = rowp + size_t(cx) * 4;
                                const float r = float(u16_to_u8(p[0]));
                                const float g = float(u16_to_u8(p[1]));
                                const float b = float(u16_to_u8(p[2]));
                                Y[pos] = +0.29900f * r + 0.58700f * g + 0.11400f * b - 128.f;
                                U[pos] = -0.16874f * r - 0.33126f * g + 0.50000f * b;
                                V[pos] = +0.50000f * r - 0.41869f * g - 0.08131f * b;
                            }
                        }
                    }
                    dc_y = jpg_process_du(bw, Y + 0,   16, fdtbl_Y, dc_y, YDC_HT, YAC_HT);
                    dc_y = jpg_process_du(bw, Y + 8,   16, fdtbl_Y, dc_y, YDC_HT, YAC_HT);
                    dc_y = jpg_process_du(bw, Y + 128, 16, fdtbl_Y, dc_y, YDC_HT, YAC_HT);
                    dc_y = jpg_process_du(bw, Y + 136, 16, fdtbl_Y, dc_y, YDC_HT, YAC_HT);
                    alignas(16) float subU[64], subV[64];
                    jpg_subsample_16x16_to_8x8(U, subU);
                    jpg_subsample_16x16_to_8x8(V, subV);
                    dc_u = jpg_process_du(bw, subU, 8, fdtbl_UV, dc_u, UVDC_HT, UVAC_HT);
                    dc_v = jpg_process_du(bw, subV, 8, fdtbl_UV, dc_v, UVDC_HT, UVAC_HT);
                }
            }
        } else {
            for (uint32_t my = mcu_y0; my < mcu_y1; ++my) {
                const uint32_t py = my * 8;
                const bool full_y = (py + 8 <= h);
                for (uint32_t mx = 0; mx < mcu_cols; ++mx) {
                    const uint32_t px = mx * 8;
                    float Y[64], U[64], V[64];
                    if (full_y && px + 8 <= w) {
                        for (uint32_t row = 0, pos = 0; row < 8; ++row, pos += 8) {
                            const uint16_t *p = rgba + (size_t(py + row) * stride + px) * 4;
                            rgb16_to_ycc8(p, Y + pos, U + pos, V + pos);
                        }
                    } else {
                        for (uint32_t row = 0, pos = 0; row < 8; ++row) {
                            const uint32_t cy = std::min(py + row, h_edge);
                            const uint16_t *rowp = rgba + size_t(cy) * stride * 4;
                            for (uint32_t col = 0; col < 8; ++col, ++pos) {
                                const uint32_t cx = std::min(px + col, w_edge);
                                const uint16_t *p = rowp + size_t(cx) * 4;
                                const float r = float(u16_to_u8(p[0]));
                                const float g = float(u16_to_u8(p[1]));
                                const float b = float(u16_to_u8(p[2]));
                                Y[pos] = +0.29900f * r + 0.58700f * g + 0.11400f * b - 128.f;
                                U[pos] = -0.16874f * r - 0.33126f * g + 0.50000f * b;
                                V[pos] = +0.50000f * r - 0.41869f * g - 0.08131f * b;
                            }
                        }
                    }
                    dc_y = jpg_process_du(bw, Y, 8, fdtbl_Y,  dc_y, YDC_HT, YAC_HT);
                    dc_u = jpg_process_du(bw, U, 8, fdtbl_UV, dc_u, UVDC_HT, UVAC_HT);
                    dc_v = jpg_process_du(bw, V, 8, fdtbl_UV, dc_v, UVDC_HT, UVAC_HT);
                }
            }
        }
        bw.flush_align();
        if (s + 1 < num_stripes) {
            bw.push_raw(0xFF);
            bw.push_raw(uint8_t(0xD0 + (s & 7)));
        }
        stripe_bytes[s] = bw.take();
    };

    if (num_stripes <= 1) {
        encode_stripe(0);
    } else {
        PersistentWorkerPool::instance().run(num_stripes, 1u, [&](uint32_t s0, uint32_t s1) {
            for (uint32_t s = s0; s < s1; ++s) encode_stripe(s);
        });
    }

    for (uint32_t s = 0; s < num_stripes; ++s) {
        writer.write(stripe_bytes[s].data(), stripe_bytes[s].size());
        std::vector<uint8_t>().swap(stripe_bytes[s]);
    }
    writer.put_u8(0xFF);
    writer.put_u8(0xD9);
    writer.commit();
}

void write_to_sink(const uint16_t *rgba, uint32_t width, uint32_t height, uint32_t stride,
                   BufferedSink &sink, const std::string &format,
                   const std::string &resources, const spk::Json &edits) {
    const spkhost::Exif exif = extract_exif(edits);
    if (format == "png") {
        write_png16_streaming(rgba, width, height, stride, exif, sink);
        return;
    }
    std::vector<uint8_t> icc;
    std::string error;
    if (!spkhost::icc_for("sRGB", std::filesystem::path(resources), icc, error))
        throw std::runtime_error(error);
    if (format == "tiff") {
        write_tiff16_streaming(rgba, width, height, stride, icc, exif, sink);
    } else {
        const int quality = int(num(edits, "export_quality", 96, 70, 100));
        write_jpeg_streaming(rgba, width, height, stride, quality, icc, exif, sink);
    }
}
}  // namespace

void write_image_strided(const uint16_t *rgba, uint32_t width, uint32_t height, uint32_t stride,
                         const std::string &path, const std::string &format,
                         const std::string &resources, const spk::Json &edits) {
    if (!rgba || !width || !height || stride < width)
        throw std::runtime_error("Invalid image buffer");
    BufferedSink sink(spkhost::utf8_path(path), false, false);
    write_to_sink(rgba, width, height, stride, sink, format, resources, edits);
}

void write_image_strided_fd(const uint16_t *rgba, uint32_t width, uint32_t height, uint32_t stride,
                            int fd, const std::string &format,
                            const std::string &resources, const spk::Json &edits,
                            std::string *out_sha256, uint64_t *out_bytes) {
    if (!rgba || !width || !height || stride < width)
        throw std::runtime_error("Invalid image buffer");
    BufferedSink sink(fd, out_sha256 != nullptr);
    write_to_sink(rgba, width, height, stride, sink, format, resources, edits);
    if (out_sha256) *out_sha256 = sink.sha256_hex();
    if (out_bytes) *out_bytes = sink.bytes_written();
}

void write_image(const Image16 &im, const std::string &path, const std::string &format,
                 const std::string &resources, const spk::Json &edits) {
    write_image_strided(im.rgba.data(), im.width, im.height, im.width, path, format, resources, edits);
}

void write_hdr_layers(const HdrExportResult &hdr, const std::string &rgb8_path,
                      const std::string &gain_path, const std::string &exif_path,
                      const spk::Json &edits) {
    const uint32_t w = hdr.sdr.width, h = hdr.sdr.height;
    if (!w || !h || hdr.sdr.rgba.size() < size_t(w) * h * 4)
        throw std::runtime_error("Invalid SDR layer dimensions");
    if (!hdr.gain_width || !hdr.gain_height ||
        hdr.gain_gray8.size() != size_t(hdr.gain_width) * hdr.gain_height)
        throw std::runtime_error("Invalid gain map dimensions");

    {
        BufferedSink writer(spkhost::utf8_path(rgb8_path), true, false);
        constexpr uint32_t kChunkRows = 512;
        std::vector<uint8_t> chunk(size_t(w) * std::min(kChunkRows, h) * 3);
        for (uint32_t y0 = 0; y0 < h; y0 += kChunkRows) {
            const uint32_t rows = std::min(kChunkRows, h - y0);
            for_each_row(rows, w, [&](uint32_t ry) {
                const uint16_t *src = &hdr.sdr.rgba[size_t(y0 + ry) * w * 4];
                uint8_t *dst = &chunk[size_t(ry) * w * 3];
                uint32_t x = 0;
#if defined(__ARM_NEON) || defined(__aarch64__)
                for (; x + 8 <= w; x += 8, src += 32, dst += 24) {
                    const uint16x8x4_t px = vld4q_u16(src);
                    uint8x8x3_t rgb;
                    rgb.val[0] = u16_to_u8_neon(px.val[0]);
                    rgb.val[1] = u16_to_u8_neon(px.val[1]);
                    rgb.val[2] = u16_to_u8_neon(px.val[2]);
                    vst3_u8(dst, rgb);
                }
#endif
                for (; x < w; ++x, src += 4, dst += 3) {
                    dst[0] = u16_to_u8(src[0]);
                    dst[1] = u16_to_u8(src[1]);
                    dst[2] = u16_to_u8(src[2]);
                }
            });
            writer.write(chunk.data(), size_t(rows) * w * 3);
        }
        writer.commit();
    }

    std::string error;
    if (!spkhost::write_file_atomic(spkhost::utf8_path(gain_path), hdr.gain_gray8, true, error))
        throw std::runtime_error(error);
    const std::vector<uint8_t> exif = spkhost::exif_block(extract_exif(edits), w, h);
    if (!spkhost::write_file_atomic(spkhost::utf8_path(exif_path), exif, true, error))
        throw std::runtime_error(error);
}

} // namespace mobile
