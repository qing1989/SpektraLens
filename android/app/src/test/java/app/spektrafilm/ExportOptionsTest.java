// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

public final class ExportOptionsTest {
  private static void check(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
  }

  private static void reject(int mode, int quality) {
    try {
      new ExportOptions(mode, quality);
      throw new AssertionError("Invalid export options accepted: " + mode + "/" + quality);
    } catch (IllegalArgumentException expected) {
      return;
    }
  }

  private static void rejectHdr(int mode) {
    try {
      new ExportOptions(mode, ExportOptions.RECOMMENDED, 0, true);
      throw new AssertionError("HDR accepted for mode " + mode);
    } catch (IllegalArgumentException expected) {
      return;
    }
  }

  public static void main(String[] args) {
    check(ExportOptions.RECOMMENDED == 90, "Default quality must be 90");
    int[] qualities = {95, 90, 85};
    for (int quality : qualities) {
      ExportOptions save = new ExportOptions(ExportOptions.JPEG, quality);
      ExportOptions share = new ExportOptions(ExportOptions.SHARE_JPEG, quality);
      check(save.isJpeg() && share.isJpeg(), "Save and share must both encode JPEG");
      check(save.jpegQuality == share.jpegQuality, "Sharing must preserve chosen quality");
      check(!ExportOptions.qualityLabel(quality).isEmpty(), "Quality needs a label");
      check(!ExportOptions.qualityDescription(quality).isEmpty(), "Quality needs a description");
      check(!new ExportOptions(ExportOptions.PNG, quality).isJpeg(), "PNG is lossless");
      check(!new ExportOptions(ExportOptions.TIFF, quality).isJpeg(), "TIFF is lossless");
      check(
          new ExportOptions(ExportOptions.JPEG, quality, 6000).maxLongEdge == 6000,
          "Reduced export edge must survive options");
    }
    for (int quality : new int[] {-1, 0, 70, 82, 89, 96, 100, 101})
      reject(ExportOptions.JPEG, quality);
    reject(-1, 90);
    reject(4, 90);
    try {
      new ExportOptions(ExportOptions.JPEG, 90, -1);
      throw new AssertionError("Negative export edge accepted");
    } catch (IllegalArgumentException expected) {
      // expected
    }
    ExportOptions hdr = new ExportOptions(ExportOptions.JPEG, 90, 0, true);
    check(hdr.isHdr() && hdr.hdr, "HDR JPEG keeps the HDR flag");
    check(!new ExportOptions(ExportOptions.JPEG, 90).isHdr(), "HDR defaults off");
    rejectHdr(ExportOptions.PNG);
    rejectHdr(ExportOptions.TIFF);
    rejectHdr(ExportOptions.SHARE_JPEG);
    check(ExportOptions.hdrSupported(34), "API 34 supports Ultra HDR JPEG");
    check(!ExportOptions.hdrSupported(33), "API 33 lacks Ultra HDR JPEG");
    ExportOptions hdrHeic =
        new ExportOptions(
            ExportOptions.JPEG, 90, 0, true, ExportOptions.HDR_CONTAINER_HEIC);
    check(hdrHeic.isHdr() && hdrHeic.isHdrHeic(), "HDR HEIC keeps its container");
    check(
        !new ExportOptions(ExportOptions.JPEG, 90, 0, true).isHdrHeic(),
        "HDR defaults to the JPEG container");
    try {
      new ExportOptions(
          ExportOptions.JPEG, 90, 0, false, ExportOptions.HDR_CONTAINER_HEIC);
      throw new AssertionError("HEIC container accepted without HDR");
    } catch (IllegalArgumentException expected) {
      // expected
    }
    try {
      new ExportOptions(ExportOptions.JPEG, 90, 0, true, 99);
      throw new AssertionError("Unknown HDR container accepted");
    } catch (IllegalArgumentException expected) {
      // expected
    }

    int[] full = ExportOptions.scaledSize(8192, 6144, 0);
    check(full[0] == 8192 && full[1] == 6144, "Zero edge keeps source size");
    long available = 3533L * 1024 * 1024;
    int edge = ExportOptions.safeLongEdge(8192, 6144, available);
    check(edge >= 5120 && edge < 8192, "50MP fallback must reduce but stay usable");
    int[] reduced50 = ExportOptions.scaledSize(8192, 6144, edge);
    check(
        ExportOptions.estimateBytes(reduced50[0], reduced50[1]) <= available * .85,
        "Fallback estimate must fit available memory");
    check(
        ExportOptions.safeLongEdge(4000, 3000, 64L * 1024 * 1024 * 1024) == 4000,
        "Large memory must not upscale");
    check(ExportOptions.safeLongEdge(8192, 6144, 64L * 1024 * 1024) == 0,
        "Impossible memory must not propose an unusable edge");
    long slideBytes = ExportOptions.estimateBytes(8192, 6144, 11682, 11682);
    int slideEdge = ExportOptions.safeLongEdge(8192, 6144, available, slideBytes);
    check(slideEdge >= 1024 && slideEdge < edge, "A square mount must budget its additional pixels");
    long hdrBytes = ExportOptions.estimateBytesHdr(6000, 4000, 6000, 4000);
    long sdrBytes = ExportOptions.estimateBytes(6000, 4000, 6000, 4000);
    check(
        hdrBytes == sdrBytes + 6000L * 4000 * 36,
        "HDR estimate must budget working pair + Bitmap layers");
    long hdrBorderedBytes = ExportOptions.estimateBytesHdr(6000, 4000, 6400, 4800);
    long sdrBorderedBytes = ExportOptions.estimateBytes(6000, 4000, 6400, 4800);
    check(
        hdrBorderedBytes > sdrBorderedBytes + 6000L * 4000 * 36,
        "Bordered HDR estimate must scale with output pixels");
    int hdrSafeEdge = ExportOptions.safeLongEdge(8192, 6144, available, ExportOptions.estimateBytesHdr(8192, 6144, 8192, 6144));
    check(hdrSafeEdge >= 1024 && hdrSafeEdge < edge, "HDR safe edge must be tighter than SDR");
    ExportOptions reducedHdr =
        new ExportOptions(hdr.mode, hdr.jpegQuality, hdrSafeEdge, hdr.hdr, hdr.hdrContainer);
    check(
        reducedHdr.isHdr() && reducedHdr.maxLongEdge == hdrSafeEdge,
        "Reduced retry must preserve HDR option");
    long[] original = ExportOptions.estimateJpegBytes(120000, 600, 400, 6000, 4000);
    long[] portrait = ExportOptions.estimateJpegBytes(120000, 400, 600, 4000, 6000);
    check(original != null && original[0] > 0 && original[1] > original[0], "Positive size range");
    check(original[0] == portrait[0] && original[1] == portrait[1], "Orientation-independent estimate");
    long[] reduced = ExportOptions.estimateJpegBytes(60000, 600, 400, 6000, 4000);
    check(reduced[0] < original[0] && reduced[1] < original[1], "Smaller sample reduces estimate");
    long[] huge = ExportOptions.estimateJpegBytes(200000, 768, 512, 100000, 100000);
    check(huge[0] > 0 && huge[1] > huge[0], "Pixel area cannot overflow int");
    long tiff = ExportOptions.estimateTiffBytes(6000, 4000);
    check(tiff == 6000L * 4000 * 6 + 32L * 1024, "TIFF is exact uncompressed 16-bit RGB");
    check(ExportOptions.estimateTiffBytes(0, 4000) == 0, "Invalid TIFF size unknown");
    long[] png = ExportOptions.estimatePngBytes(.5, 6000, 4000);
    check(png != null && png[0] > 0 && png[1] > png[0], "PNG range is positive");
    check(ExportOptions.estimatePngBytes(0, 6000, 4000) == null, "Invalid PNG ratio unknown");
    check(ExportOptions.estimateJpegBytes(0, 600, 400, 6000, 4000) == null, "Empty sample unknown");
    check(ExportOptions.estimateJpegBytes(120000, 0, 400, 6000, 4000) == null, "Invalid sample unknown");
    check(ExportOptions.estimateJpegBytes(120000, 600, 400, 0, 4000) == null, "Unknown output unknown");
    long heap24 = ExportOptions.estimateHdrJavaHeapBytes(6000, 4000);
    long heap50 = ExportOptions.estimateHdrJavaHeapBytes(8192, 6144);
    check(heap24 > 100L * 1024 * 1024 && heap50 > heap24,
        "HDR Java heap budget scales with Bitmap allocation");
    int safeHeapEdge = ExportOptions.safeHdrJavaHeapLongEdge(8192, 6144, 8192, 6144, 256L * 1024 * 1024);
    check(safeHeapEdge >= 1024 && safeHeapEdge < 8192,
        "256MB Java heap must downscale 50MP HDR safely: " + safeHeapEdge);
    int[] scaledHeap = ExportOptions.scaledSize(8192, 6144, safeHeapEdge);
    check(ExportOptions.estimateHdrJavaHeapBytes(scaledHeap[0], scaledHeap[1]) <= 256L * 1024 * 1024 * 0.85,
        "Reduced HDR Java heap edge must fit budget");
    check(ExportOptions.safeHdrJavaHeapLongEdge(4000, 3000, 4000, 3000, 16L * 1024 * 1024) == 0,
        "Tiny Java heap returns 0");
    System.out.println("ExportOptionsTest: presets, sharing, lossless modes, heap and size estimates passed");
  }
}
