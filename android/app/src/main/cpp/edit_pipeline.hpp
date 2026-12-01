// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
#pragma once
#include "json.hpp"
#include <array>
#include <cstdint>
#include <string>
#include <vector>
namespace mobile {
struct Image16 {
    uint32_t width = 0, height = 0;
    std::vector<uint16_t> rgba;
    bool has_alpha = false;
};
struct PreviewAnalysis {
    // Photo bounds in the composed preview, followed by 256 bins per channel (R, G, B).
    // The Android layer keeps this bin length in sync; masks are not compiled into this build.
    static constexpr size_t bin_count = 256;
    static constexpr size_t bin_offset = 4;
    static constexpr size_t data_size = bin_offset + 3 * bin_count;
    std::array<int32_t, data_size> data{};
};
struct Geometry {
    double x = 0, y = 0, w = 1, h = 1, angle = 0;
    int turns = 0;
    bool flip_h = false, flip_v = false;
    uint32_t crop_w = 0, crop_h = 0, out_w = 0, out_h = 0;
    double fit = 1, cos_a = 1, sin_a = 0;
    Geometry(const spk::Json &, uint32_t, uint32_t);
    void sample(uint32_t ox, uint32_t oy, double &sx, double &sy) const;
    uint32_t source_w = 0, source_h = 0;
};
struct FoliageGateMap {
    uint32_t width = 0, height = 0;
    // Packed pairs: [gate_q, hue_q] per pixel (2 bytes/pixel, capped at 2048px long edge).
    // gate_q encodes source foliage weight in [0, 1]; hue_q encodes Oklab source hue in [102, 172] deg.
    std::vector<uint8_t> data;
    bool has_green = false;

    bool active() const { return has_green && width > 0 && height > 0 && data.size() == size_t(width) * height * 2; }
    void clear() {
        width = height = 0;
        data.clear();
        data.shrink_to_fit();
        has_green = false;
    }
};
FoliageGateMap build_foliage_gate(const float *rgb, uint32_t width, uint32_t height,
                                  bool linear_prophoto = false);
Image16 apply_edits(const uint16_t *rgba, uint32_t width, uint32_t height, uint32_t stride,
                    const spk::Json &edits, bool transparent_frame = false,
                    const FoliageGateMap *foliage_gate = nullptr,
                    const std::string &resources = "",
                    PreviewAnalysis *analysis = nullptr,
                    bool analysis_only = false);
spk::Json output_dimensions(uint32_t width, uint32_t height, const spk::Json &edits);
void write_image(const Image16 &, const std::string &path, const std::string &format,
                 const std::string &resources, const spk::Json &edits);
} // namespace mobile
