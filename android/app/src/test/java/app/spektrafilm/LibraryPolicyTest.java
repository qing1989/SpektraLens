// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

public final class LibraryPolicyTest {
  public static void main(String[] args) throws Exception {
    EditClipboardPolicyTest.main(args);
    PhotoFormatPolicyTest.main(args);
    CanonicalJsonAndLibraryRepositoryTest.main(args);
    TiffDecoderTest.main(args);
  }
}
