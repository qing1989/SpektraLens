// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.List;
import java.util.Locale;

/** Batch JPEG export keeps confirmation, progress and results in one floating sheet. */
final class BatchExportSheet extends Dialog {
  interface Listener {
    void onStartBatch(int jpegQuality);

    void onRequestStop();

    void onFinishedDismiss(boolean completedAnyExport);
  }

  static final class FailureItem {
    final String fileName;
    final String reason;
    final Bitmap thumbnail;

    FailureItem(String fileName, String reason, Bitmap thumbnail) {
      this.fileName = fileName;
      this.reason = reason;
      this.thumbnail = thumbnail;
    }
  }

  private enum Stage {
    CONFIRM,
    RUNNING,
    SUMMARY
  }

  private static final int[] QUALITIES = {
    ExportOptions.HIGH, ExportOptions.RECOMMENDED, ExportOptions.COMPACT
  };

  private final Activity activity;
  private final int totalCount;
  private final int originalModeCount;
  private final long usableStorageBytes;
  private final Listener listener;

  private FloatingSheetHost sheetHost;
  private LinearLayout root;
  private ScrollView scroll;
  private LinearLayout headerRow;
  private TextView subtitleView;
  private LinearLayout confirmSection, runningSection, summarySection;
  private LinearLayout confirmFooter, runningFooter, summaryFooter;

  // Confirm views
  private TextView sizeEstimateView;
  private SlidingTabBar qualityBar;
  private TextView startButton;

  // Running views
  private TextView runningCounterView, runningPctView, runningDoneView, runningTimeView;
  private ImportProgressDrawable progressDrawable;
  private ImageView currentThumbView;
  private TextView currentNameView, currentRecipeView, currentStageView;
  private TextView stopButton;

  // Summary views
  private FrameLayout summaryIconWrap;
  private ImageView summaryIconView;
  private TextView summaryTitleView, summaryMetaView;
  private LinearLayout statOkCell, statRemainCell, statFailCell;
  private TextView statOkView, statRemainView, statFailView;
  private LinearLayout failListContainer;
  private TextView summarySecondaryButton, summaryPrimaryButton;

  private Stage stage = Stage.CONFIRM;
  private int jpegQuality = ExportOptions.RECOMMENDED;
  private boolean stopRequested;
  private boolean anyExported;
  private boolean closed;
  private boolean canContinue;

  private final View.OnLayoutChangeListener windowChanged =
      (v, l, t, r, b, ol, ot, or, ob) -> {
        if (!closed && (r - l != or - ol || b - t != ob - ot)) resize(false);
      };

  BatchExportSheet(
      Activity activity,
      int totalCount,
      int originalModeCount,
      long usableStorageBytes,
      Listener listener) {
    super(activity);
    this.activity = activity;
    this.totalCount = totalCount;
    this.originalModeCount = originalModeCount;
    this.usableStorageBytes = usableStorageBytes;
    this.listener = listener;
    requestWindowFeature(Window.FEATURE_NO_TITLE);
    Haptics.install(getWindow());
    setCanceledOnTouchOutside(true);
    build();
  }

  private int dp(float v) {
    return AppStyle.dp(getContext(), v);
  }

  private LinearLayout column() {
    LinearLayout l = new LinearLayout(getContext());
    l.setOrientation(LinearLayout.VERTICAL);
    return l;
  }

  private LinearLayout row() {
    LinearLayout l = new LinearLayout(getContext());
    l.setOrientation(LinearLayout.HORIZONTAL);
    return l;
  }

  /** Keep the title intact when large type leaves too little space beside the value. */
  private LinearLayout infoLine(TextView title, TextView value) {
    LinearLayout line =
        new LinearLayout(getContext()) {
          @Override
          protected void onMeasure(int widthSpec, int heightSpec) {
            float needed =
                android.text.Layout.getDesiredWidth(title.getText(), title.getPaint())
                    + android.text.Layout.getDesiredWidth(value.getText(), value.getPaint())
                    + value.getPaddingLeft() + value.getPaddingRight() + dp(8);
            boolean stack =
                MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED
                    && needed > MeasureSpec.getSize(widthSpec);
            setOrientation(stack ? VERTICAL : HORIZONTAL);
            LayoutParams lp = (LayoutParams) title.getLayoutParams();
            lp.width = stack ? LayoutParams.MATCH_PARENT : 0;
            lp.weight = stack ? 0f : 1f;
            lp.bottomMargin = stack ? dp(3) : 0;
            super.onMeasure(widthSpec, heightSpec);
          }
        };
    line.setGravity(Gravity.CENTER_VERTICAL);
    line.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
    line.addView(value, new LinearLayout.LayoutParams(-2, -2));
    return line;
  }

  private TextView text(String s, float sp, int color) {
    TextView tv = new TextView(getContext());
    tv.setText(s);
    tv.setTextSize(sp);
    tv.setTextColor(color);
    tv.setIncludeFontPadding(false);
    AppStyle.setTypeface(tv, AppStyle.FONT_REGULAR);
    return tv;
  }

  private void gap(LinearLayout parent, float dpVal) {
    parent.addView(new View(getContext()), new LinearLayout.LayoutParams(1, dp(dpVal)));
  }

  private void build() {
    root = column();
    root.setTag("batch_export.sheet");
    root.setPadding(dp(18), dp(22), dp(18), dp(18));
    root.setBackground(
        AppStyle.shape(
            getContext(),
            AppStyle.SURFACE,
            UiPolishPolicy.PLAY_SHEET_R_DP,
            true));
    root.setClipToOutline(true);

    headerRow = row();
    headerRow.setGravity(Gravity.TOP);
    LinearLayout titleCol = column();
    TextView titleView = text("批量导出", AppStyle.TYPE_HEADING, AppStyle.INK);
    AppStyle.setTypeface(titleView, AppStyle.FONT_BOLD);
    titleView.setLetterSpacing(-.02f);
    titleCol.addView(titleView);
    subtitleView = text("", AppStyle.TYPE_MICRO, AppStyle.MUTED);
    AppStyle.setNumericTypeface(subtitleView);
    LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
    subLp.topMargin = dp(3);
    titleCol.addView(subtitleView, subLp);
    headerRow.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));
    root.addView(headerRow, new LinearLayout.LayoutParams(-1, -2));

    scroll = new ScrollView(getContext());
    scroll.setVerticalScrollBarEnabled(false);
    scroll.setClipToPadding(false);
    LinearLayout scrollBody = column();
    scrollBody.setPadding(0, dp(12), 0, dp(12));

    confirmSection = buildConfirmSection();
    runningSection = buildRunningSection();
    summarySection = buildSummarySection();
    scrollBody.addView(confirmSection, new LinearLayout.LayoutParams(-1, -2));
    scrollBody.addView(runningSection, new LinearLayout.LayoutParams(-1, -2));
    scrollBody.addView(summarySection, new LinearLayout.LayoutParams(-1, -2));
    scroll.addView(scrollBody, new ScrollView.LayoutParams(-1, -2));

    root.addView(
        AppStyle.wrapScrollFade(getContext(), scroll, AppStyle.SURFACE, 18, 18, false),
        new LinearLayout.LayoutParams(-1, 0, 1f));

    gap(root, 4);

    confirmFooter = buildConfirmFooter();
    runningFooter = buildRunningFooter();
    summaryFooter = buildSummaryFooter();
    root.addView(confirmFooter, new LinearLayout.LayoutParams(-1, -2));
    root.addView(runningFooter, new LinearLayout.LayoutParams(-1, -2));
    root.addView(summaryFooter, new LinearLayout.LayoutParams(-1, -2));

    sheetHost = FloatingSheetHost.wrap(this, root, true, super::dismiss);
    setContentView(sheetHost);
    applyStage(Stage.CONFIRM, false);
    refreshConfirmEstimate();
  }

  private LinearLayout buildConfirmSection() {
    LinearLayout col = column();

    // Format Info Card (JPEG locked)
    LinearLayout infoCard = column();
    infoCard.setPadding(dp(13), dp(11), dp(13), dp(11));
    GradientDrawable infoBg = AppStyle.shape(getContext(), AppStyle.CONTROL, 14f, false);
    infoBg.setStroke(Math.max(1, dp(.8f)), AppStyle.OUTLINE);
    infoCard.setBackground(infoBg);

    TextView fmtTitle = text("导出格式 · JPEG", 13f, AppStyle.INK);
    AppStyle.setTypeface(fmtTitle, AppStyle.FONT_BOLD);

    TextView badge = text("8-bit sRGB", 10.5f, AppStyle.INK);
    AppStyle.setTypeface(badge, AppStyle.FONT_BOLD);
    AppStyle.setNumericTypeface(badge, AppStyle.FONT_BOLD);
    badge.setPadding(dp(7), dp(3), dp(7), dp(3));
    GradientDrawable badgeBg = AppStyle.shape(getContext(), AppStyle.SELECTED, 6f, false);
    badgeBg.setStroke(Math.max(1, dp(.75f)), AppStyle.OUTLINE);
    badge.setBackground(badgeBg);
    infoCard.addView(infoLine(fmtTitle, badge), new LinearLayout.LayoutParams(-1, -2));
    col.addView(infoCard, new LinearLayout.LayoutParams(-1, -2));

    gap(col, 14);

    // JPEG Quality header + estimate
    TextView qLabel = text("JPEG 画质", 12f, AppStyle.MUTED);
    AppStyle.setTypeface(qLabel, AppStyle.FONT_SEMIBOLD);
    sizeEstimateView = text("", 12f, AppStyle.INK);
    AppStyle.setNumericTypeface(sizeEstimateView, AppStyle.FONT_SEMIBOLD);
    sizeEstimateView.setTag("batch_export.estimate");
    col.addView(infoLine(qLabel, sizeEstimateView), new LinearLayout.LayoutParams(-1, -2));

    gap(col, 8);

    String[] qualityLabels = new String[QUALITIES.length];
    int initialIdx = 1;
    for (int i = 0; i < QUALITIES.length; i++) {
      qualityLabels[i] = ExportOptions.qualityLabel(QUALITIES[i]) + "\n" + QUALITIES[i] + "%";
      if (QUALITIES[i] == jpegQuality) initialIdx = i;
    }
    qualityBar =
        new SlidingTabBar(getContext(), SlidingTabBar.Variant.EXPORT_RAIL)
            .setRadioSemantics(true)
            .setAdaptiveVertical(true)
            .setTabTextSizeSp(12);
    qualityBar.setTag("batch_export.quality_bar");
    qualityBar.setItems(
        qualityLabels,
        initialIdx,
        idx -> {
          jpegQuality = QUALITIES[idx];
          qualityBar.select(idx, true);
          refreshConfirmEstimate();
          resize(true);
        });
    for (int i = 0; i < QUALITIES.length; i++) {
      qualityBar.setItemTag(i, "batch_export.quality." + QUALITIES[i]);
      TextView tab = qualityBar.getTabView(i);
      if (tab != null) {
        tab.setSingleLine(false);
        tab.setMaxLines(2);
        tab.setLineSpacing(dp(1), 1f);
        AppStyle.setNumericTypeface(tab);
      }
    }
    col.addView(qualityBar, new LinearLayout.LayoutParams(-1, -2));

    if (originalModeCount > 0) {
      gap(col, 10);
      TextView origNote =
          text(
              String.format(
                  Locale.CHINA,
                  "其中 %d 张未套用胶片，将保留当前调整和构图。",
                  originalModeCount),
              11.5f,
              AppStyle.MUTED);
      origNote.setLineSpacing(dp(2.5f), 1f);
      origNote.setPadding(dp(2), 0, dp(2), 0);
      col.addView(origNote, new LinearLayout.LayoutParams(-1, -2));
    }
    return col;
  }

  private LinearLayout buildConfirmFooter() {
    LinearLayout footer = row();
    footer.setGravity(Gravity.CENTER_VERTICAL);
    TextView cancelBtn =
        sheetButton("取消", "batch_export.cancel", AppStyle.INK, AppStyle.CONTROL, false, this::dismiss);
    footer.addView(cancelBtn, new LinearLayout.LayoutParams(0, dp(AppStyle.TOUCH_PRIMARY), 1f));

    startButton =
        sheetButton(
            "确认导出",
            "batch_export.start",
            AppStyle.ON_PRIMARY,
            AppStyle.PRIMARY,
            true,
            () -> {
              if (stage == Stage.CONFIRM && canStart()) listener.onStartBatch(jpegQuality);
            });
    LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, dp(AppStyle.TOUCH_PRIMARY), 1f);
    sp.leftMargin = dp(10);
    footer.addView(startButton, sp);
    return footer;
  }

  private LinearLayout buildRunningSection() {
    LinearLayout col = column();

    LinearLayout pHead = row();
    pHead.setGravity(Gravity.BOTTOM);
    runningCounterView = text("导出中 1 / " + totalCount, 20f, AppStyle.INK);
    AppStyle.setNumericTypeface(runningCounterView, AppStyle.FONT_BOLD);
    runningCounterView.setTag("batch_export.running.counter");
    pHead.addView(runningCounterView, new LinearLayout.LayoutParams(0, -2, 1f));

    runningPctView = text("0%", 13f, AppStyle.MUTED);
    AppStyle.setNumericTypeface(runningPctView, AppStyle.FONT_BOLD);
    runningPctView.setTag("batch_export.running.pct");
    pHead.addView(runningPctView, new LinearLayout.LayoutParams(-2, -2));
    col.addView(pHead, new LinearLayout.LayoutParams(-1, -2));

    gap(col, 8);

    View track = new View(getContext());
    progressDrawable = ImportProgressDrawable.compactTrack(getContext());
    track.setBackground(progressDrawable);
    col.addView(track, new LinearLayout.LayoutParams(-1, dp(8)));

    gap(col, 7);

    LinearLayout subRow = row();
    runningDoneView = text("已完成 0 张", 11.5f, AppStyle.MUTED);
    AppStyle.setNumericTypeface(runningDoneView);
    subRow.addView(runningDoneView, new LinearLayout.LayoutParams(0, -2, 1f));

    runningTimeView = text("已用时 0.0s", 11.5f, AppStyle.MUTED);
    AppStyle.setNumericTypeface(runningTimeView);
    subRow.addView(runningTimeView, new LinearLayout.LayoutParams(-2, -2));
    col.addView(subRow, new LinearLayout.LayoutParams(-1, -2));

    gap(col, 14);

    // Current photo card
    LinearLayout photoCard = row();
    photoCard.setGravity(Gravity.CENTER_VERTICAL);
    photoCard.setPadding(dp(10), dp(10), dp(12), dp(10));
    GradientDrawable cardBg = AppStyle.shape(getContext(), AppStyle.CONTROL, 16f, false);
    cardBg.setStroke(Math.max(1, dp(.8f)), AppStyle.OUTLINE);
    photoCard.setBackground(cardBg);

    currentThumbView = new ImageView(getContext());
    currentThumbView.setScaleType(ImageView.ScaleType.CENTER_CROP);
    currentThumbView.setBackgroundColor(AppStyle.BG);
    currentThumbView.setClipToOutline(true);
    currentThumbView.setOutlineProvider(
        new ViewOutlineProvider() {
          @Override
          public void getOutline(View view, Outline outline) {
            outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(10));
          }
        });
    LinearLayout.LayoutParams thumbLp = new LinearLayout.LayoutParams(dp(58), dp(58));
    thumbLp.rightMargin = dp(12);
    photoCard.addView(currentThumbView, thumbLp);

    LinearLayout meta = column();
    currentNameView = text("", 13.5f, AppStyle.INK);
    AppStyle.setTypeface(currentNameView, AppStyle.FONT_BOLD);
    currentNameView.setSingleLine(true);
    currentNameView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
    currentNameView.setTag("batch_export.running.filename");
    meta.addView(currentNameView);

    currentRecipeView = text("", 11f, AppStyle.MUTED);
    AppStyle.setTypeface(currentRecipeView, AppStyle.FONT_SEMIBOLD);
    currentRecipeView.setSingleLine(true);
    currentRecipeView.setEllipsize(TextUtils.TruncateAt.END);
    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
    rLp.topMargin = dp(4);
    meta.addView(currentRecipeView, rLp);

    currentStageView = text("正在读取原片与配方…", 11f, AppStyle.GOLD);
    AppStyle.setTypeface(currentStageView, AppStyle.FONT_SEMIBOLD);
    currentStageView.setSingleLine(true);
    currentStageView.setEllipsize(TextUtils.TruncateAt.END);
    LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-1, -2);
    stLp.topMargin = dp(4);
    meta.addView(currentStageView, stLp);

    photoCard.addView(meta, new LinearLayout.LayoutParams(0, -2, 1f));
    col.addView(photoCard, new LinearLayout.LayoutParams(-1, -2));
    return col;
  }

  private LinearLayout buildRunningFooter() {
    LinearLayout footer = row();
    stopButton = text("停止", 13.5f, AppStyle.DANGER);
    stopButton.setTag("batch_export.stop");
    AppStyle.setTypeface(stopButton, AppStyle.FONT_BOLD);
    stopButton.setGravity(Gravity.CENTER);
    stopButton.setSingleLine(true);
    stopButton.setEllipsize(TextUtils.TruncateAt.END);
    GradientDrawable bg = AppStyle.shape(getContext(), AppStyle.ACCENT_SOFT, 14f, false);
    bg.setStroke(Math.max(1, dp(.9f)), AppStyle.ACCENT_BORDER);
    GradientDrawable mask = AppStyle.shape(getContext(), Color.WHITE, 14f, false);
    stopButton.setBackground(
        new RippleDrawable(ColorStateList.valueOf(AppStyle.RIPPLE), bg, mask));
    stopButton.setOnClickListener(
        v -> {
          if (stage != Stage.RUNNING || stopRequested) return;
          stopRequested = true;
          stopButton.setEnabled(false);
          stopButton.setAlpha(0.55f);
          stopButton.setText("保存当前照片后停止…");
          listener.onRequestStop();
        });
    footer.addView(stopButton, new LinearLayout.LayoutParams(-1, dp(AppStyle.TOUCH_PRIMARY)));
    return footer;
  }

  private LinearLayout buildSummarySection() {
    LinearLayout col = column();
    col.setGravity(Gravity.CENTER_HORIZONTAL);
    col.setPadding(0, dp(4), 0, 0);

    summaryIconWrap = new FrameLayout(getContext());
    summaryIconView = new ImageView(getContext());
    summaryIconWrap.addView(
        summaryIconView, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
    LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(48), dp(48));
    iconLp.bottomMargin = dp(10);
    col.addView(summaryIconWrap, iconLp);

    summaryTitleView = text("", 18f, AppStyle.INK);
    AppStyle.setTypeface(summaryTitleView, AppStyle.FONT_BOLD);
    summaryTitleView.setGravity(Gravity.CENTER);
    summaryTitleView.setTag("batch_export.summary.title");
    col.addView(summaryTitleView, new LinearLayout.LayoutParams(-1, -2));

    summaryMetaView = text("", 12f, AppStyle.MUTED);
    summaryMetaView.setGravity(Gravity.CENTER);
    summaryMetaView.setLineSpacing(dp(3), 1f);
    LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-1, -2);
    mLp.topMargin = dp(4);
    col.addView(summaryMetaView, mLp);

    gap(col, 14);

    LinearLayout stats = row();
    statOkCell = column();
    statRemainCell = column();
    statFailCell = column();
    statOkView = initStatCell(stats, statOkCell, "成功", 0, "batch_export.stat.ok");
    statRemainView = initStatCell(stats, statRemainCell, "未导出", dp(8), "batch_export.stat.remain");
    statFailView = initStatCell(stats, statFailCell, "失败", dp(8), "batch_export.stat.fail");
    col.addView(stats, new LinearLayout.LayoutParams(-1, -2));

    failListContainer = column();
    GradientDrawable failBg = AppStyle.shape(getContext(), AppStyle.CONTROL, 13f, false);
    failBg.setStroke(Math.max(1, dp(.8f)), AppStyle.OUTLINE);
    failListContainer.setBackground(failBg);
    failListContainer.setVisibility(View.GONE);
    LinearLayout.LayoutParams flLp = new LinearLayout.LayoutParams(-1, -2);
    flLp.topMargin = dp(12);
    col.addView(failListContainer, flLp);

    return col;
  }

  private TextView initStatCell(
      LinearLayout parent, LinearLayout cell, String label, int leftMarginPx, String tag) {
    cell.setTag(tag);
    cell.setGravity(Gravity.CENTER_HORIZONTAL);
    cell.setPadding(dp(8), dp(10), dp(8), dp(10));
    TextView num = text("0", 18f, AppStyle.INK);
    num.setGravity(Gravity.CENTER);
    AppStyle.setNumericTypeface(num, AppStyle.FONT_BOLD);
    cell.addView(num, new LinearLayout.LayoutParams(-2, -2));
    TextView lbl = text(label, 11f, AppStyle.MUTED);
    LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(-2, -2);
    lLp.topMargin = dp(2);
    cell.addView(lbl, lLp);
    LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1f);
    cp.leftMargin = leftMarginPx;
    parent.addView(cell, cp);
    return num;
  }

  private LinearLayout buildSummaryFooter() {
    LinearLayout footer = row();
    footer.setGravity(Gravity.CENTER_VERTICAL);
    summarySecondaryButton =
        sheetButton(
            "完成",
            "batch_export.summary.secondary",
            AppStyle.INK,
            AppStyle.CONTROL,
            false,
            this::dismiss);
    footer.addView(summarySecondaryButton, new LinearLayout.LayoutParams(0, dp(AppStyle.TOUCH_PRIMARY), 1f));

    summaryPrimaryButton =
        sheetButton(
            "完成",
            "batch_export.summary.done",
            AppStyle.ON_PRIMARY,
            AppStyle.PRIMARY,
            true,
            this::onSummaryPrimaryClick);
    LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(0, dp(AppStyle.TOUCH_PRIMARY), 1f);
    pp.leftMargin = dp(10);
    footer.addView(summaryPrimaryButton, pp);
    return footer;
  }

  private TextView sheetButton(
      String label, String tag, int ink, int fill, boolean bold, Runnable onClick) {
    TextView btn = text(label, 13.5f, ink);
    btn.setTag(tag);
    AppStyle.setTypeface(btn, bold ? AppStyle.FONT_BOLD : AppStyle.FONT_SEMIBOLD);
    btn.setGravity(Gravity.CENTER);
    btn.setSingleLine(true);
    btn.setEllipsize(TextUtils.TruncateAt.END);
    btn.setPadding(dp(10), 0, dp(10), 0);
    GradientDrawable bg = AppStyle.shape(getContext(), fill, 14f, false);
    GradientDrawable mask = AppStyle.shape(getContext(), Color.WHITE, 14f, false);
    btn.setBackground(new RippleDrawable(ColorStateList.valueOf(AppStyle.RIPPLE), bg, mask));
    btn.setOnClickListener(v -> onClick.run());
    return btn;
  }

  private void refreshConfirmEstimate() {
    long[] range = BatchExportPolicy.estimateTotalBytesRange(totalCount, jpegQuality);
    boolean enough = BatchExportPolicy.hasEnoughStorage(usableStorageBytes, range[1]);
    String rangeStr = BatchExportPolicy.formatMbRange(range[0], range[1]);
    sizeEstimateView.setText(
        usableStorageBytes < 0 ? rangeStr : rangeStr + (enough ? " · 空间充足" : " · 空间不足"));
    sizeEstimateView.setTextColor(enough ? AppStyle.INK : AppStyle.DANGER);
    startButton.setEnabled(enough);
    startButton.setAlpha(enough ? 1f : 0.45f);
  }

  private void applyStage(Stage next, boolean animateResize) {
    stage = next;
    scroll.scrollTo(0, 0);
    boolean isConfirm = next == Stage.CONFIRM;
    boolean isRunning = next == Stage.RUNNING;
    boolean isSummary = next == Stage.SUMMARY;

    Window window = getWindow();
    if (window != null) {
      int keepAwake = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
      if (isRunning) window.addFlags(keepAwake);
      else window.clearFlags(keepAwake);
    }
    headerRow.setVisibility(isSummary ? View.GONE : View.VISIBLE);
    confirmSection.setVisibility(isConfirm ? View.VISIBLE : View.GONE);
    confirmFooter.setVisibility(isConfirm ? View.VISIBLE : View.GONE);
    runningSection.setVisibility(isRunning ? View.VISIBLE : View.GONE);
    runningFooter.setVisibility(isRunning ? View.VISIBLE : View.GONE);
    summarySection.setVisibility(isSummary ? View.VISIBLE : View.GONE);
    summaryFooter.setVisibility(isSummary ? View.VISIBLE : View.GONE);

    setCancelable(!isRunning);
    setCanceledOnTouchOutside(!isRunning);
    sheetHost.setDismissible(!isRunning);
    sheetHost.setDragEnabled(!isRunning);
    progressDrawable.setAnimating(isRunning);
    if (isConfirm) {
      subtitleView.setText(String.format(Locale.CHINA, "已选 %d 张 · JPEG", totalCount));
    } else if (isRunning) {
      subtitleView.setText(
          String.format(Locale.CHINA, "保存至 Pictures / %s", activity.getString(R.string.app_name)));
      stopRequested = false;
      stopButton.setEnabled(true);
      stopButton.setAlpha(1f);
      stopButton.setText("停止");
    }
    if (isShowing()) resize(animateResize);
  }

  boolean canStart() {
    return isShowing() && !closed && !sheetHost.isDismissing()
        && ((stage == Stage.CONFIRM && startButton.isEnabled())
            || (stage == Stage.SUMMARY && canContinue));
  }

  void enterRunning(int runTotal) {
    applyStage(Stage.RUNNING, true);
    updateProgress(1, runTotal, 0, 0, 0f, 0, "", "", "正在读取原片与配方…", null);
  }

  void updateProgress(
      int currentIndex1Based,
      int runTotal,
      int completedCount,
      int failedCount,
      float overallFraction,
      double elapsedSeconds,
      String fileName,
      String recipeLine,
      String stageText,
      Bitmap thumb) {
    if (closed || stage != Stage.RUNNING) return;
    runningCounterView.setText(
        String.format(Locale.CHINA, "导出中 %d / %d", currentIndex1Based, runTotal));
    int pct = Math.max(0, Math.min(100, Math.round(overallFraction * 100f)));
    runningPctView.setText(String.format(Locale.US, "%d%%", pct));
    progressDrawable.setFraction(Math.max(0f, Math.min(1f, overallFraction)));
    String doneText =
        failedCount > 0
            ? String.format(Locale.CHINA, "已完成 %d 张 · 失败 %d", completedCount, failedCount)
            : String.format(Locale.CHINA, "已完成 %d 张", completedCount);
    runningDoneView.setText(doneText);
    runningTimeView.setText(
        String.format(Locale.US, "已用时 %.1fs", Math.max(0.0, elapsedSeconds)));
    if (fileName != null) currentNameView.setText(fileName);
    if (recipeLine != null) currentRecipeView.setText(recipeLine);
    if (stageText != null) currentStageView.setText(stageText);
    currentThumbView.setImageBitmap(thumb != null && !thumb.isRecycled() ? thumb : null);
  }

  void showSummary(
      BatchExportQueue<?> queue, List<FailureItem> failures, List<String> reducedNames) {
    if (closed || stage != Stage.RUNNING) return;
    int ok = queue.succeededCount();
    int rem = queue.remainingCount();
    int fail = failures.size();
    anyExported = ok > 0;
    boolean stopped = rem > 0;
    boolean hasFail = fail > 0;

    GradientDrawable circle = new GradientDrawable();
    circle.setShape(GradientDrawable.OVAL);
    if (hasFail) {
      circle.setColor(AppStyle.ACCENT_SOFT);
      summaryIconView.setImageResource(R.drawable.ic_ui_info);
      summaryIconView.setImageTintList(ColorStateList.valueOf(AppStyle.GOLD));
    } else if (stopped) {
      circle.setColor(AppStyle.CONTROL);
      circle.setStroke(Math.max(1, dp(.9f)), AppStyle.OUTLINE);
      summaryIconView.setImageResource(R.drawable.ic_ui_close);
      summaryIconView.setImageTintList(ColorStateList.valueOf(AppStyle.INK));
    } else {
      circle.setColor(AppStyle.isLight() ? 0x242d8f4e : 0x286bbd78);
      summaryIconView.setImageResource(R.drawable.ic_material_check);
      summaryIconView.setImageTintList(
          ColorStateList.valueOf(AppStyle.isLight() ? 0xff2d8f4e : 0xff6bbd78));
    }
    summaryIconWrap.setBackground(circle);

    if (stopped) {
      summaryTitleView.setText("已停止导出");
    } else if (hasFail) {
      summaryTitleView.setText(String.format(Locale.CHINA, "%d 张未能导出", fail));
    } else {
      summaryTitleView.setText(String.format(Locale.CHINA, "已导出 %d 张照片", ok));
    }
    String details = "";
    if (ok > 0) {
      String size = android.text.format.Formatter.formatShortFileSize(getContext(), queue.totalBytes());
      details = String.format(Locale.US, "已保存至 Pictures / %s · %.1f 秒 · %s",
          activity.getString(R.string.app_name), Math.max(0.1, queue.elapsedSeconds()), size);
    }
    if (!reducedNames.isEmpty()) {
      details += "\n已缩小尺寸 · " + TextUtils.join("、", reducedNames);
    }
    summaryMetaView.setText(details);
    summaryMetaView.setVisibility(details.isEmpty() ? View.GONE : View.VISIBLE);
    statOkCell.setVisibility(hasFail || stopped ? View.VISIBLE : View.GONE);
    statOkView.setText(String.valueOf(ok));
    statRemainView.setText(String.valueOf(rem));
    statFailView.setText(String.valueOf(fail));
    statFailView.setTextColor(hasFail ? AppStyle.DANGER : AppStyle.INK);
    statRemainCell.setVisibility(rem > 0 ? View.VISIBLE : View.GONE);
    statFailCell.setVisibility(fail > 0 ? View.VISIBLE : View.GONE);

    failListContainer.removeAllViews();
    if (hasFail) {
      failListContainer.setVisibility(View.VISIBLE);
      for (int i = 0; i < failures.size(); i++) {
        FailureItem item = failures.get(i);
        LinearLayout row = row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(11), dp(9), dp(11), dp(9));

        ImageView thumb = new ImageView(getContext());
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setBackgroundColor(AppStyle.BG);
        thumb.setClipToOutline(true);
        thumb.setOutlineProvider(
            new ViewOutlineProvider() {
              @Override
              public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(7));
              }
            });
        if (item.thumbnail != null && !item.thumbnail.isRecycled()) {
          thumb.setImageBitmap(item.thumbnail);
        } else {
          thumb.setVisibility(View.GONE);
        }
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(dp(34), dp(34));
        tLp.rightMargin = dp(10);
        row.addView(thumb, tLp);

        LinearLayout col = column();
        TextView name = text(item.fileName, 12f, AppStyle.INK);
        AppStyle.setTypeface(name, AppStyle.FONT_BOLD);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        col.addView(name);
        TextView reason = text(item.reason, 11f, AppStyle.DANGER);
        reason.setSingleLine(true);
        reason.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
        rLp.topMargin = dp(2);
        col.addView(reason, rLp);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        failListContainer.addView(row, new LinearLayout.LayoutParams(-1, -2));

        if (i < failures.size() - 1) {
          View div = new View(getContext());
          div.setBackgroundColor(AppStyle.DIVIDER);
          failListContainer.addView(div, new LinearLayout.LayoutParams(-1, Math.max(1, dp(.75f))));
        }
      }
    } else {
      failListContainer.setVisibility(View.GONE);
    }

    int pendingCount = queue.pendingCount();
    canContinue = pendingCount > 0;
    LinearLayout.LayoutParams primLp =
        (LinearLayout.LayoutParams) summaryPrimaryButton.getLayoutParams();
    if (pendingCount > 0) {
      summarySecondaryButton.setVisibility(View.VISIBLE);
      summarySecondaryButton.setText("完成");
      String action = stopped ? "继续导出" : "重试";
      summaryPrimaryButton.setText(
          getContext().getResources().getConfiguration().fontScale > 1.3f
              ? action
              : String.format(Locale.CHINA, "%s (%d)", action, pendingCount));
      primLp.leftMargin = dp(10);
    } else {
      summarySecondaryButton.setVisibility(View.GONE);
      summaryPrimaryButton.setText("完成");
      primLp.leftMargin = 0;
    }
    summaryPrimaryButton.setLayoutParams(primLp);

    applyStage(Stage.SUMMARY, true);
  }

  private void onSummaryPrimaryClick() {
    if (stage != Stage.SUMMARY || closed || sheetHost.isDismissing()) return;
    if (canContinue) listener.onStartBatch(jpegQuality);
    else dismiss();
  }

  @Override
  public void show() {
    Window w = getWindow();
    if (w != null) w.setWindowAnimations(0);
    super.show();
    sheetHost.configureWindow(getWindow());
    activity.getWindow().getDecorView().addOnLayoutChangeListener(windowChanged);
    resize(false);
    sheetHost.animateEnter();
  }

  @Override
  public void dismiss() {
    if (stage == Stage.RUNNING || closed) return;
    sheetHost.dismissAnimated();
  }

  void forceDismissOnDestroy() {
    stage = Stage.SUMMARY;
    if (isShowing()) super.dismiss();
  }

  private void resize(boolean animate) {
    if (!isShowing()) return;
    int width = FoldableUi.visibleWindowWidthPx(activity);
    Rect visible = new Rect();
    activity.getWindow().getDecorView().getWindowVisibleDisplayFrame(visible);
    int height = visible.height();
    if (width <= 0 || height <= 0) {
      width = getContext().getResources().getDisplayMetrics().widthPixels;
      height = getContext().getResources().getDisplayMetrics().heightPixels - dp(48);
    }
    int maxDp = FoldableLayout.exportSheetMaxDp(FoldableUi.windowWidthDp(activity));
    int windowWidth = FoldableUi.floatingSheetWidthPx(getContext(), Math.max(dp(200), width), maxDp);
    int contentWidth = Math.max(1, windowWidth - root.getPaddingLeft() - root.getPaddingRight());
    int exactW = View.MeasureSpec.makeMeasureSpec(contentWidth, View.MeasureSpec.EXACTLY);
    int unspecH = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
    // The grip overlays the card. Count only the body padding and the actual footer gap.
    int natural = root.getPaddingTop() + root.getPaddingBottom() + dp(4);
    if (headerRow.getVisibility() == View.VISIBLE) {
      headerRow.measure(exactW, unspecH);
      natural += headerRow.getMeasuredHeight();
    }
    View activeBody =
        stage == Stage.CONFIRM
            ? confirmSection
            : (stage == Stage.RUNNING ? runningSection : summarySection);
    View activeFooter =
        stage == Stage.CONFIRM
            ? confirmFooter
            : (stage == Stage.RUNNING ? runningFooter : summaryFooter);
    activeBody.measure(exactW, unspecH);
    activeFooter.measure(exactW, unspecH);
    natural += activeBody.getMeasuredHeight() + dp(24) + activeFooter.getMeasuredHeight();
    boolean stacked =
        stage == Stage.CONFIRM && qualityBar.getOrientation() == LinearLayout.VERTICAL;
    int maxHeight =
        Math.min(
            Math.max(dp(260), height - dp(FoldableUi.FLOATING_SHEET_MARGIN_DP * 2 + 12)),
            dp(stacked ? 720 : 580));
    int windowHeight = Math.min(maxHeight, natural);
    if (animate) sheetHost.animateCardSize(windowWidth, windowHeight);
    else sheetHost.setCardSize(windowWidth, windowHeight);
  }

  @Override
  protected void onStop() {
    closed = true;
    sheetHost.cancelAnimations();
    qualityBar.cancelAnimations();
    progressDrawable.setAnimating(false);
    activity.getWindow().getDecorView().removeOnLayoutChangeListener(windowChanged);
    listener.onFinishedDismiss(anyExported);
    super.onStop();
  }
}
