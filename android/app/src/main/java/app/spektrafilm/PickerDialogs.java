// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.regex.Pattern;

/** Play's Precision Modal System v1 parameter pickers. Direct uses platform lists unchanged. */
final class PickerDialogs {
  enum Style {
    PLAIN,
    FORMAT,
    DESCRIPTION,
    HSL,
    DATE_COLOR,
    DATE_POSITION,
    LANGUAGE,
    BW_FILTER,
    TONAL_ZONE,
    ENGINE_MODE
  }

  enum LegacyList {
    OPTIONS,
    OPTIONS_WITH_CANCEL,
    RADIO
  }

  private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
  private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
  private static final int[] HSL_COLORS = {
    0xffd64447, 0xffdf783a, 0xffba921c, 0xff4b9660,
    0xff33a7ae, 0xff4a78ca, 0xff8062bd, 0xffc24995
  };
  private static final int[] DATE_COLORS = {
    UiPolishPolicy.PLAY_DATE_ORANGE, UiPolishPolicy.PLAY_DATE_WHITE
  };
  private static final String[] BW_CODES = {"NONE", "W8", "W21", "W25", "W58", "W47"};
  private static final int[] BW_COLORS = {
    Color.TRANSPARENT, 0xfff2cf3b, 0xfff08328, 0xffd6382e, 0xff3a945a, 0xff3b70c9
  };
  private static final String[] ENGINE_CODES = {"AUTO", "GPU", "CPU"};
  private static final Pattern DATE_TEXT = Pattern.compile("[0-9 ,.'’]*");
  private static final Pattern CAPTION_TEXT = Pattern.compile("[a-zA-Z0-9 ./-]*");

  private static final ArrayList<PickerDialogs> ACTIVE = new ArrayList<>();

  private final class AnimatedDialog extends Dialog {
    AnimatedDialog(Activity host) {
      super(host);
    }

    @Override
    public void dismiss() {
      dismissAnimated(() -> super.dismiss());
    }

    void dismissImmediately() {
      super.dismiss();
    }

    @Override
    protected void onStop() {
      super.onStop();
      ACTIVE.remove(PickerDialogs.this);
    }
  }

  private final Activity activity;
  private final AnimatedDialog dialog;
  private final TextView titleView, subtitleView, backBtn, closeBtn;
  private final FrameLayout leadIconHolder;
  private final LinearLayout headerRow, card, content, footer;
  private final View footerDivider;
  private final ScrollView scroll;
  private final View scrim;
  private final ModalLayout modal;
  private final int accent = AppStyle.isLight() ? 0xffb52718 : 0xffff7664;
  private ValueAnimator modalAnim;
  private boolean modalDismissing;
  private Runnable onBackAction;

  static Dialog choose(
      Activity activity,
      View anchor,
      String title,
      String[] options,
      int selected,
      Style style,
      LegacyList legacy,
      IntConsumer onSelect) {
    if (!true) {
      Haptics.DialogBuilder builder = new Haptics.DialogBuilder(activity);
      builder.setTitle(title);
      if (legacy == LegacyList.RADIO) {
        builder.setSingleChoiceItems(
            options,
            selected,
            (dialog, index) -> {
              dialog.dismiss();
              onSelect.accept(index);
            });
      } else {
        builder.setItems(options, (dialog, index) -> onSelect.accept(index));
      }
      if (legacy != LegacyList.OPTIONS) builder.setNegativeButton("取消", null);
      return builder.show();
    }

    PickerDialogs picker = new PickerDialogs(activity, anchor, false);
    picker.setHeader(0, title, null, null);
    if (style == Style.TONAL_ZONE) {
      picker.buildTonalZoneGrid(options, selected, index -> {
        picker.dialog.dismiss();
        onSelect.accept(index);
      });
      picker.show();
      return picker.dialog;
    }

    View selectedRow = null;
    for (int i = 0; i < options.length; i++) {
      int index = i;
      View row =
          picker.option(
              options[i],
              style,
              i,
              i == selected,
              true,
              () -> {
                picker.dialog.dismiss();
                onSelect.accept(index);
              });
      picker.addRow(row);
      if (i == selected) selectedRow = row;
    }
    picker.show();
    picker.scrollToRow(selectedRow);
    return picker.dialog;
  }

  static Dialog chooseHsl(
      Activity activity,
      View anchor,
      String title,
      String[] names,
      int selected,
      boolean[] edited,
      IntConsumer onSelect) {
    PickerDialogs picker = new PickerDialogs(activity, anchor, false);
    picker.setHeader(0, title, null, null);
    picker.content.setPadding(picker.dp(14), picker.dp(4), picker.dp(14), picker.dp(10));

    LinearLayout grid = picker.column();
    LinearLayout row = null;
    for (int i = 0; i < names.length; i++) {
      if (i % 2 == 0) {
        row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(MATCH, WRAP);
        if (grid.getChildCount() > 0) rp.topMargin = picker.dp(8);
        grid.addView(row, rp);
      }
      final int idx = i;
      final boolean isSel = i == selected;
      final boolean isEdited = edited != null && i < edited.length && edited[i];
      String label = names[i];

      LinearLayout tile = new LinearLayout(activity);
      tile.setOrientation(LinearLayout.HORIZONTAL);
      tile.setGravity(Gravity.CENTER_VERTICAL);
      tile.setBaselineAligned(false);
      tile.setMinimumHeight(picker.dp(50));
      tile.setPadding(picker.dp(12), picker.dp(8), picker.dp(10), picker.dp(8));
      tile.setFocusable(true);
      tile.setClickable(true);
      GradientDrawable bg =
          AppStyle.shape(
              activity, isSel ? AppStyle.ACCENT_SOFT : AppStyle.CONTROL, AppStyle.R_MEDIUM, false);
      bg.setStroke(
          Math.max(1, picker.dp(isSel ? 1.5f : .75f)),
          isSel ? AppStyle.GOLD : AppStyle.OUTLINE);
      tile.setBackground(
          new RippleDrawable(
              ColorStateList.valueOf(AppStyle.RIPPLE),
              bg,
              AppStyle.shape(activity, Color.WHITE, AppStyle.R_MEDIUM, false)));

      View dot = new View(activity);
      dot.setBackground(
          PlayModalChrome.strokedCircle(
              activity, HSL_COLORS[i % HSL_COLORS.length], 1f, AppStyle.OUTLINE));
      dot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(picker.dp(16), picker.dp(16));
      dotLp.setMarginEnd(picker.dp(9));
      tile.addView(dot, dotLp);

      TextView tv =
          picker.text(
              label,
              AppStyle.TYPE_BODY,
              isSel ? picker.accent : AppStyle.INK,
              isSel ? AppStyle.FONT_SEMIBOLD : AppStyle.FONT_MEDIUM);
      tv.setSingleLine(true);
      tv.setEllipsize(TextUtils.TruncateAt.END);
      tile.addView(tv, new LinearLayout.LayoutParams(0, WRAP, 1));

      if (isEdited) {
        View mark = new View(activity);
        GradientDrawable markBg = new GradientDrawable();
        markBg.setShape(GradientDrawable.OVAL);
        markBg.setColor(AppStyle.GOLD);
        mark.setBackground(markBg);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(picker.dp(6), picker.dp(6));
        mp.setMarginStart(picker.dp(6));
        tile.addView(mark, mp);
      } else {
        TextView zero = picker.text("0", AppStyle.TYPE_MICRO, AppStyle.MUTED, AppStyle.FONT_MEDIUM);
        AppStyle.setNumericTypeface(zero);
        zero.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams zp = new LinearLayout.LayoutParams(WRAP, WRAP);
        zp.setMarginStart(picker.dp(6));
        tile.addView(zero, zp);
      }

      tile.setContentDescription(label + (isEdited ? ", " + "已调整" : ""));
      tile.setAccessibilityDelegate(
          new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
              super.onInitializeAccessibilityNodeInfo(host, info);
              info.setClassName(RadioButton.class.getName());
              info.setCheckable(true);
              info.setChecked(isSel);
            }
          });
      tile.setOnClickListener(
          v -> {
            picker.dialog.dismiss();
            onSelect.accept(idx);
          });

      LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, WRAP, 1f);
      if (i % 2 == 0) tp.setMarginEnd(picker.dp(8));
      row.addView(tile, tp);
    }
    picker.content.addView(grid, new LinearLayout.LayoutParams(MATCH, WRAP));
    picker.show();
    return picker.dialog;
  }

  static void chooseDateStampStyle(
      Activity activity,
      View anchor,
      Bitmap previewSnapshot,
      String dateText,
      String currentCorner,
      String currentColor,
      BiConsumer<String, String> onApply) {
    PickerDialogs picker = new PickerDialogs(activity, anchor, false);
    picker.setHeader(
        R.drawable.ic_ui_tool_border, "日期印记样式", "位置 · 颜色", null);
    picker.content.setPadding(picker.dp(16), picker.dp(4), picker.dp(16), picker.dp(10));

    final String[] corners = {"top_left", "top_right", "bottom_left", "bottom_right"};
    final String[] cornerLabels = {
      "左上", "右上", "左下", "右下"
    };
    final int[] cornerGravity = {
      Gravity.TOP | Gravity.START,
      Gravity.TOP | Gravity.END,
      Gravity.BOTTOM | Gravity.START,
      Gravity.BOTTOM | Gravity.END
    };
    final String[] cornerState = {normalizeCorner(currentCorner)};
    final String[] colorState = {"white".equals(currentColor) ? "white" : "orange"};
    final String sample =
        dateText != null && !dateText.trim().isEmpty() ? dateText.trim() : todayDateImprintText();

    TextView posCaption =
        picker.text("角位选择", 11, AppStyle.MUTED, AppStyle.FONT_SEMIBOLD);
    LinearLayout.LayoutParams posCapLp = new LinearLayout.LayoutParams(MATCH, WRAP);
    posCapLp.bottomMargin = picker.dp(6);
    picker.content.addView(posCaption, posCapLp);

    FrameLayout viewfinder = new FrameLayout(activity);
    GradientDrawable vfStroke =
        AppStyle.shape(
            activity, UiPolishPolicy.PLAY_DATE_LED_BG, UiPolishPolicy.PLAY_CARD_R_DP, false);
    vfStroke.setStroke(Math.max(1, picker.dp(1f)), AppStyle.OUTLINE);
    viewfinder.setBackground(vfStroke);
    viewfinder.setClipToOutline(true);

    if (previewSnapshot != null && !previewSnapshot.isRecycled()) {
      ImageView photoBg = new ImageView(activity);
      photoBg.setImageBitmap(previewSnapshot);
      photoBg.setScaleType(ImageView.ScaleType.CENTER_CROP);
      photoBg.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      viewfinder.addView(photoBg, new FrameLayout.LayoutParams(MATCH, MATCH));
    }

    View scrimOverlay = new View(activity);
    scrimOverlay.setBackgroundColor(0x780a0a0c);
    scrimOverlay.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    viewfinder.addView(scrimOverlay, new FrameLayout.LayoutParams(MATCH, MATCH));

    View reticle =
        new View(activity) {
          private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

          @Override
          protected void onDraw(Canvas canvas) {
            paint.setColor(0x33ffffff);
            paint.setStrokeWidth(Math.max(1f, picker.dp(.75f)));
            float cx = getWidth() * .5f;
            float cy = getHeight() * .5f;
            canvas.drawLine(cx, picker.dp(10), cx, getHeight() - picker.dp(10), paint);
            canvas.drawLine(picker.dp(10), cy, getWidth() - picker.dp(10), cy, paint);
          }
        };
    reticle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    viewfinder.addView(reticle, new FrameLayout.LayoutParams(MATCH, MATCH));

    LinearLayout quadOverlay = picker.column();
    final FrameLayout[] cellBoxes = new FrameLayout[4];
    final TextView[] cellIdlePills = new TextView[4];
    final FrameLayout[] cellDateWraps = new FrameLayout[4];
    final SevenSegDateView[] cellDateViews = new SevenSegDateView[4];
    for (int rowIdx = 0; rowIdx < 2; rowIdx++) {
      LinearLayout qRow = new LinearLayout(activity);
      qRow.setOrientation(LinearLayout.HORIZONTAL);
      qRow.setBaselineAligned(false);
      for (int colIdx = 0; colIdx < 2; colIdx++) {
        final int idx = rowIdx * 2 + colIdx;
        FrameLayout cell = new FrameLayout(activity);
        cell.setClickable(true);
        cell.setFocusable(true);
        cell.setPadding(picker.dp(10), picker.dp(8), picker.dp(10), picker.dp(8));
        cell.setContentDescription(cornerLabels[idx]);
        cell.setAccessibilityDelegate(
            new View.AccessibilityDelegate() {
              @Override
              public void onInitializeAccessibilityNodeInfo(
                  View hostView, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(hostView, info);
                info.setClassName(RadioButton.class.getName());
                info.setCheckable(true);
                info.setChecked(corners[idx].equals(cornerState[0]));
              }
            });

        TextView idlePill = new TextView(activity);
        idlePill.setText(cornerLabels[idx]);
        idlePill.setTypeface(AppStyle.typeface(activity, AppStyle.FONT_MEDIUM));
        idlePill.setTextSize(10.5f);
        idlePill.setTextColor(0xffc6c8d0);
        idlePill.setSingleLine(true);
        idlePill.setIncludeFontPadding(false);
        idlePill.setPadding(picker.dp(7), picker.dp(3), picker.dp(7), picker.dp(3));
        GradientDrawable idleBg = AppStyle.shape(activity, 0x88141418, 6f, false);
        idleBg.setStroke(Math.max(1, picker.dp(.6f)), 0x28ffffff);
        idlePill.setBackground(idleBg);
        cellIdlePills[idx] = idlePill;
        cell.addView(idlePill, new FrameLayout.LayoutParams(WRAP, WRAP, cornerGravity[idx]));

        FrameLayout dateWrap = new FrameLayout(activity);
        dateWrap.setPadding(picker.dp(5), picker.dp(2), picker.dp(5), picker.dp(2));
        GradientDrawable activeBg = AppStyle.shape(activity, 0xd4101014, 7f, false);
        activeBg.setStroke(Math.max(1, picker.dp(1.25f)), AppStyle.ACCENT_BORDER);
        dateWrap.setBackground(activeBg);
        SevenSegDateView segView = new SevenSegDateView(activity, 13f);
        segView.setDateText(sample);
        segView.setHorizontalGravity(Gravity.CENTER_HORIZONTAL);
        segView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        dateWrap.addView(segView, new FrameLayout.LayoutParams(WRAP, picker.dp(26), Gravity.CENTER));
        cellDateWraps[idx] = dateWrap;
        cellDateViews[idx] = segView;
        cell.addView(dateWrap, new FrameLayout.LayoutParams(WRAP, WRAP, cornerGravity[idx]));

        cellBoxes[idx] = cell;
        qRow.addView(cell, new LinearLayout.LayoutParams(0, MATCH, 1f));
      }
      quadOverlay.addView(qRow, new LinearLayout.LayoutParams(MATCH, 0, 1f));
    }
    viewfinder.addView(quadOverlay, new FrameLayout.LayoutParams(MATCH, MATCH));
    picker.content.addView(viewfinder, new LinearLayout.LayoutParams(MATCH, picker.dp(152)));

    TextView colorCaption =
        picker.text("发光颜色", 11, AppStyle.MUTED, AppStyle.FONT_SEMIBOLD);
    LinearLayout.LayoutParams colCapLp = new LinearLayout.LayoutParams(MATCH, WRAP);
    colCapLp.topMargin = picker.dp(12);
    colCapLp.bottomMargin = picker.dp(6);
    picker.content.addView(colorCaption, colCapLp);

    LinearLayout colorCardsRow = new LinearLayout(activity);
    colorCardsRow.setOrientation(LinearLayout.HORIZONTAL);
    colorCardsRow.setBaselineAligned(false);

    final String[] colorIds = {"orange", "white"};
    final String[] colorNames = {"琥珀橙", "暖白"};
    final LinearLayout[] colorCards = new LinearLayout[2];
    final ImageView[] colorChecks = new ImageView[2];

    for (int i = 0; i < 2; i++) {
      final int idx = i;
      LinearLayout cCard = picker.column();
      cCard.setClickable(true);
      cCard.setFocusable(true);
      cCard.setPadding(picker.dp(10), picker.dp(10), picker.dp(10), picker.dp(10));
      cCard.setContentDescription(colorNames[i]);
      cCard.setAccessibilityDelegate(
          new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(
                View hostView, AccessibilityNodeInfo info) {
              super.onInitializeAccessibilityNodeInfo(hostView, info);
              info.setClassName(RadioButton.class.getName());
              info.setCheckable(true);
              info.setChecked(colorIds[idx].equals(colorState[0]));
            }
          });

      FrameLayout ledWell = new FrameLayout(activity);
      GradientDrawable wellBg = AppStyle.shape(activity, UiPolishPolicy.PLAY_DATE_LED_BG, 8f, false);
      wellBg.setStroke(Math.max(1, picker.dp(.75f)), 0xff2c2c34);
      ledWell.setBackground(wellBg);
      SevenSegDateView ledSample = new SevenSegDateView(activity, 13f);
      ledSample.setDateText(sample);
      ledSample.setWarmWhite(i == 1);
      ledSample.setHorizontalGravity(Gravity.CENTER_HORIZONTAL);
      ledSample.setPadding(picker.dp(4), 0, picker.dp(4), 0);
      ledSample.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      ledWell.addView(ledSample, new FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER));
      cCard.addView(ledWell, new LinearLayout.LayoutParams(MATCH, picker.dp(34)));

      LinearLayout meta = new LinearLayout(activity);
      meta.setOrientation(LinearLayout.HORIZONTAL);
      meta.setGravity(Gravity.CENTER_VERTICAL);
      meta.setPadding(0, picker.dp(8), 0, 0);

      View swatch = new View(activity);
      swatch.setBackground(
          PlayModalChrome.strokedCircle(activity, DATE_COLORS[i], 1f, AppStyle.OUTLINE));
      swatch.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(picker.dp(14), picker.dp(14));
      swLp.setMarginEnd(picker.dp(7));
      meta.addView(swatch, swLp);

      TextView cname = picker.text(colorNames[i], 13, AppStyle.INK, AppStyle.FONT_BOLD);
      cname.setSingleLine(true);
      cname.setEllipsize(TextUtils.TruncateAt.END);
      meta.addView(cname, new LinearLayout.LayoutParams(0, WRAP, 1));

      ImageView check = new ImageView(activity);
      check.setImageResource(R.drawable.ic_material_check);
      check.setColorFilter(picker.accent);
      check.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      colorChecks[i] = check;
      meta.addView(check, new LinearLayout.LayoutParams(picker.dp(16), picker.dp(16)));

      cCard.addView(meta, new LinearLayout.LayoutParams(MATCH, WRAP));
      colorCards[i] = cCard;

      LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, WRAP, 1f);
      if (i == 0) cp.setMarginEnd(picker.dp(10));
      colorCardsRow.addView(cCard, cp);
    }
    picker.content.addView(colorCardsRow, new LinearLayout.LayoutParams(MATCH, WRAP));

    Runnable refresh =
        () -> {
          boolean isWhite = "white".equals(colorState[0]);
          for (int i = 0; i < 4; i++) {
            boolean selectedCorner = corners[i].equals(cornerState[0]);
            cellIdlePills[i].setVisibility(selectedCorner ? View.GONE : View.VISIBLE);
            cellDateWraps[i].setVisibility(selectedCorner ? View.VISIBLE : View.GONE);
            cellDateViews[i].setWarmWhite(isWhite);
          }
          for (int i = 0; i < 2; i++) {
            boolean sel = colorIds[i].equals(colorState[0]);
            GradientDrawable bg =
                AppStyle.shape(
                    activity,
                    sel ? AppStyle.ACCENT_SOFT : AppStyle.CONTROL,
                    UiPolishPolicy.PLAY_CARD_R_DP,
                    false);
            bg.setStroke(
                Math.max(1, picker.dp(sel ? 1.5f : .75f)),
                sel ? AppStyle.GOLD : AppStyle.OUTLINE);
            colorCards[i].setBackground(
                new RippleDrawable(
                    ColorStateList.valueOf(AppStyle.RIPPLE),
                    bg,
                    AppStyle.shape(
                        activity, Color.WHITE, UiPolishPolicy.PLAY_CARD_R_DP, false)));
            colorChecks[i].setVisibility(sel ? View.VISIBLE : View.INVISIBLE);
          }
        };

    for (int i = 0; i < 4; i++) {
      final int idx = i;
      cellBoxes[i].setOnClickListener(
          v -> {
            cornerState[0] = corners[idx];
            refresh.run();
          });
    }
    for (int i = 0; i < 2; i++) {
      final int idx = i;
      colorCards[i].setOnClickListener(
          v -> {
            colorState[0] = colorIds[idx];
            refresh.run();
          });
    }
    refresh.run();

    picker.addAction("取消", false, picker.dialog::dismiss);
    picker.addAction(
        "应用样式",
        true,
        () -> {
          picker.dialog.dismiss();
          onApply.accept(cornerState[0], colorState[0]);
        });
    picker.show();
  }

  static void editText(
      Activity activity, View anchor, boolean date, String value, Consumer<String> onApply) {
    editText(activity, anchor, date, value, null, "orange", null, onApply);
  }

  static void editText(
      Activity activity,
      View anchor,
      boolean date,
      String value,
      Bitmap previewSnapshot,
      String dateColorId,
      String exifDateText,
      Consumer<String> onApply) {
    PickerDialogs picker = new PickerDialogs(activity, anchor, true);
    picker.setHeader(
        date ? R.drawable.ic_ui_tool_border : 0,
        date ? "日期文字" : "相纸文字",
        null,
        null);
    picker.content.setPadding(picker.dp(18), picker.dp(4), picker.dp(18), picker.dp(10));
    int limit = date ? 24 : 42;
    Pattern allowed = date ? DATE_TEXT : CAPTION_TEXT;
    String hint =
        date
            ? "支持数字、空格、撇号、句点和逗号"
            : "支持英文、数字、空格及 - . /";

    final TextView livePreview;
    final SevenSegDateView datePreview;
    if (date) {
      livePreview = null;
      FrameLayout ledBox = new FrameLayout(activity);
      GradientDrawable ledBg =
          AppStyle.shape(
              activity, UiPolishPolicy.PLAY_DATE_LED_BG, UiPolishPolicy.PLAY_CARD_R_DP, false);
      ledBg.setStroke(Math.max(1, picker.dp(.75f)), AppStyle.OUTLINE);
      ledBox.setBackground(ledBg);
      ledBox.setClipToOutline(true);

      if (previewSnapshot != null && !previewSnapshot.isRecycled()) {
        ImageView bg = new ImageView(activity);
        bg.setImageBitmap(previewSnapshot);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bg.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        ledBox.addView(bg, new FrameLayout.LayoutParams(MATCH, MATCH));
      }
      View scrim = new View(activity);
      scrim.setBackgroundColor(0xaa0a0a0c);
      scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      ledBox.addView(scrim, new FrameLayout.LayoutParams(MATCH, MATCH));

      LinearLayout row = new LinearLayout(activity);
      row.setOrientation(LinearLayout.HORIZONTAL);
      row.setGravity(Gravity.BOTTOM);
      row.setPadding(picker.dp(10), picker.dp(8), picker.dp(12), picker.dp(8));

      boolean whiteColor = "white".equals(dateColorId);
      datePreview = new SevenSegDateView(activity, 19f);
      datePreview.setWarmWhite(whiteColor);
      datePreview.setHorizontalGravity(Gravity.START);
      datePreview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      row.addView(datePreview, new LinearLayout.LayoutParams(0, picker.dp(40), 1));

      ledBox.addView(row, new FrameLayout.LayoutParams(MATCH, MATCH));
      LinearLayout.LayoutParams ledLp = new LinearLayout.LayoutParams(MATCH, picker.dp(72));
      ledLp.bottomMargin = picker.dp(10);
      picker.content.addView(ledBox, ledLp);
    } else {
      datePreview = null;
      LinearLayout chin = new LinearLayout(activity);
      chin.setOrientation(LinearLayout.VERTICAL);
      chin.setGravity(Gravity.CENTER);
      chin.setPadding(picker.dp(12), picker.dp(10), picker.dp(12), picker.dp(10));
      GradientDrawable chinBg = AppStyle.shape(activity, 0xfff4f3ef, AppStyle.R_MEDIUM, false);
      chinBg.setStroke(Math.max(1, picker.dp(.75f)), AppStyle.OUTLINE);
      chin.setBackground(chinBg);

      livePreview = new TextView(activity);
      livePreview.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
      livePreview.setTextSize(13.5f);
      livePreview.setLetterSpacing(.11f);
      livePreview.setSingleLine(true);
      livePreview.setEllipsize(TextUtils.TruncateAt.END);
      livePreview.setGravity(Gravity.CENTER);
      livePreview.setTextColor(0xff1c1c20);
      chin.addView(livePreview, new LinearLayout.LayoutParams(MATCH, WRAP));

      LinearLayout.LayoutParams chinLp = new LinearLayout.LayoutParams(MATCH, picker.dp(48));
      chinLp.bottomMargin = picker.dp(10);
      picker.content.addView(chin, chinLp);
    }

    FrameLayout inputWrap = new FrameLayout(activity);
    EditText input = new EditText(activity);
    input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    input.setSingleLine(true);
    AppStyle.field(input);
    if (date) {
      input.setTypeface(AppStyle.quartzDateTypeface(activity));
      input.setTextSize(20f);
      input.setLetterSpacing(0.06f);
    }
    input.setPadding(picker.dp(14), 0, picker.dp(42), 0);
    input.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
    input.setMinHeight(picker.dp(48));
    input.setText(value);
    input.setSelection(input.length());
    input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(limit)});
    input.setId(View.generateViewId());
    picker.titleView.setLabelFor(input.getId());
    inputWrap.addView(input, new FrameLayout.LayoutParams(MATCH, WRAP));

    TextView clearBtn = new TextView(activity);
    clearBtn.setContentDescription("清空");
    AppStyle.stylePlayIconButton(
        clearBtn,
        R.drawable.ic_ui_close,
        14,
        14f,
        AppStyle.CONTROL,
        AppStyle.MUTED,
        false,
        6);
    clearBtn.setOnClickListener(
        v -> {
          input.setText("");
          input.requestFocus();
        });
    FrameLayout.LayoutParams clrLp =
        new FrameLayout.LayoutParams(picker.dp(40), picker.dp(40), Gravity.END | Gravity.CENTER_VERTICAL);
    clrLp.setMarginEnd(picker.dp(2));
    inputWrap.addView(clearBtn, clrLp);
    picker.content.addView(inputWrap, new LinearLayout.LayoutParams(MATCH, WRAP));

    LinearLayout notes = new LinearLayout(activity);
    notes.setBaselineAligned(false);
    notes.setPadding(0, picker.dp(7), 0, 0);
    TextView help = picker.text(hint, AppStyle.TYPE_LABEL, AppStyle.MUTED, AppStyle.FONT_REGULAR);
    help.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    notes.addView(help, new LinearLayout.LayoutParams(0, WRAP, 1));
    TextView count = picker.text("", AppStyle.TYPE_LABEL, AppStyle.MUTED, AppStyle.FONT_MEDIUM);
    AppStyle.setNumericTypeface(count);
    LinearLayout.LayoutParams countParams = new LinearLayout.LayoutParams(WRAP, WRAP);
    countParams.setMarginStart(picker.dp(8));
    notes.addView(count, countParams);
    picker.content.addView(notes, new LinearLayout.LayoutParams(MATCH, WRAP));

    if (date) {
      LinearLayout quickRow = new LinearLayout(activity);
      quickRow.setOrientation(LinearLayout.HORIZONTAL);
      quickRow.setGravity(Gravity.CENTER_VERTICAL);
      quickRow.setPadding(0, picker.dp(10), 0, 0);
      if (exifDateText != null && !exifDateText.isEmpty()) {
        TextView exifChip =
            quickFillChip(
                picker,
                "EXIF 原片日期",
                AppStyle.GOLD,
                () -> {
                  input.setText(exifDateText);
                  input.setSelection(input.length());
                });
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(WRAP, WRAP);
        ep.setMarginEnd(picker.dp(8));
        quickRow.addView(exifChip, ep);
      }
      TextView todayChip =
          quickFillChip(
              picker,
              "今天",
              AppStyle.INK,
              () -> {
                input.setText(todayDateImprintText());
                input.setSelection(input.length());
              });
      quickRow.addView(todayChip, new LinearLayout.LayoutParams(WRAP, WRAP));
      picker.content.addView(quickRow, new LinearLayout.LayoutParams(MATCH, WRAP));
    }

    Runnable syncUi =
        () -> {
          String cur = input.getText().toString();
          count.setText(String.format(Locale.getDefault(), "%d / %d", cur.length(), limit));
          clearBtn.setVisibility(cur.isEmpty() ? View.GONE : View.VISIBLE);
          if (date) {
            if (cur.trim().isEmpty()) {
              datePreview.setDateText("-- -- --");
              datePreview.setAlpha(0.42f);
            } else {
              datePreview.setDateText(cur.replace('’', '\'').replace(',', '.'));
              datePreview.setAlpha(1f);
            }
          } else {
            if (cur.trim().isEmpty()) {
              livePreview.setText("点击输入相纸文字");
              livePreview.setAlpha(0.45f);
            } else {
              livePreview.setText(cur.toUpperCase(Locale.ROOT));
              livePreview.setAlpha(1f);
            }
          }
        };
    syncUi.run();
    input.addTextChangedListener(
        new TextWatcher() {
          @Override
          public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

          @Override
          public void onTextChanged(CharSequence s, int start, int before, int count) {}

          @Override
          public void afterTextChanged(Editable editable) {
            syncUi.run();
            if (help.getCurrentTextColor() == picker.accent) {
              help.setText(hint);
              help.setTextColor(AppStyle.MUTED);
              AppStyle.field(input);
              input.setPadding(picker.dp(14), 0, picker.dp(42), 0);
            }
          }
        });

    Runnable apply =
        () -> {
          String entered = input.getText().toString();
          if (entered.length() > limit || !allowed.matcher(entered).matches()) {
            help.setText(String.join("\n", "请检查输入字符", hint));
            help.setTextColor(picker.accent);
            GradientDrawable invalid = AppStyle.shape(activity, AppStyle.FIELD, AppStyle.R_SMALL, false);
            invalid.setStroke(picker.dp(1.25f), picker.accent);
            input.setBackground(invalid);
            input.requestFocus();
            return;
          }
          String normalized =
              date ? entered.replace('’', '\'').replace(',', '.') : entered.toUpperCase(Locale.ROOT);
          picker.dialog.dismiss();
          onApply.accept(normalized);
        };
    picker.addAction("取消", false, picker.dialog::dismiss);
    picker.addAction("应用", true, apply);
    input.setOnEditorActionListener(
        (field, action, event) -> {
          if (action != EditorInfo.IME_ACTION_DONE) return false;
          apply.run();
          return true;
        });
    picker.show(input);
  }

  private static TextView quickFillChip(
      PickerDialogs picker, String label, int textColor, Runnable onTap) {
    TextView chip = picker.text(label, 11.5f, textColor, AppStyle.FONT_SEMIBOLD);
    chip.setSingleLine(true);
    chip.setGravity(Gravity.CENTER);
    chip.setMinHeight(picker.dp(36));
    chip.setPadding(picker.dp(12), picker.dp(6), picker.dp(12), picker.dp(6));
    chip.setFocusable(true);
    chip.setClickable(true);
    GradientDrawable bg = AppStyle.shape(picker.activity, AppStyle.CONTROL, 999f, false);
    bg.setStroke(Math.max(1, picker.dp(.75f)), AppStyle.OUTLINE);
    chip.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(AppStyle.RIPPLE),
            bg,
            AppStyle.shape(picker.activity, Color.WHITE, 999f, false)));
    chip.setOnClickListener(v -> onTap.run());
    return chip;
  }

  static void licenses(
      Activity activity, View anchor, String[] names, Function<String, String> read) {
    PickerDialogs picker = new PickerDialogs(activity, anchor, false);
    picker.setHeader(0, "许可与署名", null, null);
    for (String name : names) {
      picker.addRow(
          picker.option(
              name,
              Style.LANGUAGE,
              0,
              false,
              false,
              () -> {
                String body = read.apply(name);
                if (body != null) {
                  picker.dialog.dismiss();
                  showLicense(
                      activity, anchor, name, body, () -> licenses(activity, anchor, names, read));
                }
              }));
    }
    picker.show();
  }

  private static void showLicense(
      Activity activity, View anchor, String name, String body, Runnable goBack) {
    PickerDialogs picker = new PickerDialogs(activity, anchor, false);
    picker.setHeader(
        0,
        name,
        "开源许可与免责声明",
        () -> {
          picker.dialog.dismiss();
          goBack.run();
        });
    picker.content.setPadding(picker.dp(18), picker.dp(4), picker.dp(18), picker.dp(16));
    TextView bodyView = picker.text(body, AppStyle.TYPE_BODY, AppStyle.INK, AppStyle.FONT_REGULAR);
    bodyView.setTypeface(Typeface.MONOSPACE);
    bodyView.setTextSize(11.5f);
    bodyView.setLineSpacing(picker.dp(4), 1);
    bodyView.setPadding(picker.dp(12), picker.dp(12), picker.dp(12), picker.dp(12));
    GradientDrawable boxBg = AppStyle.shape(activity, AppStyle.CONTROL, AppStyle.R_MEDIUM, false);
    boxBg.setStroke(Math.max(1, picker.dp(.75f)), AppStyle.OUTLINE);
    bodyView.setBackground(boxBg);
    picker.content.addView(bodyView, new LinearLayout.LayoutParams(MATCH, WRAP));
    picker.show();
  }

  private PickerDialogs(Activity activity, View anchor, boolean textInput) {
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

    headerRow = new LinearLayout(activity);
    headerRow.setOrientation(LinearLayout.HORIZONTAL);
    headerRow.setGravity(Gravity.CENTER_VERTICAL);
    headerRow.setBaselineAligned(false);
    headerRow.setPadding(dp(18), dp(14), dp(14), dp(8));

    backBtn =
        PlayModalChrome.backCircleButton(
            activity,
            "picker.back",
            () -> {
              if (onBackAction != null) onBackAction.run();
            });
    backBtn.setVisibility(View.GONE);
    LinearLayout.LayoutParams backLp =
        new LinearLayout.LayoutParams(
            dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP), dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP));
    backLp.setMarginEnd(dp(6));
    headerRow.addView(backBtn, backLp);

    leadIconHolder = new FrameLayout(activity);
    leadIconHolder.setVisibility(View.GONE);
    LinearLayout.LayoutParams leadLp =
        new LinearLayout.LayoutParams(
            dp(UiPolishPolicy.PLAY_MODAL_LEAD_ICON_DP),
            dp(UiPolishPolicy.PLAY_MODAL_LEAD_ICON_DP));
    leadLp.setMarginEnd(dp(10));
    headerRow.addView(leadIconHolder, leadLp);

    LinearLayout headerCopy = column();
    titleView = text("", 17f, AppStyle.INK, AppStyle.FONT_BOLD);
    titleView.setAccessibilityHeading(true);
    titleView.setMaxLines(2);
    titleView.setEllipsize(TextUtils.TruncateAt.END);
    headerCopy.addView(titleView, new LinearLayout.LayoutParams(MATCH, WRAP));

    subtitleView = text("", 11.5f, AppStyle.MUTED, AppStyle.FONT_MEDIUM);
    AppStyle.setNumericTypeface(subtitleView, AppStyle.FONT_MEDIUM);
    subtitleView.setVisibility(View.GONE);
    subtitleView.setPadding(0, dp(2), 0, 0);
    headerCopy.addView(subtitleView, new LinearLayout.LayoutParams(MATCH, WRAP));
    headerRow.addView(headerCopy, new LinearLayout.LayoutParams(0, WRAP, 1));

    closeBtn = PlayModalChrome.closeCircleButton(activity, "picker.close", dialog::cancel);
    LinearLayout.LayoutParams closeLp =
        new LinearLayout.LayoutParams(
            dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP), dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP));
    closeLp.setMarginStart(dp(6));
    headerRow.addView(closeBtn, closeLp);
    card.addView(headerRow, new LinearLayout.LayoutParams(MATCH, WRAP));

    scroll = new ScrollView(activity);
    scroll.setClipToPadding(false);
    scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
    AppStyle.hideScrollBars(scroll);
    content = column();
    content.setPadding(dp(12), dp(2), dp(12), dp(10));
    scroll.addView(content, new ScrollView.LayoutParams(MATCH, WRAP));
    FrameLayout scrollWrap =
        AppStyle.wrapScrollFade(activity, scroll, AppStyle.SURFACE, 16, 20, true);
    card.addView(scrollWrap, new LinearLayout.LayoutParams(MATCH, 0, 1));

    footerDivider = new View(activity);
    footerDivider.setBackgroundColor(AppStyle.DIVIDER);
    footerDivider.setVisibility(View.GONE);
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
    footer.setPadding(dp(16), dp(10), dp(16), dp(14));
    footer.setVisibility(View.GONE);
    card.addView(footer, new LinearLayout.LayoutParams(MATCH, WRAP));

    scrim = new View(activity);
    scrim.setBackgroundColor(Color.BLACK);
    scrim.setAlpha(0f);
    scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    modal = new ModalLayout(activity, anchor, scrim, card, textInput);
    modal.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    modal.setOnClickListener(v -> dialog.cancel());
    modal.setFocusableInTouchMode(true);
    dialog.setContentView(modal);
    Window window = dialog.getWindow();
    window.setWindowAnimations(0);
    window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
    window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
    window.setSoftInputMode(
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            | (textInput
                ? WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                : WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN));
    if (!textInput) window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
    Haptics.install(window);
  }

  private void setHeader(int iconResId, String title, String subtitle, Runnable onBack) {
    titleView.setText(title);
    dialog.setTitle(title);
    if (subtitle != null && !subtitle.isEmpty()) {
      subtitleView.setText(subtitle);
      subtitleView.setVisibility(View.VISIBLE);
    } else {
      subtitleView.setVisibility(View.GONE);
    }
    this.onBackAction = onBack;
    backBtn.setVisibility(onBack != null ? View.VISIBLE : View.GONE);
    leadIconHolder.removeAllViews();
    if (iconResId != 0) {
      FrameLayout box = PlayModalChrome.leadIconBox(activity, iconResId);
      leadIconHolder.addView(box, new FrameLayout.LayoutParams(MATCH, MATCH));
      leadIconHolder.setVisibility(View.VISIBLE);
    } else {
      leadIconHolder.setVisibility(View.GONE);
    }
  }

  private void buildTonalZoneGrid(String[] options, int selected, IntConsumer onPick) {
    content.setPadding(dp(14), dp(4), dp(14), dp(12));
    LinearLayout grid = column();
    LinearLayout row = null;
    for (int i = 0; i < options.length; i++) {
      if (i % 2 == 0) {
        row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(MATCH, WRAP);
        if (grid.getChildCount() > 0) rp.topMargin = dp(8);
        grid.addView(row, rp);
      }
      final int idx = i;
      final boolean isSel = i == selected;
      String label = options[i];

      LinearLayout cardCell = column();
      cardCell.setGravity(Gravity.CENTER);
      cardCell.setMinimumHeight(dp(76));
      cardCell.setPadding(dp(12), dp(12), dp(12), dp(10));
      cardCell.setClickable(true);
      cardCell.setFocusable(true);
      GradientDrawable bg =
          AppStyle.shape(
              activity, isSel ? AppStyle.ACCENT_SOFT : AppStyle.CONTROL, UiPolishPolicy.PLAY_CARD_R_DP, false);
      bg.setStroke(
          Math.max(1, dp(isSel ? 1.5f : .75f)),
          isSel ? AppStyle.GOLD : AppStyle.OUTLINE);
      cardCell.setBackground(
          new RippleDrawable(
              ColorStateList.valueOf(AppStyle.RIPPLE),
              bg,
              AppStyle.shape(activity, Color.WHITE, UiPolishPolicy.PLAY_CARD_R_DP, false)));

      View ring = tonalZoneIcon(i);
      ring.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(dp(26), dp(26));
      rLp.bottomMargin = dp(7);
      cardCell.addView(ring, rLp);

      TextView tv =
          text(
              label,
              AppStyle.TYPE_BODY,
              isSel ? accent : AppStyle.INK,
              isSel ? AppStyle.FONT_BOLD : AppStyle.FONT_SEMIBOLD);
      tv.setGravity(Gravity.CENTER);
      cardCell.addView(tv, new LinearLayout.LayoutParams(MATCH, WRAP));

      cardCell.setContentDescription(label);
      cardCell.setAccessibilityDelegate(
          new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(
                View hostView, AccessibilityNodeInfo info) {
              super.onInitializeAccessibilityNodeInfo(hostView, info);
              info.setClassName(RadioButton.class.getName());
              info.setCheckable(true);
              info.setChecked(isSel);
            }
          });
      cardCell.setOnClickListener(v -> onPick.accept(idx));

      LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, WRAP, 1f);
      if (i % 2 == 0) cp.setMarginEnd(dp(8));
      row.addView(cardCell, cp);
    }
    content.addView(grid, new LinearLayout.LayoutParams(MATCH, WRAP));
  }

  private View tonalZoneIcon(int index) {
    return new View(activity) {
      private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
      private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
      private final RectF oval = new RectF();

      @Override
      protected void onDraw(Canvas canvas) {
        float pad = Math.max(1f, dp(1f));
        oval.set(pad, pad, getWidth() - pad, getHeight() - pad);
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(Math.max(1f, dp(1f)));
        strokePaint.setColor(AppStyle.OUTLINE);

        if (index == 0) {
          fillPaint.setColor(0xffeeeff4);
          canvas.drawArc(oval, -45f, 180f, true, fillPaint);
          fillPaint.setColor(0xff141418);
          canvas.drawArc(oval, 135f, 180f, true, fillPaint);
        } else if (index == 1) {
          fillPaint.setColor(0xff7a7a84);
          canvas.drawOval(oval, fillPaint);
          fillPaint.setColor(0xff141418);
          canvas.drawArc(oval, 110f, 185f, true, fillPaint);
        } else if (index == 2) {
          fillPaint.setColor(0xff92929c);
          canvas.drawOval(oval, fillPaint);
          fillPaint.setColor(0xff62626c);
          canvas.drawArc(oval, 135f, 180f, true, fillPaint);
        } else {
          fillPaint.setColor(0xffd4d4dc);
          canvas.drawOval(oval, fillPaint);
          fillPaint.setColor(0xffffffff);
          canvas.drawArc(oval, -45f, 180f, true, fillPaint);
        }
        canvas.drawOval(oval, strokePaint);
      }
    };
  }

  private void show() {
    show(null);
  }

  private void show(View initialFocus) {
    if (!ACTIVE.contains(this)) ACTIVE.add(this);
    FoldableUi.configureEdgeToEdgeModalWindow(dialog.getWindow(), modal);
    dialog.show();
    FoldableUi.configureEdgeToEdgeModalWindow(dialog.getWindow(), modal);
    animateEnter();
    if (initialFocus != null) {
      initialFocus.requestFocus();
      initialFocus.post(
          () -> {
            android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager)
                    activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
              imm.showSoftInput(
                  initialFocus, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            }
          });
    } else {
      modal.requestFocus();
    }
  }

  static void dismissAllFor(Activity host) {
    if (host == null || ACTIVE.isEmpty()) return;
    for (PickerDialogs p : new ArrayList<>(ACTIVE)) {
      if (p.activity != host) continue;
      ACTIVE.remove(p);
      p.modalDismissing = true;
      p.cancelModalAnim();
      if (p.dialog.isShowing()) {
        try {
          p.dialog.dismissImmediately();
        } catch (IllegalArgumentException ignored) {
        }
      }
    }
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

  private void addRow(View row) {
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH, WRAP);
    if (content.getChildCount() > 0) params.topMargin = dp(4);
    content.addView(row, params);
  }

  private void scrollToRow(View row) {
    if (row == null) return;
    scroll.post(
        () -> {
          int top = scroll.getScrollY();
          if (row.getTop() < top || row.getBottom() > top + scroll.getHeight()) {
            scroll.scrollTo(0, row.getTop());
          }
        });
  }

  private View option(
      String option, Style style, int index, boolean checked, boolean single, Runnable onPick) {
    String label = style == Style.LANGUAGE ? option : option;
    String detail = "", value = "";
    if (style == Style.FORMAT) {
      int at = label.lastIndexOf(" · ");
      if (at >= 0) {
        value = label.substring(at + 3);
        label = label.substring(0, at);
      }
    } else if (style == Style.DESCRIPTION
        || style == Style.BW_FILTER
        || style == Style.ENGINE_MODE) {
      String[] parts = label.split(" · | — |：|: ", 2);
      label = parts[0];
      if (parts.length > 1) detail = parts[1];
    }

    LinearLayout row = new LinearLayout(activity);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setBaselineAligned(false);
    row.setPadding(dp(10), dp(9), dp(10), dp(9));
    row.setMinimumHeight(dp(50));
    row.setBackground(rowBackground(checked));
    row.setOnClickListener(v -> onPick.run());
    row.setFocusable(true);

    if (style == Style.HSL || style == Style.DATE_COLOR) {
      View swatch = new View(activity);
      swatch.setBackground(
          PlayModalChrome.strokedCircle(
              activity, (style == Style.HSL ? HSL_COLORS : DATE_COLORS)[index], 1f, AppStyle.OUTLINE));
      prependIcon(row, swatch, 18, 18);
    } else if (style == Style.DATE_POSITION) {
      prependIcon(row, cornerIcon(index, checked), 22, 16);
    } else if (style == Style.FORMAT) {
      prependIcon(row, formatGateIcon(index, checked), 32, 24);
    } else if (style == Style.BW_FILTER) {
      prependIcon(row, wrattenLensView(index), 26, 26);
    } else if (style == Style.ENGINE_MODE) {
      String code = ENGINE_CODES[Math.max(0, Math.min(ENGINE_CODES.length - 1, index))];
      TextView badge = PlayModalChrome.badgeChip(activity, code, index == 0);
      badge.setMinWidth(dp(44));
      LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(WRAP, WRAP);
      bp.setMarginEnd(dp(10));
      badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      row.addView(badge, bp);
    }

    LinearLayout labels = column();
    LinearLayout titleLine = new LinearLayout(activity);
    titleLine.setOrientation(LinearLayout.HORIZONTAL);
    titleLine.setGravity(Gravity.CENTER_VERTICAL);
    titleLine.addView(
        text(
            label,
            AppStyle.TYPE_BODY,
            checked ? accent : AppStyle.INK,
            checked ? AppStyle.FONT_SEMIBOLD : AppStyle.FONT_MEDIUM));
    if (style == Style.BW_FILTER && index >= 0 && index < BW_CODES.length) {
      TextView codePill = PlayModalChrome.badgeChip(activity, BW_CODES[index], false);
      LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(WRAP, WRAP);
      cp.setMarginStart(dp(7));
      titleLine.addView(codePill, cp);
    }
    labels.addView(titleLine);

    if (!detail.isEmpty()) {
      TextView description =
          text(detail, AppStyle.TYPE_LABEL, AppStyle.MUTED, AppStyle.FONT_REGULAR);
      description.setPadding(0, dp(2), 0, 0);
      labels.addView(description);
    }
    labels.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    row.addView(labels, new LinearLayout.LayoutParams(0, WRAP, 1));

    if (!value.isEmpty()) {
      TextView measurement = text(value, AppStyle.TYPE_LABEL, AppStyle.MUTED, AppStyle.FONT_BOLD);
      AppStyle.setNumericTypeface(measurement, AppStyle.FONT_BOLD);
      measurement.setPadding(dp(7), dp(3), dp(7), dp(3));
      GradientDrawable valBg = AppStyle.shape(activity, AppStyle.CONTROL, 7f, false);
      valBg.setStroke(Math.max(1, dp(.6f)), AppStyle.OUTLINE);
      measurement.setBackground(valBg);
      measurement.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      row.addView(measurement, trailingParams(WRAP, WRAP));
    }

    ImageView indicator = new ImageView(activity);
    indicator.setImageResource(
        single ? R.drawable.ic_material_check : R.drawable.ic_material_chevron_right);
    indicator.setColorFilter(single ? accent : AppStyle.MUTED);
    indicator.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    indicator.setVisibility(single && !checked ? View.INVISIBLE : View.VISIBLE);
    row.addView(indicator, trailingParams(dp(20), dp(20)));
    row.setContentDescription(
        label + (value.isEmpty() ? "" : ", " + value) + (detail.isEmpty() ? "" : ". " + detail));
    row.setAccessibilityDelegate(
        new View.AccessibilityDelegate() {
          @Override
          public void onInitializeAccessibilityNodeInfo(View view, AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(view, info);
            info.setClassName(single ? RadioButton.class.getName() : Button.class.getName());
            info.setCheckable(single);
            info.setChecked(checked);
          }
        });
    return row;
  }

  private View formatGateIcon(int index, boolean checked) {
    return new View(activity) {
      private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
      private final RectF box = new RectF();

      @Override
      protected void onDraw(Canvas canvas) {
        // index 0 = 36mm (3:2), index 1 = 60mm (6:4.5 large), index 2 = 18mm (half-frame small)
        float wDp = index == 1 ? 30f : index == 2 ? 19f : 26f;
        float hDp = index == 1 ? 22f : index == 2 ? 14f : 17.5f;
        float wPx = dp(wDp);
        float hPx = dp(hDp);
        float left = (getWidth() - wPx) * .5f;
        float top = (getHeight() - hPx) * .5f;
        box.set(left, top, left + wPx, top + hPx);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(checked ? AppStyle.ACCENT_SOFT : AppStyle.CONTROL);
        canvas.drawRoundRect(box, dp(3), dp(3), paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, dp(checked ? 1.5f : 1.1f)));
        paint.setColor(checked ? accent : AppStyle.MUTED);
        canvas.drawRoundRect(box, dp(3), dp(3), paint);
      }
    };
  }

  private View wrattenLensView(int index) {
    final int color = BW_COLORS[Math.max(0, Math.min(BW_COLORS.length - 1, index))];
    final boolean clearRing = color == Color.TRANSPARENT;
    return new View(activity) {
      private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
      private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
      private final DashPathEffect dash =
          new DashPathEffect(new float[] {dp(3), dp(2.5f)}, 0f);

      @Override
      protected void onDraw(Canvas canvas) {
        float cx = getWidth() * .5f;
        float cy = getHeight() * .5f;
        float r = Math.min(cx, cy) - Math.max(1f, dp(1.5f));
        if (!clearRing) {
          fill.setStyle(Paint.Style.FILL);
          fill.setColor(color);
          canvas.drawCircle(cx, cy, r, fill);
        }
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1f, dp(1.4f)));
        rim.setColor(clearRing ? AppStyle.MUTED : 0x55000000);
        rim.setPathEffect(clearRing ? dash : null);
        canvas.drawCircle(cx, cy, r, rim);
      }
    };
  }

  private RippleDrawable rowBackground(boolean checked) {
    StateListDrawable fill = new StateListDrawable();
    GradientDrawable focus = AppStyle.shape(activity, AppStyle.CONTROL, AppStyle.R_SMALL, false);
    focus.setStroke(dp(1), accent);
    fill.addState(new int[] {android.R.attr.state_focused}, focus);
    fill.addState(
        new int[] {},
        AppStyle.shape(
            activity, checked ? AppStyle.ACCENT_SOFT : Color.TRANSPARENT, AppStyle.R_SMALL, false));
    return new RippleDrawable(
        ColorStateList.valueOf(AppStyle.RIPPLE),
        fill,
        AppStyle.shape(activity, Color.WHITE, AppStyle.R_SMALL, false));
  }

  private View cornerIcon(int index, boolean checked) {
    return new View(activity) {
      private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

      @Override
      protected void onDraw(Canvas canvas) {
        float stroke = dp(1), inset = stroke / 2f;
        paint.setColor(AppStyle.MUTED);
        paint.setStrokeWidth(stroke);
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawRoundRect(
            inset, inset, getWidth() - inset, getHeight() - inset, dp(3), dp(3), paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(checked ? accent : AppStyle.INK);
        canvas.drawCircle(
            index % 2 == 0 ? getWidth() - dp(4) : dp(4),
            index < 2 ? getHeight() - dp(4) : dp(4),
            dp(2),
            paint);
      }
    };
  }

  private void prependIcon(LinearLayout row, View icon, int width, int height) {
    icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(width), dp(height));
    params.setMarginEnd(dp(10));
    row.addView(icon, params);
  }

  private LinearLayout.LayoutParams trailingParams(int width, int height) {
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
    params.setMarginStart(dp(10));
    return params;
  }

  private void addAction(String label, boolean primary, Runnable run) {
    if (closeBtn != null && closeBtn.getVisibility() != View.GONE) {
      closeBtn.setVisibility(View.GONE);
      headerRow.setPadding(dp(18), dp(18), dp(18), dp(10));
    }
    footerDivider.setVisibility(View.VISIBLE);
    footer.setVisibility(View.VISIBLE);
    TextView action =
        PlayModalChrome.actionButton(
            activity,
            label,
            primary ? PlayModalChrome.ActionStyle.PRIMARY : PlayModalChrome.ActionStyle.SECONDARY,
            run);
    LinearLayout.LayoutParams params =
        new LinearLayout.LayoutParams(0, dp(UiPolishPolicy.PLAY_MODAL_ACTION_H_DP), 1f);
    if (footer.getChildCount() > 0) params.setMarginStart(dp(8));
    footer.addView(action, params);
  }

  private static String normalizeCorner(String raw) {
    if ("bottom_left".equals(raw) || "top_right".equals(raw) || "top_left".equals(raw)) {
      return raw;
    }
    return "bottom_right";
  }

  private static String todayDateImprintText() {
    return "'" + new SimpleDateFormat("yy MM dd", Locale.US).format(new Date());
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

  /** Centers the card in the available app window, or its source pane at a physical hinge. */
  private static final class ModalLayout extends ViewGroup {
    private final Activity activity;
    private final View anchor, scrim, card;
    private final boolean textInput;
    private final Rect area = new Rect(), hinge = new Rect(), safeInsets = new Rect();
    private final int[] origin = new int[2], other = new int[2];
    private Runnable stopObserving;

    ModalLayout(Activity activity, View anchor, View scrim, View card, boolean textInput) {
      super(activity);
      this.activity = activity;
      this.anchor = anchor;
      this.scrim = scrim;
      this.card = card;
      this.textInput = textInput;
      addView(scrim);
      addView(card);
      setOnApplyWindowInsetsListener(
          (v, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
              android.graphics.Insets sys =
                  insets.getInsets(
                      android.view.WindowInsets.Type.systemBars()
                          | android.view.WindowInsets.Type.ime()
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
              activity,
              FoldableLayout.alertDialogMaxDp(FoldableUi.windowWidthDp(activity), !textInput));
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
      boolean before =
          vertical ? first.width() >= second.width() : first.height() >= second.height();
      if (anchor != null && anchor.isShown() && anchor.isAttachedToWindow()) {
        anchor.getLocationOnScreen(other);
        before =
            vertical
                ? other[0] - origin[0] + anchor.getWidth() / 2 < split.centerX()
                : other[1] - origin[1] + anchor.getHeight() / 2 < split.centerY();
      }
      if (first.isEmpty()) before = false;
      if (second.isEmpty()) before = true;
      Rect pane = before ? first : second;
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
