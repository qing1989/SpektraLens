// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.Locale;

/**
 * Full-screen Precision Instrument crop page launched from the editor action bar.
 * Top bar strictly centers「裁切」on the 50% screen axis with「取消 / 完成」flanking it;
 * bottom deck combines 90° rotate, horizontal flip, reset, sliding 6-aspect ratio rail,
 * and straighten slider linked to a 9×9 fine optical calibration grid.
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
  private final SlidingTabBar ratioBar;
  private final AdjustmentSeekBar angleBar;
  private final FrameLayout deckHost;
  private final View flipBtn, resetBtn;
  private TextView confirmTitle;
  private final ArgbEvaluator angleColorEval = new ArgbEvaluator();
  private ValueAnimator angleHighlightAnim;
  private float angleActive;
  private int anglePillFillColor, anglePillStrokeColor;
  private float currentAngleDeg;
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
    this.currentAngleDeg = initialAngleDeg;
    boolean play = true;

    setOrientation(VERTICAL);
    setBackgroundColor(AppStyle.BG);
    setTag("crop.page");
    setAccessibilityPaneTitle("裁切");
    setClickable(true);
    if (play) {
      setClipChildren(false);
      setClipToPadding(false);
    }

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

    // Direct edition keeps top bar (取消 | 裁切 | 完成). Play Open-Air hides top bar and moves
    // cancel/confirm into the centered 326dp bottom confirmation capsule so canvas reaches ~66%.
    if (!play) {
      FrameLayout topBar = new FrameLayout(activity);
      topBar.setPadding(dp(12), dp(6), dp(12), dp(6));

      TextView cancel = text("取消", AppStyle.TYPE_BODY, AppStyle.MUTED);
      cancel.setTag("crop.cancel");
      cancel.setContentDescription("取消");
      cancel.setGravity(Gravity.CENTER);
      cancel.setPadding(dp(12), 0, dp(12), 0);
      AppStyle.pillAction(cancel, AppStyle.MUTED, Color.TRANSPARENT);
      AppStyle.setTypeface(cancel, AppStyle.FONT_MEDIUM);
      topBar.addView(
          cancel, new FrameLayout.LayoutParams(-2, dp(42), Gravity.START | Gravity.CENTER_VERTICAL));
      cancel.setOnClickListener(v -> listener.onCancel());

      TextView title = text("裁切", AppStyle.TYPE_TITLE, AppStyle.INK);
      title.setGravity(Gravity.CENTER);
      AppStyle.setTypeface(title, AppStyle.FONT_BOLD);
      title.setAccessibilityHeading(true);
      FrameLayout.LayoutParams titleParams =
          new FrameLayout.LayoutParams(-1, dp(42), Gravity.CENTER);
      titleParams.leftMargin = titleParams.rightMargin = dp(92);
      topBar.addView(title, titleParams);

      TextView done = text("完成", AppStyle.TYPE_BODY, AppStyle.ON_PRIMARY);
      done.setTag("crop.done");
      done.setGravity(Gravity.CENTER);
      done.setPadding(dp(14), 0, dp(14), 0);
      AppStyle.action(done, AppStyle.ON_PRIMARY, AppStyle.PRIMARY, 10f);
      AppStyle.setTypeface(done, AppStyle.FONT_BOLD);
      topBar.addView(
          done, new FrameLayout.LayoutParams(-2, dp(34), Gravity.END | Gravity.CENTER_VERTICAL));
      done.setOnClickListener(
          v ->
              listener.onApply(
                  cropView.value(),
                  cropView.turns(),
                  cropView.flipH(),
                  cropView.flipV(),
                  cropView.angleDeg()));

      addView(topBar, new LayoutParams(-1, dp(50)));
    }

    // Center crop stage + live output dimensions pill
    FrameLayout stage = new FrameLayout(activity);
    if (play) {
      stage.setBackgroundColor(Color.TRANSPARENT);
      stage.setClipToOutline(false);
    } else {
      stage.setBackgroundColor(AppStyle.STAGE_BG);
    }
    stage.addView(cropView, new FrameLayout.LayoutParams(-1, -1));

    dimPill = text("", AppStyle.TYPE_MICRO, AppStyle.NOTICE_INK);
    dimPill.setTag("crop.dimensions");
    AppStyle.setNumericTypeface(dimPill);
    dimPill.setGravity(Gravity.CENTER);
    dimPill.setPadding(dp(12), dp(5), dp(12), dp(5));
    GradientDrawable pillBg =
        AppStyle.shape(activity, play ? 0xd4121216 : AppStyle.NOTICE_BG, play ? 14f : 7f, false);
    pillBg.setStroke(Math.max(1, dp(.75f)), play ? 0x38ffffff : 0x26ffffff);
    dimPill.setBackground(pillBg);
    FrameLayout.LayoutParams pillParams =
        new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    pillParams.bottomMargin = dp(10);
    stage.addView(dimPill, pillParams);

    LayoutParams stageLp = new LayoutParams(-1, 0, 1);
    if (play) stageLp.setMargins(0, 0, 0, dp(4));
    addView(stage, stageLp);

    // Bottom control deck (open-air zero box in Play; surface card in Direct)
    LinearLayout deck = new LinearLayout(activity);
    deck.setOrientation(VERTICAL);
    if (play) {
      deck.setBackground(null);
      deck.setClipChildren(false);
      deck.setClipToPadding(false);
      deck.setPadding(dp(14), dp(10), dp(14), dp(8));
    } else {
      deck.setBackgroundColor(AppStyle.SURFACE);
      deck.setPadding(dp(16), dp(12), dp(16), dp(18));
      View topHairline = new View(activity);
      topHairline.setBackgroundColor(AppStyle.OUTLINE);
      addView(topHairline, new LayoutParams(-1, Math.max(1, dp(.75f))));
    }

    // Row 2 control created before Row 1 so resetBtn can reference final ratioBar cleanly.
    ratioBar = new SlidingTabBar(activity, SlidingTabBar.Variant.ACCENT_PILLS);
    ratioBar.setAutoSizeRangeSp(8, AppStyle.TYPE_MICRO);
    ratioBar.setItemWeights(new float[] {0.95f, 1.15f, 0.85f, 0.85f, 0.85f, 0.95f, 1.15f});
    ratioBar.setItems(
        RATIO_LABELS,
        selectedRatioIndex,
        idx -> {
          if (selectedRatioIndex == idx) return;
          selectedRatioIndex = idx;
          ratioBar.select(idx, true);
          cropView.ratio(aspectForIndex(idx));
          updateDimensions();
        });

    // Row 1: 旋转 90° | 水平翻转 | 重置构图
    LinearLayout actionsRow = new LinearLayout(activity);
    actionsRow.setOrientation(HORIZONTAL);
    actionsRow.setGravity(Gravity.CENTER_VERTICAL);
    if (play) {
      actionsRow.setClipChildren(false);
      actionsRow.setClipToPadding(false);
    }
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
              ratioBar.select(0, true);
              cropView.resetAll();
              syncAngleSlider(0f, true);
              updateDimensions();
            });
    rotateBtn.setTag("crop.rotate");
    flipBtn.setTag("crop.flip");
    resetBtn.setTag("crop.reset");
    int actH = dp(play ? 36 : 38);
    actionsRow.addView(rotateBtn, new LayoutParams(0, actH, 1));
    LayoutParams midP = new LayoutParams(0, actH, 1);
    midP.leftMargin = dp(8);
    actionsRow.addView(flipBtn, midP);
    if (!play) {
      LayoutParams endP = new LayoutParams(0, actH, 1);
      endP.leftMargin = dp(8);
      actionsRow.addView(resetBtn, endP);
    }
    if (play) {
      // Play Open-Air order matches Board 03: Ratio row -> Actions row -> Inline Straightener -> 326dp Confirm Capsule.
      LayoutParams ratioRowParams = new LayoutParams(-1, dp(32));
      deck.addView(ratioBar, ratioRowParams);
      LayoutParams actRowLp = new LayoutParams(-1, -2);
      actRowLp.topMargin = dp(12);
      deck.addView(actionsRow, actRowLp);
    } else {
      deck.addView(actionsRow, new LayoutParams(-1, -2));
      LayoutParams ratioRowParams = new LayoutParams(-1, dp(30));
      ratioRowParams.topMargin = dp(10);
      deck.addView(ratioBar, ratioRowParams);
    }

    // Row 3: Straighten vernier slider (-45° .. +45°, step 0.1°)
    angleValue = text(formatAngle(initialAngleDeg), AppStyle.TYPE_LABEL, AppStyle.VALUE);
    if (play) {
      AppStyle.setNumericTypeface(angleValue, AppStyle.FONT_SEMIBOLD);
      angleValue.setGravity(Gravity.CENTER);
      angleValue.setSingleLine(true);
      angleValue.setMinWidth(dp(48));
      angleValue.setPadding(dp(8), dp(2.5f), dp(8), dp(2.5f));
      boolean angleEdited = Math.abs(initialAngleDeg) >= 0.05f;
      anglePillFillColor = AppStyle.playSliderValueFill(angleEdited, false);
      anglePillStrokeColor = AppStyle.playSliderValueStroke(angleEdited, false);
      angleValue.setBackground(AppStyle.playSliderValuePill(activity, angleEdited, false));
      angleValue.setTextColor(AppStyle.playSliderValueInk(angleEdited, false));
    } else {
      LinearLayout angleHead = new LinearLayout(activity);
      angleHead.setOrientation(HORIZONTAL);
      angleHead.setGravity(Gravity.CENTER_VERTICAL);
      LayoutParams ahParams = new LayoutParams(-1, -2);
      ahParams.topMargin = dp(12);
      TextView angleLabel = text("拉直", AppStyle.TYPE_BODY, AppStyle.INK);
      AppStyle.setTypeface(angleLabel, AppStyle.FONT_MEDIUM);
      angleHead.addView(angleLabel, new LayoutParams(0, -2, 1));
      AppStyle.setNumericTypeface(angleValue);
      AppStyle.setTypeface(angleValue, AppStyle.FONT_SEMIBOLD);
      angleHead.addView(angleValue, new LayoutParams(-2, -2));
      deck.addView(angleHead, ahParams);
    }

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
            currentAngleDeg = deg;
            angleValue.setText(formatAngle(deg));
            updateAngleValuePill(Math.abs(deg) >= 0.05f, angleActive > 0.5f);
            cropView.setAngle(deg, false);
            updateDimensions();
          }

          @Override
          public void onStartTrackingTouch(SeekBar bar) {}

          @Override
          public void onStopTrackingTouch(SeekBar bar) {}
        });
    if (play) {
      LinearLayout inlineAngle = new LinearLayout(activity);
      inlineAngle.setOrientation(HORIZONTAL);
      inlineAngle.setGravity(Gravity.CENTER_VERTICAL);
      TextView angleLbl = text("拉直", AppStyle.TYPE_LABEL, AppStyle.INK);
      AppStyle.setTypeface(angleLbl, AppStyle.FONT_MEDIUM);
      angleLbl.setSingleLine(true);
      LayoutParams lblLp = new LayoutParams(-2, -2);
      lblLp.setMarginEnd(dp(8));
      inlineAngle.addView(angleLbl, lblLp);
      inlineAngle.addView(angleBar, new LayoutParams(0, dp(36), 1f));
      LayoutParams valLp = new LayoutParams(-2, -2);
      valLp.setMarginStart(dp(6));
      inlineAngle.addView(angleValue, valLp);
      LayoutParams iaLp = new LayoutParams(-1, -2);
      iaLp.topMargin = dp(12);
      deck.addView(inlineAngle, iaLp);

      // Centered 326dp floating glass confirmation capsule matching the 5-Tab Editor Dock!
      FrameLayout confirmCapsule = new FrameLayout(activity);
      confirmCapsule.setBackground(
          AppStyle.playNavDockShell(activity, UiPolishPolicy.PLAY_EDITOR_DOCK_OUTER_R_DP));
      confirmCapsule.setClipToOutline(true);
      AppStyle.applyPlayElevation(confirmCapsule, 3f, 8f);
      confirmCapsule.setPadding(dp(9), 0, dp(9), 0);

      TextView cancelCircle = text("", AppStyle.TYPE_BODY, AppStyle.INK);
      cancelCircle.setTag("crop.cancel");
      cancelCircle.setContentDescription("取消");
      AppStyle.stylePlayOpticalCircleButton(
          cancelCircle, R.drawable.ic_ui_close, 16, 18f, AppStyle.INK, 0);
      cancelCircle.setOnClickListener(v -> listener.onCancel());
      confirmCapsule.addView(
          cancelCircle,
          new FrameLayout.LayoutParams(
              dp(38), dp(38), Gravity.START | Gravity.CENTER_VERTICAL));

      confirmTitle = text("裁剪与拉直", AppStyle.TYPE_BODY, AppStyle.INK);
      AppStyle.setTypeface(confirmTitle, AppStyle.FONT_SEMIBOLD);
      confirmTitle.setGravity(Gravity.CENTER);
      confirmTitle.setSingleLine(true);
      confirmCapsule.addView(
          confirmTitle, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

      // Keep rotate and flip stationary when the first edit makes reset available.
      FrameLayout.LayoutParams resetLp = new FrameLayout.LayoutParams(-1, dp(44), Gravity.CENTER);
      resetLp.leftMargin = resetLp.rightMargin = dp(46);
      confirmCapsule.addView(resetBtn, resetLp);

      ImageView doneCircle = new ImageView(activity);
      doneCircle.setTag("crop.done");
      doneCircle.setContentDescription("完成");
      doneCircle.setClickable(true);
      doneCircle.setFocusable(true);
      doneCircle.setImageResource(R.drawable.ic_material_check);
      doneCircle.setImageTintList(ColorStateList.valueOf(AppStyle.ON_PRIMARY));
      doneCircle.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
      doneCircle.setPadding(dp(9), dp(9), dp(9), dp(9));
      GradientDrawable doneFill = AppStyle.shape(activity, AppStyle.PRIMARY, 19f, false);
      GradientDrawable doneMask = AppStyle.shape(activity, Color.WHITE, 19f, false);
      doneCircle.setBackground(
          new RippleDrawable(ColorStateList.valueOf(AppStyle.RIPPLE), doneFill, doneMask));
      doneCircle.setOnClickListener(
          v ->
              listener.onApply(
                  cropView.value(),
                  cropView.turns(),
                  cropView.flipH(),
                  cropView.flipV(),
                  cropView.angleDeg()));
      confirmCapsule.addView(
          doneCircle,
          new FrameLayout.LayoutParams(
              dp(38), dp(38), Gravity.END | Gravity.CENTER_VERTICAL));

      int dockW = dp(UiPolishPolicy.editorDockWidthDp(FoldableUi.windowWidthDp(activity)));
      LayoutParams capLp =
          new LayoutParams(dockW, dp(UiPolishPolicy.PLAY_EDITOR_DOCK_H_DP));
      capLp.gravity = Gravity.CENTER_HORIZONTAL;
      capLp.topMargin = dp(14);
      capLp.bottomMargin = dp(14);
      deck.addView(confirmCapsule, capLp);
    } else {
      LayoutParams barParams = new LayoutParams(-1, dp(AppStyle.TOUCH_MIN));
      deck.addView(angleBar, barParams);
    }

    deckHost = FoldableUi.wrapCenteredMaxWidth(activity, deck, FoldableLayout::cropDeckMaxDp);
    if (play) {
      deckHost.setBackgroundColor(Color.TRANSPARENT);
      deckHost.setClipChildren(false);
      deckHost.setClipToPadding(false);
    } else {
      deckHost.setBackgroundColor(AppStyle.SURFACE);
    }
    addView(deckHost, new LayoutParams(-1, -2));

    cropView.setOnChangeListener(this::updateDimensions);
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
    ratioBar.cancelAnimations();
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
      ValueAnimator prev = angleHighlightAnim;
      angleHighlightAnim = null;
      prev.cancel();
    }
    boolean edited = Math.abs(currentAngleDeg) >= 0.05f;
    if (true
        && angleValue.getBackground() instanceof GradientDrawable bg) {
      float startActive = angleActive;
      float endActive = active ? 1f : 0f;
      if (!AppMotion.enabled()) {
        angleActive = endActive;
        updateAngleValuePill(edited, active);
        return;
      }
      int strokePx = Math.max(1, dp(.75f));
      int startInk = angleValue.getCurrentTextColor();
      int endInk = AppStyle.playSliderValueInk(edited, active);
      int startFill = anglePillFillColor;
      int endFill = AppStyle.playSliderValueFill(edited, active);
      int startStroke = anglePillStrokeColor;
      int endStroke = AppStyle.playSliderValueStroke(edited, active);
      ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
      anim.setDuration(AppMotion.SLIDER_ACTIVE_MS);
      anim.setInterpolator(AppMotion.PRECISION_OUT);
      anim.addUpdateListener(
          a -> {
            float frac = (float) a.getAnimatedValue();
            angleActive = startActive + (endActive - startActive) * frac;
            angleValue.setTextColor((int) angleColorEval.evaluate(frac, startInk, endInk));
            anglePillFillColor = (int) angleColorEval.evaluate(frac, startFill, endFill);
            anglePillStrokeColor = (int) angleColorEval.evaluate(frac, startStroke, endStroke);
            bg.setColor(anglePillFillColor);
            bg.setStroke(strokePx, anglePillStrokeColor);
          });
      anim.addListener(
          new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
              if (angleHighlightAnim == animation) {
                angleHighlightAnim = null;
                angleActive = endActive;
                updateAngleValuePill(Math.abs(currentAngleDeg) >= 0.05f, active);
              }
            }
          });
      angleHighlightAnim = anim;
      anim.start();
      return;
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

  private void updateAngleValuePill(boolean edited, boolean active) {
    if (!true) return;
    anglePillFillColor = AppStyle.playSliderValueFill(edited, active);
    anglePillStrokeColor = AppStyle.playSliderValueStroke(edited, active);
    if (angleValue.getBackground() instanceof GradientDrawable bg) {
      AppStyle.stylePlaySliderValuePill(bg, edited, active, Math.max(1, dp(.75f)));
    }
    angleValue.setTextColor(AppStyle.playSliderValueInk(edited, active));
  }

  void navigateBack() {
    listener.onCancel();
  }

  void finishPendingTapOutside(float rawX, float rawY) {
    if (angleBar != null) angleBar.finishPendingTapOutside(rawX, rawY);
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
    currentAngleDeg = deg;
    int progress = Math.max(0, Math.min(900, Math.round(deg * 10f) + 450));
    if (animate) angleBar.setProgressAnimated(progress, AppMotion.SLIDER_RESET_MS);
    else angleBar.setProgress(progress);
    angleValue.setText(formatAngle(deg));
    updateAngleValuePill(Math.abs(deg) >= 0.05f, angleActive > 0.5f);
  }

  private boolean isDefaultFraming() {
    if (selectedRatioIndex != 0) return false;
    if (cropView.turns() != 0 || cropView.flipH() || cropView.flipV()) return false;
    if (Math.abs(cropView.angleDeg()) >= 0.05f) return false;
    RectF r = cropView.value();
    return r.left <= 0.002f && r.top <= 0.002f && r.right >= 0.998f && r.bottom >= 0.998f;
  }

  private void syncPlayActionButtons() {
    if (!true) return;
    if (resetBtn != null) {
      boolean pristine = isDefaultFraming();
      resetBtn.setVisibility(pristine ? View.GONE : View.VISIBLE);
      if (confirmTitle != null) confirmTitle.setVisibility(pristine ? View.VISIBLE : View.GONE);
    }
    if (flipBtn instanceof LinearLayout flipLayout) {
      boolean flipped = cropView.flipH();
      flipLayout.setSelected(flipped);
      if (flipped) {
        GradientDrawable activeBg =
            AppStyle.shape(activity, AppStyle.ACCENT_SOFT, UiPolishPolicy.PLAY_TOP_BTN_R_DP, false);
        activeBg.setStroke(Math.max(1, dp(1f)), AppStyle.GOLD);
        flipLayout.setBackground(
            new RippleDrawable(
                ColorStateList.valueOf(AppStyle.RIPPLE),
                activeBg,
                AppStyle.shape(activity, Color.WHITE, UiPolishPolicy.PLAY_TOP_BTN_R_DP, false)));
      } else {
        flipLayout.setBackground(
            AppStyle.playOpticalCapsuleAction(activity, UiPolishPolicy.PLAY_TOP_BTN_R_DP, 0));
      }
      AppStyle.applyPlayElevation(flipLayout, 1f, 2f);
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
    if (true) {
      syncPlayActionButtons();
      if (Math.abs(currentAngleDeg) >= 0.05f) {
        dimPill.setText(outW + " × " + outH + " px · " + formatAngle(currentAngleDeg));
      } else {
        dimPill.setText(outW + " × " + outH + " px");
      }
      return;
    }
    String prefix = RATIO_LABELS[selectedRatioIndex];
    dimPill.setText(prefix + " · " + outW + " × " + outH);
  }

  private static String formatAngle(float deg) {
    if (Math.abs(deg) < 0.05f) return "0.0°";
    return String.format(Locale.US, "%+.1f°", deg);
  }

  private View actionChip(int iconRes, String label, int color, Runnable action) {
    boolean play = true;
    LinearLayout btn = new LinearLayout(activity);
    btn.setOrientation(HORIZONTAL);
    btn.setGravity(Gravity.CENTER);
    btn.setClickable(true);
    btn.setFocusable(true);
    btn.setPadding(dp(play ? 7 : 8), 0, dp(play ? 7 : 8), 0);
    if (play && iconRes == R.drawable.ic_ui_reset) {
      color = AppStyle.GOLD;
      btn.setBackground(new RippleDrawable(ColorStateList.valueOf(AppStyle.RIPPLE), null,
          AppStyle.shape(activity, Color.WHITE, 22f, false)));
    } else if (play) {
      btn.setBackground(
          AppStyle.playOpticalCapsuleAction(activity, UiPolishPolicy.PLAY_TOP_BTN_R_DP, 0));
      AppStyle.applyPlayElevation(btn, 1f, 2f);
    } else {
      GradientDrawable bg = AppStyle.shape(activity, AppStyle.CONTROL, 10f, true);
      btn.setBackground(
          new RippleDrawable(
              ColorStateList.valueOf(AppStyle.RIPPLE),
              bg,
              AppStyle.shape(activity, Color.WHITE, 10f, false)));
    }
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
    tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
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
