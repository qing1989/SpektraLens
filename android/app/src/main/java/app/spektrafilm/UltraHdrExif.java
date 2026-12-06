// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Injects an EXIF TIFF block into a primary JPEG (including Ultra HDR JPEGs)
 * while stripping any empty framework-generated EXIF segment and updating
 * CIPA DC-007 MPF (Multi-Picture Format) entry sizes and offsets.
 */
final class UltraHdrExif {
  private static final byte[] EXIF_SIG = {'E', 'x', 'i', 'f', 0, 0};
  private static final byte[] JFIF_SIG = {'J', 'F', 'I', 'F', 0};
  private static final byte[] MPF_SIG = {'M', 'P', 'F', 0};

  private static final int IO_BUFFER_BYTES = 262144;
  private static final int MAX_HEADER_BYTES = 4 * 1024 * 1024;

  private static final class ParsedHeader {
    int insertPos = 2;
    int sosPos = -1;
    int mpfSegStart = -1;
    int mpfSegEnd = -1;
    int mpfTiffBase = -1;
    final List<int[]> strippedExifRanges = new ArrayList<>();
  }

  private static final class HeaderBuffer {
    final byte[] bytes;
    final int length;
    final int sosPos;

    HeaderBuffer(byte[] bytes, int length, int sosPos) {
      this.bytes = bytes;
      this.length = length;
      this.sosPos = sosPos;
    }
  }

  private UltraHdrExif() {}

  static byte[] injectExif(byte[] jpeg, byte[] exifTiff) throws IOException {
    if (jpeg == null || jpeg.length < 4 || (jpeg[0] & 0xFF) != 0xFF || (jpeg[1] & 0xFF) != 0xD8) {
      throw new IOException("Invalid JPEG header");
    }
    if (exifTiff == null || exifTiff.length == 0) return jpeg.clone();
    ByteArrayOutputStream out = new ByteArrayOutputStream(jpeg.length + 16 + exifTiff.length);
    writeWithExif(jpeg, jpeg.length, exifTiff, out);
    return out.toByteArray();
  }

  /**
   * Patches only the primary JPEG header + MPF pointers in memory, then streams
   * the scan and secondary gain map bytes straight from {@code jpeg[sosPos..jpegLen)}.
   */
  static void writeWithExif(byte[] jpeg, int jpegLen, byte[] exifTiff, OutputStream out)
      throws IOException {
    if (jpeg == null
        || jpegLen < 4
        || jpegLen > jpeg.length
        || (jpeg[0] & 0xFF) != 0xFF
        || (jpeg[1] & 0xFF) != 0xD8) {
      throw new IOException("Invalid JPEG header");
    }
    if (exifTiff == null || exifTiff.length == 0) {
      out.write(jpeg, 0, jpegLen);
      return;
    }
    ParsedHeader header = parseHeader(jpeg, jpegLen);
    writePatchedHeader(jpeg, header, exifTiff, out);
    out.write(jpeg, header.sosPos, jpegLen - header.sosPos);
  }

  /**
   * Streams an on-disk JPEG through EXIF injection + MPF pointer patching without allocating the
   * full compressed JPEG on the Java heap.
   *
   * @return {@code true} if an MPF APP2 segment was present (e.g. Ultra HDR secondary image)
   */
  static boolean writeFileWithExif(File jpegFile, byte[] exifTiff, OutputStream out)
      throws IOException {
    if (jpegFile == null || !jpegFile.isFile()) {
      throw new IOException("JPEG source file missing");
    }
    try (InputStream in = new BufferedInputStream(new FileInputStream(jpegFile), IO_BUFFER_BYTES)) {
      HeaderBuffer hb = readHeaderUntilSos(in);
      ParsedHeader header = parseHeader(hb.bytes, hb.length);
      boolean mpfPresent = header.mpfSegStart >= 0;
      if (exifTiff == null || exifTiff.length == 0) {
        out.write(hb.bytes, 0, hb.length);
      } else {
        writePatchedHeader(hb.bytes, header, exifTiff, out);
        out.write(hb.bytes, header.sosPos, hb.length - header.sosPos);
      }
      byte[] buffer = new byte[IO_BUFFER_BYTES];
      int n;
      while ((n = in.read(buffer)) != -1) {
        out.write(buffer, 0, n);
      }
      return mpfPresent;
    }
  }

  private static HeaderBuffer readHeaderUntilSos(InputStream in) throws IOException {
    ByteArrayOutputStream headerRaw = new ByteArrayOutputStream(8192);
    int b0 = in.read();
    int b1 = in.read();
    if (b0 != 0xFF || b1 != 0xD8) throw new IOException("Invalid JPEG header");
    headerRaw.write(b0);
    headerRaw.write(b1);

    int sosPos = -1;
    while (headerRaw.size() <= MAX_HEADER_BYTES) {
      int markerStart = headerRaw.size();
      int b = in.read();
      if (b < 0) throw new IOException("JPEG SOS marker not found");
      if (b != 0xFF) throw new IOException("Malformed JPEG marker stream");
      headerRaw.write(b);
      do {
        b = in.read();
        if (b < 0) throw new IOException("Truncated JPEG marker");
        headerRaw.write(b);
      } while (b == 0xFF);
      int marker = b;
      if (marker == 0xDA || marker == 0xD9) {
        sosPos = markerStart;
        break;
      }
      if (marker == 0x00 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) continue;
      int lenHi = in.read();
      int lenLo = in.read();
      if (lenHi < 0 || lenLo < 0) throw new IOException("Truncated JPEG segment length");
      headerRaw.write(lenHi);
      headerRaw.write(lenLo);
      int segLen = (lenHi << 8) | lenLo;
      if (segLen < 2 || headerRaw.size() + (segLen - 2L) > MAX_HEADER_BYTES) {
        throw new IOException("Invalid JPEG segment length");
      }
      int remaining = segLen - 2;
      if (remaining > 0) {
        byte[] payload = new byte[remaining];
        int off = 0;
        while (off < remaining) {
          int read = in.read(payload, off, remaining - off);
          if (read < 0) throw new EOFException("Invalid JPEG segment length");
          off += read;
        }
        headerRaw.write(payload, 0, remaining);
      }
    }
    if (sosPos < 2) throw new IOException("JPEG SOS marker not found");
    byte[] bytes = headerRaw.toByteArray();
    return new HeaderBuffer(bytes, bytes.length, sosPos);
  }

  private static ParsedHeader parseHeader(byte[] jpeg, int jpegLen) throws IOException {
    ParsedHeader h = new ParsedHeader();
    int pos = 2;
    while (pos < jpegLen) {
      int segStart = pos;
      if ((jpeg[pos] & 0xFF) != 0xFF) throw new IOException("Malformed JPEG marker stream");
      while (pos < jpegLen && (jpeg[pos] & 0xFF) == 0xFF) pos++;
      if (pos >= jpegLen) throw new IOException("Truncated JPEG marker");
      int marker = jpeg[pos++] & 0xFF;
      if (marker == 0xDA || marker == 0xD9) {
        h.sosPos = segStart;
        break;
      }
      if (marker == 0x00 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) continue;
      if (pos + 2 > jpegLen) throw new IOException("Truncated JPEG segment length");
      int segLen = ((jpeg[pos] & 0xFF) << 8) | (jpeg[pos + 1] & 0xFF);
      int payloadPos = pos + 2;
      int payloadLen = segLen - 2;
      int segEnd = pos + segLen;
      if (segLen < 2 || segEnd > jpegLen) throw new IOException("Invalid JPEG segment length");

      if (marker == 0xE0 && segStart == 2 && matches(jpeg, payloadPos, payloadLen, JFIF_SIG)) {
        h.insertPos = segEnd;
      } else if (marker == 0xE1 && matches(jpeg, payloadPos, payloadLen, EXIF_SIG)) {
        h.strippedExifRanges.add(new int[] {segStart, segEnd});
      } else if (marker == 0xE2 && matches(jpeg, payloadPos, payloadLen, MPF_SIG)) {
        h.mpfSegStart = segStart;
        h.mpfSegEnd = segEnd;
        h.mpfTiffBase = payloadPos + MPF_SIG.length;
      }
      pos = segEnd;
    }
    if (h.sosPos < 2) throw new IOException("JPEG SOS marker not found");
    return h;
  }

  private static void writePatchedHeader(
      byte[] jpeg, ParsedHeader header, byte[] exifTiff, OutputStream out) throws IOException {
    int newExifSegLen = 2 + EXIF_SIG.length + exifTiff.length;
    if (newExifSegLen > 0xFFFF) throw new IOException("EXIF block exceeds JPEG APP1 limit");
    int newExifTotalBytes = 2 + newExifSegLen;

    int removedBeforeMpf = 0;
    int totalRemoved = 0;
    for (int[] range : header.strippedExifRanges) {
      int len = range[1] - range[0];
      totalRemoved += len;
      if (header.mpfSegStart >= 0 && range[1] <= header.mpfSegStart) removedBeforeMpf += len;
    }

    ByteArrayOutputStream headerOut =
        new ByteArrayOutputStream(header.sosPos + newExifTotalBytes - totalRemoved);
    writeFiltered(headerOut, jpeg, 0, header.insertPos, header.strippedExifRanges);
    headerOut.write(0xFF);
    headerOut.write(0xE1);
    headerOut.write((newExifSegLen >> 8) & 0xFF);
    headerOut.write(newExifSegLen & 0xFF);
    headerOut.write(EXIF_SIG);
    headerOut.write(exifTiff);
    writeFiltered(headerOut, jpeg, header.insertPos, header.sosPos, header.strippedExifRanges);

    int newSosPos = headerOut.size();
    int totalHeaderDelta = newSosPos - header.sosPos;
    byte[] patchedHeader = headerOut.toByteArray();

    if (header.mpfSegStart >= 0) {
      int mpfShift =
          (header.mpfSegStart >= header.insertPos ? newExifTotalBytes : 0) - removedBeforeMpf;
      int newMpfTiffBase = header.mpfTiffBase + mpfShift;
      int newMpfSegEnd = header.mpfSegEnd + mpfShift;
      int deltaAfterMpf = totalHeaderDelta - mpfShift;
      patchMpf(patchedHeader, newMpfTiffBase, newMpfSegEnd, totalHeaderDelta, deltaAfterMpf);
    }
    out.write(patchedHeader);
  }

  private static void writeFiltered(
      ByteArrayOutputStream out, byte[] src, int from, int to, List<int[]> skips) {
    int cursor = from;
    for (int[] skip : skips) {
      if (skip[1] <= cursor) continue;
      if (skip[0] >= to) break;
      if (skip[0] > cursor) out.write(src, cursor, skip[0] - cursor);
      cursor = Math.min(to, skip[1]);
    }
    if (cursor < to) out.write(src, cursor, to - cursor);
  }

  private static boolean matches(byte[] buf, int offset, int avail, byte[] sig) {
    if (avail < sig.length) return false;
    for (int i = 0; i < sig.length; i++) {
      if (buf[offset + i] != sig[i]) return false;
    }
    return true;
  }

  private static void patchMpf(
      byte[] jpeg, int tiffBase, int mpfEnd, int totalHeaderDelta, int deltaAfterMpf)
      throws IOException {
    if (tiffBase + 8 > mpfEnd) throw new IOException("Truncated MPF TIFF header");
    boolean bigEndian;
    if (jpeg[tiffBase] == 'M'
        && jpeg[tiffBase + 1] == 'M'
        && jpeg[tiffBase + 2] == 0
        && jpeg[tiffBase + 3] == 42) {
      bigEndian = true;
    } else if (jpeg[tiffBase] == 'I'
        && jpeg[tiffBase + 1] == 'I'
        && jpeg[tiffBase + 2] == 42
        && jpeg[tiffBase + 3] == 0) {
      bigEndian = false;
    } else {
      throw new IOException("Unsupported MPF byte order");
    }

    long ifdOffset = readU32(jpeg, tiffBase + 4, bigEndian);
    if (ifdOffset < 8 || tiffBase + ifdOffset + 2 > mpfEnd) {
      throw new IOException("Invalid MPF IFD offset");
    }
    int ifdPos = (int) (tiffBase + ifdOffset);
    int entryCount = readU16(jpeg, ifdPos, bigEndian);
    if (ifdPos + 2 + entryCount * 12 > mpfEnd) throw new IOException("Truncated MPF IFD");

    for (int i = 0; i < entryCount; i++) {
      int tagPos = ifdPos + 2 + i * 12;
      int tag = readU16(jpeg, tagPos, bigEndian);
      if (tag != 0xB002) continue;
      long count = readU32(jpeg, tagPos + 4, bigEndian);
      long valOffset = readU32(jpeg, tagPos + 8, bigEndian);
      long tablePosLong = tiffBase + valOffset;
      if (count < 16 || (count % 16) != 0 || valOffset < 8 || tablePosLong + count > mpfEnd) {
        throw new IOException("Invalid MPF entry table");
      }
      int tablePos = (int) tablePosLong;
      int numEntries = (int) (count / 16);
      for (int k = 0; k < numEntries; k++) {
        int entryPos = tablePos + k * 16;
        if (k == 0) {
          long size = readU32(jpeg, entryPos + 4, bigEndian);
          long updated = size + totalHeaderDelta;
          if (updated <= 0 || updated > 0xFFFFFFFFL) throw new IOException("Invalid MPF primary size");
          writeU32(jpeg, entryPos + 4, updated, bigEndian);
        } else {
          long offset = readU32(jpeg, entryPos + 8, bigEndian);
          if (offset != 0 && deltaAfterMpf != 0) {
            long updated = offset + deltaAfterMpf;
            if (updated < 0 || updated > 0xFFFFFFFFL) {
              throw new IOException("Invalid MPF secondary offset");
            }
            writeU32(jpeg, entryPos + 8, updated, bigEndian);
          }
        }
      }
      break;
    }
  }

  private static int readU16(byte[] buf, int off, boolean bigEndian) {
    return bigEndian
        ? ((buf[off] & 0xFF) << 8) | (buf[off + 1] & 0xFF)
        : (buf[off] & 0xFF) | ((buf[off + 1] & 0xFF) << 8);
  }

  private static long readU32(byte[] buf, int off, boolean bigEndian) {
    if (bigEndian) {
      return ((buf[off] & 0xFFL) << 24)
          | ((buf[off + 1] & 0xFFL) << 16)
          | ((buf[off + 2] & 0xFFL) << 8)
          | (buf[off + 3] & 0xFFL);
    }
    return (buf[off] & 0xFFL)
        | ((buf[off + 1] & 0xFFL) << 8)
        | ((buf[off + 2] & 0xFFL) << 16)
        | ((buf[off + 3] & 0xFFL) << 24);
  }

  private static void writeU32(byte[] buf, int off, long val, boolean bigEndian) {
    if (bigEndian) {
      buf[off] = (byte) ((val >> 24) & 0xFF);
      buf[off + 1] = (byte) ((val >> 16) & 0xFF);
      buf[off + 2] = (byte) ((val >> 8) & 0xFF);
      buf[off + 3] = (byte) (val & 0xFF);
    } else {
      buf[off] = (byte) (val & 0xFF);
      buf[off + 1] = (byte) ((val >> 8) & 0xFF);
      buf[off + 2] = (byte) ((val >> 16) & 0xFF);
      buf[off + 3] = (byte) ((val >> 24) & 0xFF);
    }
  }
}
