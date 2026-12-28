// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.test.ActivityInstrumentationTestCase2;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import java.util.Arrays;
import java.util.Collections;

/** Exercise the real modal without altering the installed app's gallery. */
public final class BatchExportInstrumentedTest extends ActivityInstrumentationTestCase2<MainActivity>
    implements BatchExportSheet.Listener {
  private BatchExportSheet sheet;
  private int starts, stops, selectedQuality;
  private boolean saved;

  public BatchExportInstrumentedTest() {
    super(MainActivity.class);
  }

  private void main(Runnable action) {
    getInstrumentation().runOnMainSync(action);
    getInstrumentation().waitForIdleSync();
  }

  private View view(String suffix) {
    View child = sheet.getWindow().getDecorView().findViewWithTag("batch_export." + suffix);
    assertNotNull(suffix, child);
    return child;
  }

  private String label(String suffix) {
    return ((TextView) view(suffix)).getText().toString();
  }

  private void open(long space) {
    MainActivity activity = getActivity();
    main(() -> {
      sheet = new BatchExportSheet(activity, 2, 1, space, this);
      sheet.show();
    });
  }

  @Override
  public void onStartBatch(int quality) {
    starts++;
    selectedQuality = quality;
    sheet.enterRunning(starts == 1 ? 2 : 1);
  }

  @Override
  public void onRequestStop() {
    stops++;
  }

  @Override
  public void onFinishedDismiss(boolean completedAnyExport) {
    saved = completedAnyExport;
  }

  @Override
  protected void tearDown() throws Exception {
    if (sheet != null) main(sheet::forceDismissOnDestroy);
    super.tearDown();
  }

  public void testQualityRailMeasuresAllThreeOptionsBeforeLayout() throws Throwable {
    open(Long.MAX_VALUE);
    runTestOnUiThread(() -> {
      SlidingTabBar bar = (SlidingTabBar) view("quality_bar");
      int natural = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
      int narrow = AppStyle.dp(bar.getContext(), 120);
      int wide = AppStyle.dp(bar.getContext(), 640);
      bar.measure(View.MeasureSpec.makeMeasureSpec(narrow, View.MeasureSpec.EXACTLY), natural);
      assertEquals(SlidingTabBar.VERTICAL, bar.getOrientation());
      int combined = 0;
      for (int i = 0; i < 3; i++) combined += bar.getTabView(i).getMeasuredHeight();
      assertTrue(combined > 0 && bar.getMeasuredHeight() >= combined);
      bar.measure(View.MeasureSpec.makeMeasureSpec(wide, View.MeasureSpec.EXACTLY), natural);
      assertEquals(SlidingTabBar.HORIZONTAL, bar.getOrientation());
      assertTrue(bar.getMeasuredHeight() < combined);
    });
  }

  public void testStorageAndQualitySelection() {
    open(BatchExportPolicy.MIN_FREE_STORAGE_MARGIN_BYTES + (7L << 20));
    assertTrue(view("quality.90").isSelected());
    assertTrue(label("estimate").contains("空间不足"));
    assertFalse(view("start").isEnabled());
    main(() -> view("start").performClick());
    assertEquals(0, starts);
    main(() -> view("quality.85").performClick());
    assertTrue(view("quality.85").isSelected());
    assertTrue(label("estimate").contains("空间充足"));
    assertTrue(view("start").isEnabled());
    main(() -> view("quality.95").performClick());
    assertFalse(view("start").isEnabled());
    assertTrue(view("cancel").isEnabled());
  }

  public void testCancelDoesNotRaceStart() {
    open(-1L);
    assertTrue(view("start").isEnabled());
    assertFalse(label("estimate").contains("空间充足"));
    main(() -> {
      view("cancel").performClick();
      view("start").performClick();
    });
    assertEquals(0, starts);
    assertFalse(saved);
  }

  public void testStopAndRetryAreSingleSubmission() {
    open(Long.MAX_VALUE);
    main(() -> {
      view("quality.95").performClick();
      view("start").performClick();
      view("start").performClick();
      sheet.dismiss();
      view("stop").performClick();
      view("stop").performClick();
    });
    assertTrue(sheet.isShowing());
    assertEquals(1, starts);
    assertEquals(95, selectedQuality);
    assertEquals(1, stops);
    assertFalse(view("stop").isEnabled());
    int keepAwake = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
    assertTrue((sheet.getWindow().getAttributes().flags & keepAwake) != 0);
    BatchExportQueue<Integer> queue = new BatchExportQueue<>(Arrays.asList(1, 2));
    queue.run(new BatchExportQueue.Exporter<Integer>() {
      @Override
      public long save(Integer item, int index, int count, int failed) {
        if (item == 2) throw new IllegalStateException("missing photo");
        return 1024;
      }

      @Override
      public void failed(Integer item, Throwable error) {
        assertEquals(2, item.intValue());
      }
    });
    main(() -> sheet.showSummary(queue,
        Collections.singletonList(new BatchExportSheet.FailureItem("Test", "找不到原片", null)),
        Collections.singletonList("Test 1")));
    assertEquals(0, sheet.getWindow().getAttributes().flags & keepAwake);
    assertEquals("重试 (1)", label("summary.done"));
    main(() -> {
      view("summary.done").performClick();
      view("summary.done").performClick();
    });
    assertEquals(2, starts);
    assertEquals(95, selectedQuality);
    assertTrue(view("stop").isEnabled());
    assertEquals("导出中 1 / 1", label("running.counter"));
    main(sheet::forceDismissOnDestroy);
    assertFalse(sheet.isShowing());
    assertTrue(saved);
  }
}
