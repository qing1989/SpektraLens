// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.OverScroller;
import java.util.Locale;

/** Both the before/after canvas and saved file use encoded sRGB pixels. */
public final class PhotoView extends View {
  private static final float FRAME_PAD_DP = 12;
  /** Snappy double-tap window (vs Android's legacy 300ms) so single-tap preview toggle feels crisp. */
  private static final long SINGLE_TAP_CONFIRM_MS = 155L;
  private static final float DIVIDER_STROKE_DP = 2;
  private static final float DIVIDER_GRAB_DP = 24;
  private static final float KNOB_RADIUS_DP = 13;
  private static final float KNOB_ACTIVE_RADIUS_DP = 16;
  private static final float KNOB_TEXT_DP = 12;
  private static final float KNOB_BASELINE_DP = 4;
  private static final float LABEL_WIDTH_DP = 40;
  private static final float LABEL_HEIGHT_DP = 23;
  private static final float LABEL_TEXT_DP = 10;
  private static final float LABEL_INSET_DP = 8;
  private static final float LABEL_BASELINE_DP = 16;
  private static final String LABEL_ORIGINAL = "原图";
  private static final String LABEL_DEVELOPED = "显影";

  interface OnHoldCompareChangeListener {
    void onHoldCompareChanged(boolean holdingOriginal);
  }

  interface OnEyedropperSampleListener {
    void onEyedropperSampled(int r, int g, int b, float normX, float normY);
  }

  private final Paint paint = new Paint(3);
  private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
  private final Paint eyedropperPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF frame = new RectF();
  private final RectF visibleFrame = new RectF();
  private final float[] clampedTmp = new float[2];
  // Field names below are inspected by EditorInteractionInstrumentedTest via reflection.
  private Bitmap before, after;
  private boolean compare;
  private float split = .5f;
  private float zoom = 1, offsetX, offsetY, lastX, lastY;
  private float lastFocusX, lastFocusY;
  private boolean scaleGesture;
  private boolean pendingSingleTapCanceled;
  private boolean dragging, dragDivider, showingOriginal;
  private boolean doubleTapHandled, awaitingSecondTap;
  private float downX, downY, firstTapX, firstTapY;
  private long firstTapUpEventTime;
  private final int touchSlop, doubleTapSlop, minFlingVelocity, maxFlingVelocity;
  private final OverScroller scroller;
  private VelocityTracker velocity;
  private ValueAnimator zoomAnim;
  private ValueAnimator zoomBadgeAnim;
  private ValueAnimator holdBadgeAnim;
  private ValueAnimator compareAnim;
  private ValueAnimator dividerActiveAnim;
  private float zoomBadgeAlpha;
  private float holdBadgeProgress;
  private float compareAlpha;
  private float dividerActive;
  private OnHoldCompareChangeListener holdCompareListener;
  private OnEyedropperSampleListener eyedropperListener;
  private boolean eyedropperActive;
  private float eyedropperNormX = -1f, eyedropperNormY = -1f;
  private int eyedropperSampleColor = 0xff808080;
  private final Handler tapHandler = new Handler(Looper.getMainLooper());
  private final Runnable confirmSingleTap =
      () -> {
        awaitingSecondTap = false;
        if (pendingSingleTapCanceled) return;
        performClick();
      };
  private final Runnable hideZoomBadge = () -> animateZoomBadge(0f, AppMotion.PHOTO_BADGE_OUT_MS);
  private final ScaleGestureDetector scale;
  private final GestureDetector taps;

  public PhotoView(Context c) {
    super(c);
    paint.setTypeface(AppStyle.typeface(c, AppStyle.FONT_MEDIUM));
    badgePaint.setTypeface(AppStyle.typeface(c, AppStyle.FONT_SEMIBOLD));
    badgePaint.setFontFeatureSettings("tnum");
    ViewConfiguration config = ViewConfiguration.get(c);
    touchSlop = config.getScaledTouchSlop();
    doubleTapSlop = config.getScaledDoubleTapSlop();
    minFlingVelocity = config.getScaledMinimumFlingVelocity();
    maxFlingVelocity = config.getScaledMaximumFlingVelocity();
    scroller = new OverScroller(c);
    scroller.setFriction(ViewConfiguration.getScrollFriction() * 0.8f);
    setContentDescription(
        "照片预览；单击收起或恢复参数面板，未开启对比时长按查看原图，双指缩放，双击放大或复位；对比时拖动分界线，放大后拖动其他位置平移照片");
    scale =
        new ScaleGestureDetector(
            c,
            new ScaleGestureDetector.SimpleOnScaleGestureListener() {
              @Override
              public boolean onScaleBegin(ScaleGestureDetector detector) {
                cancelPendingSingleTapInternal();
                stopZoomAndFling();
                lastFocusX = detector.getFocusX();
                lastFocusY = detector.getFocusY();
                return true;
              }

              @Override
              public boolean onScale(ScaleGestureDetector detector) {
                zoomAt(
                    zoom * detector.getScaleFactor(),
                    detector.getFocusX(),
                    detector.getFocusY(),
                    lastFocusX,
                    lastFocusY);
                lastFocusX = detector.getFocusX();
                lastFocusY = detector.getFocusY();
                pingZoomBadge();
                return true;
              }
            });
    scale.setQuickScaleEnabled(false);
    taps =
        new GestureDetector(
            c,
            new GestureDetector.SimpleOnGestureListener() {
              @Override
              public boolean onDown(MotionEvent e) {
                return true;
              }

              @Override
              public void onLongPress(MotionEvent e) {
                cancelPendingSingleTapInternal();
                if (!compare
                    && !eyedropperActive
                    && !scaleGesture
                    && !dragging
                    && !showingOriginal
                    && e.getPointerCount() == 1
                    && before != null
                    && after != null
                    && visibleFrame.contains(e.getX(), e.getY())) {
                  showingOriginal = true;
                  animateHoldBadge(true);
                  invalidate();
                  Haptics.longPress(PhotoView.this);
                  if (holdCompareListener != null) holdCompareListener.onHoldCompareChanged(true);
                }
              }
            },
            tapHandler);
    taps.setOnDoubleTapListener(null);
  }

  private boolean shouldAnimate() {
    return AppMotion.enabled() && isAttachedToWindow();
  }

  private void cancelPendingSingleTapInternal() {
    pendingSingleTapCanceled = true;
    awaitingSecondTap = false;
    tapHandler.removeCallbacks(confirmSingleTap);
  }

  boolean tappedHalfFrameSlot(boolean left) {
    return !compare && visibleFrame.contains(firstTapX, firstTapY)
        && (firstTapX < frame.centerX()) == left;
  }

  /** Suppresses a tap whose single-tap confirmation has not fired yet. */
  public void cancelPendingSingleTap() {
    cancelPendingSingleTapInternal();
    finishHeldOriginal();
  }

  private void stopZoomAndFling() {
    if (zoomAnim != null) {
      zoomAnim.cancel();
      zoomAnim = null;
    }
    if (!scroller.isFinished()) scroller.forceFinished(true);
  }

  private void cancelAllAnimations() {
    stopZoomAndFling();
    tapHandler.removeCallbacks(hideZoomBadge);
    if (zoomBadgeAnim != null) {
      zoomBadgeAnim.cancel();
      zoomBadgeAnim = null;
    }
    if (holdBadgeAnim != null) {
      holdBadgeAnim.cancel();
      holdBadgeAnim = null;
    }
    if (compareAnim != null) {
      compareAnim.cancel();
      compareAnim = null;
    }
    if (dividerActiveAnim != null) {
      dividerActiveAnim.cancel();
      dividerActiveAnim = null;
    }
    recycleVelocity();
  }

  private void recycleVelocity() {
    if (velocity != null) {
      velocity.recycle();
      velocity = null;
    }
  }

  @Override
  protected void onDetachedFromWindow() {
    cancelPendingSingleTap();
    cancelAllAnimations();
    zoomBadgeAlpha = 0f;
    holdBadgeProgress = 0f;
    dividerActive = 0f;
    super.onDetachedFromWindow();
  }

  /** Keeps the current zoom/pan for a quick photo switch; only clamps it into the new image. */
  void retainView() {
    stopZoomAndFling();
    if (zoom <= 1) {
      zoom = 1;
      offsetX = offsetY = 0;
    } else {
      clampOffsets();
    }
    invalidate();
  }

  public void resetZoom() {
    stopZoomAndFling();
    zoom = 1;
    offsetX = offsetY = 0;
    invalidate();
  }

  void setOnHoldCompareChangeListener(OnHoldCompareChangeListener listener) {
    holdCompareListener = listener;
  }

  void setOnEyedropperSampleListener(OnEyedropperSampleListener listener) {
    eyedropperListener = listener;
  }

  void setEyedropperActive(boolean active) {
    if (eyedropperActive == active) return;
    eyedropperActive = active;
    if (!active) {
      eyedropperNormX = -1f;
      eyedropperNormY = -1f;
    } else {
      finishHeldOriginal();
    }
    invalidate();
  }

  boolean isEyedropperActive() {
    return eyedropperActive;
  }

  /**
   * Samples a 5×5 neighborhood around the tapped coordinate on the rendered preview bitmap and
   * notifies the WB eyedropper listener. Returns true if the tap landed inside the photo frame.
   */
  private boolean trySampleEyedropper(float touchX, float touchY) {
    if (!eyedropperActive || compare) return false;
    updateFrame();
    if (frame.isEmpty() || !frame.contains(touchX, touchY)) return false;
    Bitmap liveAfter = after != null && !after.isRecycled() ? after : null;
    Bitmap liveBefore = before != null && !before.isRecycled() ? before : null;
    Bitmap target = liveAfter != null ? liveAfter : liveBefore;
    if (target == null || target.getWidth() <= 0 || target.getHeight() <= 0) return false;
    float nx = Math.max(0f, Math.min(1f, (touchX - frame.left) / frame.width()));
    float ny = Math.max(0f, Math.min(1f, (touchY - frame.top) / frame.height()));
    int cx = Math.max(0, Math.min(target.getWidth() - 1, Math.round(nx * (target.getWidth() - 1))));
    int cy = Math.max(0, Math.min(target.getHeight() - 1, Math.round(ny * (target.getHeight() - 1))));
    int x0 = Math.max(0, cx - 2);
    int x1 = Math.min(target.getWidth() - 1, cx + 2);
    int y0 = Math.max(0, cy - 2);
    int y1 = Math.min(target.getHeight() - 1, cy + 2);
    long sr = 0, sg = 0, sb = 0;
    int count = 0;
    for (int py = y0; py <= y1; py++) {
      for (int px = x0; px <= x1; px++) {
        int c = target.getPixel(px, py);
        sr += Color.red(c);
        sg += Color.green(c);
        sb += Color.blue(c);
        count++;
      }
    }
    if (count <= 0) return false;
    int r = (int) Math.round(sr / (double) count);
    int g = (int) Math.round(sg / (double) count);
    int b = (int) Math.round(sb / (double) count);
    eyedropperNormX = nx;
    eyedropperNormY = ny;
    eyedropperSampleColor = Color.rgb(r, g, b);
    if (Haptics.enabled) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    invalidate();
    if (eyedropperListener != null) eyedropperListener.onEyedropperSampled(r, g, b, nx, ny);
    return true;
  }

  static float framePadDp() {
    return FRAME_PAD_DP;
  }

  private float density() {
    return getResources().getDisplayMetrics().density;
  }

  private void zoomAt(
      float requested, float focusX, float focusY, float previousX, float previousY) {
    float next = Math.max(1, Math.min(6, requested));
    float factor = next / zoom;
    offsetX = focusX - getWidth() / 2f - (previousX - getWidth() / 2f - offsetX) * factor;
    offsetY = focusY - getHeight() / 2f - (previousY - getHeight() / 2f - offsetY) * factor;
    zoom = next;
    if (zoom == 1) offsetX = offsetY = 0;
    clampOffsets();
    invalidate();
  }

  private void animateDoubleTapZoom(float focusX, float focusY) {
    stopZoomAndFling();
    final float startZoom = zoom;
    final float startX = offsetX;
    final float startY = offsetY;
    final float targetZoom = zoom > 1.01f ? 1f : 2f;
    final float targetX;
    final float targetY;
    if (targetZoom == 1f) {
      targetX = 0f;
      targetY = 0f;
    } else {
      float factor = targetZoom / Math.max(0.01f, startZoom);
      float rawX = focusX - getWidth() / 2f - (focusX - getWidth() / 2f - startX) * factor;
      float rawY = focusY - getHeight() / 2f - (focusY - getHeight() / 2f - startY) * factor;
      computeClampedOffsets(targetZoom, rawX, rawY, clampedTmp);
      targetX = clampedTmp[0];
      targetY = clampedTmp[1];
    }
    if (!shouldAnimate()) {
      zoom = targetZoom;
      offsetX = targetX;
      offsetY = targetY;
      clampOffsets();
      invalidate();
      return;
    }
    ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
    anim.setDuration(AppMotion.PHOTO_ZOOM_MS);
    anim.setInterpolator(AppMotion.PRECISION_OUT);
    anim.addUpdateListener(
        a -> {
          float t = (float) a.getAnimatedValue();
          zoom = startZoom + (targetZoom - startZoom) * t;
          offsetX = startX + (targetX - startX) * t;
          offsetY = startY + (targetY - startY) * t;
          clampOffsets();
          postInvalidateOnAnimation();
        });
    anim.addListener(
        new AnimatorListenerAdapter() {
          @Override
          public void onAnimationEnd(Animator animation) {
            if (zoomAnim == animation) zoomAnim = null;
          }
        });
    zoomAnim = anim;
    anim.start();
    pingZoomBadge();
  }

  private void pingZoomBadge() {
    if (!shouldAnimate()) return;
    tapHandler.removeCallbacks(hideZoomBadge);
    animateZoomBadge(1f, AppMotion.PHOTO_BADGE_IN_MS);
    tapHandler.postDelayed(hideZoomBadge, AppMotion.PHOTO_BADGE_HOLD_MS);
  }

  private void animateZoomBadge(float target, long durationMs) {
    if (zoomBadgeAnim != null) {
      zoomBadgeAnim.cancel();
      zoomBadgeAnim = null;
    }
    if (!shouldAnimate()) {
      zoomBadgeAlpha = target;
      invalidate();
      return;
    }
    ValueAnimator anim = ValueAnimator.ofFloat(zoomBadgeAlpha, target);
    anim.setDuration(durationMs);
    anim.setInterpolator(target > zoomBadgeAlpha ? AppMotion.PRECISION_OUT : AppMotion.ACCELERATE_OUT);
    anim.addUpdateListener(
        a -> {
          zoomBadgeAlpha = (float) a.getAnimatedValue();
          postInvalidateOnAnimation();
        });
    zoomBadgeAnim = anim;
    anim.start();
  }

  private void animateHoldBadge(boolean visible) {
    if (holdBadgeAnim != null) {
      holdBadgeAnim.cancel();
      holdBadgeAnim = null;
    }
    float target = visible ? 1f : 0f;
    if (!shouldAnimate()) {
      holdBadgeProgress = 0f;
      return;
    }
    ValueAnimator anim = ValueAnimator.ofFloat(holdBadgeProgress, target);
    anim.setDuration(110L);
    anim.setInterpolator(visible ? AppMotion.PRECISION_OUT : AppMotion.ACCELERATE_OUT);
    anim.addUpdateListener(
        a -> {
          holdBadgeProgress = (float) a.getAnimatedValue();
          postInvalidateOnAnimation();
        });
    holdBadgeAnim = anim;
    anim.start();
  }

  private void animateDividerActive(boolean active) {
    if (dividerActiveAnim != null) {
      dividerActiveAnim.cancel();
      dividerActiveAnim = null;
    }
    float target = active ? 1f : 0f;
    if (!shouldAnimate()) {
      dividerActive = target;
      invalidate();
      return;
    }
    ValueAnimator anim = ValueAnimator.ofFloat(dividerActive, target);
    anim.setDuration(AppMotion.SLIDER_ACTIVE_MS);
    anim.setInterpolator(AppMotion.PRECISION_OUT);
    anim.addUpdateListener(
        a -> {
          dividerActive = (float) a.getAnimatedValue();
          postInvalidateOnAnimation();
        });
    dividerActiveAnim = anim;
    anim.start();
  }

  public void images(Bitmap a, Bitmap b) {
    finishHeldOriginal();
    before = a;
    after = b;
    clampOffsets();
    invalidate();
  }

  public void compare(boolean value) {
    boolean changed = compare != value;
    compare = value;
    if (value) finishHeldOriginal();
    if (compareAnim != null) {
      compareAnim.cancel();
      compareAnim = null;
    }
    float target = value ? 1f : 0f;
    if (!changed || !shouldAnimate()) {
      compareAlpha = target;
      invalidate();
      return;
    }
    ValueAnimator anim = ValueAnimator.ofFloat(compareAlpha, target);
    anim.setDuration(AppMotion.PHOTO_COMPARE_MS);
    anim.setInterpolator(value ? AppMotion.PRECISION_OUT : AppMotion.ACCELERATE_OUT);
    anim.addUpdateListener(
        a -> {
          compareAlpha = (float) a.getAnimatedValue();
          postInvalidateOnAnimation();
        });
    compareAnim = anim;
    anim.start();
  }

  @Override
  public void computeScroll() {
    if (scroller.computeScrollOffset()) {
      offsetX = scroller.getCurrX();
      offsetY = scroller.getCurrY();
      clampOffsets();
      postInvalidateOnAnimation();
    }
  }

  @Override
  protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
    super.onSizeChanged(w, h, oldWidth, oldHeight);
    clampOffsets();
  }

  @Override
  protected void onDraw(Canvas c) {
    super.onDraw(c);
    c.drawColor(AppStyle.STAGE_BG);
    Bitmap liveBefore = before != null && !before.isRecycled() ? before : null;
    Bitmap liveAfter = after != null && !after.isRecycled() ? after : null;
    Bitmap image =
        showingOriginal && liveBefore != null
            ? liveBefore
            : liveAfter != null ? liveAfter : liveBefore;
    if (image == null) return;
    updateFrame();
    if (frame.isEmpty()) return;
    float density = density();
    if (image == liveAfter && image.hasAlpha()) {
      paint.setColor(FrameStyle.BACKING_COLOR);
      c.drawRect(frame, paint);
    }
    c.drawBitmap(image, null, frame, bitmapPaint);
    float overlayAlpha = compare ? Math.max(compareAlpha, shouldAnimate() ? 0f : 1f) : compareAlpha;
    if (overlayAlpha > 0.01f && liveBefore != null && liveAfter != null) {
      float x = dividerX();
      c.save();
      c.clipRect(frame.left, frame.top, x, frame.bottom);
      if (overlayAlpha < 0.995f) {
        bitmapPaint.setAlpha(Math.round(255f * overlayAlpha));
        c.drawBitmap(liveBefore, null, frame, bitmapPaint);
        bitmapPaint.setAlpha(255);
      } else {
        c.drawBitmap(liveBefore, null, frame, bitmapPaint);
      }
      c.restore();
      drawCompareOverlay(c, density, overlayAlpha);
    }
    if (holdBadgeProgress > 0.01f && !compare) {
      drawHoldOriginalBadge(c, density, holdBadgeProgress);
    }
    if (eyedropperActive && eyedropperNormX >= 0f && !compare) {
      drawEyedropperReticle(c, density);
    }
    if (zoomBadgeAlpha > 0.01f && shouldAnimate()) {
      drawZoomBadge(c, density, zoomBadgeAlpha);
    }
  }

  private void drawEyedropperReticle(Canvas c, float d) {
    float sx = frame.left + eyedropperNormX * frame.width();
    float sy = frame.top + eyedropperNormY * frame.height();
    float outerR = 16f * d;
    float innerR = 11f * d;
    float armGap = 4.5f * d;
    float armLen = 8.5f * d;

    // Outer dark halo for contrast on bright highlights.
    eyedropperPaint.setStyle(Paint.Style.STROKE);
    eyedropperPaint.setStrokeWidth(3.5f * d);
    eyedropperPaint.setColor(0xb0000000);
    c.drawCircle(sx, sy, outerR, eyedropperPaint);

    // Sampled color ring.
    eyedropperPaint.setStrokeWidth(4.5f * d);
    eyedropperPaint.setColor(eyedropperSampleColor);
    c.drawCircle(sx, sy, (outerR + innerR) * 0.5f, eyedropperPaint);

    // Crisp outer GOLD ring and inner white hairline.
    eyedropperPaint.setStrokeWidth(1.5f * d);
    eyedropperPaint.setColor(AppStyle.GOLD);
    c.drawCircle(sx, sy, outerR, eyedropperPaint);
    eyedropperPaint.setStrokeWidth(1.25f * d);
    eyedropperPaint.setColor(0xeeffffff);
    c.drawCircle(sx, sy, innerR, eyedropperPaint);

    // Center crosshair.
    eyedropperPaint.setStrokeWidth(2.4f * d);
    eyedropperPaint.setColor(0xa0000000);
    c.drawLine(sx - armLen, sy, sx - armGap, sy, eyedropperPaint);
    c.drawLine(sx + armGap, sy, sx + armLen, sy, eyedropperPaint);
    c.drawLine(sx, sy - armLen, sx, sy - armGap, eyedropperPaint);
    c.drawLine(sx, sy + armGap, sx, sy + armLen, eyedropperPaint);

    eyedropperPaint.setStrokeWidth(1.25f * d);
    eyedropperPaint.setColor(Color.WHITE);
    c.drawLine(sx - armLen, sy, sx - armGap, sy, eyedropperPaint);
    c.drawLine(sx + armGap, sy, sx + armLen, sy, eyedropperPaint);
    c.drawLine(sx, sy - armLen, sx, sy - armGap, eyedropperPaint);
    c.drawLine(sx, sy + armGap, sx, sy + armLen, eyedropperPaint);
  }

  private void drawCompareOverlay(Canvas c, float density, float alpha) {
    float x = dividerX();
    float cy = visibleFrame.centerY();
    float knobR =
        (KNOB_RADIUS_DP + (KNOB_ACTIVE_RADIUS_DP - KNOB_RADIUS_DP) * dividerActive) * density;

    paint.setStyle(Paint.Style.FILL);
    paint.setColor(0xddffffff);
    paint.setAlpha(Math.round(0xdd * alpha));
    paint.setStrokeWidth(DIVIDER_STROKE_DP * density);
    c.drawLine(x, visibleFrame.top, x, visibleFrame.bottom, paint);

    if (dividerActive > 0.01f) {
      paint.setColor(AppStyle.GOLD);
      paint.setAlpha(Math.round(255 * 0.32f * dividerActive * alpha));
      c.drawCircle(x, cy, knobR + 3.5f * density * dividerActive, paint);
    }

    paint.setColor(0xddffffff);
    paint.setAlpha(Math.round(0xdd * alpha));
    c.drawCircle(x, cy, knobR, paint);

    paint.setColor(0xff171717);
    paint.setAlpha(Math.round(255 * alpha));
    paint.setTextSize(KNOB_TEXT_DP * density);
    paint.setTextAlign(Paint.Align.CENTER);
    c.drawText("↔", x, cy + KNOB_BASELINE_DP * density, paint);

    label(
        c,
        LABEL_ORIGINAL,
        visibleFrame.left + LABEL_INSET_DP * density,
        visibleFrame.top + LABEL_INSET_DP * density,
        false,
        alpha);
    label(
        c,
        LABEL_DEVELOPED,
        visibleFrame.right - LABEL_INSET_DP * density,
        visibleFrame.top + LABEL_INSET_DP * density,
        true,
        alpha);
  }

  private void drawHoldOriginalBadge(Canvas c, float d, float progress) {
    String text = LABEL_ORIGINAL;
    badgePaint.setStyle(Paint.Style.FILL);
    badgePaint.setTextAlign(Paint.Align.LEFT);
    badgePaint.setTextSize(LABEL_TEXT_DP * d);
    float dotR = 2.5f * d;
    float padL = 8f * d;
    float padR = 9f * d;
    float dotGap = 5.5f * d;
    float boxW = padL + dotR * 2f + dotGap + badgePaint.measureText(text) + padR;
    float boxH = LABEL_HEIGHT_DP * d;
    float x = visibleFrame.left + LABEL_INSET_DP * d;
    float y = visibleFrame.top + LABEL_INSET_DP * d - (1f - progress) * 4f * d;

    badgePaint.setColor(0xcc121216);
    badgePaint.setAlpha(Math.round(0xcc * progress));
    c.drawRoundRect(x, y, x + boxW, y + boxH, 5f * d, 5f * d, badgePaint);

    badgePaint.setColor(AppStyle.GOLD);
    badgePaint.setAlpha(Math.round(255 * progress));
    c.drawCircle(x + padL + dotR, y + boxH * 0.5f, dotR, badgePaint);

    badgePaint.setColor(Color.WHITE);
    badgePaint.setAlpha(Math.round(255 * progress));
    c.drawText(text, x + padL + dotR * 2f + dotGap, y + LABEL_BASELINE_DP * d, badgePaint);
  }

  private void drawZoomBadge(Canvas c, float d, float alpha) {
    String text = String.format(Locale.US, "%.1f×", zoom);
    badgePaint.setTextAlign(Paint.Align.CENTER);
    badgePaint.setTextSize(11f * d);
    float padX = 11f * d;
    float boxW = Math.max(46f * d, badgePaint.measureText(text) + padX * 2f);
    float boxH = 24f * d;
    float cx = visibleFrame.centerX();
    float bottom = visibleFrame.bottom - 10f * d;
    float left = cx - boxW * 0.5f;
    float top = bottom - boxH;
    float radius = boxH * 0.5f;

    badgePaint.setStyle(Paint.Style.FILL);
    badgePaint.setColor(0xc8121216);
    badgePaint.setAlpha(Math.round(0xc8 * alpha));
    c.drawRoundRect(left, top, left + boxW, bottom, radius, radius, badgePaint);

    badgePaint.setStyle(Paint.Style.STROKE);
    badgePaint.setStrokeWidth(Math.max(1f, 0.75f * d));
    badgePaint.setColor(0x28ffffff);
    badgePaint.setAlpha(Math.round(0x28 * alpha));
    c.drawRoundRect(left, top, left + boxW, bottom, radius, radius, badgePaint);

    badgePaint.setStyle(Paint.Style.FILL);
    badgePaint.setColor(Color.WHITE);
    badgePaint.setAlpha(Math.round(255 * alpha));
    Paint.FontMetrics fm = badgePaint.getFontMetrics();
    float textY = top + boxH * 0.5f - (fm.ascent + fm.descent) * 0.5f;
    c.drawText(text, cx, textY, badgePaint);
  }

  private void computeClampedOffsets(float targetZoom, float rawX, float rawY, float[] out) {
    Bitmap image = after != null ? after : before;
    if (image == null || getWidth() == 0 || getHeight() == 0) {
      out[0] = 0f;
      out[1] = 0f;
      return;
    }
    float pad = FRAME_PAD_DP * density();
    float s =
        Math.max(
            0,
            Math.min(
                (getWidth() - pad * 2) / image.getWidth(),
                (getHeight() - pad * 2) / image.getHeight()));
    float w = image.getWidth() * s * targetZoom, h = image.getHeight() * s * targetZoom;
    float limitX = Math.max(0, (w - getWidth()) / 2f);
    float limitY = Math.max(0, (h - getHeight()) / 2f);
    out[0] = Math.max(-limitX, Math.min(limitX, rawX));
    out[1] = Math.max(-limitY, Math.min(limitY, rawY));
  }

  /**
   * Keeps panning inside the image. Called from touch and size changes, never from onDraw, so
   * drawing no longer mutates state.
   */
  private void clampOffsets() {
    computeClampedOffsets(zoom, offsetX, offsetY, clampedTmp);
    offsetX = clampedTmp[0];
    offsetY = clampedTmp[1];
  }

  private void updateFrame() {
    Bitmap image = after != null ? after : before;
    if (image == null) {
      frame.setEmpty();
      visibleFrame.setEmpty();
      return;
    }
    float pad = FRAME_PAD_DP * density();
    float scale =
        Math.max(
            0,
            Math.min(
                (getWidth() - pad * 2) / image.getWidth(),
                (getHeight() - pad * 2) / image.getHeight()));
    float w = image.getWidth() * scale * zoom, h = image.getHeight() * scale * zoom;
    frame.set(
        (getWidth() - w) / 2 + offsetX,
        (getHeight() - h) / 2 + offsetY,
        (getWidth() + w) / 2 + offsetX,
        (getHeight() + h) / 2 + offsetY);
    visibleFrame.set(frame);
    if (!visibleFrame.intersect(0, 0, getWidth(), getHeight())) visibleFrame.setEmpty();
  }

  private float dividerX() {
    return visibleFrame.left + split * visibleFrame.width();
  }

  private void label(Canvas c, String s, float anchorX, float y, boolean alignRight, float alpha) {
    float d = density();
    paint.setStyle(Paint.Style.FILL);
    paint.setTextAlign(Paint.Align.LEFT);
    paint.setTextSize(LABEL_TEXT_DP * d);
    float padX = 9f * d;
    float boxW = Math.max(LABEL_WIDTH_DP * d, paint.measureText(s) + padX * 2f);
    float x = alignRight ? (anchorX - boxW) : anchorX;
    paint.setColor(0xc0101010);
    paint.setAlpha(Math.round(0xc0 * alpha));
    c.drawRoundRect(x, y, x + boxW, y + LABEL_HEIGHT_DP * d, 4 * d, 4 * d, paint);
    paint.setColor(Color.WHITE);
    paint.setAlpha(Math.round(255 * alpha));
    c.drawText(s, x + padX, y + LABEL_BASELINE_DP * d, paint);
  }

  @Override
  @SuppressLint("ClickableViewAccessibility")
  public boolean onTouchEvent(MotionEvent e) {
    int action = e.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN) {
      finishHeldOriginal();
      stopZoomAndFling();
      recycleVelocity();
      velocity = VelocityTracker.obtain();
      velocity.addMovement(e);
      scaleGesture = false;
      dragging = false;
      doubleTapHandled = false;
      downX = lastX = e.getX();
      downY = lastY = e.getY();
      updateFrame();
      dragDivider =
          compare
              && (zoom == 1 || Math.abs(e.getX() - dividerX()) <= DIVIDER_GRAB_DP * density());
      long sinceFirstUp = e.getEventTime() - firstTapUpEventTime;
      float dx = downX - firstTapX, dy = downY - firstTapY;
      boolean isDoubleTap =
          !eyedropperActive
              && awaitingSecondTap
              && sinceFirstUp >= 0
              && sinceFirstUp <= SINGLE_TAP_CONFIRM_MS
              && dx * dx + dy * dy <= (float) doubleTapSlop * doubleTapSlop;
      tapHandler.removeCallbacks(confirmSingleTap);
      awaitingSecondTap = false;
      if (isDoubleTap) {
        pendingSingleTapCanceled = true;
        doubleTapHandled = true;
        animateDoubleTapZoom(downX, downY);
      } else {
        pendingSingleTapCanceled = false;
      }
    } else if (velocity != null) {
      velocity.addMovement(e);
    }
    scale.onTouchEvent(e);
    taps.onTouchEvent(e);
    if (e.getPointerCount() > 1) {
      finishHeldOriginal();
      cancelPendingSingleTapInternal();
      animateDividerActive(false);
      recycleVelocity();
      scaleGesture = true;
      intercept(true);
      return true;
    }
    // Consume the rest of a pinch, so lifting a finger cannot grab the comparison divider.
    if (scaleGesture) {
      if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
        scaleGesture = false;
        intercept(false);
      }
      return true;
    }
    if (action == MotionEvent.ACTION_CANCEL) {
      finishHeldOriginal();
      cancelPendingSingleTapInternal();
      animateDividerActive(false);
      recycleVelocity();
      intercept(false);
      return true;
    }
    if (action == MotionEvent.ACTION_MOVE) {
      if (!dragging && Math.hypot(e.getX() - downX, e.getY() - downY) <= touchSlop) return true;
      finishHeldOriginal();
      cancelPendingSingleTapInternal();
      if (!dragging && dragDivider) animateDividerActive(true);
      dragging = true;
      intercept(true);
      updateFrame();
      if (visibleFrame.isEmpty()) return true;
      if (dragDivider) {
        float rawSplit =
            Math.max(.03f, Math.min(.97f, (e.getX() - visibleFrame.left) / visibleFrame.width()));
        boolean wasSnapped = Math.abs(split - .5f) < .0005f;
        boolean snapNow = Math.abs(rawSplit - .5f) <= .018f;
        float nextSplit = snapNow ? .5f : rawSplit;
        boolean crossedCenter =
            (split < .5f && nextSplit >= .5f) || (split > .5f && nextSplit <= .5f);
        split = nextSplit;
        if (Haptics.enabled && ((snapNow && !wasSnapped) || (!snapNow && crossedCenter))) {
          performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
      } else if (zoom > 1) {
        offsetX += e.getX() - lastX;
        offsetY += e.getY() - lastY;
        clampOffsets();
      }
      lastX = e.getX();
      lastY = e.getY();
      invalidate();
      return true;
    }
    if (action == MotionEvent.ACTION_UP) {
      finishHeldOriginal();
      animateDividerActive(false);
      if (dragging && !dragDivider && zoom > 1f && velocity != null && shouldAnimate()) {
        velocity.computeCurrentVelocity(1000, maxFlingVelocity);
        float vx = velocity.getXVelocity();
        float vy = velocity.getYVelocity();
        if (Math.hypot(vx, vy) >= minFlingVelocity) {
          startFling(vx, vy);
        }
      }
      recycleVelocity();
      intercept(false);
      if (!pendingSingleTapCanceled && !doubleTapHandled && !dragging && !scaleGesture) {
        if (eyedropperActive && trySampleEyedropper(downX, downY)) {
          return true;
        }
        firstTapX = downX;
        firstTapY = downY;
        firstTapUpEventTime = e.getEventTime();
        awaitingSecondTap = true;
        tapHandler.removeCallbacks(confirmSingleTap);
        tapHandler.postDelayed(confirmSingleTap, SINGLE_TAP_CONFIRM_MS);
      }
      return true;
    }
    return true;
  }

  private void startFling(float vx, float vy) {
    Bitmap image = after != null ? after : before;
    if (image == null || getWidth() == 0 || getHeight() == 0) return;
    float pad = FRAME_PAD_DP * density();
    float s =
        Math.max(
            0,
            Math.min(
                (getWidth() - pad * 2) / image.getWidth(),
                (getHeight() - pad * 2) / image.getHeight()));
    float w = image.getWidth() * s * zoom, h = image.getHeight() * s * zoom;
    int limitX = Math.max(0, Math.round((w - getWidth()) / 2f));
    int limitY = Math.max(0, Math.round((h - getHeight()) / 2f));
    if (limitX == 0 && limitY == 0) return;
    scroller.fling(
        Math.round(offsetX),
        Math.round(offsetY),
        Math.round(vx),
        Math.round(vy),
        -limitX,
        limitX,
        -limitY,
        limitY);
    postInvalidateOnAnimation();
  }

  private void intercept(boolean disallow) {
    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(disallow);
  }

  private void finishHeldOriginal() {
    if (!showingOriginal) return;
    showingOriginal = false;
    animateHoldBadge(false);
    invalidate();
    if (holdCompareListener != null) holdCompareListener.onHoldCompareChanged(false);
  }

  @Override
  public boolean performClick() {
    super.performClick();
    return true;
  }
}
