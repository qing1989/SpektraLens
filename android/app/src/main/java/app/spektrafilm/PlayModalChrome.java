// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Shared chrome primitives for Google Play's Precision Modal System v1: R24 shells, 36dp R18
 * circular close/back actions, 30dp R9 lead icons, 48dp semantic action pills, >=10sp tnum badges,
 * safe thumbnail snapshots, and fixed-header/footer scrollable sheet containers.
 */
final class PlayModalChrome {
  enum ActionStyle {
    PRIMARY,
    SECONDARY,
    OUTLINE,
    DANGER
  }

  private PlayModalChrome() {}

  /** Never feed bare "关闭" into TextView ("关闭" translates to switch state "Off"). */
  static String closeActionLabel() {
    return "关闭弹窗".replace("关闭弹窗", "关闭");
  }

  static String tr(String value) {
    if (value == null || value.isEmpty()) return "";
    if ("\u5173\u95ed".equals(value)) return closeActionLabel();
    return value;
  }

  static View.OnLayoutChangeListener bindMaxHeight(
      Activity activity,
      android.app.Dialog dialog,
      FloatingSheetHost host,
      SheetCardLayout card,
      int maxWidthDp) {
    Runnable resize =
        () -> {
          if (!dialog.isShowing()) return;
          card.maxHeight = sheetMaxHeightPx(activity);
          card.requestLayout();
          host.applyDefaultSize(activity, maxWidthDp);
        };
    View decor = activity.getWindow().getDecorView();
    View.OnLayoutChangeListener listener =
        (v, l, t, r, b, ol, ot, or, ob) -> {
          if (dialog.isShowing() && (r - l != or - ol || b - t != ob - ot)) resize.run();
        };
    resize.run();
    decor.addOnLayoutChangeListener(listener);
    return listener;
  }

  static void unbindMaxHeight(Activity activity, View.OnLayoutChangeListener listener) {
    if (activity != null && listener != null && activity.getWindow() != null) {
      activity.getWindow().getDecorView().removeOnLayoutChangeListener(listener);
    }
  }

  static int dp(Context context, float value) {
    return AppStyle.dp(context, value);
  }

  static int sheetMaxHeightPx(Activity activity) {
    Rect visible = new Rect();
    activity.getWindow().getDecorView().getWindowVisibleDisplayFrame(visible);
    int height = visible.height();
    if (height <= 0) {
      height = activity.getResources().getDisplayMetrics().heightPixels - dp(activity, 48);
    }
    return Math.max(dp(activity, 200), height - dp(activity, 24));
  }

  static TextView closeCircleButton(Context context, String tag, Runnable onClick) {
    return iconCircleButton(
        context, R.drawable.ic_ui_close, tag, closeActionLabel(), onClick);
  }

  static TextView backCircleButton(Context context, String tag, Runnable onClick) {
    return iconCircleButton(
        context, R.drawable.ic_ui_back, tag, "返回", onClick);
  }

  private static TextView iconCircleButton(
      Context context, int iconResId, String tag, String description, Runnable onClick) {
    TextView button = new TextView(context);
    if (tag != null) button.setTag(tag);
    button.setContentDescription(description == null ? null : description);
    AppStyle.stylePlayIconButton(
        button,
        iconResId,
        UiPolishPolicy.ICON_CLOSE_DP,
        UiPolishPolicy.PLAY_MODAL_CLOSE_DP * .5f,
        AppStyle.CONTROL,
        AppStyle.INK,
        true,
        4);
    button.setAccessibilityDelegate(
        new View.AccessibilityDelegate() {
          @Override
          public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(host, info);
            info.setClassName("android.widget.Button");
          }
        });
    button.setOnClickListener(
        v -> {
          if (onClick != null) onClick.run();
        });
    return button;
  }

  static FrameLayout leadIconBox(Context context, int iconResId) {
    FrameLayout box = new FrameLayout(context);
    box.setBackground(AppStyle.shape(context, AppStyle.CONTROL, 9f, true));
    box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    ImageView icon = new ImageView(context);
    icon.setImageResource(iconResId);
    icon.setImageTintList(ColorStateList.valueOf(AppStyle.INK));
    int iconPx = dp(context, 17);
    box.addView(icon, new FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER));
    return box;
  }

  static LinearLayout header(
      Context context,
      int leadIconResId,
      String titleText,
      String subtitleText,
      Runnable onBack,
      String closeTag,
      Runnable onClose,
      View extraRight) {
    LinearLayout row = new LinearLayout(context);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setBaselineAligned(false);
    row.setPadding(dp(context, 18), dp(context, 12), dp(context, 14), dp(context, 10));

    if (onBack != null) {
      TextView back = backCircleButton(context, null, onBack);
      int touch = dp(context, UiPolishPolicy.PLAY_TOP_TOUCH_DP);
      LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(touch, touch);
      bp.rightMargin = dp(context, 6);
      row.addView(back, bp);
    }

    if (leadIconResId != 0) {
      FrameLayout box = leadIconBox(context, leadIconResId);
      int boxPx = dp(context, UiPolishPolicy.PLAY_MODAL_LEAD_ICON_DP);
      LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(boxPx, boxPx);
      ip.rightMargin = dp(context, 10);
      row.addView(box, ip);
    }

    LinearLayout copy = new LinearLayout(context);
    copy.setOrientation(LinearLayout.VERTICAL);
    TextView title = new TextView(context);
    title.setText(tr(titleText));
    title.setTextSize(17f);
    title.setTextColor(AppStyle.INK);
    title.setIncludeFontPadding(false);
    title.setMaxLines(2);
    title.setEllipsize(TextUtils.TruncateAt.END);
    AppStyle.setTypeface(title, AppStyle.FONT_BOLD);
    title.setAccessibilityHeading(true);
    copy.addView(title, new LinearLayout.LayoutParams(-1, -2));

    if (subtitleText != null && !subtitleText.isEmpty()) {
      TextView sub = new TextView(context);
      sub.setText(tr(subtitleText));
      sub.setTextSize(11.5f);
      sub.setTextColor(AppStyle.MUTED);
      sub.setIncludeFontPadding(false);
      sub.setMaxLines(2);
      sub.setEllipsize(TextUtils.TruncateAt.END);
      AppStyle.setNumericTypeface(sub, AppStyle.FONT_MEDIUM);
      LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
      sp.topMargin = dp(context, 2);
      copy.addView(sub, sp);
    }
    row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1f));

    if (extraRight != null) {
      LinearLayout.LayoutParams ep =
          extraRight.getLayoutParams() instanceof LinearLayout.LayoutParams
              ? (LinearLayout.LayoutParams) extraRight.getLayoutParams()
              : new LinearLayout.LayoutParams(-2, -2);
      ep.leftMargin = dp(context, 8);
      row.addView(extraRight, ep);
    }

    if (onClose != null) {
      TextView close = closeCircleButton(context, closeTag, onClose);
      int touch = dp(context, UiPolishPolicy.PLAY_TOP_TOUCH_DP);
      LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(touch, touch);
      cp.leftMargin = dp(context, 6);
      row.addView(close, cp);
    }

    return row;
  }

  static TextView actionButton(
      Context context, String label, ActionStyle style, Runnable onClick) {
    TextView button = new TextView(context);
    button.setText(tr(label));
    button.setTextSize(14f);
    button.setIncludeFontPadding(false);
    button.setSingleLine(true);
    button.setEllipsize(TextUtils.TruncateAt.END);
    button.setGravity(Gravity.CENTER);
    button.setMinHeight(dp(context, UiPolishPolicy.PLAY_MODAL_ACTION_H_DP));
    button.setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10));
    button.setAutoSizeTextTypeUniformWithConfiguration(
        UiPolishPolicy.MIN_BUTTON_AUTOSIZE_SP, 14, 1, TypedValue.COMPLEX_UNIT_SP);
    button.setFocusable(true);
    button.setClickable(true);

    switch (style) {
      case PRIMARY -> {
        AppStyle.pillAction(button, AppStyle.ON_PRIMARY, AppStyle.PRIMARY);
        AppStyle.setTypeface(button, AppStyle.FONT_BOLD);
      }
      case SECONDARY -> {
        AppStyle.pillAction(button, AppStyle.INK, AppStyle.CONTROL);
        AppStyle.setTypeface(button, AppStyle.FONT_SEMIBOLD);
      }
      case OUTLINE -> {
        GradientDrawable normal =
            AppStyle.shape(context, Color.TRANSPARENT, AppStyle.R_BUTTON, false);
        normal.setStroke(Math.max(1, dp(context, 1f)), AppStyle.OUTLINE);
        GradientDrawable disabled =
            AppStyle.shape(context, AppStyle.CONTROL, AppStyle.R_BUTTON, false);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {-android.R.attr.state_enabled}, disabled);
        states.addState(new int[] {}, normal);
        button.setBackground(
            new RippleDrawable(
                ColorStateList.valueOf(AppStyle.RIPPLE),
                states,
                AppStyle.shape(context, Color.WHITE, AppStyle.R_BUTTON, false)));
        button.setTextColor(
            new ColorStateList(
                new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                new int[] {AppStyle.DISABLED, AppStyle.INK}));
        AppStyle.setTypeface(button, AppStyle.FONT_SEMIBOLD);
      }
      case DANGER -> {
        GradientDrawable danger =
            AppStyle.shape(
                context, UiPolishPolicy.PLAY_MODAL_DANGER_FILL, AppStyle.R_BUTTON, false);
        GradientDrawable disabled =
            AppStyle.shape(context, AppStyle.CONTROL, AppStyle.R_BUTTON, false);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {-android.R.attr.state_enabled}, disabled);
        states.addState(new int[] {}, danger);
        button.setBackground(
            new RippleDrawable(
                ColorStateList.valueOf(AppStyle.RIPPLE),
                states,
                AppStyle.shape(context, Color.WHITE, AppStyle.R_BUTTON, false)));
        button.setTextColor(
            new ColorStateList(
                new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                new int[] {AppStyle.DISABLED, Color.WHITE}));
        AppStyle.setTypeface(button, AppStyle.FONT_BOLD);
      }
    }

    button.setAccessibilityDelegate(
        new View.AccessibilityDelegate() {
          @Override
          public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(host, info);
            info.setClassName("android.widget.Button");
          }
        });
    button.setOnClickListener(
        v -> {
          if (onClick != null) onClick.run();
        });
    return button;
  }

  static TextView badgeChip(Context context, String label, boolean accent) {
    TextView chip = new TextView(context);
    chip.setText(tr(label));
    chip.setTextSize(UiPolishPolicy.MIN_BADGE_SP);
    chip.setTextColor(accent ? AppStyle.GOLD : AppStyle.MUTED);
    chip.setSingleLine(true);
    chip.setIncludeFontPadding(false);
    chip.setGravity(Gravity.CENTER);
    AppStyle.setNumericTypeface(chip, AppStyle.FONT_BOLD);
    chip.setLetterSpacing(.02f);
    chip.setPadding(dp(context, 7), dp(context, 3), dp(context, 7), dp(context, 3));
    GradientDrawable bg =
        AppStyle.shape(
            context, accent ? AppStyle.ACCENT_SOFT : AppStyle.CONTROL, 6f, false);
    bg.setStroke(
        Math.max(1, dp(context, .75f)),
        accent ? AppStyle.ACCENT_BORDER : AppStyle.OUTLINE);
    chip.setBackground(bg);
    return chip;
  }

  static GradientDrawable strokedCircle(
      Context context, int fillColor, float strokeDp, int strokeColor) {
    GradientDrawable d = new GradientDrawable();
    d.setShape(GradientDrawable.OVAL);
    d.setColor(fillColor);
    d.setStroke(Math.max(1, dp(context, strokeDp)), strokeColor);
    return d;
  }

  /** Creates an independent scaled snapshot so background engine recycles cannot touch UI views. */
  static Bitmap safeThumbnailSnapshot(Bitmap src, int maxEdgePx) {
    if (src == null || src.isRecycled()) return null;
    int w = src.getWidth();
    int h = src.getHeight();
    if (w <= 0 || h <= 0) return null;
    try {
      float scale = Math.min(1f, (float) maxEdgePx / Math.max(w, h));
      int tw = Math.max(1, Math.round(w * scale));
      int th = Math.max(1, Math.round(h * scale));
      Bitmap copy = Bitmap.createScaledBitmap(src, tw, th, true);
      if (copy == src) {
        Bitmap.Config cfg = src.getConfig() != null ? src.getConfig() : Bitmap.Config.ARGB_8888;
        copy = src.copy(cfg, false);
      }
      return copy;
    } catch (Throwable ignored) {
      return null;
    }
  }

  /**
   * Bottom-sheet container keeping fixed header (child 0) and optional fixed footer (child 2)
   * visible while capping the middle scrollable child (child 1) to {@link #maxHeight}.
   */
  @android.annotation.SuppressLint("ViewConstructor")
  static final class SheetCardLayout extends ViewGroup {
    private final boolean hasFooter;
    int maxHeight = Integer.MAX_VALUE;

    SheetCardLayout(Context context, boolean hasFooter) {
      super(context);
      this.hasFooter = hasFooter;
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
      int width = MeasureSpec.getSize(widthSpec);
      int ceiling =
          MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED
              ? maxHeight
              : Math.min(maxHeight, MeasureSpec.getSize(heightSpec));
      int exactW = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
      View header = getChildAt(0);
      View body = getChildAt(1);
      header.measure(exactW, MeasureSpec.makeMeasureSpec(ceiling, MeasureSpec.AT_MOST));
      int footerH = 0;
      View footer = hasFooter && getChildCount() >= 3 ? getChildAt(2) : null;
      if (footer != null) {
        int footerAvail = Math.max(0, ceiling - header.getMeasuredHeight());
        footer.measure(exactW, MeasureSpec.makeMeasureSpec(footerAvail, MeasureSpec.AT_MOST));
        footerH = footer.getMeasuredHeight();
      }
      int remaining = Math.max(0, ceiling - header.getMeasuredHeight() - footerH);
      body.measure(exactW, MeasureSpec.makeMeasureSpec(remaining, MeasureSpec.AT_MOST));
      setMeasuredDimension(width, header.getMeasuredHeight() + body.getMeasuredHeight() + footerH);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
      int width = right - left;
      View header = getChildAt(0);
      View body = getChildAt(1);
      int y = 0;
      header.layout(0, y, width, y + header.getMeasuredHeight());
      y += header.getMeasuredHeight();
      body.layout(0, y, width, y + body.getMeasuredHeight());
      y += body.getMeasuredHeight();
      if (hasFooter && getChildCount() >= 3) {
        View footer = getChildAt(2);
        footer.layout(0, y, width, y + footer.getMeasuredHeight());
      }
    }
  }
}
