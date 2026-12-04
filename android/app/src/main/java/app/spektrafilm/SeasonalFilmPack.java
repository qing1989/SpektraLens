// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Self-contained Holiday Limited Effect Film Pack policy (pure JDK, zero Android dependencies).
 *
 * <p>Supports two-stage painless retirement:
 * <ol>
 *   <li>Level 1 (time window): after 2027-01-10 23:59:59 local time, the category and pickers
 *       disappear automatically while historical edited photos retain full rendering/export.</li>
 *   <li>Level 2 (build flag {@code -PseasonalPack=false}): {@link SeasonalPackFlag#ENABLED} is
 *       false and assets/C++ are stripped; {@link #retiredFallbackStock(String)} maps old library
 *       recipes back onto their underlying base stocks cleanly without errors.</li>
 * </ol>
 */
final class SeasonalFilmPack {
  static final String CATEGORY = "节日限定";
  static final String WINDOW_HINT = "限时至 1 月 10 日";
  static final String PAPER_TITLE = "节日限定专用相纸";
  static final String PAPER_SUBTITLE = "已绑定光学印相预设";
  static final String PAPER_NOTE = "相纸与节日限定胶片绑定，亮度与滤色仍可微调";

  static final LocalDateTime WINDOW_START = LocalDateTime.of(2026, 12, 1, 0, 0, 0);
  static final LocalDateTime WINDOW_END = LocalDateTime.of(2027, 1, 10, 23, 59, 59);

  private static final String[] BASE_CATEGORIES = {
    "全部", "收藏", "彩色负片", "电影胶片", "反转片", "黑白"
  };
  private static final String[] ACTIVE_CATEGORIES = {
    "全部", "收藏", CATEGORY, "彩色负片", "电影胶片", "反转片", "黑白"
  };

  static final class Entry {
    final String id;
    final String displayName;
    final String overlayId;
    final String baseFilmStock;
    final String basePrintStock;
    final double grainScale;
    final double halationScale;
    final double lensBlurDeltaUm;
    final double gammaScale;
    final double preflashDelta;
    final String filmLabel;
    final String cardBrand;
    final String cardModel;
    final String cardFull;
    final String cardSub;
    final String cardIso;
    final String cardType;
    final String cardProc;
    final String cardCanister;

    Entry(
        String id,
        String displayName,
        String overlayId,
        String baseFilmStock,
        String basePrintStock,
        double grainScale,
        double halationScale,
        double lensBlurDeltaUm,
        double gammaScale,
        double preflashDelta,
        String filmLabel,
        String cardBrand,
        String cardModel,
        String cardFull,
        String cardSub,
        String cardIso,
        String cardType,
        String cardProc,
        String cardCanister) {
      this.id = id;
      this.displayName = displayName;
      this.overlayId = overlayId;
      this.baseFilmStock = baseFilmStock;
      this.basePrintStock = basePrintStock;
      this.grainScale = grainScale;
      this.halationScale = halationScale;
      this.lensBlurDeltaUm = lensBlurDeltaUm;
      this.gammaScale = gammaScale;
      this.preflashDelta = preflashDelta;
      this.filmLabel = filmLabel;
      this.cardBrand = cardBrand;
      this.cardModel = cardModel;
      this.cardFull = cardFull;
      this.cardSub = cardSub;
      this.cardIso = cardIso;
      this.cardType = cardType;
      this.cardProc = cardProc;
      this.cardCanister = cardCanister;
    }
  }

  private static final List<Entry> ENTRIES;
  private static final Map<String, Entry> BY_ID;
  private static final Map<String, String[]> RETIRED_FALLBACK;

  static {
    ArrayList<Entry> list = new ArrayList<>(6);
    list.add(
        new Entry(
            "seasonal_xmas_doodle",
            "圣诞涂鸦",
            "xmas_doodle",
            "fujifilm_c200",
            "fujifilm_crystal_archive_typeii",
            1.22,
            1.30,
            5.0,
            0.96,
            0.008,
            "HOLIDAY XMAS",
            "HOLIDAY",
            "XMAS 400",
            "HOLIDAY XMAS 400",
            "LIMITED EDITION / 35MM",
            "400",
            "LIMITED",
            "C-41",
            "seasonal_xmas"));
    list.add(
        new Entry(
            "seasonal_xmas_heartbeat",
            "圣诞心动",
            "xmas_heartbeat",
            "kodak_portra_400",
            "kodak_portra_endura",
            1.18,
            1.35,
            6.5,
            0.94,
            0.010,
            "HOLIDAY XMAS",
            "HOLIDAY",
            "XMAS 400",
            "HOLIDAY XMAS 400",
            "LIMITED EDITION / 35MM",
            "400",
            "LIMITED",
            "C-41",
            "seasonal_xmas"));
    list.add(
        new Entry(
            "seasonal_xmas_snow",
            "圣诞雪夜",
            "xmas_snow",
            "cinestill_800t",
            "kodak_2383",
            1.15,
            1.20,
            5.0,
            0.96,
            0.008,
            "HOLIDAY XMAS",
            "HOLIDAY",
            "XMAS 400",
            "HOLIDAY XMAS 400",
            "LIMITED EDITION / 35MM",
            "400",
            "LIMITED",
            "C-41",
            "seasonal_xmas"));
    list.add(
        new Entry(
            "seasonal_ny_wish",
            "元旦星愿",
            "ny_wish",
            "kodak_gold_200",
            "kodak_portra_endura",
            1.20,
            1.35,
            7.0,
            0.95,
            0.010,
            "HOLIDAY 2027",
            "HOLIDAY",
            "2027 800",
            "HOLIDAY 2027 800",
            "LIMITED EDITION / 35MM",
            "800",
            "LIMITED",
            "C-41",
            "seasonal_ny"));
    list.add(
        new Entry(
            "seasonal_ny_fireworks",
            "元旦烟花",
            "ny_fireworks",
            "kodak_vision3_500t",
            "kodak_2383",
            1.20,
            1.45,
            4.5,
            0.97,
            0.006,
            "HOLIDAY 2027",
            "HOLIDAY",
            "2027 800",
            "HOLIDAY 2027 800",
            "LIMITED EDITION / 35MM",
            "800",
            "LIMITED",
            "C-41",
            "seasonal_ny"));
    list.add(
        new Entry(
            "seasonal_ny_filmroll",
            "元旦胶卷",
            "ny_filmroll",
            "fujifilm_xtra_400",
            "fujifilm_crystal_archive_typeii",
            1.22,
            1.25,
            5.5,
            0.96,
            0.008,
            "HOLIDAY 2027",
            "HOLIDAY",
            "2027 800",
            "HOLIDAY 2027 800",
            "LIMITED EDITION / 35MM",
            "800",
            "LIMITED",
            "C-41",
            "seasonal_ny"));
    ENTRIES = Collections.unmodifiableList(list);

    Map<String, Entry> byId = new LinkedHashMap<>();
    Map<String, String[]> fallback = new LinkedHashMap<>();
    for (Entry e : ENTRIES) {
      byId.put(e.id, e);
      fallback.put(e.id, new String[] {e.baseFilmStock, e.basePrintStock});
    }
    BY_ID = Collections.unmodifiableMap(byId);
    RETIRED_FALLBACK = Collections.unmodifiableMap(fallback);
  }

  private SeasonalFilmPack() {}

  static boolean isCompiledIn() {
    return SeasonalPackFlag.ENABLED;
  }

  static boolean isWithinWindow(Clock clock) {
    LocalDateTime now = LocalDateTime.now(clock == null ? Clock.systemDefaultZone() : clock);
    return !now.isBefore(WINDOW_START) && !now.isAfter(WINDOW_END);
  }

  static boolean isAvailableForPick() {
    return isAvailableForPick(isCompiledIn(), Clock.systemDefaultZone());
  }

  static boolean isAvailableForPick(boolean compiledIn, Clock clock) {
    return compiledIn && isWithinWindow(clock);
  }

  static String[] categories() {
    return categories(isCompiledIn(), Clock.systemDefaultZone());
  }

  static String[] categories(boolean compiledIn, Clock clock) {
    return isAvailableForPick(compiledIn, clock)
        ? ACTIVE_CATEGORIES.clone()
        : BASE_CATEGORIES.clone();
  }

  static String sanitizeCategory(String current) {
    return sanitizeCategory(current, isCompiledIn(), Clock.systemDefaultZone());
  }

  static String sanitizeCategory(String current, boolean compiledIn, Clock clock) {
    if (current == null || current.isEmpty()) return "全部";
    if (CATEGORY.equals(current) && !isAvailableForPick(compiledIn, clock)) return "全部";
    return current;
  }

  static List<Entry> pickableEntries() {
    return pickableEntries(isCompiledIn(), Clock.systemDefaultZone());
  }

  static List<Entry> pickableEntries(boolean compiledIn, Clock clock) {
    return isAvailableForPick(compiledIn, clock) ? ENTRIES : Collections.emptyList();
  }

  /**
   * Resolves a seasonal stock by ID whenever compiled into the binary, regardless of the expiry
   * window, so previously edited photos remain completely viewable and exportable after 2027-01-10.
   */
  static Entry findById(String id) {
    return findById(id, isCompiledIn());
  }

  static Entry findById(String id, boolean compiledIn) {
    if (!compiledIn || id == null || id.isEmpty()) return null;
    return BY_ID.get(id);
  }

  /** Static retirement map active even when {@code -PseasonalPack=false} strips the pack. */
  static String retiredFallbackStock(String id) {
    String[] pair = id == null ? null : RETIRED_FALLBACK.get(id);
    return pair == null ? null : pair[0];
  }

  static String retiredFallbackPrintStock(String id) {
    String[] pair = id == null ? null : RETIRED_FALLBACK.get(id);
    return pair == null ? null : pair[1];
  }

  static double applyGrain(Entry entry, double value) {
    double v = Double.isFinite(value) ? value : 1.0;
    if (v <= 0.0 || entry == null) return Math.max(0.0, Math.min(2.0, v));
    return clamp(v * entry.grainScale, 0.0, 2.0);
  }

  static double applyHalation(Entry entry, double value) {
    double v = Double.isFinite(value) ? value : 1.0;
    if (v <= 0.0 || entry == null) return Math.max(0.0, Math.min(4.0, v));
    return clamp(v * entry.halationScale, 0.0, 4.0);
  }

  static double applyLensBlur(Entry entry, double value) {
    double v = Double.isFinite(value) ? value : 0.0;
    if (entry == null) return clamp(v, 0.0, 40.0);
    return clamp(v + entry.lensBlurDeltaUm, 0.0, 40.0);
  }

  static double applyGamma(Entry entry, double value) {
    double v = Double.isFinite(value) ? value : 1.0;
    if (entry == null) return clamp(v, 0.2, 4.0);
    return clamp(v * entry.gammaScale, 0.2, 4.0);
  }

  static double applyPreflash(Entry entry, double value) {
    double v = Double.isFinite(value) ? value : 0.0;
    if (entry == null) return clamp(v, 0.0, 0.1);
    return clamp(v + entry.preflashDelta, 0.0, 0.1);
  }

  private static double clamp(double v, double lo, double hi) {
    return Math.max(lo, Math.min(hi, v));
  }
}
