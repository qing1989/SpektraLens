// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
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
import android.view.ViewGroup;
import android.widget.LinearLayout;
import java.util.function.Consumer;

/**
 * Frameless full-bleed optical histogram band for the editor adjustment panel.
 *
 * <p>Uses optical additive blending on dark surfaces (multiply on light), 5-zone exposure guides,
 * smooth 140ms waveform interpolation, 180ms RGB/Luma crossfade, animated clipping micro-indicators,
 * and smooth height expand/collapse without redundant title or axis text.
 */
final class HistogramPanel extends LinearLayout {
  private static final String PREF_NAME = "darkroom";
  private static final String PREF_LUMA_MODE = "histogram_luma";
  private static final float CLIP_THRESHOLD = 0.006f;

  private final Scope scope;
  private PreviewAnalysis frame;
  private boolean lumaMode;
  private boolean compact;
  private boolean floatingOverlay;
  private ValueAnimator expandAnim;

  HistogramPanel(Context context) {
    super(context);
    setOrientation(VERTICAL);
    setClipChildren(true);
    setClipToPadding(false);
    SharedPreferences prefs =
        context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    lumaMode = prefs.getBoolean(PREF_LUMA_MODE, false);

    scope = new Scope(context, lumaMode ? 1f : 0f);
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
          scope.animateMode(lumaMode);
        });
    syncAccessibility();
  }

  /** Floating compact HUD badge mounted in top-right of photoStage (Play Open-Air mode). */
  void setFloatingOverlay(boolean floating) {
    if (floatingOverlay == floating) return;
    floatingOverlay = floating;
    if (floating) {
      android.graphics.drawable.GradientDrawable bg =
          AppStyle.shape(getContext(), 0xb80f1117, 12f, false);
      bg.setStroke(Math.max(1, dp(0.75f)), 0x26ffffff);
      setBackground(bg);
      setClipToOutline(true);
      setPadding(dp(6), dp(5), dp(6), dp(4));
      scope.getLayoutParams().height = dp(39);
      scope.requestLayout();
    } else {
      setBackground(null);
      setClipToOutline(false);
      scope.getLayoutParams().height = dp(compact ? 40 : 50);
      applySpacing();
      scope.requestLayout();
    }
    scope.invalidate();
  }

  /** Short panels trim a few dp vertically while keeping the exact same frameless language. */
  void setCompact(boolean nextCompact) {
    if (floatingOverlay) return;
    if (compact == nextCompact) return;
    compact = nextCompact;
    scope.getLayoutParams().height = dp(compact ? 40 : 50);
    applySpacing();
    scope.requestLayout();
  }

  int targetHeightPx() {
    return dp(compact ? 48 : 62);
  }

  /** Sets visibility immediately (used on tab changes / initial build to avoid flicker). */
  void setExpandedImmediate(boolean visible) {
    cancelExpandAnim();
    if (!floatingOverlay) {
      ViewGroup.LayoutParams lp = getLayoutParams();
      if (lp != null && lp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        setLayoutParams(lp);
      }
    }
    setScaleX(1f);
    setScaleY(1f);
    setAlpha(1f);
    setVisibility(visible ? VISIBLE : GONE);
  }

  /** Smoothly expands or collapses the histogram band when the user toggles the toolbar icon. */
  void setExpandedAnimated(boolean visible, Consumer<Float> progressCallback) {
    cancelExpandAnim();
    if (!AppMotion.enabled() || !isAttachedToWindow()) {
      setExpandedImmediate(visible);
      if (progressCallback != null) progressCallback.accept(visible ? 1f : 0f);
      return;
    }
    if (floatingOverlay) {
      final float startA = getVisibility() == VISIBLE ? getAlpha() : 0f;
      final float endA = visible ? 1f : 0f;
      final float startS = getVisibility() == VISIBLE ? getScaleX() : 0.92f;
      final float endS = visible ? 1f : 0.92f;
      if (visible && getVisibility() != VISIBLE) {
        setVisibility(VISIBLE);
        setAlpha(0f);
        setScaleX(0.92f);
        setScaleY(0.92f);
      }
      ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
      anim.setDuration(AppMotion.HISTO_TOGGLE_MS);
      anim.setInterpolator(visible ? AppMotion.PRECISION_OUT : AppMotion.ACCELERATE_OUT);
      anim.addUpdateListener(
          a -> {
            float t = (float) a.getAnimatedValue();
            setAlpha(startA + (endA - startA) * t);
            float sc = startS + (endS - startS) * t;
            setScaleX(sc);
            setScaleY(sc);
            if (progressCallback != null) progressCallback.accept(visible ? t : (1f - t));
          });
      anim.addListener(
          new AnimatorListenerAdapter() {
            private boolean canceled;

            @Override
            public void onAnimationCancel(Animator animation) {
              canceled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
              if (expandAnim == animation) expandAnim = null;
              if (canceled) return;
              setExpandedImmediate(visible);
              if (progressCallback != null) progressCallback.accept(visible ? 1f : 0f);
            }
          });
      expandAnim = anim;
      anim.start();
      return;
    }
    final int fullH = targetHeightPx();
    final int startH = getVisibility() == VISIBLE ? Math.max(0, getHeight()) : 0;
    final int endH = visible ? fullH : 0;
    final float startAlpha = getVisibility() == VISIBLE ? getAlpha() : 0f;
    final float endAlpha = visible ? 1f : 0f;
    if (visible && getVisibility() != VISIBLE) {
      setVisibility(VISIBLE);
      setAlpha(0f);
    }
    ViewGroup.LayoutParams lp = getLayoutParams();
    if (lp != null) {
      lp.height = startH;
      setLayoutParams(lp);
    }
    ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
    anim.setDuration(AppMotion.HISTO_TOGGLE_MS);
    anim.setInterpolator(visible ? AppMotion.PRECISION_OUT : AppMotion.ACCELERATE_OUT);
    anim.addUpdateListener(
        a -> {
          float t = (float) a.getAnimatedValue();
          ViewGroup.LayoutParams cur = getLayoutParams();
          if (cur != null) {
            cur.height = Math.round(startH + (endH - startH) * t);
            setLayoutParams(cur);
          }
          setAlpha(startAlpha + (endAlpha - startAlpha) * t);
          if (progressCallback != null) {
            progressCallback.accept(visible ? t : (1f - t));
          }
        });
    anim.addListener(
        new AnimatorListenerAdapter() {
          private boolean canceled;

          @Override
          public void onAnimationCancel(Animator animation) {
            canceled = true;
          }

          @Override
          public void onAnimationEnd(Animator animation) {
            if (expandAnim == animation) expandAnim = null;
            if (canceled) return;
            setExpandedImmediate(visible);
            if (progressCallback != null) progressCallback.accept(visible ? 1f : 0f);
          }
        });
    expandAnim = anim;
    anim.start();
  }

  private void cancelExpandAnim() {
    if (expandAnim != null) {
      expandAnim.cancel();
      expandAnim = null;
    }
  }

  @Override
  protected void onDetachedFromWindow() {
    cancelExpandAnim();
    scope.cancelAnimations();
    super.onDetachedFromWindow();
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
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint layerPaint = new Paint();
    private final Path fillPath = new Path();
    private final Path strokePath = new Path();

    private final float[][] rgbFrom = new float[3][PreviewAnalysis.BIN_COUNT];
    private final float[][] rgbTo = new float[3][PreviewAnalysis.BIN_COUNT];
    private final float[][] rgbDraw = new float[3][PreviewAnalysis.BIN_COUNT];
    private final float[] lumaFrom = new float[PreviewAnalysis.BIN_COUNT];
    private final float[] lumaTo = new float[PreviewAnalysis.BIN_COUNT];
    private final float[] lumaDraw = new float[PreviewAnalysis.BIN_COUNT];
    private boolean hasDrawnWave;

    private boolean shadowClipped;
    private boolean highlightClipped;
    private float shadowClipProgress;
    private float highlightClipProgress;
    private float shadowHaloPulse;
    private float highlightHaloPulse;
    private float modeMix; // 0 = RGB, 1 = Luma

    private ValueAnimator waveAnim;
    private ValueAnimator modeAnim;
    private ValueAnimator shadowClipAnim;
    private ValueAnimator highlightClipAnim;
    private ValueAnimator shadowPulseAnim;
    private ValueAnimator highlightPulseAnim;

    private int cachedW = -1;
    private int cachedH = -1;
    private boolean cachedLight;
    private LinearGradient railShader;
    private LinearGradient leftFeatherShader;
    private LinearGradient rightFeatherShader;
    private LinearGradient lumaFillShader;

    Scope(Context context, float initialModeMix) {
      super(context);
      this.modeMix = initialModeMix;
      strokePaint.setStyle(Paint.Style.STROKE);
      strokePaint.setStrokeCap(Paint.Cap.ROUND);
      strokePaint.setStrokeJoin(Paint.Join.ROUND);
      railPaint.setStyle(Paint.Style.FILL);
      dotPaint.setStyle(Paint.Style.FILL);
      featherPaint.setStyle(Paint.Style.FILL);
      featherPaint.setBlendMode(BlendMode.DST_OUT);
    }

    void cancelAnimations() {
      if (waveAnim != null) {
        waveAnim.cancel();
        waveAnim = null;
      }
      if (modeAnim != null) {
        modeAnim.cancel();
        modeAnim = null;
      }
      if (shadowClipAnim != null) {
        shadowClipAnim.cancel();
        shadowClipAnim = null;
      }
      if (highlightClipAnim != null) {
        highlightClipAnim.cancel();
        highlightClipAnim = null;
      }
      if (shadowPulseAnim != null) {
        shadowPulseAnim.cancel();
        shadowPulseAnim = null;
      }
      if (highlightPulseAnim != null) {
        highlightPulseAnim.cancel();
        highlightPulseAnim = null;
      }
    }

    void animateMode(boolean toLuma) {
      if (modeAnim != null) {
        modeAnim.cancel();
        modeAnim = null;
      }
      float target = toLuma ? 1f : 0f;
      if (!AppMotion.enabled() || !isAttachedToWindow()) {
        modeMix = target;
        invalidate();
        return;
      }
      modeAnim = ValueAnimator.ofFloat(modeMix, target);
      modeAnim.setDuration(AppMotion.HISTO_MODE_MS);
      modeAnim.setInterpolator(AppMotion.PRECISION_OUT);
      modeAnim.addUpdateListener(
          a -> {
            modeMix = (float) a.getAnimatedValue();
            postInvalidateOnAnimation();
          });
      modeAnim.start();
    }

    private void updateClipIndicator(boolean isHighlight, boolean nextClipped) {
      boolean prev = isHighlight ? highlightClipped : shadowClipped;
      if (isHighlight) highlightClipped = nextClipped;
      else shadowClipped = nextClipped;
      if (prev == nextClipped) return;

      float target = nextClipped ? 1f : 0f;
      if (!AppMotion.enabled() || !isAttachedToWindow()) {
        if (isHighlight) {
          highlightClipProgress = target;
          highlightHaloPulse = 0f;
        } else {
          shadowClipProgress = target;
          shadowHaloPulse = 0f;
        }
        return;
      }
      ValueAnimator existing = isHighlight ? highlightClipAnim : shadowClipAnim;
      if (existing != null) existing.cancel();
      float start = isHighlight ? highlightClipProgress : shadowClipProgress;
      ValueAnimator anim = ValueAnimator.ofFloat(start, target);
      anim.setDuration(AppMotion.HISTO_CLIP_MS);
      anim.setInterpolator(AppMotion.PRECISION_OUT);
      anim.addUpdateListener(
          a -> {
            float v = (float) a.getAnimatedValue();
            if (isHighlight) highlightClipProgress = v;
            else shadowClipProgress = v;
            postInvalidateOnAnimation();
          });
      if (isHighlight) highlightClipAnim = anim;
      else shadowClipAnim = anim;
      anim.start();

      if (nextClipped) {
        ValueAnimator prevPulse = isHighlight ? highlightPulseAnim : shadowPulseAnim;
        if (prevPulse != null) prevPulse.cancel();
        ValueAnimator pulse = ValueAnimator.ofFloat(0f, 1f, 0f);
        pulse.setDuration(280L);
        pulse.setInterpolator(AppMotion.PRECISION_OUT);
        pulse.addUpdateListener(
            a -> {
              float v = (float) a.getAnimatedValue();
              if (isHighlight) highlightHaloPulse = v;
              else shadowHaloPulse = v;
              postInvalidateOnAnimation();
            });
        if (isHighlight) highlightPulseAnim = pulse;
        else shadowPulseAnim = pulse;
        pulse.start();
      }
    }

    void update() {
      boolean nextShadowClip = false;
      boolean nextHighlightClip = false;
      if (frame != null
          && frame.bins != null
          && frame.bins.length >= PreviewAnalysis.DATA_LENGTH) {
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
          smoothLuma[i] =
              0.2126f * smooth[0][i] + 0.7152f * smooth[1][i] + 0.0722f * smooth[2][i];
        }

        // Normalize ignoring extreme clipping spikes (0..2 & 253..255) so body tone stays readable.
        float rgbPeak = findPeak(smooth, 3, last - 3);
        if (rgbPeak < 1f) rgbPeak = findPeak(smooth, 0, last);
        if (rgbPeak <= 0f) rgbPeak = 1f;
        for (int c = 0; c < 3; c++) {
          for (int i = 0; i <= last; i++) {
            rgbTo[c][i] = Math.min(1f, (float) Math.sqrt(smooth[c][i] / rgbPeak));
          }
        }

        float lumaPeak = findPeak1D(smoothLuma, 3, last - 3);
        if (lumaPeak < 1f) lumaPeak = findPeak1D(smoothLuma, 0, last);
        if (lumaPeak <= 0f) lumaPeak = 1f;
        for (int i = 0; i <= last; i++) {
          lumaTo[i] = Math.min(1f, (float) Math.sqrt(smoothLuma[i] / lumaPeak));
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
          int gLow = frame.bins[4 + n] + frame.bins[5 + n];
          int bLow = frame.bins[4 + 2 * n] + frame.bins[5 + 2 * n];
          int minLow = Math.min(rLow, Math.min(gLow, bLow));

          int rHigh = frame.bins[4 + last - 1] + frame.bins[4 + last];
          int gHigh = frame.bins[4 + n + last - 1] + frame.bins[4 + n + last];
          int bHigh = frame.bins[4 + 2 * n + last - 1] + frame.bins[4 + 2 * n + last];
          int maxHigh = Math.max(rHigh, Math.max(gHigh, bHigh));

          nextShadowClip = (minLow / (float) total) > CLIP_THRESHOLD;
          nextHighlightClip = (maxHigh / (float) total) > CLIP_THRESHOLD;
        }

        if (!hasDrawnWave || !AppMotion.enabled() || !isAttachedToWindow()) {
          if (waveAnim != null) {
            waveAnim.cancel();
            waveAnim = null;
          }
          for (int c = 0; c < 3; c++) System.arraycopy(rgbTo[c], 0, rgbDraw[c], 0, n);
          System.arraycopy(lumaTo, 0, lumaDraw, 0, n);
          hasDrawnWave = true;
        } else {
          for (int c = 0; c < 3; c++) System.arraycopy(rgbDraw[c], 0, rgbFrom[c], 0, n);
          System.arraycopy(lumaDraw, 0, lumaFrom, 0, n);
          if (waveAnim != null) {
            waveAnim.cancel();
            waveAnim = null;
          }
          ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
          anim.setDuration(AppMotion.HISTO_WAVE_MS);
          anim.setInterpolator(AppMotion.PRECISION_OUT);
          anim.addUpdateListener(
              a -> {
                float t = (float) a.getAnimatedValue();
                for (int c = 0; c < 3; c++) {
                  float[] from = rgbFrom[c], to = rgbTo[c], dst = rgbDraw[c];
                  for (int i = 0; i < n; i++) dst[i] = from[i] + (to[i] - from[i]) * t;
                }
                for (int i = 0; i < n; i++) {
                  lumaDraw[i] = lumaFrom[i] + (lumaTo[i] - lumaFrom[i]) * t;
                }
                postInvalidateOnAnimation();
              });
          waveAnim = anim;
          anim.start();
        }
      } else {
        hasDrawnWave = false;
      }

      updateClipIndicator(false, nextShadowClip);
      updateClipIndicator(true, nextHighlightClip);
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

    private void applyEdgeFeather(Canvas canvas, int w, float baseline) {
      float featherW = Math.min(dpf(14f), w * 0.12f);
      featherPaint.setShader(leftFeatherShader);
      canvas.drawRect(0f, 0f, featherW, baseline, featherPaint);
      featherPaint.setShader(rightFeatherShader);
      canvas.drawRect(w - featherW, 0f, w, baseline, featherPaint);
      featherPaint.setShader(null);
    }

    private void drawRgbWave(Canvas canvas, int w, int h, float baseline, float amplitude, boolean light, float weight) {
      layerPaint.setAlpha(Math.round(255 * weight));
      int layer = canvas.saveLayer(0f, 0f, w, h, layerPaint);
      if (!light) {
        int[] fills = {0x85e84a3e, 0x7542c66a, 0x854086f6};
        int[] strokes = {0xbfff766c, 0xb874e090, 0xc76ea8ff};
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(null);
        paint.setBlendMode(BlendMode.PLUS);
        strokePaint.setBlendMode(BlendMode.PLUS);
        strokePaint.setStrokeWidth(Math.max(1f, dpf(0.85f)));
        for (int c = 0; c < 3; c++) {
          buildPaths(rgbDraw[c], w, baseline, amplitude);
          paint.setColor(fills[c]);
          canvas.drawPath(fillPath, paint);
          strokePaint.setColor(strokes[c]);
          canvas.drawPath(strokePath, strokePaint);
        }
        paint.setBlendMode(null);
        strokePaint.setBlendMode(null);
      } else {
        int[] fills = {0x57e0483a, 0x522aa256, 0x572e76e4};
        int[] strokes = {0xb8d9483b, 0xb82d8f4e, 0xb82b6fd6};
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(null);
        paint.setBlendMode(BlendMode.MULTIPLY);
        for (int c = 0; c < 3; c++) {
          buildPaths(rgbDraw[c], w, baseline, amplitude);
          paint.setColor(fills[c]);
          canvas.drawPath(fillPath, paint);
        }
        paint.setBlendMode(null);
        strokePaint.setBlendMode(null);
        strokePaint.setStrokeWidth(Math.max(1f, dpf(0.9f)));
        for (int c = 0; c < 3; c++) {
          buildPaths(rgbDraw[c], w, baseline, amplitude);
          strokePaint.setColor(strokes[c]);
          canvas.drawPath(strokePath, strokePaint);
        }
      }
      applyEdgeFeather(canvas, w, baseline);
      canvas.restoreToCount(layer);
    }

    private void drawLumaWave(Canvas canvas, int w, int h, float baseline, float amplitude, boolean light, float weight) {
      layerPaint.setAlpha(Math.round(255 * weight));
      int layer = canvas.saveLayer(0f, 0f, w, h, layerPaint);
      buildPaths(lumaDraw, w, baseline, amplitude);
      paint.setStyle(Paint.Style.FILL);
      paint.setBlendMode(null);
      paint.setShader(lumaFillShader);
      canvas.drawPath(fillPath, paint);
      paint.setShader(null);

      strokePaint.setBlendMode(null);
      strokePaint.setStrokeWidth(Math.max(1f, dpf(1.1f)));
      strokePaint.setColor(light ? 0xb8111116 : 0xd9f8f8fc);
      canvas.drawPath(strokePath, strokePaint);

      applyEdgeFeather(canvas, w, baseline);
      canvas.restoreToCount(layer);
    }

    @Override
    protected void onDraw(Canvas canvas) {
      int w = getWidth();
      int h = getHeight();
      if (w <= 0 || h <= 0) return;

      boolean light = floatingOverlay ? false : AppStyle.isLight();
      ensureShaders(w, h, light);

      float railH = Math.max(1f, dpf(1f));
      float labelReserve = floatingOverlay ? dpf(10f) : 0f;
      float baseline = h - railH - labelReserve;
      float topPad = dpf(floatingOverlay ? 3f : 6f);
      float amplitude = Math.max(dpf(4f), baseline - topPad);

      // 1. Subtle 5-zone exposure vertical hairlines (4 dividers, no horizontal grid clutter).
      strokePaint.setBlendMode(null);
      strokePaint.setShader(null);
      strokePaint.setStrokeWidth(Math.max(1f, dpf(0.75f)));
      strokePaint.setColor(light ? 0x14111113 : 0x18ffffff);
      for (int i = 1; i < 5; i++) {
        float x = Math.round(w * i / 5f) + 0.5f;
        canvas.drawLine(x, topPad * 0.7f, x, baseline, strokePaint);
      }

      // 2. Optical waveform(s) in isolated transparent layers with smooth RGB <-> Luma crossfade.
      if (frame != null && hasDrawnWave) {
        float rgbWeight = 1f - modeMix;
        if (rgbWeight > 0.005f) {
          drawRgbWave(canvas, w, h, baseline, amplitude, light, rgbWeight);
        }
        if (modeMix > 0.005f) {
          drawLumaWave(canvas, w, h, baseline, amplitude, light, modeMix);
        }
      }

      // 3. Precision 1dp tonal hairline along the baseline.
      railPaint.setShader(railShader);
      canvas.drawRect(0f, baseline, w, baseline + railH, railPaint);
      railPaint.setShader(null);

      // 4. Silent clipping micro-dots with smooth scale/fade entrance + single halo pulse.
      float dotR = dpf(2.2f);
      float dotY = dpf(floatingOverlay ? 4f : 6f);
      if (shadowClipProgress > 0.01f) {
        int col = floatingOverlay ? 0xff60a5fa : (light ? 0xff1c1c22 : 0xffe4e4ec);
        drawClipDot(canvas, dpf(5f), dotY, dotR, col, shadowClipProgress, shadowHaloPulse);
      }
      if (highlightClipProgress > 0.01f) {
        drawClipDot(
            canvas, w - dpf(5f), dotY, dotR, AppStyle.GOLD, highlightClipProgress, highlightHaloPulse);
      }

      // 5. Floating overlay micro mode label (RGB / LUMA).
      if (floatingOverlay) {
        labelPaint.setColor(0xbfffffff);
        labelPaint.setTextSize(dpf(8f));
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTypeface(AppStyle.typeface(getContext(), AppStyle.FONT_BOLD));
        labelPaint.setLetterSpacing(0.08f);
        canvas.drawText(lumaMode ? "LUMA" : "RGB", w * 0.5f, h - dpf(1f), labelPaint);
      }
    }

    private void drawClipDot(
        Canvas canvas, float cx, float cy, float radius, int color, float progress, float pulse) {
      float r = radius * (0.45f + 0.55f * progress);
      float haloR = radius * (2.0f + 1.1f * pulse);
      float haloAlpha = (AppStyle.isLight() ? 0.24f : 0.36f) * progress * (1f + 0.25f * pulse);
      dotPaint.setColor(AppStyle.withAlpha(color, Math.min(1f, haloAlpha)));
      canvas.drawCircle(cx, cy, haloR, dotPaint);
      dotPaint.setColor(AppStyle.withAlpha(color, progress));
      canvas.drawCircle(cx, cy, r, dotPaint);
    }
  }
}
