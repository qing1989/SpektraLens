// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
#pragma once
#include "json.hpp"
#include <array>
#include <cstdint>
#include <functional>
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
FoliageGateMap build_foliage_gate_srgb16(const uint16_t *rgba, uint32_t width, uint32_t height,
                                         uint32_t stride);
void parallel_for(uint32_t count, uint32_t chunk,
                  const std::function<void(uint32_t, uint32_t)> &fn);
// Each row must be independent. RAW area downscaling visits all source pixels,
// so use the input work estimate even for a small destination.
template <typename Fn>
void for_each_row(uint32_t rows, uint32_t width, const Fn &fn, uint64_t source_pixels = 0) {
    if (rows < 64 || (source_pixels < 2000000ull && uint64_t(rows) * width < 2000000ull)) {
        for (uint32_t y = 0; y < rows; ++y) fn(y);
        return;
    }
    parallel_for(rows, 16u, [&](uint32_t y0, uint32_t y1) {
        for (uint32_t y = y0; y < y1; ++y) fn(y);
    });
}

float film_strength_ratio(const spk::Json &edits);
// The optional original is the ungraded sRGB16 source, before orientation/crop edits.
Image16 apply_edits(const uint16_t *rgba, uint32_t width, uint32_t height, uint32_t stride,
                    const spk::Json &edits, bool transparent_frame = false,
                    const FoliageGateMap *foliage_gate = nullptr,
                    const std::string &resources = "",
                    PreviewAnalysis *analysis = nullptr,
                    bool analysis_only = false, const Image16 *original = nullptr);
struct HdrExportResult {
    Image16 sdr;
    uint32_t gain_width = 0, gain_height = 0;
    std::vector<uint8_t> gain_gray8;
};
/**
 * Single-pass SDR edit plus parallel 1/4-resolution 8-bit grayscale gain map.
 * `apply_edits` stays byte-identical; HDR avoids allocating a second full-size
 * 16-bit buffer and avoids recomputing the edit pipeline.
 */
HdrExportResult apply_edits_hdr_gainmap(const uint16_t *src_sdr, const uint16_t *src_hdr,
                                        uint32_t width, uint32_t height, uint32_t stride,
                                        const spk::Json &edits, double ratio_max,
                                        bool transparent_frame = false,
                                        const FoliageGateMap *foliage_gate = nullptr,
                                        const std::string &resources = "",
                                        bool synthetic_highlight = false, const Image16 *original = nullptr);
bool is_identity_edits(const spk::Json &edits, const FoliageGateMap *foliage_gate = nullptr);
spk::Json output_dimensions(uint32_t width, uint32_t height, const spk::Json &edits);
void write_image_strided(const uint16_t *rgba, uint32_t width, uint32_t height, uint32_t stride,
                         const std::string &path, const std::string &format,
                         const std::string &resources, const spk::Json &edits);
void write_image_strided_fd(const uint16_t *rgba, uint32_t width, uint32_t height, uint32_t stride,
                            int fd, const std::string &format,
                            const std::string &resources, const spk::Json &edits,
                            std::string *out_sha256 = nullptr,
                            uint64_t *out_bytes = nullptr);
void write_image(const Image16 &, const std::string &path, const std::string &format,
                 const std::string &resources, const spk::Json &edits);
/**
 * Streams packed 8-bit sRGB RGB (`sdr.width * sdr.height * 3`), the raw
 * grayscale gain map (`gain_width * gain_height`), and the EXIF TIFF payload.
 */
void write_hdr_layers(const HdrExportResult &hdr, const std::string &rgb8_path,
                      const std::string &gain_path, const std::string &exif_path,
                      const spk::Json &edits);
} // namespace mobile
