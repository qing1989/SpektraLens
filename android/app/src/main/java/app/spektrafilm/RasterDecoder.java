// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.os.Build;
import java.io.File;
import java.io.IOException;

/** Shared raster decode with vendor-tolerant fallbacks and strict sRGB/SDR normalization. */
final class RasterDecoder {
  static final class Result {
    Bitmap bitmap;
    int width, height;
    String decodePath = "";
    String sourceColorSpace = "";
    String sourceConfig = "";
    boolean hadGainmap;
    boolean colorConverted;
  }

  private RasterDecoder() {}

  static Result decode(File source, int longEdge) throws IOException {
    if (TiffDecoder.isTiffMagic(source)) {
      try {
        Result tiff = decodeWithTiffDecoder(source, longEdge);
        if (tiff != null) return tiff;
      } catch (IOException | RuntimeException error) {
        android.util.Log.w("SpektraLensAndroid", "TIFF decoder fallback: " + source, error);
      }
    }
    IOException first = null;
    try {
      return decodeWithImageDecoder(source, longEdge, true);
    } catch (IOException | RuntimeException error) {
      first = asIOException(error);
      android.util.Log.w("SpektraLensAndroid", "SRGB raster decode failed: " + source, error);
    }
    try {
      return decodeWithImageDecoder(source, longEdge, false);
    } catch (IOException | RuntimeException error) {
      android.util.Log.w("SpektraLensAndroid", "Relaxed raster decode failed: " + source, error);
    }
    Result fallback = decodeWithBitmapFactory(source, longEdge);
    if (fallback != null) return fallback;
    throw first == null ? new IOException("照片解码失败") : first;
  }

  private static Result decodeWithTiffDecoder(File source, int longEdge) throws IOException {
    TiffDecoder.DecodedPixels px = TiffDecoder.decodePixels(source, longEdge);
    if (px == null) return null;
    boolean swapped =
        px.orientation == androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90
            || px.orientation == androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270
            || px.orientation == androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSPOSE
            || px.orientation == androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSVERSE;
    Bitmap bmp =
        Bitmap.createBitmap(
            px.width,
            px.height,
            Bitmap.Config.ARGB_8888,
            px.hasAlpha,
            ColorSpace.get(ColorSpace.Named.SRGB));
    bmp.setPixels(px.argb, 0, px.width, 0, 0, px.width, px.height);
    Bitmap oriented = null;
    try {
      oriented = applyOrientation(bmp, px.orientation);
      if (oriented != bmp) {
        Bitmaps.release(bmp);
        bmp = oriented;
      }
      Result result = new Result();
      result.decodePath = "tiff";
      result.sourceColorSpace = "sRGB";
      result.sourceConfig = "ARGB_8888";
      result.width = swapped ? px.fullHeight : px.fullWidth;
      result.height = swapped ? px.fullWidth : px.fullHeight;
      result.bitmap = bmp;
      bmp = null;
      return result;
    } finally {
      if (bmp != null) Bitmaps.release(bmp);
    }
  }

  private static Result decodeWithImageDecoder(
      File source, int longEdge, boolean srgb) throws IOException {
    Result result = new Result();
    result.decodePath = srgb ? "image_decoder_srgb" : "image_decoder_relaxed";
    Bitmap decoded =
        ImageDecoder.decodeBitmap(
            ImageDecoder.createSource(source),
            (decoder, info, value) -> {
              decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
              decoder.setMutableRequired(true);
              if (srgb) decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
              ColorSpace infoCs = info.getColorSpace();
              if (infoCs != null) result.sourceColorSpace = infoCs.getName();
              result.width = info.getSize().getWidth();
              result.height = info.getSize().getHeight();
              if (longEdge > 0) {
                float scale =
                    Math.min(1, longEdge / (float) Math.max(result.width, result.height));
                decoder.setTargetSize(
                    Math.max(1, Math.round(result.width * scale)),
                    Math.max(1, Math.round(result.height * scale)));
              }
            });
    result.bitmap = normalise(decoded, result, longEdge);
    return result;
  }

  private static Result decodeWithBitmapFactory(File source, int longEdge) {
    BitmapFactory.Options bounds = new BitmapFactory.Options();
    bounds.inJustDecodeBounds = true;
    BitmapFactory.decodeFile(source.getAbsolutePath(), bounds);
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
    int orientation = readOrientation(source);
    boolean swapped =
        orientation == androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90
            || orientation == androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270
            || orientation == androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSPOSE
            || orientation == androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSVERSE;
    int fullW = swapped ? bounds.outHeight : bounds.outWidth;
    int fullH = swapped ? bounds.outWidth : bounds.outHeight;

    int sample = 1;
    if (longEdge > 0) {
      int max = Math.max(fullW, fullH);
      while (max / (sample * 2) >= longEdge && sample < 16) sample *= 2;
    }
    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inSampleSize = sample;
    options.inMutable = true;
    options.inPreferredConfig = Bitmap.Config.ARGB_8888;
    options.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB);
    Bitmap decoded = BitmapFactory.decodeFile(source.getAbsolutePath(), options);
    if (decoded == null) return null;
    Result result = new Result();
    result.decodePath = "bitmap_factory";
    try {
      Bitmap normal = normalise(decoded, result, longEdge);
      decoded = normal;
      Bitmap oriented = applyOrientation(normal, orientation);
      if (oriented != normal) {
        Bitmaps.release(normal);
        decoded = oriented;
      }
      if (longEdge > 0) {
        int curMax = Math.max(decoded.getWidth(), decoded.getHeight());
        if (curMax > longEdge) {
          float scale = longEdge / (float) curMax;
          Bitmap scaled =
              Bitmap.createScaledBitmap(
                  decoded,
                  Math.max(1, Math.round(decoded.getWidth() * scale)),
                  Math.max(1, Math.round(decoded.getHeight() * scale)),
                  true);
          if (scaled != decoded) {
            Bitmaps.release(decoded);
            decoded = scaled;
          }
        }
      }
      result.width = fullW;
      result.height = fullH;
      result.bitmap = decoded;
      decoded = null;
      return result;
    } catch (IOException | RuntimeException error) {
      return null;
    } finally {
      if (decoded != null) Bitmaps.release(decoded);
    }
  }

  private static int readOrientation(File source) {
    try {
      return new androidx.exifinterface.media.ExifInterface(source.getAbsolutePath())
          .getAttributeInt(
              androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
              androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL);
    } catch (IOException | RuntimeException ignored) {
      return androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL;
    }
  }

  private static Bitmap applyOrientation(Bitmap src, int orientation) {
    Matrix m = new Matrix();
    switch (orientation) {
      case androidx.exifinterface.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
        m.setScale(-1f, 1f);
        break;
      case androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180:
        m.setRotate(180f);
        break;
      case androidx.exifinterface.media.ExifInterface.ORIENTATION_FLIP_VERTICAL:
        m.setScale(1f, -1f);
        break;
      case androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSPOSE:
        m.setRotate(90f);
        m.postScale(-1f, 1f);
        break;
      case androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90:
        m.setRotate(90f);
        break;
      case androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSVERSE:
        m.setRotate(270f);
        m.postScale(-1f, 1f);
        break;
      case androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270:
        m.setRotate(270f);
        break;
      default:
        return src;
    }
    return Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
  }

  private static Bitmap normalise(Bitmap bitmap, Result meta, int longEdge) throws IOException {
    if (bitmap == null) throw new IOException("照片解码没有返回图像");
    ColorSpace srgb = ColorSpace.get(ColorSpace.Named.SRGB);
    Bitmap.Config cfg = bitmap.getConfig();
    ColorSpace cs = bitmap.getColorSpace();
    if (meta != null) {
      meta.sourceConfig = cfg == null ? "null" : cfg.name();
      if (meta.sourceColorSpace == null || meta.sourceColorSpace.isEmpty()) {
        meta.sourceColorSpace = cs == null ? "null" : cs.getName();
      }
    }

    // Strip Ultra HDR Gainmap first so SDR preview and full-res export always read identical
    // base pixels regardless of Android 14-16 display/canvas HDR behavior.
    boolean hadGainmap = false;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && bitmap.hasGainmap()) {
      hadGainmap = true;
      if (meta != null) meta.hadGainmap = true;
      if (bitmap.isMutable()) {
        bitmap.setGainmap(null);
      } else {
        Bitmap mutable =
            bitmap.copy(cfg != null ? cfg : Bitmap.Config.ARGB_8888, true);
        if (mutable != null) {
          Bitmaps.release(bitmap);
          bitmap = mutable;
          bitmap.setGainmap(null);
          cfg = bitmap.getConfig();
          cs = bitmap.getColorSpace();
        }
      }
    }

    boolean needsColorConvert = cs != null && !srgb.equals(cs);
    boolean needsConfigConvert = cfg != Bitmap.Config.ARGB_8888;
    if (needsColorConvert || needsConfigConvert) {
      if (meta != null && needsColorConvert) meta.colorConverted = true;
      Bitmap converted =
          Bitmap.createBitmap(
              bitmap.getWidth(),
              bitmap.getHeight(),
              Bitmap.Config.ARGB_8888,
              bitmap.hasAlpha(),
              srgb);
      Canvas canvas = new Canvas(converted);
      Paint paint = new Paint(Paint.DITHER_FLAG);
      paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));
      canvas.drawBitmap(bitmap, 0f, 0f, paint);
      Bitmaps.release(bitmap);
      bitmap = converted;
    }

    if (meta != null
        && (hadGainmap
            || needsColorConvert
            || !"image_decoder_srgb".equals(meta.decodePath))) {
      android.util.Log.i(
          "SpektraLensAndroid",
          "Raster normalised: path="
              + meta.decodePath
              + " edge="
              + longEdge
              + " srcCs="
              + meta.sourceColorSpace
              + " decodedCs="
              + (cs == null ? "null" : cs.getName())
              + " srcCfg="
              + meta.sourceConfig
              + " gainmap="
              + hadGainmap
              + " converted="
              + needsColorConvert);
    }
    return bitmap;
  }

  private static IOException asIOException(Throwable error) {
    return error instanceof IOException
        ? (IOException) error
        : new IOException(error.getMessage() == null ? error.toString() : error.getMessage(), error);
  }
}
