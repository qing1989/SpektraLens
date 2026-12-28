// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class BatchExportTest {
  private static int checks;

  public static void main(String[] args) {
    limitsAndStorage();
    memoryPlan();
    stopAndRetry();
    allFailureBoundaries();
    System.out.println("BatchExportTest: " + checks + " checks passed");
  }

  private static void check(boolean value) {
    if (!value) throw new AssertionError("Batch export check " + (checks + 1));
    checks++;
  }

  private static void limitsAndStorage() {
    for (int count : new int[] {-1, 0, 1, 19, 20, 21, 400}) {
      check(BatchExportPolicy.canBatchExport(count) == (count > 0 && count <= 20));
      check(BatchExportPolicy.requiresSelectAllWarning(count) == (count > 20));
    }
    for (int invalid : new int[] {0, 21}) {
      try {
        new BatchExportQueue<>(Collections.nCopies(invalid, "frame"));
        throw new AssertionError("Accepted invalid batch");
      } catch (IllegalArgumentException expected) {
        checks++;
      }
    }
    check(ExportOptions.HIGH == 95 && ExportOptions.RECOMMENDED == 90 && ExportOptions.COMPACT == 85);
    check(Arrays.equals(BatchExportPolicy.estimateTotalBytesRange(0, 90), new long[] {0, 0}));
    String previous = "";
    for (int i = 1; i <= 20; i++) {
      String name = BatchExportPolicy.buildBatchBaseName(i, 1798384637000L);
      check(name.matches("SpektraLens_[0-9]{8}_[0-9]{6}_[0-9]{2}"));
      check(previous.compareTo(name) < 0);
      previous = name;
      long lower = 0;
      for (int quality : new int[] {85, 90, 95}) {
        long[] range = BatchExportPolicy.estimateTotalBytesRange(i, quality);
        check(range[0] > 0 && range[1] > range[0] && range[1] > lower);
        lower = range[1];
        long threshold = lower + BatchExportPolicy.MIN_FREE_STORAGE_MARGIN_BYTES;
        check(BatchExportPolicy.hasEnoughStorage(threshold, lower));
        check(!BatchExportPolicy.hasEnoughStorage(threshold - 1, lower));
      }
    }
    check(BatchExportPolicy.hasEnoughStorage(-1, 1000));
    check(!BatchExportPolicy.hasEnoughStorage(0, 1000));
    check(!BatchExportPolicy.hasEnoughStorage(Long.MAX_VALUE, Long.MAX_VALUE));
  }

  private static void memoryPlan() {
    long estimate = ExportOptions.estimateBytes(8000, 6000, 8500, 6500);
    check(BatchExportPolicy.requestedEdge(8000, 6000, 8L << 30, estimate) == 0);
    int edge = BatchExportPolicy.requestedEdge(8000, 6000, 1L << 30, estimate);
    check(edge >= 1024 && edge < 8000);
    check(BatchExportPolicy.requestedEdge(6000, 8000, 1L << 30, estimate) == edge);
    check(BatchExportPolicy.requestedEdge(8000, 6000, 130L << 20, estimate) == -1);
    check(BatchExportPolicy.requestedEdge(8000, 6000, 0, estimate) == -1);
  }

  private static final class Attempt implements BatchExportQueue.Exporter<Integer> {
    final List<Integer> seen = new ArrayList<>();
    final List<Integer> errors = new ArrayList<>();
    final BatchExportQueue<Integer> queue;
    final int total;
    final int stopAt;
    final int failAt;

    Attempt(BatchExportQueue<Integer> queue, int stopAt, int failAt) {
      this.queue = queue;
      total = queue.pendingCount();
      this.stopAt = stopAt;
      this.failAt = failAt;
    }

    @Override
    public long save(Integer item, int index, int count, int failed) throws IOException {
      check(count == total && index == seen.size() + 1 && failed == errors.size());
      seen.add(item);
      if (index == stopAt) queue.requestStop();
      if (item == failAt) throw new IOException("missing source");
      if (failAt == -1) {
        if (item == 2) return 0;
        if (item == 3) throw new OutOfMemoryError("allocation failed");
        if (item == 4) throw new SecurityException("write denied");
      }
      return item * 100L;
    }

    @Override
    public void failed(Integer item, Throwable error) {
      errors.add(item);
    }
  }

  private static void stopAndRetry() {
    List<Integer> selected = new ArrayList<>(Arrays.asList(5, 2, 3, 4, 1));
    BatchExportQueue<Integer> queue = new BatchExportQueue<>(selected);
    selected.clear();
    queue.prepareAttempt();
    queue.requestStop();
    queue.run(new Attempt(queue, 0, 0));
    check(queue.succeededCount() == 0 && queue.remainingCount() == 5);
    queue.prepareAttempt();
    Attempt first = new Attempt(queue, 4, -1);
    queue.run(first);
    check(first.seen.equals(List.of(5, 2, 3, 4)));
    check(first.errors.equals(List.of(2, 3, 4)));
    check(queue.pendingCount() == 4 && queue.remainingCount() == 1 && queue.totalBytes() == 500);
    queue.prepareAttempt();
    Attempt next = new Attempt(queue, 0, 0);
    queue.run(next);
    check(next.seen.equals(List.of(2, 3, 4, 1)));
    check(queue.succeededCount() == 5 && queue.totalBytes() == 1500 && queue.pendingCount() == 0);
    Attempt duplicate = new Attempt(queue, 0, 0);
    queue.run(duplicate);
    check(duplicate.seen.isEmpty() && queue.totalBytes() == 1500);
  }

  private static void allFailureBoundaries() {
    List<Integer> order = new ArrayList<>();
    for (int i = 1; i <= 20; i++) order.add(i);
    for (int stop = 1; stop <= 20; stop++) {
      for (int failure = 0; failure <= 20; failure++) {
        BatchExportQueue<Integer> queue = new BatchExportQueue<>(order);
        queue.prepareAttempt();
        Attempt first = new Attempt(queue, stop, failure);
        queue.run(first);
        check(first.seen.equals(order.subList(0, stop)));
        check(queue.remainingCount() == 20 - stop);
        List<Integer> retry = new ArrayList<>();
        if (failure > 0 && failure <= stop) retry.add(failure);
        retry.addAll(order.subList(stop, 20));
        check(queue.pendingCount() == retry.size());
        queue.prepareAttempt();
        Attempt second = new Attempt(queue, 0, 0);
        queue.run(second);
        check(second.seen.equals(retry));
        check(queue.totalBytes() == 21000 && queue.succeededCount() == 20);
        check(queue.pendingCount() == 0 && queue.remainingCount() == 0);
      }
    }
  }
}
