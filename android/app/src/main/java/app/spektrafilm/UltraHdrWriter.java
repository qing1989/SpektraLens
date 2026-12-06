// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.graphics.Bitmap;
import android.graphics.Gainmap;
import android.os.Build;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;

/**
 * Packages raw 8-bit SDR RGB, a 1/4-resolution ALPHA_8 gain map, and the EXIF
 * TIFF block into an Ultra HDR JPEG (Android 14+), preserving EXIF and MPF offsets.
 */
final class UltraHdrWriter {
  private static final int STREAM_CHUNK_ROWS = 128;
  private static final int IO_BUFFER_BYTES = 262144;

  private UltraHdrWriter() {}

  static boolean supported() {
    return Build.VERSION.SDK_INT >= 34;
  }

  static boolean write(
      File sdrRgb8,
      int width,
      int height,
      File gainMapGray8,
      int gainWidth,
      int gainHeight,
      File exifFile,
      File output,
      float ratioMax,
      int quality)
      throws IOException {
    try (OutputStream out =
        new BufferedOutputStream(new FileOutputStream(output), IO_BUFFER_BYTES)) {
      return write(
          sdrRgb8,
          width,
          height,
          gainMapGray8,
          gainWidth,
          gainHeight,
          exifFile,
          out,
          output.getParentFile(),
          ratioMax,
          quality);
    }
  }

  /**
   * Compresses the base + gainmap bitmap into a temporary raw Ultra HDR JPEG on disk, releases the
   * pixel bitmaps immediately, and streams EXIF + MPF patching directly into {@code out}.
   *
   * @return {@code true} if the output JPEG contains an MPF gainmap segment
   */
  static boolean write(
      File sdrRgb8,
      int width,
      int height,
      File gainMapGray8,
      int gainWidth,
      int gainHeight,
      File exifFile,
      OutputStream out,
      File scratchDir,
      float ratioMax,
      int quality)
      throws IOException {
    if (Build.VERSION.SDK_INT < 34) throw new IOException("Ultra HDR requires Android 14");
    if (width <= 0 || height <= 0 || gainWidth <= 0 || gainHeight <= 0) {
      throw new IOException("Invalid HDR layer dimensions");
    }
    long expectedRgbBytes = (long) width * height * 3L;
    long expectedGainBytes = (long) gainWidth * gainHeight;
    if (sdrRgb8 == null || !sdrRgb8.isFile() || sdrRgb8.length() != expectedRgbBytes) {
      throw new IOException("HDR SDR layer missing or truncated");
    }
    if (gainMapGray8 == null
        || !gainMapGray8.isFile()
        || gainMapGray8.length() != expectedGainBytes) {
      throw new IOException("HDR gain map missing or truncated");
    }
    if (scratchDir != null && !scratchDir.isDirectory() && !scratchDir.mkdirs()) {
      throw new IOException("Cannot create Ultra HDR scratch directory");
    }

    File rawTmp = File.createTempFile("uhdr-", ".raw.tmp", scratchDir);
    try {
      Bitmap base = null;
      Bitmap gain = null;
      try {
        base = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        base.setHasAlpha(false);
        loadRgb8IntoBitmap(sdrRgb8, base, width, height);

        byte[] gainBytes = readExact(gainMapGray8, (int) expectedGainBytes);
        gain = Bitmap.createBitmap(gainWidth, gainHeight, Bitmap.Config.ALPHA_8);
        gain.copyPixelsFromBuffer(ByteBuffer.wrap(gainBytes));

        Gainmap gainmap = new Gainmap(gain);
        gainmap.setRatioMin(1f, 1f, 1f);
        gainmap.setRatioMax(ratioMax, ratioMax, ratioMax);
        gainmap.setGamma(1f, 1f, 1f);
        gainmap.setEpsilonSdr(0f, 0f, 0f);
        gainmap.setEpsilonHdr(0f, 0f, 0f);
        gainmap.setDisplayRatioForFullHdr(ratioMax);
        gainmap.setMinDisplayRatioForHdrTransition(1f);
        base.setGainmap(gainmap);

        try (OutputStream rawOut =
            new BufferedOutputStream(new FileOutputStream(rawTmp), IO_BUFFER_BYTES)) {
          if (!base.compress(Bitmap.CompressFormat.JPEG, quality, rawOut)) {
            throw new IOException("Ultra HDR JPEG encode failed");
          }
          rawOut.flush();
        }
      } finally {
        if (base != null) base.recycle();
        if (gain != null) gain.recycle();
      }

      byte[] exifBytes =
          (exifFile != null && exifFile.isFile() && exifFile.length() > 0)
              ? readAll(exifFile)
              : null;
      boolean mpfPresent = UltraHdrExif.writeFileWithExif(rawTmp, exifBytes, out);
      out.flush();
      return mpfPresent;
    } finally {
      rawTmp.delete();
    }
  }

  private static void loadRgb8IntoBitmap(File file, Bitmap target, int width, int height)
      throws IOException {
    int chunkRows = Math.min(STREAM_CHUNK_ROWS, height);
    byte[] raw = new byte[width * chunkRows * 3];
    int[] argb = new int[width * chunkRows];
    try (InputStream in = new BufferedInputStream(new FileInputStream(file), IO_BUFFER_BYTES)) {
      for (int y = 0; y < height; y += chunkRows) {
        int rows = Math.min(chunkRows, height - y);
        int byteCount = rows * width * 3;
        readFully(in, raw, byteCount);
        int pixelCount = rows * width;
        for (int i = 0, s = 0; i < pixelCount; i++, s += 3) {
          argb[i] =
              0xFF000000
                  | ((raw[s] & 0xFF) << 16)
                  | ((raw[s + 1] & 0xFF) << 8)
                  | (raw[s + 2] & 0xFF);
        }
        target.setPixels(argb, 0, width, 0, y, width, rows);
      }
    }
  }

  private static void readFully(InputStream in, byte[] dst, int len) throws IOException {
    int off = 0;
    while (off < len) {
      int n = in.read(dst, off, len - off);
      if (n < 0) throw new EOFException("Unexpected end of HDR stream");
      off += n;
    }
  }

  private static byte[] readExact(File file, int expectedLen) throws IOException {
    byte[] out = new byte[expectedLen];
    try (InputStream in = new FileInputStream(file)) {
      readFully(in, out, expectedLen);
    }
    return out;
  }

  private static byte[] readAll(File file) throws IOException {
    long len = file.length();
    if (len > 65535) throw new IOException("EXIF file exceeds 64 KB limit");
    return readExact(file, (int) len);
  }
}
