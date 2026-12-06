// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Deflater;

/**
 * Pure-JDK regression tests for {@link TiffDecoder}: covers LE/BE headers, 8/16-bit grayscale,
 * RGB & RGBA, WhiteIsZero inversion, Deflate + Predictor=2, strip-skipping downsampling,
 * orientation metadata, camera-RAW/DNG rejection, and optional E2E C++ TIFF16 file checks.
 */
public final class TiffDecoderTest {
  private static int checks;

  private static void check(boolean condition, String message) {
    checks++;
    if (!condition) throw new AssertionError(message);
  }

  private static final class TiffTag {
    final int tag, type;
    final long count;
    final byte[] raw;

    TiffTag(int tag, int type, long count, byte[] raw) {
      this.tag = tag;
      this.type = type;
      this.count = count;
      this.raw = raw;
    }
  }

  private static void put16(byte[] b, int o, int v, boolean le) {
    if (le) {
      b[o] = (byte) (v & 0xFF);
      b[o + 1] = (byte) ((v >>> 8) & 0xFF);
    } else {
      b[o] = (byte) ((v >>> 8) & 0xFF);
      b[o + 1] = (byte) (v & 0xFF);
    }
  }

  private static void put32(byte[] b, int o, long v, boolean le) {
    if (le) {
      b[o] = (byte) (v & 0xFF);
      b[o + 1] = (byte) ((v >>> 8) & 0xFF);
      b[o + 2] = (byte) ((v >>> 16) & 0xFF);
      b[o + 3] = (byte) ((v >>> 24) & 0xFF);
    } else {
      b[o] = (byte) ((v >>> 24) & 0xFF);
      b[o + 1] = (byte) ((v >>> 16) & 0xFF);
      b[o + 2] = (byte) ((v >>> 8) & 0xFF);
      b[o + 3] = (byte) (v & 0xFF);
    }
  }

  private static byte[] u16Arr(boolean le, int... vals) {
    byte[] b = new byte[vals.length * 2];
    for (int i = 0; i < vals.length; i++) put16(b, i * 2, vals[i], le);
    return b;
  }

  private static byte[] u32Arr(boolean le, long... vals) {
    byte[] b = new byte[vals.length * 4];
    for (int i = 0; i < vals.length; i++) put32(b, i * 4, vals[i], le);
    return b;
  }

  private static byte[] buildTiff(
      boolean le,
      int w,
      int h,
      int spp,
      int bps,
      int compression,
      int photometric,
      int orientation,
      int predictor,
      int rowsPerStrip,
      boolean includeDng,
      byte[] rawPixels) {
    int bytesPerSample = bps / 8;
    int rowBytes = w * spp * bytesPerSample;
    int rps = rowsPerStrip <= 0 ? h : rowsPerStrip;
    int stripCount = (h + rps - 1) / rps;

    List<byte[]> stripPayloads = new ArrayList<>();
    for (int s = 0; s < stripCount; s++) {
      int startRow = s * rps;
      int rows = Math.min(rps, h - startRow);
      int len = rows * rowBytes;
      byte[] chunk = new byte[len];
      System.arraycopy(rawPixels, startRow * rowBytes, chunk, 0, len);
      if (predictor == 2) {
        for (int r = 0; r < rows; r++) {
          int rowOff = r * rowBytes;
          if (bps == 8) {
            for (int x = rowBytes - 1; x >= spp; x--) {
              chunk[rowOff + x] = (byte) ((chunk[rowOff + x] & 0xFF) - (chunk[rowOff + x - spp] & 0xFF));
            }
          } else {
            int stride = spp * 2;
            for (int x = rowBytes - 2; x >= stride; x -= 2) {
              int cur =
                  le
                      ? ((chunk[rowOff + x] & 0xFF) | ((chunk[rowOff + x + 1] & 0xFF) << 8))
                      : (((chunk[rowOff + x] & 0xFF) << 8) | (chunk[rowOff + x + 1] & 0xFF));
              int prev =
                  le
                      ? ((chunk[rowOff + x - stride] & 0xFF)
                          | ((chunk[rowOff + x - stride + 1] & 0xFF) << 8))
                      : (((chunk[rowOff + x - stride] & 0xFF) << 8)
                          | (chunk[rowOff + x - stride + 1] & 0xFF));
              put16(chunk, rowOff + x, (cur - prev) & 0xFFFF, le);
            }
          }
        }
      }
      if (compression == 8 || compression == 32946) {
        Deflater d = new Deflater();
        d.setInput(chunk);
        d.finish();
        ByteArrayOutputStream comp = new ByteArrayOutputStream();
        byte[] tmp = new byte[4096];
        while (!d.finished()) comp.write(tmp, 0, d.deflate(tmp));
        d.end();
        stripPayloads.add(comp.toByteArray());
      } else {
        stripPayloads.add(chunk);
      }
    }

    List<TiffTag> tags = new ArrayList<>();
    tags.add(new TiffTag(0x0100, 4, 1, u32Arr(le, w)));
    tags.add(new TiffTag(0x0101, 4, 1, u32Arr(le, h)));
    int[] bpsVals = new int[spp];
    for (int i = 0; i < spp; i++) bpsVals[i] = bps;
    tags.add(new TiffTag(0x0102, 3, spp, u16Arr(le, bpsVals)));
    tags.add(new TiffTag(0x0103, 3, 1, u16Arr(le, compression)));
    tags.add(new TiffTag(0x0106, 3, 1, u16Arr(le, photometric)));
    tags.add(new TiffTag(0x0111, 4, stripCount, new byte[stripCount * 4])); // StripOffsets placeholder
    tags.add(new TiffTag(0x0112, 3, 1, u16Arr(le, orientation)));
    tags.add(new TiffTag(0x0115, 3, 1, u16Arr(le, spp)));
    tags.add(new TiffTag(0x0116, 4, 1, u32Arr(le, rps)));
    long[] counts = new long[stripCount];
    for (int i = 0; i < stripCount; i++) counts[i] = stripPayloads.get(i).length;
    tags.add(new TiffTag(0x0117, 4, stripCount, u32Arr(le, counts)));
    tags.add(new TiffTag(0x011C, 3, 1, u16Arr(le, 1)));
    if (predictor != 1) tags.add(new TiffTag(0x013D, 3, 1, u16Arr(le, predictor)));
    if (includeDng) tags.add(new TiffTag(0xC612, 1, 4, new byte[] {1, 4, 0, 0}));

    int ifdAt = 8;
    int ifdSize = 2 + tags.size() * 12 + 4;
    int dataAt = ifdAt + ifdSize;
    ByteArrayOutputStream extData = new ByteArrayOutputStream();
    for (TiffTag t : tags) {
      if (t.tag != 0x0111 && t.raw.length > 4) {
        extData.write(t.raw, 0, t.raw.length);
      }
    }
    int stripOffsetPlaceholderSize = stripCount > 1 ? stripCount * 4 : 0;
    int pixelAt = dataAt + stripOffsetPlaceholderSize + extData.size();
    long[] stripOffs = new long[stripCount];
    int curStrip = pixelAt;
    for (int i = 0; i < stripCount; i++) {
      stripOffs[i] = curStrip;
      curStrip += stripPayloads.get(i).length;
    }

    ByteArrayOutputStream out = new ByteArrayOutputStream(curStrip);
    byte[] hdr = new byte[8];
    hdr[0] = (byte) (le ? 'I' : 'M');
    hdr[1] = hdr[0];
    put16(hdr, 2, 42, le);
    put32(hdr, 4, ifdAt, le);
    out.write(hdr, 0, 8);

    byte[] cnt = new byte[2];
    put16(cnt, 0, tags.size(), le);
    out.write(cnt, 0, 2);

    int extCursor = dataAt + stripOffsetPlaceholderSize;
    for (TiffTag t : tags) {
      byte[] e = new byte[12];
      put16(e, 0, t.tag, le);
      put16(e, 2, t.type, le);
      put32(e, 4, t.count, le);
      if (t.tag == 0x0111) {
        if (stripCount == 1) put32(e, 8, stripOffs[0], le);
        else put32(e, 8, dataAt, le);
      } else if (t.raw.length <= 4) {
        System.arraycopy(t.raw, 0, e, 8, t.raw.length);
      } else {
        put32(e, 8, extCursor, le);
        extCursor += t.raw.length;
      }
      out.write(e, 0, 12);
    }
    out.write(new byte[4], 0, 4); // next IFD = 0
    if (stripCount > 1) {
      byte[] so = u32Arr(le, stripOffs);
      out.write(so, 0, so.length);
    }
    out.write(extData.toByteArray(), 0, extData.size());
    for (byte[] p : stripPayloads) out.write(p, 0, p.length);
    return out.toByteArray();
  }

  public static void main(String[] args) throws Exception {
    Path dir = Files.createTempDirectory("spektra-tiff-test-");
    try {
      // 1. 16-bit Big-Endian & Little-Endian RGB + strips + orientation.
      for (boolean le : new boolean[] {true, false}) {
        int w = 12, h = 8;
        byte[] raw = new byte[w * h * 6];
        for (int y = 0; y < h; y++) {
          for (int x = 0; x < w; x++) {
            int idx = (y * w + x) * 6;
            put16(raw, idx, x * 5140, le);
            put16(raw, idx + 2, y * 8224, le);
            put16(raw, idx + 4, 65535, le);
          }
        }
        Path p = dir.resolve("rgb16-" + (le ? "le" : "be") + ".tiff");
        Files.write(p, buildTiff(le, w, h, 3, 16, 1, 2, 6, 1, 3, false, raw));
        check(TiffDecoder.isTiffMagic(p.toFile()), "TIFF magic must match");
        TiffDecoder.DecodedPixels px = TiffDecoder.decodePixels(p.toFile(), 0);
        check(px != null && px.fullWidth == 12 && px.fullHeight == 8 && px.orientation == 6,
            "16-bit TIFF header/orientation mismatch");
        check(!px.hasAlpha, "RGB TIFF should have hasAlpha=false");
        int sample = px.argb[5 * w + 3];
        check(((sample >>> 16) & 0xFF) == 60 && ((sample >>> 8) & 0xFF) == 160 && (sample & 0xFF) == 255,
            "16-bit TIFF pixel quantization mismatch");
      }

      // 2. Deflate (tag 8) + Predictor=2 (horizontal differencing) 16-bit RGB + RGBA alpha.
      {
        int w = 16, h = 10;
        byte[] rgbaRaw = new byte[w * h * 8];
        for (int y = 0; y < h; y++) {
          for (int x = 0; x < w; x++) {
            int idx = (y * w + x) * 8;
            put16(rgbaRaw, idx, (x * 17) * 257, false);
            put16(rgbaRaw, idx + 2, (y * 23) * 257, false);
            put16(rgbaRaw, idx + 4, 128 * 257, false);
            put16(rgbaRaw, idx + 6, 200 * 257, false);
          }
        }
        Path p = dir.resolve("deflate-pred2-be.tiff");
        Files.write(p, buildTiff(false, w, h, 4, 16, 8, 2, 1, 2, 4, false, rgbaRaw));
        TiffDecoder.DecodedPixels px = TiffDecoder.decodePixels(p.toFile(), 0);
        check(px != null && px.hasAlpha && px.width == 16 && px.height == 10,
            "Deflate Predictor=2 RGBA TIFF decode failed");
        int corner = px.argb[9 * w + 15];
        check(((corner >>> 24) & 0xFF) == 200
                && ((corner >>> 16) & 0xFF) == 255
                && ((corner >>> 8) & 0xFF) == 207
                && (corner & 0xFF) == 128,
            "Deflate Predictor=2 16-bit BE pixel mismatch: 0x" + Integer.toHexString(corner));
      }

      // 3. 8-bit WhiteIsZero grayscale + strip-skipping downsampling.
      {
        int w = 24, h = 16;
        byte[] gray = new byte[w * h];
        for (int y = 0; y < h; y++) {
          for (int x = 0; x < w; x++) {
            gray[y * w + x] = (byte) (y < h / 2 ? 0 : 255); // WhiteIsZero: top white(255), bottom black(0)
          }
        }
        Path p = dir.resolve("gray-whiteiszero.tiff");
        Files.write(p, buildTiff(true, w, h, 1, 8, 32946, 0, 1, 2, 4, false, gray));
        TiffDecoder.DecodedPixels ds = TiffDecoder.decodePixels(p.toFile(), 6);
        check(ds != null && ds.fullWidth == 24 && ds.fullHeight == 16 && ds.width == 6 && ds.height == 4,
            "Downsampled TIFF dims mismatch");
        int topPx = ds.argb[0];
        int botPx = ds.argb[3 * ds.width];
        check((topPx & 0xFFFFFF) == 0xFFFFFF && (botPx & 0xFFFFFF) == 0x000000,
            "WhiteIsZero inversion mismatch");
      }

      // 4. Camera-RAW / DNG tag (0xC612) must cleanly return null instead of mis-decoding RAW.
      {
        Path dng = dir.resolve("sample.dng");
        Files.write(dng, buildTiff(true, 4, 4, 3, 16, 1, 2, 1, 1, 4, true, new byte[4 * 4 * 6]));
        check(TiffDecoder.decodePixels(dng.toFile(), 0) == null, "DNG TIFF must return null");
      }

      // 5. Truncated/non-TIFF files return null cleanly or throw IOException safely without OOM.
      {
        Path tiny = dir.resolve("tiny.bin");
        Files.write(tiny, new byte[] {1, 2, 3});
        check(!TiffDecoder.isTiffMagic(tiny.toFile()), "Non-TIFF magic must be false");
        check(TiffDecoder.decodePixels(tiny.toFile(), 0) == null, "Tiny binary must return null");
      }

      // 6. Optional E2E verification against real C++ write_tiff16_streaming output (`tiff-95.tiff`).
      if (args != null && args.length > 0) {
        File cppTiff = new File(args[0]);
        check(cppTiff.isFile(), "Missing E2E C++ TIFF file: " + cppTiff);
        TiffDecoder.DecodedPixels full = TiffDecoder.decodePixels(cppTiff, 0);
        check(full != null && full.fullWidth == 320 && full.fullHeight == 224
                && full.width == 320 && full.height == 224 && !full.hasAlpha,
            "C++ TIFF16 E2E dimension/alpha mismatch");
        int random = 314159;
        for (int row = 0; row < 224; row++) {
          for (int col = 0; col < 320; col++) {
            random = random * 1664525 + 1013904223;
            int r16 = (col * 157 + (random & 8191)) & 0xFFFF;
            int g16 = (row * 239 + ((random >>> 8) & 8191)) & 0xFFFF;
            int b16 = (col * 71 + row * 83 + (random >>> 20)) & 0xFFFF;
            int expR = (r16 + 128) / 257;
            int expG = (g16 + 128) / 257;
            int expB = (b16 + 128) / 257;
            int got = full.argb[row * 320 + col];
            if (((got >>> 24) & 0xFF) != 255
                || ((got >>> 16) & 0xFF) != expR
                || ((got >>> 8) & 0xFF) != expG
                || (got & 0xFF) != expB) {
              throw new AssertionError(
                  "C++ TIFF16 -> TiffDecoder pixel mismatch at (" + col + "," + row + ")");
            }
          }
        }
        TiffDecoder.DecodedPixels thumb = TiffDecoder.decodePixels(cppTiff, 160);
        check(thumb != null && thumb.width == 160 && thumb.height == 112 && thumb.argb.length == 160 * 112,
            "C++ TIFF16 downsampled E2E mismatch");
      }
    } finally {
      try (var walk = Files.walk(dir)) {
        walk.sorted((x, y) -> y.compareTo(x)).forEach(p -> p.toFile().delete());
      }
    }
    System.out.println("TiffDecoderTest: " + checks + " checks passed"
        + (args != null && args.length > 0 ? " (including E2E C++ TIFF16 decode)" : ""));
  }
}
