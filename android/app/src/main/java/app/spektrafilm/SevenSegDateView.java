// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.Gravity;
import android.view.View;

/**
 * Offscreen CPU-rasterized 7-segment quartz date-back LED renderer mirroring {@code edit_pipeline.cpp},
 * ensuring the 2-stage halation glow renders identically across all phone and foldable dialog
 * hardware compositors (never dropped by {@code clipToOutline} or animated modal layers).
 */
final class SevenSegDateView extends View {
  private static final float DATE_STROKE = 0.12f;
  private static final float DATE_DIGIT_WIDTH = 0.54f;
  private static final float DATE_TRACKING = 0.23f;
  private static final float DATE_GAP = 0.035f;
  private static final String[] DIGIT_SEGS = {
    "abcdef", "bc", "abged", "abgcd", "fgbc", "afgcd", "afgedc", "abc", "abcdefg", "abcdfg"
  };

  private final Paint farHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint nearHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path segPath = new Path();

  private String value = "";
  private boolean warmWhite;
  private float targetDigitHeightPx;
  private int horizontalGravity = Gravity.CENTER_HORIZONTAL;
  private float cachedBlurH = -1f;
  private Bitmap cachedLayer;
  private String cachedKey = "";

  SevenSegDateView(Context context, float digitHeightDp) {
    super(context);
    this.targetDigitHeightPx = digitHeightDp * context.getResources().getDisplayMetrics().density;
    farHaloPaint.setStyle(Paint.Style.FILL);
    nearHaloPaint.setStyle(Paint.Style.FILL);
    corePaint.setStyle(Paint.Style.FILL);
    applyPalette();
  }

  private void invalidateCache() {
    cachedKey = "";
    if (cachedLayer != null) {
      cachedLayer.recycle();
      cachedLayer = null;
    }
  }

  @Override
  protected void onDetachedFromWindow() {
    invalidateCache();
    super.onDetachedFromWindow();
  }

  void setDateText(String text) {
    String normalized = text == null ? "" : text.replace('\u2019', '\'').replace(',', '.');
    if (normalized.equals(value)) return;
    value = normalized;
    invalidateCache();
    requestLayout();
    invalidate();
  }

  void setWarmWhite(boolean white) {
    if (this.warmWhite == white) return;
    this.warmWhite = white;
    applyPalette();
    invalidateCache();
    invalidate();
  }

  void setHorizontalGravity(int gravity) {
    if (this.horizontalGravity == gravity) return;
    this.horizontalGravity = gravity;
    invalidateCache();
    invalidate();
  }

  private void applyPalette() {
    if (warmWhite) {
      farHaloPaint.setColor(0x88fadcba);
      nearHaloPaint.setColor(0xd4ffedd6);
      corePaint.setColor(0xfffffaf2);
    } else {
      farHaloPaint.setColor(0x94f52808);
      nearHaloPaint.setColor(0xdcff5a14);
      corePaint.setColor(0xffffa84c);
    }
  }

  static float advanceUnits(char ch) {
    if ((ch >= '0' && ch <= '9') || ch == '-') return DATE_DIGIT_WIDTH + DATE_TRACKING;
    if (ch == '\'') return 0.34f;
    if (ch == '.' || ch == ',') return 0.40f;
    return 0.55f;
  }

  static float measureUnitsWidth(String text) {
    if (text == null || text.isEmpty()) return 0f;
    float units = 0f;
    for (int i = 0; i < text.length(); i++) {
      units += advanceUnits(text.charAt(i));
    }
    return Math.max(0f, units - DATE_TRACKING);
  }

  @Override
  protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
    float glowPad = targetDigitHeightPx * 0.42f;
    float naturalW = measureUnitsWidth(value) * targetDigitHeightPx + glowPad * 2f;
    float naturalH = targetDigitHeightPx + glowPad * 2f;
    int desiredW = Math.max(1, Math.round(naturalW) + getPaddingLeft() + getPaddingRight());
    int desiredH = Math.max(1, Math.round(naturalH) + getPaddingTop() + getPaddingBottom());
    setMeasuredDimension(
        resolveSize(desiredW, widthMeasureSpec), resolveSize(desiredH, heightMeasureSpec));
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    if (value.isEmpty()) return;
    int w = getWidth();
    int hPx = getHeight();
    int availW = w - getPaddingLeft() - getPaddingRight();
    int availH = hPx - getPaddingTop() - getPaddingBottom();
    if (w <= 2 || hPx <= 2 || availW <= 2 || availH <= 2) return;

    String key = value + "|" + warmWhite + "|" + horizontalGravity + "|" + w + "x" + hPx;
    if (cachedLayer == null || cachedLayer.isRecycled() || !key.equals(cachedKey)) {
      invalidateCache();
      float h = Math.min(targetDigitHeightPx, availH * 0.62f);
      float unitsW = measureUnitsWidth(value);
      float maxDrawW = Math.max(1f, availW - h * 0.72f);
      if (unitsW > 0f && unitsW * h > maxDrawW) {
        h = maxDrawW / unitsW;
      }
      if (h < 3f) return;

      if (Math.abs(h - cachedBlurH) > 0.35f) {
        cachedBlurH = h;
        farHaloPaint.setMaskFilter(
            new BlurMaskFilter(Math.max(2f, h * 0.42f), BlurMaskFilter.Blur.NORMAL));
        nearHaloPaint.setMaskFilter(
            new BlurMaskFilter(Math.max(1.2f, h * 0.16f), BlurMaskFilter.Blur.NORMAL));
      }

      float drawW = unitsW * h;
      float glowPadX = h * 0.34f;
      float startX;
      if ((horizontalGravity & Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.START
          || (horizontalGravity & Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.LEFT) {
        startX = getPaddingLeft() + glowPadX;
      } else if ((horizontalGravity & Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.END
          || (horizontalGravity & Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.RIGHT) {
        startX = w - getPaddingRight() - glowPadX - drawW;
      } else {
        startX = getPaddingLeft() + (availW - drawW) * 0.5f;
      }
      float baselineY = getPaddingTop() + (availH + h) * 0.5f;

      segPath.reset();
      appendSevenSegPath(value, h, startX, baselineY, segPath);
      if (segPath.isEmpty()) return;

      Bitmap bmp = Bitmap.createBitmap(w, hPx, Bitmap.Config.ARGB_8888);
      Canvas off = new Canvas(bmp);
      off.drawPath(segPath, farHaloPaint);
      off.drawPath(segPath, nearHaloPaint);
      off.drawPath(segPath, corePaint);
      cachedLayer = bmp;
      cachedKey = key;
    }
    if (cachedLayer != null && !cachedLayer.isRecycled()) {
      canvas.drawBitmap(cachedLayer, 0f, 0f, null);
    }
  }

  private static void appendSevenSegPath(
      String text, float h, float startX, float baselineY, Path out) {
    float w = DATE_DIGIT_WIDTH * h;
    float th = DATE_STROKE * h;
    float gap = DATE_GAP * h;
    float x = startX;
    for (int i = 0; i < text.length(); i++) {
      char ch = text.charAt(i);
      if (ch == '\'') {
        addChamferedRect(out, x, baselineY - (0.68f * h + 0.25f * h), th, 0.25f * h);
      } else if (ch == '.' || ch == ',') {
        addChamferedRect(out, x, baselineY - th, th, th);
      } else if (ch == '-') {
        addChamferedRect(out, x + th * 0.5f, baselineY - (0.5f * (h + th)), w - th, th);
      } else if (ch == '1') {
        float mid = x + (w - th) * 0.5f;
        float halfSeg = 0.5f * h - gap * 0.5f;
        addChamferedRect(out, mid, baselineY - halfSeg, th, halfSeg);
        addChamferedRect(out, mid, baselineY - h, th, halfSeg);
      } else if (ch >= '0' && ch <= '9') {
        String segs = DIGIT_SEGS[ch - '0'];
        float upper = 0.5f * (h + th);
        float upperEnd = segs.indexOf('a') >= 0 ? h - th * 0.5f - gap : h;
        float lower = segs.indexOf('d') >= 0 ? th * 0.5f + gap : 0f;
        float lowerLen = 0.5f * (h - th) - lower;
        for (int s = 0; s < segs.length(); s++) {
          switch (segs.charAt(s)) {
            case 'a' -> addChamferedRect(out, x + th * 0.5f, baselineY - h, w - th, th);
            case 'g' ->
                addChamferedRect(out, x + th * 0.5f, baselineY - 0.5f * (h + th), w - th, th);
            case 'd' -> addChamferedRect(out, x + th * 0.5f, baselineY - th, w - th, th);
            case 'f' ->
                addChamferedRect(out, x, baselineY - upperEnd, th, Math.max(0f, upperEnd - upper));
            case 'b' ->
                addChamferedRect(
                    out, x + w - th, baselineY - upperEnd, th, Math.max(0f, upperEnd - upper));
            case 'e' ->
                addChamferedRect(
                    out, x, baselineY - (lower + lowerLen), th, Math.max(0f, lowerLen));
            case 'c' ->
                addChamferedRect(
                    out, x + w - th, baselineY - (lower + lowerLen), th, Math.max(0f, lowerLen));
            default -> {}
          }
        }
      }
      x += advanceUnits(ch) * h;
    }
  }

  /**
   * Matches {@code date_segment_distance()} in {@code edit_pipeline.cpp} ({@code chamfer = 0.36 *
   * min(w, h)}) as an 8-vertex chamfered octagon.
   */
  private static void addChamferedRect(Path path, float left, float top, float bw, float bh) {
    if (bw <= 0.1f || bh <= 0.1f) return;
    float c = Math.min(bw, bh) * 0.36f;
    float right = left + bw;
    float bottom = top + bh;
    path.moveTo(left + c, top);
    path.lineTo(right - c, top);
    path.lineTo(right, top + c);
    path.lineTo(right, bottom - c);
    path.lineTo(right - c, bottom);
    path.lineTo(left + c, bottom);
    path.lineTo(left, bottom - c);
    path.lineTo(left, top + c);
    path.close();
  }
}
