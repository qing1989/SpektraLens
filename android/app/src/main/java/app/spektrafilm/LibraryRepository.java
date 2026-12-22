// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Set;

/**
 * Fault-tolerant library persistence with primary + backup rotation, per-entry isolation, orphan
 * `.img` recovery, and atomic file writes.
 */
final class LibraryRepository {
  interface EntryConsumer {
    /** Parses one raw JSON object element and adds it if valid; throws on corrupt element. */
    void accept(String entryJson, File original) throws Exception;
  }

  interface AtomicWriter {
    boolean write(OutputStream out) throws IOException;
  }

  private LibraryRepository() {}

  static File primaryFile(File filesDir) {
    return new File(filesDir, "library.json");
  }

  static File backupFile(File filesDir) {
    return new File(filesDir, "library.json.bak");
  }

  /**
   * Orders library items strictly by import order (newest import batch first; within the same
   * batch, newest capture timestamp first). Editing a photo never moves its position.
   */
  static int compareImportOrder(
      long importedAtA, long sourceTimestampA, long importedAtB, long sourceTimestampB) {
    int cmp = Long.compare(importedAtB, importedAtA);
    return cmp != 0 ? cmp : Long.compare(sourceTimestampB, sourceTimestampA);
  }

  static void load(
      File filesDir,
      String defaultParamsJson,
      EntryConsumer consumer,
      Set<String> loadedIds) {
    File photosDir = new File(filesDir, "photos");
    File primary = primaryFile(filesDir);
    File backup = backupFile(filesDir);

    boolean recoveredPrimary = loadFromFile(primary, photosDir, consumer, loadedIds);
    if (!recoveredPrimary && backup.isFile()) {
      loadFromFile(backup, photosDir, consumer, loadedIds);
    }

    // Reattach orphaned `.img` files remaining inside files/photos when their index record was lost.
    File[] files = photosDir.listFiles((dir, name) -> name.endsWith(".img"));
    if (files == null) return;
    for (File original : files) {
      if (!original.isFile() || original.length() == 0) continue;
      String name = original.getName();
      String id = name.substring(0, name.length() - 4);
      if (id.isEmpty() || loadedIds.contains(id)) continue;
      try {
        String recoveredJson =
            "{\"id\":"
                + CanonicalJson.quote(id)
                + ",\"name\":"
                + CanonicalJson.quote(name)
                + ",\"params\":"
                + CanonicalJson.quote(defaultParamsJson == null ? "{}" : defaultParamsJson)
                + ",\"edited\":false"
                + ",\"sourceTimestamp\":"
                + Math.max(0L, original.lastModified())
                + ",\"importedAt\":"
                + Math.max(0L, original.lastModified())
                + ",\"fileSize\":"
                + original.length()
                + "}";
        consumer.accept(recoveredJson, original);
        loadedIds.add(id);
      } catch (Exception ignored) {
      }
    }
  }

  static boolean writeAtomicWithBackup(File primary, File backup, byte[] data, boolean syncFd)
      throws IOException {
    File parent = primary.getParentFile();
    if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
      throw new IOException("Cannot create directory " + parent);
    }
    File pending =
        new File(
            parent,
            "." + primary.getName() + ".pending-" + Thread.currentThread().getId());
    try {
      try (FileOutputStream out = new FileOutputStream(pending)) {
        out.write(data);
        out.flush();
        if (syncFd) out.getFD().sync();
      }
      if (primary.isFile() && primary.length() > 0) {
        copyQuietly(primary, backup);
      }
      replaceFile(pending, primary);
      return true;
    } catch (IOException ex) {
      pending.delete();
      throw ex;
    }
  }

  static void writeFileAtomic(File target, AtomicWriter writer) throws IOException {
    File parent = target.getParentFile();
    if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
      throw new IOException("Cannot create directory " + parent);
    }
    File temp = File.createTempFile("." + target.getName() + "-", ".tmp", parent);
    boolean committed = false;
    try {
      try (FileOutputStream out = new FileOutputStream(temp)) {
        if (!writer.write(out)) {
          throw new IOException("Atomic write rejected by writer for " + target.getName());
        }
        out.flush();
      }
      if (temp.length() == 0) {
        throw new IOException("Zero-length output for " + target.getName());
      }
      replaceFile(temp, target);
      committed = true;
    } finally {
      if (!committed) temp.delete();
    }
  }

  private static boolean loadFromFile(
      File indexFile, File photosDir, EntryConsumer consumer, Set<String> loadedIds) {
    if (!indexFile.isFile() || indexFile.length() == 0) return false;
    try {
      String raw = readUtf8(indexFile);
      List<String> slices = CanonicalJson.splitArrayElements(raw);
      int accepted = 0;
      for (String slice : slices) {
        try {
          String id = extractId(slice);
          if (id == null || id.isEmpty() || loadedIds.contains(id)) continue;
          File original = new File(photosDir, id + ".img");
          if (original.isFile()) {
            consumer.accept(slice, original);
            loadedIds.add(id);
            accepted++;
          }
        } catch (Exception ignored) {
          // Isolate a single damaged record so remaining library photos still load.
        }
      }
      return accepted > 0 || slices.isEmpty();
    } catch (Exception ex) {
      return false;
    }
  }

  private static String readUtf8(File file) throws IOException {
    try (InputStream in = new FileInputStream(file);
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(65536, file.length()))) {
      byte[] buf = new byte[16384];
      int n;
      while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
      return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
  }

  private static void copyQuietly(File src, File dst) {
    File tmp = new File(dst.getParentFile(), "." + dst.getName() + ".tmp");
    try (InputStream in = new FileInputStream(src);
        FileOutputStream out = new FileOutputStream(tmp)) {
      byte[] buf = new byte[16384];
      int n;
      while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
      out.flush();
      replaceFile(tmp, dst);
    } catch (IOException ignored) {
      tmp.delete();
    }
  }

  private static void replaceFile(File src, File dst) throws IOException {
    try {
      Files.move(
          src.toPath(),
          dst.toPath(),
          StandardCopyOption.REPLACE_EXISTING,
          StandardCopyOption.ATOMIC_MOVE);
    } catch (AtomicMoveNotSupportedException ex) {
      Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }
  }

  private static String extractId(String slice) {
    int keyIdx = slice.indexOf("\"id\"");
    if (keyIdx < 0) return null;
    int colon = slice.indexOf(':', keyIdx + 4);
    if (colon < 0) return null;
    int firstQuote = slice.indexOf('"', colon + 1);
    if (firstQuote < 0) return null;
    StringBuilder id = new StringBuilder();
    for (int i = firstQuote + 1; i < slice.length(); i++) {
      char c = slice.charAt(i);
      if (c == '\\' && i + 1 < slice.length()) {
        id.append(slice.charAt(++i));
      } else if (c == '"') {
        return id.toString();
      } else {
        id.append(c);
      }
    }
    return null;
  }
}
