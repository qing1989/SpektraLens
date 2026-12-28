// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.LinearLayout;
import java.util.Arrays;

/**
 * A window onto the photo rows inside the existing home ScrollView. Retain a small margin for
 * flings. Remember measured heights, since large text can add one or two lines to an individual row.
 */
@SuppressLint("ViewConstructor")
final class PlayLibraryRows extends LinearLayout {
  interface Adapter {
    Object key(int row);
    LinearLayout create(int row);
    void release(LinearLayout row);
  }

  private final int gap;
  private final Rect viewport = new Rect();
  private final ViewTreeObserver.OnPreDrawListener beforeDraw = this::updateWindow;
  private Adapter rows;
  private int[] tops = new int[0], heights = new int[0];
  private int first, measuredWidth, estimate;
  private static final int BUFFER = 2;

  private static final class Binding {
    final int index;
    final Object key;

    Binding(int index, Object key) {
      this.index = index;
      this.key = key;
    }
  }

  PlayLibraryRows(Context context) {
    super(context);
    setOrientation(VERTICAL);
    gap = AppStyle.dp(context, 10);
    setClipChildren(false);
    setClipToPadding(false);
  }

  void clearRows() {
    if (rows != null) {
      while (getChildCount() > 0) releaseAt(getChildCount() - 1);
      rows = null;
    }
    first = 0;
    heights = tops = new int[0];
  }

  void bind(int count, Adapter adapter, boolean atTop) {
    if (rows == null) removeAllViews(); // Leaving the empty Favorites state.
    rows = adapter;
    int start = atTop ? 0 : Math.min(first, Math.max(0, count - 1));
    int end = Math.min(count, start + Math.max(6, getChildCount()));
    if (heights.length != count) {
      heights = Arrays.copyOf(heights, count);
      tops = new int[count + 1];
      requestLayout();
    }
    mount(start, end, true);
  }

  @Override protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    getViewTreeObserver().addOnPreDrawListener(beforeDraw);
  }

  @Override protected void onDetachedFromWindow() {
    getViewTreeObserver().removeOnPreDrawListener(beforeDraw);
    super.onDetachedFromWindow();
  }

  private int rowAt(int y) {
    int index = Arrays.binarySearch(tops, y);
    return Math.min(heights.length - 1, Math.max(0, index < 0 ? -index - 2 : index));
  }

  private boolean updateWindow() {
    if (rows == null || isLayoutRequested() || !isShown() || !getLocalVisibleRect(viewport))
      return true;
    int top = rowAt(viewport.top);
    int bottom = rowAt(viewport.bottom - 1) + 1;
    int start = Math.max(0, top - BUFFER);
    int end = Math.min(heights.length, bottom + BUFFER);
    int previousEnd = first + getChildCount();
    if (start == first && end == previousEnd) return true;
    boolean covered = first <= top && previousEnd >= bottom;
    mount(start, end, false);
    // A scroll-bar jump may have skipped the entire buffer. Lay it out before showing that frame.
    return covered;
  }

  private void releaseAt(int index) {
    rows.release((LinearLayout) getChildAt(index));
    removeViewAt(index);
  }

  private void mount(int start, int end, boolean refresh) {
    // Remove all superseded bindings first: an insertion can move the same photo to another row.
    for (int i = getChildCount() - 1; i >= 0; i--) {
      View child = getChildAt(i);
      Binding bound = (Binding) child.getTag();
      int index = bound.index;
      if (index < start || index >= end
          || (refresh && !rows.key(index).equals(bound.key))) {
        releaseAt(i);
      }
    }
    first = start;
    for (int i = start; i < end; i++) {
      View current = getChildAt(i - start);
      if (current != null && ((Binding) current.getTag()).index == i) continue;
      LinearLayout row = rows.create(i);
      row.setTag(new Binding(i, rows.key(i)));
      addView(row, i - start, new LayoutParams(-1, -2));
    }
  }

  @Override protected void onMeasure(int widthSpec, int heightSpec) {
    if (rows == null) {
      super.onMeasure(widthSpec, heightSpec);
      return;
    }
    int width = MeasureSpec.getSize(widthSpec);
    if (width != measuredWidth) {
      Arrays.fill(heights, 0);
      measuredWidth = width;
      estimate = 0;
    }
    int exact = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
    int natural = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
    for (int i = 0; i < getChildCount(); i++) {
      View row = getChildAt(i);
      row.measure(exact, natural);
      heights[first + i] = row.getMeasuredHeight() + gap;
      if (estimate == 0) estimate = heights[first + i];
    }
    for (int i = 0; i < heights.length; i++)
      tops[i + 1] = tops[i] + (heights[i] > 0 ? heights[i] : estimate);
    setMeasuredDimension(width, resolveSize(tops[heights.length], heightSpec));
  }

  @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
    if (rows == null) {
      super.onLayout(changed, l, t, r, b);
      return;
    }
    for (int i = 0; i < getChildCount(); i++) {
      View row = getChildAt(i);
      int y = tops[first + i];
      row.layout(0, y, r - l, y + row.getMeasuredHeight());
    }
  }
}
