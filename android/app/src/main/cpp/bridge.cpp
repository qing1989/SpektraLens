// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
#include "edit_pipeline.hpp"
#include "engine_boot.hpp"
#include "output.hpp"
#include "raw_adapter.hpp"
#include "spektrafilm/spk_engine.h"
#include <algorithm>
#include <array>
#include <chrono>
#include <android/bitmap.h>
#include <cmath>
#include <cstdint>
#include <jni.h>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <vector>
#if defined(__ARM_NEON) || defined(__aarch64__)
#include <arm_neon.h>
#endif

namespace {
constexpr double kHdrHeadroomStops = 1.4;
const double kHdrRatioMax = std::pow(2.0, kHdrHeadroomStops);
std::mutex g_resources_mutex;
std::string g_resources;
void remember_resources(const std::string &path) {
    std::lock_guard<std::mutex> lock(g_resources_mutex);
    g_resources = path;
}
std::string last_resources() {
    std::lock_guard<std::mutex> lock(g_resources_mutex);
    return g_resources;
}
struct SessionState {
    spk_session *session = nullptr;
    mobile::Image16 source_srgb16;
    mobile::FoliageGateMap foliage_gate;
    bool foliage_gate_ready = false;
    // The last params handed to the engine, so a render can send only what changed. The engine
    // keeps its cached negative for print-layer edits; re-sending every field made every render
    // look like a film change and dropped that cache. Track the app's own keys separately from
    // the engine's full schema so engine-only defaults do not look like removed app keys.
    std::string applied_params;
    std::vector<std::string> app_param_keys;
    void release() {
        if (session) {
            spk_session_release(session);
            session = nullptr;
        }
        source_srgb16 = {};
        foliage_gate.clear();
        foliage_gate_ready = false;
        applied_params.clear();
        app_param_keys.clear();
    }
    ~SessionState() { release(); }
};
struct Context {
    spk_engine *engine = nullptr;
    SessionState main;
    SessionState thumb;
    std::string resources, raw_path;
    mobile::RawImage raw_preview;
    int raw_preview_edge = 0;
    spk_result preview_source{};
    std::string preview_params;
    void clear_preview() {
        spk_result_free(&preview_source);
        preview_source = {};
        preview_params.clear();
    }
    ~Context() {
        clear_preview();
        thumb.release();
        main.release();
        if (engine)
            spk_engine_destroy(engine);
    }
};
std::string utf(JNIEnv *e, jstring s) {
    if (!s)
        throw std::runtime_error("Missing string");
    const char *p = e->GetStringUTFChars(s, nullptr);
    if (!p)
        throw std::bad_alloc();
    std::string out(p);
    e->ReleaseStringUTFChars(s, p);
    return out;
}
Context *ctx(jlong p) {
    if (!p)
        throw std::runtime_error("Engine is closed");
    return reinterpret_cast<Context *>(p);
}
void fail(JNIEnv *e, const std::string &message) {
    if (!e->ExceptionCheck())
        e->ThrowNew(e->FindClass("java/lang/IllegalStateException"), message.c_str());
}
void check(Context *c, spk_status status) {
    if (status != SPK_OK)
        throw std::runtime_error(spk_last_error(c->engine));
}
spk::Json json(const std::string &s) {
    spk::Json j;
    std::string error;
    if (!spk::Json::parse(s, j, error) || !j.is_object())
        throw std::runtime_error("Invalid edits: " + error);
    return j;
}
bool same_json(const spk::Json &a, const spk::Json &b) {
    if (a.type() != b.type()) return false;
    switch (a.type()) {
        case spk::Json::Type::Null: return true;
        case spk::Json::Type::Bool: return a.as_bool() == b.as_bool();
        case spk::Json::Type::Number: return a.as_double() == b.as_double();
        case spk::Json::Type::String: return a.as_string() == b.as_string();
        case spk::Json::Type::Array:
            if (a.items().size() != b.items().size()) return false;
            for (size_t i = 0; i < a.items().size(); ++i)
                if (!same_json(a.items()[i], b.items()[i])) return false;
            return true;
        case spk::Json::Type::Object:
            if (a.fields().size() != b.fields().size()) return false;
            for (const auto &kv : a.fields()) {
                auto it = b.fields().find(kv.first);
                if (it == b.fields().end() || !same_json(kv.second, it->second)) return false;
            }
            return true;
    }
    return false;
}
void remember_app_keys(SessionState &slot, const spk::Json &obj) {
    slot.app_param_keys.clear();
    if (!obj.is_object()) return;
    slot.app_param_keys.reserve(obj.fields().size());
    for (const auto &kv : obj.fields()) slot.app_param_keys.push_back(kv.first);
}
void remember_app_keys(SessionState &slot, const std::string &p) {
    spk::Json parsed;
    std::string error;
    if (spk::Json::parse(p, parsed, error) && parsed.is_object()) remember_app_keys(slot, parsed);
    else slot.app_param_keys.clear();
}
void remember_engine_params(SessionState &slot) {
    if (!slot.session) {
        slot.applied_params.clear();
        return;
    }
    char *reply = nullptr;
    auto status = spk_get_params(slot.session, &reply);
    if (status == SPK_OK && reply) slot.applied_params = reply;
    else slot.applied_params.clear();
    if (reply) spk_string_free(reply);
}
void set_params_slot(Context *c, SessionState &slot, const std::string &p) {
    if (!slot.session)
        throw std::runtime_error("No photograph loaded");
    if (slot.applied_params == p) return;
    std::string delta = p;
    spk::Json next, previous;
    std::string error;
    bool parsed_next = spk::Json::parse(p, next, error) && next.is_object();
    if (parsed_next &&
        spk::Json::parse(slot.applied_params, previous, error) && previous.is_object()) {
        spk::Json change = spk::Json::object();
        for (const auto &kv : next.fields()) {
            auto it = previous.fields().find(kv.first);
            if (it == previous.fields().end() || !same_json(it->second, kv.second))
                change.set(kv.first, kv.second);
        }
        // Only treat a key as removed when it was explicitly sent by the app previously;
        // engine-only schema fields absent from the app payload must not force a full resend.
        bool removed = false;
        for (const auto &key : slot.app_param_keys)
            if (!next.has(key)) {
                change = next;
                removed = true;
                break;
            }
        if (!removed && change.fields().empty()) {
            remember_app_keys(slot, next);
            return;
        }
        delta = change.dump();
    }
    char *reply = nullptr;
    auto status = spk_set_params(slot.session, delta.c_str(), &reply);
    if (status == SPK_OK) {
        if (reply) {
            spk::Json applied;
            if (spk::Json::parse(reply, applied, error) && applied.at("params").is_object())
                slot.applied_params = applied.at("params").dump();
            else
                slot.applied_params = p;
        } else {
            slot.applied_params = p;
        }
        if (parsed_next) remember_app_keys(slot, next);
        else remember_app_keys(slot, p);
    }
    if (reply)
        spk_string_free(reply);
    check(c, status);
}
void set_params(Context *c, const std::string &p) {
    set_params_slot(c, c->main, p);
}
bool is_no_film_params(const std::string &p) {
    if (p.find("\"none\"") == std::string::npos) return false;
    spk::Json pj;
    std::string error;
    return spk::Json::parse(p, pj, error) && pj.is_object() &&
           pj.at("film_stock").as_string() == "none";
}
std::string sanitize_open_params(const std::string &p) {
    if (!is_no_film_params(p)) return p;
    spk::Json pj;
    std::string error;
    if (spk::Json::parse(p, pj, error) && pj.is_object()) {
        pj.set("film_stock", spk::Json(std::string("fujifilm_c200")));
        return pj.dump();
    }
    return p;
}
mobile::Image16 make_source_srgb16(Context *c, const float *rgb, uint32_t w, uint32_t h,
                         bool linear_prophoto) {
    mobile::Image16 im;
    im.width = w;
    im.height = h;
    const size_t total = size_t(w) * h;
    im.rgba.resize(total * 4);
    if (linear_prophoto) {
        char *reply = nullptr;
        const float *cmax = nullptr;
        uint32_t count = 0;
        const int rc = spk_output_transform(c->engine, "ProPhoto RGB", "sRGB",
                                            "{\"algorithm\":\"off\"}", &reply, &cmax, &count);
        std::string encoded = reply ? reply : "";
        spk_string_free(reply);
        check(c, rc);
        auto transform = json(encoded);
        const auto &m = transform.at("matrix").items();
        if (m.size() < 9) throw std::runtime_error("output transform matrix is incomplete");
        float mat[9];
        for (int idx = 0; idx < 9; idx++) mat[idx] = float(m[idx].as_double());
        auto convert_prophoto = [&](uint32_t y0, uint32_t y1) {
            for (uint32_t y = y0; y < y1; ++y) {
                const float *src = rgb + size_t(y) * w * 3;
                uint16_t *dst = im.rgba.data() + size_t(y) * w * 4;
                for (uint32_t x = 0; x < w; ++x) {
                    const float r0 = src[x * 3 + 0], g0 = src[x * 3 + 1], b0 = src[x * 3 + 2];
                    for (int k = 0; k < 3; ++k) {
                        const float v = mat[k * 3 + 0] * r0 + mat[k * 3 + 1] * g0 + mat[k * 3 + 2] * b0;
                        dst[x * 4 + k] = uint16_t(
                            std::lround(std::clamp(spkhost::cctf_encode_mode(v, 0), 0.f, 1.f) * 65535.f));
                    }
                    dst[x * 4 + 3] = 65535;
                }
            }
        };
        if (total >= 2000000ull && h >= 64) {
            mobile::parallel_for(h, 32u, convert_prophoto);
        } else {
            convert_prophoto(0, h);
        }
    } else {
        auto convert_rows = [&](uint32_t y0, uint32_t y1) {
            for (uint32_t y = y0; y < y1; ++y) {
                const float *src = rgb + size_t(y) * w * 3;
                uint16_t *dst = im.rgba.data() + size_t(y) * w * 4;
                for (uint32_t x = 0; x < w; ++x) {
                    dst[x * 4 + 0] = uint16_t(std::lround(std::clamp(src[x * 3 + 0], 0.f, 1.f) * 65535.f));
                    dst[x * 4 + 1] = uint16_t(std::lround(std::clamp(src[x * 3 + 1], 0.f, 1.f) * 65535.f));
                    dst[x * 4 + 2] = uint16_t(std::lround(std::clamp(src[x * 3 + 2], 0.f, 1.f) * 65535.f));
                    dst[x * 4 + 3] = 65535;
                }
            }
        };
        if (total >= 2000000ull && h >= 64) {
            mobile::parallel_for(h, 32u, convert_rows);
        } else {
            convert_rows(0, h);
        }
    }
    return im;
}
bool should_skip_initial_foliage_gate(const std::string &p) {
    if (is_no_film_params(p)) return true;
    spk::Json pj;
    std::string error;
    if (spk::Json::parse(p, pj, error) && pj.is_object()) {
        if (pj.at("print_stock").as_string() == "ilford_multigrade_iv_rc") return true;
    }
    return false;
}
void ensure_foliage_gate(SessionState &slot) {
    if (slot.foliage_gate_ready) return;
    if (!slot.source_srgb16.rgba.empty()) {
        slot.foliage_gate = mobile::build_foliage_gate_srgb16(
            slot.source_srgb16.rgba.data(), slot.source_srgb16.width, slot.source_srgb16.height,
            slot.source_srgb16.width);
    }
    slot.foliage_gate_ready = true;
}
void open_rgb_slot(Context *c, SessionState &slot, const float *rgb, uint32_t w, uint32_t h,
                   const std::string &p, bool linear_prophoto, bool is_main) {
    if (is_main) {
        // Release any retained mapped preview buffer BEFORE spk_open triggers trim_pool(0) /
        // pipeline allocation, avoiding live buffer reuse or peak memory doubling.
        c->clear_preview();
    }
    auto source = make_source_srgb16(c, rgb, w, h, linear_prophoto);
    const std::string open_p = sanitize_open_params(p);
    spk_image image{rgb, w, h, 3};
    char *reply = nullptr;
    auto next = spk_open(c->engine, &image, open_p.c_str(), &reply);
    if (reply)
        spk_string_free(reply);
    if (!next)
        throw std::runtime_error(spk_last_error(c->engine));
    if (slot.session)
        spk_session_release(slot.session);
    slot.session = next;
    // Never pair the previous session with a new source after a failed spk_open.
    slot.source_srgb16 = std::move(source);
    slot.foliage_gate.clear();
    slot.foliage_gate_ready = false;
    remember_engine_params(slot);
    remember_app_keys(slot, open_p);
    if (!should_skip_initial_foliage_gate(p)) {
        slot.foliage_gate = mobile::build_foliage_gate(rgb, w, h, linear_prophoto);
        slot.foliage_gate_ready = true;
    }
}
void open_rgb(Context *c, const float *rgb, uint32_t w, uint32_t h, const std::string &p,
              bool linear_prophoto) {
    open_rgb_slot(c, c->main, rgb, w, h, p, linear_prophoto, true);
}
mobile::RawImage downsample_linear_rgb(const mobile::RawImage &src, int target_long_edge) {
    const uint32_t sw = src.width, sh = src.height;
    const uint32_t cur = std::max(sw, sh);
    if (target_long_edge <= 0 || cur <= uint32_t(target_long_edge)) return src;
    const float scale = float(target_long_edge) / float(cur);
    const uint32_t dw = std::max<uint32_t>(1, uint32_t(std::lround(sw * scale)));
    const uint32_t dh = std::max<uint32_t>(1, uint32_t(std::lround(sh * scale)));
    mobile::RawImage dst;
    dst.width = dw;
    dst.height = dh;
    dst.rgb.resize(size_t(dw) * dh * 3);
    const float rx = float(sw) / float(dw);
    const float ry = float(sh) / float(dh);
    for (uint32_t y = 0; y < dh; ++y) {
        const float y0f = y * ry;
        const float y1f = std::min(float(sh), (y + 1) * ry);
        const uint32_t y0 = uint32_t(y0f);
        const uint32_t y1 = std::min(sh, std::max(y0 + 1, uint32_t(std::ceil(y1f))));
        for (uint32_t x = 0; x < dw; ++x) {
            const float x0f = x * rx;
            const float x1f = std::min(float(sw), (x + 1) * rx);
            const uint32_t x0 = uint32_t(x0f);
            const uint32_t x1 = std::min(sw, std::max(x0 + 1, uint32_t(std::ceil(x1f))));
            float acc[3] = {0.f, 0.f, 0.f};
            float wsum = 0.f;
            for (uint32_t sy = y0; sy < y1; ++sy) {
                const float wy = std::min(float(sy + 1), y1f) - std::max(float(sy), y0f);
                if (wy <= 0.f) continue;
                const float *srow = src.rgb.data() + size_t(sy) * sw * 3;
                for (uint32_t sx = x0; sx < x1; ++sx) {
                    const float wx = std::min(float(sx + 1), x1f) - std::max(float(sx), x0f);
                    const float weight = wx * wy;
                    if (weight <= 0.f) continue;
                    const float *px = srow + size_t(sx) * 3;
                    acc[0] += px[0] * weight;
                    acc[1] += px[1] * weight;
                    acc[2] += px[2] * weight;
                    wsum += weight;
                }
            }
            const float inv = wsum > 0.f ? 1.f / wsum : 1.f;
            float *out = dst.rgb.data() + (size_t(y) * dw + x) * 3;
            out[0] = acc[0] * inv;
            out[1] = acc[1] * inv;
            out[2] = acc[2] * inv;
        }
    }
    return dst;
}
mobile::Image16 bitmap_pixels(JNIEnv *e, jobject bitmap) {
    AndroidBitmapInfo info{};
    if (AndroidBitmap_getInfo(e, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888)
        throw std::runtime_error("Input must be RGBA8888 sRGB");
    mobile::Image16 image;
    image.width = info.width;
    image.height = info.height;
    image.rgba.resize(size_t(info.width) * info.height * 4);
    void *pixels = nullptr;
    if (AndroidBitmap_lockPixels(e, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS)
        throw std::runtime_error("Cannot read input");
    for (uint32_t y = 0; y < info.height; y++) {
        auto row = static_cast<uint8_t *>(pixels) + y * info.stride;
        for (uint32_t x = 0; x < info.width; x++)
            for (int k = 0; k < 4; k++)
                image.rgba[(size_t(y) * info.width + x) * 4 + k] = uint16_t(row[x * 4 + k]) * 257;
    }
    AndroidBitmap_unlockPixels(e, bitmap);
    return image;
}
jobject bitmap(JNIEnv *e, const uint16_t *src, uint32_t w, uint32_t h, uint32_t stride,
               bool has_alpha = false) {
    auto bc = e->FindClass("android/graphics/Bitmap"),
         cc = e->FindClass("android/graphics/Bitmap$Config");
    auto config = e->GetStaticObjectField(
        cc, e->GetStaticFieldID(cc, "ARGB_8888", "Landroid/graphics/Bitmap$Config;"));
    auto out = e->CallStaticObjectMethod(
        bc,
        e->GetStaticMethodID(bc, "createBitmap",
                             "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;"),
        jint(w), jint(h), config);
    if (e->ExceptionCheck() || !out)
        return nullptr;
    if (!has_alpha)
        e->CallVoidMethod(out, e->GetMethodID(bc, "setHasAlpha", "(Z)V"), JNI_FALSE);
    AndroidBitmapInfo info{};
    AndroidBitmap_getInfo(e, out, &info);
    void *pixels = nullptr;
    if (AndroidBitmap_lockPixels(e, out, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS)
        throw std::runtime_error("Cannot write preview");
    for (uint32_t y = 0; y < h; y++) {
        auto row = static_cast<uint8_t *>(pixels) + y * info.stride;
        uint32_t x = 0;
        if (!has_alpha) {
#if defined(__ARM_NEON) || defined(__aarch64__)
            const uint16x8_t bias = vdupq_n_u16(128);
            const uint8x8_t alpha255 = vdup_n_u8(255);
            for (; x + 8 <= w; x += 8) {
                const uint16x8x4_t px = vld4q_u16(src + (size_t(y) * stride + x) * 4);
                auto conv = [&](uint16x8_t v) {
                    const uint16x8_t t = vqaddq_u16(v, bias);
                    return vshrn_n_u16(vsubq_u16(t, vshrq_n_u16(t, 8)), 8);
                };
                uint8x8x4_t dst;
                dst.val[0] = conv(px.val[0]);
                dst.val[1] = conv(px.val[1]);
                dst.val[2] = conv(px.val[2]);
                dst.val[3] = alpha255;
                vst4_u8(row + x * 4, dst);
            }
#endif
            for (; x < w; x++) {
                const auto *rgba = src + (size_t(y) * stride + x) * 4;
                for (int k = 0; k < 3; k++) {
                    const uint32_t t = uint32_t(rgba[k]) + 128u;
                    row[x * 4 + k] = uint8_t((t - (t >> 8)) >> 8);
                }
                row[x * 4 + 3] = 255;
            }
        } else {
            for (; x < w; x++) {
                const auto *rgba = src + (size_t(y) * stride + x) * 4;
                const uint32_t alpha = rgba[3];
                // Android's ARGB_8888 Canvas bitmaps store premultiplied colour.
                for (int k = 0; k < 3; k++) {
                    const uint32_t premul = alpha == 65535 ? rgba[k] : (rgba[k] * alpha + 32767) / 65535;
                    row[x * 4 + k] = uint8_t((premul + 128) / 257);
                }
                row[x * 4 + 3] = uint8_t((alpha + 128) / 257);
            }
        }
    }
    AndroidBitmap_unlockPixels(e, out);
    return out;
}
using Clock = std::chrono::steady_clock;
double elapsed_ms(Clock::time_point start) {
    return std::chrono::duration<double, std::milli>(Clock::now() - start).count();
}
bool is_monochrome_params(const std::string &p, const spk::Json &edits) {
    if (edits.at("silver_highlight_edr").as_bool()) return true;
    spk::Json pj;
    std::string error;
    if (spk::Json::parse(p, pj, error) && pj.is_object()) {
        if (pj.at("print_stock").as_string() == "ilford_multigrade_iv_rc") return true;
    }
    return false;
}
// Directly scanned positives have no paper EDR; monochrome has no colour EDR.
// Both still get a highlight-only gain map from the edited SDR (see
// apply_edits_hdr), so the exported file is usable HDR without pretending the
// engine produced extra highlight detail.
bool needs_synthetic_highlight(const std::string &p, const spk::Json &edits) {
    if (is_monochrome_params(p, edits)) return true;
    spk::Json pj;
    std::string error;
    return spk::Json::parse(p, pj, error) && pj.is_object() &&
           pj.at("scan_film").as_bool();
}
mobile::Image16 render_edit_slot(Context *c, SessionState &slot, const std::string &p,
                                 const spk::Json &edits, bool full,
                                 spk::Json *timings = nullptr, bool transparent_frame = false,
                                 mobile::PreviewAnalysis *analysis = nullptr,
                                 bool cache_preview = false,
                                 bool analysis_only = false) {
    const bool is_main = (&slot == &c->main);
    if (is_main && full) c->clear_preview();
    if (is_no_film_params(p) || mobile::film_strength_ratio(edits) == 0.f) {
        if (slot.source_srgb16.rgba.empty()) throw std::runtime_error("No photograph loaded");
        if (timings) {
            timings->set("set_params_ms", spk::Json(0.0));
            timings->set("spectral_ms", spk::Json(0.0));
            timings->set("reprint", spk::Json(false));
            timings->set("negative_cached", spk::Json(false));
        }
        auto start = Clock::now();
        // Original / no-film mode applies zero film simulation, so foliage recovery must stay off.
        auto out = mobile::apply_edits(slot.source_srgb16.rgba.data(), slot.source_srgb16.width,
                                       slot.source_srgb16.height, slot.source_srgb16.width, edits,
                                       transparent_frame, nullptr, c->resources,
                                       analysis, analysis_only);
        if (timings) timings->set("edits_ms", spk::Json(elapsed_ms(start)));
        return out;
    }
    const bool mono = is_monochrome_params(p, edits);
    if (!mono) ensure_foliage_gate(slot);
    const mobile::FoliageGateMap *foliage_gate = mono ? nullptr : &slot.foliage_gate;
    auto edit = [&](const spk_result &source) {
        auto start = Clock::now();
        auto out = mobile::apply_edits(source.rgba16, source.width, source.height,
                                       source.row_stride_px, edits, transparent_frame,
                                       foliage_gate, c->resources, analysis, analysis_only,
                                       &slot.source_srgb16);
        if (timings) timings->set("edits_ms", spk::Json(elapsed_ms(start)));
        return out;
    };
    if (is_main && !full && cache_preview && c->preview_source.rgba16 && c->preview_params == p)
        return edit(c->preview_source);

    if (is_main && cache_preview && !full) c->clear_preview();
    auto start = Clock::now();
    set_params_slot(c, slot, p);
    if (timings) timings->set("set_params_ms", spk::Json(elapsed_ms(start)));
    spk_result result{};
    try {
        start = Clock::now();
        // Reprint, not render: the engine drops a tier's negative when set_params sees a
        // shoot-layer change, and keeps it for print-layer ones. spk_reprint falls back to a
        // full film pass when no negative is cached, so a fresh session behaves exactly as
        // before while a print slider now only reruns the print stage.
        check(c, spk_reprint(slot.session, full ? "full" : "live", &result));
        if (timings) {
            timings->set("spectral_ms", spk::Json(elapsed_ms(start)));
            timings->set("reprint", spk::Json(result.reprint != 0));
            timings->set("negative_cached", spk::Json(result.negative_was_cached != 0));
        }
        auto out = edit(result);
        // Retain only the bounded editor preview on the main session.
        if (is_main && cache_preview && !full && result.width <= 1024 && result.height <= 1024) {
            c->clear_preview();
            c->preview_params = p;
            c->preview_source = result;
            result = {};
        }
        spk_result_free(&result);
        return out;
    } catch (...) {
        spk_result_free(&result);
        throw;
    }
}
mobile::Image16 render_edit(Context *c, const std::string &p, const spk::Json &edits, bool full,
                          spk::Json *timings = nullptr, bool transparent_frame = false,
                          mobile::PreviewAnalysis *analysis = nullptr,
                          bool cache_preview = false,
                          bool analysis_only = false) {
    return render_edit_slot(c, c->main, p, edits, full, timings, transparent_frame, analysis,
                            cache_preview, analysis_only);
}
inline float srgb_to_lin(float v) {
    return v <= .04045f ? v / 12.92f : std::pow((v + .055f) / 1.055f, 2.4f);
}

// A cheap luminance-ratio sample of the print pair before editing. If this stays
// at 1.0 while HDR is on, the engine's headroom did not reach the print, not
// the Ultra HDR encoder.
void put_pair_stats(const spk_result &sdr, const spk_result &hdr, spk::Json *timings) {
    if (!timings || !sdr.rgba16 || !hdr.rgba16 || !sdr.width || !sdr.height) return;
    constexpr float inv65535 = 1.f / 65535.f;
    double maximum = 1.0, sum = 0.0;
    size_t count = 0;
    for (uint32_t y = 0; y < sdr.height; y += 8) {
        const uint16_t *sr = sdr.rgba16 + size_t(y) * sdr.row_stride_px * 4;
        const uint16_t *hr = hdr.rgba16 + size_t(y) * hdr.row_stride_px * 4;
        for (uint32_t x = 0; x < sdr.width; x += 8) {
            const uint16_t *sp = sr + size_t(x) * 4;
            const uint16_t *hp = hr + size_t(x) * 4;
            const float s_lin[3] = {
                srgb_to_lin(sp[0] * inv65535),
                srgb_to_lin(sp[1] * inv65535),
                srgb_to_lin(sp[2] * inv65535),
            };
            const float s_y = s_lin[0] * .2126f + s_lin[1] * .7152f + s_lin[2] * .0722f;
            if (s_y < .02f) continue;
            const float h_y = (hp[0] * .2126f + hp[1] * .7152f + hp[2] * .0722f) * inv65535 * 4.f;
            if (h_y <= s_y + .002f) continue;
            const double ratio = std::clamp(double(h_y) / double(s_y), 1.0, kHdrRatioMax);
            maximum = std::max(maximum, ratio);
            sum += ratio;
            ++count;
        }
    }
    if (!count) return;
    timings->set("pair_ratio_max", spk::Json(maximum));
    timings->set("pair_ratio_mean", spk::Json(sum / double(count)));
    timings->set("pair_ratio_samples", spk::Json(double(count)));
}

mobile::HdrExportResult render_edit_hdr(Context *c, const std::string &p, const spk::Json &edits,
                                        spk::Json *timings) {
    c->clear_preview();
    // Reclaim gallery thumbnail GPU buffers before full-resolution HDR export allocation.
    c->thumb.release();
    if (is_no_film_params(p) || mobile::film_strength_ratio(edits) == 0.f) {
        if (c->main.source_srgb16.rgba.empty()) throw std::runtime_error("No photograph loaded");
        if (timings) {
            timings->set("spectral_ms", spk::Json(0.0));
            timings->set("reprint", spk::Json(false));
            timings->set("negative_cached", spk::Json(false));
            timings->set("pair_synthetic", spk::Json(true));
        }
        auto start = Clock::now();
        auto out = mobile::apply_edits_hdr_gainmap(
            c->main.source_srgb16.rgba.data(), nullptr, c->main.source_srgb16.width,
            c->main.source_srgb16.height, c->main.source_srgb16.width, edits, kHdrRatioMax,
            false, nullptr, c->resources, true);
        if (timings) timings->set("edits_ms", spk::Json(elapsed_ms(start)));
        return out;
    }
    set_params(c, p);
    const bool monochrome = is_monochrome_params(p, edits);
    const bool synthetic = needs_synthetic_highlight(p, edits);
    if (!monochrome) ensure_foliage_gate(c->main);
    const mobile::FoliageGateMap *gate = monochrome ? nullptr : &c->main.foliage_gate;
    spk_result s{}, h{};
    try {
        auto start = Clock::now();
        if (synthetic) {
            check(c, spk_reprint(c->main.session, "full", &s));
        } else {
            check(c, spk_reprint_pair(c->main.session, "full", kHdrHeadroomStops, &s, &h));
            if (h.rgba16 &&
                (s.width != h.width || s.height != h.height || s.row_stride_px != h.row_stride_px))
                throw std::runtime_error("HDR pair dimensions differ");
        }
        const uint16_t *hdr_ptr = (!synthetic && h.rgba16) ? h.rgba16 : nullptr;
        if (timings) {
            timings->set("spectral_ms", spk::Json(elapsed_ms(start)));
            timings->set("reprint", spk::Json(s.reprint != 0));
            timings->set("negative_cached", spk::Json(s.negative_was_cached != 0));
            timings->set("pair_synthetic", spk::Json(synthetic || !hdr_ptr));
            if (hdr_ptr) put_pair_stats(s, h, timings);
        }
        start = Clock::now();
        auto out = mobile::apply_edits_hdr_gainmap(
            s.rgba16, hdr_ptr, s.width, s.height, s.row_stride_px, edits,
            kHdrRatioMax, false, gate, c->resources, synthetic, &c->main.source_srgb16);
        if (timings) timings->set("edits_ms", spk::Json(elapsed_ms(start)));
        spk_result_free(&s);
        spk_result_free(&h);
        return out;
    } catch (...) {
        spk_result_free(&s);
        spk_result_free(&h);
        throw;
    }
}
std::vector<float> bitmap_to_rgb_float(JNIEnv *e, jobject source, uint32_t &out_w,
                                       uint32_t &out_h) {
    AndroidBitmapInfo info{};
    if (AndroidBitmap_getInfo(e, source, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888)
        throw std::runtime_error("Input must be RGBA8888 sRGB");
    out_w = info.width;
    out_h = info.height;
    std::vector<float> rgb(size_t(info.width) * info.height * 3);
    static const auto kByteToFloat = [] {
        std::array<float, 256> lut{};
        for (int i = 0; i < 256; ++i) lut[i] = float(i) / 255.f;
        return lut;
    }();
    void *pixels = nullptr;
    if (AndroidBitmap_lockPixels(e, source, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS)
        throw std::runtime_error("Cannot read input");
    auto convert_row = [&](uint32_t y) {
        const auto *row = static_cast<const uint8_t *>(pixels) + size_t(y) * info.stride;
        float *dst = &rgb[size_t(y) * info.width * 3];
        uint32_t x = 0;
#if defined(__aarch64__)
        const float32x4_t inv255_v = vdupq_n_f32(255.f);
        for (; x + 8 <= info.width; x += 8) {
            const uint8x8x4_t px = vld4_u8(row + x * 4);
            const uint16x8_t r16 = vmovl_u8(px.val[0]);
            const uint16x8_t g16 = vmovl_u8(px.val[1]);
            const uint16x8_t b16 = vmovl_u8(px.val[2]);
            float32x4x3_t lo;
            lo.val[0] = vdivq_f32(vcvtq_f32_u32(vmovl_u16(vget_low_u16(r16))), inv255_v);
            lo.val[1] = vdivq_f32(vcvtq_f32_u32(vmovl_u16(vget_low_u16(g16))), inv255_v);
            lo.val[2] = vdivq_f32(vcvtq_f32_u32(vmovl_u16(vget_low_u16(b16))), inv255_v);
            vst3q_f32(dst + x * 3, lo);
            float32x4x3_t hi;
            hi.val[0] = vdivq_f32(vcvtq_f32_u32(vmovl_u16(vget_high_u16(r16))), inv255_v);
            hi.val[1] = vdivq_f32(vcvtq_f32_u32(vmovl_u16(vget_high_u16(g16))), inv255_v);
            hi.val[2] = vdivq_f32(vcvtq_f32_u32(vmovl_u16(vget_high_u16(b16))), inv255_v);
            vst3q_f32(dst + (x + 4) * 3, hi);
        }
#endif
        for (; x < info.width; x++) {
            dst[x * 3 + 0] = kByteToFloat[row[x * 4 + 0]];
            dst[x * 3 + 1] = kByteToFloat[row[x * 4 + 1]];
            dst[x * 3 + 2] = kByteToFloat[row[x * 4 + 2]];
        }
    };
    try {
        mobile::for_each_row(info.height, info.width, convert_row);
    } catch (...) {
        AndroidBitmap_unlockPixels(e, source);
        throw;
    }
    AndroidBitmap_unlockPixels(e, source);
    return rgb;
}
} // namespace
extern "C" JNIEXPORT jlong JNICALL Java_app_spektrafilm_NativeEngine_create(JNIEnv *e, jclass,
                                                                            jstring path) {
    try {
        auto c = std::make_unique<Context>();
        c->resources = utf(e, path);
        remember_resources(c->resources);
        mobile::boot_begin();
        c->engine = spk_engine_create(c->resources.c_str(), nullptr);
        if (!c->engine)
            throw std::runtime_error(spk_last_error(nullptr));
        mobile::boot_ready(spk_capabilities(c->engine));
        return reinterpret_cast<jlong>(c.release());
    } catch (const std::exception &ex) {
        mobile::boot_failed(ex.what());
        fail(e, ex.what());
        return 0;
    }
}
extern "C" JNIEXPORT jstring JNICALL
Java_app_spektrafilm_NativeEngine_capabilities(JNIEnv *e, jclass, jlong p) {
    try {
        return e->NewStringUTF(spk_capabilities(ctx(p)->engine));
    } catch (const std::exception &ex) {
        fail(e, ex.what());
        return nullptr;
    }
}
extern "C" JNIEXPORT jstring JNICALL Java_app_spektrafilm_NativeEngine_inspectRaw(JNIEnv *e, jclass,
                                                                                  jstring path) {
    try {
        return e->NewStringUTF(mobile::inspect_raw(utf(e, path)).dump().c_str());
    } catch (const std::exception &ex) {
        fail(e, ex.what());
        return nullptr;
    }
}
extern "C" JNIEXPORT jobject JNICALL
Java_app_spektrafilm_NativeEngine_rawPreview(JNIEnv *e, jclass, jlong p, jstring path, jint edge) {
    try {
        auto c = ctx(p);
        auto name = utf(e, path);
        auto raw = mobile::decode_raw(name, std::max(1, edge));
        auto im = make_source_srgb16(c, raw.rgb.data(), raw.width, raw.height, true);
        c->raw_preview = std::move(raw);
        c->raw_path = name;
        c->raw_preview_edge = std::max(1, edge);
        return bitmap(e, im.rgba.data(), im.width, im.height, im.width);
    } catch (const std::exception &ex) {
        fail(e, ex.what());
        return nullptr;
    }
}
extern "C" JNIEXPORT void JNICALL Java_app_spektrafilm_NativeEngine_openRaw(JNIEnv *e, jclass,
                                                                            jlong p, jstring path,
                                                                            jstring params,
                                                                            jint edge) {
    try {
        auto c = ctx(p);
        auto name = utf(e, path);
        auto j = json(utf(e, params));
        j.set("input_color_space", spk::Json(std::string("ProPhoto RGB")));
        j.set("input_cctf_decoding", spk::Json(false));
        if (edge > 0 && c->raw_path == name && c->raw_preview_edge == edge &&
            !c->raw_preview.rgb.empty()) {
            auto &r = c->raw_preview;
            open_rgb(c, r.rgb.data(), r.width, r.height, j.dump(), true);
        } else {
            auto r = mobile::decode_raw(name, std::max(0, edge));
            open_rgb(c, r.rgb.data(), r.width, r.height, j.dump(), true);
        }
    } catch (const std::exception &ex) {
        fail(e, ex.what());
    }
}
extern "C" JNIEXPORT void JNICALL
Java_app_spektrafilm_NativeEngine_open(JNIEnv *e, jclass, jlong p, jobject source, jstring params) {
    try {
        auto c = ctx(p);
        uint32_t w = 0, h = 0;
        auto rgb = bitmap_to_rgb_float(e, source, w, h);
        open_rgb(c, rgb.data(), w, h, utf(e, params), false);
    } catch (const std::exception &ex) {
        fail(e, ex.what());
    }
}
extern "C" JNIEXPORT void JNICALL Java_app_spektrafilm_NativeEngine_openThumb(
    JNIEnv *e, jclass, jlong p, jobject source, jstring params) {
    try {
        auto c = ctx(p);
        uint32_t w = 0, h = 0;
        auto rgb = bitmap_to_rgb_float(e, source, w, h);
        open_rgb_slot(c, c->thumb, rgb.data(), w, h, utf(e, params), false, false);
    } catch (const std::exception &ex) {
        fail(e, ex.what());
    }
}
extern "C" JNIEXPORT void JNICALL Java_app_spektrafilm_NativeEngine_openThumbRaw(
    JNIEnv *e, jclass, jlong p, jstring path, jstring params, jint edge) {
    try {
        auto c = ctx(p);
        auto name = utf(e, path);
        auto j = json(utf(e, params));
        j.set("input_color_space", spk::Json(std::string("ProPhoto RGB")));
        j.set("input_cctf_decoding", spk::Json(false));
        const int target = std::max(0, int(edge));
        if (target > 0 && c->raw_path == name && !c->raw_preview.rgb.empty() &&
            std::max(c->raw_preview.width, c->raw_preview.height) >= uint32_t(target)) {
            auto r = downsample_linear_rgb(c->raw_preview, target);
            open_rgb_slot(c, c->thumb, r.rgb.data(), r.width, r.height, j.dump(), true, false);
        } else {
            auto r = mobile::decode_raw(name, target);
            open_rgb_slot(c, c->thumb, r.rgb.data(), r.width, r.height, j.dump(), true, false);
        }
    } catch (const std::exception &ex) {
        fail(e, ex.what());
    }
}
extern "C" JNIEXPORT jobjectArray JNICALL Java_app_spektrafilm_NativeEngine_renderThumbBatch(
    JNIEnv *e, jclass, jlong p, jobjectArray paramsArr, jobjectArray editsArr,
    jboolean warmUpFirst) {
    try {
        auto c = ctx(p);
        if (!c->thumb.session)
            throw std::runtime_error("No gallery thumbnail photograph loaded");
        if (!paramsArr || !editsArr)
            throw std::runtime_error("Missing thumbnail batch arrays");
        const jsize count = e->GetArrayLength(paramsArr);
        if (count != e->GetArrayLength(editsArr))
            throw std::runtime_error("Mismatched thumbnail batch array lengths");
        jclass bitmapClass = e->FindClass("android/graphics/Bitmap");
        if (!bitmapClass) return nullptr;
        jobjectArray out = e->NewObjectArray(count, bitmapClass, nullptr);
        if (!out) return nullptr;
        for (jsize i = 0; i < count; ++i) {
            auto pObj = static_cast<jstring>(e->GetObjectArrayElement(paramsArr, i));
            auto eObj = static_cast<jstring>(e->GetObjectArrayElement(editsArr, i));
            std::string pStr = utf(e, pObj);
            std::string eStr = utf(e, eObj);
            e->DeleteLocalRef(pObj);
            e->DeleteLocalRef(eObj);
            const auto options = json(eStr);
            if (warmUpFirst && i == 0) {
                try {
                    (void)render_edit_slot(c, c->thumb, pStr, options, false);
                } catch (...) {
                    // Swallow warm-up errors and let the real render below decide.
                }
            }
            auto im = render_edit_slot(c, c->thumb, pStr, options, false, nullptr,
                                       options.at("edge_preserve_alpha").as_bool());
            jobject bmp = bitmap(e, im.rgba.data(), im.width, im.height, im.width, im.has_alpha);
            if (e->ExceptionCheck()) return nullptr;
            e->SetObjectArrayElement(out, i, bmp);
            e->DeleteLocalRef(bmp);
        }
        return out;
    } catch (const std::exception &ex) {
        fail(e, ex.what());
        return nullptr;
    }
}
extern "C" JNIEXPORT jobject JNICALL Java_app_spektrafilm_NativeEngine_render(JNIEnv *e, jclass,
                                                                              jlong p,
                                                                              jstring params,
                                                                              jboolean full) {
    spk_result result{};
    try {
        auto c = ctx(p);
        const std::string p_str = utf(e, params);
        if (is_no_film_params(p_str)) {
            if (c->main.source_srgb16.rgba.empty()) throw std::runtime_error("No photograph loaded");
            return bitmap(e, c->main.source_srgb16.rgba.data(), c->main.source_srgb16.width,
                          c->main.source_srgb16.height, c->main.source_srgb16.width);
        }
        set_params(c, p_str);
        check(c, spk_render(c->main.session, full ? "full" : "live", &result));
        auto out = bitmap(e, result.rgba16, result.width, result.height, result.row_stride_px);
        spk_result_free(&result);
        return out;
    } catch (const std::exception &ex) {
        spk_result_free(&result);
        fail(e, ex.what());
        return nullptr;
    }
}
extern "C" JNIEXPORT jobject JNICALL
Java_app_spektrafilm_NativeEngine_renderEdited(JNIEnv *e, jclass, jlong p, jstring params,
                                               jstring edits, jboolean full,
                                               jboolean cache_preview) {
    try {
        const auto options = json(utf(e, edits));
        auto im = render_edit(ctx(p), utf(e, params), options, full, nullptr,
                              options.at("edge_preserve_alpha").as_bool(), nullptr,
                              cache_preview);
        return bitmap(e, im.rgba.data(), im.width, im.height, im.width, im.has_alpha);
    } catch (const std::exception &ex) {
        fail(e, ex.what());
        return nullptr;
    }
}
extern "C" JNIEXPORT jobject JNICALL
Java_app_spektrafilm_NativeEngine_renderAnalyzed(JNIEnv *e, jclass, jlong p, jstring params,
                                              jstring edits, jintArray data,
                                              jboolean return_bitmap) {
    try {
        if (!data || e->GetArrayLength(data) < jsize(mobile::PreviewAnalysis::data_size))
            throw std::runtime_error("Preview analysis buffer is too small");
        const auto options = json(utf(e, edits));
        mobile::PreviewAnalysis analysis;
        auto im = render_edit(ctx(p), utf(e, params), options, false, nullptr,
                              options.at("edge_preserve_alpha").as_bool(), &analysis, true,
                              !return_bitmap);
        e->SetIntArrayRegion(data, 0, jsize(analysis.data.size()), analysis.data.data());
        if (!return_bitmap || e->ExceptionCheck()) return nullptr;
        return bitmap(e, im.rgba.data(), im.width, im.height, im.width, im.has_alpha);
    } catch (const std::exception &ex) {
        fail(e, ex.what());
        return nullptr;
    }
}
extern "C" JNIEXPORT jobject JNICALL
Java_app_spektrafilm_NativeEngine_editBitmap(JNIEnv *e, jclass, jobject source, jstring edits) {
    try {
        auto im = bitmap_pixels(e, source);
        auto out =
            mobile::apply_edits(im.rgba.data(), im.width, im.height, im.width, json(utf(e, edits)),
                                false, nullptr, last_resources());
        return bitmap(e, out.rgba.data(), out.width, out.height, out.width);
    } catch (const std::exception &ex) {
        fail(e, ex.what());
        return nullptr;
    }
}
extern "C" JNIEXPORT jstring JNICALL
Java_app_spektrafilm_NativeEngine_dimensions(JNIEnv *e, jclass, jint w, jint h, jstring edits) {
    try {
        if (w < 1 || h < 1)
            throw std::runtime_error("Invalid image size");
        return e->NewStringUTF(mobile::output_dimensions(w, h, json(utf(e, edits))).dump().c_str());
    } catch (const std::exception &ex) {
        fail(e, ex.what());
        return nullptr;
    }
}
namespace {
std::string export_sdr_result(Context *c, const std::string &p_str, const spk::Json &j,
                              const std::string &format_name, const std::string *path, int fd,
                              spk::Json &timings) {
    // Reclaim gallery thumbnail GPU buffers before full-resolution export allocation.
    c->thumb.release();
    uint32_t out_w = 0, out_h = 0;
    std::string sha_hex;
    uint64_t out_bytes = 0;
    const bool want_sha = j.at("export_compute_sha256").as_bool(false);
    std::string *sha_out = want_sha ? &sha_hex : nullptr;
    const bool no_film = is_no_film_params(p_str) || mobile::film_strength_ratio(j) == 0.f;
    const bool need_gate = !no_film && !is_monochrome_params(p_str, j);
    if (need_gate) ensure_foliage_gate(c->main);
    const mobile::FoliageGateMap *gate = need_gate ? &c->main.foliage_gate : nullptr;
    if (no_film && mobile::is_identity_edits(j, nullptr)) {

        if (c->main.source_srgb16.rgba.empty()) throw std::runtime_error("No photograph loaded");
        c->clear_preview();
        timings.set("set_params_ms", spk::Json(0.0));
        timings.set("spectral_ms", spk::Json(0.0));
        timings.set("reprint", spk::Json(false));
        timings.set("negative_cached", spk::Json(false));
        timings.set("edits_ms", spk::Json(0.0));
        auto start = Clock::now();
        if (path) {
            mobile::write_image_strided(c->main.source_srgb16.rgba.data(), c->main.source_srgb16.width,
                                        c->main.source_srgb16.height, c->main.source_srgb16.width, *path,
                                        format_name, c->resources, j);
        } else {
            mobile::write_image_strided_fd(c->main.source_srgb16.rgba.data(), c->main.source_srgb16.width,
                                           c->main.source_srgb16.height, c->main.source_srgb16.width, fd,
                                           format_name, c->resources, j, sha_out, &out_bytes);
        }
        timings.set("encode_write_ms", spk::Json(elapsed_ms(start)));
        out_w = c->main.source_srgb16.width;
        out_h = c->main.source_srgb16.height;
    } else if (mobile::is_identity_edits(j, gate)) {
        c->clear_preview();
        auto start = Clock::now();
        set_params(c, p_str);
        timings.set("set_params_ms", spk::Json(elapsed_ms(start)));
        spk_result rendered{};
        struct ResultGuard {
            spk_result *r;
            ~ResultGuard() { spk_result_free(r); }
        } guard{&rendered};
        start = Clock::now();
        check(c, spk_reprint(c->main.session, "full", &rendered));
        timings.set("spectral_ms", spk::Json(elapsed_ms(start)));
        timings.set("reprint", spk::Json(rendered.reprint != 0));
        timings.set("negative_cached", spk::Json(rendered.negative_was_cached != 0));
        timings.set("edits_ms", spk::Json(0.0));
        start = Clock::now();
        if (path) {
            mobile::write_image_strided(rendered.rgba16, rendered.width, rendered.height,
                                        rendered.row_stride_px, *path, format_name,
                                        c->resources, j);
        } else {
            mobile::write_image_strided_fd(rendered.rgba16, rendered.width, rendered.height,
                                           rendered.row_stride_px, fd, format_name,
                                           c->resources, j, sha_out, &out_bytes);
        }
        timings.set("encode_write_ms", spk::Json(elapsed_ms(start)));
        out_w = rendered.width;
        out_h = rendered.height;
    } else {
        auto im = render_edit(c, p_str, j, true, &timings);
        auto start = Clock::now();
        if (path) {
            mobile::write_image(im, *path, format_name, c->resources, j);
        } else {
            mobile::write_image_strided_fd(im.rgba.data(), im.width, im.height, im.width,
                                           fd, format_name, c->resources, j,
                                           sha_out, &out_bytes);
        }
        timings.set("encode_write_ms", spk::Json(elapsed_ms(start)));
        out_w = im.width;
        out_h = im.height;
    }
    auto result = mobile::output_dimensions(out_w, out_h, spk::Json::object());
    if (!path) {
        if (!sha_hex.empty()) result.set("output_sha256", spk::Json(sha_hex));
        result.set("output_bytes", spk::Json(double(out_bytes)));
    }
    result.set("timings", std::move(timings));
    return result.dump();
}
}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_app_spektrafilm_NativeEngine_exportImage(JNIEnv *e, jclass, jlong p, jstring params,
                                              jstring edits, jstring path, jstring format) {
    try {
        auto c = ctx(p);
        auto j = json(utf(e, edits));
        auto timings = spk::Json::object();
        const std::string format_name = utf(e, format);
        if (format_name == "hdr") {
            auto hdr = render_edit_hdr(c, utf(e, params), j, &timings);
            auto start = Clock::now();
            const std::string target = utf(e, path);
            const std::string sdr_path = target + ".sdr.rgb8";
            const std::string gain_path = target + ".gainmap.gray8";
            const std::string exif_path = target + ".exif.bin";
            mobile::write_hdr_layers(hdr, sdr_path, gain_path, exif_path, j);
            timings.set("encode_write_ms", spk::Json(elapsed_ms(start)));
            auto result = spk::Json::object();
            result.set("width", spk::Json(double(hdr.sdr.width)));
            result.set("height", spk::Json(double(hdr.sdr.height)));
            result.set("sdr_path", spk::Json(sdr_path));
            result.set("gainmap_path", spk::Json(gain_path));
            result.set("exif_path", spk::Json(exif_path));
            result.set("gainmap_ratio_max", spk::Json(kHdrRatioMax));
            result.set("gainmap_width", spk::Json(double(hdr.gain_width)));
            result.set("gainmap_height", spk::Json(double(hdr.gain_height)));
            result.set("timings", std::move(timings));
            return e->NewStringUTF(result.dump().c_str());
        }
        const std::string p_str = utf(e, params);
        const std::string target = utf(e, path);
        return e->NewStringUTF(
            export_sdr_result(c, p_str, j, format_name, &target, -1, timings).c_str());
    } catch (const std::exception &ex) {
        fail(e, ex.what());
        return nullptr;
    }
}
extern "C" JNIEXPORT jstring JNICALL
Java_app_spektrafilm_NativeEngine_exportImageFd(JNIEnv *e, jclass, jlong p, jstring params,
                                                jstring edits, jint fd, jstring format) {
    try {
        auto c = ctx(p);
        auto j = json(utf(e, edits));
        auto timings = spk::Json::object();
        const std::string format_name = utf(e, format);
        if (format_name == "hdr") throw std::runtime_error("FD export does not accept HDR format");
        const std::string p_str = utf(e, params);
        return e->NewStringUTF(
            export_sdr_result(c, p_str, j, format_name, nullptr, int(fd), timings).c_str());
    } catch (const std::exception &ex) {
        fail(e, ex.what());
        return nullptr;
    }
}
extern "C" JNIEXPORT void JNICALL Java_app_spektrafilm_NativeEngine_closeImage(JNIEnv *, jclass,
                                                                               jlong p) {
    if (p) {
        auto c = ctx(p);
        c->clear_preview();
        c->thumb.release();
        c->main.release();
        c->raw_preview = {};
        c->raw_path.clear();
        c->raw_preview_edge = 0;
    }
}
extern "C" JNIEXPORT void JNICALL Java_app_spektrafilm_NativeEngine_destroy(JNIEnv *, jclass,
                                                                            jlong p) {
    delete reinterpret_cast<Context *>(p);
}

extern "C" JNIEXPORT void JNICALL Java_app_spektrafilm_NativeEngine_configureBackend(JNIEnv* e,jclass,jstring mode,jstring libraries,jstring state){
    try{mobile::configure_backend(utf(e,mode),utf(e,libraries),utf(e,state));}catch(const std::exception& ex){fail(e,ex.what());}
}
extern "C" JNIEXPORT jstring JNICALL Java_app_spektrafilm_NativeEngine_bootStatus(JNIEnv* e,jclass){return e->NewStringUTF(mobile::boot_snapshot().c_str());}
