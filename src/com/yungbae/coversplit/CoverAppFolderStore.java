package com.yungbae.coversplit;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.ImageView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Persistent state, config, app index, folders, custom ordering, and icon cache for CoverSplit Apps.
 */
final class CoverAppFolderStore {
    static final String TAG = "CoverSplit:AppFolder: ";
    static final int COVER_DISPLAY_ID = 1;

    // Filter tabs
    static final int TAB_NAME = 0;
    static final int TAB_RECENT = 1;
    static final int TAB_FAV = 2;

    // View mode
    static final int VIEW_GRID = 0;
    static final int VIEW_LIST = 1;

    // Surface styles
    static final int SURFACE_OLED = 0;
    static final int SURFACE_OBSIDIAN = 1;
    static final int SURFACE_TRANSPARENT = 2;

    // Icon frame styles
    static final int FRAME_SQUIRCLE = 0;
    static final int FRAME_CIRCLE = 1;
    static final int FRAME_RAW = 2;

    // Label styles
    static final int LABEL_NORMAL = 0;
    static final int LABEL_BOLD = 1;
    static final int LABEL_UPPER = 2;

    // macOS Dock A-Z Name Bar side / orientation
    static final int DOCK_RIGHT = 0;  // Vertical right edge
    static final int DOCK_LEFT = 1;   // Vertical left edge
    static final int DOCK_TOP = 2;    // Horizontal top bar
    static final int DOCK_BOTTOM = 3; // Horizontal bottom bar
    static final int DOCK_OFF = 4;    // Hidden

    // Pure OLED Monochrome Palette
    static final int COL_BLACK = 0xFF000000;
    static final int COL_OBSIDIAN = 0xD4000000;
    static final int COL_CARD = 0xFF0A0A0A;
    static final int COL_ELEVATED = 0xFF161616;
    static final int COL_WHITE = 0xFFFFFFFF;
    static final int COL_TEXT_SEC = 0xA8FFFFFF;
    static final int COL_TEXT_MUTED = 0x6EFFFFFF;
    static final int COL_STROKE = 0x42FFFFFF;
    static final int COL_STROKE_SUBTLE = 0x26FFFFFF;
    static final int COL_DIVIDER = 0x20FFFFFF;

    // Settings.Secure keys
    private static final String KEY_VIEW_MODE = "coversplit_folder_view_mode";
    private static final String KEY_COLS = "coversplit_folder_cols";
    private static final String KEY_ICON_DP = "coversplit_folder_icon_dp";
    private static final String KEY_LIST_ICON_DP = "coversplit_folder_list_icon_dp";
    private static final String KEY_ROW_GAP_DP = "coversplit_folder_rowgap_dp";
    private static final String KEY_DEFAULT_TAB = "coversplit_folder_def_tab";
    private static final String KEY_PIN_FAVS = "coversplit_folder_pin_favs";
    private static final String KEY_SURFACE = "coversplit_folder_surface";
    private static final String KEY_ICON_FRAME = "coversplit_folder_frame";
    private static final String KEY_ICON_RADIUS_PCT = "coversplit_folder_radius_pct";
    private static final String KEY_ICON_ALPHA_PCT = "coversplit_folder_icon_alpha";
    private static final String KEY_MONO_ICONS = "coversplit_folder_mono";
    private static final String KEY_SHOW_LABELS = "coversplit_folder_labels";
    private static final String KEY_LABEL_SP = "coversplit_folder_label_sp";
    private static final String KEY_LABEL_STYLE = "coversplit_folder_label_style";
    private static final String KEY_LABEL_LINES = "coversplit_folder_label_lines";
    private static final String KEY_SHOW_DETAILS = "coversplit_folder_details";
    private static final String KEY_SHOW_BORDER = "coversplit_folder_border";
    private static final String KEY_LAST_TAB = "coversplit_folder_last_tab";
    private static final String KEY_DRAG_DROP_EDIT = "coversplit_folder_edit_drag";
    private static final String KEY_DOCK_SIDE = "coversplit_folder_dock_side";
    private static final String KEY_DOCK_SCALE_PCT = "coversplit_folder_dock_scale";
    private static final String KEY_DOCK_SIZE_SP = "coversplit_folder_dock_sp";
    private static final String KEY_FAVS = "coversplit_folder_favs";
    private static final String KEY_HIDDEN = "coversplit_folder_hidden";
    private static final String KEY_CUSTOM_ORDER = "coversplit_folder_order";
    private static final String KEY_FOLDERS = "coversplit_folder_folders_v1";

    static final class Config {
        int viewMode = VIEW_GRID;
        int columns = 4;
        int iconDp = 44;
        int listIconDp = 34;
        int rowGapDp = 12;
        int defaultTab = TAB_NAME;
        boolean pinFavsFirst = true;

        int surfaceStyle = SURFACE_OLED;
        int iconFrame = FRAME_SQUIRCLE;
        int iconRadiusPct = 28; // 10..50 (% of icon size)
        int iconAlphaPct = 100; // 60..100
        boolean monochromeIcons = false;

        boolean showLabels = true;
        int labelSp = 11; // 9..15
        int labelStyle = LABEL_NORMAL;
        int labelLines = 1; // 1..2

        boolean showDetails = true;
        boolean showBorder = false;
        boolean dragDropEdit = false;

        int dockSide = DOCK_RIGHT;
        int dockScalePct = 210; // 130..280 (% max magnification)
        int dockSizeSp = 11;    // 9..16
    }

    static final class AppItem {
        final String packageName;
        final String activityName;
        final String key;
        final String label;
        final String labelLower;
        final char firstLetter;
        final long firstInstallTime;
        volatile Drawable icon;

        AppItem(String pkg, String act, String label, long installTime) {
            this.packageName = pkg;
            this.activityName = act;
            this.key = pkg + "/" + act;
            this.label = label;
            this.labelLower = label.toLowerCase(Locale.ROOT);
            char ch = '#';
            if (!this.labelLower.isEmpty()) {
                char c0 = Character.toUpperCase(this.labelLower.charAt(0));
                if (c0 >= 'A' && c0 <= 'Z') ch = c0;
            }
            this.firstLetter = ch;
            this.firstInstallTime = installTime;
        }
    }

    static final class FolderItem {
        final String id;
        String name;
        final List<String> appKeys;

        FolderItem(String id, String name, List<String> appKeys) {
            this.id = id;
            this.name = name;
            this.appKeys = appKeys != null ? new ArrayList<>(appKeys) : new ArrayList<String>();
        }

        String token() {
            return "folder:" + id;
        }
    }

    interface StoreListener {
        void onStoreChanged();
    }

    static final Handler sMain = new Handler(Looper.getMainLooper());
    static final ExecutorService sBg = Executors.newSingleThreadExecutor();
    private static final ExecutorService sIconPool = Executors.newFixedThreadPool(2);
    static final ColorMatrixColorFilter sMonoFilter;

    private static final Set<StoreListener> sListeners =
            Collections.newSetFromMap(new WeakHashMap<StoreListener, Boolean>());
    private static final Map<String, Drawable> sIconCache =
            Collections.synchronizedMap(new HashMap<String, Drawable>());

    // Zero-IPC in-memory caches (eliminates 26+ synchronous Settings.Secure Binder calls on UI thread!)
    private static volatile Config sCachedConfig;
    private static volatile Integer sCachedLastTab;
    private static volatile List<String> sCachedFavs;
    private static volatile List<String> sCachedHidden;
    private static volatile List<String> sCachedCustomOrder;
    private static volatile List<FolderItem> sCachedFolders;

    // Live System Recent Apps state (synced from ActivityTaskManager.getRecentTasks + UsageStatsManager)
    private static volatile Map<String, Integer> sRecentRankMap = Collections.emptyMap();
    private static volatile Map<String, Long> sRecentLastUsedMap = Collections.emptyMap();
    private static volatile long sLastRecentsQueryMs = 0L;
    private static volatile boolean sRecentsLoading = false;

    private static volatile List<AppItem> sAllApps = Collections.emptyList();
    private static volatile boolean sAppsLoading = false;
    private static volatile boolean sPkgReceiverRegistered = false;
    private static volatile boolean sSettingsObserverRegistered = false;
    private static volatile long sLastLocalSaveMs = 0L;
    private static volatile Context sAppCtx;

    static {
        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(0f);
        float contrast = 1.15f;
        float offset = (-0.5f * contrast + 0.5f) * 255f;
        ColorMatrix contrastM = new ColorMatrix(new float[] {
                contrast, 0, 0, 0, offset,
                0, contrast, 0, 0, offset,
                0, 0, contrast, 0, offset,
                0, 0, 0, 1, 0
        });
        cm.postConcat(contrastM);
        sMonoFilter = new ColorMatrixColorFilter(cm);
    }

    private CoverAppFolderStore() {
    }

    static void addListener(StoreListener l) {
        if (l != null) sListeners.add(l);
    }

    static void notifyListeners() {
        sMain.post(new Runnable() {
            @Override
            public void run() {
                StoreListener[] arr = sListeners.toArray(new StoreListener[0]);
                for (StoreListener l : arr) {
                    if (l != null) l.onStoreChanged();
                }
            }
        });
    }

    static void initContext(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        sAppCtx = app;
        ensurePackageReceiver(app);
        ensureSettingsObserver(app);
        if (sAllApps.isEmpty()) {
            refreshAppIndexAsync(app);
        }
        refreshSystemRecentsAsync(app, false, null);
    }

    static int getSystemRecentRank(String pkg) {
        if (pkg == null) return Integer.MAX_VALUE;
        Integer r = sRecentRankMap.get(pkg);
        return r != null ? r.intValue() : Integer.MAX_VALUE;
    }

    static long getSystemLastUsedMs(String pkg) {
        if (pkg == null) return 0L;
        Long t = sRecentLastUsedMap.get(pkg);
        return t != null ? t.longValue() : 0L;
    }

    static void recordAppLaunched(String pkg) {
        if (TextUtils.isEmpty(pkg)) return;
        long now = System.currentTimeMillis();
        Map<String, Integer> oldRanks = sRecentRankMap;
        Map<String, Integer> newRanks = new HashMap<>(oldRanks.size() + 2);
        newRanks.put(pkg, Integer.valueOf(0));
        int nextRank = 1;
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(oldRanks.entrySet());
        Collections.sort(sorted, new Comparator<Map.Entry<String, Integer>>() {
            @Override public int compare(Map.Entry<String, Integer> a, Map.Entry<String, Integer> b) {
                return Integer.compare(a.getValue(), b.getValue());
            }
        });
        for (Map.Entry<String, Integer> e : sorted) {
            if (!pkg.equals(e.getKey())) {
                newRanks.put(e.getKey(), Integer.valueOf(nextRank++));
            }
        }
        sRecentRankMap = newRanks;

        Map<String, Long> newUsed = new HashMap<>(sRecentLastUsedMap);
        newUsed.put(pkg, Long.valueOf(now));
        sRecentLastUsedMap = newUsed;
    }

    /**
     * Queries Android / One UI's REAL system recent apps order asynchronously (zero UI-thread IPC):
     *  1. ActivityTaskManager.getService().getRecentTasks(60, RECENT_IGNORE_UNAVAILABLE, userId)
     *     (exact same order as the system Recents switcher)
     *  2. UsageStatsManager (7-day lastTimeUsed fallback for apps beyond the active task stack)
     */
    static void refreshSystemRecentsAsync(final Context ctx, boolean force, final Runnable onDoneOnMain) {
        final Context target = ctx != null ? ctx : sAppCtx;
        if (target == null) return;
        long now = System.currentTimeMillis();
        if (!force && (sRecentsLoading || (now - sLastRecentsQueryMs) < 1200L)) {
            if (onDoneOnMain != null) sMain.post(onDoneOnMain);
            return;
        }
        sRecentsLoading = true;
        sBg.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Map<String, Integer> rankMap = new HashMap<>();
                    Map<String, Long> usedMap = new HashMap<>();
                    int rank = 0;

                    // 1. Real System Recent Tasks (exact One UI / AOSP Recents order!)
                    try {
                        Class<?> atmClass = Class.forName("android.app.ActivityTaskManager");
                        Object service = XposedHelpers.callStaticMethod(atmClass, "getService");
                        if (service != null) {
                            Object slice = XposedHelpers.callMethod(
                                    service, "getRecentTasks", 60, 0x2, 0);
                            List<?> tasks = null;
                            if (slice instanceof List) {
                                tasks = (List<?>) slice;
                            } else if (slice != null) {
                                Object listObj = XposedHelpers.callMethod(slice, "getList");
                                if (listObj instanceof List) tasks = (List<?>) listObj;
                            }
                            if (tasks != null) {
                                for (Object ti : tasks) {
                                    if (ti == null) continue;
                                    String pkg = null;
                                    try {
                                        Object baseIntentObj = XposedHelpers.getObjectField(ti, "baseIntent");
                                        if (baseIntentObj instanceof Intent) {
                                            ComponentName cn = ((Intent) baseIntentObj).getComponent();
                                            if (cn != null) pkg = cn.getPackageName();
                                            if (pkg == null) pkg = ((Intent) baseIntentObj).getPackage();
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                    if (pkg == null) {
                                        try {
                                            Object topAct = XposedHelpers.getObjectField(ti, "topActivity");
                                            if (topAct instanceof ComponentName) {
                                                pkg = ((ComponentName) topAct).getPackageName();
                                            }
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                    if (TextUtils.isEmpty(pkg)
                                            || "com.android.systemui".equals(pkg)
                                            || "com.sec.android.app.launcher".equals(pkg)) {
                                        continue;
                                    }
                                    if (!rankMap.containsKey(pkg)) {
                                        rankMap.put(pkg, Integer.valueOf(rank++));
                                    }
                                    long lastActive = 0L;
                                    try {
                                        Object laObj = XposedHelpers.getObjectField(ti, "lastActiveTime");
                                        if (laObj instanceof Number) lastActive = ((Number) laObj).longValue();
                                    } catch (Throwable ignored) {
                                    }
                                    if (lastActive > 0L) {
                                        Long prev = usedMap.get(pkg);
                                        if (prev == null || lastActive > prev) {
                                            usedMap.put(pkg, Long.valueOf(lastActive));
                                        }
                                    }
                                }
                            }
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "getRecentTasks error: " + t);
                    }

                    // 2. Fallback/supplement: UsageStatsManager for real lastTimeUsed timestamps
                    try {
                        UsageStatsManager usm = (UsageStatsManager) target.getSystemService(Context.USAGE_STATS_SERVICE);
                        if (usm != null) {
                            long end = System.currentTimeMillis();
                            long start = end - 7L * 24L * 60L * 60L * 1000L;
                            List<UsageStats> stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, start, end);
                            if (stats != null) {
                                for (UsageStats us : stats) {
                                    if (us == null) continue;
                                    String pkg = us.getPackageName();
                                    long ltu = us.getLastTimeUsed();
                                    if (TextUtils.isEmpty(pkg) || ltu <= 0L) continue;
                                    Long prev = usedMap.get(pkg);
                                    if (prev == null || ltu > prev) {
                                        usedMap.put(pkg, Long.valueOf(ltu));
                                    }
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }

                    // Keep timestamps from previous launches if newer
                    for (Map.Entry<String, Long> prev : sRecentLastUsedMap.entrySet()) {
                        Long cur = usedMap.get(prev.getKey());
                        if (cur == null || prev.getValue() > cur) {
                            usedMap.put(prev.getKey(), prev.getValue());
                        }
                    }

                    if (!rankMap.isEmpty() || !usedMap.isEmpty()) {
                        sRecentRankMap = rankMap;
                        sRecentLastUsedMap = usedMap;
                    }
                    sLastRecentsQueryMs = System.currentTimeMillis();
                } finally {
                    sRecentsLoading = false;
                    if (onDoneOnMain != null) {
                        sMain.post(onDoneOnMain);
                    }
                }
            }
        });
    }

    static List<AppItem> getAllApps() {
        return sAllApps;
    }

    static boolean isLoading() {
        return sAppsLoading;
    }

    static Map<String, AppItem> getAppMap() {
        List<AppItem> list = sAllApps;
        Map<String, AppItem> map = new HashMap<>(list.size());
        for (AppItem it : list) map.put(it.key, it);
        return map;
    }

    private static void ensureSettingsObserver(final Context appCtx) {
        if (sSettingsObserverRegistered || appCtx == null) return;
        synchronized (CoverAppFolderStore.class) {
            if (sSettingsObserverRegistered) return;
            sSettingsObserverRegistered = true;
        }
        try {
            ContentResolver cr = appCtx.getContentResolver();
            if (cr == null) return;
            final Runnable debouncedReload = new Runnable() {
                @Override
                public void run() {
                    sCachedConfig = null;
                    sCachedLastTab = null;
                    notifyListeners();
                }
            };
            cr.registerContentObserver(Settings.Secure.CONTENT_URI, true, new ContentObserver(sMain) {
                @Override
                public void onChange(boolean selfChange, Uri uri) {
                    try {
                        if (uri == null) return;
                        String key = uri.getLastPathSegment();
                        if (key == null || !key.startsWith("coversplit_folder_")) return;
                        if (System.currentTimeMillis() - sLastLocalSaveMs < 250L) return;
                        sMain.removeCallbacks(debouncedReload);
                        sMain.postDelayed(debouncedReload, 100L);
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void ensurePackageReceiver(final Context appCtx) {
        if (sPkgReceiverRegistered || appCtx == null) return;
        synchronized (CoverAppFolderStore.class) {
            if (sPkgReceiverRegistered) return;
            sPkgReceiverRegistered = true;
        }
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_PACKAGE_ADDED);
            filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
            filter.addAction(Intent.ACTION_PACKAGE_REPLACED);
            filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
            filter.addDataScheme("package");
            appCtx.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    refreshAppIndexAsync(appCtx);
                }
            }, filter);
        } catch (Throwable ignored) {
        }
    }

    static void refreshAppIndexAsync(final Context ctx) {
        final Context target = ctx != null ? ctx : sAppCtx;
        if (sAppsLoading || target == null) return;
        sAppsLoading = true;
        sBg.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    PackageManager pm = target.getPackageManager();
                    Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
                    mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
                    List<ResolveInfo> infos = pm.queryIntentActivities(mainIntent, 0);

                    List<AppItem> list = new ArrayList<>();
                    Set<String> seen = new HashSet<>();
                    Map<String, Long> installTimeCache = new HashMap<>();

                    if (infos != null) {
                        for (ResolveInfo ri : infos) {
                            if (ri == null || ri.activityInfo == null) continue;
                            ActivityInfo ai = ri.activityInfo;
                            if (ai.packageName == null || ai.name == null) continue;
                            String key = ai.packageName + "/" + ai.name;
                            if (!seen.add(key)) continue;

                            CharSequence lbl = ri.loadLabel(pm);
                            String labelStr = (lbl != null && lbl.length() > 0)
                                    ? lbl.toString().trim()
                                    : ai.packageName;

                            long installTime = 0L;
                            Long cachedTime = installTimeCache.get(ai.packageName);
                            if (cachedTime != null) {
                                installTime = cachedTime;
                            } else {
                                try {
                                    PackageInfo pi = pm.getPackageInfo(ai.packageName, 0);
                                    if (pi != null) installTime = pi.firstInstallTime;
                                } catch (Throwable ignored) {
                                }
                                installTimeCache.put(ai.packageName, Long.valueOf(installTime));
                            }

                            AppItem item = new AppItem(ai.packageName, ai.name, labelStr, installTime);
                            Drawable cachedIcon = sIconCache.get(key);
                            if (cachedIcon != null) item.icon = cachedIcon;
                            list.add(item);
                        }
                    }

                    Collections.sort(list, new Comparator<AppItem>() {
                        @Override
                        public int compare(AppItem a, AppItem b) {
                            return a.labelLower.compareTo(b.labelLower);
                        }
                    });

                    sAllApps = list;
                    notifyListeners();
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "refreshAppIndexAsync error: " + t);
                } finally {
                    sAppsLoading = false;
                }
            }
        });
    }

    // =========================================================================
    // Config & Lists Persistence
    // =========================================================================

    static Config loadConfig(Context ctx) {
        Config cached = sCachedConfig;
        if (cached != null) return cloneConfig(cached);
        Config cfg = new Config();
        if (ctx == null) return cfg;
        try {
            ContentResolver cr = ctx.getContentResolver();
            cfg.viewMode = clamp(Settings.Secure.getInt(cr, KEY_VIEW_MODE, VIEW_GRID), 0, 1);
            cfg.columns = clamp(Settings.Secure.getInt(cr, KEY_COLS, 4), 2, 6);
            cfg.iconDp = clamp(Settings.Secure.getInt(cr, KEY_ICON_DP, 48), 30, 96);
            cfg.listIconDp = clamp(Settings.Secure.getInt(cr, KEY_LIST_ICON_DP, 38), 24, 84);
            cfg.rowGapDp = clamp(Settings.Secure.getInt(cr, KEY_ROW_GAP_DP, 12), 4, 24);
            cfg.defaultTab = clamp(Settings.Secure.getInt(cr, KEY_DEFAULT_TAB, TAB_NAME), 0, 2);
            cfg.pinFavsFirst = Settings.Secure.getInt(cr, KEY_PIN_FAVS, 1) != 0;

            cfg.surfaceStyle = clamp(Settings.Secure.getInt(cr, KEY_SURFACE, SURFACE_OLED), 0, 2);
            cfg.iconFrame = clamp(Settings.Secure.getInt(cr, KEY_ICON_FRAME, FRAME_SQUIRCLE), 0, 2);
            cfg.iconRadiusPct = clamp(Settings.Secure.getInt(cr, KEY_ICON_RADIUS_PCT, 28), 10, 50);
            cfg.iconAlphaPct = clamp(Settings.Secure.getInt(cr, KEY_ICON_ALPHA_PCT, 100), 55, 100);
            cfg.monochromeIcons = Settings.Secure.getInt(cr, KEY_MONO_ICONS, 0) != 0;

            cfg.showLabels = Settings.Secure.getInt(cr, KEY_SHOW_LABELS, 1) != 0;
            cfg.labelSp = clamp(Settings.Secure.getInt(cr, KEY_LABEL_SP, 11), 9, 15);
            cfg.labelStyle = clamp(Settings.Secure.getInt(cr, KEY_LABEL_STYLE, LABEL_NORMAL), 0, 2);
            cfg.labelLines = clamp(Settings.Secure.getInt(cr, KEY_LABEL_LINES, 1), 1, 2);

            cfg.showDetails = Settings.Secure.getInt(cr, KEY_SHOW_DETAILS, 1) != 0;
            cfg.showBorder = Settings.Secure.getInt(cr, KEY_SHOW_BORDER, 0) != 0;
            cfg.dragDropEdit = Settings.Secure.getInt(cr, KEY_DRAG_DROP_EDIT, 0) != 0;

            cfg.dockSide = clamp(Settings.Secure.getInt(cr, KEY_DOCK_SIDE, DOCK_RIGHT), 0, 4);
            cfg.dockScalePct = clamp(Settings.Secure.getInt(cr, KEY_DOCK_SCALE_PCT, 210), 130, 280);
            cfg.dockSizeSp = clamp(Settings.Secure.getInt(cr, KEY_DOCK_SIZE_SP, 11), 9, 16);
            sCachedConfig = cloneConfig(cfg);
        } catch (Throwable ignored) {
        }
        return cfg;
    }

    private static Config cloneConfig(Config src) {
        Config c = new Config();
        c.viewMode = src.viewMode;
        c.columns = src.columns;
        c.iconDp = src.iconDp;
        c.listIconDp = src.listIconDp;
        c.rowGapDp = src.rowGapDp;
        c.defaultTab = src.defaultTab;
        c.pinFavsFirst = src.pinFavsFirst;
        c.surfaceStyle = src.surfaceStyle;
        c.iconFrame = src.iconFrame;
        c.iconRadiusPct = src.iconRadiusPct;
        c.iconAlphaPct = src.iconAlphaPct;
        c.monochromeIcons = src.monochromeIcons;
        c.showLabels = src.showLabels;
        c.labelSp = src.labelSp;
        c.labelStyle = src.labelStyle;
        c.labelLines = src.labelLines;
        c.showDetails = src.showDetails;
        c.showBorder = src.showBorder;
        c.dragDropEdit = src.dragDropEdit;
        c.dockSide = src.dockSide;
        c.dockScalePct = src.dockScalePct;
        c.dockSizeSp = src.dockSizeSp;
        return c;
    }

    static void saveConfig(final Context ctx, final Config cfg) {
        if (ctx == null || cfg == null) return;
        final Config snap = cloneConfig(cfg);
        sLastLocalSaveMs = System.currentTimeMillis();
        sCachedConfig = snap;
        notifyListeners();
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        sBg.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    ContentResolver cr = app.getContentResolver();
                    Settings.Secure.putInt(cr, KEY_VIEW_MODE, clamp(snap.viewMode, 0, 1));
                    Settings.Secure.putInt(cr, KEY_COLS, clamp(snap.columns, 2, 6));
                    Settings.Secure.putInt(cr, KEY_ICON_DP, clamp(snap.iconDp, 30, 96));
                    Settings.Secure.putInt(cr, KEY_LIST_ICON_DP, clamp(snap.listIconDp, 24, 84));
                    Settings.Secure.putInt(cr, KEY_ROW_GAP_DP, clamp(snap.rowGapDp, 4, 24));
                    Settings.Secure.putInt(cr, KEY_DEFAULT_TAB, clamp(snap.defaultTab, 0, 2));
                    Settings.Secure.putInt(cr, KEY_PIN_FAVS, snap.pinFavsFirst ? 1 : 0);

                    Settings.Secure.putInt(cr, KEY_SURFACE, clamp(snap.surfaceStyle, 0, 2));
                    Settings.Secure.putInt(cr, KEY_ICON_FRAME, clamp(snap.iconFrame, 0, 2));
                    Settings.Secure.putInt(cr, KEY_ICON_RADIUS_PCT, clamp(snap.iconRadiusPct, 10, 50));
                    Settings.Secure.putInt(cr, KEY_ICON_ALPHA_PCT, clamp(snap.iconAlphaPct, 55, 100));
                    Settings.Secure.putInt(cr, KEY_MONO_ICONS, snap.monochromeIcons ? 1 : 0);

                    Settings.Secure.putInt(cr, KEY_SHOW_LABELS, snap.showLabels ? 1 : 0);
                    Settings.Secure.putInt(cr, KEY_LABEL_SP, clamp(snap.labelSp, 9, 15));
                    Settings.Secure.putInt(cr, KEY_LABEL_STYLE, clamp(snap.labelStyle, 0, 2));
                    Settings.Secure.putInt(cr, KEY_LABEL_LINES, clamp(snap.labelLines, 1, 2));

                    Settings.Secure.putInt(cr, KEY_SHOW_DETAILS, snap.showDetails ? 1 : 0);
                    Settings.Secure.putInt(cr, KEY_SHOW_BORDER, snap.showBorder ? 1 : 0);
                    Settings.Secure.putInt(cr, KEY_DRAG_DROP_EDIT, snap.dragDropEdit ? 1 : 0);

                    Settings.Secure.putInt(cr, KEY_DOCK_SIDE, clamp(snap.dockSide, 0, 4));
                    Settings.Secure.putInt(cr, KEY_DOCK_SCALE_PCT, clamp(snap.dockScalePct, 130, 280));
                    Settings.Secure.putInt(cr, KEY_DOCK_SIZE_SP, clamp(snap.dockSizeSp, 9, 16));
                    sLastLocalSaveMs = System.currentTimeMillis();
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "saveConfig error: " + t);
                }
            }
        });
    }

    static int loadLastTab(Context ctx, int fallbackTab) {
        Integer cached = sCachedLastTab;
        if (cached != null) return clamp(cached.intValue(), 0, 2);
        int def = clamp(fallbackTab, 0, 2);
        if (ctx == null) return def;
        try {
            int val = Settings.Secure.getInt(ctx.getContentResolver(), KEY_LAST_TAB, -1);
            if (val >= 0 && val <= 2) {
                sCachedLastTab = Integer.valueOf(val);
                return val;
            }
        } catch (Throwable ignored) {
        }
        sCachedLastTab = Integer.valueOf(def);
        return def;
    }

    static void saveLastTab(Context ctx, int tab) {
        final int clamped = clamp(tab, 0, 2);
        sCachedLastTab = Integer.valueOf(clamped);
        sLastLocalSaveMs = System.currentTimeMillis();
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        sBg.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    sLastLocalSaveMs = System.currentTimeMillis();
                    Settings.Secure.putInt(app.getContentResolver(), KEY_LAST_TAB, clamped);
                    sLastLocalSaveMs = System.currentTimeMillis();
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "saveLastTab error: " + t);
                }
            }
        });
    }

    static void saveViewMode(Context ctx, int viewMode) {
        final int clamped = clamp(viewMode, 0, 1);
        Config cfg = loadConfig(ctx);
        cfg.viewMode = clamped;
        sCachedConfig = cloneConfig(cfg);
        sLastLocalSaveMs = System.currentTimeMillis();
        notifyListeners();
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        sBg.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    sLastLocalSaveMs = System.currentTimeMillis();
                    Settings.Secure.putInt(app.getContentResolver(), KEY_VIEW_MODE, clamped);
                    sLastLocalSaveMs = System.currentTimeMillis();
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "saveViewMode error: " + t);
                }
            }
        });
    }

    static void saveDragDropEdit(Context ctx, boolean enabled) {
        Config cfg = loadConfig(ctx);
        cfg.dragDropEdit = enabled;
        sCachedConfig = cloneConfig(cfg);
        sLastLocalSaveMs = System.currentTimeMillis();
        notifyListeners();
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        final int v = enabled ? 1 : 0;
        sBg.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    sLastLocalSaveMs = System.currentTimeMillis();
                    Settings.Secure.putInt(app.getContentResolver(), KEY_DRAG_DROP_EDIT, v);
                    sLastLocalSaveMs = System.currentTimeMillis();
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "saveDragDropEdit error: " + t);
                }
            }
        });
    }

    static List<String> loadFavs(Context ctx) {
        if (sCachedFavs != null) return new ArrayList<>(sCachedFavs);
        List<String> loaded = loadKeyList(ctx, KEY_FAVS);
        sCachedFavs = new ArrayList<>(loaded);
        return loaded;
    }

    static void saveFavs(Context ctx, List<String> list) {
        sCachedFavs = list != null ? new ArrayList<>(list) : new ArrayList<String>();
        saveKeyList(ctx, KEY_FAVS, sCachedFavs);
    }

    static List<String> loadHidden(Context ctx) {
        if (sCachedHidden != null) return new ArrayList<>(sCachedHidden);
        List<String> loaded = loadKeyList(ctx, KEY_HIDDEN);
        sCachedHidden = new ArrayList<>(loaded);
        return loaded;
    }

    static void saveHidden(Context ctx, List<String> list) {
        sCachedHidden = list != null ? new ArrayList<>(list) : new ArrayList<String>();
        saveKeyList(ctx, KEY_HIDDEN, sCachedHidden);
    }

    static List<String> loadCustomOrder(Context ctx) {
        if (sCachedCustomOrder != null) return new ArrayList<>(sCachedCustomOrder);
        List<String> loaded = loadKeyList(ctx, KEY_CUSTOM_ORDER);
        sCachedCustomOrder = new ArrayList<>(loaded);
        return loaded;
    }

    static void saveCustomOrder(Context ctx, List<String> list) {
        sCachedCustomOrder = list != null ? new ArrayList<>(list) : new ArrayList<String>();
        saveKeyList(ctx, KEY_CUSTOM_ORDER, sCachedCustomOrder);
    }

    static boolean toggleFavourite(Context ctx, String appKey) {
        List<String> favs = loadFavs(ctx);
        boolean added;
        if (favs.contains(appKey)) {
            favs.remove(appKey);
            added = false;
        } else {
            favs.add(appKey);
            added = true;
        }
        saveFavs(ctx, favs);
        return added;
    }

    static void hideApp(Context ctx, String appKey) {
        List<String> hidden = loadHidden(ctx);
        if (!hidden.contains(appKey)) {
            hidden.add(appKey);
            saveHidden(ctx, hidden);
        }
    }

    private static List<String> loadKeyList(Context ctx, String key) {
        List<String> out = new ArrayList<>();
        if (ctx == null) return out;
        try {
            String raw = Settings.Secure.getString(ctx.getContentResolver(), key);
            if (!TextUtils.isEmpty(raw)) {
                for (String part : raw.split(",")) {
                    String s = part.trim();
                    if (!s.isEmpty() && !out.contains(s)) out.add(s);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void saveKeyList(final Context ctx, final String key, final List<String> list) {
        if (ctx == null) return;
        final String joined = (list == null || list.isEmpty()) ? "" : TextUtils.join(",", list);
        notifyListeners();
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        sBg.execute(new Runnable() {
            @Override public void run() {
                try {
                    Settings.Secure.putString(app.getContentResolver(), key, joined);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    // =========================================================================
    // Folders Persistence (id|escapedName|key1;key2;key3 separated by '\n')
    // =========================================================================

    static List<FolderItem> loadFolders(Context ctx) {
        if (sCachedFolders != null) {
            List<FolderItem> copy = new ArrayList<>(sCachedFolders.size());
            for (FolderItem f : sCachedFolders) copy.add(new FolderItem(f.id, f.name, f.appKeys));
            return copy;
        }
        List<FolderItem> out = new ArrayList<>();
        if (ctx == null) return out;
        try {
            String raw = Settings.Secure.getString(ctx.getContentResolver(), KEY_FOLDERS);
            if (!TextUtils.isEmpty(raw)) {
                for (String line : raw.split("\n")) {
                    if (TextUtils.isEmpty(line)) continue;
                    String[] parts = line.split("\\|", -1);
                    if (parts.length < 3) continue;
                    String id = parts[0].trim();
                    String name = parts[1].replace("%7C", "|").replace("%0A", "").trim();
                    if (id.isEmpty()) continue;
                    if (name.isEmpty()) name = "Folder";
                    List<String> apps = new ArrayList<>();
                    if (!parts[2].isEmpty()) {
                        for (String k : parts[2].split(";")) {
                            String tk = k.trim();
                            if (!tk.isEmpty() && !apps.contains(tk)) apps.add(tk);
                        }
                    }
                    out.add(new FolderItem(id, name, apps));
                }
            }
            List<FolderItem> cacheCopy = new ArrayList<>(out.size());
            for (FolderItem f : out) cacheCopy.add(new FolderItem(f.id, f.name, f.appKeys));
            sCachedFolders = cacheCopy;
        } catch (Throwable ignored) {
        }
        return out;
    }

    static void saveFolders(final Context ctx, final List<FolderItem> folders) {
        if (ctx == null) return;
        List<FolderItem> cacheCopy = new ArrayList<>();
        final StringBuilder sb = new StringBuilder();
        if (folders != null) {
            for (FolderItem f : folders) {
                if (f == null || TextUtils.isEmpty(f.id)) continue;
                cacheCopy.add(new FolderItem(f.id, f.name, f.appKeys));
                if (sb.length() > 0) sb.append('\n');
                String safeName = (f.name != null ? f.name : "Folder")
                        .replace("|", "%7C").replace("\n", " ").trim();
                if (safeName.isEmpty()) safeName = "Folder";
                sb.append(f.id).append('|').append(safeName).append('|');
                sb.append(TextUtils.join(";", f.appKeys));
            }
        }
        sCachedFolders = cacheCopy;
        notifyListeners();
        final String serialized = sb.toString();
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        sBg.execute(new Runnable() {
            @Override public void run() {
                try {
                    Settings.Secure.putString(app.getContentResolver(), KEY_FOLDERS, serialized);
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "saveFolders error: " + t);
                }
            }
        });
    }

    static FolderItem createFolder(Context ctx, String name, List<String> initialKeys) {
        List<FolderItem> folders = loadFolders(ctx);
        String id = "f" + Long.toHexString(System.currentTimeMillis());
        String cleanName = (name != null && !name.trim().isEmpty()) ? name.trim() : "Folder";
        FolderItem created = new FolderItem(id, cleanName, initialKeys);
        folders.add(created);
        saveFolders(ctx, folders);
        return created;
    }

    static void renameFolder(Context ctx, String folderId, String newName) {
        if (TextUtils.isEmpty(folderId) || TextUtils.isEmpty(newName)) return;
        List<FolderItem> folders = loadFolders(ctx);
        for (FolderItem f : folders) {
            if (folderId.equals(f.id)) {
                f.name = newName.trim();
                break;
            }
        }
        saveFolders(ctx, folders);
    }

    static void deleteFolder(Context ctx, String folderId) {
        if (TextUtils.isEmpty(folderId)) return;
        List<FolderItem> folders = loadFolders(ctx);
        for (int i = folders.size() - 1; i >= 0; i--) {
            if (folderId.equals(folders.get(i).id)) {
                folders.remove(i);
            }
        }
        saveFolders(ctx, folders);
    }

    static boolean addAppToFolder(Context ctx, String folderId, String appKey) {
        if (TextUtils.isEmpty(folderId) || TextUtils.isEmpty(appKey)) return false;
        List<FolderItem> folders = loadFolders(ctx);
        boolean changed = false;
        for (FolderItem f : folders) {
            if (folderId.equals(f.id)) {
                if (!f.appKeys.contains(appKey)) {
                    f.appKeys.add(appKey);
                    changed = true;
                }
                break;
            }
        }
        if (changed) saveFolders(ctx, folders);
        return changed;
    }

    static void removeAppFromFolder(Context ctx, String folderId, String appKey) {
        if (TextUtils.isEmpty(folderId) || TextUtils.isEmpty(appKey)) return;
        List<FolderItem> folders = loadFolders(ctx);
        for (FolderItem f : folders) {
            if (folderId.equals(f.id)) {
                f.appKeys.remove(appKey);
                break;
            }
        }
        saveFolders(ctx, folders);
    }

    // =========================================================================
    // Icons, Launches & Formatting Utilities
    // =========================================================================

    static void bindAppIconAsync(final Context ctx, final ImageView iv, final AppItem item, final int px) {
        if (iv == null || item == null) return;
        if (item.icon != null) {
            iv.setImageDrawable(item.icon);
            return;
        }
        iv.setTag(item.key);
        iv.setImageDrawable(null);
        sIconPool.execute(new Runnable() {
            @Override
            public void run() {
                Drawable d = sIconCache.get(item.key);
                if (d == null) {
                    try {
                        PackageManager pm = (sAppCtx != null ? sAppCtx : ctx).getPackageManager();
                        Drawable raw = pm.getActivityIcon(new ComponentName(item.packageName, item.activityName));
                        if (raw != null) {
                            // Crisp 72..144px bitmap (4x lower GPU texture upload cost than 256px!)
                            int sz = Math.max(72, Math.min(144, px));
                            Bitmap bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
                            Canvas c = new Canvas(bmp);
                            raw.setBounds(0, 0, sz, sz);
                            raw.draw(c);
                            d = new BitmapDrawable(ctx.getResources(), bmp);
                            sIconCache.put(item.key, d);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (d != null) {
                    item.icon = d;
                    final Drawable loaded = d;
                    sMain.post(new Runnable() {
                        @Override
                        public void run() {
                            if (item.key.equals(iv.getTag())) {
                                iv.setImageDrawable(loaded);
                            }
                        }
                    });
                }
            }
        });
    }

    static void launchAppOnCover(Context ctx, AppItem item) {
        if (ctx == null || item == null) return;
        recordAppLaunched(item.packageName);
        try {
            Intent launch = new Intent(Intent.ACTION_MAIN);
            launch.addCategory(Intent.CATEGORY_LAUNCHER);
            launch.setComponent(new ComponentName(item.packageName, item.activityName));
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);

            ActivityOptions opts = ActivityOptions.makeBasic();
            try {
                XposedHelpers.callMethod(opts, "setLaunchDisplayId", COVER_DISPLAY_ID);
            } catch (Throwable ignored) {
            }
            Bundle b = opts.toBundle();
            b.putInt("android.activity.launchDisplayId", COVER_DISPLAY_ID);
            ctx.startActivity(launch, b);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "launchAppOnCover(" + item.key + ") error: " + t);
        }
    }

    static void launchAppInfoOnCover(Context ctx, String pkg) {
        if (ctx == null || TextUtils.isEmpty(pkg)) return;
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.parse("package:" + pkg));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ActivityOptions opts = ActivityOptions.makeBasic();
            try {
                XposedHelpers.callMethod(opts, "setLaunchDisplayId", COVER_DISPLAY_ID);
            } catch (Throwable ignored) {
            }
            Bundle b = opts.toBundle();
            b.putInt("android.activity.launchDisplayId", COVER_DISPLAY_ID);
            ctx.startActivity(intent, b);
        } catch (Throwable ignored) {
        }
    }

    static String formatRecentAge(long usedMs) {
        if (usedMs <= 0L) return "";
        long diff = Math.max(0L, System.currentTimeMillis() - usedMs);
        long mins = diff / 60_000L;
        if (mins < 1L) return "just now";
        if (mins < 60L) return mins + "m ago";
        long hrs = mins / 60L;
        if (hrs < 24L) return hrs + "h ago";
        long days = hrs / 24L;
        if (days < 14L) return days + "d ago";
        try {
            return new SimpleDateFormat("MMM d", Locale.US).format(new Date(usedMs));
        } catch (Throwable ignored) {
            return (days / 7L) + "w ago";
        }
    }

    static String formatInstallAge(long installMs) {
        long diff = Math.max(0L, System.currentTimeMillis() - installMs);
        long mins = diff / 60_000L;
        if (mins < 60L) return Math.max(1L, mins) + "m ago";
        long hrs = mins / 60L;
        if (hrs < 24L) return hrs + "h ago";
        long days = hrs / 24L;
        if (days < 14L) return days + "d ago";
        try {
            return new SimpleDateFormat("MMM d", Locale.US).format(new Date(installMs));
        } catch (Throwable ignored) {
            return (days / 7L) + "w ago";
        }
    }

    static float getDensity(Context ctx) {
        try {
            if (ctx != null && ctx.getResources() != null && ctx.getResources().getDisplayMetrics() != null) {
                float d = ctx.getResources().getDisplayMetrics().density;
                if (d > 0f) return d;
            }
        } catch (Throwable ignored) {
        }
        return 2.0f;
    }

    static int dp(float d, float v) {
        return Math.max(1, Math.round(v * d));
    }

    static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    static void tick(View v) {
        try {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        } catch (Throwable ignored) {
        }
    }

    static GradientDrawable roundedBg(int color, float radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(radiusPx);
        gd.setColor(color);
        return gd;
    }

    static GradientDrawable roundedStrokeBg(int color, int strokeColor, float radiusPx, int strokePx) {
        GradientDrawable gd = roundedBg(color, radiusPx);
        gd.setStroke(strokePx, strokeColor);
        return gd;
    }
}
