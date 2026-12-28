// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.fonts.Font;
import android.graphics.fonts.FontFamily;
import android.graphics.fonts.FontStyle;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.io.IOException;
import java.util.ArrayList;

/**
 * Precision Instrument (方案 02 · 精密光学) semantic design system with live Darkroom Black /
 * Studio Silver theme switching across every screen, sheet, and dialog.
 */
final class AppStyle {
  static final String PREF_THEME = "ui_theme";
  static final String THEME_DARK = "dark";
  static final String THEME_LIGHT = "light";

  // Active semantic palette (mutated by applyTheme; defaults to Darkroom Black).
  static int BG = 0xff0a0a0b,
      SURFACE = 0xff121214,
      CONTROL = 0xff1c1c1f,
      SELECTED = 0xff232328,
      SELECTED_BORDER = 0xff35353c,
      EDITOR_TABS_BG = 0xff121214,
      FIELD = 0xff0f0f11,
      OUTLINE = 0xff27272c,
      DIVIDER = 0xff1f1f24,
      INK = 0xfff4f4f6,
      MUTED = 0xff8e8e95,
      PRIMARY = 0xffffffff,
      ON_PRIMARY = 0xff0a0a0b,
      GOLD = 0xfff0523d,
      ACCENT_SOFT = 0x24f0523d,
      ACCENT_BORDER = 0x7af0523d,
      ON_ACCENT = 0xffffffff,
      DANGER = 0xffff5b4d,
      SWITCH_TRACK_ON = 0xffd94430,
      SWITCH_TRACK_OFF = 0xff34343b,
      SWITCH_THUMB_ON = 0xffffffff,
      SWITCH_THUMB_OFF = 0xffc8c8ce,
      GRIP = 0xff52525b,
      DISABLED = 0xff4e4e55,
      VALUE = 0xfff4f4f6,
      NOTICE_BG = 0xf01a1a1e,
      NOTICE_INK = 0xfff4f4f6,
      RIPPLE = 0x24ffffff,
      STAGE_BG = 0xff050506,
      SLIDER_TRACK = 0xff34343b,
      SLIDER_THUMB_BG = 0xfff4f4f6,
      SLIDER_THUMB_BORDER = 0x59000000,
      SLIDER_THUMB_MARK = 0xfff0523d,
      // 曲线通道色：只用于曲线图与图例，别拿去当正文色。
      CURVE_R = 0xfff28179,
      CURVE_G = 0xff6bbd78,
      CURVE_B = 0xff5c9bf5;

  static float DIM_AMOUNT = .68f;
  private static boolean lightTheme;
  private static Bitmap cachedBrandLogo;

  // 字号阶梯：小字 11、标签 12、正文 13、标题 15、板块 18、品牌 30。
  static final int TYPE_MICRO = 11, TYPE_LABEL = 12, TYPE_BODY = 13,
      TYPE_TITLE = 15, TYPE_HEADING = 18, TYPE_BRAND = 30;

  // 精密光学收敛圆角体系：
  //   R_SMALL  8  —— 芯片、输入框、微胶囊、轻提示
  //   R_MEDIUM 12 —— 卡片、胶片缩略图、设置卡、主/次按钮、导出选项轨
  //   R_PANEL  20 —— 编辑面板、浮动坞
  //   R_LARGE  22 —— 底部浮层、系统弹窗、悬浮菜单
  static final float R_SMALL = 8,
      R_MEDIUM = 12,
      R_BUTTON = 12,
      R_DOCK = 18,
      R_DOCK_INNER = 14,
      R_PANEL = 20,
      R_LARGE = 22;

  // 触控基准：主操作 48、常规 44。低于 44 的只留给纯展示元素。
  static final int TOUCH_PRIMARY = 48, TOUCH_MIN = 44;

  // Thumbnail selection is decorative; the whole photo remains the selection touch target.
  static final int SELECTION_BADGE = 22;

  static final int FONT_REGULAR = 400, FONT_MEDIUM = 500, FONT_SEMIBOLD = 600,
      FONT_BOLD = 700;
  private static final int[] FONT_WEIGHTS = {
    FONT_REGULAR, FONT_MEDIUM, FONT_SEMIBOLD, FONT_BOLD
  };
  private static final Typeface[] TYPEFACES = new Typeface[FONT_WEIGHTS.length];
  private static volatile Typeface quartzDateTypeface;

  static boolean isLight() {
    return lightTheme;
  }

  static String defaultTheme() {
    return THEME_LIGHT;
  }

  static void loadTheme(Context context) {
    SharedPreferences prefs =
        context.getApplicationContext().getSharedPreferences("darkroom", Context.MODE_PRIVATE);
    applyTheme(THEME_LIGHT.equals(prefs.getString(PREF_THEME, defaultTheme())));
  }

  static void saveTheme(Context context, boolean light) {
    context
        .getApplicationContext()
        .getSharedPreferences("darkroom", Context.MODE_PRIVATE)
        .edit()
        .putString(PREF_THEME, light ? THEME_LIGHT : THEME_DARK)
        .apply();
    applyTheme(light);
  }

  static void applyTheme(boolean light) {
    lightTheme = light;
    if (light) {
      BG = 0xffececef;
      SURFACE = 0xfff9f9fa;
      CONTROL = 0xffe6e6eb;
      SELECTED = 0xffffffff;
      SELECTED_BORDER = 0xffcfcfd6;
      EDITOR_TABS_BG = 0xffefeff3;
      FIELD = 0xffe4e4e8;
      OUTLINE = 0xffd5d5dc;
      DIVIDER = 0xffe5e5ea;
      INK = 0xff111113;
      MUTED = 0xff676770;
      PRIMARY = 0xff111113;
      ON_PRIMARY = 0xffffffff;
      GOLD = 0xffc83422;
      ACCENT_SOFT = 0x1ac83422;
      ACCENT_BORDER = 0x6bc83422;
      ON_ACCENT = 0xffffffff;
      DANGER = 0xffc83422;
      SWITCH_TRACK_ON = 0xffc83422;
      SWITCH_TRACK_OFF = 0xffceced6;
      SWITCH_THUMB_ON = 0xffffffff;
      SWITCH_THUMB_OFF = 0xffffffff;
      GRIP = 0xffb2b2bc;
      DISABLED = 0xffaeaeb7;
      VALUE = 0xff111113;
      NOTICE_BG = 0xf018181c;
      NOTICE_INK = 0xfff4f4f6;
      RIPPLE = 0x1a000000;
      STAGE_BG = 0xffe2e2e6;
      SLIDER_TRACK = 0xffceced6;
      SLIDER_THUMB_BG = 0xff111113;
      SLIDER_THUMB_BORDER = 0x38ffffff;
      SLIDER_THUMB_MARK = 0xfff0523d;
      CURVE_R = 0xffd9483b;
      CURVE_G = 0xff2d8f4e;
      CURVE_B = 0xff2b6fd6;
      DIM_AMOUNT = .40f;
    } else {
      BG = 0xff0a0a0b;
      SURFACE = 0xff121214;
      CONTROL = 0xff1c1c1f;
      SELECTED = 0xff232328;
      SELECTED_BORDER = 0xff35353c;
      EDITOR_TABS_BG = 0xff121214;
      FIELD = 0xff0f0f11;
      OUTLINE = 0xff27272c;
      DIVIDER = 0xff1f1f24;
      INK = 0xfff4f4f6;
      MUTED = 0xff8e8e95;
      PRIMARY = 0xffffffff;
      ON_PRIMARY = 0xff0a0a0b;
      GOLD = 0xfff0523d;
      ACCENT_SOFT = 0x24f0523d;
      ACCENT_BORDER = 0x7af0523d;
      ON_ACCENT = 0xffffffff;
      DANGER = 0xffff5b4d;
      SWITCH_TRACK_ON = 0xffd94430;
      SWITCH_TRACK_OFF = 0xff34343b;
      SWITCH_THUMB_ON = 0xffffffff;
      SWITCH_THUMB_OFF = 0xffc8c8ce;
      GRIP = 0xff52525b;
      DISABLED = 0xff4e4e55;
      VALUE = 0xfff4f4f6;
      NOTICE_BG = 0xf01a1a1e;
      NOTICE_INK = 0xfff4f4f6;
      RIPPLE = 0x24ffffff;
      STAGE_BG = 0xff050506;
      SLIDER_TRACK = 0xff34343b;
      SLIDER_THUMB_BG = 0xfff4f4f6;
      SLIDER_THUMB_BORDER = 0x59000000;
      SLIDER_THUMB_MARK = 0xfff0523d;
      CURVE_R = 0xfff28179;
      CURVE_G = 0xff6bbd78;
      CURVE_B = 0xff5c9bf5;
      DIM_AMOUNT = .68f;
    }
  }

  @SuppressWarnings("deprecation")
  static void applyWindowTheme(Activity activity) {
    Window window = activity.getWindow();
    if (window == null) return;
    window.setBackgroundDrawable(new ColorDrawable(BG));
    View decor = window.getDecorView();
    if (decor == null) return;
    if (Build.VERSION.SDK_INT < 35) {
      window.setStatusBarColor(Color.TRANSPARENT);
      window.setNavigationBarColor(Color.TRANSPARENT);
    }
    if (Build.VERSION.SDK_INT >= 29) {
      window.setStatusBarContrastEnforced(false);
      window.setNavigationBarContrastEnforced(false);
    }
    if (Build.VERSION.SDK_INT >= 30) {
      window.setDecorFitsSystemWindows(false);
      final boolean light = lightTheme;
      Runnable applyBars =
          () -> {
            if (activity.isDestroyed() || activity.isFinishing()) return;
            WindowInsetsController controller = decor.getWindowInsetsController();
            if (controller == null) controller = window.getInsetsController();
            if (controller != null) {
              int mask =
                  WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                      | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
              controller.setSystemBarsAppearance(light ? mask : 0, mask);
            }
          };
      if (decor.isAttachedToWindow()) applyBars.run();
      else decor.post(applyBars);
    } else {
      int flags =
          decor.getSystemUiVisibility()
              | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
              | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
              | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
      int lightMask =
          View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
      decor.setSystemUiVisibility(lightTheme ? (flags | lightMask) : (flags & ~lightMask));
    }
  }

  static ColorStateList iconTint() {
    return new ColorStateList(
        new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
        new int[] {DISABLED, INK});
  }

  static ColorStateList accentToggleTint() {
    return new ColorStateList(
        new int[][] {
          new int[] {-android.R.attr.state_enabled},
          new int[] {android.R.attr.state_selected},
          new int[] {}
        },
        new int[] {DISABLED, GOLD, INK});
  }

  /** Same colour at a different opacity, for wells and overlays. */
  static int withAlpha(int color, float alpha) {
    return (color & 0x00ffffff) | (Math.round(Math.max(0, Math.min(1, alpha)) * 255) << 24);
  }

  static int dp(Context context, float value) {
    return Math.round(value * context.getResources().getDisplayMetrics().density);
  }

  /**
   * Inter is the Latin base and Noto Sans SC is the bundled CJK fallback. The explicit system
   * fallback covers uncommon symbols, while all ordinary UI text stays local and deterministic.
   */
  static Typeface typeface(Context context, int weight) {
    int index = 0;
    for (int i = 0; i < FONT_WEIGHTS.length; i++)
      if (weight >= FONT_WEIGHTS[i]) index = i;
    Typeface cached = TYPEFACES[index];
    if (cached != null) return cached;
    synchronized (AppStyle.class) {
      cached = TYPEFACES[index];
      if (cached != null) return cached;
      Context app = context.getApplicationContext();
      try {
        int selectedWeight = FONT_WEIGHTS[index];
        String variations = "'wght' " + selectedWeight;
        Font inter =
            new Font.Builder(app.getResources(), R.font.inter_variable)
                .setFontVariationSettings(variations)
                .setWeight(selectedWeight)
                .build();
        Font noto =
            new Font.Builder(app.getResources(), R.font.noto_sans_sc_variable)
                .setFontVariationSettings(variations)
                .setWeight(selectedWeight)
                .build();
        Typeface.CustomFallbackBuilder fallback =
            new Typeface.CustomFallbackBuilder(new FontFamily.Builder(inter).build());
        fallback.addCustomFallback(new FontFamily.Builder(noto).build());
        fallback.setStyle(new FontStyle(selectedWeight, FontStyle.FONT_SLANT_UPRIGHT));
        fallback.setSystemFallback("sans-serif");
        cached = fallback.build();
      } catch (IOException error) {
        throw new IllegalStateException("Bundled fonts could not be loaded", error);
      }
      TYPEFACES[index] = cached;
      return cached;
    }
  }

  static void setTypeface(TextView view, int weight) {
    String features = view.getFontFeatureSettings();
    boolean keepTnum = features != null && features.contains("tnum");
    view.setTypeface(typeface(view.getContext(), weight));
    view.setFontFeatureSettings(keepTnum ? "tnum, kern" : "kern");
  }

  static void setNumericTypeface(TextView view) {
    setNumericTypeface(view, FONT_MEDIUM);
  }

  static void setNumericTypeface(TextView view, int weight) {
    view.setTypeface(typeface(view.getContext(), weight));
    view.setFontFeatureSettings("tnum, kern");
  }

  static Typeface quartzDateTypeface(Context context) {
    Typeface cached = quartzDateTypeface;
    if (cached != null) return cached;
    synchronized (AppStyle.class) {
      cached = quartzDateTypeface;
      if (cached != null) return cached;
      cached = buildImprintTypeface(context, R.font.quartz_date);
      quartzDateTypeface = cached;
      return cached;
    }
  }

  private static Typeface buildImprintTypeface(Context context, int primaryFontRes) {
    Context app = context.getApplicationContext();
    try {
      Font primary = new Font.Builder(app.getResources(), primaryFontRes).build();
      Font inter =
          new Font.Builder(app.getResources(), R.font.inter_variable)
              .setFontVariationSettings("'wght' 600")
              .setWeight(FONT_SEMIBOLD)
              .build();
      Font noto =
          new Font.Builder(app.getResources(), R.font.noto_sans_sc_variable)
              .setFontVariationSettings("'wght' 600")
              .setWeight(FONT_SEMIBOLD)
              .build();
      Typeface.CustomFallbackBuilder builder =
          new Typeface.CustomFallbackBuilder(new FontFamily.Builder(primary).build());
      builder.addCustomFallback(new FontFamily.Builder(inter).build());
      builder.addCustomFallback(new FontFamily.Builder(noto).build());
      builder.setStyle(new FontStyle(FONT_REGULAR, FontStyle.FONT_SLANT_UPRIGHT));
      builder.setSystemFallback("monospace");
      return builder.build();
    } catch (IOException error) {
      return typeface(context, FONT_BOLD);
    }
  }

  /** Precision Instrument rectangular-chamfered switch (Direct), or unified optical pill switch (Play). */
  static void styleSwitch(Switch view) {
    stylePlaySwitch(view);
  }

  /** Optical full-pill switch for Play Settings (R12 track, circular white knob, vermilion ON). */
  static void stylePlaySwitch(Switch view) {
    Context context = view.getContext();
    int thumbSize = dp(context, 18);
    int inset = dp(context, 3);
    int trackHeight = thumbSize + inset * 2;
    int trackWidth = thumbSize * 2 + inset * 2;
    GradientDrawable thumb = new GradientDrawable();
    thumb.setShape(GradientDrawable.OVAL);
    thumb.setSize(thumbSize, thumbSize);
    thumb.setColor(switchColors(SWITCH_THUMB_ON, 0xfffdfdff));
    thumb.setStroke(Math.max(1, dp(context, .5f)), 0x1a000000);
    GradientDrawable track = new GradientDrawable();
    track.setShape(GradientDrawable.RECTANGLE);
    track.setCornerRadius(trackHeight * 0.5f);
    track.setSize(trackWidth, trackHeight);
    track.setPadding(inset, inset, inset, inset);
    track.setColor(switchColors(GOLD, lightTheme ? 0xffcfcfd8 : 0xff31313a));
    view.setThumbTintList(null);
    view.setTrackTintList(null);
    view.setThumbDrawable(new InsetDrawable(thumb, 0, inset, 0, inset));
    view.setTrackDrawable(track);
    view.setShowText(false);
    view.setSplitTrack(false);
    view.setSwitchMinWidth(trackWidth);
    view.setSwitchPadding(dp(context, 10));
    view.setMinHeight(dp(context, TOUCH_MIN));
    view.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
    view.setIncludeFontPadding(false);
    view.getThumbDrawable().setState(view.getDrawableState());
    view.getTrackDrawable().setState(view.getDrawableState());
  }

  private static ColorStateList switchColors(int checked, int unchecked) {
    return new ColorStateList(
        new int[][] {
          {-android.R.attr.state_enabled, android.R.attr.state_checked},
          {-android.R.attr.state_enabled},
          {android.R.attr.state_checked},
          {}
        },
        new int[] {withAlpha(checked, .45f), withAlpha(unchecked, .45f), checked, unchecked});
  }

  static GradientDrawable shape(Context context, int color, float radius, boolean outline) {
    GradientDrawable drawable = new GradientDrawable();
    drawable.setColor(color);
    drawable.setCornerRadius(dp(context, radius));
    if (outline) drawable.setStroke(Math.max(1, dp(context, .75f)), OUTLINE);
    return drawable;
  }

  static GradientDrawable selectedShape(Context context, float radius) {
    GradientDrawable drawable = new GradientDrawable();
    drawable.setColor(SELECTED);
    drawable.setCornerRadius(dp(context, radius));
    drawable.setStroke(Math.max(1, dp(context, .85f)), SELECTED_BORDER);
    return drawable;
  }

  static GradientDrawable pill(Context context, int color, boolean outline) {
    GradientDrawable drawable = new PillDrawable();
    drawable.setColor(color);
    if (outline) drawable.setStroke(Math.max(1, dp(context, .75f)), OUTLINE);
    return drawable;
  }

  enum SpectralAuraMode {
    WELCOME_HERO,
    STATUS_HEADER,
    VOUCHER_CARD,
    HOME_WELCOME,
    FREE_OFFER_CARD
  }

  /** Play Free Pro card optical porcelain/obsidian glass surface with subtle top-right prism wash. */
  static Drawable playFreeProCardSurface(Context context, float radiusDp) {
    return proSpectralSurface(context, radiusDp, true, SpectralAuraMode.FREE_OFFER_CARD);
  }

  /**
   * Multi-lobe radial prism wash aligned with the spectral-orb identity, replacing the harsh
   * full-bleed top rainbow hairline with soft corner-safe optical diffusion.
   */
  static Drawable proSpectralSurface(
      Context context, float radiusDp, boolean outline, SpectralAuraMode mode) {
    float density = context.getResources().getDisplayMetrics().density;
    boolean opticalBase = true;
    int baseTop = opticalBase ? playOpticalPanelTopColor() : SURFACE;
    int baseBottom = opticalBase ? playOpticalPanelBottomColor() : SURFACE;
    int resolvedOutline;
    if (!outline) {
      resolvedOutline = Color.TRANSPARENT;
    } else if (opticalBase && mode == SpectralAuraMode.FREE_OFFER_CARD) {
      resolvedOutline = ACCENT_BORDER;
    } else if (opticalBase) {
      resolvedOutline = lightTheme ? 0x1a111114 : 0x24ffffff;
    } else {
      resolvedOutline = OUTLINE;
    }
    float strokeWidthPx =
        outline
            ? (opticalBase && mode == SpectralAuraMode.FREE_OFFER_CARD
                ? Math.max(1f, density)
                : Math.max(1f, .75f * density))
            : 0f;
    return new ProSpectralSurfaceDrawable(
        baseTop,
        baseBottom,
        opticalBase ? (lightTheme ? 0xa0ffffff : 0x16ffffff) : 0,
        resolvedOutline,
        radiusDp * density,
        strokeWidthPx,
        density,
        lightTheme,
        mode);
  }

  private static final class ProSpectralSurfaceDrawable extends Drawable {
    private static final float[] AURA_STOPS = {0f, 0.34f, 0.68f, 1f};
    private static final float[] AURA_DECAYS = {1.0f, 0.46f, 0.13f, 0.0f};

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lobePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final RectF boundsF = new RectF();
    private final RectF strokeF = new RectF();
    private final Path clipPath = new Path();
    private final float radiusPx;
    private final float strokeWidthPx;
    private final float density;
    private final boolean light;
    private final SpectralAuraMode mode;
    private final int fillTopColor;
    private final int fillBottomColor;
    private final int topGlowColor;
    private final int outlineColor;
    private final int lobeCount;
    private final RadialGradient[] lobes;
    private final float[] lobeCx;
    private final float[] lobeCy;
    private final float[] lobeR;
    private float glowBottomPx;
    private int drawableAlpha = 255;

    ProSpectralSurfaceDrawable(
        int fillTopColor,
        int fillBottomColor,
        int topGlowColor,
        int outlineColor,
        float radiusPx,
        float strokeWidthPx,
        float density,
        boolean light,
        SpectralAuraMode mode) {
      this.fillTopColor = fillTopColor;
      this.fillBottomColor = fillBottomColor;
      this.topGlowColor = topGlowColor;
      this.outlineColor = outlineColor;
      this.radiusPx = radiusPx;
      this.strokeWidthPx = strokeWidthPx;
      this.density = density;
      this.light = light;
      this.mode = mode;
      this.lobeCount =
          mode == SpectralAuraMode.WELCOME_HERO
              ? 4
              : (mode == SpectralAuraMode.FREE_OFFER_CARD ? 2 : 3);
      this.lobes = new RadialGradient[lobeCount];
      this.lobeCx = new float[lobeCount];
      this.lobeCy = new float[lobeCount];
      this.lobeR = new float[lobeCount];
      fillPaint.setStyle(Paint.Style.FILL);
      fillPaint.setDither(true);
      glowPaint.setStyle(Paint.Style.FILL);
      glowPaint.setDither(true);
      strokePaint.setStyle(Paint.Style.STROKE);
      strokePaint.setColor(outlineColor);
      strokePaint.setStrokeWidth(strokeWidthPx);
      lobePaint.setStyle(Paint.Style.FILL);
      lobePaint.setDither(true);
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
      super.onBoundsChange(bounds);
      int w = bounds.width();
      int h = bounds.height();
      if (w <= 0 || h <= 0) {
        fillPaint.setShader(null);
        glowPaint.setShader(null);
        for (int i = 0; i < lobeCount; i++) lobes[i] = null;
        return;
      }
      boundsF.set(bounds);
      float halfStroke = strokeWidthPx * 0.5f;
      strokeF.set(
          bounds.left + halfStroke,
          bounds.top + halfStroke,
          bounds.right - halfStroke,
          bounds.bottom - halfStroke);
      clipPath.rewind();
      clipPath.addRoundRect(boundsF, radiusPx, radiusPx, Path.Direction.CW);
      if (fillTopColor == fillBottomColor) {
        fillPaint.setShader(null);
        fillPaint.setColor(fillTopColor);
      } else {
        fillPaint.setShader(
            new LinearGradient(
                0f, boundsF.top, 0f, boundsF.bottom, fillTopColor, fillBottomColor, Shader.TileMode.CLAMP));
      }
      if (topGlowColor != 0) {
        float glowSpan = Math.min(h, Math.max(6f, 8f * density));
        glowBottomPx = boundsF.top + glowSpan;
        glowPaint.setShader(
            new LinearGradient(
                0f,
                boundsF.top,
                0f,
                glowBottomPx,
                topGlowColor,
                topGlowColor & 0x00ffffff,
                Shader.TileMode.CLAMP));
      } else {
        glowPaint.setShader(null);
      }

      int coral = light ? 0xf57b6e : 0xf05844;
      int amber = light ? 0xf4be64 : 0xeba354;
      int violet = light ? 0x8e80f7 : 0x8874f6;
      int azure = light ? 0x66aef8 : 0x5a9af6;

      float ox = bounds.left;
      float oy = bounds.top;
      if (mode == SpectralAuraMode.WELCOME_HERO) {
        setLobe(0, ox + w * 0.44f, oy + 52f * density, Math.max(w * 0.40f, 148f * density), coral, light ? 0x2c : 0x32);
        setLobe(1, ox + w * 0.62f, oy + 56f * density, Math.max(w * 0.36f, 136f * density), amber, light ? 0x28 : 0x26);
        setLobe(2, ox + w * 0.34f, oy + 96f * density, Math.max(w * 0.34f, 124f * density), violet, light ? 0x22 : 0x26);
        setLobe(3, ox + w * 0.64f, oy + 96f * density, Math.max(w * 0.34f, 124f * density), azure, light ? 0x24 : 0x2a);
      } else if (mode == SpectralAuraMode.STATUS_HEADER) {
        setLobe(0, ox + 42f * density, oy + 42f * density, 124f * density, coral, light ? 0x28 : 0x2e);
        setLobe(1, ox + 108f * density, oy + 24f * density, 132f * density, violet, light ? 0x22 : 0x26);
        setLobe(2, ox + w * 0.64f, oy + 14f * density, 116f * density, amber, light ? 0x1c : 0x20);
      } else if (mode == SpectralAuraMode.HOME_WELCOME) {
        setLobe(0, ox + 46f * density, oy + 20f * density, 136f * density, coral, light ? 0x22 : 0x28);
        setLobe(1, ox + w * 0.56f, oy + 208f * density, Math.max(w * 0.34f, 138f * density), azure, light ? 0x1a : 0x22);
        setLobe(2, ox + 64f * density, oy + 230f * density, 130f * density, amber, light ? 0x18 : 0x1e);
      } else if (mode == SpectralAuraMode.FREE_OFFER_CARD) {
        setLobe(0, ox + w * 0.90f, oy + 16f * density, 126f * density, coral, light ? 0x18 : 0x20);
        setLobe(1, ox + w * 0.72f, oy + 12f * density, 118f * density, azure, light ? 0x14 : 0x1a);
      } else {
        setLobe(0, ox + 30f * density, oy + 10f * density, 124f * density, coral, light ? 0x22 : 0x28);
        setLobe(1, ox + w * 0.44f, oy + 4f * density, 120f * density, amber, light ? 0x1c : 0x20);
        setLobe(2, ox + w * 0.84f, oy + 14f * density, 130f * density, azure, light ? 0x1e : 0x20);
      }
    }

    private void setLobe(int idx, float cx, float cy, float r, int rgb, int peakAlpha) {
      lobeCx[idx] = cx;
      lobeCy[idx] = cy;
      lobeR[idx] = r;
      if (r <= 0.5f) {
        lobes[idx] = null;
        return;
      }
      int[] colors = new int[AURA_DECAYS.length];
      for (int i = 0; i < AURA_DECAYS.length; i++) {
        int a = Math.max(0, Math.min(255, Math.round(peakAlpha * AURA_DECAYS[i])));
        colors[i] = (a << 24) | (rgb & 0x00ffffff);
      }
      lobes[idx] = new RadialGradient(cx, cy, r, colors, AURA_STOPS, Shader.TileMode.CLAMP);
    }

    @Override
    public void draw(Canvas canvas) {
      if (getBounds().isEmpty()) return;
      if (fillPaint.getShader() != null) {
        fillPaint.setAlpha(drawableAlpha);
      } else {
        int baseSurfA = (Color.alpha(fillTopColor) * drawableAlpha) / 255;
        fillPaint.setAlpha(baseSurfA);
      }
      canvas.drawRoundRect(boundsF, radiusPx, radiusPx, fillPaint);

      int save = canvas.save();
      canvas.clipPath(clipPath);
      if (glowPaint.getShader() != null) {
        glowPaint.setAlpha(drawableAlpha);
        canvas.drawRect(boundsF.left, boundsF.top, boundsF.right, glowBottomPx, glowPaint);
      }
      lobePaint.setAlpha(drawableAlpha);
      for (int i = 0; i < lobeCount; i++) {
        if (lobes[i] == null) continue;
        lobePaint.setShader(lobes[i]);
        canvas.drawCircle(lobeCx[i], lobeCy[i], lobeR[i], lobePaint);
      }
      canvas.restoreToCount(save);

      if (strokeWidthPx > 0f && Color.alpha(outlineColor) > 0) {
        int strokeA = (Color.alpha(outlineColor) * drawableAlpha) / 255;
        strokePaint.setAlpha(strokeA);
        float strokeRadius = Math.max(0f, radiusPx - strokeWidthPx * 0.5f);
        canvas.drawRoundRect(strokeF, strokeRadius, strokeRadius, strokePaint);
      }
    }

    @Override
    public void getOutline(Outline outline) {
      Rect b = getBounds();
      if (!b.isEmpty()) outline.setRoundRect(b, radiusPx);
    }

    @Override
    public void setAlpha(int alpha) {
      drawableAlpha = alpha;
      invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
      fillPaint.setColorFilter(colorFilter);
      glowPaint.setColorFilter(colorFilter);
      lobePaint.setColorFilter(colorFilter);
      strokePaint.setColorFilter(colorFilter);
      invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
      return PixelFormat.TRANSLUCENT;
    }
  }

  /** Play Home dock translucent optical glass outer shell (light ceramic / dark obsidian). */
  static Drawable playNavDockShell(Context context, float radiusDp) {
    float density = context.getResources().getDisplayMetrics().density;
    float radiusPx = radiusDp * density;
    float strokePx = Math.max(1f, .75f * density);
    if (lightTheme) {
      return new OpticalGlassCapsuleDrawable(
          radiusPx,
          density,
          0xfdfefeff,
          0xf8f4f4f8,
          0xb8ffffff,
          strokePx,
          0x10111318,
          0x16111318);
    }
    return new OpticalGlassCapsuleDrawable(
        radiusPx,
        density,
        0xf71f1f25,
        0xf7131318,
        0,
        strokePx,
        0x30ffffff,
        0x10ffffff);
  }

  /**
   * 1:1 port of FlClash / prism_ui's {@code FloatingHeader}: holds a gentle ~90% veil across the
   * top band and eases out along 8 {@code Cubic(0.42, 0, 0.58, 1)} steps over a 16dp overhang past
   * the header bottom so scrolling content reads through softly with zero visible edge line.
   */
  static Drawable playFlClashHeaderScrim(
      int color, float overhangPx, float fadeStart) {
    final android.view.animation.PathInterpolator easeInOut =
        new android.view.animation.PathInterpolator(0.42f, 0f, 0.58f, 1f);
    final float maxAlpha = 0.90f;
    final int steps = 8;
    return new Drawable() {
      private final Paint paint = new Paint(Paint.DITHER_FLAG);

      @Override
      protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        int h = bounds.height();
        if (h <= 0) {
          paint.setShader(null);
          return;
        }
        float clampedOverhang = Math.max(0f, Math.min(overhangPx, h * 0.6f));
        float start = Math.max(0.05f, ((h - clampedOverhang) * fadeStart) / h);
        float[] stops = new float[steps + 2];
        int[] colors = new int[steps + 2];
        stops[0] = 0f;
        colors[0] = withAlpha(color, 0.96f);
        for (int i = 0; i <= steps; i++) {
          float t = i / (float) steps;
          stops[i + 1] = start + (1f - start) * t;
          float a = maxAlpha * (1f - easeInOut.getInterpolation(t));
          colors[i + 1] = withAlpha(color, a);
        }
        paint.setShader(
            new LinearGradient(
                0f, bounds.top, 0f, bounds.bottom, colors, stops, Shader.TileMode.CLAMP));
      }

      @Override
      public void draw(Canvas canvas) {
        if (paint.getShader() != null) canvas.drawRect(getBounds(), paint);
      }

      @Override
      public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
        invalidateSelf();
      }

      @Override
      public void setColorFilter(ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
        invalidateSelf();
      }

      @Override
      @SuppressWarnings("deprecation")
      public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
      }
    };
  }

  /**
   * Wraps {@code headerContent} with a FlClash-style floating translucent header scrim extending
   * {@code 16dp} past the bottom of {@code headerContent} (non-interactive overhang).
   */
  static FrameLayout wrapPlayFloatingHeader(
      Context context, View headerContent, int bgColor) {
    final int overhangPx = dp(context, 16);
    final View scrim = new View(context);
    scrim.setBackground(playFlClashHeaderScrim(bgColor, overhangPx, 0.36f));
    scrim.setClickable(false);
    scrim.setFocusable(false);
    scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    FrameLayout wrap =
        new FrameLayout(context) {
          @Override
          protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            measureChildWithMargins(headerContent, widthMeasureSpec, 0, heightMeasureSpec, 0);
            int w =
                MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY
                    ? MeasureSpec.getSize(widthMeasureSpec)
                    : headerContent.getMeasuredWidth();
            int contentH = headerContent.getMeasuredHeight();
            int totalH = contentH + overhangPx;
            scrim.measure(
                MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(totalH, MeasureSpec.EXACTLY));
            setMeasuredDimension(w, totalH);
          }
        };
    wrap.setClipChildren(false);
    wrap.setClipToPadding(false);
    wrap.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
    wrap.addView(headerContent, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
    return wrap;
  }

  /** Play Home dock active selection indicator (borderless recessed/lifted full pill). */
  static Drawable playNavDockIndicator(Context context, float radiusDp) {
    float density = context.getResources().getDisplayMetrics().density;
    float radiusPx = radiusDp * density;
    if (lightTheme) {
      return new OpticalGlassCapsuleDrawable(
          radiusPx, density, 0xffededf3, 0xffe4e4ec, 0, 0f, 0, 0);
    }
    return new OpticalGlassCapsuleDrawable(
        radiusPx,
        density,
        0xff2f2f38,
        0xff25252d,
        0,
        Math.max(1f, .75f * density),
        0x20ffffff,
        0x00ffffff);
  }

  /** Play Home/Editor specimen card / empty-favorites optical glass shell (ceramic / obsidian). */
  static Drawable playOpticalCardShell(Context context, float radiusDp) {
    return playOpticalGlassSurface(context, radiusDp, false);
  }

  /** Circular optical glass icon well (Settings rows & About links). */
  static GradientDrawable playOpticalIconWell(Context context) {
    GradientDrawable d = new GradientDrawable();
    d.setShape(GradientDrawable.OVAL);
    d.setColor(lightTheme ? 0xffefeff4 : 0xff222229);
    d.setStroke(Math.max(1, dp(context, .75f)), lightTheme ? 0x12111114 : 0x17ffffff);
    return d;
  }

  /** Circular optical glass mount around the SpektraLens glass-disc emblem. */
  static GradientDrawable playOpticalOrbHalo(Context context, boolean hero) {
    GradientDrawable d = new GradientDrawable();
    d.setShape(GradientDrawable.OVAL);
    d.setColor(lightTheme ? (hero ? 0xf2ffffff : 0xfff9f9fa) : (hero ? 0xf01c1c22 : 0xff16161b));
    d.setStroke(Math.max(1, dp(context, .75f)), lightTheme ? 0x17111114 : 0x26ffffff);
    return d;
  }

  /** Recessed neutral capsule pill (Clear, License, Version tag). */
  static GradientDrawable playOpticalWellPill(Context context, float radiusDp) {
    GradientDrawable d = shape(context, lightTheme ? 0xffefeff4 : 0xff222229, radiusDp, false);
    d.setStroke(Math.max(1, dp(context, .75f)), lightTheme ? 0x12111114 : 0x17ffffff);
    return d;
  }

  /** Opaque porcelain/obsidian warm-tinted fill for Play vermilion accent capsules. */
  static int playOpticalAccentPillFill() {
    return lightTheme
        ? UiPolishPolicy.PLAY_ACCENT_PILL_FILL_LIGHT
        : UiPolishPolicy.PLAY_ACCENT_PILL_FILL_DARK;
  }

  /** High-contrast vermilion ink paired with {@link #playOpticalAccentPillFill()}. */
  static int playOpticalAccentPillInk() {
    return lightTheme
        ? UiPolishPolicy.PLAY_ACCENT_PILL_INK_LIGHT
        : UiPolishPolicy.PLAY_ACCENT_PILL_INK_DARK;
  }

  /** Soft vermilion accent capsule (Free CTA price pill, Disclaimer chip, Version telemetry). */
  static GradientDrawable playOpticalAccentPill(Context context, float radiusDp) {
    GradientDrawable d = shape(context, playOpticalAccentPillFill(), radiusDp, false);
    d.setStroke(Math.max(1, dp(context, .75f)), ACCENT_BORDER);
    return d;
  }

  /** Wraps any optical card surface with a rounded RippleDrawable mask. */
  static Drawable playOpticalCardRipple(Context context, float radiusDp, Drawable base) {
    return new RippleDrawable(
        ColorStateList.valueOf(RIPPLE), base, shape(context, Color.WHITE, radiusDp, false));
  }

  /** Selected theme preview card keeping porcelain/obsidian gradient under vermilion outline. */
  static Drawable playOpticalSelectedCardShell(Context context, float radiusDp) {
    GradientDrawable ring = new GradientDrawable();
    ring.setColor(Color.TRANSPARENT);
    ring.setCornerRadius(dp(context, radiusDp));
    ring.setStroke(Math.max(1, dp(context, 1.75f)), GOLD);
    return new LayerDrawable(new Drawable[] {playOpticalCardShell(context, radiusDp), ring});
  }

  /** Play bottom-anchored optical glass deck (R24 top corners, flat 0dp bottom corners). */
  static Drawable playOpticalBottomDeck(Context context, float topRadiusDp) {
    return playOpticalGlassSurface(context, topRadiusDp, true);
  }

  /** Top edge color of {@link #playOpticalCardShell(Context, float)} for seamless scroll scrims. */
  static int playOpticalPanelTopColor() {
    return lightTheme ? 0xfffefeff : 0xff1e1e24;
  }

  /** Bottom edge color of {@link #playOpticalCardShell(Context, float)} for seamless scroll scrims. */
  static int playOpticalPanelBottomColor() {
    return lightTheme ? 0xfff4f4f8 : 0xff131318;
  }

  /** Translucent optical hairline color so dividers stay uniform over gradient glass cards. */
  static int playOpticalHairlineColor() {
    return lightTheme ? 0x12111114 : 0x14ffffff;
  }

  private static Drawable playOpticalGlassSurface(
      Context context, float radiusDp, boolean flatBottom) {
    float density = context.getResources().getDisplayMetrics().density;
    float radiusPx = radiusDp * density;
    float strokePx = Math.max(1f, .75f * density);
    if (lightTheme) {
      return new OpticalGlassCapsuleDrawable(
          radiusPx,
          density,
          0xfdfefeff,
          0xf8f4f4f8,
          0xb8ffffff,
          strokePx,
          0x10111318,
          flatBottom ? 0x05111318 : 0x16111318,
          flatBottom);
    }
    return new OpticalGlassCapsuleDrawable(
        radiusPx,
        density,
        0xf71e1e24,
        0xf7131318,
        0,
        strokePx,
        0x28ffffff,
        flatBottom ? 0x06ffffff : 0x0effffff,
        flatBottom);
  }

  /** Play editor Film/Paper outer optical track (recessed ceramic / obsidian rail). */
  static Drawable playEditorSegmentTrack(Context context, float radiusDp) {
    GradientDrawable d = shape(context, lightTheme ? 0xffe9e9ef : 0xff1c1c21, radiusDp, false);
    d.setStroke(Math.max(1, dp(context, .75f)), lightTheme ? 0x10000000 : 0x1cffffff);
    return d;
  }

  /** Play editor Film/Paper lifted optical glass active thumb inside segmented track. */
  static Drawable playEditorSegmentThumb(Context context, float radiusDp) {
    float density = context.getResources().getDisplayMetrics().density;
    float radiusPx = radiusDp * density;
    float strokePx = Math.max(1f, .75f * density);
    if (lightTheme) {
      return new OpticalGlassCapsuleDrawable(
          radiusPx, density, 0xffffffff, 0xfff8f8fc, 0xc0ffffff, strokePx, 0x10000000, 0x1c000000);
    }
    return new OpticalGlassCapsuleDrawable(
        radiusPx, density, 0xff2f2f38, 0xff25252d, 0, strokePx, 0x26ffffff, 0x06ffffff);
  }

  /** Play recessed optical well container inside glass panels (film tiles, curve stage, rows). */
  static GradientDrawable playOpticalPanelWell(Context context, float radiusDp) {
    GradientDrawable d = shape(context, lightTheme ? 0xffeaeaf0 : 0xff19191e, radiusDp, false);
    d.setStroke(Math.max(1, dp(context, .75f)), lightTheme ? 0x14000000 : 0x1effffff);
    return d;
  }

  /** Play full-pill slider value readout capsule with non-zero & active highlight states. */
  static GradientDrawable playSliderValuePill(Context context, boolean edited, boolean active) {
    GradientDrawable bg = shape(context, 0, UiPolishPolicy.PLAY_SLIDER_VAL_R_DP, false);
    stylePlaySliderValuePill(bg, edited, active, Math.max(1, dp(context, .75f)));
    return bg;
  }

  static void stylePlaySliderValuePill(
      GradientDrawable bg, boolean edited, boolean active, int strokePx) {
    if (bg == null) return;
    bg.setColor(playSliderValueFill(edited, active));
    bg.setStroke(strokePx, playSliderValueStroke(edited, active));
  }

  static int playSliderValueFill(boolean edited, boolean active) {
    return (active || edited) ? ACCENT_SOFT : (lightTheme ? 0x0e14161d : 0x12ffffff);
  }

  static int playSliderValueStroke(boolean edited, boolean active) {
    if (active) return ACCENT_BORDER;
    return edited ? withAlpha(GOLD, lightTheme ? .22f : .30f) : Color.TRANSPARENT;
  }

  static int playSliderValueInk(boolean edited, boolean active) {
    return (edited || active) ? GOLD : (lightTheme ? 0xff444955 : 0xffc0c4ce);
  }

  /** Play Home empty welcome card surface with soft top and body-edge spectral diffusion wash. */
  static Drawable playOpticalWelcomeSurface(Context context, float radiusDp) {
    return proSpectralSurface(context, radiusDp, true, SpectralAuraMode.HOME_WELCOME);
  }

  /** Borderless full-pill format badge background for Play specimen cards (JPG / RAW / DNG). */
  static GradientDrawable playFormatBadgeBg(Context context, boolean rawFormat) {
    int fill;
    if (lightTheme) {
      fill = rawFormat ? 0x1cc83422 : 0xffeaeaf0;
    } else {
      fill = rawFormat ? 0x2ef0523d : 0xff23232a;
    }
    return shape(context, fill, 10f, false);
  }

  /** High-contrast header format pill over the #ECECEF / #0A0A0B editor top bar. */
  static GradientDrawable playHeaderFormatBadgeBg(Context context, boolean rawFormat) {
    if (lightTheme && !rawFormat) {
      return shape(context, 0xffdfdfe6, 10f, false);
    }
    return playFormatBadgeBg(context, rawFormat);
  }

  /** Format badge ink color paired with {@link #playFormatBadgeBg(Context, boolean)}. */
  static int playFormatBadgeInk(boolean rawFormat) {
    if (lightTheme) {
      return rawFormat ? 0xffc83422 : 0xff5a5a64;
    }
    return rawFormat ? 0xffff7866 : 0xffb3b3be;
  }

  /**
   * Styles a 48dp R24 full-pill action button inside Play Home's floating selection action dock,
   * preserving single-line autoSize fit across 5 locales and crisp disabled contrast.
   */
  static void playDockActionButton(TextView view, boolean primary, boolean danger) {
    Context context = view.getContext();
    float radiusDp = 24f;
    Drawable enabledBg;
    int enabledInk;
    if (danger) {
      enabledBg = shape(context, UiPolishPolicy.PLAY_MODAL_DANGER_FILL, radiusDp, false);
      enabledInk = Color.WHITE;
    } else if (primary) {
      enabledBg = shape(context, PRIMARY, radiusDp, false);
      enabledInk = ON_PRIMARY;
    } else {
      enabledBg = playNavDockIndicator(context, radiusDp);
      enabledInk = INK;
    }
    Drawable disabledBg = shape(context, CONTROL, radiusDp, false);
    StateListDrawable states = new StateListDrawable();
    states.addState(new int[] {-android.R.attr.state_enabled}, disabledBg);
    states.addState(new int[] {}, enabledBg);
    Drawable mask = shape(context, Color.WHITE, radiusDp, false);
    view.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE), states, mask));
    view.setTextColor(
        new ColorStateList(
            new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
            new int[] {DISABLED, enabledInk}));
    setTypeface(view, primary || danger ? FONT_BOLD : FONT_SEMIBOLD);
    view.setIncludeFontPadding(false);
    view.setGravity(Gravity.CENTER);
    view.setSingleLine(true);
    view.setEllipsize(null);
    view.setPadding(dp(context, 10), 0, dp(context, 10), 0);
    view.setAutoSizeTextTypeUniformWithConfiguration(
        11, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
  }

  /**
   * Soft-danger R24 pill used for Play Home's manage-mode delete button beside the primary export
   * button so destructive delete stays clearly secondary and never fights visually with export.
   */
  static void playDockSoftDangerButton(TextView view) {
    Context context = view.getContext();
    float radiusDp = 24f;
    GradientDrawable enabledBg = shape(context, ACCENT_SOFT, radiusDp, false);
    enabledBg.setStroke(Math.max(1, dp(context, 1f)), ACCENT_BORDER);
    Drawable disabledBg = shape(context, CONTROL, radiusDp, false);
    StateListDrawable states = new StateListDrawable();
    states.addState(new int[] {-android.R.attr.state_enabled}, disabledBg);
    states.addState(new int[] {}, enabledBg);
    Drawable mask = shape(context, Color.WHITE, radiusDp, false);
    view.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE), states, mask));
    view.setTextColor(
        new ColorStateList(
            new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
            new int[] {DISABLED, DANGER}));
    setTypeface(view, FONT_BOLD);
    view.setIncludeFontPadding(false);
    view.setGravity(Gravity.CENTER);
    view.setSingleLine(true);
    view.setEllipsize(null);
    view.setPadding(dp(context, 10), 0, dp(context, 10), 0);
    view.setAutoSizeTextTypeUniformWithConfiguration(
        11, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
  }

  private static final class OpticalGlassCapsuleDrawable extends Drawable {
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF boundsF = new RectF();
    private final RectF strokeF = new RectF();
    private final Path boundsClip = new Path();
    private final Path glowClip = new Path();
    private final Path strokePath = new Path();
    private final float radiusPx;
    private final float density;
    private final int fillTop;
    private final int fillBottom;
    private final int topGlowColor;
    private final float strokeWidthPx;
    private final int strokeTop;
    private final int strokeBottom;
    private final boolean flatBottom;
    private final float[] cornerRadii = new float[8];
    private float resolvedRadiusPx;
    private float strokeRadiusPx;
    private float glowBottomPx;
    private int drawableAlpha = 255;

    OpticalGlassCapsuleDrawable(
        float radiusPx,
        float density,
        int fillTop,
        int fillBottom,
        int topGlowColor,
        float strokeWidthPx,
        int strokeTop,
        int strokeBottom) {
      this(
          radiusPx,
          density,
          fillTop,
          fillBottom,
          topGlowColor,
          strokeWidthPx,
          strokeTop,
          strokeBottom,
          false);
    }

    OpticalGlassCapsuleDrawable(
        float radiusPx,
        float density,
        int fillTop,
        int fillBottom,
        int topGlowColor,
        float strokeWidthPx,
        int strokeTop,
        int strokeBottom,
        boolean flatBottom) {
      this.radiusPx = radiusPx;
      this.density = density;
      this.fillTop = fillTop;
      this.fillBottom = fillBottom;
      this.topGlowColor = topGlowColor;
      this.strokeWidthPx = strokeWidthPx;
      this.strokeTop = strokeTop;
      this.strokeBottom = strokeBottom;
      this.flatBottom = flatBottom;
      fillPaint.setStyle(Paint.Style.FILL);
      glowPaint.setStyle(Paint.Style.FILL);
      strokePaint.setStyle(Paint.Style.STROKE);
      strokePaint.setStrokeWidth(strokeWidthPx);
    }

    private void setRadii(float r) {
      cornerRadii[0] = cornerRadii[1] = cornerRadii[2] = cornerRadii[3] = r;
      float bot = flatBottom ? 0f : r;
      cornerRadii[4] = cornerRadii[5] = cornerRadii[6] = cornerRadii[7] = bot;
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
      super.onBoundsChange(bounds);
      int w = bounds.width();
      int h = bounds.height();
      if (w <= 0 || h <= 0) {
        fillPaint.setShader(null);
        glowPaint.setShader(null);
        strokePaint.setShader(null);
        return;
      }
      boundsF.set(bounds);
      resolvedRadiusPx = Math.min(radiusPx, Math.min(w, h) * 0.5f);
      if (flatBottom) {
        setRadii(resolvedRadiusPx);
        boundsClip.rewind();
        boundsClip.addRoundRect(boundsF, cornerRadii, Path.Direction.CW);
      }
      fillPaint.setShader(
          new LinearGradient(
              0f, boundsF.top, 0f, boundsF.bottom, fillTop, fillBottom, Shader.TileMode.CLAMP));

      if (topGlowColor != 0) {
        float inset = strokeWidthPx;
        float glowSpan = Math.min(h - inset, Math.max(6f, 8f * density));
        strokeF.set(
            boundsF.left + inset,
            boundsF.top + inset,
            boundsF.right - inset,
            boundsF.bottom - (flatBottom ? 0f : inset));
        float innerR = Math.max(0f, resolvedRadiusPx - inset);
        glowClip.rewind();
        if (flatBottom) {
          setRadii(innerR);
          glowClip.addRoundRect(strokeF, cornerRadii, Path.Direction.CW);
        } else {
          glowClip.addRoundRect(strokeF, innerR, innerR, Path.Direction.CW);
        }
        glowBottomPx = strokeF.top + glowSpan;
        glowPaint.setShader(
            new LinearGradient(
                0f,
                strokeF.top,
                0f,
                glowBottomPx,
                topGlowColor,
                topGlowColor & 0x00ffffff,
                Shader.TileMode.CLAMP));
      } else {
        glowPaint.setShader(null);
      }

      if (strokeWidthPx > 0f) {
        float halfStroke = strokeWidthPx * 0.5f;
        strokeF.set(
            boundsF.left + halfStroke,
            boundsF.top + halfStroke,
            boundsF.right - halfStroke,
            boundsF.bottom - (flatBottom ? -strokeWidthPx : halfStroke));
        strokeRadiusPx = Math.max(0f, resolvedRadiusPx - halfStroke);
        if (flatBottom) {
          setRadii(strokeRadiusPx);
          strokePath.rewind();
          strokePath.addRoundRect(strokeF, cornerRadii, Path.Direction.CW);
        }
        strokePaint.setShader(
            new LinearGradient(
                0f, strokeF.top, 0f, strokeF.bottom, strokeTop, strokeBottom, Shader.TileMode.CLAMP));
      } else {
        strokePaint.setShader(null);
      }
    }

    @Override
    public void draw(Canvas canvas) {
      if (getBounds().isEmpty() || fillPaint.getShader() == null) return;
      fillPaint.setAlpha(drawableAlpha);
      if (flatBottom) canvas.drawPath(boundsClip, fillPaint);
      else canvas.drawRoundRect(boundsF, resolvedRadiusPx, resolvedRadiusPx, fillPaint);

      if (glowPaint.getShader() != null) {
        int save = canvas.save();
        canvas.clipPath(glowClip);
        glowPaint.setAlpha(drawableAlpha);
        canvas.drawRect(boundsF.left, boundsF.top, boundsF.right, glowBottomPx, glowPaint);
        canvas.restoreToCount(save);
      }

      if (strokeWidthPx > 0f && strokePaint.getShader() != null) {
        strokePaint.setAlpha(drawableAlpha);
        if (flatBottom) {
          int save = canvas.save();
          canvas.clipRect(boundsF);
          canvas.drawPath(strokePath, strokePaint);
          canvas.restoreToCount(save);
        } else {
          canvas.drawRoundRect(strokeF, strokeRadiusPx, strokeRadiusPx, strokePaint);
        }
      }
    }

    @Override
    public void getOutline(Outline outline) {
      Rect b = getBounds();
      if (!b.isEmpty()) {
        float r = Math.min(radiusPx, Math.min(b.width(), b.height()) * 0.5f);
        if (flatBottom) {
          outline.setRoundRect(b.left, b.top, b.right, b.bottom + Math.round(r), r);
        } else {
          outline.setRoundRect(b, r);
        }
      }
    }

    @Override
    public void setAlpha(int alpha) {
      drawableAlpha = alpha;
      invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
      fillPaint.setColorFilter(colorFilter);
      glowPaint.setColorFilter(colorFilter);
      strokePaint.setColorFilter(colorFilter);
      invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
      return PixelFormat.TRANSLUCENT;
    }
  }

  static TextView proMicroBadge(Context context, String label, float textSizeSp) {
    TextView badge = new TextView(context);
    badge.setText(label);
    badge.setTextSize(textSizeSp);
    badge.setTextColor(playOpticalAccentPillInk());
    setTypeface(badge, FONT_BOLD);
    badge.setLetterSpacing(.04f);
    badge.setSingleLine(true);
    badge.setGravity(Gravity.CENTER);
    badge.setIncludeFontPadding(false);
    badge.setPadding(dp(context, 6f), dp(context, 2.5f), dp(context, 6f), dp(context, 2.5f));
    GradientDrawable bg;
    bg = playOpticalAccentPill(context, 5f);
    badge.setBackground(bg);
    return badge;
  }

  /**
   * High-contrast corner Pro tag (10sp Bold) for locked Play film previews, sized cleanly above
   * legacy 7.5-8.5sp micro labels so it stays legible across dark and bright emulsions.
   */
  static TextView playProCornerTag(Context context, String label) {
    TextView tag = new TextView(context);
    tag.setText(label);
    tag.setTextSize(8.5f);
    tag.setTextColor(0xfff8f8fa);
    setTypeface(tag, FONT_BOLD);
    tag.setLetterSpacing(.05f);
    tag.setSingleLine(true);
    tag.setGravity(Gravity.CENTER);
    tag.setIncludeFontPadding(false);
    tag.setPadding(dp(context, 4.5f), dp(context, 1.5f), dp(context, 4.5f), dp(context, 1.5f));
    GradientDrawable bg = shape(context, 0xcc14161d, 4.5f, false);
    bg.setStroke(Math.max(1, dp(context, .5f)), 0x38ffffff);
    tag.setBackground(bg);
    return tag;
  }

  /**
   * Pixel-exact concentric filled rounded-rect specimen mat for Play Film & Border tiles.
   * Draws pure filled layers (no {@link GradientDrawable#setStroke}) so selected vermilion rings
   * and unselected ceramic/obsidian mats share 100% identical R14 outer and R11 inner curvature
   * with zero corner-bleed across fractional display densities.
   */
  static android.graphics.drawable.Drawable playSpecimenMat(
      Context context, boolean selected) {
    final float d = context.getResources().getDisplayMetrics().density;
    final float outerR = UiPolishPolicy.PLAY_FILM_TILE_R_DP * d;
    final boolean light = isLight();
    final int outerColor = selected ? GOLD : (light ? 0x1e111113 : 0x28ffffff);
    final int innerMatColor = light ? 0xffffffff : (selected ? 0xff1c1e26 : 0xff1e212b);
    final float ringInset = selected ? (2f * d) : Math.max(1f, 0.75f * d);
    return new android.graphics.drawable.Drawable() {
      private final android.graphics.Paint p =
          new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
      private final android.graphics.RectF rect = new android.graphics.RectF();

      @Override
      public void draw(android.graphics.Canvas canvas) {
        android.graphics.Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) return;
        p.setStyle(android.graphics.Paint.Style.FILL);
        rect.set(b.left, b.top, b.right, b.bottom);
        p.setColor(outerColor);
        canvas.drawRoundRect(rect, outerR, outerR, p);

        rect.set(
            b.left + ringInset,
            b.top + ringInset,
            b.right - ringInset,
            b.bottom - ringInset);
        float innerR = Math.max(0f, outerR - ringInset);
        p.setColor(innerMatColor);
        canvas.drawRoundRect(rect, innerR, innerR, p);
      }

      @Override
      public void getOutline(android.graphics.Outline outline) {
        android.graphics.Rect b = getBounds();
        outline.setRoundRect(b, outerR);
      }

      @Override
      public void setAlpha(int alpha) {
        p.setAlpha(alpha);
      }

      @Override
      public void setColorFilter(android.graphics.ColorFilter colorFilter) {
        p.setColorFilter(colorFilter);
      }

      @Override
      @SuppressWarnings("deprecation")
      public int getOpacity() {
        return android.graphics.PixelFormat.TRANSLUCENT;
      }
    };
  }

  /**
   * Styles a TextView as an icon-only button backed by a centered vector layer inside
   * a larger hit box (`insetDp`), keeping TextView subclasses intact for existing view contracts.
   */
  static void stylePlayIconButton(
      TextView view,
      int iconResId,
      int iconDp,
      float radiusDp,
      int fillColor,
      int tintColor,
      boolean outline,
      int insetDp) {
    Context context = view.getContext();
    view.setText("");
    view.setPadding(0, 0, 0, 0);
    view.setGravity(Gravity.CENTER);
    view.setSingleLine(true);
    view.setIncludeFontPadding(false);
    view.setFocusable(true);
    view.setClickable(true);
    view.setMinWidth(0);
    view.setMinHeight(0);
    view.setMinimumWidth(0);
    view.setMinimumHeight(0);

    boolean outlined = outline && fillColor != Color.TRANSPARENT && fillColor != PRIMARY;
    Drawable base =
        layerIconCircleDrawable(
            context, iconResId, iconDp, radiusDp, fillColor, tintColor, outlined, insetDp);
    Drawable disabled =
        layerIconCircleDrawable(
            context,
            iconResId,
            iconDp,
            radiusDp,
            fillColor == Color.TRANSPARENT ? Color.TRANSPARENT : CONTROL,
            DISABLED,
            false,
            insetDp);
    StateListDrawable states = new StateListDrawable();
    states.addState(new int[] {-android.R.attr.state_enabled}, disabled);
    states.addState(new int[] {}, base);

    Drawable maskShape = shape(context, Color.WHITE, radiusDp, false);
    Drawable mask =
        insetDp > 0
            ? new InsetDrawable(maskShape, dp(context, insetDp))
            : maskShape;
    view.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE), states, mask));
  }

  /**
   * Styles a Play icon-only TextView using the translucent ceramic/obsidian optical glass circle
   * matching the Home floating dock, inset inside a >=44dp touch target (`insetDp`).
   */
  static void stylePlayOpticalCircleButton(
      TextView view, int iconResId, int iconDp, int tintColor, int insetDp) {
    stylePlayOpticalCircleButton(
        view, iconResId, iconDp, UiPolishPolicy.PLAY_TOP_BTN_R_DP, tintColor, insetDp);
  }

  static void stylePlayOpticalCircleButton(
      TextView view, int iconResId, int iconDp, float radiusDp, int tintColor, int insetDp) {
    Context context = view.getContext();
    view.setText("");
    view.setPadding(0, 0, 0, 0);
    view.setGravity(Gravity.CENTER);
    view.setSingleLine(true);
    view.setIncludeFontPadding(false);
    view.setFocusable(true);
    view.setClickable(true);
    view.setMinWidth(0);
    view.setMinHeight(0);
    view.setMinimumWidth(0);
    view.setMinimumHeight(0);

    Drawable bg = playNavDockShell(context, radiusDp);
    Drawable icon = context.getDrawable(iconResId);
    if (icon != null) {
      icon = icon.mutate();
      icon.setTint(tintColor);
    } else {
      icon = new ColorDrawable(Color.TRANSPARENT);
    }
    LayerDrawable enabled = new LayerDrawable(new Drawable[] {bg, icon});
    if (insetDp > 0) {
      int insetPx = dp(context, insetDp);
      enabled.setLayerInset(0, insetPx, insetPx, insetPx, insetPx);
    }
    int iconPx = dp(context, iconDp);
    enabled.setLayerSize(1, iconPx, iconPx);
    enabled.setLayerGravity(1, Gravity.CENTER);

    Drawable disabled =
        layerIconCircleDrawable(
            context, iconResId, iconDp, radiusDp, CONTROL, DISABLED, false, insetDp);
    StateListDrawable states = new StateListDrawable();
    states.addState(new int[] {-android.R.attr.state_enabled}, disabled);
    states.addState(new int[] {}, enabled);

    Drawable maskShape = shape(context, Color.WHITE, radiusDp, false);
    Drawable mask =
        insetDp > 0 ? new InsetDrawable(maskShape, dp(context, insetDp)) : maskShape;
    view.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE), states, mask));
  }

  /**
   * Optical glass full-pill action background for Play selection header capsules (36dp visual pill
   * centered inside a 44dp vertical touch target via `insetVerticalDp`).
   */
  static Drawable playOpticalCapsuleAction(
      Context context, float radiusDp, int insetVerticalDp) {
    Drawable base = playNavDockShell(context, radiusDp);
    Drawable mask = shape(context, Color.WHITE, radiusDp, false);
    RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(RIPPLE), base, mask);
    return insetVerticalDp > 0
        ? new InsetDrawable(
            ripple, 0, dp(context, insetVerticalDp), 0, dp(context, insetVerticalDp))
        : ripple;
  }

  /**
   * Decodes the SpektraLens glass-disc emblem with hardware mipmaps and bilinear/trilinear
   * filtering enabled so downsampling to 24-28dp stays razor-smooth at every screen density.
   */
  static Drawable brandOrbDrawable(Context context) {
    Bitmap bmp = cachedBrandLogo;
    if (bmp == null || bmp.isRecycled()) {
      BitmapFactory.Options opts = new BitmapFactory.Options();
      opts.inScaled = false;
      opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
      bmp =
          BitmapFactory.decodeResource(
              context.getResources(), R.drawable.ic_spektra_film_s_logo, opts);
      if (bmp == null) return null;
      bmp.setHasMipMap(true);
      cachedBrandLogo = bmp;
    }
    BitmapDrawable drawable = new BitmapDrawable(context.getResources(), bmp);
    drawable.setFilterBitmap(true);
    drawable.setAntiAlias(true);
    return drawable;
  }

  private static LayerDrawable layerIconCircleDrawable(
      Context context,
      int iconResId,
      int iconDp,
      float radiusDp,
      int fillColor,
      int tintColor,
      boolean outline,
      int insetDp) {
    Drawable bg = shape(context, fillColor, radiusDp, outline);
    Drawable icon = context.getDrawable(iconResId);
    if (icon != null) {
      icon = icon.mutate();
      icon.setTint(tintColor);
    } else {
      icon = new ColorDrawable(Color.TRANSPARENT);
    }
    LayerDrawable layer = new LayerDrawable(new Drawable[] {bg, icon});
    if (insetDp > 0) {
      int insetPx = dp(context, insetDp);
      layer.setLayerInset(0, insetPx, insetPx, insetPx, insetPx);
    }
    int sizePx = dp(context, iconDp);
    layer.setLayerSize(1, sizePx, sizePx);
    layer.setLayerGravity(1, Gravity.CENTER);
    return layer;
  }

  /** Creates an inline tinted vector drawable scaled accurately in dp for TextView compound icons. */
  static Drawable inlineVectorIcon(Context context, int iconResId, int sizeDp, int tintColor) {
    Drawable icon = context.getDrawable(iconResId);
    if (icon == null) return null;
    Drawable d = icon.mutate();
    int sizePx = dp(context, sizeDp);
    d.setBounds(0, 0, sizePx, sizePx);
    d.setTint(tintColor);
    return d;
  }

  /** Precision grouped capsule container: optical glass in Play, 1px hairline in Direct. */
  static Drawable groupedCapsuleBg(Context context, float radiusDp) {
    return playNavDockShell(context, radiusDp);
  }

  /** Derive the outline from the final drawable bounds, including any navigation insets. */
  private static final class PillDrawable extends GradientDrawable {
    @Override
    protected void onBoundsChange(Rect bounds) {
      super.onBoundsChange(bounds);
      setCornerRadius(Math.min(bounds.width(), bounds.height()) / 2f);
    }
  }

  static ImageButton iconButton(Context context, int drawable, String description, int tint) {
    ImageButton view = new ImageButton(context);
    view.setImageResource(drawable);
    view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
    view.setPadding(dp(context, 8), dp(context, 8), dp(context, 8), dp(context, 8));
    view.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(RIPPLE), null, shape(context, Color.WHITE, R_SMALL, false)));
    view.setImageTintList(ColorStateList.valueOf(tint));
    view.setContentDescription(description);
    view.setMinimumWidth(0);
    view.setMinimumHeight(0);
    return view;
  }

  static void surface(View view, int color, float radius) {
    surface(view, color, radius, true);
  }

  /**
   * Soft optical elevation for Play surfaces: tints Android's default black ambient/spot shadow to
   * a whisper-light cool slate on Studio White so white cards and buttons never show harsh dark
   * halos on real phones.
   */
  static void applyPlayElevation(View view, float lightDp, float darkDp) {
    if (view == null) return;
    float dpVal = lightTheme ? lightDp : darkDp;
    applyPlayElevationPx(view, dpVal <= 0f ? 0f : dpVal * view.getResources().getDisplayMetrics().density);
  }

  static void applyPlayElevationPx(View view, float elevationPx) {
    if (view == null) return;
    view.setElevation(Math.max(0f, elevationPx));
    if (Build.VERSION.SDK_INT >= 28) {
      if (lightTheme) {
        view.setOutlineAmbientShadowColor(0x2014161e);
        view.setOutlineSpotShadowColor(0x3414161e);
      } else {
        view.setOutlineAmbientShadowColor(0x55000000);
        view.setOutlineSpotShadowColor(0x90000000);
      }
    }
  }

  static void surface(View view, int color, float radius, boolean outline) {
    view.setBackground(shape(view.getContext(), color, radius, outline));
    view.setClipToOutline(true);
    applyPlayElevation(view, 1f, 2f);
  }

  // 9-stop C1-continuous perceptual scrim curve: solid at the clip edge to hide hard cuts,
  // decaying rapidly through the middle and tapering asymptotically to 0 to eliminate Mach bands.
  private static final float[] SCRIM_STOPS = {
    0.00f, 0.08f, 0.20f, 0.34f, 0.50f, 0.66f, 0.80f, 0.92f, 1.00f
  };
  private static final float[] SCRIM_ALPHAS = {
    1.00f, 0.95f, 0.78f, 0.54f, 0.31f, 0.145f, 0.052f, 0.012f, 0.00f
  };

  static Drawable easedScrim(int color, boolean fromTop) {
    return easedScrim(color, fromTop, 1f);
  }

  static Drawable easedScrim(int color, boolean fromTop, float maxAlpha) {
    return new EasedScrimDrawable(color, fromTop, maxAlpha);
  }

  private static final class EasedScrimDrawable extends Drawable {
    private final Paint paint = new Paint(Paint.DITHER_FLAG);
    private final int[] colors = new int[SCRIM_ALPHAS.length];
    private final boolean fromTop;
    private int drawableAlpha = 255;

    EasedScrimDrawable(int color, boolean fromTop, float maxAlpha) {
      this.fromTop = fromTop;
      float scale = Math.max(0f, Math.min(1f, maxAlpha));
      for (int i = 0; i < SCRIM_ALPHAS.length; i++) {
        colors[i] = withAlpha(color, SCRIM_ALPHAS[i] * scale);
      }
      paint.setDither(true);
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
      super.onBoundsChange(bounds);
      int h = bounds.height();
      if (h <= 0) {
        paint.setShader(null);
        return;
      }
      float y0 = fromTop ? bounds.top : bounds.bottom;
      float y1 = fromTop ? bounds.bottom : bounds.top;
      paint.setShader(
          new LinearGradient(0f, y0, 0f, y1, colors, SCRIM_STOPS, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(Canvas canvas) {
      if (paint.getShader() == null) return;
      paint.setAlpha(drawableAlpha);
      canvas.drawRect(getBounds(), paint);
    }

    @Override
    public void setAlpha(int alpha) {
      drawableAlpha = alpha;
      invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
      paint.setColorFilter(colorFilter);
      invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
      return PixelFormat.TRANSLUCENT;
    }
  }

  private static float smoothstep(float distancePx, float rampPx) {
    if (distancePx <= 0f) return 0f;
    float t = Math.min(1f, distancePx / rampPx);
    return t * t * (3f - 2f * t);
  }

  /** Suppresses native & OEM transient scrollbars (including ColorOS auto-awakened edge bars). */
  static void hideScrollBars(View view) {
    if (view == null) return;
    view.setVerticalScrollBarEnabled(false);
    view.setHorizontalScrollBarEnabled(false);
    view.setScrollbarFadingEnabled(false);
    view.setScrollBarSize(0);
    view.setVerticalScrollbarThumbDrawable(new ColorDrawable(Color.TRANSPARENT));
    view.setVerticalScrollbarTrackDrawable(null);
    view.setHorizontalScrollbarThumbDrawable(new ColorDrawable(Color.TRANSPARENT));
    view.setHorizontalScrollbarTrackDrawable(null);
  }

  /**
   * Attaches non-interactive eased gradient scrims to the top and/or bottom of a scrollable
   * viewport so scrolling content melts naturally under fixed headers and footers without visible
   * gradient edge lines. Tracks pixel scroll distance on both ScrollView and AbsListView.
   */
  static void attachScrollFade(
      FrameLayout host, View scroller, int fadeColor, int topDp, int bottomDp) {
    hideScrollBars(scroller);
    Context context = host.getContext();
    final View topFade;
    if (topDp > 0) {
      topFade = new View(context);
      topFade.setBackground(easedScrim(fadeColor, true));
      topFade.setClickable(false);
      topFade.setFocusable(false);
      topFade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      topFade.setAlpha(0f);
      host.addView(topFade, new FrameLayout.LayoutParams(-1, dp(context, topDp), Gravity.TOP));
    } else {
      topFade = null;
    }
    final View bottomFade;
    if (bottomDp > 0) {
      bottomFade = new View(context);
      bottomFade.setBackground(easedScrim(fadeColor, false));
      bottomFade.setClickable(false);
      bottomFade.setFocusable(false);
      bottomFade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      bottomFade.setAlpha(0f);
      host.addView(
          bottomFade, new FrameLayout.LayoutParams(-1, dp(context, bottomDp), Gravity.BOTTOM));
    } else {
      bottomFade = null;
    }
    if (topFade == null && bottomFade == null) return;
    final float rampPx = Math.max(1f, dp(context, 36));
    final Runnable update =
        () -> {
          if (topFade != null) {
            float target;
            if (scroller instanceof ScrollView) {
              target = smoothstep(scroller.getScrollY(), rampPx);
            } else if (scroller instanceof AbsListView) {
              AbsListView list = (AbsListView) scroller;
              if (list.getChildCount() == 0) {
                target = 0f;
              } else if (list.getFirstVisiblePosition() > 0) {
                target = 1f;
              } else {
                int scrolled = list.getPaddingTop() - list.getChildAt(0).getTop();
                target = smoothstep(scrolled, rampPx);
              }
            } else {
              target = scroller.canScrollVertically(-1) ? 1f : 0f;
            }
            if (Math.abs(topFade.getAlpha() - target) > .008f) topFade.setAlpha(target);
          }
          if (bottomFade != null) {
            float target;
            if (scroller instanceof ScrollView && ((ViewGroup) scroller).getChildCount() > 0) {
              View child = ((ViewGroup) scroller).getChildAt(0);
              int rem =
                  child.getHeight()
                      + scroller.getPaddingTop()
                      + scroller.getPaddingBottom()
                      - scroller.getHeight()
                      - scroller.getScrollY();
              target = smoothstep(rem, rampPx);
            } else if (scroller instanceof AbsListView) {
              AbsListView list = (AbsListView) scroller;
              int count = list.getChildCount();
              if (count == 0) {
                target = 0f;
              } else if (list.getLastVisiblePosition() < list.getCount() - 1) {
                target = 1f;
              } else {
                View last = list.getChildAt(count - 1);
                int rem = last.getBottom() - (list.getHeight() - list.getPaddingBottom());
                target = smoothstep(rem, rampPx);
              }
            } else {
              target = scroller.canScrollVertically(1) ? 1f : 0f;
            }
            if (Math.abs(bottomFade.getAlpha() - target) > .008f) bottomFade.setAlpha(target);
          }
        };
    final ViewTreeObserver.OnScrollChangedListener scrollListener = update::run;
    scroller.addOnAttachStateChangeListener(
        new View.OnAttachStateChangeListener() {
          @Override
          public void onViewAttachedToWindow(View v) {
            v.getViewTreeObserver().addOnScrollChangedListener(scrollListener);
            v.post(update);
          }

          @Override
          public void onViewDetachedFromWindow(View v) {
            v.getViewTreeObserver().removeOnScrollChangedListener(scrollListener);
          }
        });
    if (scroller.isAttachedToWindow()) {
      scroller.getViewTreeObserver().addOnScrollChangedListener(scrollListener);
    }
    scroller.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> v.post(update));
    if (scroller instanceof ScrollView && ((ViewGroup) scroller).getChildCount() > 0) {
      ((ViewGroup) scroller)
          .getChildAt(0)
          .addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> scroller.post(update));
    }
    scroller.post(update);
  }

  static FrameLayout wrapScrollFade(
      Context context,
      View scroller,
      int fadeColor,
      int topDp,
      int bottomDp,
      boolean wrapContent) {
    FrameLayout wrap = new FrameLayout(context);
    wrap.addView(scroller, new FrameLayout.LayoutParams(-1, wrapContent ? -2 : -1));
    attachScrollFade(wrap, scroller, fadeColor, topDp, bottomDp);
    return wrap;
  }

  static void action(TextView view, int color, int fill, float radius) {
    action(view, color, fill, radius, false);
  }

  /** Precision Instrument button action: crisp chamfered R12 geometry with hairline outline on secondary fills. */
  static void pillAction(TextView view, int color, int fill) {
    action(view, color, fill, R_BUTTON, false);
  }

  private static void action(TextView view, int color, int fill, float radius, boolean pill) {
    Context context = view.getContext();
    boolean secondaryOutline =
        fill != Color.TRANSPARENT && fill != PRIMARY && fill != GOLD && fill != DANGER;
    StateListDrawable states = new StateListDrawable();
    states.addState(
        new int[] {-android.R.attr.state_enabled},
        actionShape(
            context,
            fill == Color.TRANSPARENT ? Color.TRANSPARENT : CONTROL,
            radius,
            pill,
            false));
    states.addState(new int[] {}, actionShape(context, fill, radius, pill, secondaryOutline));
    view.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(RIPPLE),
            states,
            actionShape(context, Color.WHITE, radius, pill, false)));
    view.setTextColor(
        new ColorStateList(
            new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
            new int[] {DISABLED, color}));
    setTypeface(view, FONT_REGULAR);
    view.setIncludeFontPadding(false);
    view.addOnLayoutChangeListener(
        (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
          ViewGroup.LayoutParams params = v.getLayoutParams();
          if (params == null || params.width != ViewGroup.LayoutParams.WRAP_CONTENT) return;
          int minimum = Math.round(v.getHeight() * .34f);
          int current = Math.max(v.getPaddingLeft(), v.getPaddingRight());
          if (current >= minimum) return;
          CharSequence label = view.getText();
          int text =
              label == null
                  ? 0
                  : (int) Math.ceil(view.getPaint().measureText(label.toString()));
          int spare = Math.max(0, (v.getWidth() - text) / 2 - 1);
          int horizontal = Math.min(minimum, Math.max(current, spare));
          if (horizontal <= current) return;
          v.setPadding(horizontal, v.getPaddingTop(), horizontal, v.getPaddingBottom());
        });
    view.setFocusable(true);
    view.setClickable(true);
  }

  private static GradientDrawable actionShape(
      Context context, int color, float radius, boolean pill, boolean outline) {
    return pill ? pill(context, color, outline) : shape(context, color, radius, outline);
  }

  static void field(EditText input) {
    input.setTextColor(INK);
    input.setHintTextColor(MUTED);
    input.setTextSize(16);
    input.setPadding(dp(input.getContext(), 14), 0, dp(input.getContext(), 14), 0);
    input.setBackground(shape(input.getContext(), FIELD, R_SMALL, true));
    input.setBackgroundTintList(null);
    setTypeface(input, FONT_REGULAR);
  }

  @android.annotation.SuppressLint("DiscouragedApi") // AlertDialog exposes no public title-id API.
  static void dialog(AlertDialog dialog) {
    Window window = dialog.getWindow();
    if (window == null) return;
    window.setBackgroundDrawable(shape(dialog.getContext(), SURFACE, R_LARGE, true));
    window.setDimAmount(DIM_AMOUNT);
    View decor = window.getDecorView();
    final int[] lastWidth = {0};
    Runnable applyWidth =
        () -> {
          if (!dialog.isShowing()) return;
          Context dialogCtx = dialog.getContext();
          int widthDp = FoldableUi.windowWidthDp(dialogCtx);
          int dialogMaxDp =
              FoldableLayout.alertDialogMaxDp(widthDp, dialog.getListView() != null);
          int avail = FoldableUi.visibleWindowWidthPx(dialogCtx);
          int width =
              Math.min(
                  dp(dialogCtx, dialogMaxDp),
                  Math.max(dp(dialogCtx, 240), avail - dp(dialogCtx, 32)));
          lastWidth[0] = width;
          window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        };
    Activity host = FoldableUi.unwrapActivity(dialog.getContext());
    View hostDecor = host != null && host.getWindow() != null ? host.getWindow().getDecorView() : null;
    if (hostDecor != null) {
      View.OnLayoutChangeListener resizeListener =
          (v, l, t, r, b, ol, ot, or, ob) -> {
            if (dialog.isShowing() && (r - l != or - ol || b - t != ob - ot)) {
              applyWidth.run();
              if (lastWidth[0] > 0) layoutDialogActions(dialog, lastWidth[0]);
            }
          };
      hostDecor.addOnLayoutChangeListener(resizeListener);
      decor.addOnAttachStateChangeListener(
          new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {}

            @Override
            public void onViewDetachedFromWindow(View v) {
              hostDecor.removeOnLayoutChangeListener(resizeListener);
            }
          });
    }
    decor
        .getViewTreeObserver()
        .addOnPreDrawListener(
            new ViewTreeObserver.OnPreDrawListener() {
              public boolean onPreDraw() {
                if (!dialog.isShowing()) return true;
                decor.getViewTreeObserver().removeOnPreDrawListener(this);
                applyWidth.run();
                final int titleId =
                    dialog
                        .getContext()
                        .getResources()
                        .getIdentifier("alertTitle", "id", "android");
                styleDialogTree(decor, titleId);
                ListView list = dialog.getListView();
                if (list != null) {
                  list.setDivider(new ColorDrawable(DIVIDER));
                  list.setDividerHeight(1);
                  list.setOnHierarchyChangeListener(
                      new ViewGroup.OnHierarchyChangeListener() {
                        public void onChildViewAdded(View parent, View child) {
                          styleDialogTree(child, titleId);
                        }

                        public void onChildViewRemoved(View parent, View child) {
                          // Nothing to release.
                        }
                      });
                }
                TextView message = dialog.findViewById(android.R.id.message);
                if (message != null) {
                  message.setTextColor(MUTED);
                  message.setTextSize(14);
                  message.setLineSpacing(dp(dialog.getContext(), 4), 1);
                  setTypeface(message, FONT_REGULAR);
                }
                for (int which :
                    new int[] {
                      AlertDialog.BUTTON_POSITIVE,
                      AlertDialog.BUTTON_NEGATIVE,
                      AlertDialog.BUTTON_NEUTRAL
                    }) {
                  Button button = dialog.getButton(which);
                  if (button == null) continue;
                  boolean primary = which == AlertDialog.BUTTON_POSITIVE;
                  pillAction(
                      button,
                      primary ? ON_PRIMARY : INK,
                      primary ? PRIMARY : Color.TRANSPARENT);
                  setTypeface(button, primary ? FONT_BOLD : FONT_MEDIUM);
                  button.setAllCaps(false);
                  button.setTextSize(14);
                  button.setSingleLine(true);
                  button.setEllipsize(android.text.TextUtils.TruncateAt.END);
                  button.setMinHeight(dp(dialog.getContext(), 44));
                  button.setMinWidth(primary ? 2 * dp(dialog.getContext(), 44) : 0);
                  button.setMinimumWidth(primary ? 2 * dp(dialog.getContext(), 44) : 0);
                  int padding = dp(dialog.getContext(), primary ? 12 : 8);
                  button.setPadding(padding, 0, padding, 0);
                }
                layoutDialogActions(dialog, lastWidth[0]);
                decor.requestLayout();
                return false;
              }
            });
  }

  private static void styleDialogTree(View view, int titleId) {
    if (view instanceof TextView) {
      TextView text = (TextView) view;
      boolean title = text.getId() == titleId;
      setTypeface(text, title ? FONT_SEMIBOLD : FONT_REGULAR);
      if (title) {
        text.setTextSize(TYPE_HEADING);
        text.setTextColor(INK);
      } else if (text.getId() == android.R.id.text1 && !(text instanceof Button)) {
        text.setTextSize(TYPE_BODY);
        text.setTextColor(INK);
        text.setLineSpacing(dp(text.getContext(), 2), 1);
      }
    }
    if (view instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) view;
      for (int i = 0; i < group.getChildCount(); i++) styleDialogTree(group.getChildAt(i), titleId);
    }
  }

  private static void layoutDialogActions(AlertDialog dialog, int width) {
    Button primary = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
    if (primary == null
        || primary.getVisibility() != View.VISIBLE
        || !(primary.getParent() instanceof ViewGroup)) return;
    ViewGroup original = (ViewGroup) primary.getParent();
    if (!(original.getParent() instanceof ViewGroup)) return;
    ViewGroup slot = (ViewGroup) original.getParent();
    ArrayList<Button> buttons = new ArrayList<>();
    for (int which :
        new int[] {
          AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE
        }) {
      Button button = dialog.getButton(which);
      if (button != null && button.getVisibility() == View.VISIBLE) {
        if (button.getParent() != original) return;
        buttons.add(button);
      }
    }
    Context context = dialog.getContext();
    int height = dp(context, 44), gap = dp(context, 8);
    int available = Math.max(height * 2, width - dp(context, 48));
    LinearLayout footer = new LinearLayout(context);
    footer.setId(original.getId());
    footer.setOrientation(LinearLayout.VERTICAL);
    footer.setPadding(dp(context, 12), gap, dp(context, 12), gap);
    LinearLayout row = null;
    int used = 0, rows = 0;
    for (Button button : buttons) {
      int desired =
          Math.max(
              button == primary ? height * 2 : height,
              (int) Math.ceil(button.getPaint().measureText(button.getText().toString()))
                  + button.getPaddingLeft()
                  + button.getPaddingRight());
      desired = Math.min(available, desired);
      if (row == null || used + gap + desired > available) {
        row = new LinearLayout(context);
        row.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(-1, height);
        if (rows > 0) line.topMargin = gap;
        footer.addView(row, line);
        rows++;
        used = 0;
      }
      original.removeView(button);
      LinearLayout.LayoutParams action = new LinearLayout.LayoutParams(desired, height);
      if (used > 0) action.leftMargin = gap;
      row.addView(button, action);
      used += desired + (used > 0 ? gap : 0);
    }
    footer.setMinimumHeight(rows * height + (rows - 1) * gap + gap * 2);
    int index = slot.indexOfChild(original);
    ViewGroup.LayoutParams layout = original.getLayoutParams();
    layout.height = ViewGroup.LayoutParams.WRAP_CONTENT;
    slot.removeView(original);
    slot.addView(footer, index, layout);
  }
}
