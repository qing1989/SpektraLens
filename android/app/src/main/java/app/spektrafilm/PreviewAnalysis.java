// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.graphics.Bitmap;
import android.graphics.Rect;

/** Histogram data for one developed preview. */
final class PreviewAnalysis {
  static final int BIN_COUNT = 256;
  static final int BIN_OFFSET = 4;
  static final int DATA_LENGTH = BIN_OFFSET + 3 * BIN_COUNT;

  final Bitmap preview;
  final Rect bounds;
  final int[] bins;

  PreviewAnalysis(Bitmap preview, int[] data) {
    this.preview = preview;
    bins = data;
    bounds = new Rect(data[0], data[1], data[0] + data[2], data[1] + data[3]);
  }
}
