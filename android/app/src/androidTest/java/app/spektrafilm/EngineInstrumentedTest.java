// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.test.InstrumentationTestCase;
import java.io.*;
import org.json.JSONObject;

/** Executes the real JNI library and packaged compute shaders on the device. */
public final class EngineInstrumentedTest extends InstrumentationTestCase {
  private long engine;

  @Override
  protected void setUp() throws Exception {
    super.setUp();
    Context c = getInstrumentation().getTargetContext();
    File resources = new File(c.getFilesDir(), "test_engine_v023");
    EngineResources.prepare(c, resources);
    engine = NativeEngine.create(resources.getAbsolutePath());
  }

  @Override
  protected void tearDown() throws Exception {
    NativeEngine.destroy(engine);
    super.tearDown();
  }

  private String params(String extra) throws Exception {
    JSONObject j =
        new JSONObject(
            "{\"film_stock\":\"kodak_portra_400\",\"print_stock\":\"kodak_portra_endura\",\"input_color_space\":\"sRGB\",\"input_cctf_decoding\":true,\"output_color_space\":\"sRGB\",\"output_cctf_encoding\":true,\"auto_exposure\":false,\"grain_active\":false,\"halation_active\":false,\"glare_active\":false}");
    JSONObject patch = new JSONObject(extra);
    java.util.Iterator<String> keys = patch.keys();
    while (keys.hasNext()) {
      String k = keys.next();
      j.put(k, patch.get(k));
    }
    return j.toString();
  }

  private Bitmap chart() {
    Bitmap b = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888);
    for (int y = 0; y < 64; y++)
      for (int x = 0; x < 96; x++) {
        int p =
            x < 32
                ? Color.rgb(200, 30, 20)
                : x < 64 ? Color.rgb(110 + y, 110 + y, 110 + y) : Color.rgb(20, 40, 200);
        b.setPixel(x, y, p);
      }
    return b;
  }

  private double brightness(Bitmap b) {
    double sum = 0;
    for (int y = 0; y < b.getHeight(); y++)
      for (int x = 0; x < b.getWidth(); x++) {
        int c = b.getPixel(x, y);
        sum += .2126 * Color.red(c) + .7152 * Color.green(c) + .0722 * Color.blue(c);
      }
    return sum / (b.getWidth() * b.getHeight());
  }

  private int differences(Bitmap a, Bitmap b) {
    int n = 0;
    for (int y = 0; y < a.getHeight(); y++)
      for (int x = 0; x < a.getWidth(); x++) if (a.getPixel(x, y) != b.getPixel(x, y)) n++;
    return n;
  }

  public void testRealSpectralPipelineAndBrightness() throws Exception {
    String capabilities = NativeEngine.capabilities(engine);
    assertTrue(capabilities, capabilities.contains("native-vulkan"));
    Bitmap input = chart();
    int original = input.getPixel(20, 20);
    NativeEngine.open(engine, input, params("{}"));
    Bitmap a = NativeEngine.render(engine, params("{}"), true);
    assertEquals(96, a.getWidth());
    assertEquals(64, a.getHeight());
    assertEquals(original, input.getPixel(20, 20));
    assertEquals(255, Color.alpha(a.getPixel(30, 30)));
    int red = a.getPixel(10, 30), blue = a.getPixel(80, 30);
    assertTrue("RGB channel order or horizontal orientation", Color.red(red) > Color.blue(red));
    assertTrue("RGB channel order or horizontal orientation", Color.blue(blue) > Color.red(blue));
    assertTrue("Vertical gradient orientation", brightnessRow(a, 52) > brightnessRow(a, 8));
    Bitmap b = NativeEngine.render(engine, params("{\"print_exposure\":0.5}"), true);
    assertTrue(
        "Print brightness must rise when enlarger exposure decreases",
        brightness(b) > brightness(a) + 3);
    Bitmap again = NativeEngine.render(engine, params("{}"), true);
    // Params are deltas: explicitly restore print exposure for this check.
    Bitmap restored = NativeEngine.render(engine, params("{\"print_exposure\":1.0}"), true);
    assertEquals(
        "No random effects: cached/reprinted pixels remain stable", 0, differences(a, restored));
    assertTrue("The engine must transform the source", differences(input, a) > 500);
    input.recycle();
    a.recycle();
    b.recycle();
    again.recycle();
    restored.recycle();
  }

  private double brightnessRow(Bitmap b, int row) {
    double s = 0;
    for (int x = 36; x < 60; x++) {
      int c = b.getPixel(x, row);
      s += Color.red(c) + Color.green(c) + Color.blue(c);
    }
    return s / 72;
  }

  public void testStockSwitchAndGrainAreReal() throws Exception {
    Bitmap input = chart();
    NativeEngine.open(engine, input, params("{}"));
    Bitmap a = NativeEngine.render(engine, params("{}"), true);
    Bitmap stock = NativeEngine.render(engine, params("{\"film_stock\":\"kodak_gold_200\"}"), true);
    assertTrue("Selecting a film must change the spectral result", differences(a, stock) > 1000);
    Bitmap grain =
        NativeEngine.render(engine, params("{\"grain_active\":true,\"grain_amount\":2}"), true);
    assertTrue("Grain must change output", differences(a, grain) > 500);
    input.recycle();
    a.recycle();
    stock.recycle();
    grain.recycle();
  }

  public void testInvalidParameterDoesNotBreakSession() throws Exception {
    Bitmap input = chart();
    NativeEngine.open(engine, input, params("{}"));
    boolean rejected = false;
    try {
      NativeEngine.render(engine, "{\"not_a_real_parameter\":true}", true);
    } catch (IllegalStateException expected) {
      rejected = true;
    }
    assertTrue("Unknown controls must never be silently ignored", rejected);
    Bitmap valid = NativeEngine.render(engine, params("{}"), true);
    assertEquals(96, valid.getWidth());
    input.recycle();
    valid.recycle();
  }

  public void testFailedOpenKeepsOriginalAndFilmTogether() throws Exception {
    Bitmap input = chart();
    Bitmap other = Bitmap.createBitmap(input.getWidth(), input.getHeight(), Bitmap.Config.ARGB_8888);
    other.eraseColor(Color.MAGENTA);
    String film = params("{}");
    String half = "{\"film_strength\":50}";
    NativeEngine.open(engine, input, film);
    Bitmap before = NativeEngine.renderEdited(engine, film, half, false, true);
    try {
      NativeEngine.open(engine, other, "{\"not_a_real_parameter\":true}");
      fail("An invalid recipe should reject the new photo");
    } catch (IllegalStateException expected) {
      // The previous session and its original must still refer to the same photo.
    }
    Bitmap zero = NativeEngine.renderEdited(engine, film, "{\"film_strength\":0}", false, true);
    Bitmap after = NativeEngine.renderEdited(engine, film, half, false, true);
    assertEquals(0, differences(input, zero));
    assertEquals(0, differences(before, after));
    for (Bitmap bitmap : new Bitmap[] {input, other, before, zero, after}) bitmap.recycle();
  }

  public void testFilmStrengthPreviewAndExport() throws Exception {
    Bitmap input = chart();
    String film = params("{}");
    NativeEngine.open(engine, input, film);
    String half = "{\"film_strength\":50}";
    Bitmap full = NativeEngine.renderEdited(engine, film, "{}", false, true);
    Bitmap mid = NativeEngine.renderAnalyzed(engine, film, half, new int[772], true);
    Bitmap zero = NativeEngine.renderEdited(engine, film, "{\"film_strength\":0}", false, true);
    assertEquals(0, differences(input, zero));
    assertTrue(differences(mid, full) > 100);
    assertTrue(differences(mid, zero) > 100);
    for (int y = 0; y < mid.getHeight(); ++y)
      for (int x = 0; x < mid.getWidth(); ++x)
        for (int shift = 0; shift <= 16; shift += 8) {
          int expected = ((zero.getPixel(x, y) >> shift & 255) + (full.getPixel(x, y) >> shift & 255));
          assertTrue(Math.abs(2 * (mid.getPixel(x, y) >> shift & 255) - expected) <= 2);
        }
    Bitmap restored = NativeEngine.renderEdited(engine, film, "{\"film_strength\":100}", false, true);
    assertEquals(0, differences(full, restored));
    Bitmap target = NativeEngine.renderEdited(engine, film, half, true);
    File dir = getInstrumentation().getTargetContext().getCacheDir();
    for (String format : new String[] {"jpeg", "png", "tiff"}) {
      File file = new File(dir, "strength." + format);
      try {
        NativeEngine.exportImage(engine, film, half, file.getAbsolutePath(), format);
        Bitmap saved = RasterDecoder.decode(file, 0).bitmap;
        assertEquals(target.getWidth(), saved.getWidth());
        assertEquals(target.getHeight(), saved.getHeight());
        assertTrue(Math.abs(brightness(saved) - brightness(target)) <= 1);
        int maxError = 0;
        for (int y = 0; y < target.getHeight(); ++y)
          for (int x = 0; x < target.getWidth(); ++x)
            for (int shift = 0; shift <= 16; shift += 8)
              maxError = Math.max(maxError, Math.abs((target.getPixel(x, y) >> shift & 255)
                  - (saved.getPixel(x, y) >> shift & 255)));
        android.os.Bundle report = new android.os.Bundle();
        report.putString("stream", format + " maxError=" + maxError
            + " differingPixels=" + differences(target, saved) + "\n");
        getInstrumentation().sendStatus(0, report);
        // ImageDecoder can round PNG16 to an adjacent 8-bit code. The TIFF decoder
        // uses the same conversion as the renderer. JPEG is lossy on this chart.
        int limit = format.equals("jpeg") ? 12 : format.equals("png") ? 1 : 0;
        assertTrue(format + " max error " + maxError, maxError <= limit);
        assertTrue(differences(input, saved) > 100);
        saved.recycle();
      } finally {
        file.delete();
      }
    }
    File prefix = new File(dir, "strength-hdr");
    try {
      JSONObject layers = new JSONObject(
          NativeEngine.exportImage(engine, film, half, prefix.getPath(), "hdr"));
      byte[] rgb = java.nio.file.Files.readAllBytes(new File(layers.getString("sdr_path")).toPath());
      assertEquals(target.getWidth() * target.getHeight() * 3, rgb.length);
      int offset = 0;
      for (int y = 0; y < target.getHeight(); ++y)
        for (int x = 0; x < target.getWidth(); ++x)
          for (int shift = 16; shift >= 0; shift -= 8)
            assertTrue(Math.abs((rgb[offset++] & 255) - (target.getPixel(x, y) >> shift & 255)) <= 1);
      assertTrue(new File(layers.getString("gainmap_path")).length() > 0);
    } finally {
      for (String suffix : new String[] {".sdr.rgb8", ".gainmap.gray8", ".exif.bin"})
        new File(prefix.getPath() + suffix).delete();
    }
    String mono = stockParams("kodak_tmax_p3200", FilmStockPolicy.SILVER_PAPER, false);
    Bitmap bw = NativeEngine.renderEdited(engine, mono,
        "{\"film_strength\":0,\"silver_highlight_edr\":true}", true);
    assertEquals(0, differences(input, bw));
    for (Bitmap b : new Bitmap[] {input, full, mid, zero, restored, target, bw}) b.recycle();
  }

  public void testDirectPresetIsolation() throws Exception {
    JSONObject src = new JSONObject().put("film_stock", "kodak_tmax_p3200")
        .put("film_strength", 42).put("hsl_green_hue", 14).put("grade_white", 8).put("balance_master_luminance", 5)
        .put("edge_style", "super_8").put("edge_frame_number", 6)
        .put("half_frame_photo", "private").put("geo_w", .25).put("source_make", "private");
    for (boolean border : new boolean[] {true, false}) {
      PresetStore.Preset preset = PresetStore.captureFrom(src, "  Test  ", border, 100);
      String serialized = PresetStore.serialize(java.util.Collections.singletonList(preset));
      assertFalse(serialized.contains("private"));
      assertFalse(serialized.contains("geo_w"));
      PresetStore.Preset restored = PresetStore.parse(serialized).get(0);
      assertEquals("Test", restored.name);
      JSONObject target = new JSONObject().put("edge_style", "none").put("grade_contrast", 35)
          .put("geo_w", .75);
      PresetStore.applyTo(restored, target);
      assertFalse(target.has("grade_contrast"));
      assertEquals(42, target.getInt("film_strength"));
      assertEquals(14, target.getInt("hsl_green_hue"));
      assertEquals(8, target.getInt("grade_white"));
      assertEquals(5, target.getInt("balance_master_luminance"));
      assertEquals(.75, target.getDouble("geo_w"), 0);
      assertEquals(border ? "super_8" : "none", target.getString("edge_style"));
    }
  }

  public void testPresetsRejectDamagedLibraryAndStripNonPortableFields() throws Exception {
    JSONObject params = new JSONObject().put("film_strength", 38).put("half_frame_photo", "private")
        .put("watermark_text", "private").put("edge_caption", "private");
    JSONObject item = new JSONObject().put("id", "p").put("params", params);
    JSONObject root = new JSONObject().put("presets", new org.json.JSONArray().put(item));
    java.util.List<PresetStore.Preset> loaded = PresetStore.parse(root.toString());
    assertEquals(38, loaded.get(0).params.getInt("film_strength"));
    assertFalse(PresetStore.serialize(loaded).contains("private"));
    for (String damaged : new String[] {"{", "{}", "{\"presets\":[{}]}",
        root.put("schema_version", 2).toString()}) {
      try {
        PresetStore.parse(damaged);
        fail("Unreadable presets must not become an empty library");
      } catch (org.json.JSONException expected) {
        // The editor leaves the original file untouched.
      }
    }
  }

  public void testEveryBundledFilmAndPaperCanRender() throws Exception {
    Context c = getInstrumentation().getTargetContext();
    String text;
    try (InputStream in = c.getAssets().open("catalog.json");
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] bytes = new byte[4096];
      int n;
      while ((n = in.read(bytes)) != -1) out.write(bytes, 0, n);
      text = out.toString("UTF-8");
    }
    JSONObject catalog = new JSONObject(text);
    assertEquals(37, catalog.getJSONArray("films").length());
    assertEquals(9, catalog.getJSONArray("papers").length());
    Bitmap input = chart();
    NativeEngine.open(engine, input, params("{}"));
    for (int i = 0; i < catalog.getJSONArray("films").length(); i++) {
      JSONObject film = catalog.getJSONArray("films").getJSONObject(i);
      String id = film.getString("stock");
      String wire = stockParams(id, film.isNull("target_print") ? FilmStockPolicy.COLOR_PAPER
          : film.getString("target_print"), "positive".equals(film.getString("type")));
      Bitmap b = NativeEngine.render(engine, wire, true);
      if (i >= 25) {
        int pixel = b.getPixel(48, 32);
        int r = Color.red(pixel), g = Color.green(pixel), blue = Color.blue(pixel);
        android.os.Bundle status = new android.os.Bundle();
        status.putString("stream", id + " gray=" + r + "," + g + "," + blue + "\n");
        getInstrumentation().sendStatus(0, status);
        assertTrue(id + " magenta cast on gray", Math.max(r, Math.max(g, blue)) - Math.min(r, Math.min(g, blue)) <= 12);
      }
      if (id.equals("kodak_tmax_p3200")) {
        JSONObject grain = new JSONObject(wire).put("grain_active", true)
            .put("grain_amount", FilmStockPolicy.grainAmount(id, 1.0));
        for (int edge : new int[] {800, 1024}) {
          Bitmap preview = NativeEngine.renderEdited(engine,
              grain.put("preview_long_edge", edge).toString(), "{}", false);
          assertTrue(brightness(preview) > 1);
          preview.recycle();
        }
      }
      assertTrue(id + " has nonempty output", brightness(b) > 1 && brightness(b) < 254);
      b.recycle();
    }
    for (int i = 0; i < catalog.getJSONArray("papers").length(); i++) {
      String id = catalog.getJSONArray("papers").getJSONObject(i).getString("stock");
      String film = FilmStockPolicy.SILVER_PAPER.equals(id) ? "kodak_tri_x_400" : "kodak_portra_400";
      Bitmap b = NativeEngine.render(engine, stockParams(film, id, false), true);
      assertTrue(id + " has nonempty output", brightness(b) > 1 && brightness(b) < 254);
      b.recycle();
    }
    input.recycle();
  }

  private String stockParams(String film, String paper, boolean positive) throws Exception {
    JSONObject wire = new JSONObject(params("{}"));
    wire.put("film_stock", film);
    wire.put("scan_film", positive);
    for (java.util.Map.Entry<String, Object> entry :
        FilmStockPolicy.renderOverrides(film, paper, paper, 0).entrySet())
      wire.put(entry.getKey(), entry.getValue());
    return wire.toString();
  }
}
