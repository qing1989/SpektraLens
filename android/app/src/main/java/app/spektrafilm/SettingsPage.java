// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.io.File;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

/**
 * Redesigned Precision Instrument settings page with live Darkroom Black / Studio Silver visual
 * theme switcher, grouped workbench/update/storage controls, and bottom SpektraLens brand plate.
 */
@SuppressLint("ViewConstructor")
final class SettingsPage extends LinearLayout {
  static final String PREF_SHOW_EDITOR_STRIP = "show_editor_strip";
  static final boolean DEFAULT_SHOW_EDITOR_STRIP = false;
  static final String PREF_SHAKE_ARRANGE = "shake_lighttable_arrange";
  static final boolean DEFAULT_SHAKE_ARRANGE = true;

  interface ThemeListener {
    void onThemeSelected(boolean light);
  }

  private final Activity activity;
  private final SharedPreferences prefs;
  private final Runnable close, about, editorStripChanged, checkUpdates, cacheCleared;
  private final Executor cacheIo;
  private final ThemeListener themeListener;
  private final BooleanSupplier canClearCache;
  private final Runnable clearManagedDiskCaches;
  private final TextView cacheValue;
  private TextView cacheClearTag;
  private View cacheRowView;
  private long lastCacheBytes = -1L;
  private final TextView aboutUpdateBadge;
  private LinearLayout content;
  private View aboutPlateView;
  private int cacheJobId;
  private boolean clearingCache;

  SettingsPage(
      Activity activity,
      String version,
      Runnable close,
      Runnable about,
      Runnable editorStripChanged,
      Runnable checkUpdates,
      Runnable cacheCleared,
      Executor cacheIo,
      ThemeListener themeListener,
      BooleanSupplier canClearCache,
      Runnable clearManagedDiskCaches) {
    this(
        activity,
        activity.getSharedPreferences("darkroom", Activity.MODE_PRIVATE),
        version,
        close,
        about,
        editorStripChanged,
        checkUpdates,
        cacheCleared,
        cacheIo,
        themeListener,
        canClearCache,
        clearManagedDiskCaches);
  }

  SettingsPage(
      Activity activity,
      SharedPreferences prefs,
      String version,
      Runnable close,
      Runnable about,
      Runnable editorStripChanged,
      Runnable checkUpdates,
      Runnable cacheCleared,
      Executor cacheIo,
      ThemeListener themeListener) {
    this(
        activity,
        prefs,
        version,
        close,
        about,
        editorStripChanged,
        checkUpdates,
        cacheCleared,
        cacheIo,
        themeListener,
        () -> true,
        null);
  }

  SettingsPage(
      Activity activity,
      SharedPreferences prefs,
      String version,
      Runnable close,
      Runnable about,
      Runnable editorStripChanged,
      Runnable checkUpdates,
      Runnable cacheCleared,
      Executor cacheIo,
      ThemeListener themeListener,
      BooleanSupplier canClearCache,
      Runnable clearManagedDiskCaches) {
    super(activity);
    this.activity = activity;
    this.prefs = prefs;
    this.close = close;
    this.about = about;
    this.editorStripChanged = editorStripChanged;
    this.checkUpdates = checkUpdates;
    this.cacheCleared = cacheCleared;
    this.cacheIo = cacheIo;
    this.themeListener = themeListener;
    this.canClearCache = canClearCache != null ? canClearCache : () -> true;
    this.clearManagedDiskCaches = clearManagedDiskCaches;
    setOrientation(VERTICAL);
    setBackgroundColor(AppStyle.BG);
    setAccessibilityPaneTitle("设置");
    setTag("settings.page");
    setClickable(true);

    // Strictly left-aligned top header + right mode badge
    LinearLayout header = new LinearLayout(activity);
    header.setOrientation(HORIZONTAL);
    header.setGravity(Gravity.CENTER_VERTICAL);
    header.setPadding(dp(20), dp(14), dp(20), dp(8));

    TextView title = text("设置", 22, AppStyle.INK);
    AppStyle.setTypeface(title, AppStyle.FONT_BOLD);
    title.setLetterSpacing(-.02f);
    title.setAccessibilityHeading(true);
    header.addView(title, new LayoutParams(0, -2, 1));

    // Play drops the body-mode badge: the theme deck below already names and previews both bodies,
    // so the badge was a third repetition of the same fact (and the only mixed-language label).
    if (!true) {
      TextView modeBadge =
          text(
              AppStyle.isLight() ? "STUDIO · 银室白" : "DARKROOM · 暗房黑",
              10,
              AppStyle.MUTED);
      AppStyle.setTypeface(modeBadge, AppStyle.FONT_SEMIBOLD);
      modeBadge.setSingleLine(true);
      modeBadge.setPadding(dp(8), dp(4), dp(8), dp(4));
      modeBadge.setBackground(AppStyle.shape(activity, AppStyle.CONTROL, 6f, true));
      header.addView(modeBadge, new LayoutParams(-2, -2));
    }
    FrameLayout centeredHeader =
        FoldableUi.wrapCenteredMaxWidth(activity, header, FoldableLayout::readingPageMaxDp);

    ScrollView scroll = new ScrollView(activity);
    scroll.setVerticalScrollBarEnabled(false);
    content = new LinearLayout(activity);
    content.setOrientation(VERTICAL);
    if (true) {
      header.setPadding(dp(20), dp(14), dp(20), dp(8));
      scroll.setClipChildren(false);
      scroll.setClipToPadding(false);
      content.setClipChildren(false);
      content.setClipToPadding(false);
      content.setPadding(dp(16), dp(54), dp(16), dp(104));
      scroll.addView(
          FoldableUi.wrapCenteredMaxWidth(activity, content, FoldableLayout::readingPageMaxDp),
          new ScrollView.LayoutParams(-1, -2));
      FrameLayout overlayHost = new FrameLayout(activity);
      overlayHost.setClipChildren(false);
      overlayHost.setClipToPadding(false);
      overlayHost.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
      FrameLayout floatingHeader =
          AppStyle.wrapPlayFloatingHeader(activity, centeredHeader, AppStyle.BG);
      centeredHeader.addOnLayoutChangeListener(
          (v, l, t, r, b, ol, ot, or, ob) -> {
            int hdrH = b - t;
            if (hdrH <= 0) return;
            int targetTop = Math.max(dp(14), hdrH);
            if (content.getPaddingTop() != targetTop) {
              content.setPadding(
                  content.getPaddingLeft(),
                  targetTop,
                  content.getPaddingRight(),
                  content.getPaddingBottom());
            }
          });
      overlayHost.addView(
          floatingHeader, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
      addView(overlayHost, new LayoutParams(-1, 0, 1));
    } else {
      addView(centeredHeader, new LayoutParams(-1, -2));
      content.setPadding(dp(18), dp(8), dp(18), dp(104));
      scroll.addView(
          FoldableUi.wrapCenteredMaxWidth(activity, content, FoldableLayout::readingPageMaxDp),
          new ScrollView.LayoutParams(-1, -2));
      addView(
          AppStyle.wrapScrollFade(activity, scroll, AppStyle.BG, 32, 0, false),
          new LayoutParams(-1, 0, 1));
    }



    // Section 1: 外观（Play 版内嵌应用图标三段切换，与主题共同构成一体化「外观」分组）
    section(content, "外观", null, 6);
    LinearLayout themeDeck = new LinearLayout(activity);
    themeDeck.setOrientation(HORIZONTAL);
    if (true) {
      themeDeck.setClipChildren(false);
      themeDeck.setClipToPadding(false);
    }
    View darkCard = themeCard(false, !AppStyle.isLight());
    darkCard.setTag("settings.theme.dark");
    View lightCard = themeCard(true, AppStyle.isLight());
    lightCard.setTag("settings.theme.light");
    themeDeck.addView(darkCard, new LayoutParams(0, -2, 1));
    LayoutParams lightCardParams = new LayoutParams(0, -2, 1);
    lightCardParams.leftMargin = dp(10);
    themeDeck.addView(lightCard, lightCardParams);
    content.addView(themeDeck, new LayoutParams(-1, -2));



    // Section 2: workbench controls. On Play the language picker and the storage row join this
    // group, so the page keeps three groups instead of four and the label matches the wider scope.
    section(
        content,
        true ? "通用" : "工作台与交互",
        null,
        true ? 14 : 18);
    LinearLayout editCard = card(content);
    boolean play = true;
    editCard.addView(
        switchRow(
            R.drawable.ic_settings_strip,
            "显示照片缩略图条",
            play ? null : "编辑页大图下方快速切换",
            PREF_SHOW_EDITOR_STRIP,
            DEFAULT_SHOW_EDITOR_STRIP,
            () -> editorStripChanged.run()),
        new LayoutParams(-1, -2));
    divider(editCard);
    editCard.addView(
        switchRow(
            R.drawable.ic_settings_vibrate,
            play ? "触觉反馈" : "操作震动反馈",
            play ? null : "按钮、游标滑块与长按",
            "haptics_enabled",
            true,
            () -> Haptics.enabled = prefs.getBoolean("haptics_enabled", true)),
        new LayoutParams(-1, -2));
    divider(editCard);
    editCard.addView(
        switchRow(
            R.drawable.ic_settings_shake,
            "摇一摇",
            play ? null : "观片台重新整理",
            PREF_SHAKE_ARRANGE,
            DEFAULT_SHAKE_ARRANGE,
            null),
        new LayoutParams(-1, -2));
    divider(editCard);
    editCard.addView(
        switchRow(
            R.drawable.ic_settings_refresh,
            "自动检查更新",
            null,
            "auto_check_updates",
            true,
            () -> {
              if (prefs.getBoolean("auto_check_updates", true) && checkUpdates != null)
                checkUpdates.run();
            }),
        new LayoutParams(-1, -2));
    divider(editCard);
    editCard.addView(
        switchRow(
            R.drawable.ic_settings_wifi,
            "仅 Wi-Fi 下载更新",
            null,
            "wifi_only_updates",
            true,
            null),
        new LayoutParams(-1, -2));
    divider(editCard);
    cacheValue = buildCacheValue();
    editCard.addView(cacheRow(), new LayoutParams(-1, -2));

    // Bottom Support & Brand Nameplate Card
    final boolean groupedSupportCard = false;
    LinearLayout aboutPlate = new LinearLayout(activity);
    aboutPlate.setOrientation(HORIZONTAL);
    aboutPlate.setGravity(Gravity.CENTER_VERTICAL);
    if (groupedSupportCard) {
      aboutPlate.setPadding(dp(13), dp(10), dp(13), dp(10));
      aboutPlate.setMinimumHeight(dp(52));
      aboutPlate.setBackground(
          new RippleDrawable(
              ColorStateList.valueOf(AppStyle.RIPPLE),
              null,
              AppStyle.shape(activity, Color.WHITE, 0, false)));
    } else if (true) {
      aboutPlate.setPadding(dp(13), dp(10), dp(13), dp(10));
      aboutPlate.setBackground(
          AppStyle.playOpticalCardRipple(
              activity, cardRadiusDp(), AppStyle.playOpticalCardShell(activity, cardRadiusDp())));
      AppStyle.applyPlayElevation(aboutPlate, 1.25f, 3f);
    } else {
      aboutPlate.setPadding(dp(14), dp(12), dp(14), dp(12));
      aboutPlate.setBackground(
          new RippleDrawable(
              ColorStateList.valueOf(AppStyle.RIPPLE),
              AppStyle.shape(activity, AppStyle.SURFACE, cardRadiusDp(), true),
              AppStyle.shape(activity, Color.WHITE, cardRadiusDp(), false)));
    }
    aboutPlate.setTag("settings.about");
    aboutPlate.setClickable(true);
    aboutPlate.setFocusable(true);
    if (!groupedSupportCard) aboutPlate.setClipToOutline(true);

    FrameLayout logoWrap = new FrameLayout(activity);
    if (true) {
      logoWrap.setBackground(AppStyle.playOpticalOrbHalo(activity, false));
      logoWrap.setPadding(dp(2), dp(2), dp(2), dp(2));
      logoWrap.setClipToOutline(true);
      ImageView orbImg = new ImageView(activity);
      orbImg.setImageDrawable(AppStyle.brandOrbDrawable(activity));
      orbImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
      orbImg.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
      orbImg.setOutlineProvider(
          new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
              outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
          });
      orbImg.setClipToOutline(true);
      logoWrap.addView(orbImg, new FrameLayout.LayoutParams(-1, -1));
      LayoutParams logoParams =
          new LayoutParams(
              dp(UiPolishPolicy.PLAY_SETTINGS_WELL_DP),
              dp(UiPolishPolicy.PLAY_SETTINGS_WELL_DP));
      logoParams.rightMargin = dp(10);
      aboutPlate.addView(logoWrap, logoParams);

      LinearLayout aboutTexts = new LinearLayout(activity);
      aboutTexts.setOrientation(HORIZONTAL);
      aboutTexts.setGravity(Gravity.CENTER_VERTICAL);
      TextView aboutTitle =
          text("关于 " + activity.getString(R.string.app_name), 14, AppStyle.INK);
      AppStyle.setTypeface(aboutTitle, AppStyle.FONT_SEMIBOLD);
      aboutTitle.setSingleLine(true);
      aboutTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
      aboutTexts.addView(aboutTitle, new LayoutParams(-2, -2));

      TextView versionPill = text("v" + version, 10, AppStyle.MUTED);
      AppStyle.setNumericTypeface(versionPill, AppStyle.FONT_SEMIBOLD);
      versionPill.setSingleLine(true);
      versionPill.setPadding(dp(7), dp(2.5f), dp(7), dp(2.5f));
      versionPill.setBackground(AppStyle.playOpticalWellPill(activity, 10f));
      LayoutParams verLp = new LayoutParams(-2, -2);
      verLp.leftMargin = dp(7);
      aboutTexts.addView(versionPill, verLp);
      aboutPlate.addView(aboutTexts, new LayoutParams(0, -2, 1));
    } else {
      logoWrap.setBackground(AppStyle.shape(activity, AppStyle.CONTROL, 9f, false));
      logoWrap.setClipToOutline(true);
      ImageView logoImg = new ImageView(activity);
      logoImg.setImageResource(R.drawable.ic_spektra_film_s_logo);
      logoImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
      logoImg.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
      logoWrap.addView(logoImg, new FrameLayout.LayoutParams(-1, -1));
      LayoutParams logoParams = new LayoutParams(dp(36), dp(36));
      logoParams.rightMargin = dp(11);
      aboutPlate.addView(logoWrap, logoParams);

      LinearLayout aboutTexts = new LinearLayout(activity);
      aboutTexts.setOrientation(VERTICAL);
      TextView aboutTitle =
          text(
              "关于 " + activity.getString(R.string.app_name),
              AppStyle.TYPE_BODY,
              AppStyle.INK);
      AppStyle.setTypeface(aboutTitle, AppStyle.FONT_SEMIBOLD);
      aboutTexts.addView(aboutTitle, new LayoutParams(-1, -2));
      TextView aboutSub =
          text("v" + version + " · 开源许可与免责声明", AppStyle.TYPE_MICRO, AppStyle.MUTED);
      aboutSub.setSingleLine(true);
      aboutSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
      LayoutParams subP = new LayoutParams(-1, -2);
      subP.topMargin = dp(2);
      aboutTexts.addView(aboutSub, subP);
      aboutPlate.addView(aboutTexts, new LayoutParams(0, -2, 1));
    }

    aboutUpdateBadge = text("可更新", 10, AppStyle.playOpticalAccentPillInk());
    AppStyle.setTypeface(aboutUpdateBadge, AppStyle.FONT_BOLD);
    aboutUpdateBadge.setPadding(dp(7), dp(3), dp(7), dp(3));
    GradientDrawable updBg = AppStyle.shape(activity, AppStyle.ACCENT_SOFT, 6f, false);
    updBg.setStroke(Math.max(1, dp(.75f)), AppStyle.ACCENT_BORDER);
    aboutUpdateBadge.setBackground(AppStyle.playOpticalAccentPill(activity, 6f));
    aboutUpdateBadge.setVisibility(GONE);
    LayoutParams updP = new LayoutParams(-2, -2);
    updP.leftMargin = dp(8);
    aboutPlate.addView(aboutUpdateBadge, updP);

    ImageView chevron = new ImageView(activity);
    chevron.setImageResource(R.drawable.ic_material_chevron_right);
    chevron.setImageTintList(ColorStateList.valueOf(AppStyle.MUTED));
    chevron.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    LayoutParams chevP =
        new LayoutParams(
            dp(true ? 16 : 18),
            dp(true ? 16 : 18));
    chevP.leftMargin = dp(6);
    aboutPlate.addView(chevron, chevP);

    aboutPlate.setOnClickListener(
        v -> {
          if (this.about != null) this.about.run();
        });
    if (groupedSupportCard) {
      section(content, "支持与关于", null, 14);
      LinearLayout supportCard = card(content);
      divider(supportCard);
      supportCard.addView(aboutPlate, new LayoutParams(-1, -2));
    } else {
      LayoutParams plateParams = new LayoutParams(-1, -2);
      plateParams.topMargin = dp(true ? 12 : 18);
      content.addView(aboutPlate, plateParams);
    }
    aboutPlateView = aboutPlate;
  }

  private TextView buildCacheValue() {
    TextView value = text("计算中...", AppStyle.TYPE_LABEL, AppStyle.INK);
    AppStyle.setNumericTypeface(value, AppStyle.FONT_SEMIBOLD);
    return value;
  }

  private View themeCard(boolean lightOption, boolean selected) {
    final boolean play = true;
    LinearLayout card = new LinearLayout(activity);
    card.setOrientation(VERTICAL);
    int cardPad = dp(play ? UiPolishPolicy.PLAY_THEME_CARD_INSET_DP : 10);
    card.setPadding(cardPad, cardPad, cardPad, cardPad);
    card.setClickable(true);
    card.setFocusable(true);
    String themeDesc =
        lightOption ? (play ? "明室白主题" : "银室白主题") : "暗房黑主题";
    card.setContentDescription(themeDesc + (selected ? "，当前已选" : ""));

    if (play) {
      card.setClipToOutline(true);
      card.setBackground(
          AppStyle.playOpticalCardRipple(
              activity,
              cardRadiusDp(),
              selected
                  ? AppStyle.playOpticalSelectedCardShell(activity, cardRadiusDp())
                  : AppStyle.playOpticalCardShell(activity, cardRadiusDp())));
      AppStyle.applyPlayElevation(card, 1.25f, 3f);
    } else {
      GradientDrawable bg = AppStyle.shape(activity, AppStyle.SURFACE, cardRadiusDp(), false);
      bg.setStroke(
          dp(selected ? 1.5f : .75f), selected ? AppStyle.GOLD : AppStyle.OUTLINE);
      card.setBackground(
          new RippleDrawable(
              ColorStateList.valueOf(AppStyle.RIPPLE),
              bg,
              AppStyle.shape(activity, Color.WHITE, cardRadiusDp(), false)));
    }

    // Miniature camera/darkroom UI wireframe preview
    LinearLayout mini = new LinearLayout(activity);
    mini.setOrientation(VERTICAL);
    mini.setPadding(dp(play ? 7 : 8), dp(7), dp(play ? 7 : 8), dp(7));
    int miniBg = lightOption ? 0xffececef : 0xff09090b;
    int miniBorder = lightOption ? 0xffd5d5dc : 0xff27272c;
    int miniCardFill = lightOption ? 0xffffffff : 0xff19191d;
    int miniBarFill = lightOption ? 0xff111113 : 0xffffffff;
    int miniTrack = lightOption ? 0xffc8c8d0 : 0xff2c2c34;
    GradientDrawable miniShape = new GradientDrawable();
    miniShape.setColor(miniBg);
    miniShape.setCornerRadius(dp(play ? UiPolishPolicy.PLAY_THEME_PREVIEW_R_DP : 7));
    miniShape.setStroke(Math.max(1, dp(.75f)), miniBorder);
    mini.setBackground(miniShape);

    // Top row: circular orb dot (Play) + title bar + vermilion dot
    LinearLayout miniTop = new LinearLayout(activity);
    miniTop.setGravity(Gravity.CENTER_VERTICAL);
    if (play) {
      ImageView miniOrb = new ImageView(activity);
      miniOrb.setImageDrawable(AppStyle.brandOrbDrawable(activity));
      miniOrb.setScaleType(ImageView.ScaleType.FIT_CENTER);
      miniOrb.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
      LayoutParams orbLp = new LayoutParams(dp(7), dp(7));
      orbLp.rightMargin = dp(4);
      miniTop.addView(miniOrb, orbLp);
    }
    View bar = new View(activity);
    GradientDrawable barBg = new GradientDrawable();
    barBg.setColor(miniBarFill);
    barBg.setCornerRadius(dp(2));
    bar.setBackground(barBg);
    miniTop.addView(bar, new LayoutParams(dp(play ? 28 : 44), dp(4)));
    miniTop.addView(new View(activity), new LayoutParams(0, 1, 1));
    View dot = new View(activity);
    GradientDrawable dotBg = new GradientDrawable();
    dotBg.setShape(GradientDrawable.OVAL);
    dotBg.setColor(lightOption ? 0xffc83422 : 0xfff0523d);
    dot.setBackground(dotBg);
    miniTop.addView(dot, new LayoutParams(dp(5.5f), dp(5.5f)));
    mini.addView(miniTop, new LayoutParams(-1, -2));

    // Middle row: two miniature photo cards (1.3fr : 1fr)
    LinearLayout miniCards = new LinearLayout(activity);
    miniCards.setOrientation(HORIZONTAL);
    LayoutParams mcParams = new LayoutParams(-1, dp(play ? 20 : 24));
    mcParams.topMargin = dp(play ? 4.5f : 6);
    float[] cardWeights = {1.3f, 1f};
    for (int i = 0; i < 2; i++) {
      View c = new View(activity);
      GradientDrawable cBg = new GradientDrawable();
      cBg.setColor(miniCardFill);
      cBg.setCornerRadius(dp(4));
      cBg.setStroke(Math.max(1, dp(.5f)), miniBorder);
      c.setBackground(cBg);
      LayoutParams cp = new LayoutParams(0, -1, cardWeights[i]);
      if (i == 1) cp.leftMargin = dp(5);
      miniCards.addView(c, cp);
    }
    mini.addView(miniCards, mcParams);

    if (play) {
      // Bottom row on Play: miniature floating optical dock pill echoing current Home/Settings UI
      LinearLayout miniDock = new LinearLayout(activity);
      miniDock.setOrientation(HORIZONTAL);
      miniDock.setGravity(Gravity.CENTER_VERTICAL);
      miniDock.setPadding(dp(1.5f), dp(1.5f), dp(1.5f), dp(1.5f));
      GradientDrawable dockBg = new GradientDrawable();
      dockBg.setCornerRadius(dp(5));
      dockBg.setColor(lightOption ? 0xebffffff : 0xf21c1c22);
      dockBg.setStroke(Math.max(1, dp(.5f)), lightOption ? 0x17111114 : 0x1fffffff);
      miniDock.setBackground(dockBg);
      View dockPill = new View(activity);
      GradientDrawable pillBg = new GradientDrawable();
      pillBg.setCornerRadius(dp(3.5f));
      pillBg.setColor(lightOption ? 0xffdfdfe8 : 0xff31313b);
      dockPill.setBackground(pillBg);
      miniDock.addView(dockPill, new LayoutParams(0, -1, 1f));
      miniDock.addView(new View(activity), new LayoutParams(0, 1, 1.9f));
      LayoutParams mdP = new LayoutParams(-1, dp(9));
      mdP.topMargin = dp(4.5f);
      mini.addView(miniDock, mdP);
    } else {
      // Bottom row on Direct: miniature vernier slider positioned at 60% width
      FrameLayout miniSlider = new FrameLayout(activity);
      LayoutParams msParams = new LayoutParams(-1, dp(10));
      msParams.topMargin = dp(6);
      View rail = new View(activity);
      rail.setBackgroundColor(miniTrack);
      miniSlider.addView(rail, new FrameLayout.LayoutParams(-1, dp(2), Gravity.CENTER_VERTICAL));
      View thumb = new View(activity);
      GradientDrawable thBg = new GradientDrawable();
      thBg.setColor(lightOption ? 0xffc83422 : 0xfff0523d);
      thBg.setCornerRadius(dp(1.5f));
      thumb.setBackground(thBg);
      FrameLayout.LayoutParams thP =
          new FrameLayout.LayoutParams(dp(5), dp(9), Gravity.CENTER_VERTICAL | Gravity.START);
      miniSlider.addView(thumb, thP);
      miniSlider.addOnLayoutChangeListener(
          (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int w = right - left;
            if (w <= 0) return;
            int margin = Math.max(0, Math.round(w * .60f) - dp(2.5f));
            if (thP.leftMargin != margin) {
              thP.leftMargin = margin;
              thumb.setLayoutParams(thP);
            }
          });
      mini.addView(miniSlider, msParams);
    }

    card.addView(mini, new LayoutParams(-1, -2));

    // Footer row: icon + title + (optional direct subtitle) + radio check
    LinearLayout foot = new LinearLayout(activity);
    foot.setOrientation(HORIZONTAL);
    foot.setGravity(Gravity.CENTER_VERTICAL);
    if (play) foot.setPadding(dp(2), 0, dp(2), 0);
    LayoutParams footP = new LayoutParams(-1, -2);
    footP.topMargin = dp(play ? 6 : 9);

    LinearLayout meta = new LinearLayout(activity);
    meta.setOrientation(VERTICAL);
    LinearLayout nameRow = new LinearLayout(activity);
    nameRow.setOrientation(HORIZONTAL);
    nameRow.setGravity(Gravity.CENTER_VERTICAL);
    ImageView icon = new ImageView(activity);
    icon.setImageResource(lightOption ? R.drawable.ic_settings_sun : R.drawable.ic_settings_moon);
    icon.setImageTintList(ColorStateList.valueOf(AppStyle.INK));
    icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    LayoutParams iconP = new LayoutParams(dp(13), dp(13));
    iconP.rightMargin = dp(4);
    nameRow.addView(icon, iconP);
    TextView name =
        text(
            lightOption ? (play ? "明室白" : "银室白") : "暗房黑",
            AppStyle.TYPE_BODY,
            AppStyle.INK);
    AppStyle.setTypeface(name, AppStyle.FONT_BOLD);
    if (play) {
      name.setSingleLine(true);
      name.setAutoSizeTextTypeUniformWithConfiguration(
          10, 13, 1, TypedValue.COMPLEX_UNIT_SP);
      nameRow.addView(name, new LayoutParams(0, -2, 1));
    } else {
      nameRow.addView(name, new LayoutParams(-2, -2));
    }
    meta.addView(nameRow, new LayoutParams(-1, -2));

    if (!play) {
      TextView sub =
          text(lightOption ? "阳极银 · 日间明室" : "哑光黑 · 零偏色修图", 10, AppStyle.MUTED);
      sub.setSingleLine(true);
      sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
      LayoutParams subP = new LayoutParams(-1, -2);
      subP.topMargin = dp(2);
      meta.addView(sub, subP);
    }
    foot.addView(meta, new LayoutParams(0, -2, 1));

    // Optical circular radio indicator on Play vs legacy chamfered square on Direct
    FrameLayout radio = new FrameLayout(activity);
    GradientDrawable rBg = new GradientDrawable();
    if (play) rBg.setShape(GradientDrawable.OVAL);
    else rBg.setCornerRadius(dp(5));
    rBg.setColor(selected ? AppStyle.GOLD : Color.TRANSPARENT);
    rBg.setStroke(
        Math.max(1, dp(1.25f)),
        selected ? AppStyle.GOLD : (AppStyle.isLight() ? AppStyle.OUTLINE : 0x52ffffff));
    radio.setBackground(rBg);
    if (selected) {
      ImageView chk = new ImageView(activity);
      chk.setImageResource(R.drawable.ic_material_check);
      chk.setImageTintList(ColorStateList.valueOf(AppStyle.ON_ACCENT));
      chk.setPadding(dp(2.5f), dp(2.5f), dp(2.5f), dp(2.5f));
      radio.addView(chk, new FrameLayout.LayoutParams(-1, -1));
    }
    int radioDp = play ? 18 : 17;
    LayoutParams rP = new LayoutParams(dp(radioDp), dp(radioDp));
    rP.leftMargin = dp(6);
    foot.addView(radio, rP);
    card.addView(foot, footP);

    card.setOnClickListener(
        v -> {
          if (lightOption != AppStyle.isLight() && themeListener != null) {
            themeListener.onThemeSelected(lightOption);
          }
        });
    return card;
  }

  private View cacheRow() {
    final boolean play = true;
    LinearLayout row = new LinearLayout(activity);
    row.setOrientation(HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(dp(play ? 13 : 14), dp(play ? 9 : 11), dp(play ? 13 : 14), dp(play ? 9 : 11));
    row.setMinimumHeight(dp(play ? 52 : 58));
    row.setClickable(true);
    row.setFocusable(true);
    row.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(AppStyle.RIPPLE),
            null,
            AppStyle.shape(activity, Color.WHITE, 0, false)));

    row.addView(leadIcon(R.drawable.ic_settings_storage), iconBoxParams());

    LinearLayout labels = new LinearLayout(activity);
    labels.setOrientation(VERTICAL);
    TextView name =
        text("本地缓存", play ? 14 : AppStyle.TYPE_BODY, AppStyle.INK);
    AppStyle.setTypeface(name, AppStyle.FONT_SEMIBOLD);
    labels.addView(name, new LayoutParams(-1, -2));
    if (!play) {
      TextView note = text("缩略图与预览 · 不影响原片", AppStyle.TYPE_MICRO, AppStyle.MUTED);
      LayoutParams noteP = new LayoutParams(-1, -2);
      noteP.topMargin = dp(2);
      labels.addView(note, noteP);
    }
    row.addView(labels, new LayoutParams(0, -2, 1));

    LayoutParams valLp = new LayoutParams(-2, -2);
    if (play) valLp.leftMargin = dp(8);
    row.addView(cacheValue, valLp);

    TextView clearTag = text("清理", AppStyle.TYPE_MICRO, AppStyle.INK);
    clearTag.setTag("settings.cache.clear");
    AppStyle.setTypeface(clearTag, AppStyle.FONT_SEMIBOLD);
    if (play) {
      clearTag.setTextSize(11.5f);
      clearTag.setPadding(dp(11), dp(5), dp(11), dp(5));
      clearTag.setBackground(AppStyle.playOpticalWellPill(activity, 14f));
      clearTag.setVisibility(GONE);
    } else {
      clearTag.setPadding(dp(9), dp(4), dp(9), dp(4));
      clearTag.setBackground(AppStyle.shape(activity, AppStyle.CONTROL, 6f, true));
    }
    LayoutParams tagP = new LayoutParams(-2, -2);
    tagP.leftMargin = dp(8);
    row.addView(clearTag, tagP);
    cacheClearTag = clearTag;
    cacheRowView = row;
    row.setTag("settings.cache.row");

    row.setOnClickListener(v -> confirmClearCache());
    if (play) {
      row.setClickable(false);
      row.setFocusable(false);
    }
    return row;
  }

  private FrameLayout leadIcon(int iconRes) {
    boolean playIcon = true;
    FrameLayout box = new FrameLayout(activity);
    box.setBackground(
        playIcon
            ? AppStyle.playOpticalIconWell(activity)
            : AppStyle.shape(activity, AppStyle.CONTROL, 8f, true));
    ImageView iv = new ImageView(activity);
    iv.setImageResource(iconRes);
    iv.setImageTintList(ColorStateList.valueOf(AppStyle.INK));
    iv.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    int iconDp = playIcon ? 17 : 15;
    box.addView(iv, new FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER));
    return box;
  }

  private LayoutParams iconBoxParams() {
    int boxDp = true ? UiPolishPolicy.PLAY_SETTINGS_WELL_DP : 28;
    LayoutParams p = new LayoutParams(dp(boxDp), dp(boxDp));
    p.rightMargin = dp(true ? 10 : 11);
    return p;
  }

  private float cardRadiusDp() {
    return true ? UiPolishPolicy.PLAY_SETTINGS_CARD_R_DP : AppStyle.R_MEDIUM;
  }

  void navigateBack() {
    close.run();
  }

  void setUpdateAvailable(boolean available) {
    if (aboutUpdateBadge != null) {
      aboutUpdateBadge.setVisibility(true && available ? VISIBLE : GONE);
    }
  }

  void setBottomInset(int bottomInsetPx) {
    if (!true || content == null) return;
    int target = dp(104) + Math.max(0, bottomInsetPx);
    if (content.getPaddingBottom() != target) {
      content.setPadding(
          content.getPaddingLeft(),
          content.getPaddingTop(),
          content.getPaddingRight(),
          target);
    }
  }

  private void applyCacheBytesUi(long bytes) {
    lastCacheBytes = Math.max(0L, bytes);
    if (cacheValue != null) {
      cacheValue.setText(
          true && lastCacheBytes < 1024 ? "0 KB" : formatSize(lastCacheBytes));
    }
    if (true) {
      boolean hasCache = lastCacheBytes >= 1024;
      if (cacheClearTag != null) {
        cacheClearTag.setVisibility(hasCache ? VISIBLE : GONE);
      }
      if (cacheRowView != null) {
        cacheRowView.setClickable(hasCache);
        cacheRowView.setFocusable(hasCache);
      }
    }
  }

  void refreshCacheSize() {
    if (cacheValue == null || clearingCache) return;
    final int job = ++cacheJobId;
    final File cacheDir = activity.getCacheDir();
    try {
      cacheIo.execute(
          () -> {
            long bytes = cacheBytes(cacheDir);
            post(
                () -> {
                  if (job != cacheJobId || clearingCache || cacheValue == null) return;
                  applyCacheBytesUi(bytes);
                });
          });
    } catch (java.util.concurrent.RejectedExecutionException ignored) {
    }
  }

  private void confirmClearCache() {
    if (clearingCache) return;
    if (true && lastCacheBytes < 1024) return;
    if (canClearCache != null && !canClearCache.getAsBoolean()) {
      if (!activity.isFinishing() && !activity.isDestroyed()) {
        AppNotice.show(activity, "请等待导入或导出完成后再清理缓存");
      }
      return;
    }
    Runnable executeClear =
        () -> {
          if (clearingCache) return;
          if (canClearCache != null && !canClearCache.getAsBoolean()) {
            if (!activity.isFinishing() && !activity.isDestroyed()) {
              AppNotice.show(activity, "请等待导入或导出完成后再清理缓存");
            }
            return;
          }
          clearingCache = true;
          final int job = ++cacheJobId;
          if (cacheValue != null) cacheValue.setText("清理中...");
          final File cacheDir = activity.getCacheDir();
          try {
            cacheIo.execute(
                () -> {
                  if (clearManagedDiskCaches != null) clearManagedDiskCaches.run();
                  deleteCacheContents(cacheDir, clearManagedDiskCaches != null);
                  long remaining = cacheBytes(cacheDir);
                  post(
                      () -> {
                        clearingCache = false;
                        if (cacheCleared != null) cacheCleared.run();
                        if (job == cacheJobId && cacheValue != null) {
                          applyCacheBytesUi(remaining);
                        }
                        if (!activity.isFinishing() && !activity.isDestroyed()) {
                          AppNotice.show(activity, "缓存已清理");
                        }
                      });
                });
          } catch (java.util.concurrent.RejectedExecutionException ignored) {
            clearingCache = false;
          }
        };
    if (true) {
      String rawCache =
          cacheValue != null && cacheValue.getText() != null ? cacheValue.getText().toString() : "";
      String sizeChip =
          !rawCache.isEmpty() && !rawCache.contains("...") && !rawCache.contains("…")
              ? "将释放约 " + rawCache + "，不会删除已导入的照片与编辑参数。"
              : null;
      PlayAlerts.confirm(
          activity,
          R.drawable.ic_settings_storage,
          false,
          "清理缓存？",
          sizeChip,
          "会删除缩略图与临时预览缓存，原照片、编辑参数及更新任务不受影响。",
          null,
          "取消",
          "清理",
          executeClear);
      return;
    }
    new Haptics.DialogBuilder(activity)
        .setTitle("清理缓存？")
        .setMessage("会删除缩略图与临时预览缓存，原照片、编辑参数及更新任务不受影响。")
        .setNegativeButton("取消", null)
        .setPositiveButton("清理", (d, n) -> executeClear.run())
        .show();
  }

  private View switchRow(
      int iconRes,
      String label,
      String detail,
      String key,
      boolean fallback,
      Runnable changed) {
    final boolean play = true;
    LinearLayout row = new LinearLayout(activity);
    row.setOrientation(HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(dp(play ? 13 : 14), dp(play ? 9 : 10), dp(play ? 11 : 12), dp(play ? 9 : 10));
    row.addView(leadIcon(iconRes), iconBoxParams());

    LinearLayout labels = new LinearLayout(activity);
    labels.setOrientation(VERTICAL);
    TextView name =
        text(label, play ? 14 : AppStyle.TYPE_BODY, AppStyle.INK);
    AppStyle.setTypeface(name, AppStyle.FONT_SEMIBOLD);
    labels.addView(name, new LayoutParams(-1, -2));
    if (detail != null && !detail.isEmpty()) {
      TextView note = text(detail, AppStyle.TYPE_MICRO, AppStyle.MUTED);
      if (play) {
        note.setTextSize(11.5f);
        note.setMaxLines(2);
      }
      LayoutParams noteParams = new LayoutParams(-1, -2);
      noteParams.topMargin = dp(2);
      labels.addView(note, noteParams);
    }
    row.addView(labels, new LayoutParams(0, -2, 1));

    Switch toggle = new Switch(activity);
    if (play) AppStyle.stylePlaySwitch(toggle);
    else AppStyle.styleSwitch(toggle);
    toggle.setChecked(prefs.getBoolean(key, fallback));
    toggle.setOnCheckedChangeListener(
        (button, checked) -> {
          prefs.edit().putBoolean(key, checked).apply();
          if (changed != null) changed.run();
        });
    row.addView(toggle, new LayoutParams(-2, dp(44)));
    row.setFocusable(true);
    row.setOnClickListener(v -> toggle.toggle());
    return row;
  }

  private void section(LinearLayout content, String label, String meta, int topDp) {
    LinearLayout head = new LinearLayout(activity);
    head.setOrientation(HORIZONTAL);
    head.setGravity(Gravity.CENTER_VERTICAL);
    TextView title = text(label, AppStyle.TYPE_MICRO, AppStyle.MUTED);
    if (true) {
      AppStyle.setTypeface(title, AppStyle.FONT_BOLD);
      title.setLetterSpacing(.04f);
    } else {
      AppStyle.setTypeface(title, AppStyle.FONT_SEMIBOLD);
    }
    head.addView(title, new LayoutParams(0, -2, 1));
    if (meta != null) {
      TextView right = text(meta, 10, AppStyle.MUTED);
      head.addView(right, new LayoutParams(-2, -2));
    }
    LayoutParams params = new LayoutParams(-1, -2);
    params.topMargin = dp(topDp);
    params.bottomMargin = dp(7);
    params.leftMargin = params.rightMargin = dp(3);
    content.addView(head, params);
  }

  private LinearLayout card(LinearLayout content) {
    LinearLayout card = new LinearLayout(activity);
    card.setOrientation(VERTICAL);
    if (true) {
      card.setBackground(AppStyle.playOpticalCardShell(activity, cardRadiusDp()));
      AppStyle.applyPlayElevation(card, 1.25f, 3f);
    } else {
      card.setBackground(AppStyle.shape(activity, AppStyle.SURFACE, cardRadiusDp(), true));
    }
    card.setClipToOutline(true);
    content.addView(card, new LayoutParams(-1, -2));
    return card;
  }

  private void divider(LinearLayout card) {
    View line = new View(activity);
    if (true) {
      line.setBackgroundColor(AppStyle.playOpticalHairlineColor());
      LayoutParams params = new LayoutParams(-1, dp(1));
      params.leftMargin = dp(UiPolishPolicy.PLAY_SETTINGS_DIVIDER_INSET_DP);
      params.rightMargin = dp(13);
      card.addView(line, params);
    } else {
      line.setBackgroundColor(AppStyle.DIVIDER);
      card.addView(line, new LayoutParams(-1, 1));
    }
  }

  private static boolean isProtectedCacheRootDir(File root, File child, boolean skipManaged) {
    if (child == null || !root.equals(child.getParentFile())) return false;
    String name = child.getName();
    if ("updates".equals(name) || "lt_sound".equals(name)) return true;
    return skipManaged
        && ("film-thumbs-v1".equals(name)
            || "edge-thumbs-v1".equals(name)
            || "home-images".equals(name));
  }

  private static boolean isProtectedTempFile(File child) {
    if (child == null) return true;
    String name = child.getName();
    return name.endsWith(".pending") || name.endsWith(".tmp");
  }

  private static long cacheBytes(File root) {
    if (root == null || !root.exists()) return 0;
    long total = 0;
    File[] children = root.listFiles();
    if (children == null) return 0;
    for (File child : children) {
      if (isProtectedCacheRootDir(root, child, false)) continue;
      total += sizeOf(child);
    }
    return total;
  }

  private static long sizeOf(File file) {
    if (file == null || !file.exists()) return 0;
    if (file.isFile()) return file.length();
    long total = 0;
    File[] children = file.listFiles();
    if (children != null) for (File child : children) total += sizeOf(child);
    return total;
  }

  private static void deleteCacheContents(File root, boolean skipManaged) {
    if (root == null || !root.exists()) return;
    File[] children = root.listFiles();
    if (children == null) return;
    for (File child : children) {
      if (isProtectedCacheRootDir(root, child, skipManaged) || isProtectedTempFile(child)) continue;
      if (child.isDirectory()) deleteContents(child);
      child.delete();
    }
  }

  private static void deleteContents(File file) {
    if (file == null || !file.exists()) return;
    File[] children = file.listFiles();
    if (children == null) return;
    for (File child : children) {
      if (isProtectedTempFile(child)) continue;
      if (child.isDirectory()) deleteContents(child);
      child.delete();
    }
  }

  private static String formatSize(long bytes) {
    if (bytes < 1024) return bytes + " B";
    double kb = bytes / 1024.0;
    if (kb < 1024) return String.format(java.util.Locale.ROOT, "%.0f KB", kb);
    double mb = kb / 1024.0;
    if (mb < 1024) return String.format(java.util.Locale.ROOT, "%.1f MB", mb);
    return String.format(java.util.Locale.ROOT, "%.1f GB", mb / 1024.0);
  }

  private TextView text(String value, int size, int color) {
    TextView view = new TextView(activity);
    view.setText(value);
    view.setTextSize(size);
    view.setTextColor(color);
    AppStyle.setTypeface(view, AppStyle.FONT_REGULAR);
    view.setIncludeFontPadding(false);
    return view;
  }

  private int dp(float value) {
    return AppStyle.dp(activity, value);
  }
}
