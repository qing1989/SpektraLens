// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

/**
 * Paging state for the phone gallery. Decides whether another metadata page is worth asking for and
 * detects providers that ignore {@code QUERY_ARG_OFFSET}, so the picker never silently stops at the
 * first page or loops forever on duplicated rows.
 */
final class GalleryPaging {
  static final int MORE = 0, DONE = 1, FULL_SCAN = 2;

  private final int pageSize;
  private int offset;
  private boolean fullScanUsed;
  private long previousFirstId = -1;

  GalleryPaging(int pageSize) {
    if (pageSize <= 0) throw new IllegalArgumentException("pageSize");
    this.pageSize = pageSize;
  }

  int offset() {
    return offset;
  }

  int pageSize() {
    return pageSize;
  }

  /**
   * @param rows provider rows in the accepted page
   * @param supported rows that passed the format allow-list
   * @param added photos that were not already listed
   * @param firstRowId first provider ID before filtering unsupported photos or sorting
   */
  int accept(int rows, int supported, int added, long firstRowId) {
    if (rows != pageSize || fullScanUsed) return DONE;
    // An ignored offset can return a full page of GIFs forever, with no visible IDs to dedupe.
    boolean repeated = firstRowId >= 0 && firstRowId == previousFirstId;
    previousFirstId = firstRowId;
    if (added <= 0 && (supported > 0 || repeated)) {
      if (offset == 0) return DONE;
      fullScanUsed = true;
      offset = 0;
      return FULL_SCAN;
    }
    offset += rows;
    return MORE;
  }
}
