// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

/**
 * Pure-JVM layout, typography, concentric-radius, and foldable adaptation contract for SpektraLens's
 * Google Play commercial UI polish. Kept dependency-free so unit tests verify every geometric
 * invariant on the JVM without requiring Android framework classes.
 */
final class UiPolishPolicy {
  private UiPolishPolicy() {}

  // Top action bars & grouped capsules (38dp visual pill centered in >=44dp touch target).
  static final int PLAY_TOP_BTN_H_DP = 38;
  static final float PLAY_TOP_BTN_R_DP = 19f;
  static final int PLAY_TOP_TOUCH_DP = 44;

  // Home header typography for populated and empty libraries.
  static final int PLAY_HOME_TITLE_SP = 22;
  static final int PLAY_HOME_TITLE_EMPTY_SP = 26;
  static final float PLAY_STATUS_DOT_DP = 5.5f;

  // Floating Home bottom dock: true full-pill concentric radii R_outer (28dp) = R_inner (24dp) + inset (4dp).
  static final int PLAY_DOCK_H_DP = 56;
  static final int PLAY_DOCK_INNER_H_DP = 48;
  static final float PLAY_DOCK_OUTER_R_DP = 28f;
  static final float PLAY_DOCK_INSET_DP = 4f;
  static final float PLAY_DOCK_INNER_R_DP = 24f;
  static final int PLAY_HOME_DOCK_MIN_W_DP = 304;
  static final int PLAY_HOME_DOCK_MAX_W_DP = 328;

  // Editor bottom tool dock: full-pill concentric radii R_outer (28dp) = R_inner (24dp) + inset (4dp).
  static final int PLAY_EDITOR_DOCK_H_DP = 56;
  static final float PLAY_EDITOR_DOCK_OUTER_R_DP = 28f;
  static final float PLAY_EDITOR_DOCK_INSET_DP = 4f;
  static final float PLAY_EDITOR_DOCK_INNER_R_DP = 24f;

  // Play Open-Air 3-Tier Editor Workbench tokens (Boards 01..04).
  static final int PLAY_EDITOR_OPEN_DOCK_MAX_W_DP = 326;
  static final int PLAY_EDITOR_OPEN_DOCK_SIDE_MARGIN_DP = 24;
  static final int PLAY_FOLD_DOCK_EXPANDED_W_DP = 312;
  static final int PLAY_FOLD_DOCK_MEDIUM_W_DP = 280;
  static final int PLAY_FOLD_CURVE_EXPANDED_H_DP = 192;
  static final int PLAY_FOLD_CURVE_MEDIUM_H_DP = 176;
  static final int PLAY_FOLD_BORDER_CARD_EXPANDED_H_DP = 82;
  static final int PLAY_FOLD_BORDER_CARD_MEDIUM_H_DP = 76;
  static final int PLAY_EDITOR_TOP_BTN_DP = 36;
  static final float PLAY_EDITOR_TOP_BTN_R_DP = 18f;
  static final int PLAY_EDITOR_TIER1_H_DP = 34;
  static final int PLAY_EDITOR_TIER2_H_DP = 28;
  static final int PLAY_EDITOR_SLIDER_ROW_H_DP = 36;

  static int sliderLabelWidthDp(int panelWidthDp) {
    // Reserve track space on the narrowest rails. Long translations can use a second line.
    return Math.max(78, Math.min(108, panelWidthDp - 214));
  }
  static final float PLAY_SLIDER_PILLAR_W_DP = 8f;
  static final float PLAY_SLIDER_PILLAR_H_DP = 18f;
  static final float PLAY_SLIDER_TRACK_H_DP = 2.5f;
  static final int PLAY_CURVE_OPEN_H_DP = 144;
  static final int PLAY_BORDER_CARD_W_DP = 68;
  static final int PLAY_BORDER_CARD_H_DP = 93;
  static final float PLAY_BORDER_CARD_R_DP = 14f;
  static final int PLAY_HISTO_FLOAT_W_DP = 126;
  static final int PLAY_HISTO_FLOAT_H_DP = 48;
  static final float PLAY_SCRUB_DIM_ALPHA = 0.42f;

  // Suppress chatter around the centre without losing the first detent on a fast sweep.
  static boolean sliderTickDue(boolean crossing, long sinceTick, long sinceDetent) {
    return sinceDetent >= 90L && (crossing || sinceTick >= 55L);
  }

  /**
   * Computes centered floating glass capsule Dock width in dp for the Play open-air editor.
   * Yields 326dp on 390dp+ phones (32dp side breathing margins) and 312dp on 360dp narrow phones.
   */
  static int editorDockWidthDp(int windowWidthDp) {
    int available = Math.max(240, windowWidthDp - PLAY_EDITOR_OPEN_DOCK_SIDE_MARGIN_DP * 2);
    return Math.min(PLAY_EDITOR_OPEN_DOCK_MAX_W_DP, available);
  }

  /** Keep the normal dock geometry. Allow the label line to grow with system text. */
  static int editorDockHeightDp(float labelDp) {
    int extra = (int) Math.ceil(Math.max(0f, labelDp - MIN_DOCK_LABEL_SP) * 1.35f);
    return PLAY_EDITOR_DOCK_H_DP + extra;
  }

  /** Computes right-rail 5-Tab glass Dock width in dp for Play unfolded split editor. */
  static int foldableEditorDockWidthDp(int panelWidthDp) {
    return panelWidthDp >= 320 ? PLAY_FOLD_DOCK_EXPANDED_W_DP : PLAY_FOLD_DOCK_MEDIUM_W_DP;
  }

  /** Computes full-width optical CurveEditor height in dp for Play unfolded right rail. */
  static int foldableCurveHeightDp(int panelWidthDp) {
    return panelWidthDp >= 320 ? PLAY_FOLD_CURVE_EXPANDED_H_DP : PLAY_FOLD_CURVE_MEDIUM_H_DP;
  }

  /** Computes 3-column live-photo border card height in dp for Play unfolded right rail. */
  static int foldableBorderCardHeightDp(int panelWidthDp) {
    return panelWidthDp >= 320
        ? PLAY_FOLD_BORDER_CARD_EXPANDED_H_DP
        : PLAY_FOLD_BORDER_CARD_MEDIUM_H_DP;
  }

  // Editor Film/Paper segmented pill track: R_outer (19dp) = R_inner (16dp) + inset (3dp).
  static final float PLAY_EDITOR_SEG_OUTER_R_DP = 19f;
  static final float PLAY_EDITOR_SEG_INSET_DP = 3f;
  static final float PLAY_EDITOR_SEG_INNER_R_DP = 16f;

  // Export option rail: R_outer (12dp) = R_inner (9dp) + inset (3dp).
  static final float PLAY_SEG_OUTER_R_DP = 12f;
  static final float PLAY_SEG_INSET_DP = 3f;
  static final float PLAY_SEG_INNER_R_DP = 9f;
  static final float PLAY_EXPORT_FORMAT_4COL_TITLE_SP = 13.5f;
  static final float PLAY_EXPORT_FORMAT_4COL_SUB_SCALE = 0.78f;
  static final int PLAY_EXPORT_FORMAT_4COL_PAD_H_DP = 4;
  static final int PLAY_EXPORT_SHEET_MAX_H_DP = 580;
  static final int PLAY_EXPORT_LUT_FREE_MAX_H_DP = 624;
  static final int PLAY_EXPORT_LOSSLESS_MAX_H_DP = 460;
  static final int PLAY_EXPORT_CTA_MIN_SP = 11;
  static final int PLAY_EXPORT_CTA_MAX_SP = 14;

  /**
   * Computes the vertical ceiling (dp) for ExportSheet before clamping to visible viewport height.
   * Free-tier 3D LUT mode displays an extra footer hint row below the LUT summary, grid & space
   * selectors, so it needs a slightly taller ceiling to avoid truncating the estimated size card.
   */
  static int exportSheetMaxHeightDp(int format, boolean proUnlocked) {
    if (format == ExportOptions.JPEG) {
      return PLAY_EXPORT_SHEET_MAX_H_DP;
    }
    return PLAY_EXPORT_LOSSLESS_MAX_H_DP;
  }

  /**
   * Returns true only when the equal-width horizontal slots of an adaptive export rail cannot fit
   * the widest measured line plus its actual horizontal padding.
   */
  static boolean exportRailNeedsVertical(
      float widestLinePx, int horizontalPadPx, int tabCount, int availableWidthPx) {
    if (tabCount <= 0 || availableWidthPx <= 0) return false;
    return (widestLinePx + horizontalPadPx) * tabCount > availableWidthPx;
  }

  // Home filter rail & foldable orient rail: R_outer (18dp) = R_inner (15dp) + inset (3dp).
  static final int PLAY_FILTER_H_DP = 36;
  static final float PLAY_FILTER_OUTER_R_DP = 18f;
  static final float PLAY_FILTER_INSET_DP = 3f;
  static final float PLAY_FILTER_INNER_R_DP = 15f;

  // Floating sheets & cards.
  static final float PLAY_SHEET_R_DP = 24f;
  static final float PLAY_CARD_R_DP = 14f;
  static final float PLAY_PANEL_R_DP = 24f;

  // Editor micro specimen film tiles, border trays, filmstrip thumbnails & controls.
  static final float PLAY_FILM_TILE_R_DP = 14f;
  static final float PLAY_FILM_TILE_INSET_DP = 3f;
  static final float PLAY_FILM_TILE_INNER_R_DP = 11f;
  static final float PLAY_BORDER_TRAY_R_DP = 14f;
  static final float PLAY_STRIP_THUMB_R_DP = 10f;
  static final float PLAY_STRIP_THUMB_INSET_DP = 2f;
  static final float PLAY_STRIP_THUMB_INNER_R_DP = 8f;
  static final float PLAY_SLIDER_VAL_R_DP = 11f;
  static final float PLAY_CURVE_VIEW_R_DP = 16f;

  // Play Home specimen cards (R18 outer = R13 inner + 5dp glass frame) & generous metadata zone.
  static final float PLAY_HOME_CARD_R_DP = 18f;
  static final float PLAY_HOME_CARD_INSET_DP = 5f;
  static final float PLAY_HOME_CARD_INNER_R_DP = 13f;
  static final int PLAY_HOME_CARD_META_SIDE_DP = 11;
  static final int PLAY_HOME_CARD_META_TOP_DP = 10;
  static final int PLAY_HOME_CARD_META_GAP_DP = 6;
  static final int PLAY_HOME_CARD_META_BOTTOM_DP = 12;

  // Play Home empty darkroom welcome card (R24 outer = R18 hero + 6dp inset) & empty favorites card.
  static final float PLAY_WELCOME_R_DP = 24f;
  static final float PLAY_WELCOME_INSET_DP = 6f;
  static final float PLAY_WELCOME_INNER_R_DP = 18f;
  static final float PLAY_FAV_EMPTY_R_DP = 22f;

  // Play Settings & About Plan A ("Precision Optical Glass") tokens.
  static final float PLAY_SETTINGS_CARD_R_DP = 18f;
  static final float PLAY_THEME_CARD_R_DP = 18f;
  static final float PLAY_THEME_CARD_INSET_DP = 6f;
  static final float PLAY_THEME_PREVIEW_R_DP = 12f;
  static final int PLAY_SETTINGS_WELL_DP = 32;
  static final int PLAY_SETTINGS_DIVIDER_INSET_DP = 56;
  static final float PLAY_ABOUT_HERO_R_DP = 24f;
  static final int PLAY_ABOUT_ORB_HALO_DP = 74;
  static final int PLAY_DISCLAIMER_NUM_DP = 24;
  static final int PLAY_DISCLAIMER_CTA_H_DP = 46;
  static final float PLAY_DISCLAIMER_CTA_R_DP = 23f;
  static final int PLAY_PRO_META_DARK = 0xffbebec8;
  static final int PLAY_ACCENT_PILL_FILL_LIGHT = 0xfffcece9;
  static final int PLAY_ACCENT_PILL_INK_LIGHT = 0xffb82c1c;
  static final int PLAY_ACCENT_PILL_FILL_DARK = 0xff331f20;
  static final int PLAY_ACCENT_PILL_INK_DARK = 0xffff7866;

  // Play Feedback Page Plan 1 ("Precision Optical Glass") tokens.
  static final float PLAY_FEEDBACK_CAT_R_DP = 14f;
  static final int PLAY_FEEDBACK_CAT_H_DP = 44;
  static final float PLAY_FEEDBACK_DIAG_WELL_R_DP = 12f;
  static final int PLAY_FEEDBACK_CTA_H_DP = 48;
  static final float PLAY_FEEDBACK_CTA_R_DP = 24f;
  static final int PLAY_FEEDBACK_DIAG_WELL_LIGHT = 0xfff1f2f6;
  static final int PLAY_FEEDBACK_DIAG_WELL_DARK = 0xff14151a;
  static final int PLAY_FEEDBACK_OK_FILL_LIGHT = 0x1f168452;
  static final int PLAY_FEEDBACK_OK_INK_LIGHT = 0xff127044;
  static final int PLAY_FEEDBACK_OK_BORDER_LIGHT = 0x42168452;
  static final int PLAY_FEEDBACK_OK_FILL_DARK = 0x2934cc84;
  static final int PLAY_FEEDBACK_OK_INK_DARK = 0xff46d892;
  static final int PLAY_FEEDBACK_OK_BORDER_DARK = 0x4d46d892;
  static final int PLAY_FEEDBACK_CTA_DISABLED_BG_LIGHT = 0xffd8d8e0;
  static final int PLAY_FEEDBACK_CTA_DISABLED_INK_LIGHT = 0xff8e8e98;
  static final int PLAY_FEEDBACK_CTA_DISABLED_BG_DARK = 0xff24242b;
  static final int PLAY_FEEDBACK_CTA_DISABLED_INK_DARK = 0xff6d6d78;

  // Play welcome pages use a single text-only primary action.
  static final int PLAY_ONBOARDING_CTA_H_DP = 56;

  // Light Table dimmer capsule: R_outer (20dp) = R_inner (15dp) + inset (5dp).
  static final int PLAY_DIMMER_H_DP = 40;
  static final float PLAY_DIMMER_OUTER_R_DP = 20f;
  static final float PLAY_DIMMER_INSET_DP = 5f;
  static final float PLAY_DIMMER_INNER_R_DP = 15f;

  // Play Light Table Plan A ("Precision Optical D50") geometry & neutral color tokens.
  static final float PLAY_LT_FRAME_W_MM = 3.0f;
  static final float PLAY_LT_INNER_R_MM = 5.6f;
  static final float PLAY_LT_OUTER_R_MM = 8.6f;
  static final int PLAY_LT_SHADOW_RGB = 0x101218;
  static final int PLAY_LT_DIM_RGB_LIGHT = 0x6d7280;
  static final int PLAY_LT_DIM_RGB_DARK = 0x0c0d12;
  static final int PLAY_LT_OFF_RGB_LIGHT = 0xb6bcc9;
  static final int PLAY_LT_OFF_RGB_DARK = 0x111217;
  static final int PLAY_LT_RULER_CM_LIT = 0xd4565c6c;
  static final int PLAY_LT_RULER_HALF_LIT = 0xb07c8294;
  static final int PLAY_LT_RULER_MM_LIT = 0x999fa5b4;
  static final int PLAY_LT_RULER_NUM_LIT = 0xe04c5262;
  static final int PLAY_LT_RULER_CM_OFF_DARK = 0x8ad8dce6;
  static final int PLAY_LT_RULER_HALF_OFF_DARK = 0x5cd0d4e0;
  static final int PLAY_LT_RULER_MM_OFF_DARK = 0x3dc8ccd8;
  static final int PLAY_LT_RULER_NUM_OFF_DARK = 0x9cdde1eb;

  // Export sheet close circle & constant-height CTA row (M7).
  static final int PLAY_EXPORT_CLOSE_DP = 36;
  static final int PLAY_EXPORT_FOOTER_H_DP = 48;

  // Readability floors (sp / dp) across mainstream 360/393/412dp screens and 5 locales.
  static final float MIN_DOCK_LABEL_SP = 11f;
  static final float MIN_DOCK_AUTOSIZE_SP = 9.5f;
  static final float MIN_DOCK_COMPACT_AUTOSIZE_SP = 8.5f;
  static final int MIN_BUTTON_AUTOSIZE_SP = 11;
  static final float MIN_BADGE_SP = 10f;
  static final float PLAY_PAGE_TITLE_SP = 22f;
  static final float PLAY_FILM_CODE_SP = 11.5f;
  static final float PLAY_TELEMETRY_SP = 15f;

  static final int ICON_TOP_CIRCLE_DP = 20;
  static final int ICON_PILL_INLINE_DP = 16;
  static final int ICON_DOCK_DP = 20;
  static final int ICON_RESET_DP = 19;
  static final int ICON_CLOSE_DP = 18;

  // Precision Modal System v1 tokens (strictly scoped to Play edition).
  static final float PLAY_MODAL_R_DP = PLAY_SHEET_R_DP;
  static final float LEGACY_SHEET_R_DP = 22f;
  static final int PLAY_MODAL_CLOSE_DP = PLAY_EXPORT_CLOSE_DP;
  static final int PLAY_MODAL_LEAD_ICON_DP = 30;
  static final int PLAY_MODAL_ACTION_H_DP = PLAY_EXPORT_FOOTER_H_DP;
  static final int PLAY_MODAL_DANGER_FILL = 0xffc83422;
  static final int PLAY_DATE_LED_BG = 0xff101012;
  static final int PLAY_DATE_ORANGE = 0xffff8f38;
  static final int PLAY_DATE_WHITE = 0xfffff5e6;

  // Dark-mode unselected dock label tint (raised from faint muted gray for darkroom legibility).
  static final int PLAY_DOCK_INACTIVE_DARK = 0xffa5a5af;
  static final int PLAY_DOCK_INACTIVE_LIGHT = 0xff62626c;

  static float concentricOuterRadiusDp(float innerRadiusDp, float insetDp) {
    return innerRadiusDp + insetDp;
  }

  static float sheetCornerRadiusDp(boolean playEdition) {
    return playEdition ? PLAY_SHEET_R_DP : LEGACY_SHEET_R_DP;
  }

  static float relativeLuminance(int argb) {
    double r = linearChannel(((argb >> 16) & 0xff) / 255.0);
    double g = linearChannel(((argb >> 8) & 0xff) / 255.0);
    double b = linearChannel((argb & 0xff) / 255.0);
    return (float) (0.2126 * r + 0.7152 * g + 0.0722 * b);
  }

  static float contrastRatio(int fgArgb, int bgArgb) {
    float l1 = relativeLuminance(fgArgb);
    float l2 = relativeLuminance(bgArgb);
    float lighter = Math.max(l1, l2);
    float darker = Math.min(l1, l2);
    return (lighter + 0.05f) / (darker + 0.05f);
  }

  private static double linearChannel(double c) {
    return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
  }

  /**
   * Computes Play Home floating dock width in dp so 5-locale labels (e.g. EN "Light Table", JA
   * "ライトテーブル", KO "라이트 테이블") stay readable on 360dp phones while retaining generous side
   * margins, and expand slightly on Medium/Expanded foldables.
   */
  static int homeDockWidthDp(int windowWidthDp) {
    int cap =
        windowWidthDp >= FoldableLayout.MEDIUM_MIN_DP
            ? PLAY_HOME_DOCK_MAX_W_DP
            : PLAY_HOME_DOCK_MIN_W_DP;
    int available = Math.max(180, windowWidthDp - 32);
    return Math.min(cap, available);
  }

  /**
   * Computes horizontal icon slot size (dp) for the editor meta action bar (`[↶|↷] · (↺) ·
   * [📊|✂|◧]`), keeping a strictly centered reset button collision-free even in Medium 560dp
   * foldable split mode (~238dp preview column).
   */
  static int editorMetaSlotDp(int previewColumnWidthDp) {
    if (previewColumnWidthDp > 0 && previewColumnWidthDp < 260) return 30;
    if (previewColumnWidthDp > 0 && previewColumnWidthDp < 290) return 34;
    return PLAY_TOP_BTN_H_DP;
  }

  static int editorMetaIconDp(int previewColumnWidthDp) {
    if (previewColumnWidthDp > 0 && previewColumnWidthDp < 260) return 16;
    if (previewColumnWidthDp > 0 && previewColumnWidthDp < 290) return 17;
    return ICON_RESET_DP;
  }

  static int editorMetaHorizontalInsetDp(int previewColumnWidthDp) {
    if (previewColumnWidthDp > 0 && previewColumnWidthDp < 260) return 2;
    if (previewColumnWidthDp > 0 && previewColumnWidthDp < 290) return 4;
    return 8;
  }

  /** Verifies that the right 3-icon capsule never intersects a strictly centered reset circle. */
  static int editorMetaRightClearanceDp(int previewColumnWidthDp, int dividerCount) {
    int inset = editorMetaHorizontalInsetDp(previewColumnWidthDp);
    int slot = editorMetaSlotDp(previewColumnWidthDp);
    int innerW = previewColumnWidthDp - inset * 2;
    float centerRightStart = innerW / 2f + slot / 2f;
    int rightCapsuleW = slot * 3 + Math.max(0, dividerCount);
    return Math.round(innerW - rightCapsuleW - centerRightStart);
  }

  static int lightTableRulerStartMm(boolean playEdition) {
    return playEdition ? 8 : 5;
  }

  static int lightTableRulerEndMarginMm(boolean playEdition) {
    return playEdition ? 8 : 5;
  }

  /**
   * Returns true for camera RAW / DNG format labels so Play specimen cards highlight them with a
   * warm vermilion-tinted capsule distinct from standard compressed formats.
   */
  static boolean isRawFormatLabel(String formatLabel) {
    if (formatLabel == null) return false;
    String normalized = formatLabel.trim().toUpperCase(java.util.Locale.ROOT);
    if (normalized.isEmpty()) return false;
    if ("RAW".equals(normalized) || normalized.startsWith("RAW ")) return true;
    switch (normalized) {
      case "DNG":
      case "ARW":
      case "CR2":
      case "CR3":
      case "NEF":
      case "NRW":
      case "RAF":
      case "RW2":
      case "ORF":
      case "PEF":
      case "SRW":
      case "3FR":
      case "IIQ":
      case "GPR":
      case "DCR":
      case "KDC":
      case "MRW":
      case "X3F":
      case "ERF":
      case "SR2":
      case "SRF":
        return true;
      default:
        return false;
    }
  }
}
