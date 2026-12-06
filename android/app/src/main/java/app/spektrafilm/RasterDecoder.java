// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import java.io.File;
import java.io.IOException;

/** Shared raster decode with vendor-tolerant fallbacks for JPEG/PNG/HEIC/HEIF. */
final class RasterDecoder {
  static final class Result {
    Bitmap bitmap;
    int width, height;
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
    Bitmap bmp = Bitmap.createBitmap(px.width, px.height, Bitmap.Config.ARGB_8888);
    bmp.setHasAlpha(px.hasAlpha);
    bmp.setPixels(px.argb, 0, px.width, 0, 0, px.width, px.height);
    Bitmap oriented = null;
    try {
      oriented = applyOrientation(bmp, px.orientation);
      if (oriented != bmp) {
        Bitmaps.release(bmp);
        bmp = oriented;
      }
      Result result = new Result();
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
    Bitmap decoded =
        ImageDecoder.decodeBitmap(
            ImageDecoder.createSource(source),
            (decoder, info, value) -> {
              decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
              if (srgb) decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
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
    result.bitmap = normalise(decoded);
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
    options.inPreferredConfig = Bitmap.Config.ARGB_8888;
    options.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB);
    Bitmap decoded = BitmapFactory.decodeFile(source.getAbsolutePath(), options);
    if (decoded == null) return null;
    try {
      Bitmap normal = normalise(decoded);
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
      Result result = new Result();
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

  private static Bitmap normalise(Bitmap bitmap) throws IOException {
    if (bitmap == null) throw new IOException("照片解码没有返回图像");
    if (bitmap.getConfig() == Bitmap.Config.ARGB_8888) return bitmap;
    Bitmap argb = bitmap.copy(Bitmap.Config.ARGB_8888, false);
    Bitmaps.release(bitmap);
    if (argb == null) throw new IOException("无法转换照片预览");
    return argb;
  }

  private static IOException asIOException(Throwable error) {
    return error instanceof IOException
        ? (IOException) error
        : new IOException(error.getMessage() == null ? error.toString() : error.getMessage(), error);
  }
}
