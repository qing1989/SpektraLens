// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.app.Service;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.os.*;
import android.os.Process;
import java.io.File;

/** A private process owns Vulkan/JIT resources. A stalled driver cannot trap the editor process. */
public class RendererService extends Service {
  static final String DESCRIPTOR = "app.spektrafilm.Renderer";
  static final int HELLO = 1,
      CREATE = 2,
      CAPABILITIES = 3,
      OPEN = 4,
      OPEN_RAW = 5,
      RAW_PREVIEW = 6,
      RENDER = 7,
      EXPORT = 8,
      CLOSE_IMAGE = 9,
      OPEN_FILE = 10,
      EDIT_BITMAP = 11,
      INSPECT_RAW = 12,
      EXPORT_FD = 13,
      OPEN_THUMB = 16,
      OPEN_THUMB_RAW = 17,
      OPEN_THUMB_FILE = 18,
      RENDER_THUMB_BATCH = 19;
  private final Object engineLock = new Object();
  private long engine;
  // Gallery decoding is independent of the film stock. Decode a bounded raster preview once and
  // reuse it for each reopen; NativeEngine copies the bitmap into its own session.
  private Bitmap rasterPreview;
  private String rasterPreviewKey;
  private final Binder binder =
      new Binder() {
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
          if (code == INTERFACE_TRANSACTION) {
            reply.writeString(DESCRIPTOR);
            return true;
          }
          data.enforceInterface(DESCRIPTOR);
          if (Binder.getCallingUid() != Process.myUid())
            throw new SecurityException("Private renderer");
          Bundle args = data.readBundle(Bitmap.class.getClassLoader());
          Bundle result = new Bundle();
          Bitmap outgoingBitmap = null;
          java.util.ArrayList<Bitmap> outgoingBitmaps = null;
          try {
            if (code == HELLO) result.putInt("pid", Process.myPid());
            else
              synchronized (engineLock) {
                switch (code) {
                  case CREATE:
                    if (engine != 0) throw new IllegalStateException("stale_renderer_session");
                    String mode = args.getString("mode", "gpu");
                    if (!mode.equals("cpu") && !mode.equals("gpu"))
                      throw new IllegalArgumentException("Unknown renderer mode");
                    if (mode.equals("cpu")) System.loadLibrary("vk_swiftshader");
                    NativeEngine.configureBackend(
                        mode,
                        getApplicationInfo().nativeLibraryDir,
                        new File(getFilesDir(), "engine-" + mode + ".json").getAbsolutePath());
                    if (mode.equals("gpu")
                        && args.getLong("test_storage_limit") > 0
                        && (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0)
                      NativeEngine.gpuTestStorageLimit(args.getLong("test_storage_limit"));
                    long delay = args.getLong("test_startup_delay_ms");
                    if (delay > 0
                        && (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0)
                      Thread.sleep(delay);
                    engine = NativeEngine.create(args.getString("resources"));
                    result.putString("text", NativeEngine.capabilities(engine));
                    break;
                  case CAPABILITIES:
                    result.putString("text", NativeEngine.capabilities(engine));
                    break;
                  case OPEN:
                    {
                      clearRasterPreview();
                      Bitmap incoming = args.getParcelable("bitmap");
                      try {
                        NativeEngine.open(engine, incoming, args.getString("params"));
                      } finally {
                        Bitmaps.release(incoming);
                      }
                    }
                    break;
                  case OPEN_RAW:
                    clearRasterPreview();
                    NativeEngine.openRaw(
                        engine,
                        args.getString("path"),
                        args.getString("params"),
                        args.getInt("edge"));
                    break;
                  case OPEN_FILE:
                    openRasterFile(
                        args.getString("path"),
                        args.getString("params"),
                        args.getInt("edge", 0));
                    break;
                  case OPEN_THUMB:
                    {
                      Bitmap incoming = args.getParcelable("bitmap");
                      try {
                        NativeEngine.openThumb(engine, incoming, args.getString("params"));
                      } finally {
                        Bitmaps.release(incoming);
                      }
                    }
                    break;
                  case OPEN_THUMB_RAW:
                    NativeEngine.openThumbRaw(
                        engine,
                        args.getString("path"),
                        args.getString("params"),
                        args.getInt("edge"));
                    break;
                  case OPEN_THUMB_FILE:
                    openThumbRasterFile(
                        args.getString("path"),
                        args.getString("params"),
                        args.getInt("edge", 0));
                    break;
                  case RENDER_THUMB_BATCH:
                    {
                      String[] batchParams = args.getStringArray("params_array");
                      String[] batchEdits = args.getStringArray("edits_array");
                      int postEdge = args.getInt("post_edge", 0);
                      boolean warmUp = args.getBoolean("warm_up", false);
                      Bitmap[] rendered =
                          NativeEngine.renderThumbBatch(engine, batchParams, batchEdits, warmUp);
                      outgoingBitmaps =
                          new java.util.ArrayList<>(rendered == null ? 0 : rendered.length);
                      if (rendered != null) {
                        for (Bitmap item : rendered) {
                          outgoingBitmaps.add(resizeForTransfer(item, postEdge));
                        }
                      }
                      result.putParcelableArrayList("bitmaps", outgoingBitmaps);
                    }
                    break;
                  case RAW_PREVIEW:
                    outgoingBitmap =
                        NativeEngine.rawPreview(
                            engine, args.getString("path"), args.getInt("edge"));
                    result.putParcelable("bitmap", outgoingBitmap);
                    break;
                  case RENDER:
                    if (args.getBoolean("analyze")) {
                      int[] analysis = new int[PreviewAnalysis.DATA_LENGTH];
                      boolean returnBitmap = !args.getBoolean("analysis_only");
                      Bitmap preview =
                          NativeEngine.renderAnalyzed(
                              engine,
                              args.getString("params"),
                              args.getString("edits"),
                              analysis,
                              returnBitmap);
                      if (returnBitmap) {
                        outgoingBitmap = preview;
                        result.putParcelable("bitmap", preview);
                      }
                      result.putIntArray("analysis", analysis);
                    } else {
                      outgoingBitmap =
                          resizeForTransfer(
                              NativeEngine.renderEdited(
                                  engine,
                                  args.getString("params"),
                                  args.getString("edits"),
                                  args.getBoolean("full"),
                                  args.getBoolean("cache_preview")),
                              args.getInt("post_edge", 0));
                      result.putParcelable("bitmap", outgoingBitmap);
                    }
                    break;
                  case EXPORT:
                    result.putString(
                        "text",
                        NativeEngine.exportImage(
                            engine,
                            args.getString("params"),
                            args.getString("edits"),
                            args.getString("path"),
                            args.getString("format")));
                    break;
                  case CLOSE_IMAGE:
                    NativeEngine.closeImage(engine);
                    clearRasterPreview();
                    break;
                  case EDIT_BITMAP:
                    {
                      Bitmap incoming = args.getParcelable("bitmap");
                      try {
                        outgoingBitmap =
                            NativeEngine.editBitmap(incoming, args.getString("edits"));
                        result.putParcelable("bitmap", outgoingBitmap);
                      } finally {
                        Bitmaps.release(incoming);
                      }
                    }
                    break;
                  case INSPECT_RAW:
                    result.putString("text", NativeEngine.inspectRaw(args.getString("path")));
                    break;
                  case EXPORT_FD:
                    try (ParcelFileDescriptor pfd = args.getParcelable("pfd")) {
                      if (pfd == null) throw new IllegalArgumentException("Missing output FD");
                      result.putString(
                          "text",
                          NativeEngine.exportImageFd(
                              engine,
                              args.getString("params"),
                              args.getString("edits"),
                              pfd.getFd(),
                              args.getString("format")));
                    }
                    break;
                  default:
                    throw new IllegalArgumentException("Unknown renderer command");
                }
              }
            reply.writeNoException();
            reply.writeBundle(result);
          } catch (Throwable ex) {
            reply.writeException(
                new IllegalStateException(
                    ex.getMessage() == null ? ex.toString() : ex.getMessage()));
          } finally {
            if (outgoingBitmap != null) Bitmaps.release(outgoingBitmap);
            if (outgoingBitmaps != null) {
              for (Bitmap b : outgoingBitmaps) Bitmaps.release(b);
            }
          }
          return true;
        }
      };

  public IBinder onBind(Intent intent) {
    return binder;
  }

  private void clearRasterPreview() {
    Bitmaps.release(rasterPreview);
    rasterPreview = null;
    rasterPreviewKey = null;
  }

  private void openRasterFile(String path, String params, int targetLongEdge)
      throws java.io.IOException {
    File source = new File(path);
    String cacheKey =
        targetLongEdge > 0 && targetLongEdge <= 1024
            ? source.getAbsolutePath()
                + ":"
                + source.length()
                + ":"
                + source.lastModified()
                + ":"
                + targetLongEdge
            : null;
    if (cacheKey == null) clearRasterPreview();
    Bitmap bitmap = null;
    if (cacheKey != null
        && cacheKey.equals(rasterPreviewKey)
        && rasterPreview != null
        && !rasterPreview.isRecycled()) bitmap = rasterPreview;
    if (bitmap == null) {
      bitmap = decodeRasterPreview(source, targetLongEdge);
      if (cacheKey != null) {
        Bitmaps.release(rasterPreview);
        rasterPreview = bitmap;
        rasterPreviewKey = cacheKey;
      }
    }
    try {
      NativeEngine.open(engine, bitmap, params);
    } finally {
      if (cacheKey == null) Bitmaps.release(bitmap);
    }
  }

  private void openThumbRasterFile(String path, String params, int targetLongEdge)
      throws java.io.IOException {
    Bitmap bitmap = decodeRasterPreview(new File(path), targetLongEdge);
    try {
      NativeEngine.openThumb(engine, bitmap, params);
    } finally {
      Bitmaps.release(bitmap);
    }
  }

  private Bitmap decodeRasterPreview(File source, int targetLongEdge) throws java.io.IOException {
    return RasterDecoder.decode(source, targetLongEdge).bitmap;
  }

  private Bitmap resizeForTransfer(Bitmap bitmap, int targetLongEdge) {
    if (bitmap == null || targetLongEdge <= 0) return bitmap;
    int width = bitmap.getWidth();
    int height = bitmap.getHeight();
    int longEdge = Math.max(width, height);
    if (longEdge <= targetLongEdge) return bitmap;
    float scale = targetLongEdge / (float) longEdge;
    Bitmap scaled =
        Bitmap.createScaledBitmap(
            bitmap,
            Math.max(1, Math.round(width * scale)),
            Math.max(1, Math.round(height * scale)),
            true);
    if (scaled != bitmap) Bitmaps.release(bitmap);
    return scaled;
  }

  // No blocking native cleanup on the service's UI thread. The process owns all these resources.
  public void onDestroy() {
    super.onDestroy();
    Process.killProcess(Process.myPid());
  }
}
