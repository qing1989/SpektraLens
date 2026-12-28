// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;

/**
 * Touch-editable monotone Hermite curve with Precision Instrument styling: clipped 4×4 grid,
 * dashed identity baseline, under-curve optical tonal glow, active point expansion with X/Y
 * projection hairlines and 8-bit IN/OUT readout, diagonal crossing detent haptics, and smooth
 * curve morphing on reset or point deletion.
 */
final class CurveEditor extends View {
  private static final int SAMPLES = 256;

  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint dashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint crosshairPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint readoutPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final ArrayList<PointF> points = new ArrayList<>();
  private final RectF boxRect = new RectF();
  private final RectF plotRect = new RectF();
  private final Path boxClip = new Path();
  private final Path curvePath = new Path();
  private final Path fillPath = new Path();
  private final float[] xsBuf = new float[CurveMath.MAX_POINTS];
  private final float[] ysBuf = new float[CurveMath.MAX_POINTS];
  private final float[] slopesBuf = new float[CurveMath.MAX_POINTS];
  private final float[] tangentsBuf = new float[CurveMath.MAX_POINTS];
  private final float[] morphFromY = new float[SAMPLES + 1];
  private final float[] morphToY = new float[SAMPLES + 1];
  private final float[] currentY = new float[SAMPLES + 1];

  private int selected = -1;
  private int displayActiveIndex = -1;
  private float lastActiveX, lastActiveY;
  private boolean dirty;
  private final int color;
  private final Runnable onLiveChanged;
  private final Runnable onCommitted;
  private final GestureDetector gestures;
  private float lastDashDensity = -1f;
  private float cachedFillTop = -1f, cachedFillBottom = -1f;
  private boolean cachedFillLight;
  private LinearGradient underCurveShader;

  private float activeProgress; // 0..1 while dragging/pressing a control point
  private boolean morphing;
  private float morphFraction = 1f;
  private boolean pillOnRight;
  private float pillSideMix; // 0 = left corner, 1 = right corner
  private long lastDiagTickMs;
  private ValueAnimator activeAnim;
  private ValueAnimator morphAnim;
  private ValueAnimator pillSideAnim;

  CurveEditor(
      Context c, JSONArray json, int color, Runnable onLiveChanged, Runnable onCommitted) {
    super(c);
    this.color = color;
    this.onLiveChanged = onLiveChanged;
    this.onCommitted = onCommitted;
    readoutPaint.setTypeface(AppStyle.typeface(c, AppStyle.FONT_SEMIBOLD));
    readoutPaint.setFontFeatureSettings("tnum");
    setContentDescription("曲线编辑器：点击添加点，拖动调整，长按删除内部控制点");
    loadPoints(json);
    sampleCurve(currentY);
    gestures =
        new GestureDetector(
            c,
            new GestureDetector.SimpleOnGestureListener() {
              public void onLongPress(MotionEvent e) {
                if (selected > 0 && selected < points.size() - 1) {
                  float[] prevSnapshot = captureCurrentSamples();
                  points.remove(selected);
                  selected = -1;
                  dirty = false;
                  animateActiveState(false);
                  if (Haptics.enabled) {
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
                  }
                  startCurveMorph(prevSnapshot);
                  notifyLive();
                  notifyCommitted();
                }
              }
            });
  }

  private boolean shouldAnimate() {
    return AppMotion.enabled() && isAttachedToWindow();
  }

  private void loadPoints(JSONArray json) {
    points.clear();
    if (json != null) {
      for (int i = 0; i < json.length() && points.size() < CurveMath.MAX_POINTS; i++) {
        JSONArray v = json.optJSONArray(i);
        if (v != null) {
          float px = Math.max(0f, Math.min(1f, (float) v.optDouble(0)));
          float py = Math.max(0f, Math.min(1f, (float) v.optDouble(1)));
          points.add(new PointF(px, py));
        }
      }
    }
    if (points.size() < 2) {
      points.clear();
      points.add(new PointF(0f, 0f));
      points.add(new PointF(1f, 1f));
    }
    points.sort(Comparator.comparingDouble(a -> a.x));
    for (int i = 1; i < points.size(); i++) {
      if (points.get(i).x <= points.get(i - 1).x + 0.001f) {
        points.get(i).x = Math.min(1f, points.get(i - 1).x + 0.001f);
      }
    }
  }

  void resetToIdentity() {
    resetToIdentity(true);
  }

  void resetToIdentity(boolean animate) {
    float[] prevSnapshot = animate ? captureCurrentSamples() : null;
    points.clear();
    points.add(new PointF(0f, 0f));
    points.add(new PointF(1f, 1f));
    selected = -1;
    dirty = false;
    animateActiveState(false);
    if (animate && prevSnapshot != null) startCurveMorph(prevSnapshot);
    else {
      cancelMorphAnim();
      sampleCurve(currentY);
      invalidate();
    }
  }

  boolean isIdentity() {
    int n = copyPointsToBuffers();
    return CurveMath.isIdentity(xsBuf, ysBuf, n);
  }

  boolean isFilmSCurve() {
    return points.size() == 5
        && Math.abs(points.get(1).y - 0.19f) < 0.03f
        && Math.abs(points.get(3).y - 0.81f) < 0.03f;
  }

  /** Applies a classic subtle film S-curve (or resets to identity if already S-curved). */
  void toggleFilmSCurve(boolean animate) {
    float[] prevSnapshot = animate ? captureCurrentSamples() : null;
    boolean alreadyS = isFilmSCurve();
    points.clear();
    if (alreadyS) {
      points.add(new PointF(0f, 0f));
      points.add(new PointF(1f, 1f));
    } else {
      points.add(new PointF(0f, 0f));
      points.add(new PointF(0.25f, 0.19f));
      points.add(new PointF(0.50f, 0.50f));
      points.add(new PointF(0.75f, 0.81f));
      points.add(new PointF(1f, 1f));
    }
    selected = -1;
    dirty = false;
    animateActiveState(false);
    if (animate && prevSnapshot != null) startCurveMorph(prevSnapshot);
    else {
      cancelMorphAnim();
      sampleCurve(currentY);
      invalidate();
    }
  }

  int readAnchorSlider(float anchorX) {
    int n = copyPointsToBuffers();
    return CurveMath.readAnchorSlider(xsBuf, ysBuf, n, anchorX);
  }

  void applyAnchorSlider(float anchorX, int sliderValue) {
    applyAnchorSlider(anchorX, sliderValue, false);
  }

  void applyAnchorSlider(float anchorX, int sliderValue, boolean animate) {
    float[] prevSnapshot = animate ? captureCurrentSamples() : null;
    int n = copyPointsToBuffers();
    float[][] next = CurveMath.applyAnchorSlider(xsBuf, ysBuf, n, anchorX, sliderValue);
    points.clear();
    for (int i = 0; i < next[0].length; i++) {
      points.add(new PointF(next[0][i], next[1][i]));
    }
    if (animate && prevSnapshot != null) {
      startCurveMorph(prevSnapshot);
    } else {
      cancelMorphAnim();
      sampleCurve(currentY);
      invalidate();
    }
  }

  JSONArray value() {
    JSONArray j = new JSONArray();
    try {
      for (PointF q : points) j.put(new JSONArray().put((double) q.x).put((double) q.y));
    } catch (JSONException ex) {
      throw new IllegalStateException(ex);
    }
    return j;
  }

  private int copyPointsToBuffers() {
    int n = Math.min(points.size(), CurveMath.MAX_POINTS);
    for (int i = 0; i < n; i++) {
      PointF q = points.get(i);
      xsBuf[i] = q.x;
      ysBuf[i] = q.y;
    }
    return n;
  }

  private void sampleCurve(float[] out) {
    int n = copyPointsToBuffers();
    CurveMath.computeTangents(xsBuf, ysBuf, n, slopesBuf, tangentsBuf);
    int k = 0;
    for (int i = 0; i <= SAMPLES; i++) {
      float x = i / (float) SAMPLES;
      while (k < n - 2 && x > xsBuf[k + 1]) k++;
      out[i] =
          CurveMath.evalSegment(
              xsBuf[k], ysBuf[k], tangentsBuf[k], xsBuf[k + 1], ysBuf[k + 1], tangentsBuf[k + 1],
              x);
    }
  }

  private float[] captureCurrentSamples() {
    float[] snap = new float[SAMPLES + 1];
    if (morphing) {
      System.arraycopy(currentY, 0, snap, 0, SAMPLES + 1);
    } else {
      sampleCurve(snap);
    }
    return snap;
  }

  private void startCurveMorph(float[] from) {
    cancelMorphAnim();
    sampleCurve(morphToY);
    if (!shouldAnimate()) {
      System.arraycopy(morphToY, 0, currentY, 0, SAMPLES + 1);
      invalidate();
      return;
    }
    System.arraycopy(from, 0, morphFromY, 0, SAMPLES + 1);
    System.arraycopy(from, 0, currentY, 0, SAMPLES + 1);
    morphing = true;
    morphFraction = 0f;
    ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
    anim.setDuration(AppMotion.CURVE_MORPH_MS);
    anim.setInterpolator(AppMotion.PRECISION_OUT);
    anim.addUpdateListener(
        a -> {
          float t = (float) a.getAnimatedValue();
          morphFraction = t;
          for (int i = 0; i <= SAMPLES; i++) {
            currentY[i] = morphFromY[i] + (morphToY[i] - morphFromY[i]) * t;
          }
          postInvalidateOnAnimation();
        });
    anim.addListener(
        new AnimatorListenerAdapter() {
          @Override
          public void onAnimationEnd(Animator animation) {
            if (morphAnim == animation) morphAnim = null;
            morphing = false;
            morphFraction = 1f;
            System.arraycopy(morphToY, 0, currentY, 0, SAMPLES + 1);
            invalidate();
          }
        });
    morphAnim = anim;
    anim.start();
  }

  private void cancelMorphAnim() {
    if (morphAnim != null) {
      morphAnim.cancel();
      morphAnim = null;
    }
    morphing = false;
    morphFraction = 1f;
  }

  private void animateActiveState(boolean active) {
    if (activeAnim != null) {
      activeAnim.cancel();
      activeAnim = null;
    }
    float target = active ? 1f : 0f;
    if (!shouldAnimate()) {
      activeProgress = target;
      if (!active) displayActiveIndex = -1;
      invalidate();
      return;
    }
    ValueAnimator anim = ValueAnimator.ofFloat(activeProgress, target);
    anim.setDuration(active ? AppMotion.CURVE_POINT_MS : AppMotion.CURVE_READOUT_OUT_MS);
    anim.setInterpolator(active ? AppMotion.PRECISION_OUT : AppMotion.ACCELERATE_OUT);
    anim.addUpdateListener(
        a -> {
          activeProgress = (float) a.getAnimatedValue();
          postInvalidateOnAnimation();
        });
    anim.addListener(
        new AnimatorListenerAdapter() {
          @Override
          public void onAnimationEnd(Animator animation) {
            if (activeAnim == animation) activeAnim = null;
            if (!active && activeProgress <= 0.01f) displayActiveIndex = -1;
          }
        });
    activeAnim = anim;
    anim.start();
  }

  private void updatePillSide(boolean animate) {
    boolean nextRight = pillOnRight;
    if (!pillOnRight && lastActiveX < 0.44f && lastActiveY > 0.54f) {
      nextRight = true;
    } else if (pillOnRight && (lastActiveX > 0.54f || lastActiveY < 0.44f)) {
      nextRight = false;
    }
    if (!animate) {
      nextRight = lastActiveX < 0.48f && lastActiveY > 0.55f;
      pillOnRight = nextRight;
      if (pillSideAnim != null) {
        pillSideAnim.cancel();
        pillSideAnim = null;
      }
      pillSideMix = nextRight ? 1f : 0f;
      return;
    }
    if (nextRight == pillOnRight) return;
    pillOnRight = nextRight;
    float target = nextRight ? 1f : 0f;
    if (pillSideAnim != null) {
      pillSideAnim.cancel();
      pillSideAnim = null;
    }
    if (!shouldAnimate()) {
      pillSideMix = target;
      return;
    }
    ValueAnimator anim = ValueAnimator.ofFloat(pillSideMix, target);
    anim.setDuration(110L);
    anim.setInterpolator(AppMotion.PRECISION_OUT);
    anim.addUpdateListener(
        a -> {
          pillSideMix = (float) a.getAnimatedValue();
          postInvalidateOnAnimation();
        });
    pillSideAnim = anim;
    anim.start();
  }

  @Override
  protected void onDetachedFromWindow() {
    cancelMorphAnim();
    if (activeAnim != null) {
      activeAnim.cancel();
      activeAnim = null;
    }
    if (pillSideAnim != null) {
      pillSideAnim.cancel();
      pillSideAnim = null;
    }
    super.onDetachedFromWindow();
  }

  private void notifyLive() {
    if (onLiveChanged != null) onLiveChanged.run();
  }

  private void notifyCommitted() {
    if (onCommitted != null) onCommitted.run();
  }

  private void ensureFillShader(float top, float bottom, boolean light) {
    if (underCurveShader != null
        && cachedFillTop == top
        && cachedFillBottom == bottom
        && cachedFillLight == light) {
      return;
    }
    cachedFillTop = top;
    cachedFillBottom = bottom;
    cachedFillLight = light;
    int topColor = AppStyle.withAlpha(color, light ? 0.14f : 0.18f);
    int bottomColor = AppStyle.withAlpha(color, 0f);
    underCurveShader =
        new LinearGradient(0f, top, 0f, bottom, topColor, bottomColor, Shader.TileMode.CLAMP);
  }

  @Override
  protected void onDraw(Canvas c) {
    super.onDraw(c);
    float d = getResources().getDisplayMetrics().density;
    float w = getWidth(), h = getHeight();
    if (w <= 0 || h <= 0) return;

    float strokeW = Math.max(1f, true ? 0.75f * d : d);
    float half = strokeW * 0.5f;
    float corner =
        (true ? UiPolishPolicy.PLAY_CURVE_VIEW_R_DP : AppStyle.R_MEDIUM) * d;
    float pad = 10f * d;

    boxRect.set(half, half, w - half, h - half);
    plotRect.set(
        boxRect.left + pad, boxRect.top + pad, boxRect.right - pad, boxRect.bottom - pad);
    if (plotRect.width() <= 1f || plotRect.height() <= 1f) return;

    boxClip.reset();
    boxClip.addRoundRect(boxRect, corner, corner, Path.Direction.CW);

    boolean light = AppStyle.isLight();
    int gridColor = light ? 0x38787886 : 0x29a0a0af;
    int diagColor = light ? 0x55787886 : 0x48a0a0af;

    int save = c.save();
    c.clipPath(boxClip);

    // 1. Instrument stage background
    paint.setStyle(Paint.Style.FILL);
    paint.setColor(
        true ? (light ? 0xffeaeaf0 : 0xff19191e) : AppStyle.STAGE_BG);
    c.drawRect(boxRect, paint);

    // 2. Crisp 4×4 internal grid (3×3 inner lines aligned to 0.25 / 0.50 / 0.75 plot anchors)
    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeWidth(Math.max(1f, d));
    paint.setColor(gridColor);
    for (int i = 1; i <= 3; i++) {
      float t = i / 4f;
      float gx = plotRect.left + t * plotRect.width();
      float gy = plotRect.top + t * plotRect.height();
      c.drawLine(gx, boxRect.top, gx, boxRect.bottom, paint);
      c.drawLine(boxRect.left, gy, boxRect.right, gy, paint);
    }

    // 3. Dashed diagonal identity reference line
    if (lastDashDensity != d) {
      lastDashDensity = d;
      DashPathEffect dash = new DashPathEffect(new float[] {4f * d, 4f * d}, 0f);
      dashPaint.setStyle(Paint.Style.STROKE);
      dashPaint.setPathEffect(dash);
      crosshairPaint.setStyle(Paint.Style.STROKE);
      crosshairPaint.setPathEffect(new DashPathEffect(new float[] {3f * d, 3f * d}, 0f));
    }
    dashPaint.setStrokeWidth(Math.max(1f, d));
    dashPaint.setColor(diagColor);
    c.drawLine(plotRect.left, plotRect.bottom, plotRect.right, plotRect.top, dashPaint);

    // 4. Monotone Hermite curve + subtle vertical under-curve tonal glow
    if (!morphing) sampleCurve(currentY);
    curvePath.reset();
    fillPath.reset();
    for (int i = 0; i <= SAMPLES; i++) {
      float x = i / (float) SAMPLES;
      float px = plotRect.left + x * plotRect.width();
      float py = plotRect.bottom - currentY[i] * plotRect.height();
      if (i == 0) {
        curvePath.moveTo(px, py);
        fillPath.moveTo(px, plotRect.bottom);
        fillPath.lineTo(px, py);
      } else {
        curvePath.lineTo(px, py);
        fillPath.lineTo(px, py);
      }
    }
    fillPath.lineTo(plotRect.right, plotRect.bottom);
    fillPath.close();

    ensureFillShader(plotRect.top, plotRect.bottom, light);
    fillPaint.setStyle(Paint.Style.FILL);
    fillPaint.setShader(underCurveShader);
    c.drawPath(fillPath, fillPaint);
    fillPaint.setShader(null);

    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeCap(Paint.Cap.ROUND);
    paint.setStrokeJoin(Paint.Join.ROUND);
    paint.setStrokeWidth(2.4f * d);
    paint.setColor(color);
    c.drawPath(curvePath, paint);

    // 4b. Active point X/Y optical projection crosshair
    if (activeProgress > 0.01f) {
      float ax = plotRect.left + lastActiveX * plotRect.width();
      float ay = plotRect.bottom - lastActiveY * plotRect.height();
      crosshairPaint.setStrokeWidth(Math.max(1f, 0.85f * d));
      crosshairPaint.setColor(AppStyle.withAlpha(color, (light ? 0.42f : 0.48f) * activeProgress));
      c.drawLine(ax, ay, ax, plotRect.bottom, crosshairPaint);
      c.drawLine(plotRect.left, ay, ax, ay, crosshairPaint);
    }

    // 5. Control points (white-core ringed dots; stage-core when curve itself is INK)
    int n = copyPointsToBuffers();
    int coreColor =
        color == AppStyle.INK ? AppStyle.STAGE_BG : (light ? 0xffffffff : 0xfff4f4f6);
    for (int i = 0; i < n; i++) {
      float cx = plotRect.left + xsBuf[i] * plotRect.width();
      float cy = plotRect.bottom - ysBuf[i] * plotRect.height();
      boolean endpoint = i == 0 || i == n - 1;
      float boost = (i == displayActiveIndex) ? activeProgress : 0f;
      if (boost > 0.01f) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(AppStyle.withAlpha(color, (light ? 0.18f : 0.25f) * boost));
        c.drawCircle(cx, cy, (10.5f + 5.0f * boost) * d, paint);
      }
      float baseR = endpoint ? 3.8f : 4.8f;
      float r = (baseR + 2.0f * boost) * d;
      paint.setStyle(Paint.Style.FILL);
      paint.setColor(coreColor);
      c.drawCircle(cx, cy, r, paint);
      paint.setStyle(Paint.Style.STROKE);
      paint.setStrokeWidth((endpoint && boost < 0.05f ? 1.8f : 2.15f) * d);
      paint.setColor(color);
      c.drawCircle(cx, cy, r, paint);
    }

    // 5b. Compact 8-bit IN / OUT coordinate readout pill (auto-dodges finger in upper-left)
    if (activeProgress > 0.01f) {
      drawReadoutPill(c, d, light);
    }

    c.restoreToCount(save);

    // 6. Crisp outer bezel (0.75dp optical hairline on Play, 1dp outline on Direct)
    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeWidth(strokeW);
    paint.setColor(
        true ? (light ? 0x16000000 : 0x1effffff) : AppStyle.OUTLINE);
    c.drawRoundRect(boxRect, corner, corner, paint);
  }

  private void drawReadoutPill(Canvas c, float d, boolean light) {
    int inVal = Math.max(0, Math.min(255, Math.round(lastActiveX * 255f)));
    int outVal = Math.max(0, Math.min(255, Math.round(lastActiveY * 255f)));
    String label = String.format(Locale.US, "IN %d · OUT %d", inVal, outVal);

    readoutPaint.setTextSize(9.5f * d);
    readoutPaint.setTextAlign(Paint.Align.LEFT);
    float padX = 7.5f * d;
    float pillW = readoutPaint.measureText(label) + padX * 2f;
    float pillH = 20f * d;
    float leftX = plotRect.left;
    float rightX = Math.max(leftX, plotRect.right - pillW);
    float x = leftX + (rightX - leftX) * pillSideMix;
    float y = plotRect.top - (1f - activeProgress) * 3f * d;

    readoutPaint.setStyle(Paint.Style.FILL);
    int bgColor = light ? 0xe01c1c22 : 0xd8121216;
    readoutPaint.setColor(AppStyle.withAlpha(bgColor, (Color.alpha(bgColor) / 255f) * activeProgress));
    c.drawRoundRect(x, y, x + pillW, y + pillH, 5f * d, 5f * d, readoutPaint);

    readoutPaint.setStyle(Paint.Style.STROKE);
    readoutPaint.setStrokeWidth(Math.max(1f, 0.75f * d));
    readoutPaint.setColor(AppStyle.withAlpha(color, 0.45f * activeProgress));
    c.drawRoundRect(x, y, x + pillW, y + pillH, 5f * d, 5f * d, readoutPaint);

    readoutPaint.setStyle(Paint.Style.FILL);
    readoutPaint.setColor(AppStyle.withAlpha(Color.WHITE, activeProgress));
    Paint.FontMetrics fm = readoutPaint.getFontMetrics();
    float textY = y + pillH * 0.5f - (fm.ascent + fm.descent) * 0.5f;
    c.drawText(label, x + padX, textY, readoutPaint);
  }

  @Override
  public boolean onTouchEvent(MotionEvent e) {
    gestures.onTouchEvent(e);
    if (plotRect.width() <= 0 || plotRect.height() <= 0) return true;
    float x = Math.max(0f, Math.min(1f, (e.getX() - plotRect.left) / plotRect.width()));
    float y = Math.max(0f, Math.min(1f, (plotRect.bottom - e.getY()) / plotRect.height()));
    if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
      cancelMorphAnim();
      if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
      float best = 44f * getResources().getDisplayMetrics().density;
      selected = -1;
      dirty = false;
      for (int i = 0; i < points.size(); i++) {
        PointF q = points.get(i);
        float dist =
            (float) Math.hypot((q.x - x) * plotRect.width(), (q.y - y) * plotRect.height());
        if (dist < best) {
          best = dist;
          selected = i;
        }
      }
      if (selected < 0 && points.size() < CurveMath.MAX_POINTS && x > .02f && x < .98f) {
        int insertAt = 1;
        while (insertAt < points.size() && points.get(insertAt).x < x) insertAt++;
        float minX = points.get(insertAt - 1).x + .01f;
        float maxX = points.get(insertAt).x - .01f;
        if (minX <= maxX) {
          float clampedX = Math.max(minX, Math.min(maxX, x));
          points.add(insertAt, new PointF(clampedX, y));
          selected = insertAt;
          displayActiveIndex = selected;
          lastActiveX = clampedX;
          lastActiveY = y;
          updatePillSide(false);
          dirty = true;
          animateActiveState(true);
          invalidate();
          notifyLive();
        }
      } else if (selected >= 0) {
        displayActiveIndex = selected;
        PointF q = points.get(selected);
        lastActiveX = q.x;
        lastActiveY = q.y;
        updatePillSide(false);
        animateActiveState(true);
        invalidate();
      }
    }
    if ((e.getActionMasked() == MotionEvent.ACTION_MOVE
            || e.getActionMasked() == MotionEvent.ACTION_DOWN)
        && selected >= 0) {
      PointF q = points.get(selected);
      float prevDiagDiff = q.y - q.x;
      float newY = y;
      float newX = q.x;
      if (selected > 0 && selected < points.size() - 1) {
        float minX = points.get(selected - 1).x + .01f;
        float maxX = points.get(selected + 1).x - .01f;
        if (minX <= maxX) newX = Math.max(minX, Math.min(maxX, x));
      }
      if (Math.abs(newX - q.x) > 1e-4f || Math.abs(newY - q.y) > 1e-4f) {
        q.x = newX;
        q.y = newY;
        lastActiveX = newX;
        lastActiveY = newY;
        updatePillSide(e.getActionMasked() == MotionEvent.ACTION_MOVE);
        float nextDiagDiff = newY - newX;
        if (e.getActionMasked() == MotionEvent.ACTION_MOVE
            && Haptics.enabled
            && ((prevDiagDiff < 0f && nextDiagDiff >= 0f)
                || (prevDiagDiff > 0f && nextDiagDiff <= 0f))) {
          long now = SystemClock.uptimeMillis();
          if (now - lastDiagTickMs >= 120L) {
            lastDiagTickMs = now;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
          }
        }
        dirty = true;
        notifyLive();
      }
      invalidate();
    }
    if (e.getActionMasked() == MotionEvent.ACTION_UP
        || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
      if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
      boolean shouldCommit = dirty;
      dirty = false;
      selected = -1;
      animateActiveState(false);
      invalidate();
      if (shouldCommit) notifyCommitted();
      performClick();
    }
    return true;
  }

  @Override
  public boolean performClick() {
    super.performClick();
    return true;
  }
}
