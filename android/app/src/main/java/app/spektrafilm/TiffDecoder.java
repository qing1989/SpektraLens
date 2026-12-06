// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Pure-JDK baseline/16-bit TIFF reader supporting little/big endian headers, 8/16-bit grayscale,
 * RGB and RGBA, uncompressed (tag 1) and Deflate (tags 8 / 32946), horizontal differencing
 * (Predictor=2), and strip-skipping downsampling. Returns {@code null} for camera RAW/DNG, tiled,
 * planar, or unsupported variants so callers can delegate or fail cleanly.
 */
final class TiffDecoder {
  private static final int MAX_DIM = 32768;
  private static final long MAX_PIXELS = 200_000_000L;
  private static final int MAX_IFD_ENTRIES = 512;
  private static final int MAX_DEFLATE_STRIP_OUT = 64 * 1024 * 1024;
  private static final int MAX_COMPRESSED_STRIP_IN = 64 * 1024 * 1024;

  static final class DecodedPixels {
    final int fullWidth;
    final int fullHeight;
    final int width;
    final int height;
    final int orientation;
    final boolean hasAlpha;
    final int[] argb;

    DecodedPixels(
        int fullWidth,
        int fullHeight,
        int width,
        int height,
        int orientation,
        boolean hasAlpha,
        int[] argb) {
      this.fullWidth = fullWidth;
      this.fullHeight = fullHeight;
      this.width = width;
      this.height = height;
      this.orientation = orientation;
      this.hasAlpha = hasAlpha;
      this.argb = argb;
    }
  }

  private TiffDecoder() {}

  static boolean isTiffMagic(File file) {
    if (file == null || !file.isFile()) return false;
    byte[] h = new byte[4];
    try (InputStream in = new FileInputStream(file)) {
      if (in.read(h) < 4) return false;
    } catch (IOException ignored) {
      return false;
    }
    return isTiffHeader(h);
  }

  private static boolean isTiffHeader(byte[] h) {
    if (h == null || h.length < 4) return false;
    return (h[0] == 'I' && h[1] == 'I' && (h[2] & 0xFF) == 42 && (h[3] & 0xFF) == 0)
        || (h[0] == 'M' && h[1] == 'M' && (h[2] & 0xFF) == 0 && (h[3] & 0xFF) == 42);
  }

  static DecodedPixels decodePixels(File file, int longEdge) throws IOException {
    if (file == null || !file.isFile()) return null;
    try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
      long fileLen = raf.length();
      if (fileLen < 16) return null;
      byte[] header = new byte[8];
      raf.readFully(header);
      if (!isTiffHeader(header)) return null;
      boolean le = header[0] == 'I';
      long ifdOffset = u32(header, 4, le);
      if (ifdOffset < 8 || ifdOffset + 2 > fileLen) return null;

      raf.seek(ifdOffset);
      byte[] countBuf = new byte[2];
      raf.readFully(countBuf);
      int entryCount = u16(countBuf, 0, le);
      if (entryCount <= 0 || entryCount > MAX_IFD_ENTRIES) return null;
      long entriesBytesLong = entryCount * 12L;
      if (ifdOffset + 2 + entriesBytesLong > fileLen) return null;
      byte[] ifdBytes = new byte[(int) entriesBytesLong];
      raf.readFully(ifdBytes);

      int fullW = -1;
      int fullH = -1;
      int[] bitsPerSample = null;
      int compression = 1;
      int photometric = -1;
      long[] stripOffsets = null;
      long[] stripByteCounts = null;
      int orientation = 1;
      int samplesPerPixel = 1;
      long rowsPerStrip = -1;
      int planarConfig = 1;
      int predictor = 1;
      boolean hasSubIfdsOrRaw = false;

      for (int i = 0; i < entryCount; i++) {
        int off = i * 12;
        int tag = u16(ifdBytes, off, le);
        int type = u16(ifdBytes, off + 2, le);
        long count = u32(ifdBytes, off + 4, le);
        switch (tag) {
          case 0x0100: // ImageWidth
            fullW = (int) readScalarInt(raf, ifdBytes, off, type, count, le, fileLen);
            break;
          case 0x0101: // ImageLength
            fullH = (int) readScalarInt(raf, ifdBytes, off, type, count, le, fileLen);
            break;
          case 0x0102: // BitsPerSample
            bitsPerSample = readIntArray(raf, ifdBytes, off, type, count, le, fileLen, 16);
            break;
          case 0x0103: // Compression
            compression = (int) readScalarInt(raf, ifdBytes, off, type, count, le, fileLen);
            break;
          case 0x0106: // PhotometricInterpretation
            photometric = (int) readScalarInt(raf, ifdBytes, off, type, count, le, fileLen);
            break;
          case 0x0111: // StripOffsets
            stripOffsets = readLongArray(raf, ifdBytes, off, type, count, le, fileLen);
            break;
          case 0x0112: // Orientation
            orientation = (int) readScalarInt(raf, ifdBytes, off, type, count, le, fileLen);
            break;
          case 0x0115: // SamplesPerPixel
            samplesPerPixel = (int) readScalarInt(raf, ifdBytes, off, type, count, le, fileLen);
            break;
          case 0x0116: // RowsPerStrip
            rowsPerStrip = readScalarInt(raf, ifdBytes, off, type, count, le, fileLen);
            break;
          case 0x0117: // StripByteCounts
            stripByteCounts = readLongArray(raf, ifdBytes, off, type, count, le, fileLen);
            break;
          case 0x011C: // PlanarConfiguration
            planarConfig = (int) readScalarInt(raf, ifdBytes, off, type, count, le, fileLen);
            break;
          case 0x013D: // Predictor
            predictor = (int) readScalarInt(raf, ifdBytes, off, type, count, le, fileLen);
            break;
          case 0x0142: // TileWidth
          case 0x0143: // TileLength
          case 0x014A: // SubIFDs
          case 0x828D: // CFARepeatPatternDim
          case 0x828E: // CFAPattern
          case 0xC612: // DNGVersion
            hasSubIfdsOrRaw = true;
            break;
          default:
            break;
        }
      }

      if (hasSubIfdsOrRaw) return null;
      if (fullW <= 0 || fullH <= 0 || fullW > MAX_DIM || fullH > MAX_DIM) return null;
      if ((long) fullW * fullH > MAX_PIXELS) return null;
      if (planarConfig != 1) return null;
      if (compression != 1 && compression != 8 && compression != 32946) return null;
      if (predictor != 1 && predictor != 2) return null;
      if (photometric != 0 && photometric != 1 && photometric != 2) return null;
      if (samplesPerPixel != 1 && samplesPerPixel != 3 && samplesPerPixel != 4) return null;
      if (photometric == 2 && samplesPerPixel < 3) return null;
      if ((photometric == 0 || photometric == 1) && samplesPerPixel != 1) return null;

      int bps = 0;
      if (bitsPerSample == null || bitsPerSample.length == 0) return null;
      if (bitsPerSample.length == 1) {
        bps = bitsPerSample[0];
      } else {
        if (bitsPerSample.length < samplesPerPixel) return null;
        bps = bitsPerSample[0];
        for (int s = 1; s < samplesPerPixel; s++) {
          if (bitsPerSample[s] != bps) return null;
        }
      }
      if (bps != 8 && bps != 16) return null;
      if (orientation < 1 || orientation > 8) orientation = 1;

      if (stripOffsets == null || stripOffsets.length == 0) return null;
      long rps = rowsPerStrip <= 0 ? fullH : Math.min(fullH, rowsPerStrip);
      int expectedStrips = (int) ((fullH + rps - 1) / rps);
      if (stripOffsets.length < expectedStrips) return null;
      int bytesPerSample = bps / 8;
      int rowBytes = fullW * samplesPerPixel * bytesPerSample;
      if (stripByteCounts == null) {
        if (compression != 1 || expectedStrips != 1) return null;
        stripByteCounts = new long[] {(long) rowBytes * fullH};
      } else if (stripByteCounts.length < expectedStrips) {
        return null;
      }

      int outW = fullW;
      int outH = fullH;
      if (longEdge > 0 && Math.max(fullW, fullH) > longEdge) {
        double scale = longEdge / (double) Math.max(fullW, fullH);
        outW = Math.max(1, (int) Math.round(fullW * scale));
        outH = Math.max(1, (int) Math.round(fullH * scale));
      }

      int[] out = new int[outW * outH];
      int[] xStart = new int[outW];
      int[] xEnd = new int[outW];
      for (int dx = 0; dx < outW; dx++) {
        if (outW == fullW) {
          xStart[dx] = dx;
          xEnd[dx] = dx + 1;
        } else {
          int x0 = (int) (((long) dx * fullW) / outW);
          int x1 = (int) (((long) (dx + 1) * fullW) / outW);
          if (x1 <= x0) x1 = Math.min(fullW, x0 + 1);
          xStart[dx] = x0;
          xEnd[dx] = x1;
        }
      }

      int[] dstToSrcY = new int[outH];
      for (int dy = 0; dy < outH; dy++) {
        dstToSrcY[dy] =
            outH == fullH ? dy : Math.min(fullH - 1, (int) (((dy + 0.5) * fullH) / outH));
      }

      byte[] rowBuf = new byte[rowBytes];
      int dstCursor = 0;
      for (int s = 0; s < expectedStrips && dstCursor < outH; s++) {
        int stripStartRow = (int) (s * rps);
        int stripRows = (int) Math.min(rps, fullH - stripStartRow);
        int stripEndRow = stripStartRow + stripRows;

        while (dstCursor < outH && dstToSrcY[dstCursor] < stripStartRow) dstCursor++;
        if (dstCursor >= outH || dstToSrcY[dstCursor] >= stripEndRow) continue;

        long offset = stripOffsets[s];
        long byteCount = stripByteCounts[s];
        if (offset < 0 || byteCount <= 0 || offset + byteCount > fileLen) {
          throw new EOFException("TIFF strip out of file bounds");
        }
        long expectedStripBytes = (long) stripRows * rowBytes;

        if (compression == 1) {
          if (byteCount < expectedStripBytes) {
            throw new EOFException("Truncated uncompressed TIFF strip");
          }
          int lastLocalRow = -1;
          while (dstCursor < outH && dstToSrcY[dstCursor] < stripEndRow) {
            int localRow = dstToSrcY[dstCursor] - stripStartRow;
            if (localRow != lastLocalRow) {
              raf.seek(offset + (long) localRow * rowBytes);
              raf.readFully(rowBuf);
              if (predictor == 2) undoPredictorRow(rowBuf, 0, fullW, samplesPerPixel, bps, le);
              lastLocalRow = localRow;
            }
            sampleRow(
                rowBuf,
                0,
                fullW,
                samplesPerPixel,
                bps,
                le,
                photometric,
                xStart,
                xEnd,
                out,
                dstCursor * outW);
            dstCursor++;
          }
        } else {
          if (byteCount > MAX_COMPRESSED_STRIP_IN || expectedStripBytes > MAX_DEFLATE_STRIP_OUT) {
            return null;
          }
          byte[] compressed = new byte[(int) byteCount];
          raf.seek(offset);
          raf.readFully(compressed);
          byte[] plain = inflateStrip(compressed, (int) expectedStripBytes);
          int lastLocalRow = -1;
          while (dstCursor < outH && dstToSrcY[dstCursor] < stripEndRow) {
            int localRow = dstToSrcY[dstCursor] - stripStartRow;
            int rowOff = localRow * rowBytes;
            if (rowOff + rowBytes > plain.length) {
              throw new EOFException("Truncated deflated TIFF strip");
            }
            if (localRow != lastLocalRow) {
              if (predictor == 2) undoPredictorRow(plain, rowOff, fullW, samplesPerPixel, bps, le);
              lastLocalRow = localRow;
            }
            sampleRow(
                plain,
                rowOff,
                fullW,
                samplesPerPixel,
                bps,
                le,
                photometric,
                xStart,
                xEnd,
                out,
                dstCursor * outW);
            dstCursor++;
          }
        }
      }

      if (dstCursor < outH) throw new EOFException("Incomplete TIFF image strips");
      return new DecodedPixels(fullW, fullH, outW, outH, orientation, samplesPerPixel == 4, out);
    }
  }

  private static byte[] inflateStrip(byte[] compressed, int expectedLen) throws IOException {
    Inflater inflater = new Inflater();
    try {
      inflater.setInput(compressed);
      ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(expectedLen, 262144));
      byte[] buf = new byte[32768];
      while (!inflater.finished() && out.size() < expectedLen) {
        int n = inflater.inflate(buf);
        if (n == 0) {
          if (inflater.needsInput() || inflater.needsDictionary()) break;
        } else {
          out.write(buf, 0, Math.min(n, expectedLen - out.size()));
        }
      }
      return out.toByteArray();
    } catch (DataFormatException ex) {
      throw new IOException("Corrupt deflated TIFF strip", ex);
    } finally {
      inflater.end();
    }
  }

  private static void undoPredictorRow(
      byte[] buf, int rowOff, int width, int spp, int bps, boolean le) {
    if (width <= 1) return;
    if (bps == 8) {
      int end = rowOff + width * spp;
      for (int p = rowOff + spp; p < end; p++) {
        buf[p] = (byte) ((buf[p] & 0xFF) + (buf[p - spp] & 0xFF));
      }
    } else {
      int stride = spp * 2;
      int end = rowOff + width * stride;
      for (int p = rowOff + stride; p < end; p += 2) {
        int prev = u16(buf, p - stride, le);
        int cur = u16(buf, p, le);
        writeU16(buf, p, (cur + prev) & 0xFFFF, le);
      }
    }
  }

  private static void sampleRow(
      byte[] buf,
      int rowOff,
      int fullW,
      int spp,
      int bps,
      boolean le,
      int photometric,
      int[] xStart,
      int[] xEnd,
      int[] out,
      int outOff) {
    final boolean invert = photometric == 0;
    final int outW = xStart.length;
    if (outW == fullW) {
      for (int x = 0; x < fullW; x++) {
        out[outOff + x] = readArgbPixel(buf, rowOff, x, spp, bps, le, invert);
      }
      return;
    }
    for (int dx = 0; dx < outW; dx++) {
      int x0 = xStart[dx];
      int x1 = xEnd[dx];
      int count = x1 - x0;
      if (count <= 1) {
        out[outOff + dx] = readArgbPixel(buf, rowOff, x0, spp, bps, le, invert);
      } else {
        int sumA = 0, sumR = 0, sumG = 0, sumB = 0;
        for (int sx = x0; sx < x1; sx++) {
          int c = readArgbPixel(buf, rowOff, sx, spp, bps, le, invert);
          sumA += (c >>> 24) & 0xFF;
          sumR += (c >>> 16) & 0xFF;
          sumG += (c >>> 8) & 0xFF;
          sumB += c & 0xFF;
        }
        int half = count >> 1;
        out[outOff + dx] =
            (((sumA + half) / count) << 24)
                | (((sumR + half) / count) << 16)
                | (((sumG + half) / count) << 8)
                | ((sumB + half) / count);
      }
    }
  }

  private static int readArgbPixel(
      byte[] buf, int rowOff, int x, int spp, int bps, boolean le, boolean invert) {
    if (bps == 8) {
      int p = rowOff + x * spp;
      if (spp == 1) {
        int v = buf[p] & 0xFF;
        if (invert) v = 255 - v;
        return 0xFF000000 | (v << 16) | (v << 8) | v;
      }
      int r = buf[p] & 0xFF;
      int g = buf[p + 1] & 0xFF;
      int b = buf[p + 2] & 0xFF;
      int a = spp == 4 ? (buf[p + 3] & 0xFF) : 255;
      return (a << 24) | (r << 16) | (g << 8) | b;
    }
    int p = rowOff + x * spp * 2;
    if (spp == 1) {
      int v = (u16(buf, p, le) + 128) / 257;
      if (invert) v = 255 - v;
      return 0xFF000000 | (v << 16) | (v << 8) | v;
    }
    int r = (u16(buf, p, le) + 128) / 257;
    int g = (u16(buf, p + 2, le) + 128) / 257;
    int b = (u16(buf, p + 4, le) + 128) / 257;
    int a = spp == 4 ? ((u16(buf, p + 6, le) + 128) / 257) : 255;
    return (a << 24) | (r << 16) | (g << 8) | b;
  }

  private static long readScalarInt(
      RandomAccessFile raf,
      byte[] ifdBytes,
      int off,
      int type,
      long count,
      boolean le,
      long fileLen)
      throws IOException {
    if (count < 1) return -1;
    long[] arr = readLongArray(raf, ifdBytes, off, type, 1, le, fileLen);
    return arr == null || arr.length == 0 ? -1 : arr[0];
  }

  private static int[] readIntArray(
      RandomAccessFile raf,
      byte[] ifdBytes,
      int off,
      int type,
      long count,
      boolean le,
      long fileLen,
      int maxCount)
      throws IOException {
    if (count <= 0 || count > maxCount) return null;
    long[] raw = readLongArray(raf, ifdBytes, off, type, count, le, fileLen);
    if (raw == null) return null;
    int[] out = new int[raw.length];
    for (int i = 0; i < raw.length; i++) out[i] = (int) raw[i];
    return out;
  }

  private static long[] readLongArray(
      RandomAccessFile raf,
      byte[] ifdBytes,
      int off,
      int type,
      long count,
      boolean le,
      long fileLen)
      throws IOException {
    if (count <= 0 || count > 262144) return null;
    int elemSize = type == 1 || type == 2 ? 1 : (type == 3 ? 2 : (type == 4 || type == 13 ? 4 : 0));
    if (elemSize == 0) return null;
    long totalBytes = count * elemSize;
    byte[] src;
    int base;
    if (totalBytes <= 4) {
      src = ifdBytes;
      base = off + 8;
    } else {
      long dataOffset = u32(ifdBytes, off + 8, le);
      if (dataOffset < 8 || dataOffset + totalBytes > fileLen) return null;
      src = new byte[(int) totalBytes];
      raf.seek(dataOffset);
      raf.readFully(src);
      base = 0;
    }
    long[] out = new long[(int) count];
    for (int i = 0; i < out.length; i++) {
      int p = base + i * elemSize;
      out[i] = elemSize == 1 ? (src[p] & 0xFFL) : (elemSize == 2 ? u16(src, p, le) : u32(src, p, le));
    }
    return out;
  }

  private static int u16(byte[] b, int o, boolean le) {
    return le
        ? ((b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8))
        : (((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF));
  }

  private static void writeU16(byte[] b, int o, int val, boolean le) {
    if (le) {
      b[o] = (byte) (val & 0xFF);
      b[o + 1] = (byte) ((val >> 8) & 0xFF);
    } else {
      b[o] = (byte) ((val >> 8) & 0xFF);
      b[o + 1] = (byte) (val & 0xFF);
    }
  }

  private static long u32(byte[] b, int o, boolean le) {
    if (le) {
      return (b[o] & 0xFFL)
          | ((b[o + 1] & 0xFFL) << 8)
          | ((b[o + 2] & 0xFFL) << 16)
          | ((b[o + 3] & 0xFFL) << 24);
    }
    return ((b[o] & 0xFFL) << 24)
        | ((b[o + 1] & 0xFFL) << 16)
        | ((b[o + 2] & 0xFFL) << 8)
        | (b[o + 3] & 0xFFL);
  }
}
