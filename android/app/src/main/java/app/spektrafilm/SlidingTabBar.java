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
import android.graphics.drawable.GradientDrawable;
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
  private float indicatorAlpha = 1f;
  private float slideFraction = 1f;
  private int customTextSizeSp = -1;
  private int autoSizeMinSp = -1;
  private int autoSizeMaxSp = -1;
  private float[] itemWeights;
  private int[] itemAccents;
  private int[] itemBadgeDots;
  private ValueAnimator slideAnim;
  private ValueAnimator alphaAnim;
  private GradientDrawable activeDotDrawable;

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
    switch (variant) {
      case DOCK -> {
        int p = dp(4);
        setPadding(p, p, p, p);
        setBackground(AppStyle.shape(getContext(), AppStyle.EDITOR_TABS_BG, 14f, true));
        setClipToOutline(true);
      }
      case SEGMENT -> {
        int p = dp(3);
        setPadding(p, p, p, p);
        setBackground(AppStyle.shape(getContext(), AppStyle.CONTROL, 11f, false));
        setClipToOutline(true);
      }
      case ACCENT_PILLS -> {
        setPadding(0, 0, 0, 0);
        setBackground(null);
      }
      case SCROLL_PILLS -> {
        setPadding(0, 0, dp(4), 0);
        setBackground(null);
      }
      case EXPORT_RAIL -> {
        int p = dp(4);
        setPadding(p, p, p, p);
        AppStyle.surface(this, AppStyle.CONTROL, AppStyle.R_MEDIUM, true);
      }
    }
  }

  private void configureIndicatorPaints() {
    fillPaint.setStyle(Paint.Style.FILL);
    strokePaint.setStyle(Paint.Style.STROKE);
    switch (variant) {
      case DOCK, SEGMENT -> {
        baseFillColor = AppStyle.SELECTED;
        baseStrokeColor = AppStyle.SELECTED_BORDER;
        strokePaint.setStrokeWidth(Math.max(1f, dpf(1f)));
      }
      case ACCENT_PILLS, SCROLL_PILLS -> {
        baseFillColor = AppStyle.ACCENT_SOFT;
        baseStrokeColor = AppStyle.GOLD;
        strokePaint.setStrokeWidth(Math.max(1f, dpf(0.85f)));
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
    return switch (variant) {
      case DOCK -> dpf(10f);
      case SEGMENT, ACCENT_PILLS, SCROLL_PILLS, EXPORT_RAIL -> dpf(AppStyle.R_SMALL);
    };
  }

  private int selectedTextColor() {
    return switch (variant) {
      case DOCK, ACCENT_PILLS, SCROLL_PILLS -> AppStyle.GOLD;
      case SEGMENT, EXPORT_RAIL -> AppStyle.INK;
    };
  }

  private int unselectedTextColor() {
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
    this.itemBadgeDots = dotColors == null ? null : dotColors.clone();
    if (tabs.length > 0) applyAllTabStyles(1f, true);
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
      return itemAccents[index];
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

    float rippleRadius = variant == Variant.DOCK ? 10f : AppStyle.R_SMALL;
    for (int i = 0; i < labels.length; i++) {
      final int idx = i;
      TextView tab = new TextView(getContext());
      tab.setText(labels[i]);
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
        case SEGMENT -> {
          tab.setTextSize(customTextSizeSp > 0 ? customTextSizeSp : AppStyle.TYPE_LABEL);
          tab.setPadding(dp(6), 0, dp(6), 0);
          tab.setMinHeight(0);
          tab.setSingleLine(true);
          tab.setAutoSizeTextTypeUniformWithConfiguration(
              10,
              customTextSizeSp > 0 ? customTextSizeSp : AppStyle.TYPE_LABEL,
              1,
              TypedValue.COMPLEX_UNIT_SP);
        }
        case ACCENT_PILLS -> {
          tab.setTextSize(customTextSizeSp > 0 ? customTextSizeSp : AppStyle.TYPE_MICRO);
          tab.setPadding(0, 0, 0, 0);
          tab.setMinHeight(0);
          tab.setSingleLine(true);
          if (autoSizeMinSp > 0 && autoSizeMaxSp > autoSizeMinSp) {
            tab.setAutoSizeTextTypeUniformWithConfiguration(
                autoSizeMinSp, autoSizeMaxSp, 1, TypedValue.COMPLEX_UNIT_SP);
          }
        }
        case SCROLL_PILLS -> {
          int padH = dp(11);
          tab.setTextSize(customTextSizeSp > 0 ? customTextSizeSp : AppStyle.TYPE_MICRO);
          tab.setPadding(padH, dp(6), padH, dp(6));
          Paint boldMeasure = new Paint(tab.getPaint());
          boldMeasure.setTypeface(AppStyle.typeface(getContext(), selectedTypeface()));
          int reservedW =
              (int) Math.ceil(boldMeasure.measureText(tab.getText().toString())) + padH * 2;
          tab.setMinWidth(reservedW);
          tab.setMinimumWidth(reservedW);
          tab.setMinHeight(dp(30));
          tab.setSingleLine(true);
          tab.setMaxLines(1);
          tab.setEllipsize(null);
        }
        case EXPORT_RAIL -> {
          tab.setTextSize(customTextSizeSp > 0 ? customTextSizeSp : AppStyle.TYPE_TITLE);
          tab.setMinHeight(dp(AppStyle.TOUCH_MIN));
          tab.setPadding(dp(12), dp(10), dp(12), dp(10));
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
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(30), w);
        if (index > 0) lp.leftMargin = dp(4);
        yield lp;
      }
      case SCROLL_PILLS -> {
        LinearLayout.LayoutParams lp =
            new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(30));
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
    if (index >= 0 && index < tabs.length) tabs[index].setContentDescription(description);
  }

  void setTabsEnabled(boolean enabled) {
    for (TextView tab : tabs) tab.setEnabled(enabled);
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
      slideAnim.cancel();
      slideAnim = null;
    }
  }

  private void startSlideTo(int targetIndex) {
    cancelSlideAnim();
    fromRect.set(indRect);
    computeSlotRect(targetIndex, toRect);
    slideFraction = 0f;
    applyAllTabStyles(0f, true);
    ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
    anim.setDuration(AppMotion.TAB_SLIDE_MS);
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

      int color;
      if (!indicatorVisible) {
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
        if (variant == Variant.EXPORT_RAIL && rawLabels[i].indexOf('\n') > 0) {
          styleMultilineExportTab(tab, rawLabels[i], isSelected, color);
        } else if (variant == Variant.SEGMENT && showActiveDot) {
          styleSegmentDotTab(tab, rawLabels[i], isSelected, color);
        } else if (itemBadgeDots != null && i < itemBadgeDots.length) {
          styleUnselectedDotTab(tab, rawLabels[i], isSelected, itemBadgeDots[i], color);
        } else {
          tab.setTextColor(color);
        }
      } else {
        tab.setTextColor(color);
      }
    }
  }

  private void styleUnselectedDotTab(
      TextView tab, String label, boolean selected, int dotColor, int color) {
    tab.setTextColor(color);
    if (selected || dotColor == 0) {
      tab.setText(label);
      return;
    }
    int dotSize = dp(4);
    GradientDrawable dot = new GradientDrawable();
    dot.setShape(GradientDrawable.OVAL);
    dot.setColor(dotColor);
    dot.setBounds(0, 0, dotSize, dotSize);
    SpannableStringBuilder styled = new SpannableStringBuilder("  " + label);
    styled.setSpan(
        new ImageSpan(dot, DynamicDrawableSpan.ALIGN_CENTER),
        0,
        1,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    tab.setText(styled);
  }

  private void styleSegmentDotTab(TextView tab, String label, boolean selected, int color) {
    tab.setTextColor(color);
    if (!selected) {
      tab.setText(label);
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
    SpannableStringBuilder styled = new SpannableStringBuilder("  " + label);
    styled.setSpan(
        new ImageSpan(activeDotDrawable, DynamicDrawableSpan.ALIGN_CENTER),
        0,
        1,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    tab.setText(styled);
  }

  private void styleMultilineExportTab(
      TextView tab, String label, boolean selected, int titleColor) {
    int newline = label.indexOf('\n');
    tab.setTextColor(titleColor);
    if (newline <= 0) {
      tab.setText(label);
      return;
    }
    // Leave title range unspanned so per-frame setTextColor() smoothly fades title without setText().
    int subColor = selected ? AppStyle.GOLD : AppStyle.MUTED;
    SpannableStringBuilder styled = new SpannableStringBuilder(label);
    styled.setSpan(
        new ForegroundColorSpan(subColor),
        newline + 1,
        label.length(),
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    styled.setSpan(
        new RelativeSizeSpan(0.82f),
        newline + 1,
        label.length(),
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    tab.setText(styled);
    tab.setFontFeatureSettings("tnum");
  }

  @Override
  protected void onLayout(boolean changed, int l, int t, int r, int b) {
    super.onLayout(changed, l, t, r, b);
    if (adaptiveVertical && tabs.length > 0) {
      int available = (r - l) - getPaddingLeft() - getPaddingRight();
      if (available > 0) {
        float widest = 0f;
        for (TextView tab : tabs) {
          for (String line : tab.getText().toString().split("\n")) {
            widest = Math.max(widest, tab.getPaint().measureText(line) + dp(24));
          }
        }
        int desired = widest * tabs.length > available ? VERTICAL : HORIZONTAL;
        if (getOrientation() != desired) {
          post(
              () -> {
                setOrientation(desired);
                for (int i = 0; i < tabs.length; i++) {
                  tabs[i].setLayoutParams(createSlotLayoutParams(i));
                }
              });
          return;
        }
      }
    }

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
    float radius = indicatorCornerRadiusPx();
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
      canvas.drawRoundRect(indRect, radius, radius, fillPaint);
    }
    if (strokeAlpha > 0 && strokePaint.getStrokeWidth() > 0f) {
      strokePaint.setColor(strokeColor);
      strokePaint.setAlpha(strokeAlpha);
      canvas.drawRoundRect(
          indRect.left + halfStroke,
          indRect.top + halfStroke,
          indRect.right - halfStroke,
          indRect.bottom - halfStroke,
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
