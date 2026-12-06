// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class UltraHdrExifTest {
  private static void check(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
  }

  private static void putU16(ByteArrayOutputStream out, int v, boolean be) {
    if (be) {
      out.write((v >> 8) & 0xFF);
      out.write(v & 0xFF);
    } else {
      out.write(v & 0xFF);
      out.write((v >> 8) & 0xFF);
    }
  }

  private static void putU32(ByteArrayOutputStream out, long v, boolean be) {
    if (be) {
      out.write((int) ((v >> 24) & 0xFF));
      out.write((int) ((v >> 16) & 0xFF));
      out.write((int) ((v >> 8) & 0xFF));
      out.write((int) (v & 0xFF));
    } else {
      out.write((int) (v & 0xFF));
      out.write((int) ((v >> 8) & 0xFF));
      out.write((int) ((v >> 16) & 0xFF));
      out.write((int) ((v >> 24) & 0xFF));
    }
  }

  private static byte[] segment(int marker, byte[] payload) {
    int len = 2 + payload.length;
    byte[] out = new byte[2 + len];
    out[0] = (byte) 0xFF;
    out[1] = (byte) marker;
    out[2] = (byte) ((len >> 8) & 0xFF);
    out[3] = (byte) (len & 0xFF);
    System.arraycopy(payload, 0, out, 4, payload.length);
    return out;
  }

  private static byte[] app1Exif(byte[] tiff) {
    byte[] p = new byte[6 + tiff.length];
    System.arraycopy(new byte[] {'E', 'x', 'i', 'f', 0, 0}, 0, p, 0, 6);
    System.arraycopy(tiff, 0, p, 6, tiff.length);
    return segment(0xE1, p);
  }

  private static byte[] app2Mpf(boolean be, int primarySize, int secondaryOffset, int secondarySize)
      throws IOException {
    // TIFF header (8) + IFD0 count (2) + 3 entries (36) + nextIFD (4) = 50 -> table at offset 50
    ByteArrayOutputStream tiff = new ByteArrayOutputStream();
    tiff.write(be ? 'M' : 'I');
    tiff.write(be ? 'M' : 'I');
    putU16(tiff, 42, be);
    putU32(tiff, 8, be);
    putU16(tiff, 3, be);
    // 0xB000 Version
    putU16(tiff, 0xB000, be);
    putU16(tiff, 7, be);
    putU32(tiff, 4, be);
    tiff.write(new byte[] {'0', '1', '0', '0'});
    // 0xB001 NumberOfImages
    putU16(tiff, 0xB001, be);
    putU16(tiff, 4, be);
    putU32(tiff, 1, be);
    putU32(tiff, 2, be);
    // 0xB002 MPEntry
    putU16(tiff, 0xB002, be);
    putU16(tiff, 7, be);
    putU32(tiff, 32, be);
    putU32(tiff, 50, be);
    putU32(tiff, 0, be);
    // Entry 0: Primary
    putU32(tiff, 0x00030000L, be);
    putU32(tiff, primarySize, be);
    putU32(tiff, 0, be);
    putU32(tiff, 0, be);
    // Entry 1: Secondary GainMap
    putU32(tiff, 0, be);
    putU32(tiff, secondarySize, be);
    putU32(tiff, secondaryOffset, be);
    putU32(tiff, 0, be);

    byte[] tb = tiff.toByteArray();
    byte[] payload = new byte[4 + tb.length];
    System.arraycopy(new byte[] {'M', 'P', 'F', 0}, 0, payload, 0, 4);
    System.arraycopy(tb, 0, payload, 4, tb.length);
    return segment(0xE2, payload);
  }

  private static byte[] buildSyntheticUltraHdr(
      boolean mpfBigEndian, boolean emptyExifBeforeMpf, boolean emptyExifAfterMpf)
      throws IOException {
    byte[] jfif =
        segment(0xE0, new byte[] {'J', 'F', 'I', 'F', 0, 1, 1, 0, 0, 1, 0, 1, 0, 0});
    byte[] emptyExif = app1Exif(new byte[] {'M', 'M', 0, 42, 0, 0, 0, 8, 0, 0});
    byte[] xmp =
        segment(0xE1, "http://ns.adobe.com/xap/1.0/\0<hdrgm/>".getBytes(StandardCharsets.US_ASCII));
    byte[] icc =
        segment(0xE2, "ICC_PROFILE\0\1\1dummy-icc".getBytes(StandardCharsets.US_ASCII));
    byte[] iso =
        segment(0xE2, "urn:iso:std:iso:ts:21496:-1\0\0".getBytes(StandardCharsets.US_ASCII));
    byte[] primaryBody = new byte[] {(byte) 0xFF, (byte) 0xDA, 0, 8, 1, 1, 0, 0, 63, 0, 1, 2, (byte) 0xFF, (byte) 0xD9};
    byte[] secondary = new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1, 0, 8, 'h', 'd', 'r', 'g', 'm', 0, (byte) 0xFF, (byte) 0xD9};

    int headerLen = 2 + jfif.length + xmp.length + icc.length + iso.length;
    if (emptyExifBeforeMpf) headerLen += emptyExif.length;
    if (emptyExifAfterMpf) headerLen += emptyExif.length;
    int mpfLen = app2Mpf(mpfBigEndian, 0, 0, 0).length;
    int mpfFileStart = 2 + jfif.length + (emptyExifBeforeMpf ? emptyExif.length : 0) + xmp.length + icc.length + iso.length;
    int mpfTiffBase = mpfFileStart + 8;
    int primarySize = headerLen + mpfLen + primaryBody.length;
    int secondaryOffset = primarySize - mpfTiffBase;
    byte[] mpf = app2Mpf(mpfBigEndian, primarySize, secondaryOffset, secondary.length);

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(0xFF);
    out.write(0xD8);
    out.write(jfif);
    if (emptyExifBeforeMpf) out.write(emptyExif);
    out.write(xmp);
    out.write(icc);
    out.write(iso);
    out.write(mpf);
    if (emptyExifAfterMpf) out.write(emptyExif);
    out.write(primaryBody);
    out.write(secondary);
    return out.toByteArray();
  }

  private static void verifyInjectedUltraHdr(byte[] result, byte[] expectedExifTiff, boolean mpfBe, byte[] expectedSecondary) {
    int pos = 2;
    byte[] foundExif = null;
    int mpfTiffBase = -1;
    int mpfEnd = -1;
    int sosPos = -1;
    boolean hasXmp = false, hasIcc = false, hasIso = false;
    while (pos < result.length) {
      check((result[pos] & 0xFF) == 0xFF, "Invalid marker");
      int m = result[pos + 1] & 0xFF;
      if (m == 0xDA) {
        sosPos = pos;
        break;
      }
      int segLen = ((result[pos + 2] & 0xFF) << 8) | (result[pos + 3] & 0xFF);
      int p = pos + 4;
      int plen = segLen - 2;
      String head = new String(result, p, Math.min(plen, 64), StandardCharsets.US_ASCII);
      if (m == 0xE1 && head.startsWith("Exif\0\0")) {
        check(foundExif == null, "Duplicate APP1 Exif segments");
        foundExif = Arrays.copyOfRange(result, p + 6, pos + 2 + segLen);
      } else if (m == 0xE1 && head.contains("hdrgm")) {
        hasXmp = true;
      } else if (m == 0xE2 && head.startsWith("ICC_PROFILE")) {
        hasIcc = true;
      } else if (m == 0xE2 && head.startsWith("urn:iso:std:iso:ts:21496")) {
        hasIso = true;
      } else if (m == 0xE2 && head.startsWith("MPF\0")) {
        mpfTiffBase = p + 4;
        mpfEnd = pos + 2 + segLen;
      }
      pos += 2 + segLen;
    }
    check(Arrays.equals(foundExif, expectedExifTiff), "Injected EXIF payload mismatch");
    check(hasXmp && hasIcc && hasIso && mpfTiffBase > 0 && sosPos > 0, "Missing Ultra HDR markers");

    int secPos = result.length - expectedSecondary.length;
    check(Arrays.equals(Arrays.copyOfRange(result, secPos, result.length), expectedSecondary),
        "Secondary gain map JPEG altered");

    long ifdOff = readU32(result, mpfTiffBase + 4, mpfBe);
    int ifdPos = (int) (mpfTiffBase + ifdOff);
    int cnt = readU16(result, ifdPos, mpfBe);
    int tablePos = -1;
    for (int i = 0; i < cnt; i++) {
      int tp = ifdPos + 2 + i * 12;
      if (readU16(result, tp, mpfBe) == 0xB002) {
        tablePos = (int) (mpfTiffBase + readU32(result, tp + 8, mpfBe));
      }
    }
    check(tablePos > mpfTiffBase && tablePos + 32 <= mpfEnd, "Missing MPEntry table");
    long entry0Size = readU32(result, tablePos + 4, mpfBe);
    long entry0Off = readU32(result, tablePos + 8, mpfBe);
    long entry1Size = readU32(result, tablePos + 16 + 4, mpfBe);
    long entry1Off = readU32(result, tablePos + 16 + 8, mpfBe);
    check(entry0Off == 0, "Primary MPF offset must stay 0");
    check(entry0Size == secPos, "Primary MPF size does not match secondary SOI");
    check(entry1Size == expectedSecondary.length, "Secondary MPF size altered");
    check(mpfTiffBase + entry1Off == secPos, "Secondary MPF offset does not land on secondary SOI");
  }

  private static int readU16(byte[] b, int o, boolean be) {
    return be ? ((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF) : (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8);
  }

  private static long readU32(byte[] b, int o, boolean be) {
    if (be) {
      return ((b[o] & 0xFFL) << 24) | ((b[o + 1] & 0xFFL) << 16)
          | ((b[o + 2] & 0xFFL) << 8) | (b[o + 3] & 0xFFL);
    }
    return (b[o] & 0xFFL) | ((b[o + 1] & 0xFFL) << 8)
        | ((b[o + 2] & 0xFFL) << 16) | ((b[o + 3] & 0xFFL) << 24);
  }

  public static void main(String[] args) throws Exception {
    byte[] realExif = "II*\0\b\0\0\0Leica M6 2026:12:06".getBytes(StandardCharsets.US_ASCII);
    byte[] secondary = new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1, 0, 8, 'h', 'd', 'r', 'g', 'm', 0, (byte) 0xFF, (byte) 0xD9};

    for (boolean be : new boolean[] {true, false}) {
      for (boolean[] order :
          new boolean[][] {{true, false}, {false, false}, {false, true}}) {
        byte[] src = buildSyntheticUltraHdr(be, order[0], order[1]);
        byte[] injected = UltraHdrExif.injectExif(src, realExif);
        verifyInjectedUltraHdr(injected, realExif, be, secondary);

        byte[] padded = new byte[src.length + 137];
        System.arraycopy(src, 0, padded, 0, src.length);
        ByteArrayOutputStream streamed = new ByteArrayOutputStream();
        UltraHdrExif.writeWithExif(padded, src.length, realExif, streamed);
        check(
            Arrays.equals(injected, streamed.toByteArray()),
            "writeWithExif with trailing padding must match injectExif byte-for-byte");

        Path tmpFile = Files.createTempFile("uhdr-exif-test-", ".jpg");
        try {
          Files.write(tmpFile, src);
          ByteArrayOutputStream fileInjected = new ByteArrayOutputStream();
          boolean hasMpf = UltraHdrExif.writeFileWithExif(tmpFile.toFile(), realExif, fileInjected);
          check(hasMpf, "writeFileWithExif must report MPF present on Ultra HDR fixture");
          check(
              Arrays.equals(injected, fileInjected.toByteArray()),
              "writeFileWithExif must match injectExif byte-for-byte");

          ByteArrayOutputStream fileNoExif = new ByteArrayOutputStream();
          boolean hasMpfNoExif = UltraHdrExif.writeFileWithExif(tmpFile.toFile(), null, fileNoExif);
          check(hasMpfNoExif, "writeFileWithExif must report MPF present even with null EXIF");
          check(
              Arrays.equals(src, fileNoExif.toByteArray()),
              "writeFileWithExif with null EXIF must copy Ultra HDR bytes unchanged");
        } finally {
          Files.deleteIfExists(tmpFile);
        }
      }
    }

    // Plain JPEG without MPF must also receive EXIF cleanly (byte[], stream, and file paths).
    byte[] plain = new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xDA, 0, 4, 0, 0, (byte) 0xFF, (byte) 0xD9};
    byte[] plainInjected = UltraHdrExif.injectExif(plain, realExif);
    check(plainInjected.length == plain.length + 2 + 2 + 6 + realExif.length,
        "Plain JPEG EXIF injection size mismatch");
    byte[] plainPadded = new byte[plain.length + 64];
    System.arraycopy(plain, 0, plainPadded, 0, plain.length);
    ByteArrayOutputStream plainStreamed = new ByteArrayOutputStream();
    UltraHdrExif.writeWithExif(plainPadded, plain.length, realExif, plainStreamed);
    check(Arrays.equals(plainInjected, plainStreamed.toByteArray()),
        "Plain JPEG writeWithExif mismatch");
    Path plainTmp = Files.createTempFile("uhdr-plain-test-", ".jpg");
    try {
      Files.write(plainTmp, plain);
      ByteArrayOutputStream plainFileOut = new ByteArrayOutputStream();
      boolean plainMpf = UltraHdrExif.writeFileWithExif(plainTmp.toFile(), realExif, plainFileOut);
      check(!plainMpf, "Plain JPEG must report mpfPresent == false");
      check(Arrays.equals(plainInjected, plainFileOut.toByteArray()),
          "Plain JPEG writeFileWithExif mismatch");
      ByteArrayOutputStream plainNullOut = new ByteArrayOutputStream();
      check(!UltraHdrExif.writeFileWithExif(plainTmp.toFile(), null, plainNullOut),
          "Plain JPEG null EXIF must report mpfPresent == false");
      check(Arrays.equals(plain, plainNullOut.toByteArray()),
          "Plain JPEG writeFileWithExif null EXIF mismatch");
    } finally {
      Files.deleteIfExists(plainTmp);
    }
    System.out.println("UltraHdrExifTest: BE/LE MPF offsets, streaming file/bytes write, EXIF replacement and plain JPEG passed");
  }
}
