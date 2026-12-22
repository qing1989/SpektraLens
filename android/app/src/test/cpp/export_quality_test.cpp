// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
#include "edit_pipeline.hpp"
#include "film_border.hpp"
#include "output.hpp"
#include "params.hpp"
#include "profile.hpp"
#include "stb_image.h"
#include <algorithm>
#include <cmath>
#include <fcntl.h>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <iterator>
#include <stdexcept>
#include <unistd.h>

namespace {
void check(bool condition, const std::string &message) {
    if (!condition) throw std::runtime_error(message);
}

std::vector<uint8_t> read(const std::filesystem::path &path) {
    std::ifstream input(path, std::ios::binary);
    check(bool(input), "Cannot read " + path.string());
    return {std::istreambuf_iterator<char>(input), std::istreambuf_iterator<char>()};
}

int first_quantizer(const std::vector<uint8_t> &bytes) {
    size_t position = 2;
    while (position + 5 < bytes.size()) {
        check(bytes[position] == 0xff, "Malformed JPEG marker");
        uint8_t marker = bytes[position + 1];
        size_t length = (size_t(bytes[position + 2]) << 8) | bytes[position + 3];
        check(length >= 2 && position + 2 + length <= bytes.size(), "Malformed JPEG segment");
        if (marker == 0xdb) return bytes[position + 5];
        if (marker == 0xda || marker == 0xd9) break;
        position += length + 2;
    }
    throw std::runtime_error("Missing JPEG quantization table");
}

uint32_t big32(const std::vector<uint8_t> &bytes, size_t offset) {
    return (uint32_t(bytes.at(offset)) << 24) | (uint32_t(bytes.at(offset + 1)) << 16)
        | (uint32_t(bytes.at(offset + 2)) << 8) | bytes.at(offset + 3);
}

uint16_t little16(const std::vector<uint8_t> &bytes, size_t offset) {
    return bytes.at(offset) | (uint16_t(bytes.at(offset + 1)) << 8);
}

uint32_t little32(const std::vector<uint8_t> &bytes, size_t offset) {
    return little16(bytes, offset) | (uint32_t(little16(bytes, offset + 2)) << 16);
}

size_t exif_payload(const std::vector<uint8_t> &bytes, const std::string &format) {
    if (format == "tiff") return 0;
    if (format == "png") {
        for (size_t pos = 8; pos + 12 <= bytes.size(); pos += 12 + big32(bytes, pos))
            if (std::string(bytes.begin() + pos + 4, bytes.begin() + pos + 8) == "eXIf")
                return pos + 8;
    } else {
        for (size_t pos = 2; pos + 10 <= bytes.size();) {
            const auto marker = bytes[pos + 1];
            if (marker == 0xda || marker == 0xd9) break;
            const size_t length = (size_t(bytes[pos + 2]) << 8) | bytes[pos + 3];
            check(length >= 2, "Malformed JPEG EXIF fixture");
            if (marker == 0xe1 && std::string(bytes.begin() + pos + 4, bytes.begin() + pos + 8) == "Exif")
                return pos + 10;
            pos += 2 + length;
        }
    }
    throw std::runtime_error("Missing EXIF block in " + format);
}

size_t tiff_entry(const std::vector<uint8_t> &bytes, size_t directory, uint16_t tag) {
    for (size_t i = 0; i < little16(bytes, directory); ++i) {
        const size_t entry = directory + 2 + i * 12;
        if (little16(bytes, entry) == tag) return entry;
    }
    return 0;
}

void check_focal_exif(const mobile::Image16 &image, const std::filesystem::path &directory,
                      const std::string &resources) {
    for (const std::string format : {"jpeg", "png", "tiff"})
        for (unsigned mask = 0; mask < 4; ++mask) {
            auto edits = spk::Json::object();
            if (mask & 1) edits.set("source_focal_mm", spk::Json(9.2));
            if (mask & 2) edits.set("source_focal_35mm", spk::Json(70.0));
            auto path = directory / ("focal-" + std::to_string(mask) + "." + format);
            mobile::write_image(image, path.string(), format, resources, edits);
            const auto bytes = read(path);
            const size_t base = exif_payload(bytes, format);
            check(little16(bytes, base) == 0x4949, "Unexpected EXIF byte order");
            const size_t pointer = tiff_entry(bytes, base + little32(bytes, base + 4), 0x8769);
            check(pointer != 0, "Missing EXIF IFD");
            const size_t ifd = base + little32(bytes, pointer + 8);
            const size_t actual = tiff_entry(bytes, ifd, 0x920a);
            const size_t equivalent = tiff_entry(bytes, ifd, 0xa405);
            check(bool(actual) == bool(mask & 1), "Wrong actual focal-length presence in " + format);
            check(bool(equivalent) == bool(mask & 2), "Wrong 35mm focal-length presence in " + format);
            if (actual) {
                const size_t value = base + little32(bytes, actual + 8);
                check(little16(bytes, actual + 2) == 5 && little32(bytes, value) == 920
                      && little32(bytes, value + 4) == 100, "Actual focal length altered");
            }
            if (equivalent)
                check(little16(bytes, equivalent + 2) == 3 && little16(bytes, equivalent + 8) == 70,
                      "35mm equivalent focal length altered");
        }
    std::cout << "JPEG/PNG16/TIFF16: independent actual and 35mm focal lengths\n";
}

void check_tiff(const std::vector<uint8_t> &bytes, uint32_t width, uint32_t height) {
    check(bytes.at(0) == 'I' && bytes.at(1) == 'I', "Expected little-endian TIFF");
    size_t directory = little32(bytes, 4);
    int found = 0;
    for (size_t index = 0; index < little16(bytes, directory); index++) {
        size_t entry = directory + 2 + index * 12;
        uint16_t tag = little16(bytes, entry);
        uint32_t value = little32(bytes, entry + 8);
        if (tag == 256) { check(value == width, "TIFF width changed"); found++; }
        if (tag == 257) { check(value == height, "TIFF height changed"); found++; }
        if (tag == 258) {
            check(little32(bytes, entry + 4) == 3, "TIFF RGB channels changed");
            for (size_t channel = 0; channel < 3; channel++)
                check(little16(bytes, value + channel * 2) == 16, "TIFF must remain 16 bit");
            found++;
        }
    }
    check(found == 3, "TIFF metadata incomplete");
}

void check_light_leak() {
    constexpr uint32_t width = 80, height = 100;
    auto render = [](uint32_t w, uint32_t h, const spk::Json &edits, uint16_t gray = 18000) {
        std::vector<uint16_t> source(size_t(w) * h * 4, gray);
        for (size_t i = 3; i < source.size(); i += 4) source[i] = 65535;
        return mobile::apply_edits(source.data(), w, h, w, edits);
    };
    const auto base = render(width, height, spk::Json::object());
    auto edits = spk::Json::object();
    edits.set("light_leak_seed", spk::Json(42.0));
    edits.set("light_leak_amount", spk::Json(0.0));
    check(render(width, height, edits).rgba == base.rgba, "Disabled leak changed pixels");

    edits.set("light_leak_amount", spk::Json(25.0));
    const auto warm = render(width, height, edits);
    check(warm.width == width && warm.height == height, "Leak changed photo dimensions");
    check(warm.rgba == render(width, height, edits).rgba, "Same leak seed changed");
    const auto white = render(width, height, spk::Json::object(), 65535);
    check(render(width, height, edits, 65535).rgba == white.rgba, "Leak altered white highlights");
    const auto large = render(width * 3, height * 3, edits);
    size_t tinted = 0, visible25 = 0;
    for (uint32_t y = 0; y < height; ++y)
        for (uint32_t x = 0; x < width; ++x) {
            const size_t i = (size_t(y) * width + x) * 4;
            const size_t large_i = (size_t(y * 3 + 1) * large.width + x * 3 + 1) * 4;
            tinted += warm.rgba[i] > warm.rgba[i + 1];
            visible25 += int(warm.rgba[i]) - int(warm.rgba[i + 2]) > 1500;
            for (int c = 0; c < 3; ++c)
                check(std::abs(int(warm.rgba[i + c]) - int(large.rgba[large_i + c])) <= 1,
                      "Resizing moved or reshaped the leak");
        }
    check(tinted > width * height * 95 / 100, "Color leak must veil the whole frame");
    // The slider uses a square-root response so 25% must already read as a
    // visible veil, not as a barely perceptible edge tint.
    check(visible25 > width * height / 2, "25% color leak is too faint");
    auto band = [&](int x0, int x1, int y0, int y1) {
        long sum = 0;
        for (int y = y0; y < y1; ++y)
            for (int x = x0; x < x1; ++x) {
                const size_t i = (size_t(y) * width + x) * 4;
                sum += int(warm.rgba[i]) - int(warm.rgba[i + 2]);
            }
        return double(sum) / ((x1 - x0) * (y1 - y0));
    };
    const size_t middle = (size_t(height / 2) * width + width / 2) * 4;
    check(warm.rgba[middle] != base.rgba[middle], "Full-frame veil missing at centre");
    const double centreTint = band(width * 2 / 5, width * 3 / 5, height * 2 / 5, height * 3 / 5);
    const double edgeTint = std::max({band(0, width / 10, 0, height),
                                      band(width - width / 10, width, 0, height),
                                      band(0, width, 0, height / 10),
                                      band(0, width, height - height / 10, height)});
    check(edgeTint > centreTint * 1.5, "Veil lacks a brighter entry edge");

    edits.set("light_leak_seed", spk::Json(198.0));
    check(render(width, height, edits).rgba != warm.rgba, "Changing seed did not alter the leak");
    edits.set("light_leak_monochrome", spk::Json(true));
    const auto mono = render(width, height, edits);
    check(mono.rgba != base.rgba, "Black-and-white leak was skipped");
    for (size_t i = 0; i < mono.rgba.size(); i += 4)
        check(mono.rgba[i] == mono.rgba[i + 1] && mono.rgba[i] == mono.rgba[i + 2],
              "Leak added color in black and white");

    edits.set("edge_style", spk::Json(std::string("clean_white")));
    const auto framed = render(width, height, edits);
    edits.set("light_leak_amount", spk::Json(0.0));
    const auto framed_base = render(width, height, edits);
    check(framed.width > width && framed.height > height, "Frame was not rendered");
    const auto margin = (framed.width - width) / 2;
    for (uint32_t y = 0; y < framed.height; ++y)
        for (uint32_t x = 0; x < framed.width; ++x) {
            if (x >= margin && x < margin + width && y >= margin && y < margin + height) continue;
            const size_t i = (size_t(y) * framed.width + x) * 4;
            check(std::equal(framed.rgba.data() + i, framed.rgba.data() + i + 4,
                             framed_base.rgba.data() + i), "Leak extended into the frame");
        }
    edits = spk::Json::object();
    edits.set("light_leak_seed", spk::Json(42.0));
    edits.set("light_leak_amount", spk::Json(80.0));
    const uint16_t pale = 58982;
    const auto paleColor = render(width, height, edits, pale);
    size_t visibleTint = 0;
    for (size_t i = 0; i < paleColor.rgba.size(); i += 4)
        visibleTint += int(paleColor.rgba[i]) - paleColor.rgba[i + 2] > 1500;
    check(visibleTint > width * height / 25, "Strong color leak is too faint on a pale photo");
    const auto strongColor = render(width, height, edits);
    edits.set("light_leak_mode", spk::Json(std::string("first_roll")));
    const auto firstRoll = render(width, height, edits);
    const auto rollLarge = render(width * 3, height * 3, edits);
    check(firstRoll.rgba != strongColor.rgba, "First roll used the color-leak shape");
    check(firstRoll.rgba == render(width, height, edits).rgba, "First-roll seed changed");
    size_t burned = 0;
    for (uint32_t y = 0; y < height; ++y)
        for (uint32_t x = 0; x < width; ++x) {
            const size_t i = (size_t(y) * width + x) * 4;
            const size_t wide = (size_t(y * 3 + 1) * rollLarge.width + x * 3 + 1) * 4;
            burned += firstRoll.rgba[i] > 64000 && firstRoll.rgba[i + 2] > 54000;
            for (int c = 0; c < 3; ++c)
                check(std::abs(int(firstRoll.rgba[i + c]) - int(rollLarge.rgba[wide + c])) <= 1,
                      "Resizing moved the first-roll boundary");
        }
    check(burned > width * height / 8, "First roll has no broad pale core");
    check(firstRoll.rgba[middle] == base.rgba[middle], "First roll reached the photo centre");
    edits.set("light_leak_monochrome", spk::Json(true));
    const auto monoRoll = render(width, height, edits);
    for (size_t i = 0; i < monoRoll.rgba.size(); i += 4)
        check(monoRoll.rgba[i] == monoRoll.rgba[i + 1] && monoRoll.rgba[i] == monoRoll.rgba[i + 2],
              "First roll tinted the monochrome image");
    edits.set("light_leak_monochrome", spk::Json(false));
    edits.set("edge_amount", spk::Json(15.0));
    for (const std::string mode : {"color", "first_roll"})
        for (const std::string style : {"135_black", "135_warm", "135_bw_silver", "120_medium",
                                        "4x5_sheet", "slide_mount", "clean_white", "instant"}) {
            edits.set("light_leak_mode", spk::Json(mode));
            edits.set("edge_style", spk::Json(style));
            edits.set("light_leak_amount", spk::Json(0.0));
            const auto without = render(width, height, edits);
            edits.set("light_leak_amount", spk::Json(80.0));
            const auto with = render(width, height, edits);
            const mobile::FrameLayout layout(width, height, edits);
            const auto left = uint32_t(layout.left), top = uint32_t(layout.top);
            const bool strip = style.starts_with("135_");
            size_t changedBorder = 0, holes = 0;
            for (uint32_t y = 0; y < with.height; ++y)
                for (uint32_t x = 0; x < with.width; ++x) {
                    const size_t i = (size_t(y) * with.width + x) * 4;
                    if (x >= left && x < left + width && y >= top && y < top + height) {
                        // Material and gate shading are confined to the image edge.
                        const uint32_t rim = style == "slide_mount" ? 20 : 3;
                        if (layout.film != mobile::FilmBorder::None
                            && (x < left + rim || x >= left + width - rim
                                || y < top + rim || y >= top + height - rim)) continue;
                        const size_t j = (size_t(y - top) * width + x - left) * 4;
                        const auto &photo = mode == "color" ? strongColor : firstRoll;
                        check(std::equal(with.rgba.data() + i, with.rgba.data() + i + 4,
                                         photo.rgba.data() + j), "Frame changed the photo leak");
                        continue;
                    }
                    const bool changed = !std::equal(with.rgba.data() + i, with.rgba.data() + i + 4,
                                                     without.rgba.data() + i);
                    changedBorder += changed;
                    if (strip && without.rgba[i] == 223 * 257 && without.rgba[i + 2] == 204 * 257) {
                        check(!changed, "Leak tinted a perforation");
                        ++holes;
                    }
                }
            check((changedBorder > 0) == layout.acetate(), "Leak must extend only onto acetate");
            if (strip) check(holes > 0, "Perforation fixture did not find a hole");
        }
    std::cout << "Light leak: neutral off, repeatable seed, full-frame veil, entry edge, highlights, monochrome and frame\n";
}

void check_highlight_expansion() {
    auto eval_gray = [](uint8_t srgb, const spk::Json &edits) -> double {
        uint16_t v = uint16_t(srgb) * 257;
        uint16_t px[4] = {v, v, v, 65535};
        auto out = mobile::apply_edits(px, 1, 1, 1, edits);
        check(out.rgba[0] == out.rgba[1] && out.rgba[1] == out.rgba[2],
              "Highlight expansion altered neutral balance");
        return out.rgba[0] / 257.0;
    };
    // Silver monochrome paper shoulder expansion: shadows/midtones exact, paper white ~222 -> ~250, strictly monotonic.
    auto silver = spk::Json::object();
    silver.set("silver_highlight_edr", spk::Json(true));
    check(eval_gray(60, silver) == 60.0, "Silver EDR altered shadow");
    check(eval_gray(118, silver) == 118.0, "Silver EDR altered mid-gray");
    check(eval_gray(165, silver) == 165.0, "Silver EDR altered upper midtone");
    const double paper_white = eval_gray(222, silver);
    check(paper_white >= 248.0 && paper_white <= 253.0, "Silver EDR did not lift paper white to ~250");
    double prev = -1.0;
    for (int v = 0; v <= 255; ++v) {
        double cur = eval_gray(uint8_t(v), silver);
        check(cur >= prev, "Silver EDR lost monotonicity");
        prev = cur;
    }
    // Positive highlights slider: lifts dull snow strongly without washing shadows or midtones, strictly monotonic.
    auto hi_up = spk::Json::object();
    hi_up.set("grade_highlights", spk::Json(100.0));
    check(eval_gray(60, hi_up) == 60.0, "Positive highlights washed shadows");
    check(eval_gray(118, hi_up) <= 123.0, "Positive highlights bled too far into mid-gray");
    const double snow = eval_gray(210, hi_up);
    check(snow >= 235.0 && snow <= 246.0, "Positive highlights +100 did not lift dull snow enough");
    const double bright = eval_gray(240, hi_up);
    check(bright > snow && bright < 254.5, "Positive highlights clipped bright snow");
    // Negative highlights slider still pulls highlights down.
    auto hi_down = spk::Json::object();
    hi_down.set("grade_highlights", spk::Json(-100.0));
    check(eval_gray(210, hi_down) <= 180.0, "Negative highlights lost recovery range");
    std::cout << "Highlight expansion: silver EDR shoulder and enhanced positive highlights slider passed\n";
}

void check_film_border() {
    for (const bool portrait : {false, true}) {
        const uint32_t w = portrait ? 200 : 300, h = portrait ? 300 : 200;
        std::vector<uint16_t> source(size_t(w) * h * 4, 32000);
        for (const std::string style : {"135_black", "135_warm", "135_bw_silver", "slide_mount",
                                        "120_medium", "4x5_sheet"}) {
            auto edits = spk::Json::object();
            edits.set("edge_style", spk::Json(style));
            const auto result = mobile::apply_edits(source.data(), w, h, w, edits, true);
            const auto flattened = mobile::apply_edits(source.data(), w, h, w, edits);
            const auto dimensions = mobile::output_dimensions(w, h, edits);
            check(dimensions.at("width").as_int() == int(result.width)
                  && dimensions.at("height").as_int() == int(result.height), "Film dimensions differ");
            check(result.has_alpha && !flattened.has_alpha, "Incorrect film rendering mode");
            const mobile::FrameLayout layout(w, h, edits);
            const auto pixel = [&](int x, int y) {
                return result.rgba.data() + (size_t(y) * result.width + x) * 4;
            };
            const auto *center = pixel(layout.left + w / 2, layout.top + h / 2);
            check(center[0] == 32000 && center[3] == 65535, "Transparent frame changed photo centre");
            for (size_t i = 0; i < result.rgba.size(); i += 4) {
                const float alpha = result.rgba[i + 3] / 65535.f;
                constexpr int backing[] = {223 * 257, 216 * 257, 204 * 257};
                check(flattened.rgba[i + 3] == 65535, "Film export must be opaque RGB");
                for (int k = 0; k < 3; ++k) {
                    const long composite = std::lround(result.rgba[i + k] * alpha
                                                       + backing[k] * (1.f - alpha));
                    check(std::abs(flattened.rgba[i + k] - composite) <= 1, "Film matte changed the composite");
                }
            }

            if (style.starts_with("135_")) {
                check(portrait ? layout.left > layout.top : layout.top > layout.left,
                      "Film rails on the wrong sides");
                const int rail = portrait ? layout.left : layout.top;
                const int across = portrait ? result.width : result.height;
                const int along = portrait ? result.height : result.width;
                for (int row : {int(rail * .43f), across - 1 - int(rail * .43f)}) {
                    int holes = 0;
                    bool previous = false;
                    for (int pos = 0; pos < along; ++pos) {
                        const bool inHole = (portrait ? pixel(row, pos) : pixel(pos, row))[3] == 0;
                        if (inHole && !previous) ++holes;
                        previous = inHole;
                    }
                    check(holes == 8, "Expected eight fully transparent perforations per film rail");
                }
                const int u = portrait ? layout.top : layout.left;
                const auto *base = portrait ? pixel(int(rail * .48f), u)
                                            : pixel(u, int(rail * .48f));
                check(style == "135_bw_silver" ? base[3] > 43000 && base[3] < 58000 : base[3] == 65535,
                      "Incorrect acetate transmissivity");
            } else if (style == "slide_mount") {
                check(result.width == result.height, "Ordinary photos should have square slide mounts");
                const auto *card = pixel(layout.left + w / 2, layout.top / 4);
                check(card[0] > 53000 && card[0] > card[2] && card[3] == 65535, "Ivory mount must be solid");
            } else if (style == "120_medium") {
                int notches = 0;
                bool previous = false;
                for (int y = layout.top; y < layout.top + int(h); ++y) {
                    const auto *p = pixel(layout.left - 1, y);
                    const bool gate = p[0] >= 27000;
                    if (gate && !previous) ++notches;
                    previous = gate;
                    check(p[3] == 65535, "Medium-format gate must have no transparent holes");
                }
                check(notches == 2, "Expected two V-shaped gate marks");
            } else {
                check(layout.top > layout.bottom, "Missing asymmetric sheet holder");
                int cutouts = 0;
                bool previous = false;
                for (int x = result.width / 2; x < int(result.width) - 2; ++x) {
                    const bool transparent = pixel(x, 1)[3] == 0;
                    if (transparent && !previous) ++cutouts;
                    previous = transparent;
                }
                check(cutouts == 3, "Sheet notch code must open through the top edge");
            }
        }
    }

    // Slide mount: portrait and square mounts must keep stamps, lettering and red dot clear of the embossed groove.
    for (const auto [w, h] : std::vector<std::pair<uint32_t, uint32_t>>{{600, 800}, {600, 600}}) {
        std::vector<uint16_t> source(size_t(w) * h * 4, 32000);
        for (const double amount : {2.0, 6.0, 15.0}) {
            auto edits = spk::Json::object();
            edits.set("edge_style", spk::Json(std::string("slide_mount")));
            edits.set("edge_amount", spk::Json(amount));
            edits.set("edge_frame_number", spk::Json(36.0));
            const auto result = mobile::apply_edits(source.data(), w, h, w, edits, true);
            const mobile::FrameLayout layout(w, h, edits);
            const float pad = float(std::min({layout.left, layout.right, layout.top, layout.bottom}));
            const float rim_w = std::max(1.f, pad * .048f);
            const float lip = std::max(1.f, pad * .27f);
            const int groove_end = int(std::ceil(lip + 2.4f * rim_w));
            // Any red stamp or dark deboss overlapping the embossed groove drops green/blue far below ivory.
            for (int y = 0; y <= groove_end; ++y) {
                for (const int row : {y, int(result.height) - 1 - y}) {
                    for (uint32_t x = uint32_t(groove_end); x + uint32_t(groove_end) < result.width; ++x) {
                        const auto *p = result.rgba.data() + (size_t(row) * result.width + x) * 4;
                        if (p[3] < 65535) continue;
                        check(p[1] > 46000 && int(p[0]) - int(p[2]) < 9000,
                              "Slide mount lettering or dot overlapped the embossed groove");
                    }
                }
            }
        }
    }

    // 4x5 sheet: V-notch rim highlight must decay smoothly below the tip without a bounding-box cliff.
    {
        const uint32_t w = 1600, h = 1200;
        std::vector<uint16_t> source(size_t(w) * h * 4, 32000);
        auto edits = spk::Json::object();
        edits.set("edge_style", spk::Json(std::string("4x5_sheet")));
        edits.set("edge_amount", spk::Json(6.0));
        const auto result = mobile::apply_edits(source.data(), w, h, w, edits, true);
        const mobile::FrameLayout layout(w, h, edits);
        const float pitch = std::min(layout.top * .58f, result.width * .067f);
        const float right = result.width - std::max(pitch, layout.right * .65f);
        const float depth = pitch * .90f;
        const float rim = std::max(.55f, pitch * .10f);
        const int vx = int(std::lround(right - pitch));
        const int y0 = int(std::floor(depth)) + 1;
        const int y1 = std::min(int(result.height) - 2, int(std::ceil(depth + rim + 4)));
        int maxDrop = 0;
        for (int y = y0; y < y1; ++y) {
            const int cur = int(result.rgba[(size_t(y) * result.width + vx) * 4]);
            const int next = int(result.rgba[(size_t(y + 1) * result.width + vx) * 4]);
            maxDrop = std::max(maxDrop, cur - next);
        }
        check(maxDrop < 12 * 257, "4x5 sheet V-notch highlight has a sharp bounding-box cutoff");
        const int tailR = int(result.rgba[(size_t(y1) * result.width + vx) * 4]) / 257;
        check(tailR < 26, "4x5 sheet V-notch highlight failed to fade to acetate base");
    }

    std::cout << "Film borders: both 135 colours plus silver, slide, 120 and sheet. Alpha, mattes and dimensions\n";
}

void check_date_imprint() {
    constexpr uint32_t width = 1200, height = 900;
    constexpr float glyphHeight = 28;
    constexpr int inset = 31;
    std::vector<uint16_t> source(size_t(width) * height * 4, 12000);
    for (size_t i = 3; i < source.size(); i += 4) source[i] = 65535;
    auto edits = spk::Json::object();
    edits.set("date_enabled", spk::Json(true));
    edits.set("date_corner", spk::Json(std::string("top_left")));
    auto render = [&](const std::string &text) {
        edits.set("date_text", spk::Json(text));
        return mobile::apply_edits(source.data(), width, height, width, edits);
    };
    const auto digits = render("0123456789");
    auto coreHeight = [&](const mobile::Image16 &image, int left, int right) {
        int top = height, bottom = -1;
        for (int y = inset - 2; y < inset + int(glyphHeight) + 2; ++y)
            for (int x = left; x < right; ++x)
                if (image.rgba[(size_t(y) * width + x) * 4] > 43000) {
                    top = std::min(top, y);
                    bottom = std::max(bottom, y);
                }
        return bottom < top ? 0 : bottom - top + 1;
    };
    for (int digit = 0; digit < 10; ++digit) {
        const int left = int(inset + digit * (.77f * glyphHeight));
        const int right = left + int(.69f * glyphHeight);
        const int measured = coreHeight(digits, left, right);
        check(std::abs(measured - int(glyphHeight)) <= 1,
              "Date digit " + std::to_string(digit) + " height: " + std::to_string(measured));
    }
    const auto shortDate = render("'26 11 21");
    check(shortDate.rgba == render("’26 11 21").rgba, "Curly year apostrophe changed the imprint");
    const int apostrophe = coreHeight(shortDate, inset, inset + 5);
    check(apostrophe >= 4 && apostrophe <= 8, "Missing or oversized year apostrophe");
    // Enhanced optical halation must visibly glow warm red-orange 6px outside digit '0' without clipping at far margin.
    const auto *halo = &digits.rgba[(size_t(inset + 14) * width + (inset - 6)) * 4];
    check(halo[0] > 18000 && int(halo[0]) - int(halo[2]) > 5000,
          "Date imprint halation glow is too weak outside strokes");
    const auto *farEdge = &digits.rgba[(size_t(inset + 14) * width + (inset + 260)) * 4];
    check(farEdge[0] == 12000 && farEdge[1] == 12000 && farEdge[2] == 12000,
          "Date imprint halation leaked beyond margin");
    check(render("2026.11.21").rgba != source, "Legacy dotted date did not render");
}

void check_foliage_guard() {
    auto make_solid_rgb = [](uint8_t r, uint8_t g, uint8_t b, uint32_t w, uint32_t h) {
        std::vector<float> rgb(size_t(w) * h * 3);
        for (size_t i = 0; i < size_t(w) * h; ++i) {
            rgb[i * 3 + 0] = r / 255.f;
            rgb[i * 3 + 1] = g / 255.f;
            rgb[i * 3 + 2] = b / 255.f;
        }
        return rgb;
    };
    auto make_solid_rgba16 = [](uint8_t r, uint8_t g, uint8_t b, uint32_t w, uint32_t h) {
        std::vector<uint16_t> px(size_t(w) * h * 4);
        for (size_t i = 0; i < size_t(w) * h; ++i) {
            px[i * 4 + 0] = uint16_t(r) * 257;
            px[i * 4 + 1] = uint16_t(g) * 257;
            px[i * 4 + 2] = uint16_t(b) * 257;
            px[i * 4 + 3] = 65535;
        }
        return px;
    };

    // 1. Yellowed spring leaf recovers cleanly toward natural green (G > R).
    {
        const auto src_rgb = make_solid_rgb(142, 178, 84, 8, 8);
        const auto gate = mobile::build_foliage_gate(src_rgb.data(), 8, 8, false);
        check(gate.active(), "Spring leaf must activate foliage gate");
        const auto sim_yellowed = make_solid_rgba16(185, 152, 62, 8, 8);
        const auto out = mobile::apply_edits(sim_yellowed.data(), 8, 8, 8, spk::Json::object(),
                                             false, &gate);
        const int r = (out.rgba[0] + 128) / 257;
        const int g = (out.rgba[1] + 128) / 257;
        const int b = (out.rgba[2] + 128) / 257;
        check(g > r + 10 && std::abs(r - 152) <= 2 && std::abs(g - 165) <= 2 && std::abs(b - 83) <= 2,
              "Yellowed spring leaf did not match expected Oklab recovery: "
                  + std::to_string(r) + "," + std::to_string(g) + "," + std::to_string(b));

        // Cool-shifted green must remain untouched (preserves Fuji cool greens).
        const auto sim_cool = make_solid_rgba16(96, 184, 118, 8, 8);
        const auto out_cool = mobile::apply_edits(sim_cool.data(), 8, 8, 8, spk::Json::object(),
                                                  false, &gate);
        check(out_cool.rgba == sim_cool, "Foliage guard altered cool-shifted green");

        // Monochrome silver EDR must bypass foliage guard completely.
        auto mono_edits = spk::Json::object();
        mono_edits.set("silver_highlight_edr", spk::Json(true));
        const auto out_mono_guard = mobile::apply_edits(sim_yellowed.data(), 8, 8, 8, mono_edits,
                                                        false, &gate);
        const auto out_mono_plain = mobile::apply_edits(sim_yellowed.data(), 8, 8, 8, mono_edits,
                                                        false, nullptr);
        check(out_mono_guard.rgba == out_mono_plain.rgba,
              "Silver monochrome path must bypass foliage guard");
    }

    // 2. Zero collateral damage (exact bit equality) on skin, yellow flowers, golden hour,
    //    pink petals, blue sky, and neutral gray.
    {
        const std::array<uint8_t, 3> swatches[] = {
            {216, 168, 142}, // Light Skin
            {186, 130, 102}, // Medium Skin
            {235, 198,  42}, // Yellow Flower
            {232, 162,  68}, // Golden Hour
            {222,  52, 110}, // Pink Petal
            { 38, 128, 212}, // Blue Sky
            {128, 128, 128}, // Neutral Gray
        };
        for (const auto &sw : swatches) {
            const auto src_rgb = make_solid_rgb(sw[0], sw[1], sw[2], 4, 4);
            const auto gate = mobile::build_foliage_gate(src_rgb.data(), 4, 4, false);
            check(!gate.active(), "Non-foliage swatch unexpectedly activated foliage gate");
            const auto sim = make_solid_rgba16(185, 152, 62, 4, 4);
            const auto out = mobile::apply_edits(sim.data(), 4, 4, 4, spk::Json::object(),
                                                 false, &gate);
            check(out.rgba == sim, "Non-foliage swatch was modified by foliage guard");
        }
    }

    // 3. Scaled gate + 90-degree rotation maps green region to the exact transformed location.
    {
        const uint32_t sw = 16, sh = 16;
        std::vector<float> src_rgb(size_t(sw) * sh * 3);
        for (uint32_t y = 0; y < sh; ++y)
            for (uint32_t x = 0; x < sw; ++x) {
                const bool left = x < sw / 2;
                const size_t i = (size_t(y) * sw + x) * 3;
                src_rgb[i + 0] = (left ? 142 : 216) / 255.f;
                src_rgb[i + 1] = (left ? 178 : 168) / 255.f;
                src_rgb[i + 2] = (left ?  84 : 142) / 255.f;
            }
        const auto gate = mobile::build_foliage_gate(src_rgb.data(), sw, sh, false);
        check(gate.active(), "Half-green fixture must activate gate");

        // Downsampled rendered image (8x8 vs 16x16 gate) rotated 90 deg clockwise (turns=1):
        // left half of source (x < w/2) maps to top half of rotated output (y < h/2).
        const auto sim = make_solid_rgba16(185, 152, 62, 8, 8);
        auto rot = spk::Json::object();
        rot.set("geo_turns", spk::Json(1.0));
        const auto out = mobile::apply_edits(sim.data(), 8, 8, 8, rot, false, &gate);
        const auto *top_px = &out.rgba[(size_t(1) * 8 + 4) * 4];
        const auto *bot_px = &out.rgba[(size_t(6) * 8 + 4) * 4];
        check(top_px[1] > top_px[0], "Rotated green half was not guarded at top");
        check(bot_px[0] == 185 * 257 && bot_px[1] == 152 * 257 && bot_px[2] == 62 * 257,
              "Rotated skin half was altered by foliage guard");
    }

    // 4. Linear ProPhoto RGB input (RAW path) matches sRGB green gating and rejects skin/yellow.
    {
        // Inverse of SpektraLab's ProPhoto->sRGB matrix applied to linear sRGB spring leaf (142,178,84)
        // produces approx ProPhoto linear (0.296, 0.409, 0.138); pure green ProPhoto (0.15, 0.45, 0.10) is vivid foliage.
        const std::vector<float> raw_green = {0.296f, 0.409f, 0.138f, 0.296f, 0.409f, 0.138f,
                                              0.296f, 0.409f, 0.138f, 0.296f, 0.409f, 0.138f};
        const auto raw_gate = mobile::build_foliage_gate(raw_green.data(), 2, 2, true);
        check(raw_gate.active(), "Linear ProPhoto green leaf must activate foliage gate");
        const auto sim = make_solid_rgba16(185, 152, 62, 2, 2);
        const auto out = mobile::apply_edits(sim.data(), 2, 2, 2, spk::Json::object(),
                                             false, &raw_gate);
        check(out.rgba[1] > out.rgba[0], "Linear ProPhoto foliage gate did not recover green");

        // Warm skin in linear ProPhoto RGB must NOT trigger foliage gate.
        const std::vector<float> raw_skin = {0.52f, 0.36f, 0.26f, 0.52f, 0.36f, 0.26f,
                                             0.52f, 0.36f, 0.26f, 0.52f, 0.36f, 0.26f};
        const auto skin_gate = mobile::build_foliage_gate(raw_skin.data(), 2, 2, true);
        check(!skin_gate.active(), "Linear ProPhoto skin must not activate foliage gate");
    }

    // 5. Zero-grade fast path with mixed green foliage + non-foliage skin/sky in one 16x16 frame.
    {
        const uint32_t w = 16, h = 16;
        std::vector<float> src_rgb(size_t(w) * h * 3);
        std::vector<uint16_t> sim(size_t(w) * h * 4);
        for (uint32_t y = 0; y < h; ++y) {
            for (uint32_t x = 0; x < w; ++x) {
                const bool green_half = x < w / 2;
                const size_t idx3 = (size_t(y) * w + x) * 3;
                const size_t idx4 = (size_t(y) * w + x) * 4;
                if (green_half) {
                    src_rgb[idx3 + 0] = 142.f / 255.f;
                    src_rgb[idx3 + 1] = 178.f / 255.f;
                    src_rgb[idx3 + 2] = 84.f / 255.f;
                    sim[idx4 + 0] = 185 * 257;
                    sim[idx4 + 1] = 152 * 257;
                    sim[idx4 + 2] = 62 * 257;
                } else {
                    src_rgb[idx3 + 0] = (y < h / 2 ? 216.f : 38.f) / 255.f;
                    src_rgb[idx3 + 1] = (y < h / 2 ? 168.f : 128.f) / 255.f;
                    src_rgb[idx3 + 2] = (y < h / 2 ? 142.f : 212.f) / 255.f;
                    sim[idx4 + 0] = 216 * 257;
                    sim[idx4 + 1] = 168 * 257;
                    sim[idx4 + 2] = 142 * 257;
                }
                sim[idx4 + 3] = 65535;
            }
        }
        const auto gate = mobile::build_foliage_gate(src_rgb.data(), w, h, false);
        check(gate.active(), "Mixed foliage grid must activate gate");
        const auto out = mobile::apply_edits(sim.data(), w, h, w, spk::Json::object(), false, &gate);
        for (uint32_t y = 0; y < h; ++y) {
            for (uint32_t x = 0; x < w; ++x) {
                const size_t idx4 = (size_t(y) * w + x) * 4;
                if (x < w / 2) {
                    check(out.rgba[idx4 + 1] > out.rgba[idx4 + 0],
                          "Mixed foliage half lost green recovery");
                } else {
                    check(out.rgba[idx4 + 0] == sim[idx4 + 0]
                              && out.rgba[idx4 + 1] == sim[idx4 + 1]
                              && out.rgba[idx4 + 2] == sim[idx4 + 2],
                          "Zero-grade pass-through altered non-foliage pixel");
                }
            }
        }
    }

    std::cout << "Foliage guard: green recovery, cool-green & swatch isolation, rotation/scaling, ProPhoto RAW, and zero-grade fast path passed\n";
}

void check_film_cards(const std::string &resources) {
    for (const bool landscape : {true, false}) {
        const uint32_t w = landscape ? 900 : 600;
        const uint32_t h = landscape ? 600 : 800;
        std::vector<uint16_t> source(size_t(w) * h * 4, 28000);
        for (size_t i = 3; i < source.size(); i += 4) source[i] = 65535;
        for (const std::string style : {"film_card_white", "film_card_black"}) {
            auto edits = spk::Json::object();
            edits.set("edge_style", spk::Json(style));
            edits.set("film_stock", spk::Json(std::string(style == "film_card_white"
                                                              ? "fujifilm_c200"
                                                              : "cinestill_800t")));
            edits.set("card_date", spk::Json(std::string("2026.11.27")));
            const auto dims = mobile::output_dimensions(w, h, edits);
            const auto out = mobile::apply_edits(source.data(), w, h, w, edits, false, nullptr,
                                                 resources);
            check(dims.at("width").as_int() == int(out.width)
                      && dims.at("height").as_int() == int(out.height),
                  "Film card dimensions mismatch for " + style);
            check(!out.has_alpha, "Film card must be opaque");
            const mobile::FrameLayout layout(w, h, edits);
            if (style == "film_card_black" && landscape) {
                check(layout.right > layout.left * 4, "Black card landscape must have right sidebar");
                check(layout.bottom == layout.top, "Black card landscape must keep equal top/bottom margins");
            } else {
                check(layout.bottom > layout.top * 2, "Film card footer must be taller than top margin");
            }
            // Verify center photo pixel untouched
            const auto *center = &out.rgba[(size_t(layout.top + h / 2) * out.width + layout.left + w / 2) * 4];
            check(center[0] == 28000 && center[3] == 65535, "Film card altered photo center");

            // Verify canister + typography visibly painted on the card metadata zone (not blank!)
            const uint16_t bg_r = uint16_t(std::lround((style == "film_card_white" ? 248.f : 15.f) / 255.f * 65535.f));
            size_t painted = 0;
            const int x0 = (style == "film_card_black" && landscape) ? layout.left + int(w) + 6 : layout.left;
            const int x1 = (style == "film_card_black" && landscape) ? int(out.width) - 4 : layout.left + int(w);
            const int y0 = (style == "film_card_black" && landscape) ? layout.top : layout.top + int(h) + 4;
            const int y1 = (style == "film_card_black" && landscape) ? layout.top + int(h) : int(out.height) - 2;
            for (int y = y0; y < y1; ++y)
                for (int x = x0; x < x1; ++x) {
                    const auto *p = &out.rgba[(size_t(y) * out.width + x) * 4];
                    if (std::abs(int(p[0]) - int(bg_r)) > 4000) ++painted;
                }
            check(painted > 500, "Film card metadata/canister did not render for " + style);
        }
    }
    // Verify all 37 catalog canister PNGs exist on disk
    const std::array<const char *, 37> all_stocks = {
        "kodak_portra_160nc",
        "kodak_portra_400vc",
        "kodak_pro_image_100",
        "fujifilm_400",
        "fujifilm_eterna_250d",
        "fujifilm_eterna_vivid_160",
        "fujifilm_reala_500d",
        "fujifilm_astia_100f",
        "fujifilm_provia_400f",
        "kodak_double_x_5222",
        "kodak_tmax_p3200",
        "ilford_ortho_plus_80",
        "fujifilm_c200", "fujifilm_pro_400h", "fujifilm_xtra_400", "kodak_ektar_100",
        "kodak_gold_200", "kodak_portra_160", "kodak_portra_400", "kodak_portra_800",
        "kodak_portra_800_push1", "kodak_portra_800_push2", "kodak_ultramax_400",
        "fujifilm_provia_100f", "fujifilm_velvia_100", "kodak_ektachrome_100",
        "kodak_kodachrome_64", "cinestill_800t", "kodak_verita_200d", "kodak_vision3_50d",
        "kodak_vision3_200t", "kodak_vision3_250d", "kodak_vision3_500t",
        "fujifilm_neopan_acros_100_ii", "ilford_hp5_plus_400", "kodak_tmax_100", "kodak_tri_x_400"
    };
    for (const char *sid : all_stocks) {
        const auto p = std::filesystem::path(resources) / "canisters" / (std::string(sid) + ".png");
        check(std::filesystem::is_regular_file(p), "Missing bundled canister PNG: " + p.string());
    }
    check(std::filesystem::is_regular_file(std::filesystem::path(resources) / "canisters" / "inter_card.ttf"),
          "Missing bundled inter_card.ttf");
    std::cout << "Film cards: white & black cards (landscape/portrait), canister blit, typography, and 37 assets passed\n";
}

void check_seasonal_overlay(const std::string &resources) {
    const std::array<const char *, 6> overlays = {
        "xmas_doodle", "xmas_heartbeat", "xmas_snow",
        "ny_wish", "ny_fireworks", "ny_filmroll"
    };
    for (const char *id : overlays) {
        for (const char *suffix : {"_p.png", "_l.png"}) {
            const auto p = std::filesystem::path(resources) / "seasonal" / (std::string(id) + suffix);
            check(std::filesystem::is_regular_file(p), "Missing seasonal overlay PNG: " + p.string());
        }
    }
    for (const char *cid : {"seasonal_xmas.png", "seasonal_ny.png"}) {
        const auto p = std::filesystem::path(resources) / "canisters" / cid;
        check(std::filesystem::is_regular_file(p), "Missing seasonal canister PNG: " + p.string());
    }

    for (const char *id : overlays) {
        for (const bool landscape : {false, true}) {
            const uint32_t w = landscape ? 400 : 300;
            const uint32_t h = landscape ? 267 : 400;
            std::vector<uint16_t> dark(size_t(w) * h * 4, 16000);
            for (size_t i = 3; i < dark.size(); i += 4) dark[i] = 65535;
            auto edits = spk::Json::object();
            edits.set("seasonal_overlay", spk::Json(std::string(id)));
            const auto out = mobile::apply_edits(dark.data(), w, h, w, edits, false, nullptr, resources);
            check(out.width == w && out.height == h, "Seasonal overlay changed output dimensions");
            size_t perimeter_changed = 0;
            for (uint32_t y = 0; y < h; ++y) {
                for (uint32_t x = 0; x < w; ++x) {
                    const auto *px = &out.rgba[(size_t(y) * w + x) * 4];
                    if (px[0] != 16000 || px[1] != 16000 || px[2] != 16000) ++perimeter_changed;
                }
            }
            check(perimeter_changed > 2000, std::string("Seasonal overlay too faint or empty: ") + id);
            const auto *center = &out.rgba[(size_t(h / 2) * w + w / 2) * 4];
            check(center[0] == 16000 && center[1] == 16000 && center[2] == 16000,
                  std::string("Seasonal overlay altered center subject pixel: ") + id);

            // High-key photo stays bounded and lightens smoothly without flat clipping artifacts.
            std::vector<uint16_t> bright(size_t(w) * h * 4, 58000);
            for (size_t i = 3; i < bright.size(); i += 4) bright[i] = 65535;
            const auto out_bright = mobile::apply_edits(
                bright.data(), w, h, w, edits, false, nullptr, resources);
            size_t bright_changed = 0;
            for (size_t i = 0; i < out_bright.rgba.size(); i += 4) {
                if (out_bright.rgba[i] != 58000 || out_bright.rgba[i + 1] != 58000
                    || out_bright.rgba[i + 2] != 58000) {
                    ++bright_changed;
                }
            }
            check(bright_changed > 1000, std::string("Bright scene lost seasonal tint: ") + id);
            const auto *bright_center = &out_bright.rgba[(size_t(h / 2) * w + w / 2) * 4];
            check(bright_center[0] == 58000 && bright_center[1] == 58000 && bright_center[2] == 58000,
                  std::string("Bright center altered: ") + id);
        }

        // Thumb mode on 300x400 leaves top 50 and bottom 50 letterbox rows strictly untouched.
        std::vector<uint16_t> tall(size_t(300) * 400 * 4, 16000);
        for (size_t i = 3; i < tall.size(); i += 4) tall[i] = 65535;
        auto thumb_edits = spk::Json::object();
        thumb_edits.set("seasonal_overlay", spk::Json(std::string(id)));
        thumb_edits.set("seasonal_thumb_mode", spk::Json(true));
        const auto thumb_out = mobile::apply_edits(
            tall.data(), 300, 400, 300, thumb_edits, false, nullptr, resources);
        size_t inside_changed = 0;
        for (uint32_t y = 0; y < 400; ++y) {
            for (uint32_t x = 0; x < 300; ++x) {
                const auto *px = &thumb_out.rgba[(size_t(y) * 300 + x) * 4];
                const bool changed = px[0] != 16000 || px[1] != 16000 || px[2] != 16000;
                if (y < 50 || y >= 350) {
                    check(!changed, std::string("Thumb mode painted outside center square: ") + id);
                } else if (changed) {
                    ++inside_changed;
                }
            }
            const auto thumb_again = mobile::apply_edits(
                tall.data(), 300, 400, 300, thumb_edits, false, nullptr, resources);
            check(thumb_again.rgba == thumb_out.rgba,
                  std::string("Seasonal overlay Gamma22Luts/threading not deterministic: ") + id);
        }
        check(inside_changed > 1500, std::string("Thumb mode painted too little inside square: ") + id);
    }

    // Invalid / path-traversal seasonal_overlay must be rejected safely via allowlist.
    {
        std::vector<uint16_t> base(size_t(200) * 200 * 4, 24000);
        for (size_t i = 3; i < base.size(); i += 4) base[i] = 65535;
        auto bad = spk::Json::object();
        bad.set("seasonal_overlay", spk::Json(std::string("../evil")));
        const auto out = mobile::apply_edits(base.data(), 200, 200, 200, bad, false, nullptr, resources);
        check(out.rgba == base, "Invalid seasonal_overlay altered pixels");
    }

    // Seasonal film_card_white / film_card_black overrides + seasonal_xmas / seasonal_ny canisters.
    for (const bool landscape : {false, true}) {
        const uint32_t w = landscape ? 900 : 600;
        const uint32_t h = landscape ? 600 : 800;
        std::vector<uint16_t> src(size_t(w) * h * 4, 28000);
        for (size_t i = 3; i < src.size(); i += 4) src[i] = 65535;
        for (const std::string style : {"film_card_white", "film_card_black"}) {
            const bool is_ny = style == "film_card_black";
            auto edits = spk::Json::object();
            edits.set("edge_style", spk::Json(style));
            edits.set("film_stock", spk::Json(std::string(is_ny ? "kodak_gold_200" : "fujifilm_c200")));
            edits.set("seasonal_overlay", spk::Json(std::string(is_ny ? "ny_wish" : "xmas_doodle")));
            edits.set("card_brand", spk::Json(std::string("HOLIDAY")));
            edits.set("card_model", spk::Json(std::string(is_ny ? "2027 800" : "XMAS 400")));
            edits.set("card_full", spk::Json(std::string(is_ny ? "HOLIDAY 2027 800" : "HOLIDAY XMAS 400")));
            edits.set("card_sub", spk::Json(std::string("LIMITED EDITION / 35MM")));
            edits.set("card_iso", spk::Json(std::string(is_ny ? "800" : "400")));
            edits.set("card_type", spk::Json(std::string("LIMITED")));
            edits.set("card_proc", spk::Json(std::string("C-41")));
            edits.set("card_canister", spk::Json(std::string(is_ny ? "seasonal_ny" : "seasonal_xmas")));
            edits.set("card_date", spk::Json(std::string("2026.12.25")));
            const auto out = mobile::apply_edits(src.data(), w, h, w, edits, false, nullptr, resources);
            const mobile::FrameLayout layout(w, h, edits);
            const auto *center = &out.rgba[(size_t(layout.top + h / 2) * out.width + layout.left + w / 2) * 4];
            check(center[0] == 28000 && center[3] == 65535, "Seasonal card altered photo center");
            const uint16_t bg_r = uint16_t(std::lround((is_ny ? 15.f : 248.f) / 255.f * 65535.f));
            size_t painted = 0;
            const int x0 = (is_ny && landscape) ? layout.left + int(w) + 6 : layout.left;
            const int x1 = (is_ny && landscape) ? int(out.width) - 4 : layout.left + int(w);
            const int y0 = (is_ny && landscape) ? layout.top : layout.top + int(h) + 4;
            const int y1 = (is_ny && landscape) ? layout.top + int(h) : int(out.height) - 2;
            for (int y = y0; y < y1; ++y)
                for (int x = x0; x < x1; ++x) {
                    const auto *p = &out.rgba[(size_t(y) * out.width + x) * 4];
                    if (std::abs(int(p[0]) - int(bg_r)) > 4000) ++painted;
                }
            check(painted > 500, "Seasonal card metadata/canister did not render for " + style);
        }
    }
    std::cout << "Seasonal overlay: 6 overlays (portrait/landscape/thumb_mode), allowlist guard, and seasonal film cards passed\n";
}

void check_fixed_light_leaks() {
    constexpr int width = 180, height = 120;
    constexpr uint16_t gray = 92 * 257;
    auto pixel = [](const mobile::Image16 &image, int x, int y) {
        return image.rgba.data() + (size_t(y) * image.width + x) * 4;
    };
    for (const std::string mode : {"top_color_glow", "leader_burn"}) {
        auto edits = spk::Json::object();
        edits.set("light_leak_mode", spk::Json(mode));
        auto render = [&](int w, int h, int amount) {
            std::vector<uint16_t> source(size_t(w) * h * 4, gray);
            for (size_t i = 3; i < source.size(); i += 4) source[i] = 65535;
            edits.set("light_leak_amount", spk::Json(double(amount)));
            return mobile::apply_edits(source.data(), w, h, w, edits);
        };
        const auto original = render(width, height, 0);
        const auto result = render(width, height, 100);
        check(std::all_of(original.rgba.begin(), original.rgba.end(),
                          [](uint16_t c) { return c == gray || c == 65535; }),
              "Disabled preset altered the original");
        edits.set("light_leak_seed", spk::Json(42.0));
        check(result.rgba == render(width, height, 25).rgba,
              "Fixed preset changed with a legacy strength or seed");
        const auto enlarged = render(width * 3, height * 3, 100);
        const auto portrait = render(height, width, 100);
        const bool glow = mode == "top_color_glow";
        for (int y = 0; y < height; ++y)
            for (int x = 0; x < width; ++x) {
                const auto *at = pixel(result, x, y);
                for (int k = 0; k < 3; ++k) {
                    if (glow ? (y + .5f) / height >= .65f : (x + .5f) / width >= .34f)
                        check(at[k] == gray, "Fixed preset changed the untouched area");
                    check(std::abs(int(pixel(enlarged, 3 * x + 1, 3 * y + 1)[k]) - at[k]) <= 2,
                          "Fixed preset geometry shifted with resolution");
                }
            }
        if (glow) {
            const auto *pale = pixel(result, width / 2, 0);
            const auto *warm = pixel(result, width - 5, height / 5);
            check(pale[2] > 215 * 257 && warm[0] > warm[1] + 55 * 257 &&
                  warm[1] > warm[2] + 20 * 257, "Top glow lost its pale top or its orange corner");
            check(pixel(portrait, height / 2, 0)[0] > 235 * 257,
                  "Top glow moved away from the top in portrait");
        } else {
            const auto *core = pixel(result, width / 8, height / 2);
            const auto *rim = pixel(result, width / 4, height / 2);
            // The burn now thins towards the frame, so the rim is warm rather than blown white.
            check(core[0] > core[1] && core[1] > core[2] && core[2] > 205 * 257 &&
                  rim[0] > 200 * 257 && rim[1] > 175 * 257 && rim[2] < 125 * 257,
                  "Leader burn lost its cream core or yellow rim");
            check(pixel(portrait, height / 8, width / 2)[2] > 215 * 257,
                  "Leader burn moved away from the left in portrait");
        }
        // The colour wash mirrors when it enters from the opposite edge (slot bit 1). The leader
        // burn always crosses from the left, so its slots vary depth, raggedness and rim instead.
        edits.set("light_leak_placement", spk::Json(glow ? 2.0 : 1.0));
        const auto opposite = render(width, height, 100);
        check(opposite.rgba != result.rgba && opposite.rgba == render(width, height, 100).rgba,
              "Shuffle must change the placement persistently");
        if (glow) {
            for (int y = 0; y < height; ++y)
                for (int x = 0; x < width; ++x) {
                    const auto *expected = pixel(result, x, height - 1 - y);
                    const auto *actual = pixel(opposite, x, y);
                    check(std::equal(expected, expected + 4, actual),
                          "Opposite entry must mirror the wash");
                }
        } else {
            const auto *shallow = pixel(result, width / 4, height / 2);
            const auto *deep = pixel(opposite, width / 4, height / 2);
            check(deep[0] != shallow[0] || deep[2] != shallow[2],
                  "Leader burn depth did not change with the slot");
            check(pixel(opposite, 4, height / 2)[2] > 215 * 257,
                  "Leader burn must keep entering from the left");
        }
        edits.set("light_leak_placement", spk::Json(8.0));
        const auto alternate = render(width, height, 100);
        check(alternate.rgba != result.rgba && alternate.rgba != opposite.rgba,
              "Missing preset variant");
        edits.set("light_leak_monochrome", spk::Json(true));
        const auto mono = render(width, height, 100);
        for (size_t i = 0; i < mono.rgba.size(); i += 4)
            check(mono.rgba[i] == mono.rgba[i + 1] && mono.rgba[i + 1] == mono.rgba[i + 2],
                  "Fixed preset tinted a monochrome scan");
        if (glow) {
            edits.set("light_leak_monochrome", spk::Json(false));
            std::array<mobile::Image16, 3> colors;
            const int placements[] = {32, 44, 56};
            for (int i = 0; i < 3; ++i) {
                edits.set("light_leak_placement", spk::Json(double(placements[i])));
                colors[i] = render(width, height, 100);
                check(colors[i].rgba != result.rgba, "New color wash must differ from original");
                check(pixel(colors[i], width - 4, height - 4)[0] == gray,
                      "Edge light must leave the far side unchanged");
            }
            const auto *red = pixel(colors[0], width - 4, 4);
            const auto *amber = pixel(colors[1], width - 4, height / 5);
            const auto *blue = pixel(colors[2], width - 4, height / 5);
            check(red[0] > red[1] * 2 && amber[0] > amber[1] && amber[1] > amber[2]
                      && blue[2] > blue[1] && blue[1] > blue[0],
                  "Crimson, amber and blue-white need distinct channel profiles");
        } else {
            edits.set("light_leak_monochrome", spk::Json(false));
            for (int slot = 0; slot < 16; ++slot) {
                edits.set("light_leak_placement", spk::Json(double(slot)));
                const auto leader = render(1000, 600, 100);
                for (int y = 0; y < 600; ++y) {
                    check(pixel(leader, 0, y)[2] > 215 * 257 &&
                              pixel(leader, 450, y)[2] == gray,
                          "Leader must enter from the left and fade back to the source");
                    for (int x = 130; x < 450; ++x) {
                        check(std::abs(int(pixel(leader, x, y)[0]) -
                                       int(pixel(leader, x - 1, y)[0])) < 12 * 257,
                              "Leader feather must remain continuous at every depth");
                    }
                }
            }
        }
    }
    std::cout << "Fixed light leaks: independent of stored strength/seed, color, framing, scale and monochrome\n";
}
}

static void test_preview_analysis() {
    const uint32_t w = 120, h = 84;
    std::vector<uint16_t> pixels(size_t(w) * h * 4);
    for (size_t i = 0; i < pixels.size(); i += 4) {
        pixels[i] = 40 * 257;
        pixels[i + 1] = 80 * 257;
        pixels[i + 2] = 120 * 257;
        pixels[i + 3] = 65535;
    }
    auto edits = spk::Json::object();
    mobile::PreviewAnalysis identity;
    auto plain = mobile::apply_edits(pixels.data(), w, h, w, edits, false, nullptr, "", &identity);
    check(plain.rgba == pixels, "Identity analysis must reuse preview");
    check(identity.data[4 + 40] == int(w * h) &&
          identity.data[4 + 256 + 80] == int(w * h) &&
          identity.data[4 + 512 + 120] == int(w * h), "Incorrect channel bins");
    edits.set("geo_w", spk::Json(0.5));
    edits.set("geo_turns", spk::Json(1.0));
    edits.set("edge_style", spk::Json(std::string("135_black")));
    edits.set("edge_amount", spk::Json(14.0));
    edits.set("date_enabled", spk::Json(true));
    edits.set("date_text", spk::Json(std::string("2026.11.30")));
    mobile::PreviewAnalysis decorated;
    auto framed = mobile::apply_edits(pixels.data(), w, h, w, edits, true, nullptr, "", &decorated);
    auto reference = mobile::apply_edits(pixels.data(), w, h, w, edits, true);
    check(framed.rgba == reference.rgba && framed.has_alpha == reference.has_alpha,
          "Analysis changed the composed preview");
    check(decorated.data[0] > 0 && decorated.data[1] > 0 &&
          decorated.data[2] == int(h) && decorated.data[3] == int(w / 2),
          "Wrong photo bounds for rotated crop with frame");
    check(decorated.data[4 + 40] == int(w * h / 2) &&
          decorated.data[4 + 256 + 80] == int(w * h / 2) &&
          decorated.data[4 + 512 + 120] == int(w * h / 2),
          "Decorations entered the histogram");
    edits.set("light_leak_amount", spk::Json(100.0));
    mobile::PreviewAnalysis leak;
    mobile::apply_edits(pixels.data(), w, h, w, edits, true, nullptr, "", &leak);
    check(leak.data != decorated.data, "Light leak must contribute to the histogram");
    std::cout << "Preview RGB analysis: bins, rotated crop, light leak and unchanged composition\n";
}

void check_film_strength() {
    constexpr uint32_t w = 32, h = 16, stride = w + 3;
    mobile::Image16 original;
    original.width = w;
    original.height = h;
    original.rgba.assign(w * h * 4, 65535);
    std::vector<uint16_t> film(stride * h * 4, 65535), hdr(stride * h * 4, 14000);
    for (uint32_t y = 0; y < h; ++y)
        for (uint32_t x = 0; x < w; ++x)
            for (int k = 0; k < 3; ++k) {
                original.rgba[(y * w + x) * 4 + k] = 4000 + 500 * x + 200 * y;
                film[(y * stride + x) * 4 + k] = 38000 + 200 * x;
            }
    auto edits = spk::Json::object();
    auto render = [&]() {
        return mobile::apply_edits(film.data(), w, h, stride, edits, false, nullptr,
                                   "", nullptr, false, &original);
    };
    const auto full = render();
    edits.set("film_strength", spk::Json(100.0));
    check(render().rgba == full.rgba, "Legacy strength must be 100%");
    edits.set("film_strength", spk::Json(-1.0));
    check(render().rgba == original.rgba, "Zero strength must keep original");
    edits.set("film_strength", spk::Json(50.0));
    check(!mobile::is_identity_edits(edits), "Partial film strength cannot bypass blending");
    const auto half = render();
    for (size_t i = 0; i < half.rgba.size(); ++i)
        check(half.rgba[i] == (original.rgba[i] + full.rgba[i]) / 2, "Strength midpoint");
    auto pair = mobile::apply_edits_hdr_gainmap(film.data(), hdr.data(), w, h, stride,
        edits, 4.0, false, nullptr, "", false, &original);
    check(pair.sdr.rgba == half.rgba, "HDR and SDR must share the strength-adjusted base");
    check(*std::max_element(pair.gain_gray8.begin(), pair.gain_gray8.end()) > 0, "Missing HDR gain");
    edits.set("geo_turns", spk::Json(1.0));
    edits.set("geo_w", spk::Json(.5));
    edits.set("grade_exposure", spk::Json(.4));
    auto ref = mobile::apply_edits(half.rgba.data(), w, h, w, edits);
    auto actual = render();
    check(actual.width == ref.width && actual.height == ref.height, "Strength changed crop size");
    for (size_t i = 0; i < ref.rgba.size(); ++i)
        check(std::abs(int(actual.rgba[i]) - int(ref.rgba[i])) <= 1, "Misaligned strength crop");
    original.width = 1;
    original.height = 1;
    original.rgba = {2000, 3000, 4000, 65535};
    edits = spk::Json::object();
    edits.set("film_strength", spk::Json(50.0));
    auto scaled = render();
    check(scaled.rgba[0] == 20000 && scaled.rgba.back() == 65535, "Preview resampling");
    std::cout << "Film strength: endpoints, strided blend, HDR, geometry and scale passed\n";
}

void check_synthetic_hdr() {
    const double ratio_max = std::pow(2.0, 1.4);

    // 1. Null HDR with synthetic_highlight=false must never invent gain.
    {
        constexpr uint32_t width = 16, height = 16;
        std::vector<uint16_t> sdr(size_t(width) * height * 4, 65535);
        auto edits = spk::Json::object();
        const auto base = mobile::apply_edits(sdr.data(), width, height, width, edits);
        const auto plain = mobile::apply_edits_hdr_gainmap(
            sdr.data(), nullptr, width, height, width, edits, ratio_max, false, nullptr, "", false);
        check(plain.sdr.rgba == base.rgba, "SDR base changed when HDR is null");
        for (uint8_t g : plain.gain_gray8) check(g == 0, "Empty HDR pair must not invent gain");
    }

    // 2. Monochrome (`silver_highlight_edr=true`, no HDR print pass): paper white (~222/255)
    // is lifted by silver_highlight_edr to ~250/255, receiving strong synthetic gain (>1.65x),
    // while midtones and blacks remain strictly 0.
    {
        constexpr uint32_t width = 48, height = 16;
        std::vector<uint16_t> sdr(size_t(width) * height * 4, 0);
        const uint16_t bands[3] = {57042, 32768, 0};
        for (uint32_t y = 0; y < height; ++y) {
            for (uint32_t x = 0; x < width; ++x) {
                const uint16_t v = bands[x / 16];
                const size_t idx = (size_t(y) * width + x) * 4;
                sdr[idx] = sdr[idx + 1] = sdr[idx + 2] = v;
                sdr[idx + 3] = 65535;
            }
        }
        auto edits = spk::Json::object();
        edits.set("silver_highlight_edr", spk::Json(true));
        const auto mono = mobile::apply_edits_hdr_gainmap(
            sdr.data(), nullptr, width, height, width, edits, ratio_max, false, nullptr, "", true);
        const double white_gain = std::pow(ratio_max, mono.gain_gray8[1 * mono.gain_width + 1] / 255.0);
        check(white_gain > 1.65, "Monochrome paper white must receive strong synthetic highlight lift");
        for (uint32_t by = 0; by < mono.gain_height; ++by) {
            for (uint32_t bx = 4; bx < mono.gain_width; ++bx) {
                check(mono.gain_gray8[size_t(by) * mono.gain_width + bx] == 0,
                      "Monochrome synthetic highlight must leave midtones/blacks at 0");
            }
        }
    }

    // 3. Positive (`scan_film`, synthetic_highlight=true) with clean_white border and date:
    // near-white photo gets ~1.95x lift while border, midtone and date core stay suppressed.
    {
        constexpr uint32_t width = 640, height = 400;
        std::vector<uint16_t> sdr(size_t(width) * height * 4, 0);
        for (uint32_t y = 0; y < height; ++y) {
            for (uint32_t x = 0; x < width; ++x) {
                const uint16_t v = x < width / 2 ? 65535 : 32768;
                const size_t idx = (size_t(y) * width + x) * 4;
                sdr[idx] = sdr[idx + 1] = sdr[idx + 2] = v;
                sdr[idx + 3] = 65535;
            }
        }
        auto edits = spk::Json::object();
        edits.set("edge_style", spk::Json(std::string("clean_white")));
        edits.set("edge_amount", spk::Json(16.0));
        edits.set("date_enabled", spk::Json(true));
        edits.set("date_text", spk::Json(std::string("2026 12 06")));
        edits.set("date_corner", spk::Json(std::string("bottom_left")));
        edits.set("date_size", spk::Json(2.5));
        const auto pos = mobile::apply_edits_hdr_gainmap(
            sdr.data(), nullptr, width, height, width, edits, ratio_max, false, nullptr, "", true);
        check(pos.gain_gray8[0] == 0, "Synthetic highlight must not lift clean_white border");
        const uint8_t sky_g = pos.gain_gray8[size_t(pos.gain_height / 2) * pos.gain_width + pos.gain_width / 4];
        const double sky_gain = std::pow(ratio_max, sky_g / 255.0);
        check(sky_gain > 1.88 && sky_gain < 2.02, "Positive synthetic highlight must lift white near 1.95x");
        const uint8_t mid_g = pos.gain_gray8[size_t(pos.gain_height / 2) * pos.gain_width + (pos.gain_width * 3) / 4];
        check(mid_g == 0, "Positive synthetic highlight must leave midtone at 0");
        uint8_t min_date_g = 255;
        for (uint32_t by = (pos.gain_height * 3) / 4; by < pos.gain_height - 5; ++by) {
            for (uint32_t bx = 5; bx < pos.gain_width / 3; ++bx) {
                min_date_g = std::min(min_date_g, pos.gain_gray8[size_t(by) * pos.gain_width + bx]);
            }
        }
        check(min_date_g < 40, "Date imprint must remain suppressed in synthetic HDR");
    }
    std::cout << "HDR synthetic highlight regression passed\n";
}

void check_hdr_edit(const std::filesystem::path &directory) {
    const double ratio_max = std::pow(2.0, 1.4);

    // 1. SDR byte parity + real EDR highlight recovery.
    {
        constexpr uint32_t width = 32, height = 24;
        const uint16_t carrier225 = uint16_t(std::lround((2.25 / 4.0) * 65535.0));
        std::vector<uint16_t> sdr(size_t(width) * height * 4, 65535);
        std::vector<uint16_t> hdr(size_t(width) * height * 4, carrier225);
        for (size_t i = 3; i < sdr.size(); i += 4) hdr[i] = 65535;
        auto edits = spk::Json::object();
        const auto base = mobile::apply_edits(sdr.data(), width, height, width, edits);
        const auto again = mobile::apply_edits(sdr.data(), width, height, width, edits);
        check(base.rgba == again.rgba, "SDR edit path must stay deterministic");
        const auto res = mobile::apply_edits_hdr_gainmap(
            sdr.data(), hdr.data(), width, height, width, edits, ratio_max);
        check(res.sdr.rgba == base.rgba, "HDR export SDR layer must match apply_edits byte-for-byte");
        check(res.gain_width == 8 && res.gain_height == 6, "Unexpected 1/4 gain map dimensions");
        const double gain = std::pow(ratio_max, res.gain_gray8[0] / 255.0);
        check(gain > 2.15 && gain < 2.35, "HDR highlight ratio not recovered accurately");
    }

    // 2. Shadow & midtone purity: +/-1 LSB quantization noise on 1/4 carrier must yield 0 gain.
    {
        constexpr uint32_t width = 64, height = 16;
        std::vector<uint16_t> sdr(size_t(width) * height * 4, 65535);
        std::vector<uint16_t> hdr(size_t(width) * height * 4, 65535);
        for (uint32_t y = 0; y < height; ++y) {
            for (uint32_t x = 0; x < width; ++x) {
                const float s_code = (float(x) / float(width - 1)) * (120.f / 255.f);
                const float s_lin = s_code <= .04045f ? s_code / 12.92f
                                                      : std::pow((s_code + .055f) / 1.055f, 2.4f);
                const uint16_t sq = uint16_t(std::lround(s_code * 65535.f));
                const uint16_t hq = uint16_t(std::lround(s_lin * .25f * 65535.f)) + 1;
                const size_t idx = (size_t(y) * width + x) * 4;
                sdr[idx] = sdr[idx + 1] = sdr[idx + 2] = sq;
                hdr[idx] = hdr[idx + 1] = hdr[idx + 2] = hq;
            }
        }
        const auto res = mobile::apply_edits_hdr_gainmap(
            sdr.data(), hdr.data(), width, height, width, spk::Json::object(), ratio_max);
        for (uint8_t g : res.gain_gray8) {
            check(g == 0, "Dark/midtone quantization noise leaked into gain map");
        }
    }

    // 3. Saturated neon highlight: pure red (1,0,0) -> (2.4,0,0) must not dilute by 1/3.
    {
        constexpr uint32_t width = 32, height = 24;
        std::vector<uint16_t> sdr(size_t(width) * height * 4, 0);
        std::vector<uint16_t> hdr(size_t(width) * height * 4, 0);
        const uint16_t red_hdr = uint16_t(std::lround((2.4 / 4.0) * 65535.0));
        for (size_t i = 0; i < sdr.size(); i += 4) {
            sdr[i] = 65535;
            sdr[i + 3] = 65535;
            hdr[i] = red_hdr;
            hdr[i + 3] = 65535;
        }
        const auto res = mobile::apply_edits_hdr_gainmap(
            sdr.data(), hdr.data(), width, height, width, spk::Json::object(), ratio_max);
        const double gain = std::pow(ratio_max, res.gain_gray8[0] / 255.0);
        check(gain > 2.25 && gain < 2.50, "Saturated neon highlight was diluted");
    }

    // 4. Grade darkening attenuation: darkened scene must drop gain map to 0.
    {
        constexpr uint32_t width = 32, height = 24;
        std::vector<uint16_t> sdr(size_t(width) * height * 4, 65535);
        std::vector<uint16_t> hdr(size_t(width) * height * 4, uint16_t(std::lround((2.4 / 4.0) * 65535.0)));
        for (size_t i = 3; i < sdr.size(); i += 4) hdr[i] = 65535;
        auto edits = spk::Json::object();
        edits.set("grade_exposure", spk::Json(-5.0));
        const auto res = mobile::apply_edits_hdr_gainmap(
            sdr.data(), hdr.data(), width, height, width, edits, ratio_max);
        for (uint8_t g : res.gain_gray8) check(g == 0, "Darkened highlight kept HDR gain");
    }

    // 5. Date imprint & border exclusion over bright white HDR sky.
    {
        constexpr uint32_t width = 640, height = 400;
        std::vector<uint16_t> sdr(size_t(width) * height * 4, 65535);
        std::vector<uint16_t> hdr(size_t(width) * height * 4, uint16_t(std::lround((2.4 / 4.0) * 65535.0)));
        for (size_t i = 3; i < sdr.size(); i += 4) hdr[i] = 65535;
        for (const std::string style : {"clean_white", "135_black"}) {
            auto edits = spk::Json::object();
            edits.set("edge_style", spk::Json(style));
            edits.set("edge_amount", spk::Json(16.0));
            edits.set("date_enabled", spk::Json(true));
            edits.set("date_text", spk::Json(std::string("2026 12 06")));
            edits.set("date_corner", spk::Json(std::string("bottom_right")));
            edits.set("date_size", spk::Json(2.5));
            const auto res = mobile::apply_edits_hdr_gainmap(
                sdr.data(), hdr.data(), width, height, width, edits, ratio_max);
            check(res.gain_gray8[0] == 0, "Border corner leaked into gain map for " + style);
            check(res.gain_gray8[size_t(res.gain_height - 1) * res.gain_width + res.gain_width - 1] == 0,
                  "Opposite border corner leaked into gain map for " + style);
            const uint8_t sky_g = res.gain_gray8[size_t(res.gain_height / 3) * res.gain_width + res.gain_width / 3];
            check(sky_g > 210, "Sky highlight lost gain with border " + style);
            uint8_t min_date_g = 255;
            for (uint32_t by = (res.gain_height * 3) / 4; by < res.gain_height - 5; ++by) {
                for (uint32_t bx = (res.gain_width * 2) / 3; bx < res.gain_width - 5; ++bx) {
                    min_date_g = std::min(min_date_g, res.gain_gray8[size_t(by) * res.gain_width + bx]);
                }
            }
            check(min_date_g < 40, "Date imprint glowed over HDR sky for " + style);
        }
    }

    // 6. Rotated + cropped geometry (!id_geo) maps HDR right half cleanly.
    {
        constexpr uint32_t width = 64, height = 48;
        std::vector<uint16_t> sdr(size_t(width) * height * 4, 0);
        std::vector<uint16_t> hdr(size_t(width) * height * 4, 0);
        const uint16_t h24 = uint16_t(std::lround((2.4 / 4.0) * 65535.0));
        for (uint32_t y = 0; y < height; ++y) {
            for (uint32_t x = 0; x < width; ++x) {
                const size_t idx = (size_t(y) * width + x) * 4;
                if (x >= width / 2) {
                    sdr[idx] = sdr[idx + 1] = sdr[idx + 2] = 65535;
                    hdr[idx] = hdr[idx + 1] = hdr[idx + 2] = h24;
                }
                sdr[idx + 3] = hdr[idx + 3] = 65535;
            }
        }
        auto edits = spk::Json::object();
        edits.set("geo_x", spk::Json(0.5));
        edits.set("geo_w", spk::Json(0.5));
        edits.set("geo_turns", spk::Json(1.0));
        const auto res = mobile::apply_edits_hdr_gainmap(
            sdr.data(), hdr.data(), width, height, width, edits, ratio_max);
        check(res.sdr.width == 48 && res.sdr.height == 32, "Rotated crop output dimensions wrong");
        for (uint8_t g : res.gain_gray8) {
            const double gain = std::pow(ratio_max, g / 255.0);
            check(gain > 2.25 && gain < 2.50, "Rotated cropped HDR mapping failed");
        }
    }

    // 7. Multi-threaded (>2MP) determinism + write_hdr_layers EXIF & layer validation.
    {
        constexpr uint32_t width = 2048, height = 1024;
        std::vector<uint16_t> sdr(size_t(width) * height * 4, 65535);
        std::vector<uint16_t> hdr(size_t(width) * height * 4, uint16_t(std::lround((2.1 / 4.0) * 65535.0)));
        for (size_t i = 3; i < sdr.size(); i += 4) hdr[i] = 65535;
        auto edits = spk::Json::object();
        edits.set("source_make", spk::Json(std::string("Leica")));
        edits.set("source_model", spk::Json(std::string("M6")));
        edits.set("source_datetime", spk::Json(std::string("2026:12:06 10:00:00")));
        edits.set("source_iso", spk::Json(400.0));
        edits.set("source_focal_35mm", spk::Json(35.0));
        const auto a = mobile::apply_edits_hdr_gainmap(
            sdr.data(), hdr.data(), width, height, width, edits, ratio_max);
        const auto b = mobile::apply_edits_hdr_gainmap(
            sdr.data(), hdr.data(), width, height, width, edits, ratio_max);
        check(a.sdr.rgba == b.sdr.rgba && a.gain_gray8 == b.gain_gray8,
              "Multi-threaded HDR export must be deterministic");

        const auto hdr_dir = directory / "hdr-test";
        std::filesystem::create_directories(hdr_dir);
        const auto rgb_path = hdr_dir / "sdr.rgb8";
        const auto gain_path = hdr_dir / "gainmap.gray8";
        const auto exif_path = hdr_dir / "exif.bin";
        mobile::write_hdr_layers(a, rgb_path.string(), gain_path.string(), exif_path.string(), edits);

        const auto rgb_bytes = read(rgb_path);
        const auto gain_bytes = read(gain_path);
        const auto exif_bytes = read(exif_path);
        check(rgb_bytes.size() == size_t(width) * height * 3, "HDR RGB8 file size mismatch");
        check(rgb_bytes[0] == 255 && rgb_bytes[1] == 255 && rgb_bytes[2] == 255,
              "HDR RGB8 pixel values mismatch");
        check(gain_bytes == a.gain_gray8, "HDR gain map binary mismatch");
        check(exif_bytes.size() > 16 && little16(exif_bytes, 0) == 0x4949,
              "HDR EXIF TIFF header invalid");
        const std::string exif_str(exif_bytes.begin(), exif_bytes.end());
        check(exif_str.find("Leica") != std::string::npos &&
                  exif_str.find("M6") != std::string::npos &&
                  exif_str.find("2026:12:06 10:00:00") != std::string::npos,
              "HDR EXIF block missing camera metadata");
        const size_t ptr = tiff_entry(exif_bytes, little32(exif_bytes, 4), 0x8769);
        check(ptr != 0, "HDR EXIF missing ExifIFD pointer");
        const size_t ifd = little32(exif_bytes, ptr + 8);
        const size_t iso_entry = tiff_entry(exif_bytes, ifd, 0x8827);
        const size_t focal35_entry = tiff_entry(exif_bytes, ifd, 0xa405);
        check(iso_entry != 0 && little16(exif_bytes, iso_entry + 8) == 400, "HDR EXIF ISO mismatch");
        check(focal35_entry != 0 && little16(exif_bytes, focal35_entry + 8) == 35,
              "HDR EXIF 35mm focal length mismatch");
    }
    std::cout << "HDR edit & layer encoding regression passed\n";
}

void check_engine_hdr_params(const std::string &resources) {
    bool found_headroom = false;
    for (const auto &f : spk::schema_fields()) {
        if (std::string(f.name) == "output_headroom_stops") {
            found_headroom = true;
            check(f.live, "SchemaField output_headroom_stops must be marked live");
        }
    }
    check(found_headroom, "Missing output_headroom_stops in schema_fields");

    spk::Json delta = spk::Json::object();
    delta.set("output_headroom_stops", spk::Json(1.4));
    check(!spk::delta_needs_rebuild(delta),
          "is_live() must include output_headroom_stops so delta_needs_rebuild returns false");

    std::string error;
    spk::Profile bw_paper;
    check(spk::load_profile(resources, "ilford_multigrade_iv_rc", bw_paper, error), error);
    check(!bw_paper.data.edr_tone_map.available(),
          "Monochrome silver paper must not require or carry calibrated EDR");

    const char *color_papers[] = {
        "kodak_portra_endura",
        "kodak_endura_premier",
        "kodak_supra_endura",
        "kodak_ultra_endura",
        "kodak_ektacolor_edge",
        "fujifilm_crystal_archive_typeii",
        "kodak_2383",
        "kodak_2393",
    };
    for (const char *stock : color_papers) {
        spk::Profile paper;
        check(spk::load_profile(resources, stock, paper, error), error);
        check(paper.data.edr_tone_map.available(),
              std::string("Color print paper missing EDR tone map: ") + stock);
    }
    std::cout << "Engine HDR schema live flag and profile EDR checks passed\n";
}

void check_fast_codecs(const std::filesystem::path &directory, const std::string &resources) {
    const auto codec_dir = directory / "fast-codecs";
    std::filesystem::create_directories(codec_dir);

    auto make_photo = [](uint32_t w, uint32_t h) {
        mobile::Image16 im;
        im.width = w;
        im.height = h;
        im.rgba.resize(size_t(w) * h * 4);
        uint32_t rng = 314159u;
        for (uint32_t y = 0; y < h; ++y) {
            for (uint32_t x = 0; x < w; ++x) {
                rng = rng * 1664525u + 1013904223u;
                const size_t off = (size_t(y) * w + x) * 4;
                const uint32_t r = (uint32_t(x) * 60000u) / std::max(1u, w - 1) + ((rng >> 26) & 511u);
                const uint32_t g = (uint32_t(y) * 60000u) / std::max(1u, h - 1) + ((rng >> 21) & 511u);
                const uint32_t b = ((uint32_t(x + y) * 58000u) / std::max(2u, w + h - 2)) + ((rng >> 16) & 511u);
                im.rgba[off + 0] = uint16_t(std::min(65535u, r));
                im.rgba[off + 1] = uint16_t(std::min(65535u, g));
                im.rgba[off + 2] = uint16_t(std::min(65535u, b));
                im.rgba[off + 3] = 65535;
            }
        }
        return im;
    };

    auto meta_edits = [](int quality = 90) {
        auto edits = spk::Json::object();
        edits.set("export_quality", spk::Json(double(quality)));
        edits.set("source_make", spk::Json(std::string("Leica")));
        edits.set("source_model", spk::Json(std::string("MP")));
        edits.set("source_datetime", spk::Json(std::string("2026:12:06 11:00:00")));
        edits.set("source_iso", spk::Json(400.0));
        edits.set("source_focal_mm", spk::Json(50.0));
        return edits;
    };

    // 1. PNG16 bit-exact roundtrip & determinism for both small and >2MP multi-threaded images.
    for (const auto &[w, h] : {std::pair<uint32_t, uint32_t>{320, 224},
                                std::pair<uint32_t, uint32_t>{2048, 1024}}) {
        const auto im = make_photo(w, h);
        const auto edits = meta_edits(90);
        const auto p1 = codec_dir / ("png-" + std::to_string(w) + "a.png");
        const auto p2 = codec_dir / ("png-" + std::to_string(w) + "b.png");
        mobile::write_image(im, p1.string(), "png", resources, edits);
        mobile::write_image(im, p2.string(), "png", resources, edits);
        const auto b1 = read(p1);
        const auto b2 = read(p2);
        check(b1 == b2, "Parallel PNG16 output must be deterministic");
        check(exif_payload(b1, "png") > 0, "PNG16 missing eXIf chunk");
        int dw = 0, dh = 0, dc = 0;
        uint16_t *dec = stbi_load_16_from_memory(b1.data(), int(b1.size()), &dw, &dh, &dc, 3);
        check(dec != nullptr, "Parallel PNG16 failed to decode");
        check(dw == int(w) && dh == int(h), "Decoded PNG16 dimensions mismatch");
        for (size_t i = 0; i < size_t(w) * h; ++i) {
            if (dec[i * 3 + 0] != im.rgba[i * 4 + 0] ||
                dec[i * 3 + 1] != im.rgba[i * 4 + 1] ||
                dec[i * 3 + 2] != im.rgba[i * 4 + 2]) {
                stbi_image_free(dec);
                throw std::runtime_error("PNG16 decoded pixel differs from source");
            }
        }
        stbi_image_free(dec);
    }

    // 2. TIFF16 streaming byte-exact parity against spkhost::encode_tiff (single-chunk & multi-chunk).
    {
        std::vector<uint8_t> icc;
        std::string error;
        check(spkhost::icc_for("sRGB", std::filesystem::path(resources), icc, error), error);
        const auto edits = meta_edits(90);
        spkhost::Exif exif;
        exif.make = "Leica";
        exif.model = "MP";
        exif.datetime_original = "2026:12:06 11:00:00";
        exif.iso = 400.0;
        exif.focal_mm = 50.0;
        for (const auto &[w, h] : {std::pair<uint32_t, uint32_t>{320, 224},
                                    std::pair<uint32_t, uint32_t>{1024, 600}}) {
            const auto im = make_photo(w, h);
            std::vector<uint16_t> rgb(size_t(w) * h * 3);
            for (size_t i = 0; i < size_t(w) * h; ++i) {
                rgb[i * 3 + 0] = im.rgba[i * 4 + 0];
                rgb[i * 3 + 1] = im.rgba[i * 4 + 1];
                rgb[i * 3 + 2] = im.rgba[i * 4 + 2];
            }
            std::vector<uint8_t> expected;
            check(spkhost::encode_tiff(rgb.data(), w, h, 16, icc, expected, error, &exif), error);
            const auto path = codec_dir / ("stream-" + std::to_string(w) + ".tiff");
            mobile::write_image(im, path.string(), "tiff", resources, edits);
            const auto actual = read(path);
            check(actual == expected, "Streaming TIFF16 must match spkhost::encode_tiff byte-for-byte");
        }
    }

    // 3. Parallel DRI/RST JPEG on odd non-multiple-of-16 dimensions (2051x1031) at q=95/90/85.
    {
        constexpr uint32_t w = 2051, h = 1031;
        const auto im = make_photo(w, h);
        for (const auto &[q, expected_q, expected_sub, min_psnr] : {
                 std::tuple<int, int, uint8_t, double>{95, 2, 0x11, 42.0},
                 std::tuple<int, int, uint8_t, double>{90, 3, 0x22, 38.0},
                 std::tuple<int, int, uint8_t, double>{85, 5, 0x22, 36.0},
             }) {
            const auto edits = meta_edits(q);
            const auto p1 = codec_dir / ("odd-" + std::to_string(q) + "a.jpg");
            const auto p2 = codec_dir / ("odd-" + std::to_string(q) + "b.jpg");
            mobile::write_image(im, p1.string(), "jpeg", resources, edits);
            mobile::write_image(im, p2.string(), "jpeg", resources, edits);
            const auto bytes = read(p1);
            check(bytes == read(p2), "Parallel JPEG must be deterministic");
            check(first_quantizer(bytes) == expected_q, "JPEG quantizer mismatch");
            check(exif_payload(bytes, "jpeg") > 0, "JPEG missing APP1 Exif");

            bool has_dri = false, has_icc = false;
            uint8_t sof_sampling = 0;
            size_t pos = 2;
            while (pos + 4 < bytes.size()) {
                check(bytes[pos] == 0xff, "Malformed JPEG marker in codec test");
                const uint8_t marker = bytes[pos + 1];
                if (marker == 0xda || marker == 0xd9) break;
                const size_t len = (size_t(bytes[pos + 2]) << 8) | bytes[pos + 3];
                if (marker == 0xdd) has_dri = true;
                if (marker == 0xc0 && len >= 14) sof_sampling = bytes[pos + 11];
                if (marker == 0xe2 && pos + 16 < bytes.size() &&
                    std::string(bytes.begin() + pos + 4, bytes.begin() + pos + 15) == "ICC_PROFILE")
                    has_icc = true;
                pos += 2 + len;
            }
            check(has_dri, "Parallel JPEG missing DRI marker");
            check(has_icc, "Parallel JPEG missing ICC_PROFILE");
            check(sof_sampling == expected_sub, "JPEG chroma subsampling mismatch");

            int dw = 0, dh = 0, dc = 0;
            uint8_t *dec = stbi_load_from_memory(bytes.data(), int(bytes.size()), &dw, &dh, &dc, 3);
            check(dec != nullptr, "Parallel JPEG failed to decode");
            check(dw == int(w) && dh == int(h), "Parallel JPEG dimensions mismatch");
            double sse = 0.0;
            for (size_t i = 0; i < size_t(w) * h; ++i) {
                for (int c = 0; c < 3; ++c) {
                    const double ref = double((uint32_t(im.rgba[i * 4 + c]) + 128u) / 257u);
                    const double diff = double(dec[i * 3 + c]) - ref;
                    sse += diff * diff;
                }
            }
            stbi_image_free(dec);
            const double mse = sse / (double(w) * h * 3.0);
            const double psnr = 10.0 * std::log10((255.0 * 255.0) / std::max(1e-9, mse));
            check(psnr >= min_psnr, "Parallel JPEG PSNR below threshold: " + std::to_string(psnr));
        }
    }

    // 4. is_identity_edits & write_image_strided (padded stride byte parity).
    {
        mobile::FoliageGateMap empty_gate;
        mobile::FoliageGateMap active_gate;
        active_gate.width = 2;
        active_gate.height = 2;
        active_gate.data.assign(8, 128);
        active_gate.has_green = true;

        auto id = spk::Json::object();
        check(mobile::is_identity_edits(id, nullptr), "Empty edits must be identity");
        check(mobile::is_identity_edits(id, &empty_gate), "Empty foliage gate must stay identity");
        check(!mobile::is_identity_edits(id, &active_gate), "Active foliage gate disables identity");
        auto graded = id; graded.set("grade_exposure", spk::Json(0.5));
        check(!mobile::is_identity_edits(graded), "Grade edit disables identity");
        auto rot = id; rot.set("geo_turns", spk::Json(1.0));
        check(!mobile::is_identity_edits(rot), "Rotation disables identity");
        auto border = id; border.set("edge_style", spk::Json(std::string("clean_white")));
        check(!mobile::is_identity_edits(border), "Border disables identity");
        auto date = id; date.set("date_enabled", spk::Json(true)); date.set("date_text", spk::Json(std::string("2026 12 06")));
        check(!mobile::is_identity_edits(date), "Date disables identity");

        constexpr uint32_t w = 640, h = 400, stride = w + 32;
        const auto im = make_photo(w, h);
        std::vector<uint16_t> padded(size_t(stride) * h * 4, 0xDEADu);
        for (uint32_t y = 0; y < h; ++y) {
            std::copy_n(&im.rgba[size_t(y) * w * 4], size_t(w) * 4, &padded[size_t(y) * stride * 4]);
        }
        const auto edits = meta_edits(90);
        for (const std::string fmt : {"jpeg", "png", "tiff"}) {
            const auto p_tight = codec_dir / ("tight." + fmt);
            const auto p_pad = codec_dir / ("padded." + fmt);
            const auto p_fd = codec_dir / ("fd." + fmt);
            const auto p_fd2 = codec_dir / ("fd2." + fmt);
            mobile::write_image(im, p_tight.string(), fmt, resources, edits);
            mobile::write_image_strided(padded.data(), w, h, stride, p_pad.string(), fmt, resources, edits);
            const auto tight_bytes = read(p_tight);
            check(tight_bytes == read(p_pad), "Strided writer output differed for " + fmt);

            auto write_fd_checked = [&](const std::filesystem::path &target, std::string &sha,
                                        uint64_t &byte_count) {
                const int fd = ::open(target.c_str(), O_RDWR | O_CREAT | O_TRUNC, 0644);
                check(fd >= 0, "Failed opening test FD for " + fmt);
                try {
                    mobile::write_image_strided_fd(
                        padded.data(), w, h, stride, fd, fmt, resources, edits, &sha, &byte_count);
                } catch (...) {
                    ::close(fd);
                    throw;
                }
                ::close(fd);
            };
            std::string sha1, sha2;
            uint64_t bytes1 = 0, bytes2 = 0;
            write_fd_checked(p_fd, sha1, bytes1);
            write_fd_checked(p_fd2, sha2, bytes2);
            check(read(p_fd) == tight_bytes, "FD writer bytes differed from path writer for " + fmt);
            check(bytes1 == tight_bytes.size(), "FD writer byte count mismatch for " + fmt);
            check(sha1.size() == 64 && sha1 == sha2, "FD writer inline SHA-256 non-deterministic for " + fmt);
            for (char ch : sha1) {
                check((ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f'),
                      "Invalid hex character in SHA-256");
            }
        }

        // JPEG > 65535px dimension rejection must throw before touching image pixels.
        {
            std::vector<uint16_t> tiny(4, 0);
            bool rejected = false;
            try {
                mobile::write_image_strided(
                    tiny.data(), 70000u, 1u, 70000u,
                    (codec_dir / "oversize.jpg").string(), "jpeg", resources, spk::Json::object());
            } catch (const std::runtime_error &) {
                rejected = true;
            }
            check(rejected, "JPEG > 65535px width must throw cleanly");
        }

        // TIFF rational clamping at extreme EXIF values must remain valid and safe.
        {
            const auto tiny_im = make_photo(16, 16);
            auto extreme = meta_edits(90);
            extreme.set("source_shutter", spk::Json(1e-12));
            extreme.set("source_focal_mm", spk::Json(1e12));
            extreme.set("source_aperture", spk::Json(0.0));
            const auto extreme_tiff = codec_dir / "extreme.tiff";
            mobile::write_image(tiny_im, extreme_tiff.string(), "tiff", resources, extreme);
            check_tiff(read(extreme_tiff), 16, 16);
        }
    }

    // 5. Grade fast paths & brightness LUT parity.
    {
        const auto im = make_photo(64, 64);
        auto bright = spk::Json::object();
        bright.set("grade_brightness", spk::Json(25.0));
        bright.set("grade_vignette", spk::Json(-20.0));
        bright.set("grade_vignette_midpoint", spk::Json(50.0));
        const auto out = mobile::apply_edits(im.rgba.data(), im.width, im.height, im.width, bright);
        const float exp_val = 1.f / (1.f + 0.25f * 0.8f);
        // Center pixel (32, 32) is strictly inside vignette_lo (0.60), so vignette scale == 1.0.
        const size_t center_idx = (size_t(32) * 64 + 32) * 4;
        for (int c = 0; c < 3; ++c) {
            const float in_v = im.rgba[center_idx + c] / 65535.f;
            const uint16_t exact = uint16_t(std::lround(std::pow(in_v, exp_val) * 65535.f));
            check(std::abs(int(out.rgba[center_idx + c]) - int(exact)) <= 20,
                  "Brightness LUT drifted beyond tolerance at center pixel");
        }
        // Corner pixel (0, 0) must be darkened by vignette.
        const uint16_t plain_corner =
            uint16_t(std::lround(std::pow(im.rgba[0] / 65535.f, exp_val) * 65535.f));
        check(out.rgba[0] < plain_corner, "Corner vignette darkening did not apply");
    }


    // 6. Contrast must preserve shadow/highlight detail (soft rolloff, not hard clip).
    {
        auto edits = spk::Json::object();
        edits.set("grade_contrast", spk::Json(30.0));
        std::vector<uint16_t> shadow(size_t(10) * 4);
        for (uint32_t x = 0; x < 10; ++x) {
            const float f = 0.02f + 0.07f * float(x) / 9.f;
            const uint16_t q = uint16_t(std::lround(f * 65535.f));
            shadow[size_t(x) * 4 + 0] = shadow[size_t(x) * 4 + 1] = shadow[size_t(x) * 4 + 2] = q;
            shadow[size_t(x) * 4 + 3] = 65535;
        }
        const auto s_out = mobile::apply_edits(shadow.data(), 10, 1, 10, edits);
        check(s_out.rgba[0] > 0, "Contrast flattened the deepest shadow to pure black");
        for (uint32_t x = 1; x < 10; ++x)
            check(s_out.rgba[size_t(x) * 4] > s_out.rgba[size_t(x - 1) * 4],
                  "Contrast collapsed the shadow ramp (detail lost)");
        std::vector<uint16_t> hi(size_t(10) * 4);
        for (uint32_t x = 0; x < 10; ++x) {
            const float f = 0.90f + 0.09f * float(x) / 9.f;
            const uint16_t q = uint16_t(std::lround(f * 65535.f));
            hi[size_t(x) * 4 + 0] = hi[size_t(x) * 4 + 1] = hi[size_t(x) * 4 + 2] = q;
            hi[size_t(x) * 4 + 3] = 65535;
        }
        const auto h_out = mobile::apply_edits(hi.data(), 10, 1, 10, edits);
        check(h_out.rgba[size_t(9) * 4] < 65535, "Contrast flattened the brightest highlight to pure white");
        for (uint32_t x = 1; x < 10; ++x)
            check(h_out.rgba[size_t(x) * 4] > h_out.rgba[size_t(x - 1) * 4],
                  "Contrast collapsed the highlight ramp (detail lost)");
        auto neutral = spk::Json::object();
        neutral.set("grade_contrast", spk::Json(0.0));
        check(mobile::apply_edits(shadow.data(), 10, 1, 10, neutral).rgba == shadow,
              "Neutral contrast must be identity");
    }
    // 7. Positive exposure, white balance, saturation, zone luminance and vignette
    // must roll into a shoulder instead of clipping a channel to the ceiling.
    {
        auto one = [](const char *key, double value) {
            auto j = spk::Json::object();
            j.set(key, spk::Json(value));
            return j;
        };
        auto ramp = [](uint32_t n, float lo, float hi) {
            std::vector<uint16_t> px(size_t(n) * 4);
            for (uint32_t i = 0; i < n; ++i) {
                float f = lo + (hi - lo) * (i / float(n - 1));
                uint16_t q = uint16_t(std::lround(f * 65535.f));
                px[size_t(i) * 4 + 0] = px[size_t(i) * 4 + 1] = px[size_t(i) * 4 + 2] = q;
                px[size_t(i) * 4 + 3] = 65535;
            }
            return px;
        };
        auto levels = [](const std::vector<uint16_t> &rgba, uint32_t n) {
            uint32_t count = 0;
            uint16_t prev = 0;
            for (uint32_t i = 0; i < n; ++i) {
                uint16_t q = rgba[size_t(i) * 4];
                if (i == 0 || q != prev) ++count;
                prev = q;
            }
            return count;
        };
        auto highlights = ramp(16, .90f, .99f);
        auto exp_out = mobile::apply_edits(highlights.data(), 16, 1, 16, one("grade_exposure", .5));
        check(exp_out.rgba[15 * 4] < 65535, "Exposure +0.5 EV clipped the highlight ramp");
        check(levels(exp_out.rgba, 16) >= 8, "Exposure +0.5 EV collapsed the highlight ramp");
        auto wb_out =
            mobile::apply_edits(highlights.data(), 16, 1, 16, one("grade_temperature", 30.0));
        check(wb_out.rgba[15 * 4] < 65535, "Temperature +30 clipped the highlight ramp");
        check(levels(wb_out.rgba, 16) >= 8, "Temperature +30 collapsed the highlight ramp");
        std::vector<uint16_t> colour(32 * 4);
        for (uint32_t i = 0; i < 32; ++i) {
            float t = (i + 1) / 32.f;
            colour[size_t(i) * 4 + 0] = uint16_t(std::lround(.60f * t * 65535.f));
            colour[size_t(i) * 4 + 1] = uint16_t(std::lround(.30f * t * 65535.f));
            colour[size_t(i) * 4 + 2] = uint16_t(std::lround(.15f * t * 65535.f));
            colour[size_t(i) * 4 + 3] = 65535;
        }
        auto sat_out =
            mobile::apply_edits(colour.data(), 32, 1, 32, one("grade_saturation", 50.0));
        for (uint32_t i = 0; i < 32; ++i)
            for (int k = 0; k < 3; ++k)
                check(sat_out.rgba[size_t(i) * 4 + k] < 65535,
                      "Saturation +50 clipped a colour channel");
        auto bright = ramp(31, .70f, .95f);
        auto bal_out = mobile::apply_edits(bright.data(), 31, 1, 31,
                                           one("balance_master_luminance", 100.0));
        for (uint32_t i = 0; i < 31; ++i)
            check(bal_out.rgba[size_t(i) * 4] < 65535, "Zone luminance +100 clipped the ramp");
        const uint32_t side = 101;
        std::vector<uint16_t> field(size_t(side) * side * 4);
        for (size_t i = 0; i < size_t(side) * side; ++i) {
            field[i * 4 + 0] = field[i * 4 + 1] = field[i * 4 + 2] =
                uint16_t(std::lround(.9f * 65535.f));
            field[i * 4 + 3] = 65535;
        }
        auto vig_out =
            mobile::apply_edits(field.data(), side, side, side, one("grade_vignette", 100.0));
        check(vig_out.rgba[0] < 65535, "Positive vignette clipped the bright corner");
        check(vig_out.rgba[0] > vig_out.rgba[(size_t(side / 2) * side + side / 2) * 4],
              "Positive vignette did not brighten the corner");
    }
    // 8. Max contrast combined with positive gain must not leave a grey ceiling.
    {
        auto combo = [](double contrast, double exposure) {
            auto j = spk::Json::object();
            j.set("grade_contrast", spk::Json(contrast));
            j.set("grade_exposure", spk::Json(exposure));
            return j;
        };
        std::vector<uint16_t> hi(size_t(16) * 4);
        for (uint32_t i = 0; i < 16; ++i) {
            float f = .90f + .09f * (i / 15.f);
            uint16_t q = uint16_t(std::lround(f * 65535.f));
            hi[size_t(i) * 4 + 0] = hi[size_t(i) * 4 + 1] = hi[size_t(i) * 4 + 2] = q;
            hi[size_t(i) * 4 + 3] = 65535;
        }
        auto run = [&](const spk::Json &edits) {
            return mobile::apply_edits(hi.data(), 16, 1, 16, edits);
        };
        // +2 EV gains 1.88x and pushes 0.90-0.99 past 1.6, leaving only a few
        // codes under the shoulder. A level count would fail a correct exposure,
        // so those steps only require a white top and no reversal.
        struct ExposureCase {
            double ev;
            bool keep_levels;
        };
        const ExposureCase cases[] = {{.5, true}, {1, true}, {2, false}, {5, false}};
        for (const ExposureCase &c : cases) {
            auto out = run(combo(50, c.ev));
            check(out.rgba[15 * 4] > 64000,
                  "Contrast +50 with positive EV left a grey highlight ceiling");
            uint32_t levels = 0;
            for (uint32_t i = 0; i < 16; ++i) {
                if (i == 0 || out.rgba[size_t(i) * 4] != out.rgba[size_t(i - 1) * 4]) ++levels;
                if (i)
                    check(out.rgba[size_t(i) * 4] >= out.rgba[size_t(i - 1) * 4],
                          "Contrast plus exposure reversed the highlight ramp");
            }
            // 8 is half the 16-step ramp. +0.5 and +1 EV keep all 16 today
            // (163 and 52 codes) while the old clip kept one, so half the steps
            // leaves 2x headroom for float/NEON rounding yet still fails a
            // collapsed band.
            if (c.keep_levels)
                check(levels >= 8, "Contrast +50 up to +1 EV collapsed the highlight ramp");
            std::vector<uint16_t> white(4, 65535);
            auto white_out = mobile::apply_edits(white.data(), 1, 1, 1, combo(50, c.ev));
            check(white_out.rgba[0] > 64000, "Pure white turned grey under contrast + exposure");
        }
    }
    // 9. Negative contrast & shadow/highlight detail preservation (zero milky grey veil or premature clipping).
    {
        auto eval_ramp = [](const spk::Json &edits) {
            std::vector<uint16_t> px(256 * 4);
            for (int v = 0; v < 256; ++v) {
                uint16_t q = uint16_t(std::lround(v * (65535.0 / 255.0)));
                px[size_t(v) * 4 + 0] = px[size_t(v) * 4 + 1] = px[size_t(v) * 4 + 2] = q;
                px[size_t(v) * 4 + 3] = 65535;
            }
            return mobile::apply_edits(px.data(), 256, 1, 256, edits);
        };
        auto to255 = [](const mobile::Image16 &im, int v) {
            return im.rgba[size_t(v) * 4] * (255.0 / 65535.0);
        };
        auto check_monotonic = [&](const mobile::Image16 &im, const char *name) {
            for (int v = 1; v < 256; ++v) {
                check(im.rgba[size_t(v) * 4] >= im.rgba[size_t(v - 1) * 4],
                      std::string(name) + " lost monotonicity");
            }
        };

        auto neg_c = spk::Json::object();
        neg_c.set("grade_contrast", spk::Json(-50.0));
        auto nc_out = eval_ramp(neg_c);
        check_monotonic(nc_out, "Contrast -50");
        check(to255(nc_out, 0) < 0.5, "Contrast -50 lifted pure black into grey");
        check(to255(nc_out, 13) <= 26.0, "Contrast -50 washed dark shadows into grey veil");
        check(to255(nc_out, 245) >= 232.0, "Contrast -50 dulled bright highlights into grey");
        check(to255(nc_out, 255) > 254.5, "Contrast -50 dropped pure white");

        auto sh_up = spk::Json::object();
        sh_up.set("grade_shadows", spk::Json(100.0));
        auto su_out = eval_ramp(sh_up);
        check_monotonic(su_out, "Shadows +100");
        check(to255(su_out, 0) < 0.5, "Shadows +100 lifted pure black into grey fog");
        check(to255(su_out, 15) >= 38.0 && to255(su_out, 15) <= 56.0,
              "Shadows +100 failed to open deep shadow detail smoothly");

        auto sh_down = spk::Json::object();
        sh_down.set("grade_shadows", spk::Json(-100.0));
        auto sd_out = eval_ramp(sh_down);
        check_monotonic(sd_out, "Shadows -100");
        check(to255(sd_out, 13) >= 4.0, "Shadows -100 clipped deep shadows to dead black");
        check(to255(sd_out, 45) < 35.0, "Shadows -100 did not deepen shadows enough");

        auto hi_down = spk::Json::object();
        hi_down.set("grade_highlights", spk::Json(-100.0));
        auto hd_out = eval_ramp(hi_down);
        check_monotonic(hd_out, "Highlights -100");
        check(to255(hd_out, 210) <= 180.0, "Highlights -100 lost recovery strength");
        check(to255(hd_out, 255) - to255(hd_out, 225) >= 16.0,
              "Highlights -100 flattened bright highlight separation");
    }
    std::cout << "Fast parallel codecs, identity predicate, strided output and Grade LUT checks passed\n";
}

int main(int argc, char **argv) {
    try {
        check(argc == 3, "Usage: export_quality_test resources output");
        check_light_leak();
        check_fixed_light_leaks();
        test_preview_analysis();
        check_highlight_expansion();
        std::filesystem::path directory(argv[2]);
        std::filesystem::create_directories(directory);
        {
            const uint32_t w = 160, h = 120;
            std::vector<uint16_t> mid_gray(size_t(w) * h * 4, 32768);
            for (size_t i = 0; i < size_t(w) * h; ++i) mid_gray[i * 4 + 3] = 65535;

            for (const std::string gate : {"645_medium", "135_full", "super_8", "4x5_notch"}) {
                auto ed = spk::Json::object();
                ed.set("edge_style", spk::Json(gate));
                ed.set("edge_amount", spk::Json(8.0));
                ed.set("edge_frame_number", spk::Json(12.0));
                ed.set("film_label", spk::Json(std::string("P400")));
                const auto bordered = mobile::apply_edits(mid_gray.data(), w, h, w, ed);
                check(bordered.width > w && bordered.height > h,
                      "New film gate did not expand canvas: " + gate);
            }
            // Write a solid cool-blue 2nd JPEG for Half-Frame Diptych tests
            const auto second_path = directory / "composite_second.jpg";
            {
                mobile::Image16 blue_img;
                blue_img.width = w;
                blue_img.height = h;
                blue_img.rgba.resize(size_t(w) * h * 4);
                for (size_t i = 0; i < size_t(w) * h; ++i) {
                    blue_img.rgba[i * 4 + 0] = 6000;
                    blue_img.rgba[i * 4 + 1] = 18000;
                    blue_img.rgba[i * 4 + 2] = 52000;
                    blue_img.rgba[i * 4 + 3] = 65535;
                }
                auto dummy_ed = spk::Json::object();
                dummy_ed.set("export_quality", spk::Json(95.0));
                mobile::write_image(blue_img, second_path.string(), "jpg", argv[1], dummy_ed);
            }

            // Half-Frame Diptych: left half mid-gray, right half cool blue, black center septum, swap works
            {
                auto hf = spk::Json::object();
                hf.set("composite_mode", spk::Json(std::string("half_frame")));
                hf.set("composite_second_path", spk::Json(second_path.string()));
                hf.set("half_frame_divider", spk::Json(std::string("black")));
                hf.set("half_frame_swap", spk::Json(false));
                const auto out = mobile::apply_edits(mid_gray.data(), w, h, w, hf);
                const size_t lpx = (size_t(h / 2) * w + w / 4) * 4;
                const size_t cpx = (size_t(h / 2) * w + w / 2) * 4;
                const size_t rpx = (size_t(h / 2) * w + (w * 3) / 4) * 4;
                check(std::abs(int(out.rgba[lpx]) - int(out.rgba[lpx + 2])) < 1000,
                      "Half-frame left slot lost neutral source photo");
                check(out.rgba[cpx] < 5000 && out.rgba[cpx + 1] < 5000 && out.rgba[cpx + 2] < 5000,
                      "Half-frame black septum divider missing");
                check(out.rgba[rpx + 2] > out.rgba[rpx] + 25000,
                      "Half-frame right slot did not load 2nd blue photo");

                hf.set("half_frame_swap", spk::Json(true));
                const auto swapped = mobile::apply_edits(mid_gray.data(), w, h, w, hf);
                check(swapped.rgba[lpx + 2] > swapped.rgba[lpx] + 25000,
                      "Half-frame swap did not move 2nd photo to left slot");
                check(!mobile::is_identity_edits(hf, nullptr), "Half-frame cannot bypass edits");
                hf.set("half_frame_divider", spk::Json(std::string("white")));
                hf.set("half_frame_ev_a", spk::Json(-2.0));
                hf.set("half_frame_ev_b", spk::Json(2.0));
                const auto lit = mobile::apply_edits(mid_gray.data(), w, h, w, hf);
                check(lit.rgba[cpx] > 60000 && lit.rgba[lpx+2] < swapped.rgba[lpx+2] &&
                      lit.rgba[rpx] > swapped.rgba[rpx], "White divider or split EV failed");
            }
            for (uint32_t width : {99u, 100u, 101u}) {
                // Odd differences between source and slot require half-pixel interpolation.
                std::vector<uint16_t> ramp(size_t(width) * h * 4);
                for (uint32_t y = 0; y < h; ++y)
                    for (uint32_t x = 0; x < width; ++x) {
                        size_t o = (size_t(y) * width + x) * 4;
                        ramp[o] = uint16_t(x * 500);
                        ramp[o+3] = 65535;
                    }
                for (bool swapped : {false, true}) {
                    auto ed = spk::Json::object();
                    ed.set("composite_mode", spk::Json(std::string("half_frame")));
                    ed.set("half_frame_divider", spk::Json(std::string("none")));
                    ed.set("half_frame_swap", spk::Json(swapped));
                    auto image = mobile::apply_edits(ramp.data(), width, h, width, ed);
                    uint32_t dw = swapped ? width - width/2 : width/2;
                    for (uint32_t x = 0; x < dw; ++x)
                        check(image.rgba[(x + (swapped ? width/2 : 0))*4] == x*500 + (width-dw)*250,
                              "Overlapping half-frame centre crop damaged pixels");
                }
            }
            std::cout << "Four new film gates and half-frame passed\n";
        }
        // Export performance optimizations regression (Items 1, 2, 3, 5):
        // - Persistent worker pool correctness & exception propagation
        // - Lazy sRGB16 foliage gate parity with float sRGB foliage gate
        // - FD export with out_sha256 == nullptr byte-identical to hashed output
        {
            // 1. Persistent worker pool exact coverage & exception propagation
            {
                const uint32_t n = 4097;
                std::vector<int> hits(n, 0);
                mobile::parallel_for(n, 17u, [&](uint32_t i0, uint32_t i1) {
                    for (uint32_t i = i0; i < i1; ++i) hits[i] += 1;
                });
                for (uint32_t i = 0; i < n; ++i) {
                    check(hits[i] == 1, "parallel_for missed or duplicated index");
                }
                bool caught = false;
                try {
                    mobile::parallel_for(256u, 8u, [&](uint32_t i0, uint32_t i1) {
                        if (i0 <= 128u && 128u < i1) throw std::runtime_error("pool test boom");
                    });
                } catch (const std::runtime_error &ex) {
                    caught = std::string(ex.what()) == "pool test boom";
                }
                check(caught, "parallel_for did not propagate worker exception cleanly");
            }

            // 2. Lazy sRGB16 foliage gate matches float sRGB foliage gate
            {
                const uint32_t gw = 32, gh = 24;
                std::vector<float> rgb(size_t(gw) * gh * 3);
                std::vector<uint16_t> rgba16(size_t(gw) * gh * 4);
                for (uint32_t y = 0; y < gh; ++y) {
                    for (uint32_t x = 0; x < gw; ++x) {
                        const float r = (x < gw / 2) ? 0.16f : 0.78f;
                        const float g = (x < gw / 2) ? 0.62f : 0.56f;
                        const float b = (x < gw / 2) ? 0.18f : 0.44f;
                        const size_t i3 = (size_t(y) * gw + x) * 3;
                        const size_t i4 = (size_t(y) * gw + x) * 4;
                        rgb[i3 + 0] = r; rgb[i3 + 1] = g; rgb[i3 + 2] = b;
                        rgba16[i4 + 0] = uint16_t(std::lround(r * 65535.f));
                        rgba16[i4 + 1] = uint16_t(std::lround(g * 65535.f));
                        rgba16[i4 + 2] = uint16_t(std::lround(b * 65535.f));
                        rgba16[i4 + 3] = 65535;
                    }
                }
                const auto g_float = mobile::build_foliage_gate(rgb.data(), gw, gh, false);
                const auto g_u16 = mobile::build_foliage_gate_srgb16(rgba16.data(), gw, gh, gw);
                check(g_float.active() && g_u16.active(), "Both foliage gates must detect green foliage");
                check(g_float.data.size() == g_u16.data.size(), "Foliage gate buffer size mismatch");
                for (size_t i = 0; i < g_float.data.size(); ++i) {
                    check(std::abs(int(g_float.data[i]) - int(g_u16.data[i])) <= 1,
                          "sRGB16 foliage gate drifted from float sRGB foliage gate");
                }
            }

            // 4. FD export without SHA-256 matches hashed output byte-for-byte
            {
                const auto p_no_sha = directory / "nosha-check.jpg";
                const auto p_with_sha = directory / "withsha-check.jpg";
                const uint32_t sw = 96, sh = 64;
                std::vector<uint16_t> img(size_t(sw) * sh * 4, 32768);
                auto ed = spk::Json::object();
                ed.set("export_quality", spk::Json(92.0));
                uint64_t b1 = 0, b2 = 0;
                std::string sha;
                const std::string res_dir = argv[1];
                int fd1 = ::open(p_no_sha.c_str(), O_RDWR | O_CREAT | O_TRUNC, 0644);
                mobile::write_image_strided_fd(img.data(), sw, sh, sw, fd1, "jpeg", res_dir, ed, nullptr, &b1);
                ::close(fd1);
                int fd2 = ::open(p_with_sha.c_str(), O_RDWR | O_CREAT | O_TRUNC, 0644);
                mobile::write_image_strided_fd(img.data(), sw, sh, sw, fd2, "jpeg", res_dir, ed, &sha, &b2);
                ::close(fd2);
                check(b1 == b2 && b1 > 0, "No-SHA FD export byte count mismatch");
                check(read(p_no_sha) == read(p_with_sha), "No-SHA FD export bytes differed from SHA export");
            }

            // 5. NEON 8x8 DCT + 2x2 subsampling + countr_zero AC loop decode-back quality on odd and even sizes
            for (uint32_t sw : {333u, 334u}) {
                const uint32_t sh = sw - 106;
                std::vector<uint16_t> img(size_t(sw) * sh * 4);
                for (uint32_t y = 0; y < sh; ++y) {
                    for (uint32_t x = 0; x < sw; ++x) {
                        const size_t i = (size_t(y) * sw + x) * 4;
                        const uint8_t r = uint8_t((x * 255u) / (sw - 1u));
                        const uint8_t g = uint8_t((y * 255u) / (sh - 1u));
                        const double wave = 0.5 + 0.45 * std::sin(double(x) * 0.09) * std::cos(double(y) * 0.07);
                        const uint8_t b = uint8_t(std::lround(wave * 255.0));
                        img[i + 0] = uint16_t(r) * 257u;
                        img[i + 1] = uint16_t(g) * 257u;
                        img[i + 2] = uint16_t(b) * 257u;
                        img[i + 3] = 65535;
                    }
                }
                const std::string res_dir = argv[1];
                for (int q : {95, 90, 85}) {
                    const auto jp = directory / ("neon_" + std::to_string(sw) + "_q" + std::to_string(q) + ".jpg");
                    auto ed = spk::Json::object();
                    ed.set("export_quality", spk::Json(double(q)));
                    mobile::write_image_strided(img.data(), sw, sh, sw, jp.string(), "jpeg", res_dir, ed);
                    const auto bytes = read(jp);
                    int dw = 0, dh = 0, dc = 0;
                    unsigned char *dec = stbi_load_from_memory(bytes.data(), int(bytes.size()), &dw, &dh, &dc, 3);
                    check(dec != nullptr && uint32_t(dw) == sw && uint32_t(dh) == sh,
                          "JPEG decode failed for Q" + std::to_string(q));
                    double mse = 0.0;
                    for (uint32_t y = 0; y < sh; ++y) {
                        for (uint32_t x = 0; x < sw; ++x) {
                            const size_t si = (size_t(y) * sw + x) * 4;
                            const size_t di = (size_t(y) * sw + x) * 3;
                            for (int k = 0; k < 3; ++k) {
                                const double diff = double(img[si + k] / 257u) - double(dec[di + k]);
                                mse += diff * diff;
                            }
                        }
                    }
                    stbi_image_free(dec);
                    mse /= double(size_t(sw) * sh * 3);
                    const double psnr = mse > 0.0 ? 10.0 * std::log10(255.0 * 255.0 / mse) : 99.0;
                    const double min_psnr = (q == 95) ? 38.0 : (q == 90) ? 31.0 : 29.0;
                    check(psnr >= min_psnr,
                          "NEON JPEG Q" + std::to_string(q) + " PSNR too low: " + std::to_string(psnr));
                }
            }
            std::cout << "Export perf regression: pool, sRGB16 foliage gate, no-SHA FD & NEON JPEG passed\n";
        }

        check_hdr_edit(directory);
        check_film_strength();
        check_synthetic_hdr();
        check_engine_hdr_params(argv[1]);
        check_fast_codecs(directory, argv[1]);
        check_film_border();
        check_date_imprint();
        check_foliage_guard();
        check_film_cards(argv[1]);
        check_seasonal_overlay(argv[1]);
        {
            // Soft Focus Filter + Sharpen & Texture + HDR gainmap compatibility regression.
            mobile::Image16 synth;
            synth.width = 160;
            synth.height = 120;
            synth.rgba.resize(size_t(synth.width) * synth.height * 4);
            for (uint32_t y = 0; y < synth.height; ++y) {
                for (uint32_t x = 0; x < synth.width; ++x) {
                    const size_t idx = (size_t(y) * synth.width + x) * 4;
                    const bool lamp = (x >= 65 && x < 95 && y >= 45 && y < 75);
                    const bool step = (x >= 120);
                    const uint16_t v = lamp ? 64000u : (step ? 40000u : 8000u);
                    synth.rgba[idx + 0] = v;
                    synth.rgba[idx + 1] = v;
                    synth.rgba[idx + 2] = v;
                    synth.rgba[idx + 3] = 65535u;
                }
            }
            auto id_edits = spk::Json::object();
            id_edits.set("soft_filter", spk::Json(std::string("none")));
            id_edits.set("soft_filter_grade", spk::Json(1.0));
            id_edits.set("grade_texture", spk::Json(0.0));
            id_edits.set("grade_sharpen", spk::Json(0.0));
            check(mobile::is_identity_edits(id_edits), "Default soft_filter/sharpen must remain identity");

            auto pixel_r = [](const mobile::Image16 &im, uint32_t x, uint32_t y) {
                return im.rgba[(size_t(y) * im.width + x) * 4];
            };
            // Test all 4 soft focus modes bloom highlights into adjacent dark pixels.
            uint16_t black_shadow = 0, white_shadow = 0;
            for (const std::string kind : {"black_mist", "white_mist", "glimmer", "bloom"}) {
                auto lo = spk::Json::object();
                lo.set("soft_filter", spk::Json(kind));
                lo.set("soft_filter_grade", spk::Json(0.0));
                check(!mobile::is_identity_edits(lo), "Active soft filter must not be identity: " + kind);
                auto hi = spk::Json::object();
                hi.set("soft_filter", spk::Json(kind));
                hi.set("soft_filter_grade", spk::Json(4.0));
                auto out_lo = mobile::apply_edits(synth.rgba.data(), synth.width, synth.height, synth.width, lo);
                auto out_hi = mobile::apply_edits(synth.rgba.data(), synth.width, synth.height, synth.width, hi);
                // Adjacent to bright lamp (x=63, y=60) should bloom above base 8000, stronger at grade 4.
                const uint16_t halo_lo = pixel_r(out_lo, 63, 60);
                const uint16_t halo_hi = pixel_r(out_hi, 63, 60);
                check(halo_lo > 8050u, "Soft filter " + kind + " did not diffuse highlight");
                check(halo_hi > halo_lo, "Soft filter " + kind + " grade 4 must exceed grade 0");
                if (kind == "black_mist") black_shadow = pixel_r(out_hi, 5, 5);
                if (kind == "white_mist") white_shadow = pixel_r(out_hi, 5, 5);
            }
            check(white_shadow > black_shadow + 1500u,
                  "White mist should lift far shadows more than black mist");

            // Test Sharpen & Texture + edge mask protection.
            auto sh_no_mask = spk::Json::object();
            sh_no_mask.set("grade_sharpen", spk::Json(80.0));
            sh_no_mask.set("grade_sharpen_radius", spk::Json(1.5));
            sh_no_mask.set("grade_sharpen_mask", spk::Json(0.0));
            check(!mobile::is_identity_edits(sh_no_mask), "Active sharpen must not be identity");
            auto sh_out = mobile::apply_edits(synth.rgba.data(), synth.width, synth.height, synth.width, sh_no_mask);
            // Right of step edge (x=120) should overshoot above 40000; left (x=119) undershoot below 8000.
            check(pixel_r(sh_out, 120, 10) > 40500u, "Sharpen must boost bright side of step edge");
            check(pixel_r(sh_out, 119, 10) < 7500u, "Sharpen must deepen dark side of step edge");

            auto tx_pos = spk::Json::object();
            tx_pos.set("grade_texture", spk::Json(75.0));
            check(!mobile::is_identity_edits(tx_pos), "Active texture must not be identity");
            auto tx_out = mobile::apply_edits(synth.rgba.data(), synth.width, synth.height, synth.width, tx_pos);
            check(pixel_r(tx_out, 120, 10) > 40300u, "Positive texture must enhance micro-contrast at edge");

            // grade_enabled=false disables sharpen/texture while soft_filter stays independent.
            auto grade_off = spk::Json::object();
            grade_off.set("grade_enabled", spk::Json(false));
            grade_off.set("grade_sharpen", spk::Json(80.0));
            grade_off.set("grade_texture", spk::Json(80.0));
            check(mobile::is_identity_edits(grade_off), "grade_enabled=false must disable sharpen/texture");

            // HDR gainmap compatibility when both soft_filter and sharpen are active.
            auto hdr_both = spk::Json::object();
            hdr_both.set("soft_filter", spk::Json(std::string("black_mist")));
            hdr_both.set("soft_filter_grade", spk::Json(2.0));
            hdr_both.set("grade_sharpen", spk::Json(40.0));
            auto hdr_res = mobile::apply_edits_hdr_gainmap(
                synth.rgba.data(), nullptr, synth.width, synth.height, synth.width,
                hdr_both, 2.0, false, nullptr, "", true, nullptr);
            check(hdr_res.sdr.width == synth.width && hdr_res.gain_width == (synth.width + 3) / 4,
                  "HDR gainmap dimensions broken with soft_filter + sharpen");
            std::cout << "Soft focus & sharpen/texture regression passed\n";
        }
        mobile::Image16 image;
        image.width = 320;
        image.height = 224;
        image.rgba.resize(size_t(image.width) * image.height * 4);
        uint32_t random = 314159;
        for (uint32_t row = 0; row < image.height; row++)
            for (uint32_t column = 0; column < image.width; column++) {
                random = random * 1664525 + 1013904223;
                size_t offset = (size_t(row) * image.width + column) * 4;
                image.rgba[offset] = uint16_t((column * 157 + (random & 8191)) % 65536);
                image.rgba[offset + 1] = uint16_t((row * 239 + ((random >> 8) & 8191)) % 65536);
                image.rgba[offset + 2] = uint16_t((column * 71 + row * 83 + (random >> 20)) % 65536);
                image.rgba[offset + 3] = 65535;
            }
        const auto original = image.rgba;
        check_focal_exif(image, directory, argv[1]);
        size_t previous_size = 0;
        int previous_quantizer = 0;
        for (int quality : {95, 90, 85}) {
            auto edits = spk::Json::object();
            edits.set("export_quality", spk::Json(double(quality)));
            auto dimensions = mobile::output_dimensions(image.width, image.height, edits);
            check(dimensions.at("width").as_int() == int(image.width), "Quality changes width");
            check(dimensions.at("height").as_int() == int(image.height), "Quality changes height");
            auto unchanged = mobile::apply_edits(
                image.rgba.data(), image.width, image.height, image.width, edits);
            check(unchanged.rgba == original, "Encoding quality must not alter developed pixels");
            auto graded = spk::Json::object();
            graded.set("grade_exposure", spk::Json(1.0));
            auto gradedImage = mobile::apply_edits(
                image.rgba.data(), image.width, image.height, image.width, graded);
            check(gradedImage.rgba != original, "Grade edits must not use the identity fast path");
            auto cropped = spk::Json::object();
            cropped.set("geo_w", spk::Json(0.5));
            auto croppedImage = mobile::apply_edits(
                image.rgba.data(), image.width, image.height, image.width, cropped);
            check(croppedImage.width == image.width / 2, "Geometry crop width changed");
            auto framed = spk::Json::object();
            framed.set("edge_style", spk::Json(std::string("135_black")));
            framed.set("edge_amount", spk::Json(6.0));
            auto framedImage = mobile::apply_edits(
                image.rgba.data(), image.width, image.height, image.width, framed);
            check(framedImage.width > image.width, "Frame edits must not use the identity fast path");
            auto path = directory / ("quality-" + std::to_string(quality) + ".jpg");
            mobile::write_image(image, path.string(), "jpeg", argv[1], edits);
            auto bytes = read(path);
            int width = 0, height = 0, channels = 0;
            unsigned char *decoded =
                stbi_load_from_memory(bytes.data(), int(bytes.size()), &width, &height, &channels, 3);
            check(decoded != nullptr, "JPEG must decode");
            stbi_image_free(decoded);
            check(width == int(image.width) && height == int(image.height), "JPEG resized");
            int quantizer = first_quantizer(bytes);
            check(quantizer == (quality == 95 ? 2 : quality == 90 ? 3 : 5), "Wrong JPEG quality");
            if (previous_size) {
                check(bytes.size() < previous_size, "Lower quality must reduce this texture fixture");
                check(quantizer > previous_quantizer, "JPEG preset did not reach encoder");
            }
            previous_size = bytes.size();
            previous_quantizer = quantizer;
            check(image.rgba == original, "Export modified its input");
            std::cout << "JPEG " << quality << ": " << width << "x" << height
                      << ", " << bytes.size() << " bytes, quantizer " << quantizer << "\n";
        }
        for (const std::string format : {"png", "tiff"}) {
            std::vector<uint8_t> previous;
            for (int quality : {95, 85}) {
                auto edits = spk::Json::object();
                edits.set("export_quality", spk::Json(double(quality)));
                auto path = directory / (format + "-" + std::to_string(quality) + "." + format);
                mobile::write_image(image, path.string(), format, argv[1], edits);
                auto bytes = read(path);
                if (format == "png") {
                    check(bytes.at(0) == 137 && bytes.at(1) == 'P', "PNG header missing");
                    check(bytes.at(24) == 16, "PNG must remain 16 bit");
                    check(big32(bytes, 16) == image.width && big32(bytes, 20) == image.height,
                          "PNG resized");
                } else {
                    check_tiff(bytes, image.width, image.height);
                }
                if (!previous.empty()) check(bytes == previous, "JPEG quality leaked into " + format);
                previous = std::move(bytes);
            }
            std::cout << format << ": 16 bit, original dimensions, quality-independent bytes\n";
        }
        std::cout << "Export quality encoding regression passed\n";
        return 0;
    } catch (const std::exception &error) {
        std::cerr << error.what() << "\n";
        return 1;
    }
}
