// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.app.Activity;
import android.graphics.Rect;
import java.util.function.Consumer;

/**
 * Direct builds have no androidx.window dependency; dialogs stay centered in the app window.
 * The Play flavor replaces this with the physical hinge observer.
 */
final class DialogHinge {
  private DialogHinge() {}

  static Runnable observe(Activity activity, Consumer<Rect> update) {
    return () -> {};
  }
}
