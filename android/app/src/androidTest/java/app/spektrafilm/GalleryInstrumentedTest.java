// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.Manifest;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.test.ActivityInstrumentationTestCase2;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;

/** Permission boundaries and actual grid-to-photo identity, independently of renderer speed. */
public final class GalleryInstrumentedTest extends ActivityInstrumentationTestCase2<MainActivity> {
  public GalleryInstrumentedTest() {
    super(MainActivity.class);
  }

  private Context accessContext(boolean all, boolean partial) {
    return new ContextWrapper(getInstrumentation().getTargetContext()) {
      public int checkSelfPermission(String permission) {
        if (all
            && (permission.equals(Manifest.permission.READ_MEDIA_IMAGES)
                || permission.equals(Manifest.permission.READ_EXTERNAL_STORAGE)))
          return PackageManager.PERMISSION_GRANTED;
        if (partial && permission.equals("android.permission.READ_MEDIA_VISUAL_USER_SELECTED"))
          return PackageManager.PERMISSION_GRANTED;
        return PackageManager.PERMISSION_DENIED;
      }

      public ContentResolver getContentResolver() {
        throw new AssertionError("Must not query photos before permission");
      }
    };
  }

  public void testDeniedPermissionDoesNotQueryMedia() {
    Context denied = accessContext(false, false);
    assertEquals(GalleryPhotos.Access.NONE, GalleryPhotos.access(denied));
    assertTrue(GalleryPhotos.query(denied, new android.os.CancellationSignal()).isEmpty());
  }

  public void testFullAndPartialPhotoPermissionsStayDistinct() throws Exception {
    assertEquals(GalleryPhotos.Access.FULL, GalleryPhotos.access(accessContext(true, false)));
    assertEquals(
        Build.VERSION.SDK_INT >= 34 ? GalleryPhotos.Access.PARTIAL : GalleryPhotos.Access.NONE,
        GalleryPhotos.access(accessContext(false, true)));
    Context context = getInstrumentation().getTargetContext();
    String[] requested =
        context
            .getPackageManager()
            .getPackageInfo(context.getPackageName(), PackageManager.GET_PERMISSIONS)
            .requestedPermissions;
    assertFalse(Arrays.asList(requested).contains(Manifest.permission.READ_MEDIA_VIDEO));
    assertFalse(Arrays.asList(requested).contains(Manifest.permission.CAMERA));
  }

  private View find(View view, String label) {
    if (view instanceof TextView && label.contentEquals(((TextView) view).getText())) return view;
    if (view instanceof ViewGroup)
      for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
        View found = find(((ViewGroup) view).getChildAt(i), label);
        if (found != null) return found;
      }
    return null;
  }

  private GridView grid(View view) {
    if (view instanceof GridView) return (GridView) view;
    if (view instanceof ViewGroup)
      for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
        GridView found = grid(((ViewGroup) view).getChildAt(i));
        if (found != null) return found;
      }
    return null;
  }

  private ListView list(View view) {
    if (view instanceof ListView) return (ListView) view;
    if (view instanceof ViewGroup)
      for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
        ListView found = list(((ViewGroup) view).getChildAt(i));
        if (found != null) return found;
      }
    return null;
  }

  private View findByDescription(View view, String description) {
    CharSequence current = view.getContentDescription();
    if (current != null && description.contentEquals(current)) return view;
    if (view instanceof ViewGroup)
      for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
        View found = findByDescription(((ViewGroup) view).getChildAt(i), description);
        if (found != null) return found;
      }
    return null;
  }

  public void testThreeColumnGridKeepsExactPhotoIdentityAndConfirmsSelection() throws Exception {
    MainActivity activity = getActivity();
    List<GalleryPhotos.Photo> photos = new ArrayList<>();
    for (int i = 0; i < 3; i++)
      photos.add(
          GalleryPhotos.Photo.imported(
              "unique-frame-" + i,
              "image-" + i + ".jpg",
              new File(activity.getCacheDir(), "demo.jpg")));
    GallerySheet[] sheet = new GallerySheet[1];
    String[] selected = new String[1];
    getInstrumentation()
        .runOnMainSync(
            () -> {
              sheet[0] =
                  new GallerySheet(
                      activity,
                      0,
                      new GallerySheet.Listener() {
                        public void importPhotos(List<GalleryPhotos.Photo> chosen) {
                          selected[0] = chosen.get(0).frameId;
                        }

                        public void permission() {
                          fail(
                              "Permission must only follow a user action in this direct sheet"
                                  + " test");
                        }
                      });
              sheet[0].show();
              sheet[0].setPhotosForTest(photos);
            });
    try {
      getInstrumentation().waitForIdleSync();
      GridView grid = grid(sheet[0].getWindow().getDecorView());
      assertNotNull(grid);
      assertEquals(3, grid.getNumColumns());
      assertEquals(3, grid.getAdapter().getCount());
      for (String action : new String[] {"取消", "确认导入"}) {
        TextView button = (TextView) find(sheet[0].getWindow().getDecorView(), action);
        assertNotNull(action, button);
        assertEquals(AppStyle.dp(activity, AppStyle.TOUCH_PRIMARY), button.getHeight());
        assertTrue(action + " has room for its text and vertical padding",
            button.getHeight() >= button.getLayout().getHeight()
                + button.getPaddingTop() + button.getPaddingBottom());
      }
      for (int i = 0; i < 3; i++) {
        View tile = grid.getChildAt(i);
        assertNotNull(tile);
        assertEquals(tile.getWidth(), tile.getHeight());
        assertEquals(
            "unique-frame-" + i, ((GalleryPhotos.Photo) grid.getAdapter().getItem(i)).frameId);
      }
      getInstrumentation()
          .runOnMainSync(
              () -> grid.performItemClick(grid.getChildAt(1), 1, grid.getAdapter().getItemId(1)));
      getInstrumentation().waitForIdleSync();
      FrameLayout selectedTile = (FrameLayout) grid.getChildAt(1);
      View badge = find(selectedTile, "1");
      assertNotNull("Order badge 1 is visible", badge);
      assertEquals(View.VISIBLE, badge.getVisibility());
      assertTrue(badge.getWidth() >= AppStyle.dp(activity, 20));
      assertTrue(badge.getHeight() >= AppStyle.dp(activity, 20));
      assertTrue("The photo keeps the full selection target", selectedTile.getWidth() > badge.getWidth());
      assertTrue(sheet[0].isShowing());
      getInstrumentation()
          .runOnMainSync(
              () ->
                  findPrefix(
                          sheet[0].getWindow().getDecorView(), "确认导入")
                      .performClick());
      assertEquals("unique-frame-1", selected[0]);
      long dismissDeadline = System.currentTimeMillis() + 1500L;
      while (sheet[0].isShowing() && System.currentTimeMillis() < dismissDeadline) {
        Thread.sleep(40);
        getInstrumentation().waitForIdleSync();
      }
      assertFalse(sheet[0].isShowing());
    } finally {
      getInstrumentation().runOnMainSync(() -> sheet[0].dismiss());
    }
  }

  private View findPrefix(View view, String prefix) {
    if (view instanceof TextView
        && ((TextView) view).getText().toString().startsWith(prefix)) return view;
    if (view instanceof ViewGroup)
      for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
        View found = findPrefix(((ViewGroup) view).getChildAt(i), prefix);
        if (found != null) return found;
      }
    return null;
  }

  public void testSelectionStopsAtNinetyNineWithoutDiscardingPreviousChoices() throws Exception {
    assertEquals(99, MainActivity.MAX_BATCH_IMPORT);
    MainActivity activity = getActivity();
    int limit = MainActivity.MAX_BATCH_IMPORT;
    List<GalleryPhotos.Photo> photos = new ArrayList<>();
    for (int i = 0; i < limit + 1; i++)
      photos.add(
          GalleryPhotos.Photo.imported(
              "limited-frame-" + i,
              "limited-" + i + ".jpg",
              new File(activity.getCacheDir(), "demo.jpg")));
    GallerySheet[] sheet = new GallerySheet[1];
    getInstrumentation()
        .runOnMainSync(
            () -> {
              sheet[0] =
                  new GallerySheet(
                      activity,
                      limit,
                      new GallerySheet.Listener() {
                        public void importPhotos(List<GalleryPhotos.Photo> chosen) {}

                        public void permission() {}
                      });
              sheet[0].show();
              sheet[0].setPhotosForTest(photos);
            });
    try {
      getInstrumentation().waitForIdleSync();
      GridView grid = grid(sheet[0].getWindow().getDecorView());
      assertNotNull(grid);
      getInstrumentation()
          .runOnMainSync(
              () -> {
                for (int i = 0; i < limit + 1; i++)
                  grid.performItemClick(null, i, grid.getAdapter().getItemId(i));
              });
      getInstrumentation().waitForIdleSync();
      View selectedLimit =
          find(sheet[0].getWindow().getDecorView(), "已选 " + limit + " 张");
      assertNotNull(selectedLimit);
      View feedback = sheet[0].getWindow().getDecorView().findViewWithTag(AppNotice.TAG);
      assertTrue("Selection-limit feedback is text in the gallery's own window", feedback instanceof TextView);
      assertEquals("最多选择 " + limit + " 张照片", ((TextView) feedback).getText().toString());
      for (android.graphics.drawable.Drawable icon : ((TextView) feedback).getCompoundDrawablesRelative())
        assertFalse(
            "Selection-limit feedback contains no bitmap app icon",
            icon instanceof android.graphics.drawable.BitmapDrawable);
      TextView confirm =
          (TextView) findPrefix(sheet[0].getWindow().getDecorView(), "确认导入");
      assertNotNull(confirm);
      assertTrue(confirm.isEnabled());
      assertEquals("确认导入 · " + limit + " 张", confirm.getText().toString());

      // At the limit the newest tap is rejected before the existing 99 are preserved.
      getInstrumentation()
          .runOnMainSync(
              () -> grid.performItemClick(null, 0, grid.getAdapter().getItemId(0)));
      assertNotNull(find(sheet[0].getWindow().getDecorView(), "已选 " + (limit - 1) + " 张"));
      getInstrumentation()
          .runOnMainSync(
              () -> {
                grid.performItemClick(null, limit, grid.getAdapter().getItemId(limit));
                grid.setSelection(limit);
              });
      getInstrumentation().waitForIdleSync();
      assertNotNull(find(sheet[0].getWindow().getDecorView(), "已选 " + limit + " 张"));
      View badge = find(sheet[0].getWindow().getDecorView(), String.valueOf(limit));
      assertTrue("Order badge 99 is rendered visibly", badge instanceof TextView);
      TextView badgeText = (TextView) badge;
      assertEquals(1, badgeText.getLineCount());
      assertTrue(
          "Order badge 99 must not clip horizontally",
          badgeText.getWidth() - badgeText.getPaddingLeft() - badgeText.getPaddingRight()
              >= Math.floor(badgeText.getPaint().measureText(String.valueOf(limit))));
    } finally {
      getInstrumentation().runOnMainSync(() -> sheet[0].dismiss());
    }
  }

  public void testAlbumPickerExpandsInsideTheSameGallerySheet() throws Exception {
    MainActivity activity = getActivity();
    List<GalleryPhotos.Photo> photos = new ArrayList<>();
    photos.add(
        GalleryPhotos.Photo.imported(
            "album-frame", "album.jpg", new File(activity.getCacheDir(), "demo.jpg")));
    GallerySheet[] sheet = new GallerySheet[1];
    getInstrumentation()
        .runOnMainSync(
            () -> {
              sheet[0] =
                  new GallerySheet(
                      activity,
                      0,
                      new GallerySheet.Listener() {
                        public void importPhotos(List<GalleryPhotos.Photo> chosen) {}

                        public void permission() {}
                      });
              sheet[0].show();
              sheet[0].setPhotosForTest(photos);
            });
    try {
      getInstrumentation().waitForIdleSync();
      View selector =
          findByDescription(
              sheet[0].getWindow().getDecorView(), "从相册选择");
      assertNotNull(selector);
      getInstrumentation().runOnMainSync(selector::performClick);
      getInstrumentation().waitForIdleSync();
      ListView albums = list(sheet[0].getWindow().getDecorView());
      assertNotNull(albums);
      assertTrue(albums.isShown());
      assertEquals(2, albums.getAdapter().getCount());
      GridView gridView = grid(sheet[0].getWindow().getDecorView());
      assertNotNull(gridView);
      View photosPanel = (View) gridView.getParent();
      View empty = gridView.getEmptyView();
      assertSame(photosPanel, empty.getParent());
      assertEquals("相册列表直接切换网格区域", View.GONE, photosPanel.getVisibility());
      View panel = (View) albums.getParent();
      assertEquals(AppStyle.SURFACE, ((ColorDrawable) panel.getBackground()).getColor());
      assertEquals(1f, panel.getAlpha(), 0f);
      assertEquals(0f, panel.getElevation(), 0f);
      FrameLayout.LayoutParams panelParams = (FrameLayout.LayoutParams) panel.getLayoutParams();
      assertEquals(0, panelParams.leftMargin);
      assertEquals(0, panelParams.rightMargin);
      assertEquals(0, panelParams.topMargin);
      getInstrumentation().runOnMainSync(
          () -> {
            // Drive the same filter and adapter notification used by a metadata refresh.
            sheet[0].setPhotosForTest(Collections.emptyList());
            assertFalse(empty.isShown());
            sheet[0].setPhotosForTest(photos);
            assertFalse(gridView.isShown());
            assertTrue(albums.isShown());
          });
      getInstrumentation().waitForIdleSync();
      getInstrumentation()
          .runOnMainSync(
              () ->
                  albums.performItemClick(
                      albums.getChildAt(1), 1, albums.getAdapter().getItemId(1)));
      getInstrumentation().waitForIdleSync();
      assertFalse(albums.isShown());
      assertTrue(gridView.isShown());
    } finally {
      getInstrumentation().runOnMainSync(() -> sheet[0].dismiss());
    }
  }

  public void testBatchImportAcceptsNinetyNineAndTruncatesOverLimit() throws Exception {
    MainActivity activity = getActivity();
    File dir = new File(activity.getCacheDir(), "batch-import-99-qa");
    if (!dir.exists()) assertTrue(dir.mkdirs());
    File sample = new File(dir, "sample.jpg");
    android.graphics.Bitmap bmp =
        android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888);
    bmp.eraseColor(0xff4a6fa5);
    try (java.io.FileOutputStream out = new java.io.FileOutputStream(sample)) {
      assertTrue(bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out));
    } finally {
      bmp.recycle();
    }

    int limit = MainActivity.MAX_BATCH_IMPORT;
    assertEquals(99, limit);
    List<GalleryPhotos.Photo> hundred = new ArrayList<>();
    android.net.Uri sampleUri = android.net.Uri.fromFile(sample);
    for (int i = 0; i < limit + 1; i++) {
      hundred.add(
          new GalleryPhotos.Photo(
              sampleUri, null, "batch99_" + i + ".jpg", "qa", "QA", null));
    }

    java.lang.reflect.Field libraryField = MainActivity.class.getDeclaredField("library");
    libraryField.setAccessible(true);
    java.lang.reflect.Field runningField =
        MainActivity.class.getDeclaredField("batchImportRunning");
    runningField.setAccessible(true);
    java.lang.reflect.Method importBatch =
        MainActivity.class.getDeclaredMethod("importPhotosBatch", List.class);
    importBatch.setAccessible(true);

    @SuppressWarnings("unchecked")
    List<Object> library = (List<Object>) libraryField.get(activity);
    int beforeCount = library.size();
    Set<Object> beforeItems = new java.util.HashSet<>(library);
    String[] overflowNotice = {null};
    try {
      getInstrumentation()
          .runOnMainSync(
              () -> {
                try {
                  importBatch.invoke(activity, hundred);
                  View notice = activity.getWindow().getDecorView().findViewWithTag(AppNotice.TAG);
                  if (notice instanceof TextView tv) overflowNotice[0] = tv.getText().toString();
                } catch (Exception e) {
                  throw new RuntimeException(e);
                }
              });
      assertEquals(
          "每次最多导入 " + limit + " 张，已选取前 " + limit + " 张", overflowNotice[0]);

      long deadline = System.currentTimeMillis() + 60_000L;
      while (System.currentTimeMillis() < deadline) {
        boolean running = (Boolean) runningField.get(activity);
        if (!running && library.size() >= beforeCount + limit) break;
        Thread.sleep(100);
      }
      getInstrumentation().waitForIdleSync();
      assertFalse("Batch import finished", (Boolean) runningField.get(activity));
      assertEquals(
          "Exact 99 photos imported from 100-item request", beforeCount + limit, library.size());
      int keepAwake = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
      assertEquals(
          "FLAG_KEEP_SCREEN_ON cleared after batch import",
          0,
          activity.getWindow().getAttributes().flags & keepAwake);
    } finally {
      // Remove only the QA frames created by this test and persist the clean library.
      getInstrumentation()
          .runOnMainSync(
              () -> {
                try {
                  List<Object> added = new ArrayList<>();
                  for (Object item : library) {
                    if (!beforeItems.contains(item)) added.add(item);
                  }
                  library.removeAll(added);
                  java.lang.reflect.Method writeLib =
                      MainActivity.class.getDeclaredMethod("writeLibrary");
                  writeLib.setAccessible(true);
                  writeLib.invoke(activity);
                  java.lang.reflect.Field idField = null;
                  java.lang.reflect.Field pathField = null;
                  for (Object item : added) {
                    if (idField == null) {
                      idField = item.getClass().getDeclaredField("id");
                      idField.setAccessible(true);
                      pathField = item.getClass().getDeclaredField("path");
                      pathField.setAccessible(true);
                    }
                    new File((String) pathField.get(item)).delete();
                    new File(new File(activity.getFilesDir(), "thumbnails"), idField.get(item) + ".jpg")
                        .delete();
                  }
                } catch (Exception ignored) {
                }
              });
      sample.delete();
      dir.delete();
    }
  }
}
