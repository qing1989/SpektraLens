// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.Manifest;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import java.io.File;
import java.util.*;

/**
 * Image-only metadata. Access is checked afresh; Android partial grants are never treated as full.
 *
 * <p>The picker never reads the XMP blob column while listing: on libraries with tens of thousands
 * of photos that single column turns a fast index scan into minutes of CursorWindow refills.
 */
final class GalleryPhotos {
  /** Rows per metadata query; keeps the first screen cheap on very large libraries. */
  static final int PAGE_SIZE = 400;

  enum Access {
    NONE,
    PARTIAL,
    FULL
  }

  private static final String[] PROJECTION = {
    MediaStore.Images.Media._ID,
    MediaStore.Images.Media.DISPLAY_NAME,
    MediaStore.Images.Media.MIME_TYPE,
    MediaStore.Images.Media.BUCKET_ID,
    MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
    MediaStore.Images.Media.DATE_TAKEN,
    MediaStore.Images.Media.DATE_MODIFIED,
    MediaStore.Images.Media.DATE_ADDED
  };

  static final Comparator<Photo> NEWEST_FIRST =
      Comparator.comparingLong((Photo p) -> p.timestamp)
          .reversed()
          .thenComparing(Comparator.comparingLong((Photo p) -> p.mediaId).reversed());

  static Access access(Context context) {
    String permission =
        Build.VERSION.SDK_INT >= 33
            ? Manifest.permission.READ_MEDIA_IMAGES
            : Manifest.permission.READ_EXTERNAL_STORAGE;
    if (context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED)
      return Access.FULL;
    if (Build.VERSION.SDK_INT >= 34
        && context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            == PackageManager.PERMISSION_GRANTED) return Access.PARTIAL;
    return Access.NONE;
  }

  static String[] permissions() {
    if (Build.VERSION.SDK_INT >= 34)
      return new String[] {
        Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
      };
    return new String[] {
      Build.VERSION.SDK_INT >= 33
          ? Manifest.permission.READ_MEDIA_IMAGES
          : Manifest.permission.READ_EXTERNAL_STORAGE
    };
  }

  static final class Photo {
    final Uri uri;
    final String frameId, name, albumId, albumName, mime;
    final File thumbnail;
    final long timestamp, mediaId;

    Photo(Uri uri, String frameId, String name, String albumId, String albumName, File thumbnail) {
      this(uri, frameId, name, albumId, albumName, thumbnail, 0, 0, null);
    }

    Photo(
        Uri uri,
        String frameId,
        String name,
        String albumId,
        String albumName,
        File thumbnail,
        long timestamp,
        long mediaId) {
      this(uri, frameId, name, albumId, albumName, thumbnail, timestamp, mediaId, null);
    }

    Photo(
        Uri uri,
        String frameId,
        String name,
        String albumId,
        String albumName,
        File thumbnail,
        long timestamp,
        long mediaId,
        String mime) {
      this.uri = uri;
      this.frameId = frameId;
      this.name = name;
      this.albumId = albumId;
      this.albumName = albumName;
      this.thumbnail = thumbnail;
      this.timestamp = timestamp;
      this.mediaId = mediaId;
      this.mime = mime;
    }

    static Photo imported(String id, String name, File thumbnail) {
      return new Photo(null, id, name, "imported", "已导入", thumbnail);
    }

    String key() {
      return uri != null ? uri.toString() : "frame:" + frameId;
    }
  }

  /** One metadata page: parsed photos, raw provider rows and whether the library was exhausted. */
  static final class Page {
    final List<Photo> photos;
    final int rows;
    final long firstRowId;
    final boolean complete;

    Page(List<Photo> photos, int rows, long firstRowId, boolean complete) {
      this.photos = photos;
      this.rows = rows;
      this.firstRowId = firstRowId;
      this.complete = complete;
    }
  }

  /** Reads at most {@code limit} rows starting at {@code offset}; {@code limit} 0 reads them all. */
  static Page page(Context context, CancellationSignal cancellation, int offset, int limit) {
    List<Photo> photos = new ArrayList<>();
    if (access(context) == Access.NONE) return new Page(photos, 0, -1, true);
    Uri collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
    Bundle args = new Bundle();
    // The Images collection already excludes video. Query every still and apply the shared
    // extension/MIME allow-list below so vendor providers with a generic MIME still expose valid DNG.
    args.putString(
        ContentResolver.QUERY_ARG_SQL_SELECTION, MediaStore.Images.Media.IS_PENDING + " = 0");
    args.putString(
        ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
        MediaStore.Images.Media.DATE_ADDED + " DESC, " + MediaStore.Images.Media._ID + " DESC");
    boolean windowed = limit > 0 && Build.VERSION.SDK_INT >= 30;
    if (windowed) {
      args.putInt(ContentResolver.QUERY_ARG_LIMIT, limit);
      args.putInt(ContentResolver.QUERY_ARG_OFFSET, Math.max(0, offset));
    }
    int rows = 0;
    long firstRowId = -1;
    try (Cursor read = query(context, collection, args, cancellation)) {
      if (read == null) return new Page(photos, 0, -1, true);
      while (read.moveToNext()) {
        cancellation.throwIfCanceled();
        long mediaId = read.getLong(0);
        if (rows == 0) firstRowId = mediaId;
        rows++;
        String name = read.getString(1);
        String mime = read.getString(2);
        if (!PhotoFormatPolicy.supported(name, mime)) continue;
        Uri uri = ContentUris.withAppendedId(collection, mediaId);
        String album = read.getString(3), label = read.getString(4);
        photos.add(
            new Photo(
                uri,
                null,
                name == null ? "照片" : name,
                album == null ? "" : album,
                label == null ? "其他照片" : label,
                null,
                photoTime(read.getLong(5), read.getLong(6), read.getLong(7)),
                mediaId,
                mime));
      }
    }
    // Vendor providers can ignore the requested sort. Enforce order after normalizing ms/seconds.
    photos.sort(NEWEST_FIRST);
    boolean complete = !args.containsKey(ContentResolver.QUERY_ARG_LIMIT) || rows < limit;
    return new Page(photos, rows, firstRowId, complete);
  }

  private static Cursor query(
      Context context, Uri collection, Bundle args, CancellationSignal cancellation) {
    try {
      return context.getContentResolver().query(collection, PROJECTION, args, cancellation);
    } catch (android.os.OperationCanceledException canceled) {
      throw canceled;
    } catch (RuntimeException error) {
      // A provider that rejects the paging arguments still gets one unpaged attempt.
      if (!args.containsKey(ContentResolver.QUERY_ARG_LIMIT)) throw error;
      args.remove(ContentResolver.QUERY_ARG_LIMIT);
      args.remove(ContentResolver.QUERY_ARG_OFFSET);
      return context.getContentResolver().query(collection, PROJECTION, args, cancellation);
    }
  }

  /** Whole-library read; used by tests and by the paging fallback. */
  static List<Photo> query(Context context, CancellationSignal cancellation) {
    return page(context, cancellation, 0, 0).photos;
  }

  static long photoTime(long takenMs, long modifiedSeconds, long addedSeconds) {
    return takenMs > 0
        ? takenMs
        : Math.max(0, modifiedSeconds > 0 ? modifiedSeconds : addedSeconds) * 1000;
  }
}
