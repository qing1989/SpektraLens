// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** RGB histogram for the currently displayed preview. */
final class HistogramPanel extends LinearLayout {
  private final Chart chart;
  private final LinearLayout header;
  private final View headingGap;
  private final LinearLayout axis;
  private PreviewAnalysis frame;

  HistogramPanel(Context context) {
    super(context);
    setOrientation(VERTICAL);
    // Match the panel's content inset (16dp sides) and clear the 20dp card radius at the top.
    setPanelPadding(false);

    // The title stays so the block still reads as a named instrument once the sampling controls
    // are gone; it sits on the same optical line as the rest of the panel headings.
    header = row();
    // Type scale: TYPE_BODY for primary text in the panel (slider names use the same size), bold
    // here so the block heading still outranks them. TYPE_LABEL stays for values, TYPE_MICRO for
    // tabs and ticks — a 12sp heading used to sit between two steps and read as a third one.
    TextView title = label("直方图", AppStyle.INK, AppStyle.TYPE_BODY);
    AppStyle.setTypeface(title, AppStyle.FONT_BOLD);
    header.addView(title, new LayoutParams(0, -1, 1));
    addView(header, new LayoutParams(-1, dp(20)));

    // Same 8dp rhythm the other panels use between a heading and the block under it.
    headingGap = new View(context);
    addView(headingGap, new LayoutParams(-1, dp(8)));

    chart = new Chart(context);
    addView(chart, new LayoutParams(-1, dp(84)));

    axis = row();
    axis.addView(axisLabel("0%", Gravity.START), new LayoutParams(0, -1, 1));
    axis.addView(axisLabel("100%", Gravity.END), new LayoutParams(-2, -1));
    addView(axis, new LayoutParams(-1, dp(18)));
  }

  /** Short panels keep only the plot so the sliders below still get room. */
  void setCompact(boolean compact) {
    if (compact == (header.getVisibility() == GONE)) return;
    header.setVisibility(compact ? GONE : VISIBLE);
    headingGap.setVisibility(compact ? GONE : VISIBLE);
    axis.setVisibility(compact ? GONE : VISIBLE);
    chart.getLayoutParams().height = dp(compact ? 40 : 84);
    setPanelPadding(compact);
    chart.requestLayout();
  }

  private void setPanelPadding(boolean compact) {
    setPadding(dp(16), dp(compact ? 10 : 14), dp(16), dp(8) + (compact ? 0 : dp(1)));
  }

  private int dp(float value) {
    return Math.round(value * getResources().getDisplayMetrics().density);
  }

  private LinearLayout row() {
    LinearLayout row = new LinearLayout(getContext());
    row.setGravity(Gravity.CENTER_VERTICAL);
    return row;
  }

  /**
   * Secondary tick labels: numeric typeface like every other measurement in the editor, muted so
   * they stay below the curve work. Font padding is dropped because the row height is fixed.
   */
  private TextView axisLabel(String text, int gravity) {
    TextView view = label(text, AppStyle.MUTED, AppStyle.TYPE_MICRO);
    AppStyle.setNumericTypeface(view);
    view.setIncludeFontPadding(false);
    view.setGravity(gravity | Gravity.BOTTOM);
    view.setPadding(0, 0, 0, 0);
    return view;
  }

  private TextView label(String text, int color, int size) {
    TextView view = new TextView(getContext());
    view.setText(text);
    view.setTextColor(color);
    view.setTextSize(size);
    view.setSingleLine(true);
    view.setGravity(Gravity.CENTER_VERTICAL);
    return view;
  }

  void setFrame(PreviewAnalysis next) {
    frame = next;
    chart.update();
  }

  private static int channelColor(int channel) {
    return channel == 0 ? AppStyle.CURVE_R : channel == 1 ? AppStyle.CURVE_G : AppStyle.CURVE_B;
  }

  private final class Chart extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path trace = new Path();
    private final float[][] levels = new float[3][PreviewAnalysis.BIN_COUNT];

    Chart(Context context) {
      super(context);
      setBackground(AppStyle.shape(context, AppStyle.FIELD, AppStyle.R_SMALL, true));
      setClipToOutline(true);
      setContentDescription("RGB 直方图");
    }

    void update() {
      if (frame != null) {
        float peak = 1;
        int last = PreviewAnalysis.BIN_COUNT - 1;
        for (int c = 0; c < 3; c++) {
          int base = PreviewAnalysis.BIN_OFFSET + c * PreviewAnalysis.BIN_COUNT;
          for (int i = 0; i <= last; i++) {
            int center = frame.bins[base + i];
            float value = (frame.bins[base + Math.max(0, i - 1)] + 2f * center
                + frame.bins[base + Math.min(last, i + 1)]) * .25f;
            levels[c][i] = value;
            peak = Math.max(value, peak);
          }
        }
        for (float[] channel : levels)
          for (int i = 0; i < channel.length; i++)
            channel[i] = (float) Math.sqrt(channel[i] / peak);
      }
      invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
      int width = getWidth(), height = getHeight();
      paint.setStrokeWidth(dp(1));
      paint.setStyle(Paint.Style.STROKE);
      paint.setColor(AppStyle.DIVIDER);
      for (int i = 1; i < 4; i++)
        canvas.drawLine(width * i / 4f, 0, width * i / 4f, height, paint);
      canvas.drawLine(0, height / 2f, width, height / 2f, paint);
      if (frame == null) return;
      float baseline = height - dp(1);
      float amplitude = Math.max(0, height - dp(7));
      for (int c = 0; c < levels.length; c++) {
        float[] channel = levels[c];
        trace.rewind();
        trace.moveTo(0, baseline - amplitude * channel[0]);
        for (int i = 1; i < channel.length; i++)
          trace.lineTo(width * i / (channel.length - 1f), baseline - amplitude * channel[i]);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(channelColor(c));
        canvas.drawPath(trace, paint);
        trace.lineTo(width, baseline);
        trace.lineTo(0, baseline);
        trace.close();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(AppStyle.withAlpha(channelColor(c), .16f));
        canvas.drawPath(trace, paint);
      }
    }
  }
}
