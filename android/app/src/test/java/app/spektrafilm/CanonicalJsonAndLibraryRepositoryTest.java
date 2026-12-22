// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Pure JDK regression tests for {@link CanonicalJson} and {@link LibraryRepository}. */
public final class CanonicalJsonAndLibraryRepositoryTest {
  private static int checks;

  private static void check(boolean condition, String message) {
    checks++;
    if (!condition) throw new AssertionError(message);
  }

  public static void main(String[] args) throws Exception {
    // 1. CanonicalJson deterministic key sorting, nesting, escaping, and idempotency.
    String a = "{\"z\":1,\"a\":{\"d\":true,\"b\":\"hi\\\"there\\n\"},\"arr\":[{\"k\":2,\"c\":1},\"plain\"]}";
    String b = "{\"arr\":[{\"c\":1,\"k\":2},\"plain\"],\"a\":{\"b\":\"hi\\\"there\\n\",\"d\":true},\"z\":1}";
    String ca = CanonicalJson.canonicalize(a);
    String cb = CanonicalJson.canonicalize(b);
    check(ca.equals(cb), "CanonicalJson mismatch: " + ca + " vs " + cb);
    check(ca.equals(CanonicalJson.canonicalize(ca)), "CanonicalJson not idempotent");
    check(
        ca.equals("{\"a\":{\"b\":\"hi\\\"there\\n\",\"d\":true},\"arr\":[{\"c\":1,\"k\":2},\"plain\"],\"z\":1}"),
        "Unexpected canonical form: " + ca);
    check(CanonicalJson.canonicalize("bad json").equals("bad json"), "Malformed JSON must pass through");

    List<String> split = CanonicalJson.splitArrayElements("[{\"id\":\"1\"}, {\"id\":\"2\"}]");
    check(split.size() == 2, "Expected 2 array elements");

    // 2. LibraryRepository persistence, backup rotation, corrupt-entry isolation & orphan recovery.
    Path root = Files.createTempDirectory("spektra-lib-repo-test-");
    try {
      Path photosDir = root.resolve("photos");
      Files.createDirectories(photosDir);
      Path img1 = photosDir.resolve("id1.img");
      Path img2 = photosDir.resolve("id2.img");
      Path imgOrphan = photosDir.resolve("orphan3.img");
      Files.write(img1, new byte[] {1, 2, 3});
      Files.write(img2, new byte[] {4, 5, 6});
      Files.write(imgOrphan, new byte[] {7, 8, 9});

      var primary = LibraryRepository.primaryFile(root.toFile());
      var backup = LibraryRepository.backupFile(root.toFile());

      byte[] v1 =
          ("[{\"id\":\"id1\",\"name\":\"One.jpg\",\"params\":\"{\\\"a\\\":1}\"}]")
              .getBytes(StandardCharsets.UTF_8);
      byte[] v2 =
          ("[{\"id\":\"id1\",\"name\":\"One.jpg\",\"params\":\"{\\\"a\\\":1}\"},"
                  + "{\"id\":\"id2\",\"name\":\"Two.jpg\",\"params\":\"{\\\"b\\\":2}\"}]")
              .getBytes(StandardCharsets.UTF_8);

      LibraryRepository.writeAtomicWithBackup(primary, backup, v1, false);
      LibraryRepository.writeAtomicWithBackup(primary, backup, v2, false);
      check(backup.isFile() && Files.readString(backup.toPath()).contains("id1"), "Backup file not rotated");

      // Normal load recovers id1 + id2 from primary plus orphan3 from photos/.
      List<String> loaded = new ArrayList<>();
      Set<String> seen = new LinkedHashSet<>();
      LibraryRepository.load(
          root.toFile(),
          "{\"film_stock\":\"default\"}",
          (slice, original) -> loaded.add(original.getName() + ":" + slice),
          seen);
      check(seen.contains("id1") && seen.contains("id2") && seen.contains("orphan3"),
          "Missing entries on normal load: " + seen);

      // Corrupt primary falls back to backup v1 (id1 keeps One.jpg from backup; id2 & orphan3 orphan-recovered).
      Files.writeString(primary.toPath(), "{corrupt");
      seen.clear();
      loaded.clear();
      LibraryRepository.load(
          root.toFile(),
          "{\"film_stock\":\"default\"}",
          (slice, original) -> loaded.add(original.getName() + ":" + slice),
          seen);
      check(seen.contains("id1") && seen.contains("id2") && seen.contains("orphan3"),
          "Backup + orphan fallback missing entries: " + seen);
      check(loaded.stream().anyMatch(s -> s.contains("One.jpg") && s.contains("id1")),
          "Backup entry metadata not recovered for id1: " + loaded);
      check(loaded.stream().anyMatch(s -> s.contains("id2.img") && s.contains("default")),
          "Missing backup id2 should only orphan-recover from disk: " + loaded);

      // Single broken entry isolated while intact sibling still loads.
      Files.writeString(
          primary.toPath(),
          "[{\"id\":\"id1\"},{\"id\":\"id2\",\"name\":\"Two.jpg\",\"params\":\"{\\\"kept\\\":true}\"}]");
      seen.clear();
      loaded.clear();
      LibraryRepository.load(
          root.toFile(),
          "{}",
          (slice, original) -> {
            if (slice.contains("\"name\"") && slice.contains("\"id1\"")) {
              // unreachable
            }
            if (!slice.contains("\"params\"")) throw new IOException("Simulated damaged entry");
            loaded.add(original.getName() + ":" + slice);
          },
          seen);
      check(seen.contains("id1") && seen.contains("id2"),
          "Sibling or orphan missing after broken element isolation: " + seen);
      check(loaded.stream().anyMatch(s -> s.contains("Two.jpg") && s.contains("kept")),
          "Damaged record broke sibling loading: " + loaded);

      // Legitimate empty array must NOT resurrect backup entries (id1/id2 only recover if orphan .img stays).
      Files.deleteIfExists(img1);
      Files.deleteIfExists(img2);
      Files.deleteIfExists(imgOrphan);
      Files.writeString(primary.toPath(), "[]");
      seen.clear();
      LibraryRepository.load(root.toFile(), "{}", (slice, original) -> {}, seen);
      check(seen.isEmpty(), "Empty library [] must not resurrect backup entries: " + seen);

      // Also verify empty primary does NOT fall back to backup even when an .img exists on disk:
      Files.write(img1, new byte[] {1, 2, 3});
      seen.clear();
      loaded.clear();
      LibraryRepository.load(
          root.toFile(),
          "{\"film_stock\":\"orphan_default\"}",
          (slice, original) -> loaded.add(slice),
          seen);
      check(loaded.size() == 1 && loaded.get(0).contains("orphan_default") && !loaded.get(0).contains("One.jpg"),
          "Empty primary [] erroneously fell back to backup: " + loaded);

      // writeFileAtomic refuses false writer & zero-length output without clobbering existing target.
      Path atomicTarget = root.resolve("record.json");
      LibraryRepository.writeFileAtomic(
          atomicTarget.toFile(),
          out -> {
            out.write("{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
            return true;
          });
      boolean threwZero = false;
      try {
        LibraryRepository.writeFileAtomic(atomicTarget.toFile(), out -> true);
      } catch (IOException expected) {
        threwZero = true;
      }
      boolean threwFalse = false;
      try {
        LibraryRepository.writeFileAtomic(
            atomicTarget.toFile(),
            out -> {
              out.write("partial".getBytes(StandardCharsets.UTF_8));
              return false;
            });
      } catch (IOException expected) {
        threwFalse = true;
      }
      check(threwZero && threwFalse, "writeFileAtomic must reject empty/false writes");
      check(Files.readString(atomicTarget).equals("{\"ok\":true}"),
          "writeFileAtomic clobbered existing file on rejected write");

      // Import order: newer import batch first; same batch tie-breaks by sourceTimestamp desc;
      // editing a photo never moves it ahead of newer imports or later shots in the same batch.
      check(
          LibraryRepository.compareImportOrder(2000L, 100L, 1000L, 9999L) < 0,
          "Newer import batch must sort before older import batch");
      check(
          LibraryRepository.compareImportOrder(1000L, 500L, 1000L, 400L) < 0,
          "Within same import batch, newer sourceTimestamp must sort first");
      check(
          LibraryRepository.compareImportOrder(1000L, 400L, 1000L, 400L) == 0,
          "Identical importedAt and sourceTimestamp must preserve stable order");
    } finally {
      try (var walk = Files.walk(root)) {
        walk.sorted((x, y) -> y.compareTo(x)).forEach(p -> p.toFile().delete());
      }
    }

    System.out.println("CanonicalJsonAndLibraryRepositoryTest: " + checks + " checks passed");
  }
}
