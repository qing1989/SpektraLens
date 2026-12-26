// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.Locale;

/**
 * Full-screen Precision Instrument crop page launched from the editor action bar.
 * Top bar strictly centers「裁切」on the 50% screen axis with「取消 / 完成」flanking it;
 * bottom deck combines 90° rotate, horizontal flip, reset, a horizontally scrollable 7-aspect
 * ratio rail, and straighten slider linked to a 9×9 fine optical calibration grid.
 */
@SuppressLint("ViewConstructor")
final class CropPage extends LinearLayout {
  interface Listener {
    void onApply(RectF crop, int turns, boolean flipH, boolean flipV, float angleDeg);

    void onCancel();
  }

  private static final String[] RATIO_LABELS = {
    "自由", "原图", "1:1", "3:2", "4:5", "16:9", "2.35:1"
  };

  private final Activity activity;
  private final CropEditor cropView;
  private final Listener listener;
  private final int fullWidth, fullHeight;
  private final float originalAspect;
  private final TextView dimPill, angleValue;
  private final TextView[] ratioChips = new TextView[RATIO_LABELS.length];
  private final LinearLayout ratioRow;
  private final HorizontalScrollView ratioScroll;
  private final AdjustmentSeekBar angleBar;
  private final FrameLayout deckHost;
  private final View flipBtn, resetBtn;
  private final ArgbEvaluator angleColorEval = new ArgbEvaluator();
  private ValueAnimator angleHighlightAnim;
  private float angleActive;
  private int selectedRatioIndex = 0;

  CropPage(
      Activity activity,
      Bitmap previewBitmap,
      int fullWidth,
      int fullHeight,
      RectF initialCrop,
      int initialTurns,
      boolean initialFlipH,
      boolean initialFlipV,
      float initialAngleDeg,
      Listener listener) {
    super(activity);
    this.activity = activity;
    this.listener = listener;
    this.fullWidth = Math.max(1, fullWidth);
    this.fullHeight = Math.max(1, fullHeight);
    this.originalAspect =
        previewBitmap != null && previewBitmap.getHeight() > 0
            ? previewBitmap.getWidth() / (float) previewBitmap.getHeight()
            : this.fullWidth / (float) this.fullHeight;

    setOrientation(VERTICAL);
    setBackgroundColor(AppStyle.BG);
    setTag("crop.page");
    setAccessibilityPaneTitle("裁切");
    setClickable(true);

    cropView =
        new CropEditor(
            activity,
            previewBitmap,
            initialCrop,
            initialTurns,
            initialFlipH,
            initialFlipV,
            initialAngleDeg);
    cropView.setTag("crop.editor");

    // Center crop stage + live output dimensions pill
    FrameLayout stage = new FrameLayout(activity);
    stage.setBackgroundColor(AppStyle.STAGE_BG);
    stage.addView(cropView, new FrameLayout.LayoutParams(-1, -1));

    dimPill = text("", AppStyle.TYPE_MICRO, AppStyle.NOTICE_INK);
    dimPill.setTag("crop.dimensions");
    AppStyle.setNumericTypeface(dimPill);
    dimPill.setGravity(Gravity.CENTER);
    dimPill.setPadding(dp(12), dp(5), dp(12), dp(5));
    GradientDrawable pillBg = AppStyle.shape(activity, AppStyle.NOTICE_BG, 7f, false);
    pillBg.setStroke(Math.max(1, dp(.75f)), 0x26ffffff);
    dimPill.setBackground(pillBg);
    FrameLayout.LayoutParams pillParams =
        new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    pillParams.bottomMargin = dp(10);
    stage.addView(dimPill, pillParams);

    addView(stage, new LayoutParams(-1, 0, 1));

    // Bottom Precision Instrument control deck: cancel/confirm dock on top, controls below.
    LinearLayout deck = new LinearLayout(activity);
    deck.setOrientation(VERTICAL);
    deck.setBackgroundColor(AppStyle.BG);
    deck.setPadding(dp(16), dp(8), dp(16), dp(16));

    View topHairline = new View(activity);
    topHairline.setBackgroundColor(AppStyle.OUTLINE);
    addView(topHairline, new LayoutParams(-1, Math.max(1, dp(.75f))));


    // Row 2 control created before Row 1 so resetBtn can reference final ratioRow cleanly.
    ratioRow = new LinearLayout(activity);
    ratioRow.setOrientation(HORIZONTAL);
    ratioRow.setGravity(Gravity.CENTER_VERTICAL);
    for (int i = 0; i < RATIO_LABELS.length; i++) {
      final int idx = i;
      TextView chip = text(RATIO_LABELS[i], AppStyle.TYPE_MICRO, AppStyle.MUTED);
      chip.setGravity(Gravity.CENTER);
      chip.setSingleLine(true);
      chip.setClickable(true);
      chip.setFocusable(true);
      chip.setOnClickListener(
          v -> {
            selectedRatioIndex = idx;
            updateRatioChips();
            cropView.ratio(aspectForIndex(idx));
            updateDimensions();
            revealRatioTab(idx);
          });
      ratioChips[i] = chip;
      LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(56), -1);
      if (i > 0) cp.leftMargin = dp(5);
      ratioRow.addView(chip, cp);
    }
    ratioScroll = new HorizontalScrollView(activity);
    ratioScroll.setTag("crop.ratio.scroll");
    ratioScroll.setClipToPadding(false);
    ratioScroll.setFillViewport(false);
    AppStyle.hideScrollBars(ratioScroll);
    ratioScroll.addView(
        ratioRow, new FrameLayout.LayoutParams(minRatioRowWidth(), dp(34)));
    ratioScroll.addOnLayoutChangeListener(
        (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
          updateRatioRowWidth();
          if (right - left != oldRight - oldLeft) revealRatioTab(selectedRatioIndex);
        });

    // Row 1: 旋转 90° | 水平翻转 | 重置构图
    LinearLayout actionsRow = new LinearLayout(activity);
    actionsRow.setOrientation(HORIZONTAL);
    actionsRow.setGravity(Gravity.CENTER_VERTICAL);
    View rotateBtn =
        actionChip(
            R.drawable.ic_crop_rotate,
            "旋转 90°",
            AppStyle.INK,
            () -> {
              cropView.rotate90();
              if (selectedRatioIndex == 1) {
                cropView.ratio(aspectForIndex(1));
              }
              updateDimensions();
            });
    flipBtn =
        actionChip(
            R.drawable.ic_crop_flip,
            "水平翻转",
            AppStyle.INK,
            () -> {
              cropView.toggleFlipH();
              updateDimensions();
            });
    resetBtn =
        actionChip(
            R.drawable.ic_ui_reset,
            "重置构图",
            AppStyle.INK,
            () -> {
              selectedRatioIndex = 0;
              updateRatioChips();
              ratioScroll.smoothScrollTo(0, 0);
              cropView.resetAll();
              syncAngleSlider(0f, true);
              updateDimensions();
            });
    rotateBtn.setTag("crop.rotate");
    flipBtn.setTag("crop.flip");
    resetBtn.setTag("crop.reset");
    actionsRow.addView(rotateBtn, new LayoutParams(0, dp(38), 1));
    LayoutParams midP = new LayoutParams(0, dp(38), 1);
    midP.leftMargin = dp(8);
    actionsRow.addView(flipBtn, midP);
    LayoutParams endP = new LayoutParams(0, dp(38), 1);
    endP.leftMargin = dp(8);
    actionsRow.addView(resetBtn, endP);
    deck.addView(actionsRow, new LayoutParams(-1, -2));

    // Row 2: 7 aspect ratio chips; scroll horizontally only when the row cannot fit.
    LayoutParams ratioRowParams = new LayoutParams(-1, dp(34));
    ratioRowParams.topMargin = dp(10);
    deck.addView(ratioScroll, ratioRowParams);

    // Row 3: Straighten vernier slider (-45° .. +45°, step 0.1°)
    LinearLayout angleHead = new LinearLayout(activity);
    angleHead.setOrientation(HORIZONTAL);
    angleHead.setGravity(Gravity.CENTER_VERTICAL);
    LayoutParams ahParams = new LayoutParams(-1, -2);
    ahParams.topMargin = dp(12);
    TextView angleLabel = text("拉直", AppStyle.TYPE_BODY, AppStyle.INK);
    AppStyle.setTypeface(angleLabel, AppStyle.FONT_MEDIUM);
    angleHead.addView(angleLabel, new LayoutParams(0, -2, 1));
    angleValue = text(formatAngle(initialAngleDeg), AppStyle.TYPE_LABEL, AppStyle.VALUE);
    AppStyle.setNumericTypeface(angleValue);
    AppStyle.setTypeface(angleValue, AppStyle.FONT_SEMIBOLD);
    angleHead.addView(angleValue, new LayoutParams(-2, -2));
    deck.addView(angleHead, ahParams);

    angleBar =
        new AdjustmentSeekBar(
            activity, new int[] {AppStyle.SLIDER_TRACK, AppStyle.SLIDER_TRACK});
    angleBar.setMax(900); // -45.0 .. +45.0 in 0.1° steps
    angleBar.setDetentProgress(450);
    angleBar.setContentDescription("拉直角度");
    syncAngleSlider(initialAngleDeg, false);
    angleBar.setOnActiveChangeListener(
        active -> {
          cropView.setStraightening(active);
          animateAngleValueActive(active);
        });
    angleBar.setOnResetListener(
        () -> {
          boolean changed = Math.abs(cropView.angleDeg()) > 0.01f;
          syncAngleSlider(0f, true);
          cropView.setAngle(0f, true);
          if (changed && Haptics.enabled) {
            angleBar.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
          }
          updateDimensions();
        });
    angleBar.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          @Override
          public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
            if (!fromUser) return;
            float deg = Math.round((progress - 450)) / 10f;
            angleValue.setText(formatAngle(deg));
            cropView.setAngle(deg, false);
          }

          @Override
          public void onStartTrackingTouch(SeekBar bar) {}

          @Override
          public void onStopTrackingTouch(SeekBar bar) {}
        });
    LayoutParams barParams = new LayoutParams(-1, dp(AppStyle.TOUCH_MIN));
    deck.addView(angleBar, barParams);

    // Same position as the editor's 5-tab dock: cancel | 裁切与拉直 | confirm.
    FrameLayout confirmDock = new FrameLayout(activity);
    confirmDock.setBackground(
        AppStyle.shape(activity, AppStyle.EDITOR_TABS_BG, 14f, true));
    confirmDock.setClipToOutline(true);
    confirmDock.setPadding(dp(6), dp(4), dp(6), dp(4));

    TextView cancel = text("取消", AppStyle.TYPE_BODY, AppStyle.MUTED);
    cancel.setTag("crop.cancel");
    cancel.setGravity(Gravity.CENTER);
    cancel.setSingleLine(true);
    AppStyle.setTypeface(cancel, AppStyle.FONT_MEDIUM);
    cancel.setOnClickListener(v -> listener.onCancel());
    confirmDock.addView(
        cancel, new FrameLayout.LayoutParams(-2, dp(44), Gravity.START | Gravity.CENTER_VERTICAL));

    TextView confirmTitle = text("裁切与拉直", AppStyle.TYPE_BODY, AppStyle.INK);
    confirmTitle.setGravity(Gravity.CENTER);
    confirmTitle.setSingleLine(true);
    AppStyle.setTypeface(confirmTitle, AppStyle.FONT_SEMIBOLD);
    confirmTitle.setAccessibilityHeading(true);
    FrameLayout.LayoutParams titleParams =
        new FrameLayout.LayoutParams(-1, dp(44), Gravity.CENTER);
    titleParams.leftMargin = titleParams.rightMargin = dp(64);
    confirmDock.addView(confirmTitle, titleParams);

    TextView done = text("完成", AppStyle.TYPE_BODY, AppStyle.ON_PRIMARY);
    done.setTag("crop.done");
    done.setGravity(Gravity.CENTER);
    done.setSingleLine(true);
    done.setPadding(dp(14), 0, dp(14), 0);
    AppStyle.action(done, AppStyle.ON_PRIMARY, AppStyle.PRIMARY, 10f);
    AppStyle.setTypeface(done, AppStyle.FONT_BOLD);
    done.setOnClickListener(
        v ->
            listener.onApply(
                cropView.value(),
                cropView.turns(),
                cropView.flipH(),
                cropView.flipV(),
                cropView.angleDeg()));
    confirmDock.addView(
        done, new FrameLayout.LayoutParams(-2, dp(36), Gravity.END | Gravity.CENTER_VERTICAL));

    FrameLayout confirmHost = new FrameLayout(activity);
    confirmHost.addView(confirmDock, new FrameLayout.LayoutParams(-1, dp(52)));
    LayoutParams confirmHostLp = new LayoutParams(-1, dp(52));
    confirmHostLp.topMargin = dp(4);
    confirmHostLp.bottomMargin = dp(10);
    deck.addView(confirmHost, confirmHostLp);

    deckHost = FoldableUi.wrapCenteredMaxWidth(activity, deck, FoldableLayout::cropDeckMaxDp);
    deckHost.setBackgroundColor(AppStyle.BG);
    addView(deckHost, new LayoutParams(-1, -2));

    cropView.setOnChangeListener(this::updateDimensions);
    updateRatioChips();
    updateDimensions();
  }

  void animateEnter() {
    animate().cancel();
    deckHost.animate().cancel();
    if (!AppMotion.enabled()) {
      setAlpha(1f);
      deckHost.setTranslationY(0f);
      return;
    }
    setAlpha(0f);
    deckHost.setTranslationY(dp(26));
    animate()
        .alpha(1f)
        .setDuration(AppMotion.DIALOG_ENTER_MS)
        .setInterpolator(AppMotion.PRECISION_OUT)
        .start();
    deckHost
        .animate()
        .translationY(0f)
        .setDuration(AppMotion.DIALOG_ENTER_MS)
        .setInterpolator(AppMotion.PRECISION_OUT)
        .start();
  }

  void animateExit(Runnable onEnd) {
    animate().cancel();
    deckHost.animate().cancel();
    cropView.cancelAnimations();
    if (angleHighlightAnim != null) {
      angleHighlightAnim.cancel();
      angleHighlightAnim = null;
    }
    if (!AppMotion.enabled()) {
      setAlpha(0f);
      if (onEnd != null) onEnd.run();
      return;
    }
    deckHost
        .animate()
        .translationY(dp(22))
        .setDuration(AppMotion.DIALOG_EXIT_MS)
        .setInterpolator(AppMotion.ACCELERATE_OUT)
        .start();
    animate()
        .alpha(0f)
        .setDuration(AppMotion.DIALOG_EXIT_MS)
        .setInterpolator(AppMotion.ACCELERATE_OUT)
        .withEndAction(onEnd)
        .start();
  }

  private void animateAngleValueActive(boolean active) {
    if (angleHighlightAnim != null) {
      angleHighlightAnim.cancel();
      angleHighlightAnim = null;
    }
    float target = active ? 1f : 0f;
    angleValue.setPivotX(angleValue.getWidth());
    angleValue.setPivotY(angleValue.getHeight() * 0.5f);
    if (!AppMotion.enabled()) {
      angleActive = target;
      angleValue.setTextColor(active ? AppStyle.GOLD : AppStyle.VALUE);
      float s = 1f + 0.08f * target;
      angleValue.setScaleX(s);
      angleValue.setScaleY(s);
      return;
    }
    ValueAnimator anim = ValueAnimator.ofFloat(angleActive, target);
    anim.setDuration(AppMotion.SLIDER_ACTIVE_MS);
    anim.setInterpolator(AppMotion.PRECISION_OUT);
    anim.addUpdateListener(
        a -> {
          float t = (float) a.getAnimatedValue();
          angleActive = t;
          angleValue.setTextColor((int) angleColorEval.evaluate(t, AppStyle.VALUE, AppStyle.GOLD));
          float s = 1f + 0.08f * t;
          angleValue.setScaleX(s);
          angleValue.setScaleY(s);
        });
    angleHighlightAnim = anim;
    anim.start();
  }

  void navigateBack() {
    listener.onCancel();
  }

  void finishPendingTapOutside(float rawX, float rawY) {
    if (angleBar != null) angleBar.finishPendingTapOutside(rawX, rawY);
  }

  private void revealRatioTab(int index) {
    ratioScroll.post(
        () -> {
          if (index < 0 || index >= ratioChips.length) return;
          View tab = ratioChips[index];
          int viewport = ratioScroll.getWidth();
          if (viewport <= 0) return;
          int target = ratioScroll.getScrollX();
          if (tab.getLeft() < target) {
            target = tab.getLeft();
          } else if (tab.getRight() > target + viewport) {
            target = tab.getRight() - viewport;
          }
          target = Math.max(0, Math.min(target, ratioRow.getWidth() - viewport));
          if (target != ratioScroll.getScrollX()) ratioScroll.smoothScrollTo(target, 0);
        });
  }

  private int minRatioRowWidth() {
    return dp(56) * RATIO_LABELS.length + dp(5) * (RATIO_LABELS.length - 1);
  }

  private void updateRatioRowWidth() {
    int viewport = ratioScroll.getWidth();
    if (viewport <= 0) return;
    int gap = dp(5) * (RATIO_LABELS.length - 1);
    int chipWidth = Math.max(dp(56), (viewport - gap) / RATIO_LABELS.length);
    int rowWidth = chipWidth * RATIO_LABELS.length + gap;
    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) ratioRow.getLayoutParams();
    if (lp == null) return;
    if (lp.width != rowWidth) {
      lp.width = rowWidth;
      ratioRow.setLayoutParams(lp);
    }
    for (TextView chip : ratioChips) {
      LinearLayout.LayoutParams cp = (LinearLayout.LayoutParams) chip.getLayoutParams();
      if (cp.width != chipWidth) {
        cp.width = chipWidth;
        chip.setLayoutParams(cp);
      }
    }
  }

  private void updateRatioChips() {
    for (int i = 0; i < ratioChips.length; i++) {
      boolean active = i == selectedRatioIndex;
      TextView chip = ratioChips[i];
      chip.setSelected(active);
      chip.setTextColor(active ? AppStyle.GOLD : AppStyle.MUTED);
      AppStyle.setTypeface(chip, active ? AppStyle.FONT_SEMIBOLD : AppStyle.FONT_MEDIUM);
      GradientDrawable bg =
          AppStyle.shape(
              activity, active ? AppStyle.ACCENT_SOFT : AppStyle.CONTROL, AppStyle.R_SMALL, false);
      if (active) bg.setStroke(Math.max(1, dp(.85f)), AppStyle.GOLD);
      chip.setBackground(
          new RippleDrawable(
              ColorStateList.valueOf(AppStyle.RIPPLE),
              bg,
              AppStyle.shape(activity, Color.WHITE, AppStyle.R_SMALL, false)));
    }
  }

  private float aspectForIndex(int index) {
    switch (index) {
      case 1:
        return (cropView.turns() % 2 == 1) ? (1f / originalAspect) : originalAspect;
      case 2:
        return 1f;
      case 3:
        return 1.5f;
      case 4:
        return 0.8f;
      case 5:
        return 16f / 9f;
      case 6:
        return 2.35f;
      default:
        return 0f;
    }
  }

  private void syncAngleSlider(float deg, boolean animate) {
    int progress = Math.max(0, Math.min(900, Math.round(deg * 10f) + 450));
    if (animate) angleBar.setProgressAnimated(progress, AppMotion.SLIDER_RESET_MS);
    else angleBar.setProgress(progress);
    angleValue.setText(formatAngle(deg));
  }

  private boolean isDefaultFraming() {
    if (selectedRatioIndex != 0) return false;
    if (cropView.turns() != 0 || cropView.flipH() || cropView.flipV()) return false;
    if (Math.abs(cropView.angleDeg()) >= 0.05f) return false;
    RectF r = cropView.value();
    return r.left <= 0.002f && r.top <= 0.002f && r.right >= 0.998f && r.bottom >= 0.998f;
  }

  private void syncActionButtons() {
    if (resetBtn != null) {
      resetBtn.setVisibility(isDefaultFraming() ? View.GONE : View.VISIBLE);
    }
    if (flipBtn instanceof LinearLayout flipLayout) {
      boolean flipped = cropView.flipH();
      flipLayout.setSelected(flipped);
      GradientDrawable bg =
          AppStyle.shape(
              activity, flipped ? AppStyle.ACCENT_SOFT : AppStyle.CONTROL, 10f, !flipped);
      if (flipped) bg.setStroke(Math.max(1, dp(1f)), AppStyle.GOLD);
      flipLayout.setBackground(
          new RippleDrawable(
              ColorStateList.valueOf(AppStyle.RIPPLE),
              bg,
              AppStyle.shape(activity, Color.WHITE, 10f, false)));
      int fg = flipped ? AppStyle.GOLD : AppStyle.INK;
      for (int i = 0; i < flipLayout.getChildCount(); i++) {
        View child = flipLayout.getChildAt(i);
        if (child instanceof ImageView iv) {
          iv.setImageTintList(ColorStateList.valueOf(fg));
        } else if (child instanceof TextView tv) {
          tv.setTextColor(fg);
        }
      }
    }
  }

  private void updateDimensions() {
    int outW = cropView.outputWidth(fullWidth, fullHeight);
    int outH = cropView.outputHeight(fullWidth, fullHeight);
    syncActionButtons();
    String prefix = RATIO_LABELS[selectedRatioIndex];
    dimPill.setText(prefix + " · " + outW + " × " + outH);
  }

  private static String formatAngle(float deg) {
    if (Math.abs(deg) < 0.05f) return "0.0°";
    return String.format(Locale.US, "%+.1f°", deg);
  }

  private View actionChip(int iconRes, String label, int color, Runnable action) {
    LinearLayout btn = new LinearLayout(activity);
    btn.setOrientation(HORIZONTAL);
    btn.setGravity(Gravity.CENTER);
    btn.setClickable(true);
    btn.setFocusable(true);
    btn.setPadding(dp(8), 0, dp(8), 0);
    GradientDrawable bg = AppStyle.shape(activity, AppStyle.CONTROL, 10f, true);
    btn.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(AppStyle.RIPPLE),
            bg,
            AppStyle.shape(activity, Color.WHITE, 10f, false)));
    if (iconRes != 0) {
      ImageView icon = new ImageView(activity);
      icon.setImageResource(iconRes);
      icon.setImageTintList(ColorStateList.valueOf(color));
      icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
      LayoutParams ip = new LayoutParams(dp(15), dp(15));
      ip.rightMargin = dp(5);
      btn.addView(icon, ip);
    }
    TextView tv = text(label, AppStyle.TYPE_MICRO, color);
    AppStyle.setTypeface(tv, AppStyle.FONT_SEMIBOLD);
    tv.setSingleLine(true);
    btn.addView(tv, new LayoutParams(-2, -2));
    btn.setOnClickListener(v -> action.run());
    return btn;
  }

  private TextView text(String value, int size, int color) {
    TextView view = new TextView(activity);
    view.setText(value);
    view.setTextSize(size);
    view.setTextColor(color);
    view.setIncludeFontPadding(false);
    AppStyle.setTypeface(view, AppStyle.FONT_REGULAR);
    return view;
  }

  private int dp(float value) {
    return AppStyle.dp(activity, value);
  }
}
