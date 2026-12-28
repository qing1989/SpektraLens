// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.graphics.text.LineBreaker;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.TextView;

/** Play library captions. Give the photo identifiers a full line before sacrificing text. */
@android.annotation.SuppressLint("ViewConstructor") // Built only from library metadata, never from XML.
final class PlayPhotoCardInfo extends ViewGroup {
  private final TextView stock, name, format, size;
  private final int gap;
  private final RowWidths widths;

  // All cards in a grid row are built before the first measure. Use one layout for the
  // row, including when a short film code sits beside a longer one.
  static final class RowWidths {
    private int compact, withSize, withName;
  }

  private enum Rows { COMPACT, FORMAT_WITH_SIZE, FORMAT_WITH_NAME, FULL_WIDTH }
  private Rows rows;

  PlayPhotoCardInfo(Context context, RowWidths widths, String look, boolean edited, String filename,
      String formatLabel, String fileSize) {
    super(context);
    int side = dp(UiPolishPolicy.PLAY_HOME_CARD_META_SIDE_DP);
    setPadding(side, dp(UiPolishPolicy.PLAY_HOME_CARD_META_TOP_DP),
        side, dp(UiPolishPolicy.PLAY_HOME_CARD_META_BOTTOM_DP));
    gap = dp(UiPolishPolicy.PLAY_HOME_CARD_META_GAP_DP);
    this.widths = widths;

    stock = label(new TextView(context), look, 13, edited ? AppStyle.GOLD : AppStyle.MUTED);
    AppStyle.setTypeface(stock, edited ? AppStyle.FONT_SEMIBOLD : AppStyle.FONT_MEDIUM);
    int dotWidth = 0;
    if (edited) {
      GradientDrawable dot = AppStyle.shape(context, AppStyle.GOLD, 3f, false);
      dot.setBounds(0, 0, dp(4.5f), dp(4.5f));
      stock.setCompoundDrawablesRelative(dot, null, null, null);
      stock.setCompoundDrawablePadding(dp(5));
      // Relative drawables may not contribute to compound padding until first layout.
      dotWidth = dot.getBounds().width() + stock.getCompoundDrawablePadding();
    }

    // Filenames are user content. Never translate them or fade out a distinguishing suffix.
    name = label(new TextView(context), filename, 11.5f, AppStyle.withAlpha(AppStyle.INK, .86f));
    AppStyle.setTypeface(name, AppStyle.FONT_REGULAR);
    boolean raw = UiPolishPolicy.isRawFormatLabel(formatLabel);
    format = label(new TextView(context), formatLabel, UiPolishPolicy.MIN_BADGE_SP,
        AppStyle.playFormatBadgeInk(raw));
    AppStyle.setNumericTypeface(format, AppStyle.FONT_BOLD);
    format.setGravity(Gravity.CENTER);
    format.setPadding(dp(7), dp(2.5f), dp(7), dp(2.5f));
    format.setBackground(AppStyle.playFormatBadgeBg(context, raw));
    size = label(new TextView(context), fileSize, AppStyle.TYPE_MICRO, AppStyle.MUTED);
    AppStyle.setNumericTypeface(size, AppStyle.FONT_REGULAR);

    int badge = naturalWidth(format);
    int title = naturalWidth(name);
    int bytes = naturalWidth(size);
    widths.compact = Math.max(widths.compact,
        Math.max(naturalWidth(stock) + dotWidth + gap + badge, title + dp(8) + bytes));
    widths.withSize = Math.max(widths.withSize, badge + gap + bytes);
    widths.withName = Math.max(widths.withName, title + gap + badge);
  }

  private int dp(float value) {
    return AppStyle.dp(getContext(), value);
  }

  private TextView label(TextView view, String text, float sp, int color) {
    view.setText(text);
    view.setTextSize(sp);
    view.setTextColor(color);
    view.setIncludeFontPadding(false);
    view.setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE);
    addView(view);
    return view;
  }

  @Override
  protected void onMeasure(int widthSpec, int heightSpec) {
    int width = MeasureSpec.getSize(widthSpec);
    int available = Math.max(0, width - getPaddingLeft() - getPaddingRight());
    int atMost = MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST);
    int natural = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
    for (int i = 0; i < getChildCount(); i++) getChildAt(i).measure(atMost, natural);

    int h = getPaddingTop() + getPaddingBottom();
    // Adjacent weighted columns can differ by a pixel.
    if (widths.compact < available) {
      rows = Rows.COMPACT;
      h += lineHeight(stock, format) + gap + lineHeight(name, size);
    } else if (widths.withSize < available) {
      rows = Rows.FORMAT_WITH_SIZE;
      h += stock.getMeasuredHeight() + name.getMeasuredHeight() + lineHeight(format, size) + 2 * gap;
    } else if (widths.withName < available) {
      rows = Rows.FORMAT_WITH_NAME;
      h += stock.getMeasuredHeight() + lineHeight(name, format) + size.getMeasuredHeight() + 2 * gap;
    } else {
      rows = Rows.FULL_WIDTH;
      h += stock.getMeasuredHeight() + name.getMeasuredHeight()
          + format.getMeasuredHeight() + size.getMeasuredHeight() + 3 * gap;
    }
    setMeasuredDimension(width, resolveSize(h, heightSpec));
  }

  private static int naturalWidth(TextView text) {
    return (int) Math.ceil(android.text.Layout.getDesiredWidth(text.getText(), text.getPaint()))
        + text.getPaddingLeft() + text.getPaddingRight();
  }

  private static int lineHeight(TextView a, TextView b) {
    return Math.max(a.getMeasuredHeight(), b.getMeasuredHeight());
  }

  private void line(int y, TextView left, TextView right) {
    int h = lineHeight(left, right);
    int x = getPaddingLeft();
    int top = y + (h - left.getMeasuredHeight()) / 2;
    left.layout(x, top, x + left.getMeasuredWidth(), top + left.getMeasuredHeight());
    x = getWidth() - getPaddingRight();
    top = y + (h - right.getMeasuredHeight()) / 2;
    right.layout(x - right.getMeasuredWidth(), top, x, top + right.getMeasuredHeight());
  }

  private int fullLine(int y, TextView view) {
    int x = getPaddingLeft();
    int end = y + view.getMeasuredHeight();
    view.layout(x, y, x + view.getMeasuredWidth(), end);
    return end + gap;
  }

  @Override
  protected void onLayout(boolean changed, int l, int t, int r, int b) {
    int y = getPaddingTop();
    if (rows == Rows.COMPACT) {
      line(y, stock, format);
      line(y + lineHeight(stock, format) + gap, name, size);
      return;
    }
    y = fullLine(y, stock);
    if (rows == Rows.FORMAT_WITH_NAME) {
      line(y, name, format);
      fullLine(y + lineHeight(name, format) + gap, size);
      return;
    }
    y = fullLine(y, name);
    if (rows == Rows.FORMAT_WITH_SIZE) {
      line(y, format, size);
    } else {
      y = fullLine(y, format);
      fullLine(y, size);
    }
  }
}
