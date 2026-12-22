// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
#include "raw_adapter.hpp"
#include "edit_pipeline.hpp"
#include "io/raw_decoder.hpp"
#include <algorithm>
#include <cmath>
#include <libraw/libraw.h>
#include <stdexcept>
#include <vector>

namespace mobile {
namespace {
constexpr float kMinDngBaselineExposureEv = -3.0f;
constexpr float kMaxDngBaselineExposureEv = 6.0f;

float extract_dng_baseline_exposure_ev(const LibRaw &raw) {
    if (raw.imgdata.idata.dng_version == 0) return 0.0f;
    const float ev = raw.imgdata.color.dng_levels.baseline_exposure;
    // LibRaw initializes baseline_exposure to -999.f when the DNG tag (0xc62a) is absent.
    if (!std::isfinite(ev) || ev < -100.0f || std::abs(ev) < 1e-4f) return 0.0f;
    return std::clamp(ev, kMinDngBaselineExposureEv, kMaxDngBaselineExposureEv);
}

float read_dng_baseline_exposure_ev(const std::string &path) {
    LibRaw raw;
    if (raw.open_file(path.c_str()) != LIBRAW_SUCCESS || raw.imgdata.idata.raw_count < 1)
        return 0.0f;
    return extract_dng_baseline_exposure_ev(raw);
}

void apply_linear_exposure_ev(std::vector<float> &rgb, float ev) {
    if (!std::isfinite(ev) || std::abs(ev) < 1e-4f) return;
    const float gain = std::exp2(ev);
    if (!std::isfinite(gain) || gain <= 0.0f) return;
    // Preserve scene-referred linear headroom (>1.0) so the film shoulder rolls off highlights.
    for (float &v : rgb) v *= gain;
}
}  // namespace

spk::Json inspect_raw(const std::string &path) {
    spk::Json j = spk::Json::object();
    j.set("raw", spk::Json(false));
    LibRaw raw;
    if (raw.open_file(path.c_str()) != LIBRAW_SUCCESS || raw.imgdata.idata.raw_count < 1)
        return j;
    j.set("raw", spk::Json(true));
    j.set("make", spk::Json(std::string(raw.imgdata.idata.make)));
    j.set("model", spk::Json(std::string(raw.imgdata.idata.model)));
    uint32_t w = raw.imgdata.sizes.width, h = raw.imgdata.sizes.height;
    if (raw.imgdata.sizes.flip >= 5)
        std::swap(w, h);
    j.set("width", spk::Json(double(w)));
    j.set("height", spk::Json(double(h)));
    j.set("timestamp", spk::Json(double(raw.imgdata.other.timestamp) * 1000));
    j.set("iso", spk::Json(double(raw.imgdata.other.iso_speed)));
    j.set("aperture", spk::Json(double(raw.imgdata.other.aperture)));
    j.set("shutter", spk::Json(double(raw.imgdata.other.shutter)));
    j.set("focal_mm", spk::Json(double(raw.imgdata.other.focal_len)));
    j.set("focal_35mm", spk::Json(double(raw.imgdata.lens.FocalLengthIn35mmFormat)));
    j.set("baseline_exposure_ev", spk::Json(double(extract_dng_baseline_exposure_ev(raw))));
    j.set("decoder", spk::Json(std::string(LibRaw::version())));
    return j;
}
RawImage decode_raw(const std::string &path, uint32_t long_edge) {
    spk::io::DecodedRaw decoded;
    std::string error;
    if (!spk::io::decode_raw_compatible(std::filesystem::path(path), decoded, error))
        throw std::runtime_error(error);
    const float baseline_ev = read_dng_baseline_exposure_ev(path);
    RawImage out;
    out.full_width = out.width = decoded.width;
    out.full_height = out.height = decoded.height;
    if (!long_edge || std::max(out.width, out.height) <= long_edge) {
        out.rgb = std::move(decoded.rgb);
        apply_linear_exposure_ev(out.rgb, baseline_ev);
        return out;
    }
    double scale = double(long_edge) / std::max(out.width, out.height);
    out.width = std::max(1u, uint32_t(std::lround(out.width * scale)));
    out.height = std::max(1u, uint32_t(std::lround(out.height * scale)));
    out.rgb.resize(size_t(out.width) * out.height * 3);
    const uint64_t work_pixels = uint64_t(decoded.width) * decoded.height;
    if (decoded.width >= out.width * 2 || decoded.height >= out.height * 2) {
        // Area-average box filter for large downscales to avoid aliasing / moire on 50MP RAW.
        const double sx_step = double(decoded.width) / out.width;
        const double sy_step = double(decoded.height) / out.height;
        for_each_row(out.height, out.width, [&](uint32_t y) {
            uint32_t y0 = std::min(decoded.height - 1, uint32_t(std::floor(y * sy_step)));
            uint32_t y1 = std::min(decoded.height, std::max(y0 + 1, uint32_t(std::ceil((y + 1) * sy_step))));
            for (uint32_t x = 0; x < out.width; x++) {
                uint32_t x0 = std::min(decoded.width - 1, uint32_t(std::floor(x * sx_step)));
                uint32_t x1 = std::min(decoded.width, std::max(x0 + 1, uint32_t(std::ceil((x + 1) * sx_step))));
                float sum[3]{0.f, 0.f, 0.f};
                uint32_t samples = 0;
                for (uint32_t sy = y0; sy < y1; sy++) {
                    const size_t row = size_t(sy) * decoded.width;
                    for (uint32_t sx = x0; sx < x1; sx++) {
                        const size_t off = (row + sx) * 3;
                        sum[0] += decoded.rgb[off + 0];
                        sum[1] += decoded.rgb[off + 1];
                        sum[2] += decoded.rgb[off + 2];
                        samples++;
                    }
                }
                const float inv = 1.f / float(std::max(1u, samples));
                const size_t dst = (size_t(y) * out.width + x) * 3;
                out.rgb[dst + 0] = sum[0] * inv;
                out.rgb[dst + 1] = sum[1] * inv;
                out.rgb[dst + 2] = sum[2] * inv;
            }
        }, work_pixels);
    } else {
        for_each_row(out.height, out.width, [&](uint32_t y) {
            for (uint32_t x = 0; x < out.width; x++) {
                float sx = (x + .5f) * decoded.width / out.width - .5f,
                      sy = (y + .5f) * decoded.height / out.height - .5f;
                int x0 = std::clamp(int(std::floor(sx)), 0, int(decoded.width) - 1),
                    y0 = std::clamp(int(std::floor(sy)), 0, int(decoded.height) - 1);
                int x1 = std::min(x0 + 1, int(decoded.width) - 1),
                    y1 = std::min(y0 + 1, int(decoded.height) - 1);
                float fx = std::clamp(sx - x0, 0.f, 1.f), fy = std::clamp(sy - y0, 0.f, 1.f);
                for (int k = 0; k < 3; k++) {
                    float a = decoded.rgb[(size_t(y0) * decoded.width + x0) * 3 + k] * (1 - fx) +
                              decoded.rgb[(size_t(y0) * decoded.width + x1) * 3 + k] * fx;
                    float b = decoded.rgb[(size_t(y1) * decoded.width + x0) * 3 + k] * (1 - fx) +
                              decoded.rgb[(size_t(y1) * decoded.width + x1) * 3 + k] * fx;
                    out.rgb[(size_t(y) * out.width + x) * 3 + k] = a * (1 - fy) + b * fy;
                }
            }
        }, work_pixels);
    }
    apply_linear_exposure_ev(out.rgb, baseline_ev);
    return out;
}
} // namespace mobile
