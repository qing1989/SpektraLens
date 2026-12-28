// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.DynamicDrawableSpan;
import android.text.style.ImageSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.Deflater;

final class ExportSheet extends Dialog {
  interface Listener {
    boolean export(ExportOptions options);

    /** Persists the user's HDR export preference; called only when the row is enabled. */
    default void onHdrChanged(boolean enabled) {}

    /** Persists the HDR container choice: false = JPEG, true = Apple-compatible HEIC. */
    default void onHdrContainerChanged(boolean heic) {}
  }

  private final Activity activity;
  private final Listener listener;
  private final boolean hdrSupported;
  private final boolean hdrFilmSupported;
  private boolean hdr;
  private boolean hdrHeic;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService estimator = Executors.newSingleThreadExecutor();
  private final TextView[] formatButtons = new TextView[3], qualityButtons = new TextView[3];
  private final int[] qualities = {
    ExportOptions.HIGH, ExportOptions.RECOMMENDED, ExportOptions.COMPACT
  };
  private final long[][] estimates = new long[3][];
  private final long[] jpegSampleBytes = new long[3];
  private long[] pngEstimate;
  private long tiffBytes;
  private int sampleWidth, sampleHeight, outputWidth, outputHeight;
  private double pngRatio;
  private volatile boolean closed;
  private final View.OnLayoutChangeListener windowChanged =
      (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
        if (!closed && (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop))
          resize(false);
      };
  private LinearLayout root, header, qualityPanel, idleFooter, progressFooter, hdrRow, hdrFormatPanel;
  private LinearLayout content;
  private FloatingSheetHost sheetHost;
  private SlidingTabBar formatBar, qualityBar, hdrFormatBar;
  private TextView dimensionsText;
  private TextView lossless, description, size, sizeNote, share, saveButton, cancelButton, progressLabel;
  private TextView progressMeta, hdrNote;
  private Switch hdrSwitch;
  private View progressBar, progressDot;
  private ImportProgressDrawable progressDrawable;
  private ValueAnimator progressAnimator, dotAnimator;
  private float progressFraction;
  private int format = ExportOptions.JPEG, quality = ExportOptions.RECOMMENDED;
  private boolean estimationFinished, submitted, exporting;

  ExportSheet(
      Activity activity, String dimensions, int outputWidth, int outputHeight,
      Bitmap preview, boolean hdrSupported, boolean hdrFilmSupported, boolean hdrEnabled,
      boolean hdrHeicEnabled, Listener listener) {
    super(activity);
    this.activity = activity;
    this.listener = listener;
    this.hdrSupported = hdrSupported;
    this.hdrFilmSupported = hdrFilmSupported;
    this.hdr = hdrSupported && hdrEnabled;
    this.hdrHeic = hdr && hdrHeicEnabled && ExportOptions.HDR_HEIC_READY;
    requestWindowFeature(Window.FEATURE_NO_TITLE);
    Haptics.install(getWindow());
    setCanceledOnTouchOutside(true);
    build(dimensions);
    estimate(preview, outputWidth, outputHeight);
  }

  private int dp(float value) {
    return AppStyle.dp(getContext(), value);
  }

  private LinearLayout column() {
    LinearLayout column = new LinearLayout(getContext());
    column.setOrientation(LinearLayout.VERTICAL);
    return column;
  }

  private TextView text(String label, int type, int color) {
    TextView text = new TextView(getContext());
    text.setText(label);
    text.setTextSize(type);
    text.setTextColor(color);
    text.setIncludeFontPadding(false);
    AppStyle.setTypeface(text, AppStyle.FONT_REGULAR);
    return text;
  }

  private TextView action(String label, String tag, int color, int fill, Runnable action) {
    TextView button = text(label, AppStyle.TYPE_TITLE, color);
    button.setTag(tag);
    button.setSingleLine(true);
    button.setGravity(Gravity.CENTER);
    button.setMinHeight(dp(AppStyle.TOUCH_MIN));
    button.setPadding(dp(12), dp(12), dp(12), dp(12));
    button.setFocusable(true);
    button.setOnClickListener(view -> action.run());
    AppStyle.pillAction(button, color, fill);
    return button;
  }

  private void gap(LinearLayout parent, int height) {
    parent.addView(new View(getContext()), new LinearLayout.LayoutParams(1, dp(height)));
  }

  private void styleCloseButton(boolean active) {
    if (active) {
      cancelButton.setText("");
      cancelButton.setContentDescription("取消");
      cancelButton.setOnClickListener(view -> dismiss());
      cancelButton.setClickable(true);
      cancelButton.setFocusable(true);
      AppStyle.stylePlayIconButton(
          cancelButton,
          R.drawable.ic_ui_close,
          UiPolishPolicy.ICON_CLOSE_DP,
          UiPolishPolicy.PLAY_EXPORT_CLOSE_DP * .5f,
          AppStyle.CONTROL,
          AppStyle.INK,
          true,
          4);
      LinearLayout.LayoutParams lp =
          new LinearLayout.LayoutParams(
              dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP), dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP));
      cancelButton.setLayoutParams(lp);
    } else {
      cancelButton.setBackground(null);
      cancelButton.setPadding(dp(8), 0, dp(4), 0);
      cancelButton.setText("请稍候");
      cancelButton.setTextSize(AppStyle.TYPE_LABEL);
      cancelButton.setTextColor(AppStyle.MUTED);
      cancelButton.setOnClickListener(null);
      cancelButton.setClickable(false);
      cancelButton.setFocusable(false);
      cancelButton.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
    }
  }

  private void build(String dimensions) {
    root = column();
    root.setPadding(dp(18), dp(24), dp(18), dp(18));
    root.setBackground(
        AppStyle.shape(getContext(), AppStyle.SURFACE, UiPolishPolicy.PLAY_SHEET_R_DP, true));
    root.setClipToOutline(true);

    header = new LinearLayout(getContext());
    header.setGravity(Gravity.CENTER_VERTICAL);
    TextView title = text("导出照片", AppStyle.TYPE_HEADING, AppStyle.INK);
    AppStyle.setTypeface(title, AppStyle.FONT_BOLD);
    header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    cancelButton = text("", AppStyle.TYPE_BODY, AppStyle.INK);
    cancelButton.setTag("export.cancel");
    cancelButton.setGravity(Gravity.CENTER);
    header.addView(cancelButton);
    styleCloseButton(true);
    root.addView(header);
    dimensionsText = text("原尺寸 · " + dimensions, AppStyle.TYPE_MICRO, AppStyle.MUTED);
    AppStyle.setNumericTypeface(dimensionsText);
    dimensionsText.setTag("export.dimensions");
    root.addView(dimensionsText);

    progressFooter = column();
    progressFooter.setTag("export.progress");
    progressFooter.setVisibility(View.GONE);
    progressFooter.setPadding(0, dp(12), 0, 0);
    LinearLayout progressStatusRow = new LinearLayout(getContext());
    progressStatusRow.setOrientation(LinearLayout.HORIZONTAL);
    progressStatusRow.setGravity(Gravity.CENTER_VERTICAL);
    progressDot = new View(getContext());
    progressDot.setTag("export.progress.dot");
    progressDot.setBackground(buildProgressDotDrawable());
    LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(12), dp(12));
    dotParams.rightMargin = dp(5);
    progressStatusRow.addView(progressDot, dotParams);
    progressLabel = text("正在导出照片…", AppStyle.TYPE_BODY, AppStyle.INK);
    AppStyle.setTypeface(progressLabel, AppStyle.FONT_MEDIUM);
    progressLabel.setTag("export.progress.label");
    progressStatusRow.addView(progressLabel, new LinearLayout.LayoutParams(0, -2, 1));
    progressMeta = text("", AppStyle.TYPE_MICRO, AppStyle.MUTED);
    AppStyle.setTypeface(progressMeta, AppStyle.FONT_MEDIUM);
    AppStyle.setNumericTypeface(progressMeta);
    progressMeta.setTag("export.progress.meta");
    progressStatusRow.addView(progressMeta, new LinearLayout.LayoutParams(-2, -2));
    progressFooter.addView(progressStatusRow, new LinearLayout.LayoutParams(-1, -2));
    gap(progressFooter, 8);
    progressBar = new View(getContext());
    progressBar.setTag("export.progress.bar");
    progressDrawable = ImportProgressDrawable.compactTrack(getContext());
    progressBar.setBackground(progressDrawable);
    progressBar.setContentDescription("导出进度");
    progressFooter.addView(progressBar, new LinearLayout.LayoutParams(-1, dp(6)));
    root.addView(progressFooter);

    gap(root, 6);

    ScrollView scroll = new ScrollView(getContext());
    scroll.setVerticalScrollBarEnabled(false);
    scroll.setClipToPadding(false);
    content = column();
    content.setPadding(0, dp(12), 0, dp(12));
    scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
    root.addView(
        AppStyle.wrapScrollFade(getContext(), scroll, AppStyle.SURFACE, 26, 26, false),
        new LinearLayout.LayoutParams(-1, 0, 1));
    content.addView(heading("文件格式"));
    gap(content, 10);
    String[] formats = {"JPEG\n8 位", "PNG\n16 位", "TIFF\n16 位"};
    formatBar =
        new SlidingTabBar(getContext(), SlidingTabBar.Variant.EXPORT_RAIL)
            .setRadioSemantics(true)
            .setAdaptiveVertical(true);
    formatBar.setItems(
        formats,
        format,
        selected -> {
          if (format == selected) return;
          boolean wasJpeg = format == ExportOptions.JPEG;
          format = selected;
          formatBar.select(selected, true);
          boolean nowJpeg = format == ExportOptions.JPEG;
          refresh(wasJpeg != nowJpeg);
          resize(true);
        });
    for (int index = 0; index < formats.length; index++) {
      formatBar.setItemTag(index, "export.format." + index);
      formatButtons[index] = formatBar.getTabView(index);
    }
    content.addView(formatBar, new LinearLayout.LayoutParams(-1, -2));
    gap(content, 20);

    qualityPanel = column();
    qualityPanel.setTag("export.quality");
    qualityPanel.addView(heading("JPEG 画质"));
    gap(qualityPanel, 10);
    String[] qualityLabels = new String[qualities.length];
    int initialQualityIdx = 1;
    for (int index = 0; index < qualities.length; index++) {
      qualityLabels[index] = ExportOptions.qualityLabel(qualities[index]);
      if (qualities[index] == quality) initialQualityIdx = index;
    }
    qualityBar =
        new SlidingTabBar(getContext(), SlidingTabBar.Variant.EXPORT_RAIL)
            .setRadioSemantics(true)
            .setAdaptiveVertical(true)
            .setTabTextSizeSp(AppStyle.TYPE_BODY);
    qualityBar.setItems(
        qualityLabels,
        initialQualityIdx,
        index -> {
          int selected = qualities[index];
          if (quality == selected) return;
          quality = selected;
          qualityBar.select(index, true);
          refresh(false);
        });
    for (int index = 0; index < qualities.length; index++) {
      qualityBar.setItemTag(index, "export.quality." + qualities[index]);
      qualityButtons[index] = qualityBar.getTabView(index);
    }
    qualityPanel.addView(qualityBar, new LinearLayout.LayoutParams(-1, -2));
    gap(qualityPanel, 10);
    description = text("", AppStyle.TYPE_BODY, AppStyle.MUTED);
    qualityPanel.addView(description);

    hdrRow = new LinearLayout(getContext());
    hdrRow.setOrientation(LinearLayout.HORIZONTAL);
    hdrRow.setGravity(Gravity.CENTER_VERTICAL);
    hdrRow.setTag("export.hdr");
    hdrRow.setPadding(0, dp(14), 0, 0);
    TextView hdrLabel = text("HDR 高光", AppStyle.TYPE_BODY, AppStyle.VALUE);
    AppStyle.setTypeface(hdrLabel, AppStyle.FONT_MEDIUM);
    hdrLabel.setTag("export.hdr.label");
    hdrRow.addView(hdrLabel, new LinearLayout.LayoutParams(0, -2, 1));
    hdrSwitch = new Switch(getContext());
    AppStyle.styleSwitch(hdrSwitch);
    hdrSwitch.setTag("export.hdr.switch");
    hdrSwitch.setChecked(hdr);
    hdrSwitch.setEnabled(hdrSupported && ExportOptions.HDR_ENCODING_READY);
    hdrSwitch.setOnCheckedChangeListener(
        (view, checked) -> {
          if (hdr == checked) return;
          hdr = checked;
          listener.onHdrChanged(checked);
          refresh();
        });
    hdrRow.addView(hdrSwitch, new LinearLayout.LayoutParams(-2, -2));
    qualityPanel.addView(hdrRow);
    hdrNote = text("", AppStyle.TYPE_LABEL, AppStyle.MUTED);
    hdrNote.setTag("export.hdr.note");
    hdrNote.setLineSpacing(dp(3), 1);
    qualityPanel.addView(hdrNote);

    if (ExportOptions.HDR_CONTAINER_UI_VISIBLE) {
      hdrFormatPanel = column();
      hdrFormatPanel.setTag("export.hdr.format");
      hdrFormatPanel.setPadding(0, dp(10), 0, 0);
      hdrFormatPanel.addView(heading("HDR 格式"));
      gap(hdrFormatPanel, 8);
      hdrFormatBar =
          new SlidingTabBar(getContext(), SlidingTabBar.Variant.EXPORT_RAIL)
              .setRadioSemantics(true)
              .setAdaptiveVertical(true)
              .setTabTextSizeSp(AppStyle.TYPE_LABEL);
      String[] hdrFormats = {"通用 · JPEG", "Apple · HEIC"};
      hdrFormatBar.setItems(
          hdrFormats,
          hdrHeic ? 1 : 0,
          index -> {
            if (index == 1 && !ExportOptions.HDR_HEIC_READY) {
              hdrFormatBar.select(0, true);
              return;
            }
            boolean heic = index == 1;
            if (hdrHeic == heic) return;
            hdrHeic = heic;
            listener.onHdrContainerChanged(heic);
            refresh();
          });
      hdrFormatBar.setItemTag(0, "export.hdr.format.jpeg");
      hdrFormatBar.setItemTag(1, "export.hdr.format.heic");
      hdrFormatBar.getTabView(1).setEnabled(ExportOptions.HDR_HEIC_READY);
      hdrFormatBar.getTabView(1).setAlpha(ExportOptions.HDR_HEIC_READY ? 1f : .45f);
      hdrFormatPanel.addView(hdrFormatBar, new LinearLayout.LayoutParams(-1, -2));
      qualityPanel.addView(hdrFormatPanel);
    }
    content.addView(qualityPanel);

    lossless = text("无损输出\n保留 16 位色深，适合后续编辑", AppStyle.TYPE_BODY, AppStyle.MUTED);
    lossless.setTag("export.lossless");
    lossless.setLineSpacing(dp(6), 1);
    content.addView(lossless);
    gap(content, 16);
    boolean stackEstimate =
        getContext().getResources().getConfiguration().fontScale >= 1.25f
            || FoldableUi.windowWidthDp(activity) < 320;
    LinearLayout estBox = new LinearLayout(getContext());
    estBox.setOrientation(stackEstimate ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
    if (!stackEstimate) estBox.setGravity(Gravity.CENTER_VERTICAL);
    estBox.setPadding(0, dp(6), 0, dp(6));
    LinearLayout leftCol = column();
    TextView estLabel = text("预计大小", AppStyle.TYPE_MICRO, AppStyle.MUTED);
    AppStyle.setTypeface(estLabel, AppStyle.FONT_SEMIBOLD);
    leftCol.addView(estLabel);
    sizeNote = text("", AppStyle.TYPE_MICRO, AppStyle.MUTED);
    AppStyle.setNumericTypeface(sizeNote);
    sizeNote.setLineSpacing(dp(2), 1);
    LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(-1, -2);
    noteLp.topMargin = dp(3);
    leftCol.addView(sizeNote, noteLp);
    if (stackEstimate) {
      estBox.addView(leftCol, new LinearLayout.LayoutParams(-1, -2));
    } else {
      LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, -2, 1f);
      leftLp.rightMargin = dp(10);
      estBox.addView(leftCol, leftLp);
    }
    size = text("", AppStyle.TYPE_BODY, AppStyle.INK);
    AppStyle.setNumericTypeface(size, AppStyle.FONT_SEMIBOLD);
    size.setSingleLine(true);
    size.setTag("export.estimate");
    if (stackEstimate) {
      LinearLayout.LayoutParams sizeLp = new LinearLayout.LayoutParams(-2, -2);
      sizeLp.topMargin = dp(6);
      estBox.addView(size, sizeLp);
    } else {
      size.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
      estBox.addView(size, new LinearLayout.LayoutParams(-2, -2));
    }
    content.addView(estBox, new LinearLayout.LayoutParams(-1, -2));
    gap(content, 10);

    idleFooter = column();
    idleFooter.setPadding(0, dp(12), 0, 0);
    idleFooter.setTag("export.actions");
    int footerH = dp(UiPolishPolicy.PLAY_EXPORT_FOOTER_H_DP);
    LinearLayout actionRow = new LinearLayout(getContext());
    actionRow.setOrientation(LinearLayout.HORIZONTAL);
    actionRow.setGravity(Gravity.CENTER_VERTICAL);
    share = text("", AppStyle.TYPE_BODY, AppStyle.INK);
    share.setTag("export.share");
    share.setContentDescription("分享 JPEG");
    share.setOnClickListener(view -> submit(true));
    AppStyle.stylePlayIconButton(
        share,
        R.drawable.ic_ui_share,
        UiPolishPolicy.ICON_TOP_CIRCLE_DP,
        UiPolishPolicy.PLAY_CARD_R_DP,
        AppStyle.CONTROL,
        AppStyle.INK,
        true,
        0);
    LinearLayout.LayoutParams shareLp = new LinearLayout.LayoutParams(footerH, footerH);
    shareLp.rightMargin = dp(8);
    actionRow.addView(share, shareLp);
    saveButton =
        action(
            "保存到相册",
            "export.save",
            AppStyle.ON_PRIMARY,
            AppStyle.PRIMARY,
            () -> submit(false));
    saveButton.setSingleLine(false);
    saveButton.setMaxLines(1);
    saveButton.setEllipsize(TextUtils.TruncateAt.END);
    saveButton.setPadding(dp(12), 0, dp(12), 0);
    AppStyle.action(saveButton, AppStyle.ON_PRIMARY, AppStyle.PRIMARY, UiPolishPolicy.PLAY_CARD_R_DP);
    AppStyle.setTypeface(saveButton, AppStyle.FONT_BOLD);
    saveButton.setAutoSizeTextTypeUniformWithConfiguration(
        UiPolishPolicy.PLAY_EXPORT_CTA_MIN_SP,
        UiPolishPolicy.PLAY_EXPORT_CTA_MAX_SP,
        1,
        TypedValue.COMPLEX_UNIT_SP);
    Drawable dlIcon =
        AppStyle.inlineVectorIcon(getContext(), R.drawable.ic_ui_download, 17, AppStyle.ON_PRIMARY);
    if (dlIcon != null) {
      SpannableStringBuilder styled = new SpannableStringBuilder("\uFFFC\u2009 保存到相册");
      styled.setSpan(
          new ImageSpan(dlIcon, DynamicDrawableSpan.ALIGN_CENTER),
          0,
          1,
          Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
      saveButton.setText(styled);
    }
    saveButton.setContentDescription("保存到相册");
    actionRow.addView(saveButton, new LinearLayout.LayoutParams(0, footerH, 1f));
    idleFooter.addView(actionRow, new LinearLayout.LayoutParams(-1, footerH));
    root.addView(idleFooter);

    sheetHost = FloatingSheetHost.wrap(this, root, true, super::dismiss);
    setContentView(sheetHost);
    refresh(false);
  }

  private TextView heading(String value) {
    TextView view = text(value, AppStyle.TYPE_MICRO, AppStyle.MUTED);
    AppStyle.setTypeface(view, AppStyle.FONT_SEMIBOLD);
    return view;
  }

  private void refresh() {
    refresh(false);
  }

  private void refresh(boolean animateSwap) {
    if (formatBar != null) formatBar.select(format, animateSwap);
    if (qualityBar != null) {
      for (int index = 0; index < qualities.length; index++) {
        if (qualities[index] == quality) {
          qualityBar.select(index, false);
          break;
        }
      }
    }
    boolean jpeg = format == ExportOptions.JPEG;
    qualityPanel.setVisibility(jpeg ? View.VISIBLE : View.GONE);
    if (hdrRow != null)
      hdrRow.setVisibility(hdrSupported ? View.VISIBLE : View.GONE);
    if (hdrNote != null) {
      boolean hdrVisible = hdrSupported && hdr && ExportOptions.HDR_ENCODING_READY;
      boolean synthetic = hdrVisible && !hdrFilmSupported;
      hdrNote.setVisibility(hdrVisible ? View.VISIBLE : View.GONE);
      hdrNote.setText(
          synthetic
              ? "黑白/正片没有相纸 EDR；HDR 为高光增强，不会增加细节"
              : "HDR 屏上高光更亮；微信、小红书等平台可能只显示普通照片");
    }
    if (hdrFormatPanel != null) {
      boolean hdrVisible = hdrSupported && hdr && ExportOptions.HDR_ENCODING_READY;
      hdrFormatPanel.setVisibility(hdrVisible ? View.VISIBLE : View.GONE);
      if (hdrFormatBar != null) {
        hdrFormatBar.select(hdrHeic ? 1 : 0, false);
        hdrFormatBar.setTabsEnabled(!exporting);
        hdrFormatBar.getTabView(1).setEnabled(!exporting && ExportOptions.HDR_HEIC_READY);
      }
    }
    if (hdrSwitch != null) {
      boolean hdrReady = !exporting && hdrSupported && ExportOptions.HDR_ENCODING_READY;
      hdrSwitch.setEnabled(hdrReady);
      hdrSwitch.setAlpha(hdrReady ? 1f : .45f);
    }
    lossless.setVisibility(jpeg ? View.GONE : View.VISIBLE);
    share.setVisibility(jpeg ? View.VISIBLE : View.GONE);
    if (animateSwap && AppMotion.enabled()) {
      View incoming = jpeg ? qualityPanel : lossless;
      incoming.animate().cancel();
      incoming.setAlpha(0f);
      incoming.setTranslationY(dp(6));
      incoming
          .animate()
          .alpha(1f)
          .translationY(0f)
          .setDuration(AppMotion.CONTENT_SWAP_MS)
          .setInterpolator(AppMotion.PRECISION_OUT)
          .start();
    }
    description.setText(ExportOptions.qualityDescription(quality));
    long[] range = null;
    String note;
    if (format == ExportOptions.JPEG) {
      for (int index = 0; index < qualities.length; index++)
        if (qualities[index] == quality) range = estimates[index];
      note = "";
    } else if (format == ExportOptions.PNG) {
      range = pngEstimate;
      note = "";
    } else {
      range = tiffBytes > 0 ? new long[] {tiffBytes, tiffBytes} : null;
      note = "";
    }
    if (range == null) {
      size.setText(estimationFinished ? "以实际导出为准" : "估算中…");
      sizeNote.setText("可以直接保存，无需等待估算");
      sizeNote.setVisibility(View.VISIBLE);
    } else {
      size.setText(formatRange(range));
      sizeNote.setText(note);
      sizeNote.setVisibility(note.isEmpty() ? View.GONE : View.VISIBLE);
    }
  }

  private String formatRange(long[] range) {
    long low = range[0], high = range[1];
    long unit = Math.max(low, high) < 1_000_000 ? 1_000 : 1_000_000;
    String suffix = unit == 1_000 ? "KB" : "MB";
    if (high <= low * 1.02)
      return String.format(Locale.CHINA, "约 %.1f %s", (low + high) / 2.0 / unit, suffix);
    return String.format(
        Locale.CHINA, "约 %.1f–%.1f %s", low / (double) unit, high / (double) unit, suffix);
  }

  private void submit(boolean sharing) {
    if (closed || submitted || sharing && format != ExportOptions.JPEG) return;
    submitted = true;
    boolean useHdr =
        !sharing
            && format == ExportOptions.JPEG
            && hdr
            && hdrSupported
            && ExportOptions.HDR_ENCODING_READY;
    int hdrContainer =
        useHdr && hdrHeic && ExportOptions.HDR_HEIC_READY
            ? ExportOptions.HDR_CONTAINER_HEIC
            : ExportOptions.HDR_CONTAINER_JPEG;
    ExportOptions options =
        new ExportOptions(
            sharing ? ExportOptions.SHARE_JPEG : format, quality, 0, useHdr, hdrContainer);
    beginExport(sharing);
    if (!listener.export(options)) dismiss();
  }

  private android.graphics.drawable.Drawable buildProgressDotDrawable() {
    boolean light = AppStyle.isLight();
    android.graphics.drawable.GradientDrawable halo = new android.graphics.drawable.GradientDrawable();
    halo.setShape(android.graphics.drawable.GradientDrawable.OVAL);
    halo.setColor(AppStyle.withAlpha(AppStyle.GOLD, light ? .15f : .22f));
    android.graphics.drawable.GradientDrawable core = new android.graphics.drawable.GradientDrawable();
    core.setShape(android.graphics.drawable.GradientDrawable.OVAL);
    core.setColor(AppStyle.GOLD);
    android.graphics.drawable.LayerDrawable layers =
        new android.graphics.drawable.LayerDrawable(
            new android.graphics.drawable.Drawable[] {halo, core});
    int inset = dp(3);
    layers.setLayerInset(1, inset, inset, inset, inset);
    return layers;
  }

  private String activeSpecSummary() {
    if (format == ExportOptions.PNG) return "PNG · 16 位";
    if (format == ExportOptions.TIFF) return "TIFF · 16 位";
    String summary = "JPEG · " + ExportOptions.qualityLabel(quality);
    if (hdr && hdrSupported && ExportOptions.HDR_ENCODING_READY) {
      String container = hdrHeic && ExportOptions.HDR_HEIC_READY ? "HEIC" : "JPEG";
      summary = "HDR · " + container + " · " + ExportOptions.qualityLabel(quality);
    }
    return summary;
  }

  private void startDotPulse() {
    stopDotPulse();
    if (progressDot == null) return;
    progressDot.setVisibility(View.VISIBLE);
    progressDot.setAlpha(1f);
    if (!ValueAnimator.areAnimatorsEnabled()) return;
    dotAnimator = ValueAnimator.ofFloat(1f, .42f);
    dotAnimator.setDuration(800);
    dotAnimator.setRepeatMode(ValueAnimator.REVERSE);
    dotAnimator.setRepeatCount(ValueAnimator.INFINITE);
    dotAnimator.addUpdateListener(a -> progressDot.setAlpha((float) a.getAnimatedValue()));
    dotAnimator.start();
  }

  private void stopDotPulse() {
    if (dotAnimator != null) {
      dotAnimator.cancel();
      dotAnimator = null;
    }
    if (progressDot != null) progressDot.setAlpha(1f);
  }

  private void beginExport(boolean sharing) {
    exporting = true;
    setCancelable(false);
    setCanceledOnTouchOutside(false);
    if (sheetHost != null) sheetHost.setDismissible(false);
    styleCloseButton(false);
    if (formatBar != null) formatBar.setTabsEnabled(false);
    if (qualityBar != null) qualityBar.setTabsEnabled(false);
    if (hdrSwitch != null) hdrSwitch.setEnabled(false);
    if (hdrFormatBar != null) hdrFormatBar.setTabsEnabled(false);
    content.setAlpha(.45f);
    idleFooter.setVisibility(View.GONE);
    progressFooter.setVisibility(View.VISIBLE);
    progressLabel.setText(sharing ? "正在准备分享…" : "正在导出照片…");
    progressMeta.setText(activeSpecSummary());
    startDotPulse();
    resize(true);
    progressFraction = 0f;
    progressDrawable.setFraction(0f);
    progressDrawable.setAnimating(true);
    setProgress(0.04f, 350);
  }

  /** Re-enter the exporting state when the user accepts a reduced-size retry. */
  void retryExport(boolean sharing) {
    if (closed) return;
    submitted = true;
    beginExport(sharing);
  }

  void setProgress(float fraction) {
    setProgress(fraction, 0);
  }

  void setProgress(float fraction, long durationMs) {
    if (closed || !exporting) return;
    float target = Math.max(0f, Math.min(1f, fraction));
    if (progressAnimator != null) {
      progressAnimator.cancel();
      progressAnimator = null;
    }
    if (durationMs <= 0) {
      progressFraction = target;
      progressDrawable.setFraction(target);
      return;
    }
    progressAnimator = ValueAnimator.ofFloat(progressFraction, target);
    progressAnimator.setDuration(durationMs);
    progressAnimator.setInterpolator(new LinearInterpolator());
    progressAnimator.addUpdateListener(
        animation -> {
          progressFraction = (float) animation.getAnimatedValue();
          progressDrawable.setFraction(progressFraction);
        });
    progressAnimator.start();
  }

  void finishExport() {
    if (closed) return;
    if (progressAnimator != null) {
      progressAnimator.cancel();
      progressAnimator = null;
    }
    stopDotPulse();
    if (progressDot != null) progressDot.setVisibility(View.GONE);
    progressLabel.setText("导出完成");
    progressFraction = 1f;
    progressDrawable.setFraction(1f);
    progressDrawable.setAnimating(false);
    dismiss();
  }

  void failExport() {
    if (closed || !exporting) return;
    exporting = false;
    if (progressAnimator != null) {
      progressAnimator.cancel();
      progressAnimator = null;
    }
    stopDotPulse();
    progressDrawable.setAnimating(false);
    progressFraction = 0f;
    progressDrawable.setFraction(0f);
    progressFooter.setVisibility(View.GONE);
    idleFooter.setVisibility(View.VISIBLE);
    content.setAlpha(1f);
    styleCloseButton(true);
    if (formatBar != null) formatBar.setTabsEnabled(true);
    if (qualityBar != null) qualityBar.setTabsEnabled(true);
    if (hdrSwitch != null) {
      boolean hdrReady = hdrSupported && ExportOptions.HDR_ENCODING_READY;
      hdrSwitch.setEnabled(hdrReady);
      hdrSwitch.setAlpha(hdrReady ? 1f : .45f);
    }
    if (hdrFormatBar != null) {
      hdrFormatBar.setTabsEnabled(true);
      hdrFormatBar.getTabView(1).setEnabled(ExportOptions.HDR_HEIC_READY);
      hdrFormatBar.getTabView(1).setAlpha(ExportOptions.HDR_HEIC_READY ? 1f : .45f);
    }
    if (sheetHost != null) sheetHost.setDismissible(true);
    setCancelable(true);
    setCanceledOnTouchOutside(true);
    submitted = false;
    resize(true);
  }

  private void estimate(Bitmap preview, int outputWidth, int outputHeight) {
    this.outputWidth = outputWidth;
    this.outputHeight = outputHeight;
    rebuildEstimates();
    Bitmap snapshot = null;
    try {
      if (preview != null && !preview.isRecycled() && outputWidth > 0 && outputHeight > 0) {
        double scale = Math.min(1, 1024.0 / Math.max(preview.getWidth(), preview.getHeight()));
        int width = Math.max(1, (int) Math.round(preview.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(preview.getHeight() * scale));
        snapshot = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(snapshot);
        canvas.drawColor(preview.hasAlpha() ? FrameStyle.BACKING_COLOR : Color.BLACK);
        canvas.drawBitmap(
            preview, null, new Rect(0, 0, width, height),
            new Paint(Paint.FILTER_BITMAP_FLAG));
      }
    } catch (RuntimeException | OutOfMemoryError error) {
      Bitmaps.release(snapshot);
      snapshot = null;
    }
    if (snapshot == null) {
      estimationFinished = true;
      refresh();
      estimator.shutdown();
      return;
    }
    final int snapshotWidth = snapshot.getWidth(), snapshotHeight = snapshot.getHeight();
    Bitmap owned = snapshot;
    estimator.execute(
        () -> {
          long[] samples = new long[qualities.length];
          double png = 0;
          try {
            for (int index = 0; index < qualities.length && !closed; index++) {
              ByteCounter counter = new ByteCounter();
              if (owned.compress(Bitmap.CompressFormat.JPEG, qualities[index], counter))
                samples[index] = counter.count;
            }
            if (!closed) png = estimatePngRatio(owned);
          } catch (RuntimeException | OutOfMemoryError error) {
            android.util.Log.w("SpektraLensExport", "Size estimate unavailable", error);
          } finally {
            Bitmaps.release(owned);
          }
          if (closed) return;
          final long[] sampleResult = samples;
          final double pngResult = png;
          main.post(
              () -> {
                if (closed) return;
                System.arraycopy(sampleResult, 0, jpegSampleBytes, 0, sampleResult.length);
                sampleWidth = snapshotWidth;
                sampleHeight = snapshotHeight;
                pngRatio = pngResult;
                rebuildEstimates();
                estimationFinished = true;
                refresh();
              });
        });
    estimator.shutdown();
  }

  private void rebuildEstimates() {
    tiffBytes = ExportOptions.estimateTiffBytes(outputWidth, outputHeight);
    for (int index = 0; index < qualities.length; index++) {
      estimates[index] =
          jpegSampleBytes[index] > 0 && sampleWidth > 0 && sampleHeight > 0
              ? ExportOptions.estimateJpegBytes(
                  jpegSampleBytes[index], sampleWidth, sampleHeight, outputWidth, outputHeight)
              : null;
    }
    pngEstimate =
        pngRatio > 0
            ? ExportOptions.estimatePngBytes(pngRatio, outputWidth, outputHeight)
            : null;
  }

  void setOutputSize(String label, int width, int height) {
    if (closed) return;
    if (dimensionsText != null) dimensionsText.setText(label);
    outputWidth = width;
    outputHeight = height;
    rebuildEstimates();
    refresh();
  }

  /** Mirrors the native PNG16 encoder: filter byte 1 (Sub), RGB 16-bit, zlib level 1. */
  private double estimatePngRatio(Bitmap source) {
    Bitmap sample = null;
    Deflater deflater = null;
    try {
      double scale = Math.min(1, 512.0 / Math.max(source.getWidth(), source.getHeight()));
      int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
      int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
      sample = Bitmap.createScaledBitmap(source, width, height, true);
      int[] pixels = new int[width * height];
      sample.getPixels(pixels, 0, width, 0, 0, width, height);
      int rowBytes = width * 6 + 1;
      byte[] raw = new byte[rowBytes * height];
      int rng = 314159;
      for (int y = 0; y < height; y++) {
        int row = y * rowBytes;
        raw[row] = 1;
        int pr0 = 0, pr1 = 0, pg0 = 0, pg1 = 0, pb0 = 0, pb1 = 0;
        for (int x = 0; x < width; x++) {
          rng = rng * 1664525 + 1013904223;
          int color = pixels[y * width + x];
          int p = row + 1 + x * 6;
          int r0 = (color >> 16) & 255, g0 = (color >> 8) & 255, b0 = color & 255;
          int low = (rng >>> 24) & 255;
          int r1 = (r0 + low) & 255;
          int g1 = (g0 + ((rng >>> 16) & 255)) & 255;
          int b1 = (b0 + ((rng >>> 8) & 255)) & 255;
          raw[p] = (byte) (r0 - pr0);
          raw[p + 1] = (byte) (r1 - pr1);
          raw[p + 2] = (byte) (g0 - pg0);
          raw[p + 3] = (byte) (g1 - pg1);
          raw[p + 4] = (byte) (b0 - pb0);
          raw[p + 5] = (byte) (b1 - pb1);
          pr0 = r0;
          pr1 = r1;
          pg0 = g0;
          pg1 = g1;
          pb0 = b0;
          pb1 = b1;
        }
      }
      deflater = new Deflater(1);
      deflater.setInput(raw);
      deflater.finish();
      byte[] buffer = new byte[32 * 1024];
      long compressed = 0;
      while (!deflater.finished()) {
        int count = deflater.deflate(buffer);
        if (count <= 0) break;
        compressed += count;
      }
      return compressed > 0 ? compressed / (double) raw.length : 0;
    } catch (RuntimeException | OutOfMemoryError error) {
      return 0;
    } finally {
      if (deflater != null) deflater.end();
      if (sample != null && sample != source) Bitmaps.release(sample);
    }
  }

  @Override
  public void show() {
    Window window = getWindow();
    if (window != null) window.setWindowAnimations(0);
    super.show();
    sheetHost.configureWindow(getWindow());
    activity.getWindow().getDecorView().addOnLayoutChangeListener(windowChanged);
    resize(false);
    sheetHost.animateEnter();
  }

  @Override
  public void dismiss() {
    if (sheetHost != null) sheetHost.dismissAnimated();
    else super.dismiss();
  }

  private void resize(boolean animateHeight) {
    if (!isShowing()) return;
    int width = FoldableUi.visibleWindowWidthPx(activity);
    Rect visible = new Rect();
    activity.getWindow().getDecorView().getWindowVisibleDisplayFrame(visible);
    int height = visible.height();
    if (width <= 0 || height <= 0) {
      width = getContext().getResources().getDisplayMetrics().widthPixels;
      height = getContext().getResources().getDisplayMetrics().heightPixels - dp(48);
    }
    int exportMaxDp = FoldableLayout.exportSheetMaxDp(FoldableUi.windowWidthDp(activity));
    int windowWidth =
        FoldableUi.floatingSheetWidthPx(getContext(), Math.max(dp(200), width), exportMaxDp);
    int maxHeight =
        Math.min(
            Math.max(dp(240), height - dp(FoldableUi.FLOATING_SHEET_MARGIN_DP * 2 + 12)),
            dp(format == ExportOptions.JPEG ? 560 : 460));
    int windowHeight = maxHeight;
    if (exporting
        && header != null
        && dimensionsText != null
        && progressFooter != null
        && content != null) {
      int contentWidth = Math.max(1, windowWidth - dp(40));
      int exactWidth = View.MeasureSpec.makeMeasureSpec(contentWidth, View.MeasureSpec.EXACTLY);
      int unspecifiedHeight = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
      header.measure(exactWidth, unspecifiedHeight);
      dimensionsText.measure(exactWidth, unspecifiedHeight);
      progressFooter.measure(exactWidth, unspecifiedHeight);
      content.measure(exactWidth, unspecifiedHeight);
      int natural =
          dp(16)
              + header.getMeasuredHeight()
              + dimensionsText.getMeasuredHeight()
              + progressFooter.getMeasuredHeight()
              + dp(18)
              + content.getMeasuredHeight()
              + dp(12);
      windowHeight = Math.max(dp(240), Math.min(maxHeight, natural));
    }
    if (animateHeight) sheetHost.animateCardSize(windowWidth, windowHeight);
    else sheetHost.setCardSize(windowWidth, windowHeight);
  }

  @Override
  protected void onStop() {
    closed = true;
    if (sheetHost != null) sheetHost.cancelAnimations();
    if (formatBar != null) formatBar.cancelAnimations();
    if (qualityBar != null) qualityBar.cancelAnimations();
    if (progressAnimator != null) {
      progressAnimator.cancel();
      progressAnimator = null;
    }
    stopDotPulse();
    if (progressDrawable != null) progressDrawable.setAnimating(false);
    estimator.shutdown();
    main.removeCallbacksAndMessages(null);
    activity.getWindow().getDecorView().removeOnLayoutChangeListener(windowChanged);
    super.onStop();
  }

  private static final class ByteCounter extends OutputStream {
    long count;

    @Override
    public void write(int value) {
      count++;
    }

    @Override
    public void write(byte[] bytes, int offset, int length) {
      count += length;
    }
  }
}
