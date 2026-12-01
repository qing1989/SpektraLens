// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.LinearLayout;

/**
 * Frameless full-bleed optical histogram band for the editor adjustment panel.
 *
 * <p>Uses optical additive blending on dark surfaces (multiply on light), 5-zone exposure guides,
 * silent shadow/highlight clipping micro-indicators, and tap-to-toggle RGB/Luma display without
 * redundant title or axis text.
 */
final class HistogramPanel extends LinearLayout {
  private static final String PREF_NAME = "darkroom";
  private static final String PREF_LUMA_MODE = "histogram_luma";
  private static final float CLIP_THRESHOLD = 0.006f;

  private final Scope scope;
  private PreviewAnalysis frame;
  private boolean lumaMode;
  private boolean compact;

  HistogramPanel(Context context) {
    super(context);
    setOrientation(VERTICAL);
    SharedPreferences prefs =
        context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    lumaMode = prefs.getBoolean(PREF_LUMA_MODE, false);

    scope = new Scope(context);
    addView(scope, new LayoutParams(-1, dp(50)));
    applySpacing();

    setClickable(true);
    setFocusable(true);
    setTag(R.id.haptic_on_click, Boolean.TRUE);
    setOnClickListener(
        v -> {
          lumaMode = !lumaMode;
          prefs.edit().putBoolean(PREF_LUMA_MODE, lumaMode).apply();
          if (Haptics.enabled) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
          }
          syncAccessibility();
          scope.invalidate();
        });
    syncAccessibility();
  }

  /** Short panels trim a few dp vertically while keeping the exact same frameless language. */
  void setCompact(boolean nextCompact) {
    if (compact == nextCompact) return;
    compact = nextCompact;
    scope.getLayoutParams().height = dp(compact ? 40 : 50);
    applySpacing();
    scope.requestLayout();
  }

  private void applySpacing() {
    setPadding(dp(16), dp(compact ? 8 : 12), dp(16), 0);
  }

  private void syncAccessibility() {
    setContentDescription(lumaMode ? "明度直方图" : "RGB 直方图");
  }

  private int dp(float value) {
    return Math.round(value * getResources().getDisplayMetrics().density);
  }

  private float dpf(float value) {
    return value * getResources().getDisplayMetrics().density;
  }

  void setFrame(PreviewAnalysis next) {
    frame = next;
    scope.update();
  }

  private final class Scope extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint featherPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint railPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path fillPath = new Path();
    private final Path strokePath = new Path();

    private final float[][] rgbLevels = new float[3][PreviewAnalysis.BIN_COUNT];
    private final float[] lumaLevels = new float[PreviewAnalysis.BIN_COUNT];
    private boolean shadowClipped;
    private boolean highlightClipped;

    private int cachedW = -1;
    private int cachedH = -1;
    private boolean cachedLight;
    private LinearGradient railShader;
    private LinearGradient leftFeatherShader;
    private LinearGradient rightFeatherShader;
    private LinearGradient lumaFillShader;

    Scope(Context context) {
      super(context);
      strokePaint.setStyle(Paint.Style.STROKE);
      strokePaint.setStrokeCap(Paint.Cap.ROUND);
      strokePaint.setStrokeJoin(Paint.Join.ROUND);
      railPaint.setStyle(Paint.Style.FILL);
      dotPaint.setStyle(Paint.Style.FILL);
      featherPaint.setStyle(Paint.Style.FILL);
      featherPaint.setBlendMode(BlendMode.DST_OUT);
    }

    void update() {
      shadowClipped = false;
      highlightClipped = false;
      if (frame != null && frame.bins != null && frame.bins.length >= PreviewAnalysis.DATA_LENGTH) {
        final int offset = PreviewAnalysis.BIN_OFFSET;
        final int n = PreviewAnalysis.BIN_COUNT;
        final int last = n - 1;
        float[][] smooth = new float[3][n];

        // 5-tap Gaussian smoothing [1, 4, 6, 4, 1] / 16 for clean optical contours.
        for (int c = 0; c < 3; c++) {
          int base = offset + c * n;
          for (int i = 0; i <= last; i++) {
            int a = frame.bins[base + Math.max(0, i - 2)];
            int b = frame.bins[base + Math.max(0, i - 1)];
            int mid = frame.bins[base + i];
            int d = frame.bins[base + Math.min(last, i + 1)];
            int e = frame.bins[base + Math.min(last, i + 2)];
            smooth[c][i] = (a + 4f * b + 6f * mid + 4f * d + e) / 16f;
          }
        }

        // Compute weighted RGB composite luminance distribution (Rec.709 weights).
        float[] smoothLuma = new float[n];
        for (int i = 0; i <= last; i++) {
          smoothLuma[i] = 0.2126f * smooth[0][i] + 0.7152f * smooth[1][i] + 0.0722f * smooth[2][i];
        }

        // Normalize ignoring extreme clipping spikes (0..2 & 253..255) so body tone stays readable.
        float rgbPeak = findPeak(smooth, 3, last - 3);
        if (rgbPeak < 1f) rgbPeak = findPeak(smooth, 0, last);
        if (rgbPeak <= 0f) rgbPeak = 1f;
        for (int c = 0; c < 3; c++) {
          for (int i = 0; i <= last; i++) {
            rgbLevels[c][i] = Math.min(1f, (float) Math.sqrt(smooth[c][i] / rgbPeak));
          }
        }

        float lumaPeak = findPeak1D(smoothLuma, 3, last - 3);
        if (lumaPeak < 1f) lumaPeak = findPeak1D(smoothLuma, 0, last);
        if (lumaPeak <= 0f) lumaPeak = 1f;
        for (int i = 0; i <= last; i++) {
          lumaLevels[i] = Math.min(1f, (float) Math.sqrt(smoothLuma[i] / lumaPeak));
        }

        // Clipping micro-indicators:
        // - Shadow clip: all 3 channels have >0.6% pixels pinned at 0..1 (conservative pure black).
        // - Highlight clip: any channel has >0.6% pixels pinned at 254..255 (channel blowout).
        long total = (long) frame.bounds.width() * frame.bounds.height();
        if (total <= 0) {
          int gBase = offset + n;
          for (int i = 0; i < n; i++) total += frame.bins[gBase + i];
        }
        if (total > 0) {
          int rLow = frame.bins[offset] + frame.bins[offset + 1];
          int gLow = frame.bins[offset + n] + frame.bins[offset + n + 1];
          int bLow = frame.bins[offset + 2 * n] + frame.bins[offset + 2 * n + 1];
          int minLow = Math.min(rLow, Math.min(gLow, bLow));

          int rHigh = frame.bins[offset + last - 1] + frame.bins[offset + last];
          int gHigh = frame.bins[offset + n + last - 1] + frame.bins[offset + n + last];
          int bHigh = frame.bins[offset + 2 * n + last - 1] + frame.bins[offset + 2 * n + last];
          int maxHigh = Math.max(rHigh, Math.max(gHigh, bHigh));

          shadowClipped = (minLow / (float) total) > CLIP_THRESHOLD;
          highlightClipped = (maxHigh / (float) total) > CLIP_THRESHOLD;
        }
      }
      invalidate();
    }

    private float findPeak(float[][] channels, int from, int to) {
      float peak = 0f;
      for (float[] ch : channels) {
        for (int i = from; i <= to; i++) {
          if (ch[i] > peak) peak = ch[i];
        }
      }
      return peak;
    }

    private float findPeak1D(float[] channel, int from, int to) {
      float peak = 0f;
      for (int i = from; i <= to; i++) {
        if (channel[i] > peak) peak = channel[i];
      }
      return peak;
    }

    private void ensureShaders(int w, int h, boolean light) {
      if (w == cachedW && h == cachedH && light == cachedLight) return;
      cachedW = w;
      cachedH = h;
      cachedLight = light;

      float featherW = Math.min(dpf(14f), w * 0.12f);
      leftFeatherShader =
          new LinearGradient(
              0, 0, featherW, 0, 0xa6000000, 0x00000000, Shader.TileMode.CLAMP);
      rightFeatherShader =
          new LinearGradient(
              w - featherW, 0, w, 0, 0x00000000, 0xa6000000, Shader.TileMode.CLAMP);

      int[] railColors =
          light
              ? new int[] {0x3d111113, AppStyle.OUTLINE, 0x16111113}
              : new int[] {0x26787882, AppStyle.OUTLINE, 0x47ffffff};
      railShader =
          new LinearGradient(
              0, 0, w, 0, railColors, new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP);

      float topPad = dpf(6f);
      float bottom = h - dpf(1.5f);
      lumaFillShader =
          new LinearGradient(
              0,
              topPad,
              0,
              bottom,
              light ? 0x6b16161c : 0x85f4f4f8,
              light ? 0x1216161c : 0x14f4f4f8,
              Shader.TileMode.CLAMP);
    }

    private void buildPaths(float[] channel, float w, float baseline, float amplitude) {
      fillPath.rewind();
      strokePath.rewind();
      int last = channel.length - 1;
      float y0 = baseline - amplitude * channel[0];
      fillPath.moveTo(0f, baseline);
      fillPath.lineTo(0f, y0);
      strokePath.moveTo(0f, y0);
      for (int i = 1; i <= last; i++) {
        float x = w * i / (float) last;
        float y = baseline - amplitude * channel[i];
        fillPath.lineTo(x, y);
        strokePath.lineTo(x, y);
      }
      fillPath.lineTo(w, baseline);
      fillPath.close();
    }

    @Override
    protected void onDraw(Canvas canvas) {
      int w = getWidth();
      int h = getHeight();
      if (w <= 0 || h <= 0) return;

      boolean light = AppStyle.isLight();
      ensureShaders(w, h, light);

      float railH = Math.max(1f, dpf(1f));
      float baseline = h - railH;
      float topPad = dpf(6f);
      float amplitude = Math.max(dpf(4f), baseline - topPad);

      // 1. Subtle 5-zone exposure vertical hairlines (4 dividers, no horizontal grid clutter).
      strokePaint.setBlendMode(null);
      strokePaint.setShader(null);
      strokePaint.setStrokeWidth(Math.max(1f, dpf(0.75f)));
      strokePaint.setColor(light ? 0x14111113 : 0x12ffffff);
      for (int i = 1; i < 5; i++) {
        float x = Math.round(w * i / 5f) + 0.5f;
        canvas.drawLine(x, topPad * 0.7f, x, baseline, strokePaint);
      }

      // 2. Optical waveform in an isolated transparent layer so PLUS/MULTIPLY & edge feathering
      //    never bleed into the panel surface color.
      if (frame != null) {
        int layer = canvas.saveLayer(0f, 0f, w, h, null);
        if (lumaMode) {
          buildPaths(lumaLevels, w, baseline, amplitude);
          paint.setStyle(Paint.Style.FILL);
          paint.setBlendMode(null);
          paint.setShader(lumaFillShader);
          canvas.drawPath(fillPath, paint);
          paint.setShader(null);

          strokePaint.setBlendMode(null);
          strokePaint.setStrokeWidth(Math.max(1f, dpf(1.1f)));
          strokePaint.setColor(light ? 0xb8111116 : 0xd9f8f8fc);
          canvas.drawPath(strokePath, strokePaint);
        } else if (!light) {
          // Darkroom Black: true optical additive blending (R+G=Yellow, G+B=Cyan, R+G+B=White).
          int[] fills = {0x85e84a3e, 0x7542c66a, 0x854086f6};
          int[] strokes = {0xbfff766c, 0xb874e090, 0xc76ea8ff};
          paint.setStyle(Paint.Style.FILL);
          paint.setShader(null);
          paint.setBlendMode(BlendMode.PLUS);
          strokePaint.setBlendMode(BlendMode.PLUS);
          strokePaint.setStrokeWidth(Math.max(1f, dpf(0.85f)));
          for (int c = 0; c < 3; c++) {
            buildPaths(rgbLevels[c], w, baseline, amplitude);
            paint.setColor(fills[c]);
            canvas.drawPath(fillPath, paint);
            strokePaint.setColor(strokes[c]);
            canvas.drawPath(strokePath, strokePaint);
          }
          paint.setBlendMode(null);
          strokePaint.setBlendMode(null);
        } else {
          // Studio Silver: W3C BlendMode.MULTIPLY preserves color on transparent dst (unlike
          // PorterDuff.Mode.MULTIPLY which maps to MODULATE and zeroes out alpha=0 pixels).
          int[] fills = {0x57e0483a, 0x522aa256, 0x572e76e4};
          int[] strokes = {0xb8d9483b, 0xb82d8f4e, 0xb82b6fd6};
          paint.setStyle(Paint.Style.FILL);
          paint.setShader(null);
          paint.setBlendMode(BlendMode.MULTIPLY);
          for (int c = 0; c < 3; c++) {
            buildPaths(rgbLevels[c], w, baseline, amplitude);
            paint.setColor(fills[c]);
            canvas.drawPath(fillPath, paint);
          }
          paint.setBlendMode(null);
          strokePaint.setBlendMode(null);
          strokePaint.setStrokeWidth(Math.max(1f, dpf(0.9f)));
          for (int c = 0; c < 3; c++) {
            buildPaths(rgbLevels[c], w, baseline, amplitude);
            strokePaint.setColor(strokes[c]);
            canvas.drawPath(strokePath, strokePaint);
          }
        }

        // Gentle left/right feathering so the frameless wave melts cleanly into panel margins.
        float featherW = Math.min(dpf(14f), w * 0.12f);
        featherPaint.setShader(leftFeatherShader);
        canvas.drawRect(0f, 0f, featherW, baseline, featherPaint);
        featherPaint.setShader(rightFeatherShader);
        canvas.drawRect(w - featherW, 0f, w, baseline, featherPaint);
        featherPaint.setShader(null);

        canvas.restoreToCount(layer);
      }

      // 3. Precision 1dp tonal hairline along the baseline.
      railPaint.setShader(railShader);
      canvas.drawRect(0f, baseline, w, h, railPaint);
      railPaint.setShader(null);

      // 4. Silent clipping micro-dots (only drawn when shadow or highlight actually clips).
      float dotR = dpf(2.4f);
      float dotY = dpf(6f);
      if (shadowClipped) {
        int col = light ? 0xff1c1c22 : 0xffe4e4ec;
        drawClipDot(canvas, dpf(5f), dotY, dotR, col);
      }
      if (highlightClipped) {
        drawClipDot(canvas, w - dpf(5f), dotY, dotR, AppStyle.GOLD);
      }
    }

    private void drawClipDot(Canvas canvas, float cx, float cy, float radius, int color) {
      dotPaint.setColor(AppStyle.withAlpha(color, AppStyle.isLight() ? 0.24f : 0.36f));
      canvas.drawCircle(cx, cy, radius * 2.0f, dotPaint);
      dotPaint.setColor(color);
      canvas.drawCircle(cx, cy, radius, dotPaint);
    }
  }
}
