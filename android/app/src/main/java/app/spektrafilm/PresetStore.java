// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Only portable look settings belong here. Crops, source paths and date text stay with a photo. */
final class PresetStore {
  static final class Preset {
    final String id;
    String name;
    final long createdAt;
    final boolean includeBorder;
    final JSONObject params;

    Preset(String id, String name, long createdAt, boolean includeBorder, JSONObject params) {
      this.id = id;
      this.name = name;
      this.createdAt = createdAt;
      this.includeBorder = includeBorder;
      this.params = params;
    }

    String filmStockId() {
      return params.optString("film_stock", FilmStockPolicy.NONE);
    }
  }

  static final Set<String> LOOK_KEYS = lookKeys();

  private static Set<String> lookKeys() {
    Set<String> keys = new LinkedHashSet<>(Arrays.asList(
        "film_stock", "film_strength", "print_stock", "camera_filter", "paper_grade", "film_format_mm",
        "exposure_compensation_ev", "scene_highlight_latitude", "scene_shadow_latitude",
        "print_brightness", "m_filter_shift", "y_filter_shift", "preflash_exposure",
        "grain_amount", "halation_amount", "halation_scatter_amount", "halation_boost_ev",
        "halation_headroom_ev", "antihalation_removed", "dir_couplers_amount", "density_curve_gamma",
        "lens_blur_um", "scanner_lens_blur", "glare_amount", "auto_exposure", "auto_exposure_method",
        "grade_enabled", "grade_exposure", "grade_contrast", "grade_brightness", "grade_highlights",
        "grade_shadows", "grade_white", "grade_black", "grade_temperature", "grade_tint",
        "grade_saturation", "grade_vignette", "grade_vignette_midpoint",
        "curve_rgb", "curve_luma", "curve_r", "curve_g", "curve_b",
        "light_leak_amount", "light_leak_layout", "light_leak_mode", "light_leak_placement",
        "light_leak_seed"));
    for (String field : new String[] {"hue", "saturation", "luminance"}) {
      for (String zone : new String[] {"master", "shadows", "midtones", "highlights"})
        keys.add("balance_" + zone + "_" + field);
      for (String band : new String[] {"red", "orange", "yellow", "green", "cyan", "blue", "purple", "magenta"})
        keys.add("hsl_" + band + "_" + field);
    }
    return Collections.unmodifiableSet(keys);
  }

  static final Set<String> BORDER_KEYS = Collections.unmodifiableSet(new LinkedHashSet<>(
      Arrays.asList("edge_style", "edge_amount", "edge_frame_number", "edge_caption",
          "date_enabled", "date_color", "date_corner", "date_size", "date_intensity")));

  private PresetStore() {}

  static Preset captureFrom(JSONObject settings, String rawName, boolean includeBorder, long nowMs) {
    String name = sanitizeName(rawName);
    JSONObject out = new JSONObject();
    copyKeys(settings, out, LOOK_KEYS);
    if (includeBorder) copyKeys(settings, out, BORDER_KEYS);
    String id = "preset_" + nowMs + "_" + Math.abs(name.hashCode() % 10000);
    return new Preset(id, name, nowMs, includeBorder, out);
  }

  static void applyTo(Preset preset, JSONObject targetSettings) {
    if (preset == null || preset.params == null || targetSettings == null) return;
    // Missing fields represent defaults. Do not leak adjustments from the previous recipe.
    for (String key : LOOK_KEYS) targetSettings.remove(key);
    if (preset.includeBorder) for (String key : BORDER_KEYS) targetSettings.remove(key);
    copyKeys(preset.params, targetSettings, LOOK_KEYS);
    if (preset.includeBorder) copyKeys(preset.params, targetSettings, BORDER_KEYS);
  }

  static List<Preset> load(File file) {
    List<Preset> list = new ArrayList<>();
    if (file == null || !file.isFile()) return list;
    try {
      String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
      return parse(text);
    } catch (IOException ignored) {
      return list;
    }
  }

  static boolean save(File file, List<Preset> presets) {
    if (file == null) return false;
    try {
      File parent = file.getParentFile();
      if (parent != null && !parent.exists()) parent.mkdirs();
      String serialized = serialize(presets);
      File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
      Files.write(tmp.toPath(), serialized.getBytes(StandardCharsets.UTF_8));
      if (!tmp.renameTo(file)) {
        tmp.delete();
        return false;
      }
      return true;
    } catch (IOException ignored) {
      return false;
    }
  }

  static List<Preset> parse(String jsonText) {
    List<Preset> list = new ArrayList<>();
    if (jsonText == null || jsonText.trim().isEmpty()) return list;
    try {
      JSONObject root = new JSONObject(jsonText);
      JSONArray arr = root.optJSONArray("presets");
      if (arr == null) return list;
      for (int i = 0; i < arr.length(); i++) {
        JSONObject item = arr.optJSONObject(i);
        if (item == null) continue;
        String id = item.optString("id", "");
        String name = sanitizeName(item.optString("name", ""));
        long createdAt = item.optLong("created_at", 0L);
        boolean includeBorder = item.optBoolean("include_border", false);
        JSONObject params = item.optJSONObject("params");
        if (id.isEmpty() || params == null) continue;
        list.add(new Preset(id, name, createdAt, includeBorder, deepCopy(params)));
      }
    } catch (JSONException ignored) {
      // Corrupt file falls back cleanly to empty preset list.
    }
    return list;
  }

  static String serialize(List<Preset> presets) {
    try {
      JSONObject root = new JSONObject();
      root.put("schema_version", 1);
      JSONArray arr = new JSONArray();
      if (presets != null) {
        for (Preset p : presets) {
          if (p == null) continue;
          JSONObject item = new JSONObject();
          item.put("id", p.id);
          item.put("name", sanitizeName(p.name));
          item.put("created_at", p.createdAt);
          item.put("include_border", p.includeBorder);
          item.put("params", p.params == null ? new JSONObject() : p.params);
          arr.put(item);
        }
      }
      root.put("presets", arr);
      return root.toString(2);
    } catch (JSONException ex) {
      throw new IllegalStateException(ex);
    }
  }

  static String sanitizeName(String raw) {
    if (raw == null) return "我的预设";
    String trimmed = raw.trim().replaceAll("\\s+", " ");
    if (trimmed.isEmpty()) return "我的预设";
    return trimmed.length() > 28 ? trimmed.substring(0, 28) : trimmed;
  }

  private static void copyKeys(JSONObject src, JSONObject dst, Set<String> keys) {
    for (String key : keys) {
      if (!src.has(key)) continue;
      Object val = src.opt(key);
      if (val == null || val == JSONObject.NULL) continue;
      try {
        if (val instanceof JSONArray) {
          dst.put(key, new JSONArray(val.toString()));
        } else if (val instanceof JSONObject) {
          dst.put(key, new JSONObject(val.toString()));
        } else {
          dst.put(key, val);
        }
      } catch (JSONException ignored) {
      }
    }
  }

  private static JSONObject deepCopy(JSONObject src) {
    try {
      return new JSONObject(src.toString());
    } catch (JSONException ex) {
      return new JSONObject();
    }
  }
}
