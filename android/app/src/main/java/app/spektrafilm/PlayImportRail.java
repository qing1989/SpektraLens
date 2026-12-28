// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.Gravity;
import android.widget.TextView;

/** The Play home row shares its bounds with the welcome action. No motion while the source stalls. */
final class PlayImportRail {
  static final int TEXT_INSET_DP = 58;
  private final float dp;
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
  private final Rect crop = new Rect();
  private final RectF frame = new RectF();
  private final Path path = new Path();
  private final Drawable placeholder, check;
  private float shown, target, start;
  private ValueAnimator movement;
  Bitmap preview;

  PlayImportRail(Context context) {
    dp = context.getResources().getDisplayMetrics().density;
    placeholder = context.getDrawable(R.drawable.ic_ui_photo_gallery).mutate();
    check = context.getDrawable(R.drawable.ic_material_check).mutate();
  }

  static void styleStop(TextView stop) {
    Context c = stop.getContext();
    stop.setText("");
    stop.setMinWidth(AppStyle.dp(c, AppStyle.TOUCH_MIN));
    GradientDrawable disk = AppStyle.shape(c, AppStyle.CONTROL, 16, false);
    GradientDrawable square = AppStyle.shape(c, AppStyle.INK, 2.5f, false);
    LayerDrawable icon = new LayerDrawable(new Drawable[] {disk, square});
    int diameter = AppStyle.dp(c, 32), side = AppStyle.dp(c, 11);
    icon.setLayerSize(0, diameter, diameter);
    icon.setLayerSize(1, side, side);
    icon.setLayerGravity(0, Gravity.CENTER);
    icon.setLayerGravity(1, Gravity.CENTER);
    stop.setBackground(new RippleDrawable(ColorStateList.valueOf(AppStyle.RIPPLE), icon, null));
    stop.setPadding(0, 0, 0, 0);
  }

  void moveTo(Drawable host, float progress, boolean animate) {
    if (animate && target == progress) return;
    target = progress;
    // At 99 photos several updates can arrive within one frame. Small steps already
    // provide smooth motion. Restarting an easing curve on each of them starves the rail.
    if (!animate || !host.isVisible() || progress - shown <= .02f || !AppMotion.enabled()) {
      if (movement != null) movement.cancel();
      shown = progress;
      host.invalidateSelf();
      return;
    }
    if (movement != null && movement.isRunning()) return;
    start = shown;
    if (movement == null) {
      movement = ValueAnimator.ofFloat(0f, 1f);
      movement.setDuration(AppMotion.CONTENT_SWAP_MS);
      movement.setInterpolator(AppMotion.PRECISION_OUT);
      movement.addUpdateListener(a -> {
        shown = start + (target - start) * a.getAnimatedFraction();
        host.invalidateSelf();
      });
    }
    movement.start();
  }

  void draw(Canvas canvas, RectF b, float radius, int alpha) {
    float cy = b.centerY();
    boolean light = AppStyle.isLight();
    paint.setColor(light ? 0xfffbfbfd : 0xff1d1e23);
    paint.setAlpha(alpha);
    canvas.drawRoundRect(b, radius, radius, paint);
    float cx = b.left + 27 * dp, half = 19 * dp;
    frame.set(cx - half, cy - half, cx + half, cy + half);
    if (preview != null) {
      int w = preview.getWidth(), h = preview.getHeight(), side = Math.min(w, h);
      crop.set((w - side) / 2, (h - side) / 2, (w + side) / 2, (h + side) / 2);
      path.rewind();
      path.addRoundRect(frame, 7 * dp, 7 * dp, Path.Direction.CW);
      int save = canvas.save();
      canvas.clipPath(path);
      canvas.drawBitmap(preview, crop, frame, paint);
      canvas.restoreToCount(save);
    } else {
      paint.setColor(AppStyle.CONTROL);
      paint.setAlpha(alpha);
      canvas.drawRoundRect(frame, 7 * dp, 7 * dp, paint);
      icon(canvas, placeholder, cx, cy, 10, AppStyle.MUTED, alpha);
    }
    if (shown >= 1f) {
      icon(canvas, check, b.right - 28 * dp, cy, 11, AppStyle.GOLD, alpha);
      return;
    }
    float start = b.left + TEXT_INSET_DP * dp, end = b.right - TEXT_INSET_DP * dp;
    if (end <= start) return;
    float y = b.bottom - 14 * dp, r = 1.75f * dp;
    paint.setColor(light ? 0xffe4e4ea : 0xff393a41);
    paint.setAlpha(alpha);
    canvas.drawRoundRect(start, y - r, end, y + r, r, r, paint);
    if (shown > 0f) {
      paint.setColor(AppStyle.GOLD);
      paint.setAlpha(alpha);
      canvas.drawRoundRect(start, y - r, start + Math.max(2 * r, (end - start) * shown),
          y + r, r, r, paint);
    }
  }

  private void icon(Canvas c, Drawable icon, float x, float y, int half, int tint, int alpha) {
    int r = Math.round(half * dp);
    icon.setTint(tint);
    icon.setAlpha(alpha);
    icon.setBounds(Math.round(x) - r, Math.round(y) - r, Math.round(x) + r, Math.round(y) + r);
    icon.draw(c);
  }
}
