// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Local About and statement pages. External links open only after an explicit tap. */
@SuppressLint(
    "ViewConstructor") // Programmatic page with required host actions; never XML-inflated.
final class AboutPage extends LinearLayout {
  static final String PROJECT_URL = "https://github.com/qing1989/SpektraLens";
  static final String ENGINE_URL = "https://github.com/JamesQiu2005/SpektraLab";
  static final String AUTHOR_URL = "https://xhslink.cn/o/AIvtVWQhXyF";

  private final Activity activity;
  private final Runnable close, licenses, sponsor;
  private final TextView title;
  private final ScrollView overview, statement;
  private final FrameLayout overviewWrap, statementWrap;
  private UpdateBadge updateBadge;
  private boolean showingStatement;

  AboutPage(
      Activity activity,
      String version,
      Runnable sponsor,
      Runnable close,
      Runnable checkUpdates,
      Runnable licenses,
      Runnable diagnostics) {
    super(activity);
    this.activity = activity;
    this.close = close;
    this.licenses = licenses;
    this.sponsor = sponsor;
    setOrientation(VERTICAL);
    setBackgroundColor(AppStyle.BG);
    setAccessibilityPaneTitle("关于");
    setClickable(true);

    LinearLayout header = new LinearLayout(activity);
    header.setGravity(Gravity.CENTER_VERTICAL);
    if (true) {
      header.setPadding(dp(13), dp(6), dp(13), dp(6));
      header.setClipChildren(false);
      header.setClipToPadding(false);
      TextView back = new TextView(activity);
      back.setTag("about.back");
      back.setContentDescription("返回上一页");
      AppStyle.stylePlayOpticalCircleButton(back, R.drawable.ic_ui_back, 18, AppStyle.INK, 3);
      back.setOnClickListener(v -> navigateBack());
      header.addView(back, new LayoutParams(dp(44), dp(44)));
    } else {
      header.setPadding(dp(16), dp(8), dp(16), dp(8));
      ImageButton back = AppStyle.iconButton(activity, R.drawable.ic_ui_back, "返回上一页", AppStyle.INK);
      back.setOnClickListener(v -> navigateBack());
      header.addView(back, new LayoutParams(dp(44), dp(44)));
    }
    title =
        text("关于", true ? 16 : AppStyle.TYPE_HEADING, AppStyle.INK);
    AppStyle.setTypeface(title, AppStyle.FONT_BOLD);
    if (true) title.setLetterSpacing(-.015f);
    title.setGravity(Gravity.CENTER);
    title.setAccessibilityHeading(true);
    header.addView(title, new LayoutParams(0, -2, 1));
    header.addView(new View(activity), new LayoutParams(dp(44), 1));
    addView(
        FoldableUi.wrapCenteredMaxWidth(activity, header, FoldableLayout::readingPageMaxDp),
        new LayoutParams(-1, -2));

    FrameLayout body = new FrameLayout(activity);
    if (true) {
      body.setClipChildren(false);
      body.setClipToPadding(false);
    }
    addView(body, new LayoutParams(-1, 0, 1));
    overview = scroll();
    statement = scroll();
    buildPlayOverview(version, checkUpdates, diagnostics);
    buildStatement();
    overviewWrap = AppStyle.wrapScrollFade(activity, overview, AppStyle.BG, 32, 28, false);
    statementWrap =
        AppStyle.wrapScrollFade(
            activity,
            statement,
            AppStyle.BG,
            32,
            true ? 0 : 28,
            false);
    if (true) {
      overviewWrap.setClipChildren(false);
      overviewWrap.setClipToPadding(false);
      statementWrap.setClipChildren(false);
      statementWrap.setClipToPadding(false);
      addStatementFooterOverlay(statementWrap);
    }
    body.addView(overviewWrap, new FrameLayout.LayoutParams(-1, -1));
    body.addView(statementWrap, new FrameLayout.LayoutParams(-1, -1));
    statementWrap.setVisibility(GONE);
  }

  void navigateBack() {
    if (showingStatement) {
      showingStatement = false;
      statementWrap.setVisibility(GONE);
      overviewWrap.setVisibility(VISIBLE);
      announcePage("关于");
    } else close.run();
  }

  void setUpdateAvailable(boolean available) {
    if (updateBadge != null) updateBadge.setAvailable(true && available);
  }

  private void openStatement() {
    showingStatement = true;
    overviewWrap.setVisibility(GONE);
    statementWrap.setVisibility(VISIBLE);
    statement.scrollTo(0, 0);
    announcePage("免责声明");
  }

  private void announcePage(String name) {
    title.setText(name);
    setAccessibilityPaneTitle(name);
  }

  private void buildPlayOverview(String version, Runnable checkUpdates, Runnable diagnostics) {
    LinearLayout content = content(overview);
    content.setPadding(dp(16), dp(6), dp(16), dp(28));
    content.setClipChildren(false);
    content.setClipToPadding(false);

    // R24 spectral hero identity card
    LinearLayout hero = column();
    hero.setGravity(Gravity.CENTER_HORIZONTAL);
    hero.setPadding(dp(18), dp(20), dp(18), dp(16));
    hero.setBackground(
        AppStyle.proSpectralSurface(
            activity,
            UiPolishPolicy.PLAY_ABOUT_HERO_R_DP,
            true,
            AppStyle.SpectralAuraMode.WELCOME_HERO));
    hero.setClipToOutline(true);
    AppStyle.applyPlayElevation(hero, 1.5f, 4f);

    FrameLayout orbHalo = new FrameLayout(activity);
    orbHalo.setBackground(AppStyle.playOpticalOrbHalo(activity, true));
    orbHalo.setPadding(dp(4), dp(4), dp(4), dp(4));
    orbHalo.setClipToOutline(true);
    AppStyle.applyPlayElevation(orbHalo, 2f, 5f);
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
    orbHalo.addView(orbImg, new FrameLayout.LayoutParams(-1, -1));
    hero.addView(
        orbHalo,
        new LayoutParams(
            dp(UiPolishPolicy.PLAY_ABOUT_ORB_HALO_DP), dp(UiPolishPolicy.PLAY_ABOUT_ORB_HALO_DP)));

    TextView brand = text(activity.getString(R.string.app_name), 24, AppStyle.INK);
    AppStyle.setTypeface(brand, AppStyle.FONT_BOLD);
    brand.setLetterSpacing(-.03f);
    brand.setGravity(Gravity.CENTER);
    LayoutParams brandLp = new LayoutParams(-1, -2);
    brandLp.topMargin = dp(12);
    hero.addView(brand, brandLp);

    LinearLayout pills = new LinearLayout(activity);
    pills.setGravity(Gravity.CENTER);
    LinearLayout verPill = new LinearLayout(activity);
    verPill.setOrientation(HORIZONTAL);
    verPill.setGravity(Gravity.CENTER_VERTICAL);
    verPill.setPadding(dp(10), dp(4), dp(10), dp(4));
    verPill.setBackground(AppStyle.playOpticalAccentPill(activity, 14f));
    View verDot = new View(activity);
    GradientDrawable dotBg = new GradientDrawable();
    dotBg.setShape(GradientDrawable.OVAL);
    dotBg.setColor(AppStyle.playOpticalAccentPillInk());
    verDot.setBackground(dotBg);
    LayoutParams dotLp = new LayoutParams(dp(5), dp(5));
    dotLp.rightMargin = dp(5);
    verPill.addView(verDot, dotLp);
    TextView verTxt = text("v" + version, 11, AppStyle.playOpticalAccentPillInk());
    verTxt.setTextSize(11.5f);
    AppStyle.setNumericTypeface(verTxt, AppStyle.FONT_BOLD);
    verTxt.setSingleLine(true);
    verPill.addView(verTxt, new LayoutParams(-2, -2));
    pills.addView(verPill, new LayoutParams(-2, -2));

    TextView licPill = text("GPL-3.0+", 11, AppStyle.MUTED);
    licPill.setTextSize(11.5f);
    AppStyle.setTypeface(licPill, AppStyle.FONT_SEMIBOLD);
    licPill.setSingleLine(true);
    licPill.setPadding(dp(10), dp(4), dp(10), dp(4));
    licPill.setBackground(
        AppStyle.playOpticalCardRipple(
            activity, 14f, AppStyle.playOpticalWellPill(activity, 14f)));
    licPill.setContentDescription("GPL-3.0-or-later，查看许可全文");
    licPill.setOnClickListener(v -> licenses.run());
    LayoutParams licLp = new LayoutParams(-2, -2);
    licLp.leftMargin = dp(8);
    pills.addView(licPill, licLp);
    LayoutParams pillsLp = new LayoutParams(-1, -2);
    pillsLp.topMargin = dp(8);
    hero.addView(pills, pillsLp);

    TextView summary = text("随身的光谱胶片实验室\n本地显影 · 无账号 · 开源无广告", 13, AppStyle.MUTED);
    summary.setGravity(Gravity.CENTER);
    summary.setLineSpacing(dp(5), 1);
    LayoutParams sumLp = new LayoutParams(-1, -2);
    sumLp.topMargin = dp(12);
    hero.addView(summary, sumLp);

    boolean showUpdateAction = checkUpdates != null;
    boolean showSponsorAction = sponsor != null;
    if (showUpdateAction || showSponsorAction) {
      gap(hero, 18);
      AdaptiveActionRow actions = new AdaptiveActionRow(activity, true, 10);
      actions.setTag("about.actions");
      if (showUpdateAction) {
        TextView update = action("检查更新", AppStyle.ON_PRIMARY, AppStyle.PRIMARY);
        AppStyle.action(update, AppStyle.ON_PRIMARY, AppStyle.PRIMARY, UiPolishPolicy.PLAY_CARD_R_DP);
        AppStyle.setTypeface(update, AppStyle.FONT_BOLD);
        update.setSingleLine(true);
        update.setOnClickListener(v -> checkUpdates.run());
        update.setPadding(dp(16), dp(10), dp(16), dp(10));
        updateBadge = new UpdateBadge(update, "可更新", false);
        updateBadge.setTag("about.update");
        actions.addAction(updateBadge, update, 108);
      }
      if (showSponsorAction) {
        TextView sponsorAction = action("赞助开发者", AppStyle.INK, AppStyle.CONTROL);
        AppStyle.action(sponsorAction, AppStyle.INK, AppStyle.CONTROL, UiPolishPolicy.PLAY_CARD_R_DP);
        sponsorAction.setTag("about.sponsor");
        sponsorAction.setContentDescription("自愿赞助 SpektraLens 开发者");
        sponsorAction.setOnClickListener(v -> sponsor.run());
        sponsorAction.setPadding(dp(16), dp(10), dp(16), dp(10));
        actions.addAction(sponsorAction, sponsorAction, 108);
      }
      hero.addView(actions, new LayoutParams(-1, -2));
    }
    content.addView(hero, new LayoutParams(-1, -2));

    // MORE section label tightly grouped above Links card
    TextView secLbl = text("更多", AppStyle.TYPE_MICRO, AppStyle.MUTED);
    AppStyle.setTypeface(secLbl, AppStyle.FONT_BOLD);
    secLbl.setLetterSpacing(.04f);
    secLbl.setAccessibilityHeading(true);
    LayoutParams secLp = new LayoutParams(-1, -2);
    secLp.topMargin = dp(16);
    secLp.bottomMargin = dp(8);
    secLp.leftMargin = secLp.rightMargin = dp(3);
    content.addView(secLbl, secLp);

    LinearLayout links = column();
    links.setBackground(
        AppStyle.playOpticalCardShell(activity, UiPolishPolicy.PLAY_SETTINGS_CARD_R_DP));
    links.setClipToOutline(true);
    AppStyle.applyPlayElevation(links, 1.25f, 3f);
    playLinkRow(
        links,
        R.drawable.ic_about_code,
        "项目地址",
        "github.com/qing1989/SpektraLens",
        true,
        () -> open(PROJECT_URL),
        null);
    playDivider(links);
    playLinkRow(
        links,
        R.drawable.ic_about_spectral,
        "内核地址",
        "github.com/JamesQiu2005/SpektraLab",
        true,
        () -> open(ENGINE_URL),
        null);
    playDivider(links);
    playLinkRow(
        links,
        R.drawable.ic_ui_info,
        "作者小红书",
        "在小红书查看作者主页",
        true,
        () -> open(AUTHOR_URL),
        null);
    playDivider(links);
    playLinkRow(
        links,
        R.drawable.ic_about_disclaimer,
        "免责声明",
        "",
        false,
        this::openStatement,
        "about.disclaimer");
    content.addView(links, new LayoutParams(-1, -2));

    // 38dp R19 [Licenses | Diagnostics] grouped optical capsule
    LinearLayout utilWrap = new LinearLayout(activity);
    utilWrap.setGravity(Gravity.CENTER);
    utilWrap.setClipChildren(false);
    LinearLayout capsule = new LinearLayout(activity);
    capsule.setOrientation(HORIZONTAL);
    capsule.setGravity(Gravity.CENTER_VERTICAL);
    Drawable capsuleGlass = AppStyle.groupedCapsuleBg(activity, UiPolishPolicy.PLAY_TOP_BTN_R_DP);
    capsule.setBackground(new InsetDrawable(capsuleGlass, 0, dp(3), 0, dp(3)));
    capsule.setPadding(dp(6), dp(3), dp(6), dp(3));
    AppStyle.applyPlayElevation(capsule, 1.5f, 3f);
    capsule.addView(
        playCapsuleAction(R.drawable.ic_about_license, "许可全文", "about.licenses", licenses),
        new LayoutParams(-2, dp(38)));
    View vDiv = new View(activity);
    vDiv.setBackgroundColor(AppStyle.playOpticalHairlineColor());
    capsule.addView(vDiv, new LayoutParams(dp(1), dp(16)));
    capsule.addView(
        playCapsuleAction(
            R.drawable.ic_about_diagnostics, "处理诊断", "about.diagnostics", diagnostics),
        new LayoutParams(-2, dp(38)));
    utilWrap.addView(capsule, new LayoutParams(-2, dp(44)));
    LayoutParams utilLp = new LayoutParams(-1, -2);
    utilLp.topMargin = dp(14);
    content.addView(utilWrap, utilLp);

    gap(content, 10);
    TextView network =
        text("仅在应用更新时联网，照片始终留在本机", AppStyle.TYPE_LABEL, AppStyle.MUTED);
    network.setGravity(Gravity.CENTER);
    network.setLineSpacing(dp(4), 1);
    content.addView(network, new LayoutParams(-1, -2));
  }

  private void playLinkRow(
      LinearLayout parent,
      int iconRes,
      String name,
      String detail,
      boolean external,
      Runnable click,
      String tag) {
    LinearLayout row = new LinearLayout(activity);
    row.setOrientation(HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(dp(13), dp(10), dp(13), dp(10));
    row.setMinimumHeight(dp(56));
    if (tag != null) row.setTag(tag);
    row.setFocusable(true);
    row.setClickable(true);
    row.setBackground(
        new RippleDrawable(ColorStateList.valueOf(AppStyle.RIPPLE), null, new android.graphics.drawable.ColorDrawable(Color.WHITE)));
    row.setOnClickListener(
        v -> {
          Haptics.click(v);
          if (click != null) click.run();
        });

    FrameLayout well = new FrameLayout(activity);
    well.setBackground(AppStyle.playOpticalIconWell(activity));
    ImageView lead = new ImageView(activity);
    lead.setImageResource(iconRes);
    lead.setImageTintList(ColorStateList.valueOf(AppStyle.INK));
    lead.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    well.addView(lead, new FrameLayout.LayoutParams(dp(17), dp(17), Gravity.CENTER));
    LayoutParams wellLp =
        new LayoutParams(dp(UiPolishPolicy.PLAY_SETTINGS_WELL_DP), dp(UiPolishPolicy.PLAY_SETTINGS_WELL_DP));
    wellLp.rightMargin = dp(10);
    row.addView(well, wellLp);

    LinearLayout copy = column();
    TextView label = text(name, 14, AppStyle.INK);
    AppStyle.setTypeface(label, AppStyle.FONT_SEMIBOLD);
    label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    copy.addView(label, new LayoutParams(-1, -2));
    boolean hasDetail = detail != null && !detail.isEmpty();
    if (hasDetail) {
      TextView sub = text(detail, 11, AppStyle.MUTED);
      sub.setTextSize(11.5f);
      sub.setMaxLines(2);
      sub.setEllipsize(TextUtils.TruncateAt.END);
      sub.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
      LayoutParams subLp = new LayoutParams(-1, -2);
      subLp.topMargin = dp(2);
      copy.addView(sub, subLp);
    }
    row.addView(copy, new LayoutParams(0, -2, 1));

    ImageView trail = new ImageView(activity);
    trail.setImageResource(
        external ? R.drawable.ic_ui_external : R.drawable.ic_material_chevron_right);
    trail.setImageTintList(ColorStateList.valueOf(AppStyle.MUTED));
    trail.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    LayoutParams trailLp = new LayoutParams(dp(16), dp(16));
    trailLp.leftMargin = dp(8);
    row.addView(trail, trailLp);
    row.setContentDescription(hasDetail ? name + "，" + detail : name);
    parent.addView(row, new LayoutParams(-1, -2));
  }

  private void playDivider(LinearLayout parent) {
    View line = new View(activity);
    line.setBackgroundColor(AppStyle.playOpticalHairlineColor());
    LayoutParams params = new LayoutParams(-1, dp(1));
    params.leftMargin = dp(UiPolishPolicy.PLAY_SETTINGS_DIVIDER_INSET_DP);
    params.rightMargin = dp(13);
    parent.addView(line, params);
  }

  private View playCapsuleAction(int iconRes, String label, String tag, Runnable onClick) {
    LinearLayout btn = new LinearLayout(activity);
    btn.setOrientation(HORIZONTAL);
    btn.setGravity(Gravity.CENTER);
    btn.setPadding(dp(12), 0, dp(12), 0);
    btn.setTag(tag);
    btn.setClickable(true);
    btn.setFocusable(true);
    btn.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(AppStyle.RIPPLE),
            null,
            AppStyle.shape(activity, Color.WHITE, 16f, false)));
    btn.setOnClickListener(
        v -> {
          Haptics.click(v);
          if (onClick != null) onClick.run();
        });
    ImageView ic = new ImageView(activity);
    ic.setImageResource(iconRes);
    ic.setImageTintList(ColorStateList.valueOf(AppStyle.INK));
    ic.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    LayoutParams icLp = new LayoutParams(dp(15), dp(15));
    icLp.rightMargin = dp(6);
    btn.addView(ic, icLp);
    TextView txt = text(label, 12, AppStyle.INK);
    AppStyle.setTypeface(txt, AppStyle.FONT_SEMIBOLD);
    txt.setSingleLine(true);
    btn.addView(txt, new LayoutParams(-2, -2));
    return btn;
  }

  private void addStatementFooterOverlay(FrameLayout wrap) {
    LinearLayout overlay = column();
    overlay.setClipChildren(false);
    overlay.setClipToPadding(false);

    View scrim = new View(activity);
    scrim.setBackground(AppStyle.easedScrim(AppStyle.BG, false));
    scrim.setClickable(false);
    scrim.setFocusable(false);
    scrim.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    overlay.addView(scrim, new LayoutParams(-1, dp(46)));

    FrameLayout bar = new FrameLayout(activity);
    bar.setBackgroundColor(AppStyle.BG);
    bar.setPadding(dp(16), dp(2), dp(16), dp(12));
    bar.setClipChildren(false);
    bar.setClipToPadding(false);

    LinearLayout cta = new LinearLayout(activity);
    cta.setOrientation(HORIZONTAL);
    cta.setGravity(Gravity.CENTER);
    cta.setTag("about.statement.licenses");
    cta.setClickable(true);
    cta.setFocusable(true);
    cta.setBackground(
        AppStyle.playOpticalCardRipple(
            activity,
            UiPolishPolicy.PLAY_DISCLAIMER_CTA_R_DP,
            AppStyle.playOpticalCardShell(activity, UiPolishPolicy.PLAY_DISCLAIMER_CTA_R_DP)));
    cta.setClipToOutline(true);
    AppStyle.applyPlayElevation(cta, 1.75f, 4f);
    cta.setOnClickListener(
        v -> {
          Haptics.click(v);
          licenses.run();
        });
    ImageView ic = new ImageView(activity);
    ic.setImageResource(R.drawable.ic_about_license);
    ic.setImageTintList(ColorStateList.valueOf(AppStyle.INK));
    ic.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    LayoutParams icLp = new LayoutParams(dp(16), dp(16));
    icLp.rightMargin = dp(7);
    cta.addView(ic, icLp);
    TextView txt = text("查看许可全文", 13, AppStyle.INK);
    txt.setTextSize(13.5f);
    AppStyle.setTypeface(txt, AppStyle.FONT_BOLD);
    txt.setSingleLine(true);
    cta.addView(txt, new LayoutParams(-2, -2));

    cta.setMinimumHeight(dp(UiPolishPolicy.PLAY_DISCLAIMER_CTA_H_DP));
    FrameLayout centeredCta =
        FoldableUi.wrapCenteredMaxWidth(activity, cta, FoldableLayout::readingPageMaxDp);
    centeredCta.setClipChildren(false);
    centeredCta.setClipToPadding(false);
    bar.addView(centeredCta, new FrameLayout.LayoutParams(-1, -2));
    overlay.addView(bar, new LayoutParams(-1, -2));
    wrap.addView(overlay, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
  }

  private void buildStatement() {
    LinearLayout content = content(statement);
    String appName = activity.getString(R.string.app_name);
    if (true) {
      content.setPadding(dp(16), dp(6), dp(16), dp(82));
      content.setClipChildren(false);
      content.setClipToPadding(false);

      LinearLayout introduction = column();
      introduction.setBackground(
          AppStyle.playOpticalCardShell(activity, UiPolishPolicy.PLAY_SETTINGS_CARD_R_DP));
      introduction.setClipToOutline(true);
      AppStyle.applyPlayElevation(introduction, 1.25f, 3f);
      introduction.setPadding(dp(15), dp(13), dp(15), dp(13));
      TextView chip = text("说明与开源致谢", 10, AppStyle.playOpticalAccentPillInk());
      chip.setTextSize(9.5f);
      AppStyle.setTypeface(chip, AppStyle.FONT_BOLD);
      chip.setLetterSpacing(.06f);
      chip.setPadding(dp(8), dp(3), dp(8), dp(3));
      chip.setBackground(AppStyle.playOpticalAccentPill(activity, 12f));
      LayoutParams chipLp = new LayoutParams(-2, -2);
      chipLp.bottomMargin = dp(8);
      introduction.addView(chip, chipLp);
      TextView intro =
          text(
              "本页说明 "
                  + appName
                  + " 的用途、数据处理方式、开源来源与能力边界。"
                  + "各组件的完整授权条件以「许可全文」中的原始文本为准。",
              12,
              AppStyle.MUTED);
      intro.setTextSize(12.5f);
      intro.setLineSpacing(dp(5), 1);
      introduction.addView(intro, new LayoutParams(-1, -2));
      content.addView(introduction, new LayoutParams(-1, -2));
    } else {
      gap(content, 16);
      LinearLayout introduction = card();
      introduction.setPadding(dp(20), dp(20), dp(20), dp(20));
      TextView intro =
          paragraph("本页说明 " + appName + " 的用途、数据处理方式、开源来源与能力边界。" + "各组件的完整授权条件以「许可全文」中的原始文本为准。");
      introduction.addView(intro, new LayoutParams(-1, -2));
      content.addView(introduction, new LayoutParams(-1, -2));
    }

    statementSection(
        content,
        1,
        "软件性质",
        appName
            + " 是独立的 Android 本地照片编辑与光谱胶片模拟工具，基于 spektrafilm 模型和 SpektraLab 原生引擎，"
            + "使用 380–780 nm、5 nm 间隔的 81 波长数据进行计算。\n\n"
            + "本项目并非上游项目或胶片、相纸厂商的官方应用。胶片与相纸名称用于标识所模拟的材料，"
            + "不表示与相关品牌存在隶属、合作或背书关系。");
    statementSection(
        content,
        2,
        "本地处理与权限",
        false
            ? "本软件无需账号，不上传照片，不收集设备标识或遥测数据。照片读取与显影完全在手机本地完成；"
                + "导入照片仅通过系统照片选择器与系统文件选择器访问你主动选中的单项文件，不申请宽泛相册读写权限，"
                + "编辑记录保存在本机，导出的照片写入 Pictures / "
                + appName
                + "。\n\n"
                + "一次性买断的 "
                + appName
                + " Pro 由 Google Play 结算系统独立处理，本应用不采集银行卡或支付账号信息，"
                + "仅在本地缓存已验证的解锁状态以支持离线暗房使用。\n\n"
                + "删除应用或清除应用数据可能移除本机编辑记录与导入副本，请自行保留原始照片和重要导出文件。"
            : "本软件无需账号，不上传照片，不收集设备标识或遥测数据。照片读取与显影在手机本地完成；"
                + "相册访问范围由你的系统授权决定，编辑记录保存在本机，导出的照片写入 Pictures / SpektraLens。\n\n"
                + "自愿赞助页只在本地展示随应用内置的微信赞赏码，不读取、保存或上传付款信息，也不校验或记录付款结果；"
                + "实际付款由微信处理，并受其账户与风控规则约束。\n\n"
                + "删除应用或清除应用数据可能移除本机编辑记录与导入副本，请自行保留原始照片和重要导出文件。");
    statementSection(
        content,
        3,
        "更新与外部链接",
        false
            ? "本渠道版本的应用更新与 Pro 购买记录均由 Google Play 官方服务托管，应用内不包含自更新下载器或安装包安装流程。"
                + "照片始终在本机离线处理。\n\n"
                + "项目地址、内核地址和隐私政策链接通过系统浏览器打开，外部服务的数据处理方式以其自身说明为准。"
            : "打开应用时会在后台检查版本，也可手动检查更新。网络仅用于获取更新清单与下载更新包，"
                + "照片始终在本机处理。更新清单来自本项目的固定 GitHub Release 地址，"
                + "APK 通过 HTTPS 下载并在安装前校验 SHA-256；安装仍需系统授权和你的确认，不会静默安装。\n\n"
                + "项目地址、内核地址和作者主页通过系统浏览器或对应应用打开，外部服务的数据处理方式以其自身说明为准。");
    statementSection(
        content,
        4,
        "模拟效果与设备限制",
        "显影结果是基于模型的数字模拟，不保证与某一卷实体胶片、冲洗工艺、扫描仪或显示设备完全一致。"
            + "颗粒、光晕、片边与日期水印属于模拟或呈现效果，日期文字不作为拍摄时间的证明。\n\n"
            + "RAW 使用 LibRaw 解码；编辑预览最长边为 1024 像素，导出重新读取原文件，支持 sRGB JPEG、16 位 PNG 与 16 位 TIFF。"
            + "极大图和高强度效果仍受设备内存、GPU 与系统限制，无法保证所有设备的处理速度与稳定性。"
            + "当前未开放批量处理和专业输出色域。");
    statementSection(
        content,
        5,
        "照片与使用责任",
        "你导入照片的权利不会因使用本软件而转让给本项目。请确认你有权编辑、使用和发布相关照片，"
            + "并尊重原作者署名、肖像、隐私及其他相关权利。\n\n"
            + "内置示例照片与第三方素材保留各自许可证；本软件的开源许可不替代这些素材的使用条件。"
            + "发布模拟结果前，建议核对画面、颜色、日期及导出内容，并备份重要文件。");
    statementSection(
        content,
        6,
        "开源来源与致谢",
        "原始模型与彩色配置：Andrea Volpato / spektrafilm（https://github.com/andreavolpato/spektrafilm）。\n"
            + "原生引擎：Hanze Qiu 与 SpektraLab 贡献者（https://github.com/JamesQiu2005/SpektraLab）。\n"
            + (false
                ? "黑白胶片、相纸与去防光晕电影卷数据：Hanze Qiu / SpektraLab，根据公开技术资料建立。\n"
                : "黑白胶片、相纸与 CineStill alias 数据：Hanze Qiu / SpektraLab，根据厂家公开技术资料建立。\n")
            + "移动 GPU 参考：SAINTTaiYi / SpektraLab-Android v1.3.3j。\n"
            + "界面功能图标：Google Material Icons，Apache-2.0。\n"
            + "Android 客户端与 JNI：本项目移植。\n\n"
            + "程序代码使用 GPL-3.0-or-later；原始 spektrafilm 配置与 LUT 使用 CC BY-SA 4.0（仅作用于配置与 LUT 本身，你拍摄或导出的成品照片不受 CC BY-SA 4.0 约束）。"
            + "黑白产品数据保留 SpektraLab 原始来源说明；所有上游配置数据均未经修改。"
            + "LibRaw、SwiftShader、Vulkan、Material Icons 及其他依赖保留各自许可证和原作者声明。\n\n"
            + "内置示例照片由项目作者提供。"
            + "胶卷图标由 "
            + appName
            + " 根据各款型号独立绘制，不包含历史第三方 PNG 图标。"
            + "完整版权、署名、NOTICE、CITATION 与授权文本可在下方「许可全文」中查看。");
    statementSection(
        content,
        7,
        "担保与责任范围",
        "本软件依据适用的开源许可证按现状提供，不承诺其功能、模拟结果或兼容性适合某一特定用途。"
            + "在适用法律允许的范围内，担保与责任限制以相关许可证为准。"
            + "本说明不限制开源许可证授予的权利，也不排除法律规定不得排除的责任。");
    if (!true) {
      gap(content, 24);
      TextView fullLicense = action("查看许可全文", AppStyle.INK, AppStyle.CONTROL);
      fullLicense.setPadding(dp(24), dp(14), dp(24), dp(14));
      fullLicense.setOnClickListener(v -> licenses.run());
      content.addView(fullLicense, new LayoutParams(-1, -2));
    }
  }

  private void statementSection(LinearLayout parent, int number, String heading, String body) {
    if (true) {
      LinearLayout card = column();
      card.setBackground(
          AppStyle.playOpticalCardShell(activity, UiPolishPolicy.PLAY_SETTINGS_CARD_R_DP));
      card.setClipToOutline(true);
      AppStyle.applyPlayElevation(card, 1.25f, 3f);
      card.setPadding(dp(15), dp(13), dp(15), dp(13));

      LinearLayout row = new LinearLayout(activity);
      row.setGravity(Gravity.CENTER_VERTICAL);
      TextView count =
          text(
              String.format(java.util.Locale.ROOT, "%02d", number),
              AppStyle.TYPE_MICRO,
              AppStyle.playOpticalAccentPillInk());
      AppStyle.setNumericTypeface(count, AppStyle.FONT_BOLD);
      count.setGravity(Gravity.CENTER);
      GradientDrawable badgeBg = new GradientDrawable();
      badgeBg.setShape(GradientDrawable.OVAL);
      badgeBg.setColor(AppStyle.playOpticalAccentPillFill());
      badgeBg.setStroke(Math.max(1, dp(1)), AppStyle.ACCENT_BORDER);
      count.setBackground(badgeBg);
      row.addView(
          count,
          new LayoutParams(
              dp(UiPolishPolicy.PLAY_DISCLAIMER_NUM_DP), dp(UiPolishPolicy.PLAY_DISCLAIMER_NUM_DP)));

      TextView label = text(heading, 14, AppStyle.INK);
      label.setTextSize(14.5f);
      AppStyle.setTypeface(label, AppStyle.FONT_BOLD);
      label.setAccessibilityHeading(true);
      LayoutParams labelParams = new LayoutParams(0, -2, 1);
      labelParams.leftMargin = dp(10);
      row.addView(label, labelParams);
      card.addView(row, new LayoutParams(-1, -2));

      TextView bodyView = text(body, 12, AppStyle.MUTED);
      bodyView.setTextSize(12.5f);
      bodyView.setLineSpacing(dp(5), 1);
      LayoutParams bodyLp = new LayoutParams(-1, -2);
      bodyLp.topMargin = dp(7);
      card.addView(bodyView, bodyLp);

      LayoutParams cardLp = new LayoutParams(-1, -2);
      cardLp.topMargin = dp(10);
      parent.addView(card, cardLp);
      return;
    }
    gap(parent, 24);
    LinearLayout row = new LinearLayout(activity);
    row.setGravity(Gravity.CENTER_VERTICAL);
    TextView count = text(String.format(java.util.Locale.ROOT, "%02d", number), AppStyle.TYPE_MICRO, AppStyle.GOLD);
    AppStyle.setNumericTypeface(count);
    AppStyle.setTypeface(count, AppStyle.FONT_BOLD);
    count.setGravity(Gravity.CENTER);
    count.setBackground(AppStyle.shape(activity, AppStyle.CONTROL, 7f, true));
    row.addView(count, new LayoutParams(dp(24), dp(24)));
    TextView label = text(heading, AppStyle.TYPE_HEADING, AppStyle.INK);
    AppStyle.setTypeface(label, AppStyle.FONT_BOLD);
    label.setAccessibilityHeading(true);
    LayoutParams labelParams = new LayoutParams(0, -2, 1);
    labelParams.leftMargin = dp(12);
    row.addView(label, labelParams);
    parent.addView(row, new LayoutParams(-1, -2));
    gap(parent, 14);
    parent.addView(paragraph(body), new LayoutParams(-1, -2));
  }

  private void open(String url) {
    try {
      activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
    } catch (android.content.ActivityNotFoundException error) {
      AppNotice.showLong(activity, "没有可打开此链接的应用");
    }
  }

  private ScrollView scroll() {
    ScrollView scroll = new ScrollView(activity);
    scroll.setFillViewport(true);
    scroll.setClipToPadding(false);
    scroll.setVerticalScrollBarEnabled(false);
    return scroll;
  }

  private LinearLayout content(ScrollView scroll) {
    // A centered column keeps both small phones and foldables/tablets readable.
    LinearLayout content = column();
    content.setPadding(dp(20), dp(8), dp(20), dp(32));
    FrameLayout centered =
        FoldableUi.wrapCenteredMaxWidth(
            activity,
            content,
            widthDp -> {
              int max = FoldableLayout.readingPageMaxDp(widthDp);
              return max > 0 ? max : 600;
            });
    scroll.addView(centered, new ScrollView.LayoutParams(-1, -2));
    return content;
  }

  private LinearLayout column() {
    LinearLayout layout = new LinearLayout(activity);
    layout.setOrientation(VERTICAL);
    return layout;
  }

  private LinearLayout card() {
    LinearLayout card = column();
    card.setBackground(AppStyle.shape(activity, AppStyle.SURFACE, AppStyle.R_MEDIUM, true));
    card.setClipToOutline(true);
    return card;
  }

  private void sectionLabel(LinearLayout parent, String name) {
    gap(parent, 18);
    TextView label = text(name, AppStyle.TYPE_MICRO, AppStyle.MUTED);
    AppStyle.setTypeface(label, AppStyle.FONT_BOLD);
    label.setAccessibilityHeading(true);
    label.setPadding(dp(4), 0, dp(4), dp(8));
    parent.addView(label, new LayoutParams(-1, -2));
  }

  private void linkRow(LinearLayout parent, String name, String detail, Runnable click) {
    LinearLayout row = new LinearLayout(activity);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(dp(20), dp(17), dp(20), dp(17));
    row.setMinimumHeight(dp(76));
    row.setBackground(
        new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(AppStyle.RIPPLE),
            null,
            AppStyle.shape(activity, android.graphics.Color.WHITE, AppStyle.R_MEDIUM, false)));
    row.setFocusable(true);
    row.setOnClickListener(v -> click.run());
    LinearLayout copy = column();
    row.addView(copy, new LayoutParams(0, -2, 1));
    TextView label = text(name, AppStyle.TYPE_TITLE, AppStyle.INK);
    AppStyle.setTypeface(label, AppStyle.FONT_MEDIUM);
    label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    copy.addView(label, new LayoutParams(-1, -2));
    gap(copy, 5);
    TextView subtitle = text(detail, AppStyle.TYPE_LABEL, AppStyle.MUTED);
    subtitle.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    copy.addView(subtitle, new LayoutParams(-1, -2));
    ImageView arrow = new ImageView(activity);
    arrow.setImageResource(R.drawable.ic_material_chevron_right);
    arrow.setImageTintList(android.content.res.ColorStateList.valueOf(AppStyle.MUTED));
    arrow.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    LayoutParams arrowParams = new LayoutParams(dp(20), dp(20));
    arrowParams.setMarginStart(dp(16));
    row.addView(arrow, arrowParams);
    row.setContentDescription(name + "，" + detail);
    parent.addView(row, new LayoutParams(-1, -2));
  }

  private void divider(LinearLayout parent) {
    View line = new View(activity);
    line.setBackgroundColor(AppStyle.DIVIDER);
    LayoutParams params = new LayoutParams(-1, dp(1));
    params.leftMargin = params.rightMargin = dp(20);
    parent.addView(line, params);
  }

  private TextView badge(String label, int color, int fill, boolean accentBorder) {
    TextView view = text(label, AppStyle.TYPE_LABEL, color);
    view.setPadding(dp(12), dp(7), dp(12), dp(7));
    android.graphics.drawable.GradientDrawable bg =
        AppStyle.shape(activity, fill, AppStyle.R_SMALL, !accentBorder);
    if (accentBorder) bg.setStroke(Math.max(1, dp(1)), AppStyle.ACCENT_BORDER);
    view.setBackground(bg);
    return view;
  }

  private TextView action(String label, int color, int fill) {
    TextView view = text(label, AppStyle.TYPE_TITLE, color);
    view.setGravity(Gravity.CENTER);
    view.setMinHeight(dp(44));
    AppStyle.pillAction(view, color, fill);
    view.setPadding(dp(16), dp(10), dp(16), dp(10));
    return view;
  }

  private TextView paragraph(String value) {
    TextView view = text(value, AppStyle.TYPE_TITLE, AppStyle.MUTED);
    view.setLineSpacing(dp(7), 1);
    return view;
  }

  private TextView text(String value, int size, int color) {
    TextView view = new TextView(activity);
    view.setText(value);
    view.setTextSize(size);
    view.setTextColor(color);
    view.setIncludeFontPadding(false);
    AppStyle.setTypeface(view, AppStyle.FONT_REGULAR);
    return view;
  }

  private void gap(LinearLayout parent, int height) {
    parent.addView(new View(activity), new LayoutParams(1, dp(height)));
  }

  private int dp(int value) {
    return AppStyle.dp(activity, value);
  }
}
