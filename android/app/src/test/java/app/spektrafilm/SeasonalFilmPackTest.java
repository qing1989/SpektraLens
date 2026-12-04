// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Pure-JVM verification for {@link SeasonalFilmPack} lifecycle, isolation, and anti-leak rules. */
public final class SeasonalFilmPackTest {
  private static int passed;
  private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

  private static final String[] ALL_IDS = {
    "seasonal_xmas_doodle",
    "seasonal_xmas_heartbeat",
    "seasonal_xmas_snow",
    "seasonal_ny_wish",
    "seasonal_ny_fireworks",
    "seasonal_ny_filmroll",
  };

  private static final String[] FORBIDDEN_SUBSTRINGS = {
    "KODAK", "FUJI", "CINESTILL", "PORTRA", "VISION", "GOLD", "C200", "X-TRA",
    "800T", "2383", "ENDURA", "CRYSTAL", "ILFORD", "EKTAR", "ULTRAMAX",
  };

  public static void main(String[] args) {
    testWindowBoundariesAndLevel1Expiry();
    testLevel2StrippedBuildAndRetirement();
    testAntiLeakAndAsciiSpecs();
    testOpticalTuningAndClamping();
    System.out.println("SeasonalFilmPackTest: " + passed + " checks passed");
  }

  private static Clock clockAt(int year, int month, int day, int hour, int min, int sec) {
    return Clock.fixed(
        LocalDateTime.of(year, month, day, hour, min, sec).atZone(ZONE).toInstant(), ZONE);
  }

  private static void testWindowBoundariesAndLevel1Expiry() {
    Clock before = clockAt(2026, 11, 30, 23, 59, 59);
    Clock start = clockAt(2026, 12, 1, 0, 0, 0);
    Clock xmas = clockAt(2026, 12, 25, 12, 0, 0);
    Clock end = clockAt(2027, 1, 10, 23, 59, 59);
    Clock expired = clockAt(2027, 1, 11, 0, 0, 0);

    check(!SeasonalFilmPack.isWithinWindow(before), "pre-window must be inactive");
    check(!SeasonalFilmPack.isAvailableForPick(true, before), "pre-window not pickable");
    check(SeasonalFilmPack.isWithinWindow(start), "window start inclusive");
    check(SeasonalFilmPack.isWithinWindow(xmas), "window mid active");
    check(SeasonalFilmPack.isWithinWindow(end), "window end inclusive");
    check(!SeasonalFilmPack.isWithinWindow(expired), "post-expiry inactive");

    check(
        Arrays.equals(
            SeasonalFilmPack.categories(true, xmas),
            new String[] {"全部", "收藏", "节日限定", "彩色负片", "电影胶片", "反转片", "黑白"}),
        "active categories include 节日限定 right after 收藏");
    check(
        Arrays.equals(
            SeasonalFilmPack.categories(true, expired),
            new String[] {"全部", "收藏", "彩色负片", "电影胶片", "反转片", "黑白"}),
        "expired categories omit 节日限定");

    checkEq(
        SeasonalFilmPack.sanitizeCategory("节日限定", true, xmas),
        "节日限定",
        "active keeps 节日限定");
    checkEq(
        SeasonalFilmPack.sanitizeCategory("节日限定", true, expired),
        "全部",
        "expired resets 节日限定 to 全部");
    checkEq(
        SeasonalFilmPack.sanitizeCategory("黑白", true, expired),
        "黑白",
        "expired preserves regular categories");

    List<SeasonalFilmPack.Entry> active = SeasonalFilmPack.pickableEntries(true, xmas);
    checkEq(active.size(), 6, "6 seasonal entries when active");
    checkEq(
        SeasonalFilmPack.pickableEntries(true, expired).size(),
        0,
        "0 pickable entries after expiry");

    // Level 1 expiry must keep all 6 historical IDs resolvable for viewing/re-editing/exporting.
    for (String id : ALL_IDS) {
      check(
          SeasonalFilmPack.findById(id, true) != null,
          "historical stock survives Level 1 expiry: " + id);
    }
    check(SeasonalFilmPack.findById("fujifilm_c200", true) == null, "regular stock not seasonal");
  }

  private static void testLevel2StrippedBuildAndRetirement() {
    Clock xmas = clockAt(2026, 12, 25, 12, 0, 0);
    check(
        SeasonalFilmPack.isCompiledIn() == SeasonalPackFlag.ENABLED,
        "isCompiledIn matches generated flag");
    check(!SeasonalFilmPack.isAvailableForPick(false, xmas), "stripped build never pickable");
    checkEq(
        SeasonalFilmPack.pickableEntries(false, xmas).size(),
        0,
        "stripped build returns no pickable entries");
    checkEq(
        SeasonalFilmPack.categories(false, xmas).length,
        6,
        "stripped build returns 6 base categories");
    checkEq(
        SeasonalFilmPack.sanitizeCategory("节日限定", false, xmas),
        "全部",
        "stripped build resets 节日限定");

    Set<String> seenOverlays = new HashSet<>();
    for (String id : ALL_IDS) {
      check(
          SeasonalFilmPack.findById(id, false) == null,
          "stripped build returns null from findById: " + id);
      String fallbackStock = SeasonalFilmPack.retiredFallbackStock(id);
      String fallbackPrint = SeasonalFilmPack.retiredFallbackPrintStock(id);
      check(fallbackStock != null && !fallbackStock.isEmpty(), "fallback stock exists: " + id);
      check(fallbackPrint != null && !fallbackPrint.isEmpty(), "fallback print exists: " + id);
      SeasonalFilmPack.Entry e = SeasonalFilmPack.findById(id, true);
      checkEq(fallbackStock, e.baseFilmStock, "fallback stock matches base: " + id);
      checkEq(fallbackPrint, e.basePrintStock, "fallback print matches base: " + id);
      check(seenOverlays.add(e.overlayId), "unique overlay id: " + e.overlayId);
    }
    check(
        SeasonalFilmPack.retiredFallbackStock("fujifilm_c200") == null,
        "regular stock has no retired fallback");
  }

  private static void testAntiLeakAndAsciiSpecs() {
    List<SeasonalFilmPack.Entry> entries =
        SeasonalFilmPack.pickableEntries(true, clockAt(2026, 12, 25, 12, 0, 0));
    checkEq(entries.size(), 6, "6 entries");
    SeasonalFilmPack.Entry xmasSnow = SeasonalFilmPack.findById("seasonal_xmas_snow", true);
    check(xmasSnow != null, "seasonal_xmas_snow present");
    checkEq(xmasSnow.displayName, "圣诞雪夜", "renamed snow stock display name");
    for (SeasonalFilmPack.Entry e : entries) {
      checkEq(e.displayName.length(), 4, "4-char Chinese display name: " + e.displayName);
      check(
          e.displayName.startsWith("圣诞") || e.displayName.startsWith("元旦"),
          "holiday prefix only: " + e.displayName);
      String[] asciiFields = {
        e.filmLabel,
        e.cardBrand,
        e.cardModel,
        e.cardFull,
        e.cardSub,
        e.cardIso,
        e.cardType,
        e.cardProc,
        e.cardCanister
      };
      for (String field : asciiFields) {
        check(field != null && !field.isEmpty(), "non-empty card field for " + e.id);
        for (int i = 0; i < field.length(); i++) {
          char c = field.charAt(i);
          check(c >= 0x20 && c <= 0x7e, "printable ASCII only in " + field);
        }
        String upper = field.toUpperCase(Locale.ROOT);
        for (String bad : FORBIDDEN_SUBSTRINGS) {
          check(!upper.contains(bad), "anti-leak check failed (" + bad + ") in " + field);
        }
      }
      check(
          e.cardCanister.equals("seasonal_xmas") || e.cardCanister.equals("seasonal_ny"),
          "uses seasonal canister: " + e.cardCanister);
    }
  }

  private static void testOpticalTuningAndClamping() {
    SeasonalFilmPack.Entry doodle = SeasonalFilmPack.findById("seasonal_xmas_doodle", true);
    check(doodle != null, "doodle entry present");
    checkNear(SeasonalFilmPack.applyGrain(doodle, 0.0), 0.0, 1e-9, "zero grain stays zero");
    checkNear(
        SeasonalFilmPack.applyGrain(doodle, 1.0), doodle.grainScale, 1e-9, "unit grain scales");
    checkNear(SeasonalFilmPack.applyGrain(doodle, 1.9), 2.0, 1e-9, "grain clamped to 2.0");
    checkNear(
        SeasonalFilmPack.applyHalation(doodle, 0.0), 0.0, 1e-9, "zero halation stays zero");
    checkNear(
        SeasonalFilmPack.applyHalation(doodle, 1.0),
        doodle.halationScale,
        1e-9,
        "unit halation scales");
    checkNear(SeasonalFilmPack.applyHalation(doodle, 3.8), 4.0, 1e-9, "halation clamped to 4.0");
    checkNear(
        SeasonalFilmPack.applyLensBlur(doodle, 0.0),
        doodle.lensBlurDeltaUm,
        1e-9,
        "lens blur adds delta");
    checkNear(SeasonalFilmPack.applyLensBlur(doodle, 39.0), 40.0, 1e-9, "lens blur clamped");
    checkNear(
        SeasonalFilmPack.applyGamma(doodle, 1.0), doodle.gammaScale, 1e-9, "gamma scales");
    checkNear(SeasonalFilmPack.applyGamma(doodle, 0.1), 0.2, 1e-9, "gamma low clamp");
    checkNear(
        SeasonalFilmPack.applyPreflash(doodle, 0.0),
        doodle.preflashDelta,
        1e-9,
        "preflash adds delta");
    checkNear(SeasonalFilmPack.applyPreflash(doodle, 0.099), 0.1, 1e-9, "preflash high clamp");
  }

  private static void check(boolean cond, String msg) {
    if (!cond) throw new AssertionError(msg);
    passed++;
  }

  private static void checkEq(int actual, int expected, String msg) {
    if (actual != expected) {
      throw new AssertionError(msg + ": expected " + expected + ", got " + actual);
    }
    passed++;
  }

  private static void checkEq(String actual, String expected, String msg) {
    if (actual == null ? expected != null : !actual.equals(expected)) {
      throw new AssertionError(msg + ": expected '" + expected + "', got '" + actual + "'");
    }
    passed++;
  }

  private static void checkNear(double actual, double expected, double tol, String msg) {
    if (Math.abs(actual - expected) > tol) {
      throw new AssertionError(msg + ": expected " + expected + ", got " + actual);
    }
    passed++;
  }
}
