// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.*;

/** Same native spectral pipeline, with a bundled CPU Vulkan implementation for compatibility. */
final class SpectralRenderer implements AutoCloseable {
  private final Context context;
  private final Object fallbackLock = new Object();
  private volatile RendererConnection connection;
  private volatile boolean closed;
  private volatile String backend = "", capabilities = "", fallbackReason = "";
  private String resourceRoot;
  private static final class OpenState {
    final int code;
    final Bundle args;

    OpenState(int code, Bundle args) {
      this.code = code;
      this.args = args;
    }
  }

  private volatile OpenState lastOpenState;
  private volatile OpenState lastThumbOpenState;
  private volatile boolean mainNeedsReplay, thumbNeedsReplay;
  private long testGpuStorageLimit;

  SpectralRenderer(Context c) {
    context = c.getApplicationContext();
  }

  static String preferredBackend(String preference) {
    return "cpu".equals(preference) ? "cpu" : "gpu";
  }

  String start(String resources, String preference) {
    return start(resources, preference, 15000, 0);
  }

  String start(String resources, String preference, long gpuBudgetMs, long testGpuDelayMs) {
    return start(resources, preference, gpuBudgetMs, testGpuDelayMs, 0);
  }

  String start(
      String resources,
      String preference,
      long gpuBudgetMs,
      long testGpuDelayMs,
      long storageLimit) {
    if (closed) throw new IllegalStateException("Renderer disposed");
    testGpuStorageLimit = storageLimit;
    resourceRoot = resources;
    boolean cpu = preferredBackend(preference).equals("cpu");
    try {
      capabilities =
          createSession(
              resources, cpu ? "cpu" : "gpu", cpu ? 90000 : gpuBudgetMs, cpu ? 0 : testGpuDelayMs);
    } catch (RuntimeException ex) {
      RendererConnection failed = connection;
      if (failed != null) failed.close();
      if (cpu || closed) throw ex;
      fallbackReason = ex.getMessage() == null ? ex.toString() : ex.getMessage();
      capabilities = createSession(resources, "cpu", 90000, 0);
    }
    if (closed) throw new IllegalStateException("Renderer disposed");
    return capabilities;
  }

  private String createSession(String resources, String mode, long budget, long delay) {
    for (int attempt = 0; attempt < 2; attempt++) {
      RendererConnection next = replaceConnection(mode);
      try {
        return next.create(resources, budget, delay, mode.equals("gpu") ? testGpuStorageLimit : 0);
      } catch (IllegalStateException ex) {
        boolean retry = ex instanceof RendererConnection.StaleSessionException;
        for (Throwable cause = ex; cause != null; cause = cause.getCause())
          if (cause instanceof DeadObjectException) retry = true;
        next.close();
        // A bind can still receive a retiring service's binder during rapid Activity recreation.
        // Retry only that dead/stale startup session; shader errors and timeouts retain their
        // policy.
        if (attempt != 0 || closed || !retry) throw ex;
      }
    }
    throw new IllegalStateException("无法建立新的显影会话");
  }

  private synchronized RendererConnection replaceConnection(String mode) {
    if (closed) throw new IllegalStateException("Renderer disposed");
    if (connection != null) connection.close();
    backend = mode;
    return connection = new RendererConnection(context, mode);
  }

  String backend() {
    return backend;
  }

  boolean isAlive() {
    return connection != null && connection.isAlive();
  }

  String fallbackReason() {
    return fallbackReason;
  }

  int processId() {
    return connection == null ? 0 : connection.processId();
  }

  String capabilities() {
    return capabilities;
  }

  private void replayState(RendererConnection conn, OpenState state, Throwable cause) {
    if (state == null || state.args == null) {
      throw new IllegalStateException("照片需要重新打开", cause);
    }
    Bitmap bitmap = state.args.getParcelable("bitmap");
    if (bitmap != null && bitmap.isRecycled()) {
      throw new IllegalStateException("照片预览已切换，请重试", cause);
    }
    conn.request(state.code, state.args, 120000);
  }

  private Bundle request(int op, Bundle args, long deadline) {
    RendererConnection active = connection;
    if (active == null) throw new IllegalStateException("显影引擎尚未初始化");
    boolean isMainOp =
        op == RendererService.RENDER
            || op == RendererService.EXPORT
            || op == RendererService.EXPORT_FD;
    boolean isThumbOp = op == RendererService.RENDER_THUMB_BATCH;
    if ((isMainOp && mainNeedsReplay) || (isThumbOp && thumbNeedsReplay)) {
      synchronized (fallbackLock) {
        active = connection;
        if (active == null) throw new IllegalStateException("显影引擎尚未初始化");
        if (isMainOp && mainNeedsReplay) {
          replayState(active, lastOpenState, null);
          mainNeedsReplay = false;
        } else if (isThumbOp && thumbNeedsReplay) {
          replayState(active, lastThumbOpenState, null);
          thumbNeedsReplay = false;
        }
      }
    }
    try {
      return active.request(op, args, deadline);
    } catch (IllegalStateException ex) {
      String message = String.valueOf(ex.getMessage()).toLowerCase(java.util.Locale.ROOT);
      boolean graphicsFailure =
          !active.isAlive()
              || message.contains("vulkan")
              || message.contains("vkresult")
              || message.contains("maxstoragebufferrange")
              || message.contains("device_lost")
              || message.contains("响应超时")
              || message.contains("out of device memory")
              || message.contains("no legal band boundary");
      boolean operation =
          op == RendererService.RENDER
              || op == RendererService.EXPORT
              || op == RendererService.EXPORT_FD
              || op == RendererService.OPEN
              || op == RendererService.OPEN_RAW
              || op == RendererService.OPEN_FILE
              || op == RendererService.OPEN_THUMB
              || op == RendererService.OPEN_THUMB_RAW
              || op == RendererService.OPEN_THUMB_FILE
              || op == RendererService.RENDER_THUMB_BATCH
              || op == RendererService.RAW_PREVIEW
              || op == RendererService.EDIT_BITMAP
              || op == RendererService.INSPECT_RAW;
      if (closed || !graphicsFailure || !operation) throw ex;
      RendererConnection retryConnection;
      synchronized (fallbackLock) {
        if (closed) throw ex;
        if (connection == active && backend.equals("gpu")) {
          fallbackReason = String.valueOf(ex.getMessage());
          active.close();
          capabilities = createSession(resourceRoot, "cpu", 90000, 0);
          mainNeedsReplay = lastOpenState != null;
          thumbNeedsReplay = lastThumbOpenState != null;
        } else if (connection == active && backend.equals("cpu") && !active.isAlive()) {
          fallbackReason = String.valueOf(ex.getMessage());
          active.close();
          capabilities = createSession(resourceRoot, "cpu", 90000, 0);
          mainNeedsReplay = lastOpenState != null;
          thumbNeedsReplay = lastThumbOpenState != null;
        } else if (connection == active || !backend.equals("cpu") || connection == null) {
          throw ex;
        }
        retryConnection = connection;
        if (isMainOp) {
          replayState(retryConnection, lastOpenState, ex);
          mainNeedsReplay = false;
        } else if (isThumbOp) {
          replayState(retryConnection, lastThumbOpenState, ex);
          thumbNeedsReplay = false;
        }
      }
      return retryConnection.request(op, args, deadline);
    }
  }

  // Worker-confined. Every gallery or preview open invalidates the retained full-size source.
  private volatile String openedExportSessionKey;

  boolean hasExportSession() {
    return openedExportSessionKey != null;
  }

  boolean openExport(String path, boolean raw, String params, int edge, String key) {
    if (key.equals(openedExportSessionKey) && isAlive()) return true;
    closeImage();
    if (raw) openRaw(path, params, edge);
    else openFile(path, params, edge);
    openedExportSessionKey = key;
    return false;
  }

  void releaseExport() {
    if (openedExportSessionKey != null) closeImage();
  }

  private void openSession(int code, Bundle args, long deadline) {
    openedExportSessionKey = null;
    // Recovery must replay the last successful open, never a rejected photo or recipe.
    request(code, args, deadline);
    lastOpenState = new OpenState(code, args);
    mainNeedsReplay = false;
  }

  private void openThumbSession(int code, Bundle args, long deadline) {
    request(code, args, deadline);
    lastThumbOpenState = new OpenState(code, args);
    thumbNeedsReplay = false;
  }

  void open(Bitmap bitmap, String params) {
    Bundle a = new Bundle();
    a.putParcelable("bitmap", bitmap);
    a.putString("params", params);
    openSession(RendererService.OPEN, a, 60000);
  }

  void openFile(String path, String params) {
    openFile(path, params, 0);
  }

  /**
   * A bounded decode is used by the gallery. A value of zero preserves full-resolution decoding
   * for export and recovery paths.
   */
  void openFile(String path, String params, int targetLongEdge) {
    Bundle a = new Bundle();
    a.putString("path", path);
    a.putString("params", params);
    if (targetLongEdge > 0) a.putInt("edge", targetLongEdge);
    openSession(RendererService.OPEN_FILE, a, 120000);
  }

  void openRaw(String path, String params, int edge) {
    Bundle a = new Bundle();
    a.putString("path", path);
    a.putString("params", params);
    a.putInt("edge", edge);
    openSession(RendererService.OPEN_RAW, a, 120000);
  }

  void openThumb(Bitmap bitmap, String params) {
    Bundle a = new Bundle();
    a.putParcelable("bitmap", bitmap);
    a.putString("params", params);
    openThumbSession(RendererService.OPEN_THUMB, a, 60000);
  }

  void openThumbFile(String path, String params, int targetLongEdge) {
    Bundle a = new Bundle();
    a.putString("path", path);
    a.putString("params", params);
    if (targetLongEdge > 0) a.putInt("edge", targetLongEdge);
    openThumbSession(RendererService.OPEN_THUMB_FILE, a, 120000);
  }

  void openThumbRaw(String path, String params, int edge) {
    Bundle a = new Bundle();
    a.putString("path", path);
    a.putString("params", params);
    a.putInt("edge", edge);
    openThumbSession(RendererService.OPEN_THUMB_RAW, a, 120000);
  }

  java.util.ArrayList<Bitmap> renderThumbBatch(
      String[] params, String[] edits, int postLongEdge, boolean warmUpFirst) {
    Bundle a = new Bundle();
    a.putStringArray("params_array", params);
    a.putStringArray("edits_array", edits);
    if (postLongEdge > 0) a.putInt("post_edge", postLongEdge);
    if (warmUpFirst) a.putBoolean("warm_up", true);
    long deadline = Math.max(60000L, 30000L * (params == null ? 1 : Math.max(1, params.length)));
    Bundle res = request(RendererService.RENDER_THUMB_BATCH, a, deadline);
    java.util.ArrayList<Bitmap> bitmaps = res.getParcelableArrayList("bitmaps");
    return bitmaps == null ? new java.util.ArrayList<>() : bitmaps;
  }

  Bitmap rawPreview(String path, int edge) {
    Bundle a = new Bundle();
    a.putString("path", path);
    a.putInt("edge", edge);
    return request(RendererService.RAW_PREVIEW, a, 120000).getParcelable("bitmap");
  }

  Bitmap render(String params, String edits, boolean full) {
    return render(params, edits, full, 0);
  }

  /** Optionally reduce the returned bitmap after the engine's required render resolution. */
  Bitmap render(String params, String edits, boolean full, int postLongEdge) {
    return render(params, edits, full, postLongEdge, false);
  }

  /** Keeps the bounded spectral result so a later histogram pass can skip the exposure step. */
  Bitmap renderPreview(String params, String edits) {
    return render(params, edits, false, 0, true);
  }

  private Bitmap render(
      String params, String edits, boolean full, int postLongEdge, boolean cachePreview) {
    Bundle a = new Bundle();
    a.putString("params", params);
    a.putString("edits", edits);
    a.putBoolean("full", full);
    a.putBoolean("cache_preview", cachePreview);
    if (postLongEdge > 0) a.putInt("post_edge", postLongEdge);
    return request(RendererService.RENDER, a, full ? 180000 : 60000).getParcelable("bitmap");
  }

  PreviewAnalysis renderAnalyzed(String params, String edits) {
    return renderAnalyzed(params, edits, false);
  }

  /** Reuses the cached developed base and returns only the histogram bins. */
  PreviewAnalysis analyzePreview(String params, String edits) {
    return renderAnalyzed(params, edits, true);
  }

  private PreviewAnalysis renderAnalyzed(String params, String edits, boolean analysisOnly) {
    Bundle args = new Bundle();
    args.putString("params", params);
    args.putString("edits", edits);
    args.putBoolean("analyze", true);
    args.putBoolean("analysis_only", analysisOnly);
    Bundle result = request(RendererService.RENDER, args, 60000);
    return new PreviewAnalysis(result.getParcelable("bitmap"), result.getIntArray("analysis"));
  }

  /**
   * Secondary CPU edits belong to the private renderer process too. Keeping this JNI call in the
   * editor process would let a device-specific native failure terminate the Activity.
   */
  Bitmap editBitmap(Bitmap bitmap, String edits) {
    Bundle a = new Bundle();
    a.putParcelable("bitmap", bitmap);
    a.putString("edits", edits);
    return request(RendererService.EDIT_BITMAP, a, 60000).getParcelable("bitmap");
  }

  String inspectRaw(String path) {
    Bundle a = new Bundle();
    a.putString("path", path);
    return request(RendererService.INSPECT_RAW, a, 30000).getString("text");
  }

  String exportImage(String params, String edits, String path, String format) {
    lastThumbOpenState = null;
    thumbNeedsReplay = false;
    Bundle a = new Bundle();
    a.putString("params", params);
    a.putString("edits", edits);
    a.putString("path", path);
    a.putString("format", format);
    return request(RendererService.EXPORT, a, 240000).getString("text");
  }

  String exportImageFd(String params, String edits, ParcelFileDescriptor pfd, String format) {
    lastThumbOpenState = null;
    thumbNeedsReplay = false;
    Bundle a = new Bundle();
    a.putString("params", params);
    a.putString("edits", edits);
    a.putParcelable("pfd", pfd);
    a.putString("format", format);
    return request(RendererService.EXPORT_FD, a, 240000).getString("text");
  }

  /**
   * Runs at the end of an export, where the engine may still be draining the last frame. A short
   * deadline there used to kill a healthy process; queueing behind the engine is the correct
   * behaviour, so this call never ends the process and never fails the export.
   */
  void closeImage() {
    openedExportSessionKey = null;
    try {
      RendererConnection c = connection;
      if (c != null) c.request(RendererService.CLOSE_IMAGE, new Bundle(), 15000, false);
    } catch (IllegalStateException ex) {
      android.util.Log.w("SpektraLensRenderer", "closeImage deferred", ex);
    } finally {
      lastOpenState = null;
      lastThumbOpenState = null;
      mainNeedsReplay = false;
      thumbNeedsReplay = false;
    }
  }

  public synchronized void close() {
    closed = true;
    lastOpenState = null;
    lastThumbOpenState = null;
    mainNeedsReplay = false;
    thumbNeedsReplay = false;
    if (connection != null) connection.close();
  }
}
