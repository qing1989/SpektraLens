// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Pure JVM policy for batch JPEG export: selection limits, select-all warning trigger, collision-
 * free sequential gallery naming, and conservative file-size / storage headroom checks.
 */
final class BatchExportPolicy {
  static final int MAX_BATCH_COUNT = 20;
  static final long MIN_FREE_STORAGE_MARGIN_BYTES = 128L * 1024L * 1024L;

  private BatchExportPolicy() {}

  /** True when clicking "Select All" would exceed the 20-photo batch export limit. */
  static boolean requiresSelectAllWarning(int candidateCount) {
    return candidateCount > MAX_BATCH_COUNT;
  }

  /** True when the current multi-selection is non-empty and within the batch export cap. */
  static boolean canBatchExport(int selectedCount) {
    return selectedCount >= 1 && selectedCount <= MAX_BATCH_COUNT;
  }

  /**
   * Generates a unique, chronologically ordered gallery basename for each exported frame so
   * consecutive fast JPEG exports never collide on timestamp and preserve selection order.
   */
  static String buildBatchBaseName(int index1Based, long batchTimestampMs) {
    String stamp =
        new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(batchTimestampMs));
    return String.format(Locale.US, "SpektraLens_%s_%02d", stamp, Math.max(1, index1Based));
  }

  /**
   * Returns a conservative [minBytes, maxBytes] range for a batch of JPEG photos at the selected
   * {@link ExportOptions} quality preset, without needing to decode every source bitmap upfront.
   */
  static long[] estimateTotalBytesRange(int count, int jpegQuality) {
    int n = Math.max(0, count);
    if (n == 0) return new long[] {0L, 0L};
    double perPhotoMb;
    if (jpegQuality == ExportOptions.HIGH) perPhotoMb = 6.0;
    else if (jpegQuality == ExportOptions.COMPACT) perPhotoMb = 2.2;
    else perPhotoMb = 3.8;
    long minBytes = Math.max(256L * 1024L, Math.round(n * perPhotoMb * 0.72 * 1024.0 * 1024.0));
    long maxBytes =
        Math.max(minBytes + 512L * 1024L, Math.round(n * perPhotoMb * 1.25 * 1024.0 * 1024.0));
    return new long[] {minBytes, maxBytes};
  }

  /** True when the target storage volume has enough space for the estimated batch plus safety margin. */
  static boolean hasEnoughStorage(long usableBytes, long estimatedMaxBytes) {
    if (usableBytes < 0L) return true; // Unknown storage availability should not hard-block.
    return usableBytes - MIN_FREE_STORAGE_MARGIN_BYTES >= Math.max(0L, estimatedMaxBytes);
  }

  /** A zero edge means original size to the renderer. Never pass it for an unsafe full image. */
  static int requestedEdge(int width, int height, long available, long estimate) {
    if (estimate <= available * .85) return 0;
    int edge = ExportOptions.safeLongEdge(width, height, available, estimate);
    return edge > 0 && edge < Math.max(width, height) ? edge : -1;
  }

  static String formatMbRange(long minBytes, long maxBytes) {
    long minMb = Math.max(1L, Math.round(minBytes / (1024.0 * 1024.0)));
    long maxMb = Math.max(minMb + 1L, Math.round(maxBytes / (1024.0 * 1024.0)));
    return String.format(Locale.US, "约 %d–%d MB", minMb, maxMb);
  }
}
