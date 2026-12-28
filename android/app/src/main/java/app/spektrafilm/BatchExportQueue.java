// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import java.util.ArrayList;
import java.util.List;

/**
 * A single selection, including subsequent attempts. Only the worker advances the queue.
 * Stop is cooperative so a file already being saved can finish publishing to the gallery.
 */
final class BatchExportQueue<T> {
  interface Exporter<T> {
    long save(T item, int index, int total, int failed) throws Exception;

    void failed(T item, Throwable error);
  }

  private final List<T> pending;
  private volatile boolean stopRequested;
  private long totalBytes;
  private long elapsedNanos;
  private int succeeded;
  private int remaining;

  BatchExportQueue(List<T> selection) {
    if (!BatchExportPolicy.canBatchExport(selection.size())) {
      throw new IllegalArgumentException("Invalid batch size");
    }
    pending = new ArrayList<>(selection);
  }

  int pendingCount() {
    return pending.size();
  }

  // Reset on the UI thread before submitting. A stop while the worker is queued must stick.
  void prepareAttempt() {
    stopRequested = false;
  }

  void requestStop() {
    stopRequested = true;
  }

  void run(Exporter<T> exporter) {
    long start = System.nanoTime();
    int total = pending.size();
    int failed = 0;
    try {
      // Keep failures in front of the untouched tail in the original selection order.
      for (int index = 1; index <= total && !stopRequested; index++) {
        T item = pending.get(failed);
        try {
          long bytes = exporter.save(item, index, total, failed);
          if (bytes <= 0) throw new IllegalStateException("导出没有生成有效文件");
          pending.remove(failed);
          totalBytes += bytes;
          succeeded++;
        } catch (Exception | OutOfMemoryError error) {
          failed++;
          exporter.failed(item, error);
        }
      }
    } finally {
      remaining = pending.size() - failed;
      elapsedNanos += System.nanoTime() - start;
    }
  }

  int succeededCount() {
    return succeeded;
  }

  int remainingCount() {
    return remaining;
  }

  long totalBytes() {
    return totalBytes;
  }

  double elapsedSeconds() {
    return elapsedNanos / 1e9;
  }
}
