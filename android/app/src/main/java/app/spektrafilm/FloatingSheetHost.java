// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;

/**
 * Unified floating bottom-sheet host providing synchronized scrim fade, opaque precision slide-in
 * (avoiding OEM dialog alpha artifacts), scroll-aware drag-to-dismiss with top grip bar, rubberband
 * overdrag resistance, smooth card height morphing, and lock-state bounce-back.
 */
final class FloatingSheetHost extends FrameLayout {
  private static final float GRIP_REST_DP = 32f;
  private static final float GRIP_DRAG_DP = 40f;
  private static final float GRIP_HEIGHT_DP = 3.5f;
  private static final float OVERDRAG_RESISTANCE = 0.18f;
  private static final float LOCKED_RESISTANCE = 0.15f;
  private static final float OVERDRAG_MAX_DP = 14f;
  private static final float LOCKED_MAX_DP = 28f;
  private static final float DISMISS_VELOCITY_DP_S = 740f;

  private final Dialog dialog;
  private final Runnable finishDismiss;
  private final View scrim;
  private final FrameLayout cardSlot;
  private final View card;
  private final View gripPill;
  private final int touchSlop;
  private final float density;
  private final int edgeMarginPx;

  private boolean dismissible = true;
  private boolean dragEnabled = true;
  private boolean dismissing;
  private boolean entered;
  private boolean dragging;
  private boolean tracking;
  private boolean startedInGrip;
  private int requestedWidth = LayoutParams.MATCH_PARENT;
  private int requestedHeight = LayoutParams.WRAP_CONTENT;
  private float downX, downY, dragOffset;
  private VelocityTracker velocity;
  private ValueAnimator sheetAnim;
  private ValueAnimator gripAnim;
  private ValueAnimator sizeAnim;
  private float gripExpansion; // 0..1
  private final Rect safeInsets = new Rect();
  private final int[] tmpLoc = new int[2];

  private FloatingSheetHost(Dialog dialog, View card, boolean showGrip, Runnable finishDismiss) {
    super(dialog.getContext());
    this.dialog = dialog;
    this.finishDismiss = finishDismiss;
    this.card = card;
    this.density = getResources().getDisplayMetrics().density;
    this.touchSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
    this.edgeMarginPx = dp(FoldableUi.FLOATING_SHEET_MARGIN_DP);

    setClipChildren(false);
    setClipToPadding(false);

    // Full-screen synchronized scrim (replaces abrupt system FLAG_DIM_BEHIND pop-in).
    scrim = new View(getContext());
    scrim.setBackgroundColor(Color.BLACK);
    scrim.setAlpha(0f);
    scrim.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    scrim.setOnClickListener(
        v -> {
          if (dismissible) dismissAnimated();
          else playLockedNudge();
        });
    addView(scrim, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

    cardSlot = new FrameLayout(getContext());
    cardSlot.setClipChildren(false);
    cardSlot.setClipToPadding(false);
    cardSlot.addView(
        card, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

    if (showGrip) {
      gripPill = new View(getContext());
      gripPill.setTag("sheet.grip");
      gripPill.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
      GradientDrawable pillBg = new GradientDrawable();
      pillBg.setShape(GradientDrawable.RECTANGLE);
      pillBg.setCornerRadius(dpf(GRIP_HEIGHT_DP * 0.5f));
      pillBg.setColor(AppStyle.GRIP);
      gripPill.setBackground(pillBg);
      gripPill.setAlpha(0.65f);
      // Float above elevated surface cards (AppStyle.surface(..., true)) without casting a shadow.
      gripPill.setOutlineProvider(null);
      gripPill.setTranslationZ(dpf(24f));
      FrameLayout.LayoutParams pillLp =
          new FrameLayout.LayoutParams(
              Math.round(dpf(GRIP_REST_DP)),
              Math.round(dpf(GRIP_HEIGHT_DP)),
              Gravity.TOP | Gravity.CENTER_HORIZONTAL);
      pillLp.topMargin = dp(7);
      cardSlot.addView(gripPill, pillLp);
    } else {
      gripPill = null;
    }

    LayoutParams slotLp =
        new LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    slotLp.leftMargin = edgeMarginPx;
    slotLp.rightMargin = edgeMarginPx;
    slotLp.topMargin = edgeMarginPx;
    slotLp.bottomMargin = edgeMarginPx;
    addView(cardSlot, slotLp);

    setOnApplyWindowInsetsListener(
        (v, insets) -> {
          updateSafeInsets(insets);
          return insets;
        });
    if (Build.VERSION.SDK_INT >= 30) {
      setWindowInsetsAnimationCallback(
          new android.view.WindowInsetsAnimation.Callback(
              android.view.WindowInsetsAnimation.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
            @Override
            public WindowInsets onProgress(
                WindowInsets insets,
                java.util.List<android.view.WindowInsetsAnimation> runningAnimations) {
              updateSafeInsets(insets);
              return insets;
            }
          });
    }
  }

  private void updateSafeInsets(WindowInsets insets) {
    if (Build.VERSION.SDK_INT >= 30) {
      android.graphics.Insets sys =
          insets.getInsets(
              WindowInsets.Type.systemBars()
                  | WindowInsets.Type.displayCutout()
                  | WindowInsets.Type.ime());
      safeInsets.set(sys.left, sys.top, sys.right, sys.bottom);
    } else {
      safeInsets.set(
          insets.getSystemWindowInsetLeft(),
          insets.getSystemWindowInsetTop(),
          insets.getSystemWindowInsetRight(),
          insets.getSystemWindowInsetBottom());
    }
    applyMargins();
  }

  static FloatingSheetHost wrap(
      Dialog dialog, View card, boolean showGrip, Runnable finishDismiss) {
    return new FloatingSheetHost(dialog, card, showGrip, finishDismiss);
  }

  void setDismissible(boolean allowed) {
    this.dismissible = allowed;
  }

  void setDragEnabled(boolean enabled) {
    this.dragEnabled = enabled;
  }

  boolean isDismissing() {
    return dismissing;
  }

  /** Configures a full-screen transparent dialog window with custom synchronized scrim. */
  void configureWindow(Window window) {
    if (window == null) return;
    window.setWindowAnimations(0);
    window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
    window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
    window.setLayout(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
    window.setGravity(Gravity.FILL);
    WindowManager.LayoutParams lp = window.getAttributes();
    if (lp != null) {
      lp.alpha = 1f;
      lp.y = 0;
      window.setAttributes(lp);
    }
    FoldableUi.stabilizeSheetWindow(window, this);
    requestApplyInsets();
  }

  /** Updates the floating card width and height immediately (e.g. initial show or window resize). */
  void setCardSize(int widthPx, int heightPx) {
    cancelSizeAnim();
    requestedWidth = widthPx;
    requestedHeight = heightPx;
    applyCardSize(widthPx, heightPx);
  }

  /** Smoothly morphs the floating card height when content sections expand/collapse. */
  void animateCardSize(int widthPx, int heightPx) {
    requestedWidth = widthPx;
    requestedHeight = heightPx;
    int currentH = cardSlot.getHeight();
    if (!entered
        || !AppMotion.enabled()
        || currentH <= 0
        || heightPx <= 0
        || Math.abs(currentH - heightPx) < dp(2)) {
      setCardSize(widthPx, heightPx);
      return;
    }
    cancelSizeAnim();
    final int startH = currentH;
    final int targetH = heightPx;
    ValueAnimator anim = ValueAnimator.ofInt(startH, targetH);
    anim.setDuration(AppMotion.SHEET_MORPH_MS);
    anim.setInterpolator(AppMotion.PRECISION_OUT);
    anim.addUpdateListener(a -> applyCardSize(widthPx, (int) a.getAnimatedValue()));
    anim.addListener(
        new AnimatorListenerAdapter() {
          @Override
          public void onAnimationEnd(Animator animation) {
            if (sizeAnim == animation) sizeAnim = null;
          }
        });
    sizeAnim = anim;
    anim.start();
  }

  private void applyCardSize(int widthPx, int heightPx) {
    LayoutParams slotLp = (LayoutParams) cardSlot.getLayoutParams();
    int maxW = getWidth() > 0 ? Math.max(dp(200), getWidth() - slotLp.leftMargin - slotLp.rightMargin) : widthPx;
    int clampedW = widthPx > 0 ? Math.min(widthPx, maxW) : widthPx;
    int maxH = getHeight() > 0 ? Math.max(dp(200), getHeight() - slotLp.topMargin - slotLp.bottomMargin) : heightPx;
    int clampedH = heightPx > 0 ? Math.min(heightPx, maxH) : heightPx;
    if (slotLp.width != clampedW || slotLp.height != clampedH) {
      slotLp.width = clampedW;
      slotLp.height = clampedH;
      cardSlot.setLayoutParams(slotLp);
    }
    ViewGroup.LayoutParams cardLp = card.getLayoutParams();
    int desiredCardH =
        clampedH == LayoutParams.WRAP_CONTENT
            ? LayoutParams.WRAP_CONTENT
            : LayoutParams.MATCH_PARENT;
    if (cardLp.height != desiredCardH) {
      cardLp.height = desiredCardH;
      card.setLayoutParams(cardLp);
    }
  }

  void applyDefaultSize(Activity activity, int maxWidthDp) {
    int availW = FoldableUi.visibleWindowWidthPx(activity);
    if (availW <= 0) availW = activity.getResources().getDisplayMetrics().widthPixels;
    int width = FoldableUi.floatingSheetWidthPx(activity, availW, maxWidthDp);
    setCardSize(width, LayoutParams.WRAP_CONTENT);
  }

  @Override
  protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
    int parentW = MeasureSpec.getSize(widthMeasureSpec);
    int parentH = MeasureSpec.getSize(heightMeasureSpec);
    LayoutParams slotLp = (LayoutParams) cardSlot.getLayoutParams();
    if (parentW > 0 && requestedWidth > 0) {
      int maxW = Math.max(dp(200), parentW - slotLp.leftMargin - slotLp.rightMargin);
      slotLp.width = Math.min(requestedWidth, maxW);
    }
    if (parentH > 0 && requestedHeight > 0 && sizeAnim == null) {
      int maxH = Math.max(dp(200), parentH - slotLp.topMargin - slotLp.bottomMargin);
      slotLp.height = Math.min(requestedHeight, maxH);
    }
    super.onMeasure(widthMeasureSpec, heightMeasureSpec);
  }

  private void applyMargins() {
    LayoutParams slotLp = (LayoutParams) cardSlot.getLayoutParams();
    int left = edgeMarginPx + safeInsets.left;
    int right = edgeMarginPx + safeInsets.right;
    int bottom = edgeMarginPx + safeInsets.bottom;
    int top = edgeMarginPx + safeInsets.top;
    if (slotLp.leftMargin != left
        || slotLp.rightMargin != right
        || slotLp.bottomMargin != bottom
        || slotLp.topMargin != top) {
      slotLp.setMargins(left, top, right, bottom);
      cardSlot.setLayoutParams(slotLp);
    }
  }

  /** Plays the crisp bottom-sheet entrance once the card is measured. */
  void animateEnter() {
    cancelSheetAnim();
    dismissing = false;
    entered = true;
    cardSlot.setAlpha(1f);
    card.setAlpha(1f);
    if (!AppMotion.enabled()) {
      scrim.setAlpha(AppStyle.DIM_AMOUNT);
      cardSlot.setTranslationY(0f);
      return;
    }
    scrim.setAlpha(0f);
    Runnable runEnter =
        () -> {
          if (dismissing) return;
          float startY = Math.min(Math.max(cardSlot.getHeight() * 0.34f, dpf(56f)), dpf(112f));
          cardSlot.setTranslationY(startY);
          ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
          anim.setDuration(AppMotion.SHEET_ENTER_MS);
          anim.setInterpolator(AppMotion.PRECISION_OUT);
          anim.addUpdateListener(
              a -> {
                float t = (float) a.getAnimatedValue();
                cardSlot.setTranslationY(startY * (1f - t));
                scrim.setAlpha(AppStyle.DIM_AMOUNT * t);
              });
          anim.addListener(
              new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                  if (sheetAnim == animation) sheetAnim = null;
                }
              });
          sheetAnim = anim;
          anim.start();
        };
    if (cardSlot.getHeight() > 0) runEnter.run();
    else {
      cardSlot.setTranslationY(dpf(84f));
      post(runEnter);
    }
  }

  /** Plays exit animation and invokes the dialog's real super.dismiss() when complete. */
  void dismissAnimated() {
    if (dismissing) return;
    dismissing = true;
    cancelSheetAnim();
    cancelSizeAnim();
    Runnable done =
        () -> {
          cancelAnimations();
          if (dialog.isShowing()) {
            try {
              finishDismiss.run();
            } catch (Throwable ignored) {
            }
          }
        };
    Activity hostActivity = FoldableUi.unwrapActivity(getContext());
    boolean activityDying =
        hostActivity != null && (hostActivity.isFinishing() || hostActivity.isDestroyed());
    if (!entered || !AppMotion.enabled() || !isAttachedToWindow() || activityDying) {
      scrim.setAlpha(0f);
      done.run();
      return;
    }
    final float startY = cardSlot.getTranslationY();
    final float startScrim = scrim.getAlpha();
    final float endY =
        Math.max(
            startY + dpf(48f), Math.min(Math.max(cardSlot.getHeight(), dpf(96f)), dpf(240f)));
    ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
    anim.setDuration(AppMotion.SHEET_EXIT_MS);
    anim.setInterpolator(AppMotion.ACCELERATE_OUT);
    anim.addUpdateListener(
        a -> {
          float t = (float) a.getAnimatedValue();
          cardSlot.setTranslationY(startY + (endY - startY) * t);
          scrim.setAlpha(startScrim * (1f - t));
        });
    anim.addListener(
        new AnimatorListenerAdapter() {
          private boolean finished;

          @Override
          public void onAnimationEnd(Animator animation) {
            if (finished) return;
            finished = true;
            if (sheetAnim == animation) sheetAnim = null;
            done.run();
          }
        });
    sheetAnim = anim;
    anim.start();
  }

  void cancelAnimations() {
    cancelSheetAnim();
    cancelSizeAnim();
    if (gripAnim != null) {
      gripAnim.cancel();
      gripAnim = null;
    }
    recycleVelocity();
  }

  private void cancelSheetAnim() {
    if (sheetAnim != null) {
      sheetAnim.cancel();
      sheetAnim = null;
    }
  }

  private void cancelSizeAnim() {
    if (sizeAnim != null) {
      sizeAnim.cancel();
      sizeAnim = null;
    }
  }

  private void playLockedNudge() {
    if (!AppMotion.enabled()) return;
    cancelSheetAnim();
    final float peak = dpf(10f);
    ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
    anim.setDuration(180L);
    anim.setInterpolator(AppMotion.PRECISION_OUT);
    anim.addUpdateListener(
        a -> {
          float t = (float) a.getAnimatedValue();
          float wave = (float) Math.sin(t * Math.PI);
          cardSlot.setTranslationY(peak * wave);
        });
    sheetAnim = anim;
    anim.start();
  }

  private void animateGrip(boolean active) {
    if (gripPill == null) return;
    if (gripAnim != null) gripAnim.cancel();
    float target = active ? 1f : 0f;
    if (!AppMotion.enabled()) {
      setGripExpansion(target);
      return;
    }
    gripAnim = ValueAnimator.ofFloat(gripExpansion, target);
    gripAnim.setDuration(140L);
    gripAnim.setInterpolator(AppMotion.PRECISION_OUT);
    gripAnim.addUpdateListener(a -> setGripExpansion((float) a.getAnimatedValue()));
    gripAnim.start();
  }

  private void setGripExpansion(float t) {
    gripExpansion = t;
    if (gripPill == null) return;
    ViewGroup.LayoutParams lp = gripPill.getLayoutParams();
    int w = Math.round(dpf(GRIP_REST_DP + (GRIP_DRAG_DP - GRIP_REST_DP) * t));
    if (lp.width != w) {
      lp.width = w;
      gripPill.setLayoutParams(lp);
    }
    gripPill.setAlpha(0.65f + 0.35f * t);
  }

  @Override
  public boolean onInterceptTouchEvent(MotionEvent ev) {
    if (dismissing) return true;
    if (!dragEnabled) return false;
    int action = ev.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN) {
      dragging = false;
      tracking = isInsideView(cardSlot, ev.getRawX(), ev.getRawY());
      if (tracking) {
        downX = ev.getRawX();
        downY = ev.getRawY();
        dragOffset = cardSlot.getTranslationY();
        startedInGrip = isInsideTopHandle(ev.getRawX(), ev.getRawY());
        recycleVelocity();
        velocity = VelocityTracker.obtain();
        velocity.addMovement(ev);
      }
      return false;
    }
    if (!tracking) return false;
    if (action == MotionEvent.ACTION_MOVE) {
      if (velocity != null) velocity.addMovement(ev);
      float dx = ev.getRawX() - downX;
      float dy = ev.getRawY() - downY;
      if (Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx) * 1.15f) {
        if (dy > 0f && (startedInGrip || !canChildScrollUp(card, ev.getRawX(), ev.getRawY()))) {
          dragging = true;
          cancelSheetAnim();
          animateGrip(true);
          downY = ev.getRawY() - dragOffset;
          return true;
        }
        if (dy < 0f && startedInGrip) {
          dragging = true;
          cancelSheetAnim();
          animateGrip(true);
          downY = ev.getRawY();
          return true;
        }
      }
      return false;
    }
    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
      tracking = false;
      recycleVelocity();
    }
    return false;
  }

  @Override
  public boolean onTouchEvent(MotionEvent ev) {
    if (dismissing) return true;
    if (!dragging) return super.onTouchEvent(ev);
    if (velocity != null) velocity.addMovement(ev);
    int action = ev.getActionMasked();
    if (action == MotionEvent.ACTION_MOVE) {
      float rawDy = ev.getRawY() - downY;
      float dy;
      if (rawDy < 0f) {
        dy = Math.max(-dpf(OVERDRAG_MAX_DP), rawDy * OVERDRAG_RESISTANCE);
      } else if (!dismissible) {
        dy = Math.min(dpf(LOCKED_MAX_DP), rawDy * LOCKED_RESISTANCE);
      } else {
        dy = rawDy;
      }
      dragOffset = dy;
      cardSlot.setTranslationY(dy);
      if (dismissible && dy > 0f) {
        float range = Math.max(dpf(180f), cardSlot.getHeight() * 0.85f);
        float progress = Math.max(0f, Math.min(1f, dy / range));
        scrim.setAlpha(AppStyle.DIM_AMOUNT * (1f - progress));
      }
      return true;
    }
    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
      float vy = 0f;
      if (velocity != null) {
        velocity.computeCurrentVelocity(1000);
        vy = velocity.getYVelocity();
      }
      recycleVelocity();
      dragging = false;
      tracking = false;
      animateGrip(false);
      float dismissDist = Math.min(dpf(96f), Math.max(dpf(64f), cardSlot.getHeight() * 0.30f));
      boolean shouldDismiss =
          action == MotionEvent.ACTION_UP
              && dismissible
              && (dragOffset > dismissDist || vy > dpf(DISMISS_VELOCITY_DP_S));
      if (shouldDismiss) {
        dismissAnimated();
      } else {
        settleBack();
      }
      return true;
    }
    return true;
  }

  private void settleBack() {
    cancelSheetAnim();
    final float startY = cardSlot.getTranslationY();
    final float startScrim = scrim.getAlpha();
    if (!AppMotion.enabled()) {
      cardSlot.setTranslationY(0f);
      scrim.setAlpha(AppStyle.DIM_AMOUNT);
      return;
    }
    ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
    anim.setDuration(AppMotion.SHEET_SETTLE_MS);
    anim.setInterpolator(AppMotion.PRECISION_OUT);
    anim.addUpdateListener(
        a -> {
          float t = (float) a.getAnimatedValue();
          cardSlot.setTranslationY(startY * (1f - t));
          scrim.setAlpha(startScrim + (AppStyle.DIM_AMOUNT - startScrim) * t);
        });
    sheetAnim = anim;
    anim.start();
  }

  private void recycleVelocity() {
    if (velocity != null) {
      velocity.recycle();
      velocity = null;
    }
  }

  private boolean isInsideView(View v, float rawX, float rawY) {
    v.getLocationOnScreen(tmpLoc);
    return rawX >= tmpLoc[0]
        && rawX <= tmpLoc[0] + v.getWidth()
        && rawY >= tmpLoc[1]
        && rawY <= tmpLoc[1] + v.getHeight();
  }

  private boolean isInsideTopHandle(float rawX, float rawY) {
    cardSlot.getLocationOnScreen(tmpLoc);
    return rawX >= tmpLoc[0]
        && rawX <= tmpLoc[0] + cardSlot.getWidth()
        && rawY >= tmpLoc[1]
        && rawY <= tmpLoc[1] + dpf(44f);
  }

  private boolean canChildScrollUp(View view, float rawX, float rawY) {
    if (view.getVisibility() != VISIBLE || !isInsideView(view, rawX, rawY)) return false;
    if (view instanceof ViewGroup group) {
      for (int i = group.getChildCount() - 1; i >= 0; i--) {
        if (canChildScrollUp(group.getChildAt(i), rawX, rawY)) return true;
      }
    }
    return view.canScrollVertically(-1);
  }

  private int dp(float value) {
    return Math.round(value * density);
  }

  private float dpf(float value) {
    return value * density;
  }
}
