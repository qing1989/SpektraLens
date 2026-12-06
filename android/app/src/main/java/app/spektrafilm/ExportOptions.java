// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

final class ExportOptions {
  static final int JPEG = 0, PNG = 1, TIFF = 2, SHARE_JPEG = 3;
  static final int HIGH = 95, RECOMMENDED = 90, COMPACT = 85;

  /** Ultra HDR JPEG encoding is available from Android 14 (API 34). */
  static final int HDR_MIN_SDK = 34;

  /**
   * HDR export is wired end to end (engine pair, HDR edits, gain map, Ultra HDR JPEG).
   * Kept as a flag so a build can disable the row if a device family turns out to lack a
   * working gain-map encoder; still unverified on physical HDR hardware.
   */
  static final boolean HDR_ENCODING_READY = true;
  /** Apple-compatible HEIC via libultrahdr; UI skeleton is present, encoder not wired yet. */
  static final boolean HDR_HEIC_READY = false;
  /** Apple HEIC did not pass iPhone validation; keep the container code but hide the row. */
  static final boolean HDR_CONTAINER_UI_VISIBLE = false;
  static final int HDR_CONTAINER_JPEG = 0, HDR_CONTAINER_HEIC = 1;

  private static final long FIXED_MEMORY = 128L * 1024 * 1024;

  final int mode;
  final int jpegQuality;
  /** 0 keeps the source resolution; a positive value is the maximum render long edge. */
  final int maxLongEdge;
  /** Ultra HDR: SDR base plus gain map. Only valid with {@link #JPEG}. */
  final boolean hdr;
  /** {@link #HDR_CONTAINER_JPEG} or {@link #HDR_CONTAINER_HEIC}; ignored when {@link #hdr} is false. */
  final int hdrContainer;

  ExportOptions(int mode, int jpegQuality) {
    this(mode, jpegQuality, 0, false);
  }

  ExportOptions(int mode, int jpegQuality, int maxLongEdge) {
    this(mode, jpegQuality, maxLongEdge, false);
  }

  ExportOptions(int mode, int jpegQuality, int maxLongEdge, boolean hdr) {
    this(mode, jpegQuality, maxLongEdge, hdr, HDR_CONTAINER_JPEG);
  }

  ExportOptions(int mode, int jpegQuality, int maxLongEdge, boolean hdr, int hdrContainer) {
    if (mode < JPEG || mode > SHARE_JPEG)
      throw new IllegalArgumentException("Unsupported export format");
    if (jpegQuality != HIGH && jpegQuality != RECOMMENDED && jpegQuality != COMPACT)
      throw new IllegalArgumentException("Unsupported JPEG quality");
    if (maxLongEdge < 0) throw new IllegalArgumentException("Invalid export edge");
    if (hdr && mode != JPEG) throw new IllegalArgumentException("HDR export requires JPEG");
    if (hdrContainer != HDR_CONTAINER_JPEG && hdrContainer != HDR_CONTAINER_HEIC)
      throw new IllegalArgumentException("Unsupported HDR container");
    if (!hdr && hdrContainer != HDR_CONTAINER_JPEG)
      throw new IllegalArgumentException("HDR container requires HDR");
    this.mode = mode;
    this.jpegQuality = jpegQuality;
    this.maxLongEdge = maxLongEdge;
    this.hdr = hdr;
    this.hdrContainer = hdrContainer;
  }

  boolean isJpeg() {
    return mode == JPEG || mode == SHARE_JPEG;
  }

  boolean isHdr() {
    return hdr;
  }

  boolean isHdrHeic() {
    return hdr && hdrContainer == HDR_CONTAINER_HEIC;
  }

  static boolean hdrSupported(int sdkInt) {
    return sdkInt >= HDR_MIN_SDK;
  }

  static String qualityLabel(int quality) {
    return switch (quality) {
      case HIGH -> "高画质";
      case RECOMMENDED -> "推荐";
      case COMPACT -> "节省空间";
      default -> throw new IllegalArgumentException("Unsupported JPEG quality");
    };
  }

  static String qualityDescription(int quality) {
    return switch (quality) {
      case HIGH -> "尽量保留颗粒与细节";
      case RECOMMENDED -> "适合日常保存与分享";
      case COMPACT -> "文件更小，细节可能略有损失";
      default -> throw new IllegalArgumentException("Unsupported JPEG quality");
    };
  }

  /** Conservative peak-memory budget used before starting a full-size export. */
  static long estimateBytes(int width, int height) {
    return (long) width * height * 100 + FIXED_MEMORY;
  }

  /** Adds the HDR pair's extra working layers and encoder Bitmap to the SDR budget. */
  static long estimateBytesHdr(int width, int height, int outputWidth, int outputHeight) {
    long inputPixels = (long) width * height;
    long outputPixels = Math.max(inputPixels, (long) outputWidth * outputHeight);
    return estimateBytes(width, height, outputWidth, outputHeight)
        + inputPixels * 28
        + outputPixels * 8;
  }

  static long estimateBytes(int width, int height, int outputWidth, int outputHeight) {
    // Additional 16-bit working pixels and encoding buffers outside the source image.
    long extraPixels = Math.max(0, (long) outputWidth * outputHeight - (long) width * height);
    return estimateBytes(width, height) + extraPixels * 28;
  }

  /**
   * Peak ART Java heap required by Ultra HDR composition after the isolated renderer releases its
   * native session buffers: ARGB_8888 base + 1/4 ALPHA_8 gainmap (+ ByteBuffer copy) + 128-row
   * streaming RGB/ARGB staging chunk + 16 MiB headroom.
   */
  static long estimateHdrJavaHeapBytes(int outputWidth, int outputHeight) {
    long w = Math.max(1, outputWidth);
    long h = Math.max(1, outputHeight);
    long pixels = w * h;
    long gainW = Math.max(1, (w + 3) / 4);
    long gainH = Math.max(1, (h + 3) / 4);
    long chunkRows = Math.min(128, h);
    return pixels * 4L + gainW * gainH * 2L + w * chunkRows * 7L + 16L * 1024L * 1024L;
  }

  static int safeHdrJavaHeapLongEdge(
      int renderWidth,
      int renderHeight,
      int outputWidth,
      int outputHeight,
      long availableHeapBytes) {
    long fixed = 16L * 1024L * 1024L;
    long need = estimateHdrJavaHeapBytes(outputWidth, outputHeight);
    double budget = availableHeapBytes * .80 - fixed;
    if (budget <= 0 || need <= fixed) return 0;
    double scale = Math.sqrt(budget / (need - fixed));
    int longEdge = Math.max(renderWidth, renderHeight);
    int safe = Math.min(longEdge, (int) Math.floor(longEdge * scale));
    return safe >= 1024 ? safe : 0;
  }

  /** Preserve aspect ratio; 0 means the source resolution. */
  static int[] scaledSize(int width, int height, int maxLongEdge) {
    int longest = Math.max(width, height);
    if (maxLongEdge <= 0 || longest <= maxLongEdge) return new int[] {width, height};
    double scale = maxLongEdge / (double) longest;
    return new int[] {
      Math.max(1, (int) Math.round(width * scale)),
      Math.max(1, (int) Math.round(height * scale))
    };
  }

  /**
   * Long edge whose conservative estimate fits in 80% of the available bytes. Returns 0 when the
   * device cannot fit even a 1024px export.
   */
  static int safeLongEdge(int width, int height, long availableBytes) {
    return safeLongEdge(width, height, availableBytes, estimateBytes(width, height));
  }

  static int safeLongEdge(int width, int height, long availableBytes, long estimate) {
    double budget = availableBytes * .80 - FIXED_MEMORY;
    if (budget <= 0) return 0;
    double scale = Math.sqrt(budget / (estimate - FIXED_MEMORY));
    int edge = Math.min(Math.max(width, height),
                        (int) Math.floor(Math.max(width, height) * scale));
    return edge >= 1024 ? edge : 0;
  }

  static long[] estimateJpegBytes(
      long sampleBytes, int sampleWidth, int sampleHeight, int outputWidth, int outputHeight) {
    if (sampleBytes <= 0 || sampleWidth <= 0 || sampleHeight <= 0
        || outputWidth <= 0 || outputHeight <= 0) return null;
    double ratio = (double) outputWidth * outputHeight / ((double) sampleWidth * sampleHeight);
    double estimate = Math.max(1, sampleBytes - 1024) * ratio + 4096;
    return new long[] {
      Math.max(1024, Math.round(estimate * .80)),
      Math.max(2048, Math.round(estimate * 1.20))
    };
  }

  /** Native TIFF output is uncompressed 16-bit RGB; metadata overhead is bounded and small. */
  static long estimateTiffBytes(int width, int height) {
    if (width <= 0 || height <= 0) return 0;
    return (long) width * height * 6 + 32L * 1024;
  }

  /**
   * PNG16 uses the native zlib level-3 encoder with filter byte 0. The caller supplies the
   * compressed/raw ratio measured on a downscaled 16-bit sample; the factor covers the finer
   * low-byte variation of a true 16-bit export.
   */
  static long[] estimatePngBytes(double compressedRatio, int width, int height) {
    if (compressedRatio <= 0 || width <= 0 || height <= 0) return null;
    double estimate = (long) width * height * 6 * compressedRatio * 1.20 + 32L * 1024;
    return new long[] {
      Math.max(1024, Math.round(estimate * .80)),
      Math.max(2048, Math.round(estimate * 1.20))
    };
  }
}
