// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;

/** Android-side helpers bridging {@link FoldableLayout} breakpoints to View/Window measurements. */
final class FoldableUi {
  private FoldableUi() {}

  static Activity unwrapActivity(Context context) {
    Context cur = context;
    while (cur instanceof ContextWrapper) {
      if (cur instanceof Activity activity) return activity;
      cur = ((ContextWrapper) cur).getBaseContext();
    }
    return cur instanceof Activity activity ? activity : null;
  }

  static int visibleWindowWidthPx(Context context) {
    if (context == null) return 0;
    Activity activity = unwrapActivity(context);
    if (activity != null) {
      if (Build.VERSION.SDK_INT >= 30 && activity.getWindowManager() != null) {
        Rect bounds = activity.getWindowManager().getCurrentWindowMetrics().getBounds();
        if (bounds.width() > 0) return bounds.width();
      }
      if (activity.getWindow() != null) {
        Rect visible = new Rect();
        activity.getWindow().getDecorView().getWindowVisibleDisplayFrame(visible);
        if (visible.width() > 0) return visible.width();
      }
    }
    return context.getResources().getDisplayMetrics().widthPixels;
  }

  static int windowWidthDp(Context context) {
    if (context == null) return 390;
    DisplayMetrics metrics = context.getResources().getDisplayMetrics();
    float density = Math.max(0.5f, metrics.density);
    Activity activity = unwrapActivity(context);
    if (activity != null && Build.VERSION.SDK_INT >= 30 && activity.getWindowManager() != null) {
      Rect bounds = activity.getWindowManager().getCurrentWindowMetrics().getBounds();
      if (bounds.width() > 0) return Math.round(bounds.width() / density);
    }
    int cfgW = context.getResources().getConfiguration().screenWidthDp;
    if (cfgW > 0) return cfgW;
    if (activity != null && activity.getWindow() != null) {
      Rect visible = new Rect();
      activity.getWindow().getDecorView().getWindowVisibleDisplayFrame(visible);
      if (visible.width() > 0) return Math.round(visible.width() / density);
    }
    return Math.round(metrics.widthPixels / density);
  }

  static int windowHeightDp(Context context) {
    if (context == null) return 800;
    DisplayMetrics metrics = context.getResources().getDisplayMetrics();
    float density = Math.max(0.5f, metrics.density);
    Activity activity = unwrapActivity(context);
    if (activity != null && Build.VERSION.SDK_INT >= 30 && activity.getWindowManager() != null) {
      Rect bounds = activity.getWindowManager().getCurrentWindowMetrics().getBounds();
      if (bounds.height() > 0) return Math.round(bounds.height() / density);
    }
    int cfgH = context.getResources().getConfiguration().screenHeightDp;
    if (cfgH > 0) return cfgH;
    return Math.round(metrics.heightPixels / density);
  }

  /**
   * Extends a custom-scrim modal {@link android.app.Dialog} window edge-to-edge behind system bars
   * and display cutouts so the in-window scrim covers the full screen without leaving an undimmed
   * navigation/status bar strip, while preserving {@code WindowInsets} delivery for safe-area
   * margins and IME avoidance.
   */
  @SuppressWarnings("deprecation")
  static void configureEdgeToEdgeModalWindow(Window window, View root) {
    if (window == null) return;
    window.setWindowAnimations(0);
    window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
    window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
    window.addFlags(
        WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
    if (Build.VERSION.SDK_INT < 35) {
      window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
      window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
      window.setStatusBarColor(Color.TRANSPARENT);
      window.setNavigationBarColor(Color.TRANSPARENT);
    }
    if (Build.VERSION.SDK_INT >= 29) {
      window.setStatusBarContrastEnforced(false);
      window.setNavigationBarContrastEnforced(false);
    }
    window.setLayout(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
    window.setGravity(Gravity.FILL);
    WindowManager.LayoutParams lp = window.getAttributes();
    if (lp != null) {
      lp.alpha = 1f;
      lp.y = 0;
      if (Build.VERSION.SDK_INT >= 30) {
        lp.setFitInsetsTypes(0);
        lp.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
      } else if (Build.VERSION.SDK_INT < 35) {
        lp.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
      }
      window.setAttributes(lp);
    }
    View decor = window.getDecorView();
    if (Build.VERSION.SDK_INT >= 30) {
      window.setDecorFitsSystemWindows(false);
      if (decor != null) {
        final boolean light = AppStyle.isLight();
        Runnable applyBars =
            () -> {
              WindowInsetsController controller = decor.getWindowInsetsController();
              if (controller == null) controller = window.getInsetsController();
              if (controller != null) {
                int mask =
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(light ? mask : 0, mask);
              }
            };
        if (decor.isAttachedToWindow()) applyBars.run();
        else decor.post(applyBars);
      }
    } else if (decor != null) {
      int flags =
          decor.getSystemUiVisibility()
              | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
              | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
              | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
      int lightMask =
          View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
      decor.setSystemUiVisibility(AppStyle.isLight() ? (flags | lightMask) : (flags & ~lightMask));
    }
    stabilizeSheetWindow(window, root);
    if (root != null) root.requestApplyInsets();
  }

  /** Disables system window alpha transitions and resets window/decor/root alpha to 1. */
  static void stabilizeSheetWindow(Window window, View root) {
    if (window != null) {
      window.setWindowAnimations(0);
      WindowManager.LayoutParams lp = window.getAttributes();
      if (lp != null && lp.alpha != 1f) {
        lp.alpha = 1f;
        window.setAttributes(lp);
      }
      View decor = window.getDecorView();
      if (decor != null) {
        decor.animate().cancel();
        decor.setAlpha(1f);
      }
    }
    if (root != null) {
      root.animate().cancel();
      root.setAlpha(1f);
    }
  }

  static final int FLOATING_SHEET_MARGIN_DP = 10;

  /**
   * Computes a constrained sheet/dialog width in px. On COMPACT where {@code maxDp <= 0}, returns
   * {@code availablePx} untouched so ordinary phone layout stays 100% identical.
   */
  static int constrainedWidthPx(Context context, int availablePx, int maxDp, int marginDp) {
    if (maxDp <= 0) return availablePx;
    int maxPx = AppStyle.dp(context, maxDp);
    int inset = marginDp > 0 ? AppStyle.dp(context, marginDp) * 2 : 0;
    int ceiling = Math.max(AppStyle.dp(context, 240), availablePx - inset);
    return Math.min(maxPx, ceiling);
  }

  /**
   * Computes a floating bottom-sheet window width in px with symmetric horizontal margins across
   * all width classes (including COMPACT) so all four rounded corners stay clear of screen edges.
   */
  static int floatingSheetWidthPx(Context context, int availablePx, int maxDp) {
    int inset = AppStyle.dp(context, FLOATING_SHEET_MARGIN_DP) * 2;
    int ceiling = Math.max(AppStyle.dp(context, 240), availablePx - inset);
    if (maxDp <= 0) return ceiling;
    return Math.min(AppStyle.dp(context, maxDp), ceiling);
  }

  /**
   * Wraps a single child in a centered container that caps its width to {@code maxDp} only when
   * {@code maxDp > 0} (Medium/Expanded), keeping COMPACT full-width with zero overhead.
   */
  static FrameLayout wrapCenteredMaxWidth(
      Context context, View child, MaxWidthProvider maxDpProvider) {
    FrameLayout host =
        new FrameLayout(context) {
          @Override
          protected void onMeasure(int widthSpec, int heightSpec) {
            int avail = MeasureSpec.getSize(widthSpec);
            // Classify breakpoints by true window width (not child avail after parent padding).
            int widthDp = windowWidthDp(context);
            int maxDp = maxDpProvider.maxDp(widthDp);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) child.getLayoutParams();
            int target = maxDp > 0 ? Math.min(avail, AppStyle.dp(context, maxDp)) : -1;
            if (lp.width != target || lp.gravity != (Gravity.TOP | Gravity.CENTER_HORIZONTAL)) {
              lp.width = target;
              lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            }
            super.onMeasure(widthSpec, heightSpec);
          }
        };
    host.addView(child, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
    return host;
  }

  interface MaxWidthProvider {
    int maxDp(int widthDp);
  }
}
