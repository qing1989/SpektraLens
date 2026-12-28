// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;

/**
 * Play-exclusive Precision Modal System v1 semantic alerts replacing the 13 platform AlertDialogs.
 * The direct flavor retains {@link Haptics.DialogBuilder} unchanged.
 */
final class PlayAlerts {
  private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
  private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
  private static final ArrayList<PlayAlerts> ACTIVE = new ArrayList<>();

  private final class AnimatedDialog extends Dialog {
    AnimatedDialog(Activity host) {
      super(host);
    }

    @Override
    public void dismiss() {
      dismissAnimated(super::dismiss);
    }

    void dismissImmediately() {
      super.dismiss();
    }

    @Override
    protected void onStop() {
      super.onStop();
      ACTIVE.remove(PlayAlerts.this);
    }
  }

  private final Activity activity;
  private final AnimatedDialog dialog;
  private final LinearLayout card, body, footer;
  private final View footerDivider;
  private final View scrim;
  private final ModalLayout modal;
  private ValueAnimator modalAnim;
  private boolean modalDismissing;

  static void dismissAllFor(Activity host) {
    if (host == null || ACTIVE.isEmpty()) return;
    for (PlayAlerts alert : new ArrayList<>(ACTIVE)) {
      if (alert.activity != host) continue;
      ACTIVE.remove(alert);
      alert.modalDismissing = true;
      alert.cancelModalAnim();
      if (alert.dialog.isShowing()) {
        try {
          alert.dialog.dismissImmediately();
        } catch (IllegalArgumentException ignored) {
        }
      }
    }
  }

  static void confirm(
      Activity activity,
      int iconResId,
      boolean destructive,
      String title,
      String targetChip,
      String message,
      String secondaryNote,
      String negativeLabel,
      String positiveLabel,
      Runnable onPositive) {
    confirm(
        activity,
        iconResId,
        destructive,
        title,
        targetChip,
        message,
        secondaryNote,
        false,
        negativeLabel,
        positiveLabel,
        onPositive);
  }

  static void confirm(
      Activity activity,
      int iconResId,
      boolean destructive,
      String title,
      String targetChip,
      String message,
      String secondaryNote,
      boolean primaryMessageFirst,
      String negativeLabel,
      String positiveLabel,
      Runnable onPositive) {
    PlayAlerts alert = new PlayAlerts(activity);
    alert.setHeader(0, title, null, null);
    if (primaryMessageFirst) {
      alert.footerDivider.setVisibility(View.GONE);
    }

    LinearLayout hero = alert.column();
    hero.setGravity(Gravity.CENTER_HORIZONTAL);
    hero.setPadding(alert.dp(6), alert.dp(4), alert.dp(6), alert.dp(6));

    FrameLayout badge = new FrameLayout(activity);
    GradientDrawable badgeBg =
        AppStyle.shape(
            activity,
            destructive ? AppStyle.ACCENT_SOFT : AppStyle.CONTROL,
            AppStyle.R_MEDIUM,
            false);
    badgeBg.setStroke(
        Math.max(1, alert.dp(.85f)),
        destructive ? AppStyle.ACCENT_BORDER : AppStyle.OUTLINE);
    badge.setBackground(badgeBg);
    badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    ImageView icon = new ImageView(activity);
    icon.setImageResource(
        iconResId != 0
            ? iconResId
            : (destructive ? R.drawable.ic_ui_delete_photo : R.drawable.ic_settings_storage));
    icon.setImageTintList(ColorStateList.valueOf(destructive ? AppStyle.DANGER : AppStyle.INK));
    badge.addView(
        icon, new FrameLayout.LayoutParams(alert.dp(22), alert.dp(22), Gravity.CENTER));
    LinearLayout.LayoutParams badgeLp =
        new LinearLayout.LayoutParams(alert.dp(44), alert.dp(44));
    badgeLp.bottomMargin = alert.dp(10);
    hero.addView(badge, badgeLp);

    if (targetChip != null && !targetChip.isEmpty()) {
      TextView chip = PlayModalChrome.badgeChip(activity, targetChip, destructive);
      LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(WRAP, WRAP);
      cp.bottomMargin = alert.dp(10);
      hero.addView(chip, cp);
    }

    TextView msg =
        alert.text(
            PlayModalChrome.tr(message),
            13.5f,
            primaryMessageFirst ? AppStyle.INK : AppStyle.MUTED,
            primaryMessageFirst ? AppStyle.FONT_SEMIBOLD : AppStyle.FONT_REGULAR);
    msg.setGravity(Gravity.CENTER);
    msg.setLineSpacing(alert.dp(3), 1f);
    hero.addView(msg, new LinearLayout.LayoutParams(MATCH, WRAP));

    if (secondaryNote != null && !secondaryNote.isEmpty()) {
      TextView note =
          alert.text(
              PlayModalChrome.tr(secondaryNote),
              primaryMessageFirst ? 12.5f : 12f,
              primaryMessageFirst ? AppStyle.MUTED : AppStyle.INK,
              primaryMessageFirst ? AppStyle.FONT_REGULAR : AppStyle.FONT_SEMIBOLD);
      note.setGravity(Gravity.CENTER);
      note.setLineSpacing(alert.dp(2), 1f);
      LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(MATCH, WRAP);
      np.topMargin = alert.dp(6);
      hero.addView(note, np);
    }

    alert.body.addView(hero, new LinearLayout.LayoutParams(MATCH, WRAP));
    alert.addFooterButton(
        negativeLabel, PlayModalChrome.ActionStyle.OUTLINE, alert.dialog::dismiss);
    alert.addFooterButton(
        positiveLabel,
        destructive ? PlayModalChrome.ActionStyle.DANGER : PlayModalChrome.ActionStyle.PRIMARY,
        () -> {
          alert.dialog.dismiss();
          if (onPositive != null) onPositive.run();
        });
    alert.show();
  }

  static void exportReceipt(
      Activity activity,
      boolean success,
      String title,
      String pathChip,
      String[][] metrics,
      String note,
      String secondaryLabel,
      Runnable onSecondary,
      String primaryLabel,
      Runnable onPrimary) {
    PlayAlerts alert = new PlayAlerts(activity);
    alert.setHeader(
        success ? R.drawable.ic_material_check : R.drawable.ic_ui_share, title, null, null);

    if (pathChip != null && !pathChip.isEmpty()) {
      TextView chip = PlayModalChrome.badgeChip(activity, pathChip, false);
      chip.setSingleLine(false);
      chip.setMaxLines(2);
      LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(WRAP, WRAP);
      cp.bottomMargin = alert.dp(10);
      alert.body.addView(chip, cp);
    }

    if (metrics != null && metrics.length > 0) {
      LinearLayout grid = alert.column();
      LinearLayout row = null;
      for (int i = 0; i < metrics.length; i++) {
        if (i % 2 == 0) {
          row = new LinearLayout(activity);
          row.setOrientation(LinearLayout.HORIZONTAL);
          row.setBaselineAligned(false);
          LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(MATCH, WRAP);
          if (grid.getChildCount() > 0) rp.topMargin = alert.dp(8);
          grid.addView(row, rp);
        }
        LinearLayout cell = alert.column();
        cell.setPadding(alert.dp(11), alert.dp(9), alert.dp(11), alert.dp(9));
        GradientDrawable cellBg = AppStyle.shape(activity, AppStyle.CONTROL, AppStyle.R_MEDIUM, false);
        cellBg.setStroke(Math.max(1, alert.dp(.75f)), AppStyle.OUTLINE);
        cell.setBackground(cellBg);

        TextView keyTv =
            alert.text(
                PlayModalChrome.tr(metrics[i][0]), 10.5f, AppStyle.MUTED, AppStyle.FONT_MEDIUM);
        keyTv.setSingleLine(true);
        keyTv.setEllipsize(TextUtils.TruncateAt.END);
        cell.addView(keyTv, new LinearLayout.LayoutParams(MATCH, WRAP));

        TextView valTv =
            alert.text(
                PlayModalChrome.tr(metrics[i][1]), 13f, AppStyle.INK, AppStyle.FONT_BOLD);
        AppStyle.setNumericTypeface(valTv, AppStyle.FONT_BOLD);
        valTv.setSingleLine(true);
        valTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(MATCH, WRAP);
        vp.topMargin = alert.dp(2);
        cell.addView(valTv, vp);

        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        if (i % 2 == 0) cp.setMarginEnd(alert.dp(8));
        row.addView(cell, cp);
      }
      if (metrics.length % 2 == 1 && row != null) {
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, 1, 1f);
        sp.setMarginStart(alert.dp(8));
        row.addView(new View(activity), sp);
      }
      alert.body.addView(grid, new LinearLayout.LayoutParams(MATCH, WRAP));
    }

    if (note != null && !note.isEmpty()) {
      TextView noteTv =
          alert.text(PlayModalChrome.tr(note), 11.5f, AppStyle.MUTED, AppStyle.FONT_REGULAR);
      noteTv.setLineSpacing(alert.dp(3), 1f);
      LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(MATCH, WRAP);
      np.topMargin = alert.dp(10);
      alert.body.addView(noteTv, np);
    }

    if (secondaryLabel != null && !secondaryLabel.isEmpty()) {
      alert.addFooterButton(
          secondaryLabel,
          PlayModalChrome.ActionStyle.OUTLINE,
          () -> {
            alert.dialog.dismiss();
            if (onSecondary != null) onSecondary.run();
          });
    }
    alert.addFooterButton(
        primaryLabel,
        PlayModalChrome.ActionStyle.PRIMARY,
        () -> {
          alert.dialog.dismiss();
          if (onPrimary != null) onPrimary.run();
        });
    alert.show();
  }

  static void memoryRecovery(
      Activity activity,
      String title,
      long requiredMb,
      long availableMb,
      String safeResolution,
      String note,
      String positiveLabel,
      Runnable onPositive) {
    PlayAlerts alert = new PlayAlerts(activity);
    alert.setHeader(R.drawable.ic_ui_export_photo, title, null, null);

    LinearLayout pair = new LinearLayout(activity);
    pair.setOrientation(LinearLayout.HORIZONTAL);
    pair.setBaselineAligned(false);

    LinearLayout blocked = alert.column();
    blocked.setPadding(alert.dp(11), alert.dp(10), alert.dp(11), alert.dp(10));
    GradientDrawable blockedBg = AppStyle.shape(activity, AppStyle.ACCENT_SOFT, AppStyle.R_MEDIUM, false);
    blockedBg.setStroke(Math.max(1, alert.dp(1f)), AppStyle.ACCENT_BORDER);
    blocked.setBackground(blockedBg);
    blocked.addView(
        alert.text(PlayModalChrome.tr("原尺寸需求"), 10.5f, AppStyle.GOLD, AppStyle.FONT_BOLD));
    TextView reqVal =
        alert.text(requiredMb + " MB", 14.5f, AppStyle.INK, AppStyle.FONT_BOLD);
    AppStyle.setNumericTypeface(reqVal, AppStyle.FONT_BOLD);
    LinearLayout.LayoutParams reqLp = new LinearLayout.LayoutParams(MATCH, WRAP);
    reqLp.topMargin = alert.dp(3);
    blocked.addView(reqVal, reqLp);
    TextView reqSub =
        alert.text(
            "当前约剩 " + availableMb + " MB",
            10.5f,
            AppStyle.MUTED,
            AppStyle.FONT_REGULAR);
    AppStyle.setNumericTypeface(reqSub);
    LinearLayout.LayoutParams rsLp = new LinearLayout.LayoutParams(MATCH, WRAP);
    rsLp.topMargin = alert.dp(3);
    blocked.addView(reqSub, rsLp);

    LinearLayout safe = alert.column();
    safe.setPadding(alert.dp(11), alert.dp(10), alert.dp(11), alert.dp(10));
    GradientDrawable safeBg = AppStyle.shape(activity, AppStyle.CONTROL, AppStyle.R_MEDIUM, false);
    safeBg.setStroke(Math.max(1, alert.dp(1.5f)), AppStyle.INK);
    safe.setBackground(safeBg);
    safe.addView(
        alert.text(PlayModalChrome.tr("推荐安全尺寸"), 10.5f, AppStyle.INK, AppStyle.FONT_BOLD));
    TextView safeVal = alert.text(safeResolution, 14.5f, AppStyle.INK, AppStyle.FONT_BOLD);
    AppStyle.setNumericTypeface(safeVal, AppStyle.FONT_BOLD);
    LinearLayout.LayoutParams safeLp = new LinearLayout.LayoutParams(MATCH, WRAP);
    safeLp.topMargin = alert.dp(3);
    safe.addView(safeVal, safeLp);
    TextView safeSub =
        alert.text(
            PlayModalChrome.tr("调色、片边与日期将完整保留"),
            10.5f,
            AppStyle.MUTED,
            AppStyle.FONT_REGULAR);
    LinearLayout.LayoutParams ssLp = new LinearLayout.LayoutParams(MATCH, WRAP);
    ssLp.topMargin = alert.dp(3);
    safe.addView(safeSub, ssLp);

    LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, WRAP, 1f);
    leftLp.setMarginEnd(alert.dp(8));
    pair.addView(blocked, leftLp);
    pair.addView(safe, new LinearLayout.LayoutParams(0, WRAP, 1f));
    alert.body.addView(pair, new LinearLayout.LayoutParams(MATCH, WRAP));

    if (note != null && !note.isEmpty()) {
      TextView noteTv =
          alert.text(PlayModalChrome.tr(note), 12f, AppStyle.MUTED, AppStyle.FONT_REGULAR);
      noteTv.setLineSpacing(alert.dp(3), 1f);
      LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(MATCH, WRAP);
      np.topMargin = alert.dp(10);
      alert.body.addView(noteTv, np);
    }

    alert.addFooterButton("取消", PlayModalChrome.ActionStyle.OUTLINE, alert.dialog::dismiss);
    alert.addFooterButton(
        positiveLabel,
        PlayModalChrome.ActionStyle.PRIMARY,
        () -> {
          alert.dialog.dismiss();
          if (onPositive != null) onPositive.run();
        });
    alert.show();
  }

  static void noticeReport(
      Activity activity,
      boolean isError,
      String title,
      String[][] statChips,
      String summary,
      String techDetail,
      String secondaryLabel,
      Runnable onSecondary,
      String primaryLabel) {
    PlayAlerts alert = new PlayAlerts(activity);
    alert.setHeader(
        isError ? R.drawable.ic_ui_not_found : R.drawable.ic_import_album, title, null, null);

    if (statChips != null && statChips.length > 0) {
      LinearLayout chipRow = new LinearLayout(activity);
      chipRow.setOrientation(LinearLayout.HORIZONTAL);
      chipRow.setGravity(Gravity.CENTER_VERTICAL);
      for (int i = 0; i < statChips.length; i++) {
        boolean warn = Boolean.parseBoolean(statChips[i][1]);
        TextView chip = PlayModalChrome.badgeChip(activity, statChips[i][0], warn);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(WRAP, WRAP);
        if (i > 0) cp.setMarginStart(alert.dp(8));
        chipRow.addView(chip, cp);
      }
      LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(MATCH, WRAP);
      rowLp.bottomMargin = alert.dp(10);
      alert.body.addView(chipRow, rowLp);
    }

    if (summary != null && !summary.isEmpty()) {
      TextView sumTv =
          alert.text(PlayModalChrome.tr(summary), 13.5f, AppStyle.INK, AppStyle.FONT_REGULAR);
      sumTv.setLineSpacing(alert.dp(3), 1f);
      alert.body.addView(sumTv, new LinearLayout.LayoutParams(MATCH, WRAP));
    }

    if (techDetail != null && !techDetail.isEmpty()) {
      TextView code = new TextView(activity);
      code.setText(PlayModalChrome.tr(techDetail));
      code.setTextSize(11f);
      code.setTypeface(Typeface.MONOSPACE);
      code.setTextColor(0xffd8dae2);
      code.setTextIsSelectable(true);
      code.setLineSpacing(alert.dp(3), 1f);
      code.setPadding(alert.dp(11), alert.dp(10), alert.dp(11), alert.dp(10));
      GradientDrawable termBg = AppStyle.shape(activity, UiPolishPolicy.PLAY_DATE_LED_BG, AppStyle.R_MEDIUM, false);
      termBg.setStroke(Math.max(1, alert.dp(.85f)), 0xff2a2a34);
      code.setBackground(termBg);
      LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(MATCH, WRAP);
      tp.topMargin = alert.dp(10);
      alert.body.addView(code, tp);
    }

    if (secondaryLabel != null && !secondaryLabel.isEmpty()) {
      alert.addFooterButton(
          secondaryLabel,
          PlayModalChrome.ActionStyle.OUTLINE,
          () -> {
            alert.dialog.dismiss();
            if (onSecondary != null) onSecondary.run();
          });
    }
    alert.addFooterButton(
        primaryLabel, PlayModalChrome.ActionStyle.PRIMARY, alert.dialog::dismiss);
    alert.show();
  }

  static void diagnostics(
      Activity activity,
      String title,
      String diagnosticText,
      Runnable onCopy,
      Runnable onSwitchEngine) {
    PlayAlerts alert = new PlayAlerts(activity);

    TextView copyPill =
        alert.text(PlayModalChrome.tr("复制诊断"), 11.5f, AppStyle.INK, AppStyle.FONT_SEMIBOLD);
    copyPill.setSingleLine(true);
    copyPill.setGravity(Gravity.CENTER);
    copyPill.setMinHeight(alert.dp(32));
    copyPill.setPadding(alert.dp(10), alert.dp(5), alert.dp(10), alert.dp(5));
    copyPill.setFocusable(true);
    copyPill.setClickable(true);
    GradientDrawable copyBg = AppStyle.shape(activity, AppStyle.CONTROL, 999f, false);
    copyBg.setStroke(Math.max(1, alert.dp(.75f)), AppStyle.OUTLINE);
    copyPill.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(AppStyle.RIPPLE),
            copyBg,
            AppStyle.shape(activity, Color.WHITE, 999f, false)));
    copyPill.setOnClickListener(
        v -> {
          if (onCopy != null) onCopy.run();
        });

    alert.setHeader(
        0,
        title,
        PlayModalChrome.tr("当前显影状态与最近导入导出日志"),
        copyPill);

    TextView terminal = new TextView(activity);
    terminal.setText(diagnosticText);
    terminal.setTypeface(Typeface.MONOSPACE);
    terminal.setTextSize(11f);
    terminal.setTextColor(0xffd8dae2);
    terminal.setTextIsSelectable(true);
    terminal.setLineSpacing(alert.dp(3), 1f);
    terminal.setPadding(alert.dp(12), alert.dp(11), alert.dp(12), alert.dp(11));
    GradientDrawable termBg =
        AppStyle.shape(activity, UiPolishPolicy.PLAY_DATE_LED_BG, AppStyle.R_MEDIUM, false);
    termBg.setStroke(Math.max(1, alert.dp(1f)), 0xff2a2a34);
    terminal.setBackground(termBg);
    alert.body.addView(terminal, new LinearLayout.LayoutParams(MATCH, WRAP));

    alert.addFooterButton(
        "切换显影模式",
        PlayModalChrome.ActionStyle.OUTLINE,
        () -> {
          alert.dialog.dismiss();
          if (onSwitchEngine != null) onSwitchEngine.run();
        });
    alert.addFooterButton(
        PlayModalChrome.closeActionLabel(),
        PlayModalChrome.ActionStyle.PRIMARY,
        alert.dialog::dismiss);
    alert.show();
  }

  private PlayAlerts(Activity activity) {
    this.activity = activity;
    dialog = new AnimatedDialog(activity);
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
    dialog.setCanceledOnTouchOutside(true);

    card = column();
    card.setBackground(
        AppStyle.shape(activity, AppStyle.SURFACE, UiPolishPolicy.PLAY_SHEET_R_DP, true));
    card.setClipToOutline(true);
    card.setClickable(true);
    card.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

    ScrollView scroll = new ScrollView(activity);
    scroll.setClipToPadding(false);
    scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
    AppStyle.hideScrollBars(scroll);

    body = column();
    body.setPadding(dp(18), dp(2), dp(18), dp(14));
    scroll.addView(body, new ScrollView.LayoutParams(MATCH, WRAP));
    card.addView(
        AppStyle.wrapScrollFade(activity, scroll, AppStyle.SURFACE, 16, 20, true),
        new LinearLayout.LayoutParams(MATCH, 0, 1));

    footerDivider = new View(activity);
    footerDivider.setBackgroundColor(AppStyle.DIVIDER);
    card.addView(footerDivider, new LinearLayout.LayoutParams(MATCH, 1));

    footer =
        new LinearLayout(activity) {
          @Override
          protected void onMeasure(int widthSpec, int heightSpec) {
            int maxW = MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
            int required = 0;
            for (int i = 0; i < getChildCount(); i++) {
              View action = getChildAt(i);
              action.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED);
              required += action.getMeasuredWidth() + (i == 0 ? 0 : dp(8));
            }
            boolean vertical = required > maxW && getChildCount() > 1;
            setOrientation(vertical ? VERTICAL : HORIZONTAL);
            for (int i = 0; i < getChildCount(); i++) {
              LinearLayout.LayoutParams lp =
                  (LinearLayout.LayoutParams) getChildAt(i).getLayoutParams();
              if (vertical) {
                lp.width = MATCH;
                lp.weight = 0f;
                lp.leftMargin = 0;
                lp.topMargin = i > 0 ? dp(8) : 0;
              } else {
                lp.width = 0;
                lp.weight = 1f;
                lp.leftMargin = i > 0 ? dp(8) : 0;
                lp.topMargin = 0;
              }
            }
            super.onMeasure(widthSpec, heightSpec);
          }
        };
    footer.setGravity(Gravity.CENTER_VERTICAL);
    footer.setBaselineAligned(false);
    footer.setPadding(dp(18), dp(12), dp(18), dp(16));
    card.addView(footer, new LinearLayout.LayoutParams(MATCH, WRAP));

    scrim = new View(activity);
    scrim.setBackgroundColor(Color.BLACK);
    scrim.setAlpha(0f);
    scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    modal = new ModalLayout(activity, scrim, card);
    modal.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    modal.setOnClickListener(v -> dialog.cancel());
    modal.setFocusableInTouchMode(true);
    dialog.setContentView(modal);
    Window window = dialog.getWindow();
    window.setWindowAnimations(0);
    window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
    window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
    window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
    Haptics.install(window);
  }

  private void setHeader(int iconResId, String title, String subtitle, View extraRight) {
    String safeTitle = title == null ? "" : title;
    boolean hasSubtitle = subtitle != null && !subtitle.isEmpty();
    if (iconResId == 0 && safeTitle.isEmpty() && !hasSubtitle && extraRight == null) {
      // Titleless alert with footer actions: omit empty header row and use balanced top padding.
      body.setPadding(dp(18), dp(24), dp(18), dp(14));
      return;
    }
    LinearLayout hdr =
        PlayModalChrome.header(
            activity,
            iconResId,
            safeTitle,
            subtitle,
            null,
            null,
            null,
            extraRight);
    hdr.setPadding(dp(18), dp(20), dp(18), dp(10));
    card.addView(hdr, 0, new LinearLayout.LayoutParams(MATCH, WRAP));
    if (!safeTitle.isEmpty()) dialog.setTitle(PlayModalChrome.tr(safeTitle));
  }

  private void addFooterButton(String label, PlayModalChrome.ActionStyle style, Runnable onClick) {
    TextView button = PlayModalChrome.actionButton(activity, label, style, onClick);
    LinearLayout.LayoutParams lp =
        new LinearLayout.LayoutParams(0, dp(UiPolishPolicy.PLAY_MODAL_ACTION_H_DP), 1f);
    if (footer.getChildCount() > 0) lp.setMarginStart(dp(8));
    footer.addView(button, lp);
  }

  private void show() {
    if (!ACTIVE.contains(this)) ACTIVE.add(this);
    FoldableUi.configureEdgeToEdgeModalWindow(dialog.getWindow(), modal);
    dialog.show();
    FoldableUi.configureEdgeToEdgeModalWindow(dialog.getWindow(), modal);
    animateEnter();
    modal.requestFocus();
  }

  private void animateEnter() {
    cancelModalAnim();
    modalDismissing = false;
    if (!AppMotion.enabled()) {
      scrim.setAlpha(AppStyle.DIM_AMOUNT);
      card.setAlpha(1f);
      card.setScaleX(1f);
      card.setScaleY(1f);
      return;
    }
    scrim.setAlpha(0f);
    card.setAlpha(0f);
    card.setScaleX(0.96f);
    card.setScaleY(0.96f);
    ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
    anim.setDuration(AppMotion.DIALOG_ENTER_MS);
    anim.setInterpolator(AppMotion.PRECISION_OUT);
    anim.addUpdateListener(
        a -> {
          float t = (float) a.getAnimatedValue();
          scrim.setAlpha(AppStyle.DIM_AMOUNT * t);
          card.setAlpha(t);
          float s = 0.96f + 0.04f * t;
          card.setScaleX(s);
          card.setScaleY(s);
        });
    anim.addListener(
        new AnimatorListenerAdapter() {
          @Override
          public void onAnimationEnd(Animator animation) {
            if (modalAnim == animation) modalAnim = null;
          }
        });
    modalAnim = anim;
    anim.start();
  }

  private void dismissAnimated(Runnable finishDismiss) {
    if (modalDismissing) return;
    modalDismissing = true;
    cancelModalAnim();
    if (!AppMotion.enabled()
        || !modal.isAttachedToWindow()
        || activity.isFinishing()
        || activity.isDestroyed()) {
      try {
        finishDismiss.run();
      } catch (IllegalArgumentException ignored) {
      }
      return;
    }
    final float startScrim = scrim.getAlpha();
    final float startAlpha = card.getAlpha();
    final float startScale = card.getScaleX();
    ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
    anim.setDuration(AppMotion.DIALOG_EXIT_MS);
    anim.setInterpolator(AppMotion.ACCELERATE_OUT);
    anim.addUpdateListener(
        a -> {
          float t = (float) a.getAnimatedValue();
          scrim.setAlpha(startScrim * (1f - t));
          card.setAlpha(startAlpha * (1f - t));
          float s = startScale + (0.97f - startScale) * t;
          card.setScaleX(s);
          card.setScaleY(s);
        });
    anim.addListener(
        new AnimatorListenerAdapter() {
          private boolean finished;

          @Override
          public void onAnimationEnd(Animator animation) {
            if (finished) return;
            finished = true;
            if (modalAnim == animation) modalAnim = null;
            if (dialog.isShowing()
                && modal.isAttachedToWindow()
                && !activity.isFinishing()
                && !activity.isDestroyed()) {
              try {
                finishDismiss.run();
              } catch (IllegalArgumentException ignored) {
              }
            }
          }
        });
    modalAnim = anim;
    anim.start();
  }

  private void cancelModalAnim() {
    if (modalAnim != null) {
      modalAnim.cancel();
      modalAnim = null;
    }
  }

  private TextView text(String value, float sp, int color, int weight) {
    TextView label = new TextView(activity);
    label.setText(value);
    label.setTextColor(color);
    label.setTextSize(sp);
    AppStyle.setTypeface(label, weight);
    return label;
  }

  private LinearLayout column() {
    LinearLayout column = new LinearLayout(activity);
    column.setOrientation(LinearLayout.VERTICAL);
    return column;
  }

  private int dp(float value) {
    return AppStyle.dp(activity, value);
  }

  /** Centers alert card cleanly within system safe areas and foldable hinge bounds. */
  private static final class ModalLayout extends ViewGroup {
    private final Activity activity;
    private final View scrim, card;
    private final Rect area = new Rect(), hinge = new Rect(), safeInsets = new Rect();
    private final int[] origin = new int[2], other = new int[2];
    private Runnable stopObserving;

    ModalLayout(Activity activity, View scrim, View card) {
      super(activity);
      this.activity = activity;
      this.scrim = scrim;
      this.card = card;
      addView(scrim);
      addView(card);
      setOnApplyWindowInsetsListener(
          (v, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
              android.graphics.Insets sys =
                  insets.getInsets(
                      android.view.WindowInsets.Type.systemBars()
                          | android.view.WindowInsets.Type.displayCutout());
              safeInsets.set(sys.left, sys.top, sys.right, sys.bottom);
            } else {
              safeInsets.set(
                  insets.getSystemWindowInsetLeft(),
                  insets.getSystemWindowInsetTop(),
                  insets.getSystemWindowInsetRight(),
                  insets.getSystemWindowInsetBottom());
            }
            requestLayout();
            return insets;
          });
    }

    @Override
    protected void onAttachedToWindow() {
      super.onAttachedToWindow();
      requestApplyInsets();
      stopObserving =
          DialogHinge.observe(
              activity,
              value -> {
                hinge.set(value);
                requestLayout();
              });
    }

    @Override
    protected void onDetachedFromWindow() {
      if (stopObserving != null) stopObserving.run();
      stopObserving = null;
      super.onDetachedFromWindow();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
      int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
      scrim.measure(
          MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
          MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
      area.set(
          safeInsets.left,
          safeInsets.top,
          Math.max(safeInsets.left, width - safeInsets.right),
          Math.max(safeInsets.top, height - safeInsets.bottom));
      if (!hinge.isEmpty()) restrictToPane();
      int margin = AppStyle.dp(activity, 16);
      int maxWidth =
          AppStyle.dp(
              activity, FoldableLayout.alertDialogMaxDp(FoldableUi.windowWidthDp(activity), true));
      int cardWidth = Math.max(0, Math.min(area.width() - 2 * margin, maxWidth));
      int cardHeight = Math.max(0, area.height() - 2 * margin);
      card.measure(
          MeasureSpec.makeMeasureSpec(cardWidth, MeasureSpec.EXACTLY),
          MeasureSpec.makeMeasureSpec(cardHeight, MeasureSpec.AT_MOST));
      setMeasuredDimension(width, height);
    }

    private void restrictToPane() {
      Rect split = new Rect(hinge);
      getLocationOnScreen(origin);
      activity.getWindow().getDecorView().getLocationOnScreen(other);
      split.offset(other[0] - origin[0], other[1] - origin[1]);
      if (!split.intersect(area)) return;
      boolean vertical = split.height() >= split.width();
      Rect first = new Rect(area), second = new Rect(area);
      if (vertical) {
        first.right = split.left;
        second.left = split.right;
      } else {
        first.bottom = split.top;
        second.top = split.bottom;
      }
      Rect pane = (vertical ? first.width() >= second.width() : first.height() >= second.height())
          ? first
          : second;
      if (!pane.isEmpty()) area.set(pane);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
      scrim.layout(0, 0, right - left, bottom - top);
      int x = area.left + (area.width() - card.getMeasuredWidth()) / 2;
      int y = area.top + (area.height() - card.getMeasuredHeight()) / 2;
      card.layout(x, y, x + card.getMeasuredWidth(), y + card.getMeasuredHeight());
    }
  }
}
