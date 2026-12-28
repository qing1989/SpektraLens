// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Three home tabs with a centered light table and symmetric outer touch targets. */
final class PlayHomeNavRow extends LinearLayout {
  private final Drawable indicator;
  private int centerText, sideText;
  private int selected;
  private int leftEdge, rightEdge;
  private ValueAnimator slide;

  PlayHomeNavRow(Context context) {
    super(context);
    setGravity(Gravity.CENTER_VERTICAL);
    setWillNotDraw(false);
    indicator = AppStyle.playNavDockIndicator(context, UiPolishPolicy.PLAY_DOCK_INNER_R_DP);
  }

  void addTab(View item, TextView label, int height) {
    // Reserve the selected face before the first layout so changing tabs never moves the labels.
    Paint paint = new Paint(label.getPaint());
    paint.setTypeface(AppStyle.typeface(getContext(), AppStyle.FONT_SEMIBOLD));
    paint.setTextSize(label.getAutoSizeMaxTextSize());
    int desired = (int) Math.ceil(paint.measureText(label.getText().toString()));
    boolean center = getChildCount() == 1;
    if (center) centerText = desired;
    else sideText = Math.max(sideText, desired);
    addView(item, new LayoutParams(0, height, center ? 0 : 1));
  }

  @Override
  protected void onMeasure(int widthSpec, int heightSpec) {
    int width = MeasureSpec.getSize(widthSpec);
    // At large font scales, share the text budget in proportion to the full labels.
    // The two side slots stay symmetric and never donate their minimum touch area.
    int inset = AppStyle.dp(getContext(), 16);
    int textBudget = Math.max(0, width - 3 * inset);
    float scale = Math.min(1f, textBudget / (float) Math.max(1, centerText + 2 * sideText));
    int desired = inset + Math.round(centerText * scale);
    int limit = width - 2 * AppStyle.dp(getContext(), 48);
    LayoutParams center = (LayoutParams) getChildAt(1).getLayoutParams();
    center.width = Math.max(width / 3, Math.min(desired, limit));
    super.onMeasure(widthSpec, heightSpec);
  }

  @Override
  protected void onLayout(boolean changed, int l, int t, int r, int b) {
    super.onLayout(changed, l, t, r, b);
    if (changed || rightEdge == 0) select(selected, false);
  }

  void select(int index, boolean animate) {
    selected = index;
    if (slide != null) slide.cancel();
    View item = getChildAt(index);
    int left = item.getLeft(), right = item.getRight();
    if (!animate || !AppMotion.enabled() || rightEdge == 0) {
      leftEdge = left;
      rightEdge = right;
      invalidate();
      return;
    }
    int startLeft = leftEdge, startRight = rightEdge;
    slide = ValueAnimator.ofFloat(0f, 1f);
    slide.setDuration(240);
    slide.setInterpolator(AppMotion.PRECISION_OUT);
    slide.addUpdateListener(a -> {
      float t = (float) a.getAnimatedValue();
      leftEdge = Math.round(startLeft + (left - startLeft) * t);
      rightEdge = Math.round(startRight + (right - startRight) * t);
      invalidate();
    });
    slide.start();
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    // Slide the capsule without scaling its rounded ends or requesting another layout.
    indicator.setBounds(0, 0, rightEdge - leftEdge, getHeight());
    int save = canvas.save();
    canvas.translate(leftEdge, 0);
    indicator.draw(canvas);
    canvas.restoreToCount(save);
  }

  @Override
  protected void onDetachedFromWindow() {
    if (slide != null) slide.cancel();
    super.onDetachedFromWindow();
  }
}
