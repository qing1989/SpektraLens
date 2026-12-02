// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * Interactive non-destructive crop canvas supporting animated 90° rotation, horizontal flip,
 * straighten angle preview with 9×9 fine calibration grid, animated aspect-ratio morphing,
 * drag-focus mask softening, and active vermilion L-corner handles.
 * Internally stores display-space normalized crop and converts bijectively to source-space.
 */
final class CropEditor extends View {
  private final Bitmap image;
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
  private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint bracketPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Matrix drawMatrix = new Matrix();
  private final RectF area = new RectF(), displayCrop = new RectF(), visualCrop = new RectF();
  private final RectF frame = new RectF();
  private final RectF morphStartCrop = new RectF();
  private final RectF drawSrcCrop = new RectF();
  private float aspect, lastX, lastY;
  private int turns;
  private boolean flipH, flipV;
  private float angleDeg;
  private float visualAngleDeg;
  private int handle = -1;
  private int activeHandle = -1;
  private Runnable changeListener;

  private float animTurnOffsetDeg;
  private float animScaleRatio = 1f;
  private float animFlipScaleX = 1f;
  private float dragFocus; // 0..1 while dragging frame/corners
  private float fineGridAlpha; // 0..1 while straightening

  private ValueAnimator turnAnim;
  private ValueAnimator flipAnim;
  private ValueAnimator morphAnim;
  private ValueAnimator angleAnim;
  private ValueAnimator focusAnim;
  private ValueAnimator fineGridAnim;

  CropEditor(Context context, Bitmap bitmap, RectF initialSourceCrop) {
    this(context, bitmap, initialSourceCrop, 0, false, false, 0f);
  }

  CropEditor(
      Context context,
      Bitmap bitmap,
      RectF initialSourceCrop,
      int initialTurns,
      boolean initialFlipH,
      float initialAngleDeg) {
    this(context, bitmap, initialSourceCrop, initialTurns, initialFlipH, false, initialAngleDeg);
  }

  CropEditor(
      Context context,
      Bitmap bitmap,
      RectF initialSourceCrop,
      int initialTurns,
      boolean initialFlipH,
      boolean initialFlipV,
      float initialAngleDeg) {
    super(context);
    this.image = bitmap;
    this.turns = ((initialTurns % 4) + 4) % 4;
    this.flipH = initialFlipH;
    this.flipV = initialFlipV;
    this.angleDeg = initialAngleDeg;
    this.visualAngleDeg = initialAngleDeg;
    sourceToDisplay(initialSourceCrop, this.turns, this.flipH, this.flipV, displayCrop);
    clamp();
    visualCrop.set(displayCrop);
    setContentDescription("裁切框：拖动四角改变范围，拖动中间移动");
  }

  private boolean shouldAnimate() {
    return AppMotion.enabled() && isAttachedToWindow();
  }

  void setOnChangeListener(Runnable listener) {
    this.changeListener = listener;
  }

  void setStraightening(boolean active) {
    if (fineGridAnim != null) {
      fineGridAnim.cancel();
      fineGridAnim = null;
    }
    float target = active ? 1f : 0f;
    if (!shouldAnimate()) {
      fineGridAlpha = target;
      invalidate();
      return;
    }
    ValueAnimator anim = ValueAnimator.ofFloat(fineGridAlpha, target);
    anim.setDuration(active ? AppMotion.CROP_GRID_IN_MS : AppMotion.CROP_GRID_OUT_MS);
    anim.setInterpolator(active ? AppMotion.PRECISION_OUT : AppMotion.ACCELERATE_OUT);
    anim.addUpdateListener(
        a -> {
          fineGridAlpha = (float) a.getAnimatedValue();
          postInvalidateOnAnimation();
        });
    fineGridAnim = anim;
    anim.start();
  }

  /** Normalized source-space crop rectangle matching native edit_pipeline.cpp Geometry. */
  RectF value() {
    RectF out = new RectF();
    displayToSource(displayCrop, turns, flipH, flipV, out);
    return out;
  }

  int turns() {
    return turns;
  }

  boolean flipH() {
    return flipH;
  }

  boolean flipV() {
    return flipV;
  }

  float angleDeg() {
    return angleDeg;
  }

  float displayAspect() {
    float dw = displaySourceWidth();
    float dh = displaySourceHeight();
    return (displayCrop.width() * dw) / Math.max(1f, displayCrop.height() * dh);
  }

  int outputWidth(int fullSourceW, int fullSourceH) {
    RectF src = value();
    int cw = Math.max(1, Math.round(src.width() * fullSourceW));
    int ch = Math.max(1, Math.round(src.height() * fullSourceH));
    return (turns % 2 == 1) ? ch : cw;
  }

  int outputHeight(int fullSourceW, int fullSourceH) {
    RectF src = value();
    int cw = Math.max(1, Math.round(src.width() * fullSourceW));
    int ch = Math.max(1, Math.round(src.height() * fullSourceH));
    return (turns % 2 == 1) ? cw : ch;
  }

  private float displaySourceWidth() {
    return (turns % 2 == 1) ? image.getHeight() : image.getWidth();
  }

  private float displaySourceHeight() {
    return (turns % 2 == 1) ? image.getWidth() : image.getHeight();
  }

  private float fitScaleFor(float dw, float dh) {
    if (getWidth() <= 0 || getHeight() <= 0 || dw <= 0f || dh <= 0f) return 1f;
    float pad = 20f * getResources().getDisplayMetrics().density;
    return Math.min((getWidth() - pad * 2f) / dw, (getHeight() - pad * 2f) / dh);
  }

  void rotate90() {
    float oldScale = fitScaleFor(displaySourceWidth(), displaySourceHeight());
    RectF src = value();
    turns = (turns + 1) % 4;
    sourceToDisplay(src, turns, flipH, flipV, displayCrop);
    if (aspect > 0f) applyAspectFitted(aspect);
    else clamp();
    cancelMorphAnim();
    visualCrop.set(displayCrop);
    float newScale = fitScaleFor(displaySourceWidth(), displaySourceHeight());

    if (shouldAnimate()) {
      float startDeg = animTurnOffsetDeg - 90f;
      float startScale = (oldScale > 0f && newScale > 0f) ? (oldScale / newScale) * animScaleRatio : 1f;
      if (turnAnim != null) {
        turnAnim.cancel();
        turnAnim = null;
      }
      ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
      anim.setDuration(AppMotion.CROP_TRANSFORM_MS);
      anim.setInterpolator(AppMotion.PRECISION_OUT);
      anim.addUpdateListener(
          a -> {
            float t = (float) a.getAnimatedValue();
            animTurnOffsetDeg = startDeg * (1f - t);
            animScaleRatio = startScale + (1f - startScale) * t;
            postInvalidateOnAnimation();
          });
      anim.addListener(
          new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
              if (turnAnim == animation) turnAnim = null;
              animTurnOffsetDeg = 0f;
              animScaleRatio = 1f;
              invalidate();
            }
          });
      turnAnim = anim;
      anim.start();
    } else {
      animTurnOffsetDeg = 0f;
      animScaleRatio = 1f;
      invalidate();
    }
    notifyChanged();
  }

  void toggleFlipH() {
    RectF src = value();
    flipH = !flipH;
    sourceToDisplay(src, turns, flipH, flipV, displayCrop);
    clamp();
    cancelMorphAnim();
    visualCrop.set(displayCrop);

    if (shouldAnimate()) {
      float startScaleX = -animFlipScaleX;
      if (flipAnim != null) {
        flipAnim.cancel();
        flipAnim = null;
      }
      ValueAnimator anim = ValueAnimator.ofFloat(startScaleX, 1f);
      anim.setDuration(AppMotion.CROP_FLIP_MS);
      anim.setInterpolator(AppMotion.SYMMETRIC_IN_OUT);
      anim.addUpdateListener(
          a -> {
            animFlipScaleX = (float) a.getAnimatedValue();
            postInvalidateOnAnimation();
          });
      anim.addListener(
          new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
              if (flipAnim == animation) flipAnim = null;
              animFlipScaleX = 1f;
              invalidate();
            }
          });
      flipAnim = anim;
      anim.start();
    } else {
      animFlipScaleX = 1f;
      invalidate();
    }
    notifyChanged();
  }

  void setAngle(float deg) {
    setAngle(deg, false);
  }

  void setAngle(float deg, boolean animate) {
    float clamped = Math.max(-45f, Math.min(45f, deg));
    if (Math.abs(clamped - angleDeg) < 0.001f && Math.abs(clamped - visualAngleDeg) < 0.001f) {
      return;
    }
    angleDeg = clamped;
    if (angleAnim != null) {
      angleAnim.cancel();
      angleAnim = null;
    }
    if (animate && shouldAnimate() && Math.abs(visualAngleDeg - clamped) > 0.05f) {
      ValueAnimator anim = ValueAnimator.ofFloat(visualAngleDeg, clamped);
      anim.setDuration(AppMotion.SLIDER_RESET_MS);
      anim.setInterpolator(AppMotion.PRECISION_OUT);
      anim.addUpdateListener(
          a -> {
            visualAngleDeg = (float) a.getAnimatedValue();
            postInvalidateOnAnimation();
          });
      angleAnim = anim;
      anim.start();
    } else {
      visualAngleDeg = clamped;
      invalidate();
    }
    notifyChanged();
  }

  void ratio(float r) {
    RectF prevVisual = new RectF(visualCrop);
    aspect = r;
    if (r <= 0f) {
      invalidate();
      notifyChanged();
      return;
    }
    applyAspect(r);
    animateCropMorph(prevVisual);
    notifyChanged();
  }

  void resetAll() {
    RectF prevVisual = new RectF(visualCrop);
    float prevAngle = visualAngleDeg;
    turns = 0;
    flipH = false;
    flipV = false;
    angleDeg = 0f;
    aspect = 0f;
    displayCrop.set(0f, 0f, 1f, 1f);
    if (turnAnim != null) {
      turnAnim.cancel();
      turnAnim = null;
    }
    if (flipAnim != null) {
      flipAnim.cancel();
      flipAnim = null;
    }
    animTurnOffsetDeg = 0f;
    animScaleRatio = 1f;
    animFlipScaleX = 1f;
    if (shouldAnimate() && Math.abs(prevAngle) > 0.05f) {
      if (angleAnim != null) angleAnim.cancel();
      angleAnim = ValueAnimator.ofFloat(prevAngle, 0f);
      angleAnim.setDuration(AppMotion.CROP_MORPH_MS);
      angleAnim.setInterpolator(AppMotion.PRECISION_OUT);
      angleAnim.addUpdateListener(
          a -> {
            visualAngleDeg = (float) a.getAnimatedValue();
            postInvalidateOnAnimation();
          });
      angleAnim.start();
    } else {
      visualAngleDeg = 0f;
    }
    animateCropMorph(prevVisual);
    notifyChanged();
  }

  void reset() {
    RectF prevVisual = new RectF(visualCrop);
    displayCrop.set(0f, 0f, 1f, 1f);
    if (aspect > 0f) applyAspect(aspect);
    animateCropMorph(prevVisual);
    notifyChanged();
  }

  private void animateCropMorph(RectF from) {
    cancelMorphAnim();
    boolean moved =
        Math.abs(from.left - displayCrop.left) > 0.002f
            || Math.abs(from.top - displayCrop.top) > 0.002f
            || Math.abs(from.right - displayCrop.right) > 0.002f
            || Math.abs(from.bottom - displayCrop.bottom) > 0.002f;
    if (!moved || !shouldAnimate()) {
      visualCrop.set(displayCrop);
      invalidate();
      return;
    }
    morphStartCrop.set(from);
    ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
    anim.setDuration(AppMotion.CROP_MORPH_MS);
    anim.setInterpolator(AppMotion.PRECISION_OUT);
    anim.addUpdateListener(
        a -> {
          float t = (float) a.getAnimatedValue();
          visualCrop.set(
              lerp(morphStartCrop.left, displayCrop.left, t),
              lerp(morphStartCrop.top, displayCrop.top, t),
              lerp(morphStartCrop.right, displayCrop.right, t),
              lerp(morphStartCrop.bottom, displayCrop.bottom, t));
          postInvalidateOnAnimation();
        });
    anim.addListener(
        new AnimatorListenerAdapter() {
          @Override
          public void onAnimationEnd(Animator animation) {
            if (morphAnim == animation) morphAnim = null;
            visualCrop.set(displayCrop);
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
  }

  private void animateDragFocus(boolean active) {
    if (focusAnim != null) {
      focusAnim.cancel();
      focusAnim = null;
    }
    float target = active ? 1f : 0f;
    if (!shouldAnimate()) {
      dragFocus = target;
      if (!active) activeHandle = -1;
      invalidate();
      return;
    }
    ValueAnimator anim = ValueAnimator.ofFloat(dragFocus, target);
    anim.setDuration(AppMotion.CROP_FOCUS_MS);
    anim.setInterpolator(AppMotion.PRECISION_OUT);
    anim.addUpdateListener(
        a -> {
          dragFocus = (float) a.getAnimatedValue();
          postInvalidateOnAnimation();
        });
    anim.addListener(
        new AnimatorListenerAdapter() {
          @Override
          public void onAnimationEnd(Animator animation) {
            if (focusAnim == animation) focusAnim = null;
            if (!active && dragFocus <= 0.01f) activeHandle = -1;
          }
        });
    focusAnim = anim;
    anim.start();
  }

  void cancelAnimations() {
    cancelMorphAnim();
    if (turnAnim != null) {
      turnAnim.cancel();
      turnAnim = null;
    }
    if (flipAnim != null) {
      flipAnim.cancel();
      flipAnim = null;
    }
    if (angleAnim != null) {
      angleAnim.cancel();
      angleAnim = null;
    }
    if (focusAnim != null) {
      focusAnim.cancel();
      focusAnim = null;
    }
    if (fineGridAnim != null) {
      fineGridAnim.cancel();
      fineGridAnim = null;
    }
  }

  @Override
  protected void onDetachedFromWindow() {
    cancelAnimations();
    super.onDetachedFromWindow();
  }

  private void applyAspect(float targetAspect) {
    float physical = displaySourceWidth() / Math.max(1f, displaySourceHeight());
    float normalized = targetAspect / physical;
    float w = displayCrop.width();
    float h = w / normalized;
    if (h > 1f) {
      h = 1f;
      w = Math.min(1f, normalized);
    }
    if (w > 1f) {
      w = 1f;
      h = Math.min(1f, 1f / normalized);
    }
    float cx = displayCrop.centerX(), cy = displayCrop.centerY();
    displayCrop.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f);
    clamp();
  }

  /**
   * Re-fit a fixed ratio to the largest crop the rotated source can hold. Rotation changes the
   * physical display aspect, so keeping the old crop width would leave a portrait ratio like 1:1
   * or 4:5 needlessly small after turning a landscape photo.
   */
  private void applyAspectFitted(float targetAspect) {
    if (targetAspect <= 0f) return;
    float physical = displaySourceWidth() / Math.max(1f, displaySourceHeight());
    float normalized = targetAspect / physical;
    float w;
    float h;
    if (normalized >= 1f) {
      w = 1f;
      h = 1f / normalized;
    } else {
      h = 1f;
      w = normalized;
    }
    float cx = displayCrop.centerX();
    float cy = displayCrop.centerY();
    displayCrop.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f);
    clamp();
  }

  private void clamp() {
    float w = Math.min(1f, displayCrop.width());
    float h = Math.min(1f, displayCrop.height());
    if (aspect > 0f) {
      float norm = aspect * displaySourceHeight() / Math.max(1f, displaySourceWidth());
      float minW = Math.min(1f, Math.max(.08f, .08f * norm));
      float maxW = Math.min(1f, norm);
      w = Math.max(Math.min(minW, maxW), Math.min(maxW, w));
      h = w / norm;
      if (h > 1f) {
        h = 1f;
        w = Math.min(1f, h * norm);
      }
    } else {
      w = Math.max(.08f, w);
      h = Math.max(.08f, h);
    }
    float left = Math.max(0f, Math.min(1f - w, displayCrop.left));
    float top = Math.max(0f, Math.min(1f - h, displayCrop.top));
    displayCrop.set(left, top, left + w, top + h);
  }

  private void notifyChanged() {
    if (changeListener != null) changeListener.run();
  }

  private static void sourceToDisplay(
      RectF src, int turns, boolean flipH, boolean flipV, RectF out) {
    float[] xs = {src.left, src.right};
    float[] ys = {src.top, src.bottom};
    float minU = 1f, maxU = 0f, minV = 1f, maxV = 0f;
    for (float a : xs) {
      for (float b : ys) {
        float u1, v1;
        switch (turns) {
          case 1:
            u1 = 1f - b;
            v1 = a;
            break;
          case 2:
            u1 = 1f - a;
            v1 = 1f - b;
            break;
          case 3:
            u1 = b;
            v1 = 1f - a;
            break;
          default:
            u1 = a;
            v1 = b;
            break;
        }
        float u = flipH ? (1f - u1) : u1;
        float v = flipV ? (1f - v1) : v1;
        if (u < minU) minU = u;
        if (u > maxU) maxU = u;
        if (v < minV) minV = v;
        if (v > maxV) maxV = v;
      }
    }
    out.set(minU, minV, maxU, maxV);
  }

  private static void displayToSource(
      RectF disp, int turns, boolean flipH, boolean flipV, RectF out) {
    float[] us = {disp.left, disp.right};
    float[] vs = {disp.top, disp.bottom};
    float minA = 1f, maxA = 0f, minB = 1f, maxB = 0f;
    for (float u : us) {
      for (float v : vs) {
        float u1 = flipH ? (1f - u) : u;
        float v1 = flipV ? (1f - v) : v;
        float a, b;
        switch (turns) {
          case 1:
            a = v1;
            b = 1f - u1;
            break;
          case 2:
            a = 1f - u1;
            b = 1f - v1;
            break;
          case 3:
            a = 1f - v1;
            b = u1;
            break;
          default:
            a = u1;
            b = v1;
            break;
        }
        if (a < minA) minA = a;
        if (a > maxA) maxA = a;
        if (b < minB) minB = b;
        if (b > maxB) maxB = b;
      }
    }
    out.set(
        Math.max(0f, Math.min(0.999f, minA)),
        Math.max(0f, Math.min(0.999f, minB)),
        Math.max(0.001f, Math.min(1f, maxA)),
        Math.max(0.001f, Math.min(1f, maxB)));
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    float d = getResources().getDisplayMetrics().density;
    canvas.drawColor(AppStyle.STAGE_BG);
    if (image == null || image.isRecycled()) return;

    float pad = 20f * d;
    float dw = displaySourceWidth();
    float dh = displaySourceHeight();
    float scale = Math.min((getWidth() - pad * 2f) / dw, (getHeight() - pad * 2f) / dh);
    float w = dw * scale;
    float h = dh * scale;
    area.set(
        (getWidth() - w) / 2f,
        (getHeight() - h) / 2f,
        (getWidth() + w) / 2f,
        (getHeight() + h) / 2f);

    RectF r = frame;
    r.set(
        area.left + visualCrop.left * w,
        area.top + visualCrop.top * h,
        area.left + visualCrop.right * w,
        area.top + visualCrop.bottom * h);

    int stageSave = canvas.save();
    float vcx = getWidth() * 0.5f;
    float vcy = getHeight() * 0.5f;
    if (Math.abs(animTurnOffsetDeg) > 0.01f || Math.abs(animScaleRatio - 1f) > 0.001f) {
      canvas.rotate(animTurnOffsetDeg, vcx, vcy);
      canvas.scale(animScaleRatio, animScaleRatio, vcx, vcy);
    }
    if (Math.abs(animFlipScaleX - 1f) > 0.001f) {
      float safeX = Math.abs(animFlipScaleX) < 0.002f ? 0.002f : animFlipScaleX;
      canvas.scale(safeX, 1f, vcx, vcy);
    }

    // Match native edit_pipeline.cpp Geometry::sample forward transform exactly:
    // rotate (+angleDeg) & scale (fit) around the source crop center, then 90° turns, then flips.
    RectF srcCrop = drawSrcCrop;
    displayToSource(visualCrop, turns, flipH, flipV, srcCrop);
    float scx = srcCrop.centerX() * image.getWidth();
    float scy = srcCrop.centerY() * image.getHeight();
    canvas.save();
    canvas.clipRect(area);
    drawMatrix.reset();
    drawMatrix.postTranslate(-scx, -scy);
    if (Math.abs(visualAngleDeg) > 0.01f) {
      double rad = Math.toRadians(visualAngleDeg);
      float cw = Math.max(1f, srcCrop.width() * image.getWidth());
      float ch = Math.max(1f, srcCrop.height() * image.getHeight());
      float fit =
          (float)
              Math.max(
                  Math.abs(Math.cos(rad)) + Math.abs(Math.sin(rad)) * (ch / cw),
                  Math.abs(Math.cos(rad)) + Math.abs(Math.sin(rad)) * (cw / ch));
      drawMatrix.postRotate(visualAngleDeg);
      drawMatrix.postScale(fit, fit);
    }
    if (turns != 0) drawMatrix.postRotate(turns * 90f);
    if (flipH || flipV) drawMatrix.postScale(flipH ? -1f : 1f, flipV ? -1f : 1f);
    drawMatrix.postScale(scale, scale);
    drawMatrix.postTranslate(r.centerX(), r.centerY());
    paint.setStyle(Paint.Style.FILL);
    paint.setAlpha(255);
    canvas.drawBitmap(image, drawMatrix, paint);
    canvas.restore();

    // Outer crop mask: subtly lightens (65% -> 52%) while dragging so surrounding framing is legible.
    float focusBlend = Math.max(dragFocus, fineGridAlpha * 0.7f);
    int maskAlpha = Math.round(lerp(0xa6, 0x85, focusBlend));
    paint.setColor(0x00000000);
    paint.setAlpha(maskAlpha);
    canvas.drawRect(area.left, area.top, area.right, r.top, paint);
    canvas.drawRect(area.left, r.bottom, area.right, area.bottom, paint);
    canvas.drawRect(area.left, r.top, r.left, r.bottom, paint);
    canvas.drawRect(r.right, r.top, area.right, r.bottom, paint);

    // Optional 9×9 fine optical alignment grid during straightening.
    gridPaint.setStyle(Paint.Style.STROKE);
    if (fineGridAlpha > 0.01f) {
      gridPaint.setStrokeWidth(Math.max(1f, 0.75f * d));
      gridPaint.setColor(0x38ffffff);
      gridPaint.setAlpha(Math.round(0x38 * fineGridAlpha));
      for (int i = 1; i < 9; i++) {
        if (i == 3 || i == 6) continue;
        float vx = r.left + i * r.width() / 9f;
        float hy = r.top + i * r.height() / 9f;
        canvas.drawLine(vx, r.top, vx, r.bottom, gridPaint);
        canvas.drawLine(r.left, hy, r.right, hy, gridPaint);
      }
      // Subtle center optical crosshair for horizon / vertical alignment.
      float cx = r.centerX(), cy = r.centerY(), cross = 8f * d;
      gridPaint.setStrokeWidth(Math.max(1f, 1.1f * d));
      gridPaint.setColor(AppStyle.GOLD);
      gridPaint.setAlpha(Math.round(210 * fineGridAlpha));
      canvas.drawLine(cx - cross, cy, cx + cross, cy, gridPaint);
      canvas.drawLine(cx, cy - cross, cx, cy + cross, gridPaint);
    }

    // Rule-of-thirds grid (crisper while actively adjusting).
    gridPaint.setStrokeWidth(Math.max(1f, d));
    gridPaint.setColor(0xffffffff);
    gridPaint.setAlpha(Math.round(lerp(0x66, 0x92, focusBlend)));
    for (int i = 1; i < 3; i++) {
      float vx = r.left + i * r.width() / 3f;
      float hy = r.top + i * r.height() / 3f;
      canvas.drawLine(vx, r.top, vx, r.bottom, gridPaint);
      canvas.drawLine(r.left, hy, r.right, hy, gridPaint);
    }
    gridPaint.setStrokeWidth(Math.max(1.25f * d, 1.5f));
    gridPaint.setColor(0xeeffffff);
    canvas.drawRect(r, gridPaint);

    // Precision Instrument vermilion L-corner brackets with active handle highlight.
    float maxArm = Math.min(r.width(), r.height()) * 0.28f;
    bracketPaint.setStyle(Paint.Style.STROKE);
    bracketPaint.setStrokeCap(Paint.Cap.SQUARE);
    for (int i = 0; i < 4; i++) {
      boolean focused = (activeHandle == i) || (activeHandle == 4);
      float cornerBoost = (activeHandle == i) ? dragFocus : (activeHandle == 4 ? dragFocus * 0.35f : 0f);
      float arm = Math.min((18f + 4f * cornerBoost) * d, maxArm);
      float stroke = (3f + 1.1f * cornerBoost) * d;
      float cx = (i % 2 == 0) ? r.left : r.right;
      float cy = (i < 2) ? r.top : r.bottom;
      float dx = (i % 2 == 0) ? arm : -arm;
      float dy = (i < 2) ? arm : -arm;

      if (focused && cornerBoost > 0.05f) {
        bracketPaint.setStrokeWidth(stroke + 3.5f * d * cornerBoost);
        bracketPaint.setColor(AppStyle.GOLD);
        bracketPaint.setAlpha(Math.round(255 * 0.26f * cornerBoost));
        canvas.drawLine(cx, cy + dy, cx, cy, bracketPaint);
        canvas.drawLine(cx, cy, cx + dx, cy, bracketPaint);
      }

      bracketPaint.setStrokeWidth(stroke);
      bracketPaint.setColor(AppStyle.GOLD);
      bracketPaint.setAlpha(255);
      canvas.drawLine(cx, cy + dy, cx, cy, bracketPaint);
      canvas.drawLine(cx, cy, cx + dx, cy, bracketPaint);
    }

    canvas.restoreToCount(stageSave);
  }

  @Override
  public boolean onTouchEvent(MotionEvent e) {
    if (area.width() <= 0f) return true;
    float x = (e.getX() - area.left) / area.width();
    float y = (e.getY() - area.top) / area.height();
    if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
      cancelMorphAnim();
      visualCrop.set(displayCrop);
      lastX = x;
      lastY = y;
      float best = 48f * getResources().getDisplayMetrics().density;
      handle = 4;
      for (int i = 0; i < 4; i++) {
        float a = (i % 2 == 0 ? displayCrop.left : displayCrop.right);
        float b = (i < 2 ? displayCrop.top : displayCrop.bottom);
        float distance = (float) Math.hypot((a - x) * area.width(), (b - y) * area.height());
        if (distance < best) {
          best = distance;
          handle = i;
        }
      }
      activeHandle = handle;
      animateDragFocus(true);
      if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
    } else if (e.getActionMasked() == MotionEvent.ACTION_MOVE) {
      if (handle == 4) {
        displayCrop.offset(x - lastX, y - lastY);
        clamp();
      } else if (handle >= 0) {
        boolean left = handle % 2 == 0, top = handle < 2;
        float ax = left ? displayCrop.right : displayCrop.left;
        float ay = top ? displayCrop.bottom : displayCrop.top;
        float maxW = left ? ax : 1f - ax;
        float maxH = top ? ay : 1f - ay;
        float rawW = left ? (ax - x) : (x - ax);
        float rawH = top ? (ay - y) : (y - ay);
        float w = Math.max(.08f, Math.min(maxW, rawW));
        float h = Math.max(.08f, Math.min(maxH, rawH));
        if (aspect > 0f) {
          float norm = aspect * displaySourceHeight() / Math.max(1f, displaySourceWidth());
          float aspectMaxW = Math.min(maxW, maxH * norm);
          float aspectMinW = Math.min(aspectMaxW, Math.max(.08f, .08f * norm));
          w = Math.max(aspectMinW, Math.min(aspectMaxW, rawW));
          h = w / norm;
          if (h > maxH) {
            h = maxH;
            w = h * norm;
          }
        }
        displayCrop.set(
            left ? ax - w : ax, top ? ay - h : ay, left ? ax : ax + w, top ? ay : ay + h);
      }
      visualCrop.set(displayCrop);
      lastX = x;
      lastY = y;
      invalidate();
      notifyChanged();
    } else if (e.getActionMasked() == MotionEvent.ACTION_UP
        || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
      animateDragFocus(false);
      if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
      if (e.getActionMasked() == MotionEvent.ACTION_UP) performClick();
    }
    return true;
  }

  @Override
  public boolean performClick() {
    super.performClick();
    return true;
  }

  private static float lerp(float a, float b, float t) {
    return a + (b - a) * t;
  }
}
