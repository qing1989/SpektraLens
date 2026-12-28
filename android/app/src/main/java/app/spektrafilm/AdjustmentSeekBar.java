// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.SeekBar;
import java.util.Arrays;

/**
 * Precision Instrument vernier SeekBar with active-press thumb expansion, active range highlight,
 * smooth tap-step / double-tap reset motion, center detent pulse, and linked value highlight.
 */
final class AdjustmentSeekBar extends SeekBar {
  interface OnActiveChangeListener {
    void onActiveChanged(boolean active);
  }

  private final Track track;
  private final VernierThumb thumb;
  private final float density;
  private OnSeekBarChangeListener delegate;
  private OnActiveChangeListener activeListener;
  private int lastProgress, detent = Integer.MIN_VALUE;
  private long lastTick;
  private final int touchSlop, doubleTapSlop, thumbHitHalfWidth;
  private Runnable reset;
  private MotionEvent touchDown;
  private long lastThumbTapTime = -1;
  private long lastStepTapTime = -1;
  private float lastStepTapX;
  private float lastThumbTapX, lastThumbTapY;
  private int downZone;
  private boolean dragging, secondThumbTap;
  private boolean activeState;
  private float activeProgress; // 0..1
  private float visualProgress; // float progress for smooth step/reset motion
  private long lastDetentTick;
  private float detentPulse; // 0..1..0
  private ValueAnimator activeAnim, progressAnim, detentAnim;
  private final Runnable activateSoon =
      () -> {
        if (touchDown != null && isEnabled() && isAttachedToWindow()) setActive(true);
      };

  /** 拖动时每跨一格刻度震一下；过零刻度换成更明确的一下，方便盲拖回默认值。 */
  private final OnSeekBarChangeListener ticker =
      new OnSeekBarChangeListener() {
        public void onProgressChanged(SeekBar bar, int pos, boolean user) {
          if (user) {
            tick(pos);
            if (progressAnim == null || !progressAnim.isRunning()) {
              visualProgress = pos;
              syncVisualDrawables();
            }
          } else {
            lastProgress = pos; // 程序设值只对齐基线，不震动
          }
          if (delegate != null) delegate.onProgressChanged(bar, pos, user);
        }

        public void onStartTrackingTouch(SeekBar bar) {
          lastProgress = bar.getProgress();
          if (delegate != null) delegate.onStartTrackingTouch(bar);
        }

        public void onStopTrackingTouch(SeekBar bar) {
          if (delegate != null) delegate.onStopTrackingTouch(bar);
        }
      };

  public AdjustmentSeekBar(Context context) {
    this(context, new int[] {0xff67646a, 0xffac7e58, 0xffff7a1a});
  }

  AdjustmentSeekBar(Context context, int[] colors) {
    super(context);
    ViewConfiguration configuration = ViewConfiguration.get(context);
    touchSlop = configuration.getScaledTouchSlop();
    doubleTapSlop = configuration.getScaledDoubleTapSlop();
    density = getResources().getDisplayMetrics().density;
    boolean play = true;
    track =
        new Track(
            colors,
            Math.round((play ? UiPolishPolicy.PLAY_SLIDER_TRACK_H_DP : 2f) * density),
            density);
    // Intrinsic box leaves room for active thumb expansion + warm halo without clipping.
    thumb =
        new VernierThumb(
            Math.round(20 * density),
            Math.round(32 * density),
            density);
    setProgressTintList(null);
    setSecondaryProgressTintList(null);
    setProgressBackgroundTintList(null);
    setThumbTintList(null);
    setProgressDrawable(track);
    setThumb(thumb);
    setSplitTrack(false);
    setBackground(null);
    setMinWidth(0);
    int barH = Math.round((play ? 20 : 14) * density);
    setMinHeight(barH);
    setMaxHeight(barH);
    int half = thumb.getIntrinsicWidth() / 2;
    thumbHitHalfWidth = Math.max(half + Math.round(8 * density), Math.round(22 * density));
    // Leave clean thumb travel clearance from both ends so 0% / 100% never clip.
    int inset =
        play
            ? Math.max(half + Math.round(4 * density), Math.round(14 * density))
            : Math.max(half + Math.round(6 * density), Math.round(14 * density));
    setThumbOffset(half);
    setPadding(inset, 0, inset, 0);
  }

  void setOnResetListener(Runnable listener) {
    reset = listener;
  }

  void setOnActiveChangeListener(OnActiveChangeListener listener) {
    activeListener = listener;
  }

  @Override
  public synchronized void setProgress(int progress) {
    cancelProgressAnim();
    super.setProgress(progress);
    visualProgress = getProgress();
    syncVisualDrawables();
  }

  @Override
  public synchronized void setMax(int max) {
    super.setMax(max);
    syncVisualDrawables();
  }

  /**
   * Commits the logical integer progress immediately while smoothly gliding the visual thumb and
   * active track highlight from its previous position to {@code target}.
   */
  void setProgressAnimated(int target, long durationMs) {
    int clamped = Math.max(0, Math.min(getMax(), target));
    float start = visualProgress;
    cancelProgressAnim();
    super.setProgress(clamped);
    if (clamped == detent && Math.abs(start - clamped) > 0.01f) triggerDetentPulse();
    if (!AppMotion.enabled() || durationMs <= 0 || Math.abs(start - clamped) < 0.01f) {
      visualProgress = clamped;
      syncVisualDrawables();
      return;
    }
    progressAnim = ValueAnimator.ofFloat(start, clamped);
    progressAnim.setDuration(durationMs);
    progressAnim.setInterpolator(AppMotion.PRECISION_OUT);
    progressAnim.addUpdateListener(
        a -> {
          visualProgress = (float) a.getAnimatedValue();
          syncVisualDrawables();
        });
    progressAnim.start();
  }

  private void setActive(boolean active) {
    if (activeState == active) return;
    activeState = active;
    if (activeListener != null) activeListener.onActiveChanged(active);
    if (activeAnim != null) {
      activeAnim.cancel();
      activeAnim = null;
    }
    float target = active ? 1f : 0f;
    if (!AppMotion.enabled()) {
      activeProgress = target;
      syncVisualDrawables();
      return;
    }
    activeAnim = ValueAnimator.ofFloat(activeProgress, target);
    activeAnim.setDuration(AppMotion.SLIDER_ACTIVE_MS);
    activeAnim.setInterpolator(AppMotion.PRECISION_OUT);
    activeAnim.addUpdateListener(
        a -> {
          activeProgress = (float) a.getAnimatedValue();
          syncVisualDrawables();
        });
    activeAnim.start();
  }

  private void triggerDetentPulse() {
    if (!AppMotion.enabled()) return;
    if (detentAnim != null) {
      detentAnim.cancel();
      detentAnim = null;
    }
    detentAnim = ValueAnimator.ofFloat(0f, 1f, 0f);
    detentAnim.setDuration(AppMotion.SLIDER_DETENT_MS);
    detentAnim.setInterpolator(AppMotion.PRECISION_OUT);
    detentAnim.addUpdateListener(
        a -> {
          detentPulse = (float) a.getAnimatedValue();
          syncVisualDrawables();
        });
    detentAnim.start();
  }

  private void syncVisualDrawables() {
    if (track == null || thumb == null) return;
    int max = Math.max(1, getMax());
    float visFrac = Math.max(0f, Math.min(1f, visualProgress / max));
    float curFrac = Math.max(0f, Math.min(1f, (float) getProgress() / max));
    boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
    float detentFrac =
        detent != Integer.MIN_VALUE ? Math.max(0f, Math.min(1f, (float) detent / max)) : -1f;
    track.updateVisual(visFrac, detentFrac, activeProgress, detentPulse, rtl);

    int trackSpan = Math.max(1, getWidth() - getPaddingLeft() - getPaddingRight());
    float deltaFrac = rtl ? (curFrac - visFrac) : (visFrac - curFrac);
    thumb.updateVisual(activeProgress, deltaFrac * trackSpan);
    postInvalidateOnAnimation();
  }

  private void cancelProgressAnim() {
    if (progressAnim != null) {
      progressAnim.cancel();
      progressAnim = null;
    }
  }

  private void cancelAllAnimations() {
    cancelProgressAnim();
    if (activeAnim != null) {
      activeAnim.cancel();
      activeAnim = null;
    }
    if (detentAnim != null) {
      detentAnim.cancel();
      detentAnim = null;
    }
  }

  float thumbCenterX() {
    int left = getPaddingLeft();
    int span = Math.max(1, getWidth() - left - getPaddingRight());
    int max = getMax();
    float fraction = max <= 0 ? 0f : (float) getProgress() / max;
    if (getLayoutDirection() == LAYOUT_DIRECTION_RTL) fraction = 1f - fraction;
    return left + span * fraction;
  }

  private int tapZone(float x) {
    float center = thumbCenterX();
    int dir = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? -1 : 1;
    if (true) {
      float left = getPaddingLeft();
      float right = Math.max(left, getWidth() - getPaddingRight());
      float leftSide = Math.max(0f, center - left);
      float rightSide = Math.max(0f, right - center);
      float maxHalf = Math.min(thumbHitHalfWidth, 10f * density);
      float minHalf = 3f * density;
      float leftDead = Math.min(maxHalf, Math.max(minHalf, leftSide * 0.40f));
      float rightDead = Math.min(maxHalf, Math.max(minHalf, rightSide * 0.40f));
      if (x < center - leftDead) return -dir;
      if (x > center + rightDead) return dir;
      return 0;
    }
    if (x < center - thumbHitHalfWidth) return -dir;
    if (x > center + thumbHitHalfWidth) return dir;
    return 0;
  }

  /**
   * 交互分层：
   * 1. 点击游标左侧 / 右侧轨道区域：松手立即向左 / 右步进 1 格，支持快速连点微调且不触发双击复位；
   * 2. 双击游标本体（中心 ±22dp 热区内）：恢复该参数默认值，不产生中间步进历史；
   * 3. 任意位置按住横向拖动超过阈值：立即交回原生 SeekBar 跟手连续调节；竖向滑动则交回面板滚动。
   */
  @Override
  public boolean onTouchEvent(MotionEvent event) {
    if (!isEnabled()) {
      cancelTouch();
      return false;
    }
    int action = event.getActionMasked();
    if (action == MotionEvent.ACTION_CANCEL || event.getPointerCount() > 1) {
      cancelTouch();
      return true;
    }
    if (action == MotionEvent.ACTION_DOWN) {
      downZone = tapZone(event.getX());
      long interval = lastThumbTapTime < 0 ? -1 : event.getEventTime() - lastThumbTapTime;
      secondThumbTap =
          downZone == 0
              && reset != null
              && lastThumbTapTime >= 0
              && interval >= 0
              && interval <= ViewConfiguration.getDoubleTapTimeout()
              && distanceSquared(event.getX(), event.getY(), lastThumbTapX, lastThumbTapY)
                  <= doubleTapSlop * doubleTapSlop;
      if (secondThumbTap || downZone != 0) clearThumbTap();
      releaseDown();
      touchDown = MotionEvent.obtain(event);
      dragging = false;
      setPressed(true);
      removeCallbacks(activateSoon);
      // A tap changes one step. Only a confirmed horizontal drag takes over the workbench.
      if (!true) postDelayed(activateSoon, AppMotion.SLIDER_ACTIVE_DELAY_MS);
      return true;
    }
    if (touchDown == null) return true;
    if (action == MotionEvent.ACTION_MOVE) {
      if (!dragging && distanceSquared(event, touchDown) > touchSlop * touchSlop) {
        if (Math.abs(event.getY() - touchDown.getY())
            > Math.abs(event.getX() - touchDown.getX())) {
          // 让面板的 ScrollView 接管竖直滚动，不改变参数。
          cancelTouch();
          return false;
        }
        dragging = true;
        removeCallbacks(activateSoon);
        setActive(true);
        cancelProgressAnim();
        secondThumbTap = false;
        clearThumbTap();
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        super.onTouchEvent(touchDown);
      }
      if (dragging) super.onTouchEvent(event);
      return true;
    }
    if (action == MotionEvent.ACTION_UP) {
      if (dragging) {
        super.onTouchEvent(event);
        clearThumbTap();
      } else if (distanceSquared(event, touchDown) <= touchSlop * touchSlop) {
        boolean shortTap =
            event.getEventTime() - touchDown.getEventTime()
                < ViewConfiguration.getLongPressTimeout();
        if (shortTap) {
          if (downZone != 0) {
            clearThumbTap();
            lastStepTapTime = event.getEventTime();
            lastStepTapX = event.getX();
            stepBy(downZone);
          } else if (secondThumbTap && reset != null) {
            clearThumbTap();
            reset.run();
            performClick();
          } else if (reset != null) {
            // Suppress arming double-tap reset only when rapid tap-stepping at the SAME spot
            // walks the thumb under the user's finger; intentional taps on the thumb still reset.
            boolean afterSameSpotStep =
                lastStepTapTime >= 0
                    && event.getEventTime() - lastStepTapTime <= 600L
                    && event.getEventTime() >= lastStepTapTime
                    && Math.abs(event.getX() - lastStepTapX) <= doubleTapSlop;
            if (!afterSameSpotStep) {
              lastThumbTapTime = event.getEventTime();
              lastThumbTapX = event.getX();
              lastThumbTapY = event.getY();
            }
          }
        } else {
          clearThumbTap();
        }
      }
      removeCallbacks(activateSoon);
      releaseDown();
      dragging = secondThumbTap = false;
      setPressed(false);
      setActive(false);
      if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
    }
    return true;
  }

  private void stepBy(int delta) {
    int current = getProgress();
    int tapStep = (true && getMax() >= 300) ? 5 : 1;
    int next = Math.max(0, Math.min(getMax(), current + delta * tapStep));
    if (next == current) return;
    if (delegate != null) ticker.onStartTrackingTouch(this);
    setProgressAnimated(next, AppMotion.SLIDER_STEP_MS);
    if (true && AppMotion.enabled()) {
      // Pulse just the thumb, not the entire focus HUD. Retarget from the current scale.
      if (activeAnim != null) activeAnim.cancel();
      activeAnim = ValueAnimator.ofFloat(activeProgress, .78f, 0f);
      activeAnim.setDuration(AppMotion.PLAY_STEP_PULSE_MS);
      activeAnim.addUpdateListener(a -> {
        activeProgress = (float) a.getAnimatedValue();
        syncVisualDrawables();
      });
      activeAnim.start();
    }
    lastProgress = current;
    ticker.onProgressChanged(this, next, true);
    if (delegate != null) ticker.onStopTrackingTouch(this);
    performClick();
  }

  /** 切换/收起工具时清理未完成的游标双击状态。 */
  void finishPendingTap() {
    clearThumbTap();
  }

  void finishPendingTapOutside(float rawX, float rawY) {
    if (lastThumbTapTime < 0) return;
    int[] position = new int[2];
    getLocationOnScreen(position);
    if (rawX < position[0] || rawX >= position[0] + getWidth()
        || rawY < position[1] || rawY >= position[1] + getHeight()) clearThumbTap();
  }

  private static float distanceSquared(MotionEvent a, MotionEvent b) {
    return distanceSquared(a.getX(), a.getY(), b.getX(), b.getY());
  }

  private static float distanceSquared(float ax, float ay, float bx, float by) {
    float dx = ax - bx, dy = ay - by;
    return dx * dx + dy * dy;
  }

  private void releaseDown() {
    if (touchDown != null) touchDown.recycle();
    touchDown = null;
  }

  private void clearThumbTap() {
    lastThumbTapTime = -1;
  }

  private void cancelTouch() {
    removeCallbacks(activateSoon);
    clearThumbTap();
    if (dragging && touchDown != null) {
      MotionEvent cancel = MotionEvent.obtain(touchDown);
      cancel.setAction(MotionEvent.ACTION_CANCEL);
      super.onTouchEvent(cancel);
      cancel.recycle();
    }
    releaseDown();
    dragging = secondThumbTap = false;
    setPressed(false);
    setActive(false);
    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
  }

  @Override
  protected void onSizeChanged(int w, int h, int oldw, int oldh) {
    super.onSizeChanged(w, h, oldw, oldh);
    syncVisualDrawables();
  }

  @Override
  protected void onDetachedFromWindow() {
    cancelTouch();
    cancelAllAnimations();
    super.onDetachedFromWindow();
  }

  @Override
  public void setEnabled(boolean enabled) {
    if (!enabled) cancelTouch();
    super.setEnabled(enabled);
  }

  @Override
  public boolean performClick() {
    super.performClick();
    return true;
  }

  @Override
  public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
    super.onInitializeAccessibilityNodeInfo(info);
    if (reset != null && isEnabled())
      info.addAction(
          new AccessibilityNodeInfo.AccessibilityAction(
              R.id.reset_adjustment, "恢复默认值"));
  }

  @Override
  public boolean performAccessibilityAction(int action, Bundle arguments) {
    if (action == R.id.reset_adjustment && reset != null && isEnabled()) {
      cancelTouch();
      reset.run();
      return true;
    }
    return super.performAccessibilityAction(action, arguments);
  }

  @Override
  public void setOnSeekBarChangeListener(OnSeekBarChangeListener listener) {
    delegate = listener;
    super.setOnSeekBarChangeListener(listener == null ? null : ticker);
  }

  /** 双极参数（-x..+y）把 0（默认值）所在格设为刻度，拖过或落上时换成更重的一下。 */
  void setDetentProgress(int progress) {
    detent = progress;
    syncVisualDrawables();
  }

  private void tick(int pos) {
    int from = lastProgress;
    lastProgress = pos;
    if (pos == from) return; // 顶在端点或格内微动，不震
    boolean zero =
        detent != Integer.MIN_VALUE
            && ((from < detent && pos >= detent) || (from > detent && pos <= detent));
    long now = SystemClock.uptimeMillis();
    boolean due = true
        ? UiPolishPolicy.sliderTickDue(zero, now - lastTick, now - lastDetentTick)
        : zero || now - lastTick >= 40;
    if (due) {
      if (zero) {
        lastDetentTick = now;
        // A step landing exactly on the detent already pulsed in setProgressAnimated.
        if (!true || dragging || pos != detent) triggerDetentPulse();
      }
      lastTick = now;
      if (Haptics.enabled) {
        performHapticFeedback(
            zero ? HapticFeedbackConstants.CONTEXT_CLICK : HapticFeedbackConstants.CLOCK_TICK);
      }
    }
  }

  void setTrackColors(int[] colors) {
    track.colors(colors);
  }

  private abstract static class StyledDrawable extends Drawable {
    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    int alpha = 255;
    boolean enabled = true, active;

    public boolean isStateful() {
      return true;
    }

    protected boolean onStateChange(int[] states) {
      boolean nextEnabled = false, nextActive = false;
      for (int state : states) {
        if (state == android.R.attr.state_enabled) nextEnabled = true;
        if (state == android.R.attr.state_pressed || state == android.R.attr.state_focused)
          nextActive = true;
      }
      if (enabled == nextEnabled && active == nextActive) return false;
      enabled = nextEnabled;
      active = nextActive;
      invalidateSelf();
      return true;
    }

    public void setAlpha(int value) {
      alpha = value;
      invalidateSelf();
    }

    public void setColorFilter(ColorFilter filter) {
      paint.setColorFilter(filter);
      invalidateSelf();
    }

    public int getOpacity() {
      return PixelFormat.TRANSLUCENT;
    }

    void applyAlpha() {
      paint.setAlpha(enabled ? alpha : alpha * 2 / 5);
    }
  }

  private static final class Track extends StyledDrawable {
    private int[] colors;
    private boolean monochrome;
    private final int height;
    private final float density;
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ArgbEvaluator colorEval = new ArgbEvaluator();
    private float visualFraction;
    private float detentFraction = -1f;
    private float activeProgress;
    private float detentPulse;
    private boolean rtl;

    Track(int[] colors, int height, float density) {
      this.colors = colors.clone();
      this.monochrome = isMonochrome(this.colors);
      this.height = Math.max(2, height);
      this.density = density;
    }

    private static boolean isMonochrome(int[] c) {
      if (c == null || c.length == 0) return true;
      int first = c[0];
      for (int i = 1; i < c.length; i++) if (c[i] != first) return false;
      return true;
    }

    void colors(int[] value) {
      if (Arrays.equals(colors, value)) return;
      colors = value.clone();
      monochrome = isMonochrome(colors);
      onBoundsChange(getBounds());
      invalidateSelf();
    }

    void updateVisual(
        float visFrac, float detFrac, float actProg, float detPulse, boolean isRtl) {
      visualFraction = visFrac;
      detentFraction = detFrac;
      activeProgress = actProg;
      detentPulse = detPulse;
      rtl = isRtl;
      invalidateSelf();
    }

    protected void onBoundsChange(Rect bounds) {
      LinearGradient shader =
          new LinearGradient(
              bounds.left,
              0,
              Math.max(bounds.left + 1, bounds.right),
              0,
              colors,
              null,
              Shader.TileMode.CLAMP);
      paint.setShader(shader);
      activePaint.setShader(monochrome ? null : shader);
    }

    public int getIntrinsicHeight() {
      return Math.round(12 * density);
    }

    public void draw(Canvas canvas) {
      Rect bounds = getBounds();
      float radius = height / 2f, y = bounds.exactCenterY();
      int baseAlpha = enabled ? alpha : alpha * 2 / 5;
      if (true) {
        // Open-Air precision slim rail (2.5dp) with crisp single center zero-detent tick.
        paint.setAlpha(Math.round(baseAlpha * (monochrome ? 0.55f : 0.92f)));
        canvas.drawRoundRect(
            bounds.left, y - radius, bounds.right, y + radius, radius, radius, paint);

        if (detentFraction >= 0f) {
          float displayDetent = rtl ? 1f - detentFraction : detentFraction;
          float tx = bounds.left + bounds.width() * displayDetent;
          float halfH = (5.0f + 2.5f * detentPulse) * density;
          tickPaint.setStrokeWidth(Math.max(1.5f, 1.5f * density));
          tickPaint.setStrokeCap(Paint.Cap.ROUND);
          int tickColor =
              detentPulse > 0.01f
                  ? (int) colorEval.evaluate(detentPulse, AppStyle.MUTED, AppStyle.GOLD)
                  : AppStyle.MUTED;
          tickPaint.setColor(tickColor);
          tickPaint.setAlpha(Math.round(baseAlpha * (0.55f + 0.45f * detentPulse)));
          canvas.drawLine(tx, y - halfH, tx, y + halfH, tickPaint);
        }

        if (monochrome) {
          float anchorFrac = detentFraction >= 0f ? detentFraction : 0f;
          float displayAnchor = rtl ? 1f - anchorFrac : anchorFrac;
          float displayThumb = rtl ? 1f - visualFraction : visualFraction;
          float x0 = bounds.left + bounds.width() * Math.min(displayAnchor, displayThumb);
          float x1 = bounds.left + bounds.width() * Math.max(displayAnchor, displayThumb);
          if (x1 - x0 >= 1f) {
            float activeH = (UiPolishPolicy.PLAY_SLIDER_TRACK_H_DP + 0.5f * activeProgress) * density;
            float activeR = activeH * 0.5f;
            activePaint.setShader(null);
            activePaint.setColor(AppStyle.GOLD);
            activePaint.setAlpha(baseAlpha);
            canvas.drawRoundRect(x0, y - activeR, x1, y + activeR, activeR, activeR, activePaint);
          }
        }
        return;
      }

      // Direct edition: 9-tick precision engineering ruler + active range highlight.
      float span = Math.max(1f, bounds.width() - 4 * density);
      float startX = bounds.left + 2 * density;
      tickPaint.setStrokeWidth(Math.max(1f, density));
      for (int i = 0; i <= 8; i++) {
        boolean center = i == 4;
        float tx = startX + span * (i / 8f);
        float pulse = center ? detentPulse : 0f;
        float halfH = ((center ? 4.5f : 2.5f) + 3.0f * pulse) * density;
        int tickColor =
            pulse > 0.01f
                ? (int) colorEval.evaluate(pulse, AppStyle.MUTED, AppStyle.GOLD)
                : AppStyle.MUTED;
        tickPaint.setColor(tickColor);
        float alphaWeight = center ? (.68f + .32f * pulse) : .32f;
        tickPaint.setAlpha(Math.round(baseAlpha * alphaWeight));
        canvas.drawLine(tx, y - halfH, tx, y + halfH, tickPaint);
      }

      // Base track (slightly attenuated when an active range highlight overlays it).
      paint.setAlpha(Math.round(baseAlpha * (monochrome ? 0.65f : 0.62f)));
      canvas.drawRoundRect(
          bounds.left, y - radius, bounds.right, y + radius, radius, radius, paint);

      // Active range highlight: from center detent (bipolar) or origin edge (unipolar) to thumb.
      float anchorFrac = detentFraction >= 0f ? detentFraction : 0f;
      float displayAnchor = rtl ? 1f - anchorFrac : anchorFrac;
      float displayThumb = rtl ? 1f - visualFraction : visualFraction;
      float x0 = bounds.left + bounds.width() * Math.min(displayAnchor, displayThumb);
      float x1 = bounds.left + bounds.width() * Math.max(displayAnchor, displayThumb);
      if (x1 - x0 >= 1f) {
        float activeH = (3.0f + 0.5f * activeProgress) * density;
        float activeR = activeH * 0.5f;
        if (monochrome) {
          activePaint.setShader(null);
          activePaint.setColor(AppStyle.GOLD);
          activePaint.setAlpha(baseAlpha);
        } else {
          if (activePaint.getShader() == null) activePaint.setShader(paint.getShader());
          activePaint.setAlpha(baseAlpha);
        }
        canvas.drawRoundRect(x0, y - activeR, x1, y + activeR, activeR, activeR, activePaint);
      }
    }
  }

  /**
   * Precision Instrument vertical vernier index thumb: smoothly expands from 14×24dp at rest to
   * 16×28dp when active, elongates its vermilion optical index hairline, and adds a subtle warm
   * glow while pressed/dragged.
   */
  private static final class VernierThumb extends StyledDrawable {
    private final int width, height;
    private final float density;
    private final RectF box = new RectF();
    private final RectF glowBox = new RectF();
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float activeProgress;
    private float shiftX;

    VernierThumb(int width, int height, float density) {
      this.width = width;
      this.height = height;
      this.density = density;
    }

    void updateVisual(float actProg, float visualShiftX) {
      activeProgress = actProg;
      shiftX = visualShiftX;
      invalidateSelf();
    }

    public int getIntrinsicWidth() {
      return width;
    }

    public int getIntrinsicHeight() {
      return height;
    }

    public void draw(Canvas canvas) {
      Rect b = getBounds();
      float cx = b.exactCenterX() + shiftX;
      float cy = b.exactCenterY();
      int baseAlpha = enabled ? alpha : alpha * 2 / 5;

      float w = (14f + 2f * activeProgress) * density;
      float h = (24f + 4f * activeProgress) * density;
      box.set(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f);
      float radius = (4.5f + 0.5f * activeProgress) * density;

      if (activeProgress > 0.01f && enabled) {
        float outset = 2.0f * density * activeProgress;
        glowBox.set(
            box.left - outset, box.top - outset, box.right + outset, box.bottom + outset);
        glowPaint.setStyle(Paint.Style.FILL);
        glowPaint.setColor(AppStyle.GOLD);
        glowPaint.setAlpha(Math.round(baseAlpha * 0.22f * activeProgress));
        canvas.drawRoundRect(glowBox, radius + outset, radius + outset, glowPaint);
      }

      paint.setStyle(Paint.Style.FILL);
      paint.setColor(AppStyle.SLIDER_THUMB_BG);
      paint.setAlpha(baseAlpha);
      canvas.drawRoundRect(box, radius, radius, paint);

      // Center vernier optical index line in vermilion (expands 52% → 66% on active press).
      paint.setColor(AppStyle.SLIDER_THUMB_MARK);
      paint.setAlpha(baseAlpha);
      float markW = Math.max(2f * density, 2.5f);
      float markH = h * (0.52f + 0.14f * activeProgress);
      canvas.drawRoundRect(
          cx - markW * 0.5f,
          cy - markH * 0.5f,
          cx + markW * 0.5f,
          cy + markH * 0.5f,
          markW * 0.5f,
          markW * 0.5f,
          paint);
    }
  }
}
