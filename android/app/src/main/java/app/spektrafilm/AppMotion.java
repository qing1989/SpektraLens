// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

/**
 * Shared Precision Instrument motion tokens and lightweight interaction helpers across all screens,
 * sheets, cards, and controls.
 *
 * <p>Uses a crisp, non-bouncy deceleration curve matching the home dock indicator so every
 * transition starts immediately and settles cleanly without excess oscillation.
 */
final class AppMotion {
  /** Crisp deceleration curve (fast launch, smooth settle, zero bounce). */
  static final Interpolator PRECISION_OUT = new PathInterpolator(0.22f, 1f, 0.36f, 1f);

  /** Clean exit curve for dismissing sheets and popups. */
  static final Interpolator ACCELERATE_OUT = new PathInterpolator(0.4f, 0f, 1f, 1f);

  /** Symmetric ease-in-out curve for centered optical flips (scaleX crossing 0 at midpoint). */
  static final Interpolator SYMMETRIC_IN_OUT = new PathInterpolator(0.45f, 0f, 0.55f, 1f);

  static final long SHEET_ENTER_MS = 220L;
  static final long SHEET_EXIT_MS = 165L;
  static final long SHEET_SETTLE_MS = 180L;
  static final long SHEET_MORPH_MS = 190L;

  static final long DIALOG_ENTER_MS = 180L;
  static final long DIALOG_EXIT_MS = 135L;

  static final long PLAY_TAB_MS = 175L;
  static final long PLAY_PANEL_MS = 205L;
  static final long PLAY_STEP_PULSE_MS = 145L;
  static final long TAB_SLIDE_MS = 210L;
  static final long CONTENT_SWAP_MS = 130L;

  static final long SLIDER_ACTIVE_MS = 140L;
  static final long SLIDER_ACTIVE_DELAY_MS = 40L;
  static final long SLIDER_RESET_MS = 160L;
  static final long SLIDER_STEP_MS = 90L;
  static final long SLIDER_DETENT_MS = 160L;

  static final long PHOTO_ZOOM_MS = 220L;
  static final long PHOTO_BADGE_IN_MS = 120L;
  static final long PHOTO_BADGE_OUT_MS = 180L;
  static final long PHOTO_BADGE_HOLD_MS = 1000L;
  static final long PHOTO_COMPARE_MS = 160L;

  static final long CROP_TRANSFORM_MS = 220L;
  static final long CROP_FLIP_MS = 200L;
  static final long CROP_MORPH_MS = 200L;
  static final long CROP_FOCUS_MS = 140L;
  static final long CROP_GRID_IN_MS = 130L;
  static final long CROP_GRID_OUT_MS = 180L;

  static final long HISTO_WAVE_MS = 105L;
  static final long HISTO_MODE_MS = 180L;
  static final long HISTO_TOGGLE_MS = 180L;
  static final long HISTO_CLIP_MS = 160L;

  static final long CURVE_POINT_MS = 120L;
  static final long CURVE_READOUT_OUT_MS = 140L;
  static final long CURVE_MORPH_MS = 180L;

  static final long CARD_PRESS_DELAY_MS = 40L;
  static final long CARD_PRESS_MS = 95L;
  static final long CARD_RELEASE_MS = 170L;
  static final long SCREEN_ENTER_MS = 210L;
  static final long SCREEN_EXIT_MS = 180L;

  private AppMotion() {}

  static boolean enabled() {
    return ValueAnimator.areAnimatorsEnabled();
  }

  /** Attaches non-intercepting tactile press scale feedback directly onto a card view. */
  static void attachCardPress(View target, float pressedScale) {
    attachCardPress(target, target, pressedScale);
  }

  /**
   * Attaches scroll-safe tactile press scale feedback to {@code visualTarget} driven by touches on
   * {@code trigger}. Uses a short tap-intent delay so scrolling inside ScrollViews never causes
   * micro-shrink flicker, while quick taps and press-and-hold still feel crisp. Always returns
   * {@code false} so click, long-click, and parent scroll interception remain 100% untouched.
   */
  @SuppressLint("ClickableViewAccessibility")
  static void attachCardPress(View trigger, View visualTarget, float pressedScale) {
    if (trigger == null || visualTarget == null) return;
    final float touchSlop = ViewConfiguration.get(trigger.getContext()).getScaledTouchSlop();
    final float[] down = new float[2];
    final boolean[] pressed = {false};
    final boolean[] movedOut = {false};
    final Runnable pressIn =
        () -> {
          if (!visualTarget.isAttachedToWindow() || !trigger.isEnabled() || !enabled()) return;
          pressed[0] = true;
          visualTarget.animate().cancel();
          visualTarget
              .animate()
              .scaleX(pressedScale)
              .scaleY(pressedScale)
              .setDuration(CARD_PRESS_MS)
              .setInterpolator(PRECISION_OUT)
              .start();
        };
    trigger.setOnTouchListener(
        (v, event) -> {
          if (!v.isEnabled() || !enabled()) return false;
          int action = event.getActionMasked();
          if (action == MotionEvent.ACTION_DOWN) {
            down[0] = event.getX();
            down[1] = event.getY();
            pressed[0] = false;
            movedOut[0] = false;
            v.removeCallbacks(pressIn);
            v.postDelayed(pressIn, CARD_PRESS_DELAY_MS);
          } else if (action == MotionEvent.ACTION_MOVE) {
            float dx = event.getX() - down[0];
            float dy = event.getY() - down[1];
            if (dx * dx + dy * dy > touchSlop * touchSlop) {
              movedOut[0] = true;
              v.removeCallbacks(pressIn);
              if (pressed[0]) {
                pressed[0] = false;
                visualTarget.animate().cancel();
                visualTarget
                    .animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(CARD_RELEASE_MS)
                    .setInterpolator(PRECISION_OUT)
                    .start();
              }
            }
          } else if (action == MotionEvent.ACTION_CANCEL) {
            v.removeCallbacks(pressIn);
            if (pressed[0]) {
              pressed[0] = false;
              visualTarget.animate().cancel();
              visualTarget
                  .animate()
                  .scaleX(1f)
                  .scaleY(1f)
                  .setDuration(CARD_RELEASE_MS)
                  .setInterpolator(PRECISION_OUT)
                  .start();
            }
          } else if (action == MotionEvent.ACTION_UP) {
            v.removeCallbacks(pressIn);
            if (pressed[0]) {
              pressed[0] = false;
              visualTarget.animate().cancel();
              visualTarget
                  .animate()
                  .scaleX(1f)
                  .scaleY(1f)
                  .setDuration(CARD_RELEASE_MS)
                  .setInterpolator(PRECISION_OUT)
                  .start();
            } else if (!movedOut[0]) {
              visualTarget.animate().cancel();
              visualTarget
                  .animate()
                  .scaleX(pressedScale)
                  .scaleY(pressedScale)
                  .setDuration(55L)
                  .setInterpolator(PRECISION_OUT)
                  .withEndAction(
                      () -> {
                        if (!visualTarget.isAttachedToWindow()) return;
                        visualTarget
                            .animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(135L)
                            .setInterpolator(PRECISION_OUT)
                            .start();
                      })
                  .start();
            }
          }
          return false;
        });
  }

  /** Plays a restrained 0.97 -> 1.0 optical detent pulse when a card becomes selected. */
  static void pulseCardSelected(View target) {
    if (target == null || !enabled()) return;
    target.animate().cancel();
    target.setScaleX(0.97f);
    target.setScaleY(0.97f);
    target
        .animate()
        .scaleX(1f)
        .scaleY(1f)
        .setDuration(160L)
        .setInterpolator(PRECISION_OUT)
        .start();
  }
}
