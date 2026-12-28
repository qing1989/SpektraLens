// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.DynamicDrawableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.ImageSpan;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.IntConsumer;

/**
 * Persistent segmented tab bar that renders a smooth sliding indicator directly on its own canvas
 * behind child {@link TextView} tabs.
 *
 * <p>Extends {@link LinearLayout} directly so existing view hierarchies, layout params, and
 * instrumentation tests indexing direct children remain 100% compatible without extra wrappers, and
 * animating the indicator requires zero per-frame layout passes.
 */
final class SlidingTabBar extends LinearLayout {
  enum Variant {
    DOCK,
    SEGMENT,
    ACCENT_PILLS,
    SCROLL_PILLS,
    EXPORT_RAIL
  }

  private final Variant variant;
  private final float density;
  private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private Drawable opticalIndicator;
  private int baseFillColor;
  private int baseStrokeColor;
  private final RectF indRect = new RectF();
  private final RectF fromRect = new RectF();
  private final RectF toRect = new RectF();
  private final ArgbEvaluator colorEval = new ArgbEvaluator();

  private String[] rawLabels = new String[0];
  private TextView[] tabs = new TextView[0];
  private int selectedIndex = -1;
  private int fromIndex = -1;
  private int pendingFromIndex = -1;
  private boolean indicatorReady;
  private boolean indicatorVisible = true;
  private boolean showActiveDot;
  private boolean radioSemantics;
  private boolean adaptiveVertical;
  private boolean compactDock;
  private float indicatorAlpha = 1f;
  private float slideFraction = 1f;
  private int customTextSizeSp = -1;
  private int autoSizeMinSp = -1;
  private int autoSizeMaxSp = -1;
  private float[] itemWeights;
  private int[] itemAccents;
  private int[] itemBadgeDots;
  private int[] itemIcons;
  private int iconOnlyIndex = -1;
  private int iconOnlyUnselectedRes;
  private int iconOnlySelectedRes;
  private int iconOnlySizeDp;
  private Object iconOnlyTag;
  private CharSequence iconOnlyDesc;
  private ValueAnimator slideAnim;
  // Snapshot each tab's emphasis when the user redirects an unfinished slide.
  private float[] startEmphasis = new float[0];
  private float[] emphasis = new float[0];
  private ValueAnimator alphaAnim;

  SlidingTabBar(Context context, Variant variant) {
    super(context);
    this.variant = variant;
    this.density = getResources().getDisplayMetrics().density;
    setOrientation(HORIZONTAL);
    setWillNotDraw(false);
    setClipChildren(false);
    applyContainerStyle();
    configureIndicatorPaints();
  }

  private void applyContainerStyle() {
    boolean play = true;
    switch (variant) {
      case DOCK -> {
        int p = dp(play ? UiPolishPolicy.PLAY_EDITOR_DOCK_INSET_DP : 4f);
        setPadding(p, p, p, p);
        if (play) {
          setBackground(
              AppStyle.playNavDockShell(getContext(), UiPolishPolicy.PLAY_EDITOR_DOCK_OUTER_R_DP));
          opticalIndicator =
              AppStyle.playNavDockIndicator(
                  getContext(), UiPolishPolicy.PLAY_EDITOR_DOCK_INNER_R_DP);
        } else {
          setBackground(AppStyle.shape(getContext(), AppStyle.EDITOR_TABS_BG, 14f, true));
          opticalIndicator = null;
        }
        setClipToOutline(true);
      }
      case SEGMENT -> {
        int p = dp(play ? UiPolishPolicy.PLAY_EDITOR_SEG_INSET_DP : 3f);
        setPadding(p, p, p, p);
        if (play) {
          setBackground(
              AppStyle.playEditorSegmentTrack(
                  getContext(), UiPolishPolicy.PLAY_EDITOR_SEG_OUTER_R_DP));
          opticalIndicator =
              AppStyle.playEditorSegmentThumb(
                  getContext(), UiPolishPolicy.PLAY_EDITOR_SEG_INNER_R_DP);
        } else {
          setBackground(AppStyle.shape(getContext(), AppStyle.CONTROL, 11f, false));
          opticalIndicator = null;
        }
        setClipToOutline(true);
      }
      case ACCENT_PILLS -> {
        setPadding(0, play ? dp(1) : 0, 0, play ? dp(1) : 0);
        setBackground(null);
        opticalIndicator = null;
      }
      case SCROLL_PILLS -> {
        setPadding(0, dp(1), dp(4), dp(1));
        setBackground(null);
        opticalIndicator = null;
      }
      case EXPORT_RAIL -> {
        int p = dp(play ? (int) UiPolishPolicy.PLAY_SEG_INSET_DP : 4);
        setPadding(p, p, p, p);
        float radius = play ? UiPolishPolicy.PLAY_SEG_OUTER_R_DP : AppStyle.R_MEDIUM;
        AppStyle.surface(this, AppStyle.CONTROL, radius, true);
        opticalIndicator = null;
      }
    }
  }

  private void configureIndicatorPaints() {
    fillPaint.setStyle(Paint.Style.FILL);
    strokePaint.setStyle(Paint.Style.STROKE);
    boolean play = true;
    switch (variant) {
      case DOCK, SEGMENT -> {
        baseFillColor = AppStyle.SELECTED;
        baseStrokeColor = AppStyle.SELECTED_BORDER;
        strokePaint.setStrokeWidth(Math.max(1f, dpf(1f)));
      }
      case ACCENT_PILLS, SCROLL_PILLS -> {
        baseFillColor = AppStyle.ACCENT_SOFT;
        baseStrokeColor =
            play
                ? AppStyle.withAlpha(AppStyle.GOLD, AppStyle.isLight() ? 0.28f : 0.40f)
                : AppStyle.GOLD;
        strokePaint.setStrokeWidth(play ? Math.max(1f, Math.round(dpf(1f))) : Math.max(1f, dpf(0.85f)));
      }
      case EXPORT_RAIL -> {
        baseFillColor = AppStyle.SELECTED;
        baseStrokeColor = AppStyle.GOLD;
        strokePaint.setStrokeWidth(Math.max(1f, dpf(0.95f)));
      }
    }
    fillPaint.setColor(baseFillColor);
    strokePaint.setColor(baseStrokeColor);
  }

  private float indicatorCornerRadiusPx() {
    boolean play = true;
    return switch (variant) {
      case DOCK -> dpf(play ? UiPolishPolicy.PLAY_EDITOR_DOCK_INNER_R_DP : 10f);
      case SEGMENT -> dpf(play ? UiPolishPolicy.PLAY_EDITOR_SEG_INNER_R_DP : AppStyle.R_SMALL);
      case EXPORT_RAIL -> dpf(play ? UiPolishPolicy.PLAY_SEG_INNER_R_DP : AppStyle.R_SMALL);
      case ACCENT_PILLS -> dpf(play ? 15f : AppStyle.R_SMALL);
      case SCROLL_PILLS -> dpf(play ? 17f : AppStyle.R_SMALL);
    };
  }

  private int selectedTextColor() {
    return switch (variant) {
      case DOCK, ACCENT_PILLS, SCROLL_PILLS -> AppStyle.GOLD;
      case SEGMENT, EXPORT_RAIL -> AppStyle.INK;
    };
  }

  private int unselectedTextColor() {
    if (true && variant == Variant.DOCK) {
      return AppStyle.isLight()
          ? UiPolishPolicy.PLAY_DOCK_INACTIVE_LIGHT
          : UiPolishPolicy.PLAY_DOCK_INACTIVE_DARK;
    }
    return AppStyle.MUTED;
  }

  private int selectedTypeface() {
    return switch (variant) {
      case DOCK -> AppStyle.FONT_BOLD;
      case SEGMENT, ACCENT_PILLS, SCROLL_PILLS, EXPORT_RAIL -> AppStyle.FONT_SEMIBOLD;
    };
  }

  private int unselectedTypeface() {
    return switch (variant) {
      case DOCK -> AppStyle.FONT_REGULAR;
      case SEGMENT, ACCENT_PILLS, SCROLL_PILLS, EXPORT_RAIL -> AppStyle.FONT_MEDIUM;
    };
  }

  SlidingTabBar setShowActiveDot(boolean show) {
    this.showActiveDot = show;
    if (tabs.length > 0) applyAllTabStyles(1f);
    return this;
  }

  SlidingTabBar setRadioSemantics(boolean enabled) {
    this.radioSemantics = enabled;
    return this;
  }

  SlidingTabBar setAdaptiveVertical(boolean enabled) {
    this.adaptiveVertical = enabled;
    return this;
  }

  SlidingTabBar setCompactDock(boolean compact) {
    if (this.compactDock == compact) return this;
    this.compactDock = compact;
    if (variant == Variant.DOCK && true && tabs.length > 0 && itemIcons != null) {
      for (int i = 0; i < tabs.length; i++) {
        if (i < itemIcons.length && itemIcons[i] != 0) {
          configurePlayDockTabAutoSize(tabs[i]);
        }
      }
      requestLayout();
    }
    return this;
  }

  private void configurePlayDockTabAutoSize(TextView tab) {
    float minSp =
        compactDock
            ? UiPolishPolicy.MIN_DOCK_COMPACT_AUTOSIZE_SP
            : UiPolishPolicy.MIN_DOCK_AUTOSIZE_SP;
    tab.setTextSize(UiPolishPolicy.MIN_DOCK_LABEL_SP);
    tab.setPadding(dp(compactDock ? 1 : 2), dp(6), dp(compactDock ? 1 : 2), dp(5));
    tab.setCompoundDrawablePadding(dp(3));
    tab.setMinHeight(0);
    tab.setMaxLines(1);
    tab.setEllipsize(android.text.TextUtils.TruncateAt.END);
    int minPx =
        Math.max(
            1,
            Math.round(
                TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP, minSp, getResources().getDisplayMetrics())));
    int maxPx =
        Math.max(
            minPx + 1,
            Math.round(
                TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP,
                    UiPolishPolicy.MIN_DOCK_LABEL_SP,
                    getResources().getDisplayMetrics())));
    tab.setAutoSizeTextTypeUniformWithConfiguration(minPx, maxPx, 1, TypedValue.COMPLEX_UNIT_PX);
  }

  SlidingTabBar setTabTextSizeSp(int sp) {
    this.customTextSizeSp = sp;
    return this;
  }

  SlidingTabBar setAutoSizeRangeSp(int minSp, int maxSp) {
    this.autoSizeMinSp = minSp;
    this.autoSizeMaxSp = maxSp;
    return this;
  }

  SlidingTabBar setItemWeights(float[] weights) {
    this.itemWeights = weights == null ? null : weights.clone();
    return this;
  }

  SlidingTabBar setItemAccents(int[] accents) {
    this.itemAccents = accents == null ? null : accents.clone();
    if (tabs.length > 0) {
      applyAllTabStyles(1f, true);
      invalidate();
    }
    return this;
  }

  SlidingTabBar setItemBadgeDots(int[] dotColors) {
    if (true && java.util.Arrays.equals(itemBadgeDots, dotColors)) return this;
    this.itemBadgeDots = dotColors == null ? null : dotColors.clone();
    if (tabs.length > 0) applyAllTabStyles(true && slideAnim != null ? slideFraction : 1f, true);
    return this;
  }

  SlidingTabBar setItemIcons(int[] drawableResIds) {
    this.itemIcons = drawableResIds == null ? null : drawableResIds.clone();
    return this;
  }

  SlidingTabBar setIconOnlyItem(
      int index,
      int unselectedRes,
      int selectedRes,
      int iconDp,
      Object tag,
      CharSequence description) {
    this.iconOnlyIndex = index;
    this.iconOnlyUnselectedRes = unselectedRes;
    this.iconOnlySelectedRes = selectedRes;
    this.iconOnlySizeDp = iconDp;
    this.iconOnlyTag = tag;
    this.iconOnlyDesc = description;
    return this;
  }

  private int selectedColorFor(int index) {
    if (itemAccents != null && index >= 0 && index < itemAccents.length) return itemAccents[index];
    return selectedTextColor();
  }

  private int fillColorFor(int index) {
    if ((variant == Variant.ACCENT_PILLS || variant == Variant.SCROLL_PILLS)
        && itemAccents != null
        && index >= 0
        && index < itemAccents.length) {
      int accent = itemAccents[index];
      return accent == AppStyle.GOLD
          ? AppStyle.ACCENT_SOFT
          : AppStyle.withAlpha(accent, AppStyle.isLight() ? 0.11f : 0.16f);
    }
    return baseFillColor;
  }

  private int strokeColorFor(int index) {
    if ((variant == Variant.ACCENT_PILLS || variant == Variant.SCROLL_PILLS)
        && itemAccents != null
        && index >= 0
        && index < itemAccents.length) {
      int accent = itemAccents[index];
      return true
          ? AppStyle.withAlpha(accent, AppStyle.isLight() ? 0.28f : 0.40f)
          : accent;
    }
    return baseStrokeColor;
  }

  void setItems(String[] labels, int initialIndex, IntConsumer onSelect) {
    cancelAnimations();
    removeAllViews();
    this.rawLabels = labels.clone();
    this.tabs = new TextView[labels.length];
    this.selectedIndex = Math.max(-1, Math.min(labels.length - 1, initialIndex));
    this.fromIndex = this.selectedIndex;
    this.pendingFromIndex = -1;
    this.indicatorReady = false;
    this.slideFraction = 1f;

    float rippleRadius =
        switch (variant) {
          case DOCK -> true ? UiPolishPolicy.PLAY_EDITOR_DOCK_INNER_R_DP : 10f;
          case SEGMENT ->
              true ? UiPolishPolicy.PLAY_EDITOR_SEG_INNER_R_DP : AppStyle.R_SMALL;
          case ACCENT_PILLS -> true ? 15f : AppStyle.R_SMALL;
          case SCROLL_PILLS -> true ? 17f : AppStyle.R_SMALL;
          case EXPORT_RAIL -> AppStyle.R_SMALL;
        };
    for (int i = 0; i < labels.length; i++) {
      final int idx = i;
      TextView tab = new TextView(getContext());
      boolean isIconOnlyChip =
          true
              && variant == Variant.SCROLL_PILLS
              && i == iconOnlyIndex;
      tab.setText(isIconOnlyChip ? "" : labels[i]);
      tab.setGravity(Gravity.CENTER);
      tab.setIncludeFontPadding(false);
      tab.setClickable(true);
      tab.setFocusable(true);
      tab.setBackground(
          new RippleDrawable(
              ColorStateList.valueOf(AppStyle.RIPPLE),
              null,
              AppStyle.shape(getContext(), Color.WHITE, rippleRadius, false)));

      switch (variant) {
        case DOCK -> {
          boolean hasDockIcon =
              true
                  && itemIcons != null
                  && i < itemIcons.length
                  && itemIcons[i] != 0;
          if (hasDockIcon) {
            configurePlayDockTabAutoSize(tab);
          } else {
            tab.setTextSize(customTextSizeSp > 0 ? customTextSizeSp : AppStyle.TYPE_TITLE);
            tab.setPadding(dp(4), 0, dp(4), 0);
            tab.setMinHeight(0);
            tab.setSingleLine(true);
            tab.setAutoSizeTextTypeUniformWithConfiguration(
                11,
                customTextSizeSp > 0 ? customTextSizeSp : AppStyle.TYPE_TITLE,
                1,
                TypedValue.COMPLEX_UNIT_SP);
          }
        }
        case SEGMENT -> {
          int segText = customTextSizeSp > 0
              ? customTextSizeSp
              : (true ? AppStyle.TYPE_BODY : AppStyle.TYPE_LABEL);
          int minSp = true ? UiPolishPolicy.MIN_BUTTON_AUTOSIZE_SP : 10;
          tab.setTextSize(segText);
          tab.setPadding(dp(6), 0, dp(6), 0);
          tab.setMinHeight(0);
          tab.setSingleLine(true);
          tab.setAutoSizeTextTypeUniformWithConfiguration(
              minSp, Math.max(minSp + 1, segText), 1, TypedValue.COMPLEX_UNIT_SP);
        }
        case ACCENT_PILLS -> {
          tab.setTextSize(customTextSizeSp > 0 ? customTextSizeSp : AppStyle.TYPE_MICRO);
          tab.setPadding(dp(2), 0, dp(2), 0);
          tab.setMinHeight(0);
          if (autoSizeMinSp > 0 && autoSizeMaxSp > autoSizeMinSp) {
            tab.setMaxLines(1);
            tab.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tab.setAutoSizeTextTypeUniformWithConfiguration(
                autoSizeMinSp, autoSizeMaxSp, 1, TypedValue.COMPLEX_UNIT_SP);
          } else {
            tab.setSingleLine(true);
          }
        }
        case SCROLL_PILLS -> {
          int chipSize = customTextSizeSp > 0
              ? customTextSizeSp
              : (true ? AppStyle.TYPE_LABEL : AppStyle.TYPE_MICRO);
          int chipHeight = dp(true ? 34 : 30);
          int padH = dp(isIconOnlyChip ? 0 : 12);
          tab.setTextSize(chipSize);
          tab.setPadding(padH, 0, padH, 0);
          int reservedW = isIconOnlyChip ? dp(40) : 0;
          if (true && !isIconOnlyChip) {
            Paint boldMeasure = new Paint(tab.getPaint());
            boldMeasure.setTypeface(AppStyle.typeface(getContext(), selectedTypeface()));
            reservedW = (int) Math.ceil(boldMeasure.measureText(tab.getText().toString())) + padH * 2;
          }
          tab.setMinWidth(reservedW);
          tab.setMinimumWidth(reservedW);
          tab.setMinHeight(chipHeight);
          tab.setSingleLine(true);
          tab.setMaxLines(1);
          tab.setEllipsize(null);
          if (isIconOnlyChip) {
            if (iconOnlyTag != null) tab.setTag(iconOnlyTag);
            if (iconOnlyDesc != null) tab.setContentDescription(iconOnlyDesc.toString());
          }
        }
        case EXPORT_RAIL -> {
          boolean compactPlay4Col = true && labels.length >= 4;
          float textSp =
              customTextSizeSp > 0
                  ? customTextSizeSp
                  : (compactPlay4Col
                      ? UiPolishPolicy.PLAY_EXPORT_FORMAT_4COL_TITLE_SP
                      : AppStyle.TYPE_TITLE);
          int padH = dp(compactPlay4Col ? UiPolishPolicy.PLAY_EXPORT_FORMAT_4COL_PAD_H_DP : 12);
          tab.setTextSize(textSp);
          tab.setMinHeight(dp(AppStyle.TOUCH_MIN));
          tab.setPadding(padH, dp(10), padH, dp(10));
          tab.setSingleLine(labels[i].indexOf('\n') < 0);
          tab.setContentDescription(labels[i].replace('\n', ' '));
        }
      }

      if (radioSemantics) {
        tab.setAccessibilityDelegate(
            new View.AccessibilityDelegate() {
              @Override
              public void onInitializeAccessibilityNodeInfo(
                  View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.RadioButton");
                info.setCheckable(true);
                info.setChecked(host.isSelected());
              }
            });
      }

      tab.setOnClickListener(
          v -> {
            if (onSelect != null) onSelect.accept(idx);
          });

      LinearLayout.LayoutParams lp = createSlotLayoutParams(i);
      tabs[i] = tab;
      addView(tab, lp);
    }

    applyAllTabStyles(1f);
  }

  private LinearLayout.LayoutParams createSlotLayoutParams(int index) {
    if (getOrientation() == VERTICAL) {
      return new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
    }
    return switch (variant) {
      case DOCK, SEGMENT -> new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
      case ACCENT_PILLS -> {
        float w = itemWeights != null && index < itemWeights.length ? itemWeights[index] : 1f;
        LinearLayout.LayoutParams lp =
            new LinearLayout.LayoutParams(
                0, true ? LayoutParams.MATCH_PARENT : dp(30), w);
        if (index > 0) lp.leftMargin = dp(4);
        yield lp;
      }
      case SCROLL_PILLS -> {
        int chipHeight = dp(true ? 34 : 30);
        LinearLayout.LayoutParams lp =
            new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, chipHeight);
        if (index < tabs.length - 1) lp.rightMargin = dp(6);
        yield lp;
      }
      case EXPORT_RAIL -> new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
    };
  }

  /**
   * Schedules a one-shot slide from {@code previousIndex} to {@code targetIndex} once this newly
   * created bar completes its first layout pass (used when a parent panel rebuilds on sub-tab
   * change).
   */
  void animateFrom(int previousIndex, int targetIndex) {
    if (targetIndex < 0 || targetIndex >= tabs.length) return;
    selectedIndex = targetIndex;
    if (previousIndex >= 0
        && previousIndex < tabs.length
        && previousIndex != targetIndex
        && AppMotion.enabled()) {
      pendingFromIndex = previousIndex;
      fromIndex = previousIndex;
    } else {
      pendingFromIndex = -1;
      fromIndex = targetIndex;
    }
    applyAllTabStyles(1f);
    if (isLaidOut() && pendingFromIndex >= 0) {
      int start = pendingFromIndex;
      pendingFromIndex = -1;
      computeSlotRect(start, indRect);
      indicatorReady = true;
      startSlideTo(targetIndex);
    } else {
      invalidate();
    }
  }

  void select(int index, boolean animate) {
    if (index < 0 || index >= tabs.length) return;
    if (index == selectedIndex && pendingFromIndex < 0) {
      if (true && slideAnim != null && animate && AppMotion.enabled()) return;
      applyAllTabStyles(1f);
      return;
    }
    int prev = selectedIndex;
    selectedIndex = index;
    pendingFromIndex = -1;
    if (!animate || !indicatorReady || !isLaidOut() || !AppMotion.enabled() || prev < 0) {
      cancelSlideAnim();
      fromIndex = index;
      slideFraction = 1f;
      if (isLaidOut()) {
        computeSlotRect(index, indRect);
        indicatorReady = true;
      }
      applyAllTabStyles(1f);
      invalidate();
      return;
    }
    fromIndex = prev;
    startSlideTo(index);
  }

  void setIndicatorVisible(boolean visible, boolean animate) {
    if (indicatorVisible == visible) return;
    indicatorVisible = visible;
    applyAllTabStyles(1f);
    if (alphaAnim != null) {
      alphaAnim.cancel();
      alphaAnim = null;
    }
    float target = visible ? 1f : 0f;
    if (!animate || !AppMotion.enabled()) {
      indicatorAlpha = target;
      invalidate();
      return;
    }
    alphaAnim = ValueAnimator.ofFloat(indicatorAlpha, target);
    alphaAnim.setDuration(150L);
    alphaAnim.setInterpolator(AppMotion.PRECISION_OUT);
    alphaAnim.addUpdateListener(
        a -> {
          indicatorAlpha = (float) a.getAnimatedValue();
          postInvalidateOnAnimation();
        });
    alphaAnim.start();
  }

  void setItemTag(int index, Object tag) {
    if (index >= 0 && index < tabs.length) tabs[index].setTag(tag);
  }

  void setItemContentDescription(int index, CharSequence description) {
    if (index >= 0 && index < tabs.length) {
      tabs[index].setContentDescription(
          description == null ? null : description.toString());
    }
  }

  void setTabsEnabled(boolean enabled) {
    for (TextView tab : tabs) tab.setEnabled(enabled);
  }

  void updateLabels(String[] labels) {
    if (labels == null || labels.length != tabs.length) return;
    this.rawLabels = labels.clone();
    for (int i = 0; i < labels.length; i++) {
      if (variant == Variant.EXPORT_RAIL) {
        tabs[i].setSingleLine(labels[i].indexOf('\n') < 0);
        tabs[i].setContentDescription(labels[i].replace('\n', ' '));
        if (labels[i].indexOf('\n') <= 0) tabs[i].setText(labels[i]);
      } else {
        tabs[i].setText(labels[i]);
      }
    }
    applyAllTabStyles(1f, true);
    requestLayout();
  }

  TextView getTabView(int index) {
    return index >= 0 && index < tabs.length ? tabs[index] : null;
  }

  int getTabCount() {
    return tabs.length;
  }

  int getSelectedIndex() {
    return selectedIndex;
  }

  void cancelAnimations() {
    cancelSlideAnim();
    if (alphaAnim != null) {
      alphaAnim.cancel();
      alphaAnim = null;
    }
  }

  private void cancelSlideAnim() {
    if (slideAnim != null) {
      // cancel() dispatches onAnimationEnd synchronously. Keep the current frame for retargeting.
      if (true) slideAnim.removeAllListeners();
      slideAnim.cancel();
      slideAnim = null;
    }
  }

  private void startSlideTo(int targetIndex) {
    boolean redirect = slideAnim != null;
    cancelSlideAnim();
    if (true) {
      if (emphasis.length != tabs.length) {
        startEmphasis = new float[tabs.length];
        emphasis = new float[tabs.length];
      }
      for (int i = 0; i < tabs.length; i++) {
        startEmphasis[i] = redirect ? emphasis[i] : (i == fromIndex ? 1f : 0f);
      }
    }
    fromRect.set(indRect);
    computeSlotRect(targetIndex, toRect);
    slideFraction = 0f;
    applyAllTabStyles(0f, true);
    ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
    anim.setDuration(true ? AppMotion.PLAY_TAB_MS : AppMotion.TAB_SLIDE_MS);
    anim.setInterpolator(AppMotion.PRECISION_OUT);
    anim.addUpdateListener(
        a -> {
          float t = (float) a.getAnimatedValue();
          slideFraction = t;
          indRect.set(
              lerp(fromRect.left, toRect.left, t),
              lerp(fromRect.top, toRect.top, t),
              lerp(fromRect.right, toRect.right, t),
              lerp(fromRect.bottom, toRect.bottom, t));
          applyAllTabStyles(t, false);
          postInvalidateOnAnimation();
        });
    anim.addListener(
        new AnimatorListenerAdapter() {
          @Override
          public void onAnimationEnd(Animator animation) {
            if (slideAnim == animation) slideAnim = null;
            slideFraction = 1f;
            fromIndex = selectedIndex;
            indRect.set(toRect);
            applyAllTabStyles(1f, true);
            invalidate();
          }
        });
    slideAnim = anim;
    anim.start();
  }

  private void computeSlotRect(int index, RectF out) {
    if (index < 0 || index >= tabs.length) {
      out.setEmpty();
      return;
    }
    View child = tabs[index];
    float vInset = variant == Variant.DOCK ? dpf(1f) : 0f;
    out.set(child.getLeft(), child.getTop() + vInset, child.getRight(), child.getBottom() - vInset);
  }

  private void applyAllTabStyles(float t) {
    applyAllTabStyles(t, true);
  }

  /**
   * Updates tab visual state. When {@code updateStructure} is false (per-frame slide updates), only
   * text color is mutated so 120Hz animations never call {@code setText()}, allocate spans, or
   * trigger TextView re-layout.
   */
  private void applyAllTabStyles(float t, boolean updateStructure) {
    int unselColor = unselectedTextColor();
    for (int i = 0; i < tabs.length; i++) {
      TextView tab = tabs[i];
      boolean isSelected = indicatorVisible && i == selectedIndex;
      int selColor = selectedColorFor(i);

      boolean sliding = true && t < 1f && startEmphasis.length == tabs.length;
      float level = isSelected ? 1f : 0f;
      if (sliding) {
        level = indicatorVisible ? lerp(startEmphasis[i], level, t) : 0f;
        emphasis[i] = level;
      }
      int color;
      if (sliding) {
        color = (int) colorEval.evaluate(level, unselColor, selColor);
      } else if (!indicatorVisible) {
        color = unselColor;
      } else if (i == selectedIndex && fromIndex != selectedIndex && t < 1f) {
        color = (int) colorEval.evaluate(t, unselColor, selColor);
      } else if (i == fromIndex && fromIndex != selectedIndex && t < 1f) {
        color = (int) colorEval.evaluate(t, selColor, unselColor);
      } else {
        color = isSelected ? selColor : unselColor;
      }

      if (updateStructure) {
        tab.setSelected(isSelected);
        AppStyle.setTypeface(tab, isSelected ? selectedTypeface() : unselectedTypeface());
        if (true
            && variant == Variant.SCROLL_PILLS
            && i == iconOnlyIndex) {
          int resId = isSelected ? iconOnlySelectedRes : iconOnlyUnselectedRes;
          int iconColor = isSelected ? selColor : unselColor;
          int sz = dp(iconOnlySizeDp > 0 ? iconOnlySizeDp : 17);
          Drawable icon = getContext().getDrawable(resId);
          if (icon != null) {
            icon = icon.mutate();
            icon.setTint(iconColor);
            LayerDrawable layer =
                new LayerDrawable(new Drawable[] {new ColorDrawable(Color.TRANSPARENT), icon});
            layer.setLayerSize(1, sz, sz);
            layer.setLayerGravity(1, Gravity.CENTER);
            tab.setBackground(
                new RippleDrawable(
                    ColorStateList.valueOf(AppStyle.RIPPLE),
                    layer,
                    AppStyle.shape(getContext(), Color.WHITE, 17f, false)));
          }
          tab.setForeground(null);
          tab.setText("");
        } else if (true
            && variant == Variant.DOCK
            && itemIcons != null
            && i < itemIcons.length
            && itemIcons[i] != 0) {
          tab.setTextColor((int) colorEval.evaluate(level, unselColor, AppStyle.INK));
          tab.setCompoundDrawablesRelative(
              null,
              AppStyle.inlineVectorIcon(getContext(), itemIcons[i], UiPolishPolicy.ICON_DOCK_DP, color),
              null,
              null);
        } else if (variant == Variant.EXPORT_RAIL && rawLabels[i].indexOf('\n') > 0) {
          styleMultilineExportTab(tab, rawLabels[i], isSelected, color);
        } else if (variant == Variant.SEGMENT && showActiveDot) {
          styleSegmentDotTab(tab, rawLabels[i], isSelected, color);
        } else if (itemBadgeDots != null && i < itemBadgeDots.length) {
          styleUnselectedDotTab(tab, rawLabels[i], isSelected, itemBadgeDots[i], color);
        } else {
          tab.setTextColor(color);
        }
      } else {
        if (true
            && variant == Variant.DOCK
            && itemIcons != null
            && i < itemIcons.length
            && itemIcons[i] != 0) {
          tab.setTextColor((int) colorEval.evaluate(level, unselColor, AppStyle.INK));
          android.graphics.drawable.Drawable[] d = tab.getCompoundDrawablesRelative();
          if (d[1] != null) d[1].setTint(color);
        } else {
          tab.setTextColor(color);
        }
      }
    }
  }

  private void styleUnselectedDotTab(
      TextView tab, String raw, boolean selected, int dotColor, int color) {
    tab.setTextColor(color);
    String translated = raw;
    if (selected || dotColor == 0) {
      tab.setText(translated);
      return;
    }
    int dotSize = dp(4);
    GradientDrawable dot = new GradientDrawable();
    dot.setShape(GradientDrawable.OVAL);
    dot.setColor(dotColor);
    dot.setBounds(0, 0, dotSize, dotSize);
    SpannableStringBuilder styled = new SpannableStringBuilder("  " + translated);
    styled.setSpan(
        new ImageSpan(dot, DynamicDrawableSpan.ALIGN_CENTER),
        0,
        1,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    tab.setText(styled);
  }

  private GradientDrawable activeDotDrawable;

  private void styleSegmentDotTab(TextView tab, String raw, boolean selected, int color) {
    tab.setTextColor(color);
    String translated = raw;
    if (!selected) {
      tab.setText(translated);
      return;
    }
    if (activeDotDrawable == null) {
      int dotSize = dp(5);
      GradientDrawable dot = new GradientDrawable();
      dot.setShape(GradientDrawable.OVAL);
      dot.setColor(AppStyle.GOLD);
      dot.setBounds(0, 0, dotSize, dotSize);
      activeDotDrawable = dot;
    }
    SpannableStringBuilder styled = new SpannableStringBuilder("  " + translated);
    styled.setSpan(
        new ImageSpan(activeDotDrawable, DynamicDrawableSpan.ALIGN_CENTER),
        0,
        1,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    tab.setText(styled);
  }

  private float exportSubtitleScale() {
    return (true && tabs.length >= 4)
        ? UiPolishPolicy.PLAY_EXPORT_FORMAT_4COL_SUB_SCALE
        : 0.82f;
  }

  private void styleMultilineExportTab(TextView tab, String raw, boolean selected, int titleColor) {
    String translated = raw;
    int newline = translated.indexOf('\n');
    tab.setTextColor(titleColor);
    if (newline <= 0) {
      tab.setText(translated);
      return;
    }
    // Leave title range unspanned so per-frame setTextColor() smoothly fades title without setText().
    int subColor = selected ? AppStyle.GOLD : AppStyle.MUTED;
    SpannableStringBuilder styled = new SpannableStringBuilder(translated);
    styled.setSpan(
        new ForegroundColorSpan(subColor),
        newline + 1,
        translated.length(),
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    styled.setSpan(
        new RelativeSizeSpan(exportSubtitleScale()),
        newline + 1,
        translated.length(),
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    tab.setText(styled);
    tab.setFontFeatureSettings("tnum");
  }

  @Override
  protected void onMeasure(int widthSpec, int heightSpec) {
    // Both export sheets measure the body before fixing the height of the floating card.
    // Choose the rail orientation in that pass, so a vertical rail reserves all three rows.
    if (adaptiveVertical
        && tabs.length > 0
        && MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
      int available = MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
      if (available > 0) {
        float widestSlot = 0f;
        float subScale = variant == Variant.EXPORT_RAIL ? exportSubtitleScale() : 1f;
        for (TextView tab : tabs) {
          String[] lines = tab.getText().toString().split("\n");
          float widestLine = 0f;
          for (int lineIndex = 0; lineIndex < lines.length; lineIndex++) {
            float scale = (lineIndex > 0 && variant == Variant.EXPORT_RAIL) ? subScale : 1f;
            widestLine =
                Math.max(widestLine, tab.getPaint().measureText(lines[lineIndex]) * scale);
          }
          int horizPad = tab.getPaddingLeft() + tab.getPaddingRight();
          widestSlot = Math.max(widestSlot, widestLine + horizPad);
        }
        int desired =
            UiPolishPolicy.exportRailNeedsVertical(widestSlot, 0, tabs.length, available)
                ? VERTICAL
                : HORIZONTAL;
        if (getOrientation() != desired) {
          setOrientation(desired);
          for (int i = 0; i < tabs.length; i++) {
            tabs[i].setLayoutParams(createSlotLayoutParams(i));
          }
        }
      }
    }
    super.onMeasure(widthSpec, heightSpec);
  }

  @Override
  protected void onLayout(boolean changed, int l, int t, int r, int b) {
    super.onLayout(changed, l, t, r, b);
    if (selectedIndex < 0 || selectedIndex >= tabs.length) return;
    if (!indicatorReady) {
      indicatorReady = true;
      if (pendingFromIndex >= 0
          && pendingFromIndex < tabs.length
          && pendingFromIndex != selectedIndex
          && AppMotion.enabled()) {
        int start = pendingFromIndex;
        pendingFromIndex = -1;
        computeSlotRect(start, indRect);
        post(() -> startSlideTo(selectedIndex));
      } else {
        pendingFromIndex = -1;
        computeSlotRect(selectedIndex, indRect);
      }
      invalidate();
    } else if (slideAnim != null && slideAnim.isRunning()) {
      computeSlotRect(selectedIndex, toRect);
    } else {
      computeSlotRect(selectedIndex, indRect);
    }
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    if (!indicatorReady || indRect.isEmpty() || indicatorAlpha <= 0.005f) return;
    if (opticalIndicator != null) {
      opticalIndicator.setBounds(
          Math.round(indRect.left),
          Math.round(indRect.top),
          Math.round(indRect.right),
          Math.round(indRect.bottom));
      opticalIndicator.setAlpha(Math.round(255f * indicatorAlpha));
      opticalIndicator.draw(canvas);
      return;
    }
    boolean guardPillEdges =
        true
            && (variant == Variant.ACCENT_PILLS || variant == Variant.SCROLL_PILLS);
    float edgeGuard = guardPillEdges ? 0.5f : 0f;
    float drawLeft = indRect.left + edgeGuard;
    float drawTop = indRect.top + edgeGuard;
    float drawRight = indRect.right - edgeGuard;
    float drawBottom = indRect.bottom - edgeGuard;
    if (drawRight <= drawLeft || drawBottom <= drawTop) return;
    float radius = Math.min(indicatorCornerRadiusPx(), (drawBottom - drawTop) * 0.5f);
    float halfStroke = strokePaint.getStrokeWidth() * 0.5f;
    boolean morphingColor =
        itemAccents != null
            && slideAnim != null
            && slideAnim.isRunning()
            && fromIndex >= 0
            && fromIndex != selectedIndex;
    int fillColor =
        morphingColor
            ? (int) colorEval.evaluate(slideFraction, fillColorFor(fromIndex), fillColorFor(selectedIndex))
            : fillColorFor(selectedIndex);
    int strokeColor =
        morphingColor
            ? (int) colorEval.evaluate(slideFraction, strokeColorFor(fromIndex), strokeColorFor(selectedIndex))
            : strokeColorFor(selectedIndex);
    int fillAlpha = Math.round(Color.alpha(fillColor) * indicatorAlpha);
    int strokeAlpha = Math.round(Color.alpha(strokeColor) * indicatorAlpha);
    if (fillAlpha > 0) {
      fillPaint.setColor(fillColor);
      fillPaint.setAlpha(fillAlpha);
      canvas.drawRoundRect(drawLeft, drawTop, drawRight, drawBottom, radius, radius, fillPaint);
    }
    if (strokeAlpha > 0 && strokePaint.getStrokeWidth() > 0f) {
      strokePaint.setColor(strokeColor);
      strokePaint.setAlpha(strokeAlpha);
      canvas.drawRoundRect(
          drawLeft + halfStroke,
          drawTop + halfStroke,
          drawRight - halfStroke,
          drawBottom - halfStroke,
          Math.max(0f, radius - halfStroke),
          Math.max(0f, radius - halfStroke),
          strokePaint);
    }
  }

  @Override
  protected void onDetachedFromWindow() {
    cancelAnimations();
    super.onDetachedFromWindow();
  }

  private static float lerp(float a, float b, float t) {
    return a + (b - a) * t;
  }

  private int dp(float value) {
    return Math.round(value * density);
  }

  private float dpf(float value) {
    return value * density;
  }
}
