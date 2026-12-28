// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import android.annotation.SuppressLint;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public final class MainActivity extends Activity {
  static int BG = AppStyle.BG,
      INK = AppStyle.INK,
      MUTED = AppStyle.MUTED,
      GOLD = AppStyle.GOLD,
      LINE = AppStyle.OUTLINE,
      DISABLED_ICON = AppStyle.DISABLED;
  /** 面板下沿的渐隐高度（dp）：提示「下面还有」，滚到底就淡出。 */
  static final int FADE_ROW_DP = 24;
  /** 面板的最大高度（dp）：有缩略图条时 320dp；隐藏缩略图条时顺势拉高至 376dp。 */
  static final int PANEL_MAX_DP = 320;
  static final int PANEL_MAX_EXPANDED_DP = 376;
  private static final int EDITOR_STRIP_DP = 64;
  private static final long PANEL_MOTION_MS = 135, TOOL_MOTION_MS = 100;

  private static void syncStyleAliases() {
    BG = AppStyle.BG;
    INK = AppStyle.INK;
    MUTED = AppStyle.MUTED;
    GOLD = AppStyle.GOLD;
    LINE = AppStyle.OUTLINE;
    DISABLED_ICON = AppStyle.DISABLED;
  }
  static final int MAX_BATCH_IMPORT = PhotoFormatPolicy.MAX_BATCH_IMPORT;
  private static final int REQUEST_IMPORT_FILES = 42;
  private static final PathInterpolator EDITOR_EASING = new PathInterpolator(.2f, 0f, 0f, 1f);
  private static final int GALLERY_WARM_COUNT = 9;
  private static final long GALLERY_CACHE_BYTES = 24L * 1024 * 1024;
  private static final String LIGHT_LEAK_AMOUNT = "light_leak_amount";
  private static final String LIGHT_LEAK_SEED = "light_leak_seed";
  private static final String LIGHT_LEAK_PLACEMENT = "light_leak_placement";
  private static final String LIGHT_LEAK_LAYOUT = "light_leak_layout";
  private static final int CURRENT_LIGHT_LEAK_LAYOUT = 3;
  private static final String LIGHT_LEAK_MODE = "light_leak_mode";
  private static final String LIGHT_LEAK_MONOCHROME = "light_leak_monochrome";
  private static final String FIRST_ROLL_LEAK = "first_roll";
  private static final String TOP_COLOR_GLOW = "top_color_glow";
  private static final String LEADER_BURN = "leader_burn";
  private static final int FIXED_LIGHT_LEAK_AMOUNT = 100;
  private UpdateController updates;
  private final Set<String> favoriteFilms = new LinkedHashSet<>();
  private final Map<String, ImageView> filmBadges = new HashMap<>();
  private final Map<String, FrameLayout> filmFrames = new HashMap<>();
  private String favoriteMenuId;
  private View favoriteMenuOverlay;
  private enum HomeTab {
    HOME,
    LIGHT_TABLE,
    SETTINGS
  }

  private static final class NavTabSlot {
    final LinearLayout container;
    final ImageView icon;
    final TextView label;

    NavTabSlot(LinearLayout container, ImageView icon, TextView label) {
      this.container = container;
      this.icon = icon;
      this.label = label;
    }
  }

  private SettingsPage settingsPage;
  private LightTablePage lightTablePage;
  private ScrollView homeScroll;
  private FrameLayout homeScrollWrap;
  private FrameLayout homeTabHost;
  private FrameLayout homeNav;
  private View homeNavIndicator;
  private PlayHomeNavRow playHomeNavRow;
  private int homeNavSlotWidth;
  private int systemBarBottomPx;
  private int imeBottomPx;
  private View settingsNavDot;
  private static final int[] HOME_NAV_ICONS = {
    R.drawable.ic_ui_nav_home, R.drawable.ic_ui_nav_lighttable, R.drawable.ic_ui_nav_settings
  };
  private static final int[] HOME_NAV_ACTIVE_ICONS = {
    R.drawable.ic_ui_nav_home_active,
    R.drawable.ic_ui_nav_lighttable_active,
    R.drawable.ic_ui_nav_settings_active
  };
  private final NavTabSlot[] homeNavSlots = new NavTabSlot[HomeTab.values().length];
  private HomeTab activeHomeTab = HomeTab.HOME;
  private boolean homeNavSuppressedByTab;
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final Runnable releaseIdleExportSession = this::releaseExportSession;
  private volatile int exportGeneration;

  private void releaseExportSession() {
    main.removeCallbacks(releaseIdleExportSession);
    ++exportGeneration;
    SpectralRenderer current = renderer;
    if (current != null && current.hasExportSession() && !worker.isShutdown())
      worker.execute(current::releaseExport);
  }

  private final ExecutorService thumbnailIo = Executors.newSingleThreadExecutor();
  private final ExecutorService bootStateIo = Executors.newSingleThreadExecutor();
  private final ExecutorService libraryWriter = Executors.newSingleThreadExecutor();
  private final Object libraryFileLock = new Object();
  private final java.util.concurrent.atomic.AtomicInteger libraryWritesPending =
      new java.util.concurrent.atomic.AtomicInteger();
  private volatile long libraryWrittenVersion;
  private long libraryWriteVersion;
  private volatile boolean libraryDirty;
  private Runnable libraryWritePending;
  private final ThumbnailWorkQueue homeThumbJobs = new ThumbnailWorkQueue();
  private final PendingBitmaps thumbnailDeliveries = new PendingBitmaps();
  private volatile boolean homeThumbPaused = true;
  private volatile int mainPreviewRevision = -1;
  private String developedPhotoId, developedRecipe;
  private Bitmap storedHomeLook;
  private String storedHomeLookId;
  private final ExecutorService importWorker = Executors.newFixedThreadPool(2);
  private volatile PhotoImportJob activeImport;
  private volatile long photoLoadGeneration;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ArrayList<View> controls = new ArrayList<>();
  private final ArrayList<Stock> films = new ArrayList<>(), papers = new ArrayList<>();
  private JSONObject settings = new JSONObject();
  private SharedPreferences prefs;
  private LinearLayout root, editor, header, editorBody, previewColumn, toolsColumn;
  private LinearLayout statusRow;
  private LinearLayout wbEyedropperHud;
  private View wbEyedropperSwatch;
  private TextView wbEyedropperHudLabel;
  private boolean wbEyedropperActive;
  private FrameLayout photoStage;
  private EditorPhotoStrip editorStrip;
  private OnBackInvokedCallback backCallback;
  private boolean curveHintShown;
  private ScrollView panelScroll;
  private View panelFade, panelTopFade;
  /** 预览区与工具列之间的弹性间隔：把工具列（面板 + 导航）推到底，贴住屏幕下沿。 */
  private View panelSpacer;
  private TextView status,
      filmTitle,
      filmSub,
      paperTitle,
      paperSub,
      fileLabel,
      exportButton;
  private PhotoView photo;
  private View progress;
  private Bitmap source, developed, compared;
  private final Object compareCacheLock = new Object();
  private Bitmap cachedCompareSource, cachedCompareBitmap;
  private String cachedCompareKey = "";
  private File sourceFile;
  private JSONObject sourceMetadata = new JSONObject();
  private int fullWidth, fullHeight;
  private boolean sourceRaw;
  private String gradeSection = "基础",
      curveChannel = "rgb",
      balanceZone = "midtones",
      hslBand = "red";
  private volatile boolean destroyed;
  private volatile int revision;
  private volatile int editRevision;
  private volatile int frameLoadTicket;
  private long engine; // readiness marker; native engine pointers remain in the renderer process.
  private volatile SpectralRenderer renderer;
  // 画廊只展示原片的默认胶片风格；二次调节仅影响主预览，不使画廊缓存失效。
  private final LinkedHashMap<String, Bitmap> filmThumbs =
      new LinkedHashMap<>(32, .75f, true);
  private final Set<String> thumbQueued = new HashSet<>();
  private String thumbPrint = "";
  private volatile int thumbGeneration;
  private boolean thumbBusy;
  private ThumbnailDiskCache filmDiskCache;
  /** Per-border live thumbnails of the current photo, keyed by FrameStyle id. */
  private final java.util.LinkedHashMap<String, Bitmap> edgeThumbs = new java.util.LinkedHashMap<>();
  private final java.util.HashMap<String, String> edgeThumbPrints = new java.util.HashMap<>();
  private final java.util.ArrayList<EdgeSlot> edgeSlots = new java.util.ArrayList<>();
  private final java.util.Set<String> edgeFailed =
      java.util.Collections.synchronizedSet(new java.util.HashSet<>());
  private ThumbnailDiskCache edgeDiskCache;
  private Bitmap edgeBaseBitmap;
  private String edgeBasePrint = "";
  private volatile String edgePhotoKey = "";
  private volatile String edgePrint = "";
  private volatile boolean edgeBusy;
  private boolean edgeWarmScheduled;
  private String edgeHydratedPrint = "";
  /** Gallery order, also the order border samples are warmed and rendered in. */
  private static final FrameStyle[] EDGE_STYLES = {
    FrameStyle.NONE,
    FrameStyle.WHITE,
    FrameStyle.INSTANT,
    FrameStyle.BLACK_135,
    FrameStyle.WARM_135,
    FrameStyle.SILVER_135,
    FrameStyle.SLIDE,
    FrameStyle.MEDIUM_120,
    FrameStyle.SHEET,
    FrameStyle.MEDIUM_645,
    FrameStyle.FULL_135,
    FrameStyle.SUPER_8,
    FrameStyle.SHEET_NOTCH,
    FrameStyle.FILM_CARD_WHITE,
    FrameStyle.FILM_CARD_BLACK
  };
  private final Runnable edgeRefreshRunnable = this::pumpEdgeThumbs;
  private TextView frameCurrentStyleView;
  private View frameWidthSection, frameNumberSection, frameCaptionSection;
  private View gradeColorResetBtn, gradeSharpenResetBtn;
  private View vignetteRangeBox, sharpenDetailBox;
  /** Last border-sample batch timing, surfaced in 处理诊断 so it can be read on device. */
  private volatile String edgeTiming = "边框样张：尚无记录";

  private static final class EdgeSlot {
    final FrameStyle style;
    final LinearLayout tile;
    final FrameLayout tray;
    final FrameSampleView sample;
    final TextView label;

    EdgeSlot(
        FrameStyle style,
        LinearLayout tile,
        FrameLayout tray,
        FrameSampleView sample,
        TextView label) {
      this.style = style;
      this.tile = tile;
      this.tray = tray;
      this.sample = sample;
      this.label = label;
    }
  }
  private String filmCacheResources = "";
  private final Set<String> thumbDiskChecked = new HashSet<>();
  private final Map<String, Integer> thumbDiskPending = new HashMap<>();
  private final Map<String, String> thumbStockDiskKeys = new HashMap<>();
  private final Set<String> removedGalleryPhotos = ConcurrentHashMap.newKeySet();
  private final java.util.concurrent.atomic.AtomicInteger thumbWrites =
      new java.util.concurrent.atomic.AtomicInteger();
  private volatile long thumbRenderCount, homeThumbRenderCount;
  private volatile long mainOpenCount, thumbOpenCount, thumbBatchCount;
  private long thumbDiskHits;
  private String galleryPerfPrint = "";
  private long galleryPerfStartMs;
  private boolean galleryPerfFirstCardLogged;
  private boolean galleryPerfFirstScreenLogged;
  private final Set<String> galleryPerfTargetStocks = new LinkedHashSet<>();
  private int galleryPerfRenders, galleryPerfDiskHits, galleryPerfProbesSkipped;
  private long galleryPerfOpenSumMs, galleryPerfRenderSumMs;
  private boolean galleryLookaheadActive;
  private final Runnable galleryLookaheadRunnable = this::pumpGalleryLookahead;
  private String warmPrint = "";
  private int warmIndex;
  private final ArrayList<String> warmStocks = new ArrayList<>();
  private final Set<String> thumbFailed = new HashSet<>();
  private final Map<String, Integer> thumbRetries = new HashMap<>();
  private int previewWorkTicket = -1;
  // 面板每次重建都会换掉 ImageView，所以渲染完成时不能只认建时的那个引用。
  private final Map<String, ImageView> thumbTargets = new HashMap<>();
  // 面板重建后引擎可能还没就绪，缩略图请求会被跳过；就绪/渲染完成后要能再补一次。
  private HorizontalScrollView filmScrollRef;
  private View filmGridRef;
  private ScrollView filmGridScrollRef;
  private List<ImageView> thumbViewsRef = new ArrayList<>();
  private List<String> thumbStocksRef = new ArrayList<>();
  private int thumbStridePx, thumbSizePx;
  // 画廊的滚动位置按「分类」各自记忆：切到某分类时回到它上次停留的位置，没动过手就从第一张
  // 开始。每导入一张新照片清空一次，并从「全部」第一张重新开始。
  // pendingFilmScrollX 由「点卡片 / 点分类 / 换照片」显式指定，-1 表示本次没有指定。
  private String filmSessionKey = "";
  private final Map<String, Integer> categoryScrollX = new HashMap<>();
  private int filmCategoryBarScrollX;
  private int pendingFilmScrollX = -1;
  private int paperGradeScrollX;
  private int frameStyleScrollX;
  private int engineBootGeneration;
  private long engineBootStarted;
  private boolean engineBootPending;
  /** Silent restarts of a dead compatibility renderer, reset by the next finished preview. */
  private int cpuRecoveryCount;
  private long cpuRecoveryAt;
  /** GPU process deaths within one minute; 2 deaths fall back to CPU for this session only. */
  private int gpuCrashCount;
  private long gpuCrashAt;
  /** One-shot backend for the next boot without rewriting the user's saved engine mode. */
  private String pendingBootMode;
  private String engineBootStage = "连接计算进程";
  private boolean bootStateReading;
  private volatile Bitmap openedSource;
  /** Source currently opened at gallery resolution, so one stock batch pays for one open. */
  private volatile Bitmap thumbSource;
  private volatile boolean editorSourceLoading;
  /** One owned, 1024px raster preview from the latest successful import, waiting to be opened. */
  private LoadedPhoto importedEditorPreview;
  private boolean ready, comparing, batchImportKeepAwake;
  private volatile boolean exporting, batchImportRunning;
  private String filename = "胶片边缘 · 示例照片";
  private Runnable pending;
  private final Map<String, SeekBar> sliders = new HashMap<>();
  private final Map<String, TextView> values = new HashMap<>();
  private FrameLayout screens;
  private AboutPage aboutPage;
  private SponsorPage sponsorPage;
  private LinearLayout homeScreen, editorScreen, panel, filmCards, historyList;
  private SlidingTabBar tabRow;
  private FrameLayout homeStage, homeHeroBox, homeNavPill, editorMetaRow;
  private FrameLayout homeFloatingHeader, homeEmptyImportHost, homePopulatedImportHost, homePopulatedImportRow;
  private LinearLayout homeFloatingHeaderInner, homeHead, homeContent, homeTopActions, homeEmptyWelcome, homePopulatedSection;
  private LinearLayout homeFilterRow, homeFrameCounterRow, homeFilterBar, homeSelectionHeader;
  private ImageView homeHero;
  private TextView homeTitle, homeSlogan, homeTopImportButton, homeFrameCounter, homeSelectionClose;
  private TextView homeFilterAll, homeFilterFavorites;
  private TextView homeImportCancel, homePrivacyView;
  private ImportButtonLayout homeImportSlot;
  private ImportProgressDrawable homeImportProgress;
  private HomePhotoImages homeImages;
  private TextView homeImportButton, homeImportHint, batchPasteBar, manageDeleteBar, manageExportBar, homeManage;
  private View manageActionRow;
  private TextView historyTitle, homeSelectAll, homeClearSelection;
  private LinearLayout manageHeaderActions;
  private final LinkedHashSet<String> manageSelection = new LinkedHashSet<>();
  private boolean manageMode;
  private BatchExportSession batchExport;
  private boolean homeFavoritesOnly;
  private boolean homeImportProgressVisible;
  private boolean importStartedFromEmpty;
  private ValueAnimator homeImportHostAnimator;
  private FrameLayout batchPasteShell;
  private final Map<String, BatchCardViews> batchCardViews = new HashMap<>();
  private GallerySheet gallerySheet;
  private String filePickerSettings;
  private LibraryActionSheet frameActions;
  private ExportSheet exportSheet;
  private int selectedTab;
  private int lastBuiltPanelTab = -1;
  private String lastBuiltGradeSection = "";
  private boolean panelCollapsed;
  private boolean holdCompareChromeHidden;
  private boolean editorExportReadyStyle, editorExportSheetOpen;
  private TextView scrubHudView;
  private boolean scrubFocusActive;
  private View scrubActiveRow;
  private String scrubActiveLabel = "";
  private final Map<View, Float> scrubAlphas = new HashMap<>();
  private final Map<TextView, SliderBadgeState> sliderBadges = new HashMap<>();
  private String activePresetId;

  private static final class SliderBadgeState {
    final SeekBar bar;
    final GradientDrawable bg;
    final int defaultProgress;
    final int strokePx;
    int fillColor;
    int strokeColor;
    boolean edited;
    boolean active;

    SliderBadgeState(SeekBar bar, GradientDrawable bg, int defaultProgress, int strokePx) {
      this.bar = bar;
      this.bg = bg;
      this.defaultProgress = defaultProgress;
      this.strokePx = strokePx;
    }
  }
  private static final String HISTOGRAM_OPEN_PREF = "histogram_open";
  private static final String HDR_EXPORT_PREF = "hdr_export";
  private static final String HDR_HEIC_PREF = "hdr_heic";
  private boolean histogramOpen;
  private boolean hdrExport;
  private boolean hdrHeic;
  private volatile boolean histogramVisible;
  private int histogramPendingRevision = -1;
  private HistogramPanel histogramPanel;
  private View lightLeakShuffle;
  /** The histogram may occupy index 0, so keep a reference to the scrolling body. */
  private View panelBody;
  private ImageButton histogramButton;
  private PreviewAnalysis previewAnalysis;
  private ValueAnimator panelAnimator;
  private String filmCategory = "全部";
  private int prevFilmCategoryIndex = -1;
  private int prevCurveChannelIndex = -1;
  private int prevFilmModeIndex = -1;
  private int prevGradeSectionIndex = -1;
  private String pulseFilmId;
  private boolean animateCurveChannelSwap;
  private boolean hasShownEditor;
  private final ArrayList<Frame> library = new ArrayList<>();
  private final LinkedHashSet<String> batchSelection = new LinkedHashSet<>();
  private String activeId = "demo";
  private String editorPhotoId = "";
  private final ArrayDeque<String> undoStack = new ArrayDeque<>(), redoStack = new ArrayDeque<>();
  private String committed;
  private ImageButton undoButton, redoButton, cropButton, compareButton;
  private View cropActiveDot;
  private CropPage cropPage;
  private TextView resetButton;
  private View wideDivider;
  private LinearLayout editorMetaLeftGroup, editorMetaRightGroup;
  private View editorMetaLeftDiv, editorMetaHistDiv;
  private String gradeLightSub = "明暗";
  private String textureSection = "柔焦滤镜";
  private String textureGrainSub = "颗粒与光晕";
  private String textureOpticsSub = "胶片光学";
  private boolean dateFineOpen;
  private boolean borderAdjustOpen;
  private TextView recentCount;
  /** 上一次渲染历史列表时的内容指纹，用来跳过无意义的重建。 */
  private String historySignature;
  private boolean batchPasteMode;
  private volatile int batchImportGeneration;
  private boolean editorNeedsSync;
  private int homeExportGeneration;
  private String editorBaselineId, editorBaselineParams, editorStartSettings;
  private boolean editorBaselineEdited;
  private Dialog editorExitDialog;

  private static final class Frame {
    String id, name, path, params;
    boolean favorite;
    long sourceTimestamp, importedAt, lastSavedAt;
    String sourceMediaId = "";
    boolean edited;
    String formatLabel = "";
    long fileSize = -1;
    private String cachedStockParams;
    private String cachedStockId = "";

    Frame(String i, String n, String p, String s) {
      id = i;
      name = n;
      path = p;
      params = s;
    }

    String filmStockId() {
      if (params == null || params.isEmpty()) return "";
      if (params.equals(cachedStockParams)) return cachedStockId;
      cachedStockParams = params;
      try {
        cachedStockId = new JSONObject(params).optString("film_stock", "");
      } catch (Exception ignored) {
        cachedStockId = "";
      }
      return cachedStockId;
    }

    boolean hasCachedMetadata() {
      return formatLabel != null && !formatLabel.isEmpty() && fileSize >= 0;
    }

    String formatLabel() {
      if (formatLabel == null || formatLabel.isEmpty()) {
        formatLabel = PhotoLabels.format(new File(path), name);
      }
      return formatLabel;
    }

    long fileSizeBytes() {
      if (fileSize < 0) {
        fileSize = new File(path).length();
      }
      return fileSize;
    }
  }

  private static final class EditClipboard {
    final String sourceId, sourceName, params;

    EditClipboard(String sourceId, String sourceName, String params) {
      this.sourceId = sourceId;
      this.sourceName = sourceName;
      this.params = params;
    }

    boolean valid() {
      return sourceId != null
          && !sourceId.isBlank()
          && params != null
          && !params.isBlank();
    }
  }

  private static final class BatchCardViews {
    final View photoBox, scrim;
    final GradientDrawable cardBg;
    final ImageView check;
    final FrameLayout.LayoutParams favoriteParams;

    BatchCardViews(
        View photoBox,
        View scrim,
        GradientDrawable cardBg,
        FrameLayout.LayoutParams favoriteParams,
        ImageView check) {
      this.photoBox = photoBox;
      this.scrim = scrim;
      this.cardBg = cardBg;
      this.favoriteParams = favoriteParams;
      this.check = check;
    }
  }

  private static final class PendingImport {
    final String id, name, path, formatLabel;
    final long sourceTimestamp, mediaId, fileSize;

    PendingImport(
        String id,
        String name,
        String path,
        long sourceTimestamp,
        long mediaId,
        String formatLabel,
        long fileSize) {
      this.id = id;
      this.name = name;
      this.path = path;
      this.sourceTimestamp = sourceTimestamp;
      this.mediaId = mediaId;
      this.formatLabel = formatLabel;
      this.fileSize = fileSize;
    }
  }

  static final class Stock {
    String id, name, type, target, antihalation;
    boolean monochrome;

    static Stock none() {
      return new Stock(FilmStockPolicy.NONE, "无", "original", "", "", false);
    }

    Stock(JSONObject j) {
      id = j.optString("stock");
      name = j.optString("name");
      type = j.optString("type");
      target = j.optString("target_print");
      antihalation = j.optString("antihalation");
      monochrome = j.optBoolean("monochrome");
    }

    Stock(
        String id,
        String name,
        String type,
        String target,
        String antihalation,
        boolean monochrome) {
      this.id = id;
      this.name = name;
      this.type = type;
      this.target = target;
      this.antihalation = antihalation;
      this.monochrome = monochrome;
    }
  }

  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    Haptics.install(getWindow());
    filmDiskCache = new ThumbnailDiskCache(new File(getCacheDir(), "film-thumbs-v1"),
        64L * 1024 * 1024);
    thumbnailIo.execute(filmDiskCache::sweepPending);
    edgeDiskCache = new ThumbnailDiskCache(new File(getCacheDir(), "edge-thumbs-v1"),
        32L * 1024 * 1024);
    thumbnailIo.execute(edgeDiskCache::sweepPending);
    thumbnailIo.execute(this::sweepOrphanedTempFiles);
    updates = new UpdateController(this);
    prefs = getSharedPreferences("darkroom", MODE_PRIVATE);
    if ("cpu".equals(prefs.getString("engine_mode", "auto"))
        && !prefs.getBoolean("engine_mode_explicit", false)) {
      prefs.edit().putString("engine_mode", "auto").apply();
      android.util.Log.i("SpektraLensAndroid", "Renderer mode reset to auto (was a stale fallback)");
    }
    histogramOpen = prefs.getBoolean(HISTOGRAM_OPEN_PREF, false);
    hdrExport = prefs.getBoolean(HDR_EXPORT_PREF, false);
    hdrHeic = prefs.getBoolean(HDR_HEIC_PREF, false);
    AppStyle.loadTheme(this);
    syncStyleAliases();
    Haptics.enabled = prefs.getBoolean("haptics_enabled", true);
    loadFavoriteFilms();
    try {
      settings = new JSONObject(prefs.getString("settings", "{}"));
      loadCatalog();
    } catch (Exception ignored) {
      settings = new JSONObject();
    }
    defaults();
    committed = settings.toString();
    loadLibrary();
    thumbnailIo.execute(this::sweepHalfFrameFiles);
    buildUI();
    AppStyle.applyWindowTheme(this);
    updates.setAvailabilityListener(this::refreshUpdateNotice);
    installBackHandler();
    updateStockLabels();
    setStatus("正在准备 " + getString(R.string.app_name) + "…", true);
    initializeRenderer();
    handleShare(getIntent());
  }

  private void initializeRenderer() {
    final int boot = ++engineBootGeneration;
    final long photoGeneration = photoLoadGeneration;
    final Frame restoreFrame = findFrame(activeId);
    final boolean restore = source == null;
    // A recovery restart picks its backend for this boot only; the saved preference stays.
    final String bootMode =
        pendingBootMode != null ? pendingBootMode : prefs.getString("engine_mode", "auto");
    pendingBootMode = null;
    ready = false;
    if (homeImages != null) homeImages.setRenderer(null);
    engine = 0;
    openedSource = null;
    thumbSource = null;
    engineBootPending = true;
    engineBootStage = "连接计算进程";
    bootStateReading = false;
    engineBootStarted = SystemClock.elapsedRealtime();
    SpectralRenderer next = new SpectralRenderer(this);
    renderer = next;
    watchRendererBoot(boot);
    worker.execute(
        () -> {
          if (destroyed) {
            next.close();
            return;
          }
          try {
            File resources =
                EngineResources.prepare(this, new File(getFilesDir(), "engine_267ee243_mobile_v3"));
            String resourceKey = android.util.Base64.encodeToString(
                java.nio.file.Files.readAllBytes(new File(resources, ".ready").toPath()),
                android.util.Base64.NO_WRAP)
                + ":" + getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime;
            String capabilities = next.start(resources.getAbsolutePath(), bootMode);
            if (destroyed || boot != engineBootGeneration) {
              next.close();
              return;
            }
            engine = 1;
            android.util.Log.i("SpektraLensAndroid", "Engine ready: " + capabilities);
            LoadedPhoto initial = null;
            String initialName = demoName();
            boolean demo = false;
            if (restore && photoGeneration == photoLoadGeneration) {
              File last =
                  restoreFrame == null
                      ? new File(getFilesDir(), "source.img")
                      : new File(restoreFrame.path);
              try {
                demo = !last.exists();
                initial = last.exists() ? readPhoto(last, 1024) : loadDemo();
                initialName =
                    last.exists()
                        ? (restoreFrame == null
                            ? prefs.getString("filename", "上次导入的照片")
                            : restoreFrame.name)
                        : demoName();
              } catch (Throwable ex) {
                android.util.Log.e("SpektraLensAndroid", "Restore failed; keeping original", ex);
                initial = loadDemo();
                demo = true;
              }
            }
            final LoadedPhoto first = initial;
            final String name = initialName;
            final boolean isDemo = demo;
            ui(
                () -> {
                  if (boot != engineBootGeneration) {
                    if (first != null) Bitmaps.release(first.bitmap);
                    return;
                  }
                  filmCacheResources = resourceKey;
                  ready = true;
                  pumpEdgeThumbs();
                  refillThumbs();
                  pumpHomeThumbnails();
                  homeImages.setRenderer(next);
                  engineBootPending = false;
                  prefs.edit().remove("last_engine_error").apply();
                  if (first != null) {
                    if (photoGeneration == photoLoadGeneration && source == null) {
                      if (isDemo) {
                        activeId = "demo";
                        prefs.edit().putString("activeId", "demo").apply();
                      }
                      adopt(first);
                      filename = name;
                      fileLabel.setText(filename);
                      photo.images(source, null);
                      // 恢复会话时首页大图也要用显影后的样子（卡片在 refreshHistory 里自带）。
                      syncHeroLook();
                    } else Bitmaps.release(first.bitmap);
                  }
                  if (activeImport == null) {
                    if (source != null && (editorScreen.getVisibility() == View.VISIBLE || mainPreviewPending()))
                      scheduleRender();
                    else setStatus("已准备好 · 选择照片开始显影", false);
                  }
                  queueMissingHomeThumbnails();
                });
          } catch (Throwable ex) {
            next.close();
            ui(
                () -> {
                  if (boot != engineBootGeneration) return;
                  ready = false;
                  engine = 0;
                  engineBootPending = false;
                  if (activeImport != null) {
                    prefs.edit().putString("last_engine_error", ex.toString()).apply();
                    return;
                  }
                  setStatus("显影引擎启动未完成 · 可重试兼容模式", false, true);
                  setEditorExportLabel("重启兼容显影");
                  exportButton.setEnabled(true);
                  exportButton.setOnClickListener(v -> restartRenderer());
                  android.util.Log.e("SpektraLensAndroid", "Renderer initialization", ex);
                  prefs.edit().putString("last_engine_error", ex.toString()).apply();
                });
          }
        });
  }

  private void watchRendererBoot(int boot) {
    if (destroyed || boot != engineBootGeneration || ready || !engineBootPending) return;
    if (activeImport == null) {
      SpectralRenderer current = renderer;
      String mode = current != null && current.backend().equals("cpu") ? "兼容显影" : "显影引擎";
      if (current != null && !bootStateReading) {
        bootStateReading = true;
        int pid = current.processId();
        String backend = current.backend();
        try {
          bootStateIo.execute(
              () -> {
                String stage = readRendererStage(backend, pid);
                ui(
                    () -> {
                      bootStateReading = false;
                      if (destroyed
                          || boot != engineBootGeneration
                          || ready
                          || !engineBootPending
                          || activeImport != null) return;
                      if (stage != null) engineBootStage = stage;
                      showBootStatus(mode, boot);
                    });
              });
        } catch (RuntimeException ex) {
          bootStateReading = false;
        }
      }
      showBootStatus(mode, boot);
    }
    main.postDelayed(() -> watchRendererBoot(boot), 500);
  }

  private void showBootStatus(String mode, int boot) {
    if (destroyed || boot != engineBootGeneration || ready || !engineBootPending) return;
    setStatus(
        "准备"
            + mode
            + " · "
            + engineBootStage
            + " · "
            + ((SystemClock.elapsedRealtime() - engineBootStarted) / 1000)
            + " 秒",
        true);
    setEditorExportLabel("查看显影诊断");
    exportButton.setEnabled(true);
    exportButton.setOnClickListener(v -> showDiagnostics());
  }

  private String readRendererStage(String backend, int pid) {
    File state = new File(getFilesDir(), "engine-" + backend + ".json");
    try (InputStream in = new FileInputStream(state);
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      copy(in, out);
      JSONObject j = new JSONObject(out.toString("UTF-8"));
      if (j.optInt("pid") != pid) return null;
      String key = j.optString("stage");
      if (key.equals("spectral_resources")) return "加载胶片与印相数据";
      if (key.startsWith("vkCreateComputePipelines")) return "编译计算自检程序";
      if (key.startsWith("vkWait") || key.startsWith("vkQueue")) return "执行计算自检";
      if (key.equals("vkCreateDevice")) return "建立计算设备";
      if (key.equals("ready")) return "恢复照片预览";
      return "加载计算驱动";
    } catch (Exception ignored) {
      return null;
    }
  }

  private void restartRenderer() {
    restartRenderer("cpu", false);
  }

  private void restartRenderer(String mode) {
    restartRenderer(mode, true);
  }

  private void restartRenderer(String mode, boolean persistMode) {
    if (exporting) return;
    if (activeImport != null) cancelImport("已取消导入");
    ++revision;
    ++engineBootGeneration;
    if (pending != null) main.removeCallbacks(pending);
    SpectralRenderer old = renderer;
    if (old != null) old.close();
    if (persistMode) {
      prefs.edit().putString("engine_mode", mode).putBoolean("engine_mode_explicit", true).apply();
    } else {
      pendingBootMode = mode;
    }
    initializeRenderer();
  }

  private void recoverGpuRenderer() {
    long now = SystemClock.elapsedRealtime();
    if (now - gpuCrashAt > 60_000) gpuCrashCount = 0;
    ++gpuCrashCount;
    gpuCrashAt = now;
    if (gpuCrashCount >= 2) {
      restartRenderer("cpu", false);
    } else {
      restartRenderer(prefs.getString("engine_mode", "auto"), false);
    }
  }

  /**
   * A dead compatibility process used to need a manual restart. One silent restart absorbs an
   * occasional system kill; a second death inside a minute means something keeps ending it, so
   * the manual button stays and says so. The boot mode is not persisted: recovery must not turn
   * a device that only fell back to CPU into a permanently CPU-only install.
   */
  private boolean recoverCompatibilityRenderer() {
    if (engineBootPending) return true;
    if (exporting) return false;
    long now = SystemClock.elapsedRealtime();
    if (now - cpuRecoveryAt > 60_000) cpuRecoveryCount = 0;
    if (cpuRecoveryCount >= 2) return false;
    ++cpuRecoveryCount;
    cpuRecoveryAt = now;
    // Stop queuing work against the dead binder while the restart is in flight.
    ready = false;
    setStatus("兼容显影进程已退出 · 正在自动重启", true);
    main.postDelayed(
        () -> {
          if (!destroyed) restartRenderer("cpu", false);
        },
        250);
    return true;
  }

  private void chooseRendererMode() {
    if (exporting) return;
    String[] modes = {"auto", "gpu", "cpu"};
    String selected = prefs.getString("engine_mode", "auto");
    int choice = selected.equals("cpu") ? 2 : selected.equals("gpu") ? 1 : 0;
    PickerDialogs.choose(
        this,
        panel,
        "选择显影模式",
        new String[] {"自动 · 优先 GPU，故障时兼容显影", "GPU · 重新尝试本机驱动", "兼容显影 · CPU 计算"},
        choice,
        PickerDialogs.Style.DESCRIPTION,
        PickerDialogs.LegacyList.RADIO,
        which -> restartRenderer(modes[which]));
  }

  private static final Stock NO_FILM_STOCK = Stock.none();

  private boolean noFilm() {
    return FilmStockPolicy.isNone(settings == null ? "" : settings.optString("film_stock"));
  }

  private Bitmap originalFilmThumb() {
    if (source != null && !source.isRecycled()) return source;
    if (openedSource != null && !openedSource.isRecycled()) return openedSource;
    return null;
  }

  private void disableFilmOnlyGroup(ViewGroup group) {
    controls.removeIf(v -> descendant(v, group));
    group.setAlpha(0.38f);
    disableControlTree(group);
  }

  private void disableControlTree(View view) {
    view.setEnabled(false);
    view.setClickable(false);
    if (view instanceof ViewGroup g) {
      for (int i = 0; i < g.getChildCount(); i++) disableControlTree(g.getChildAt(i));
    }
  }

  /** Unedited photos start with no film applied (original photo); reset also returns here. */
  private String defaultFilmStock() {
    return FilmStockPolicy.NONE;
  }

  private void defaults() {
    String previous = settings.optString("film_stock");
    applyRecipeDefaults(settings);
    String current = settings.optString("film_stock");
    if (!current.equals(previous)) filmCategory = categoryForStockId(current);
  }

  // Legacy recipes need the same nonzero slider defaults and paper migration in every export.
  private void applyRecipeDefaults(JSONObject recipe) {
    putDefault(recipe, "film_stock", defaultFilmStock());
    // A null or stale stock id survives has() and would become the literal "null" profile.
    String currentFilm = recipe.optString("film_stock");
    if (!FilmStockPolicy.isNone(currentFilm) && findFilmStock(currentFilm) == null) {
      String retiredFilm = SeasonalFilmPack.retiredFallbackStock(currentFilm);
      if (retiredFilm != null && find(films, retiredFilm) != null) {
        setRecipeValue(recipe, "film_stock", retiredFilm);
        String retiredPrint = SeasonalFilmPack.retiredFallbackPrintStock(currentFilm);
        if (retiredPrint != null && find(papers, retiredPrint) != null) {
          setRecipeValue(recipe, "print_stock", retiredPrint);
        }
      } else {
        setRecipeValue(recipe, "film_stock", defaultFilmStock());
      }
    }
    putDefault(recipe, "print_stock", "kodak_portra_endura");
    putDefault(recipe, "film_strength", 100);
    putDefault(recipe, "exposure_compensation_ev", 0);
    putDefault(recipe, SceneLatitudePolicy.KEY_HIGHLIGHT, 0);
    putDefault(recipe, SceneLatitudePolicy.KEY_SHADOW, 0);
    putDefault(recipe, "print_brightness", 0);
    putDefault(recipe, "m_filter_shift", 0);
    putDefault(recipe, "y_filter_shift", 0);
    putDefault(recipe, "camera_filter", "");
    putDefault(recipe, "paper_grade", FilmStockPolicy.DEFAULT_PAPER_GRADE);
    putDefault(recipe, "halation_headroom_ev", 4);
    // 初始化与单项复位共用同一份默认值，非零默认值不能按 0 处理。
    for (String key : new String[] {
      "grain_amount", "halation_amount", "glare_amount", "dir_couplers_amount",
      "halation_scatter_amount", "density_curve_gamma", "grade_vignette_midpoint",
      "halation_headroom_ev", "edge_amount", "edge_frame_number", "date_size", "date_intensity",
      "grade_sharpen_radius", "grade_sharpen_mask"
    }) putDefault(recipe, key, sliderDefault(key));
    putDefault(recipe, "soft_filter", "none");
    putDefault(recipe, "soft_filter_grade", 1);
    putDefault(recipe, "grade_texture", 0);
    putDefault(recipe, "grade_sharpen", 0);
    putDefault(recipe, "film_format_mm", 36);
    putDefault(recipe, "product_defaults", true);
    // Preserve the imported file's exposure until the user explicitly enables the meter.
    putDefault(recipe, "auto_exposure", false);
    putDefault(recipe, "auto_exposure_method", "balanced");
    // 旧版三档测光（center_weighted / average / median）已不在面板上出现；开着测光的老会话
    // 迁到上游的均衡档，否则面板上会一个都不选中。
    if (recipe.optBoolean("auto_exposure", false)) {
      String meter = recipe.optString("auto_exposure_method", "balanced");
      if (meter.equals("center_weighted") || meter.equals("average") || meter.equals("median"))
        setRecipeValue(recipe, "auto_exposure_method", "balanced");
    }
    putDefault(recipe, "geo_w", 1);
    putDefault(recipe, "geo_h", 1);
    putDefault(recipe, "edge_style", "none");
    putDefault(recipe, "date_text", dateImprintText(new Date()));
    putDefault(recipe, "date_corner", "bottom_right");
    putDefault(recipe, "date_color", "orange");
    normalizePaper(recipe);
  }

  private void putDefault(JSONObject recipe, String k, Object v) {
    if (!recipe.has(k) || recipe.isNull(k)) setRecipeValue(recipe, k, v);
  }

  private static double sliderDefault(String key) {
    return switch (key) {
      case "grain_amount", "halation_amount", "glare_amount", "dir_couplers_amount",
          "halation_scatter_amount", "density_curve_gamma", "date_size", "date_intensity",
          "grade_sharpen_radius" -> 1;
      case "film_strength" -> 100;
      case "halation_headroom_ev" -> 4;
      case "grade_vignette_midpoint" -> 50;
      case "grade_sharpen_mask" -> 20;
      case "edge_amount" -> 6;
      case "edge_frame_number" -> 36;
      default -> 0;
    };
  }

  private static String dateImprintText(Date date) {
    return "'" + new SimpleDateFormat("yy MM dd", Locale.US).format(date);
  }

  private void set(String k, Object v) {
    setRecipeValue(settings, k, v);
    if (k.equals("film_stock")) filmCategory = categoryForStockId(String.valueOf(v));
  }

  private void setRecipeValue(JSONObject recipe, String k, Object v) {
    try {
      if (k.equals("film_stock")) {
        String stockId = String.valueOf(v);
        if (!FilmStockPolicy.isNone(stockId)) {
          Stock stock = findFilmStock(stockId);
          if (stock != null
              && !stockId.equals(recipe.optString(k))
              && find(papers, stock.target) != null) recipe.put("print_stock", stock.target);
        }
      }
      if (k.equals("print_stock")) {
        String filmId = resolvedFilmStock(recipe);
        if (SeasonalFilmPack.findById(filmId) != null) return;
        if (!FilmStockPolicy.canPrint(recipe.optString("film_stock"), String.valueOf(v))) return;
      }
      if ((k.startsWith("grade_") || k.startsWith("curve_") || k.startsWith("balance_")
              || k.startsWith("hsl_"))
          && !k.equals("grade_enabled")
          && !recipe.optBoolean("grade_enabled", true)) {
        recipe.put("grade_enabled", true);
      }
      recipe.put(k, v);
      if (k.equals("film_stock") || k.equals("print_stock")) normalizePaper(recipe);
    } catch (JSONException ex) {
      throw new IllegalStateException(ex);
    }
  }

  private String category(Stock stock) {
    return stock == null
        ? "全部"
        : stock.monochrome
            ? "黑白"
            : stock.type.equals("positive")
            ? "反转片"
            : stock.id.contains("vision3")
                    || stock.id.contains("verita")
                    || stock.id.contains("eterna")
                    || stock.id.contains("reala_500d")
                    || FilmStockPolicy.cinestill800t(stock.id)
                ? "电影胶片"
                : "彩色负片";
  }

  private int dp(float n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  private TextView text(String s, int size, int color) {
    TextView v = new TextView(this);
    v.setText(s);
    v.setTextSize(size);
    v.setTextColor(color);
    v.setGravity(Gravity.CENTER_VERTICAL);
    v.setIncludeFontPadding(false);
    AppStyle.setTypeface(v, AppStyle.FONT_REGULAR);
    return v;
  }

  private GradientDrawable box(int color, float radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(radius));
    return d;
  }

  private TextView button(String title, int color, int background) {
    TextView v = text(title, AppStyle.TYPE_BODY, color);
    v.setGravity(Gravity.CENTER);
    // 按钮里折行必然压到上下留白，所以默认锁单行，放不下就用省略号。
    v.setSingleLine(true);
    v.setEllipsize(android.text.TextUtils.TruncateAt.END);
    v.setPadding(dp(14), dp(8), dp(14), dp(8));
    AppStyle.pillAction(
        v,
        color,
        background == BG ? Color.TRANSPARENT : background);
    v.setMinHeight(dp(44));
    controls.add(v);
    return v;
  }

  private ImageButton iconButton(int drawable, String description, Runnable action) {
    ImageButton v = AppStyle.iconButton(this, drawable, description, AppStyle.INK);
    v.setImageTintList(AppStyle.iconTint());
    v.setOnClickListener(view -> action.run());
    return v;
  }

  private LinearLayout vertical() {
    LinearLayout v = new LinearLayout(this);
    v.setOrientation(LinearLayout.VERTICAL);
    return v;
  }

  private LinearLayout horizontal() {
    LinearLayout v = new LinearLayout(this);
    v.setOrientation(LinearLayout.HORIZONTAL);
    v.setGravity(Gravity.CENTER_VERTICAL);
    return v;
  }

  private void add(LinearLayout l, View v, int w, int h) {
    l.addView(v, new LinearLayout.LayoutParams(w < 0 ? w : dp(w), h < 0 ? h : dp(h)));
  }

  private void gap(LinearLayout l, int h) {
    add(l, new View(this), 1, h);
  }

  private void rule(LinearLayout l) {
    View v = new View(this);
    v.setBackgroundColor(LINE);
    add(l, v, -1, 1);
  }

  private void section(String index, String name, String detail) {
    gap(editor, 25);
    LinearLayout r = horizontal();
    TextView a = text(index, AppStyle.TYPE_LABEL, GOLD);
    AppStyle.setNumericTypeface(a);
    add(r, a, 33, 28);
    TextView b = text(name, AppStyle.TYPE_HEADING, INK);
    AppStyle.setTypeface(b, AppStyle.FONT_BOLD);
    r.addView(b, new LinearLayout.LayoutParams(0, dp(28), 1));
    TextView c = text(detail, AppStyle.TYPE_MICRO, MUTED);
    c.setSingleLine(true);
    c.setEllipsize(android.text.TextUtils.TruncateAt.END);
    add(r, c, -2, 28);
    add(editor, r, -1, -2);
    gap(editor, 9);
  }

  private void buildUI() {
    root = vertical();
    root.setBackgroundColor(BG);
    setContentView(root);
    root.setOnApplyWindowInsetsListener(
        (v, insets) -> {
          if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
            android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
            systemBarBottomPx = bars.bottom;
            imeBottomPx = ime.bottom;
            root.setPadding(bars.left, bars.top, bars.right, 0);
          } else {
            systemBarBottomPx = insets.getSystemWindowInsetBottom();
            imeBottomPx = 0;
            root.setPadding(
                insets.getSystemWindowInsetLeft(),
                insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(),
                0);
          }
          applyPlayBottomInsets();
          return insets;
        });
    root.requestApplyInsets();
    screens = new FrameLayout(this);
    add(root, screens, -1, -1);
    screens.addOnLayoutChangeListener(
        (v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
          if (r - l != oldR - oldL || b - t != oldB - oldT) updateEditorLayout();
        });
    editorScreen = vertical();
    editorScreen.setBackgroundColor(BG);
    editorScreen.setClipChildren(false);
    editorScreen.setClipToPadding(false);
    screens.addView(editorScreen, new FrameLayout.LayoutParams(-1, -1));
    header = horizontal();
    header.setPadding(dp(12), dp(3), dp(12), dp(3));
    header.setClipChildren(false);
    header.setClipToPadding(false);
    FrameLayout toolbar = new FrameLayout(this);
    toolbar.setClipChildren(false);
    toolbar.setClipToPadding(false);
    add(header, toolbar, -1, 48);

    int topBtn = dp(UiPolishPolicy.PLAY_EDITOR_TOP_BTN_DP);
    float topR = UiPolishPolicy.PLAY_EDITOR_TOP_BTN_R_DP;
    ImageButton back = iconButton(R.drawable.ic_ui_back, "返回首页", () -> leaveEditor());
    back.setPadding(dp(8), dp(8), dp(8), dp(8));
    android.graphics.drawable.Drawable backShape = AppStyle.playOpticalCardShell(this, topR);
    GradientDrawable backMask = AppStyle.shape(this, Color.WHITE, topR, false);
    back.setBackground(
        new android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(AppStyle.RIPPLE), backShape, backMask));
    AppStyle.applyPlayElevation(back, 1.75f, 4f);

    LinearLayout leftTop = horizontal();
    leftTop.setGravity(Gravity.CENTER_VERTICAL);
    leftTop.setClipChildren(false);
    leftTop.setClipToPadding(false);
    leftTop.addView(back, new LinearLayout.LayoutParams(topBtn, topBtn));

    LinearLayout historyActionsTop = horizontal();
    historyActionsTop.setGravity(Gravity.CENTER_VERTICAL);
    historyActionsTop.setBackground(AppStyle.groupedCapsuleBg(this, topR));
    historyActionsTop.setClipToOutline(true);
    AppStyle.applyPlayElevation(historyActionsTop, 1.75f, 4f);
    editorMetaLeftGroup = historyActionsTop;

    undoButton = iconButton(R.drawable.ic_editor_undo, "撤销", () -> historyStep(false));
    undoButton.setPadding(dp(8), dp(8), dp(8), dp(8));
    controls.add(undoButton);
    historyActionsTop.addView(undoButton, new LinearLayout.LayoutParams(dp(33), topBtn));

    editorMetaLeftDiv = metaDivider();
    historyActionsTop.addView(
        editorMetaLeftDiv, new LinearLayout.LayoutParams(Math.max(1, dp(.75f)), dp(14)));

    redoButton = iconButton(R.drawable.ic_editor_redo, "重做", () -> historyStep(true));
    redoButton.setPadding(dp(8), dp(8), dp(8), dp(8));
    controls.add(redoButton);
    historyActionsTop.addView(redoButton, new LinearLayout.LayoutParams(dp(33), topBtn));

    LinearLayout.LayoutParams histTopLp = new LinearLayout.LayoutParams(-2, topBtn);
    histTopLp.leftMargin = dp(6);
    leftTop.addView(historyActionsTop, histTopLp);

    resetButton = button("重置", AppStyle.INK, BG);
    AppStyle.stylePlayOpticalCircleButton(
        resetButton, R.drawable.ic_ui_reset, 17, topR, AppStyle.INK, 0);
    AppStyle.applyPlayElevation(resetButton, 1.75f, 4f);
    resetButton.setContentDescription("重置显影参数");
    resetButton.setOnClickListener(
        v -> {
          if (!editorHasChanges()) return;
          performAnimatedReset();
        });
    resetButton.setVisibility(View.GONE);
    controls.add(resetButton);
    LinearLayout.LayoutParams rstTopLp = new LinearLayout.LayoutParams(topBtn, topBtn);
    rstTopLp.leftMargin = dp(6);
    leftTop.addView(resetButton, rstTopLp);

    toolbar.addView(
        leftTop, new FrameLayout.LayoutParams(-2, -1, Gravity.START | Gravity.CENTER_VERTICAL));

    LinearLayout rightTop = horizontal();
    rightTop.setGravity(Gravity.CENTER_VERTICAL);
    rightTop.setClipChildren(false);
    rightTop.setClipToPadding(false);

    LinearLayout viewActionsTop = horizontal();
    viewActionsTop.setGravity(Gravity.CENTER_VERTICAL);
    viewActionsTop.setBackground(AppStyle.groupedCapsuleBg(this, topR));
    viewActionsTop.setClipToOutline(true);
    AppStyle.applyPlayElevation(viewActionsTop, 1.75f, 4f);
    editorMetaRightGroup = viewActionsTop;

    histogramPanel = new HistogramPanel(this);
    histogramPanel.setFloatingOverlay(true);
    histogramPanel.setFrame(previewAnalysis);
    histogramButton =
        iconButton(R.drawable.ic_editor_histogram, "直方图", this::toggleHistogram);
    histogramButton.setPadding(dp(8), dp(8), dp(8), dp(8));
    histogramButton.setTooltipText("直方图");
    histogramButton.setImageTintList(AppStyle.accentToggleTint());
    controls.add(histogramButton);
    viewActionsTop.addView(histogramButton, new LinearLayout.LayoutParams(dp(33), topBtn));

    editorMetaHistDiv = metaDivider();
    viewActionsTop.addView(
        editorMetaHistDiv, new LinearLayout.LayoutParams(Math.max(1, dp(.75f)), dp(14)));

    compareButton =
        iconButton(
            R.drawable.ic_editor_compare,
            "对比原图",
            () -> {
              comparing = !comparing;
              if (comparing && wbEyedropperActive) setWbEyedropperActive(false);
              updateComparison();
            });
    compareButton.setPadding(dp(8), dp(8), dp(8), dp(8));
    compareButton.setImageTintList(AppStyle.accentToggleTint());
    controls.add(compareButton);
    viewActionsTop.addView(compareButton, new LinearLayout.LayoutParams(dp(33), topBtn));

    rightTop.addView(viewActionsTop, new LinearLayout.LayoutParams(-2, topBtn));

    // 裁切位于底部第 5 个 Tab，顶栏不再保留按钮；旧引用保持 null 由各调用点空判。
    cropButton = null;
    cropActiveDot = null;

    editorExportReadyStyle = false;
    editorExportSheetOpen = false;
    exportButton = text("显影准备中…", AppStyle.TYPE_BODY, AppStyle.ON_PRIMARY);
    exportButton.setGravity(Gravity.CENTER);
    exportButton.setSingleLine(true);
    exportButton.setEllipsize(android.text.TextUtils.TruncateAt.END);
    exportButton.setIncludeFontPadding(false);
    exportButton.setFocusable(true);
    exportButton.setClickable(true);
    exportButton.setMinHeight(topBtn);
    exportButton.setMinimumHeight(topBtn);
    exportButton.setMinWidth(dp(68));
    exportButton.setMaxWidth(dp(118));
    AppStyle.setTypeface(exportButton, AppStyle.FONT_BOLD);
    controls.add(exportButton);
    styleExportButtonForSheet(false);
    setEditorExportLabel("显影准备中…");
    exportButton.setOnClickListener(v -> exportOptions());
    exportButton.setEnabled(false);
    LinearLayout.LayoutParams expTopLp =
        new LinearLayout.LayoutParams(-2, dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP));
    expTopLp.leftMargin = dp(6);
    rightTop.addView(exportButton, expTopLp);

    toolbar.addView(
        rightTop, new FrameLayout.LayoutParams(-2, -1, Gravity.END | Gravity.CENTER_VERTICAL));
    add(editorScreen, header, -1, -2);
    editorBody = new LinearLayout(this);
    editorBody.setClipChildren(false);
    editorBody.setClipToPadding(false);
    editorScreen.addView(editorBody, new LinearLayout.LayoutParams(-1, 0, 1));
    previewColumn = vertical();
    toolsColumn = vertical();
    toolsColumn.setClipChildren(false);
    toolsColumn.setClipToPadding(false);
    // 展开时各工具的预览高度一致；主动收起面板时把释放的空间交给照片。
    // 弹性间隔只吸收像素取整余量，保证底部导航贴底。
    panelSpacer = new View(this);
    editorBody.addView(previewColumn);
    editorBody.addView(panelSpacer, new LinearLayout.LayoutParams(-1, 0, 1));
    wideDivider = new View(this);
    int lineCol = AppStyle.isLight() ? 0x1814161d : 0x1effffff;
    wideDivider.setBackground(
        new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[] {0x00000000, lineCol, lineCol, 0x00000000}));
    wideDivider.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    wideDivider.setVisibility(View.GONE);
    LinearLayout.LayoutParams wideDividerLp = new LinearLayout.LayoutParams(Math.max(1, dp(1)), -1);
    wideDividerLp.setMargins(dp(6), dp(12), dp(2), dp(16));
    editorBody.addView(wideDivider, wideDividerLp);
    editorBody.addView(toolsColumn);
    // 预览区高度是从编辑区高度推出来的，编辑区一变（旋转、窗口尺寸、系统栏变化）就重算。
    editorBody.addOnLayoutChangeListener(
        (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
          if (bottom - top != oldBottom - oldTop || right - left != oldRight - oldLeft)
            updateEditorLayout();
        });
    photoStage = new FrameLayout(this);
    previewColumn.addView(photoStage, new LinearLayout.LayoutParams(-1, 0, 1));
    photo = new PhotoView(this);
    photo.setOnClickListener(v -> togglePanelFromPreview());
    photo.setOnHoldCompareChangeListener(this::setHoldCompareChromeHidden);
    photo.setOnEyedropperSampleListener(this::onWbEyedropperSampled);
    photoStage.addView(photo, new FrameLayout.LayoutParams(-1, -1));

    scrubHudView = text("", AppStyle.TYPE_MICRO, Color.WHITE);
    AppStyle.setNumericTypeface(scrubHudView, AppStyle.FONT_SEMIBOLD);
    scrubHudView.setGravity(Gravity.CENTER);
    scrubHudView.setSingleLine(true);
    scrubHudView.setPadding(dp(12), dp(5), dp(12), dp(5));
    GradientDrawable hudBg = AppStyle.shape(this, 0xd412141a, 14f, false);
    hudBg.setStroke(Math.max(1, dp(.75f)), 0x2cffffff);
    scrubHudView.setBackground(hudBg);
    scrubHudView.setVisibility(View.GONE);
    scrubHudView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    FrameLayout.LayoutParams hudLp =
        new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
    hudLp.topMargin = dp(10);
    photoStage.addView(scrubHudView, hudLp);

    wbEyedropperHud = horizontal();
    wbEyedropperHud.setTag("editor.wb_eyedropper.hud");
    wbEyedropperHud.setGravity(Gravity.CENTER_VERTICAL);
    wbEyedropperHud.setPadding(dp(12), dp(6), dp(12), dp(6));
    GradientDrawable wbHudBg = AppStyle.shape(this, 0xd812141a, 16f, false);
    wbHudBg.setStroke(Math.max(1, dp(.75f)), 0x33ffffff);
    wbEyedropperHud.setBackground(wbHudBg);
    wbEyedropperHud.setClipToOutline(true);
    wbEyedropperSwatch = new View(this);
    styleWbSwatch(0xff9ba0ae);
    LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(13), dp(13));
    swLp.rightMargin = dp(8);
    wbEyedropperHud.addView(wbEyedropperSwatch, swLp);
    wbEyedropperHudLabel = text("点击照片中性灰区域自动校准白平衡", AppStyle.TYPE_MICRO, Color.WHITE);
    AppStyle.setTypeface(wbEyedropperHudLabel, AppStyle.FONT_MEDIUM);
    AppStyle.setNumericTypeface(wbEyedropperHudLabel);
    wbEyedropperHudLabel.setSingleLine(true);
    wbEyedropperHudLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
    wbEyedropperHud.addView(wbEyedropperHudLabel, new LinearLayout.LayoutParams(-2, -2));
    FrameLayout.LayoutParams wbHudLp =
        new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    wbHudLp.setMargins(dp(12), 0, dp(12), dp(12));
    photoStage.addView(wbEyedropperHud, wbHudLp);
    wbEyedropperHud.setVisibility(View.GONE);
    statusRow = horizontal();
    statusRow.setGravity(Gravity.CENTER);
    statusRow.setPadding(dp(12), 0, dp(12), 0);
    progress = new View(this);
    GradientDrawable dotBg = new GradientDrawable();
    dotBg.setShape(GradientDrawable.OVAL);
    dotBg.setColor(AppStyle.GOLD);
    progress.setBackground(dotBg);
    LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(dp(6), dp(6));
    progressParams.rightMargin = dp(6);
    statusRow.addView(progress, progressParams);
    status = text("准备中", AppStyle.TYPE_MICRO, AppStyle.NOTICE_INK);
    AppStyle.setNumericTypeface(status);
    AppStyle.setTypeface(status, AppStyle.FONT_MEDIUM);
    status.setGravity(Gravity.CENTER);
    status.setSingleLine(true);
    status.setEllipsize(android.text.TextUtils.TruncateAt.END);
    status.setMaxWidth(dp(248));
    status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    statusRow.addView(status, new LinearLayout.LayoutParams(-2, -2));
    GradientDrawable statusBg = AppStyle.shape(this, AppStyle.NOTICE_BG, AppStyle.R_SMALL, false);
    statusBg.setStroke(Math.max(1, dp(.75f)), 0x20ffffff);
    statusRow.setBackground(statusBg);
    statusRow.setClipToOutline(true);
    FrameLayout.LayoutParams feedback =
        new FrameLayout.LayoutParams(-2, dp(26), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    feedback.setMargins(dp(12), 0, dp(12), dp(16));
    photoStage.addView(statusRow, feedback);
    statusRow.setVisibility(View.GONE);
    editorStrip =
        new EditorPhotoStrip(
            this,
            id -> {
              if (exporting || !ready || activeImport != null) return;
              Frame target = findFrame(id);
              if (target != null && !target.id.equals(activeId)) openFrame(target, null, true);
            });
    previewColumn.addView(editorStrip, new LinearLayout.LayoutParams(-1, dp(64)));
    editorStrip.setVisibility(View.GONE);
    editorMetaRow = null;
    fileLabel = text(filename, AppStyle.TYPE_MICRO, MUTED);
    fileLabel.setSingleLine(true);
    fileLabel.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
    fileLabel.setVisibility(View.GONE);
    if (histogramPanel != null) {
      FrameLayout.LayoutParams histLp =
          new FrameLayout.LayoutParams(
              dp(UiPolishPolicy.PLAY_HISTO_FLOAT_W_DP),
              dp(UiPolishPolicy.PLAY_HISTO_FLOAT_H_DP),
              Gravity.TOP | Gravity.END);
      histLp.topMargin = dp(8);
      histLp.rightMargin = dp(12);
      photoStage.addView(histogramPanel, histLp);
      histogramPanel.setVisibility(View.GONE);
    }
    syncHistogramVisibility();
    tabRow = new SlidingTabBar(this, SlidingTabBar.Variant.DOCK);
    panel = vertical();
    panel.setBackground(null);
    panel.setClipToOutline(false);
    panel.setClipChildren(false);
    panel.setClipToPadding(false);
    panel.setElevation(0);
    LinearLayout.LayoutParams panelLayout = new LinearLayout.LayoutParams(-1, dp(panelHeight()));
    panelLayout.setMargins(0, 0, 0, 0);
    toolsColumn.addView(panel, panelLayout);
    buildPanel();
    LinearLayout.LayoutParams navigation =
        new LinearLayout.LayoutParams(
            dp(UiPolishPolicy.editorDockWidthDp(FoldableUi.windowWidthDp(this))),
            dp(editorTabBarHeightDp()));
    navigation.gravity = Gravity.CENTER_HORIZONTAL;
    navigation.setMargins(0, dp(10), 0, dp(16));
    toolsColumn.addView(tabRow, navigation);
    updateEditorLayout();
    buildHome();
    showHome();
    updateHistoryButtons();
  }

  private boolean wideEditor() {
    return FoldableLayout.useSplitEditor(
        FoldableUi.windowWidthDp(this), FoldableUi.windowHeightDp(this));
  }

  private boolean updatingEditorLayout;

  private void updateEditorLayout() {
    if (editorBody == null || panel == null) return;
    updatingEditorLayout = true;
    try {
      cancelPanelAnimation();
      finishToolAnimations();
      panel.setAlpha(1f);
      panel.setTranslationY(0f);
      fixPanelContentHeight(false);
      boolean wide = wideEditor() && !panelCollapsed;
      editorBody.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
      panelSpacer.setVisibility(wide ? View.GONE : View.VISIBLE);
      panel.setVisibility(panelCollapsed ? View.GONE : View.VISIBLE);
      int windowW = FoldableUi.windowWidthDp(this);
      int panelWidthDp = FoldableLayout.editorPanelWidthDp(windowW);
      boolean foldableSplit = wide && panelWidthDp > 0;
      if (photoStage != null) {
        // 去套盒：直屏与折叠展开态都用同一条细分隔线，预览不再包圆角舞台卡片。
        photoStage.setBackground(null);
        photoStage.setClipToOutline(false);
        photoStage.setPadding(0, 0, 0, 0);
      }
      if (wideDivider != null) {
        wideDivider.setVisibility(foldableSplit ? View.VISIBLE : View.GONE);
      }
      if (tabRow != null && tabRow.getLayoutParams() instanceof LinearLayout.LayoutParams tabLp) {
        if (wide) {
          int dockW =
              panelWidthDp > 0
                  ? UiPolishPolicy.foldableEditorDockWidthDp(panelWidthDp)
                  : UiPolishPolicy.editorDockWidthDp(windowW);
          tabLp.width = dp(dockW);
          tabLp.height = dp(editorTabBarHeightDp());
          tabLp.gravity = Gravity.CENTER_HORIZONTAL;
          tabLp.setMargins(0, dp(14), 0, dp(18));
          tabRow.setCompactDock(panelWidthDp > 0 && panelWidthDp < 320);
        } else {
          int dockWidth = UiPolishPolicy.editorDockWidthDp(windowW);
          if (getResources().getConfiguration().fontScale > 1.15f) {
            dockWidth = Math.max(dockWidth, Math.min(windowW - 24, 356));
          }
          tabLp.width = dp(dockWidth);
          tabLp.height = dp(editorTabBarHeightDp());
          tabLp.gravity = Gravity.CENTER_HORIZONTAL;
          tabLp.setMargins(0, dp(10), 0, dp(16));
          tabRow.setCompactDock(dockWidth < 312);
        }
        AppStyle.applyPlayElevation(tabRow, 3f, 8f);
        tabRow.setLayoutParams(tabLp);
      }
      if (wide) {
        if (panelWidthDp > 0) {
          // 折叠屏展开态：左侧预览贴齐顶底，右侧锁定 296/336dp 满高，中间只留 1dp 分隔线。
          LinearLayout.LayoutParams stageLp = new LinearLayout.LayoutParams(0, -1, 1f);
          stageLp.setMargins(dp(14), dp(4), 0, dp(14));
          previewColumn.setLayoutParams(stageLp);
          LinearLayout.LayoutParams toolLp = new LinearLayout.LayoutParams(dp(panelWidthDp), -1);
          toolLp.leftMargin = 0;
          toolsColumn.setLayoutParams(toolLp);
        } else {
          // 横屏手机：保持原有权重分栏。
          previewColumn.setLayoutParams(new LinearLayout.LayoutParams(0, -1, 1.1f));
          toolsColumn.setLayoutParams(new LinearLayout.LayoutParams(0, -1, 1));
        }
      } else {
        // 收起时横屏也切为上下布局：照片使用全宽，导航仍在底部。
        previewColumn.setLayoutParams(new LinearLayout.LayoutParams(-1, previewHeightPx()));
        toolsColumn.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
      }
      positionHistogram();
      syncHistogramVisibility();
      updatePanelHeight();
      refreshEditorStrip(false);
      updatePhotoStageHeight();
      if (exportButton != null) {
        exportButton.setMaxWidth(dp(FoldableLayout.isFoldable(windowW) ? 160 : 124));
      }
    } finally {
      updatingEditorLayout = false;
    }
  }

  private int editorTabBarHeightDp() {
    android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
    float labelDp =
        android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_SP,
                UiPolishPolicy.MIN_DOCK_LABEL_SP,
                metrics)
            / metrics.density;
    return UiPolishPolicy.editorDockHeightDp(labelDp);
  }

  /** 只取消时间轴，保留当前帧尺寸和透明度，供快速反向点击接着播放。 */
  private void cancelPanelAnimation() {
    ValueAnimator previous = panelAnimator;
    panelAnimator = null;
    if (previous == null) return;
    // cancel() 也会发送 onAnimationEnd；移除旧监听，避免它把新动画吸到旧终点。
    previous.removeAllListeners();
    previous.removeAllUpdateListeners();
    previous.cancel();
  }

  private void fixPanelContentHeight(boolean animating) {
    if (panel.getChildCount() == 0) return;
    View content = panelBody != null ? panelBody : panel.getChildAt(0);
    LinearLayout.LayoutParams layout = (LinearLayout.LayoutParams) content.getLayoutParams();
    // 外层负责裁切收放，内部 ScrollView 保持完整高度，避免视口跳动。
    layout.height = animating ? Math.max(0, dp(panelHeight())) : 0;
    layout.weight = animating ? 0 : 1;
    content.setLayoutParams(layout);
  }

  private void animatePanel() {
    cancelPanelAnimation();
    // 左右分栏切换涉及重排；旋转、小窗口初次布局和系统关闭动画时直接落到最终布局。
    if (wideEditor() || !editorScreen.isShown() || editorBody.getHeight() <= 0
        || !panel.isLaidOut() || !ValueAnimator.areAnimatorsEnabled()) {
      updateEditorLayout();
      refillRevealedPanel();
      return;
    }
    LinearLayout.LayoutParams layout = (LinearLayout.LayoutParams) panel.getLayoutParams();
    boolean visible = panel.getVisibility() == View.VISIBLE;
    final int fromHeight = visible ? Math.max(0, layout.height) : 0;
    final int fromMargin = visible ? layout.topMargin : 0;
    final int toHeight = panelCollapsed ? 0 : dp(panelHeight());
    final int toMargin = 0;
    final int dockMargins = editorDockMarginsPx();
    if (fromHeight == toHeight) {
      updateEditorLayout();
      refillRevealedPanel();
      return;
    }
    final float fromAlpha = visible ? panel.getAlpha() : 0f;
    final float fromShift = visible ? panel.getTranslationY() : dp(8);
    final float toAlpha = panelCollapsed ? 0f : 1f;
    final float toShift = panelCollapsed ? dp(8) : 0f;
    fixPanelContentHeight(true);
    panel.setVisibility(View.VISIBLE);
    layout.weight = 0;
    final LinearLayout.LayoutParams stageParams =
        photoStage != null ? (LinearLayout.LayoutParams) photoStage.getLayoutParams() : null;
    final boolean animateStageFixed = stageParams != null && stageParams.weight == 0;
    final int fromStageH = animateStageFixed ? photoStage.getHeight() : 0;
    final int strip = editorStrip != null && editorStrip.getVisibility() == View.VISIBLE ? dp(64) : 0;
    final int tabBarHeightDp = editorTabBarHeightDp();
    final int toPreviewH =
        Math.max(0, editorBody.getHeight() - dp(tabBarHeightDp) - dockMargins - toHeight - toMargin);
    final int toStageAvail = Math.max(0, toPreviewH - strip);
    int targetStageH = toStageAvail;
    if (animateStageFixed && !panelCollapsed && strip > 0 && fullWidth > 0 && fullHeight > 0) {
      int width = previewColumn.getWidth();
      if (width <= 0) width = getResources().getDisplayMetrics().widthPixels;
      float pad = dp(PhotoView.framePadDp());
      float imageWidth = Math.max(1, width - pad * 2);
      int desired = Math.round(imageWidth * fullHeight / (float) fullWidth + pad * 2);
      targetStageH = Math.min(toStageAvail, Math.max(dp(120), desired));
    }
    final int toStageH = targetStageH;
    ValueAnimator animation = ValueAnimator.ofFloat(0f, 1f);
    panelAnimator = animation;
    int refSpan = Math.max(dp(120), Math.max(fromHeight, toHeight));
    animation.setDuration(
        Math.max(
            110L,
            Math.min(
                AppMotion.PLAY_PANEL_MS,
                AppMotion.PLAY_PANEL_MS * Math.abs(toHeight - fromHeight) / refSpan)));
    animation.setInterpolator(AppMotion.PRECISION_OUT);
    animation.addUpdateListener(
        value -> {
          float fraction = (Float) value.getAnimatedValue();
          int height = Math.round(fromHeight + (toHeight - fromHeight) * fraction);
          int margin = Math.round(fromMargin + (toMargin - fromMargin) * fraction);
          if (layout.height != height || layout.topMargin != margin) {
            layout.height = height;
            layout.topMargin = margin;
            panel.setLayoutParams(layout);
          }
          LinearLayout.LayoutParams preview =
              (LinearLayout.LayoutParams) previewColumn.getLayoutParams();
          int previewHeight =
              Math.max(
                  0,
                  editorBody.getHeight() - dp(tabBarHeightDp) - dockMargins - height - margin);
          if (preview.height != previewHeight) {
            preview.height = previewHeight;
            previewColumn.setLayoutParams(preview);
          }
          if (animateStageFixed) {
            int stageHeight = Math.round(fromStageH + (toStageH - fromStageH) * fraction);
            if (stageParams.height != stageHeight) {
              stageParams.height = stageHeight;
              photoStage.setLayoutParams(stageParams);
            }
          }
          panel.setAlpha(fromAlpha + (toAlpha - fromAlpha) * fraction);
          panel.setTranslationY(fromShift + (toShift - fromShift) * fraction);
        });
    animation.addListener(
        new AnimatorListenerAdapter() {
          @Override
          public void onAnimationEnd(Animator ended) {
            if (panelAnimator != ended) return;
            panelAnimator = null;
            updateEditorLayout();
            refillRevealedPanel();
          }
        });
    animation.start();
  }

  private void refillRevealedPanel() {
    if (!panelCollapsed)
      panel.post(
          () -> {
            if (!destroyed && !panelCollapsed && panelAnimator == null) {
              updatePanelFade();
              refillThumbs();
            }
          });
  }

  private void finishToolAnimations() {
    if (tabRow == null) return;
    for (int i = 0; i < tabRow.getChildCount(); i++) {
      View tab = tabRow.getChildAt(i);
      tab.animate().cancel();
      tab.setAlpha(1f);
      tab.setScaleX(1f);
      tab.setScaleY(1f);
    }
  }

  private void animateSelectedTool() {
    // Tool dock transitions smoothly via SlidingTabBar's sliding capsule indicator.
  }

  private int editorDockMarginsPx() {
    if (tabRow != null && tabRow.getLayoutParams() instanceof ViewGroup.MarginLayoutParams lp) {
      return lp.topMargin + lp.bottomMargin;
    }
    return dp(26);
  }

  private int previewHeightPx() {
    if (editorBody == null || editorBody.getHeight() <= 0) return 0;
    int tools = dp(editorTabBarHeightDp()) + editorDockMarginsPx();
    if (!panelCollapsed) tools += dp(panelHeight());
    return Math.max(0, editorBody.getHeight() - tools);
  }

  /** 编辑区高度（dp）。面板高度、图表高度都从这里推，别各自算一遍。 */
  private int editorHeightDp() {
    return editorScreen != null && editorScreen.getHeight() > 0
        ? Math.round(editorScreen.getHeight() / getResources().getDisplayMetrics().density)
        : getResources().getConfiguration().screenHeightDp;
  }

  /** 判断当前是否应展示大图下方的横向照片缩略图条（按带条时的预算判高，避免与面板拉高产生循环依赖）。 */
  private boolean shouldShowEditorStrip() {
    if (!prefs.getBoolean(
        SettingsPage.PREF_SHOW_EDITOR_STRIP, SettingsPage.DEFAULT_SHOW_EDITOR_STRIP))
      return false;
    if (library.size() <= 1 || findFrame(activeId) == null) return false;
    if (editorBody == null || editorBody.getHeight() <= 0) return true;
    if (wideEditor() && !panelCollapsed) {
      return editorBody.getHeight() >= dp(226);
    }
    int tools = dp(editorTabBarHeightDp()) + dp(26);
    if (!panelCollapsed) tools += dp(panelMaxHeightForStrip(true));
    return Math.max(0, editorBody.getHeight() - tools) >= dp(226);
  }

  private int panelLimitForStrip(boolean withStrip) {
    // 带缩略图条时预留 366dp（含缩略图条与照片保底高度）；无缩略图条时释放 64dp 给调节面板。
    return Math.max(96, editorHeightDp() - (withStrip ? 366 : 366 - EDITOR_STRIP_DP));
  }

  private int panelMaxHeightForStrip(boolean withStrip) {
    return Math.min(withStrip ? PANEL_MAX_DP : PANEL_MAX_EXPANDED_DP, panelLimitForStrip(withStrip));
  }

  /** 面板的绝对上限（dp）：屏高扣掉顶栏、状态条、工具行、导航（及可见缩略图条），保底照片高度。 */
  private int panelLimit() {
    return panelLimitForStrip(shouldShowEditorStrip());
  }

  /**
   * 面板的最大高度（dp）：有缩略图条时 320dp、无缩略图条时 376dp，均不超过屏幕能给的绝对上限。
   *
   * <p>这个值同时决定预览区能有多大（见 {@link #previewHeightPx()}），只与屏幕和缩略图条显示与否有关，
   * 不随 9 个调节页的内容跳动。
   */
  private int panelMaxHeight() {
    return panelMaxHeightForStrip(shouldShowEditorStrip());
  }

  /**
   * 面板高度（dp）：固定 {@link #panelMaxHeight()}，和当前页内容无关。
   *
   * <p>九个编辑页一个高度，切 tab、切分段、换通道都不改变它。内容超出就在面板内滚动。
   * 再点当前底部工具可整体隐藏面板，不引入随内容高矮变化的第三种高度。
   */
  private int panelHeight() {
    if (wideEditor() && !panelCollapsed) return panelMaxHeight();
    if (settings == null) return panelMaxHeight();
    int target;
    if (selectedTab == 0) {
      target = monochromeFilm() ? 278 : 244;
    } else if (selectedTab == 1) {
      target = (noFilm() || positiveFilm()) ? 136 : 256;
    } else if (selectedTab == 2) {
      target =
          switch (gradeSection) {
            case "曲线" -> 276;
            case "暗角" -> 160 + UiPolishPolicy.PLAY_EDITOR_SLIDER_ROW_H_DP + 5;
            case "颜色" -> 230;
            case "颜色分级" -> 232;
            case "颜色混合" -> 236;
            case "锐化" -> 266;
            default -> "影调".equals(gradeLightSub) ? 268 : 232;
          };
    } else if (selectedTab == 4) {
      int h = halfFrame() ? 316 : 290;
      if (dateFineOpen) h += 78;
      if (borderAdjustOpen) {
        FrameStyle st =
            settings == null ? FrameStyle.NONE : FrameStyle.fromId(settings.optString("edge_style"));
        if (st == FrameStyle.INSTANT) h += 84;
        else if (st.film()) h += 78;
        else if (st != FrameStyle.NONE && !st.filmCard()) h += 42;
      }
      target = Math.min(340, h);
    } else if (selectedTab == 5) {
      target =
          switch (textureSection) {
            case "柔焦滤镜" -> 178;
            case "漏光" -> lightLeakUiMode(settings).isEmpty() ? 146 : 236;
            case "测光画幅" -> noFilm() ? 270 : 250;
            default -> noFilm() ? 254 : 234;
          };
    } else {
      target = 236;
    }
    return Math.min(target, panelLimit());
  }

  /**
   * 曲线页的图表高度（dp）：折叠分栏态对齐设计稿 180dp 满宽画布（下方 3 根联动滑杆一屏直出）；
   * 直板紧凑态按面板预算在 152–184dp 之间收敛，保证画布完整落在首屏且不遮挡下方滑杆入口。
   */
  private int curveChartHeight() {
    if (wideEditor()) return 180;
    return Math.min(136, Math.max(104, panelMaxHeight() - 210));
  }

  /**
   * 曲线操作的用法提示：只在本进程第一次进曲线页时飘一条，2.6 秒后自己淡出。
   * 原来是面板里一行常驻的 28dp 小字——学会之后就是纯占地方，还挤掉了图表的高度。
   */
  private void showCurveHint() {
    if (curveHintShown || photoStage == null) return;
    curveHintShown = true;
    TextView hint = text("点按添加 · 拖动调整 · 长按删除内部点", AppStyle.TYPE_MICRO, 0xfff5f6fa);
    hint.setSingleLine(true);
    hint.setEllipsize(android.text.TextUtils.TruncateAt.END);
    hint.setGravity(Gravity.CENTER);
    hint.setPadding(dp(14), 0, dp(14), 0);
    hint.setAlpha(0f);
    GradientDrawable hintBg = AppStyle.shape(this, 0xeb121318, 999f, false);
    hintBg.setStroke(Math.max(1, dp(0.75f)), 0x28ffffff);
    hint.setBackground(hintBg);
    // 停在照片下沿、状态条上方，不压住曲线图，也不占面板的任何一行。
    FrameLayout.LayoutParams layout =
        new FrameLayout.LayoutParams(-2, dp(30), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    layout.setMargins(dp(12), 0, dp(12), dp(44));
    photoStage.addView(hint, layout);
    hint.animate().alpha(1f).setDuration(200).start();
    hint.postDelayed(
        () ->
            hint.animate()
                .alpha(0f)
                .setDuration(320)
                .withEndAction(() -> photoStage.removeView(hint))
                .start(),
        2600);
  }

  /**
   * 底部渐隐只在「下面还有内容」时出现，直接读滚动能力，与面板高度无关：
   * 装得下的页（胶片、曲线、暗角）永远是灭的，长页滚到底才灭。
   */
  private void updatePanelFade() {
    if (panelFade == null || panelScroll == null) return;
    panelFade.setAlpha(panelScroll.canScrollVertically(1) ? 1f : 0f);
    if (panelTopFade != null) {
      int sy = panelScroll.getScrollY();
      float t = sy <= 0 ? 0f : Math.min(1f, sy / (float) Math.max(1, dp(32)));
      float topAlpha = t * t * (3f - 2f * t);
      if (Math.abs(panelTopFade.getAlpha() - topAlpha) > .008f) panelTopFade.setAlpha(topAlpha);
    }
  }

  private void updatePanelHeight() {
    if (panel == null) return;
    LinearLayout.LayoutParams layout = (LinearLayout.LayoutParams) panel.getLayoutParams();
    boolean wide = wideEditor() && !panelCollapsed;
    layout.height = wide ? 0 : dp(panelHeight());
    layout.weight = wide ? 1 : 0;
    layout.topMargin = 0;
    panel.requestLayout();
    panel.post(this::updatePanelFade);
  }

  private void buildHome() {
    if (homeImages != null) homeImages.close();
    detachLightTable();
    settingsPage = null;
    activeHomeTab = HomeTab.HOME;
    homeNavSuppressedByTab = false;
    if (homeScreen != null) screens.removeView(homeScreen);
    homeScreen = vertical();
    screens.addView(homeScreen, new FrameLayout.LayoutParams(-1, -1));
    homeStage = new FrameLayout(this);
    homeScreen.addView(homeStage, new LinearLayout.LayoutParams(-1, 0, 1));
    ScrollView scroll = homeScroll = new ScrollView(this);
    scroll.setFillViewport(true);
    scroll.setVerticalScrollBarEnabled(false);
    scroll.setClipChildren(false);
    scroll.setClipToPadding(false);
    LinearLayout content = homeContent = vertical();
    content.setClipChildren(false);
    content.setClipToPadding(false);
    int homePad = dp(FoldableLayout.homePaddingDp(FoldableUi.windowWidthDp(this)));
    content.setPadding(homePad, dp(66), homePad, dp(112));
    scroll.addView(content);
    homeScrollWrap = AppStyle.wrapScrollFade(this, scroll, AppStyle.BG, 0, 0, false);
    homeStage.addView(homeScrollWrap, new FrameLayout.LayoutParams(-1, -1));
    homeTabHost = new FrameLayout(this);
    homeTabHost.setVisibility(View.GONE);
    homeStage.addView(homeTabHost, new FrameLayout.LayoutParams(-1, -1));
    homeImages = new HomePhotoImages(this, main, scroll, worker);
    homeImages.setRenderDemandListener(this::pumpHomeThumbnails);
    homeImages.setDevelopedListener(id -> {
      if (lightTablePage != null) lightTablePage.developedLookChanged(id);
    });
    if (ready) homeImages.setRenderer(renderer);

    // 1. Floating top bar: app name, with actions when the library has photos.
    LinearLayout branding = vertical();
    homeTitle = text(getString(R.string.app_name), UiPolishPolicy.PLAY_HOME_TITLE_SP, INK);
    AppStyle.setTypeface(homeTitle, AppStyle.FONT_BOLD);
    homeTitle.setLetterSpacing(-.03f);
    homeTitle.setSingleLine(true);
    homeTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
    LinearLayout head = homeHead = playHomeHeader(homeTitle);
    head.setGravity(Gravity.CENTER_VERTICAL);
    branding.addView(homeTitle, new LinearLayout.LayoutParams(-2, -2));
    homeSlogan = text("暗房里没有过去，只有正在发生的影像", AppStyle.TYPE_LABEL, MUTED);
    homeSlogan.setLineSpacing(dp(2), 1);
    LinearLayout.LayoutParams sloganParams = new LinearLayout.LayoutParams(-1, -2);
    sloganParams.topMargin = dp(7);
    branding.addView(homeSlogan, sloganParams);
    head.addView(branding, new LinearLayout.LayoutParams(0, -2, 1));

    homeTopActions = horizontal();
    homeTopActions.setGravity(Gravity.CENTER_VERTICAL);
    homeTopActions.setBaselineAligned(false);
    int topActionHeight = dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP);
    homeManage = text("管理", AppStyle.TYPE_LABEL, AppStyle.INK);
    styleHomeTopButton(homeManage, false);
    homeManage.setContentDescription("照片管理，选择、导出或删除照片");
    homeManage.setOnClickListener(v -> enterManageMode());
    homeTopActions.addView(
        homeManage, new LinearLayout.LayoutParams(dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP), topActionHeight));

    homeTopImportButton = text("导入", AppStyle.TYPE_LABEL, AppStyle.ON_PRIMARY);
    styleHomeTopButton(homeTopImportButton, true);
    homeTopImportButton.setContentDescription("导入照片");
    homeTopImportButton.setOnClickListener(v -> importPhoto());
    LinearLayout.LayoutParams topImpLp = new LinearLayout.LayoutParams(-2, topActionHeight);
    topImpLp.leftMargin = dp(6);
    homeTopActions.addView(homeTopImportButton, topImpLp);
    head.addView(homeTopActions, new LinearLayout.LayoutParams(-2, -2));

    homeFloatingHeaderInner = vertical();
    homeFloatingHeaderInner.setClipChildren(false);
    homeFloatingHeaderInner.setClipToPadding(false);
    homeFloatingHeaderInner.setPadding(homePad, dp(12), homePad, dp(8));
    homeFloatingHeaderInner.addView(head, new LinearLayout.LayoutParams(-1, -2));
    homeFloatingHeader =
        AppStyle.wrapPlayFloatingHeader(this, homeFloatingHeaderInner, AppStyle.BG);
    homeFloatingHeaderInner.addOnLayoutChangeListener(
        (v, l, t, r, b, ol, ot, or, ob) -> {
          int hdrH = b - t;
          if (hdrH <= 0 || homeContent == null) return;
          int targetTop = Math.max(dp(14), hdrH);
          if (homeContent.getPaddingTop() != targetTop) {
            homeContent.setPadding(
                homeContent.getPaddingLeft(),
                targetTop,
                homeContent.getPaddingRight(),
                homeContent.getPaddingBottom());
          }
        });
    homeStage.addView(
        homeFloatingHeader, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

    // Shared import button & vernier progress slot (moves seamlessly between empty card & top banner).
    homeImportButton = button("开始导入照片", AppStyle.ON_PRIMARY, AppStyle.PRIMARY);
    AppStyle.action(
        homeImportButton, AppStyle.ON_PRIMARY, AppStyle.PRIMARY, UiPolishPolicy.PLAY_WELCOME_R_DP);
    homeImportButton.setTextSize(AppStyle.TYPE_TITLE);
    AppStyle.setTypeface(homeImportButton, AppStyle.FONT_BOLD);
    homeImportButton.setOnClickListener(v -> importPhoto());
    homeImportProgress = new ImportProgressDrawable(this);
    homeImportCancel = text("取消", AppStyle.TYPE_MICRO, AppStyle.isLight() ? 0xff4a4a52 : 0xffc4c4cc);
    AppStyle.setTypeface(homeImportCancel, AppStyle.FONT_SEMIBOLD);
    homeImportCancel.setGravity(Gravity.CENTER);
    homeImportCancel.setSingleLine(true);
    homeImportCancel.setMinHeight(dp(AppStyle.TOUCH_MIN));
    homeImportCancel.setPadding(dp(11), 0, dp(11), 0);
    homeImportCancel.setFocusable(true);
    homeImportCancel.setClickable(true);
    styleHomeImportCancel(homeImportCancel);
    homeImportCancel.setContentDescription("停止导入，保留已导入的照片");
    homeImportCancel.setOnClickListener(v -> cancelBatchImport());
    homeImportCancel.setVisibility(View.GONE);
    homeImportSlot = new ImportButtonLayout(this, homeImportButton, homeImportCancel);

    // 2. Populated-state top import progress host (shown only while importing with photos present).
    homePopulatedImportHost = new FrameLayout(this);
    homePopulatedImportHost.setVisibility(View.GONE);
    FrameLayout popImpWrapped =
        homePopulatedImportRow =
            FoldableUi.wrapCenteredMaxWidth(
                this, homePopulatedImportHost, FoldableLayout::homeConstrainedMaxDp);
    popImpWrapped.setVisibility(View.GONE);
    LinearLayout.LayoutParams popImpLp = new LinearLayout.LayoutParams(-1, -2);
    popImpLp.topMargin = dp(10);
    popImpLp.bottomMargin = dp(4);
    content.addView(popImpWrapped, popImpLp);

    homeImportHint = text("", AppStyle.TYPE_MICRO, MUTED);
    homeImportHint.setLineSpacing(dp(3), 1);
    homeImportHint.setVisibility(View.GONE);
    LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(-1, -2);
    hintParams.topMargin = dp(6);
    content.addView(homeImportHint, hintParams);

    // 3. Empty state: optical glass hero welcome card centered vertically.
    homeEmptyWelcome = vertical();
    homeEmptyWelcome.setGravity(Gravity.CENTER_VERTICAL);
    homeEmptyWelcome.setPadding(0, dp(18), 0, dp(12));
    homeEmptyWelcome.setClipChildren(false);
    homeEmptyWelcome.setClipToPadding(false);
    LinearLayout.LayoutParams welcomeWrapLp = new LinearLayout.LayoutParams(-1, -2, 1f);
    LinearLayout welcomeCard = vertical();
    welcomeCard.setBackground(
        AppStyle.playOpticalWelcomeSurface(this, UiPolishPolicy.PLAY_WELCOME_R_DP));
    welcomeCard.setClipToOutline(true);
    AppStyle.applyPlayElevation(welcomeCard, 2.5f, 6f);
    FrameLayout hero = homeHeroBox = new FrameLayout(this);
    hero.setBackground(
        AppStyle.shape(this, AppStyle.CONTROL, UiPolishPolicy.PLAY_WELCOME_INNER_R_DP, false));
    hero.setClipToOutline(true);
    GradientDrawable heroRim =
        AppStyle.shape(this, Color.TRANSPARENT, UiPolishPolicy.PLAY_WELCOME_INNER_R_DP, false);
    heroRim.setStroke(Math.max(1, dp(.75f)), AppStyle.isLight() ? 0x16000000 : 0x20ffffff);
    hero.setForeground(heroRim);
    homeHero = new ImageView(this);
    homeHero.setScaleType(ImageView.ScaleType.CENTER_CROP);
    homeHero.setAdjustViewBounds(false);
    homeHero.setContentDescription("示例照片预览");
    if (source != null && library.isEmpty()) homeHero.setImageBitmap(source);
    hero.addView(homeHero, new FrameLayout.LayoutParams(-1, -1));
    bindHomeHeroToRecent();
    TextView specimenTag = text("81-λ 光谱显影", 10, 0xfff6f6fa);
    specimenTag.setTextSize(10.5f);
    AppStyle.setTypeface(specimenTag, AppStyle.FONT_SEMIBOLD);
    specimenTag.setSingleLine(true);
    specimenTag.setIncludeFontPadding(false);
    GradientDrawable tagDot = new GradientDrawable();
    tagDot.setShape(GradientDrawable.OVAL);
    tagDot.setColor(0xfff0523d);
    int tagDotPx = dp(4.5f);
    tagDot.setBounds(0, 0, tagDotPx, tagDotPx);
    specimenTag.setCompoundDrawablesRelative(tagDot, null, null, null);
    specimenTag.setCompoundDrawablePadding(dp(5));
    specimenTag.setPadding(dp(9), dp(4), dp(9), dp(4));
    GradientDrawable tagBg = AppStyle.shape(this, 0xbd0e0e12, 12f, false);
    tagBg.setStroke(Math.max(1, dp(.75f)), 0x38ffffff);
    specimenTag.setBackground(tagBg);
    specimenTag.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    FrameLayout.LayoutParams tagLp =
        new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
    tagLp.leftMargin = dp(9);
    tagLp.bottomMargin = dp(9);
    hero.addView(specimenTag, tagLp);
    LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(-1, dp(208));
    int insetPx = dp(UiPolishPolicy.PLAY_WELCOME_INSET_DP);
    heroLp.setMargins(insetPx, insetPx, insetPx, 0);
    welcomeCard.addView(hero, heroLp);

    LinearLayout welcomeBody = vertical();
    welcomeBody.setPadding(dp(16), dp(16), dp(16), dp(16));
    TextView welcomeTitle = text("暗房已就绪", 17, INK);
    AppStyle.setTypeface(welcomeTitle, AppStyle.FONT_BOLD);
    welcomeTitle.setLetterSpacing(-.02f);
    add(welcomeBody, welcomeTitle, -1, -2);
    TextView welcomeDesc =
        text("从相册或文件导入照片，所有调色与导出均在本机离线完成。", AppStyle.TYPE_MICRO, MUTED);
    welcomeDesc.setLineSpacing(dp(3), 1);
    LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(-1, -2);
    descLp.topMargin = dp(6);
    welcomeBody.addView(welcomeDesc, descLp);
    homeEmptyImportHost = new FrameLayout(this);
    LinearLayout.LayoutParams emptyImpLp = new LinearLayout.LayoutParams(-1, -2);
    emptyImpLp.topMargin = dp(16);
    welcomeBody.addView(homeEmptyImportHost, emptyImpLp);
    add(welcomeCard, welcomeBody, -1, -2);
    FrameLayout welcomeCentered =
        FoldableUi.wrapCenteredMaxWidth(this, welcomeCard, FoldableLayout::homeConstrainedMaxDp);
    welcomeCentered.setClipChildren(false);
    welcomeCentered.setClipToPadding(false);
    add(homeEmptyWelcome, welcomeCentered, -1, -2);

    TextView privacy =
        homePrivacyView =
            text("JPG · PNG · HEIC · HEIF · DNG", AppStyle.TYPE_MICRO, MUTED);
    AppStyle.setNumericTypeface(privacy, AppStyle.FONT_SEMIBOLD);
    privacy.setLetterSpacing(.05f);
    privacy.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams privLp = new LinearLayout.LayoutParams(-1, -2);
    privLp.topMargin = dp(14);
    homeEmptyWelcome.addView(privacy, privLp);
    content.addView(homeEmptyWelcome, welcomeWrapLp);

    // 4. Populated state: optical glass filter capsule + frame counter + virtualized photo wall.
    homePopulatedSection = vertical();
    homePopulatedSection.setClipChildren(false);
    homePopulatedSection.setClipToPadding(false);
    LinearLayout.LayoutParams popSecLp = new LinearLayout.LayoutParams(-1, -2);
    popSecLp.topMargin = dp(8);
    homeFilterBar = horizontal();
    homeFilterBar.setGravity(Gravity.CENTER_VERTICAL);
    int fInset = dp(UiPolishPolicy.PLAY_FILTER_INSET_DP);
    homeFilterBar.setPadding(fInset, fInset, fInset, fInset);
    homeFilterBar.setBackground(
        AppStyle.playNavDockShell(this, UiPolishPolicy.PLAY_FILTER_OUTER_R_DP));
    homeFilterBar.setClipToOutline(true);
    AppStyle.applyPlayElevation(homeFilterBar, 1.25f, 3f);
    homeFilterAll = text("全部", AppStyle.TYPE_BODY, INK);
    AppStyle.setNumericTypeface(homeFilterAll);
    homeFilterAll.setGravity(Gravity.CENTER);
    homeFilterAll.setSingleLine(true);
    homeFilterAll.setMinHeight(dp(30));
    homeFilterAll.setPadding(dp(11), 0, dp(11), 0);
    homeFilterAll.setOnClickListener(
        v -> {
          if (homeFavoritesOnly) {
            homeFavoritesOnly = false;
            historySignature = null;
            refreshHistory();
          }
        });
    homeFilterBar.addView(homeFilterAll, new LinearLayout.LayoutParams(-2, -1));

    homeFilterFavorites = text("收藏", AppStyle.TYPE_BODY, MUTED);
    AppStyle.setNumericTypeface(homeFilterFavorites);
    homeFilterFavorites.setGravity(Gravity.CENTER);
    homeFilterFavorites.setSingleLine(true);
    homeFilterFavorites.setMinHeight(dp(30));
    homeFilterFavorites.setPadding(dp(11), 0, dp(11), 0);
    homeFilterFavorites.setOnClickListener(
        v -> {
          if (!homeFavoritesOnly) {
            homeFavoritesOnly = true;
            historySignature = null;
            refreshHistory();
          }
        });
    LinearLayout.LayoutParams favFilterLp = new LinearLayout.LayoutParams(-2, -1);
    favFilterLp.leftMargin = dp(2);
    homeFilterBar.addView(homeFilterFavorites, favFilterLp);

    homeFilterRow = playHomeFilterRow();
    homeFilterRow.setGravity(Gravity.CENTER_VERTICAL);
    homeFilterRow.setClipChildren(false);
    homeFilterRow.setClipToPadding(false);
    homeFilterRow.addView(
        homeFilterBar, new LinearLayout.LayoutParams(-2, dp(UiPolishPolicy.PLAY_FILTER_H_DP)));
    homeFilterRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
    homeFrameCounterRow = horizontal();
    homeFrameCounterRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
    View dot = new View(this);
    dot.setBackground(AppStyle.shape(this, AppStyle.GOLD, 3f, false));
    int dotPx = dp(UiPolishPolicy.PLAY_STATUS_DOT_DP);
    homeFrameCounterRow.addView(dot, new LinearLayout.LayoutParams(dotPx, dotPx));
    homeFrameCounter = new TextView(this);
    homeFrameCounter.setTextSize(AppStyle.TYPE_MICRO);
    AppStyle.setNumericTypeface(homeFrameCounter, AppStyle.FONT_SEMIBOLD);
    homeFrameCounter.setTextColor(MUTED);
    homeFrameCounter.setLetterSpacing(.04f);
    homeFrameCounter.setSingleLine(true);
    homeFrameCounter.setEllipsize(android.text.TextUtils.TruncateAt.END);
    homeFrameCounter.setIncludeFontPadding(false);
    LinearLayout.LayoutParams counterTxtLp = new LinearLayout.LayoutParams(-2, -2);
    counterTxtLp.leftMargin = dp(5);
    homeFrameCounterRow.addView(homeFrameCounter, counterTxtLp);
    LinearLayout.LayoutParams counterRowLp = new LinearLayout.LayoutParams(-2, -2);
    counterRowLp.leftMargin = dp(8);
    counterRowLp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
    homeFilterRow.addView(homeFrameCounterRow, counterRowLp);
    LinearLayout.LayoutParams filterRowLp = new LinearLayout.LayoutParams(-1, -2);
    filterRowLp.bottomMargin = dp(12);
    homePopulatedSection.addView(homeFilterRow, filterRowLp);

    homeSelectionHeader = horizontal();
    homeSelectionHeader.setGravity(Gravity.CENTER_VERTICAL);
    homeSelectionClose = text("", AppStyle.TYPE_LABEL, AppStyle.INK);
    AppStyle.stylePlayOpticalCircleButton(
        homeSelectionClose,
        R.drawable.ic_ui_close,
        UiPolishPolicy.ICON_CLOSE_DP,
        AppStyle.INK,
        3);
    homeSelectionClose.setContentDescription("退出选择");
    homeSelectionClose.setOnClickListener(
        v -> {
          if (manageMode) exitManageMode();
          else if (batchPasteMode) exitBatchPaste();
        });
    LinearLayout.LayoutParams closeLp =
        new LinearLayout.LayoutParams(
            dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP), dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP));
    closeLp.rightMargin = dp(6);
    homeSelectionHeader.addView(homeSelectionClose, closeLp);

    historyTitle = text("最近照片", AppStyle.TYPE_HEADING, INK);
    AppStyle.setNumericTypeface(historyTitle);
    AppStyle.setTypeface(historyTitle, AppStyle.FONT_BOLD);
    historyTitle.setTextSize(16);
    historyTitle.setSingleLine(true);
    historyTitle.setMaxLines(1);
    historyTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
    historyTitle.setGravity(Gravity.CENTER_VERTICAL);
    historyTitle.setIncludeFontPadding(false);
    homeSelectionHeader.addView(historyTitle, new LinearLayout.LayoutParams(0, dp(44), 1));
    manageHeaderActions = horizontal();
    manageHeaderActions.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
    homeSelectAll = text("全选", AppStyle.TYPE_BODY, AppStyle.INK);
    AppStyle.setTypeface(homeSelectAll, AppStyle.FONT_SEMIBOLD);
    homeSelectAll.setGravity(Gravity.CENTER);
    homeSelectAll.setTextSize(12);
    homeSelectAll.setSingleLine(true);
    homeSelectAll.setIncludeFontPadding(false);
    homeSelectAll.setBackground(AppStyle.playOpticalCapsuleAction(this, 18f, 4));
    homeSelectAll.setPadding(dp(12), dp(4), dp(12), dp(4));
    homeSelectAll.setMinHeight(dp(44));
    homeSelectAll.setContentDescription("全选照片");
    homeSelectAll.setOnClickListener(v -> selectAllPhotos());
    manageHeaderActions.addView(homeSelectAll, new LinearLayout.LayoutParams(-2, dp(44)));
    homeClearSelection = text("取消选择", AppStyle.TYPE_BODY, MUTED);
    AppStyle.setTypeface(homeClearSelection, AppStyle.FONT_SEMIBOLD);
    homeClearSelection.setGravity(Gravity.CENTER);
    homeClearSelection.setTextSize(12);
    homeClearSelection.setSingleLine(true);
    homeClearSelection.setIncludeFontPadding(false);
    homeClearSelection.setBackground(AppStyle.playOpticalCapsuleAction(this, 18f, 4));
    homeClearSelection.setPadding(dp(11), dp(4), dp(11), dp(4));
    homeClearSelection.setMinHeight(dp(44));
    homeClearSelection.setContentDescription("取消选择全部照片");
    homeClearSelection.setOnClickListener(v -> clearManageSelection());
    LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(-2, dp(44));
    clearLp.leftMargin = dp(6);
    manageHeaderActions.addView(homeClearSelection, clearLp);
    manageHeaderActions.setVisibility(View.GONE);
    homeSelectionHeader.addView(manageHeaderActions, new LinearLayout.LayoutParams(-2, dp(44)));
    homeSelectionHeader.setVisibility(View.GONE);
    homeFloatingHeaderInner.addView(homeSelectionHeader, new LinearLayout.LayoutParams(-1, -2));

    historyList = new PlayLibraryRows(this);
    add(homePopulatedSection, historyList, -1, -2);
    content.addView(homePopulatedSection, popSecLp);
    syncHomeModeChrome();
    batchPasteBar = button(EditClipboardPolicy.batchButtonLabel(0), AppStyle.ON_PRIMARY, AppStyle.PRIMARY);
    batchPasteBar.setTextSize(AppStyle.TYPE_BODY);
    AppStyle.setTypeface(batchPasteBar, AppStyle.FONT_BOLD);
    batchPasteBar.setEnabled(false);
    batchPasteBar.setOnClickListener(v -> pasteToBatch());
    manageDeleteBar = button("删除", AppStyle.ON_PRIMARY, AppStyle.PRIMARY);
    manageDeleteBar.setTag("home.manage.delete");
    manageDeleteBar.setTextSize(AppStyle.TYPE_BODY);
    AppStyle.setTypeface(manageDeleteBar, AppStyle.FONT_BOLD);
    manageDeleteBar.setEnabled(false);
    manageDeleteBar.setOnClickListener(v -> confirmManageDelete());
    manageExportBar = button("导出", AppStyle.ON_PRIMARY, AppStyle.PRIMARY);
    manageExportBar.setTag("home.manage.export");
    manageExportBar.setTextSize(AppStyle.TYPE_BODY);
    AppStyle.setTypeface(manageExportBar, AppStyle.FONT_BOLD);
    manageExportBar.setEnabled(false);
    manageExportBar.setOnClickListener(v -> confirmBatchExport());
    batchPasteShell = new FrameLayout(this);
    batchPasteShell.setBackground(null);
    batchPasteShell.setClipChildren(false);
    batchPasteShell.setClipToPadding(false);
    FrameLayout barStack = new FrameLayout(this);
    LinearLayout batchActions = new LinearLayout(this);
    batchActions.setOrientation(LinearLayout.HORIZONTAL);
    batchActions.setGravity(Gravity.CENTER_VERTICAL);
    batchActions.setPadding(0, 0, 0, 0);
    TextView batchCancel = button("取消", INK, AppStyle.CONTROL);
    batchCancel.setGravity(Gravity.CENTER);
    batchCancel.setPadding(dp(12), 0, dp(12), 0);
    batchCancel.setOnClickListener(v -> exitBatchPaste());
    batchActions.addView(
        batchCancel, new LinearLayout.LayoutParams(0, dp(AppStyle.TOUCH_PRIMARY), 1));
    batchPasteBar.setPadding(dp(12), 0, dp(12), 0);
    LinearLayout.LayoutParams pasteParams =
        new LinearLayout.LayoutParams(0, dp(AppStyle.TOUCH_PRIMARY), 1);
    pasteParams.leftMargin = dp(6);
    batchActions.addView(batchPasteBar, pasteParams);
    LinearLayout manageActions = new LinearLayout(this);
    manageActions.setOrientation(LinearLayout.HORIZONTAL);
    manageActions.setGravity(Gravity.CENTER_VERTICAL);
    manageActions.setPadding(0, 0, 0, 0);
    TextView manageCancel = button("取消", INK, AppStyle.CONTROL);
    manageCancel.setGravity(Gravity.CENTER);
    manageCancel.setPadding(dp(12), 0, dp(12), 0);
    manageCancel.setOnClickListener(v -> exitManageMode());
    manageActions.addView(
        manageCancel, new LinearLayout.LayoutParams(0, dp(AppStyle.TOUCH_PRIMARY), 1));
    manageDeleteBar.setPadding(dp(12), 0, dp(12), 0);
    LinearLayout.LayoutParams deleteParams =
        new LinearLayout.LayoutParams(0, dp(AppStyle.TOUCH_PRIMARY), 1);
    deleteParams.leftMargin = dp(6);
    manageActions.addView(manageDeleteBar, deleteParams);
    LinearLayout.LayoutParams exportParams =
        new LinearLayout.LayoutParams(0, dp(AppStyle.TOUCH_PRIMARY), 1);
    exportParams.leftMargin = dp(6);
    manageActions.addView(manageExportBar, exportParams);
    manageActions.setVisibility(View.GONE);
    manageActionRow = manageActions;
    AppStyle.playDockActionButton(batchCancel, false, false);
    AppStyle.playDockActionButton(batchPasteBar, true, false);
    AppStyle.playDockActionButton(manageCancel, false, false);
    AppStyle.playDockSoftDangerButton(manageDeleteBar);
    AppStyle.playDockActionButton(manageExportBar, true, false);
    for (TextView action : new TextView[] {manageDeleteBar, manageExportBar}) {
      action.setPadding(dp(3), 0, dp(3), 0);
      action.setAutoSizeTextTypeUniformWithConfiguration(
          10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
    }
    barStack.addView(batchActions, new FrameLayout.LayoutParams(-1, -2));
    barStack.addView(manageActions, new FrameLayout.LayoutParams(-1, -2));
    FrameLayout actionDock = new FrameLayout(this);
    int dockPad = dp(UiPolishPolicy.PLAY_DOCK_INSET_DP);
    actionDock.setPadding(dockPad, dockPad, dockPad, dockPad);
    actionDock.setBackground(
        AppStyle.playNavDockShell(this, UiPolishPolicy.PLAY_DOCK_OUTER_R_DP));
    actionDock.setClipToOutline(true);
    AppStyle.applyPlayElevation(actionDock, 4f, 9f);
    actionDock.setClickable(true);
    actionDock.addView(barStack, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));
    int dockW = dp(UiPolishPolicy.homeDockWidthDp(FoldableUi.windowWidthDp(this)));
    FrameLayout.LayoutParams dockLp =
        new FrameLayout.LayoutParams(
            dockW, dp(UiPolishPolicy.PLAY_DOCK_H_DP), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    dockLp.topMargin = dp(16);
    dockLp.bottomMargin = dp(14);
    batchPasteShell.addView(actionDock, dockLp);
    batchPasteShell.addOnLayoutChangeListener(
        (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
          if (bottom - top != oldBottom - oldTop) updateBatchPasteInsets();
        });
    FrameLayout.LayoutParams batchParams =
        new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
    homeStage.addView(batchPasteShell, batchParams);
    updateBatchPasteBar(false);
    buildHomeNav();
    refreshHistory();
  }

  private void buildHomeNav() {
    homeNav = new FrameLayout(this);
    homeNav.setTag("home.nav");
    homeNav.setClipChildren(false);
    homeNav.setClipToPadding(false);
    homeNav.setBackground(null);
    FrameLayout pill = new FrameLayout(this);
    pill.setPadding(dp(4), dp(4), dp(4), dp(4));
    float dockOuterR = UiPolishPolicy.PLAY_DOCK_OUTER_R_DP;
    float dockInnerR = UiPolishPolicy.PLAY_DOCK_INNER_R_DP;
    int dockHeight = dp(UiPolishPolicy.PLAY_DOCK_H_DP);
    int innerHeight = dp(UiPolishPolicy.PLAY_DOCK_INNER_H_DP);
    pill.setBackground(AppStyle.playNavDockShell(this, dockOuterR));
    pill.setClipToOutline(true);
    AppStyle.applyPlayElevation(pill, 4f, 9f);
    pill.setClickable(true);
    homeNavPill = pill;
    HomeTab[] tabs = HomeTab.values();
    int navWidth = dp(UiPolishPolicy.homeDockWidthDp(FoldableUi.windowWidthDp(this)));
    playHomeNavRow = new PlayHomeNavRow(this);
    homeNavIndicator = null;
    LinearLayout tabsRow = playHomeNavRow;

    String[] labels = {"首页", "观片台", "设置"};
    String[] tags = {"home.nav.home", "home.nav.lighttable", "home.nav.settings"};
    int inactiveColor =
        AppStyle.isLight()
            ? UiPolishPolicy.PLAY_DOCK_INACTIVE_LIGHT
            : UiPolishPolicy.PLAY_DOCK_INACTIVE_DARK;
    int iconDp = UiPolishPolicy.ICON_DOCK_DP;
    for (int i = 0; i < tabs.length; i++) {
      final HomeTab target = tabs[i];
      LinearLayout item = vertical();
      item.setGravity(Gravity.CENTER);
      item.setClickable(true);
      item.setFocusable(true);
      item.setTag(tags[i]);
      // Trigger feedback from the accepted click, including keyboard and accessibility clicks.
      item.setTag(R.id.haptic_on_click, Boolean.TRUE);
      item.setBackground(
          new android.graphics.drawable.RippleDrawable(
              ColorStateList.valueOf(AppStyle.RIPPLE),
              null,
              AppStyle.shape(this, Color.WHITE, dockInnerR, false)));
      FrameLayout iconBox = new FrameLayout(this);
      ImageView icon = new ImageView(this);
      icon.setImageResource(HOME_NAV_ICONS[i]);
      icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
      icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      iconBox.addView(icon, new FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER));
      if (target == HomeTab.SETTINGS) {
        settingsNavDot = navDot();
        settingsNavDot.setTag("home.nav.dot");
        FrameLayout.LayoutParams dotParams =
            new FrameLayout.LayoutParams(dp(6), dp(6), Gravity.TOP | Gravity.END);
        dotParams.rightMargin = dp(2);
        iconBox.addView(settingsNavDot, dotParams);
      }
      item.addView(iconBox, new LinearLayout.LayoutParams(dp(32), dp(22)));
      TextView label = text(labels[i], AppStyle.TYPE_MICRO, inactiveColor);
      item.setContentDescription(labels[i]);
      label.setGravity(Gravity.CENTER);
      label.setSingleLine(true);
      label.setHorizontallyScrolling(false);
      label.setEllipsize(android.text.TextUtils.TruncateAt.END);
      label.setPadding(dp(6), 0, dp(6), 0);
      int minPx =
          Math.max(
              1,
              Math.round(
                  android.util.TypedValue.applyDimension(
                      android.util.TypedValue.COMPLEX_UNIT_SP,
                      UiPolishPolicy.MIN_DOCK_AUTOSIZE_SP,
                      getResources().getDisplayMetrics())));
      int maxPx =
          Math.max(
              minPx + 1,
              Math.round(
                  android.util.TypedValue.applyDimension(
                      android.util.TypedValue.COMPLEX_UNIT_SP,
                      UiPolishPolicy.MIN_DOCK_LABEL_SP,
                      getResources().getDisplayMetrics())));
      label.setAutoSizeTextTypeUniformWithConfiguration(
          Math.min(minPx, dp(12)), maxPx, 1, android.util.TypedValue.COMPLEX_UNIT_PX);
      label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(-1, -2);
      labelParams.topMargin = dp(1);
      item.addView(label, labelParams);
      item.setOnClickListener(
          v -> {
            if (exporting || activeImport != null || batchImportRunning || selectionActive())
              return;
            Haptics.click(v);
            selectHomeTab(target);
          });
      homeNavSlots[i] = new NavTabSlot(item, icon, label);
      playHomeNavRow.addTab(item, label, innerHeight);
    }
    pill.addView(tabsRow, new FrameLayout.LayoutParams(-1, innerHeight));
    FrameLayout.LayoutParams pillParams =
        new FrameLayout.LayoutParams(
            navWidth, dockHeight, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    pillParams.bottomMargin = dp(14);
    homeNav.addView(pill, pillParams);
    homeStage.addView(
        homeNav, new FrameLayout.LayoutParams(-1, dp(86), Gravity.BOTTOM));
    applyPlayBottomInsets();
    updateHomeNavSelection(false);
    syncHomeNavVisibility();
    if (settingsNavDot != null)
      settingsNavDot.setVisibility(updates.hasAvailableUpdate() ? View.VISIBLE : View.GONE);
  }

  private void positionHomeNavIndicator(int index, boolean animate) {
    if (playHomeNavRow != null) {
      playHomeNavRow.select(index, animate);
      return;
    }
    if (homeNavIndicator == null) return;
    float targetX = index * homeNavSlotWidth;
    homeNavIndicator.animate().cancel();
    if (animate && ValueAnimator.areAnimatorsEnabled()) {
      homeNavIndicator
          .animate()
          .translationX(targetX)
          .setDuration(240)
          .setInterpolator(new android.view.animation.PathInterpolator(.22f, 1f, .36f, 1f))
          .start();
    } else {
      homeNavIndicator.setTranslationX(targetX);
    }
  }

  private void updateHomeNavSelection(boolean animate) {
    HomeTab[] tabs = HomeTab.values();
    positionHomeNavIndicator(activeHomeTab.ordinal(), animate);
    int inactiveTint =
        AppStyle.isLight()
            ? UiPolishPolicy.PLAY_DOCK_INACTIVE_LIGHT
            : UiPolishPolicy.PLAY_DOCK_INACTIVE_DARK;
    for (int i = 0; i < tabs.length && i < homeNavSlots.length; i++) {
      NavTabSlot slot = homeNavSlots[i];
      if (slot == null) continue;
      boolean selected = tabs[i] == activeHomeTab;
      slot.container.setSelected(selected);
      slot.icon.setImageResource(selected ? HOME_NAV_ACTIVE_ICONS[i] : HOME_NAV_ICONS[i]);
      slot.icon.setImageTintList(ColorStateList.valueOf(selected ? GOLD : inactiveTint));
      slot.label.setTextColor(selected ? INK : inactiveTint);
      AppStyle.setTypeface(slot.label, selected ? AppStyle.FONT_SEMIBOLD : AppStyle.FONT_MEDIUM);
      slot.icon.animate().cancel();
      if (animate && selected && ValueAnimator.areAnimatorsEnabled()) {
        slot.icon.setScaleX(.86f);
        slot.icon.setScaleY(.86f);
        slot.icon
            .animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(210)
            .setInterpolator(new android.view.animation.OvershootInterpolator(1.6f))
            .start();
      } else {
        slot.icon.setScaleX(1f);
        slot.icon.setScaleY(1f);
      }
    }
  }

  private void setHomeNavSuppressed(boolean suppressed) {
    if (homeNavSuppressedByTab == suppressed) return;
    homeNavSuppressedByTab = suppressed;
    syncHomeNavVisibility();
  }

  private void syncHomeNavVisibility() {
    if (homeNav == null) return;
    boolean visible = !selectionActive() && !homeNavSuppressedByTab;
    homeNav.setVisibility(visible ? View.VISIBLE : View.GONE);
  }

  private void selectHomeTab(HomeTab target) {
    if (target == null || homeTabHost == null || homeScroll == null) return;
    if (target == activeHomeTab) {
      if (target == HomeTab.HOME) homeScroll.smoothScrollTo(0, 0);
      return;
    }
    if (activeHomeTab == HomeTab.LIGHT_TABLE) detachLightTable();
    if (activeHomeTab == HomeTab.SETTINGS && settingsPage != null)
      settingsPage.setVisibility(View.GONE);

    activeHomeTab = target;
    homeNavSuppressedByTab = false;

    View homeContainer = homeScrollWrap != null ? homeScrollWrap : homeScroll;
    View incoming;
    if (target == HomeTab.HOME) {
      homeTabHost.setVisibility(View.GONE);
      homeContainer.setVisibility(View.VISIBLE);
      if (homeFloatingHeader != null) homeFloatingHeader.setVisibility(View.VISIBLE);
      if (homeImages != null) homeImages.loadVisible();
      incoming = homeContainer;
    } else if (target == HomeTab.LIGHT_TABLE) {
      homeContainer.setVisibility(View.GONE);
      if (homeFloatingHeader != null) homeFloatingHeader.setVisibility(View.GONE);
      homeTabHost.setVisibility(View.VISIBLE);
      attachLightTable();
      incoming = homeTabHost;
    } else {
      homeContainer.setVisibility(View.GONE);
      if (homeFloatingHeader != null) homeFloatingHeader.setVisibility(View.GONE);
      homeTabHost.setVisibility(View.VISIBLE);
      attachSettings();
      incoming = homeTabHost;
    }
    incoming.animate().cancel();
    if (ValueAnimator.areAnimatorsEnabled()) {
      incoming.setAlpha(.88f);
      incoming.setTranslationY(dp(5));
      incoming
          .animate()
          .alpha(1f)
          .translationY(0f)
          .setDuration(150)
          .setInterpolator(new android.view.animation.DecelerateInterpolator())
          .start();
    } else {
      incoming.setAlpha(1f);
      incoming.setTranslationY(0f);
    }
    updateHomeNavSelection(true);
    syncHomeNavVisibility();
  }

  private View navDot() {
    View dot = new View(this);
    GradientDrawable fill = new GradientDrawable();
    fill.setShape(GradientDrawable.OVAL);
    fill.setColor(GOLD);
    dot.setBackground(fill);
    dot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    return dot;
  }

  private void showHome() {
    showHome(false);
  }

  private void showHome(boolean keepEdits) {
    setWbEyedropperActive(false);
    releaseExportSession();
    ++homeExportGeneration;
    ++frameLoadTicket;
    editorSourceLoading = false;
    closeCropPage();
    if (photo != null) photo.cancelPendingSingleTap();
    finishPendingSliderTaps();
    // 多张照片切换后回首页，当前照片的参数也要落盘。
    saveActiveFrame();
    Frame edited = keepEdits && editorHasChanges() ? findFrame(editorBaselineId) : null;
    boolean savedEdit = edited != null && activeId.equals(edited.id);
    if (savedEdit && !saveRecentEdit(edited)) return;
    clearEditorBaseline();
    if (homeScreen != null) {
      boolean fromEditor =
          hasShownEditor && editorScreen != null && editorScreen.getVisibility() == View.VISIBLE;
      cancelScreenTransitions();
      updateEditorLayout();
      homeThumbPaused = false;
      homeScreen.setVisibility(View.VISIBLE);
      editorScreen.setVisibility(View.GONE);
      syncHistogramVisibility();
      saveDevelopedLook();
      if (!batchImportRunning && !selectionActive()) setHomeImportHint(idleHomeHint());
      if (activeHomeTab != HomeTab.HOME) selectHomeTab(HomeTab.HOME);
      else syncHomeNavVisibility();
      refreshHistory();
      if (savedEdit) {
        syncHeroLook();
      }
      homeImages.loadVisible();
      queueMissingHomeThumbnails();
      if (fromEditor) animateReturnToHome();
    }
  }

  /**
   * 编辑器退回首页时直接显示显影效果，再后台保存同一结果；未完成的新配方不能复用旧预览。
   * 示例照片不入库，没有卡片，跳过。
   */
  private void saveDevelopedLook() {
    if (developed == null || developed.isRecycled() || mainPreviewPending()) return;
    if (storedHomeLook == developed && activeId.equals(storedHomeLookId)) return;
    Frame frame = findFrame(activeId);
    if (frame == null || !frame.id.equals(developedPhotoId)
        || !frame.params.equals(developedRecipe)) return;
    homeThumbJobs.invalidate(frame.id);
    homeImages.storeDeveloped(developedLook(frame), developed);
    storedHomeLook = developed;
    storedHomeLookId = frame.id;
    syncHeroLook();
  }

  private void syncHeroLook() {
    bindHomeHeroToRecent();
  }

  private void bindHomeHeroToRecent() {
    if (homeHero == null || homeImages == null) return;
    Frame recent = library.isEmpty() ? null : library.get(0);
    if (recent == null) {
      // Everything was deleted: fall back to the bundled demo photo instead of a stale source.
      homeImages.bind(homeHero, null, null, null, true);
      homeImages.reload(homeHero);
      homeImages.loadVisible();
      homeHero.setClickable(false);
      homeHero.setFocusable(false);
      homeHero.setOnClickListener(null);
      homeHero.setContentDescription("示例照片预览");
      return;
    }
    File heroFile = new File(recent.path);
    homeImages.bind(homeHero, heroFile, developedLook(recent), null, true);
    homeHero.setClickable(true);
    homeHero.setFocusable(true);
    homeHero.setContentDescription("编辑 " + PhotoLabels.title(recent.name));
    homeHero.setOnClickListener(
        v -> {
          if (!manageMode) editFrameFromHome(recent);
        });
  }

  private File developedLook(Frame frame) {
    if (frame == null || frame.id == null) return null;
    boolean revised = false;
    if (frame.params != null) {
      try {
        revised = usesFixedLightLeak(new JSONObject(frame.params));
      } catch (JSONException ignored) {
        // Unreadable recipes keep the legacy look file.
      }
    }
    return homeImages.developedLook(frame.id, revised);
  }

  private boolean hasDevelopedLook(Frame frame) {
    File jpeg = developedLook(frame);
    FrameStyle style = FrameStyle.NONE;
    if (frame.params != null) {
      try {
        style = FrameStyle.fromId(new JSONObject(frame.params).optString("edge_style"));
      } catch (JSONException ignored) {
        // A legacy recipe can still use its existing developed look.
        return HomePhotoImages.alphaLook(jpeg).isFile() || jpeg.isFile();
      }
    }
    return style.film() ? HomePhotoImages.alphaLook(jpeg).isFile() : jpeg.isFile();
  }

  /**
   * Keeps the photo stage filling the full vertical budget above the optional filmstrip and
   * bottom action row so landscape photos stay optically centered and the action row remains
   * anchored directly above the parameter panel without a dead gap or vertical strip jump.
   */
  private void updatePhotoStageHeight() {
    if (photoStage == null || previewColumn == null) return;
    LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) photoStage.getLayoutParams();
    if (params.height == 0 && params.weight == 1f && params.topMargin == 0) return;
    params.height = 0;
    params.weight = 1f;
    params.topMargin = 0;
    photoStage.setLayoutParams(params);
  }

  private void refreshEditorStrip(boolean scrollToActive) {
    if (editorStrip == null) return;
    ArrayList<EditorPhotoStrip.Photo> photos = new ArrayList<>();
    for (Frame frame : library) {
      File thumbnail = new File(new File(getFilesDir(), "thumbnails"), frame.id + ".jpg");
      photos.add(
          new EditorPhotoStrip.Photo(frame.id, PhotoLabels.title(frame.name), thumbnail, new File(frame.path)));
    }
    boolean wasVisible = editorStrip.getVisibility() == View.VISIBLE;
    boolean show = shouldShowEditorStrip();
    int visibility = show ? View.VISIBLE : View.GONE;
    boolean visibilityChanged = editorStrip.getVisibility() != visibility;
    if (visibilityChanged) editorStrip.setVisibility(visibility);
    if (show) editorStrip.setPhotos(photos, activeId, scrollToActive || !wasVisible);
    if (visibilityChanged && !updatingEditorLayout) {
      updateEditorLayout();
      return;
    }
    updatePhotoStageHeight();
  }

  private void beginEditorSession(
      Frame frame, String baselineParams, boolean baselineEdited, String startSettings) {
    editorBaselineId = frame == null ? activeId : frame.id;
    editorBaselineParams = baselineParams;
    editorBaselineEdited = baselineEdited;
    editorStartSettings = startSettings;
    updateHistoryButtons();
  }

  private void clearEditorBaseline() {
    editorBaselineId = null;
    editorBaselineParams = null;
    editorStartSettings = null;
    editorBaselineEdited = false;
  }

  private boolean editorHasChanges() {
    return editorStartSettings != null
        && !CanonicalJson.canonicalize(editorStartSettings)
            .equals(CanonicalJson.canonicalize(settings.toString()));
  }

  private void leaveEditor() {
    if (editorExitDialog != null) return;
    finishPendingSliderTaps();
    if (editorHasChanges()) {
      showExitConfirm();
      return;
    }
    showHome();
  }

  private TextView dialogAction(String label, int color, Runnable run) {
    TextView action = text(label, AppStyle.TYPE_TITLE, color);
    action.setGravity(Gravity.CENTER);
    action.setSingleLine(true);
    action.setEllipsize(android.text.TextUtils.TruncateAt.END);
    action.setPadding(dp(12), 0, dp(12), 0);
    action.setOnClickListener(v -> run.run());
    AppStyle.pillAction(action, color, AppStyle.CONTROL);
    return action;
  }

  private void showExitConfirm() {
    if (editorExitDialog != null) return;
    final FloatingSheetHost[] hostRef = new FloatingSheetHost[1];
    class ExitConfirmDialog extends Dialog {
      ExitConfirmDialog() {
        super(MainActivity.this);
      }

      @Override
      public void dismiss() {
        View focused = getCurrentFocus();
        if (focused != null) {
          android.view.inputmethod.InputMethodManager imm =
              (android.view.inputmethod.InputMethodManager)
                  MainActivity.this.getSystemService(INPUT_METHOD_SERVICE);
          if (imm != null) imm.hideSoftInputFromWindow(focused.getWindowToken(), 0);
        }
        if (hostRef[0] != null && isShowing() && !hostRef[0].isDismissing()) {
          hostRef[0].dismissAnimated();
          return;
        }
        super.dismiss();
      }

      @Override
      public void cancel() {
        dismiss();
      }

      void finishDismissNow() {
        super.dismiss();
      }
    }
    ExitConfirmDialog dialog = new ExitConfirmDialog();
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
    Haptics.install(dialog.getWindow());
    dialog.setCanceledOnTouchOutside(true);

    LinearLayout card = vertical();
    AppStyle.surface(card, AppStyle.SURFACE, UiPolishPolicy.PLAY_SHEET_R_DP, true);
    card.setClipToOutline(true);
    card.setPadding(dp(20), dp(22), dp(20), dp(16));
    boolean inLibrary = findFrame(editorBaselineId) != null;
    TextView title =
        text(inLibrary ? "保留这次编辑？" : "要放弃当前修改吗？", AppStyle.TYPE_HEADING, AppStyle.INK);
    AppStyle.setTypeface(title, AppStyle.FONT_BOLD);
    title.setAccessibilityHeading(true);
    card.addView(title, new LinearLayout.LayoutParams(-1, -2));

    if (inLibrary) {
      TextView sub = text("保存后可在观片台与最近照片中直接使用本次效果", AppStyle.TYPE_MICRO, AppStyle.MUTED);
      sub.setGravity(Gravity.START);
      LinearLayout.LayoutParams subP = new LinearLayout.LayoutParams(-1, -2);
      subP.topMargin = dp(6);
      card.addView(sub, subP);

      TextView save = dialogAction("保存并返回", AppStyle.ON_PRIMARY, () -> {
        dialog.dismiss();
        showHome(true);
      });
      AppStyle.pillAction(save, AppStyle.ON_PRIMARY, AppStyle.PRIMARY);
      AppStyle.setTypeface(save, AppStyle.FONT_BOLD);
      LinearLayout.LayoutParams saveP = new LinearLayout.LayoutParams(-1, dp(AppStyle.TOUCH_PRIMARY));
      saveP.topMargin = dp(16);
      card.addView(save, saveP);
    }

    AdaptiveActionRow actions = new AdaptiveActionRow(this, true, 12, true);
    actions.setPadding(0, dp(inLibrary ? 10 : 18), 0, 0);
    TextView cancel = dialogAction("取消", AppStyle.INK, dialog::dismiss);
    TextView discard =
        dialogAction(
            "放弃修改",
            AppStyle.DANGER,
            () -> {
              dialog.dismiss();
              discardEditorSession();
            });
    GradientDrawable discardBg = AppStyle.shape(this, AppStyle.CONTROL, AppStyle.R_BUTTON, false);
    discardBg.setStroke(Math.max(1, dp(.85f)), AppStyle.ACCENT_BORDER);
    discard.setBackground(
        new android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(AppStyle.RIPPLE),
            discardBg,
            AppStyle.shape(this, Color.WHITE, AppStyle.R_BUTTON, false)));
    actions.addAction(cancel, cancel, 84);
    actions.addAction(discard, discard, 84);
    card.addView(actions, new LinearLayout.LayoutParams(-1, -2));

    FloatingSheetHost sheetHost =
        FloatingSheetHost.wrap(dialog, card, true, dialog::finishDismissNow);
    hostRef[0] = sheetHost;
    dialog.setContentView(sheetHost);
    Runnable resizeExitDialog =
        () -> {
          if (!dialog.isShowing()) return;
          int maxDp = FoldableLayout.exitConfirmMaxDp(FoldableUi.windowWidthDp(this));
          sheetHost.applyDefaultSize(this, maxDp);
        };
    View hostDecor = getWindow().getDecorView();
    View.OnLayoutChangeListener exitResize =
        (v, l, t, r, b, ol, ot, or, ob) -> {
          if (dialog.isShowing() && (r - l != or - ol || b - t != ob - ot)) resizeExitDialog.run();
        };
    dialog.setOnDismissListener(
        d -> {
          sheetHost.cancelAnimations();
          hostDecor.removeOnLayoutChangeListener(exitResize);
          if (editorExitDialog == dialog) editorExitDialog = null;
        });
    editorExitDialog = dialog;
    dialog.show();
    sheetHost.configureWindow(dialog.getWindow());
    resizeExitDialog.run();
    sheetHost.animateEnter();
    hostDecor.addOnLayoutChangeListener(exitResize);
  }

  private void discardEditorSession() {
    String baseline = editorBaselineParams;
    Frame frame = findFrame(editorBaselineId);
    try {
      settings = new JSONObject(baseline == null ? "{}" : baseline);
    } catch (JSONException ignored) {
      settings = new JSONObject();
    }
    if (editorBaselineEdited) defaults();
    if (frame != null) {
      frame.params = settings.toString();
      frame.edited = editorBaselineEdited;
    }
    filmCategory = categoryForStockId(settings.optString("film_stock"));
    committed = settings.toString();
    prefs.edit().putString("settings", committed).apply();
    undoStack.clear();
    redoStack.clear();
    editorPhotoId = "";
    editorNeedsSync = true;
    if (pending != null) {
      main.removeCallbacks(pending);
      pending = null;
    }
    ++revision;
    mainPreviewRevision = -1;
    previewWorkTicket = -1;
    if (photo != null) photo.images(source, null);
    if (storedHomeLook == developed) {
      storedHomeLook = null;
      storedHomeLookId = null;
    }
    Bitmaps.release(developed);
    developed = null;
    compared = null;
    clearCompareCache();
    developedPhotoId = null;
    developedRecipe = null;
    setPreviewAnalysis(null);
    scheduleLibraryWrite();
    showHome();
  }

  private void showEditor() {
    showEditor(false);
  }

  private void showEditor(boolean animateEnter) {
    ++homeExportGeneration;
    closeAbout();
    boolean fromHome =
        animateEnter && homeScreen != null && homeScreen.getVisibility() == View.VISIBLE;
    cancelScreenTransitions();
    homeThumbPaused = true;
    homeScreen.setVisibility(View.GONE);
    editorScreen.setVisibility(View.VISIBLE);
    hasShownEditor = true;
    syncHistogramVisibility();
    refreshEditorStrip(true);
    homeImages.loadVisible();
    if (fromHome) animateEnterEditor();
    main.postDelayed(this::warmGalleryThumbs, 900);
  }

  private void cancelScreenTransitions() {
    holdCompareChromeHidden = false;
    View[] views = {homeScreen, homeNav, editorScreen, header, editorMetaRow, photoStage, toolsColumn};
    for (View v : views) {
      if (v == null) continue;
      v.animate().cancel();
      v.setAlpha(1f);
      v.setScaleX(1f);
      v.setScaleY(1f);
      v.setTranslationY(0f);
    }
  }

  private void animateEnterEditor() {
    if (!AppMotion.enabled() || editorScreen == null || !editorScreen.isAttachedToWindow()) return;
    if (photoStage != null) {
      photoStage.setAlpha(0f);
      photoStage.setScaleX(0.96f);
      photoStage.setScaleY(0.96f);
      photoStage
          .animate()
          .alpha(1f)
          .scaleX(1f)
          .scaleY(1f)
          .setDuration(AppMotion.SCREEN_ENTER_MS)
          .setInterpolator(AppMotion.PRECISION_OUT)
          .start();
    }
    if (header != null) {
      header.setAlpha(0f);
      header.setTranslationY(-dp(8));
      header
          .animate()
          .alpha(1f)
          .translationY(0f)
          .setDuration(180L)
          .setInterpolator(AppMotion.PRECISION_OUT)
          .start();
    }
    if (editorMetaRow != null) {
      editorMetaRow.setAlpha(0f);
      editorMetaRow
          .animate()
          .alpha(1f)
          .setDuration(180L)
          .setInterpolator(AppMotion.PRECISION_OUT)
          .start();
    }
    if (toolsColumn != null) {
      toolsColumn.setAlpha(0f);
      toolsColumn.setTranslationY(dp(20));
      toolsColumn
          .animate()
          .alpha(1f)
          .translationY(0f)
          .setDuration(AppMotion.SCREEN_ENTER_MS)
          .setInterpolator(AppMotion.PRECISION_OUT)
          .start();
    }
  }

  private void animateReturnToHome() {
    if (!AppMotion.enabled() || homeScreen == null || !homeScreen.isAttachedToWindow()) return;
    homeScreen.setAlpha(0.65f);
    homeScreen.setScaleX(1.018f);
    homeScreen.setScaleY(1.018f);
    homeScreen
        .animate()
        .alpha(1f)
        .scaleX(1f)
        .scaleY(1f)
        .setDuration(AppMotion.SCREEN_EXIT_MS)
        .setInterpolator(AppMotion.PRECISION_OUT)
        .start();
    if (homeNav != null && homeNav.getVisibility() == View.VISIBLE) {
      homeNav.setTranslationY(dp(12));
      homeNav
          .animate()
          .translationY(0f)
          .setDuration(AppMotion.SCREEN_EXIT_MS)
          .setInterpolator(AppMotion.PRECISION_OUT)
          .start();
    }
  }

  private void updateComparison() {
    photo.compare(comparing);
    if (compareButton == null) return;
    compareButton.setSelected(comparing);
    compareButton.setContentDescription(comparing ? "结束对比" : "对比原图");
  }

  private boolean isCurrentTool(int tool) {
    return selectedTab == tool || (tool == 0 && selectedTab == 1);
  }

  private boolean isAdjustTool() {
    return selectedTab == 2;
  }

  private void toggleHistogram() {
    if (exporting || activeImport != null) return;
    histogramOpen = !histogramOpen;
    prefs.edit().putBoolean(HISTOGRAM_OPEN_PREF, histogramOpen).apply();
    if (histogramOpen && panelCollapsed) {
      togglePanelVisibility();
      return;
    }
    syncHistogramVisibility(true);
  }

  private void syncHistogramVisibility() {
    syncHistogramVisibility(false);
  }

  private void syncHistogramVisibility(boolean animateToggle) {
    if (histogramPanel == null) return;
    boolean visible = histogramOpen;
    histogramVisible = visible && editorScreen.getVisibility() == View.VISIBLE;
    if (histogramButton != null) {
      histogramButton.setVisibility(View.VISIBLE);
      histogramButton.setSelected(histogramOpen);
      histogramButton.setContentDescription(histogramOpen ? "收起直方图" : "直方图");
    }
    if (animateToggle) {
      histogramPanel.setExpandedAnimated(visible, null);
    } else {
      histogramPanel.setExpandedImmediate(visible);
    }
    requestHistogramAnalysis();
  }

  private void positionHistogram() {
    // 悬浮微窗固定在 photoStage 右上角，与面板/直方图开关都不产生纵向占位。
  }

  private void requestHistogramAnalysis() {
    if (!histogramVisible || !ready || renderer == null
        || exporting || activeImport != null || destroyed
        || source == null || developed == null
        || previewAnalysis != null || mainPreviewPending() || histogramPendingRevision == revision
        || !activeId.equals(developedPhotoId) || !settings.toString().equals(developedRecipe)) return;
    int ticket = revision;
    histogramPendingRevision = ticket;
    Bitmap input = source;
    File original = sourceFile;
    boolean raw = sourceRaw;
    String params = params();
    String edits = editParams(settings, sourceMetadata, true);
    worker.execute(() -> {
      PreviewAnalysis result = null;
      boolean hidden = !histogramVisible;
      try {
        if (ticket == revision && !hidden && !destroyed) {
          ensureOpen(input, original, raw, params);
          result = renderer.analyzePreview(params, edits);
        }
      } catch (Exception error) {
        android.util.Log.w("SpektraLensAndroid", "Histogram analysis unavailable", error);
      }
      PreviewAnalysis analysis = result;
      main.post(() -> {
        if (histogramPendingRevision == ticket) histogramPendingRevision = -1;
        if (ticket != revision || destroyed || previewAnalysis != null) return;
        if (analysis != null) setPreviewAnalysis(analysis);
        else if (hidden) requestHistogramAnalysis();
      });
    });
  }

  private void setPreviewAnalysis(PreviewAnalysis next) {
    if (histogramPanel != null) histogramPanel.setFrame(next);
    previewAnalysis = next;
  }

  private void finishPendingSliderTaps() {
    for (SeekBar bar : sliders.values())
      if (bar instanceof AdjustmentSeekBar) ((AdjustmentSeekBar) bar).finishPendingTap();
  }

  private boolean touchIsInside(View view, MotionEvent event) {
    Rect bounds = new Rect();
    return view.getGlobalVisibleRect(bounds)
        && bounds.contains(Math.round(event.getRawX()), Math.round(event.getRawY()));
  }

  @Override
  public boolean dispatchTouchEvent(MotionEvent event) {
    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
      if (photo != null && !touchIsInside(photo, event)) photo.cancelPendingSingleTap();
      // 点击另一个控件已不可能组成同一滑块的双击。先提交上一条单击，再执行切页、撤销、
      // 导出或换照片，避免延迟确认把旧值写进下一次操作。
      for (SeekBar bar : sliders.values())
        if (bar instanceof AdjustmentSeekBar)
          ((AdjustmentSeekBar) bar).finishPendingTapOutside(event.getRawX(), event.getRawY());
      if (cropPage != null) cropPage.finishPendingTapOutside(event.getRawX(), event.getRawY());
    }
    return super.dispatchTouchEvent(event);
  }

  private void selectEditorTool(int tool) {
    if (exporting || activeImport != null) return;
    cancelScreenTransitions();
    photo.cancelPendingSingleTap();
    finishPendingSliderTaps();
    if (tool == 3) {
      setWbEyedropperActive(false);
      openCropPage();
      return;
    }
    if (isCurrentTool(tool)) {
      togglePanelVisibility();
    } else {
      setWbEyedropperActive(false);
      panelCollapsed = false;
      selectedTab = tool;
      buildPanel(true);
      animatePanel();
      animateSelectedTool();
    }
  }

  private void togglePanelFromPreview() {
    if (exporting || activeImport != null
        || editorScreen == null || editorScreen.getVisibility() != View.VISIBLE) return;
    if (selectedTab == 4 && halfFrame() && !choosingHalfFrame
        && photo.tappedHalfFrameSlot(settings.optBoolean("half_frame_swap"))) {
      File second = halfFrameFile(settings);
      if (second == null || !second.isFile()) {
        chooseHalfFrame();
        return;
      }
    }
    finishPendingSliderTaps();
    togglePanelVisibility();
  }

  /** Flips only presentation state; selectedTab retains the last tool and secondary tab. */
  private void togglePanelVisibility() {
    setHoldCompareChromeHidden(false);
    cancelScreenTransitions();
    panelCollapsed = !panelCollapsed;
    if (panelCollapsed && wbEyedropperActive) setWbEyedropperActive(false);
    if (!panelCollapsed) {
      positionHistogram();
      syncHistogramVisibility();
    } else {
      // Keep the histogram visible during the collapse animation; updateEditorLayout() hides it
      // once the panel is closed, while immediately stopping background histogram stats.
      histogramVisible = false;
    }
    // 不重建参数内容：保留面板滚动位置、二级页签、画廊 View 和已完成的缩略图。
    buildToolNavigation();
    animatePanel();
    if (!panelCollapsed) animateSelectedTool();
  }

  /**
   * 长按原图：编辑态只在画面里叠原图，绝不隐藏顶栏/工具；只有单击进大图（面板收起）才收周边。
   */
  private void setHoldCompareChromeHidden(boolean hidden) {
    if (hidden && !panelCollapsed) return;
    if (holdCompareChromeHidden == hidden) return;
    holdCompareChromeHidden = hidden;
    long duration = AppMotion.PHOTO_COMPARE_MS;
    if (header != null) {
      header
          .animate()
          .alpha(hidden ? 0f : 1f)
          .translationY(hidden ? -dp(8) : 0f)
          .setDuration(duration)
          .setInterpolator(AppMotion.PRECISION_OUT)
          .start();
    }
    if (toolsColumn != null) {
      toolsColumn
          .animate()
          .alpha(hidden ? 0f : 1f)
          .translationY(hidden ? dp(12) : 0f)
          .setDuration(duration)
          .setInterpolator(AppMotion.PRECISION_OUT)
          .start();
    }
    if (editorStrip != null && editorStrip.getVisibility() == View.VISIBLE) {
      editorStrip.animate().alpha(hidden ? 0f : 1f).setDuration(duration).start();
    }
    if (histogramPanel != null && histogramPanel.getVisibility() == View.VISIBLE) {
      histogramPanel.animate().alpha(hidden ? 0f : 1f).setDuration(duration).start();
    }
  }

  private void buildToolNavigation() {
    finishToolAnimations();
    String[] labels = {"胶片", "调整", "边框", "质感", "裁切"};
    int[] tools = {0, 2, 4, 5, 3};
    int currentIdx = 0;
    for (int i = 0; i < tools.length; i++) {
      if (isCurrentTool(tools[i])) {
        currentIdx = i;
        break;
      }
    }
    boolean showSelected = !panelCollapsed;
    if (tabRow.getTabCount() != labels.length) {
      controls.removeIf(v -> descendant(v, tabRow));
      tabRow.setItemIcons(
          new int[] {
            R.drawable.ic_ui_tool_film,
            R.drawable.ic_ui_tool_adjust,
            R.drawable.ic_ui_tool_border,
            R.drawable.ic_ui_tool_texture,
            R.drawable.ic_editor_crop
          });
      tabRow.setItems(labels, currentIdx, idx -> selectEditorTool(tools[idx]));
      for (int i = 0; i < tabRow.getTabCount(); i++) {
        TextView tv = tabRow.getTabView(i);
        controls.add(tv);
        if (tools[i] == 3) tv.setTag("editor.crop");
      }
    }
    boolean animate = editorScreen != null && editorScreen.isShown();
    tabRow.setIndicatorVisible(showSelected, animate);
    tabRow.select(currentIdx, animate);
    int[] modDots = new int[labels.length];
    modDots[4] = hasGeometryEdits() ? GOLD : 0;
    tabRow.setItemBadgeDots(modDots);
    for (int i = 0; i < labels.length; i++) {
      if (tools[i] == 3) {
        tabRow.setItemContentDescription(i, hasGeometryEdits() ? "裁切（已应用）" : "裁切");
        continue;
      }
      boolean current = isCurrentTool(tools[i]);
      tabRow.setItemContentDescription(
          i, labels[i] + (current && !panelCollapsed ? "，收起参数面板" : "，展开参数面板"));
    }
  }

  private ImageView favoriteBadgeView() {
    ImageView badge = new ImageView(this);
    badge.setImageResource(R.drawable.ic_ui_film_favorite_remove);
    badge.setImageTintList(ColorStateList.valueOf(GOLD));
    badge.setScaleType(ImageView.ScaleType.FIT_CENTER);
    badge.setClickable(false);
    badge.setFocusable(false);
    badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    return badge;
  }

  private void openFavoriteMenu(String stockId, FrameLayout frame) {
    if (stockId == null || frame == null) return;
    if (stockId.equals(favoriteMenuId) && favoriteMenuOverlay != null) return;
    clearFavoriteMenu();
    boolean saved = isFavoriteFilm(stockId);
    FrameLayout overlay = new FrameLayout(this);
    overlay.setBackground(AppStyle.shape(this, 0x73000000, AppStyle.R_MEDIUM, false));
    overlay.setClickable(true);
    overlay.setFocusable(true);
    ImageButton star = new ImageButton(this);
    star.setImageResource(
        saved ? R.drawable.ic_ui_film_favorite_remove : R.drawable.ic_ui_film_favorite_add);
    star.setImageTintList(ColorStateList.valueOf(saved ? GOLD : Color.WHITE));
    star.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
    star.setPadding(dp(10), dp(10), dp(10), dp(10));
    star.setBackgroundColor(Color.TRANSPARENT);
    star.setContentDescription(saved ? "取消收藏" : "收藏");
    overlay.addView(
        star, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));
    star.setOnClickListener(
        v -> {
          boolean now = !isFavoriteFilm(stockId);
          toggleFavoriteFilm(stockId);
          clearFavoriteMenu();
          if (filmCategory.equals("收藏")) {
            pendingFilmScrollX = filmScrollRef == null ? 0 : filmScrollRef.getScrollX();
            buildPanel();
          } else {
            setFilmBadge(stockId, now);
          }
        });
    overlay.setOnClickListener(v -> clearFavoriteMenu());
    frame.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
    favoriteMenuOverlay = overlay;
    favoriteMenuId = stockId;
  }

  private void setFilmBadge(String stockId, boolean favorite) {
    FrameLayout frame = filmFrames.get(stockId);
    if (frame == null) return;
    ImageView badge = filmBadges.get(stockId);
    if (favorite && badge == null) {
      badge = favoriteBadgeView();
      int margin = dp(5f);
      int badgeSz = dp(14);
      FrameLayout.LayoutParams params =
          new FrameLayout.LayoutParams(badgeSz, badgeSz, Gravity.TOP | Gravity.START);
      params.topMargin = margin;
      params.leftMargin = margin;
      frame.addView(badge, params);
      filmBadges.put(stockId, badge);
    } else if (!favorite && badge != null) {
      frame.removeView(badge);
      filmBadges.remove(stockId);
    }
  }

  private void setFilmSelectionRing(FrameLayout frame, boolean selected) {
    frame.setBackground(AppStyle.playSpecimenMat(this, selected));
    frame.setForeground(null);
  }

  private void styleFilmThumbContainer(
      FrameLayout frame, ImageView thumb, Stock stock, boolean selected) {
    int pad = dp(UiPolishPolicy.PLAY_FILM_TILE_INSET_DP);
    frame.setPadding(pad, pad, pad, pad);
    setFilmSelectionRing(frame, selected);
    thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
    thumb.setTag(stock.id);
    float innerR = UiPolishPolicy.PLAY_FILM_TILE_INNER_R_DP;
    thumb.setBackground(box(AppStyle.CONTROL, innerR));
    thumb.setClipToOutline(true);
    GradientDrawable rim = box(Color.TRANSPARENT, innerR);
    rim.setStroke(Math.max(1, dp(.5f)), AppStyle.isLight() ? 0x14111113 : 0x20ffffff);
    thumb.setForeground(rim);
    Bitmap cachedThumb =
        FilmStockPolicy.isNone(stock.id) ? originalFilmThumb() : filmThumbs.get(stock.id);
    if (cachedThumb != null && !cachedThumb.isRecycled()) {
      thumb.setImageBitmap(cachedThumb);
    }
    frame.addView(thumb, new FrameLayout.LayoutParams(-1, -1));
  }

  private void styleFilmTileLabel(TextView name, boolean selected) {
    name.setTextSize(UiPolishPolicy.PLAY_FILM_CODE_SP);
    name.setTextColor(selected ? GOLD : (AppStyle.isLight() ? 0xff4c4c55 : 0xffaeaeb8));
    AppStyle.setNumericTypeface(name, selected ? AppStyle.FONT_SEMIBOLD : AppStyle.FONT_MEDIUM);
    name.setSingleLine(true);
    name.setEllipsize(android.text.TextUtils.TruncateAt.END);
    name.setGravity(Gravity.CENTER);
  }

  private void buildPanel() {
    buildPanel(false);
  }

  private void buildPanel(boolean preserveTransition) {
    buildPanel(preserveTransition, false);
  }

  private void buildPanel(boolean preserveTransition, boolean preserveCollapsed) {
    if (panel == null) return;
    if (selectedTab == 3) selectedTab = 0;
    String sessionKey = sourceFile == null ? "internal" : sourceFile.getAbsolutePath();
    boolean samePhoto = sessionKey.equals(filmSessionKey);
    int restoreScrollY =
        samePhoto
                && panelScroll != null
                && selectedTab == lastBuiltPanelTab
                && (selectedTab != 2 || gradeSection.equals(lastBuiltGradeSection))
            ? panelScroll.getScrollY()
            : 0;
    lastBuiltPanelTab = selectedTab;
    lastBuiltGradeSection = gradeSection;
    if (!samePhoto) {
      filmSessionKey = sessionKey;
      if (!preserveCollapsed) panelCollapsed = false;
      preserveTransition = false;
      categoryScrollX.clear();
      filmCategory = "全部";
      pendingFilmScrollX = -1;
      frameStyleScrollX = 0;
      ++halfFrameTicket;
      choosingHalfFrame = false;
    }
    controls.removeIf(v -> descendant(v, panel));
    clearFavoriteMenu();
    lightLeakShuffle = null;
    panel.removeAllViews();
    filmScrollRef = null;
    filmGridRef = null;
    filmGridScrollRef = null;
    thumbTargets.clear();
    edgeSlots.clear();
    frameCurrentStyleView = null;
    frameWidthSection = null;
    frameNumberSection = null;
    frameCaptionSection = null;
    gradeColorResetBtn = null;
    gradeSharpenResetBtn = null;
    vignetteRangeBox = null;
    sharpenDetailBox = null;
    thumbViewsRef = new ArrayList<>();
    thumbStocksRef = new ArrayList<>();
    sliders.clear();
    values.clear();
    sliderBadges.clear();
    if (selectedTab == 1) {
      SeasonalFilmPack.Entry seasonalPaperCheck =
          SeasonalFilmPack.findById(resolvedFilmStock(settings));
      if (noFilm() || (seasonalPaperCheck == null && positiveFilm())) {
        selectedTab = 0;
        prevFilmModeIndex = -1;
      }
    }
    buildToolNavigation();
    ScrollView scroll = new ScrollView(this);
    panelScroll = scroll;
    scroll.setFillViewport(true);
    AppStyle.hideScrollBars(scroll);
    FrameLayout body = new FrameLayout(this);
    body.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
    panelFade = new View(this);
    panelFade.setBackground(AppStyle.easedScrim(AppStyle.BG, false));
    panelFade.setClickable(false);
    panelFade.setFocusable(false);
    panelFade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    panelFade.setAlpha(0f);
    body.addView(panelFade, new FrameLayout.LayoutParams(-1, dp(14), Gravity.BOTTOM));
    panelTopFade = new View(this);
    panelTopFade.setBackground(AppStyle.easedScrim(AppStyle.BG, true));
    panelTopFade.setClickable(false);
    panelTopFade.setFocusable(false);
    panelTopFade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    panelTopFade.setAlpha(0f);
    body.addView(panelTopFade, new FrameLayout.LayoutParams(-1, dp(12), Gravity.TOP));
    scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> updatePanelFade());
    panelBody = body;
    panel.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
    editor = vertical();
    editor.setClipChildren(false);
    if (wideEditor() && !panelCollapsed) {
      editor.setPadding(dp(16), dp(14), dp(16), dp(12));
    } else {
      editor.setPadding(dp(14), dp(10), dp(14), dp(8));
    }
    editor.setClipToPadding(false);
    editor.addOnLayoutChangeListener(
        (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
            panel.post(this::updatePanelFade));
    scroll.addView(editor);
    positionHistogram();
    syncHistogramVisibility();
    if (!preserveTransition) updateEditorLayout();
    boolean wideFilmHeader = wideEditor() && !panelCollapsed;
    if (selectedTab == 1) {
      LinearLayout paperHdr = horizontal();
      paperHdr.setGravity(Gravity.CENTER_VERTICAL);
      TextView backFilm = buildPlayCeramicActionPill("‹ 胶片", false);
      backFilm.setOnClickListener(
          v -> {
            prevFilmModeIndex = 1;
            selectedTab = 0;
            buildPanel(true);
            animatePanel();
          });
      controls.add(backFilm);
      add(paperHdr, backFilm, -2, wideFilmHeader ? 32 : 30);
      TextView paperHeading =
          text("相纸与印相", wideFilmHeader ? AppStyle.TYPE_BODY : AppStyle.TYPE_LABEL, INK);
      AppStyle.setTypeface(paperHeading, AppStyle.FONT_BOLD);
      LinearLayout.LayoutParams paperHeadingLp = new LinearLayout.LayoutParams(0, -2, 1);
      paperHeadingLp.leftMargin = dp(10);
      paperHdr.addView(paperHeading, paperHeadingLp);
      add(editor, paperHdr, -1, wideFilmHeader ? 36 : 32);
      gap(editor, wideFilmHeader ? 14 : 10);
    }
    if (selectedTab == 0) {
      HorizontalScrollView categoryScroll = new HorizontalScrollView(this);
      categoryScroll.setTag("editor.film.categories");
      AppStyle.hideScrollBars(categoryScroll);
      categoryScroll.setClipChildren(true);
      categoryScroll.setClipToPadding(true);
      List<String> tabs = new ArrayList<>(Arrays.asList(SeasonalFilmPack.categories()));
      tabs.add(2, "预设");
      String[] categories = tabs.toArray(new String[0]);
      filmCategory = SeasonalFilmPack.sanitizeCategory(filmCategory);
      int selectedCatIndex = 0;
      for (int i = 0; i < categories.length; i++) {
        if (categories[i].equals(filmCategory)) {
          selectedCatIndex = i;
          break;
        }
      }
      final int currentCatIndex = selectedCatIndex;
      SlidingTabBar categoryRow = new SlidingTabBar(this, SlidingTabBar.Variant.SCROLL_PILLS);
      categoryRow.setIconOnlyItem(
          1,
          R.drawable.ic_ui_film_favorite_add,
          R.drawable.ic_ui_film_favorite_remove,
          15,
          "editor.film.cat.fav",
          "收藏");
      categoryRow.setItems(
          categories,
          currentCatIndex,
          idx -> {
            String category = categories[idx];
            if (category.equals(filmCategory)) return;
            clearFavoriteMenu();
            prevFilmCategoryIndex = currentCatIndex;
            filmCategory = category;
            pendingFilmScrollX =
                categoryScrollX.containsKey(category) ? categoryScrollX.get(category) : -1;
            buildPanel();
          });
      if (prevFilmCategoryIndex >= 0 && prevFilmCategoryIndex != currentCatIndex) {
        categoryRow.animateFrom(prevFilmCategoryIndex, currentCatIndex);
        prevFilmCategoryIndex = -1;
      } else {
        prevFilmCategoryIndex = -1;
      }
      categoryScroll.addView(categoryRow, new FrameLayout.LayoutParams(-2, -2));
      categoryScroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> filmCategoryBarScrollX = x);
      SeasonalFilmPack.Entry seasonalPaperEntry =
          SeasonalFilmPack.findById(resolvedFilmStock(settings));
      boolean showPaperEntry = !noFilm() && (seasonalPaperEntry != null || !positiveFilm());
      if (wideFilmHeader) {
        LinearLayout filmHdr = horizontal();
        filmHdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView filmTitle = text("胶片型号", AppStyle.TYPE_BODY, INK);
        AppStyle.setTypeface(filmTitle, AppStyle.FONT_BOLD);
        filmHdr.addView(filmTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        if (showPaperEntry) {
          TextView paperBtn = buildPlayCeramicActionPill("相纸印相 ›", false);
          paperBtn.setOnClickListener(
              v -> {
                prevFilmModeIndex = 0;
                selectedTab = 1;
                buildPanel(true);
                animatePanel();
              });
          controls.add(paperBtn);
          filmHdr.addView(paperBtn, new LinearLayout.LayoutParams(-2, dp(32)));
        }
        add(editor, filmHdr, -1, 34);
        gap(editor, 12);
        add(editor, categoryScroll, -1, 36);
      } else {
        FrameLayout catWrap = new FrameLayout(this);
        catWrap.setClipChildren(true);
        catWrap.setClipToPadding(true);
        catWrap.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        catWrap.setClipToOutline(true);
        categoryScroll.setPadding(0, 0, dp(14), 0);
        categoryScroll.setClipToPadding(false);
        catWrap.addView(categoryScroll, new FrameLayout.LayoutParams(-1, -1));
        View catFade = new View(this);
        catFade.setBackground(
            new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {Color.TRANSPARENT, AppStyle.BG}));
        catFade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        catWrap.addView(catFade, new FrameLayout.LayoutParams(dp(18), -1, Gravity.END));

        LinearLayout catAndPaper = horizontal();
        catAndPaper.setGravity(Gravity.CENTER_VERTICAL);
        catAndPaper.setClipChildren(true);
        catAndPaper.setClipToPadding(true);
        catAndPaper.addView(catWrap, new LinearLayout.LayoutParams(0, dp(36), 1f));
        if (showPaperEntry) {
          TextView paperBtn = buildPlayCeramicActionPill("相纸印相 ›", false);
          paperBtn.setOnClickListener(
              v -> {
                prevFilmModeIndex = 0;
                selectedTab = 1;
                buildPanel(true);
                animatePanel();
              });
          controls.add(paperBtn);
          LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(-2, dp(30));
          pLp.setMarginStart(dp(6));
          catAndPaper.addView(paperBtn, pLp);
        }
        add(editor, catAndPaper, -1, 38);
      }
      if (SeasonalFilmPack.CATEGORY.equals(filmCategory)
          && SeasonalFilmPack.isAvailableForPick()) {
        gap(editor, 6);
        TextView seasonalHint = text(SeasonalFilmPack.WINDOW_HINT, AppStyle.TYPE_MICRO, MUTED);
        seasonalHint.setTag("editor.film.seasonal_hint");
        add(editor, seasonalHint, -1, -2);
        gap(editor, 8);
      } else {
        gap(editor, wideFilmHeader ? 14 : 10);
      }
      final TextView keepSelectedChip = categoryRow.getTabView(currentCatIndex);
      categoryScroll.post(
          () -> {
            int viewport = categoryScroll.getWidth();
            int maxScroll = Math.max(0, categoryRow.getWidth() - viewport);
            int target = Math.max(0, Math.min(filmCategoryBarScrollX, maxScroll));
            if (keepSelectedChip != null && viewport > 0) {
              int margin = dp(6);
              if (keepSelectedChip.getLeft() < target + margin) {
                target = Math.max(0, keepSelectedChip.getLeft() - margin);
              } else if (keepSelectedChip.getRight() > target + viewport - margin) {
                target = Math.min(maxScroll, keepSelectedChip.getRight() - viewport + margin);
              }
            }
            filmCategoryBarScrollX = target;
            categoryScroll.scrollTo(target, 0);
          });

      boolean compactPlayPanel = !wideEditor();
      final int thumbSize = compactPlayPanel ? 68 : 88,
          thumbGap = compactPlayPanel ? 9 : 10,
          labelHeight = compactPlayPanel ? 18 : 22,
          nameTopMargin = compactPlayPanel ? 5 : 7;
      final int stride = thumbSize + thumbGap;
      final int cardHeight =
          thumbSize + nameTopMargin + labelHeight + (compactPlayPanel ? 2 : 4);
      syncThumbCache();
      thumbFailed.remove(settings.optString("film_stock"));
      thumbTargets.clear();
      filmBadges.clear();
      filmFrames.clear();
      final List<ImageView> thumbViews = new ArrayList<>();
      final List<String> thumbStocks = new ArrayList<>();
      List<Stock> visibleStocks = new ArrayList<>();
      if (filmCategory.equals("收藏")) {
        for (SeasonalFilmPack.Entry entry : SeasonalFilmPack.pickableEntries()) {
          if (isFavoriteFilm(entry.id)) visibleStocks.add(virtualSeasonalStock(entry));
        }
        for (String group : new String[] {"彩色负片", "电影胶片", "反转片", "黑白"})
          for (Stock stock : films)
            if (group.equals(category(stock)) && isFavoriteFilm(stock.id)) visibleStocks.add(stock);
      } else if (SeasonalFilmPack.CATEGORY.equals(filmCategory)) {
        for (SeasonalFilmPack.Entry entry : SeasonalFilmPack.pickableEntries()) {
          visibleStocks.add(virtualSeasonalStock(entry));
        }
      } else {
        if (filmCategory.equals("全部")) {
          visibleStocks.add(NO_FILM_STOCK);
          for (SeasonalFilmPack.Entry entry : SeasonalFilmPack.pickableEntries()) {
            visibleStocks.add(virtualSeasonalStock(entry));
          }
        }
        for (Stock stock : films)
          if (filmCategory.equals("全部") || filmCategory.equals(category(stock)))
            visibleStocks.add(stock);
      }
      if (!visibleStocks.isEmpty()) {
        List<String> hydrate = new ArrayList<>();
        String selectedStock = settings.optString("film_stock");
        for (Stock stock : visibleStocks)
          if (stock.id.equals(selectedStock)) {
            hydrate.add(stock.id);
            break;
          }
        for (Stock stock : visibleStocks) {
          if (hydrate.size() >= 8) break;
          if (!hydrate.contains(stock.id)) hydrate.add(stock.id);
        }
        hydrateFilmSamplesFromDisk(hydrate, 8);
      }
      if ("预设".equals(filmCategory)) {
        pendingFilmScrollX = -1;
        buildPresetGallery(thumbSize, thumbGap, labelHeight, nameTopMargin, cardHeight);
      } else if (filmCategory.equals("收藏") && visibleStocks.isEmpty()) {
        TextView empty = text("长按胶片可收藏", AppStyle.TYPE_BODY, MUTED);
        empty.setGravity(Gravity.CENTER);
        empty.setTag("film.favorite.empty");
        empty.setMinimumHeight(dp(Math.max(cardHeight, 120)));
        editor.addView(empty, new LinearLayout.LayoutParams(-1, 0, 1f));
        pendingFilmScrollX = -1;
        filmScrollRef = null;
        filmGridRef = null;
        thumbViewsRef = new ArrayList<>();
        thumbStocksRef = new ArrayList<>();
        thumbStridePx = 0;
        thumbSizePx = dp(thumbSize);
      } else if (wideEditor()
          && !panelCollapsed
          && FoldableLayout.editorFilmGridColumns(FoldableUi.windowWidthDp(this)) > 0) {
        int gridCols = FoldableLayout.editorFilmGridColumns(FoldableUi.windowWidthDp(this));
        int panelInnerDp =
            Math.max(240, FoldableLayout.editorPanelWidthDp(FoldableUi.windowWidthDp(this)) - 32);
        int cellGapDp = 10;
        int gridThumbDp = Math.max(72, (panelInnerDp - cellGapDp * (gridCols - 1)) / gridCols);
        LinearLayout grid = vertical();
        for (int rowStart = 0; rowStart < visibleStocks.size(); rowStart += gridCols) {
          LinearLayout row = horizontal();
          row.setGravity(Gravity.TOP);
          for (int c = 0; c < gridCols; c++) {
            int idx = rowStart + c;
            if (idx >= visibleStocks.size()) {
              LinearLayout.LayoutParams spacerLp = new LinearLayout.LayoutParams(0, 1, 1f);
              if (c > 0) spacerLp.leftMargin = dp(cellGapDp);
              row.addView(new View(this), spacerLp);
              continue;
            }
            Stock stock = visibleStocks.get(idx);
            boolean selected = stock.id.equals(settings.optString("film_stock"));
            LinearLayout card = vertical();
            card.setSelected(selected);
            card.setFocusable(true);
            card.setGravity(Gravity.CENTER_HORIZONTAL);

            SquareFrameLayout frame = new SquareFrameLayout(this);
            ImageView thumb = new ImageView(this);
            styleFilmThumbContainer(frame, thumb, stock, selected);
            card.addView(frame, new LinearLayout.LayoutParams(-1, -2));

            if (!FilmStockPolicy.isNone(stock.id)
                && isFavoriteFilm(stock.id)
                && !filmCategory.equals("收藏")) {
              ImageView badge = favoriteBadgeView();
              FrameLayout.LayoutParams badgeParams =
                  new FrameLayout.LayoutParams(dp(14), dp(14), Gravity.TOP | Gravity.START);
              badgeParams.topMargin = dp(5);
              badgeParams.leftMargin = dp(5);
              frame.addView(badge, badgeParams);
              filmBadges.put(stock.id, badge);
            }
            filmFrames.put(stock.id, frame);

            TextView name =
                text(filmCardLabel(stock), AppStyle.TYPE_MICRO, selected ? GOLD : MUTED);
            styleFilmTileLabel(name, selected);
            name.setPadding(dp(2), 0, dp(2), 0);
            LinearLayout.LayoutParams nameLayout = new LinearLayout.LayoutParams(-1, dp(20));
            nameLayout.topMargin = dp(6);
            card.addView(name, nameLayout);

            card.setContentDescription(
                "胶片 " + stock.name
                    + (selected ? "，已选" : "")
                    + (isFavoriteFilm(stock.id) ? "，已收藏" : ""));
            AppMotion.attachCardPress(card, 0.965f);
            if (selected && stock.id.equals(pulseFilmId)) {
              pulseFilmId = null;
              AppMotion.pulseCardSelected(frame);
            }
            card.setOnClickListener(
                v -> {
                  clearFavoriteMenu();
                  String keepCategory = filmCategory;
                  pulseFilmId = stock.id;
                  set("film_stock", stock.id);
                  filmCategory = keepCategory;
                  scheduleRender();
                  buildPanel();
                });
            if (!FilmStockPolicy.isNone(stock.id)) {
              card.setOnLongClickListener(
                  v -> {
                    Haptics.longPress(card);
                    openFavoriteMenu(stock.id, frame);
                    return true;
                  });
            }
            controls.add(card);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (c > 0) lp.leftMargin = dp(cellGapDp);
            row.addView(card, lp);
            thumbViews.add(thumb);
            thumbStocks.add(stock.id);
            thumbTargets.put(stock.id, thumb);
          }
          LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
          if (rowStart > 0) rowLp.topMargin = dp(12);
          grid.addView(row, rowLp);
        }
        add(editor, grid, -1, -2);
        filmScrollRef = null;
        filmGridRef = grid;
        filmGridScrollRef = findAncestorScrollView(grid);
        if (filmGridScrollRef != null) {
          filmGridScrollRef.setOnScrollChangeListener(
              (v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
                cancelGalleryLookahead();
                fillGridThumbs(thumbViews, thumbStocks);
              });
        }
        thumbViewsRef = thumbViews;
        thumbStocksRef = thumbStocks;
        thumbStridePx = dp(gridThumbDp + cellGapDp);
        thumbSizePx = dp(gridThumbDp);
        grid.post(() -> fillGridThumbs(thumbViews, thumbStocks));
      } else {
        HorizontalScrollView filmScroll = new HorizontalScrollView(this);
        AppStyle.hideScrollBars(filmScroll);
        filmScroll.setClipToPadding(false);
        filmCards = horizontal();
        filmCards.setPadding(0, 0, dp(12), 0);
        filmScroll.addView(filmCards);

        int position = 0;
        int selectedPos = -1;
        for (Stock stock : visibleStocks) {
          boolean selected = stock.id.equals(settings.optString("film_stock"));
          final int index = position++;
          if (selected) selectedPos = index;
          LinearLayout card = vertical();
          card.setSelected(selected);
          card.setFocusable(true);

          FrameLayout frame = new FrameLayout(this);
          ImageView thumb = new ImageView(this);
          styleFilmThumbContainer(frame, thumb, stock, selected);
          add(card, frame, thumbSize, thumbSize);

          if (!FilmStockPolicy.isNone(stock.id)
              && isFavoriteFilm(stock.id)
              && !filmCategory.equals("收藏")) {
            ImageView badge = favoriteBadgeView();
            FrameLayout.LayoutParams badgeParams =
                new FrameLayout.LayoutParams(dp(14), dp(14), Gravity.TOP | Gravity.START);
            badgeParams.topMargin = dp(5);
            badgeParams.leftMargin = dp(5);
            frame.addView(badge, badgeParams);
            filmBadges.put(stock.id, badge);
          }
          filmFrames.put(stock.id, frame);

          TextView name =
              text(filmCardLabel(stock), AppStyle.TYPE_MICRO, selected ? GOLD : MUTED);
          styleFilmTileLabel(name, selected);
          name.setPadding(dp(2), 0, dp(2), 0);
          LinearLayout.LayoutParams nameLayout = new LinearLayout.LayoutParams(-1, dp(labelHeight));
          nameLayout.topMargin = dp(nameTopMargin);
          card.addView(name, nameLayout);

          card.setContentDescription(
              "胶片 " + stock.name
                  + (selected ? "，已选" : "")
                  + (isFavoriteFilm(stock.id) ? "，已收藏" : ""));
          AppMotion.attachCardPress(card, 0.965f);
          if (selected && stock.id.equals(pulseFilmId)) {
            pulseFilmId = null;
            AppMotion.pulseCardSelected(frame);
          }
          card.setOnClickListener(
              v -> {
                clearFavoriteMenu();
                int base = filmScroll.getScrollX();
                int target = base;
                int total = filmCards.getChildCount();
                int first = 0, last = total - 1;
                for (int i = 0; i < total; i++) {
                  if (filmCards.getChildAt(i).getRight() > base + 1) {
                    first = i;
                    break;
                  }
                }
                int rightEdge = base + filmScroll.getWidth();
                for (int i = total - 1; i >= 0; i--) {
                  if (filmCards.getChildAt(i).getLeft() < rightEdge - 1) {
                    last = i;
                    break;
                  }
                }
                int step = dp(stride);
                if (index == first && index > 0) target = Math.max(0, base - step);
                else if (index == last && index < total - 1) target = base + step;

                String keepCategory = filmCategory;
                pulseFilmId = stock.id;
                set("film_stock", stock.id);
                filmCategory = keepCategory;
                categoryScrollX.put(keepCategory, target);
                pendingFilmScrollX = target;
                scheduleRender();
                buildPanel();
              });
          if (!FilmStockPolicy.isNone(stock.id)) {
            card.setOnLongClickListener(
                v -> {
                  Haptics.longPress(card);
                  openFavoriteMenu(stock.id, frame);
                  return true;
                });
          }
          controls.add(card);
          LinearLayout.LayoutParams lp =
              new LinearLayout.LayoutParams(dp(thumbSize), dp(cardHeight));
          lp.rightMargin = dp(thumbGap);
          filmCards.addView(card, lp);
          thumbViews.add(thumb);
          thumbStocks.add(stock.id);
          thumbTargets.put(stock.id, thumb);
        }
        add(editor, filmScroll, -1, cardHeight);
        final int activeFilmIndex = selectedPos;
        final boolean hasSavedScroll =
            pendingFilmScrollX >= 0 || categoryScrollX.containsKey(filmCategory);
        final int targetScroll =
            pendingFilmScrollX >= 0
                ? pendingFilmScrollX
                : Math.max(0, categoryScrollX.getOrDefault(filmCategory, 0));
        pendingFilmScrollX = -1;
        filmScroll
            .getViewTreeObserver()
            .addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                  public void onGlobalLayout() {
                    if (filmScroll.getWidth() > 0) {
                      int scrollX = targetScroll;
                      if (!hasSavedScroll && activeFilmIndex > 0) {
                        int itemCenter = activeFilmIndex * dp(stride) + dp(thumbSize) / 2;
                        scrollX = Math.max(0, itemCenter - filmScroll.getWidth() / 2);
                      }
                      filmScroll.scrollTo(scrollX, 0);
                      filmScroll.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                      fillVisibleThumbs(
                          filmScroll, thumbViews, thumbStocks, dp(stride), dp(thumbSize));
                    }
                  }
                });
        filmScroll.setOnScrollChangeListener(
            (v, x, y, ox, oy) -> {
              cancelGalleryLookahead();
              fillVisibleThumbs(filmScroll, thumbViews, thumbStocks, dp(stride), dp(thumbSize));
            });
        filmScrollRef = filmScroll;
        thumbViewsRef = thumbViews;
        thumbStocksRef = thumbStocks;
        thumbStridePx = dp(stride);
        thumbSizePx = dp(thumbSize);
      }

      boolean emptyFavorites = filmCategory.equals("收藏") && visibleStocks.isEmpty();
      boolean emptyPresets = "预设".equals(filmCategory) && userPresets.isEmpty();
      if (!noFilm() && !emptyFavorites && !emptyPresets) {
        LinearLayout filmSliderHost = editor;
        if (wideFilmHeader && editorHeightDp() >= 640) {
          LinearLayout filmFooter = vertical();
          filmFooter.setPadding(dp(16), dp(10), dp(16), dp(8));
          panel.addView(filmFooter, new LinearLayout.LayoutParams(-1, -2));
          filmSliderHost = filmFooter;
        } else {
          gap(editor, 8);
        }
        LinearLayout filmControls = vertical();
        slider(filmControls, "film_strength", "胶片强度", 0, 100, 1, " %");
        if (monochromeFilm()) blackWhiteFilterChoice(filmControls);
        slider(filmControls, "exposure_compensation_ev", "胶片曝光", -3, 3, .1, " EV");
        slider(filmControls, SceneLatitudePolicy.KEY_HIGHLIGHT, "高光宽容度", 0, 100, 1, " %");
        slider(filmControls, SceneLatitudePolicy.KEY_SHADOW, "暗部宽容度", 0, 100, 1, " %");
        add(filmSliderHost, filmControls, -1, -2);
      }
      if (restoreScrollY > 0) {
        scroll.post(() -> scroll.scrollTo(0, restoreScrollY));
      }

    } else if (selectedTab == 1) {
      if (noFilm()) {
        panelNote("未选择胶片", "当前为原图直出，相纸与印相滤色不参与处理。选择胶片后可切换相纸，或前往「调整」直接调色。");
        return;
      }
      SeasonalFilmPack.Entry seasonalPaper =
          SeasonalFilmPack.findById(resolvedFilmStock(settings));
      if (seasonalPaper == null && positiveFilm()) {
        panelNote("反转片直接扫描", "当前胶片经过显影后直接扫描，相纸和印相滤色不参与处理。可到「调整」调整扫描结果。");
        return;
      }
      LinearLayout heading = horizontal();
      heading.setGravity(Gravity.CENTER_VERTICAL);
      TextView title = text("印相材料", AppStyle.TYPE_BODY, INK);
      AppStyle.setTypeface(title, AppStyle.FONT_BOLD);
      heading.addView(title, new LinearLayout.LayoutParams(0, dp(34), 1));
      int paperCount = seasonalPaper != null ? 1 : availablePapers().size();
      TextView pick = buildPlayCeramicActionPill("全部 " + paperCount + " 款", false);
      pick.setOnClickListener(v -> chooseStock(v, false));
      if (paperCount > 1) add(heading, pick, -2, 30);
      add(editor, heading, -1, 34);
      gap(editor, 8);
      Stock stock = find(papers, settings.optString("print_stock"));
      LinearLayout material = horizontal();
      material.setPadding(dp(14), dp(10), dp(14), dp(10));
      material.setBackground(AppStyle.playOpticalPanelWell(this, UiPolishPolicy.PLAY_BORDER_TRAY_R_DP));
      LinearLayout names = vertical();
      paperTitle =
          text(
              seasonalPaper != null
                  ? SeasonalFilmPack.PAPER_TITLE
                  : (stock == null ? "" : shortName(stock.name)),
              AppStyle.TYPE_TITLE,
              INK);
      paperTitle.setSingleLine(true);
      paperTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
      add(names, paperTitle, -1, 30);
      paperSub =
          text(
              seasonalPaper != null
                  ? SeasonalFilmPack.PAPER_SUBTITLE
                  : (stock == null ? "" : maker(stock) + " · 光谱印相材料"),
              AppStyle.TYPE_MICRO,
              MUTED);
      paperSub.setSingleLine(true);
      paperSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
      add(names, paperSub, -1, 24);
      material.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
      if (paperCount > 1) {
        material.setOnClickListener(v -> chooseStock(v, false));
        AppMotion.attachCardPress(material, 0.975f);
        controls.add(material);
      }
      add(editor, material, -1, 78);
      gap(editor, 8);
      TextView linkedPaper =
          text(
              seasonalPaper != null
                  ? SeasonalFilmPack.PAPER_NOTE
                  : "相纸与已选择的胶片联动，默认无需选择",
              AppStyle.TYPE_MICRO,
              MUTED);
      linkedPaper.setMaxLines(2);
      add(editor, linkedPaper, -1, -2);
      gap(editor, 14);
      if (FilmStockPolicy.monochrome(settings.optString("film_stock"))) {
        paperGradeChoice();
        gap(editor, 14);
      }
      slider("print_brightness", "印相亮度", -2, 2, .05, " EV");
      if (!monochromeFilm()) {
        slider("m_filter_shift", "洋红滤色", -.25, .25, .01, "");
        slider("y_filter_shift", "黄色滤色", -.25, .25, .01, "");
      }
    } else if (selectedTab == 2) {
      buildGradePanel();
    } else if (selectedTab == 4) {
      buildFramePanel();
    } else {
      boolean wideRail = wideEditor() && !panelCollapsed;
      String[] textureSections = {"柔焦滤镜", "颗粒光晕", "暗房光学", "漏光", "测光画幅"};
      int textureIdx = 0;
      for (int i = 0; i < textureSections.length; i++) {
        if (textureSections[i].equals(textureSection)) textureIdx = i;
      }
      SlidingTabBar textureModules = new SlidingTabBar(this, SlidingTabBar.Variant.ACCENT_PILLS);
      textureModules.setItemWeights(new float[] {1.12f, 1.12f, 1.12f, 0.68f, 1.12f});
      textureModules.setAutoSizeRangeSp(9, 11);
      textureModules.setItems(
          textureSections,
          textureIdx,
          idx -> {
            if (textureSections[idx].equals(textureSection)) return;
            textureSection = textureSections[idx];
            buildPanel(true);
            animatePanel();
          });
      for (int i = 0; i < textureModules.getTabCount(); i++)
        controls.add(textureModules.getTabView(i));
      add(editor, textureModules, -1, 30);
      gap(editor, wideRail ? 16 : 12);

      if ("柔焦滤镜".equals(textureSection)) {
        buildSoftFilterSection(wideRail);
      } else if ("颗粒光晕".equals(textureSection)) {
        LinearLayout subs = horizontal();
        subs.setGravity(Gravity.CENTER_VERTICAL);
        String[] grainSubs = {"颗粒与光晕", "光晕进阶"};
        for (int i = 0; i < grainSubs.length; i++) {
          final String sub = grainSubs[i];
          TextView st =
              framelessSubTab(
                  sub,
                  sub.equals(textureGrainSub),
                  () -> {
                    if (sub.equals(textureGrainSub)) return;
                    textureGrainSub = sub;
                    buildPanel(true);
                    animatePanel();
                  });
          LinearLayout.LayoutParams slp =
              new LinearLayout.LayoutParams(wideRail ? 0 : -2, dp(32), wideRail ? 1f : 0f);
          if (i > 0) slp.leftMargin = dp(wideRail ? 0 : 18);
          subs.addView(st, slp);
        }
        add(editor, subs, -1, 32);
        gap(editor, wideRail ? 14 : 10);

        if (noFilm()) {
          buildFilmOnlyEmptyPrompt("选择胶片后可调整银盐颗粒与高光光晕");
        } else {
          LinearLayout grainBox = vertical();
          if ("光晕进阶".equals(textureGrainSub)) {
            if (FilmStockPolicy.cinestill800t(settings.optString("film_stock")))
              slider(grainBox, "halation_headroom_ev", "高光余量", 0, 8, .1, " EV");
            slider(grainBox, "halation_boost_ev", "光晕增强", 0, 8, .1, " EV");
            slider(grainBox, "halation_scatter_amount", "乳剂散射", 0, 1, .05, "");
            LinearLayout savedEd = editor;
            editor = grainBox;
            try {
              toggle("antihalation_removed", "移除防光晕层", false);
            } finally {
              editor = savedEd;
            }
            slider(grainBox, "dir_couplers_amount", "显影耦合", 0, 4, .1, " ×");
            slider(grainBox, "density_curve_gamma", "胶片反差", .2, 4, .05, " ×");
          } else {
            slider(grainBox, "grain_amount", "银盐颗粒", 0, 2, .05, " ×");
            slider(grainBox, "halation_amount", "高光光晕", 0, 4, .1, " ×");
          }
          add(editor, grainBox, -1, -2);
        }
      } else if ("暗房光学".equals(textureSection)) {
        LinearLayout subs = horizontal();
        subs.setGravity(Gravity.CENTER_VERTICAL);
        String[] opticSubs = {"胶片光学", "扫描与相纸"};
        for (int i = 0; i < opticSubs.length; i++) {
          final String sub = opticSubs[i];
          TextView st =
              framelessSubTab(
                  sub,
                  sub.equals(textureOpticsSub),
                  () -> {
                    if (sub.equals(textureOpticsSub)) return;
                    textureOpticsSub = sub;
                    buildPanel(true);
                    animatePanel();
                  });
          LinearLayout.LayoutParams slp =
              new LinearLayout.LayoutParams(wideRail ? 0 : -2, dp(32), wideRail ? 1f : 0f);
          if (i > 0) slp.leftMargin = dp(wideRail ? 0 : 18);
          subs.addView(st, slp);
        }
        add(editor, subs, -1, 32);
        gap(editor, wideRail ? 14 : 10);
        if (noFilm()) {
          buildFilmOnlyEmptyPrompt("选择胶片后可调整镜头柔化与暗房光学");
        } else {
          LinearLayout opticBox = vertical();
          if ("扫描与相纸".equals(textureOpticsSub)) {
            slider(opticBox, "scanner_lens_blur", "扫描柔化", 0, 5, .1, " px");
            if (!positiveFilm()) {
              slider(opticBox, "glare_amount", "相纸炫光", 0, 30, .5, " ×");
              slider(opticBox, "preflash_exposure", "相纸预闪", 0, .1, .002, "");
            }
          } else {
            slider(opticBox, "lens_blur_um", "镜头柔化", 0, 40, .5, " μm");
          }
          add(editor, opticBox, -1, -2);
        }
      } else if ("漏光".equals(textureSection)) {
        lightLeakControls();
        gap(editor, 6);
        TextView leakHint =
            text(
                "彩光与开卷按胶片型号自动匹配；固定光学漏光可直接换一个形态",
                AppStyle.TYPE_MICRO,
                MUTED);
        leakHint.setMaxLines(2);
        add(editor, leakHint, -1, -2);
      } else {
        // 测光：上游把「关闭」也当成一个档位（Custom），所以这里是一排意图而不是开关 + 下拉，
        // 免得开关关着、下面那行还亮着却不起作用。
        TextView meterLabel = text("测光", AppStyle.TYPE_LABEL, MUTED);
        meterLabel.setTag("editor.meter.label");
        add(editor, meterLabel, -1, 22);
        gap(editor, 8);
        LinearLayout meters = horizontal();
        meters.setTag("editor.meter.options");
        String[] meterNames = {"关闭", "均衡", "中央主体", "保护高光", "保护阴影"};
        String[] meterIds = {
          "custom", "balanced", "center", "protect_highlights", "protect_shadows"
        };
        String activeMeter = meterState();
        for (int i = 0; i < meterNames.length; i++) {
          boolean on = meterIds[i].equals(activeMeter);
          TextView chip = text(meterNames[i], AppStyle.TYPE_LABEL, on ? GOLD : MUTED);
          chip.setGravity(Gravity.CENTER);
          chip.setPadding(dp(4), 0, dp(4), 0);
          chip.setMinHeight(0);
          chip.setSingleLine(true);
          chip.setSelected(on);
          AppStyle.setTypeface(chip, on ? AppStyle.FONT_BOLD : AppStyle.FONT_MEDIUM);
          chip.setAutoSizeTextTypeUniformWithConfiguration(
              9, 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
          android.graphics.drawable.Drawable baseBg;
          if (on) {
            GradientDrawable activeBg = AppStyle.shape(this, AppStyle.ACCENT_SOFT, 10f, false);
            activeBg.setStroke(Math.max(1, dp(1f)), AppStyle.ACCENT_BORDER);
            baseBg = activeBg;
          } else {
            baseBg = AppStyle.playOpticalPanelWell(this, 10f);
          }
          chip.setBackground(
              new android.graphics.drawable.RippleDrawable(
                  ColorStateList.valueOf(AppStyle.RIPPLE),
                  baseBg,
                  AppStyle.shape(this, Color.WHITE, 10f, false)));
          final String meter = meterIds[i];
          chip.setOnClickListener(
              v -> {
                set("auto_exposure", !meter.equals("custom"));
                if (!meter.equals("custom")) set("auto_exposure_method", meter);
                scheduleRender();
                buildPanel();
              });
          controls.add(chip);
          LinearLayout.LayoutParams chipLayout = new LinearLayout.LayoutParams(0, dp(36), 1);
          if (i > 0) chipLayout.leftMargin = dp(5);
          meters.addView(chip, chipLayout);
        }
        add(editor, meters, -1, 36);
        gap(editor, wideRail ? 18 : 14);

        TextView formatLabel = text("胶片画幅", AppStyle.TYPE_LABEL, MUTED);
        add(editor, formatLabel, -1, 22);
        gap(editor, 8);
        LinearLayout formatRow = horizontal();
        formatRow.setTag("editor.format.options");
        String[] formatNames = {"135 · 36", "中画幅 · 60", "小画幅 · 18"};
        int[] formatMm = {36, 60, 18};
        int curMm = settings.optInt("film_format_mm", 36);
        for (int i = 0; i < formatNames.length; i++) {
          boolean on = formatMm[i] == curMm;
          TextView chip = text(formatNames[i], AppStyle.TYPE_LABEL, on ? GOLD : MUTED);
          chip.setGravity(Gravity.CENTER);
          chip.setMinHeight(0);
          chip.setPadding(dp(6), 0, dp(6), 0);
          chip.setSingleLine(true);
          chip.setSelected(on);
          AppStyle.setNumericTypeface(chip, on ? AppStyle.FONT_BOLD : AppStyle.FONT_MEDIUM);
          chip.setAutoSizeTextTypeUniformWithConfiguration(
              9, 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
          android.graphics.drawable.Drawable baseBg;
          if (on) {
            GradientDrawable activeBg = AppStyle.shape(this, AppStyle.ACCENT_SOFT, 10f, false);
            activeBg.setStroke(Math.max(1, dp(1f)), AppStyle.ACCENT_BORDER);
            baseBg = activeBg;
          } else {
            baseBg = AppStyle.playOpticalPanelWell(this, 10f);
          }
          chip.setBackground(
              new android.graphics.drawable.RippleDrawable(
                  ColorStateList.valueOf(AppStyle.RIPPLE),
                  baseBg,
                  AppStyle.shape(this, Color.WHITE, 10f, false)));
          final int mm = formatMm[i];
          chip.setOnClickListener(
              v -> {
                set("film_format_mm", mm);
                scheduleRender();
                buildPanel();
              });
          controls.add(chip);
          LinearLayout.LayoutParams chipLayout = new LinearLayout.LayoutParams(0, dp(36), 1);
          if (i > 0) chipLayout.leftMargin = dp(5);
          formatRow.addView(chip, chipLayout);
        }
        add(editor, formatRow, -1, 36);
        gap(editor, wideRail ? 18 : 14);
        rule(editor);
        gap(editor, 12);
        TextView reset = button("恢复默认显影参数", MUTED, AppStyle.CONTROL);
        stylePlayOpticalActionRow(reset);
        reset.setOnClickListener(
            v ->
                PlayAlerts.confirm(
                    this,
                    R.drawable.ic_ui_reset,
                    false,
                    "恢复默认显影？",
                    null,
                    "保留当前照片，将胶片、相纸与调整恢复为默认值。",
                    "可用撤销返回。",
                    "取消",
                    "恢复",
                    this::reset));
        add(editor, reset, -1, 40);
      }
    }
    // 新页从顶部开始，滚动事件不一定触发，渐隐要自己重算一次。
    panel.post(this::updatePanelFade);
  }

  private void buildFilmOnlyEmptyPrompt(String note) {
    TextView hint = text(note, AppStyle.TYPE_MICRO, MUTED);
    hint.setMaxLines(2);
    add(editor, hint, -1, -2);
    gap(editor, 10);
    TextView pickFilm = button("选择胶片", GOLD, AppStyle.CONTROL);
    pickFilm.setTextSize(AppStyle.TYPE_LABEL);
    pickFilm.setMinHeight(0);
    pickFilm.setPadding(dp(16), 0, dp(16), 0);
    pickFilm.setOnClickListener(
        v -> {
          selectedTab = 0;
          buildPanel(true);
          animatePanel();
        });
    controls.add(pickFilm);
    add(editor, pickFilm, -2, 34);
  }

  private void panelNote(String title, String detail) {
    TextView t = text(title, AppStyle.TYPE_BODY, INK);
    AppStyle.setTypeface(t, AppStyle.FONT_BOLD);
    add(editor, t, -1, 30);
    TextView d = text(detail, AppStyle.TYPE_MICRO, MUTED);
    d.setLineSpacing(dp(3), 1);
    add(editor, d, -1, -2);
    gap(editor, 12);
  }

  private void blackWhiteFilterChoice(LinearLayout parent) {
    String[] ids = {"", "w8", "w21", "w25", "w58", "w47"};
    String[] values = {"无", "黄色", "橙色", "红色", "绿色", "蓝色"};
    String[] names = {
      "无滤镜：保持原始明暗关系",
      "黄色：压暗蓝天，增强云层",
      "橙色：加强天空反差，增加远景层次",
      "红色：强烈压暗蓝天，突出暖色主体",
      "绿色：提亮绿色植被，压暗红橙",
      "蓝色：压暗暖色，突出雾气与冷调"
    };
    String current = FilmStockPolicy.cameraFilter(
        settings.optString("film_stock"), settings.optString("camera_filter"));
    int selected = Math.max(0, Arrays.asList(ids).indexOf(current));

    LinearLayout header = horizontal();
    header.setTag("black_white_filter");
    header.setContentDescription("黑白滤镜，当前" + values[selected]);
    TextView label = text("黑白滤镜", AppStyle.TYPE_BODY, INK);
    AppStyle.setTypeface(label, AppStyle.FONT_MEDIUM);
    header.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
    TextView value = text(values[selected], AppStyle.TYPE_MICRO, GOLD);
    AppStyle.setTypeface(value, AppStyle.FONT_SEMIBOLD);
    header.addView(value, new LinearLayout.LayoutParams(-2, -2));
    add(parent, header, -1, 24);
    gap(parent, 8);

    LinearLayout rings = horizontal();
    rings.setGravity(Gravity.CENTER_VERTICAL);
    int[] ringColors = {0xffdedede, 0xffd9c34a, 0xffe08a3c, 0xffd0533d, 0xff5fa34e, 0xff4c7fd9};
    for (int i = 0; i < ids.length; i++) {
      final String filterId = ids[i];
      boolean on = i == selected;
      View dot = new View(this);
      dot.setClickable(true);
      dot.setFocusable(true);
      dot.setContentDescription(values[i]);
      styleColorRing(dot, ringColors[i], on);
      dot.setOnClickListener(
          v -> {
            set("camera_filter", filterId);
            scheduleRender();
            buildPanel();
          });
      controls.add(dot);
      LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(26), dp(26));
      if (i > 0) dlp.leftMargin = dp(6);
      rings.addView(dot, dlp);
    }
    rings.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
    add(parent, rings, -1, 30);
    gap(parent, 10);
  }

  private void paperGradeChoice() {
    String[] ids = {"00", "1", "2", "4", "5"};
    String[] names = {"低反差", "较低", "标准", "较高", "高反差"};
    String current = FilmStockPolicy.paperGrade(
        settings.optString("film_stock"), settings.optString("paper_grade"));

    LinearLayout heading = horizontal();
    TextView label = text("相纸反差", AppStyle.TYPE_BODY, INK);
    AppStyle.setTypeface(label, AppStyle.FONT_MEDIUM);
    heading.addView(label, new LinearLayout.LayoutParams(0, dp(36), 1));
    TextView description =
        text(
            paperGradeDescription(current),
            AppStyle.TYPE_MICRO,
            GOLD);
    description.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
    description.setTag("paper_grade_description");
    description.setMaxLines(2);
    description.setSingleLine(false);
    heading.addView(description, new LinearLayout.LayoutParams(-2, dp(36), 0));
    add(editor, heading, -1, 36);
    gap(editor, 6);

    HorizontalScrollView gradeScroll = new HorizontalScrollView(this);
    gradeScroll.setTag("paper_grade_scroll");
    AppStyle.hideScrollBars(gradeScroll);
    gradeScroll.setClipToPadding(false);
    LinearLayout grades = horizontal();
    grades.setPadding(0, 0, dp(4), 0);
    for (int i = 0; i < ids.length; i++) {
      boolean on = ids[i].equals(current);
      TextView chip = button(names[i], on ? GOLD : MUTED, AppStyle.CONTROL);
      chip.setTextSize(AppStyle.TYPE_MICRO);
      chip.setPadding(0, 0, 0, 0);
      chip.setMinWidth(0);
      chip.setMinHeight(0);
      chip.setSingleLine(true);
      chip.setSelected(on);
      AppStyle.setTypeface(chip, on ? AppStyle.FONT_BOLD : AppStyle.FONT_MEDIUM);
      GradientDrawable shape = AppStyle.pill(this, AppStyle.CONTROL, false);
      shape.setStroke(dp(on ? 1 : .6f), on ? GOLD : AppStyle.OUTLINE);
      chip.setBackground(shape);
      chip.setContentDescription(
          "相纸反差 " + names[i] + (on ? "，已选，" + paperGradeDescription(ids[i]) : ""));
      final int index = i;
      chip.setOnClickListener(
          v -> {
            int base = gradeScroll.getScrollX(), target = base;
            int total = grades.getChildCount(), first = 0, last = total - 1;
            for (int child = 0; child < total; child++)
              if (grades.getChildAt(child).getRight() > base + 1) {
                first = child;
                break;
              }
            int rightEdge = base + gradeScroll.getWidth();
            for (int child = total - 1; child >= 0; child--)
              if (grades.getChildAt(child).getLeft() < rightEdge - 1) {
                last = child;
                break;
              }
            int step = dp(55);
            if (index == first && index > 0) target = Math.max(0, base - step);
            else if (index == last && index < total - 1) target = base + step;
            paperGradeScrollX = target;
            set("paper_grade", ids[index]);
            scheduleRender();
            buildPanel();
          });
      LinearLayout.LayoutParams chipLayout = new LinearLayout.LayoutParams(dp(49), dp(36));
      if (i < ids.length - 1) chipLayout.rightMargin = dp(6);
      grades.addView(chip, chipLayout);
    }
    gradeScroll.addView(grades);
    gradeScroll
        .getViewTreeObserver()
        .addOnGlobalLayoutListener(
            new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
              public void onGlobalLayout() {
                if (gradeScroll.getWidth() > 0 && grades.getWidth() > 0) {
                  restorePaperGradePosition(
                      gradeScroll, grades, Arrays.asList(ids).indexOf(current));
                  gradeScroll.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                }
              }
            });
    gradeScroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> paperGradeScrollX = x);
    add(editor, gradeScroll, -1, 38);
  }

  private void restorePaperGradePosition(
      HorizontalScrollView gradeScroll, LinearLayout grades, int selected) {
    if (selected < 0 || selected >= grades.getChildCount()) return;
    int viewport = gradeScroll.getWidth();
    int maximum = Math.max(0, grades.getWidth() - viewport);
    int target = Math.max(0, Math.min(paperGradeScrollX, maximum));
    View chip = grades.getChildAt(selected);
    // Preserve a manually chosen middle position, but never rebuild the panel with the selected
    // grade hidden just outside the viewport (for example after restored settings or larger text).
    if (chip.getLeft() < target) target = chip.getLeft();
    else if (chip.getRight() > target + viewport) target = chip.getRight() - viewport;
    paperGradeScrollX = Math.max(0, Math.min(target, maximum));
    gradeScroll.scrollTo(paperGradeScrollX, 0);
  }

  private static String paperGradeDescription(String grade) {
    return switch (grade) {
      case "00" -> "高光柔和，暗部较松";
      case "1" -> "轻微柔化";
      case "4" -> "明显增强层次和力量感";
      case "5" -> "最硬朗，保留黑白摄影的极端风格";
      default -> "默认，保持当前黑白效果";
    };
  }

  private void toggle(String key, String label, boolean fallback) {
    Switch sw = new Switch(this);
    sw.setText(label);
    sw.setTextSize(AppStyle.TYPE_BODY);
    sw.setTextColor(INK);
    AppStyle.setTypeface(sw, AppStyle.FONT_REGULAR);
    AppStyle.styleSwitch(sw);
    sw.setChecked(settings.optBoolean(key, fallback));
    sw.setPadding(0, dp(6), 0, dp(6));
    add(editor, sw, -1, 46);
    gap(editor, 8);
    controls.add(sw);
    sw.setOnCheckedChangeListener(
        (v, on) -> {
          set(key, on);
          scheduleRender();
        });
  }

  private void choice(
      LinearLayout parent, String title, String[] names, String[] ids, String key,
      PickerDialogs.Style style) {
    String current = settings.optString(key, ids[0]);
    int index = Arrays.asList(ids).indexOf(current);
    TextView pick =
        button(title + "   " + names[Math.max(0, index)] + "", GOLD, AppStyle.CONTROL);
    pick.setTextSize(AppStyle.TYPE_LABEL);
    pick.setMinHeight(0);
    add(parent, pick, -1, 39);
    gap(parent, 10);
    pick.setOnClickListener(
        v -> {
          int selected = Math.max(0, Arrays.asList(ids).indexOf(settings.optString(key, ids[0])));
          PickerDialogs.choose(
              this,
              v,
              title,
              names,
              selected,
              style,
              PickerDialogs.LegacyList.OPTIONS_WITH_CANCEL,
              n -> {
                set(key, ids[n]);
                pick.setText(title + "   " + names[n]);
                scheduleRender();
              });
        });
  }

  /** 无框子项：只有当前项高亮，不画底、不画描边。 */
  private TextView framelessSubTab(String label, boolean active, Runnable onPick) {
    TextView v = text(label, AppStyle.TYPE_LABEL, active ? GOLD : MUTED);
    AppStyle.setTypeface(v, active ? AppStyle.FONT_BOLD : AppStyle.FONT_MEDIUM);
    v.setGravity(Gravity.CENTER);
    v.setSingleLine(true);
    v.setPadding(dp(4), 0, dp(4), 0);
    v.setOnClickListener(x -> onPick.run());
    controls.add(v);
    return v;
  }

  private void styleColorRing(View v, int color, boolean active) {
    if (active) {
      GradientDrawable outer = new GradientDrawable();
      outer.setShape(GradientDrawable.OVAL);
      outer.setColor(color);
      GradientDrawable inner = new GradientDrawable();
      inner.setShape(GradientDrawable.OVAL);
      inner.setColor(Color.WHITE);
      android.graphics.drawable.LayerDrawable ld =
          new android.graphics.drawable.LayerDrawable(
              new android.graphics.drawable.Drawable[] {outer, inner});
      int ins = dp(8);
      ld.setLayerInset(1, ins, ins, ins, ins);
      v.setBackground(ld);
    } else {
      GradientDrawable ring = new GradientDrawable();
      ring.setShape(GradientDrawable.OVAL);
      ring.setColor(Color.TRANSPARENT);
      ring.setStroke(dp(2.5f), color);
      v.setBackground(ring);
    }
  }

  /** 混色页底部的一行摘要：只列出真正动过的色域，没调就明说。 */
  private String hslEditedSummary() {
    String[] ids = {"red", "orange", "yellow", "green", "cyan", "blue", "purple", "magenta"};
    String[] names = {"红", "橙", "黄", "绿", "青", "蓝", "紫", "洋红"};
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < ids.length; i++) {
      int h = settings.optInt("hsl_" + ids[i] + "_hue");
      int s = settings.optInt("hsl_" + ids[i] + "_saturation");
      int l = settings.optInt("hsl_" + ids[i] + "_luminance");
      if (h == 0 && s == 0 && l == 0) continue;
      if (sb.length() > 0) sb.append(" / ");
      sb.append(names[i]).append(' ').append(h).append('/').append(s).append('/').append(l);
    }
    return sb.length() == 0 ? "未调整任何色域" : "已调色域 · " + sb;
  }

  private void buildSoftFilterSection(boolean wideRail) {
    String[] filterIds = {"none", "black_mist", "white_mist", "glimmer", "bloom"};
    String[] filterNames = {"关闭", "黑柔", "白柔", "微光", "柔晕"};
    String activeFilter = settings.optString("soft_filter", "none");
    if (Arrays.asList(filterIds).indexOf(activeFilter) < 0) activeFilter = "none";
    boolean filterOn = !"none".equals(activeFilter);

    LinearLayout kindRow = horizontal();
    kindRow.setTag("editor.soft_filter.kinds");
    kindRow.setGravity(Gravity.CENTER_VERTICAL);
    for (int i = 0; i < filterIds.length; i++) {
      final String id = filterIds[i];
      boolean on = id.equals(activeFilter);
      TextView tab =
          framelessSubTab(
              filterNames[i],
              on,
              () -> {
                if (id.equals(settings.optString("soft_filter", "none"))) return;
                set("soft_filter", id);
                scheduleRender();
                buildPanel(true);
              });
      tab.setAutoSizeTextTypeUniformWithConfiguration(
          9, 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
      LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, dp(32), 1f);
      if (i > 0) tlp.leftMargin = dp(4);
      kindRow.addView(tab, tlp);
    }
    add(editor, kindRow, -1, 32);
    gap(editor, wideRail ? 14 : 10);

    if (filterOn) {
      LinearLayout gradeBlock = vertical();
      TextView gradeLabel = text("滤镜档位", AppStyle.TYPE_LABEL, MUTED);
      add(gradeBlock, gradeLabel, -1, 20);
      gap(gradeBlock, 8);
      LinearLayout gradeRow = horizontal();
      gradeRow.setTag("editor.soft_filter.grades");
      String[] gradeNames = {"1/8", "1/4", "1/2", "1", "2"};
      int curGrade = Math.max(0, Math.min(4, settings.optInt("soft_filter_grade", 1)));
      for (int i = 0; i < gradeNames.length; i++) {
        final int gradeIdx = i;
        boolean on = i == curGrade;
        TextView chip = text(gradeNames[i], AppStyle.TYPE_LABEL, on ? GOLD : MUTED);
        chip.setGravity(Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setSelected(on);
        AppStyle.setNumericTypeface(chip);
        AppStyle.setTypeface(chip, on ? AppStyle.FONT_BOLD : AppStyle.FONT_MEDIUM);
        android.graphics.drawable.Drawable baseBg;
        if (on) {
          GradientDrawable activeBg = AppStyle.shape(this, AppStyle.ACCENT_SOFT, 10f, false);
          activeBg.setStroke(Math.max(1, dp(1f)), AppStyle.ACCENT_BORDER);
          baseBg = activeBg;
        } else {
          baseBg = AppStyle.playOpticalPanelWell(this, 10f);
        }
        chip.setBackground(
            new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(AppStyle.RIPPLE),
                baseBg,
                AppStyle.shape(this, Color.WHITE, 10f, false)));
        chip.setContentDescription("滤镜档位 " + gradeNames[i]);
        chip.setOnClickListener(
            v -> {
              if (gradeIdx == settings.optInt("soft_filter_grade", 1)) return;
              set("soft_filter_grade", gradeIdx);
              scheduleRender();
              buildPanel(true);
            });
        controls.add(chip);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        if (i > 0) clp.leftMargin = dp(6);
        gradeRow.addView(chip, clp);
      }
      add(gradeBlock, gradeRow, -1, 36);
      add(editor, gradeBlock, -1, -2);
      gap(editor, 10);
    }

    if (filterOn) {
      String hintText =
          switch (activeFilter) {
            case "black_mist" -> "黑柔 · 保留暗部反差，柔和晕开高光边缘";
            case "white_mist" -> "白柔 · 全画面轻雾柔焦，整体柔和提亮";
            case "glimmer" -> "微光 · 聚光暖调微晕，细节保持通透";
            default -> "柔晕 · 宽半径高光散射，氛围更强";
          };
      TextView hint = text(hintText, AppStyle.TYPE_MICRO, MUTED);
      hint.setMaxLines(2);
      add(editor, hint, -1, -2);
    }
  }

  private void styleWbSwatch(int color) {
    if (wbEyedropperSwatch == null) return;
    GradientDrawable dot = new GradientDrawable();
    dot.setShape(GradientDrawable.OVAL);
    dot.setColor(color);
    dot.setStroke(Math.max(1, dp(1f)), 0xccffffff);
    wbEyedropperSwatch.setBackground(dot);
  }

  private void setWbEyedropperActive(boolean active) {
    if (wbEyedropperActive == active) return;
    wbEyedropperActive = active;
    if (active && comparing) {
      comparing = false;
      updateComparison();
    }
    if (photo != null) photo.setEyedropperActive(active);
    if (wbEyedropperHud != null) {
      if (active) {
        styleWbSwatch(0xff888888);
        if (wbEyedropperHudLabel != null)
          wbEyedropperHudLabel.setText("点击照片中性灰区域自动校准白平衡");
        wbEyedropperHud.setVisibility(View.VISIBLE);
      } else {
        wbEyedropperHud.setVisibility(View.GONE);
      }
    }
  }

  private void onWbEyedropperSampled(int r, int g, int b, float nx, float ny) {
    if (destroyed || exporting || activeImport != null) return;
    double curTemp = settings.optDouble("grade_temperature", 0);
    double curTint = settings.optDouble("grade_tint", 0);
    NeutralWbSolver.Result solved = NeutralWbSolver.solve(r, g, b, curTemp, curTint);
    set("grade_temperature", solved.temperature);
    set("grade_tint", solved.tint);
    styleWbSwatch(Color.rgb(r, g, b));
    if (wbEyedropperHudLabel != null) {
      wbEyedropperHudLabel.setText(
          String.format(
              Locale.US,
              "已校准 · 色温 %+d / 色调 %+d%s",
              solved.temperature,
              solved.tint,
              solved.clamped ? "（已达上限）" : ""));
    }
    SeekBar tempBar = sliders.get("grade_temperature");
    TextView tempVal = values.get("grade_temperature");
    if (tempBar != null && tempVal != null) {
      tempBar.setProgress(solved.temperature + 100);
      refreshSliderValue("grade_temperature", solved.temperature, "", tempBar, tempVal);
    }
    SeekBar tintBar = sliders.get("grade_tint");
    TextView tintVal = values.get("grade_tint");
    if (tintBar != null && tintVal != null) {
      tintBar.setProgress(solved.tint + 100);
      refreshSliderValue("grade_tint", solved.tint, "", tintBar, tintVal);
    }
    scheduleRender();
  }

  private void buildGradePanel() {
    // 旧会话把「基础」叫了整年，别让老设置落到错误的默认页。
    if ("基础".equals(gradeSection)) gradeSection = "光影";
    if ("HSL".equals(gradeSection)) gradeSection = "颜色混合";
    if (!"颜色".equals(gradeSection) && wbEyedropperActive) setWbEyedropperActive(false);
    String[] sections = {"光影", "颜色", "曲线", "颜色分级", "颜色混合", "暗角", "锐化"};
    String[] labels = {"光影", "颜色", "曲线", "颜色分级", "混色", "暗角", "锐化"};
    int currentIdx = 0;
    for (int i = 0; i < sections.length; i++) {
      if (gradeSection.equals(sections[i])) {
        currentIdx = i;
        break;
      }
    }
    final int activeIdx = currentIdx;
    SlidingTabBar groups = new SlidingTabBar(this, SlidingTabBar.Variant.ACCENT_PILLS);
    groups.setItemWeights(new float[] {1f, 1f, 1f, 1.55f, 1f, 1f, 1f});
    groups.setAutoSizeRangeSp(9, 11);
    groups.setItems(
        labels,
        activeIdx,
        idx -> {
          if (gradeSection.equals(sections[idx])) return;
          if (wbEyedropperActive) setWbEyedropperActive(false);
          prevGradeSectionIndex = activeIdx;
          gradeSection = sections[idx];
          buildPanel();
          animatePanel();
        });
    for (int i = 0; i < groups.getTabCount(); i++) controls.add(groups.getTabView(i));
    int slideDir = 0;
    if (prevGradeSectionIndex >= 0 && prevGradeSectionIndex != activeIdx) {
      groups.animateFrom(prevGradeSectionIndex, activeIdx);
      slideDir = activeIdx > prevGradeSectionIndex ? 1 : -1;
      prevGradeSectionIndex = -1;
    }
    add(editor, groups, -1, 30);
    gap(editor, gradeSection.equals("曲线") ? 12 : 14);
    LinearLayout gradeContent = vertical();
    editor.addView(gradeContent, new LinearLayout.LayoutParams(-1, -2));
    LinearLayout savedEditor = editor;
    editor = gradeContent;
    try {
      if (gradeSection.equals("光影")) {
        boolean wideRail = wideEditor() && !panelCollapsed;
        if (wideRail) {
          // 展开态一屏分区：明暗 3 根、细分隔线、影调 4 根，7 项无需二次跳转。
          TextView lightTitle = text("明暗", AppStyle.TYPE_BODY, INK);
          AppStyle.setTypeface(lightTitle, AppStyle.FONT_BOLD);
          add(editor, lightTitle, -1, 28);
          gap(editor, 10);
          slider("grade_exposure", "曝光", -5, 5, .05, " EV");
          slider("grade_contrast", "对比度", -50, 50, 1, "");
          slider("grade_brightness", "亮度", -50, 50, 1, "");
          gap(editor, 16);
          rule(editor);
          gap(editor, 16);
          TextView toneTitle = text("影调", AppStyle.TYPE_BODY, INK);
          AppStyle.setTypeface(toneTitle, AppStyle.FONT_BOLD);
          add(editor, toneTitle, -1, 28);
          gap(editor, 10);
          slider("grade_shadows", "阴影", -100, 100, 1, "");
          slider("grade_highlights", "高光", -100, 100, 1, "");
          slider("grade_black", "黑点", 0, 50, 1, " %");
          slider("grade_white", "白点", 0, 50, 1, " %");
          return;
        }
        LinearLayout subRow = horizontal();
        subRow.setGravity(Gravity.CENTER_VERTICAL);
        String[] subs = {"明暗", "影调"};
        for (int i = 0; i < subs.length; i++) {
          final String sub = subs[i];
          TextView st =
              framelessSubTab(
                  sub,
                  sub.equals(gradeLightSub),
                  () -> {
                    if (sub.equals(gradeLightSub)) return;
                    gradeLightSub = sub;
                    prevGradeSectionIndex = activeIdx;
                    buildPanel();
                  });
          LinearLayout.LayoutParams slp =
              new LinearLayout.LayoutParams(wideRail ? 0 : -2, dp(32), wideRail ? 1f : 0f);
          if (i > 0) slp.leftMargin = dp(wideRail ? 0 : 18);
          subRow.addView(st, slp);
        }
        add(editor, subRow, -1, 32);
        gap(editor, wideRail ? 14 : 10);
        if ("影调".equals(gradeLightSub)) {
          slider("grade_shadows", "阴影", -100, 100, 1, "");
          slider("grade_highlights", "高光", -100, 100, 1, "");
          slider("grade_black", "黑点", 0, 50, 1, " %");
          slider("grade_white", "白点", 0, 50, 1, " %");
        } else {
          slider("grade_exposure", "曝光", -5, 5, .05, " EV");
          slider("grade_contrast", "对比度", -50, 50, 1, "");
          slider("grade_brightness", "亮度", -50, 50, 1, "");
        }
      } else if (gradeSection.equals("颜色")) {
        LinearLayout wbRow = horizontal();
        wbRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout pickerBtn =
            buildPlayCeramicIconPill(
                R.drawable.ic_ui_eyedropper,
                wbEyedropperActive ? "取样中 · 点击灰区" : "中性灰吸管",
                wbEyedropperActive);
        pickerBtn.setTag("editor.grade.wb_eyedropper");
        pickerBtn.setSelected(wbEyedropperActive);
        pickerBtn.setContentDescription(wbEyedropperActive ? "结束白平衡取样" : "中性灰白平衡吸管");
        pickerBtn.setOnClickListener(
            v -> {
              setWbEyedropperActive(!wbEyedropperActive);
              buildPanel(true);
            });
        controls.add(pickerBtn);
        wbRow.addView(pickerBtn, new LinearLayout.LayoutParams(-2, dp(30)));
        wbRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        LinearLayout resetWb = buildPlayCeramicIconPill(R.drawable.ic_ui_reset, "重置", false);
        resetWb.setOnClickListener(
            v -> {
              boolean editedNow =
                  Math.abs(settings.optDouble("grade_temperature", 0)) > .001
                      || Math.abs(settings.optDouble("grade_tint", 0)) > .001
                      || Math.abs(settings.optDouble("grade_saturation", 0)) > .001;
              if (!editedNow && !wbEyedropperActive) return;
              setWbEyedropperActive(false);
              set("grade_temperature", 0);
              set("grade_tint", 0);
              set("grade_saturation", 0);
              scheduleRender();
              buildPanel(true);
            });
        controls.add(resetWb);
        gradeColorResetBtn = resetWb;
        wbRow.addView(resetWb, new LinearLayout.LayoutParams(-2, dp(30)));
        add(editor, wbRow, -1, 32);
        gap(editor, 10);
        slider("grade_temperature", "色温", -100, 100, 1, "");
        slider("grade_tint", "色调", -100, 100, 1, "");
        slider("grade_saturation", "饱和度", -100, 100, 1, "");
        syncProgressiveDisclosureViews();
      } else if (gradeSection.equals("曲线")) {
        buildCurveSection();
      } else if (gradeSection.equals("颜色分级")) {
        String[] ids = {"master", "shadows", "midtones", "highlights"},
            names = {"全局", "阴影", "中间调", "高光"};
        if (wideEditor() && !panelCollapsed) {
          TextView zoneTitle = text("颜色分级", AppStyle.TYPE_BODY, INK);
          AppStyle.setTypeface(zoneTitle, AppStyle.FONT_BOLD);
          add(editor, zoneTitle, -1, 28);
          gap(editor, 12);
        }
        LinearLayout zoneRow = horizontal();
        zoneRow.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < ids.length; i++) {
          final String id = ids[i];
          TextView zt =
              framelessSubTab(
                  names[i],
                  id.equals(balanceZone),
                  () -> {
                    if (id.equals(balanceZone)) return;
                    balanceZone = id;
                    buildPanel();
                  });
          zt.setAutoSizeTextTypeUniformWithConfiguration(
              9, 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
          LinearLayout.LayoutParams zlp = new LinearLayout.LayoutParams(0, dp(32), 1f);
          if (i > 0) zlp.leftMargin = dp(4);
          zoneRow.addView(zt, zlp);
        }
        add(editor, zoneRow, -1, 32);
        gap(editor, 14);
        String key = "balance_" + balanceZone;
        slider(key + "_hue", "色相", 0, 360, 1, " °");
        slider(key + "_saturation", "饱和度", 0, 100, 1, "");
        slider(key + "_luminance", "明亮度", -100, 100, 1, "");
      } else if (gradeSection.equals("颜色混合")) {
        String[] ids = {"red", "orange", "yellow", "green", "cyan", "blue", "purple", "magenta"},
            names = {"红", "橙", "黄", "绿", "青", "蓝", "紫", "洋红"};
        int[] bandColors = {
          0xffe0533d, 0xffe08a3c, 0xffd9c34a, 0xff5fa34e,
          0xff4fb3b8, 0xff4c7fd9, 0xff8c6bd9, 0xffd05c9e
        };
        LinearLayout rings = horizontal();
        rings.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < ids.length; i++) {
          final String id = ids[i];
          boolean on = id.equals(hslBand);
          View dot = new View(this);
          dot.setClickable(true);
          dot.setFocusable(true);
          dot.setContentDescription(names[i]);
          styleColorRing(dot, bandColors[i], on);
          dot.setOnClickListener(
              v -> {
                if (id.equals(hslBand)) return;
                hslBand = id;
                buildPanel();
              });
          controls.add(dot);
          LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(26), dp(26));
          if (i > 0) dlp.leftMargin = dp(6);
          rings.addView(dot, dlp);
        }
        rings.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        add(editor, rings, -1, 30);
        gap(editor, 12);
        String key = "hsl_" + hslBand;
        slider(key + "_hue", "色相", -100, 100, 1, "");
        slider(key + "_saturation", "饱和度", -100, 100, 1, "");
        slider(key + "_luminance", "明亮度", -100, 100, 1, "");
        TextView summary = text(hslEditedSummary(), AppStyle.TYPE_MICRO, MUTED);
        summary.setSingleLine(false);
        summary.setMaxLines(2);
        add(editor, summary, -1, -2);
      } else if (gradeSection.equals("暗角")) {
        slider("grade_vignette", "暗角", -100, 100, 1, "");
        LinearLayout rangeBox = vertical();
        slider(rangeBox, "grade_vignette_midpoint", "暗角范围", 0, 100, 1, "");
        vignetteRangeBox = rangeBox;
        add(editor, rangeBox, -1, -2);
        syncProgressiveDisclosureViews();
      } else {
        LinearLayout sharpHead = horizontal();
        sharpHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView sharpTitle = text("锐化与纹理", AppStyle.TYPE_BODY, INK);
        AppStyle.setTypeface(sharpTitle, AppStyle.FONT_BOLD);
        sharpHead.addView(sharpTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout resetSharp = buildPlayCeramicIconPill(R.drawable.ic_ui_reset, "重置", false);
        resetSharp.setOnClickListener(
            v -> {
              boolean editedNow =
                  Math.abs(settings.optDouble("grade_texture", 0)) > .001
                      || Math.abs(settings.optDouble("grade_sharpen", 0)) > .001
                      || Math.abs(settings.optDouble("grade_sharpen_radius", 1.0) - 1.0) > .001
                      || Math.abs(settings.optDouble("grade_sharpen_mask", 20) - 20) > .001;
              if (!editedNow) return;
              set("grade_texture", 0);
              set("grade_sharpen", 0);
              set("grade_sharpen_radius", 1.0);
              set("grade_sharpen_mask", 20);
              scheduleRender();
              buildPanel(true);
            });
        controls.add(resetSharp);
        gradeSharpenResetBtn = resetSharp;
        sharpHead.addView(resetSharp, new LinearLayout.LayoutParams(-2, dp(30)));
        add(editor, sharpHead, -1, 32);
        gap(editor, 8);
        slider("grade_texture", "纹理", -100, 100, 1, "");
        slider("grade_sharpen", "锐化数量", 0, 100, 1, "");
        LinearLayout detailBox = vertical();
        slider(detailBox, "grade_sharpen_radius", "锐化半径", 0.5, 3.0, 0.1, " px");
        slider(detailBox, "grade_sharpen_mask", "锐化蒙版", 0, 100, 1, " %");
        sharpenDetailBox = detailBox;
        add(editor, detailBox, -1, -2);
        syncProgressiveDisclosureViews();
      }
    } finally {
      editor = savedEditor;
    }
    if (slideDir != 0 && AppMotion.enabled()) {
      gradeContent.setAlpha(0f);
      gradeContent.setTranslationX(slideDir * dp(8));
      gradeContent
          .animate()
          .alpha(1f)
          .translationX(0f)
          .setDuration(AppMotion.CONTENT_SWAP_MS)
          .setInterpolator(AppMotion.PRECISION_OUT)
          .start();
    }
  }

  private int curveChannelColor(String channel) {
    return switch (channel) {
      case "r" -> AppStyle.CURVE_R;
      case "g" -> AppStyle.CURVE_G;
      case "b" -> AppStyle.CURVE_B;
      case "luma" -> INK;
      default -> GOLD;
    };
  }

  private int curveChipAccent(String channel) {
    return switch (channel) {
      case "r" -> AppStyle.CURVE_R;
      case "g" -> AppStyle.CURVE_G;
      case "b" -> AppStyle.CURVE_B;
      default -> GOLD;
    };
  }

  private boolean isCurveChannelIdentity(String channel) {
    JSONArray arr = settings.optJSONArray("curve_" + channel);
    if (arr == null || arr.length() < 2) return true;
    int n = Math.min(arr.length(), CurveMath.MAX_POINTS);
    float[] xs = new float[n];
    float[] ys = new float[n];
    int count = 0;
    for (int i = 0; i < n; i++) {
      JSONArray pt = arr.optJSONArray(i);
      if (pt == null) continue;
      xs[count] = Math.max(0f, Math.min(1f, (float) pt.optDouble(0)));
      ys[count] = Math.max(0f, Math.min(1f, (float) pt.optDouble(1)));
      count++;
    }
    return CurveMath.isIdentity(xs, ys, count);
  }

  private void buildCurveSection() {
    String[] ids = {"rgb", "luma", "r", "g", "b"};
    String[] labels = {"RGB", "亮度", "红", "绿", "蓝"};
    String[] descriptions = {"RGB 总曲线", "亮度曲线", "红通道曲线", "绿通道曲线", "蓝通道曲线"};
    int selectedIdx = 0;
    for (int i = 0; i < ids.length; i++) {
      if (curveChannel.equals(ids[i])) selectedIdx = i;
    }
    final int currentChannelIdx = selectedIdx;

    LinearLayout channelRow = horizontal();
    channelRow.setGravity(Gravity.CENTER_VERTICAL);
    for (int i = 0; i < ids.length; i++) {
      final String id = ids[i];
      boolean on = id.equals(curveChannel);
      boolean edited = !isCurveChannelIdentity(id);
      int chColor = curveChannelColor(id);
      TextView ch = text((on || edited ? "•" : "") + labels[i], 10, on ? chColor : MUTED);
      AppStyle.setTypeface(ch, on ? AppStyle.FONT_BOLD : AppStyle.FONT_SEMIBOLD);
      ch.setGravity(Gravity.CENTER);
      ch.setSingleLine(true);
      ch.setEllipsize(android.text.TextUtils.TruncateAt.END);
      ch.setAutoSizeTextTypeUniformWithConfiguration(
          8, 10, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
      ch.setPadding(dp(2), 0, dp(2), 0);
      ch.setContentDescription(descriptions[i]);
      ch.setOnClickListener(
          v -> {
            if (curveChannel.equals(id)) return;
            animateCurveChannelSwap = true;
            curveChannel = id;
            buildPanel(true);
          });
      controls.add(ch);
      LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(28), 1f);
      if (i > 0) clp.leftMargin = dp(3);
      channelRow.addView(ch, clp);
    }

    final CurveEditor[] holder = new CurveEditor[1];
    String key = "curve_" + curveChannel;
    TextView sBtn = buildPlayCeramicActionPill("S", false);
    sBtn.setPadding(0, 0, 0, 0);
    sBtn.setContentDescription("S 曲线预设");
    controls.add(sBtn);
    LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(dp(28), dp(28));
    sLp.leftMargin = dp(8);
    channelRow.addView(sBtn, sLp);

    TextView curveReset = text("", 11, INK);
    AppStyle.stylePlayOpticalCircleButton(
        curveReset, R.drawable.ic_ui_reset, 14, 14f, AppStyle.INK, 0);
    AppStyle.applyPlayElevation(curveReset, 1f, 2f);
    curveReset.setContentDescription("重置当前曲线");
    controls.add(curveReset);
    LinearLayout.LayoutParams curveResetLp = new LinearLayout.LayoutParams(dp(28), dp(28));
    curveResetLp.leftMargin = dp(6);
    channelRow.addView(curveReset, curveResetLp);
    add(editor, channelRow, -1, 30);
    gap(editor, 10);
    final float[] anchors = {
      CurveMath.ANCHOR_SHADOWS, CurveMath.ANCHOR_MIDTONES, CurveMath.ANCHOR_HIGHLIGHTS
    };
    final String[] sliderLabels = {"阴影控制点", "中间调控制点", "高光控制点"};
    final AdjustmentSeekBar[] zoneBars = new AdjustmentSeekBar[3];
    final TextView[] zoneValues = new TextView[3];
    final boolean[] syncing = {false};

    Runnable refreshReset =
        () -> {
          boolean active = holder[0] != null && !holder[0].isIdentity();
          curveReset.setEnabled(active);
          curveReset.setVisibility(active ? View.VISIBLE : View.GONE);
          boolean isSCurve = holder[0] != null && holder[0].isFilmSCurve();
          sBtn.setSelected(isSCurve);
          sBtn.setTextColor(isSCurve ? GOLD : (AppStyle.isLight() ? 0xff4a505f : 0xffb8c0d0));
          if (isSCurve) {
            GradientDrawable nextSBg = AppStyle.shape(this, AppStyle.ACCENT_SOFT, 999f, false);
            nextSBg.setStroke(Math.max(1, dp(0.9f)), AppStyle.ACCENT_BORDER);
            sBtn.setBackground(nextSBg);
          } else {
            sBtn.setBackground(AppStyle.playOpticalCardShell(this, 999f));
          }
        };

    Runnable syncSlidersFromCurve =
        () -> {
          if (holder[0] == null) return;
          syncing[0] = true;
          for (int i = 0; i < 3; i++) {
            if (zoneBars[i] == null || zoneValues[i] == null) continue;
            int v = holder[0].readAnchorSlider(anchors[i]);
            zoneBars[i].setProgress(v - CurveMath.SLIDER_MIN);
            String formatted = CurveMath.formatSliderValue(v);
            zoneValues[i].setText(formatted);
            updatePlaySliderBadge(zoneValues[i], v != 0);
            if (Build.VERSION.SDK_INT >= 30) zoneBars[i].setStateDescription(formatted);
          }
          syncing[0] = false;
          refreshReset.run();
        };

    sBtn.setOnClickListener(
        v -> {
          if (exporting || activeImport != null || destroyed || holder[0] == null) return;
          holder[0].toggleFilmSCurve(true);
          set(key, holder[0].value());
          scheduleRender();
          refreshReset.run();
          syncSlidersFromCurve.run();
        });
    curveReset.setOnClickListener(
        v -> {
          if (exporting
              || activeImport != null
              || destroyed
              || holder[0] == null
              || holder[0].isIdentity()) return;
          holder[0].resetToIdentity(true);
          set(key, holder[0].value());
          scheduleRender();
          refreshReset.run();
          syncSlidersFromCurve.run();
        });

    holder[0] =
        new CurveEditor(
            this,
            settings.optJSONArray(key),
            curveChannelColor(curveChannel),
            syncSlidersFromCurve,
            () -> {
              set(key, holder[0].value());
              scheduleRender();
            });
    add(editor, holder[0], -1, curveChartHeight());
    if (animateCurveChannelSwap) {
      animateCurveChannelSwap = false;
      if (AppMotion.enabled()) {
        holder[0].setAlpha(0.25f);
        holder[0]
            .animate()
            .alpha(1f)
            .setDuration(AppMotion.CONTENT_SWAP_MS)
            .setInterpolator(AppMotion.PRECISION_OUT)
            .start();
      }
    }
    controls.add(holder[0]);
    gap(editor, 10);

    int[] neutralTrack = new int[] {AppStyle.SLIDER_TRACK, AppStyle.SLIDER_TRACK};
    int span = CurveMath.SLIDER_MAX - CurveMath.SLIDER_MIN;
    int zeroProgress = -CurveMath.SLIDER_MIN;
    boolean wideCurve = wideEditor();
    int winDpCurve = FoldableUi.windowWidthDp(this);
    int curvePanelW = wideCurve ? FoldableLayout.editorPanelWidthDp(winDpCurve) : winDpCurve;
    int curveLabelW = UiPolishPolicy.sliderLabelWidthDp(curvePanelW);
    for (int i = 0; i < 3; i++) {
      final int idx = i;
      final float anchorX = anchors[i];
      LinearLayout row = horizontal();
      row.setGravity(Gravity.CENTER_VERTICAL);
      row.setClipChildren(false);
      row.setClipToPadding(false);
      TextView name = text(sliderLabels[i], AppStyle.TYPE_LABEL, INK);
      AppStyle.setTypeface(name, AppStyle.FONT_MEDIUM);
      name.setMaxLines(2);
      name.setEllipsize(android.text.TextUtils.TruncateAt.END);
      name.setIncludeFontPadding(false);
      name.setAutoSizeTextTypeUniformWithConfiguration(
          10, AppStyle.TYPE_LABEL, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
      name.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
      LinearLayout.LayoutParams nameLp =
          new LinearLayout.LayoutParams(
              dp(curveLabelW), dp(UiPolishPolicy.PLAY_EDITOR_SLIDER_ROW_H_DP));
      nameLp.setMarginEnd(dp(4));
      row.addView(name, nameLp);

      AdjustmentSeekBar bar = new AdjustmentSeekBar(this, neutralTrack);
      bar.setMax(span);
      bar.setDetentProgress(zeroProgress);
      bar.setContentDescription(sliderLabels[i]);
      row.addView(
          bar, new LinearLayout.LayoutParams(0, dp(UiPolishPolicy.PLAY_EDITOR_SLIDER_ROW_H_DP), 1f));

      TextView valView = text("0", 11, AppStyle.VALUE);
      valView.setTextSize(10.5f);
      LinearLayout.LayoutParams valLp = new LinearLayout.LayoutParams(-2, -2);
      valLp.setMarginStart(dp(4));
      row.addView(valView, valLp);

      initPlaySliderBadge(bar, valView, zeroProgress, false);
      attachSliderValueHighlight(bar, valView, row, sliderLabels[i]);
      zoneBars[i] = bar;
      zoneValues[i] = valView;
      controls.add(bar);
      LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
      if (i < 2) rowLp.bottomMargin = dp(wideCurve ? 8 : 5);
      editor.addView(row, rowLp);

      bar.setOnResetListener(
          () -> {
            if (exporting || activeImport != null || destroyed) return;
            if (holder[0].readAnchorSlider(anchorX) == 0) return;
            holder[0].applyAnchorSlider(anchorX, 0, true);
            syncing[0] = true;
            for (int j = 0; j < 3; j++) {
              if (zoneBars[j] == null || zoneValues[j] == null) continue;
              int v = holder[0].readAnchorSlider(anchors[j]);
              zoneBars[j].setProgressAnimated(v - CurveMath.SLIDER_MIN, AppMotion.SLIDER_RESET_MS);
              String formatted = CurveMath.formatSliderValue(v);
              zoneValues[j].setText(formatted);
              updatePlaySliderBadge(zoneValues[j], v != 0);
              if (Build.VERSION.SDK_INT >= 30) zoneBars[j].setStateDescription(formatted);
            }
            syncing[0] = false;
            refreshReset.run();
            set(key, holder[0].value());
            if (Haptics.enabled) {
              bar.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            }
            scheduleRender();
          });

      bar.setOnSeekBarChangeListener(
          new SeekBar.OnSeekBarChangeListener() {
            private String beforeJson;
            private boolean tracking;
            private boolean gradeWasEnabled;

            public void onProgressChanged(SeekBar b, int pos, boolean user) {
              if (!user || syncing[0] || destroyed || exporting || activeImport != null) return;
              int v = pos + CurveMath.SLIDER_MIN;
              holder[0].applyAnchorSlider(anchorX, v);
              String formatted = CurveMath.formatSliderValue(v);
              valView.setText(formatted);
              updatePlaySliderBadge(valView, v != 0);
              updatePlayScrubHud(formatted);
              if (Build.VERSION.SDK_INT >= 30) b.setStateDescription(formatted);
              syncing[0] = true;
              for (int j = 0; j < 3; j++) {
                if (j == idx || zoneBars[j] == null || zoneValues[j] == null) continue;
                int otherVal = holder[0].readAnchorSlider(anchors[j]);
                zoneBars[j].setProgress(otherVal - CurveMath.SLIDER_MIN);
                String otherFmt = CurveMath.formatSliderValue(otherVal);
                zoneValues[j].setText(otherFmt);
                updatePlaySliderBadge(zoneValues[j], otherVal != 0);
                if (Build.VERSION.SDK_INT >= 30) zoneBars[j].setStateDescription(otherFmt);
              }
              syncing[0] = false;
              refreshReset.run();
              if (!tracking) {
                set(key, holder[0].value());
                scheduleRender();
              }
            }

            public void onStartTrackingTouch(SeekBar b) {
              tracking = true;
              beforeJson = holder[0].value().toString();
              gradeWasEnabled = settings.optBoolean("grade_enabled", true);
            }

            public void onStopTrackingTouch(SeekBar b) {
              tracking = false;
              if (destroyed || exporting || activeImport != null) return;
              String afterJson = holder[0].value().toString();
              if (!afterJson.equals(beforeJson)) {
                set(key, holder[0].value());
                scheduleRender();
              } else if (!gradeWasEnabled && settings.optBoolean("grade_enabled", true)) {
                try {
                  settings.put("grade_enabled", false);
                } catch (JSONException ignored) {
                }
              }
            }
          });
    }

    curveReset.setOnClickListener(
        v -> {
          if (exporting || activeImport != null || destroyed || holder[0].isIdentity()) return;
          holder[0].resetToIdentity(true);
          set(key, holder[0].value());
          syncing[0] = true;
          for (int j = 0; j < 3; j++) {
            if (zoneBars[j] == null || zoneValues[j] == null) continue;
            zoneBars[j].setProgressAnimated(zeroProgress, AppMotion.SLIDER_RESET_MS);
            String formatted = CurveMath.formatSliderValue(0);
            zoneValues[j].setText(formatted);
            updatePlaySliderBadge(zoneValues[j], false);
            if (Build.VERSION.SDK_INT >= 30) zoneBars[j].setStateDescription(formatted);
          }
          syncing[0] = false;
          refreshReset.run();
          if (Haptics.enabled) {
            curveReset.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
          }
          scheduleRender();
        });

    syncSlidersFromCurve.run();
    showCurveHint();
  }

  private String dimensionsLabel() {
    if (fullWidth < 1 || fullHeight < 1) return "读取尺寸后显示";
    try {
      JSONObject d =
          new JSONObject(NativeEngine.dimensions(fullWidth, fullHeight, settings.toString()));
      return d.optInt("width") + " × " + d.optInt("height");
    } catch (JSONException e) {
      return "尺寸读取失败";
    }
  }

  private void editTextValue(View anchor, String key, String title, int limit, String allowed) {
    boolean dateKey = key.equals("date_text");
    Bitmap snap =
        dateKey
            ? PlayModalChrome.safeThumbnailSnapshot(developed != null ? developed : source, 320)
            : null;
    long ts = dateKey ? sourceMetadata.optLong("timestamp") : 0L;
    String exifDate = ts > 0L ? dateImprintText(new Date(ts)) : null;
    PickerDialogs.editText(
        this,
        anchor,
        dateKey,
        settings.optString(key),
        snap,
        settings.optString("date_color", "orange"),
        exifDate,
        value -> {
          set(key, value);
          scheduleRender();
          buildPanel();
        });
  }

  private final List<PresetStore.Preset> userPresets = new ArrayList<>();
  private boolean presetsLoaded;

  private File presetsFile() {
    return new File(getFilesDir(), "user_presets.json");
  }

  private LinearLayout buildPlayCeramicIconPill(int iconRes, String label, boolean active) {
    int fg = active ? GOLD : (AppStyle.isLight() ? 0xff4a505f : 0xffb8c0d0);
    LinearLayout pill = horizontal();
    pill.setGravity(Gravity.CENTER);
    pill.setPadding(dp(8), 0, dp(9), 0);
    pill.setClickable(true);
    pill.setFocusable(true);
    pill.setContentDescription(label);
    if (active) {
      GradientDrawable bg = AppStyle.shape(this, AppStyle.ACCENT_SOFT, 999f, false);
      bg.setStroke(Math.max(1, dp(0.9f)), AppStyle.ACCENT_BORDER);
      pill.setBackground(bg);
    } else {
      pill.setBackground(AppStyle.playOpticalCardShell(this, 999f));
      AppStyle.applyPlayElevation(pill, 1f, 2f);
    }
    ImageView ic = new ImageView(this);
    ic.setImageResource(iconRes);
    ic.setColorFilter(fg);
    ic.setScaleType(ImageView.ScaleType.FIT_CENTER);
    LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(12.5f), dp(12.5f));
    ilp.setMarginEnd(dp(4));
    pill.addView(ic, ilp);

    TextView tv = text(label, 11, fg);
    AppStyle.setTypeface(tv, AppStyle.FONT_SEMIBOLD);
    tv.setSingleLine(true);
    pill.addView(tv, new LinearLayout.LayoutParams(-2, -2));
    AppMotion.attachCardPress(pill, 0.95f);
    return pill;
  }

  private TextView buildPlayCeramicActionPill(String label, boolean active) {
    TextView tv = text(label, 11, active ? GOLD : (AppStyle.isLight() ? 0xff4a505f : 0xffb8c0d0));
    AppStyle.setTypeface(tv, AppStyle.FONT_SEMIBOLD);
    tv.setGravity(Gravity.CENTER);
    tv.setSingleLine(true);
    tv.setPadding(dp(10), 0, dp(10), 0);
    if (active) {
      GradientDrawable bg = AppStyle.shape(this, AppStyle.ACCENT_SOFT, 999f, false);
      bg.setStroke(Math.max(1, dp(0.9f)), AppStyle.ACCENT_BORDER);
      tv.setBackground(bg);
    } else {
      tv.setBackground(AppStyle.playOpticalCardShell(this, 999f));
      AppStyle.applyPlayElevation(tv, 1f, 2f);
    }
    return tv;
  }

  private void stylePlayOpticalActionRow(TextView btn) {
    float r = UiPolishPolicy.PLAY_BORDER_TRAY_R_DP;
    btn.setBackground(
        new android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(AppStyle.RIPPLE),
            AppStyle.playOpticalPanelWell(this, r),
            AppStyle.shape(this, Color.WHITE, r, false)));
    btn.setPadding(dp(14), 0, dp(14), 0);
  }

  private final class PlayBottomSheet {
    final Dialog dialog;
    final LinearLayout body;
    private final FloatingSheetHost[] hostRef;
    private final Runnable finishDismiss;
    private final boolean adjustResize;

    PlayBottomSheet(
        Dialog dialog,
        LinearLayout body,
        FloatingSheetHost[] hostRef,
        Runnable finishDismiss,
        boolean adjustResize) {
      this.dialog = dialog;
      this.body = body;
      this.hostRef = hostRef;
      this.finishDismiss = finishDismiss;
      this.adjustResize = adjustResize;
    }

    void show() {
      show(null);
    }

    void show(EditText initialFocus) {
      View sheetCard = body;
      if (adjustResize || initialFocus != null) {
        ScrollView scroll = new ScrollView(MainActivity.this);
        AppStyle.hideScrollBars(scroll);
        scroll.setFillViewport(false);
        AppStyle.surface(scroll, AppStyle.SURFACE, UiPolishPolicy.PLAY_SHEET_R_DP, true);
        scroll.setClipToOutline(true);
        body.setBackground(null);
        body.setElevation(0f);
        body.setClipToOutline(false);
        scroll.addView(body, new FrameLayout.LayoutParams(-1, -2));
        sheetCard = scroll;
      }
      FloatingSheetHost sheetHost = FloatingSheetHost.wrap(dialog, sheetCard, true, finishDismiss);
      hostRef[0] = sheetHost;
      dialog.setContentView(sheetHost);
      dialog.setOnDismissListener(d -> sheetHost.cancelAnimations());
      if (dialog.getWindow() != null) {
        if (initialFocus != null) {
          dialog
              .getWindow()
              .setSoftInputMode(
                  android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                      | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        } else if (adjustResize) {
          dialog
              .getWindow()
              .setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
      }
      dialog.show();
      sheetHost.configureWindow(dialog.getWindow());
      sheetHost.applyDefaultSize(
          MainActivity.this,
          FoldableLayout.exitConfirmMaxDp(FoldableUi.windowWidthDp(MainActivity.this)));
      sheetHost.animateEnter();
      if (initialFocus != null) {
        initialFocus.requestFocus();
        initialFocus.setSelection(initialFocus.getText().length());
        initialFocus.postDelayed(
            () -> {
              android.view.inputmethod.InputMethodManager imm =
                  (android.view.inputmethod.InputMethodManager)
                      getSystemService(INPUT_METHOD_SERVICE);
              if (imm != null) {
                imm.showSoftInput(
                    initialFocus, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
              }
            },
            80L);
      }
    }
  }

  private PlayBottomSheet createPlayBottomSheet(
      String titleText, String closeTag, int topPadDp, boolean adjustResize, boolean showClose) {
    final FloatingSheetHost[] hostRef = new FloatingSheetHost[1];
    class SheetDialog extends Dialog {
      SheetDialog() {
        super(MainActivity.this);
      }

      @Override
      public void dismiss() {
        View focused = getCurrentFocus();
        if (focused != null) {
          android.view.inputmethod.InputMethodManager imm =
              (android.view.inputmethod.InputMethodManager)
                  MainActivity.this.getSystemService(INPUT_METHOD_SERVICE);
          if (imm != null) imm.hideSoftInputFromWindow(focused.getWindowToken(), 0);
        }
        if (hostRef[0] != null && isShowing() && !hostRef[0].isDismissing()) {
          hostRef[0].dismissAnimated();
          return;
        }
        super.dismiss();
      }

      @Override
      public void cancel() {
        dismiss();
      }

      void finishDismissNow() {
        super.dismiss();
      }
    }
    SheetDialog dialog = new SheetDialog();
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
    Haptics.install(dialog.getWindow());
    dialog.setCanceledOnTouchOutside(true);

    LinearLayout body = vertical();
    AppStyle.surface(body, AppStyle.SURFACE, UiPolishPolicy.PLAY_SHEET_R_DP, true);
    body.setClipToOutline(true);
    body.setPadding(dp(20), dp(topPadDp), dp(20), dp(20));

    LinearLayout hdr = horizontal();
    hdr.setGravity(Gravity.CENTER_VERTICAL);
    TextView title = text(titleText, AppStyle.TYPE_HEADING, INK);
    title.setSingleLine(true);
    title.setEllipsize(android.text.TextUtils.TruncateAt.END);
    AppStyle.setTypeface(title, AppStyle.FONT_BOLD);
    title.setAccessibilityHeading(true);
    hdr.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
    if (showClose) {
      TextView closeBtn = PlayModalChrome.closeCircleButton(this, closeTag, dialog::dismiss);
      LinearLayout.LayoutParams closeLp =
          new LinearLayout.LayoutParams(
              dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP), dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP));
      closeLp.setMarginStart(dp(8));
      hdr.addView(closeBtn, closeLp);
    }
    body.addView(hdr, new LinearLayout.LayoutParams(-1, -2));
    return new PlayBottomSheet(dialog, body, hostRef, dialog::finishDismissNow, adjustResize);
  }

  private void buildPresetGallery(
      int thumbSize, int thumbGap, int labelHeight, int nameTopMargin, int cardHeight) {
    if (!presetsLoaded) {
      try {
        userPresets.addAll(PresetStore.load(presetsFile()));
        presetsLoaded = true;
      } catch (IOException | JSONException error) {
        add(editor, text("预设读取失败，已保留原文件", AppStyle.TYPE_MICRO, MUTED), -1, cardHeight);
        filmScrollRef = null;
        filmGridRef = null;
        thumbViewsRef = new ArrayList<>();
        thumbStocksRef = new ArrayList<>();
        return;
      }
    }
    boolean useGrid =
        wideEditor()
            && !panelCollapsed
            && FoldableLayout.editorFilmGridColumns(FoldableUi.windowWidthDp(this)) > 0;
    final List<ImageView> thumbViews = new ArrayList<>();
    final List<String> thumbStocks = new ArrayList<>();
    if (useGrid) {
      int gridCols = FoldableLayout.editorFilmGridColumns(FoldableUi.windowWidthDp(this));
      int panelInnerDp =
          Math.max(240, FoldableLayout.editorPanelWidthDp(FoldableUi.windowWidthDp(this)) - 32);
      int cellGapDp = 10;
      int gridThumbDp = Math.max(72, (panelInnerDp - cellGapDp * (gridCols - 1)) / gridCols);
      int totalItems = 1 + userPresets.size();
      LinearLayout grid = vertical();
      for (int rowStart = 0; rowStart < totalItems; rowStart += gridCols) {
        LinearLayout row = horizontal();
        row.setGravity(Gravity.TOP);
        for (int c = 0; c < gridCols; c++) {
          int idx = rowStart + c;
          if (idx >= totalItems) {
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, 1, 1f);
            if (c > 0) sp.leftMargin = dp(cellGapDp);
            row.addView(new View(this), sp);
            continue;
          }
          LinearLayout card =
              idx == 0
                  ? buildSavePresetCard(true, thumbSize, labelHeight, nameTopMargin)
                  : buildUserPresetCard(
                      userPresets.get(idx - 1),
                      true,
                      thumbSize,
                      labelHeight,
                      nameTopMargin,
                      thumbViews,
                      thumbStocks);
          LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
          if (c > 0) lp.leftMargin = dp(cellGapDp);
          row.addView(card, lp);
        }
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        if (rowStart > 0) rowLp.topMargin = dp(12);
        grid.addView(row, rowLp);
      }
      add(editor, grid, -1, -2);
      filmScrollRef = null;
      filmGridRef = grid;
      filmGridScrollRef = findAncestorScrollView(grid);
      thumbViewsRef = thumbViews;
      thumbStocksRef = thumbStocks;
      thumbStridePx = dp(gridThumbDp + cellGapDp);
      thumbSizePx = dp(gridThumbDp);
      if (!thumbViews.isEmpty()) grid.post(() -> fillGridThumbs(thumbViews, thumbStocks));
    } else {
      HorizontalScrollView rail = new HorizontalScrollView(this);
      AppStyle.hideScrollBars(rail);
      rail.setClipToPadding(false);
      LinearLayout cards = horizontal();
      cards.setPadding(0, 0, dp(12), 0);
      rail.addView(cards);

      LinearLayout addCard = buildSavePresetCard(false, thumbSize, labelHeight, nameTopMargin);
      LinearLayout.LayoutParams addLp =
          new LinearLayout.LayoutParams(dp(thumbSize), dp(cardHeight));
      addLp.rightMargin = dp(thumbGap);
      cards.addView(addCard, addLp);

      for (PresetStore.Preset p : userPresets) {
        LinearLayout card =
            buildUserPresetCard(
                p, false, thumbSize, labelHeight, nameTopMargin, thumbViews, thumbStocks);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(thumbSize), dp(cardHeight));
        lp.rightMargin = dp(thumbGap);
        cards.addView(card, lp);
      }
      add(editor, rail, -1, cardHeight);
      rail.setOnScrollChangeListener((v, x, y, ox, oy) -> categoryScrollX.put("预设", x));
      rail.post(
          () -> {
            rail.scrollTo(categoryScrollX.getOrDefault("预设", 0), 0);
            if (!thumbViews.isEmpty()) {
              fillVisibleThumbs(rail, thumbViews, thumbStocks, dp(thumbSize + thumbGap), dp(thumbSize));
            }
          });
      filmScrollRef = rail;
      filmGridRef = null;
      thumbViewsRef = thumbViews;
      thumbStocksRef = thumbStocks;
      thumbStridePx = dp(thumbSize + thumbGap);
      thumbSizePx = dp(thumbSize);
    }
  }

  private LinearLayout buildSavePresetCard(
      boolean squareGrid, int thumbSize, int labelHeight, int nameTopMargin) {
    LinearLayout card = vertical();
    card.setFocusable(true);
    card.setClickable(true);
    card.setGravity(Gravity.CENTER_HORIZONTAL);
    card.setTag("editor.preset.add");

    FrameLayout frame = squareGrid ? new SquareFrameLayout(this) : new FrameLayout(this);
    GradientDrawable dashed = new GradientDrawable();
    dashed.setCornerRadius(dp(14));
    dashed.setColor(AppStyle.isLight() ? 0xf0ffffff : 0xd8181b24);
    dashed.setStroke(dp(1.5f), AppStyle.isLight() ? 0x4414161d : 0x48ffffff, dp(5), dp(4));
    frame.setBackground(dashed);

    TextView plus = text("+", 22, GOLD);
    AppStyle.setTypeface(plus, AppStyle.FONT_MEDIUM);
    plus.setGravity(Gravity.CENTER);
    frame.addView(plus, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
    if (squareGrid) card.addView(frame, new LinearLayout.LayoutParams(-1, -2));
    else add(card, frame, thumbSize, thumbSize);

    TextView lbl = text("存为预设", AppStyle.TYPE_MICRO, GOLD);
    AppStyle.setTypeface(lbl, AppStyle.FONT_SEMIBOLD);
    lbl.setGravity(Gravity.CENTER);
    lbl.setSingleLine(true);
    lbl.setEllipsize(android.text.TextUtils.TruncateAt.END);
    LinearLayout.LayoutParams nlp =
        new LinearLayout.LayoutParams(-1, dp(squareGrid ? 20 : labelHeight));
    nlp.topMargin = dp(squareGrid ? 6 : nameTopMargin);
    card.addView(lbl, nlp);

    AppMotion.attachCardPress(card, 0.965f);
    card.setOnClickListener(v -> openSavePresetSheet());
    controls.add(card);
    return card;
  }

  private LinearLayout buildUserPresetCard(
      PresetStore.Preset preset,
      boolean squareGrid,
      int thumbSize,
      int labelHeight,
      int nameTopMargin,
      List<ImageView> thumbViews,
      List<String> thumbStocks) {
    boolean selected = preset.id.equals(activePresetId);
    String stockId = preset.filmStockId();
    Stock stock = FilmStockPolicy.isNone(stockId) ? NO_FILM_STOCK : findFilmStock(stockId);
    if (stock == null) stock = NO_FILM_STOCK;

    LinearLayout card = vertical();
    card.setSelected(selected);
    card.setFocusable(true);
    card.setClickable(true);
    card.setGravity(Gravity.CENTER_HORIZONTAL);

    FrameLayout frame = squareGrid ? new SquareFrameLayout(this) : new FrameLayout(this);
    ImageView thumb = new ImageView(this);
    styleFilmThumbContainer(frame, thumb, stock, selected);
    if (squareGrid) card.addView(frame, new LinearLayout.LayoutParams(-1, -2));
    else add(card, frame, thumbSize, thumbSize);

    TextView name = text(preset.name, AppStyle.TYPE_MICRO, selected ? GOLD : MUTED);
    styleFilmTileLabel(name, selected);
    name.setPadding(dp(2), 0, dp(2), 0);
    LinearLayout.LayoutParams nlp =
        new LinearLayout.LayoutParams(-1, dp(squareGrid ? 20 : labelHeight));
    nlp.topMargin = dp(squareGrid ? 6 : nameTopMargin);
    card.addView(name, nlp);

    AppMotion.attachCardPress(card, 0.965f);
    card.setOnClickListener(
        v -> {
          if (exporting || activeImport != null || destroyed) return;
          PresetStore.applyTo(preset, settings);
          defaults();
          activePresetId = preset.id;
          updateStockLabels();
          filmCategory = "预设";
          scheduleRender();
          buildPanel(true);
          showNotice("已应用预设 · " + preset.name);
        });
    card.setOnLongClickListener(
        v -> {
          Haptics.longPress(card);
          openPresetManageDialog(preset);
          return true;
        });
    controls.add(card);
    thumbViews.add(thumb);
    thumbStocks.add(stock.id);
    thumbTargets.put(stock.id, thumb);
    return card;
  }

  private TextView buildPlaySheetSummaryChip(String label, boolean accent) {
    TextView chip = text("", 11, accent ? GOLD : MUTED);
    chip.setText(label);
    AppStyle.setTypeface(chip, accent ? AppStyle.FONT_SEMIBOLD : AppStyle.FONT_MEDIUM);
    chip.setSingleLine(true);
    chip.setGravity(Gravity.CENTER);
    chip.setPadding(dp(10), dp(4), dp(10), dp(4));
    if (accent) {
      GradientDrawable bg =
          AppStyle.shape(this, !AppStyle.isLight() ? 0x26E8533A : 0x12D9381E, 10f, false);
      bg.setStroke(Math.max(1, dp(0.8f)), AppStyle.ACCENT_BORDER);
      chip.setBackground(bg);
    } else {
      chip.setBackground(AppStyle.shape(this, AppStyle.CONTROL, 10f, false));
    }
    return chip;
  }

  private LinearLayout buildPlayPresetRecipeChips(JSONObject src, boolean showBorderFlag) {
    LinearLayout row = horizontal();
    row.setGravity(Gravity.CENTER_VERTICAL);
    String filmId = src.optString("film_stock", FilmStockPolicy.NONE);
    int strength = (int) Math.round(src.optDouble("film_strength", 100.0));
    String display = filmDisplayName(filmId);
    String filmTag =
        FilmStockPolicy.isNone(filmId) || display.isEmpty()
            ? "原图"
            : (display + " · " + strength + "%");
    row.addView(buildPlaySheetSummaryChip(filmTag, true), new LinearLayout.LayoutParams(-2, -2));

    String sf = src.optString("soft_filter", "none");
    if (!"none".equals(sf) && !sf.isEmpty()) {
      String[] gradeLabels = {"1/8", "1/4", "1/2", "1", "2"};
      int g = Math.max(0, Math.min(4, src.optInt("soft_filter_grade", 1)));
      String sfName =
          switch (sf) {
            case "black_mist" -> "黑柔";
            case "white_mist" -> "白柔";
            case "glimmer" -> "微光";
            case "bloom" -> "柔晕";
            default -> sf;
          };
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
      lp.setMarginStart(dp(6));
      row.addView(buildPlaySheetSummaryChip(sfName + " " + gradeLabels[g], false), lp);
    }
    if (showBorderFlag) {
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
      lp.setMarginStart(dp(6));
      row.addView(buildPlaySheetSummaryChip("含边框与日期", false), lp);
    }
    return row;
  }

  private EditText buildPlayStyledNameField(
      LinearLayout container, String initialText, String hintText) {
    LinearLayout box = horizontal();
    box.setGravity(Gravity.CENTER_VERTICAL);
    box.setBackground(AppStyle.shape(this, AppStyle.FIELD, 14f, true));
    box.setPadding(dp(14), dp(4), dp(10), dp(4));

    EditText input = new EditText(this);
    AppStyle.field(input);
    AppStyle.setTypeface(input, AppStyle.FONT_MEDIUM);
    input.setTextSize(15f);
    input.setBackground(null);
    input.setPadding(0, dp(10), dp(8), dp(10));
    input.setSingleLine(true);
    input.setGravity(Gravity.CENTER_VERTICAL);
    input.setHint(hintText);
    input.setText(initialText);
    if (initialText != null) input.setSelection(initialText.length());
    input.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(28)});
    box.addView(input, new LinearLayout.LayoutParams(0, -2, 1f));

    TextView clearBtn = text("×", 12, MUTED);
    AppStyle.setTypeface(clearBtn, AppStyle.FONT_BOLD);
    clearBtn.setGravity(Gravity.CENTER);
    clearBtn.setBackground(AppStyle.shape(this, AppStyle.CONTROL, 12f, false));
    clearBtn.setContentDescription("清空");
    clearBtn.setVisibility(
        initialText == null || initialText.isEmpty() ? View.GONE : View.VISIBLE);
    clearBtn.setOnClickListener(
        v -> {
          input.setText("");
          input.requestFocus();
        });
    input.addTextChangedListener(
        new android.text.TextWatcher() {
          @Override
          public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

          @Override
          public void onTextChanged(CharSequence s, int start, int before, int count) {
            clearBtn.setVisibility(s == null || s.length() == 0 ? View.GONE : View.VISIBLE);
          }

          @Override
          public void afterTextChanged(android.text.Editable s) {}
        });
    box.addView(clearBtn, new LinearLayout.LayoutParams(dp(24), dp(24)));

    box.setMinimumHeight(dp(48));
    container.addView(box, new LinearLayout.LayoutParams(-1, -2));
    return input;
  }

  private void openSavePresetSheet() {
    if (exporting || activeImport != null || destroyed) return;
    PlayBottomSheet sheet =
        createPlayBottomSheet("保存为自定义预设", "preset.save.close", 22, true, false);
    Dialog dialog = sheet.dialog;
    LinearLayout body = sheet.body;
    gap(body, 12);

    HorizontalScrollView chipScroll = new HorizontalScrollView(this);
    AppStyle.hideScrollBars(chipScroll);
    chipScroll.addView(
        buildPlayPresetRecipeChips(settings, false), new FrameLayout.LayoutParams(-2, -2));
    body.addView(chipScroll, new LinearLayout.LayoutParams(-1, -2));
    gap(body, 16);

    TextView nameCaption = text("预设名称", AppStyle.TYPE_MICRO, MUTED);
    AppStyle.setTypeface(nameCaption, AppStyle.FONT_SEMIBOLD);
    add(body, nameCaption, -1, -2);
    gap(body, 6);

    String curDisplay = filmDisplayName(settings.optString("film_stock"));
    String defaultName = noFilm() || curDisplay.isEmpty() ? "原图调色预设" : (curDisplay + " 配方");
    EditText input = buildPlayStyledNameField(body, defaultName, "输入预设名称");
    gap(body, 14);

    LinearLayout borderCard = horizontal();
    borderCard.setGravity(Gravity.CENTER_VERTICAL);
    borderCard.setBackground(AppStyle.shape(this, AppStyle.CONTROL, 14f, false));
    borderCard.setPadding(dp(14), dp(11), dp(12), dp(11));
    TextView borderLbl = text("同时保存边框与日期印记", AppStyle.TYPE_LABEL, INK);
    AppStyle.setTypeface(borderLbl, AppStyle.FONT_MEDIUM);
    borderCard.addView(borderLbl, new LinearLayout.LayoutParams(0, -2, 1f));
    Switch includeBorderSw = new Switch(this);
    AppStyle.styleSwitch(includeBorderSw);
    includeBorderSw.setChecked(false);
    borderCard.addView(includeBorderSw, new LinearLayout.LayoutParams(-2, -2));
    borderCard.setOnClickListener(v -> includeBorderSw.setChecked(!includeBorderSw.isChecked()));
    body.addView(borderCard, new LinearLayout.LayoutParams(-1, -2));
    gap(body, 18);

    LinearLayout actions = horizontal();
    actions.setGravity(Gravity.CENTER_VERTICAL);
    TextView cancel = text("取消", AppStyle.TYPE_BODY, INK);
    AppStyle.setTypeface(cancel, AppStyle.FONT_MEDIUM);
    cancel.setGravity(Gravity.CENTER);
    cancel.setBackground(AppStyle.shape(this, AppStyle.CONTROL, 22f, false));
    AppMotion.attachCardPress(cancel, 0.96f);
    cancel.setOnClickListener(v -> dialog.dismiss());
    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(44), 1f);
    clp.setMarginEnd(dp(10));
    actions.addView(cancel, clp);

    TextView save = text("保存预设", AppStyle.TYPE_BODY, AppStyle.ON_PRIMARY);
    AppStyle.setTypeface(save, AppStyle.FONT_SEMIBOLD);
    save.setGravity(Gravity.CENTER);
    save.setBackground(AppStyle.shape(this, AppStyle.PRIMARY, 22f, false));
    AppMotion.attachCardPress(save, 0.96f);
    save.setOnClickListener(
        v -> {
          String name = input.getText().toString().trim();
          if (name.isEmpty()) {
            input.setError("请输入预设名称");
            return;
          }
          PresetStore.Preset created =
              PresetStore.captureFrom(
                  settings, name, includeBorderSw.isChecked(), System.currentTimeMillis());
          if (updatePresets(null, created)) {
            activePresetId = created.id;
            dialog.dismiss();
            showNotice("已保存预设 · " + created.name);
          } else {
            input.setError("保存失败，请重试");
          }
        });
    actions.addView(save, new LinearLayout.LayoutParams(0, dp(44), 1.35f));
    body.addView(actions, new LinearLayout.LayoutParams(-1, -2));

    sheet.show(input);
  }

  private void openPresetManageDialog(PresetStore.Preset preset) {
    if (preset == null || destroyed) return;
    PlayBottomSheet sheet =
        createPlayBottomSheet(preset.name, "preset.manage.close", 24, false, true);
    Dialog dialog = sheet.dialog;
    LinearLayout body = sheet.body;
    gap(body, 10);

    HorizontalScrollView chipScroll = new HorizontalScrollView(this);
    AppStyle.hideScrollBars(chipScroll);
    chipScroll.addView(
        buildPlayPresetRecipeChips(preset.params, preset.includeBorder),
        new FrameLayout.LayoutParams(-2, -2));
    body.addView(chipScroll, new LinearLayout.LayoutParams(-1, -2));
    gap(body, 16);

    LinearLayout applyRow = buildPlayPresetActionCard("应用此预设", false);
    applyRow.setOnClickListener(
        v -> {
          dialog.dismiss();
          if (exporting || activeImport != null || destroyed) return;
          PresetStore.applyTo(preset, settings);
          defaults();
          activePresetId = preset.id;
          updateStockLabels();
          filmCategory = "预设";
          scheduleRender();
          buildPanel(true);
          showNotice("已应用预设 · " + preset.name);
        });
    body.addView(applyRow, new LinearLayout.LayoutParams(-1, -2));
    gap(body, 10);

    LinearLayout renameRow = buildPlayPresetActionCard("重命名预设", false);
    renameRow.setOnClickListener(
        v -> {
          dialog.dismiss();
          body.postDelayed(() -> openRenamePresetSheet(preset), 120L);
        });
    body.addView(renameRow, new LinearLayout.LayoutParams(-1, -2));
    gap(body, 10);

    LinearLayout deleteRow = buildPlayPresetActionCard("删除预设", true);
    deleteRow.setOnClickListener(
        v -> {
          if (preset.id.equals(activePresetId)) activePresetId = null;
          updatePresets(preset, null);
          dialog.dismiss();
          showNotice("已删除预设");
        });
    body.addView(deleteRow, new LinearLayout.LayoutParams(-1, -2));

    sheet.show();
  }

  private LinearLayout buildPlayPresetActionCard(String label, boolean destructive) {
    LinearLayout card = horizontal();
    card.setGravity(Gravity.CENTER_VERTICAL);
    card.setPadding(dp(16), dp(13), dp(14), dp(13));
    if (destructive) {
      GradientDrawable bg =
          AppStyle.shape(this, !AppStyle.isLight() ? 0x20E8533A : 0x0FD9381E, 14f, false);
      bg.setStroke(Math.max(1, dp(0.85f)), AppStyle.ACCENT_BORDER);
      card.setBackground(bg);
    } else {
      card.setBackground(AppStyle.shape(this, AppStyle.CONTROL, 14f, false));
    }
    TextView tv = text(label, AppStyle.TYPE_BODY, destructive ? GOLD : INK);
    AppStyle.setTypeface(tv, AppStyle.FONT_SEMIBOLD);
    card.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));
    TextView arrow = text("›", 16, destructive ? GOLD : MUTED);
    AppStyle.setTypeface(arrow, AppStyle.FONT_MEDIUM);
    LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(-2, -2);
    aLp.setMarginStart(dp(8));
    card.addView(arrow, aLp);
    AppMotion.attachCardPress(card, 0.975f);
    return card;
  }

  private void openRenamePresetSheet(PresetStore.Preset preset) {
    if (preset == null || destroyed) return;
    PlayBottomSheet sheet =
        createPlayBottomSheet("重命名预设", "preset.rename.close", 22, true, false);
    Dialog dialog = sheet.dialog;
    LinearLayout body = sheet.body;
    gap(body, 14);

    TextView nameCaption = text("预设名称", AppStyle.TYPE_MICRO, MUTED);
    AppStyle.setTypeface(nameCaption, AppStyle.FONT_SEMIBOLD);
    add(body, nameCaption, -1, -2);
    gap(body, 6);

    EditText input = buildPlayStyledNameField(body, preset.name, "输入预设名称");
    gap(body, 18);

    LinearLayout actions = horizontal();
    actions.setGravity(Gravity.CENTER_VERTICAL);
    TextView cancel = text("取消", AppStyle.TYPE_BODY, INK);
    AppStyle.setTypeface(cancel, AppStyle.FONT_MEDIUM);
    cancel.setGravity(Gravity.CENTER);
    cancel.setBackground(AppStyle.shape(this, AppStyle.CONTROL, 22f, false));
    AppMotion.attachCardPress(cancel, 0.96f);
    cancel.setOnClickListener(v -> dialog.dismiss());
    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(44), 1f);
    clp.setMarginEnd(dp(10));
    actions.addView(cancel, clp);

    TextView save = text("保存", AppStyle.TYPE_BODY, AppStyle.ON_PRIMARY);
    AppStyle.setTypeface(save, AppStyle.FONT_SEMIBOLD);
    save.setGravity(Gravity.CENTER);
    save.setBackground(AppStyle.shape(this, AppStyle.PRIMARY, 22f, false));
    AppMotion.attachCardPress(save, 0.96f);
    save.setOnClickListener(
        v -> {
          String name = input.getText().toString().trim();
          if (name.isEmpty()) {
            input.setError("请输入预设名称");
            return;
          }
          PresetStore.Preset next =
              new PresetStore.Preset(
                  preset.id,
                  PresetStore.sanitizeName(name),
                  preset.createdAt,
                  preset.includeBorder,
                  preset.params);
          if (updatePresets(preset, next)) dialog.dismiss();
          else input.setError("保存失败，请重试");
        });
    actions.addView(save, new LinearLayout.LayoutParams(0, dp(44), 1.35f));
    body.addView(actions, new LinearLayout.LayoutParams(-1, -2));

    sheet.show(input);
  }

  private boolean updatePresets(PresetStore.Preset old, PresetStore.Preset next) {
    List<PresetStore.Preset> changed = new ArrayList<>(userPresets);
    if (old == null) changed.add(0, next);
    else if (next == null) changed.remove(old);
    else changed.set(changed.indexOf(old), next);
    if (!PresetStore.save(presetsFile(), changed)) {
      showNotice("未能保存预设");
      return false;
    }
    if (old == null) categoryScrollX.put("预设", 0);
    userPresets.clear();
    userPresets.addAll(changed);
    buildPanel();
    return true;
  }

  private static final int REQUEST_HALF_FRAME = 43;
  private int halfFrameTicket, halfFrameLoad;
  private boolean choosingHalfFrame;

  private boolean halfFrame() {
    return "half_frame".equals(settings.optString("composite_mode"));
  }

  private File halfFrameFile(JSONObject recipe) {
    String id = recipe.optString("half_frame_photo");
    if (!id.matches("[0-9a-f-]{36}")) return null;
    return new File(new File(getFilesDir(), "half_frames"), id + ".jpg");
  }

  // Keep files referenced by saved edits, the undo-safe library backup and the clipboard.
  // Only sweep on startup, before the new editor session starts producing temporary recipes.
  private void sweepHalfFrameFiles() {
    File root = getFilesDir();
    File[] images = new File(root, "half_frames").listFiles((dir, name) -> name.endsWith(".jpg"));
    if (images == null || images.length == 0) return;
    long cutoff = System.currentTimeMillis() - 86_400_000L;
    Set<String> used = new HashSet<>();
    java.util.regex.Pattern id = java.util.regex.Pattern.compile("[0-9a-f-]{36}");
    try {
      for (File index : new File[] {LibraryRepository.primaryFile(root), LibraryRepository.backupFile(root)}) {
        if (!index.exists()) continue;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
            new FileInputStream(index), StandardCharsets.UTF_8))) {
          String line;
          while ((line = in.readLine()) != null) {
            java.util.regex.Matcher match = id.matcher(line);
            while (match.find()) used.add(match.group() + ".jpg");
          }
        }
      }
    } catch (IOException unreadable) {
      return;
    }
    String current = prefs.getString("settings", "") + prefs.getString("edit_clipboard", "");
    for (File file : images) {
      String name = file.getName();
      if (name.length() == 40 && file.lastModified() < cutoff && !used.contains(name)
          && !current.contains(name.substring(0, 36))) deleteTempFile(file);
    }
  }

  private void buildHalfFrame() {
    LinearLayout row = horizontal();
    row.setGravity(Gravity.CENTER_VERTICAL);
    TextView title = text("半格拼图", AppStyle.TYPE_LABEL, INK);
    AppStyle.setTypeface(title, AppStyle.FONT_BOLD);
    row.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    Switch toggle = new Switch(this);
    AppStyle.styleSwitch(toggle);
    toggle.setContentDescription("半格拼图");
    toggle.setChecked(halfFrame());
    toggle.setOnCheckedChangeListener((v, on) -> {
      ++halfFrameTicket;
      choosingHalfFrame = false;
      set("composite_mode", on ? "half_frame" : "single");
      scheduleRender();
      buildPanel(true);
    });
    controls.add(toggle);
    row.addView(toggle, new LinearLayout.LayoutParams(-2, dp(44)));
    add(editor, row, -1, 44);
    if (!halfFrame()) return;

    boolean swap = settings.optBoolean("half_frame_swap");
    File file = halfFrameFile(settings);
    boolean ready = file != null && file.isFile();
    String divider = settings.optString("half_frame_divider", "black");
    String[] labels = {
        choosingHalfFrame ? "读取中…" : (ready ? "换" : "选") + (swap ? "左图" : "右图"),
        "左右互换", "none".equals(divider) ? "无中缝" : "white".equals(divider) ? "白中缝" : "黑中缝"};
    LinearLayout actions = horizontal();
    for (int i = 0; i < labels.length; ++i) {
      TextView action = button(labels[i], i == 0 ? GOLD : INK, AppStyle.CONTROL);
      action.setTextSize(AppStyle.TYPE_LABEL);
      stylePlayOpticalActionRow(action);
      action.setPadding(dp(6), 0, dp(6), 0);
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1);
      if (i > 0) lp.leftMargin = dp(6);
      actions.addView(action, lp);
      final int index = i;
      action.setOnClickListener(v -> {
        if (index == 0) {
          if (!choosingHalfFrame) chooseHalfFrame();
          return;
        }
        if (index == 1) set("half_frame_swap", !swap);
        else set("half_frame_divider", "black".equals(divider) ? "white" :
            "white".equals(divider) ? "none" : "black");
        scheduleRender();
        buildPanel(true);
      });
    }
    add(editor, actions, -1, 42);
    gap(editor, 10);
    slider(editor, "half_frame_ev_a", "左格曝光", -2, 2, .1, " EV");
    slider(editor, "half_frame_ev_b", "右格曝光", -2, 2, .1, " EV");
  }

  private void chooseHalfFrame() {
    halfFrameLoad = frameLoadTicket;
    if (library.isEmpty()) {
      pickHalfFrameAlbum();
      return;
    }
    ArrayList<EditorPhotoStrip.Photo> photos = new ArrayList<>();
    for (Frame frame : library) {
      photos.add(new EditorPhotoStrip.Photo(frame.id, PhotoLabels.title(frame.name),
          new File(new File(getFilesDir(), "thumbnails"), frame.id + ".jpg"), new File(frame.path)));
    }
    PlayBottomSheet sheet =
        createPlayBottomSheet("选择半格照片", "half_frame.pick.close", 22, false, true);
    Dialog dialog = sheet.dialog;
    LinearLayout body = sheet.body;
    gap(body, 14);
    EditorPhotoStrip strip = new EditorPhotoStrip(this, id -> {
      Frame frame = findFrame(id);
      dialog.dismiss();
      if (frame != null) loadHalfFrame(new File(frame.path), null);
    });
    add(body, strip, -1, 72);
    gap(body, 16);
    TextView albumBtn = text("从相册选择", AppStyle.TYPE_BODY, AppStyle.ON_PRIMARY);
    AppStyle.setTypeface(albumBtn, AppStyle.FONT_SEMIBOLD);
    albumBtn.setGravity(Gravity.CENTER);
    albumBtn.setBackground(AppStyle.shape(this, AppStyle.PRIMARY, 22f, false));
    AppMotion.attachCardPress(albumBtn, 0.96f);
    albumBtn.setOnClickListener(
        v -> {
          dialog.dismiss();
          pickHalfFrameAlbum();
        });
    body.addView(albumBtn, new LinearLayout.LayoutParams(-1, dp(44)));
    dialog.setOnDismissListener(d -> strip.close());
    sheet.show();
    strip.setPhotos(photos, "", false);
  }

  private void pickHalfFrameAlbum() {
    gallerySheet = new GallerySheet(this, 1, new GallerySheet.Listener() {
      public void importPhotos(List<GalleryPhotos.Photo> photos) {
        if (!photos.isEmpty()) loadHalfFrame(null, photos.get(0).uri);
      }
      public void permission() { requestGalleryPermission(); }
      public void files() {
        try {
          startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
              .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQUEST_HALF_FRAME);
        } catch (ActivityNotFoundException missing) {
          showNotice("没有可用的文件选择器");
        }
      }
    });
    gallerySheet.show();
    if (GalleryPhotos.access(this) == GalleryPhotos.Access.NONE
        && !prefs.getBoolean("gallery_permission_requested", false)) requestGalleryPermission();
  }

  private void loadHalfFrame(File source, Uri uri) {
    if (halfFrameLoad != frameLoadTicket || !halfFrame() || destroyed) return;
    int ticket = ++halfFrameTicket;
    int load = frameLoadTicket;
    choosingHalfFrame = true;
    buildPanel(true);
    worker.execute(() -> {
      String id = UUID.randomUUID().toString();
      File dir = new File(getFilesDir(), "half_frames");
      File output = new File(dir, id + ".jpg");
      File temp = null;
      Bitmap bitmap = null;
      boolean saved = false;
      try {
        File input = source;
        if (uri != null) {
          input = temp = File.createTempFile("half-", ".img", getCacheDir());
          try (InputStream in = getContentResolver().openInputStream(uri);
              OutputStream out = new FileOutputStream(temp)) {
            if (in == null) throw new IOException("无法读取照片");
            copy(in, out);
          }
        }
        // readPhoto uses ImageDecoder's EXIF transform or RasterDecoder's TAG_ORIENTATION fallback.
        bitmap = readPhoto(input, 2048).bitmap;
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法保存照片");
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(output))) {
          if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)) throw new IOException("编码失败");
        }
        saved = true;
      } catch (IOException | RuntimeException | OutOfMemoryError ex) {
        android.util.Log.w("SpektraLensAndroid", "Half-frame decode failed", ex);
      } finally {
        deleteTempFile(temp);
        Bitmaps.release(bitmap);
      }
      boolean success = saved;
      main.post(() -> {
        if (ticket == halfFrameTicket) choosingHalfFrame = false;
        if (destroyed || ticket != halfFrameTicket || load != frameLoadTicket || !halfFrame()) {
          deleteTempFile(output);
          return;
        }
        if (success) {
          set("half_frame_photo", id);
          scheduleRender();
        } else {
          deleteTempFile(output);
          showNotice("无法读取这张照片，请重新选择");
        }
        if (selectedTab == 4) buildPanel(true);
      });
    });
  }

  private void buildFramePanel() {
    FrameStyle style = FrameStyle.fromId(settings.optString("edge_style"));
    boolean wideRail = wideEditor() && !panelCollapsed;

    // 上区：日期水印。开关、实时数值和快捷条先出现，边框画廊在下。
    LinearLayout dateHdr = horizontal();
    dateHdr.setTag("editor.frame.date.header");
    TextView dateTitle = text("日期水印", wideRail ? AppStyle.TYPE_BODY : AppStyle.TYPE_LABEL, INK);
    AppStyle.setTypeface(dateTitle, AppStyle.FONT_BOLD);
    dateHdr.addView(dateTitle, new LinearLayout.LayoutParams(-2, -2));
    boolean dateWhite = "white".equals(settings.optString("date_color", "orange"));
    TextView dateValue =
        text(settings.optString("date_text"), 10, dateWhite ? 0xfff2e8d8 : 0xffffa84c);
    AppStyle.setNumericTypeface(dateValue);
    AppStyle.setTypeface(dateValue, AppStyle.FONT_BOLD);
    dateValue.setSingleLine(true);
    dateValue.setPadding(dp(8), dp(3), dp(8), dp(3));
    GradientDrawable dateBg =
        AppStyle.shape(this, AppStyle.isLight() ? 0xff18191e : AppStyle.CONTROL, 6f, false);
    dateBg.setStroke(
        Math.max(1, dp(.6f)), AppStyle.isLight() ? 0x28ffffff : AppStyle.OUTLINE);
    dateValue.setBackground(dateBg);
    dateValue.setOnClickListener(
        v -> editTextValue(v, "date_text", "日期文字", 24, "支持数字、空格、撇号、句点和逗号，最多 24 字符"));
    LinearLayout.LayoutParams dateValueLp = new LinearLayout.LayoutParams(-2, -2);
    dateValueLp.leftMargin = dp(8);
    dateHdr.addView(dateValue, dateValueLp);
    dateHdr.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
    Switch dateSw = new Switch(this);
    AppStyle.styleSwitch(dateSw);
    dateSw.setTag("editor.frame.date");
    dateSw.setContentDescription("日期水印");
    dateSw.setChecked(settings.optBoolean("date_enabled", false));
    controls.add(dateSw);
    dateSw.setOnCheckedChangeListener(
        (view, enabled) -> {
          set("date_enabled", enabled);
          scheduleRender();
        });
    dateHdr.addView(dateSw, new LinearLayout.LayoutParams(-2, -2));
    add(editor, dateHdr, -1, wideRail ? 32 : 30);
    gap(editor, wideRail ? 12 : 8);

    LinearLayout dateBar = horizontal();
    dateBar.setGravity(Gravity.CENTER_VERTICAL);
    String curColor = settings.optString("date_color", "orange");
    String[] colorIds = {"orange", "white"};
    int[] colorHex = {0xffd65528, 0xffece4d6};
    for (int i = 0; i < colorIds.length; i++) {
      final String colorId = colorIds[i];
      boolean on = colorId.equals(curColor);
      View dot = new View(this);
      GradientDrawable dotBg = new GradientDrawable();
      dotBg.setShape(GradientDrawable.OVAL);
      dotBg.setColor(colorHex[i]);
      dotBg.setStroke(
          dp(on ? 2f : 1f),
          on ? INK : (AppStyle.isLight() ? 0x44000000 : AppStyle.OUTLINE));
      dot.setBackground(dotBg);
      dot.setContentDescription(i == 0 ? "琥珀橙" : "暖白");
      dot.setOnClickListener(
          v -> {
            set("date_color", colorId);
            if (!settings.optBoolean("date_enabled", false)) set("date_enabled", true);
            scheduleRender();
            buildPanel(true);
          });
      controls.add(dot);
      LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(22), dp(22));
      if (i > 0) dlp.leftMargin = dp(6);
      dateBar.addView(dot, dlp);
    }

    View dateSep = new View(this);
    dateSep.setBackgroundColor(AppStyle.OUTLINE);
    LinearLayout.LayoutParams dateSepLp = new LinearLayout.LayoutParams(Math.max(1, dp(.75f)), dp(14));
    dateSepLp.leftMargin = dp(8);
    dateSepLp.rightMargin = dp(8);
    dateBar.addView(dateSep, dateSepLp);

    String curCorner = settings.optString("date_corner", "bottom_right");
    String[] cornerIds = {"bottom_right", "bottom_left", "top_right", "top_left"};
    String[] cornerGlyphs = {"↘", "↙", "↗", "↖"};
    String[] cornerDesc = {"右下", "左下", "右上", "左上"};
    for (int i = 0; i < cornerIds.length; i++) {
      final String cornerId = cornerIds[i];
      boolean on = cornerId.equals(curCorner);
      TextView cb = text(cornerGlyphs[i], 11, on ? GOLD : MUTED);
      AppStyle.setTypeface(cb, AppStyle.FONT_BOLD);
      cb.setGravity(Gravity.CENTER);
      cb.setContentDescription(cornerDesc[i]);
      GradientDrawable cbBg = AppStyle.shape(this, on ? AppStyle.ACCENT_SOFT : AppStyle.CONTROL, 8f, false);
      cbBg.setStroke(Math.max(1, dp(on ? 1.25f : .75f)), on ? GOLD : AppStyle.OUTLINE);
      cb.setBackground(cbBg);
      cb.setOnClickListener(
          v -> {
            set("date_corner", cornerId);
            if (!settings.optBoolean("date_enabled", false)) set("date_enabled", true);
            scheduleRender();
            buildPanel(true);
          });
      controls.add(cb);
      LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(26), dp(26));
      if (i > 0) clp.leftMargin = dp(4);
      dateBar.addView(cb, clp);
    }

    dateBar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
    TextView fineBtn =
        buildPlayCeramicActionPill(wideRail ? "字号/亮度" : "字号与亮度", dateFineOpen);
    fineBtn.setOnClickListener(
        v -> {
          dateFineOpen = !dateFineOpen;
          buildPanel(true);
          animatePanel();
        });
    controls.add(fineBtn);
    add(dateBar, fineBtn, -2, wideRail ? 30 : 28);
    add(editor, dateBar, -1, wideRail ? 32 : 30);

    if (dateFineOpen) {
      gap(editor, wideRail ? 12 : 8);
      slider(editor, "date_size", "日期字号", .5, 3, .1, " ×");
      slider(editor, "date_intensity", "日期亮度", .1, 2, .05, " ×");
      if (sourceMetadata.optLong("timestamp") > 0) {
        TextView shot = button("使用原片拍摄日期", GOLD, AppStyle.CONTROL);
        shot.setTextSize(AppStyle.TYPE_LABEL);
        shot.setMinHeight(0);
        stylePlayOpticalActionRow(shot);
        shot.setOnClickListener(
            v -> {
              set("date_text", dateImprintText(new Date(sourceMetadata.optLong("timestamp"))));
              scheduleRender();
              buildPanel(true);
            });
        add(editor, shot, -1, 36);
      }
    }

    gap(editor, wideRail ? 14 : 10);
    rule(editor);
    gap(editor, wideRail ? 14 : 10);

    buildHalfFrame();
    gap(editor, 6);
    // 下区：边框样式与实时当前照片画廊。
    LinearLayout header = horizontal();
    header.setTag("editor.frame.card");
    header.setGravity(Gravity.CENTER_VERTICAL);
    TextView title = text("边框样式", AppStyle.TYPE_LABEL, INK);
    AppStyle.setTypeface(title, AppStyle.FONT_BOLD);
    add(header, title, -2, -2);
    TextView currentStyle =
        text(style.label, AppStyle.TYPE_MICRO, style == FrameStyle.NONE ? MUTED : GOLD);
    currentStyle.setTag("editor.frame.current_style");
    AppStyle.setTypeface(
        currentStyle, style == FrameStyle.NONE ? AppStyle.FONT_REGULAR : AppStyle.FONT_SEMIBOLD);
    currentStyle.setGravity(Gravity.END);
    currentStyle.setSingleLine(true);
    currentStyle.setEllipsize(android.text.TextUtils.TruncateAt.END);
    LinearLayout.LayoutParams familyLayout = new LinearLayout.LayoutParams(0, -2, 1);
    familyLayout.setMarginStart(dp(8));
    header.addView(currentStyle, familyLayout);
    frameCurrentStyleView = currentStyle;
    boolean hasBorderParams = style != FrameStyle.NONE && (!style.filmCard() || style.film());
    if (hasBorderParams) {
      String paramLabel =
          style.film() ? "宽 / 编号" : (style == FrameStyle.INSTANT ? "宽 / 文字" : "边框宽度");
      TextView adjBtn = buildPlayCeramicActionPill(paramLabel, borderAdjustOpen);
      adjBtn.setOnClickListener(
          v -> {
            borderAdjustOpen = !borderAdjustOpen;
            buildPanel(true);
            animatePanel();
          });
      controls.add(adjBtn);
      LinearLayout.LayoutParams adjLp = new LinearLayout.LayoutParams(-2, dp(wideRail ? 30 : 28));
      adjLp.setMarginStart(dp(8));
      header.addView(adjBtn, adjLp);
    }
    add(editor, header, -1, -2);
    if (borderAdjustOpen && hasBorderParams) gap(editor, wideRail ? 10 : 8);

    LinearLayout widthSection = vertical();
    if (borderAdjustOpen) {
      slider(widthSection, "edge_amount", "边框宽度", 2, 15, .5, " %");
      frameWidthSection = widthSection;
      add(editor, widthSection, -1, -2);
    }

    LinearLayout numberSection = vertical();
    if (borderAdjustOpen) {
      slider(numberSection, "edge_frame_number", "底片编号", 1, 99, 1, "");
      frameNumberSection = numberSection;
      add(editor, numberSection, -1, -2);
    }

    LinearLayout captionSection = vertical();
    if (borderAdjustOpen) {
      TextView caption =
          button("相纸文字  " + settings.optString("edge_caption", "添加英文或数字"), INK, AppStyle.CONTROL);
      stylePlayOpticalActionRow(caption);
      add(captionSection, caption, -1, 39);
      gap(captionSection, 8);
      caption.setOnClickListener(
          v -> editTextValue(v, "edge_caption", "相纸文字", 42, "支持英文、数字、空格及 - . /，最多 42 字符"));
      frameCaptionSection = captionSection;
      add(editor, captionSection, -1, -2);
    }

    gap(editor, wideRail ? 12 : 10);
    addFrameStyleCards(editor, style);
    syncFrameControlVisibility(style);
  }

  private void syncFrameControlVisibility(FrameStyle style) {
    boolean resizable = style != FrameStyle.NONE && !style.filmCard();
    if (frameWidthSection != null) {
      frameWidthSection.setVisibility(resizable ? View.VISIBLE : View.GONE);
    }
    if (frameNumberSection != null) {
      frameNumberSection.setVisibility(style.film() ? View.VISIBLE : View.GONE);
    }
    if (frameCaptionSection != null) {
      frameCaptionSection.setVisibility(style == FrameStyle.INSTANT ? View.VISIBLE : View.GONE);
    }
  }

  private void addFrameStyleCards(LinearLayout parent, FrameStyle selected) {
    // Ordered by darkroom mental model: None -> Paper/Instant (free export) -> 35mm ->
    // Medium/Large format -> Archive cards.
    FrameStyle[] styles = EDGE_STYLES;
    edgeSlots.clear();

    // 边框卡与胶片卡同一体积语言：68dp 宽、卡+名字总高约 101dp。
    int trayWDp = 68, trayHDp = 82;
    int tileW = dp(trayWDp);
    int tileH = dp(trayHDp);

    int widthDp = FoldableUi.windowWidthDp(this);
    int borderGridCols =
        wideEditor() && !panelCollapsed ? FoldableLayout.editorBorderGridColumns(widthDp) : 0;
    if (borderGridCols > 0) {
      int panelWidthDp = FoldableLayout.editorPanelWidthDp(widthDp);
      int panelInnerDp = Math.max(216, (panelWidthDp > 0 ? panelWidthDp : Math.min(336, widthDp / 2)) - 32);
      int cellGapDp = 8;
      int gridTileWDp = Math.max(68, (panelInnerDp - cellGapDp * (borderGridCols - 1)) / borderGridCols);
      int gridTileHDp = Math.round(gridTileWDp * ((float) trayHDp / trayWDp));
      int gridTileW = dp(gridTileWDp);
      int gridTileH = dp(gridTileHDp);
      LinearLayout grid = vertical();
      grid.setTag("editor.frame.styles");
      for (int rowStart = 0; rowStart < styles.length; rowStart += borderGridCols) {
        LinearLayout row = horizontal();
        row.setGravity(Gravity.TOP);
        for (int c = 0; c < borderGridCols; c++) {
          int idx = rowStart + c;
          LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(0, -2, 1f);
          if (c > 0) cellLp.leftMargin = dp(cellGapDp);
          if (idx >= styles.length) {
            row.addView(new View(this), cellLp);
            continue;
          }
          FrameStyle style = styles[idx];
          LinearLayout tile =
              buildFrameStyleTile(
                  style,
                  selected,
                  gridTileW,
                  gridTileH,
                  true,
                  () -> applyFrameSelection(style, null, null, -1));
          row.addView(tile, cellLp);
        }
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        if (rowStart > 0) rowLp.topMargin = dp(12);
        grid.addView(row, rowLp);
      }
      add(parent, grid, -1, -2);
      pumpEdgeThumbs();
      return;
    }

    // Full-bleed horizontal gallery extending to the panel card edges with soft edge fade scrims.
    HorizontalScrollView scroll = new HorizontalScrollView(this);
    scroll.setTag("editor.frame.styles");
    AppStyle.hideScrollBars(scroll);
    scroll.setClipToPadding(false);
    scroll.setPadding(dp(16), dp(2), dp(16), dp(4));

    // Lock FrameLayout height to the scroll strip's natural height so MATCH_PARENT fade overlays
    // cannot expand to fill the ScrollView viewport when fillViewport=true triggers on shorter
    // panels (e.g. border styles without extra sliders).
    FrameLayout galleryShell =
        new FrameLayout(this) {
          @Override
          protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            measureChildWithMargins(scroll, widthMeasureSpec, 0, MeasureSpec.UNSPECIFIED, 0);
            int stripHeight = scroll.getMeasuredHeight();
            super.onMeasure(
                widthMeasureSpec, MeasureSpec.makeMeasureSpec(stripHeight, MeasureSpec.EXACTLY));
          }
        };
    galleryShell.setClipChildren(false);
    galleryShell.setClipToPadding(false);

    LinearLayout row = horizontal();
    row.setGravity(Gravity.CENTER_VERTICAL);
    scroll.addView(row, new FrameLayout.LayoutParams(-2, -2));

    int selectedIndex = 0;
    for (int i = 0; i < styles.length; i++) {
      final int index = i;
      final FrameStyle style = styles[i];
      if (style == selected) selectedIndex = i;
      LinearLayout tile =
          buildFrameStyleTile(
              style,
              selected,
              tileW,
              tileH,
              false,
              () -> applyFrameSelection(style, scroll, row, index));
      LinearLayout.LayoutParams tileLayout = new LinearLayout.LayoutParams(tileW, -2);
      if (i > 0) tileLayout.setMarginStart(dp(10));
      row.addView(tile, tileLayout);
    }

    galleryShell.addView(scroll, new FrameLayout.LayoutParams(-1, -2));

    int fadeW = dp(18);
    View leftFade = new View(this);
    leftFade.setBackground(
        new GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            new int[] {AppStyle.withAlpha(AppStyle.BG, .94f), Color.TRANSPARENT}));
    leftFade.setClickable(false);
    leftFade.setFocusable(false);
    leftFade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    leftFade.setAlpha(0f);
    galleryShell.addView(leftFade, new FrameLayout.LayoutParams(fadeW, -1, Gravity.START));

    View rightFade = new View(this);
    rightFade.setBackground(
        new GradientDrawable(
            GradientDrawable.Orientation.RIGHT_LEFT,
            new int[] {AppStyle.withAlpha(AppStyle.BG, .94f), Color.TRANSPARENT}));
    rightFade.setClickable(false);
    rightFade.setFocusable(false);
    rightFade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    rightFade.setAlpha(0f);
    galleryShell.addView(rightFade, new FrameLayout.LayoutParams(fadeW, -1, Gravity.END));

    final float rampPx = Math.max(1f, dp(24));
    final Runnable updateFades =
        () -> {
          int x = scroll.getScrollX();
          int maxScroll =
              Math.max(
                  0,
                  row.getWidth()
                      + scroll.getPaddingLeft()
                      + scroll.getPaddingRight()
                      - scroll.getWidth());
          float la = Math.min(1f, Math.max(0f, x / rampPx));
          float ra = Math.min(1f, Math.max(0f, (maxScroll - x) / rampPx));
          leftFade.setAlpha(la);
          rightFade.setAlpha(ra);
        };

    final int currentIndex = selectedIndex;
    final boolean[] restored = {false};
    scroll.setOnScrollChangeListener(
        (v, x, y, oldX, oldY) -> {
          if (restored[0]) frameStyleScrollX = x;
          updateFades.run();
        });
    scroll.post(
        () -> {
          if (destroyed) return;
          restoreFrameStylePosition(scroll, row, currentIndex);
          restored[0] = true;
          updateFades.run();
        });

    LinearLayout.LayoutParams shellLp = new LinearLayout.LayoutParams(-1, -2);
    shellLp.leftMargin = -dp(16);
    shellLp.rightMargin = -dp(16);
    parent.addView(galleryShell, shellLp);
    pumpEdgeThumbs();
  }

  private void applyFrameSelection(
      FrameStyle style, HorizontalScrollView scroll, LinearLayout row, int index) {
    FrameStyle current = FrameStyle.fromId(settings.optString("edge_style"));
    if (style == current || exporting || activeImport != null) return;

    if (scroll != null && row != null && index >= 0 && index < row.getChildCount()) {
      int viewport = scroll.getWidth();
      int padLeft = scroll.getPaddingLeft();
      int padRight = scroll.getPaddingRight();
      int total = row.getChildCount();
      if (viewport > 0) {
        int base = scroll.getScrollX();
        int first = 0;
        for (int c = 0; c < total; c++) {
          if (padLeft + row.getChildAt(c).getRight() > base + padLeft + 1) {
            first = c;
            break;
          }
        }
        int last = total - 1;
        int rightEdge = base + viewport - padRight;
        for (int c = total - 1; c >= 0; c--) {
          if (padLeft + row.getChildAt(c).getLeft() < rightEdge - 1) {
            last = c;
            break;
          }
        }
        int target = base;
        if (index == first && index > 0) {
          target = Math.min(base, row.getChildAt(index - 1).getLeft());
        } else if (index == last && index < total - 1) {
          target =
              Math.max(
                  base,
                  padLeft + row.getChildAt(index + 1).getRight() + padRight - viewport);
        }
        View clicked = row.getChildAt(index);
        if (clicked.getLeft() < target) target = clicked.getLeft();
        else if (padLeft + clicked.getRight() + padRight > target + viewport) {
          target = padLeft + clicked.getRight() + padRight - viewport;
        }
        int maxScroll = Math.max(0, row.getWidth() + padLeft + padRight - viewport);
        frameStyleScrollX = Math.max(0, Math.min(target, maxScroll));
        if (frameStyleScrollX != base) scroll.smoothScrollTo(frameStyleScrollX, 0);
      }
    }

    set("edge_style", style.id);
    for (EdgeSlot slot : edgeSlots) {
      boolean active = slot.style == style;
      slot.tile.setSelected(active);
      styleFrameTray(slot.tray, active);
      slot.label.setTextColor(active ? GOLD : MUTED);
      AppStyle.setTypeface(slot.label, active ? AppStyle.FONT_SEMIBOLD : AppStyle.FONT_REGULAR);
    }
    if (frameCurrentStyleView != null) {
      frameCurrentStyleView.setText(style.label);
      frameCurrentStyleView.setTextColor(style == FrameStyle.NONE ? MUTED : GOLD);
      AppStyle.setTypeface(
          frameCurrentStyleView,
          style == FrameStyle.NONE ? AppStyle.FONT_REGULAR : AppStyle.FONT_SEMIBOLD);
    }
    syncFrameControlVisibility(style);
    if (panel != null) panel.post(this::updatePanelFade);
    scheduleRender();
  }

  private void restoreFrameStylePosition(
      HorizontalScrollView scroll, LinearLayout row, int selectedIndex) {
    if (selectedIndex < 0 || selectedIndex >= row.getChildCount()) return;
    int viewport = scroll.getWidth();
    if (viewport <= 0) return;
    int padLeft = scroll.getPaddingLeft();
    int padRight = scroll.getPaddingRight();
    int maximum = Math.max(0, row.getWidth() + padLeft + padRight - viewport);
    int target = Math.max(0, Math.min(frameStyleScrollX, maximum));
    View chip = row.getChildAt(selectedIndex);
    int chipLeft = chip.getLeft();
    int chipRight = padLeft + chip.getRight() + padRight;
    if (chipLeft < target) target = chipLeft;
    else if (chipRight > target + viewport) target = chipRight - viewport;
    frameStyleScrollX = Math.max(0, Math.min(target, maximum));
    scroll.scrollTo(frameStyleScrollX, 0);
  }

  private void styleFrameTray(FrameLayout tray, boolean active) {
    boolean light = AppStyle.isLight();
    int wellColor = light ? 0xffeaeaf0 : 0xff19191e;
    float radius = UiPolishPolicy.PLAY_BORDER_TRAY_R_DP;
    GradientDrawable bg = AppStyle.shape(this, wellColor, radius, false);
    if (active) {
      bg.setStroke(Math.max(2, dp(1.75f)), GOLD);
    } else {
      bg.setStroke(Math.max(1, dp(.75f)), light ? 0x14000000 : 0x1effffff);
    }
    tray.setBackground(bg);
  }

  private LinearLayout buildFrameStyleTile(
      FrameStyle style,
      FrameStyle selected,
      int tileW,
      int tileH,
      boolean matchParentWidth,
      Runnable onPick) {
    boolean active = style == selected;

    LinearLayout tile = vertical();
    tile.setTag("editor.frame.style." + style.id);
    tile.setGravity(Gravity.CENTER_HORIZONTAL);
    tile.setFocusable(true);
    tile.setSelected(active);
    tile.setContentDescription(style.label);
    tile.setBackground(
        new android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(AppStyle.RIPPLE),
            null,
            AppStyle.shape(this, Color.WHITE, UiPolishPolicy.PLAY_BORDER_TRAY_R_DP, false)));

    FrameLayout tray = new FrameLayout(this);
    styleFrameTray(tray, active);
    int pad = tileW < dp(88) ? dp(6) : dp(8);
    tray.setPadding(pad, pad, pad, pad);

    FrameSampleView sample = new FrameSampleView(this, style);
    tray.addView(sample, new FrameLayout.LayoutParams(-1, -1));
    int widthParam = matchParentWidth ? -1 : tileW;
    tile.addView(tray, new LinearLayout.LayoutParams(widthParam, tileH));

    TextView label = text(style.cardLabel, AppStyle.TYPE_MICRO, active ? GOLD : MUTED);
    AppStyle.setTypeface(label, active ? AppStyle.FONT_SEMIBOLD : AppStyle.FONT_REGULAR);
    label.setGravity(Gravity.CENTER);
    label.setSingleLine(true);
    label.setEllipsize(android.text.TextUtils.TruncateAt.END);
    label.setPadding(dp(2), 0, dp(2), 0);
    label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(widthParam, -2);
    labelLp.topMargin = dp(6);
    tile.addView(label, labelLp);

    tile.setOnClickListener(
        v -> {
          if (onPick != null) onPick.run();
        });
    AppMotion.attachCardPress(tile, 0.965f);
    controls.add(tile);
    edgeSlots.add(new EdgeSlot(style, tile, tray, sample, label));
    return tile;
  }

  /**
   * Fills the gallery from memory, then asks the worker for stale or missing samples.
   *
   * <p>When only tuning or border width changes on the same photo, stale bitmaps stay visible on
   * screen until their fresh replacements arrive (stale-while-revalidate) instead of flashing gray.
   */
  /** Keeps the edge caches, their fingerprints and the base bitmap in one generation. */
  private void syncEdgeCaches(String photo, String print, String basePrint) {
    boolean photoChanged = !photo.equals(edgePhotoKey);
    if (photoChanged) {
      edgePhotoKey = photo;
      edgePrint = print;
      edgeBasePrint = "";
      edgeHydratedPrint = "";
      Bitmaps.release(edgeBaseBitmap);
      edgeBaseBitmap = null;
      for (EdgeSlot slot : new java.util.ArrayList<>(edgeSlots)) slot.sample.clearSample();
      // Never manually recycle bitmaps previously drawn by FrameSampleView (RenderThread may still
      // read the last DisplayList frame).
      edgeThumbs.clear();
      edgeThumbPrints.clear();
      edgeFailed.clear();
    } else if (!print.equals(edgePrint)) {
      edgePrint = print;
      edgeFailed.clear();
      if (!basePrint.equals(edgeBasePrint)) {
        edgeBasePrint = "";
        Bitmaps.release(edgeBaseBitmap);
        edgeBaseBitmap = null;
      }
    }
  }

  private boolean edgeHydrating;

  private void pumpEdgeThumbs() {
    if (destroyed || !ready || renderer == null || edgeSlots.isEmpty()) return;
    String photo = currentEdgePhotoKey();
    String print = edgeFingerprint();
    String basePrint = edgeBaseFingerprint();
    syncEdgeCaches(photo, print, basePrint);
    if (edgeThumbs.isEmpty() && !print.equals(edgeHydratedPrint)) {
      edgeHydratedPrint = print;
      if (hydrateEdgeSamplesFromDisk(print)) return;
    }
    if (edgeHydrating) return;

    java.util.ArrayList<String> missing = new java.util.ArrayList<>();
    for (EdgeSlot slot : new java.util.ArrayList<>(edgeSlots)) {
      String id = slot.style.id;
      Bitmap cached = edgeThumbs.get(id);
      if (cached != null && !cached.isRecycled()) {
        slot.sample.setSampleBitmap(cached, false);
        if (print.equals(edgeThumbPrints.get(id))) continue;
      }
      if (edgeFailed.contains(id) || missing.contains(id)) continue;
      missing.add(id);
    }
    if (missing.isEmpty()) return;
    // Always render strictly in gallery display order starting from the first tile.
    requestEdgeThumbs(missing, print, basePrint);
  }

  /**
   * Renders the 11 border samples while the user is still on another tool, so opening the border
   * page attaches finished bitmaps instead of starting an engine/CPU batch in front of them.
   */
  private void warmEdgeThumbs() {
    edgeWarmScheduled = false;
    if (destroyed || !ready || renderer == null || exporting || activeImport != null
        || source == null || editorScreen == null
        || editorScreen.getVisibility() != View.VISIBLE || !edgeSlots.isEmpty()) return;
    syncEdgeCaches(currentEdgePhotoKey(), edgeFingerprint(), edgeBaseFingerprint());
    if (edgeBusy || thumbBusy || mainPreviewPending() || previewWorkTicket == revision
        || (galleryVisible() && (!thumbDiskPending.isEmpty() || thumbWrites.get() >= 2))) {
      scheduleEdgeWarm(500);
      return;
    }
    java.util.ArrayList<String> missing = new java.util.ArrayList<>();
    String print = edgeFingerprint();
    for (FrameStyle style : EDGE_STYLES) {
      String id = style.id;
      Bitmap cached = edgeThumbs.get(id);
      if (cached != null && !cached.isRecycled() && print.equals(edgeThumbPrints.get(id))) continue;
      if (edgeFailed.contains(id) || missing.contains(id)) continue;
      missing.add(id);
    }
    if (missing.isEmpty()) return;
    requestEdgeThumbs(missing, print, edgeBaseFingerprint());
  }

  private void scheduleEdgeWarm(long delay) {
    if (destroyed || edgeWarmScheduled || !edgeSlots.isEmpty()) return;
    edgeWarmScheduled = true;
    main.postDelayed(
        () -> {
          edgeWarmScheduled = false;
          warmEdgeThumbs();
        },
        delay);
  }

  /**
   * Loads cached border sample PNGs off the UI thread so opening the border tab never blocks on
   * multi-file disk decoding, then attaches hits and lets {@link #pumpEdgeThumbs()} render misses.
   */
  private boolean hydrateEdgeSamplesFromDisk(String print) {
    if (edgeDiskCache == null || sourceFile == null || thumbnailIo.isShutdown()) return false;
    final File file = sourceFile;
    final String renderParams;
    final String baseEdits;
    try {
      renderParams = params();
      baseEdits = editParams(settings, sourceMetadata);
    } catch (Throwable ignored) {
      return false;
    }
    final String photoKey = ThumbnailDiskCache.key(file.getAbsolutePath());
    final int baseEdge = Math.min(340, Math.max(240, dp(116)));
    final java.util.ArrayList<String> ids = new java.util.ArrayList<>();
    final java.util.ArrayList<String> keys = new java.util.ArrayList<>();
    for (EdgeSlot slot : new java.util.ArrayList<>(edgeSlots)) {
      String id = slot.style.id;
      if (edgeThumbs.containsKey(id)) continue;
      String key = edgeDiskKey(photoKey, file, renderParams, baseEdits, id, baseEdge);
      if (key == null) continue;
      ids.add(id);
      keys.add(key);
    }
    if (ids.isEmpty()) return false;
    edgeHydrating = true;
    thumbnailIo.execute(
        () -> {
          final java.util.LinkedHashMap<String, Bitmap> hits = new java.util.LinkedHashMap<>();
          for (int i = 0; i < ids.size(); i++) {
            if (destroyed || !print.equals(edgePrint)) break;
            String key = keys.get(i);
            File entry = edgeDiskCache.get(key);
            if (entry == null) continue;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(entry.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0
                || Math.max(bounds.outWidth, bounds.outHeight) > 640) {
              edgeDiskCache.remove(key);
              continue;
            }
            Bitmap bitmap = BitmapFactory.decodeFile(entry.getAbsolutePath());
            if (bitmap != null) hits.put(ids.get(i), bitmap);
            else edgeDiskCache.remove(key);
          }
          ui(
              () -> {
                edgeHydrating = false;
                if (destroyed || !print.equals(edgePrint)) {
                  for (Bitmap b : hits.values()) Bitmaps.release(b);
                  return;
                }
                for (Map.Entry<String, Bitmap> e : hits.entrySet()) {
                  edgeThumbs.put(e.getKey(), e.getValue());
                  edgeThumbPrints.put(e.getKey(), print);
                }
                pumpEdgeThumbs();
              });
        });
    return true;
  }

  private Bitmap scaleEdgeBase(Bitmap src, int maxEdge) {
    if (src == null || src.isRecycled()) return null;
    int w = src.getWidth(), h = src.getHeight();
    if (w <= 0 || h <= 0) return null;
    int longEdge = Math.max(w, h);
    if (longEdge <= maxEdge) return src.copy(Bitmap.Config.ARGB_8888, false);
    float scale = (float) maxEdge / longEdge;
    int tw = Math.max(1, Math.round(w * scale));
    int th = Math.max(1, Math.round(h * scale));
    return Bitmap.createScaledBitmap(src, tw, th, true);
  }

  private boolean canReuseDevelopedAsEdgeBase(String expectedBasePrint) {
    if (developed == null || developed.isRecycled()) return false;
    if (activeId == null || !activeId.equals(developedPhotoId)) return false;
    if (developedRecipe == null || developedRecipe.isEmpty()) return false;
    try {
      JSONObject dev = new JSONObject(developedRecipe);
      if (FrameStyle.fromId(dev.optString("edge_style")) != FrameStyle.NONE) return false;
      if (dev.optBoolean("date_enabled", false)) return false;
      if (usesFixedLightLeak(dev)) return false;
      return expectedBasePrint.equals(edgeBaseFingerprintFor(dev));
    } catch (JSONException ex) {
      return false;
    }
  }

  /**
   * Fast border-gallery pipeline: obtain one small borderless developed base image (reusing the
   * cached base or live borderless preview in ~2ms, or running a single engine render when needed),
   * then stamp every missing border via CPU-only {@code editBitmap} strictly in gallery order.
   */
  private void requestEdgeThumbs(
      java.util.List<String> styleIds, String print, String basePrint) {
    if (edgeBusy || thumbBusy || exporting || activeImport != null || mainPreviewPending()) return;
    if (styleIds.isEmpty()) return;
    edgeBusy = true;
    final java.util.List<String> ids = new java.util.ArrayList<>(styleIds);
    final Bitmap input = source;
    final File file = sourceFile;
    final boolean raw = sourceRaw;
    final boolean composeLeak = usesFixedLightLeak(settings);
    final String recipeSnapshot = settings.toString();
    final JSONObject metadata = sourceMetadata;
    final SpectralRenderer activeRenderer = renderer;
    final int baseEdge = Math.min(340, Math.max(240, dp(116)));
    final String photoKey = file == null ? null : ThumbnailDiskCache.key(file.getAbsolutePath());

    // Prepare an isolated bitmap copy on the UI thread when we already have a matching borderless
    // developed image, avoiding any cross-thread bitmap recycling hazard or redundant engine pass.
    Bitmap prebuiltBase = null;
    String prebuiltSource = "显影1次";
    if (edgeBaseBitmap != null
        && !edgeBaseBitmap.isRecycled()
        && basePrint.equals(edgeBasePrint)) {
      prebuiltBase = edgeBaseBitmap.copy(Bitmap.Config.ARGB_8888, false);
      prebuiltSource = "底图缓存";
    } else if (canReuseDevelopedAsEdgeBase(basePrint)) {
      prebuiltBase = scaleEdgeBase(developed, baseEdge);
      if (prebuiltBase != null) prebuiltSource = "复用主图";
    }
    final Bitmap seedBase = prebuiltBase;
    final String seedSource = prebuiltSource;

    worker.execute(
        () -> {
          long batchStart = android.os.SystemClock.elapsedRealtime();
          long baseMs = 0, borderMs = 0;
          int rendered = 0, diskHits = 0, failed = 0;
          String renderParams = null, baseEdits = null;
          JSONObject baseEditsJson = null;
          try {
            JSONObject recipe = new JSONObject(recipeSnapshot);
            renderParams = params(recipe, findFilmStock(recipe.optString("film_stock")), raw);
            baseEdits = editParams(recipe, metadata);
            baseEditsJson = new JSONObject(baseEdits);
          } catch (Throwable ex) {
            renderParams = null;
          }
          Bitmap localBase = seedBase;
          boolean baseNewlyBuilt = false;
          boolean touchedEngine = false;
          final java.util.ArrayList<String> failedIds = new java.util.ArrayList<>();
          int currentIndex = 0;
          try {
            for (; currentIndex < ids.size(); currentIndex++) {
              String id = ids.get(currentIndex);
              if (destroyed
                  || activeRenderer != renderer
                  || !print.equals(edgePrint)
                  || mainPreviewPending()) break;
              String diskKey = edgeDiskKey(photoKey, file, renderParams, baseEdits, id, baseEdge);
              Bitmap made = null;
              if (diskKey != null && edgeDiskCache != null) {
                File entry = edgeDiskCache.get(diskKey);
                if (entry != null) {
                  BitmapFactory.Options bounds = new BitmapFactory.Options();
                  bounds.inJustDecodeBounds = true;
                  BitmapFactory.decodeFile(entry.getAbsolutePath(), bounds);
                  if (bounds.outWidth > 0 && Math.max(bounds.outWidth, bounds.outHeight) <= 640) {
                    made = BitmapFactory.decodeFile(entry.getAbsolutePath());
                  }
                  if (made != null) ++diskHits;
                  else edgeDiskCache.remove(diskKey);
                }
              }
              if (made == null && baseEditsJson != null) {
                if (localBase == null && renderParams != null) {
                  long t0 = android.os.SystemClock.elapsedRealtime();
                  openedSource = null;
                  thumbSource = null;
                  touchedEngine = true;
                  if (raw && file != null) {
                    activeRenderer.openRaw(file.getAbsolutePath(), openParams(renderParams), 800);
                  } else if (input != null && !input.isRecycled()) {
                    // Reuse the already-oriented in-memory raster preview instead of re-decoding
                    // the full original file from disk.
                    activeRenderer.open(input, openParams(renderParams));
                  } else if (file != null) {
                    activeRenderer.openFile(
                        file.getAbsolutePath(), openParams(renderParams), Math.max(800, baseEdge * 3));
                  } else {
                    throw new IllegalStateException("Border sample source unavailable");
                  }
                  JSONObject noBorderEdits = new JSONObject(baseEdits);
                  noBorderEdits.put("edge_style", "none");
                  noBorderEdits.put("date_enabled", false);
                  // Keep the base unexposed so the same leak can continue onto each acetate frame.
                  if (composeLeak) noBorderEdits.remove(LIGHT_LEAK_AMOUNT);
                  localBase =
                      activeRenderer.render(renderParams, noBorderEdits.toString(), false, baseEdge);
                  baseMs = android.os.SystemClock.elapsedRealtime() - t0;
                  baseNewlyBuilt = localBase != null;
                }
                if (localBase != null) {
                  long t1 = android.os.SystemClock.elapsedRealtime();
                  if ("none".equals(id) && !composeLeak) {
                    made = localBase.copy(Bitmap.Config.ARGB_8888, false);
                  } else {
                    made = activeRenderer.editBitmap(
                        localBase, buildEdgeSampleEdits(baseEditsJson, id, composeLeak));
                  }
                  borderMs += android.os.SystemClock.elapsedRealtime() - t1;
                  ++rendered;
                  if (diskKey != null
                      && made != null
                      && edgeDiskCache != null
                      && (photoKey == null || !removedGalleryPhotos.contains(photoKey))) {
                    Bitmap diskCopy = made.copy(Bitmap.Config.ARGB_8888, false);
                    if (diskCopy != null) {
                      try {
                        edgeDiskCache.put(
                            diskKey, out -> diskCopy.compress(Bitmap.CompressFormat.PNG, 100, out));
                      } catch (IOException ignored) {
                      } finally {
                        Bitmaps.release(diskCopy);
                      }
                    }
                  }
                }
              }
              if (made != null) deliverEdgeThumb(id, made, print);
              else {
                ++failed;
                failedIds.add(id);
                android.util.Log.w("EdgeThumb", "no sample for " + id);
              }
            }
            if (localBase != null
                && (baseNewlyBuilt || "复用主图".equals(seedSource))
                && !destroyed
                && activeRenderer == renderer
                && print.equals(edgePrint)) {
              Bitmap cachedCopy = localBase.copy(Bitmap.Config.ARGB_8888, false);
              if (cachedCopy != null) {
                ui(
                    () -> {
                      if (destroyed || !print.equals(edgePrint)) {
                        Bitmaps.release(cachedCopy);
                        return;
                      }
                      Bitmaps.release(edgeBaseBitmap);
                      edgeBaseBitmap = cachedCopy;
                      edgeBasePrint = basePrint;
                    });
              }
            }
          } catch (Throwable ex) {
            android.util.Log.w("EdgeThumb", "batch failed", ex);
            if (activeRenderer == renderer && !destroyed) {
              for (int j = currentIndex; j < ids.size(); j++) {
                failedIds.add(ids.get(j));
              }
              failed += Math.max(0, ids.size() - currentIndex);
            }
          } finally {
            Bitmaps.release(localBase);
            if (touchedEngine) {
              openedSource = null;
              thumbSource = null;
            }
          }
          long total = android.os.SystemClock.elapsedRealtime() - batchStart;
          String modeLabel = rendered == 0 && diskHits > 0 ? "磁盘缓存" : seedSource;
          edgeTiming =
              String.format(
                  java.util.Locale.US,
                  "边框样张：%d 张(%s) · 底图 %.0fms · 单张贴框 %.0fms · 合计 %.0fms · 磁盘命中 %d · 失败 %d",
                  ids.size(),
                  modeLabel,
                  (double) baseMs,
                  rendered == 0 ? 0d : (double) borderMs / rendered,
                  (double) total,
                  diskHits,
                  failed);
          android.util.Log.i(
              "EdgeThumb",
              "batch n="
                  + ids.size()
                  + " mode="
                  + modeLabel
                  + " rendered="
                  + rendered
                  + " disk="
                  + diskHits
                  + " failed="
                  + failed
                  + " base="
                  + baseMs
                  + "ms border="
                  + borderMs
                  + "ms total="
                  + total
                  + "ms");
          ui(
              () -> {
                if (print.equals(edgePrint) && !failedIds.isEmpty()) edgeFailed.addAll(failedIds);
                edgeBusy = false;
                pumpEdgeThumbs();
                refillThumbs();
                // The border batch had the worker; let the neutral film gallery warm next.
                if (edgeSlots.isEmpty()) main.postDelayed(this::warmGalleryThumbs, 200);
              });
        });
  }

  /** Applies the frame and optional shaped leak to the single developed gallery base. */
  private String buildEdgeSampleEdits(JSONObject baseEdits, String styleId, boolean composeLeak)
      throws JSONException {
    JSONObject b = new JSONObject();
    b.put("edge_style", styleId);
    b.put("edge_amount", baseEdits.optDouble("edge_amount", 6.0));
    b.put("edge_frame_number", baseEdits.optInt("edge_frame_number", 36));
    b.put("edge_caption", "");
    b.put("date_enabled", false);
    String[] passthrough = {
      "film_stock",
      "film_label",
      "card_brand",
      "card_model",
      "card_full",
      "card_sub",
      "card_iso",
      "card_type",
      "card_proc",
      "card_canister",
      "brand_name",
      "brand_mark",
      "card_date",
      "source_datetime"
    };
    for (String k : passthrough) {
      if (baseEdits.has(k)) b.put(k, baseEdits.opt(k));
    }
    if (composeLeak) {
      b.put(LIGHT_LEAK_MODE, baseEdits.getString(LIGHT_LEAK_MODE));
      b.put(LIGHT_LEAK_PLACEMENT, baseEdits.optInt(LIGHT_LEAK_PLACEMENT));
      b.put(LIGHT_LEAK_AMOUNT, baseEdits.getDouble(LIGHT_LEAK_AMOUNT));
      b.put(LIGHT_LEAK_MONOCHROME, baseEdits.optBoolean(LIGHT_LEAK_MONOCHROME));
    }
    return b.toString();
  }

  private void deliverEdgeThumb(String id, Bitmap bitmap, String print) {
    ui(
        () -> {
          if (destroyed || !print.equals(edgePrint)) {
            Bitmaps.release(bitmap);
            return;
          }
          Bitmap previous = edgeThumbs.put(id, bitmap);
          edgeThumbPrints.put(id, print);
          boolean firstReveal = previous == null;
          for (EdgeSlot live : edgeSlots) {
            if (live.style.id.equals(id)) live.sample.setSampleBitmap(bitmap, firstReveal);
          }
          // Never synchronously recycle previous: RenderThread may still read its DisplayList.
        });
  }

  private String edgeDiskKey(
      String photoKey,
      File file,
      String renderParams,
      String baseEdits,
      String styleId,
      int postEdge) {
    if (photoKey == null || file == null || renderParams == null || baseEdits == null) return null;
    String edits;
    try {
      JSONObject cleaned = new JSONObject(baseEdits);
      cleaned.put("edge_style", styleId);
      cleaned.put("date_enabled", false);
      cleaned.remove("edge_caption");
      cleaned.remove("date_text");
      cleaned.remove("date_corner");
      cleaned.remove("date_color");
      cleaned.remove("date_size");
      cleaned.remove("date_intensity");
      edits = CanonicalJson.canonicalize(cleaned.toString());
    } catch (JSONException ex) {
      return null;
    }
    return photoKey
        + "-"
        + ThumbnailDiskCache.key(
            "edge-v4",
            file.getAbsolutePath(),
            Long.toString(file.length()),
            Long.toString(file.lastModified()),
            galleryBackendKey(),
            Integer.toString(postEdge),
            CanonicalJson.canonicalize(renderParams),
            edits);
  }

  private String currentEdgePhotoKey() {
    return sourceFile == null ? "mem" : ThumbnailDiskCache.key(sourceFile.getAbsolutePath());
  }

  private String edgeBaseFingerprint() {
    return edgeBaseFingerprintFor(settings);
  }

  private String edgeBaseFingerprintFor(JSONObject recipe) {
    String photo = currentEdgePhotoKey();
    JSONObject copy;
    try {
      copy = new JSONObject(recipe.toString());
    } catch (JSONException ex) {
      copy = new JSONObject();
    }
    copy.remove("edge_style");
    copy.remove("edge_amount");
    copy.remove("edge_frame_number");
    copy.remove("edge_caption");
    copy.remove("date_enabled");
    copy.remove("date_text");
    copy.remove("date_corner");
    copy.remove("date_color");
    copy.remove("date_size");
    copy.remove("date_intensity");
    // Fixed presets are stamped onto each border afterwards, so the base stays unexposed.
    // Legacy recipes bake the seeded leak into the base and must keep it in the fingerprint.
    if (usesFixedLightLeak(copy)) {
      copy.remove(LIGHT_LEAK_MODE);
      copy.remove(LIGHT_LEAK_AMOUNT);
      copy.remove(LIGHT_LEAK_SEED);
      copy.remove(LIGHT_LEAK_PLACEMENT);
      copy.remove(LIGHT_LEAK_LAYOUT);
    }
    return photo + "|" + thumbPrint + "|" + galleryBackendKey() + "|" + copy;
  }

  private String edgeFingerprint() {
    String fingerprint =
        edgeBaseFingerprint()
            + "|edge_amount="
            + String.format(Locale.US, "%.1f", settings.optDouble("edge_amount", 6.0));
    if (usesFixedLightLeak(settings))
      fingerprint += "|" + lightLeakUiMode(settings) + "|" + lightLeakPlacement(settings);
    return fingerprint;
  }

  private void addDateWatermarkRow(LinearLayout parent) {
    LinearLayout row = horizontal();
    row.setMinimumHeight(dp(AppStyle.TOUCH_MIN));
    LinearLayout labels = vertical();
    TextView title = text("日期水印", AppStyle.TYPE_BODY, INK);
    AppStyle.setTypeface(title, AppStyle.FONT_SEMIBOLD);
    add(labels, title, -1, -2);
    TextView detail = text(settings.optString("date_text") + " · 直立七段数码",
        AppStyle.TYPE_MICRO, MUTED);
    AppStyle.setNumericTypeface(detail);
    add(labels, detail, -1, -2);
    LinearLayout.LayoutParams labelLayout = new LinearLayout.LayoutParams(0, -2, 1);
    labelLayout.setMarginEnd(dp(8));
    row.addView(labels, labelLayout);
    Switch toggle = new Switch(this);
    AppStyle.styleSwitch(toggle);
    toggle.setTag("editor.frame.date");
    toggle.setContentDescription("日期水印");
    toggle.setChecked(settings.optBoolean("date_enabled", false));
    add(row, toggle, -2, -2);
    controls.add(toggle);
    toggle.setOnCheckedChangeListener((view, enabled) -> {
      set("date_enabled", enabled);
      scheduleRender();
    });
    add(parent, row, -1, -2);
  }

  private boolean descendant(View child, View parent) {
    android.view.ViewParent p = child.getParent();
    while (p != null) {
      if (p == parent) return true;
      p = p.getParent();
    }
    return false;
  }

  @Override
  public void onBackPressed() {
    // Android 13 及以上的返回手势走 OnBackInvokedCallback（见 installBackHandler）；这里只覆盖 12L 及以下。
    handleBack();
  }

  private void handleBack() {
    if (batchExport != null) {
      batchExport.sheet.dismiss();
      return;
    }
    if (cropPage != null) {
      cropPage.navigateBack();
      return;
    }
    if (sponsorPage != null) {
      sponsorPage.navigateBack();
      return;
    }
    if (aboutPage != null) {
      // 免责声明子页先退回概览，再退才关闭整页。
      aboutPage.navigateBack();
      return;
    }
    if (activeHomeTab == HomeTab.LIGHT_TABLE && lightTablePage != null) {
      lightTablePage.navigateBack();
      return;
    }
    if (activeHomeTab == HomeTab.SETTINGS && settingsPage != null) {
      settingsPage.navigateBack();
      return;
    }
    if (batchImportRunning) {
      cancelBatchImport();
      return;
    }
    if (activeImport != null) {
      cancelImport("已取消导入");
      return;
    }
    if (manageMode) {
      exitManageMode();
      return;
    }
    if (batchPasteMode) {
      exitBatchPaste();
      return;
    }
    if (wbEyedropperActive) {
      setWbEyedropperActive(false);
      buildPanel(true);
      return;
    }
    if (homeScreen.getVisibility() != View.VISIBLE) leaveEditor();
    else finish();
  }

  private void installBackHandler() {
    if (Build.VERSION.SDK_INT < 33) return;
    backCallback = this::handleBack;
    getOnBackInvokedDispatcher()
        .registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
  }

  @Override
  public void onConfigurationChanged(android.content.res.Configuration c) {
    super.onConfigurationChanged(c);
    if (photo != null) photo.cancelPendingSingleTap();
    updateHomeNavWidth();
    if (homeContent != null) {
      int homePad = dp(FoldableLayout.homePaddingDp(FoldableUi.windowWidthDp(this)));
      homeContent.setPadding(
          homePad, homeContent.getPaddingTop(), homePad, homeContent.getPaddingBottom());
      if (homeFloatingHeaderInner != null) {
        homeFloatingHeaderInner.setPadding(
            homePad,
            homeFloatingHeaderInner.getPaddingTop(),
            homePad,
            homeFloatingHeaderInner.getPaddingBottom());
      }
      homeContent.post(
          () -> {
            updateHomeNavWidth();
            int settledPad = dp(FoldableLayout.homePaddingDp(FoldableUi.windowWidthDp(this)));
            homeContent.setPadding(
                settledPad,
                homeContent.getPaddingTop(),
                settledPad,
                homeContent.getPaddingBottom());
            if (homeFloatingHeaderInner != null) {
              homeFloatingHeaderInner.setPadding(
                  settledPad,
                  homeFloatingHeaderInner.getPaddingTop(),
                  settledPad,
                  homeFloatingHeaderInner.getPaddingBottom());
            }
            refreshHistory();
          });
    }
    if (lightTablePage != null) {
      lightTablePage.onWindowConfigChanged();
      lightTablePage.post(
          () -> {
            if (lightTablePage != null) lightTablePage.onWindowConfigChanged();
          });
    }
    if (panel != null) {
      updateEditorLayout();
      editorScreen.post(
          () -> {
            updateEditorLayout();
            buildPanel();
          });
    }
  }

  private void updateHomeNavWidth() {
    if (homeNavPill == null) return;
    int navWidth = dp(UiPolishPolicy.homeDockWidthDp(FoldableUi.windowWidthDp(this)));
    ViewGroup.LayoutParams lp = homeNavPill.getLayoutParams();
    if (lp != null && lp.width != navWidth) {
      lp.width = navWidth;
      homeNavPill.setLayoutParams(lp);
    }
    if (batchPasteShell != null && batchPasteShell.getChildCount() > 0) {
      View dock = batchPasteShell.getChildAt(0);
      ViewGroup.LayoutParams dlp = dock.getLayoutParams();
      if (dlp != null && dlp.width != navWidth) {
        dlp.width = navWidth;
        dock.setLayoutParams(dlp);
      }
    }
  }

  /** 面板上那个「测光」药丸当前该亮哪一档；auto_exposure 关闭就是「关闭」。 */
  private String meterState() {
    if (!settings.optBoolean("auto_exposure", false)) return "custom";
    return settings.optString("auto_exposure_method", "balanced");
  }

  private String formatName() {
    // 值框里只放物理宽度，格式全称留给对话框——「135 · 36 mm」在值框里会被截成
    // 「135 · 36…」，反而看不出是什么。
    int mm = settings.optInt("film_format_mm", 36);
    return mm == 60 ? "60 mm" : mm == 18 ? "18 mm" : "36 mm";
  }

  private void lightLeakControls() {
    gap(editor, 4);
    View sep = new View(this);
    sep.setBackgroundColor(AppStyle.DIVIDER);
    add(editor, sep, -1, 1);
    gap(editor, 12);
    LinearLayout header = horizontal();
    TextView title = text("漏光", AppStyle.TYPE_BODY, INK);
    AppStyle.setTypeface(title, AppStyle.FONT_BOLD);
    header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    LinearLayout modes = horizontal();
    modes.setBackground(AppStyle.playNavDockShell(this, 12f));
    modes.setPadding(dp(3), dp(3), dp(3), dp(3));
    modes.setClipToOutline(true);
    modes.setMinimumWidth(dp(116));
    TextView off = button("关", MUTED, BG);
    TextView color = button("彩光", MUTED, BG);
    TextView leader = button("开卷", MUTED, BG);
    off.setTag("editor.light_leak.off");
    color.setTag("editor.light_leak.color");
    leader.setTag("editor.light_leak.first_roll");
    TextView[] choices = {off, color, leader};
    String[] keys = {"", TOP_COLOR_GLOW, LEADER_BURN};

    LinearLayout shuffle = horizontal();
    shuffle.setTag("editor.light_leak.shuffle");
    shuffle.setGravity(Gravity.CENTER);
    shuffle.setClickable(true);
    shuffle.setFocusable(true);
    shuffle.setContentDescription("换一个漏光效果");
    shuffle.setBackground(
        new android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(AppStyle.RIPPLE),
            AppStyle.playOpticalPanelWell(this, UiPolishPolicy.PLAY_BORDER_TRAY_R_DP),
            AppStyle.shape(this, Color.WHITE, UiPolishPolicy.PLAY_BORDER_TRAY_R_DP, false)));
    ImageView dice = new ImageView(this);
    dice.setImageResource(R.drawable.ic_ui_dice);
    dice.setImageTintList(ColorStateList.valueOf(INK));
    dice.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    LinearLayout.LayoutParams diceParams = new LinearLayout.LayoutParams(dp(16), dp(16));
    diceParams.rightMargin = dp(6);
    shuffle.addView(dice, diceParams);
    TextView shuffleLabel = text("换一个", AppStyle.TYPE_LABEL, INK);
    AppStyle.setTypeface(shuffleLabel, AppStyle.FONT_SEMIBOLD);
    shuffleLabel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    shuffle.addView(shuffleLabel, new LinearLayout.LayoutParams(-2, -2));
    controls.add(shuffle);

    for (int i = 0; i < choices.length; i++) {
      TextView mode = choices[i];
      String key = keys[i];
      mode.setTextSize(AppStyle.TYPE_MICRO);
      mode.setMinHeight(0);
      mode.setMinWidth(0);
      mode.setAutoSizeTextTypeUniformWithConfiguration(
          8, AppStyle.TYPE_MICRO, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
      modes.addView(mode, new LinearLayout.LayoutParams(0, -1, 1));
      mode.setOnClickListener(v -> selectLightLeakMode(key, choices, keys));
    }
    add(editor, header, -1, 26);
    add(editor, modes, -1, AppStyle.TOUCH_MIN);
    gap(editor, 8);
    lightLeakShuffle = shuffle;
    syncLightLeakShuffle();
    shuffle.setOnClickListener(
        v -> {
          if (exporting || activeImport != null || destroyed) return;
          String mode = lightLeakUiMode(settings);
          if (mode.isEmpty()) return;
          int previous = lightLeakPlacement(settings);
          int slots = LEADER_BURN.equals(mode) ? 16 : 64;
          int next = ThreadLocalRandom.current().nextInt(slots - 1);
          if (next >= previous) next++;
          // Legacy recipes switch to the fixed preset the moment they are shuffled.
          settings.remove(LIGHT_LEAK_SEED);
          set(LIGHT_LEAK_MODE, mode);
          set(LIGHT_LEAK_PLACEMENT, next);
          set(LIGHT_LEAK_LAYOUT, CURRENT_LIGHT_LEAK_LAYOUT);
          set(LIGHT_LEAK_AMOUNT, FIXED_LIGHT_LEAK_AMOUNT);
          syncLightLeakShuffle();
          updateLightLeakModes(choices, keys);
          scheduleRender();
        });
    add(editor, shuffle, -1, AppStyle.TOUCH_MIN);
    gap(editor, 14);
    updateLightLeakModes(choices, keys);
  }

  private void selectLightLeakMode(String key, TextView[] choices, String[] keys) {
    if (exporting || activeImport != null || destroyed) return;
    boolean wasActive = !lightLeakUiMode(settings).isEmpty();
    boolean fixed = usesFixedLightLeak(settings);
    boolean same = key.equals(lightLeakUiMode(settings));
    if (same && fixed) return;
    if (same && key.isEmpty() && !settings.has(LIGHT_LEAK_MODE) && !settings.has(LIGHT_LEAK_SEED)
        && !settings.has(LIGHT_LEAK_PLACEMENT) && !settings.has(LIGHT_LEAK_LAYOUT)
        && settings.optInt(LIGHT_LEAK_AMOUNT, 0) == 0) return;
    if (key.isEmpty()) {
      settings.remove(LIGHT_LEAK_MODE);
      settings.remove(LIGHT_LEAK_AMOUNT);
      settings.remove(LIGHT_LEAK_SEED);
      settings.remove(LIGHT_LEAK_PLACEMENT);
      settings.remove(LIGHT_LEAK_LAYOUT);
    } else {
      int previous = lightLeakPlacement(settings);
      int slots = LEADER_BURN.equals(key) ? 16 : 64;
      int placement = previous % slots;
      settings.remove(LIGHT_LEAK_SEED);
      set(LIGHT_LEAK_MODE, key);
      set(LIGHT_LEAK_PLACEMENT, placement);
      set(LIGHT_LEAK_LAYOUT, CURRENT_LIGHT_LEAK_LAYOUT);
      set(LIGHT_LEAK_AMOUNT, FIXED_LIGHT_LEAK_AMOUNT);
    }
    boolean nowActive = !lightLeakUiMode(settings).isEmpty();
    syncLightLeakShuffle();
    updateLightLeakModes(choices, keys);
    if (wasActive != nowActive) {
      if (panelScroll != null) panelScroll.scrollTo(0, 0);
      animatePanel();
    }
    scheduleRender();
  }

  private void updateLightLeakModes(TextView[] modes, String[] keys) {
    String current = lightLeakUiMode(settings);
    int active = Math.max(0, java.util.Arrays.asList(keys).indexOf(current));
    for (int i = 0; i < modes.length; i++) {
      TextView mode = modes[i];
      boolean selected = i == active;
      mode.setSelected(selected);
      mode.setTextColor(selected ? INK : MUTED);
      mode.setBackground(
          new android.graphics.drawable.RippleDrawable(
              ColorStateList.valueOf(AppStyle.RIPPLE),
              selected ? AppStyle.playNavDockIndicator(this, 9f) : null,
              AppStyle.shape(this, Color.WHITE, 9f, false)));
      AppStyle.setTypeface(mode, selected ? AppStyle.FONT_SEMIBOLD : AppStyle.FONT_MEDIUM);
      mode.setPadding(dp(4), 0, dp(4), 0);
    }
  }

  /** The chip shows the leak family; legacy recipes keep their saved seeded render until touched. */
  private static String lightLeakUiMode(JSONObject recipe) {
    if (recipe.optDouble(LIGHT_LEAK_AMOUNT, 0) <= 0) return "";
    String mode = recipe.optString(LIGHT_LEAK_MODE);
    return LEADER_BURN.equals(mode) || FIRST_ROLL_LEAK.equals(mode)
        ? LEADER_BURN : TOP_COLOR_GLOW;
  }

  private static boolean usesFixedLightLeak(JSONObject recipe) {
    if (recipe.optDouble(LIGHT_LEAK_AMOUNT, 0) <= 0) return false;
    String mode = recipe.optString(LIGHT_LEAK_MODE);
    return TOP_COLOR_GLOW.equals(mode) || LEADER_BURN.equals(mode);
  }

  private static int lightLeakPlacement(JSONObject recipe) {
    int placement = Math.max(0, Math.min(63, recipe.optInt(LIGHT_LEAK_PLACEMENT)));
    if (!TOP_COLOR_GLOW.equals(lightLeakUiMode(recipe))) return placement & 15;
    int layout = recipe.optInt(LIGHT_LEAK_LAYOUT);
    if (layout < 2 && placement < 8) {
      // Unmarked three-bit recipes use opposite/mirror/sideways in that order.
      return ((placement & 3) << 1) | (placement >> 2);
    }
    return layout < CURRENT_LIGHT_LEAK_LAYOUT ? placement & 31 : placement;
  }

  private void syncLightLeakShuffle() {
    if (lightLeakShuffle == null) return;
    boolean active = !lightLeakUiMode(settings).isEmpty();
    boolean enabled = !exporting && activeImport == null && active;
    lightLeakShuffle.setVisibility(active ? View.VISIBLE : View.GONE);
    lightLeakShuffle.setEnabled(enabled);
    lightLeakShuffle.setAlpha(enabled ? 1f : .45f);
  }

  private void syncProgressiveDisclosureViews() {
    boolean layoutChanged = false;
    if (gradeColorResetBtn != null) {
      boolean colorEdited =
          Math.abs(settings.optDouble("grade_temperature", 0)) > .001
              || Math.abs(settings.optDouble("grade_tint", 0)) > .001
              || Math.abs(settings.optDouble("grade_saturation", 0)) > .001
              || wbEyedropperActive;
      gradeColorResetBtn.setVisibility(colorEdited ? View.VISIBLE : View.GONE);
    }
    if (vignetteRangeBox != null) {
      int nextVis = Math.abs(settings.optDouble("grade_vignette", 0)) > .001 ? View.VISIBLE : View.GONE;
      if (vignetteRangeBox.getVisibility() != nextVis) {
        vignetteRangeBox.setVisibility(nextVis);
        layoutChanged = true;
      }
    }
    if (sharpenDetailBox != null) {
      int nextVis = settings.optDouble("grade_sharpen", 0) > .001 ? View.VISIBLE : View.GONE;
      if (sharpenDetailBox.getVisibility() != nextVis) {
        sharpenDetailBox.setVisibility(nextVis);
        layoutChanged = true;
      }
    }
    if (gradeSharpenResetBtn != null) {
      boolean sharpEdited =
          Math.abs(settings.optDouble("grade_texture", 0)) > .001
              || Math.abs(settings.optDouble("grade_sharpen", 0)) > .001
              || Math.abs(settings.optDouble("grade_sharpen_radius", 1.0) - 1.0) > .001
              || Math.abs(settings.optDouble("grade_sharpen_mask", 20) - 20) > .001;
      gradeSharpenResetBtn.setVisibility(sharpEdited ? View.VISIBLE : View.GONE);
    }
    if (layoutChanged && panel != null) {
      panel.post(this::updatePanelFade);
    }
  }

  private void commitSliderChange(String key) {
    scheduleRender();
    if ("edge_amount".equals(key)) scheduleEdgeThumbRefresh();
  }

  private void scheduleEdgeThumbRefresh() {
    main.removeCallbacks(edgeRefreshRunnable);
    main.postDelayed(edgeRefreshRunnable, 180L);
  }

  private LinearLayout slider(
      String key, String label, double min, double max, double step, String suffix) {
    return slider(editor, key, label, min, max, step, suffix);
  }

  private LinearLayout slider(
      LinearLayout parent, String key, String label, double min, double max, double step,
      String suffix) {
    AdjustmentSeekBar bar = new AdjustmentSeekBar(this, sliderColors(key));
    bar.setMax((int) Math.round((max - min) / step));
    double defaultValue = sliderDefault(key);
    double currentValue = settings.optDouble(key, defaultValue);
    int defaultProgress = (int) Math.round((defaultValue - min) / step);
    bar.setProgress((int) Math.round((currentValue - min) / step));
    if (min < 0 && max > 0) bar.setDetentProgress((int) Math.round(-min / step));
    bar.setContentDescription(label);
    controls.add(bar);

    boolean widePlay = wideEditor();
    int windowDp = FoldableUi.windowWidthDp(this);
    int panelW = widePlay ? FoldableLayout.editorPanelWidthDp(windowDp) : windowDp;
    int labelWidthDp = UiPolishPolicy.sliderLabelWidthDp(panelW);
    LinearLayout row = horizontal();
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setClipChildren(false);
    row.setClipToPadding(false);
    TextView name = text(label, AppStyle.TYPE_LABEL, INK);
    AppStyle.setTypeface(name, AppStyle.FONT_MEDIUM);
    name.setMaxLines(2);
    name.setEllipsize(android.text.TextUtils.TruncateAt.END);
    name.setIncludeFontPadding(false);
    name.setAutoSizeTextTypeUniformWithConfiguration(
        10, AppStyle.TYPE_LABEL, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
    LinearLayout.LayoutParams nameLp =
        new LinearLayout.LayoutParams(
            dp(labelWidthDp), dp(UiPolishPolicy.PLAY_EDITOR_SLIDER_ROW_H_DP));
    nameLp.setMarginEnd(dp(4));
    name.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
    row.addView(name, nameLp);

    row.addView(
        bar, new LinearLayout.LayoutParams(0, dp(UiPolishPolicy.PLAY_EDITOR_SLIDER_ROW_H_DP), 1f));

    TextView value = text("", 11, AppStyle.VALUE);
    value.setTextSize(10.5f);
    LinearLayout.LayoutParams valLp = new LinearLayout.LayoutParams(-2, -2);
    valLp.setMarginStart(dp(4));
    row.addView(value, valLp);

    LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, -2);
    rowParams.bottomMargin = dp(widePlay ? 9 : 5);
    parent.addView(row, rowParams);

    sliders.put(key, bar);
    values.put(key, value);
    value.setText(number(key, currentValue, suffix));
    if (Build.VERSION.SDK_INT >= 30) bar.setStateDescription(value.getText());
    initPlaySliderBadge(bar, value, defaultProgress, Math.abs(currentValue - defaultValue) >= 1e-4);
    attachSliderValueHighlight(bar, value, row, label);
    bar.setOnResetListener(
        () -> {
          if (exporting || activeImport != null || destroyed
              || Math.abs(settings.optDouble(key, defaultValue) - defaultValue) < .00001) return;
          set(key, defaultValue);
          bar.setProgressAnimated(
              (int) Math.round((defaultValue - min) / step), AppMotion.SLIDER_RESET_MS);
          refreshSliderValue(key, defaultValue, suffix, bar, value);
          syncProgressiveDisclosureViews();
          if (Haptics.enabled) {
            bar.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
          }
          scheduleRender();
          if ("edge_amount".equals(key)) scheduleEdgeThumbRefresh();
        });
    bar.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          private double before;
          private boolean tracking;
          private boolean gradeWasEnabled;

          public void onProgressChanged(SeekBar b, int pos, boolean user) {
            if (user && !destroyed && !exporting && activeImport == null) {
              double v = Math.round((min + pos * step) * 10000) / 10000.0;
              if (LIGHT_LEAK_AMOUNT.equals(key) && v == 0 && !settings.has(LIGHT_LEAK_SEED))
                settings.remove(key);
              else set(key, v);
              refreshSliderValue(key, v, suffix, b, value);
              syncProgressiveDisclosureViews();
              if (!tracking) commitSliderChange(key);
            }
          }

          public void onStartTrackingTouch(SeekBar b) {
            tracking = true;
            before = settings.optDouble(key, defaultValue);
            gradeWasEnabled = settings.optBoolean("grade_enabled", true);
          }

          public void onStopTrackingTouch(SeekBar b) {
            tracking = false;
            if (!destroyed && !exporting && activeImport == null) {
              if (Math.abs(settings.optDouble(key, defaultValue) - before) > .00001) {
                commitSliderChange(key);
              } else if (!gradeWasEnabled && settings.optBoolean("grade_enabled", true)) {
                try {
                  settings.put("grade_enabled", false);
                } catch (JSONException ignored) {
                }
              }
            }
          }
        });
    return row;
  }

  private void initPlaySliderBadge(
      AdjustmentSeekBar bar, TextView value, int defaultProgress, boolean edited) {
    AppStyle.setNumericTypeface(value, AppStyle.FONT_SEMIBOLD);
    value.setGravity(Gravity.CENTER);
    value.setSingleLine(true);
    boolean widePlay = wideEditor();
    value.setFontFeatureSettings("tnum");
    value.setMinWidth(dp(widePlay ? 52 : 58));
    value.setPadding(dp(widePlay ? 6 : 7), dp(2.5f), dp(widePlay ? 6 : 7), dp(2.5f));
    GradientDrawable valBg = AppStyle.playSliderValuePill(this, edited, false);
    value.setBackground(valBg);
    value.setTextColor(AppStyle.playSliderValueInk(edited, false));
    SliderBadgeState state =
        new SliderBadgeState(bar, valBg, defaultProgress, Math.max(1, dp(.75f)));
    state.edited = edited;
    state.fillColor = AppStyle.playSliderValueFill(edited, false);
    state.strokeColor = AppStyle.playSliderValueStroke(edited, false);
    sliderBadges.put(value, state);
  }

  private void updatePlaySliderBadge(TextView value, boolean edited) {
    if (value == null) return;
    SliderBadgeState state = sliderBadges.get(value);
    if (state == null) return;
    state.edited = edited;
    state.fillColor = AppStyle.playSliderValueFill(edited, state.active);
    state.strokeColor = AppStyle.playSliderValueStroke(edited, state.active);
    AppStyle.stylePlaySliderValuePill(state.bg, edited, state.active, state.strokePx);
    value.setTextColor(AppStyle.playSliderValueInk(edited, state.active));
  }

  private void attachSliderValueHighlight(AdjustmentSeekBar bar, TextView value) {
    attachSliderValueHighlight(bar, value, null, null);
  }

  private void attachSliderValueHighlight(
      AdjustmentSeekBar bar, TextView value, View focusRow, String focusLabel) {
    final ValueAnimator[] valueHighlight = new ValueAnimator[1];
    final float[] valueActive = new float[] {0f};
    final android.animation.ArgbEvaluator valueColorEval = new android.animation.ArgbEvaluator();
    final SliderBadgeState badge = sliderBadges.get(value);
    bar.setOnActiveChangeListener(
        active -> {
          if (focusRow != null) {
            setPlayScrubFocus(active, focusRow, focusLabel, value.getText());
          }
          if (valueHighlight[0] != null) {
            ValueAnimator prev = valueHighlight[0];
            valueHighlight[0] = null;
            prev.cancel();
          }
          float endActive = active ? 1f : 0f;
          value.setPivotX(value.getWidth());
          value.setPivotY(value.getHeight() * 0.5f);
          if (badge != null) {
            badge.active = active;
            if (!AppMotion.enabled()) {
              valueActive[0] = endActive;
              updatePlaySliderBadge(value, badge.edited);
              return;
            }
            float startActive = valueActive[0];
            int startInk = value.getCurrentTextColor();
            int startFill = badge.fillColor;
            int startStroke = badge.strokeColor;
            ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(AppMotion.SLIDER_ACTIVE_MS);
            anim.setInterpolator(AppMotion.PRECISION_OUT);
            anim.addUpdateListener(
                a -> {
                  float frac = (float) a.getAnimatedValue();
                  valueActive[0] = startActive + (endActive - startActive) * frac;
                  int endInk = AppStyle.playSliderValueInk(badge.edited, active);
                  int endFill = AppStyle.playSliderValueFill(badge.edited, active);
                  int endStroke = AppStyle.playSliderValueStroke(badge.edited, active);
                  value.setTextColor((int) valueColorEval.evaluate(frac, startInk, endInk));
                  badge.fillColor = (int) valueColorEval.evaluate(frac, startFill, endFill);
                  badge.strokeColor = (int) valueColorEval.evaluate(frac, startStroke, endStroke);
                  badge.bg.setColor(badge.fillColor);
                  badge.bg.setStroke(badge.strokePx, badge.strokeColor);
                });
            anim.addListener(
                new AnimatorListenerAdapter() {
                  @Override
                  public void onAnimationEnd(Animator animation) {
                    if (valueHighlight[0] == animation) {
                      valueHighlight[0] = null;
                      valueActive[0] = endActive;
                      updatePlaySliderBadge(value, badge.edited);
                    }
                  }
                });
            valueHighlight[0] = anim;
            anim.start();
            return;
          }
          if (!AppMotion.enabled()) {
            valueActive[0] = endActive;
            value.setTextColor(active ? GOLD : AppStyle.VALUE);
            float s = 1f + 0.08f * endActive;
            value.setScaleX(s);
            value.setScaleY(s);
            return;
          }
          ValueAnimator anim = ValueAnimator.ofFloat(valueActive[0], endActive);
          anim.setDuration(AppMotion.SLIDER_ACTIVE_MS);
          anim.setInterpolator(AppMotion.PRECISION_OUT);
          anim.addUpdateListener(
              a -> {
                float t = (float) a.getAnimatedValue();
                valueActive[0] = t;
                value.setTextColor((int) valueColorEval.evaluate(t, AppStyle.VALUE, GOLD));
                float s = 1f + 0.08f * t;
                value.setScaleX(s);
                value.setScaleY(s);
              });
          valueHighlight[0] = anim;
          anim.start();
        });
  }

  private void refreshSliderValue(
      String key, double v, String suffix, SeekBar bar, TextView value) {
    value.setText(number(key, v, suffix));
    updatePlaySliderBadge(value, Math.abs(v - sliderDefault(key)) >= 1e-4);
    updatePlayScrubHud(value.getText());
    if (Build.VERSION.SDK_INT >= 30) bar.setStateDescription(value.getText());
    if (key.startsWith("balance_") && key.endsWith("_hue")) {
      String saturation = key.substring(0, key.length() - 4) + "_saturation";
      SeekBar related = sliders.get(saturation);
      if (related instanceof AdjustmentSeekBar)
        ((AdjustmentSeekBar) related).setTrackColors(sliderColors(saturation));
    }
  }

  private int[] sliderColors(String key) {
    boolean light = AppStyle.isLight();
    if (key.equals("grade_temperature"))
      return light
          ? new int[] {0xff4b7db8, 0xffb8b8c2, 0xffd98236}
          : new int[] {0xff5288c8, 0xff50505a, 0xffe2944b};
    if (key.equals("grade_tint") || key.equals("m_filter_shift"))
      return light
          ? new int[] {0xff3d9465, 0xffb8b8c2, 0xffb84c90}
          : new int[] {0xff4ba876, 0xff50505a, 0xffc95aa0};
    if (key.equals("y_filter_shift")) return new int[] {0xff699fe6, 0xff92908a, 0xffe7c64d};
    if (key.startsWith("hsl_")) {
      String band = key.substring(4, key.lastIndexOf('_'));
      int color =
          switch (band) {
            case "red" -> 0xfff24b55;
            case "orange" -> 0xffff963f;
            case "yellow" -> 0xffe4cc50;
            case "green" -> 0xff72bf79;
            case "cyan" -> 0xff58c5cd;
            case "blue" -> 0xff629eef;
            case "purple" -> 0xffa789df;
            default -> 0xffd679bc;
          };
      float[] hsv = new float[3];
      Color.colorToHSV(color, hsv);
      if (key.endsWith("_hue"))
        return new int[] {hueColor(hsv[0] - 35), color, hueColor(hsv[0] + 35)};
      if (key.endsWith("_luminance"))
        return new int[] {
          mixColor(color, Color.BLACK, .7f), color, mixColor(color, Color.WHITE, .7f)
        };
      return new int[] {0xff626268, mixColor(color, 0xff85858b, .5f), color};
    }
    if (key.startsWith("balance_")) {
      if (key.endsWith("_hue"))
        return new int[] {
          0xffed686d, 0xffe5cb62, 0xff77c48b, 0xff64c8d4, 0xff7e9ee7, 0xffc586cc, 0xffed686d
        };
      if (key.endsWith("_saturation")) {
        String hue = key.substring(0, key.length() - "saturation".length()) + "hue";
        int color = hueColor((float) settings.optDouble(hue, 0));
        return new int[] {0xff626268, mixColor(color, 0xff85858b, .5f), color};
      }
    }
    return new int[] {AppStyle.SLIDER_TRACK, AppStyle.SLIDER_TRACK};
  }

  private int hueColor(float hue) {
    return Color.HSVToColor(new float[] {(hue % 360 + 360) % 360, .64f, .94f});
  }

  private int mixColor(int from, int to, float weight) {
    return Color.rgb(
        Math.round(Color.red(from) * (1 - weight) + Color.red(to) * weight),
        Math.round(Color.green(from) * (1 - weight) + Color.green(to) * weight),
        Math.round(Color.blue(from) * (1 - weight) + Color.blue(to) * weight));
  }

  private String number(String key, double value, String suffix) {
    if (key.equals("edge_amount") || key.equals("grade_sharpen_radius"))
      return String.format(Locale.US, "%.1f%s", value, suffix);
    if (key.equals("edge_frame_number") || key.equals("grade_sharpen"))
      return Long.toString(Math.round(value));
    if (key.equals("grade_texture")) {
      long rounded = Math.round(value);
      return rounded > 0 ? "+" + rounded : Long.toString(rounded);
    }
    if (suffix != null && suffix.trim().equals("%")) return Math.round(value) + suffix;
    return String.format(
        Locale.US, "%s%.2f%s", value > 0 && !suffix.contains("×") ? "+" : "", value, suffix);
  }

  private void loadCatalog() throws Exception {
    JSONObject j = new JSONObject(readAsset("catalog.json"));
    for (int i = 0; i < j.getJSONArray("films").length(); i++)
      films.add(new Stock(j.getJSONArray("films").getJSONObject(i)));
    for (int i = 0; i < j.getJSONArray("papers").length(); i++)
      papers.add(new Stock(j.getJSONArray("papers").getJSONObject(i)));
    films.sort(Comparator.comparing(s -> s.name));
    papers.sort(Comparator.comparing(s -> s.name));
  }

  private interface ByteProgress {
    void onBytes(long copied);
  }

  private static void copy(InputStream in, OutputStream out) throws IOException {
    copy(in, out, null);
  }

  private static void copy(InputStream in, OutputStream out, ByteProgress progress)
      throws IOException {
    byte[] bytes = new byte[262144];
    int n;
    long copied = 0;
    while ((n = in.read(bytes)) != -1) {
      out.write(bytes, 0, n);
      copied += n;
      if (progress != null) progress.onBytes(copied);
    }
  }

  private String readAsset(String path) throws IOException {
    try (InputStream s = getAssets().open(path);
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      copy(s, out);
      return out.toString("UTF-8");
    }
  }

  private Stock find(ArrayList<Stock> list, String id) {
    for (Stock s : list) if (s.id.equals(id)) return s;
    return null;
  }

  private Stock virtualSeasonalStock(SeasonalFilmPack.Entry entry) {
    Stock base = find(films, entry.baseFilmStock);
    String type = base == null ? "negative" : base.type;
    String antihalation = base == null ? "" : base.antihalation;
    boolean mono = base != null && base.monochrome;
    return new Stock(entry.id, entry.displayName, type, entry.basePrintStock, antihalation, mono);
  }

  private Stock findFilmStock(String id) {
    if (FilmStockPolicy.isNone(id)) return NO_FILM_STOCK;
    SeasonalFilmPack.Entry seasonal = SeasonalFilmPack.findById(id);
    if (seasonal != null) return virtualSeasonalStock(seasonal);
    return find(films, id);
  }

  private String filmDisplayName(String id) {
    if (FilmStockPolicy.isNone(id)) return "无";
    SeasonalFilmPack.Entry seasonal = SeasonalFilmPack.findById(id);
    if (seasonal != null) return seasonal.displayName;
    Stock stock = find(films, id);
    if (stock != null) return shortName(stock.name);
    String retired = SeasonalFilmPack.retiredFallbackStock(id);
    if (retired != null) {
      Stock fallback = find(films, retired);
      if (fallback != null) return shortName(fallback.name);
    }
    return "";
  }

  private String categoryForStockId(String id) {
    if (FilmStockPolicy.isNone(id)) return "全部";
    SeasonalFilmPack.Entry seasonal = SeasonalFilmPack.findById(id);
    if (seasonal != null) {
      return SeasonalFilmPack.isAvailableForPick() ? SeasonalFilmPack.CATEGORY : "全部";
    }
    String retired = SeasonalFilmPack.retiredFallbackStock(id);
    if (retired != null) {
      Stock fallback = find(films, retired);
      if (fallback != null) return category(fallback);
    }
    return category(find(films, id));
  }

  // The 68dp gallery needs distinct model numbers. Accessibility and borders keep the full model.
  private String filmCardLabel(Stock stock) {
    switch (stock.id) {
      case "kodak_portra_160nc": return "160NC";
      case "kodak_portra_400vc": return "400VC";
      case "kodak_pro_image_100": return "Pro 100";
      case "fujifilm_400": return "Fuji 400";
      case "fujifilm_eterna_250d": return "250D";
      case "fujifilm_eterna_vivid_160": return "Vivid 160";
      case "fujifilm_reala_500d": return "R 500D";
      case "fujifilm_astia_100f": return "100F";
      case "fujifilm_provia_400f": return "400F";
      case "kodak_double_x_5222": return "Double-X";
      case "kodak_tmax_p3200": return "P3200";
      case "ilford_ortho_plus_80": return "Ortho 80";
      default: return shortName(stock.name);
    }
  }

  private String shortName(String name) {
    return name.replace("Kodak ", "")
        .replace("Fujifilm ", "")
        .replace("Ilford ", "")
        .replace("Neopan 100 Acros II", "Acros II 100")
        .replace("Professional ", "")
        .replace("Crystal Archive Type II", "Crystal Archive")
        // Push 版本的名字带「(Push 1)」，在 71dp 的卡片里必然折行；图标上已经有 +1/+2 角标，
        // 名字只留型号即可，完整名称仍在 contentDescription 里。
        .replaceAll("\\s*\\(Push [12]\\)$", "");
  }

  private String maker(Stock s) {
    if (s == null || FilmStockPolicy.isNone(s.id) || s.id.indexOf('_') < 0) return "ORIGINAL";
    return s.id.substring(0, s.id.indexOf('_')).toUpperCase(Locale.ROOT);
  }

  private void updateStockLabels() {
    String id = resolvedFilmStock(settings);
    SeasonalFilmPack.Entry seasonal = SeasonalFilmPack.findById(id);
    Stock f = findFilmStock(id),
        p = find(papers, settings.optString("print_stock"));
    if (f != null && filmTitle != null) {
      filmTitle.setText(seasonal != null ? seasonal.displayName : shortName(f.name));
      filmSub.setText(
          seasonal != null ? SeasonalFilmPack.CATEGORY : maker(f) + " · " + category(f));
    }
    if (p != null && paperTitle != null) {
      if (seasonal != null) {
        paperTitle.setText(SeasonalFilmPack.PAPER_TITLE);
        paperSub.setText(SeasonalFilmPack.PAPER_SUBTITLE);
      } else {
        paperTitle.setText(shortName(p.name));
        paperSub.setText(
            maker(p)
                + (p.id.equals("kodak_2383") || p.id.equals("kodak_2393") ? " · 拷贝片" : " · 印相纸"));
      }
    }
  }

  private void chooseStock(View anchor, boolean isFilm) {
    if (exporting) return;
    ArrayList<Stock> list = isFilm ? films : availablePapers();
    String key = isFilm ? "film_stock" : "print_stock";
    String[] names = new String[list.size()];
    int selected = -1;
    for (int i = 0; i < names.length; i++) {
      Stock s = list.get(i);
      names[i] = s.name;
      if (s.id.equals(settings.optString(key))) selected = i;
    }
    PickerDialogs.choose(
        this,
        anchor,
        isFilm ? "选择胶片 · 光谱配置" : "选择相纸 / 拷贝片",
        names,
        selected,
        PickerDialogs.Style.PLAIN,
        PickerDialogs.LegacyList.RADIO,
        n -> {
          set(key, list.get(n).id);
          updateStockLabels();
          scheduleRender();
          buildPanel();
        });
  }

  private boolean positiveFilm() {
    Stock stock = findFilmStock(settings.optString("film_stock"));
    return stock != null && stock.type.equals("positive");
  }

  private boolean monochromeFilm() {
    return FilmStockPolicy.monochrome(settings.optString("film_stock"));
  }

  private ArrayList<Stock> availablePapers() {
    ArrayList<Stock> available = new ArrayList<>();
    for (Stock paper : papers)
      if (FilmStockPolicy.canPrint(settings.optString("film_stock"), paper.id))
        available.add(paper);
    return available;
  }

  private void normalizePaper(JSONObject recipe) {
    String filmId = resolvedFilmStock(recipe);
    SeasonalFilmPack.Entry seasonal = SeasonalFilmPack.findById(filmId);
    if (seasonal != null) {
      try {
        recipe.put("print_stock", seasonal.basePrintStock);
      } catch (JSONException ex) {
        throw new IllegalStateException(ex);
      }
      return;
    }
    Stock film = find(films, filmId);
    if (film == null) return;
    String paper = recipe.optString("print_stock");
    if (find(papers, paper) == null) paper = "";
    try {
      recipe.put("print_stock", FilmStockPolicy.paperFor(film.id, film.target, paper));
    } catch (JSONException ex) {
      throw new IllegalStateException(ex);
    }
  }

  private String params() {
    return params(settings, findFilmStock(settings.optString("film_stock")), sourceRaw);
  }

  private String params(JSONObject recipe, Stock stock) {
    return params(recipe, stock, sourceRaw);
  }

  private String resolvedFilmStock(JSONObject recipe) {
    String id = recipe == null ? "" : recipe.optString("film_stock");
    if (id == null || id.isEmpty() || id.equals("null")) return defaultFilmStock();
    if (FilmStockPolicy.isNone(id)) return FilmStockPolicy.NONE;
    if (SeasonalFilmPack.findById(id) != null) return id;
    Stock regular = find(films, id);
    if (regular != null) return regular.id;
    String retired = SeasonalFilmPack.retiredFallbackStock(id);
    if (retired != null && find(films, retired) != null) return retired;
    return defaultFilmStock();
  }

  private String resolvedPrintStock(JSONObject recipe, Stock film) {
    String id = recipe == null ? "" : recipe.optString("print_stock");
    if (id != null
        && !id.isEmpty()
        && !id.equals("null")
        && find(papers, id) != null
        && (film == null || FilmStockPolicy.canPrint(film.id, id))) return id;
    return film == null
        ? "kodak_portra_endura"
        : FilmStockPolicy.paperFor(film.id, film.target, "");
  }

  private String params(JSONObject recipe, Stock stock, boolean raw) {
    try {
      JSONObject j = new JSONObject();
      String userFilmId = resolvedFilmStock(recipe);
      SeasonalFilmPack.Entry seasonal = SeasonalFilmPack.findById(userFilmId);
      String filmStock = seasonal != null ? seasonal.baseFilmStock : userFilmId;
      Stock engineStock = find(films, filmStock);
      if (engineStock == null && stock != null && stock.id.equals(filmStock)) engineStock = stock;
      boolean positive = engineStock != null && engineStock.type.equals("positive");
      String[] keys = {
        "film_stock",
        "print_stock",
        "exposure_compensation_ev",
        "m_filter_shift",
        "y_filter_shift",
        "grain_amount",
        "halation_amount",
        "film_format_mm",
        "auto_exposure",
        "auto_exposure_method",
        "glare_amount",
        "dir_couplers_amount",
        "halation_scatter_amount",
        "halation_boost_ev",
        "density_curve_gamma",
        "antihalation_removed",
        "lens_blur_um",
        "scanner_lens_blur",
        "preflash_exposure"
      };
      String printStock =
          seasonal != null ? seasonal.basePrintStock : resolvedPrintStock(recipe, engineStock);
      for (String k : keys) if (recipe.has(k) && !recipe.isNull(k)) j.put(k, recipe.get(k));
      j.put("film_stock", filmStock);
      j.put("print_stock", printStock);
      j.put("input_color_space", raw ? "ProPhoto RGB" : "sRGB");
      j.put("input_cctf_decoding", !raw);
      j.put("output_color_space", "sRGB");
      j.put("output_cctf_encoding", true);
      j.put("preview_long_edge", 1024);
      j.put("scan_film", positive);
      double grainInput = recipe.optDouble("grain_amount", 1);
      double halationInput = recipe.optDouble("halation_amount", 1);
      if (seasonal != null) {
        grainInput = SeasonalFilmPack.applyGrain(seasonal, grainInput);
        halationInput = SeasonalFilmPack.applyHalation(seasonal, halationInput);
        j.put("grain_amount", grainInput);
        j.put("halation_amount", halationInput);
        j.put(
            "lens_blur_um",
            SeasonalFilmPack.applyLensBlur(seasonal, recipe.optDouble("lens_blur_um", 0)));
        j.put(
            "density_curve_gamma",
            SeasonalFilmPack.applyGamma(seasonal, recipe.optDouble("density_curve_gamma", 1)));
        j.put(
            "preflash_exposure",
            SeasonalFilmPack.applyPreflash(seasonal, recipe.optDouble("preflash_exposure", 0)));
      }
      j.put("grain_active", grainInput > 0);
      j.put("halation_active", halationInput > 0);
      j.put("glare_active", !positive && recipe.optDouble("glare_amount", 1) > 0);
      j.put(
          "dir_couplers_active",
          !FilmStockPolicy.monochrome(filmStock) && recipe.optDouble("dir_couplers_amount", 1) > 0);
      // Keep full DIR interlayer color matrix without cross-pixel diffusion so 1024px preview
      // and full-res export match cleanly on high-ISO noisy shadows.
      j.put("dir_couplers_diffusion_size_um", 0.0);
      SceneLatitudePolicy.Params latitude =
          SceneLatitudePolicy.fromSliders(
              recipe.optDouble(SceneLatitudePolicy.KEY_HIGHLIGHT, 0),
              recipe.optDouble(SceneLatitudePolicy.KEY_SHADOW, 0));
      j.put("scene_latitude_active", latitude.active);
      if (latitude.active) {
        j.put("scene_latitude_norm", latitude.norm);
        j.put("scene_latitude_highlight_knee", latitude.highlightKnee);
        j.put("scene_latitude_highlight_room", latitude.highlightRoom);
        j.put("scene_latitude_shadow_knee", latitude.shadowKnee);
        j.put("scene_latitude_shadow_room", latitude.shadowRoom);
        j.put("scene_latitude_rolloff", latitude.rolloff);
        j.put("scene_latitude_max_lift", latitude.maxLift);
      }
      j.put("contrast_mask_active", false);
      j.put("overscan_active", false);
      j.put("date_imprint_active", false);
      for (Map.Entry<String, Object> override :
          FilmStockPolicy.renderOverrides(
                  filmStock,
                  engineStock == null ? "" : engineStock.target,
                  printStock,
                  grainInput,
                  recipe.optString("camera_filter"),
                  recipe.optString("paper_grade", FilmStockPolicy.DEFAULT_PAPER_GRADE),
                  recipe.optDouble("print_brightness", 0),
                  recipe.optDouble("halation_headroom_ev", 4))
              .entrySet()) {
        j.put(override.getKey(), override.getValue());
      }
      return j.toString();
    } catch (JSONException ex) {
      throw new IllegalStateException(ex);
    }
  }

  private String openParams(String params) throws JSONException {
    JSONObject j = new JSONObject(params);
    j.put("product_defaults", true);
    return j.toString();
  }

  private String editParams() {
    return editParams(settings, sourceMetadata);
  }

  private String editParams(JSONObject recipe, JSONObject metadata) {
    return editParams(recipe, metadata, false);
  }

  private String editParams(JSONObject recipe, JSONObject metadata, boolean preserveFrameAlpha) {
    try {
      JSONObject j = new JSONObject(recipe.toString());
      j.remove("composite_second_path");
      File second = halfFrameFile(recipe);
      if ("half_frame".equals(recipe.optString("composite_mode")) && second != null && second.isFile())
        j.put("composite_second_path", second.getAbsolutePath());
      j.remove("edge_preserve_alpha");
      if (preserveFrameAlpha) j.put("edge_preserve_alpha", true);
      String userFilmId = resolvedFilmStock(recipe);
      SeasonalFilmPack.Entry seasonal = SeasonalFilmPack.findById(userFilmId);
      String filmStock = seasonal != null ? seasonal.baseFilmStock : userFilmId;
      Stock stock = find(films, filmStock);
      boolean monochrome = FilmStockPolicy.monochrome(filmStock);
      j.put("film_stock", filmStock);
      j.put(
          "print_stock",
          seasonal != null ? seasonal.basePrintStock : resolvedPrintStock(recipe, stock));
      if (monochrome) j.put("silver_highlight_edr", true);
      else j.remove("silver_highlight_edr");
      if (recipe.optInt(LIGHT_LEAK_AMOUNT) > 0)
        j.put("light_leak_monochrome", monochrome);
      if (usesFixedLightLeak(recipe)) {
        j.put(LIGHT_LEAK_PLACEMENT, lightLeakPlacement(recipe));
      }
      j.remove("seasonal_thumb_mode");
      if (FilmStockPolicy.isNone(userFilmId)) {
        j.remove("seasonal_overlay");
        j.put("film_label", "ORIGINAL");
        j.put("card_brand", "ORIGINAL");
        j.put("card_model", "ORIGINAL");
        j.put("card_full", "ORIGINAL");
        j.put("card_sub", "DIGITAL / ORIGINAL");
        j.put("card_iso", "AUTO");
        j.put("card_type", "ORIGINAL");
        j.put("card_proc", "DIGITAL");
        j.remove("card_canister");
      } else if (seasonal != null) {
        j.put("seasonal_overlay", seasonal.overlayId);
        j.put("film_label", seasonal.filmLabel);
        j.put("card_brand", seasonal.cardBrand);
        j.put("card_model", seasonal.cardModel);
        j.put("card_full", seasonal.cardFull);
        j.put("card_sub", seasonal.cardSub);
        j.put("card_iso", seasonal.cardIso);
        j.put("card_type", seasonal.cardType);
        j.put("card_proc", seasonal.cardProc);
        j.put("card_canister", seasonal.cardCanister);
      } else {
        j.remove("seasonal_overlay");
        j.remove("card_brand");
        j.remove("card_model");
        j.remove("card_full");
        j.remove("card_sub");
        j.remove("card_iso");
        j.remove("card_type");
        j.remove("card_proc");
        j.remove("card_canister");
        j.put("film_label", stock == null ? "" : shortName(stock.name));
      }
      j.put("card_date", new SimpleDateFormat("yyyy.MM.dd", Locale.US).format(new Date()));
      JSONObject source = metadata == null ? new JSONObject() : metadata;
      j.put("source_make", source.optString("make"));
      j.put("source_model", source.optString("model"));
      j.put("source_iso", source.optDouble("iso", 0));
      j.put("source_aperture", source.optDouble("aperture", 0));
      j.put("source_shutter", source.optDouble("shutter", 0));
      j.put("source_focal_mm", source.optDouble("focal_mm", 0));
      j.put("source_focal_35mm", source.optInt("focal_35mm", 0));
      long date = source.optLong("timestamp");
      if (date > 0)
        j.put(
            "source_datetime",
            new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(new Date(date)));
      return j.toString();
    } catch (JSONException ex) {
      throw new IllegalStateException(ex);
    }
  }

  private boolean galleryVisible() {
    boolean hostShown =
        (filmScrollRef != null && filmScrollRef.isShown())
            || (filmGridRef != null && filmGridRef.isShown());
    return !destroyed
        && selectedTab == 0
        && editorScreen.getVisibility() == View.VISIBLE
        && hostShown;
  }

  private void syncThumbCache() {
    String print = thumbFingerprint();
    if (print.equals(thumbPrint)) return;
    thumbPrint = print;
    ++thumbGeneration;
    thumbSource = null;
    // Never manually recycle cached bitmaps (RenderThread may still draw the last frame).
    for (ImageView view : thumbTargets.values()) view.setImageDrawable(null);
    filmThumbs.clear();
    thumbFailed.clear();
    thumbRetries.clear();
    thumbDiskChecked.clear();
    thumbDiskPending.clear();
    thumbStockDiskKeys.clear();
    cancelGalleryLookahead();
    resetGalleryPerf(print);
  }

  private void cancelGalleryLookahead() {
    galleryLookaheadActive = false;
    main.removeCallbacks(galleryLookaheadRunnable);
  }

  private void scheduleGalleryLookahead(long delayMs) {
    if (destroyed) return;
    main.removeCallbacks(galleryLookaheadRunnable);
    main.postDelayed(galleryLookaheadRunnable, delayMs);
  }

  /**
   * Quietly pre-renders off-screen gallery cards one by one while the user views the film strip
   * and the engine is idle. Yields immediately to scrolling, stock taps, or main preview renders.
   */
  private void pumpGalleryLookahead() {
    if (destroyed
        || !ready
        || source == null
        || exporting
        || activeImport != null
        || mainPreviewPending()
        || previewWorkTicket == revision
        || thumbBusy
        || edgeBusy
        || !thumbQueued.isEmpty()
        || !thumbDiskPending.isEmpty()
        || !galleryVisible()
        || thumbStocksRef.isEmpty()) {
      galleryLookaheadActive = false;
      return;
    }
    syncThumbCache();
    int total = thumbStocksRef.size();
    int anchor = 0;
    if (filmScrollRef != null && thumbStridePx > 0) {
      int rightEdge = filmScrollRef.getScrollX() + filmScrollRef.getWidth();
      anchor = Math.max(0, Math.min(total - 1, rightEdge / thumbStridePx));
    }
    String pickStock = null;
    ImageView pickView = null;
    for (int i = anchor; i < total; i++) {
      String id = thumbStocksRef.get(i);
      if (FilmStockPolicy.isNone(id) || filmThumbs.containsKey(id) || thumbFailed.contains(id))
        continue;
      pickStock = id;
      pickView = i < thumbViewsRef.size() ? thumbViewsRef.get(i) : null;
      break;
    }
    if (pickStock == null) {
      for (int i = anchor - 1; i >= 0; i--) {
        String id = thumbStocksRef.get(i);
        if (FilmStockPolicy.isNone(id) || filmThumbs.containsKey(id) || thumbFailed.contains(id))
          continue;
        pickStock = id;
        pickView = i < thumbViewsRef.size() ? thumbViewsRef.get(i) : null;
        break;
      }
    }
    if (pickStock == null) {
      galleryLookaheadActive = false;
      return;
    }
    galleryLookaheadActive = true;
    requestFilmThumb(pickStock, pickView);
  }

  private void bindFilmThumbBitmap(ImageView view, Bitmap bmp, boolean animate) {
    if (view == null || bmp == null) return;
    if (animate && AppMotion.enabled() && view.getDrawable() == null) {
      view.animate().cancel();
      view.setAlpha(0f);
      view.setImageBitmap(bmp);
      view.animate().alpha(1f).setDuration(90L).setInterpolator(EDITOR_EASING).start();
    } else {
      view.animate().cancel();
      if (view.getAlpha() != 1f) view.setAlpha(1f);
      view.setImageBitmap(bmp);
    }
  }

  private void resetGalleryPerf(String print) {
    galleryPerfPrint = print == null ? "" : print;
    galleryPerfStartMs = 0L;
    galleryPerfFirstCardLogged = false;
    galleryPerfFirstScreenLogged = false;
    galleryPerfTargetStocks.clear();
    galleryPerfRenders = 0;
    galleryPerfDiskHits = 0;
    galleryPerfProbesSkipped = 0;
    galleryPerfOpenSumMs = 0L;
    galleryPerfRenderSumMs = 0L;
  }

  private void beginGalleryPerfTarget(String stock) {
    if (FilmStockPolicy.isNone(stock)) return;
    if (galleryPerfStartMs == 0L) galleryPerfStartMs = SystemClock.elapsedRealtime();
    if (!galleryPerfFirstScreenLogged) galleryPerfTargetStocks.add(stock);
  }

  private void recordGalleryPerfResolved(
      String stock, boolean diskHit, long openMs, long renderMs) {
    if (FilmStockPolicy.isNone(stock) || galleryPerfStartMs == 0L) return;
    if (diskHit) {
      ++galleryPerfDiskHits;
    } else {
      ++galleryPerfRenders;
      galleryPerfOpenSumMs += Math.max(0L, openMs);
      galleryPerfRenderSumMs += Math.max(0L, renderMs);
    }
    long elapsed = Math.max(0L, SystemClock.elapsedRealtime() - galleryPerfStartMs);
    if (!galleryPerfFirstCardLogged) {
      galleryPerfFirstCardLogged = true;
      android.util.Log.i(
          "FilmGalleryPerf",
          "first_card ms="
              + elapsed
              + " stock="
              + stock
              + " raw="
              + sourceRaw
              + " source="
              + gallerySourceEdge()
              + " diskHit="
              + diskHit
              + " probesSkipped="
              + galleryPerfProbesSkipped);
    }
    if (!galleryPerfFirstScreenLogged && !galleryPerfTargetStocks.isEmpty()) {
      boolean allDone = true;
      for (String id : galleryPerfTargetStocks) {
        if (!filmThumbs.containsKey(id) && !thumbFailed.contains(id)) {
          allDone = false;
          break;
        }
      }
      if (allDone) {
        galleryPerfFirstScreenLogged = true;
        long avgRender =
            galleryPerfRenders > 0 ? galleryPerfRenderSumMs / galleryPerfRenders : 0L;
        android.util.Log.i(
            "FilmGalleryPerf",
            "first_screen ms="
                + elapsed
                + " cards="
                + galleryPerfTargetStocks.size()
                + " renders="
                + galleryPerfRenders
                + " diskHits="
                + galleryPerfDiskHits
                + " probesSkipped="
                + galleryPerfProbesSkipped
                + " openMs="
                + galleryPerfOpenSumMs
                + " renderMs="
                + galleryPerfRenderSumMs
                + " avgRenderMs="
                + avgRender
                + " source="
                + gallerySourceEdge()
                + " raw="
                + sourceRaw);
      }
    }
  }

  private static ScrollView findAncestorScrollView(View view) {
    ViewParent parent = view == null ? null : view.getParent();
    while (parent != null) {
      if (parent instanceof ScrollView sv) return sv;
      parent = parent.getParent();
    }
    return null;
  }

  private void refillThumbs() {
    if (!galleryVisible() || thumbViewsRef.isEmpty() || thumbStridePx <= 0) return;
    syncThumbCache();
    if (filmScrollRef != null) {
      fillVisibleThumbs(filmScrollRef, thumbViewsRef, thumbStocksRef, thumbStridePx, thumbSizePx);
    } else if (filmGridRef != null) {
      fillGridThumbs(thumbViewsRef, thumbStocksRef);
    }
  }

  private void fillGridThumbs(List<ImageView> views, List<String> stocks) {
    if (!galleryVisible() || filmGridRef == null) return;
    syncThumbCache();
    String active = settings.optString("film_stock");
    ScrollView sv = filmGridScrollRef;
    boolean cull = sv != null && sv.getHeight() > 0 && filmGridRef.getHeight() > 0;
    int viewTop = cull ? sv.getScrollY() - dp(160) : Integer.MIN_VALUE;
    int viewBottom = cull ? sv.getScrollY() + sv.getHeight() + dp(160) : Integer.MAX_VALUE;
    int gridOffsetY = 0;
    if (cull) {
      View cur = filmGridRef;
      while (cur != null && cur != sv) {
        gridOffsetY += cur.getTop();
        cur = cur.getParent() instanceof View p ? p : null;
      }
    }
    List<String> orderedStocks = new ArrayList<>();
    List<ImageView> orderedViews = new ArrayList<>();
    for (int pass = 0; pass < 2; pass++) {
      for (int i = 0; i < views.size(); i++) {
        String id = stocks.get(i);
        boolean isActive = id.equals(active);
        if ((pass == 0) != isActive) continue;
        ImageView view = views.get(i);
        if (cull && !isActive && view.getParent() instanceof View frame
            && frame.getParent() instanceof View card
            && card.getParent() instanceof View row) {
          int rowTop = gridOffsetY + row.getTop();
          int rowBottom = gridOffsetY + row.getBottom();
          if (rowBottom > rowTop && (rowBottom < viewTop || rowTop > viewBottom)) continue;
        }
        if (pass == 0 || !cull || (view.getParent() instanceof View f && f.getParent() instanceof View c2
            && c2.getParent() instanceof View r2 && (gridOffsetY + r2.getBottom() >= sv.getScrollY()
            && gridOffsetY + r2.getTop() <= sv.getScrollY() + sv.getHeight()))) {
          beginGalleryPerfTarget(id);
        }
        orderedStocks.add(id);
        orderedViews.add(view);
      }
    }
    requestFilmThumbBatch(orderedStocks, orderedViews);
    if (!thumbBusy && thumbQueued.isEmpty() && thumbDiskPending.isEmpty() && !mainPreviewPending()) {
      scheduleGalleryLookahead(galleryLookaheadActive ? 24L : 140L);
    }
  }

  /** Render visible cards plus a prefetch buffer, streaming smoothly over the isolated thumb session. */
  private void fillVisibleThumbs(
      HorizontalScrollView scroll,
      List<ImageView> views,
      List<String> stocks,
      int stridePx,
      int sizePx) {
    if (!galleryVisible() || scroll != filmScrollRef || scroll.getWidth() <= 0) return;
    syncThumbCache();
    int left = scroll.getScrollX(), right = left + scroll.getWidth();
    int leftMargin = dp(120);
    int rightMargin = dp(240);
    List<String> orderedStocks = new ArrayList<>();
    List<ImageView> orderedViews = new ArrayList<>();
    // Selected visible card first, then actual viewport, then the prefetch margin.
    for (int pass = 0; pass < 3; pass++) {
      for (int i = 0; i < views.size(); i++) {
        int l = i * stridePx, r = l + sizePx;
        boolean visible = r > left && l < right;
        int priority = visible ? (stocks.get(i).equals(settings.optString("film_stock")) ? 0 : 1) : 2;
        if (pass != priority || r < left - leftMargin || l > right + rightMargin) continue;
        if (visible) beginGalleryPerfTarget(stocks.get(i));
        orderedStocks.add(stocks.get(i));
        orderedViews.add(views.get(i));
      }
    }
    requestFilmThumbBatch(orderedStocks, orderedViews);
    if (!thumbBusy && thumbQueued.isEmpty() && thumbDiskPending.isEmpty() && !mainPreviewPending()) {
      scheduleGalleryLookahead(galleryLookaheadActive ? 24L : 140L);
    }
  }

  /**
   * Warm the first few neutral gallery cards while the editor is idle. Rendering still goes
   * through the same single worker and never starts while a main preview is pending; the only
   * effect is that opening the gallery later finds those cards ready.
   */
  private void warmGalleryThumbs() {
    if (destroyed
        || !ready
        || source == null
        || exporting
        || activeImport != null
        || mainPreviewPending()
        || thumbBusy
        || edgeBusy
        || selectedTab == 4
        || galleryVisible()
        || editorScreen.getVisibility() != View.VISIBLE
        || thumbStocksRef.isEmpty()) return;
    syncThumbCache();
    String print =
        thumbFingerprint() + ":" + gallerySourceEdge() + ":" + settings.optString("film_stock");
    if (!print.equals(warmPrint)) {
      warmPrint = print;
      warmIndex = 0;
      warmStocks.clear();
      String current = settings.optString("film_stock");
      if (!FilmStockPolicy.isNone(current) && thumbStocksRef.contains(current))
        warmStocks.add(current);
      for (String stock : thumbStocksRef) {
        if (warmStocks.size() >= GALLERY_WARM_COUNT) break;
        if (!FilmStockPolicy.isNone(stock) && !warmStocks.contains(stock)) warmStocks.add(stock);
      }
    }
    while (warmIndex < warmStocks.size()) {
      int before = warmIndex;
      String stock = warmStocks.get(warmIndex++);
      if (FilmStockPolicy.isNone(stock)
          || filmThumbs.containsKey(stock)
          || thumbFailed.contains(stock)) continue;
      requestFilmThumb(stock, null);
      if (thumbBusy) return;
      String diskKey = thumbStockDiskKeys.get(stock);
      boolean pendingDisk = diskKey != null && thumbDiskPending.containsKey(diskKey);
      boolean resolved = filmThumbs.containsKey(stock) || thumbFailed.contains(stock);
      if (!resolved) {
        // Either a disk probe is in flight or a main preview has priority. Retry the same card
        // when that work reports back, instead of silently skipping it.
        warmIndex = before;
        return;
      }
      if (pendingDisk) {
        warmIndex = before;
        return;
      }
    }
  }

  /** Neutral recipe shared by the gallery render and its disk hydration. */
  private String[] filmThumbParams(String stock) {
    try {
      SeasonalFilmPack.Entry seasonal = SeasonalFilmPack.findById(stock);
      Stock choice = findFilmStock(stock);
      JSONObject recipe = new JSONObject();
      recipe.put("film_stock", stock);
      recipe.put(
          "print_stock",
          seasonal != null
              ? seasonal.basePrintStock
              : (choice != null && find(papers, choice.target) != null
                  ? choice.target
                  : "kodak_portra_endura"));
      recipe.put("exposure_compensation_ev", 0);
      recipe.put(SceneLatitudePolicy.KEY_HIGHLIGHT, 0);
      recipe.put(SceneLatitudePolicy.KEY_SHADOW, 0);
      recipe.put("print_brightness", 0);
      recipe.put("m_filter_shift", 0);
      recipe.put("y_filter_shift", 0);
      recipe.put("camera_filter", "");
      recipe.put("paper_grade", FilmStockPolicy.DEFAULT_PAPER_GRADE);
      recipe.put("grain_amount", 1);
      recipe.put("halation_amount", 1);
      recipe.put("halation_headroom_ev", 4);
      recipe.put("film_format_mm", 36);
      // Match the main canvas default (auto_exposure = false): DNGs already apply
      // BaselineExposure during linear RAW decode, so forcing auto_exposure here
      // double-brightens film and preset thumbnails on dark or high-contrast RAW scenes.
      recipe.put("auto_exposure", false);
      recipe.put("auto_exposure_method", "balanced");
      recipe.put("glare_amount", 1);
      recipe.put("dir_couplers_amount", 1);
      recipe.put("halation_scatter_amount", 1);
      recipe.put("density_curve_gamma", 1);
      JSONObject j = new JSONObject(params(recipe, choice));
      // Neutral recipe only: user exposure/curves/HSL/paper/grain/date edits stay in the main view.
      // Engine constraints: minimum 800, product_defaults only in the separate open parameters.
      j.put("preview_long_edge", 800);
      String renderParams = CanonicalJson.canonicalize(j.toString());
      return new String[] {renderParams, CanonicalJson.canonicalize(openParams(renderParams))};
    } catch (JSONException ex) {
      return null;
    }
  }

  private String filmThumbDiskKey(String stock, String renderParams) {
    File file = sourceFile;
    if (file == null || renderParams == null) return null;
    String photoKey = ThumbnailDiskCache.key(file.getAbsolutePath());
    SeasonalFilmPack.Entry seasonal = SeasonalFilmPack.findById(stock);
    String schema =
        (sourceRaw ? "neutral-gallery-v8-direct-raw" : "neutral-gallery-v8-direct-raster")
            + (seasonal != null ? ":seasonal-v1:" + seasonal.id + ":" + seasonal.overlayId : "");
    return photoKey
        + "-"
        + ThumbnailDiskCache.key(
            schema,
            file.getAbsolutePath(),
            Long.toString(file.length()),
            Long.toString(file.lastModified()),
            galleryBackendKey(),
            Integer.toString(gallerySourceEdge()),
            renderParams,
            Integer.toString(galleryThumbEdge()));
  }

  /**
   * Queues cached neutral thumbnails on {@code thumbnailIo} so opening the film tab never blocks
   * the UI thread with synchronous multi-file PNG decoding, and routes hits through
   * {@link #cacheFilmThumb} so the LRU memory budget stays enforced.
   */
  private void hydrateFilmSamplesFromDisk(List<String> stocks, int limit) {
    if (filmDiskCache == null || sourceFile == null || stocks.isEmpty() || thumbnailIo.isShutdown())
      return;
    final int generation = thumbGeneration;
    final String fingerprint = thumbPrint;
    final String backendKey = galleryBackendKey();
    int queued = 0;
    for (String stock : stocks) {
      if (queued >= limit) break;
      if (FilmStockPolicy.isNone(stock)
          || filmThumbs.containsKey(stock)
          || thumbFailed.contains(stock)) continue;
      String[] neutral = filmThumbParams(stock);
      if (neutral == null) continue;
      String diskKey = filmThumbDiskKey(stock, neutral[0]);
      if (diskKey == null) continue;
      thumbStockDiskKeys.put(stock, diskKey);
      if (thumbDiskChecked.contains(diskKey) || thumbDiskPending.containsKey(diskKey)) continue;
      if (filmDiskCache.isIndexed() && !filmDiskCache.containsKey(diskKey)) {
        thumbDiskChecked.add(diskKey);
        ++galleryPerfProbesSkipped;
        continue;
      }
      thumbDiskPending.put(diskKey, generation);
      ++queued;
      thumbnailIo.execute(
          () -> {
            Bitmap saved = null;
            File entry = filmDiskCache.get(diskKey);
            if (entry != null) {
              BitmapFactory.Options bounds = new BitmapFactory.Options();
              bounds.inJustDecodeBounds = true;
              BitmapFactory.decodeFile(entry.getAbsolutePath(), bounds);
              if (bounds.outWidth > 0
                  && bounds.outHeight > 0
                  && Math.max(bounds.outWidth, bounds.outHeight) <= 512) {
                saved = BitmapFactory.decodeFile(entry.getAbsolutePath());
              }
              if (saved == null) filmDiskCache.remove(diskKey);
            }
            Bitmap hit = saved;
            thumbnailDeliveries.post(
                main,
                hit,
                () -> {
                  if (Integer.valueOf(generation).equals(thumbDiskPending.get(diskKey)))
                    thumbDiskPending.remove(diskKey);
                  boolean current =
                      !destroyed
                          && generation == thumbGeneration
                          && fingerprint.equals(thumbFingerprint())
                          && backendKey.equals(galleryBackendKey());
                  if (current) {
                    thumbDiskChecked.add(diskKey);
                    if (hit != null) {
                      ++thumbDiskHits;
                      cacheFilmThumb(stock, hit);
                      ImageView live = thumbTargets.get(stock);
                      if (live != null && stock.equals(live.getTag()))
                        bindFilmThumbBitmap(live, hit, true);
                      recordGalleryPerfResolved(stock, true, 0L, 0L);
                    }
                  } else Bitmaps.release(hit);
                  if (!destroyed) {
                    refillThumbs();
                    warmGalleryThumbs();
                  }
                });
          });
    }
  }

  private void requestFilmThumb(String stock, ImageView target) {
    requestFilmThumbBatch(
        java.util.Collections.singletonList(stock),
        java.util.Collections.singletonList(target));
  }

  private void requestFilmThumbBatch(List<String> orderedStocks, List<ImageView> orderedViews) {
    if (orderedStocks == null || orderedStocks.isEmpty()) return;
    final Bitmap input = source;
    final File file = sourceFile;
    final boolean raw = sourceRaw;
    final int generation = thumbGeneration;
    final String fingerprint = thumbPrint;
    final int postLongEdge = galleryThumbEdge();
    final int sourceEdge = gallerySourceEdge();
    final SpectralRenderer activeRenderer = renderer;
    final String backendKey = galleryBackendKey();
    final String photoKey = file == null ? null : ThumbnailDiskCache.key(file.getAbsolutePath());
    final boolean renderAllowed =
        ready
            && input != null
            && activeRenderer != null
            && activeImport == null
            && !thumbBusy
            && !edgeBusy
            && !exporting
            && !mainPreviewPending()
            && previewWorkTicket != revision;
    // Stream 1 card at a time over the persistent isolated thumb_session (IPC overhead is ~1-2ms),
    // avoiding chunk popping during horizontal scroll and keeping stock-tap preemption immediate.
    final int maxBatch = 1;

    List<String> batchStocks = null;
    List<String> batchRenderParams = null;
    List<String> batchOpenParams = null;
    List<String> batchEdits = null;
    List<String> batchDiskKeys = null;
    Set<String> seenInBatch = null;

    for (int idx = 0; idx < orderedStocks.size(); idx++) {
      String stock = orderedStocks.get(idx);
      ImageView target =
          orderedViews != null && idx < orderedViews.size() ? orderedViews.get(idx) : null;
      if (FilmStockPolicy.isNone(stock)) {
        Bitmap orig = originalFilmThumb();
        if (orig != null) {
          if (target != null) target.setImageBitmap(orig);
          ImageView live = thumbTargets.get(stock);
          if (live != null && live != target && stock.equals(live.getTag()))
            live.setImageBitmap(orig);
        }
        continue;
      }
      Bitmap cached = filmThumbs.get(stock);
      if (cached != null && !cached.isRecycled()) {
        if (target != null) bindFilmThumbBitmap(target, cached, false);
        continue;
      }
      if (thumbFailed.contains(stock)
          || input == null
          || !ready
          || activeImport != null
          || activeRenderer == null) continue;
      String knownKey = thumbStockDiskKeys.get(stock);
      if (knownKey != null && thumbDiskPending.containsKey(knownKey)) continue;
      if (!renderAllowed
          && (file == null || (knownKey != null && thumbDiskChecked.contains(knownKey)))) continue;

      String[] neutral = filmThumbParams(stock);
      if (neutral == null) {
        thumbFailed.add(stock);
        continue;
      }
      final String renderParams = neutral[0], openParams1 = neutral[1];
      final String diskKey = filmThumbDiskKey(stock, renderParams);
      if (diskKey != null) thumbStockDiskKeys.put(stock, diskKey);
      if (diskKey != null && !thumbDiskChecked.contains(diskKey)) {
        if (filmDiskCache != null
            && filmDiskCache.isIndexed()
            && !filmDiskCache.containsKey(diskKey)) {
          // O(1) in-memory miss: skip async disk I/O round-trip and enter the render queue directly.
          thumbDiskChecked.add(diskKey);
          ++galleryPerfProbesSkipped;
        } else {
          if (!thumbDiskPending.containsKey(diskKey)) {
            thumbDiskPending.put(diskKey, generation);
            thumbnailIo.execute(
                () -> {
                  Bitmap saved = null;
                  File entry = filmDiskCache.get(diskKey);
                  if (entry != null) {
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(entry.getAbsolutePath(), bounds);
                    if (bounds.outWidth > 0
                        && bounds.outHeight > 0
                        && Math.max(bounds.outWidth, bounds.outHeight) <= 512)
                      saved = BitmapFactory.decodeFile(entry.getAbsolutePath());
                    if (saved == null) filmDiskCache.remove(diskKey);
                  }
                  Bitmap hit = saved;
                  thumbnailDeliveries.post(
                      main,
                      hit,
                      () -> {
                        if (Integer.valueOf(generation).equals(thumbDiskPending.get(diskKey)))
                          thumbDiskPending.remove(diskKey);
                        boolean current =
                            !destroyed
                                && generation == thumbGeneration
                                && fingerprint.equals(thumbFingerprint())
                                && backendKey.equals(galleryBackendKey());
                        if (current) {
                          thumbDiskChecked.add(diskKey);
                          if (hit != null) {
                            ++thumbDiskHits;
                            cacheFilmThumb(stock, hit);
                            ImageView live = thumbTargets.get(stock);
                            if (live != null && stock.equals(live.getTag()))
                              bindFilmThumbBitmap(live, hit, true);
                            recordGalleryPerfResolved(stock, true, 0L, 0L);
                          }
                        } else Bitmaps.release(hit);
                        if (!destroyed) {
                          refillThumbs();
                          warmGalleryThumbs();
                        }
                      });
                });
          }
          continue;
        }
      }

      if (!renderAllowed) continue;
      if (batchStocks != null && batchStocks.size() >= maxBatch) continue;
      if (seenInBatch != null && seenInBatch.contains(stock)) continue;
      if (batchStocks == null) {
        batchStocks = new ArrayList<>(maxBatch);
        batchRenderParams = new ArrayList<>(maxBatch);
        batchOpenParams = new ArrayList<>(maxBatch);
        batchEdits = new ArrayList<>(maxBatch);
        batchDiskKeys = new ArrayList<>(maxBatch);
        seenInBatch = new HashSet<>(maxBatch * 2);
      }
      seenInBatch.add(stock);
      batchStocks.add(stock);
      batchRenderParams.add(renderParams);
      batchOpenParams.add(openParams1);
      SeasonalFilmPack.Entry seasonalThumb = SeasonalFilmPack.findById(stock);
      String thumbEdits;
      if (seasonalThumb != null) {
        thumbEdits =
            "{\"seasonal_overlay\":\""
                + seasonalThumb.overlayId
                + "\",\"seasonal_thumb_mode\":true}";
      } else {
        thumbEdits = FilmStockPolicy.monochrome(stock) ? "{\"silver_highlight_edr\":true}" : "{}";
      }
      batchEdits.add(thumbEdits);
      batchDiskKeys.add(diskKey);
    }

    if (batchStocks == null || batchStocks.isEmpty()) return;

    final List<String> finalStocks = batchStocks;
    final String[] paramsArray = batchRenderParams.toArray(new String[0]);
    final String[] editsArray = batchEdits.toArray(new String[0]);
    final String firstOpenParams = batchOpenParams.get(0);
    final List<String> finalDiskKeys = batchDiskKeys;

    thumbBusy = true;
    thumbQueued.addAll(finalStocks);
    worker.execute(
        () -> {
          List<Bitmap> madeList = null;
          boolean failed = false;
          long openMs = 0L;
          long renderMs = 0L;
          try {
            if (!destroyed
                && generation == thumbGeneration
                && activeRenderer == renderer
                && !mainPreviewPending()) {
              long started = SystemClock.elapsedRealtime();
              if (thumbSource != input) {
                // Dedicated native thumb_session: opening it never invalidates openedSource or
                // the main preview session, eliminating main<->gallery open ping-pong.
                if (raw && file != null) {
                  activeRenderer.openThumbRaw(
                      file.getAbsolutePath(), firstOpenParams, sourceEdge);
                } else {
                  // Reuse the editor's oriented, color-managed decode at card size.
                  Bitmap small = downscalePreview(input, sourceEdge);
                  activeRenderer.openThumb(small, firstOpenParams);
                }
                thumbSource = input;
                ++thumbOpenCount;
              }
              long opened = SystemClock.elapsedRealtime();
              openMs = opened - started;
              madeList =
                  activeRenderer.renderThumbBatch(paramsArray, editsArray, postLongEdge, false);
              long rendered = SystemClock.elapsedRealtime();
              renderMs = rendered - opened;
              ++thumbBatchCount;

              int produced = 0;
              Bitmap sampleBmp = null;
              if (madeList != null) {
                for (int i = 0; i < Math.min(madeList.size(), finalStocks.size()); i++) {
                  Bitmap made = madeList.get(i);
                  if (made == null) continue;
                  ++produced;
                  ++thumbRenderCount;
                  if (sampleBmp == null) sampleBmp = made;
                  final String stockId = finalStocks.get(i);
                  final String dKey = finalDiskKeys.get(i);
                  if (!destroyed
                      && dKey != null
                      && backendKey.equals(galleryBackendKey())
                      && !removedGalleryPhotos.contains(photoKey)
                      && thumbWrites.get() < 4) {
                    Bitmap diskCopy = made.copy(Bitmap.Config.ARGB_8888, false);
                    if (diskCopy != null) {
                      thumbWrites.incrementAndGet();
                      try {
                        thumbnailIo.execute(
                            () -> {
                              long writeStart = SystemClock.elapsedRealtime();
                              try {
                                if (!destroyed && !removedGalleryPhotos.contains(photoKey)) {
                                  filmDiskCache.put(
                                      dKey,
                                      output ->
                                          diskCopy.compress(
                                                  Bitmap.CompressFormat.JPEG, 92, output)
                                              && !removedGalleryPhotos.contains(photoKey));
                                }
                              } catch (IOException ex) {
                                android.util.Log.w("FilmThumb", "Disk cache unavailable", ex);
                              } finally {
                                long writeMs = SystemClock.elapsedRealtime() - writeStart;
                                android.util.Log.d(
                                    "FilmThumb", stockId + " diskWrite=" + writeMs + "ms");
                                Bitmaps.release(diskCopy);
                                thumbWrites.decrementAndGet();
                                main.post(
                                    () -> {
                                      refillThumbs();
                                      warmGalleryThumbs();
                                    });
                              }
                            });
                      } catch (RejectedExecutionException closed) {
                        Bitmaps.release(diskCopy);
                        thumbWrites.decrementAndGet();
                      }
                    }
                  }
                }
              }
              if (produced > 0 && sampleBmp != null) {
                android.util.Log.i(
                    "FilmThumb",
                    "batch size="
                        + produced
                        + " opened="
                        + openMs
                        + "ms rendered="
                        + renderMs
                        + "ms avg="
                        + (renderMs / produced)
                        + "ms bitmap="
                        + sampleBmp.getWidth()
                        + "x"
                        + sampleBmp.getHeight()
                        + " source="
                        + sourceEdge
                        + " stocks="
                        + finalStocks);
              }
            }
          } catch (Throwable ex) {
            failed = true;
            // Only reset the isolated gallery thumb_session; main preview session stays intact.
            thumbSource = null;
            android.util.Log.w("FilmThumb", "batch " + finalStocks + " failed", ex);
          }
          final List<Bitmap> results = madeList;
          final boolean error = failed;
          final long finalOpenMs = openMs;
          final long finalRenderMs = renderMs;
          thumbnailDeliveries.postBatch(
              main,
              results,
              () -> {
                thumbBusy = false;
                thumbQueued.removeAll(finalStocks);
                boolean current =
                    !destroyed
                        && generation == thumbGeneration
                        && fingerprint.equals(thumbFingerprint());
                if (current && results != null) {
                  int validCount = 0;
                  for (int i = 0; i < Math.min(results.size(), finalStocks.size()); i++) {
                    if (results.get(i) != null) ++validCount;
                  }
                  long perCardMs = validCount > 0 ? finalRenderMs / validCount : 0L;
                  long remMs = validCount > 0 ? finalRenderMs - perCardMs * validCount : 0L;
                  int seenValid = 0;
                  for (int i = 0; i < results.size(); i++) {
                    Bitmap bmp = results.get(i);
                    if (i >= finalStocks.size() || bmp == null) {
                      Bitmaps.release(bmp);
                      continue;
                    }
                    String stockId = finalStocks.get(i);
                    thumbRetries.remove(stockId);
                    cacheFilmThumb(stockId, bmp);
                    ImageView live = thumbTargets.get(stockId);
                    if (live != null && stockId.equals(live.getTag()))
                      bindFilmThumbBitmap(live, bmp, true);
                    long cardOpen = seenValid == 0 ? finalOpenMs : 0L;
                    long cardRender = perCardMs + (seenValid == 0 ? remMs : 0L);
                    ++seenValid;
                    recordGalleryPerfResolved(stockId, false, cardOpen, cardRender);
                  }
                } else if (results != null) {
                  for (Bitmap bmp : results) Bitmaps.release(bmp);
                }
                boolean retry = false;
                if (current && error) {
                  for (String stockId : finalStocks) {
                    int attempts = thumbRetries.getOrDefault(stockId, 0) + 1;
                    thumbRetries.put(stockId, attempts);
                    if (attempts < 3) retry = true;
                    else thumbFailed.add(stockId);
                  }
                }
                if (!destroyed) {
                  if (selectedTab == 4) {
                    pumpEdgeThumbs();
                  } else {
                    if (!retry) {
                      refillThumbs();
                      warmGalleryThumbs();
                    } else {
                      main.postDelayed(this::refillThumbs, 800);
                    }
                  }
                }
              });
        });
  }

  private String galleryBackendKey() {
    SpectralRenderer current = renderer;
    return filmCacheResources + ":" + (current == null ? "" : current.backend() + ":" + current.capabilities());
  }

  private int galleryThumbEdge() {
    // 68dp cards on phones and ~72-96dp on foldables stay crisp at 3-4x density with 208..288px,
    // cutting per-stock spectral pixel work by >50%.
    return Math.max(208, Math.min(288, dp(76)));
  }

  /**
   * The gallery renders at exactly the size the card shows. The engine shares a source at or
   * below the live tier, so this is also the pixel count the film simulation develops: a larger
   * source was developed and then downscaled again, paying ~40% more per stock for detail the
   * card never displays.
   */
  private int gallerySourceEdge() {
    return galleryThumbEdge();
  }

  private static Bitmap downscalePreview(Bitmap input, int longEdge) {
    int width = input.getWidth();
    int height = input.getHeight();
    int current = Math.max(width, height);
    if (current <= longEdge) return input;
    float scale = longEdge / (float) current;
    return Bitmap.createScaledBitmap(
        input, Math.max(1, Math.round(width * scale)), Math.max(1, Math.round(height * scale)), true);
  }

  private void cacheFilmThumb(String stock, Bitmap bitmap) {
    filmThumbs.put(stock, bitmap);
    trimThumbCache();
  }

  private void trimThumbCache() {
    long bytes = 0;
    for (Bitmap bitmap : filmThumbs.values()) bytes += bitmapBytes(bitmap);
    if (bytes <= GALLERY_CACHE_BYTES) return;
    Iterator<Map.Entry<String, Bitmap>> oldest = filmThumbs.entrySet().iterator();
    while (bytes > GALLERY_CACHE_BYTES && oldest.hasNext()) {
      Map.Entry<String, Bitmap> entry = oldest.next();
      Bitmap stale = entry.getValue();
      bytes -= bitmapBytes(stale);
      ImageView target = thumbTargets.get(entry.getKey());
      if (target != null && entry.getKey().equals(target.getTag()))
        target.setImageDrawable(null);
      oldest.remove();
      // Never manually recycle evicted cache bitmaps; let GC reclaim after RenderThread finishes.
    }
  }

  private long bitmapBytes(Bitmap bitmap) {
    return bitmap == null || bitmap.isRecycled() ? 0 : bitmap.getAllocationByteCount();
  }

  /** Gallery recipes are fixed defaults; only photo/engine identity invalidates their results. */
  private String thumbFingerprint() {
    // Reopening the same file must not throw away valid thumbnails. Identity is only needed for
    // the in-memory demo bitmap; file-backed photos use path, length and mtime.
    String photo =
        sourceFile == null
            ? "demo:" + System.identityHashCode(source)
            : sourceFile.getAbsolutePath()
                + ":"
                + sourceFile.length()
                + ":"
                + sourceFile.lastModified();
    return photoLoadGeneration
        + ":"
        + engineBootGeneration
        + ":"
        + photo
        + ":"
        + gallerySourceEdge()
        + ":"
        + galleryBackendKey();
  }

  private boolean mainPreviewPending() {
    return editorSourceLoading || mainPreviewRevision == revision;
  }

  private void scheduleRender() {
    scheduleRender(null);
  }

  private void scheduleRender(Runnable onRendered) {
    scheduleRender(onRendered, 220);
  }

  private void scheduleEditorEntryRender(long started) {
    scheduleRender(
        () ->
            android.util.Log.i(
                "SpektraPreview",
                "entry_to_preview=" + (SystemClock.elapsedRealtime() - started) + "ms"),
        0);
  }

  private static boolean hasGeometryOrBorderEdits(JSONObject edits) {
    double gx = edits.optDouble("geo_x", 0);
    double gy = edits.optDouble("geo_y", 0);
    double gw = edits.optDouble("geo_w", 1);
    double gh = edits.optDouble("geo_h", 1);
    double angle = edits.optDouble("geo_angle", 0);
    int turns = ((edits.optInt("geo_turns", 0) % 4) + 4) % 4;
    boolean flipH = edits.optBoolean("geo_flip_h", false);
    boolean flipV = edits.optBoolean("geo_flip_v", false);
    String edgeStyle = edits.optString("edge_style", "none");
    return "half_frame".equals(edits.optString("composite_mode"))
        || Math.abs(gx) > 1e-6
        || Math.abs(gy) > 1e-6
        || Math.abs(gw - 1.0) > 1e-6
        || Math.abs(gh - 1.0) > 1e-6
        || Math.abs(angle) > 1e-6
        || turns != 0
        || flipH
        || flipV
        || (!edgeStyle.isEmpty() && !"none".equals(edgeStyle));
  }

  private void clearCompareCache() {
    synchronized (compareCacheLock) {
      cachedCompareSource = null;
      cachedCompareKey = "";
      cachedCompareBitmap = null;
    }
  }

  private void sweepOrphanedTempFiles() {
    long cutoff = System.currentTimeMillis() - 60_000L;
    File[] files = getFilesDir().listFiles((d, n) -> n.startsWith("import-") && n.endsWith(".pending"));
    if (files != null) {
      for (File f : files) if (f.lastModified() < cutoff) f.delete();
    }
    File[] cacheFiles =
        getCacheDir()
            .listFiles(
                (d, n) ->
                    n.startsWith("SpektraLens_")
                        || n.startsWith("Spektra_lighttable_")
                        || n.startsWith("uhdr-")
                        || n.endsWith(".sdr.rgb8")
                        || n.endsWith(".gainmap.gray8")
                        || n.endsWith(".exif.bin"));
    if (cacheFiles != null) {
      for (File f : cacheFiles) if (f.lastModified() < cutoff) f.delete();
    }
  }

  private void scheduleRender(Runnable onRendered, long delayMs) {
    releaseExportSession();
    if (activeImport != null || editorSourceLoading) return;
    String now = settings.toString();
    if (committed != null && !committed.equals(now)) {
      Frame active = findFrame(activeId);
      if (active != null) active.edited = true;
      undoStack.push(committed);
      while (undoStack.size() > 30) undoStack.removeLast();
      redoStack.clear();
    }
    committed = now;
    updateHistoryButtons();
    prefs.edit().putString("settings", settings.toString()).apply();
    saveActiveFrame();
    int ticket = ++revision;
    ++editRevision;
    if (!ready || source == null || exporting) {
      mainPreviewRevision = -1;
      return;
    }
    mainPreviewRevision = ticket;
    previewWorkTicket = ticket;
    exportButton.setEnabled(false);
    setEditorExportLabel("正在显影…");
    String stockTitle = filmDisplayName(resolvedFilmStock(settings));
    setStatus(
        stockTitle.isEmpty() ? "照片已读取 · 正在显影" : "照片已读取 · 正在显影 · " + stockTitle, true);
    main.postDelayed(
        () -> {
          if (!destroyed
              && ticket == revision
              && activeImport == null
              && !exportButton.isEnabled()) {
            setStatus("照片已读取 · 显影响应较慢，可查看诊断", false, true);
            setEditorExportLabel("查看显影诊断");
            exportButton.setEnabled(true);
            exportButton.setOnClickListener(v -> showDiagnostics());
          }
        },
        30000);
    if (pending != null) main.removeCallbacks(pending);
    pending =
        () -> {
          String p = params();
          String recipeForResult = settings.toString();
          Bitmap input = source;
          String edits = editParams(settings, sourceMetadata, true);
          File original = sourceFile;
          boolean raw = sourceRaw;
          worker.execute(
              () -> {
                if (ticket != revision || destroyed) return;
                try {
                  ensureOpen(input, original, raw, p);
                  long start = System.nanoTime();
                  PreviewAnalysis nextAnalysis =
                      histogramVisible ? renderer.renderAnalyzed(p, edits) : null;
                  Bitmap image =
                      nextAnalysis != null
                          ? nextAnalysis.preview
                          : renderer.renderPreview(p, edits);
                  JSONObject comparison = new JSONObject(edits);
                  comparison.remove("edge_preserve_alpha");
                  comparison.remove("silver_highlight_edr");
                  comparison.remove("seasonal_overlay");
                  comparison.remove("seasonal_thumb_mode");
                  comparison.remove("half_frame_ev_a");
                  comparison.remove("half_frame_ev_b");
                  comparison.put("grade_enabled", false);
                  comparison.put("date_enabled", false);
                  comparison.remove(LIGHT_LEAK_AMOUNT);
                  Bitmap before;
                  if (!hasGeometryOrBorderEdits(comparison)) {
                    before = input;
                  } else {
                    String compareKey = CanonicalJson.canonicalize(comparison.toString());
                    Bitmap cached = null;
                    synchronized (compareCacheLock) {
                      if (cachedCompareSource == input
                          && compareKey.equals(cachedCompareKey)
                          && cachedCompareBitmap != null
                          && !cachedCompareBitmap.isRecycled()) {
                        cached = cachedCompareBitmap;
                      }
                    }
                    if (cached != null) {
                      before = cached;
                    } else {
                      before = renderer.editBitmap(input, compareKey);
                      synchronized (compareCacheLock) {
                        cachedCompareSource = input;
                        cachedCompareKey = compareKey;
                        cachedCompareBitmap = before;
                      }
                    }
                  }
                  double sec = (System.nanoTime() - start) / 1e9;
                  android.util.Log.i(
                      "SpektraPreview",
                      String.format(java.util.Locale.US, "develop=%.0fms", sec * 1000));
                  ui(
                      () -> {
                        if (ticket != revision) {
                          Bitmaps.release(image);
                          return;
                        }
                        Bitmap old = developed;
                        developed = image;
                        developedPhotoId = activeId;
                        developedRecipe = recipeForResult;
                        compared = before;
                        photo.images(before, image);
                        setPreviewAnalysis(nextAnalysis);
                        if (old != image) Bitmaps.release(old);
                        setStatus(
                            String.format(
                                Locale.CHINA,
                                "%d × %d · 本次显影 %.2f 秒",
                                image.getWidth(),
                                image.getHeight(),
                                sec),
                            false);
                        setEditorExportLabel("导出照片");
                        exportButton.setEnabled(true);
                        exportButton.setOnClickListener(v -> exportOptions());
                        // A finished preview proves the renderer is healthy again.
                        cpuRecoveryCount = 0;
                        previewWorkTicket = -1;
                        mainPreviewRevision = -1;
                        requestHistogramAnalysis();
                        // The main preview just released the engine slot: border samples go first so
                        // the border page is warm by the time the user switches tools.
                        if (!edgeSlots.isEmpty()) {
                          pumpEdgeThumbs();
                          refillThumbs();
                        } else if (galleryVisible()) {
                          // The visible film cards own the freshly released renderer; border
                          // prewarm starts after their disk probes settle.
                          refillThumbs();
                          scheduleEdgeWarm(450);
                        } else {
                          warmEdgeThumbs();
                          refillThumbs();
                        }
                        main.postDelayed(this::warmGalleryThumbs, 350);
                        if (homeScreen != null && homeScreen.getVisibility() == View.VISIBLE)
                          saveDevelopedLook();
                        pumpHomeThumbnails();
                        if (onRendered != null) onRendered.run();
                      });
                } catch (Throwable ex) {
                  if (ticket == revision) {
                    main.post(() -> {
                      if (ticket == revision) {
                        mainPreviewRevision = -1;
                        previewWorkTicket = -1;
                        pumpHomeThumbnails();
                      }
                    });
                    SpectralRenderer current = renderer;
                    if (current != null && !current.isAlive())
                      ui(
                          () -> {
                            if (ticket != revision) return;
                            if (current.backend().equals("gpu")) recoverGpuRenderer();
                            else if (!recoverCompatibilityRenderer()) {
                              ready = false;
                              homeImages.setRenderer(null);
                              engine = 0;
                              openedSource = null;
                              thumbSource = null;
                              setStatus("兼容显影进程已退出 · 可重启", false, true);
                              setEditorExportLabel("重启兼容显影");
                              exportButton.setEnabled(true);
                              exportButton.setOnClickListener(v -> restartRenderer());
                            }
                          });
                    else report("显影未完成", ex);
                  }
                }
              });
        };
    main.postDelayed(pending, delayMs);
  }

  private void ensureOpen(Bitmap input, File file, boolean raw, String params)
      throws JSONException {
    if (openedSource != input) {
      if (raw) renderer.openRaw(file.getAbsolutePath(), openParams(params), 1024);
      else renderer.open(input, openParams(params));
      openedSource = input;
      ++mainOpenCount;
      // Dedicated native thumb_session is independent of the main preview session.
    }
  }

  private void setStatus(String message, boolean busy) {
    setStatus(message, busy, false);
  }

  private void setStatus(String message, boolean busy, boolean keepVisible) {
    status.setText(message);
    progress.setVisibility(busy ? View.VISIBLE : View.GONE);
    if (statusRow != null) statusRow.setVisibility(busy || keepVisible ? View.VISIBLE : View.GONE);
  }

  private void ui(Runnable r) {
    main.post(
        () -> {
          if (!destroyed) r.run();
        });
  }

  private void report(String title, Throwable ex) {
    android.util.Log.e("SpektraLensAndroid", title, ex);
    ui(
        () -> {
          if (activeImport != null) return;
          String detail = ex.getMessage() == null ? ex.toString() : ex.getMessage();
          if (detail.contains("no profile 'null'") || detail.contains("/profiles/null.json")) {
            String beforeFilm = settings.optString("film_stock");
            String beforePaper = settings.optString("print_stock");
            defaults();
            if (!beforeFilm.equals(settings.optString("film_stock"))
                || !beforePaper.equals(settings.optString("print_stock"))) {
              filmCategory = categoryForStockId(settings.optString("film_stock"));
              buildPanel();
              scheduleRender();
              return;
            }
          }
          setStatus(title, false, true);
          setEditorExportLabel("重试显影");
          exportButton.setEnabled(ready);
          exportButton.setOnClickListener(
              v -> {
                exportButton.setOnClickListener(w -> exportOptions());
                scheduleRender();
              });
          PlayAlerts.noticeReport(
              this,
              true,
              title,
              null,
              "照片与编辑设置会保留。可重试，或换用较小的照片。RAW 支持取决于 LibRaw 对相机型号的兼容；原尺寸显影需要足够的设备内存和 Vulkan 缓冲空间。",
              ex.getMessage() == null ? ex.toString() : ex.getMessage(),
              null,
              null,
              "知道了");
        });
  }

  private static final class LoadedPhoto {
    Bitmap bitmap;
    File file;
    JSONObject meta;
    int width, height;
    boolean raw;
  }

  private LoadedPhoto readPhoto(File file, int longEdge) throws IOException {
    LoadedPhoto out = new LoadedPhoto();
    out.file = file;
    try {
      boolean rasterHint = PhotoFormats.isRaster(file);
      if (rasterHint) {
        out.meta = new JSONObject();
      } else {
        SpectralRenderer currentRenderer = renderer;
        if (currentRenderer == null) throw new IOException("显影引擎尚未就绪");
        out.meta = new JSONObject(currentRenderer.inspectRaw(file.getAbsolutePath()));
      }
      out.raw = out.meta.optBoolean("raw");
      if (out.raw) {
        if (longEdge == 0) throw new IOException("RAW 原尺寸由本地解码器直接导出");
        SpectralRenderer currentRenderer = renderer;
        if (currentRenderer == null) throw new IOException("显影引擎尚未就绪");
        out.bitmap = currentRenderer.rawPreview(file.getAbsolutePath(), longEdge);
        out.width = out.meta.getInt("width");
        out.height = out.meta.getInt("height");
      } else {
        RasterDecoder.Result decoded = RasterDecoder.decode(file, longEdge);
        out.bitmap = decoded.bitmap;
        out.width = decoded.width;
        out.height = decoded.height;
        readRasterMetadata(file, out.meta);
      }
      if (out.bitmap == null) throw new IOException("照片解码没有返回图像");
      return out;
    } catch (JSONException ex) {
      throw new IOException(ex);
    }
  }

  /** Batch rendering needs metadata, not a second decoded source bitmap. */
  private JSONObject readPhotoMetadata(File file) throws IOException, JSONException {
    JSONObject meta;
    if (!PhotoFormats.isRaster(file)) {
      SpectralRenderer currentRenderer = renderer;
      if (currentRenderer == null) throw new IOException("显影引擎尚未就绪");
      meta = new JSONObject(currentRenderer.inspectRaw(file.getAbsolutePath()));
      if (meta.optBoolean("raw")) return meta;
    } else {
      meta = new JSONObject();
    }
    readRasterMetadata(file, meta);
    return meta;
  }

  private void readRasterMetadata(File file, JSONObject meta) {
    try {
      androidx.exifinterface.media.ExifInterface exif =
          new androidx.exifinterface.media.ExifInterface(file.getAbsolutePath());
      meta.put(
          "make", exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_MAKE));
      meta.put(
          "model", exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_MODEL));
      String lens = exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_LENS_MODEL);
      if (lens != null && !lens.isEmpty()) meta.put("lens_model", lens);
      String date =
          exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME_ORIGINAL);
      if (date == null || date.isEmpty()) {
        date = exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME_DIGITIZED);
      }
      if (date == null || date.isEmpty()) {
        date = exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME);
      }
      if (date != null) {
        try {
          meta.put(
              "timestamp",
              new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(date).getTime());
        } catch (java.text.ParseException ignored) {
          // A malformed date does not invalidate the other EXIF fields.
        }
      }
      double iso =
          exif.getAttributeDouble(
              androidx.exifinterface.media.ExifInterface.TAG_ISO_SPEED_RATINGS, 0);
      if (iso <= 0) {
        iso =
            exif.getAttributeDouble(
                androidx.exifinterface.media.ExifInterface.TAG_RECOMMENDED_EXPOSURE_INDEX, 0);
      }
      meta.put("iso", iso);
      meta.put(
          "aperture",
          exif.getAttributeDouble(androidx.exifinterface.media.ExifInterface.TAG_F_NUMBER, 0));
      meta.put(
          "shutter",
          exif.getAttributeDouble(
              androidx.exifinterface.media.ExifInterface.TAG_EXPOSURE_TIME, 0));
      meta.put(
          "focal_mm",
          exif.getAttributeDouble(
              androidx.exifinterface.media.ExifInterface.TAG_FOCAL_LENGTH, 0));
      meta.put(
          "focal_35mm",
          exif.getAttributeInt(
              androidx.exifinterface.media.ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0));
    } catch (Exception ignored) {
      // 单条 EXIF 缺失不影响导入，按默认值继续
    }
  }

  private void adopt(LoadedPhoto image) {
    adopt(image, true);
  }

  private void adopt(LoadedPhoto image, boolean syncHomeHero) {
    if (photo != null) {
      photo.cancelPendingSingleTap();
      // Detach old developed/compared bitmaps from PhotoView before releasing them.
      photo.images(image.bitmap, null);
    }
    Bitmap previous = source;
    if (developed != null) {
      Bitmaps.release(developed);
      developed = null;
    }
    compared = null;
    clearCompareCache();
    setPreviewAnalysis(null);
    source = image.bitmap;
    if (homeHero != null) {
      if (syncHomeHero) {
        boolean changed = homeImages.bind(homeHero, image.file, null, null, true);
        if (changed
            || homeHero.getDrawable() == null
            || (homeHero.getDrawable() instanceof BitmapDrawable shown
                && shown.getBitmap() == previous)) {
          homeHero.setImageBitmap(source);
        }
        homeImages.loadVisible();
      } else if (homeHero.getDrawable() instanceof BitmapDrawable shown
          && shown.getBitmap() == previous) {
        homeHero.setImageDrawable(null);
      }
    }
    sourceFile = image.file;
    sourceMetadata = image.meta;
    sourceRaw = image.raw;
    fullWidth = image.width;
    fullHeight = image.height;
    updatePhotoStageHeight();
    // Old previews may still be queued on the worker; recycle only after those jobs finish.
    if (previous != null && previous != source)
      worker.execute(
          () ->
              ui(
                  () -> {
                    if (previous != source) Bitmaps.release(previous);
                  }));
  }

  private LoadedPhoto loadDemo() throws IOException {
    File f = new File(getFilesDir(), "demo.jpg");
    try (InputStream in = getAssets().open("demo.jpg");
        OutputStream out = new FileOutputStream(f)) {
      copy(in, out);
    } catch (FileNotFoundException ex) {
      try (OutputStream out = new FileOutputStream(f)) {
        DemoImage.create().compress(Bitmap.CompressFormat.JPEG, 100, out);
      }
    }
    return readPhoto(f, 1024);
  }

  private String demoName() {
    try {
      getAssets().open("demo.jpg").close();
      return "胶片边缘 · 示例照片";
    } catch (IOException ex) {
      return "内置静物色卡 · 合成参考图";
    }
  }

  private void importPhoto() {
    importPhoto(null);
  }

  private void importPhoto(String initialSettings) {
    if (exporting || manageMode) return;
    if (gallerySheet != null && gallerySheet.isShowing()) return;
    gallerySheet =
        new GallerySheet(
            this,
            initialSettings == null ? MAX_BATCH_IMPORT : 1,
            new GallerySheet.Listener() {
              public void importPhotos(List<GalleryPhotos.Photo> photos) {
                if (photos == null || photos.isEmpty()) return;
                if (initialSettings != null) {
                  if (photos.size() == 1 && photos.get(0).uri != null)
                    importUri(photos.get(0).uri, initialSettings);
                  return;
                }
                importPhotosBatch(photos);
              }

              public void permission() {
                requestGalleryPermission();
              }

              public void files() {
                chooseFiles(initialSettings == null ? MAX_BATCH_IMPORT : 1, initialSettings);
              }
            });
    gallerySheet.show();
    if (GalleryPhotos.access(this) == GalleryPhotos.Access.NONE
        && !prefs.getBoolean("gallery_permission_requested", false)) requestGalleryPermission();
  }

  private void chooseFiles(int maxSelection, String initialSettings) {
    filePickerSettings = initialSettings;
    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    // Keep "*/*" without a narrow EXTRA_MIME_TYPES list: Android providers routinely report
    // camera RAW files (.RW2, .ARW, .CR3, .NEF, .RAF, etc.) as application/octet-stream, which
    // would be greyed out otherwise. PhotoFormatPolicy filters selected items on return.
    intent.setType("*/*");
    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, maxSelection != 1);
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    try {
      startActivityForResult(intent, REQUEST_IMPORT_FILES);
    } catch (ActivityNotFoundException error) {
      filePickerSettings = null;
      showNotice("没有可用的文件选择器", true);
    }
  }

  private GalleryPhotos.Photo filePhoto(Uri uri) {
    String name = "文件";
    String mime = null;
    try {
      mime = getContentResolver().getType(uri);
      try (android.database.Cursor cursor =
          getContentResolver()
              .query(
                  uri,
                  new String[] {android.provider.OpenableColumns.DISPLAY_NAME},
                  null,
                  null,
                  null)) {
        if (cursor != null && cursor.moveToFirst()) {
          int column = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
          if (column >= 0 && !cursor.isNull(column)) name = cursor.getString(column);
        }
      }
    } catch (RuntimeException ignored) {
      // A provider may not expose metadata; the file can still be copied and decoded.
    }
    if (!PhotoFormatPolicy.supported(name, mime)) return null;
    return new GalleryPhotos.Photo(uri, null, name, "file", "文件", null);
  }

  private void importPhotosBatch(List<GalleryPhotos.Photo> photos) {
    if (exporting || batchImportRunning || activeImport != null || photos == null || photos.isEmpty()) {
      return;
    }
    if (photos.size() > MAX_BATCH_IMPORT) {
      showNotice("每次最多导入 " + MAX_BATCH_IMPORT + " 张，已选取前 " + MAX_BATCH_IMPORT + " 张");
      photos = new ArrayList<>(photos.subList(0, MAX_BATCH_IMPORT));
    }
    showHome();
    saveActiveFrame();
    final int generation = ++batchImportGeneration;
    final String defaults = pristineParamsJson();
    final ArrayList<GalleryPhotos.Photo> queue = new ArrayList<>(photos);
    batchImportRunning = true;
    setBatchImportKeepAwake(true);
    batchPasteMode = false;
    batchSelection.clear();
    refreshHistory();
    startHomeImportProgress(queue.size());
    importWorker.execute(() -> runBatchImport(queue, generation, defaults));
  }

  private String pristineParamsJson() {
    JSONObject recipe = new JSONObject();
    applyRecipeDefaults(recipe);
    return recipe.toString();
  }

  private void runBatchImport(
      List<GalleryPhotos.Photo> photos, int generation, String pristineParams) {
    ArrayList<PendingImport> imported = new ArrayList<>();
    LoadedPhoto reusable = null;
    int failed = 0;
    for (int index = 0; index < photos.size(); index++) {
      if (destroyed || generation != batchImportGeneration) break;
      GalleryPhotos.Photo selected = photos.get(index);
      final int position = index;
      ui(
          () -> {
            if (generation == batchImportGeneration)
              setHomeImportProgress(position, photos.size(), 0);
          });
      PhotoImportJob job = null;
      File stored = null;
      try {
        job = new PhotoImportJob(getFilesDir(), pristineParams);
        activeImport = job;
        final PhotoImportJob watchedJob = job;
        ui(() -> watchImport(watchedJob));
        readProviderMetadata(selected, job);
        job.check();
        job.stage("打开相册照片");
        copyProviderPhoto(selected.uri, job, index, photos.size(), generation);
        if (job.copied == 0) throw new IOException("所选照片没有可读取的内容");
        job.check();
        job.stage("解码照片");
        LoadedPhoto loaded = readPhoto(job.temp, 1024);
        try {
          job.check();
          job.stage("保存照片与缩略图");
          File dir = new File(getFilesDir(), "photos");
          if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建图库");
          String id = UUID.randomUUID().toString();
          stored = new File(dir, id + ".img");
          if (!job.temp.renameTo(stored)) throw new IOException("无法保存导入照片");
          loaded.file = stored;
          saveThumbnail(id, loaded.bitmap);
          job.check();
          imported.add(
              new PendingImport(
                  id,
                  job.name,
                  stored.getAbsolutePath(),
                  selected.timestamp,
                  selected.mediaId,
                  PhotoLabels.format(stored, job.name),
                  stored.length()));
          stored = null;
          writeImportDiagnostic(job, "completed", null);
          if (!loaded.raw) {
            if (reusable != null) Bitmaps.release(reusable.bitmap);
            reusable = loaded;
            loaded = null;
          }
        } finally {
          if (loaded != null) Bitmaps.release(loaded.bitmap);
        }
      } catch (Throwable error) {
        if (generation == batchImportGeneration && !(error instanceof OperationCanceledException)) {
          failed++;
          android.util.Log.w(
              "SpektraLensAndroid",
              "Batch import failed for " + (selected == null ? "photo" : selected.name),
              error);
        }
        if (job != null) writeImportDiagnostic(job, "failed", error.toString());
      } finally {
        if (stored != null) {
          stored.delete();
          String id = stored.getName().replaceFirst("\\.img$", "");
          new File(new File(getFilesDir(), "thumbnails"), id + ".jpg").delete();
        }
        if (job != null) job.temp.delete();
        if (activeImport == job) activeImport = null;
      }
      if (generation == batchImportGeneration)
        ui(() -> setHomeImportProgress(position, photos.size(), 1));
    }
    final ArrayList<PendingImport> completed = imported;
    final int failures = failed;
    final LoadedPhoto preview = reusable;
    if (destroyed || generation != batchImportGeneration) {
      if (preview != null) Bitmaps.release(preview.bitmap);
      deletePendingImports(completed);
      return;
    }
    main.post(() -> finishBatchImport(completed, failures, generation, preview));
  }

  private void deletePendingImports(List<PendingImport> imported) {
    for (PendingImport item : imported) {
      new File(item.path).delete();
      new File(new File(getFilesDir(), "thumbnails"), item.id + ".jpg").delete();
    }
  }

  private void readProviderMetadata(GalleryPhotos.Photo selected, PhotoImportJob job) {
    try (android.database.Cursor cursor =
        getContentResolver()
            .query(
                selected.uri,
                new String[] {
                  android.provider.OpenableColumns.DISPLAY_NAME,
                  android.provider.OpenableColumns.SIZE
                },
                null,
                null,
                null,
                job.signal)) {
      if (cursor != null && cursor.moveToFirst()) {
        int nameColumn = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
        int sizeColumn = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE);
        if (nameColumn >= 0 && !cursor.isNull(nameColumn)) job.name = cursor.getString(nameColumn);
        if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) job.total = cursor.getLong(sizeColumn);
      }
    } catch (RuntimeException error) {
      android.util.Log.w("SpektraLensAndroid", "Provider metadata unavailable", error);
    }
  }

  private void copyProviderPhoto(
      Uri uri, PhotoImportJob job, int index, int total, int generation) throws IOException {
    IOException first = null;
    try {
      try (android.content.res.AssetFileDescriptor descriptor =
          getContentResolver().openAssetFileDescriptor(uri, "r", job.signal)) {
        if (descriptor == null) throw new IOException("相册没有返回可读取的照片");
        if (job.total < 0) job.total = descriptor.getLength();
        try (InputStream in = descriptor.createInputStream();
            OutputStream out = new FileOutputStream(job.temp)) {
          copyStream(in, out, job, index, total, generation);
        }
      }
      if (job.copied > 0) {
        job.check();
        return;
      }
      throw new IOException("相册没有返回可读取的照片");
    } catch (android.os.OperationCanceledException error) {
      throw error;
    } catch (IOException | RuntimeException error) {
      job.check();
      first = asIOException(error);
      android.util.Log.w("SpektraLensAndroid", "AssetFileDescriptor read failed; retrying stream", error);
    }

    job.copied = 0;
    try (InputStream in = getContentResolver().openInputStream(uri);
        OutputStream out = new FileOutputStream(job.temp)) {
      if (in == null) throw new IOException("相册没有返回可读取的照片");
      copyStream(in, out, job, index, total, generation);
    } catch (android.os.OperationCanceledException error) {
      throw error;
    } catch (IOException | RuntimeException error) {
      IOException fallback = asIOException(error);
      if (first != null) fallback.addSuppressed(first);
      throw fallback;
    }
    if (job.copied == 0) throw new IOException("所选照片没有可读取的内容");
    job.check();
  }

  private void copyStream(
      InputStream in, OutputStream out, PhotoImportJob job, int index, int total, int generation)
      throws IOException {
    job.input = in;
    job.copied = 0;
    try {
      job.check();
      job.stage("复制原照片");
      byte[] buffer = new byte[65536];
      int n;
      long lastProgressPost = 0;
      while ((n = in.read(buffer)) != -1) {
        job.check();
        out.write(buffer, 0, n);
        job.copied += n;
        if (job.copied > 512L * 1024 * 1024) {
          throw new IOException("照片文件过大，超过 512 MB 上限");
        }
        job.lastProgress = SystemClock.elapsedRealtime();
        if (job.lastProgress - lastProgressPost >= 100) {
          lastProgressPost = job.lastProgress;
          float fraction =
              job.total > 0 ? Math.min(.92f, job.copied / (float) job.total * .92f) : .08f;
          ui(
              () -> {
                if (generation == batchImportGeneration)
                  setHomeImportProgress(index, total, fraction);
              });
        }
      }
      job.check();
    } finally {
      job.input = null;
    }
  }

  private static IOException asIOException(Throwable error) {
    return error instanceof IOException
        ? (IOException) error
        : new IOException(error.getMessage() == null ? error.toString() : error.getMessage(), error);
  }

  private void finishBatchImport(
      ArrayList<PendingImport> imported, int failed, int generation, LoadedPhoto preview) {
    if (destroyed || generation != batchImportGeneration) {
      if (preview != null) Bitmaps.release(preview.bitmap);
      deletePendingImports(imported);
      return;
    }
    batchImportRunning = false;
    setBatchImportKeepAwake(false);
    main.post(this::pumpHomeThumbnails);
    activeImport = null;
    ArrayList<Frame> added = new ArrayList<>();
    long importedAt = nextImportTimestamp();
    for (PendingImport item : imported) {
      Frame frame =
          new Frame(item.id, item.name, item.path, pristineParamsJson());
      frame.sourceTimestamp = item.sourceTimestamp;
      frame.importedAt = importedAt;
      frame.sourceMediaId = String.valueOf(item.mediaId);
      frame.edited = false;
      frame.formatLabel = item.formatLabel;
      frame.fileSize = item.fileSize;
      library.add(frame);
      added.add(frame);
    }
    sortLibrary();
    if (!added.isEmpty() && !writeLibrary()) {
      if (preview != null) Bitmaps.release(preview.bitmap);
      library.removeAll(added);
      sortLibrary();
      deletePendingImports(imported);
      historySignature = null;
      refreshHistory();
      setHomeImportHint("照片导入失败 · 本次导入未保存");
      resetHomeImportButton();
      PlayAlerts.noticeReport(
          this,
          true,
          "照片导入失败",
          null,
          "无法保存图库记录。本次导入的照片没有加入应用，请检查设备剩余空间后重试。",
          null,
          null,
          null,
          "知道了");
      return;
    }
    if (preview != null) {
      clearImportedEditorPreview();
      importedEditorPreview = preview;
    }
    boolean transitionedFromEmpty = importStartedFromEmpty && !imported.isEmpty();
    if (transitionedFromEmpty) {
      // Avoid flashing the top progress banner when transitioning from empty welcome card to gallery.
      homeImportProgressVisible = false;
    }
    syncHeroLook();
    refreshHistory();
    if (imported.isEmpty()) {
      if (preview != null) Bitmaps.release(preview.bitmap);
      setHomeImportHint("没有导入照片 · 可重新选择");
      resetHomeImportButton();
      String emptyMsg =
          failed > 0
              ? failed + " 张照片未能读取。不支持的视频、损坏文件或无法解码的照片会被跳过。"
              : "没有可导入的照片。";
      PlayAlerts.noticeReport(
          this,
          true,
          "照片导入未完成",
          failed > 0 ? new String[][] {{"已跳过 " + failed + " 张", "true"}} : null,
          emptyMsg,
          null,
          null,
          null,
          "知道了");
      return;
    }
    setHomeImportHint("");
    if (transitionedFromEmpty) {
      resetHomeImportButton();
      showNotice(
          failed > 0
              ? String.format(Locale.CHINA, "已导入 %d 张 · %d 张跳过", imported.size(), failed)
              : String.format(Locale.CHINA, "已导入 %d 张照片", imported.size()));
    } else {
      completeHomeImportProgress(imported.size(), failed);
    }
    if (failed > 0) {
      PlayAlerts.noticeReport(
          this,
          false,
          "部分照片已导入",
          new String[][] {
            {"已导入 " + imported.size() + " 张", "false"},
            {"已跳过 " + failed + " 张", "true"}
          },
          "已导入 "
              + imported.size()
              + " 张照片，并停留在首页。\n\n另有 "
              + failed
              + " 张未能导入，已跳过。",
          null,
          null,
          null,
          "知道了");
    }
  }

  private void cancelBatchImport() {
    cancelBatchImport("已取消导入");
  }

  private void cancelBatchImport(String notice) {
    if (!batchImportRunning) return;
    ++batchImportGeneration;
    batchImportRunning = false;
    setBatchImportKeepAwake(false);
    main.post(this::pumpHomeThumbnails);
    PhotoImportJob job = activeImport;
    activeImport = null;
    if (job != null) job.cancel();
    resetHomeImportButton();
    setHomeImportHint(idleHomeHint());
    showNotice(notice);
  }

  private void setBatchImportKeepAwake(boolean active) {
    if (batchImportKeepAwake == active) return;
    batchImportKeepAwake = active;
    if (getWindow() == null) return;
    int flag = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
    if (active) getWindow().addFlags(flag);
    else getWindow().clearFlags(flag);
  }

  private android.graphics.drawable.Drawable tintedButtonIcon(int resId, int sizeDp, int color) {
    android.graphics.drawable.Drawable d = getDrawable(resId);
    if (d == null) return null;
    d = d.mutate();
    int px = dp(sizeDp);
    d.setBounds(0, 0, px, px);
    d.setTint(color);
    return d;
  }

  private void styleHomeTopButton(TextView view, boolean primary) {
    if (!primary) {
      AppStyle.stylePlayOpticalCircleButton(
          view, R.drawable.ic_ui_manage, 18, AppStyle.INK, 3);
      return;
    }
    view.setTextSize(AppStyle.TYPE_BODY);
    AppStyle.setTypeface(view, AppStyle.FONT_BOLD);
    view.setTextColor(AppStyle.ON_PRIMARY);
    view.setGravity(Gravity.CENTER);
    view.setSingleLine(true);
    view.setIncludeFontPadding(false);
    view.setMinHeight(dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP));
    view.setMinimumHeight(dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP));
    view.setMinWidth(dp(78));
    view.setCompoundDrawablePadding(dp(5));
    view.setFocusable(true);
    view.setClickable(true);
    GradientDrawable box =
        AppStyle.shape(this, AppStyle.PRIMARY, UiPolishPolicy.PLAY_TOP_BTN_R_DP, false);
    GradientDrawable mask =
        AppStyle.shape(this, Color.WHITE, UiPolishPolicy.PLAY_TOP_BTN_R_DP, false);
    android.graphics.drawable.RippleDrawable ripple =
        new android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(AppStyle.RIPPLE), box, mask);
    view.setBackground(new InsetDrawable(ripple, 0, dp(3), 0, dp(3)));
    view.setPadding(dp(14), dp(3), dp(14), dp(3));
    view.setCompoundDrawablesRelative(
        tintedButtonIcon(R.drawable.ic_ui_add, 15, AppStyle.ON_PRIMARY), null, null, null);
  }

  private void styleHomeFilterPill(TextView view, boolean active) {
    boolean light = AppStyle.isLight();
    int inactiveInk =
        light ? UiPolishPolicy.PLAY_DOCK_INACTIVE_LIGHT : UiPolishPolicy.PLAY_DOCK_INACTIVE_DARK;
    int ink = active ? AppStyle.INK : inactiveInk;
    android.graphics.drawable.Drawable base =
        active ? AppStyle.playNavDockIndicator(this, UiPolishPolicy.PLAY_FILTER_INNER_R_DP) : null;
    GradientDrawable mask =
        AppStyle.shape(this, Color.WHITE, UiPolishPolicy.PLAY_FILTER_INNER_R_DP, false);
    view.setBackground(
        new android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(AppStyle.RIPPLE), base, mask));
    view.setPadding(dp(11), 0, dp(11), 0);
    view.setTextColor(ink);
    AppStyle.setNumericTypeface(view, active ? AppStyle.FONT_SEMIBOLD : AppStyle.FONT_MEDIUM);
    if (view == homeFilterFavorites) {
      view.setCompoundDrawablePadding(dp(4));
      view.setCompoundDrawablesRelative(
          tintedButtonIcon(
              R.drawable.ic_ui_film_favorite_remove, 13, active ? AppStyle.GOLD : inactiveInk),
          null,
          null,
          null);
    }
  }

  private void attachImportSlotTo(FrameLayout host) {
    if (homeImportSlot == null || host == null) return;
    if (homeImportSlot.getParent() == host) return;
    if (homeImportSlot.getParent() instanceof ViewGroup oldParent)
      oldParent.removeView(homeImportSlot);
    host.addView(homeImportSlot, new FrameLayout.LayoutParams(-1, -2));
  }

  private void syncHomeModeChrome() {
    boolean empty = library.isEmpty();
    boolean selecting = selectionActive();
    if (empty) homeFavoritesOnly = false;
    if (homeHead != null) {
      homeHead.setVisibility(!empty && selecting ? View.GONE : View.VISIBLE);
    }
    if (homeTitle != null) {
      if (!empty) {
        int unit =
            FoldableUi.windowWidthDp(this) < 380
                ? android.util.TypedValue.COMPLEX_UNIT_DIP
                : android.util.TypedValue.COMPLEX_UNIT_SP;
        homeTitle.setTextSize(unit, UiPolishPolicy.PLAY_HOME_TITLE_SP);
      } else {
        homeTitle.setTextSize(UiPolishPolicy.PLAY_HOME_TITLE_EMPTY_SP);
      }
    }
    if (homeSlogan != null) homeSlogan.setVisibility(empty ? View.VISIBLE : View.GONE);
    if (homeTopActions != null) {
      homeTopActions.setVisibility(!empty && !selecting ? View.VISIBLE : View.GONE);
    }
    if (homeTopImportButton != null) {
      boolean canImport = !exporting && !batchImportRunning && !selecting;
      homeTopImportButton.setEnabled(canImport);
      homeTopImportButton.setAlpha(canImport ? 1f : .45f);
    }
    if (homeManage != null) {
      boolean canManage = !empty && !selecting && !batchImportRunning;
      homeManage.setVisibility(empty || selecting ? View.GONE : View.VISIBLE);
      homeManage.setEnabled(canManage);
      homeManage.setAlpha(canManage ? 1f : .45f);
    }
    if (homeEmptyWelcome != null) homeEmptyWelcome.setVisibility(empty ? View.VISIBLE : View.GONE);
    if (homePopulatedSection != null) {
      homePopulatedSection.setVisibility(empty ? View.GONE : View.VISIBLE);
      if (homePopulatedSection.getLayoutParams() instanceof ViewGroup.MarginLayoutParams popLp) {
        int targetTop = !empty && selecting ? 0 : dp(10);
        if (popLp.topMargin != targetTop) {
          popLp.topMargin = targetTop;
          homePopulatedSection.setLayoutParams(popLp);
        }
      }
    }
    if (homeFilterBar != null)
      homeFilterBar.setVisibility(!empty && !selecting ? View.VISIBLE : View.GONE);
    if (homeFilterRow != null)
      homeFilterRow.setVisibility(!empty && !selecting ? View.VISIBLE : View.GONE);
    if (homeSelectionHeader != null)
      homeSelectionHeader.setVisibility(!empty && selecting ? View.VISIBLE : View.GONE);
    if (empty) {
      attachImportSlotTo(homeEmptyImportHost);
      if (homePopulatedImportHost != null) homePopulatedImportHost.setVisibility(View.GONE);
      if (homePopulatedImportRow != null) homePopulatedImportRow.setVisibility(View.GONE);
    } else if (homeImportProgressVisible) {
      if (homePopulatedImportRow != null) homePopulatedImportRow.setVisibility(View.VISIBLE);
      attachImportSlotTo(homePopulatedImportHost);
      if (homePopulatedImportHost != null) homePopulatedImportHost.setVisibility(View.VISIBLE);
    } else {
      if (homePopulatedImportHost != null) homePopulatedImportHost.setVisibility(View.GONE);
      if (homePopulatedImportRow != null) homePopulatedImportRow.setVisibility(View.GONE);
      attachImportSlotTo(homeEmptyImportHost);
    }
    updateHomeFilterPills();
  }

  private void updateHomeFilterPills() {
    if (homeFilterAll == null || homeFilterFavorites == null) return;
    int favCount = 0;
    for (Frame frame : library) if (frame.favorite) favCount++;
    int total = library.size();
    homeFilterAll.setText("全部 " + total);
    homeFilterFavorites.setText("收藏 " + favCount);
    styleHomeFilterPill(homeFilterAll, !homeFavoritesOnly);
    styleHomeFilterPill(homeFilterFavorites, homeFavoritesOnly);
    if (homeFrameCounter != null && homeFrameCounterRow != null) {
      String all = total + " 张";
      String favorites = favCount + " 张";
      Paint paint = homeFrameCounter.getPaint();
      int widest = (int) Math.ceil(Math.max(paint.measureText(all), paint.measureText(favorites)));
      homeFrameCounterRow.setMinimumWidth(widest + dp(UiPolishPolicy.PLAY_STATUS_DOT_DP) + dp(5));
      homeFrameCounter.setText(homeFavoritesOnly ? favorites : all);
    }
  }

  private LinearLayout playHomeHeader(TextView title) {
    return new LinearLayout(this) {
      @Override
      protected void onMeasure(int widthSpec, int heightSpec) {
        if (homeTopActions != null
            && homeTopActions.getVisibility() == VISIBLE
            && MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
          title.measure(0, 0);
          TextView button = homeTopImportButton;
          LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) button.getLayoutParams();
          int space =
              MeasureSpec.getSize(widthSpec)
                  - title.getMeasuredWidth()
                  - dp(8)
                  - homeManage.getLayoutParams().width
                  - lp.leftMargin;
          String label = "导入";
          int icon = button.getCompoundDrawables()[0] != null
              ? button.getCompoundDrawables()[0].getBounds().width() : 0;
          int content =
              icon
                  + button.getCompoundDrawablePadding()
                  + (int) Math.ceil(button.getPaint().measureText(label));
          boolean compact = space < content + dp(12);
          int pad =
              compact
                  ? (dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP) - icon) / 2
                  : Math.min(dp(14), (space - content) / 2);
          lp.width = compact ? dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP) : LayoutParams.WRAP_CONTENT;
          if (compact != (button.length() == 0)) button.setText(compact ? "" : label);
          int minWidth = Math.max(dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP), Math.min(dp(78), space));
          if (button.getMinWidth() != minWidth) button.setMinWidth(minWidth);
          if (button.getPaddingLeft() != pad) button.setPadding(pad, dp(3), pad, dp(3));
        }
        super.onMeasure(widthSpec, heightSpec);
      }
    };
  }

  private LinearLayout playHomeFilterRow() {
    return new LinearLayout(this) {
      private final Paint measure = new Paint();
      private final Typeface selected = AppStyle.typeface(getContext(), AppStyle.FONT_SEMIBOLD);

      private int labelWidth(TextView label, float size) {
        measure.set(label.getPaint());
        measure.setTypeface(selected);
        measure.setTextSize(size);
        return (int) Math.ceil(measure.measureText(label.getText().toString()));
      }

      private void fit(int width) {
        homeFrameCounterRow.measure(0, 0);
        LayoutParams counter = (LayoutParams) homeFrameCounterRow.getLayoutParams();
        LayoutParams favorites = (LayoutParams) homeFilterFavorites.getLayoutParams();
        int fixed =
            homeFilterBar.getPaddingLeft()
                + homeFilterBar.getPaddingRight()
                + favorites.leftMargin
                + homeFilterFavorites.getCompoundPaddingLeft()
                - homeFilterFavorites.getPaddingLeft();
        int full = width - fixed - dp(2);
        int inline = full - counter.leftMargin - homeFrameCounterRow.getMeasuredWidth();
        int minPad = dp(6);
        android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
        float body =
            android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_SP, AppStyle.TYPE_BODY, metrics);
        float min =
            android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_SP,
                UiPolishPolicy.MIN_BUTTON_AUTOSIZE_SP,
                metrics);
        boolean wrap =
            inline
                < labelWidth(homeFilterAll, min)
                    + labelWidth(homeFilterFavorites, min)
                    + 4 * minPad;
        setOrientation(wrap ? VERTICAL : HORIZONTAL);
        counter.topMargin = wrap ? dp(5) : 0;
        int room = wrap ? full : inline;
        float size = body;
        int slack =
            room - labelWidth(homeFilterAll, size) - labelWidth(homeFilterFavorites, size);
        float floor = wrap ? dp(10) : min;
        while (slack < 4 * minPad && size > floor) {
          size = Math.max(floor, size - 1);
          slack = room - labelWidth(homeFilterAll, size) - labelWidth(homeFilterFavorites, size);
        }
        int pad = Math.min(dp(11), Math.max(minPad, slack / 4));
        homeFilterAll.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size);
        homeFilterFavorites.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size);
        if (homeFilterAll.getPaddingLeft() != pad) {
          homeFilterAll.setPadding(pad, 0, pad, 0);
          homeFilterFavorites.setPadding(pad, 0, pad, 0);
        }
      }

      @Override
      protected void onMeasure(int widthSpec, int heightSpec) {
        if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
          fit(MeasureSpec.getSize(widthSpec));
        }
        super.onMeasure(widthSpec, heightSpec);
      }
    };
  }

  private void cancelImportHostAnimation() {
    if (homeImportHostAnimator != null) {
      homeImportHostAnimator.cancel();
      homeImportHostAnimator = null;
    }
    if (homePopulatedImportHost != null) {
      homePopulatedImportHost.animate().cancel();
      homePopulatedImportHost.setAlpha(1f);
      ViewGroup.LayoutParams lp = homePopulatedImportHost.getLayoutParams();
      if (lp != null && lp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        homePopulatedImportHost.setLayoutParams(lp);
      }
    }
  }

  private void resetHomeImportButton() {
    if (homeImportButton == null) return;
    cancelImportHostAnimation();
    homeImportProgressVisible = false;
    importStartedFromEmpty = false;
    if (homeImportProgress != null) {
      homeImportProgress.setAnimating(false);
      homeImportProgress.setPreview(null);
    }
    if (homeImportCancel != null) homeImportCancel.setVisibility(View.GONE);
    if (homeImportHint != null)
      homeImportHint.setVisibility(
          homeImportHint.getText().length() > 0 ? View.VISIBLE : View.GONE);
    homeImportButton.setEnabled(!exporting);
    AppStyle.action(
        homeImportButton, AppStyle.ON_PRIMARY, AppStyle.PRIMARY, UiPolishPolicy.PLAY_WELCOME_R_DP);
    AppStyle.setTypeface(homeImportButton, AppStyle.FONT_BOLD);
    homeImportButton.setTextSize(AppStyle.TYPE_TITLE);
    homeImportButton.setPadding(dp(14), dp(8), dp(14), dp(8));
    homeImportButton.setGravity(Gravity.CENTER);
    homeImportButton.setContentDescription(null);
    homeImportButton.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
    homeImportSlot.setLabel("开始导入照片", "开始导入照片");
    syncHomeModeChrome();
  }

  private void styleHomeImportCancel(TextView cancel) {
    PlayImportRail.styleStop(cancel);
  }

  private void startHomeImportProgress(int total) {
    if (homeImportProgress == null || homeImportButton == null) return;
    cancelImportHostAnimation();
    importStartedFromEmpty = library.isEmpty();
    homeImportProgressVisible = true;
    syncHomeModeChrome();
    if (!importStartedFromEmpty
        && homePopulatedImportHost != null
        && ValueAnimator.areAnimatorsEnabled()) {
      homePopulatedImportHost.setAlpha(0f);
      homePopulatedImportHost.animate().alpha(1f).setDuration(150).start();
    }
    homeImportButton.setEnabled(false);
    homeImportButton.setBackground(homeImportProgress);
    homeImportProgress.setPreview(null);
    homeImportButton.setTextColor(AppStyle.INK);
    homeImportButton.setTextSize(AppStyle.TYPE_BODY);
    AppStyle.setTypeface(homeImportButton, AppStyle.FONT_SEMIBOLD);
    AppStyle.setNumericTypeface(homeImportButton, AppStyle.FONT_SEMIBOLD);
    homeImportButton.setGravity(Gravity.CENTER);
    homeImportButton.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    styleHomeImportCancel(homeImportCancel);
    homeImportCancel.setVisibility(View.VISIBLE);
    if (homeImportHint != null) homeImportHint.setVisibility(View.GONE);
    homeImportProgress.setFraction(0);
    homeImportProgress.setAnimating(true);
    updateHomeImportLabel(String.format(Locale.CHINA, "正在导入 0 / %d", total));
  }

  private void updateHomeImportLabel(String label) {
    String prefix = "正在导入 ";
    homeImportSlot.setLabel(label, label.startsWith(prefix) ? label.substring(prefix.length()) : label);
  }

  private void setHomeImportProgress(int index, int total, float currentFraction) {
    if (homeImportProgress == null || homeImportButton == null) return;
    float overall =
        Math.max(0, Math.min(1, (index + Math.max(0, Math.min(1, currentFraction))) / total));
    String label =
        String.format(
            Locale.CHINA,
            "正在导入 %d / %d",
            Math.min(total, index + 1),
            total);
    homeImportProgress.setFraction(overall);
    updateHomeImportLabel(label);
  }

  private void completeHomeImportProgress(int imported, int failed) {
    if (homeImportProgress == null || homeImportButton == null) return;
    homeImportProgress.setFraction(1);
    homeImportProgress.setAnimating(false);
    homeImportCancel.setVisibility(View.GONE);
    homeImportButton.setPadding(dp(14), dp(8), dp(14), dp(8));
    String label =
        failed > 0
            ? String.format(Locale.CHINA, "已导入 %d 张 · %d 张跳过", imported, failed)
            : String.format(Locale.CHINA, "已导入 %d 张", imported);
    updateHomeImportLabel(label);
    final int generation = batchImportGeneration;
    main.postDelayed(
        () -> {
          if (batchImportRunning || generation != batchImportGeneration) return;
          if (!library.isEmpty()
              && homePopulatedImportHost != null
              && homePopulatedImportHost.getVisibility() == View.VISIBLE
              && homePopulatedImportHost.getHeight() > 0
              && ValueAnimator.areAnimatorsEnabled()) {
            final int startH = homePopulatedImportHost.getHeight();
            homeImportHostAnimator = ValueAnimator.ofFloat(1f, 0f);
            homeImportHostAnimator.setDuration(200);
            homeImportHostAnimator.setInterpolator(
                new android.view.animation.DecelerateInterpolator());
            homeImportHostAnimator.addUpdateListener(
                a -> {
                  float f = (float) a.getAnimatedValue();
                  homePopulatedImportHost.setAlpha(f);
                  ViewGroup.LayoutParams lp = homePopulatedImportHost.getLayoutParams();
                  lp.height = Math.max(1, Math.round(startH * f));
                  homePopulatedImportHost.setLayoutParams(lp);
                });
            homeImportHostAnimator.addListener(
                new android.animation.AnimatorListenerAdapter() {
                  private boolean cancelled;

                  @Override
                  public void onAnimationCancel(android.animation.Animator animation) {
                    cancelled = true;
                  }

                  @Override
                  public void onAnimationEnd(android.animation.Animator animation) {
                    if (!cancelled && !batchImportRunning && generation == batchImportGeneration)
                      resetHomeImportButton();
                  }
                });
            homeImportHostAnimator.start();
          } else {
            resetHomeImportButton();
          }
        },
        520);
  }

  /** Empty-library home keeps the area clear; only import progress or failures use this line. */
  private String idleHomeHint() {
    return "";
  }

  private void setHomeImportHint(String value) {
    if (homeImportHint == null) return;
    boolean visible = value != null && !value.isEmpty();
    homeImportHint.setText(visible ? value : "");
    homeImportHint.setVisibility(visible ? View.VISIBLE : View.GONE);
  }

  private void showNotice(String message) {
    showNotice(message, false);
  }

  private void showNotice(String message, boolean longer) {
    AppNotice.show(this, message, noticeBottomDp(), longer);
  }

  private int batchPasteHeight() {
    return batchPasteShell != null && batchPasteShell.getHeight() > 0
        ? batchPasteShell.getHeight() : dp(70);
  }

  private int noticeBottomDp() {
    if (selectionActive()) {
      return (int) Math.ceil(batchPasteHeight() / getResources().getDisplayMetrics().density) + 34;
    }
    int extra =
        systemBarBottomPx > 0
            ? (int) Math.ceil(systemBarBottomPx / getResources().getDisplayMetrics().density)
            : 0;
    if (editorScreen != null
        && editorScreen.isShown()
        && tabRow != null
        && tabRow.isShown()) {
      int reserve = wideEditor() || panelCollapsed ? 0 : panelHeight();
      return extra + editorTabBarHeightDp() + 26 + reserve + 8;
    }
    if (homeNav != null && homeNav.isShown()) {
      int height = Math.max(homeNav.getHeight(), dp(86) + systemBarBottomPx);
      return (int) Math.ceil(height / getResources().getDisplayMetrics().density) + 6;
    }
    return 44 + extra;
  }

  private void applyPlayBottomInsets() {
    int bottom = Math.max(0, systemBarBottomPx);
    if (editorScreen != null && editorScreen.getPaddingBottom() != bottom) {
      editorScreen.setPadding(0, 0, 0, bottom);
    }
    if (cropPage != null && cropPage.getPaddingBottom() != bottom) {
      cropPage.setPadding(0, 0, 0, bottom);
    }
    if (aboutPage != null && aboutPage.getPaddingBottom() != bottom) {
      aboutPage.setPadding(0, 0, 0, bottom);
    }
    if (sponsorPage != null && sponsorPage.getPaddingBottom() != bottom) {
      sponsorPage.setPadding(0, 0, 0, bottom);
    }
    if (lightTablePage != null && lightTablePage.getPaddingBottom() != bottom) {
      lightTablePage.setPadding(0, 0, 0, bottom);
    }
    if (settingsPage != null) {
      settingsPage.setBottomInset(bottom);
    }
    if (homeNav != null) {
      int targetH = dp(86) + bottom;
      if (homeNav.getPaddingBottom() != bottom) {
        homeNav.setPadding(0, 0, 0, bottom);
      }
      ViewGroup.LayoutParams lp = homeNav.getLayoutParams();
      if (lp != null && lp.height != targetH) {
        lp.height = targetH;
        homeNav.setLayoutParams(lp);
      }
    }
    if (batchPasteShell != null && batchPasteShell.getPaddingBottom() != bottom) {
      batchPasteShell.setPadding(0, 0, 0, bottom);
    }
    updateBatchPasteInsets();
  }

  private void updateBatchPasteInsets() {
    if (homeContent != null) {
      int idleBottom = dp(112) + Math.max(0, systemBarBottomPx);
      int bottom = selectionActive() ? batchPasteHeight() + dp(18) : idleBottom;
      if (homeContent.getPaddingBottom() != bottom)
        homeContent.setPadding(
            homeContent.getPaddingLeft(),
            homeContent.getPaddingTop(),
            homeContent.getPaddingRight(),
            bottom);
    }
    AppNotice.setBottomMargin(getWindow(), noticeBottomDp());
  }

  private void updateBatchPasteBar(boolean animate) {
    if (batchPasteBar == null) return;
    syncHomeNavVisibility();
    syncHomeModeChrome();
    View shell = batchPasteShell == null ? batchPasteBar : batchPasteShell;
    updateBatchPasteInsets();
    shell.animate().cancel();
    if (selectionActive()) {
      boolean firstShow = shell.getVisibility() != View.VISIBLE;
      shell.setVisibility(View.VISIBLE);
      if (!animate) {
        shell.setAlpha(1f);
        shell.setTranslationY(0);
      } else {
        if (firstShow) {
          shell.setAlpha(0f);
          shell.setTranslationY(dp(12));
        }
        shell.animate().alpha(1f).translationY(0).setDuration(180).start();
      }
    } else if (shell.getVisibility() == View.VISIBLE) {
      if (!animate) {
        shell.setVisibility(View.GONE);
        shell.setAlpha(1f);
        shell.setTranslationY(0);
        resetActionRows();
      } else
        shell
            .animate()
            .alpha(0f)
            .translationY(dp(8))
            .setDuration(140)
            .withEndAction(
                () -> {
                  if (!selectionActive()) {
                    shell.setVisibility(View.GONE);
                    shell.setAlpha(1f);
                    shell.setTranslationY(0);
                    resetActionRows();
                  }
                })
            .start();
    }
  }

  private void resetActionRows() {
    if (batchPasteBar != null && batchPasteBar.getParent() instanceof View pasteRow)
      pasteRow.setVisibility(View.VISIBLE);
    if (manageActionRow != null) manageActionRow.setVisibility(View.GONE);
  }

  private void requestGalleryPermission() {
    GalleryPhotos.Access access = GalleryPhotos.access(this);
    if (access == GalleryPhotos.Access.FULL) {
      if (gallerySheet != null) gallerySheet.refresh();
      return;
    }
    boolean rationale = false;
    for (String permission : GalleryPhotos.permissions())
      rationale |= shouldShowRequestPermissionRationale(permission);
    if (access == GalleryPhotos.Access.NONE
        && prefs.getBoolean("gallery_permission_denied", false)
        && !rationale) {
      startActivity(
          new Intent(
              android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
              Uri.parse("package:" + getPackageName())));
      return;
    }
    prefs.edit().putBoolean("gallery_permission_requested", true).apply();
    requestPermissions(GalleryPhotos.permissions(), 41);
  }

  @Override
  public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
    super.onRequestPermissionsResult(request, permissions, grants);
    if (request == 41) {
      prefs
          .edit()
          .putBoolean(
              "gallery_permission_denied", GalleryPhotos.access(this) == GalleryPhotos.Access.NONE)
          .apply();
      if (gallerySheet != null && gallerySheet.isShowing()) gallerySheet.refresh();
    }
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if (request == REQUEST_HALF_FRAME) {
      if (result == RESULT_OK && data != null && data.getData() != null)
        loadHalfFrame(null, data.getData());
      return;
    }
    if (request != REQUEST_IMPORT_FILES) return;
    String settings = filePickerSettings;
    filePickerSettings = null;
    if (result != RESULT_OK || data == null) return;
    ArrayList<Uri> uris = new ArrayList<>();
    ClipData clip = data.getClipData();
    if (clip != null) {
      for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
    } else if (data.getData() != null) uris.add(data.getData());
    if (uris.isEmpty()) {
      showNotice("没有可导入的照片", true);
      return;
    }
    worker.execute(
        () -> {
          ArrayList<GalleryPhotos.Photo> photos = new ArrayList<>();
          for (Uri uri : uris) {
            GalleryPhotos.Photo photo = filePhoto(uri);
            if (photo != null) {
              photos.add(photo);
              if (settings != null || photos.size() > MAX_BATCH_IMPORT) break;
            }
          }
          ui(
              () -> {
                if (destroyed) return;
                if (photos.isEmpty()) {
                  showNotice("没有可导入的照片", true);
                  return;
                }
                if (settings != null) importUri(photos.get(0).uri, settings);
                else importPhotosBatch(photos);
              });
        });
  }

  @Override
  protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    setIntent(i);
    handleShare(i);
  }

  private void handleShare(Intent intent) {
    if (Intent.ACTION_SEND.equals(intent.getAction())) {
      Uri uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
      if (uri != null && ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
        main.post(() -> importUri(uri));
      }
    }
  }

  private void importUri(Uri uri) {
    importUri(uri, null);
  }

  private void importUri(Uri uri, String initialSettings) {
    if (exporting || destroyed) return;
    if (batchImportRunning) cancelBatchImport("已切换为单张导入");
    if (activeImport != null) cancelImport("已取消上一次导入");
    final PhotoImportJob job;
    try {
      job = new PhotoImportJob(getFilesDir(), initialSettings);
    } catch (IOException ex) {
      report("无法准备照片副本", ex);
      return;
    }
    activeImport = job;
    closeCropPage();
    ++photoLoadGeneration;
    ++revision;
    ++editRevision;
    ++frameLoadTicket;
    if (pending != null) main.removeCallbacks(pending);
    showEditor(true);
    for (View v : controls) v.setEnabled(false);
    setEditorExportLabel("取消导入");
    exportButton.setEnabled(true);
    exportButton.setOnClickListener(v -> cancelImport("已取消导入"));
    setStatus("正在读取照片信息…", true);
    watchImport(job);
    importWorker.execute(
        () -> {
          boolean handedToRenderer = false;
          try {
            try (android.database.Cursor cursor =
                getContentResolver()
                    .query(
                        uri,
                        new String[] {
                          android.provider.OpenableColumns.DISPLAY_NAME,
                          android.provider.OpenableColumns.SIZE
                        },
                        null,
                        null,
                        null,
                        job.signal)) {
              if (cursor != null && cursor.moveToFirst()) {
                int nameColumn =
                    cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                int sizeColumn = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE);
                if (nameColumn >= 0 && !cursor.isNull(nameColumn))
                  job.name = cursor.getString(nameColumn);
                if (sizeColumn >= 0 && !cursor.isNull(sizeColumn))
                  job.total = cursor.getLong(sizeColumn);
              }
            } catch (android.os.OperationCanceledException ex) {
              throw ex;
            } catch (RuntimeException ex) {
              android.util.Log.w("SpektraLensAndroid", "Provider metadata unavailable", ex);
            }
            job.check();
            job.stage("打开相册照片");
            copyProviderPhoto(uri, job, 0, 1, -1);
            if (job.copied == 0) throw new IOException("所选照片没有可读取的内容");
            job.check();
            if (PhotoFormats.isRaster(job.temp)) {
              job.stage("解码普通照片");
              decodeImportedPhoto(job);
            } else {
              job.raw = true;
              job.stage("识别照片格式 / 等待 RAW 解码");
              handedToRenderer = true;
              worker.execute(
                  () -> {
                    try {
                      job.check();
                      job.stage("解码 RAW 照片");
                      decodeImportedPhoto(job);
                    } catch (Throwable ex) {
                      failImport(job, ex);
                    } finally {
                      job.temp.delete();
                    }
                  });
            }
          } catch (Throwable ex) {
            failImport(job, ex);
          } finally {
            if (!handedToRenderer) job.temp.delete();
          }
        });
  }

  private void decodeImportedPhoto(PhotoImportJob job) throws IOException {
    job.check();
    LoadedPhoto loaded = readPhoto(job.temp, 1024);
    File stored = null;
    try {
      job.check();
      job.stage("保存照片与缩略图");
      File dir = new File(getFilesDir(), "photos");
      if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建图库");
      String id = UUID.randomUUID().toString();
      stored = new File(dir, id + ".img");
      if (!job.temp.renameTo(stored)) throw new IOException("无法保存导入照片");
      loaded.file = stored;
      saveThumbnail(id, loaded.bitmap);
      job.check();
      File original = stored;
      final String importedFormat = PhotoLabels.format(original, job.name);
      final long importedFileSize = original.length();
      main.post(
          () -> {
            if (destroyed || activeImport != job || job.cancelled.get()) {
              Bitmaps.release(loaded.bitmap);
              original.delete();
              new File(new File(getFilesDir(), "thumbnails"), id + ".jpg").delete();
              return;
            }
            JSONObject importedSettings;
            try {
              importedSettings =
                  new JSONObject(job.initialSettings == null ? "{}" : job.initialSettings);
            } catch (JSONException ex) {
              importedSettings = new JSONObject();
            }
            JSONObject previousSettings = settings;
            String previousCategory = filmCategory;
            try {
              settings = importedSettings;
              defaults();
            } finally {
              importedSettings = settings;
              settings = previousSettings;
              filmCategory = previousCategory;
            }
            String importedParams = importedSettings.toString();
            Frame importedFrame =
                new Frame(id, job.name, original.getAbsolutePath(), importedParams);
            importedFrame.edited = job.initialSettings != null;
            importedFrame.importedAt = nextImportTimestamp();
            importedFrame.formatLabel = importedFormat;
            importedFrame.fileSize = importedFileSize;
            library.add(importedFrame);
            sortLibrary();
            if (!writeLibrary()) {
              library.remove(importedFrame);
              Bitmaps.release(loaded.bitmap);
              original.delete();
              new File(new File(getFilesDir(), "thumbnails"), id + ".jpg").delete();
              activeImport = null;
              for (View v : controls) v.setEnabled(true);
              showNotice("导入失败，无法保存照片记录");
              return;
            }
            writeImportDiagnostic(job, "completed", null);
            activeImport = null;
            for (View v : controls) v.setEnabled(true);
            saveActiveFrame();
            settings = importedSettings;
            filmCategory = categoryForStockId(settings.optString("film_stock"));
            if (job.initialSettings == null) {
              selectedTab = 0;
              gradeSection = "基础";
              curveChannel = "rgb";
              balanceZone = "midtones";
              hslBand = "red";
            }
            comparing = false;
            updateComparison();
            adopt(loaded);
            filename = job.name;
            activeId = id;
            syncHeroLook();
            undoStack.clear();
            redoStack.clear();
            committed = settings.toString();
            beginEditorSession(
                importedFrame, settings.toString(), importedFrame.edited, settings.toString());
            refreshEditorStrip(true);
            prefs
                .edit()
                .putString("filename", filename)
                .putString("activeId", id)
                .putString("settings", settings.toString())
                .apply();
            fileLabel.setText(filename);
            photo.images(source, null);
            photo.resetZoom();
            buildPanel();
            if (ready) scheduleRender();
            else {
              setStatus(
                  engineBootPending ? "照片已读取 · 正在准备显影引擎…" : "照片已读取 · 可重启兼容显影",
                  engineBootPending,
                  !engineBootPending);
              setEditorExportLabel(engineBootPending ? "查看显影诊断" : "重启兼容显影");
              exportButton.setEnabled(true);
              exportButton.setOnClickListener(
                  v -> {
                    if (engineBootPending) showDiagnostics();
                    else restartRenderer();
                  });
            }
          });
    } catch (Throwable ex) {
      Bitmaps.release(loaded.bitmap);
      if (stored != null) stored.delete();
      throw ex;
    }
  }

  private void watchImport(PhotoImportJob job) {
    if (destroyed || activeImport != job || job.cancelled.get()) return;
    long now = SystemClock.elapsedRealtime();
    if (job.expired(now)) {
      writeImportDiagnostic(job, "timeout", job.phase + "阶段长时间没有进展");
      if (batchImportRunning) {
        cancelBatchImport(job.phase + "超时 · 已终止批量导入");
      } else {
        cancelImport(job.phase + "超时 · 可重新选择照片");
      }
      return;
    }
    if (!batchImportRunning) {
      String bytes =
          job.copied > 0 ? String.format(Locale.US, " · %.1f MB", job.copied / 1048576.0) : "";
      if (job.total > 0 && job.copied > 0)
        bytes += String.format(Locale.US, " / %.1f MB", job.total / 1048576.0);
      setStatus(job.phase + bytes + " · " + ((now - job.started) / 1000) + " 秒", true);
    }
    writeImportDiagnostic(job, "running", null);
    main.postDelayed(() -> watchImport(job), 1000);
  }

  private void cancelImport(String message) {
    PhotoImportJob job = activeImport;
    if (job == null) return;
    if (!message.contains("超时")) writeImportDiagnostic(job, "cancelled", null);
    activeImport = null;
    job.cancel();
    for (View v : controls) v.setEnabled(true);
    setStatus(message, false, true);
    updateHistoryButtons();
    setEditorExportLabel(developed != null ? "导出照片" : "重新导入照片");
    exportButton.setEnabled(true);
    exportButton.setOnClickListener(
        v -> {
          if (developed != null) exportOptions();
          else importPhoto();
        });
  }

  private void failImport(PhotoImportJob job, Throwable ex) {
    if (job.cancelled.get()) {
      android.util.Log.i("SpektraLensAndroid", "Import cancelled at " + job.phase);
      return;
    }
    android.util.Log.e("SpektraLensAndroid", "Import failed at " + job.phase, ex);
    main.post(
        () -> {
          if (destroyed || activeImport != job || job.cancelled.get()) return;
          writeImportDiagnostic(job, "failed", ex.toString());
          cancelImport("照片导入失败 · 可重新选择");
          // Keep the failed stage in the diagnostic, rather than overwriting it as cancellation.
          writeImportDiagnostic(job, "failed", ex.toString());
          PlayAlerts.noticeReport(
              this,
              true,
              "照片导入失败",
              null,
              "未能读取所选照片，请检查文件是否完整或重试。",
              job.phase + "\n" + (ex.getMessage() == null ? ex.toString() : ex.getMessage()),
              "查看诊断",
              this::showDiagnostics,
              "知道了");
        });
  }

  private void writeImportDiagnostic(PhotoImportJob job, String outcome, String error) {
    final String appVersion = getPackageVersion();
    final String stage = job.phase;
    final String name = job.name;
    final long copied = job.copied;
    final long total = job.total;
    final long elapsed = SystemClock.elapsedRealtime() - job.started;
    final File dest = new File(getFilesDir(), "last_import.json");
    Runnable task =
        () -> {
          try {
            JSONObject j = new JSONObject();
            j.put("app_version", appVersion);
            j.put("device", Build.MANUFACTURER + " " + Build.MODEL);
            j.put("android_api", Build.VERSION.SDK_INT);
            j.put("stage", stage);
            j.put("outcome", outcome);
            j.put("filename", name);
            j.put("bytes_copied", copied);
            j.put("total_bytes", total);
            j.put("elapsed_ms", elapsed);
            if (error != null) j.put("error", error);
            android.util.AtomicFile atomic = new android.util.AtomicFile(dest);
            FileOutputStream stream = null;
            try {
              stream = atomic.startWrite();
              stream.write(j.toString(2).getBytes(StandardCharsets.UTF_8));
              atomic.finishWrite(stream);
            } catch (IOException ex) {
              if (stream != null) atomic.failWrite(stream);
              throw ex;
            }
          } catch (Exception ex) {
            android.util.Log.w("SpektraLensAndroid", "Cannot save import diagnostic", ex);
          }
        };
    if (!destroyed && !bootStateIo.isShutdown()) {
      try {
        bootStateIo.execute(task);
      } catch (java.util.concurrent.RejectedExecutionException ignored) {
      }
    }
  }

  private void showDiagnostics() {
    String diagnostic =
        "设备："
            + Build.MANUFACTURER
            + " "
            + Build.MODEL
            + "\nAndroid API "
            + Build.VERSION.SDK_INT
            + "\n显影引擎："
            + (ready ? "已初始化" : "准备中或不可用")
            + "\n"
            + edgeTiming
            + "\n胶片缩略图：已渲染 "
            + thumbRenderCount
            + " 次 · 磁盘命中 "
            + thumbDiskHits
            + (thumbFailed.isEmpty() ? "" : " · 失败 " + thumbFailed)
            + "\n\n";
    File file = new File(getFilesDir(), "last_import.json");
    try (InputStream in = new FileInputStream(file);
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      copy(in, out);
      diagnostic += out.toString("UTF-8");
    } catch (IOException ex) {
      diagnostic += "暂无导入记录";
    }
    for (String backend : new String[] {"gpu", "cpu"}) {
      File nativeState = new File(getFilesDir(), "engine-" + backend + ".json");
      try (InputStream in = new FileInputStream(nativeState);
          ByteArrayOutputStream out = new ByteArrayOutputStream()) {
        copy(in, out);
        diagnostic += "\n\n引擎 " + backend + "：\n" + out.toString("UTF-8");
      } catch (IOException ignored) {
        // 引擎日志读不到不影响诊断主内容
      }
    }
    SpectralRenderer current = renderer;
    if (current != null)
      diagnostic +=
          "\n当前模式："
              + current.backend()
              + "\n已保存偏好："
              + prefs.getString("engine_mode", "auto")
              + "\n回退原因："
              + current.fallbackReason()
              + "\n计算设备："
              + current.capabilities();
    File exportTrace = new File(getFilesDir(), "last_export_diagnostic.json");
    try (InputStream in = new FileInputStream(exportTrace);
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      copy(in, out);
      diagnostic += "\n\n最近一次导出：\n" + out.toString("UTF-8");
    } catch (IOException ignored) {
      // 还没生成导出追踪文件时忽略
    }
    diagnostic += "\n启动错误：" + prefs.getString("last_engine_error", "无");
    final String message = diagnostic;
    Runnable copyDiag =
        () -> {
          ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
              .setPrimaryClip(
                  ClipData.newPlainText(getString(R.string.app_name) + " 诊断", message));
          showNotice("诊断已复制");
        };
    PlayAlerts.diagnostics(this, "照片处理诊断", message, copyDiag, this::chooseRendererMode);
  }

  private void loadDemoAction() {
    loadDemoAction(null);
  }

  private void loadDemoAction(String initialSettings) {
    if (!ready || exporting) return;
    ++revision;
    setStatus("载入示例…", true);
    worker.execute(
        () -> {
          try {
            LoadedPhoto b = loadDemo();
            ui(
                () -> {
                  saveActiveFrame();
                  try {
                    settings = new JSONObject(initialSettings == null ? "{}" : initialSettings);
                  } catch (JSONException error) {
                    settings = new JSONObject();
                  }
                  defaults();
                  filmCategory = categoryForStockId(settings.optString("film_stock"));
                  committed = settings.toString();
                  comparing = false;
                  updateComparison();
                  if (initialSettings == null) {
                    selectedTab = 0;
                    gradeSection = "基础";
                    curveChannel = "rgb";
                    balanceZone = "midtones";
                    hslBand = "red";
                  }
                  // The banner follows the newest library photo; only an empty library shows demo.
                  adopt(b, false);
                  syncHeroLook();
                  activeId = "demo";
                  prefs.edit().putString("activeId", "demo").apply();
                  developed = null;
                  filename = demoName();
                  fileLabel.setText(filename);
                  photo.images(source, null);
                  photo.resetZoom();
                  undoStack.clear();
                  redoStack.clear();
                  buildPanel();
                  scheduleRender();
                });
          } catch (Throwable ex) {
            report("示例载入失败", ex);
          }
        });
  }

  private void reset() {
    setWbEyedropperActive(false);
    settings = new JSONObject();
    defaults();
    buildPanel();
    updateStockLabels();
    scheduleRender();
  }

  private void loadFavoriteFilms() {
    favoriteFilms.clear();
    try {
      JSONArray saved = new JSONArray(prefs.getString("favorite_films", "[]"));
      for (int i = 0; i < saved.length(); i++) {
        String id = saved.optString(i, "");
        if (!id.isBlank()) favoriteFilms.add(id);
      }
    } catch (JSONException ignored) {
      // A corrupted list simply starts empty; toggling rewrites it.
    }
  }

  private void saveFavoriteFilms() {
    JSONArray saved = new JSONArray();
    for (String id : favoriteFilms) saved.put(id);
    prefs.edit().putString("favorite_films", saved.toString()).apply();
  }

  private boolean isFavoriteFilm(String id) {
    return id != null && favoriteFilms.contains(id);
  }

  private void toggleFavoriteFilm(String id) {
    if (id == null) return;
    if (!favoriteFilms.remove(id)) favoriteFilms.add(id);
    saveFavoriteFilms();
  }

  private void clearFavoriteMenu() {
    if (favoriteMenuOverlay != null && favoriteMenuOverlay.getParent() instanceof ViewGroup)
      ((ViewGroup) favoriteMenuOverlay.getParent()).removeView(favoriteMenuOverlay);
    favoriteMenuOverlay = null;
    favoriteMenuId = null;
  }

  private void loadLibrary() {
    activeId = prefs.getString("activeId", "demo");
    HashSet<String> loadedIds = new HashSet<>();
    LibraryRepository.load(
        getFilesDir(),
        pristineParamsJson(),
        (slice, original) -> {
          JSONObject j = new JSONObject(slice);
          String id = j.getString("id");
          Frame frame =
              new Frame(
                  id, j.getString("name"), original.getAbsolutePath(), j.getString("params"));
          frame.favorite = j.optBoolean("favorite", false);
          frame.sourceTimestamp =
              j.optLong("sourceTimestamp", Math.max(0, original.lastModified()));
          frame.importedAt = j.optLong("importedAt", Math.max(0, original.lastModified()));
          frame.lastSavedAt = j.optLong("lastSavedAt", 0);
          frame.sourceMediaId = j.optString("sourceMediaId", "");
          frame.edited = j.has("edited") ? j.optBoolean("edited", true) : true;
          frame.formatLabel = j.optString("formatLabel", "");
          frame.fileSize = j.optLong("fileSize", -1);
          library.add(frame);
        },
        loadedIds);
    sortLibrary();
    Frame frame = findFrame(activeId);
    if (frame != null)
      try {
        settings = new JSONObject(frame.params);
        defaults();
        committed = settings.toString();
      } catch (JSONException ignored) {
        // 帧记录里的参数损坏时退回默认值
      }
  }

  private Frame findFrame(String id) {
    for (Frame f : library) if (f.id.equals(id)) return f;
    return null;
  }

  private void sortLibrary() {
    // 严格按导入顺序排列（新导入批次在前，同批次按拍摄时间新到旧）；编辑保存不改变位置。
    library.sort(
        (a, b) ->
            LibraryRepository.compareImportOrder(
                a.importedAt, a.sourceTimestamp, b.importedAt, b.sourceTimestamp));
  }

  private long nextImportTimestamp() {
    long now = System.currentTimeMillis();
    long latest = 0;
    for (Frame frame : library) {
      if (frame.importedAt > latest) latest = frame.importedAt;
    }
    // 每次导入单调递增，即使发生在同一毫秒或系统时钟回拨。
    return latest > 0 ? Math.max(now, latest + 1) : now;
  }

  private boolean saveRecentEdit(Frame frame) {
    long previousSavedAt = frame.lastSavedAt;
    frame.lastSavedAt = System.currentTimeMillis();
    if (saveLibrary()) return true;
    frame.lastSavedAt = previousSavedAt;
    return false;
  }

  private void saveActiveFrame() {
    Frame frame = findFrame(activeId);
    if (frame != null) {
      String params = settings.toString();
      if (!params.equals(frame.params)) {
        homeThumbJobs.invalidate(frame.id);
        homeImages.removeDeveloped(frame.id);
      }
      frame.params = params;
      scheduleLibraryWrite();
    }
  }

  private boolean saveLibrary() {
    if (libraryWritePending != null) {
      main.removeCallbacks(libraryWritePending);
      libraryWritePending = null;
    }
    libraryDirty = false;
    if (writeLibrary()) return true;
    libraryDirty = true;
    showNotice("编辑记录保存失败，请检查剩余空间", true);
    return false;
  }

  private boolean writeLibrary() {
    return writeLibrary(librarySnapshot(), ++libraryWriteVersion, true);
  }

  private JSONArray librarySnapshot() {
    JSONArray list = new JSONArray();
    try {
      for (Frame frame : library) {
        JSONObject j = new JSONObject();
        j.put("id", frame.id);
        j.put("name", frame.name);
        j.put("params", frame.params);
        j.put("favorite", frame.favorite);
        j.put("sourceTimestamp", frame.sourceTimestamp);
        j.put("importedAt", frame.importedAt);
        j.put("lastSavedAt", frame.lastSavedAt);
        j.put("sourceMediaId", frame.sourceMediaId);
        j.put("edited", frame.edited);
        if (frame.formatLabel != null && !frame.formatLabel.isEmpty())
          j.put("formatLabel", frame.formatLabel);
        if (frame.fileSize >= 0) j.put("fileSize", frame.fileSize);
        list.put(j);
      }
    } catch (JSONException ex) {
      throw new IllegalStateException(ex);
    }
    return list;
  }

  private boolean writeLibrary(JSONArray list, long version, boolean syncFd) {
    synchronized (libraryFileLock) {
      if (version < libraryWrittenVersion) return true;
      try {
        byte[] data = list.toString().getBytes(StandardCharsets.UTF_8);
        LibraryRepository.writeAtomicWithBackup(
            LibraryRepository.primaryFile(getFilesDir()),
            LibraryRepository.backupFile(getFilesDir()),
            data,
            syncFd);
        libraryWrittenVersion = version;
        return true;
      } catch (Exception ex) {
        android.util.Log.e("SpektraLensAndroid", "Save library", ex);
        return false;
      }
    }
  }

  private void scheduleLibraryWrite() {
    libraryDirty = true;
    if (libraryWritePending != null) main.removeCallbacks(libraryWritePending);
    libraryWritePending =
        () -> {
          libraryWritePending = null;
          if (!libraryDirty || destroyed) return;
          JSONArray snapshot = librarySnapshot();
          long version = ++libraryWriteVersion;
          libraryDirty = false;
          libraryWritesPending.incrementAndGet();
          try {
            libraryWriter.execute(
                () -> {
                  boolean ok = false;
                  try {
                    ok = writeLibrary(snapshot, version, true);
                  } finally {
                    libraryWritesPending.decrementAndGet();
                  }
                  if (!ok) {
                    libraryDirty = true;
                    ui(() -> showNotice("编辑记录保存失败，请检查剩余空间", true));
                  }
                });
          } catch (RuntimeException ex) {
            libraryWritesPending.decrementAndGet();
            libraryDirty = true;
            android.util.Log.e("SpektraLensAndroid", "Queue library write", ex);
          }
        };
    main.postDelayed(libraryWritePending, 300);
  }

  private void flushLibraryWrite() {
    if (libraryWritePending != null) {
      main.removeCallbacks(libraryWritePending);
      libraryWritePending = null;
    }
    if (!libraryDirty && libraryWritesPending.get() == 0) return;
    JSONArray snapshot = librarySnapshot();
    long version = ++libraryWriteVersion;
    libraryDirty = false;
    if (!writeLibrary(snapshot, version, false)) {
      libraryDirty = true;
      showNotice("编辑记录保存失败，请检查剩余空间", true);
    }
  }

  private void saveThumbnail(String id, Bitmap image) throws IOException {
    File dir = new File(getFilesDir(), "thumbnails");
    if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建缩略图目录");
    float scale = Math.min(1, 240f / Math.max(image.getWidth(), image.getHeight()));
    Bitmap small =
        Bitmap.createScaledBitmap(
            image,
            Math.max(1, Math.round(image.getWidth() * scale)),
            Math.max(1, Math.round(image.getHeight() * scale)),
            true);
    try {
      LibraryRepository.writeFileAtomic(
          new File(dir, id + ".jpg"),
          out -> small.compress(Bitmap.CompressFormat.JPEG, 85, out));
    } finally {
      if (small != image) Bitmaps.release(small);
    }
  }

  private TextView fadingNameText(String label, int color) {
    TextView view =
        new TextView(this) {
          private Shader fadeShader;

          private void updateFadeShader(int width, CharSequence txt) {
            int avail = width - getPaddingLeft() - getPaddingRight();
            // Fade long filenames smoothly across ~48%..80% so visible length stays around 3/4.
            if (avail > 0
                && txt != null
                && getPaint().measureText(txt, 0, txt.length()) > avail * .72f) {
              float start = avail * .48f;
              float end = avail * .80f;
              fadeShader =
                  new LinearGradient(
                      start, 0f, end, 0f, color, color & 0x00ffffff, Shader.TileMode.CLAMP);
            } else {
              fadeShader = null;
            }
            getPaint().setShader(fadeShader);
          }

          @Override
          protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w != oldw) updateFadeShader(w, getText());
          }

          @Override
          protected void onTextChanged(CharSequence text, int start, int lengthBefore, int lengthAfter) {
            super.onTextChanged(text, start, lengthBefore, lengthAfter);
            if (getWidth() > 0) updateFadeShader(getWidth(), text);
          }
        };
    view.setText(label);
    view.setTextSize(11.5f);
    view.setTextColor(color);
    view.setIncludeFontPadding(false);
    AppStyle.setTypeface(view, AppStyle.FONT_REGULAR);
    view.setSingleLine(true);
    view.setMaxLines(1);
    view.setEllipsize(null);
    return view;
  }

  private static String formatCompactFileSize(long bytes) {
    if (bytes <= 0) return "0 KB";
    if (bytes < 1024L * 1024L) {
      return Math.max(1L, Math.round(bytes / 1024.0)) + " KB";
    }
    return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
  }

  private void refreshHistory() {
    if (historyList == null) return;
    EditClipboard clipboard = loadEditClipboard();
    batchSelection.removeIf(id -> findFrame(id) == null);
    manageSelection.removeIf(id -> findFrame(id) == null);
    updateHistoryHeader();
    updateBatchControls(clipboard);
    int homeCols = FoldableLayout.homeColumns(FoldableUi.windowWidthDp(this));
    ArrayList<Frame> visibleFrames = new ArrayList<>(library.size());
    for (Frame frame : library) {
      if (!homeFavoritesOnly || selectionActive() || frame.favorite) visibleFrames.add(frame);
    }
    syncHomeModeChrome();
    if (historyList instanceof PlayLibraryRows grid) {
      if (!visibleFrames.isEmpty()) {
        bindPlayHistory(grid, visibleFrames, homeCols, clipboard);
        return;
      }
      grid.clearRows();
    }
    controls.removeIf(v -> descendant(v, historyList));
    homeImages.clearCards();
    historyList.removeAllViews();
    batchCardViews.clear();
    if (library.isEmpty()) return;

    if (visibleFrames.isEmpty()) {
      LinearLayout favEmpty = vertical();
      favEmpty.setGravity(Gravity.CENTER_HORIZONTAL);
      favEmpty.setPadding(dp(22), dp(28), dp(22), dp(22));
      favEmpty.setBackground(
          AppStyle.playOpticalCardShell(this, UiPolishPolicy.PLAY_FAV_EMPTY_R_DP));
      favEmpty.setClipToOutline(true);
      AppStyle.applyPlayElevation(favEmpty, 1.5f, 4f);
      FrameLayout medallion = new FrameLayout(this);
      medallion.setBackground(AppStyle.playNavDockIndicator(this, 24f));
      ImageView starIcon = new ImageView(this);
      starIcon.setImageResource(R.drawable.ic_ui_film_favorite_add);
      starIcon.setImageTintList(ColorStateList.valueOf(GOLD));
      starIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      medallion.addView(starIcon, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
      LinearLayout.LayoutParams medLp = new LinearLayout.LayoutParams(dp(48), dp(48));
      medLp.bottomMargin = dp(12);
      favEmpty.addView(medallion, medLp);
      TextView t = text("还没有收藏的照片", 14, INK);
      t.setTextSize(14.5f);
      AppStyle.setTypeface(t, AppStyle.FONT_BOLD);
      t.setGravity(Gravity.CENTER);
      add(favEmpty, t, -1, -2);
      TextView d = text("长按任意照片可加入收藏", AppStyle.TYPE_MICRO, MUTED);
      d.setTextSize(11.5f);
      d.setGravity(Gravity.CENTER);
      LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(-1, -2);
      dLp.topMargin = dp(5);
      favEmpty.addView(d, dLp);
      TextView browseAll = text("查看全部", 12, INK);
      AppStyle.setTypeface(browseAll, AppStyle.FONT_SEMIBOLD);
      browseAll.setSingleLine(true);
      browseAll.setIncludeFontPadding(false);
      browseAll.setGravity(Gravity.CENTER);
      browseAll.setMinHeight(dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP));
      android.graphics.drawable.Drawable browseBase = AppStyle.playNavDockIndicator(this, 18f);
      android.graphics.drawable.Drawable browseMask =
          AppStyle.shape(this, Color.WHITE, 18f, false);
      android.graphics.drawable.RippleDrawable browseRipple =
          new android.graphics.drawable.RippleDrawable(
              ColorStateList.valueOf(AppStyle.RIPPLE), browseBase, browseMask);
      browseAll.setBackground(new InsetDrawable(browseRipple, 0, dp(4), 0, dp(4)));
      browseAll.setPadding(dp(18), dp(4), dp(18), dp(4));
      browseAll.setClickable(true);
      browseAll.setFocusable(true);
      browseAll.setTag(R.id.haptic_on_click, Boolean.TRUE);
      browseAll.setOnClickListener(
          v -> {
            Haptics.click(v);
            homeFavoritesOnly = false;
            historySignature = null;
            refreshHistory();
          });
      LinearLayout.LayoutParams browseLp =
          new LinearLayout.LayoutParams(-2, dp(UiPolishPolicy.PLAY_TOP_TOUCH_DP));
      browseLp.topMargin = dp(10);
      favEmpty.addView(browseAll, browseLp);
      add(historyList, favEmpty, -1, -2);
      return;
    }
    for (int i = 0; i < visibleFrames.size(); i += homeCols) {
      add(historyList, buildHistoryRow(visibleFrames, i, homeCols, clipboard), -1, -2);
      gap(historyList, 10);
    }
  }

  private void bindPlayHistory(
      PlayLibraryRows grid, ArrayList<Frame> frames, int cols, EditClipboard clipboard) {
    grid.bind(
        (frames.size() + cols - 1) / cols,
        new PlayLibraryRows.Adapter() {
          @Override
          public Object key(int row) {
            ArrayList<Object> values = new ArrayList<>();
            values.add(cols);
            values.add(manageMode);
            values.add(batchPasteMode);
            for (int i = row * cols; i < Math.min(frames.size(), (row + 1) * cols); i++) {
              Frame f = frames.get(i);
              values.add(f);
              values.add(f.params);
              values.add(f.favorite);
              values.add(f.edited);
              values.add(
                  clipboard != null && clipboard.valid() && f.id.equals(clipboard.sourceId));
            }
            return values;
          }

          @Override
          public LinearLayout create(int row) {
            return buildHistoryRow(frames, row * cols, cols, clipboard);
          }

          @Override
          public void release(LinearLayout row) {
            for (int i = 0; i < row.getChildCount(); i++) {
              if (!(row.getChildAt(i) instanceof LinearLayout card)) continue;
              controls.remove(card);
              batchCardViews.remove(card.getTag());
              FrameLayout box = (FrameLayout) card.getChildAt(0);
              homeImages.unbindCard((ImageView) box.getChildAt(0));
            }
          }
        },
        homeScroll.getScrollY() == 0);
  }

  private LinearLayout buildHistoryRow(
      ArrayList<Frame> visibleFrames, int i, int homeCols, EditClipboard clipboard) {
    boolean metadataBackfilled = false;
    LinearLayout row = horizontal();
    row.setGravity(Gravity.TOP);
    row.setClipChildren(false);
    row.setClipToPadding(false);
    PlayPhotoCardInfo.RowWidths captionWidths = new PlayPhotoCardInfo.RowWidths();
    int rowEnd = Math.min(i + homeCols, visibleFrames.size());
    for (int k = i; k < rowEnd; k++) {
      Frame frame = visibleFrames.get(k);
      boolean selectedForBatch = selectionContains(frame);
      boolean copiedSource =
          clipboard != null && clipboard.valid() && clipboard.sourceId.equals(frame.id);
      boolean blockedSource = batchPasteMode && copiedSource;
      float cardRadius = UiPolishPolicy.PLAY_HOME_CARD_R_DP;
      LinearLayout card = vertical();
      card.setBackground(AppStyle.playOpticalCardShell(this, cardRadius));
      GradientDrawable cardBg = new GradientDrawable();
      cardBg.setShape(GradientDrawable.RECTANGLE);
      cardBg.setColor(Color.TRANSPARENT);
      cardBg.setCornerRadius(dp(cardRadius));
      cardBg.setStroke(
          selectedForBatch ? Math.max(1, dp(1.5f)) : 0,
          selectedForBatch ? GOLD : Color.TRANSPARENT);
      card.setForeground(cardBg);
      card.setClipToOutline(true);
      AppStyle.applyPlayElevation(card, 1.5f, 4f);

      FrameLayout photoBox = new SquareFrameLayout(this);
      photoBox.setTag("home.card.photo." + frame.id);
      photoBox.setBackground(
          AppStyle.shape(this, AppStyle.CONTROL, UiPolishPolicy.PLAY_HOME_CARD_INNER_R_DP, false));
      photoBox.setClipToOutline(true);
      GradientDrawable innerRim =
          AppStyle.shape(
              this, Color.TRANSPARENT, UiPolishPolicy.PLAY_HOME_CARD_INNER_R_DP, false);
      innerRim.setStroke(Math.max(1, dp(.75f)), AppStyle.isLight() ? 0x16000000 : 0x1effffff);
      photoBox.setForeground(innerRim);
      ImageView image = new ImageView(this);
      image.setScaleType(ImageView.ScaleType.CENTER_CROP);
      photoBox.addView(image, new FrameLayout.LayoutParams(-1, -1));
      homeImages.bind(
          image,
          new File(frame.path),
          developedLook(frame),
          new File(new File(getFilesDir(), "thumbnails"), frame.id + ".jpg"),
          false);
      View scrim = new View(this);
      scrim.setBackgroundColor(Color.TRANSPARENT);
      scrim.setVisibility(View.GONE);
      photoBox.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
      FrameLayout.LayoutParams favoriteParams = null;
      if (frame.favorite) {
        ImageView favorite = new ImageView(this);
        favorite.setImageResource(R.drawable.ic_ui_favorite_remove);
        boolean light = AppStyle.isLight();
        favorite.setImageTintList(
            ColorStateList.valueOf(light ? 0xffc83422 : 0xffff634d));
        favorite.setPadding(dp(4.5f), dp(4.5f), dp(4.5f), dp(4.5f));
        GradientDrawable favBg =
            AppStyle.shape(this, light ? 0xebffffff : 0xd114141a, 11f, false);
        favBg.setStroke(Math.max(1, dp(.75f)), light ? 0x1c000000 : 0x47ffffff);
        favorite.setBackground(favBg);
        AppStyle.applyPlayElevation(favorite, 1f, 2f);
        favorite.setContentDescription("已收藏");
        favorite.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        favoriteParams =
            new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP | Gravity.END);
        favoriteParams.topMargin = dp(7);
        favoriteParams.rightMargin =
            dp(selectionActive() ? 7 + AppStyle.SELECTION_BADGE + 6 : 7);
        photoBox.addView(favorite, favoriteParams);
      }
      if (copiedSource) {
        TextView copied = text("已复制", 10, 0xfff6f6fa);
        copied.setGravity(Gravity.CENTER_VERTICAL);
        AppStyle.setTypeface(copied, AppStyle.FONT_SEMIBOLD);
        copied.setSingleLine(true);
        copied.setIncludeFontPadding(false);
        GradientDrawable copiedDot = new GradientDrawable();
        copiedDot.setShape(GradientDrawable.OVAL);
        copiedDot.setColor(0xfff0523d);
        int copiedDotPx = dp(4.5f);
        copiedDot.setBounds(0, 0, copiedDotPx, copiedDotPx);
        copied.setCompoundDrawablesRelative(copiedDot, null, null, null);
        copied.setCompoundDrawablePadding(dp(4.5f));
        copied.setPadding(dp(8), 0, dp(8), 0);
        GradientDrawable copiedBg = AppStyle.shape(this, 0xbd0e0e12, 11f, false);
        copiedBg.setStroke(Math.max(1, dp(.75f)), 0x3dffffff);
        copied.setBackground(copiedBg);
        FrameLayout.LayoutParams copiedParams =
            new FrameLayout.LayoutParams(-2, dp(22), Gravity.BOTTOM | Gravity.START);
        copiedParams.bottomMargin = dp(7);
        copiedParams.leftMargin = dp(7);
        photoBox.addView(copied, copiedParams);
      }
      ImageView checked = new ImageView(this);
      checked.setImageResource(R.drawable.ic_material_check);
      checked.setContentDescription("已选择");
      checked.setVisibility(selectionActive() && !blockedSource ? View.VISIBLE : View.GONE);
      FrameLayout.LayoutParams checkedParams =
          new FrameLayout.LayoutParams(
              dp(AppStyle.SELECTION_BADGE),
              dp(AppStyle.SELECTION_BADGE),
              Gravity.TOP | Gravity.END);
      checkedParams.topMargin = dp(7);
      checkedParams.rightMargin = dp(7);
      photoBox.addView(checked, checkedParams);
      styleBatchCheck(checked, selectedForBatch);
      batchCardViews.put(
          frame.id, new BatchCardViews(photoBox, scrim, cardBg, favoriteParams, checked));
      LinearLayout.LayoutParams photoBoxLp = new LinearLayout.LayoutParams(-1, -2);
      int cardInsetPx = dp(UiPolishPolicy.PLAY_HOME_CARD_INSET_DP);
      photoBoxLp.setMargins(cardInsetPx, cardInsetPx, cardInsetPx, 0);
      card.addView(photoBox, photoBoxLp);

      String stock = frame.edited ? "已保存调整" : "暂未编辑";
      if (frame.edited) {
        String display = filmDisplayName(frame.filmStockId());
        if (!display.isEmpty()) stock = display;
      }
      if (!frame.hasCachedMetadata()) metadataBackfilled = true;
      add(
          card,
          new PlayPhotoCardInfo(
              this,
              captionWidths,
              stock,
              frame.edited,
              PhotoLabels.title(frame.name),
              frame.formatLabel(),
              formatCompactFileSize(frame.fileSizeBytes())),
          -1,
          -2);
      photoBox.setClickable(true);
      photoBox.setFocusable(true);
      photoBox.setContentDescription(
          selectionActive()
              ? (selectedForBatch ? "取消选择 " : "选择 ") + PhotoLabels.title(frame.name)
              : "编辑 " + PhotoLabels.title(frame.name));
      photoBox.setOnClickListener(
          v -> {
            if (manageMode) toggleManageSelection(frame);
            else if (batchPasteMode) toggleBatchSelection(frame);
            else editFrameFromHome(frame);
          });
      AppMotion.attachCardPress(photoBox, card, 0.975f);
      photoBox.setOnLongClickListener(
          v -> {
            if (selectionActive()) return true;
            Haptics.longPress(v);
            showFrameActions(frame);
            return true;
          });
      card.setOnLongClickListener(
          v -> {
            if (selectionActive()) return true;
            Haptics.longPress(v);
            showFrameActions(frame);
            return true;
          });
      if (blockedSource) {
        photoBox.setClickable(false);
        photoBox.setLongClickable(false);
        photoBox.setFocusable(false);
        photoBox.setContentDescription("已复制 " + PhotoLabels.title(frame.name));
        card.setLongClickable(false);
      }
      card.setTag(frame.id);
      controls.add(card);
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
      if (k < i + homeCols - 1) lp.rightMargin = dp(10);
      row.addView(card, lp);
    }
    for (int padIdx = rowEnd; padIdx < i + homeCols; padIdx++) {
      LinearLayout.LayoutParams sp =
          new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
      if (padIdx < i + homeCols - 1) sp.rightMargin = dp(10);
      row.addView(new View(this), sp);
    }
    if (metadataBackfilled) scheduleLibraryWrite();
    return row;
  }

  private boolean selectionActive() {
    return manageMode || batchPasteMode;
  }

  private boolean selectionContains(Frame frame) {
    return manageMode
        ? manageSelection.contains(frame.id)
        : batchPasteMode && batchSelection.contains(frame.id);
  }

  private void updateHistoryHeader() {
    if (historyTitle == null) return;
    String prefix = manageMode ? "已选择" : "最近照片";
    String suffix =
        manageMode
            ? " · " + manageSelection.size() + " / " + library.size() + " 张"
            : " · " + library.size() + " 张";
    android.text.SpannableStringBuilder label =
        new android.text.SpannableStringBuilder(prefix).append(suffix);
    int start = label.length() - suffix.length();
    label.setSpan(
        new android.text.style.RelativeSizeSpan(AppStyle.TYPE_MICRO / 16f),
        start,
        label.length(),
        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    label.setSpan(
        new android.text.style.ForegroundColorSpan(MUTED),
        start,
        label.length(),
        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    label.setSpan(
        new android.text.style.StyleSpan(android.graphics.Typeface.NORMAL),
        start,
        label.length(),
        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    historyTitle.setText(label);
    historyTitle.setContentDescription(
        manageMode
            ? "已选择 " + manageSelection.size() + " 张，共 " + library.size() + " 张"
            : "最近照片，共 " + library.size() + " 张");
    if (homeManage != null)
      homeManage.setVisibility(
          library.isEmpty() || selectionActive() ? View.GONE : View.VISIBLE);
    if (manageHeaderActions != null)
      manageHeaderActions.setVisibility(manageMode ? View.VISIBLE : View.GONE);
    boolean canClear = manageMode && !manageSelection.isEmpty();
    boolean allSelected =
        manageMode && !library.isEmpty() && manageSelection.size() >= library.size();
    if (homeSelectAll != null) {
      homeSelectAll.setEnabled(manageMode && !library.isEmpty());
      homeSelectAll.setVisibility(manageMode && !allSelected ? View.VISIBLE : View.GONE);
    }
    if (homeClearSelection != null) {
      homeClearSelection.setEnabled(canClear);
      homeClearSelection.setVisibility(canClear ? View.VISIBLE : View.GONE);
      homeClearSelection.setTextColor(canClear ? AppStyle.INK : AppStyle.DISABLED);
    }
    syncHomeModeChrome();
  }

  private void enterManageMode() {
    if (exporting || batchImportRunning || activeImport != null || library.isEmpty()) return;
    if (batchPasteMode) exitBatchPaste();
    manageMode = true;
    manageSelection.clear();
    historySignature = null;
    refreshHistory();
    updateBatchPasteBar(true);
  }

  private void exitManageMode() {
    if (!manageMode) return;
    manageMode = false;
    manageSelection.clear();
    historySignature = null;
    refreshHistory();
    updateBatchPasteBar(true);
  }

  private void toggleManageSelection(Frame frame) {
    if (!manageSelection.remove(frame.id)) {
      manageSelection.add(frame.id);
      if (manageSelection.size() == BatchExportPolicy.MAX_BATCH_COUNT + 1) {
        showNotice("每次最多导出 " + BatchExportPolicy.MAX_BATCH_COUNT + " 张");
      }
    }
    updateBatchSelectionVisual(frame, true);
    updateBatchControls(loadEditClipboard());
    updateHistoryHeader();
  }

  private void selectAllPhotos() {
    if (!manageMode || library.isEmpty() || exporting) return;
    if (BatchExportPolicy.requiresSelectAllWarning(library.size())) {
      PlayAlerts.confirm(
          this,
          R.drawable.ic_ui_info,
          false,
          "全选 " + library.size() + " 张照片？",
          null,
          "每次最多导出 " + BatchExportPolicy.MAX_BATCH_COUNT + " 张。全选后仍可删除照片。",
          null,
          "取消",
          "全选",
          this::performSelectAllPhotos);
      return;
    }
    performSelectAllPhotos();
  }

  private void performSelectAllPhotos() {
    if (!manageMode || exporting) return;
    boolean changed = false;
    for (Frame frame : library) changed |= manageSelection.add(frame.id);
    if (changed) refreshManageSelectionVisuals(false);
    updateBatchControls(loadEditClipboard());
    updateHistoryHeader();
  }

  private void clearManageSelection() {
    if (!manageMode || manageSelection.isEmpty()) return;
    manageSelection.clear();
    refreshManageSelectionVisuals(false);
    updateBatchControls(loadEditClipboard());
    updateHistoryHeader();
  }

  private void refreshManageSelectionVisuals(boolean animate) {
    for (Frame frame : library) updateBatchSelectionVisual(frame, animate);
  }

  private void confirmManageDelete() {
    if (exporting || !manageMode || manageSelection.isEmpty()) return;
    int count = manageSelection.size();
    PlayAlerts.confirm(
        this,
        R.drawable.ic_ui_delete_photo,
        true,
        "删除所选照片？",
        "已选 " + count + " 张照片",
        "仅移除应用内副本与调色，系统相册原片保持完整",
        null,
        "取消",
        "删除 · " + count + " 张",
        this::removeSelectedPhotos);
  }

  private void removeSelectedPhotos() {
    if (exporting) return;
    ++homeExportGeneration;
    ArrayList<Frame> targets = new ArrayList<>();
    for (String id : new ArrayList<>(manageSelection)) {
      Frame frame = findFrame(id);
      if (frame != null) targets.add(frame);
    }
    if (targets.isEmpty()) {
      exitManageMode();
      return;
    }
    ArrayList<Frame> previous = new ArrayList<>(targets);
    library.removeAll(targets);
    if (!writeLibrary()) {
      library.addAll(previous);
      sortLibrary();
      historySignature = null;
      refreshHistory();
      showNotice("删除失败，照片仍保留在应用中");
      return;
    }
    EditClipboard clipboard = loadEditClipboard();
    boolean clearClipboard = clipboard != null;
    boolean activeDeleted = false;
    for (Frame frame : targets) {
      if (clearClipboard && clipboard != null && frame.id.equals(clipboard.sourceId)) {
        prefs.edit().remove("edit_clipboard").apply();
        clearClipboard = false;
      }
      if (activeId.equals(frame.id)) activeDeleted = true;
      removeFrameArtifacts(frame);
    }
    manageSelection.clear();
    manageMode = false;
    historySignature = null;
    if (library.isEmpty()) {
      new File(getFilesDir(), "source.img").delete();
      loadDemoAction();
    } else if (activeDeleted) {
      loadDemoAction();
    }
    refreshHistory();
    syncHeroLook();
    updateBatchPasteBar(true);
    showHome();
  }

  /** Removes one photo's private copy and every derived preview. Library records stay untouched. */
  private void removeFrameArtifacts(Frame frame) {
    if (importedEditorPreview != null && frame.path.equals(importedEditorPreview.file.getPath()))
      clearImportedEditorPreview();
    batchSelection.remove(frame.id);
    manageSelection.remove(frame.id);
    homeThumbJobs.invalidate(frame.id);
    String photoKey = ThumbnailDiskCache.key(new File(frame.path).getAbsolutePath());
    removedGalleryPhotos.add(photoKey);
    File sourceCopy = new File(frame.path);
    File thumbCopy = new File(new File(getFilesDir(), "thumbnails"), frame.id + ".jpg");
    homeImages.removeDeveloped(frame.id);
    homeImages.remove(sourceCopy);
    if (!destroyed && !thumbnailIo.isShutdown()) {
      thumbnailIo.execute(
          () -> {
            filmDiskCache.removePhoto(photoKey);
            if (edgeDiskCache != null) edgeDiskCache.removePhoto(photoKey);
            sourceCopy.delete();
            thumbCopy.delete();
          });
    } else {
      sourceCopy.delete();
      thumbCopy.delete();
    }
  }

  private void updateBatchControls(EditClipboard clipboard) {
    if (batchPasteBar != null) {
      batchPasteBar.setText(EditClipboardPolicy.batchButtonLabel(batchSelection.size()));
      batchPasteBar.setEnabled(
          EditClipboardPolicy.canBatchPaste(
              clipboard != null && clipboard.valid(), batchSelection.size()));
      if (batchPasteBar.getParent() instanceof View pasteRow) {
        if (manageMode) pasteRow.setVisibility(View.GONE);
        else if (batchPasteMode) pasteRow.setVisibility(View.VISIBLE);
      }
    }
    if (manageActionRow != null) {
      if (manageMode) manageActionRow.setVisibility(View.VISIBLE);
      else if (batchPasteMode) manageActionRow.setVisibility(View.GONE);
    }
    int count = manageSelection.size();
    boolean enabled = manageMode && !exporting;
    updateManageAction(manageDeleteBar, "删除", R.drawable.ic_ui_delete_photo, AppStyle.DANGER,
        count, enabled && count > 0);
    updateManageAction(manageExportBar, "导出", R.drawable.ic_ui_export_photo, AppStyle.ON_PRIMARY,
        count, enabled && BatchExportPolicy.canBatchExport(count));
    updateBatchPasteBar(true);
    if (selectionActive()) setHomeImportHint("");
    else if (!batchImportRunning) setHomeImportHint(idleHomeHint());
  }

  private void updateManageAction(
      TextView button, String action, int iconId, int ink, int count, boolean enabled) {
    if (button == null) return;
    android.text.SpannableStringBuilder label = new android.text.SpannableStringBuilder();
    android.graphics.drawable.Drawable icon =
        tintedButtonIcon(iconId, 15, enabled ? ink : AppStyle.DISABLED);
    if (icon != null) {
      label.append("  ");
      label.setSpan(
          new android.text.style.ImageSpan(icon, android.text.style.DynamicDrawableSpan.ALIGN_CENTER),
          0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }
    label.append(action);
    // The header already shows the full selection. Keep the verbs legible in the fixed dock.
    if (count > 0 && count < 100 && getResources().getConfiguration().fontScale <= 1.3f) {
      label.append(" (").append(String.valueOf(count)).append(")");
    }
    button.setText(label);
    button.setContentDescription(count > 0 ? action + " " + count + " 张照片" : action);
    button.setEnabled(enabled);
  }

  private EditClipboard loadEditClipboard() {
    String raw = prefs.getString("edit_clipboard", "");
    if (raw == null || raw.isBlank()) return null;
    try {
      JSONObject value = new JSONObject(raw);
      EditClipboard clipboard =
          new EditClipboard(
              value.optString("source_id"),
              value.optString("source_name"),
              value.optString("params"));
      return clipboard.valid() ? clipboard : null;
    } catch (JSONException ignored) {
      return null;
    }
  }

  private boolean saveEditClipboard(Frame frame) {
    try {
      JSONObject value = new JSONObject();
      value.put("source_id", frame.id);
      value.put("source_name", frame.name);
      value.put("params", frame.params);
      boolean saved = prefs.edit().putString("edit_clipboard", value.toString()).commit();
      if (!saved) showNotice("无法保存编辑参数副本");
      return saved;
    } catch (JSONException error) {
      showNotice("无法复制编辑参数");
      return false;
    }
  }

  private void clearEditClipboard() {
    if (!prefs.edit().remove("edit_clipboard").commit()) {
      showNotice("无法清除编辑参数副本");
      return;
    }
    historySignature = null;
    refreshHistory();
  }

  private void showFrameActions(Frame frame) {
    if (batchImportRunning || exporting) return;
    saveActiveFrame();
    EditClipboard clipboard = loadEditClipboard();
    boolean canPaste = clipboard != null && clipboard.valid();
    boolean isSource = canPaste && frame.id.equals(clipboard.sourceId);
    ArrayList<LibraryActionSheet.ActionItem> items = new ArrayList<>();
    items.add(
        new LibraryActionSheet.ActionItem(
            LibraryActionSheet.EDIT,
            EditClipboardPolicy.editMenuLabel(frame.edited),
            "",
            "",
            true,
            false));
    items.add(
        new LibraryActionSheet.ActionItem(
            LibraryActionSheet.COPY,
            isSource ? "清除已复制编辑参数" : "复制编辑参数",
            isSource ? "移除当前复制的编辑参数" : "保存这张照片的全部调整",
            isSource ? "当前来源" : "",
            true,
            false));
    if (canPaste && !isSource) {
      items.add(
          new LibraryActionSheet.ActionItem(
              LibraryActionSheet.PASTE,
              "粘贴编辑参数",
              "应用到当前照片",
              "可粘贴",
              true,
              false));
    }
    if (canPaste) {
      items.add(
          new LibraryActionSheet.ActionItem(
              LibraryActionSheet.BATCH_PASTE,
              "批量粘贴编辑参数",
              "一次最多选择 20 张照片",
              "可多选",
              true,
              false));
    }
    items.add(
        new LibraryActionSheet.ActionItem(
            LibraryActionSheet.FAVORITE,
            frame.favorite ? "取消收藏" : "添加收藏",
            "",
            "",
            true,
            false));
    items.add(
        new LibraryActionSheet.ActionItem(
            LibraryActionSheet.EXPORT, "导出照片", "", "", true, false));
    items.add(
        new LibraryActionSheet.ActionItem(
            LibraryActionSheet.DELETE, "删除照片", "", "", true, true));
    if (frameActions != null && frameActions.isShowing()) frameActions.dismiss();
    LibraryActionSheet sheet =
        new LibraryActionSheet(
            this, items,
            action -> {
              switch (action) {
                case LibraryActionSheet.EDIT -> editFrameFromHome(frame);
                case LibraryActionSheet.COPY -> {
                  if (isSource) clearEditClipboard();
                  else if (saveEditClipboard(frame)) {
                    historySignature = null;
                    refreshHistory();
                    showNotice("编辑参数已复制");
                  }
                }
                case LibraryActionSheet.PASTE -> {
                  if (canPaste) pasteToFrame(frame);
                }
                case LibraryActionSheet.BATCH_PASTE -> {
                  if (canPaste) beginBatchPaste();
                }
                case LibraryActionSheet.FAVORITE -> toggleFavorite(frame);
                case LibraryActionSheet.EXPORT -> exportFrame(frame);
                case LibraryActionSheet.DELETE -> confirmRemove(frame);
                default -> {
                  // Every visible row maps to one declared library action.
                }
              }
            });
    sheet.setOnDismissListener(
        dialog -> {
          if (frameActions == sheet) frameActions = null;
        });
    frameActions = sheet;
    sheet.show();
  }

  private void toggleFavorite(Frame frame) {
    frame.favorite = !frame.favorite;
    if (!writeLibrary()) {
      frame.favorite = !frame.favorite;
      showNotice("收藏状态保存失败");
      return;
    }
    historySignature = null;
    refreshHistory();
  }

  private void pasteToFrame(Frame frame) {
    EditClipboard clipboard = loadEditClipboard();
    if (clipboard == null || !clipboard.valid()) {
      showNotice("还没有复制编辑参数");
      return;
    }
    try {
      new JSONObject(clipboard.params);
    } catch (JSONException error) {
      showNotice("复制参数已损坏，请重新复制");
      clearEditClipboard();
      return;
    }
    saveActiveFrame();
    String previous = frame.params;
    boolean previousEdited = frame.edited;
    frame.params = clipboard.params;
    frame.edited = true;
    if (!writeLibrary()) {
      frame.params = previous;
      frame.edited = previousEdited;
      showNotice("粘贴失败，未修改照片");
      return;
    }
    frame.params = previous;
    frame.edited = previousEdited;
    applyPastedParams(frame, clipboard.params);
    historySignature = null;
    refreshHistory();
    refreshPastedThumbnails(Collections.singletonList(frame));
    showNotice("已粘贴编辑参数");
  }

  private void applyPastedParams(Frame frame, String params) {
    boolean unchanged = params.equals(frame.params);
    frame.edited = true;
    if (unchanged && (hasDevelopedLook(frame) || homeImages.isWriting(frame.id)
        || homeThumbJobs.contains(frame.id, params)
        || (frame.id.equals(activeId) && mainPreviewPending()))) return;
    homeThumbJobs.invalidate(frame.id);
    frame.params = params;
    homeImages.removeDeveloped(frame.id);
    if (frame.id.equals(activeId)) {
      try {
        settings = new JSONObject(params);
        defaults();
        committed = settings.toString();
        filmCategory = categoryForStockId(settings.optString("film_stock"));
        undoStack.clear();
        redoStack.clear();
        prefs.edit().putString("settings", settings.toString()).apply();
        if (editorScreen != null && editorScreen.getVisibility() == View.VISIBLE) {
          buildPanel();
        } else {
          editorNeedsSync = true;
        }
        scheduleRender();
      } catch (JSONException ignored) {
        // The clipboard is validated before this method is called.
      }
    }
  }

  /** Enqueue latest recipes only; each completion returns control to the main-preview queue. */
  private void refreshPastedThumbnails(List<Frame> candidates) {
    if (candidates == null) return;
    for (Frame frame : candidates) {
      if (frame == null || !frame.edited || frame.id.equals(activeId) || frame.params == null)
        continue;
      if (hasDevelopedLook(frame) || homeImages.isWriting(frame.id)) continue;
      homeThumbJobs.offer(frame.id, frame.params);
    }
    pumpHomeThumbnails();
  }

  /** Recover missing previews and asynchronously replace legacy film JPEGs. */
  private void queueMissingHomeThumbnails() {
    if (homeImages == null || destroyed) return;
    ArrayList<Frame> missing = new ArrayList<>();
    for (Frame frame : library) {
      if (!frame.edited || hasDevelopedLook(frame) || homeImages.isWriting(frame.id)) continue;
      if (!frame.id.equals(activeId)) missing.add(frame);
      else if (!homeThumbPaused && ready && source != null && !mainPreviewPending()) {
        boolean valid = developed != null && frame.id.equals(developedPhotoId)
            && frame.params.equals(developedRecipe);
        if (!valid) scheduleRender();
      }
    }
    refreshPastedThumbnails(missing);
  }

  private void pumpHomeThumbnails() {
    if (destroyed || homeThumbPaused || !ready || renderer == null || homeImages == null
        || exporting || activeImport != null || batchImportRunning || mainPreviewPending()
        || homeImages.pendingWrites() >= 2) return;
    ThumbnailWorkQueue.Job job = homeThumbJobs.poll(homeImages::visibilityRank);
    if (job == null) return;
    Frame frame = findFrame(job.id);
    if (frame == null || !job.params.equals(frame.params) || frame.id.equals(activeId)) {
      homeThumbJobs.invalidate(job.id);
      homeThumbJobs.finish(job);
      main.post(this::pumpHomeThumbnails);
      return;
    }
    final String path = frame.path;
    final SpectralRenderer activeRenderer = renderer;
    final int rendererGeneration = engineBootGeneration;
    worker.execute(() -> {
      Bitmap made = null;
      boolean retry = false;
      try {
        if (!destroyed && homeThumbJobs.isCurrent(job)) {
          retry = homeThumbPaused || mainPreviewPending() || exporting || batchImportRunning
              || activeImport != null || activeRenderer != renderer
              || rendererGeneration != engineBootGeneration;
          if (!retry) {
            JSONObject metadata = readPhotoMetadata(new File(path));
            boolean raw = metadata.optBoolean("raw");
            JSONObject recipe = new JSONObject(job.params);
            Stock stock = findFilmStock(recipe.optString("film_stock"));
            JSONObject engineRecipe = new JSONObject(params(recipe, stock, raw));
            engineRecipe.put("preview_long_edge", 1024);
            String engineParams = engineRecipe.toString();
            openedSource = null;
            thumbSource = null;
            try {
              if (raw) activeRenderer.openRaw(path, openParams(engineParams), 1024);
              else activeRenderer.openFile(path, openParams(engineParams), 1024);
              made = activeRenderer.render(engineParams, editParams(recipe, metadata, true), false, 1024);
              ++homeThumbRenderCount;
            } finally {
              openedSource = null;
              thumbSource = null;
            }
          }
        }
      } catch (Throwable ex) {
        android.util.Log.w("SpektraLensAndroid", "Refresh pasted home thumbnail for " + job.id, ex);
      }
      final Bitmap result = made;
      final boolean again = retry;
      thumbnailDeliveries.post(main, result, () -> {
        boolean sameEngine = activeRenderer == renderer && rendererGeneration == engineBootGeneration;
        if ((again || !sameEngine) && !destroyed) homeThumbJobs.retry(job);
        else homeThumbJobs.finish(job);
        Frame current = findFrame(job.id);
        if (!destroyed && sameEngine && homeThumbJobs.isCurrent(job) && current != null
            && job.params.equals(current.params) && result != null) {
          homeImages.storeDevelopedOwned(
              developedLook(current), result, () -> homeThumbJobs.isCurrent(job));
        } else Bitmaps.release(result);
        pumpHomeThumbnails();
      });
    });
  }

  private void beginBatchPaste() {
    EditClipboard clipboard = loadEditClipboard();
    if (clipboard == null || !clipboard.valid()) {
      showNotice("还没有复制编辑参数");
      return;
    }
    if (manageMode) exitManageMode();
    batchPasteMode = true;
    batchSelection.clear();
    historySignature = null;
    refreshHistory();
    showNotice("点击缩略图勾选照片，最多选择 20 张");
  }

  private void exitBatchPaste() {
    if (!batchPasteMode) return;
    batchPasteMode = false;
    batchSelection.clear();
    historySignature = null;
    refreshHistory();
    showNotice("已退出批量选择");
  }

  private void toggleBatchSelection(Frame frame) {
    if (batchSelection.remove(frame.id)) {
      updateBatchSelectionVisual(frame, true);
      updateBatchControls(loadEditClipboard());
      return;
    }
    if (!EditClipboardPolicy.acceptsAnotherSelection(batchSelection.size())) {
      showNotice("已超过最大选择数量");
      return;
    }
    batchSelection.add(frame.id);
    updateBatchSelectionVisual(frame, true);
    updateBatchControls(loadEditClipboard());
  }

  private boolean isBatchPasteClipboardSource(Frame frame) {
    if (!batchPasteMode || frame == null) return false;
    EditClipboard clipboard = loadEditClipboard();
    return clipboard != null && clipboard.valid() && frame.id.equals(clipboard.sourceId);
  }

  private void updateBatchSelectionVisual(Frame frame, boolean animate) {
    BatchCardViews views = batchCardViews.get(frame.id);
    if (views == null) return;
    boolean blockedSelf = isBatchPasteClipboardSource(frame);
    boolean selected = !blockedSelf && selectionContains(frame);
    if (!blockedSelf) {
      views.photoBox.setContentDescription(
          (selected ? "取消选择 " : "选择 ") + PhotoLabels.title(frame.name));
    }
    if (views.favoriteParams != null) {
      int margin = dp(selectionActive() ? 7 + AppStyle.SELECTION_BADGE + 6 : 7);
      if (views.favoriteParams.rightMargin != margin) {
        views.favoriteParams.rightMargin = margin;
        views.photoBox.requestLayout();
      }
    }
    views.scrim.animate().cancel();
    views.check.animate().cancel();
    if (views.cardBg != null) {
      views.cardBg.setStroke(
          selected ? Math.max(1, dp(1.5f)) : 0,
          selected ? GOLD : Color.TRANSPARENT);
    }
    styleBatchCheck(views.check, selected);
    if (!selectionActive() || blockedSelf) {
      views.scrim.setVisibility(View.GONE);
      views.check.setVisibility(View.GONE);
      views.scrim.setAlpha(1f);
      views.check.setAlpha(1f);
      views.check.setScaleX(1f);
      views.check.setScaleY(1f);
      return;
    }
    views.scrim.setVisibility(View.GONE);
    views.check.setVisibility(View.VISIBLE);
    if (selected) {
      if (!animate) {
        views.check.setAlpha(1f);
        views.check.setScaleX(1f);
        views.check.setScaleY(1f);
      } else {
        views.check.setAlpha(0f);
        views.check.setScaleX(.82f);
        views.check.setScaleY(.82f);
        views.check
            .animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(TOOL_MOTION_MS)
            .start();
      }
    } else if (!animate) {
      views.scrim.setVisibility(View.GONE);
      views.scrim.setAlpha(1f);
      views.check.setAlpha(1f);
      views.check.setScaleX(1f);
      views.check.setScaleY(1f);
    } else {
      views.scrim.animate().alpha(0f).setDuration(TOOL_MOTION_MS).start();
      views.check
          .animate()
          .alpha(1f)
          .scaleX(1f)
          .scaleY(1f)
          .setDuration(TOOL_MOTION_MS)
          .withEndAction(
              () -> {
                if (!selectionActive()) {
                  views.scrim.setVisibility(View.GONE);
                  views.check.setVisibility(View.GONE);
                } else if (!selectionContains(frame)) {
                  views.scrim.setVisibility(View.GONE);
                }
                views.scrim.setAlpha(1f);
                views.check.setAlpha(1f);
                views.check.setScaleX(1f);
                views.check.setScaleY(1f);
              })
          .start();
    }
  }

  private void styleBatchCheck(ImageView check, boolean selected) {
    GradientDrawable badge = new GradientDrawable();
    badge.setShape(GradientDrawable.OVAL);
    badge.setColor(selected ? AppStyle.GOLD : 0xc816181e);
    badge.setStroke(Math.max(1, dp(1.5f)), selected ? AppStyle.GOLD : 0xf2ffffff);
    check.setBackground(badge);
    check.setElevation(dp(2));
    check.setImageResource(R.drawable.ic_material_check);
    check.setImageTintList(ColorStateList.valueOf(AppStyle.ON_ACCENT));
    check.setImageAlpha(selected ? 255 : 0);
    check.setPadding(dp(3.5f), dp(3.5f), dp(3.5f), dp(3.5f));
    check.setContentDescription(selected ? "已选择" : "未选择");
  }

  private void pasteToBatch() {
    EditClipboard clipboard = loadEditClipboard();
    if (clipboard == null || !clipboard.valid()) {
      showNotice("还没有复制编辑参数");
      return;
    }
    saveActiveFrame();
    ArrayList<Frame> targets = new ArrayList<>();
    ArrayList<String> ids = new ArrayList<>();
    for (String id : batchSelection) {
      Frame frame = findFrame(id);
      if (frame != null) {
        targets.add(frame);
        ids.add(id);
      }
    }
    if (!EditClipboardPolicy.validBatch(clipboard.params, targets, ids, clipboard.sourceId)) {
      showNotice("请选择 1 至 20 张照片");
      return;
    }
    try {
      new JSONObject(clipboard.params);
    } catch (JSONException error) {
      showNotice("复制参数已损坏，请重新复制");
      return;
    }
    LinkedHashMap<String, String> previous = new LinkedHashMap<>();
    LinkedHashMap<String, Boolean> previousEdited = new LinkedHashMap<>();
    for (Frame frame : targets) {
      previous.put(frame.id, frame.params);
      previousEdited.put(frame.id, frame.edited);
    }
    int count = targets.size();
    for (Frame frame : targets) applyPastedParams(frame, clipboard.params);
    if (!writeLibrary()) {
      for (Frame frame : targets) {
        String old = previous.get(frame.id);
        if (old != null) {
          applyPastedParams(frame, old);
          frame.edited = Boolean.TRUE.equals(previousEdited.get(frame.id));
        }
      }
      refreshPastedThumbnails(targets);
      showNotice("批量粘贴失败，照片未修改");
      return;
    }
    batchPasteMode = false;
    batchSelection.clear();
    historySignature = null;
    refreshHistory();
    refreshPastedThumbnails(targets);
    showNotice("已粘贴到 " + count + " 张照片");
  }

  private void exportFrame(Frame frame) {
    if (destroyed || exporting || !ready || frame == null) {
      showNotice("显影引擎暂不可用，请稍后重试");
      return;
    }
    saveActiveFrame();
    if (frame.id.equals(activeId)
        && developed != null
        && !developed.isRecycled()
        && !mainPreviewPending()) {
      exportOptions();
      return;
    }
    final int generation = ++homeExportGeneration;
    int ticket = ++revision;
    showNotice("正在准备导出…");
    worker.execute(
        () -> {
          try {
            LoadedPhoto loaded = readPhoto(new File(frame.path), 1024);
            try {
              saveThumbnail(frame.id, loaded.bitmap);
            } catch (IOException thumbError) {
              android.util.Log.w("SpektraLensExport", "Refresh export thumbnail", thumbError);
            }
            ui(
                () -> {
                  if (destroyed || ticket != revision || generation != homeExportGeneration) {
                    Bitmaps.release(loaded.bitmap);
                    return;
                  }
                  adopt(loaded, false);
                  developed = null;
                  activeId = frame.id;
                  filename = frame.name;
                  try {
                    settings = new JSONObject(frame.params);
                  } catch (JSONException ignored) {
                    settings = new JSONObject();
                  }
                  defaults();
                  filmCategory = categoryForStockId(settings.optString("film_stock"));
                  committed = settings.toString();
                  undoStack.clear();
                  redoStack.clear();
                  editorNeedsSync = true;
                  prefs
                      .edit()
                      .putString("activeId", activeId)
                      .putString("filename", filename)
                      .apply();
                  fileLabel.setText(filename);
                  photo.images(source, null);
                  photo.resetZoom();
                  scheduleRender(
                      () -> {
                        if (!destroyed
                            && generation == homeExportGeneration
                            && frame.id.equals(activeId)) {
                          homeExportGeneration++;
                          exportOptions();
                        }
                      });
                });
          } catch (Throwable ex) {
            android.util.Log.e("SpektraLensExport", "Prepare home export", ex);
            ui(
                () -> {
                  if (generation == homeExportGeneration)
                    showNotice("照片准备失败，请重试");
                });
          }
        });
  }

  private void confirmRemove(Frame frame) {
    PlayAlerts.confirm(
        this,
        R.drawable.ic_ui_delete_photo,
        true,
        "删除这张照片？",
        PhotoLabels.title(frame.name),
        "仅移除应用内副本与调色，系统相册原片保持完整",
        null,
        "取消",
        "删除",
        () -> {
          if (exporting) return;
          ++homeExportGeneration;
          int index = library.indexOf(frame);
          if (index < 0) return;
          library.remove(index);
          if (!writeLibrary()) {
            library.add(Math.min(index, library.size()), frame);
            sortLibrary();
            showNotice("删除失败，照片仍保留在应用中");
            return;
          }
          EditClipboard clipboard = loadEditClipboard();
          if (clipboard != null && frame.id.equals(clipboard.sourceId))
            prefs.edit().remove("edit_clipboard").apply();
          removeFrameArtifacts(frame);
          if (batchPasteMode && batchSelection.isEmpty()) batchPasteMode = false;
          historySignature = null;
          if (library.isEmpty()) {
            new File(getFilesDir(), "source.img").delete();
            loadDemoAction();
          } else if (activeId.equals(frame.id)) {
            loadDemoAction();
          }
          refreshHistory();
          syncHeroLook();
          showHome();
        });
  }

  /** Apply the unedited-photo entry state without recording it as a user adjustment. */
  private boolean prepareUneditedPhoto(Frame frame, String initialSettings) {
    return prepareUneditedPhoto(frame, initialSettings, false);
  }

  private boolean prepareUneditedPhoto(
      Frame frame, String initialSettings, boolean preserveCollapsed) {
    boolean firstEntry = !frame.id.equals(editorPhotoId);
    editorPhotoId = frame.id;
    if (!firstEntry || frame.edited || initialSettings != null) return false;
    String previous = settings.toString();
    set("film_stock", defaultFilmStock());
    selectedTab = 0;
    filmCategory = "全部";
    if (!preserveCollapsed) panelCollapsed = false;
    categoryScrollX.clear();
    pendingFilmScrollX = 0;
    committed = settings.toString();
    return !previous.equals(committed);
  }

  /** Every Home editing entry opens the film tool, keeping the saved recipe. */
  private void editFrameFromHome(Frame frame) {
    if (exporting || !ready) return;
    selectedTab = 0;
    panelCollapsed = false;
    editorNeedsSync = true;
    openFrame(frame);
  }

  private void openFrame(Frame frame) {
    openFrame(frame, null, false);
  }

  private void openFrame(Frame frame, String initialSettings) {
    openFrame(frame, initialSettings, false);
  }

  private void openFrame(Frame frame, String initialSettings, boolean preserveView) {
    setWbEyedropperActive(false);
    releaseExportSession();
    if (exporting || !ready) return;
    ++homeExportGeneration;
    long openedAt = SystemClock.elapsedRealtime();
    boolean enteredFromHome = homeScreen.getVisibility() == View.VISIBLE;
    String entryParams = frame.params;
    boolean entryEdited = frame.edited;
    if (frame.id.equals(activeId)) {
      ++frameLoadTicket;
      editorSourceLoading = false;
      boolean unedited =
          !frame.id.equals(editorPhotoId) && !frame.edited && initialSettings == null;
      boolean defaultChanged = prepareUneditedPhoto(frame, initialSettings);
      if (editorNeedsSync || unedited) {
        updateStockLabels();
        buildPanel();
        editorNeedsSync = false;
      }
      showEditor(true);
      if (initialSettings != null) {
        try {
          settings = new JSONObject(initialSettings);
        } catch (JSONException ignored) {
          // 外部传入的参数不可解析时用默认值
        }
        defaults();
        filmCategory = categoryForStockId(settings.optString("film_stock"));
        buildPanel();
        scheduleEditorEntryRender(openedAt);
      } else if (defaultChanged || developed == null) {
        // Startup restores the source on Home and defers developing until this photo is opened.
        scheduleEditorEntryRender(openedAt);
      }
      if (enteredFromHome)
        beginEditorSession(frame, entryParams, entryEdited, settings.toString());
      refreshEditorStrip(false);
      return;
    }
    saveActiveFrame();
    Frame outgoing = editorHasChanges() ? findFrame(editorBaselineId) : null;
    if (outgoing != null && activeId.equals(outgoing.id) && !saveRecentEdit(outgoing)) return;
    // 切走前把当前照片的显影小图也落盘；回到首页时多张照片各自带回自己的效果。
    saveDevelopedLook();
    int ticket = ++revision;
    ++editRevision;
    int loadTicket = ++frameLoadTicket;
    editorSourceLoading = true;
    LoadedPhoto prepared = takeImportedEditorPreview(frame);
    if (photo != null) {
      Bitmap entryPlaceholder =
          homeImages != null ? homeImages.cachedBitmapFor(frame.id, new File(frame.path)) : null;
      photo.images(entryPlaceholder, null);
      setPreviewAnalysis(null);
      if (!preserveView) photo.resetZoom();
    }
    showEditor(true);
    if (editorStrip != null) editorStrip.setActive(frame.id, true);
    setStatus("读取照片与编辑记录…", true);
    exportButton.setEnabled(false);
    worker.execute(
        () -> {
          LoadedPhoto loaded = prepared;
          long started = SystemClock.elapsedRealtime();
          try {
            if (destroyed || loadTicket != frameLoadTicket) {
              if (loaded != null) Bitmaps.release(loaded.bitmap);
              return;
            }
            if (loaded == null) loaded = readPhoto(new File(frame.path), 1024);
            boolean refreshThumbnail =
                new File(new File(getFilesDir(), "thumbnails"), frame.id + ".jpg").length() == 0;
            if (refreshThumbnail) saveThumbnail(frame.id, loaded.bitmap);
            android.util.Log.i(
                "SpektraPreview",
                "entry_source="
                    + (prepared == null ? "file" : "imported")
                    + " load="
                    + (SystemClock.elapsedRealtime() - started)
                    + "ms");
            LoadedPhoto b = loaded;
            main.post(
                () -> {
                  if (loadTicket == frameLoadTicket) editorSourceLoading = false;
                  if (destroyed || ticket != revision || loadTicket != frameLoadTicket) {
                    Bitmaps.release(b.bitmap);
                    return;
                  }
                  adopt(b);
                  developed = null;
                  activeId = frame.id;
                  syncHeroLook();
                  // Opening a photo refreshes its 240px thumbnail; let the strip pick it up.
                  if (refreshThumbnail && editorStrip != null) editorStrip.invalidate(frame.id);
                  refreshEditorStrip(true);
                  filename = frame.name;
                  try {
                    settings =
                        new JSONObject(initialSettings == null ? frame.params : initialSettings);
                  } catch (JSONException ex) {
                    settings = new JSONObject();
                  }
                  defaults();
                  filmCategory = categoryForStockId(settings.optString("film_stock"));
                  prepareUneditedPhoto(frame, initialSettings, preserveView);
                  committed = settings.toString();
                  undoStack.clear();
                  redoStack.clear();
                  if (initialSettings != null && !frame.params.equals(settings.toString()))
                    undoStack.push(frame.params);
                  // 每次切换到另一张照片都是新的编辑会话，重置和返回确认不能沿用上一张的基线。
                  beginEditorSession(frame, entryParams, entryEdited, settings.toString());
                  prefs
                      .edit()
                      .putString("activeId", activeId)
                      .putString("filename", filename)
                      .apply();
                  fileLabel.setText(filename);
                  photo.images(source, null);
                  if (preserveView) photo.retainView();
                  else photo.resetZoom();
                  buildPanel(false, preserveView);
                  editorNeedsSync = false;
                  scheduleEditorEntryRender(openedAt);
                });
          } catch (Throwable ex) {
            if (loaded != null) Bitmaps.release(loaded.bitmap);
            ui(
                () -> {
                  if (loadTicket == frameLoadTicket) {
                    editorSourceLoading = false;
                    report("照片读取失败", ex);
                  }
                });
          }
        });
  }

  private LoadedPhoto takeImportedEditorPreview(Frame frame) {
    LoadedPhoto preview = importedEditorPreview;
    if (preview == null || !frame.path.equals(preview.file.getPath())) return null;
    importedEditorPreview = null;
    return preview;
  }

  private void clearImportedEditorPreview() {
    if (importedEditorPreview != null) Bitmaps.release(importedEditorPreview.bitmap);
    importedEditorPreview = null;
  }

  private void updateHistoryButtons() {
    if (undoButton == null) return;
    undoButton.setEnabled(!undoStack.isEmpty() && !exporting);
    redoButton.setEnabled(!redoStack.isEmpty() && !exporting);
    if (resetButton != null) {
      boolean changed = editorHasChanges();
      resetButton.setEnabled(changed && !exporting);
      setResetButtonVisible(changed);
    }
    if (cropButton != null) cropButton.setEnabled(!exporting && source != null);
    updateCropIndicator();
    if (compareButton != null) compareButton.setEnabled(!exporting);
    syncLightLeakShuffle();
  }

  private boolean hasGeometryEdits() {
    if (settings == null) return false;
    double gx = settings.optDouble("geo_x", 0);
    double gy = settings.optDouble("geo_y", 0);
    double gw = settings.optDouble("geo_w", 1);
    double gh = settings.optDouble("geo_h", 1);
    int turns = ((settings.optInt("geo_turns", 0) % 4) + 4) % 4;
    boolean flipH = settings.optBoolean("geo_flip_h", false);
    boolean flipV = settings.optBoolean("geo_flip_v", false);
    double angle = settings.optDouble("geo_angle", 0);
    return Math.abs(gx) > 0.001
        || Math.abs(gy) > 0.001
        || Math.abs(gw - 1.0) > 0.001
        || Math.abs(gh - 1.0) > 0.001
        || turns != 0
        || flipH
        || flipV
        || Math.abs(angle) > 0.05;
  }

  private void updateCropIndicator() {
    boolean active = hasGeometryEdits();
    if (cropButton != null) {
      cropButton.setSelected(active);
      cropButton.setContentDescription(active ? "裁切（已应用）" : "裁切");
    }
    if (cropActiveDot != null) cropActiveDot.setVisibility(active ? View.VISIBLE : View.GONE);
    if (tabRow != null && tabRow.getTabCount() >= 5) {
      tabRow.setItemContentDescription(4, active ? "裁切（已应用）" : "裁切");
      int[] dots = new int[tabRow.getTabCount()];
      dots[4] = active ? GOLD : 0;
      tabRow.setItemBadgeDots(dots);
    }
  }

  private void openCropPage() {
    if (source == null || exporting || activeImport != null || cropPage != null) return;
    setWbEyedropperActive(false);
    if (photo != null) photo.cancelPendingSingleTap();
    finishPendingSliderTaps();
    RectF initial =
        new RectF(
            (float) settings.optDouble("geo_x", 0),
            (float) settings.optDouble("geo_y", 0),
            (float) (settings.optDouble("geo_x", 0) + settings.optDouble("geo_w", 1)),
            (float) (settings.optDouble("geo_y", 0) + settings.optDouble("geo_h", 1)));
    int turns = settings.optInt("geo_turns", 0);
    boolean flipH = settings.optBoolean("geo_flip_h", false);
    boolean flipV = settings.optBoolean("geo_flip_v", false);
    float angleDeg = (float) settings.optDouble("geo_angle", 0);
    int fw = fullWidth > 0 ? fullWidth : source.getWidth();
    int fh = fullHeight > 0 ? fullHeight : source.getHeight();
    CropPage page =
        new CropPage(
            this,
            source,
            fw,
            fh,
            initial,
            turns,
            flipH,
            flipV,
            angleDeg,
            new CropPage.Listener() {
              @Override
              public void onApply(
                  RectF crop, int newTurns, boolean newFlipH, boolean newFlipV, float newAngleDeg) {
                set("geo_x", (double) crop.left);
                set("geo_y", (double) crop.top);
                set("geo_w", (double) crop.width());
                set("geo_h", (double) crop.height());
                set("geo_turns", newTurns);
                set("geo_flip_h", newFlipH);
                set("geo_flip_v", newFlipV);
                set("geo_angle", (double) newAngleDeg);
                closeCropPage();
                updateHistoryButtons();
                scheduleRender();
                buildPanel();
                if (photo != null) photo.resetZoom();
              }

              @Override
              public void onCancel() {
                closeCropPage();
              }
            });
    cropPage = page;
    screens.addView(page, new FrameLayout.LayoutParams(-1, -1));
    applyPlayBottomInsets();
    page.animateEnter();
  }

  private void closeCropPage() {
    CropPage page = cropPage;
    if (page == null) return;
    cropPage = null;
    page.animateExit(() -> screens.removeView(page));
  }

  /** 只有本次进入编辑页产生过改动时才显示重置；出现时轻微淡入，避免硬切。 */
  private void setResetButtonVisible(boolean visible) {
    if (resetButton == null) return;
    if (visible) {
      if (resetButton.getVisibility() == View.VISIBLE) return;
      resetButton.animate().cancel();
      resetButton.setAlpha(0f);
      resetButton.setScaleX(.94f);
      resetButton.setScaleY(.94f);
      resetButton.setVisibility(View.VISIBLE);
      resetButton
          .animate()
          .alpha(1f)
          .scaleX(1f)
          .scaleY(1f)
          .setDuration(160)
          .setInterpolator(new PathInterpolator(.2f, 0f, 0f, 1f))
          .start();
    } else if (resetButton.getVisibility() != View.GONE) {
      resetButton.animate().cancel();
      resetButton.setVisibility(View.GONE);
      resetButton.setAlpha(1f);
      resetButton.setScaleX(1f);
      resetButton.setScaleY(1f);
    }
  }

  private void historyStep(boolean redo) {
    if (exporting) return;
    ArrayDeque<String> from = redo ? redoStack : undoStack, to = redo ? undoStack : redoStack;
    if (from.isEmpty()) return;
    to.push(settings.toString());
    try {
      settings = new JSONObject(from.pop());
    } catch (JSONException ex) {
      return;
    }
    defaults();
    committed = settings.toString();
    Frame active = findFrame(activeId);
    if (active != null
        && active.id.equals(editorBaselineId)
        && committed.equals(editorStartSettings)) {
      active.edited = editorBaselineEdited;
    }
    filmCategory = categoryForStockId(settings.optString("film_stock"));
    buildPanel();
    updateStockLabels();
    scheduleRender();
  }

  private void exportOptions() {
    if (!ready || developed == null || exporting) return;
    if (exportSheet != null && exportSheet.isShowing()) return;
    File second = halfFrameFile(settings);
    if (halfFrame() && (second == null || !second.isFile())) {
      if (choosingHalfFrame) showNotice("正在读取照片");
      else if (editorScreen.getVisibility() == View.VISIBLE) chooseHalfFrame();
      else showNotice("请先打开照片，补全半格拼图");
      return;
    }
    int outputWidth = 0, outputHeight = 0;
    String dimensions = "读取尺寸后显示";
    try {
      JSONObject output =
          new JSONObject(NativeEngine.dimensions(fullWidth, fullHeight, editParams()));
      outputWidth = output.getInt("width");
      outputHeight = output.getInt("height");
      dimensions = outputWidth + " × " + outputHeight;
    } catch (JSONException | RuntimeException error) {
      android.util.Log.w("SpektraLensExport", "Output dimensions unavailable", error);
    }
    File selectedSource = sourceFile;
    int selectedEditRevision = editRevision;
    exportSheet =
        new ExportSheet(
            this, dimensions, outputWidth, outputHeight, developed,
            ExportOptions.hdrSupported(Build.VERSION.SDK_INT),
            !positiveFilm() && !monochromeFilm(), hdrExport, hdrHeic,
            new ExportSheet.Listener() {
              @Override
              public boolean export(ExportOptions options) {
                if (sourceFile != selectedSource || editRevision != selectedEditRevision) {
                  showNotice("照片已更新，请重新打开导出面板");
                  return false;
                }
                return MainActivity.this.export(options);
              }

              @Override
              public void onHdrChanged(boolean enabled) {
                hdrExport = enabled;
                prefs.edit().putBoolean(HDR_EXPORT_PREF, enabled).apply();
              }

              @Override
              public void onHdrContainerChanged(boolean heic) {
                hdrHeic = heic;
                prefs.edit().putBoolean(HDR_HEIC_PREF, heic).apply();
              }
            });
    exportSheet.setOnDismissListener(dialog -> styleExportButtonForSheet(false));
    styleExportButtonForSheet(true);
    exportSheet.show();
  }

  private void styleExportButtonForSheet(boolean sheetOpen) {
    if (exportButton == null) return;
    editorExportSheetOpen = sheetOpen;
    int ink = sheetOpen ? INK : AppStyle.ON_PRIMARY;
    android.graphics.drawable.Drawable box;
    if (sheetOpen) {
      box = AppStyle.playOpticalCardShell(this, UiPolishPolicy.PLAY_TOP_BTN_R_DP);
    } else {
      GradientDrawable solidBox =
          AppStyle.shape(this, AppStyle.PRIMARY, UiPolishPolicy.PLAY_TOP_BTN_R_DP, false);
      solidBox.setStroke(Math.max(1, dp(.65f)), AppStyle.isLight() ? 0x18ffffff : 0x26ffffff);
      box = solidBox;
    }
    GradientDrawable mask =
        AppStyle.shape(this, Color.WHITE, UiPolishPolicy.PLAY_TOP_BTN_R_DP, false);
    android.graphics.drawable.RippleDrawable ripple =
        new android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(AppStyle.RIPPLE), box, mask);
    exportButton.setBackground(new InsetDrawable(ripple, 0, dp(4), 0, dp(4)));
    AppStyle.applyPlayElevation(exportButton, sheetOpen ? 1.25f : 2f, sheetOpen ? 2f : 5f);
    exportButton.setTextColor(
        new ColorStateList(
            new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
            new int[] {AppStyle.DISABLED, ink}));
    AppStyle.setTypeface(exportButton, sheetOpen ? AppStyle.FONT_REGULAR : AppStyle.FONT_BOLD);
    int padH = dp(editorExportReadyStyle ? 12 : 10);
    exportButton.setPadding(padH, dp(4), padH, dp(4));
    exportButton.setCompoundDrawablesRelative(
        editorExportReadyStyle
            ? tintedButtonIcon(
                R.drawable.ic_ui_export_photo, UiPolishPolicy.ICON_PILL_INLINE_DP, ink)
            : null,
        null,
        null,
        null);
  }

  private void setEditorExportLabel(String rawLabel) {
    if (exportButton == null) return;
    boolean readyExport = "导出照片".equals(rawLabel);
    editorExportReadyStyle = readyExport;
    int ink = editorExportSheetOpen ? INK : AppStyle.ON_PRIMARY;
    exportButton.setCompoundDrawablePadding(readyExport ? dp(5) : 0);
    exportButton.setCompoundDrawablesRelative(
        readyExport
            ? tintedButtonIcon(
                R.drawable.ic_ui_export_photo, UiPolishPolicy.ICON_PILL_INLINE_DP, ink)
            : null,
        null,
        null,
        null);
    exportButton.setPadding(dp(readyExport ? 12 : 10), dp(4), dp(readyExport ? 12 : 10), dp(4));
    exportButton.setTextSize(readyExport ? AppStyle.TYPE_BODY : 11.5f);
    exportButton.setText(readyExport ? "导出" : rawLabel);
  }

  private View metaDivider() {
    View sep = new View(this);
    sep.setBackgroundColor(AppStyle.isLight() ? 0x16111113 : 0x20ffffff);
    sep.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    return sep;
  }

  private void performAnimatedReset() {
    if (!AppMotion.enabled() || resetButton == null || resetButton.getVisibility() != View.VISIBLE) {
      reset();
      return;
    }
    resetButton.animate().cancel();
    resetButton.setEnabled(false);
    resetButton
        .animate()
        .rotation(-180f)
        .scaleX(.85f)
        .scaleY(.85f)
        .alpha(0f)
        .setDuration(180L)
        .setInterpolator(AppMotion.PRECISION_OUT)
        .withEndAction(
            () -> {
              if (resetButton != null) {
                resetButton.setRotation(0f);
                resetButton.setScaleX(1f);
                resetButton.setScaleY(1f);
                resetButton.setAlpha(1f);
              }
              reset();
            })
        .start();
  }

  private void setPlayScrubFocus(boolean active, View activeRow, String label, CharSequence valText) {
    if (!active && activeRow != scrubActiveRow) return;
    scrubFocusActive = active;
    scrubActiveRow = active ? activeRow : null;
    scrubActiveLabel = active && label != null ? label : "";
    if (active) {
      dimForScrub(header, UiPolishPolicy.PLAY_SCRUB_DIM_ALPHA);
      dimForScrub(tabRow, UiPolishPolicy.PLAY_SCRUB_DIM_ALPHA);
      dimForScrub(histogramPanel, .30f);
      View child = descendant(activeRow, editor) ? activeRow : editor;
      while (child != editor && child.getParent() instanceof ViewGroup parent) {
        for (int i = 0; i < parent.getChildCount(); i++) {
          View sibling = parent.getChildAt(i);
          if (sibling != child) dimForScrub(sibling, UiPolishPolicy.PLAY_SCRUB_DIM_ALPHA);
        }
        child = parent;
      }
    } else {
      for (View view : new ArrayList<>(scrubAlphas.keySet())) {
        Float originalObj = scrubAlphas.get(view);
        if (originalObj == null) continue;
        float original = originalObj;
        if (!AppMotion.enabled() || !view.isAttachedToWindow()) {
          view.setAlpha(original);
          scrubAlphas.remove(view);
        } else {
          view.animate()
              .alpha(original)
              .setDuration(AppMotion.SLIDER_ACTIVE_MS)
              .setInterpolator(AppMotion.PRECISION_OUT)
              .withEndAction(() -> scrubAlphas.remove(view))
              .start();
        }
      }
    }
    if (scrubHudView != null) {
      scrubHudView.animate().cancel();
      if (active) updatePlayScrubHud(valText);
      if (!AppMotion.enabled()) {
        scrubHudView.setTranslationY(0f);
        scrubHudView.setAlpha(1f);
        scrubHudView.setVisibility(active ? View.VISIBLE : View.GONE);
        return;
      }
      if (active) {
        if (scrubHudView.getVisibility() != View.VISIBLE) {
          scrubHudView.setAlpha(0f);
          scrubHudView.setTranslationY(-dp(4));
          scrubHudView.setVisibility(View.VISIBLE);
        }
        scrubHudView
            .animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(120L)
            .setInterpolator(AppMotion.PRECISION_OUT)
            .start();
      } else if (scrubHudView.getVisibility() == View.VISIBLE) {
        scrubHudView
            .animate()
            .alpha(0f)
            .translationY(-dp(4))
            .setDuration(140L)
            .setInterpolator(AppMotion.ACCELERATE_OUT)
            .withEndAction(() -> scrubHudView.setVisibility(View.GONE))
            .start();
      }
    }
  }

  private void updatePlayScrubHud(CharSequence valText) {
    if (!scrubFocusActive || scrubHudView == null) return;
    scrubHudView.setText(scrubActiveLabel + "  " + valText);
  }

  private void dimForScrub(View view, float factor) {
    if (view == null || view.getVisibility() != View.VISIBLE) return;
    if (scrubAlphas.containsKey(view)) view.animate().cancel();
    scrubAlphas.putIfAbsent(view, view.getAlpha());
    float target = scrubAlphas.get(view) * factor;
    if (AppMotion.enabled()) {
      view.animate()
          .alpha(target)
          .setDuration(AppMotion.SLIDER_ACTIVE_MS)
          .setInterpolator(AppMotion.PRECISION_OUT)
          .start();
    } else {
      view.setAlpha(target);
    }
  }

  private void lock(boolean value) {
    exporting = value;
    if (!value) main.post(this::pumpHomeThumbnails);
    for (View v : controls) v.setEnabled(!value);
    exportButton.setEnabled(!value && developed != null);
    updateHistoryButtons();
    if (!value) {
      refillThumbs();
      requestHistogramAnalysis();
    }
    syncLightLeakShuffle();
  }

  private static long exportCreepMillis(int width, int height) {
    double megapixels = (double) width * height / 1_000_000.0;
    return (long) Math.max(3000, Math.min(24000, 3000 + megapixels * 200));
  }

  private static final class ExportMemoryException extends IOException {
    final long requiredBytes, availableBytes;
    final int safeEdge;

    ExportMemoryException(long requiredBytes, long availableBytes, int safeEdge) {
      super("原尺寸显影内存不足");
      this.requiredBytes = requiredBytes;
      this.availableBytes = availableBytes;
      this.safeEdge = safeEdge;
    }
  }

  private Uri createGalleryImage(String fileName, String mime) throws IOException {
    ContentValues values = new ContentValues();
    values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
    values.put(MediaStore.Images.Media.MIME_TYPE, mime);
    values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/" + getString(R.string.app_name));
    values.put(MediaStore.Images.Media.IS_PENDING, 1);
    Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
    if (uri == null) throw new IOException("无法创建相册条目");
    return uri;
  }

  /** Null means this provider needs a staged file instead of a seekable descriptor. */
  private JSONObject exportToGalleryFd(
      SpectralRenderer activeRenderer, Uri uri, String p, String edits, String format)
      throws IOException, JSONException {
    try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "rw")) {
      if (pfd != null) return new JSONObject(activeRenderer.exportImageFd(p, edits, pfd, format));
    } catch (FileNotFoundException | SecurityException | IllegalArgumentException fdErr) {
      android.util.Log.w(
          "SpektraLensAndroid",
          "MediaStore rw FD unavailable; falling back to temp staging file",
          fdErr);
    } catch (IllegalStateException fdStateErr) {
      String msg = String.valueOf(fdStateErr.getMessage());
      if (msg.contains("unseekable")
          || msg.contains("ftruncate")
          || msg.contains("lseek")
          || msg.contains("Missing output FD")
          || msg.contains("Bad file descriptor")
          || msg.contains("invalid output file descriptor")
          || msg.contains("cannot duplicate output file descriptor")
          || msg.contains("cannot open output stream")) {
        android.util.Log.w(
            "SpektraLensAndroid",
            "MediaStore FD not seekable; falling back to temp staging file",
            fdStateErr);
      } else {
        throw fdStateErr;
      }
    }
    return null;
  }

  private long publishGalleryImage(Uri uri, long outputBytes) throws IOException {
    if (outputBytes <= 0) {
      try (android.content.res.AssetFileDescriptor statFd =
          getContentResolver().openAssetFileDescriptor(uri, "r")) {
        if (statFd != null && statFd.getLength() > 0) outputBytes = statFd.getLength();
      } catch (Exception ignoredSize) {
      }
    }
    if (outputBytes <= 0) throw new IOException("导出没有生成有效文件");
    ContentValues publishValues = new ContentValues();
    publishValues.put(MediaStore.Images.Media.IS_PENDING, 0);
    int published = getContentResolver().update(uri, publishValues, null, null);
    if (published <= 0) throw new IOException("相册未能确认保存导出文件");
    return outputBytes;
  }

  private void confirmBatchExport() {
    if (!manageMode || exporting || batchExport != null
        || !BatchExportPolicy.canBatchExport(manageSelection.size())) return;
    if (!ready || renderer == null) {
      showNotice("显影引擎正在准备，请稍后重试");
      return;
    }
    // Freeze selection order and recipes before handing anything to the renderer thread.
    ArrayList<Frame> frames = new ArrayList<>();
    int originals = 0;
    for (String id : manageSelection) {
      Frame frame = findFrame(id);
      if (frame == null) {
        showNotice("照片列表已变化，请重新选择");
        return;
      }
      Frame copy = new Frame(id, frame.name, frame.path, frame.params);
      frames.add(copy);
      String stockId = copy.filmStockId();
      if (stockId.isEmpty() || FilmStockPolicy.isNone(stockId)) originals++;
    }
    batchExport = new BatchExportSession(frames, originals);
    batchExport.sheet.show();
  }

  private long galleryFreeBytes() {
    try {
      return new android.os.StatFs(android.os.Environment.getExternalStorageDirectory().getPath())
          .getAvailableBytes();
    } catch (RuntimeException unavailable) {
      return -1L;
    }
  }

  private static final class BatchPhotoException extends IOException {
    BatchPhotoException(String message) {
      super(message);
    }
  }

  private final class BatchExportSession
      implements BatchExportSheet.Listener, BatchExportQueue.Exporter<Frame> {
    final BatchExportSheet sheet;
    final BatchExportQueue<Frame> queue;
    private final List<Frame> selection;
    private final List<BatchExportSheet.FailureItem> failures = new ArrayList<>();
    private final List<String> reducedNames = new ArrayList<>();
    private long timestamp;
    private long started;
    private int quality;
    private Bitmap thumbnail;

    BatchExportSession(List<Frame> frames, int originals) {
      selection = frames;
      queue = new BatchExportQueue<>(frames);
      sheet = new BatchExportSheet(
          MainActivity.this, frames.size(), originals, galleryFreeBytes(), this);
    }

    @Override
    public void onStartBatch(int jpegQuality) {
      if (batchExport != this || destroyed || exporting || !sheet.canStart()
          || !BatchExportPolicy.canBatchExport(queue.pendingCount())) return;
      long[] range = BatchExportPolicy.estimateTotalBytesRange(queue.pendingCount(), jpegQuality);
      if (!BatchExportPolicy.hasEnoughStorage(galleryFreeBytes(), range[1])) {
        AppNotice.show(sheet, "相册空间不足，请清理后再试");
        return;
      }
      if (timestamp == 0) timestamp = System.currentTimeMillis();
      quality = jpegQuality;
      queue.prepareAttempt();
      exporting = true;
      boolean paused = homeThumbPaused;
      homeThumbPaused = true;
      main.removeCallbacks(releaseIdleExportSession);
      ++exportGeneration;
      ++homeExportGeneration;
      updateBatchControls(loadEditClipboard());
      sheet.enterRunning(queue.pendingCount());
      worker.execute(
          () -> {
            failures.clear();
            started = System.nanoTime();
            try {
              queue.run(this);
            } finally {
              thumbnail = null;
              ui(
                  () -> {
                    if (batchExport != this) return;
                    exporting = false;
                    homeThumbPaused = paused;
                    updateBatchControls(loadEditClipboard());
                    if (!paused) pumpHomeThumbnails();
                    sheet.showSummary(queue, failures, reducedNames);
                  });
            }
          });
    }

    @Override
    public void onRequestStop() {
      queue.requestStop();
    }

    @Override
    public void onFinishedDismiss(boolean completedAnyExport) {
      if (batchExport != this) return;
      batchExport = null;
      if (completedAnyExport && manageMode && !exporting) exitManageMode();
    }

    private void progress(
        Frame frame, int index, int total, int failed, float fraction, String recipe, String stage) {
      Bitmap current = thumbnail;
      double elapsed = (System.nanoTime() - started) / 1e9;
      ui(() -> sheet.updateProgress(index, total, index - 1 - failed, failed,
          (index - 1 + fraction) / total, elapsed, PhotoLabels.title(frame.name), recipe, stage, current));
    }

    @Override
    public long save(Frame frame, int index, int total, int failed) throws Exception {
      thumbnail = null;
      String name = PhotoLabels.title(frame.name);
      File small = new File(new File(getFilesDir(), "thumbnails"), frame.id + ".jpg");
      if (small.isFile()) thumbnail = BitmapFactory.decodeFile(small.getPath());
      String initialStock = frame.filmStockId();
      String initialLabel = initialStock.isEmpty() || FilmStockPolicy.isNone(initialStock)
          ? "原图" : filmDisplayName(initialStock);
      progress(frame, index, total, failed, .05f, initialLabel, "正在读取原片与配方…");
      SpectralRenderer active = renderer;
      if (active == null || destroyed) throw new BatchPhotoException("显影引擎尚未就绪");
      File file = new File(frame.path);
      if (!file.isFile() || file.length() == 0) throw new BatchPhotoException("找不到原片");
      JSONObject recipe = frame.params == null || frame.params.isEmpty()
          ? new JSONObject() : new JSONObject(frame.params);
      applyRecipeDefaults(recipe);
      if ("half_frame".equals(recipe.optString("composite_mode"))) {
        File second = halfFrameFile(recipe);
        if (second == null || !second.isFile()) throw new BatchPhotoException("找不到半格照片的另一张原片");
      }
      JSONObject metadata = readPhotoMetadata(file);
      boolean raw = metadata.optBoolean("raw");
      String stockId = resolvedFilmStock(recipe);
      String detail = FilmStockPolicy.isNone(stockId) ? "原图" : filmDisplayName(stockId);
      FrameStyle border = FrameStyle.fromId(recipe.optString("edge_style"));
      if (border != FrameStyle.NONE) detail += " · " + border.cardLabel;
      if (raw) detail += " · RAW";
      String params = params(recipe, findFilmStock(stockId), raw);
      String edits = new JSONObject(editParams(recipe, metadata, false))
          .put("export_quality", quality).toString();
      int width = metadata.optInt("width");
      int height = metadata.optInt("height");
      if (!raw && (width <= 0 || height <= 0)) {
        // Same orientation and format fallbacks as single export, even for HEIF and TIFF.
        RasterDecoder.Result probe = RasterDecoder.decode(file, 160);
        width = probe.width;
        height = probe.height;
        if (thumbnail == null) thumbnail = probe.bitmap;
        else Bitmaps.release(probe.bitmap);
      }
      if (width <= 0 || height <= 0) throw new BatchPhotoException("无法读取照片尺寸");
      JSONObject plan = new JSONObject(NativeEngine.dimensions(width, height, edits));
      long estimate = ExportOptions.estimateBytes(
          width, height, plan.getInt("width"), plan.getInt("height"));
      android.app.ActivityManager.MemoryInfo memory = new android.app.ActivityManager.MemoryInfo();
      ((android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(memory);
      int edge = BatchExportPolicy.requestedEdge(width, height, memory.availMem, estimate);
      if (edge < 0) throw new BatchPhotoException("可用内存不足，请稍后重试");
      int number = selection.indexOf(frame) + 1;
      String base = BatchExportPolicy.buildBatchBaseName(number, timestamp);
      Uri pending = null;
      File cache = null;
      openedSource = null;
      thumbSource = null;
      try {
        active.closeImage();
        if (raw) active.openRaw(frame.path, openParams(params), edge);
        else active.openFile(frame.path, openParams(params), edge);
        progress(frame, index, total, failed, .4f, detail,
            edge > 0 ? "正在按较小尺寸显影…" : "正在显影与编码…");
        pending = createGalleryImage(base + ".jpg", "image/jpeg");
        JSONObject output = exportToGalleryFd(active, pending, params, edits, "jpeg");
        long bytes;
        if (output == null) {
          cache = File.createTempFile("batch-", ".jpg", getCacheDir());
          active.exportImage(params, edits, cache.getAbsolutePath(), "jpeg");
          bytes = cache.length();
          if (bytes <= 0) throw new BatchPhotoException("导出没有生成有效文件");
          progress(frame, index, total, failed, .85f, detail, "正在写入系统相册…");
          try (OutputStream out = getContentResolver().openOutputStream(pending, "wt");
              InputStream in = new FileInputStream(cache)) {
            if (out == null) throw new BatchPhotoException("无法写入相册");
            copy(in, out);
          }
        } else {
          bytes = output.optLong("output_bytes");
        }
        bytes = publishGalleryImage(pending, bytes);
        pending = null;
        if (edge > 0) reducedNames.add(name);
        return bytes;
      } finally {
        if (pending != null) {
          try {
            getContentResolver().delete(pending, null, null);
          } catch (RuntimeException cleanupError) {
            android.util.Log.w("SpektraLensAndroid", "Cannot remove pending image", cleanupError);
          }
        }
        // Cleanup must never turn an already published photo into a retry.
        try {
          deleteTempFile(cache);
        } catch (RuntimeException cleanupError) {
          android.util.Log.w("SpektraLensAndroid", "Cannot remove batch cache", cleanupError);
        }
        try {
          active.closeImage();
        } catch (RuntimeException cleanupError) {
          android.util.Log.w("SpektraLensAndroid", "Cannot release batch source", cleanupError);
        }
      }
    }

    @Override
    public void failed(Frame frame, Throwable error) {
      android.util.Log.w("SpektraLensAndroid", "Batch export failed", error);
      String reason = "未能导出，请重试";
      if (error instanceof OutOfMemoryError) reason = "可用内存不足，请稍后重试";
      else if (error instanceof SecurityException) reason = "无法写入系统相册";
      else if (error instanceof JSONException) reason = "无法读取照片或配方";
      else if (error.getMessage() != null && error.getMessage().contains("ENOSPC")) {
        reason = "相册空间不足";
      } else if (error instanceof BatchPhotoException) {
        reason = error.getMessage();
      }
      failures.add(new BatchExportSheet.FailureItem(PhotoLabels.title(frame.name), reason, thumbnail));
    }
  }

  private void export(int mode) {
    export(new ExportOptions(mode, ExportOptions.RECOMMENDED));
  }

  private boolean export(ExportOptions options) {
    if (exporting || sourceFile == null) return false;
    File second = halfFrameFile(settings);
    if (halfFrame() && (choosingHalfFrame || second == null || !second.isFile())) {
      showNotice("请先在边框页选好半格照片");
      return false;
    }
    if (options.isHdrHeic()) {
      showNotice("Apple 兼容 HEIC 正在接入，暂不可用", true);
      return false;
    }
    int mode = options.mode;
    final String exportEdits;
    try {
      JSONObject edits = new JSONObject(editParams());
      edits.remove("export_quality");
      if (options.isJpeg()) edits.put("export_quality", options.jpegQuality);
      exportEdits = edits.toString();
    } catch (JSONException error) {
      report("无法读取导出设置", error);
      return false;
    }
    lock(true);
    ++revision;
    if (pending != null) main.removeCallbacks(pending);
    setStatus("从原文件读取并显影…", true);
    setEditorExportLabel("正在导出…");
    String p = params(),
        edits = exportEdits,
        name = filename,
        exportedSettings = settings.toString();
    File original = sourceFile;
    main.removeCallbacks(releaseIdleExportSession);
    final int generation = ++exportGeneration;
    boolean raw = sourceRaw;
    int width = fullWidth, height = fullHeight;
    final int requestedEdge = options.maxLongEdge;
    final int[] requestedSize = ExportOptions.scaledSize(width, height, requestedEdge);
    final int renderWidth = requestedSize[0], renderHeight = requestedSize[1];
    final boolean hdr = options.isHdr() && UltraHdrWriter.supported();
    String format = hdr ? "hdr" : mode == 1 ? "png" : mode == 2 ? "tiff" : "jpeg";
    ExportTrace trace = new ExportTrace(this);
    trace.put("source_name", name);
    trace.put("source_bytes", original.length());
    trace.put("source_width", width);
    trace.put("source_height", height);
    trace.put("source_raw", raw);
    trace.put("render_long_edge", Math.max(renderWidth, renderHeight));
    trace.put("format", hdr ? "hdr-jpeg" : format);
    trace.put("hdr", hdr);
    trace.put("film_stock", settings.optString("film_stock"));
    trace.put("positive_film", positiveFilm());
    trace.put("monochrome_film", monochromeFilm());
    trace.put("hdr_film_supported", !positiveFilm() && !monochromeFilm());
    if (options.isJpeg()) trace.put("jpeg_quality", options.jpegQuality);
    final ExportSheet sheet = exportSheet;
    worker.execute(
        () -> {
          Uri uri = null;
          File cache = null, hdrSdr = null, hdrGain = null, hdrExif = null, hdrUltra = null;
          boolean completed = false;
          final SpectralRenderer activeRenderer = renderer;
          if (activeRenderer == null) {
            ui(
                () -> {
                  if (sheet != null) sheet.failExport();
                  lock(false);
                });
            report("导出未完成", new IOException("显影引擎尚未就绪"));
            return;
          }
          try {
            trace.put("backend_before", activeRenderer.backend());
            trace.phase("open_ms", "读取原文件");
            android.app.ActivityManager.MemoryInfo memory =
                new android.app.ActivityManager.MemoryInfo();
            ((android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE))
                .getMemoryInfo(memory);
            JSONObject plan = new JSONObject(NativeEngine.dimensions(renderWidth, renderHeight, edits));
            int plannedWidth = plan.getInt("width"), plannedHeight = plan.getInt("height");
            long estimate =
                options.isHdr()
                    ? ExportOptions.estimateBytesHdr(
                        renderWidth, renderHeight, plannedWidth, plannedHeight)
                    : ExportOptions.estimateBytes(
                        renderWidth, renderHeight, plannedWidth, plannedHeight);
            if (estimate > memory.availMem * .85)
              throw new ExportMemoryException(
                  estimate, memory.availMem,
                  ExportOptions.safeLongEdge(renderWidth, renderHeight, memory.availMem, estimate));
            if (options.isHdr()) {
              Runtime rt = Runtime.getRuntime();
              long heapAvail = Math.max(0L, rt.maxMemory() - (rt.totalMemory() - rt.freeMemory()));
              long hdrHeapNeed = ExportOptions.estimateHdrJavaHeapBytes(plannedWidth, plannedHeight);
              if (hdrHeapNeed > heapAvail * .85) {
                throw new ExportMemoryException(
                    hdrHeapNeed,
                    heapAvail,
                    ExportOptions.safeHdrJavaHeapLongEdge(
                        renderWidth, renderHeight, plannedWidth, plannedHeight, heapAvail));
              }
            }
            if (requestedEdge > 0 && sheet != null) {
              ui(() -> sheet.setOutputSize(
                  "较小尺寸 · " + plannedWidth + " × " + plannedHeight, plannedWidth, plannedHeight));
            }
            openedSource = null;
            thumbSource = null;
            String key = original.getAbsolutePath() + "|" + original.length() + "|"
                + original.lastModified() + "|" + raw + "|" + requestedEdge + "|" + p;
            trace.put("session_reused", activeRenderer.openExport(
                original.getAbsolutePath(), raw, openParams(p), requestedEdge, key));
            ui(
                () -> {
                  if (sheet != null) sheet.setProgress(0.18f, 500);
                });
            String base =
                getString(R.string.app_name)
                    + "_"
                    + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
            String ext = mode == 1 ? ".png" : mode == 2 ? ".tiff" : ".jpg";
            String mime = mode == 1 ? "image/png" : mode == 2 ? "image/tiff" : "image/jpeg";
            if (mode == 3) {
              // Clean stale share temp files before creating a new one so cache never piles up.
              File[] stale =
                  getCacheDir()
                      .listFiles(
                          (d, n) ->
                              n.startsWith(getString(R.string.app_name) + "_")
                                  && (n.endsWith(".jpg")
                                      || n.endsWith(".png")
                                      || n.endsWith(".tiff")));
              if (stale != null) {
                long cutoff = System.currentTimeMillis() - 60_000L;
                for (File f : stale) if (f.lastModified() < cutoff) f.delete();
              }
            }
            trace.phase(
                "develop_encode_ms", requestedEdge > 0 ? "按较小尺寸显影与编码" : "原尺寸显影与编码");
            ui(
                () ->
                    setStatus(
                        requestedEdge > 0 ? "正在按较小尺寸显影与编码…" : "正在原尺寸显影与编码…",
                        true));
            long creepMs = exportCreepMillis(renderWidth, renderHeight);
            ui(
                () -> {
                  if (sheet != null) sheet.setProgress(0.82f, creepMs);
                });

            JSONObject dimensions = null;
            boolean directMediaStore = false;
            boolean hdrGainmapPresent = true;
            long outputBytes = 0;

            if (mode != 3 && !hdr) {
              uri = createGalleryImage(base + ext, mime);
              dimensions = exportToGalleryFd(activeRenderer, uri, p, edits, format);
              directMediaStore = dimensions != null;
              if (directMediaStore) outputBytes = dimensions.optLong("output_bytes", 0L);
            }

            if (!directMediaStore) {
              cache = new File(getCacheDir(), base + ext);
              if (hdr) {
                hdrSdr = new File(cache.getAbsolutePath() + ".sdr.rgb8");
                hdrGain = new File(cache.getAbsolutePath() + ".gainmap.gray8");
                hdrExif = new File(cache.getAbsolutePath() + ".exif.bin");
              }
              dimensions =
                  new JSONObject(
                      activeRenderer.exportImage(p, edits, cache.getAbsolutePath(), format));
            }

            String backendAfter = activeRenderer.backend();
            String fallbackReason = activeRenderer.fallbackReason();
            String rendererCapabilities = activeRenderer.capabilities();

            if (hdr) {
              trace.put("gainmap_ratio_max", dimensions.optDouble("gainmap_ratio_max", 0));
              trace.put("gainmap_width", dimensions.optInt("gainmap_width", 0));
              trace.put("gainmap_height", dimensions.optInt("gainmap_height", 0));
              hdrSdr = new File(dimensions.getString("sdr_path"));
              hdrGain = new File(dimensions.getString("gainmap_path"));
              String exifPath = dimensions.optString("exif_path", "");
              hdrExif = exifPath.isEmpty() ? null : new File(exifPath);
              // Release the renderer session's full-res negative/GPU buffers before
              // decoding/allocating the Bitmap layers in the editor process.
              try {
                activeRenderer.closeImage();
              } catch (RuntimeException ex) {
                android.util.Log.w("SpektraLensAndroid", "Renderer close before HDR encode", ex);
              }
              openedSource = null;
              thumbSource = null;
              int outW = dimensions.getInt("width");
              int outH = dimensions.getInt("height");
              int gainW = dimensions.getInt("gainmap_width");
              int gainH = dimensions.getInt("gainmap_height");
              float ratioMax = (float) dimensions.getDouble("gainmap_ratio_max");
              if (mode == 3) {
                hdrUltra = new File(getCacheDir(), base + "-hdr.jpg");
                try {
                  hdrGainmapPresent =
                      UltraHdrWriter.write(
                          hdrSdr,
                          outW,
                          outH,
                          hdrGain,
                          gainW,
                          gainH,
                          hdrExif,
                          hdrUltra,
                          ratioMax,
                          options.jpegQuality);
                } catch (OutOfMemoryError oom) {
                  throw toHdrMemoryException(renderWidth, renderHeight, outW, outH, oom);
                }
                deleteTempFile(hdrSdr);
                hdrSdr = null;
                deleteTempFile(hdrGain);
                hdrGain = null;
                deleteTempFile(hdrExif);
                hdrExif = null;
                if (cache != null && cache.length() == 0) deleteTempFile(cache);
                cache = hdrUltra;
                outputBytes = cache.length();
              } else {
                trace.phase("gallery_ms", "写入相册");
                ui(() -> setStatus("正在编码并写入相册…", true));
                ContentValues v = new ContentValues();
                v.put(MediaStore.Images.Media.DISPLAY_NAME, base + ext);
                v.put(MediaStore.Images.Media.MIME_TYPE, mime);
                v.put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "Pictures/" + getString(R.string.app_name));
                v.put(MediaStore.Images.Media.IS_PENDING, 1);
                uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                if (uri == null) throw new IOException("无法创建相册条目");
                try {
                  long[] written = {0};
                  try (OutputStream rawOut = getContentResolver().openOutputStream(uri)) {
                    if (rawOut == null) throw new IOException("无法写入相册");
                    try (OutputStream out =
                        new BufferedOutputStream(
                            new FilterOutputStream(rawOut) {
                              @Override
                              public void write(byte[] b, int off, int len) throws IOException {
                                out.write(b, off, len);
                                written[0] += len;
                              }

                              @Override
                              public void write(int b) throws IOException {
                                out.write(b);
                                written[0]++;
                              }
                            },
                            262144)) {
                      hdrGainmapPresent =
                          UltraHdrWriter.write(
                              hdrSdr,
                              outW,
                              outH,
                              hdrGain,
                              gainW,
                              gainH,
                              hdrExif,
                              out,
                              getCacheDir(),
                              ratioMax,
                              options.jpegQuality);
                    }
                  }
                  outputBytes = written[0];
                } catch (OutOfMemoryError oom) {
                  try {
                    getContentResolver().delete(uri, null, null);
                  } catch (Exception ignoredCleanup) {
                  }
                  uri = null;
                  throw toHdrMemoryException(renderWidth, renderHeight, outW, outH, oom);
                } finally {
                  deleteTempFile(hdrSdr);
                  hdrSdr = null;
                  deleteTempFile(hdrGain);
                  hdrGain = null;
                  deleteTempFile(hdrExif);
                  hdrExif = null;
                  if (cache != null) deleteTempFile(cache);
                  cache = null;
                }
              }
              trace.put("gainmap_present", hdrGainmapPresent);
            } else if (!directMediaStore) {
              if (cache == null || !cache.isFile() || cache.length() == 0) {
                throw new IOException("导出没有生成有效文件");
              }
              outputBytes = cache.length();
            }

            trace.put("backend_after", backendAfter);
            trace.put("fallback_reason", fallbackReason);
            trace.put("native_timings", dimensions.optJSONObject("timings"));
            trace.put("output_width", dimensions.getInt("width"));
            trace.put("output_height", dimensions.getInt("height"));
            trace.put("output_bytes", outputBytes);
            float afterRender = mode == 3 ? 0.90f : 0.86f;
            ui(
                () -> {
                  if (sheet != null) sheet.setProgress(afterRender, 250);
                });

            if (mode != 3) {
              if (!hdr && !directMediaStore) {
                trace.phase("gallery_ms", "写入相册");
                ui(() -> setStatus("正在写入相册…", true));
                try (OutputStream out = getContentResolver().openOutputStream(uri);
                    InputStream in = new FileInputStream(cache)) {
                  if (out == null) throw new IOException("无法写入相册");
                  long total = Math.max(1, cache.length());
                  long[] last = {0};
                  copy(
                          in,
                          out,
                          copied -> {
                            if (copied - last[0] >= 262144 || copied >= total) {
                              last[0] = copied;
                              float fraction =
                                  0.86f + 0.10f * Math.min(1f, copied / (float) total);
                              ui(
                                  () -> {
                                    if (sheet != null) sheet.setProgress(fraction);
                                  });
                            }
                          });
                }
              }
              outputBytes = publishGalleryImage(uri, outputBytes);
              // Publication succeeded; never allow later bookkeeping failures to delete the photo.
              uri = null;
            } else {
              trace.phase("gallery_ms", "正在准备分享");
              ui(() -> setStatus("正在准备分享…", true));
              if (cache == null || !cache.isFile() || cache.length() == 0) {
                throw new IOException("导出没有生成有效文件");
              }
            }

            trace.phase("verification_record_ms", "校验并保存导出记录");
            ui(
                () -> {
                  if (sheet != null) sheet.setProgress(0.97f, 200);
                });
            JSONObject recipe = new JSONObject();
            String pkgVer = getPackageVersion();
            recipe.put("app_version", pkgVer.isEmpty() ? "0.6.0" : pkgVer);
            recipe.put("source_name", name);
            recipe.put("source_width", width);
            recipe.put("source_height", height);
            recipe.put("source_raw", raw);
            recipe.put(
                "raw_policy",
                raw
                    ? "LibRaw 0.22.2 compatible16; AHD; as-shot WB; linear ProPhoto RGB"
                    : "Android ImageDecoder to sRGB");
            recipe.put("params", new JSONObject(p));
            recipe.put("product_defaults", true);
            JSONObject recordedEdits = new JSONObject(edits);
            recordedEdits.remove("composite_second_path");
            recipe.put("edits", recordedEdits);
            recipe.put("width", dimensions.getInt("width"));
            recipe.put("height", dimensions.getInt("height"));
            recipe.put("color_space", "sRGB");
            recipe.put("bits_per_channel", mode == 1 || mode == 2 ? 16 : 8);
            if (options.isJpeg()) recipe.put("jpeg_quality", options.jpegQuality);
            if (hdr) {
              recipe.put("hdr", hdrGainmapPresent);
              recipe.put("gainmap_ratio_max", dimensions.optDouble("gainmap_ratio_max", 0));
            }
            recipe.put("backend", "native-vulkan");
            recipe.put("renderer_mode", backendAfter);
            recipe.put("fallback_reason", fallbackReason);
            recipe.put("native_timings", dimensions.optJSONObject("timings"));
            recipe.put("renderer_capabilities", new JSONObject(rendererCapabilities));
            recipe.put("export", base + ext);
            recipe.put("presentation_model", "scan-side borders and date");
            try {
              File records = new File(getFilesDir(), "exports");
              if (!records.exists() && !records.mkdirs()) throw new IOException("无法保存导出记录");
              byte[] record = recipe.toString(2).getBytes(StandardCharsets.UTF_8);
              LibraryRepository.writeFileAtomic(
                  new File(records, base + ".json"),
                  out -> {
                    out.write(record);
                    return true;
                  });
              LibraryRepository.writeFileAtomic(
                  new File(getFilesDir(), "last_export.json"),
                  out -> {
                    out.write(record);
                    return true;
                  });
              pruneExportRecords(records, 200);
            } catch (Exception recordError) {
              android.util.Log.w("SpektraLensAndroid", "Save export record failed", recordError);
            }
            completed = true;
            trace.finish(null);
            android.util.Log.i("SpektraLensAndroid", "Export complete: " + format);
            String label = dimensions.getInt("width") + " × " + dimensions.getInt("height");
            File sharedFile = cache;
            String fileSize = android.text.format.Formatter.formatShortFileSize(this, outputBytes);
            final boolean hdrSavedWithGainmap = !hdr || hdrGainmapPresent;
            // MediaStore already owns the photo; delete any staging cache file.
            if (mode != 3 && cache != null) deleteTempFile(cache);
            ui(
                () -> {
                  if (sheet != null) sheet.finishExport();
                  lock(false);
                  setStatus("已导出 · " + label, false);
                  setEditorExportLabel("导出照片");
                  if (mode == 3) {
                    Uri shared =
                        Uri.parse(
                            "content://" + getPackageName() + ".files/" + sharedFile.getName());
                    Intent share = new Intent(Intent.ACTION_SEND);
                    share.setType(mime);
                    share.putExtra(Intent.EXTRA_STREAM, shared);
                    share.setClipData(ClipData.newRawUri("照片", shared));
                    share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try {
                      startActivity(Intent.createChooser(share, "分享显影照片"));
                    } catch (ActivityNotFoundException noShareApp) {
                      showNotice("未找到可分享的应用", true);
                    }
                  } else {
                    String formatLabel =
                        hdr
                            ? (hdrSavedWithGainmap ? "HDR JPEG" : "JPEG")
                            : format.toUpperCase(Locale.US);
                    String extraNote =
                        mode == 2
                            ? "TIFF 为 16 位文件；部分相册不显示其缩略图，可从文件管理器打开。包含本次调色、片边与日期。"
                            : (!hdrSavedWithGainmap
                                ? "当前系统未写入 HDR 增益层，已按标准 sRGB JPEG 保存。包含本次调色、片边与日期。"
                                : "包含本次调色、片边与日期。导出配方已保存在本机编辑记录中。");
                    PlayAlerts.exportReceipt(
                        this,
                        true,
                        "已保存到相册",
                        "Pictures / " + getString(R.string.app_name),
                        new String[][] {
                          {"分辨率", label},
                          {"格式", formatLabel},
                          {"色彩空间", "sRGB"},
                          {"文件大小", fileSize}
                        },
                        extraNote,
                        "回到首页",
                        () -> showHome(true),
                        "再编辑一张",
                        () -> importPhoto(exportedSettings));
                  }
                });
          } catch (ExportMemoryException memoryError) {
            SpectralRenderer errRenderer = renderer;
            if (errRenderer != null) trace.put("backend_after", errRenderer.backend());
            trace.finish(memoryError);
            if (uri != null) {
              try {
                getContentResolver().delete(uri, null, null);
              } catch (Exception ignoredCleanup) {
              }
            }
            if (hdrUltra != null && hdrUltra != cache) deleteTempFile(hdrUltra);
            deleteTempFile(cache);
            ui(
                () -> {
                  if (sheet != null) sheet.failExport();
                  lock(false);
                  setStatus("原尺寸超出设备内存", false, true);
                  promptReducedExport(memoryError, options);
                });
          } catch (Throwable ex) {
            SpectralRenderer errRenderer = renderer;
            if (errRenderer != null) {
              trace.put("backend_after", errRenderer.backend());
              trace.put("fallback_reason", errRenderer.fallbackReason());
            }
            trace.finish(ex);
            if (uri != null) {
              try {
                getContentResolver().delete(uri, null, null);
              } catch (Exception ignoredCleanup) {
              }
            }
            if (hdrUltra != null && hdrUltra != cache) deleteTempFile(hdrUltra);
            deleteTempFile(cache);
            ui(
                () -> {
                  if (sheet != null) sheet.failExport();
                  lock(false);
                });
            report("导出未完成", ex);
          } finally {
            deleteTempFile(hdrSdr);
            deleteTempFile(hdrGain);
            deleteTempFile(hdrExif);
            if (!completed || hdr || generation != exportGeneration || destroyed) {
              activeRenderer.closeImage();
            } else {
              main.post(() -> {
                if (generation == exportGeneration && !destroyed)
                  main.postDelayed(releaseIdleExportSession, 20_000L);
              });
            }
            openedSource = null;
            thumbSource = null;
          }
        });
    return true;
  }

  private ExportMemoryException toHdrMemoryException(
      int renderWidth, int renderHeight, int plannedWidth, int plannedHeight, OutOfMemoryError oom) {
    android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
    ((android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(mi);
    long need = ExportOptions.estimateBytesHdr(renderWidth, renderHeight, plannedWidth, plannedHeight);
    ExportMemoryException ex =
        new ExportMemoryException(
            need,
            mi.availMem,
            ExportOptions.safeLongEdge(renderWidth, renderHeight, mi.availMem, need));
    ex.initCause(oom);
    return ex;
  }

  private static void pruneExportRecords(File recordsDir, int keepNewest) {
    File[] files = recordsDir.listFiles((dir, name) -> name.endsWith(".json"));
    if (files == null || files.length <= keepNewest) return;
    Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
    for (int i = keepNewest; i < files.length; i++) {
      files[i].delete();
    }
  }

  private static void deleteTempFile(File file) {
    if (file != null && file.exists() && !file.delete()) file.deleteOnExit();
  }

  private void promptReducedExport(ExportMemoryException memory, ExportOptions options) {
    if (destroyed) return;
    int[] target = ExportOptions.scaledSize(fullWidth, fullHeight, memory.safeEdge);
    long requiredMb = memory.requiredBytes / 1024 / 1024;
    long availableMb = memory.availableBytes / 1024 / 1024;
    if (memory.safeEdge <= 0
        || (target[0] >= fullWidth && target[1] >= fullHeight)) {
      PlayAlerts.noticeReport(
          this,
          true,
          "导出未完成",
          new String[][] {
            {"~" + requiredMb + " MB", "true"},
            {"当前约剩 " + availableMb + " MB", "false"}
          },
          "请关闭其他应用后重试，或换用较小的源照片。",
          null,
          null,
          null,
          "知道了");
      return;
    }
    PlayAlerts.memoryRecovery(
        this,
        "原尺寸超出设备内存",
        requiredMb,
        availableMb,
        target[0] + " × " + target[1],
        "确认继续导出为安全尺寸",
        "按较小尺寸导出",
        () -> {
          if (exportSheet != null)
            exportSheet.retryExport(options.mode == ExportOptions.SHARE_JPEG);
          boolean started =
              export(
                  new ExportOptions(
                      options.mode,
                      options.jpegQuality,
                      memory.safeEdge,
                      options.hdr,
                      options.hdrContainer));
          if (!started && exportSheet != null) exportSheet.failExport();
        });
  }

  private String getPackageVersion() {
    try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
    catch (Exception e) { return ""; }
  }

  private List<LightTablePage.SourcePhoto> lightTableSources() {
    ArrayList<LightTablePage.SourcePhoto> out = new ArrayList<>();
    for (Frame frame : library) {
      File thumbnail = new File(new File(getFilesDir(), "thumbnails"), frame.id + ".jpg");
      File developed = developedLook(frame);
      File original = new File(frame.path);
      String filmLabel = "";
      if (frame.edited && frame.params != null && !frame.params.isBlank()) {
        try {
          filmLabel = filmDisplayName(new JSONObject(frame.params).optString("film_stock"));
        } catch (Exception ignored) {
        }
      }
      out.add(
          new LightTablePage.SourcePhoto(
              frame.id,
              frame.name,
              frame.path,
              thumbnail,
              developed,
              original.isFile() ? original.length() : 0,
              frame.params,
              filmLabel));
    }
    return out;
  }

  private void about() {
    if (aboutPage != null) return;
    int sponsorQr = sponsorQrResource();
    AboutPage page =
        new AboutPage(
            this,
            getPackageVersion(),
            sponsorQr == 0 ? null : this::sponsor,
            this::closeAbout,
            () -> updates.check(),
            this::licenses,
            this::showDiagnostics);
    aboutPage = page;
    page.setUpdateAvailable(updates.hasAvailableUpdate());
    screens.addView(page, new FrameLayout.LayoutParams(-1, -1));
    applyPlayBottomInsets();
    page.setAlpha(0f);
    page.animate().alpha(1f).setDuration(160).start();
  }

  private void refreshUpdateNotice() {
    boolean available = updates.hasAvailableUpdate();
    if (settingsNavDot != null)
      settingsNavDot.setVisibility(available ? View.VISIBLE : View.GONE);
    if (settingsPage != null) settingsPage.setUpdateAvailable(available);
    if (aboutPage != null) aboutPage.setUpdateAvailable(available);
  }

  private void attachSettings() {
    if (homeTabHost == null) return;
    if (settingsPage == null) {
      SettingsPage page =
          new SettingsPage(
              this,
              getPackageVersion(),
              () -> selectHomeTab(HomeTab.HOME),
              this::about,
              () -> refreshEditorStrip(false),
              () -> updates.checkInBackground(),
              this::onDiskCacheCleared,
              bootStateIo,
              this::switchTheme,
              () -> !exporting && activeImport == null && !batchImportRunning,
              () -> {
                if (filmDiskCache != null) filmDiskCache.clear();
                if (edgeDiskCache != null) edgeDiskCache.clear();
                if (homeImages != null) homeImages.clearDiskCacheSync();
              });
      settingsPage = page;
      homeTabHost.addView(page, new FrameLayout.LayoutParams(-1, -1));
      applyPlayBottomInsets();
    }
    settingsPage.setUpdateAvailable(updates.hasAvailableUpdate());
    settingsPage.refreshCacheSize();
    settingsPage.setVisibility(View.VISIBLE);
  }

  private void onDiskCacheCleared() {
    if (destroyed) return;
    thumbPrint = "";
    syncThumbCache();
    edgePrint = "";
    edgeBasePrint = "";
    edgeHydratedPrint = "";
    Bitmaps.release(edgeBaseBitmap);
    edgeBaseBitmap = null;
    edgeThumbs.clear();
    edgeThumbPrints.clear();
    edgeFailed.clear();
    if (filmDiskCache != null) filmDiskCache.clear();
    if (edgeDiskCache != null) edgeDiskCache.clear();
    if (homeImages != null) {
      homeImages.clearMemoryCache();
    }
  }

  /** Live in-place Darkroom Black / Studio Silver switch without restarting SpectralRenderer. */
  private void switchTheme(boolean light) {
    if (destroyed || light == AppStyle.isLight()) return;
    AppStyle.saveTheme(this, light);
    syncStyleAliases();
    if (photo != null) photo.cancelPendingSingleTap();
    cancelPanelAnimation();
    finishToolAnimations();
    if (homeImportHostAnimator != null) {
      homeImportHostAnimator.cancel();
      homeImportHostAnimator = null;
    }
    if (frameActions != null && frameActions.isShowing()) frameActions.dismiss();
    frameActions = null;
    PlayAlerts.dismissAllFor(this);
    PickerDialogs.dismissAllFor(this);
    clearFavoriteMenu();
    closeCropPage();
    closeAbout();
    if (editorStrip != null) {
      editorStrip.close();
      editorStrip = null;
    }
    closeCropPage();
    if (editorExitDialog != null) {
      editorExitDialog.dismiss();
      editorExitDialog = null;
    }
    detachLightTable();
    settingsPage = null;
    controls.clear();
    historySignature = "";
    buildUI();
    AppStyle.applyWindowTheme(this);
    if (photo != null && source != null) {
      Bitmap beforeBmp = compared != null && !compared.isRecycled() ? compared : source;
      photo.images(beforeBmp, developed);
      updateComparison();
    }
    if (exportButton != null) {
      if (ready && developed != null) {
        setEditorExportLabel("导出照片");
        exportButton.setEnabled(true);
        exportButton.setOnClickListener(v -> exportOptions());
      } else if (ready) {
        setEditorExportLabel("导出照片");
        exportButton.setEnabled(false);
      }
    }
    updateStockLabels();
    updateHistoryButtons();
    refreshUpdateNotice();
    selectHomeTab(HomeTab.SETTINGS);
  }

  private void attachLightTable() {
    if (homeTabHost == null) return;
    detachLightTable();
    LightTablePage page =
        new LightTablePage(
            this,
            () -> selectHomeTab(HomeTab.HOME),
            lightTableSources(),
            this::setHomeNavSuppressed);
    lightTablePage = page;
    homeTabHost.addView(page, new FrameLayout.LayoutParams(-1, -1));
    applyPlayBottomInsets();
  }

  private void detachLightTable() {
    LightTablePage page = lightTablePage;
    if (page == null) return;
    lightTablePage = null;
    if (page.getParent() instanceof ViewGroup) ((ViewGroup) page.getParent()).removeView(page);
    page.release();
  }

  private void closeAbout() {
    closeSponsor();
    if (aboutPage == null) return;
    AboutPage page = aboutPage;
    aboutPage = null;
    page.animate()
        .alpha(0f)
        .setDuration(120)
        .withEndAction(() -> screens.removeView(page))
        .start();
  }

  private void sponsor() {
    if (sponsorPage != null) return;
    int resource = sponsorQrResource();
    if (resource == 0) return;
    SponsorPage page = new SponsorPage(this, resource, worker, this::closeSponsor);
    sponsorPage = page;
    screens.addView(page, new FrameLayout.LayoutParams(-1, -1));
    applyPlayBottomInsets();
    page.setAlpha(0f);
    page.animate().alpha(1f).setDuration(160).start();
  }

  private void closeSponsor() {
    SponsorPage page = sponsorPage;
    if (page == null) return;
    sponsorPage = null;
    page.animate()
        .alpha(0f)
        .setDuration(120)
        .withEndAction(
            () -> {
              screens.removeView(page);
              page.release();
            })
        .start();
  }

  @SuppressLint("DiscouragedApi") // Public source builds intentionally omit this private resource.
  private int sponsorQrResource() {
    return getResources().getIdentifier("sponsor_wechat_qr", "raw", getPackageName());
  }

  private void licenses() {
    try {
      String[] names = getAssets().list("licenses");
      PickerDialogs.licenses(
          this,
          aboutPage,
          names,
          name -> {
            try {
              return readAsset("licenses/" + name);
            } catch (IOException e) {
              showNotice(e.toString(), true);
              return null;
            }
          });
    } catch (IOException ex) {
      showNotice(ex.toString(), true);
    }
  }

  @Override
  protected void onStart() {
    super.onStart();
    if (updates != null && prefs.getBoolean("auto_check_updates", true))
      updates.checkInBackground();
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (updates != null) updates.resume();
    if (gallerySheet != null && gallerySheet.isShowing()) gallerySheet.refresh();
    if (batchImportRunning && homeImportProgress != null) homeImportProgress.setAnimating(true);
    if (lightTablePage != null) lightTablePage.onHostResume();
  }

  @Override
  protected void onPause() {
    releaseExportSession();
    if (photo != null) photo.cancelPendingSingleTap();
    finishPendingSliderTaps();
    updateEditorLayout();
    AppNotice.clear(getWindow());
    if (homeImportProgress != null) homeImportProgress.setAnimating(false);
    if (lightTablePage != null) lightTablePage.onHostPause();
    flushLibraryWrite();
    super.onPause();
  }

  @Override
  public void onLowMemory() {
    super.onLowMemory();
    releaseExportSession();
  }

  @Override
  public void onTrimMemory(int level) {
    super.onTrimMemory(level);
    releaseExportSession();
    clearImportedEditorPreview();
    if (level >= TRIM_MEMORY_RUNNING_LOW) {
      ++thumbGeneration;
      for (ImageView view : thumbTargets.values()) view.setImageDrawable(null);
      filmThumbs.clear();
      clearCompareCache();
      edgeBasePrint = "";
      Bitmaps.release(edgeBaseBitmap);
      edgeBaseBitmap = null;
      edgeThumbs.clear();
      edgeThumbPrints.clear();
      if (homeImages != null) homeImages.clearMemoryCache();
      if (editorStrip != null) editorStrip.trimMemory();
      if (lightTablePage != null) lightTablePage.trimMemory();
    }
  }

  @Override
  protected void onDestroy() {
    if (batchExport != null) {
      BatchExportSession session = batchExport;
      batchExport = null;
      session.queue.requestStop();
      session.sheet.forceDismissOnDestroy();
    }
    clearImportedEditorPreview();
    compared = null;
    clearCompareCache();
    setPreviewAnalysis(null);
    cancelGalleryLookahead();
    main.removeCallbacks(edgeRefreshRunnable);
    Bitmaps.release(edgeBaseBitmap);
    edgeBaseBitmap = null;
    edgeBasePrint = "";
    edgeThumbs.clear();
    edgeThumbPrints.clear();
    if (photo != null) photo.cancelPendingSingleTap();
    if (editorStrip != null) editorStrip.close();
    if (batchImportRunning) cancelBatchImport();
    setBatchImportKeepAwake(false);
    cancelPanelAnimation();
    finishToolAnimations();
    if (homeImportHostAnimator != null) {
      homeImportHostAnimator.cancel();
      homeImportHostAnimator = null;
    }
    if (frameActions != null) {
      frameActions.dismiss();
      frameActions = null;
    }
    PlayAlerts.dismissAllFor(this);
    PickerDialogs.dismissAllFor(this);
    if (gallerySheet != null) gallerySheet.dismiss();
    if (exportSheet != null) exportSheet.dismiss();
    if (editorExitDialog != null) {
      editorExitDialog.dismiss();
      editorExitDialog = null;
    }
    if (cropPage != null) {
      screens.removeView(cropPage);
      cropPage = null;
    }
    if (sponsorPage != null) {
      SponsorPage page = sponsorPage;
      sponsorPage = null;
      screens.removeView(page);
      page.release();
    }
    detachLightTable();
    if (settingsPage != null) {
      SettingsPage page = settingsPage;
      settingsPage = null;
      if (page.getParent() instanceof ViewGroup) ((ViewGroup) page.getParent()).removeView(page);
    }
    if (backCallback != null && Build.VERSION.SDK_INT >= 33) {
      getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
      backCallback = null;
    }
    if (updates != null) updates.close();
    flushLibraryWrite();
    destroyed = true;
    homeThumbJobs.clear();
    thumbnailDeliveries.close();
    ++thumbGeneration;
    for (ImageView view : thumbTargets.values()) view.setImageDrawable(null);
    filmThumbs.clear();
    thumbTargets.clear();
    filmScrollRef = null;
    filmGridRef = null;
    filmGridScrollRef = null;
    if (homeImages != null) homeImages.close();
    if (activeImport != null) {
      activeImport.cancel();
      activeImport = null;
    }
    importWorker.shutdownNow();
    revision++;
    ++engineBootGeneration;
    main.removeCallbacksAndMessages(null);
    SpectralRenderer current = renderer;
    if (current != null) current.close();
    engine = 0;
    worker.shutdown();
    thumbnailIo.shutdown();
    main.removeCallbacks(releaseIdleExportSession);
    bootStateIo.shutdownNow();
    libraryWriter.shutdown();
    super.onDestroy();
  }
}
