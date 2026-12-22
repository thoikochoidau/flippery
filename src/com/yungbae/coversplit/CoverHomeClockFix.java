package com.yungbae.coversplit;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.SparseArray;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.DisplayCutout;
import android.view.Display;
import android.view.Gravity;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Fixes and customizes the Cover Screen (Display 1) Home widget and Always-On Display (AOD)
 * elements at custom wm size / wm density without ever touching wm size or wm density.
 *
 * Uses zero-drift base+delta tracking for translations so Samsung's own layout & AOD burn-in
 * shift passes never cause cumulative drift, and listens directly to Samsung's aod_show_state
 * and screen on/off events so AOD customizations apply immediately before DOZE_SUSPEND.
 */
public final class CoverHomeClockFix {
    private static final String TAG = "CoverSplit:HomeClock: ";
    private static final int COVER_DISPLAY_ID = 1;

    // Resource entry names in com.samsung.android.app.aodservice / SystemUI
    private static final String NAME_CLOCK_CONTAINER = "sub_launcher_clock_view_container";
    private static final String NAME_AOD_CLOCK_CONTAINER = "aod_clock_container";
    private static final String NAME_AOD_VIEW_CONTAINER = "aod_clock_view_container";
    private static final String NAME_DOZE_ROOT_MODULE = "common_doze_root_module";
    private static final String NAME_AOD_TIME_AREA = "common_time_area_hour_min";
    private static final String NAME_LOCK_ICON_CONTAINER = "lock_icon_container";
    private static final String NAME_TOP_NOTI_FRAME = "subui_icononly_container_frame";
    private static final String NAME_TOP_BATT_FRAME = "subui_battery_container_frame";
    private static final String NAME_CHARGING_ROOT = "charging_info_only_container";
    private static final String NAME_SHADOW_CONTAINER = "shadow_container";
    private static final String NAME_CONTENTS_CONTAINER = "contents_container";
    private static final String NAME_SHORTCUT_DIM = "shortcut_dim_layer";
    private static final String NAME_SHORTCUT_BG = "shortcut_background_container";
    private static final String NAME_SHORTCUT_ICON = "shortcut_icon";
    private static final String NAME_INFORMATIVE_DIM = "informative_dim_view";
    private static final String KEY_WIDGET_EDIT_LOCK = "coversplit_widget_edit_lock";
    private static volatile boolean sWidgetEditLocked = true;
    private static volatile boolean sWidgetEditLockLoaded = false;
    private static final String CN_DATE_TAG = "coversplit_home_cn_date";
    private static final String AOD_NOTIF_BAR_TAG = "coversplit_aod_notif_bar";
    private static final int AOD_NOTIF_MAX_APPS = 5;
    private static final PathInterpolator AOD_BADGE_POP_INTERP = new PathInterpolator(0.18f, 1.35f, 0.30f, 1f);
    private static final PathInterpolator AOD_BADGE_OUT_INTERP = new PathInterpolator(0.4f, 0f, 0.2f, 1f);

    private static final class AodNotifEntry {
        final String pkg;
        final Map<String, Long> arrivedKeyTimes = new LinkedHashMap<>();
        int count;
        long lastArrivedMs;
        int animSeq;
        int animType; // 0=none, 1=new-app pop-in, 2=count-bump pulse

        AodNotifEntry(String pkg) {
            this.pkg = pkg;
        }
    }

    private static final LinkedHashMap<String, AodNotifEntry> sLockedNotifs = new LinkedHashMap<>();
    private static final Map<String, Long> sPreLockKeyPostTimes = new LinkedHashMap<>();
    private static volatile boolean sDeviceLocked = false;
    private static volatile long sLockSessionStartMs = 0L;
    private static volatile int sAodNotifGen = 0;
    private static volatile int sAodAnimSeqCounter = 0;
    private static final Set<View> sTrackedClockContainers =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final WeakHashMap<View, Integer> sBarRenderedGen = new WeakHashMap<>();
    private static final WeakHashMap<View, Map<String, Integer>> sBarAnimatedSeq = new WeakHashMap<>();
    private static final WeakHashMap<View, Choreographer.FrameCallback> sActiveBadgeAnims = new WeakHashMap<>();
    private static final RectF sScratchClockRect = new RectF();
    private static final RectF sScratchNodeRect = new RectF();
    private static boolean sAodNotifRebuildQueued = false;
    private static final String[] CN_DIGITS = {
            "", "\u4E00", "\u4E8C", "\u4E09", "\u56DB", "\u4E94", "\u516D", "\u4E03", "\u516B", "\u4E5D"
    };

    // Z Flip5 stock Display 1 metrics (748x720 @ 340dpi)
    private static final int FLIP5_PHYS_W = 748;
    private static final int FLIP5_PHYS_H = 720;
    private static final float FLIP5_STOCK_DENSITY = 340f / 160f;

    // AOD color presets (index 0 = stock Samsung color)
    public static final int[] AOD_COLOR_VALUES = new int[] {
            0,          // 0: Default (stock)
            0xFFFFFFFF, // 1: Pure White
            0xFF6EA8FF, // 2: Sky Blue
            0xFF5EEAD4, // 3: Mint
            0xFFFBBF24, // 4: Amber
            0xFFFB7185, // 5: Rose
            0xFFC084FC  // 6: Violet
    };

    // Settings.Secure keys for Home and AOD customization
    static final String KEY_HOME_SCALE_PCT = "coversplit_home_scale_pct";
    static final String KEY_HOME_OFFSET_X = "coversplit_home_offset_x_dp";
    static final String KEY_HOME_OFFSET_Y = "coversplit_home_offset_y_dp";

    static final String KEY_LOCK_SHOW = "coversplit_lock_show";
    static final String KEY_LOCK_OFFSET_Y = "coversplit_lock_offset_y_dp";

    static final String KEY_AOD_SCALE_PCT = "coversplit_aod_scale_pct";
    static final String KEY_AOD_OFFSET_X = "coversplit_aod_offset_x_dp";
    static final String KEY_AOD_OFFSET_Y = "coversplit_aod_offset_y_dp";
    static final String KEY_AOD_OPACITY_PCT = "coversplit_aod_opacity_pct";
    static final String KEY_AOD_COLOR_IDX = "coversplit_aod_color_idx";

    static final String KEY_AOD_TIME_SCALE_PCT = "coversplit_aod_time_scale_pct";
    static final String KEY_AOD_TIME_OFFSET_X = "coversplit_aod_time_offset_x_dp";
    static final String KEY_AOD_TIME_OFFSET_Y = "coversplit_aod_time_offset_y_dp";

    static final String KEY_AOD_WIDGETS_SHOW = "coversplit_aod_widgets_show";
    static final String KEY_AOD_WIDGETS_SCALE_PCT = "coversplit_aod_widgets_scale_pct";
    static final String KEY_AOD_WIDGETS_OFFSET_X = "coversplit_aod_widgets_offset_x_dp";
    static final String KEY_AOD_WIDGETS_OFFSET_Y = "coversplit_aod_widgets_offset_y_dp";

    static final String KEY_AOD_TOP_SHOW = "coversplit_aod_top_show";
    static final String KEY_AOD_TOP_SCALE_PCT = "coversplit_aod_top_scale_pct";
    static final String KEY_AOD_TOP_OFFSET_Y = "coversplit_aod_top_offset_y_dp";

    // Samsung native Settings.System keys for AOD mode
    private static final String SYS_AOD_MODE = "aod_mode";
    private static final String SYS_AOD_TAP_TO_SHOW = "aod_tap_to_show_mode";
    private static final String SYS_AOD_SHOW_STATE = "aod_show_state";

    public static final class HomeAodConfig {
        // Cover Home widget (percent relative to auto-fit scale)
        public int homeScalePct = 100;
        public int homeOffsetXDp = 0;
        public int homeOffsetYDp = 0;

        // Top lock icon on Cover Home
        public boolean lockShow = true;
        public int lockOffsetYDp = 0;

        // AOD overall (percent relative to auto-fit scale)
        public int aodScalePct = 100;
        public int aodOffsetXDp = 0;
        public int aodOffsetYDp = 0;
        public int aodOpacityPct = 100;
        public int aodColorIdx = 0;

        // AOD clock time (common_time_area_hour_min)
        public int aodTimeScalePct = 100;
        public int aodTimeOffsetXDp = 0;
        public int aodTimeOffsetYDp = 0;

        // AOD complication widgets row (common_doze_root_module)
        public boolean aodWidgetsShow = true;
        public int aodWidgetsScalePct = 95;
        public int aodWidgetsOffsetXDp = 0;
        public int aodWidgetsOffsetYDp = 0;

        // AOD top indicators (noti icons & battery)
        public boolean aodTopShow = true;
        public int aodTopScalePct = 100;
        public int aodTopOffsetYDp = 0;
    }

    private static final Handler sHandler = new Handler(Looper.getMainLooper());
    private static final Set<View> sHookedRoots =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> sHookedContainers =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> sHookedManagedViews =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    // Zero-drift translation tracker: view -> [baseTx, baseTy, appliedDx, appliedDy]
    private static final WeakHashMap<View, float[]> sOffsetTracker = new WeakHashMap<>();
    // Track views explicitly hidden by user toggle so we never fight Samsung's own AOD/lock alpha fades
    private static final Set<View> sHiddenByUser =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    // Track containers whose alpha was dimmed by AOD opacity slider
    private static final Set<View> sDimmedByAod =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    // Track original TextView colors before AOD color tinting so wake restores stock colors cleanly
    private static final WeakHashMap<TextView, ColorStateList> sOrigTextColors = new WeakHashMap<>();
    // Smooth VSync-locked 60fps into/out-of-AOD transition (immune to animator_duration_scale).
    private static final WeakHashMap<View, Boolean> sLastDozeState = new WeakHashMap<>();
    private static final WeakHashMap<View, DozeTween> sDozeAnim = new WeakHashMap<>();
    private static final long DOZE_IN_NS = 500_000_000L;   // Bright -> Dim -> AOD smooth glide
    private static final long DOZE_OUT_NS = 380_000_000L;  // AOD -> Bright silky ease-out bloom
    private static final PathInterpolator DOZE_IN_INTERP = new PathInterpolator(0.32f, 0f, 0.14f, 1f);
    private static final PathInterpolator DOZE_OUT_INTERP = new PathInterpolator(0.14f, 1f, 0.28f, 1f);

    private static final class DozeTween implements Choreographer.FrameCallback {
        final WeakReference<View> viewRef;
        final boolean toDoze;
        final long durNs;
        final PathInterpolator interp;
        final float fromScale;
        final float fromDx;
        final float fromDy;
        final float fromAlpha;
        float toScale;
        float px;
        float py;
        float toDx;
        float toDy;
        float toAlpha;
        long startNs = 0L;
        boolean running = true;

        DozeTween(View v, boolean toDoze, long durNs, PathInterpolator interp,
                float fromScale, float toScale, float px, float py,
                float fromDx, float toDx, float fromDy, float toDy,
                float fromAlpha, float toAlpha) {
            this.viewRef = new WeakReference<>(v);
            this.toDoze = toDoze;
            this.durNs = durNs;
            this.interp = interp;
            this.fromScale = fromScale;
            this.toScale = toScale;
            this.px = px;
            this.py = py;
            this.fromDx = fromDx;
            this.toDx = toDx;
            this.fromDy = fromDy;
            this.toDy = toDy;
            this.fromAlpha = fromAlpha;
            this.toAlpha = toAlpha;
        }

        void updateTarget(float toScale, float px, float py, float toDx, float toDy, float toAlpha) {
            this.toScale = toScale;
            this.px = px;
            this.py = py;
            this.toDx = toDx;
            this.toDy = toDy;
            this.toAlpha = toAlpha;
        }

        void cancel() {
            running = false;
            try {
                Choreographer.getInstance().removeFrameCallback(this);
            } catch (Throwable ignored) {
            }
        }

        @Override
        public void doFrame(long frameTimeNanos) {
            if (!running) return;
            View v = viewRef.get();
            if (v == null || !v.isAttachedToWindow()) {
                running = false;
                if (v != null && sDozeAnim.get(v) == this) sDozeAnim.remove(v);
                return;
            }
            if (startNs == 0L) startNs = frameTimeNanos;
            float raw = durNs > 0L ? (frameTimeNanos - startNs) / (float) durNs : 1f;
            boolean done = raw >= 1f;
            float f = done ? 1f : interp.getInterpolation(Math.max(0f, Math.min(1f, raw)));

            float s = fromScale + (toScale - fromScale) * f;
            v.setPivotX(px);
            v.setPivotY(py);
            v.setScaleX(s);
            v.setScaleY(s);
            applyZeroDriftOffset(v,
                    fromDx + (toDx - fromDx) * f,
                    fromDy + (toDy - fromDy) * f);
            v.setAlpha(fromAlpha + (toAlpha - fromAlpha) * f);

            if (done) {
                running = false;
                if (sDozeAnim.get(v) == this) sDozeAnim.remove(v);
            } else {
                Choreographer.getInstance().postFrameCallback(this);
            }
        }
    }

    private static volatile HomeAodConfig sCachedConfig = new HomeAodConfig();
    private static volatile long sLastConfigLoadMs = 0L;
    private static volatile boolean sAodShowState = false;
    private static volatile int sCoverDisplayState = Display.STATE_ON;
    private static volatile int sCoverRotation = Surface.ROTATION_0;
    private static volatile boolean sInteractive = true;
    private static volatile int sCachedPhysW = FLIP5_PHYS_W;
    private static volatile int sCachedPhysH = FLIP5_PHYS_H;
    private static volatile boolean sPhysCached = false;
    private static final SparseArray<String> sResNameCache = new SparseArray<>();
    private static final WeakHashMap<View, Runnable> sDebouncedScans = new WeakHashMap<>();
    private static volatile boolean sObserversRegistered = false;
    private static volatile boolean sLoggedHomeApplied = false;
    private static volatile boolean sLoggedAodApplied = false;
    private static final Set<ClassLoader> sHookedAodClassLoaders =
            Collections.synchronizedSet(new HashSet<ClassLoader>());
    private static volatile Method sSemSetBlurInfoMethod;
    private static volatile boolean sSemSetBlurInfoLookedUp = false;
    private static volatile boolean sBouncerOpen = false;
    // When the cover passcode (bouncer) is showing, stop stripping blur entirely so Samsung's
    // native Gaussian blur of the wallpaper renders; pages go back to pure OLED black on close.
    private static volatile boolean sBouncerShowing = false;
    private static volatile boolean sReplayingBlur = false;
    private static final int BLUR_STEP_COUNT = 28;
    private static volatile Object[] sBouncerBlurSteps;
    private static volatile boolean sBouncerBlurStepsBuilt = false;
    private static final PathInterpolator BLUR_EASE = new PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f);
    private static boolean sBouncerBlurAnimRunning = false;
    private static long sBlurAnimStartNs = 0L;
    private static long sBlurAnimDurNs = 220_000_000L;
    private static float sBlurAnimFrom = 0f;
    private static float sBlurAnimTo = 0f;
    private static float sBouncerBlurProgress = 0f;
    private static int sLastAppliedBlurStep = -1;
    private static WeakReference<View> sActiveBlurTargetRef;
    private static final Set<View> sTrackedBouncerViews =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> sTrackedMainViews =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final WeakHashMap<View, Object> sSavedSubLauncherBlur = new WeakHashMap<>();

    // Cover Now Bar expanded Media Card full-screen scaling (v8.4)
    // Stock Flip 5 expanded media card is 354x339dp (708x678px) with 0dp radius = full screen on stock 352x339dp;
    // at 1040x1000@320dpi (1188x1142 buffer), scale sublauncher_nowbar_root_container up ONLY while expanded
    // so the media player fills the cover screen edge-to-edge while the collapsed pill stays compact!
    private static volatile boolean sNowBarMediaExpanded = false;
    private static volatile boolean sNowBarViProcessing = false;
    private static boolean sNowBarAnimRunning = false;
    private static long sNowBarAnimStartNs = 0L;
    private static long sNowBarAnimDurNs = 260_000_000L;
    private static float sNowBarAnimFrom = 0f;
    private static float sNowBarAnimTo = 0f;
    private static float sNowBarProgress = 0f;
    private static float sNowBarTargetScale = 1f;
    private static float sNowBarTargetTx = 0f;
    private static float sNowBarTargetTy = 0f;
    private static float sNowBarTargetPivotX = 0f;
    private static float sNowBarTargetPivotY = 0f;
    private static WeakReference<View> sNowBarRootContRef;
    private static WeakReference<View> sNowBarMediaCardRef;
    private static final Set<View> sHookedNowBarViews =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final PathInterpolator NOWBAR_EASE = new PathInterpolator(0.2f, 0f, 0f, 1f);
    private static final Choreographer.FrameCallback sNowBarFrameCb = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!sNowBarAnimRunning) return;
            if (sNowBarAnimStartNs == 0L) sNowBarAnimStartNs = frameTimeNanos;
            float rawT = (sNowBarAnimDurNs > 0L)
                    ? Math.max(0f, Math.min(1f, (frameTimeNanos - sNowBarAnimStartNs) / (float) sNowBarAnimDurNs))
                    : 1f;
            float eased = NOWBAR_EASE.getInterpolation(rawT);
            float p = sNowBarAnimFrom + (sNowBarAnimTo - sNowBarAnimFrom) * eased;
            sNowBarProgress = p;

            View rc = sNowBarRootContRef != null ? sNowBarRootContRef.get() : null;
            if (rc != null && rc.isAttachedToWindow()) {
                applyNowBarProgress(rc, p);
            }

            if (rawT < 1f) {
                Choreographer.getInstance().postFrameCallback(this);
            } else {
                sNowBarAnimRunning = false;
                sNowBarProgress = sNowBarAnimTo;
                if (rc != null && rc.isAttachedToWindow()) {
                    applyNowBarProgress(rc, sNowBarProgress);
                }
            }
        }
    };
    private static final Runnable sNowBarCollapseGuard = new Runnable() {
        @Override
        public void run() {
            View mc = sNowBarMediaCardRef != null ? sNowBarMediaCardRef.get() : null;
            View rc = sNowBarRootContRef != null ? sNowBarRootContRef.get() : null;
            if (rc == null && mc != null) rc = findNowBarRootContainer(mc);
            if (!sNowBarMediaExpanded || (mc != null && !isNowBarMediaCardLayoutExpanded(mc) && !sNowBarViProcessing)) {
                sNowBarMediaExpanded = false;
                sNowBarAnimRunning = false;
                Choreographer.getInstance().removeFrameCallback(sNowBarFrameCb);
                sNowBarProgress = 0f;
                if (rc != null) {
                    resetNowBarContainer(rc);
                }
                if (mc != null && !sNowBarViProcessing && !isNowBarMediaCardLayoutExpanded(mc)) {
                    sanitizeCollapsedNowBar(mc, rc);
                }
            }
        }
    };
    private static final Runnable sNowBarPostCollapseSanitize = new Runnable() {
        @Override
        public void run() {
            View mc = sNowBarMediaCardRef != null ? sNowBarMediaCardRef.get() : null;
            View rc = sNowBarRootContRef != null ? sNowBarRootContRef.get() : null;
            if (rc == null && mc != null) rc = findNowBarRootContainer(mc);
            if (!sNowBarMediaExpanded && mc != null && !isNowBarMediaCardLayoutExpanded(mc)) {
                sNowBarViProcessing = false;
                sNowBarAnimRunning = false;
                Choreographer.getInstance().removeFrameCallback(sNowBarFrameCb);
                sNowBarProgress = 0f;
                sanitizeCollapsedNowBar(mc, rc);
            }
        }
    };
    private static final Choreographer.FrameCallback sBlurFrameCb = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!sBouncerBlurAnimRunning) return;
            if (sBlurAnimStartNs == 0L) sBlurAnimStartNs = frameTimeNanos;
            float rawT = (sBlurAnimDurNs > 0L)
                    ? Math.max(0f, Math.min(1f, (frameTimeNanos - sBlurAnimStartNs) / (float) sBlurAnimDurNs))
                    : 1f;
            float eased = BLUR_EASE.getInterpolation(rawT);
            float p = sBlurAnimFrom + (sBlurAnimTo - sBlurAnimFrom) * eased;
            sBouncerBlurProgress = p;

            View target = sActiveBlurTargetRef != null ? sActiveBlurTargetRef.get() : null;
            Object[] steps = sBouncerBlurSteps;
            if (target != null && target.isAttachedToWindow() && steps != null) {
                int idx = Math.max(0, Math.min(BLUR_STEP_COUNT, Math.round(p * BLUR_STEP_COUNT)));
                if (idx != sLastAppliedBlurStep) {
                    sLastAppliedBlurStep = idx;
                    applySemBlurInfoRaw(target, steps[idx]);
                }
            }

            if (rawT < 1f) {
                Choreographer.getInstance().postFrameCallback(this);
            } else {
                sBouncerBlurAnimRunning = false;
                sBouncerBlurProgress = sBlurAnimTo;
                if (!sBouncerOpen && sBlurAnimTo <= 0.001f) {
                    forceClearAllBouncerBlurAndRestoreOled();
                }
            }
        }
    };
    private static final Runnable sBlurCloseWatchdog = new Runnable() {
        @Override
        public void run() {
            if (!sBouncerOpen && !isAnyBouncerActuallyShown()) {
                sBouncerBlurAnimRunning = false;
                Choreographer.getInstance().removeFrameCallback(sBlurFrameCb);
                forceClearAllBouncerBlurAndRestoreOled();
            }
        }
    };

    private CoverHomeClockFix() {
    }

    /**
     * Returns Samsung Cover AOD mode: 0 = Off, 1 = Tap to show, 2 = Always on.
     */
    public static int getAodMode(Context ctx) {
        if (ctx == null) return 2;
        try {
            ContentResolver cr = ctx.getContentResolver();
            int enabled = Settings.System.getInt(cr, SYS_AOD_MODE, 1);
            if (enabled == 0) return 0;
            int tap = Settings.System.getInt(cr, SYS_AOD_TAP_TO_SHOW, 0);
            return tap != 0 ? 1 : 2;
        } catch (Throwable ignored) {
            return 2;
        }
    }

    /**
     * Sets Samsung Cover AOD mode: 0 = Off, 1 = Tap to show, 2 = Always on.
     */
    public static void setAodMode(Context ctx, int mode) {
        if (ctx == null) return;
        try {
            ContentResolver cr = ctx.getContentResolver();
            if (mode == 0) {
                Settings.System.putInt(cr, SYS_AOD_MODE, 0);
            } else if (mode == 1) {
                Settings.System.putInt(cr, SYS_AOD_MODE, 1);
                Settings.System.putInt(cr, SYS_AOD_TAP_TO_SHOW, 1);
            } else {
                Settings.System.putInt(cr, SYS_AOD_MODE, 1);
                Settings.System.putInt(cr, SYS_AOD_TAP_TO_SHOW, 0);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "setAodMode error: " + t);
        }
    }

    public static HomeAodConfig loadConfig(Context ctx) {
        HomeAodConfig cfg = new HomeAodConfig();
        if (ctx == null) return cfg;
        try {
            ContentResolver cr = ctx.getContentResolver();
            cfg.homeScalePct = clamp(Settings.Secure.getInt(cr, KEY_HOME_SCALE_PCT, 100), 65, 130);
            cfg.homeOffsetXDp = clamp(Settings.Secure.getInt(cr, KEY_HOME_OFFSET_X, 0), -120, 120);
            cfg.homeOffsetYDp = clamp(Settings.Secure.getInt(cr, KEY_HOME_OFFSET_Y, 0), -120, 120);

            cfg.lockShow = Settings.Secure.getInt(cr, KEY_LOCK_SHOW, 1) != 0;
            cfg.lockOffsetYDp = clamp(Settings.Secure.getInt(cr, KEY_LOCK_OFFSET_Y, 0), -40, 80);

            cfg.aodScalePct = clamp(Settings.Secure.getInt(cr, KEY_AOD_SCALE_PCT, 100), 55, 140);
            cfg.aodOffsetXDp = clamp(Settings.Secure.getInt(cr, KEY_AOD_OFFSET_X, 0), -120, 120);
            cfg.aodOffsetYDp = clamp(Settings.Secure.getInt(cr, KEY_AOD_OFFSET_Y, 0), -140, 140);
            cfg.aodOpacityPct = clamp(Settings.Secure.getInt(cr, KEY_AOD_OPACITY_PCT, 100), 30, 100);
            cfg.aodColorIdx = clamp(Settings.Secure.getInt(cr, KEY_AOD_COLOR_IDX, 0), 0, AOD_COLOR_VALUES.length - 1);

            cfg.aodTimeScalePct = clamp(Settings.Secure.getInt(cr, KEY_AOD_TIME_SCALE_PCT, 100), 55, 150);
            cfg.aodTimeOffsetXDp = clamp(Settings.Secure.getInt(cr, KEY_AOD_TIME_OFFSET_X, 0), -100, 100);
            cfg.aodTimeOffsetYDp = clamp(Settings.Secure.getInt(cr, KEY_AOD_TIME_OFFSET_Y, 0), -120, 120);

            cfg.aodWidgetsShow = Settings.Secure.getInt(cr, KEY_AOD_WIDGETS_SHOW, 1) != 0;
            cfg.aodWidgetsScalePct = clamp(Settings.Secure.getInt(cr, KEY_AOD_WIDGETS_SCALE_PCT, 95), 50, 135);
            cfg.aodWidgetsOffsetXDp = clamp(Settings.Secure.getInt(cr, KEY_AOD_WIDGETS_OFFSET_X, 0), -100, 100);
            cfg.aodWidgetsOffsetYDp = clamp(Settings.Secure.getInt(cr, KEY_AOD_WIDGETS_OFFSET_Y, 0), -120, 120);

            cfg.aodTopShow = Settings.Secure.getInt(cr, KEY_AOD_TOP_SHOW, 1) != 0;
            cfg.aodTopScalePct = clamp(Settings.Secure.getInt(cr, KEY_AOD_TOP_SCALE_PCT, 100), 60, 150);
            cfg.aodTopOffsetYDp = clamp(Settings.Secure.getInt(cr, KEY_AOD_TOP_OFFSET_Y, 0), -20, 80);

            sAodShowState = Settings.System.getInt(cr, SYS_AOD_SHOW_STATE, 0) != 0;
            sWidgetEditLocked = Settings.Secure.getInt(cr, KEY_WIDGET_EDIT_LOCK, 1) != 0;
            sWidgetEditLockLoaded = true;
        } catch (Throwable ignored) {
        }
        sCachedConfig = cfg;
        sLastConfigLoadMs = System.currentTimeMillis();
        return cfg;
    }

    public static void saveConfig(Context ctx, HomeAodConfig cfg) {
        if (ctx == null || cfg == null) return;
        try {
            ContentResolver cr = ctx.getContentResolver();
            Settings.Secure.putInt(cr, KEY_HOME_SCALE_PCT, clamp(cfg.homeScalePct, 65, 130));
            Settings.Secure.putInt(cr, KEY_HOME_OFFSET_X, clamp(cfg.homeOffsetXDp, -120, 120));
            Settings.Secure.putInt(cr, KEY_HOME_OFFSET_Y, clamp(cfg.homeOffsetYDp, -120, 120));

            Settings.Secure.putInt(cr, KEY_LOCK_SHOW, cfg.lockShow ? 1 : 0);
            Settings.Secure.putInt(cr, KEY_LOCK_OFFSET_Y, clamp(cfg.lockOffsetYDp, -40, 80));

            Settings.Secure.putInt(cr, KEY_AOD_SCALE_PCT, clamp(cfg.aodScalePct, 55, 140));
            Settings.Secure.putInt(cr, KEY_AOD_OFFSET_X, clamp(cfg.aodOffsetXDp, -120, 120));
            Settings.Secure.putInt(cr, KEY_AOD_OFFSET_Y, clamp(cfg.aodOffsetYDp, -140, 140));
            Settings.Secure.putInt(cr, KEY_AOD_OPACITY_PCT, clamp(cfg.aodOpacityPct, 30, 100));
            Settings.Secure.putInt(cr, KEY_AOD_COLOR_IDX, clamp(cfg.aodColorIdx, 0, AOD_COLOR_VALUES.length - 1));

            Settings.Secure.putInt(cr, KEY_AOD_TIME_SCALE_PCT, clamp(cfg.aodTimeScalePct, 55, 150));
            Settings.Secure.putInt(cr, KEY_AOD_TIME_OFFSET_X, clamp(cfg.aodTimeOffsetXDp, -100, 100));
            Settings.Secure.putInt(cr, KEY_AOD_TIME_OFFSET_Y, clamp(cfg.aodTimeOffsetYDp, -120, 120));

            Settings.Secure.putInt(cr, KEY_AOD_WIDGETS_SHOW, cfg.aodWidgetsShow ? 1 : 0);
            Settings.Secure.putInt(cr, KEY_AOD_WIDGETS_SCALE_PCT, clamp(cfg.aodWidgetsScalePct, 50, 135));
            Settings.Secure.putInt(cr, KEY_AOD_WIDGETS_OFFSET_X, clamp(cfg.aodWidgetsOffsetXDp, -100, 100));
            Settings.Secure.putInt(cr, KEY_AOD_WIDGETS_OFFSET_Y, clamp(cfg.aodWidgetsOffsetYDp, -120, 120));

            Settings.Secure.putInt(cr, KEY_AOD_TOP_SHOW, cfg.aodTopShow ? 1 : 0);
            Settings.Secure.putInt(cr, KEY_AOD_TOP_SCALE_PCT, clamp(cfg.aodTopScalePct, 60, 150));
            Settings.Secure.putInt(cr, KEY_AOD_TOP_OFFSET_Y, clamp(cfg.aodTopOffsetYDp, -20, 80));
        } catch (Throwable t) {
            XposedBridge.log(TAG + "saveConfig error: " + t);
        }
        sCachedConfig = cfg;
        sLastConfigLoadMs = System.currentTimeMillis();
        reapplyAll(ctx);
    }

    public static void resetHomeConfig(Context ctx) {
        HomeAodConfig cfg = loadConfig(ctx);
        cfg.homeScalePct = 100;
        cfg.homeOffsetXDp = 0;
        cfg.homeOffsetYDp = 0;
        cfg.lockShow = true;
        cfg.lockOffsetYDp = 0;
        saveConfig(ctx, cfg);
    }

    public static void resetAodConfig(Context ctx) {
        HomeAodConfig cfg = loadConfig(ctx);
        cfg.aodScalePct = 100;
        cfg.aodOffsetXDp = 0;
        cfg.aodOffsetYDp = 0;
        cfg.aodOpacityPct = 100;
        cfg.aodColorIdx = 0;
        cfg.aodTimeScalePct = 100;
        cfg.aodTimeOffsetXDp = 0;
        cfg.aodTimeOffsetYDp = 0;
        cfg.aodWidgetsShow = true;
        cfg.aodWidgetsScalePct = 95;
        cfg.aodWidgetsOffsetXDp = 0;
        cfg.aodWidgetsOffsetYDp = 0;
        cfg.aodTopShow = true;
        cfg.aodTopScalePct = 100;
        cfg.aodTopOffsetYDp = 0;
        saveConfig(ctx, cfg);
    }

    private static HomeAodConfig getConfig(View v) {
        if ((sLastConfigLoadMs == 0L || (System.currentTimeMillis() - sLastConfigLoadMs) > 1500L)
                && v != null && v.getContext() != null) {
            return loadConfig(v.getContext());
        }
        return sCachedConfig;
    }

    public static void reapplyAll(final Context ctx) {
        if (ctx != null) {
            loadConfig(ctx);
        }
        sHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    View[] roots = sHookedRoots.toArray(new View[0]);
                    for (View r : roots) {
                        if (r != null && r.isAttachedToWindow()) {
                            scanAndApply(r);
                            r.invalidate();
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static void scheduleAodStatePulse(final Context ctx) {
        reapplyAll(ctx);
        sHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                reapplyAll(ctx);
            }
        }, 80L);
        sHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                reapplyAll(ctx);
            }
        }, 240L);
        sHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                reapplyAll(ctx);
                refreshAllAodNotifBars();
            }
        }, 520L);
        sHandler.post(new Runnable() {
            @Override
            public void run() {
                refreshAllAodNotifBars();
            }
        });
    }

    private static void ensureAodObservers(Context ctx) {
        if (sObserversRegistered || ctx == null) return;
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        synchronized (CoverHomeClockFix.class) {
            if (sObserversRegistered) return;
            sObserversRegistered = true;
        }
        try {
            final ContentResolver cr = appCtx.getContentResolver();
            sAodShowState = Settings.System.getInt(cr, SYS_AOD_SHOW_STATE, 0) != 0;
            Uri aodUri = Settings.System.getUriFor(SYS_AOD_SHOW_STATE);
            if (aodUri != null) {
                cr.registerContentObserver(aodUri, false, new ContentObserver(sHandler) {
                    @Override
                    public void onChange(boolean selfChange) {
                        try {
                            sAodShowState = Settings.System.getInt(cr, SYS_AOD_SHOW_STATE, 0) != 0;
                        } catch (Throwable ignored) {
                        }
                        scheduleAodStatePulse(appCtx);
                    }
                });
            }
            // Live cross-process reload when KaboomActivity / ADB writes coversplit_home_* / coversplit_aod_* / coversplit_widget_edit_lock
            final Runnable liveCfgReload = new Runnable() {
                @Override
                public void run() {
                    reapplyAll(appCtx);
                }
            };
            cr.registerContentObserver(Settings.Secure.CONTENT_URI, true, new ContentObserver(sHandler) {
                @Override
                public void onChange(boolean selfChange, Uri uri) {
                    try {
                        if (uri == null) return;
                        String key = uri.getLastPathSegment();
                        if (key == null) return;
                        if (key.startsWith("coversplit_home_")
                                || key.startsWith("coversplit_aod_")
                                || KEY_WIDGET_EDIT_LOCK.equals(key)) {
                            sHandler.removeCallbacks(liveCfgReload);
                            sHandler.postDelayed(liveCfgReload, 90L);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "aod_show_state observer failed: " + t);
        }

        try {
            final DisplayManager dm = (DisplayManager) appCtx.getSystemService(Context.DISPLAY_SERVICE);
            if (dm != null) {
                Display d = dm.getDisplay(COVER_DISPLAY_ID);
                if (d != null) {
                    sCoverDisplayState = d.getState();
                    sCoverRotation = d.getRotation();
                    try {
                        Display.Mode m = d.getMode();
                        if (m != null && m.getPhysicalWidth() > 0 && m.getPhysicalHeight() > 0) {
                            sCachedPhysW = m.getPhysicalWidth();
                            sCachedPhysH = m.getPhysicalHeight();
                            sPhysCached = true;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                dm.registerDisplayListener(new DisplayManager.DisplayListener() {
                    @Override public void onDisplayAdded(int displayId) {}
                    @Override public void onDisplayRemoved(int displayId) {}
                    @Override
                    public void onDisplayChanged(int displayId) {
                        if (displayId == COVER_DISPLAY_ID) {
                            try {
                                Display d2 = dm.getDisplay(COVER_DISPLAY_ID);
                                if (d2 != null) {
                                    int st = d2.getState();
                                    int rot = d2.getRotation();
                                    if (st != sCoverDisplayState || rot != sCoverRotation) {
                                        sCoverDisplayState = st;
                                        sCoverRotation = rot;
                                        scheduleAodStatePulse(appCtx);
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }, sHandler);
            }
            PowerManager pm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                sInteractive = pm.isInteractive();
            }
            if (CoverNotificationShade.isLockedNow(appCtx)) {
                onDeviceLocked(appCtx);
            }
        } catch (Throwable ignored) {
        }

        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            appCtx.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    String act = intent != null ? intent.getAction() : null;
                    if (Intent.ACTION_SCREEN_OFF.equals(act)) {
                        sInteractive = false;
                        sHandler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (CoverNotificationShade.isLockedNow(appCtx) || !sInteractive) {
                                    onDeviceLocked(appCtx);
                                }
                            }
                        }, 240L);
                    } else if (Intent.ACTION_USER_PRESENT.equals(act)) {
                        sInteractive = true;
                        sAodShowState = false;
                        onDeviceUnlocked();
                    } else if (Intent.ACTION_SCREEN_ON.equals(act)) {
                        sInteractive = true;
                        sAodShowState = false;
                        if (!CoverNotificationShade.isLockedNow(appCtx)) {
                            onDeviceUnlocked();
                        } else {
                            refreshAllAodNotifBars();
                        }
                    }
                    scheduleAodStatePulse(appCtx);
                }
            }, filter);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "screen receiver failed: " + t);
        }
    }

    public static void installHooks(final ClassLoader cl) {
        // 1. SubHomeActivity hosts both the cover home and the cover AOD.
        // 2. AOD, charging, SubLauncher and bouncer windows arrive separately.
        CoverHomeEvents.add(new CoverHomeEvents.Listener() {
            private void fix(Activity a) {
                ensureAodObservers(a);
                scheduleActivityFix(a);
            }

            @Override void onCreate(Activity a) { fix(a); }
            @Override void onResume(Activity a) { fix(a); }
            @Override void onPause(Activity a) { fix(a); }
            @Override void onNewIntent(Activity a) { fix(a); }
            @Override void onConfigurationChanged(Activity a) { fix(a); }

            @Override
            void onWindowAdded(View root, WindowManager.LayoutParams lp, String title, Display d) {
                if (d == null || d.getDisplayId() != COVER_DISPLAY_ID || isIgnoredDisplay1Window(title)) return;
                ensureAodObservers(root.getContext());
                scheduleRootFix(root);
            }
        });

        // 3. Strip Gaussian blur on SubLauncher / Cover Screen page transitions for pure OLED black,
        //    while preserving full Gaussian blur on the Cover passcode (bouncer) lock screen!
        try {
            XposedBridge.hookAllMethods(View.class, "semSetBlurInfo", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (sReplayingBlur) return;
                        // Passcode screen is up: let every native blur request through untouched.
                        if (sBouncerShowing) return;
                        if (param.args == null || param.args.length < 1) return;
                        if (!(param.thisObject instanceof View)) return;
                        View v = (View) param.thisObject;
                        if (!isInsideSubLauncher(v)) return;
                        Object blurInfo = param.args[0];
                        if (blurInfo != null) {
                            synchronized (sSavedSubLauncherBlur) {
                                sSavedSubLauncherBlur.put(v, blurInfo);
                            }
                        }
                        if (blurInfo == null) return;
                        // Standalone CoverBouncer presentation drives its own native 60fps blur;
                        // embedded SubLauncher backdrop blur is owned by our single-layer VSync 60fps animator
                        // (so page transitions stay pure OLED black and blur never stacks or gets stuck).
                        if (!isBouncerBlurTarget(v)) {
                            param.args[0] = null;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.log(TAG + "Hooked View.semSetBlurInfo -> OLED black pages + Gaussian blur on passcode screen");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking View.semSetBlurInfo: " + t);
        }
    }

    private static boolean isIgnoredDisplay1Window(String title) {
        if (title == null || title.isEmpty()) return false; // Allow untitled Presentation/Dialog bouncer windows!
        return title.contains("CoverHomeNavigator")
                || title.contains("CoverWatchClock")
                || title.contains("CoverImeHideButton")
                || title.contains("CoverForceRotate")
                || title.contains("CoverSpotlight")
                || title.contains("CoverAppFolderCustomizer")
                || title.contains("CoverControlCenterCustomizer")
                || title.contains("CoverNotifShade")
                || title.contains("CoverNotificationShade")
                || title.contains("CoverFolder")
                || title.contains("CoverAppContextMenu")
                || title.contains("CoverAddToFolderDialog")
                || title.contains("CoverTouchLock")
                || title.contains("SubScreenQuickPanel")
                || title.contains("NavigationBar")
                || title.contains("SecondaryHomeHandle")
                || title.contains("BackPanelController")
                || title.contains("DisplayBackGestureHandler")
                || title.contains("InputMethod")
                || title.contains("RecentsTransitionOverlay");
    }

    private static void ensureAodPluginHooks(ClassLoader aodCl) {
        if (aodCl == null || !sHookedAodClassLoaders.add(aodCl)) return;
        CoverOledBouncer.installAodHooks(aodCl);
        if (CoverBouncerUnlock.ENABLED) CoverBouncerUnlock.installAodHooks(aodCl);
        CoverAppFolderWidget.installAodAutoWidgetHooks(aodCl);
        try {
            // 1. Direct hooks on ComplicationWidgetHostViewContainer to eliminate grey blur/dim cards
            //    around widgets on the main Cover Home screen immediately upon creation/refresh.
            Class<?> compHostCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.facewidget.complication.ComplicationWidgetHostViewContainer", aodCl);
            if (compHostCls != null) {
                XC_MethodHook stripAfter = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            stripComplicationWidgetGrey((View) param.thisObject);
                        }
                    }
                };
                String[] compMethods = new String[] {
                        "addBgViews", "addDimBackground", "addPreviewBG", "addPreviewBackground",
                        "refreshBlur", "controlBlur", "changeBlurBgByDarkAmount",
                        "updateBlurStateByAOD", "updateDimViewVisibility", "changeDimViewAlpha",
                        "setBlurView", "setEnableBlur", "showPreviewBGWithAnimation",
                        "setPreviewBGVisible", "onAttachedToWindow"
                };
                for (String m : compMethods) {
                    try {
                        XposedBridge.hookAllMethods(compHostCls, m, stripAfter);
                    } catch (Throwable ignored) {
                    }
                }
                XposedBridge.log(TAG + "Hooked ComplicationWidgetHostViewContainer -> transparent main home widgets");
            }

            // 2. Hook ComplicationWidgetBackgroundDecorator so blur/dim decoration never paints grey boxes
            Class<?> bgDecCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.facewidget.complication.ComplicationWidgetBackgroundDecorator", aodCl);
            if (bgDecCls != null) {
                XC_MethodHook decAfter = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object res = param.getResult();
                        if (res instanceof View) {
                            stripComplicationWidgetGrey((View) res);
                        }
                        if (param.args != null && param.args.length > 0 && param.args[0] instanceof View) {
                            stripComplicationWidgetGrey((View) param.args[0]);
                        }
                    }
                };
                String[] decMethods = new String[] {
                        "applyBackground", "applyBlurBackground", "applyDimBackground",
                        "updateBackground", "updateBlurBackground", "updateDimBackground"
                };
                for (String m : decMethods) {
                    try {
                        XposedBridge.hookAllMethods(bgDecCls, m, decAfter);
                    } catch (Throwable ignored) {
                    }
                }
            }

            // 3. Direct hooks on Cover Bouncer views so PIN/Pattern/Password scaling works 100% of the time
            //    in BOTH embedded SubLauncherWindow AND standalone bouncerPresentation Dialogs on Frame 1!
            XC_MethodHook bouncerContentHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof View) {
                        final View v = (View) param.thisObject;
                        ensureManagedViewListeners(v, 7);
                        applyBouncerScaleTransform(v);
                    }
                }
            };
            String[] bouncerContentClasses = new String[] {
                    "com.samsung.android.app.sublauncher.presentation.view.bouncer.SubLauncherBouncerSecurityContainer",
                    "com.samsung.android.app.sublauncher.presentation.view.bouncer.SubLauncherBouncerPatternContainer"
            };
            for (String cn : bouncerContentClasses) {
                Class<?> bc = XposedHelpers.findClassIfExists(cn, aodCl);
                if (bc != null) {
                    XposedBridge.hookAllMethods(bc, "onFinishInflate", bouncerContentHook);
                    XposedBridge.hookAllMethods(bc, "onAttachedToWindow", bouncerContentHook);
                    XposedBridge.hookAllMethods(bc, "onLayout", bouncerContentHook);
                    XposedBridge.hookAllMethods(bc, "setVisibility", bouncerContentHook);
                }
            }

            Class<?> bouncerViewCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.sublauncher.presentation.view.bouncer.SubLauncherBouncerView", aodCl);
            if (bouncerViewCls != null) {
                XC_MethodHook bvAttachVisHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            View bv = (View) param.thisObject;
                            ensureManagedViewListeners(bv, 8);
                            applyBouncerChromeTransform(bv);
                            scanAndApply(bv);
                            // Standalone CoverBouncer dialogs have no SubLauncherBouncerContainer ancestor;
                            // embedded ones are driven authoritatively by SubLauncherBouncerContainer!
                            if (!hasBouncerContainerAncestor(bv)) {
                                setBouncerBlurTargetState(bv, bv.isShown());
                            }
                        }
                    }
                };
                XC_MethodHook bvLayoutHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            // Keep onLayout ultra-lightweight (no recursive tree scan) for smooth 60fps animation!
                            applyBouncerChromeTransform((View) param.thisObject);
                        }
                    }
                };
                XposedBridge.hookAllMethods(bouncerViewCls, "onAttachedToWindow", bvAttachVisHook);
                XposedBridge.hookAllMethods(bouncerViewCls, "setVisibility", bvAttachVisHook);
                XposedBridge.hookAllMethods(bouncerViewCls, "onLayout", bvLayoutHook);
                XposedBridge.hookAllMethods(bouncerViewCls, "onDetachedFromWindow", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            setBouncerBlurTargetState((View) param.thisObject, false);
                        }
                    }
                });
            }

            Class<?> bouncerContCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.sublauncher.presentation.view.bouncer.SubLauncherBouncerContainer", aodCl);
            if (bouncerContCls != null) {
                XposedBridge.hookAllMethods(bouncerContCls, "onVisibleChanged", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            final View v = (View) param.thisObject;
                            boolean vis = (param.args != null && param.args.length > 0 && param.args[0] instanceof Boolean)
                                    ? ((Boolean) param.args[0]).booleanValue()
                                    : v.isShown();
                            setBouncerBlurTargetState(v, vis);
                            if (vis) {
                                scanAndApply(v);
                                sHandler.postDelayed(new Runnable() {
                                    @Override public void run() {
                                        if (sBouncerOpen && v.isAttachedToWindow() && v.isShown()) {
                                            scanAndApply(v);
                                        }
                                    }
                                }, 60L);
                            }
                        }
                    }
                });
                XposedBridge.hookAllMethods(bouncerContCls, "onAttachedToWindow", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            View v = (View) param.thisObject;
                            synchronized (sTrackedBouncerViews) {
                                sTrackedBouncerViews.add(v);
                            }
                            if (v.isShown()) {
                                setBouncerBlurTargetState(v, true);
                                scanAndApply(v);
                            }
                        }
                    }
                });
                XposedBridge.hookAllMethods(bouncerContCls, "setVisibility", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            View v = (View) param.thisObject;
                            if (!v.isShown()) {
                                setBouncerBlurTargetState(v, false);
                            }
                        }
                    }
                });
                XposedBridge.hookAllMethods(bouncerContCls, "onDetachedFromWindow", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            setBouncerBlurTargetState((View) param.thisObject, false);
                        }
                    }
                });
                XposedBridge.hookAllMethods(bouncerContCls, "setVisible", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length >= 2
                                && param.args[0] instanceof View && param.args[1] instanceof Boolean) {
                            View v = (View) param.args[0];
                            boolean vis = ((Boolean) param.args[1]).booleanValue();
                            setBouncerBlurTargetState(v, vis);
                        }
                    }
                });
            }

            // 4. Swap Camera shortcut (x=3, y=2) <-> Battery (x=0, y=2) on Cover Home grid
            XC_MethodHook swapModuleDataHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args != null && param.args.length >= 1 && param.args[0] instanceof String) {
                            String swapped = swapShortcutToBottomLeft((String) param.args[0]);
                            if (swapped != null) {
                                param.args[0] = swapped;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            };
            String[] moduleClockClasses = new String[] {
                    "com.samsung.android.uniform.widget.clock.ModuleClockView",
                    "com.samsung.android.uniform.widget.clock.InformativeCustomClockView"
            };
            for (String cn : moduleClockClasses) {
                Class<?> mc = XposedHelpers.findClassIfExists(cn, aodCl);
                if (mc != null) {
                    XposedBridge.hookAllMethods(mc, "setModuleData", swapModuleDataHook);
                }
            }
            Class<?> profileCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.sublauncher.data.db.entity.SubLauncherClockProfile", aodCl);
            if (profileCls != null) {
                XposedBridge.hookAllMethods(profileCls, "getModuleInfoList", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object res = param.getResult();
                            if (res instanceof String) {
                                String swapped = swapShortcutToBottomLeft((String) res);
                                if (swapped != null) {
                                    param.setResult(swapped);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }

            // 5. Widget Edit Lock: block ALL SubLauncher long-press & PresentMode edit-mode paths when locked
            //    (toggled via Control Center padlock button or Customizer switch; defaults to locked)
            XC_MethodHook blockLongPressVoid = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (sWidgetEditLocked) {
                        param.setResult(null);
                    }
                }
            };
            XC_MethodHook blockLongPressBool = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (sWidgetEditLocked) {
                        param.setResult(Boolean.FALSE);
                    }
                }
            };
            String[][] longPressTargets = new String[][] {
                    {"aod.Sv0", "onLongPress", "void"},
                    {"aod.Cc0", "onLongPress", "void"},
                    {"aod.Kp1", "onLongPressed", "void"},
                    {"aod.Y1", "onLongPressed", "void"},
                    {"com.samsung.android.app.subui.ui.controller.SubHomeController", "onLongPressed", "bool"},
                    {"com.samsung.android.app.subui.ui.controller.SubHomeController", "dispatchLongPress", "void"},
                    {"com.samsung.android.app.subui.ui.controller.SubHomeController", "startEditor", "void"}
            };
            int editLockHookCount = 0;
            for (String[] t : longPressTargets) {
                try {
                    Class<?> lc = XposedHelpers.findClassIfExists(t[0], aodCl);
                    if (lc != null) {
                        XposedBridge.hookAllMethods(lc, t[1],
                                "bool".equals(t[2]) ? blockLongPressBool : blockLongPressVoid);
                        editLockHookCount++;
                    }
                } catch (Throwable ignored) {
                }
            }

            // Block PresentMode transitions into Edit / DragEdit / DragMapView / AddWidget / AodClockEdit
            // on concrete ISubLauncherTransformer implementations & drag-edit controller (while allowing
            // NowBarMediaExpand, MapView, Default, etc. normally!)
            XC_MethodHook blockEditPresentModeVoid = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!sWidgetEditLocked || param.args == null) return;
                    for (Object arg : param.args) {
                        if (isEditPresentMode(arg)) {
                            param.setResult(null);
                            return;
                        }
                    }
                }
            };
            XC_MethodHook blockEditPresentModeBool = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!sWidgetEditLocked || param.args == null) return;
                    for (Object arg : param.args) {
                        if (isEditPresentMode(arg)) {
                            param.setResult(Boolean.FALSE);
                            return;
                        }
                    }
                }
            };
            String[][] presentModeTargets = new String[][] {
                    {"aod.Qx1", "b", "void"},
                    {"aod.Gp1", "o", "bool"},
                    {"aod.Gp1", "t", "bool"},
                    {"aod.Hm1", "o", "bool"},
                    {"aod.Hm1", "t", "bool"},
                    {"aod.Jw1", "o", "bool"},
                    {"aod.Jw1", "t", "bool"},
                    {"aod.Jw1", "b", "bool"}
            };
            for (String[] t : presentModeTargets) {
                try {
                    Class<?> pc = XposedHelpers.findClassIfExists(t[0], aodCl);
                    if (pc != null) {
                        XposedBridge.hookAllMethods(pc, t[1],
                                "bool".equals(t[2]) ? blockEditPresentModeBool : blockEditPresentModeVoid);
                        editLockHookCount++;
                    }
                } catch (Throwable ignored) {
                }
            }
            XposedBridge.log(TAG + "Hardened Widget Edit Lock (" + editLockHookCount + " concrete hooks, locked=" + sWidgetEditLocked + ")");

            // 6. Cover Now Bar expanded Media Card full-screen scale-up (~1.68x when expanded, compact 1.0x when collapsed)
            //    + post-collapse geometry sanitizer (cancels lingering 1188x1142 collapse springs & resets pivot/margins/tx/ty)
            final Class<?> nowBarMediaCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.sublauncher.presentation.view.nowbar.SubLauncherNowBarMediaCardView",
                    aodCl);
            if (nowBarMediaCls != null) {
                XposedBridge.hookAllMethods(nowBarMediaCls, "u", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View
                                && param.args != null && param.args.length >= 1
                                && param.args[0] instanceof Boolean) {
                            onNowBarMediaExpandChanged((View) param.thisObject,
                                    ((Boolean) param.args[0]).booleanValue());
                        }
                    }
                });
                XposedBridge.hookAllMethods(nowBarMediaCls, "O", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length >= 2 && param.args[1] instanceof View) {
                            onNowBarMediaExpandChanged((View) param.args[1], false);
                        }
                    }
                });
                XposedBridge.hookAllMethods(nowBarMediaCls, "onAttachedToWindow", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            syncNowBarMediaCardState((View) param.thisObject);
                        }
                    }
                });
                XposedBridge.hookAllMethods(nowBarMediaCls, "onDetachedFromWindow", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            onNowBarMediaExpandChanged((View) param.thisObject, false);
                        }
                    }
                });

                // Hook base NowBar card class (aod.lf1) for setExpandVIProcessing & setExpandState (D)
                Class<?> baseCardCls = nowBarMediaCls.getSuperclass();
                if (baseCardCls != null && baseCardCls != FrameLayout.class && baseCardCls != View.class) {
                    try {
                        XposedBridge.hookAllMethods(baseCardCls, "setExpandVIProcessing", new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (!nowBarMediaCls.isInstance(param.thisObject)) return;
                                if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof Boolean)) return;
                                final boolean processing = ((Boolean) param.args[0]).booleanValue();
                                sNowBarViProcessing = processing;
                                if (!processing && param.thisObject instanceof View) {
                                    final View mc = (View) param.thisObject;
                                    mc.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (!sNowBarMediaExpanded && !isNowBarMediaCardLayoutExpanded(mc)) {
                                                sanitizeCollapsedNowBar(mc, findNowBarRootContainer(mc));
                                            }
                                        }
                                    });
                                }
                            }
                        });
                    } catch (Throwable ignored) {
                    }
                    try {
                        XposedBridge.hookAllMethods(baseCardCls, "setExpanded", new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (!nowBarMediaCls.isInstance(param.thisObject)) return;
                                if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof Boolean)) return;
                                if (!((Boolean) param.args[0]).booleanValue() && param.thisObject instanceof View) {
                                    onNowBarMediaExpandChanged((View) param.thisObject, false);
                                }
                            }
                        });
                    } catch (Throwable ignored) {
                    }
                }

                XposedBridge.log(TAG + "Hooked SubLauncherNowBarMediaCardView -> full-screen expanded media card + collapse sanitizer");
            }

            // Also track SubLauncherNowBarController collapse transitions directly
            Class<?> nowBarCtrlCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.sublauncher.presentation.plugin.controller.nowbar.SubLauncherNowBarController",
                    aodCl);
            if (nowBarCtrlCls != null) {
                try {
                    XposedBridge.hookAllMethods(nowBarCtrlCls, "closeNowbarCard", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            View mc = sNowBarMediaCardRef != null ? sNowBarMediaCardRef.get() : null;
                            if (mc != null) {
                                onNowBarMediaExpandChanged(mc, false);
                            }
                        }
                    });
                    XposedBridge.hookAllMethods(nowBarCtrlCls, "setExpandedCardState", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.args != null && param.args.length >= 1
                                    && Boolean.FALSE.equals(param.args[0])) {
                                View mc = sNowBarMediaCardRef != null ? sNowBarMediaCardRef.get() : null;
                                if (mc != null) {
                                    onNowBarMediaExpandChanged(mc, false);
                                }
                            }
                        }
                    });
                } catch (Throwable ignored) {
                }
            }

            XposedBridge.log(TAG + "Installed direct AODService plugin hooks (widgets + bouncer + grid swap + edit lock + nowbar)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "ensureAodPluginHooks error: " + t);
        }
    }

    private static void scheduleActivityFix(final Activity activity) {
        if (activity == null) return;
        final WeakReference<Activity> ref = new WeakReference<>(activity);
        Runnable task = new Runnable() {
            @Override
            public void run() {
                Activity a = ref.get();
                if (a == null || a.isFinishing() || a.isDestroyed()) return;
                Window w = a.getWindow();
                if (w == null) return;
                View decor = w.getDecorView();
                if (decor != null) {
                    attachToRoot(decor);
                }
            }
        };
        sHandler.post(task);
        sHandler.postDelayed(task, 150L);
        sHandler.postDelayed(task, 500L);
        sHandler.postDelayed(task, 1200L);
    }

    private static void scheduleRootFix(final View root) {
        if (root == null) return;
        final WeakReference<View> ref = new WeakReference<>(root);
        Runnable task = new Runnable() {
            @Override
            public void run() {
                View r = ref.get();
                if (r != null) {
                    attachToRoot(r);
                }
            }
        };
        sHandler.post(task);
        sHandler.postDelayed(task, 150L);
        sHandler.postDelayed(task, 500L);
    }

    /**
     * TTL-guarded config load for hot, repeated call sites. loadConfig() does 21 synchronous
     * Settings Binder reads; attachToRoot is posted four times per Home resume (0/150/500/1200ms),
     * so calling loadConfig() directly burst up to ~84 cross-process reads on the UI thread right
     * as Home is revealed — the "small glitch" returning to the cover home. getConfig() already
     * caches reads behind a 1500ms TTL; reuse exactly that TTL here. saveConfig()/reapplyAll()
     * still refresh the cache immediately, so user setting changes are never missed.
     */
    private static void loadConfigCached(Context ctx) {
        if (ctx == null) return;
        if (sLastConfigLoadMs != 0L
                && (System.currentTimeMillis() - sLastConfigLoadMs) <= 1500L) {
            return;
        }
        loadConfig(ctx);
    }

    private static void attachToRoot(final View root) {
        try {
            if (root.getContext() != null) {
                loadConfigCached(root.getContext());
                isWidgetEditLocked(root.getContext());
                ensureAodObservers(root.getContext());
            }
            if (!sHookedRoots.contains(root)) {
                sHookedRoots.add(root);
                final WeakReference<View> rootRef = new WeakReference<>(root);
                final Runnable debounced = new Runnable() {
                    @Override
                    public void run() {
                        View r = rootRef.get();
                        if (r == null || !r.isAttachedToWindow()) return;
                        if (CoverLauncherEngine.isScrollingPages()) {
                            // Defer rather than drop so bouncer/widgets added after a swipe are never missed!
                            sHandler.removeCallbacks(this);
                            sHandler.postDelayed(this, 220L);
                            return;
                        }
                        scanAndApply(r);
                    }
                };
                sDebouncedScans.put(root, debounced);
                root.getViewTreeObserver().addOnGlobalLayoutListener(
                        new ViewTreeObserver.OnGlobalLayoutListener() {
                            @Override
                            public void onGlobalLayout() {
                                sHandler.removeCallbacks(debounced);
                                sHandler.postDelayed(debounced,
                                        CoverLauncherEngine.isScrollingPages() ? 260L : 140L);
                            }
                        });
            }
            scanAndApply(root);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "attachToRoot error: " + t);
        }
    }

    private static void scanAndApply(View node) {
        if (node == null) return;
        String clsName = node.getClass().getName();
        if (clsName.startsWith("com.samsung.android.app.sublauncher.")
                || clsName.startsWith("com.samsung.android.app.aodservice.")
                || clsName.startsWith("com.samsung.android.app.facewidget.")) {
            ensureAodPluginHooks(node.getClass().getClassLoader());
        }
        String entryName = getResourceEntryNameSafe(node);
        String simple = node.getClass().getSimpleName();
        if (simple.contains("SubLauncherBouncer") || "SubLauncherPinInputView".equals(simple)
                || "SubLauncherPasswordInputView".equals(simple) || "SubLauncherLockPatternView".equals(simple)
                || "PinNumPadKey".equals(simple) || "PinTextView".equals(simple)) {
            CoverOledBouncer.styleCoverNode(node);
        }

        if (NAME_CLOCK_CONTAINER.equals(entryName) || NAME_AOD_CLOCK_CONTAINER.equals(entryName)) {
            ensureClockContainerListeners(node);
            applyClockContainerTransform(node, NAME_AOD_CLOCK_CONTAINER.equals(entryName));
        } else if (NAME_AOD_VIEW_CONTAINER.equals(entryName)) {
            if (node instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) node;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    View child = vg.getChildAt(i);
                    if (child != null && child.getWidth() > 0 && child.getWidth() < vg.getWidth()) {
                        ensureClockContainerListeners(child);
                        applyClockContainerTransform(child, true);
                    }
                }
            }
        } else if (NAME_LOCK_ICON_CONTAINER.equals(entryName)) {
            ensureManagedViewListeners(node, 2);
            applyLockIconTransform(node);
        } else if (NAME_AOD_TIME_AREA.equals(entryName)) {
            ensureManagedViewListeners(node, 3);
            applyAodTimeTransform(node);
        } else if (NAME_DOZE_ROOT_MODULE.equals(entryName)) {
            ensureManagedViewListeners(node, 4);
            applyDozeModuleTransform(node);
        } else if (NAME_TOP_NOTI_FRAME.equals(entryName)) {
            ensureManagedViewListeners(node, 5);
            applyEdgeIndicatorTransform(node, false);
        } else if (NAME_TOP_BATT_FRAME.equals(entryName)) {
            ensureManagedViewListeners(node, 6);
            applyEdgeIndicatorTransform(node, true);
        } else if (NAME_CHARGING_ROOT.equals(entryName)
                || simple.contains("ChargingInfoOnlyContainer")) {
            ensureClockContainerListeners(node);
            applyClockContainerTransform(node, true);
        } else if ("SubLauncherMainView".equals(simple)) {
            applyPureOledPageBackdrop(node);
        } else if (NAME_INFORMATIVE_DIM.equals(entryName)) {
            stripViewBackdrop(node);
        } else if ("ComplicationWidgetHostViewContainer".equals(simple)) {
            stripComplicationWidgetGrey(node);
            ensureHomeClockChineseDate(node);
        } else if (NAME_SHADOW_CONTAINER.equals(entryName)) {
            stripViewBackdrop(node);
        } else if (NAME_CONTENTS_CONTAINER.equals(entryName)) {
            stripCardViewBackdrop(node);
        } else if (NAME_SHORTCUT_DIM.equals(entryName)) {
            node.setAlpha(0f);
            node.setVisibility(View.GONE);
            stripViewBackdrop(node);
        } else if (NAME_SHORTCUT_BG.equals(entryName)) {
            stripViewBackdrop(node);
            resizeShortcutIconToMatchWidgets(node);
        } else if (NAME_SHORTCUT_ICON.equals(entryName)) {
            resizeShortcutIconView(node);
        } else if ("SubLauncherNowBarMediaCardView".equals(simple)) {
            syncNowBarMediaCardState(node);
        } else if ("sublauncher_nowbar_root_container".equals(entryName)) {
            if (!sNowBarMediaExpanded && !sNowBarAnimRunning) {
                resetNowBarContainer(node);
            }
        } else if ("SubLauncherBouncerView".equals(simple)) {
            if (!hasBouncerContainerAncestor(node)) {
                setBouncerBlurTargetState(node, node.isShown());
            }
            ensureManagedViewListeners(node, 8);
            applyBouncerChromeTransform(node);
            // Fall through to children so SubLauncherBouncerSecurityContainer & PatternContainer get scaled too
        } else if (isBouncerContentView(node)) {
            ensureManagedViewListeners(node, 7);
            applyBouncerScaleTransform(node);
            return; // Do not double-scale child views inside the already-scaled bouncer!
        }

        if (node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            int count = vg.getChildCount();
            for (int i = 0; i < count; i++) {
                scanAndApply(vg.getChildAt(i));
            }
        }
    }

    private static void ensureClockContainerListeners(final View container) {
        if (sHookedContainers.contains(container)) return;
        sHookedContainers.add(container);

        final boolean forceAod = NAME_AOD_CLOCK_CONTAINER.equals(getResourceEntryNameSafe(container));
        final WeakReference<View> ref = new WeakReference<>(container);

        container.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                applyClockContainerTransform(v, forceAod);
            }
        });

        container.getViewTreeObserver().addOnPreDrawListener(
                new ViewTreeObserver.OnPreDrawListener() {
                    @Override
                    public boolean onPreDraw() {
                        View v = ref.get();
                        if (v != null && v.isAttachedToWindow()) {
                            applyClockContainerTransform(v, forceAod);
                        }
                        return true;
                    }
                });
    }

    private static void ensureManagedViewListeners(final View target, final int kind) {
        if (sHookedManagedViews.contains(target)) return;
        sHookedManagedViews.add(target);

        final WeakReference<View> ref = new WeakReference<>(target);

        target.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                dispatchManagedTransform(v, kind);
            }
        });

        target.getViewTreeObserver().addOnPreDrawListener(
                new ViewTreeObserver.OnPreDrawListener() {
                    @Override
                    public boolean onPreDraw() {
                        View v = ref.get();
                        if (v != null && v.isAttachedToWindow()) {
                            dispatchManagedTransform(v, kind);
                        }
                        return true;
                    }
                });
    }

    private static void dispatchManagedTransform(View v, int kind) {
        switch (kind) {
            case 2:
                applyLockIconTransform(v);
                break;
            case 3:
                applyAodTimeTransform(v);
                break;
            case 4:
                applyDozeModuleTransform(v);
                break;
            case 5:
                applyEdgeIndicatorTransform(v, false);
                break;
            case 6:
                applyEdgeIndicatorTransform(v, true);
                break;
            case 7:
                applyBouncerScaleTransform(v);
                break;
            case 8:
                applyBouncerChromeTransform(v);
                break;
            default:
                break;
        }
    }

    // Debounced doze latch so a single clean transition occurs across a wake/sleep (see below).
    private static volatile boolean sDozeRawLast = false;
    private static volatile long sDozeRawChangedMs = 0L;
    private static volatile boolean sDozeStable = false;
    private static final long DOZE_DEBOUNCE_MS = 110L;

    private static boolean isCoverDozing(View v, float innerChildScale) {
        // Zero Binder IPC on hot onPreDraw path: uses DisplayListener + screen BroadcastReceiver cache!
        //
        // Authoritative STRONG signals only (AOD flag, display doze/off state, interactivity). The
        // old `innerChildScale < 0.96` heuristic was removed from the flip logic: during One UI's
        // wake clock scale-up that value bounces across 0.96 for several frames, which flip-flopped
        // the doze state and made the clock / time elements flicker and jump right after AOD ends on
        // a power-button wake. On the Flip 5 cover the strong signals are reliable, and a short
        // debounce absorbs any out-of-order signal delivery during the transition so the doze state
        // flips exactly once (one clean tween) instead of thrashing.
        boolean raw;
        if (sAodShowState) {
            raw = true;
        } else {
            int st = sCoverDisplayState;
            raw = st == Display.STATE_DOZE
                    || st == Display.STATE_DOZE_SUSPEND
                    || st == Display.STATE_OFF
                    || !sInteractive;
        }
        long now = SystemClock.uptimeMillis();
        if (raw != sDozeRawLast) {
            sDozeRawLast = raw;
            sDozeRawChangedMs = now;
        }
        if (raw != sDozeStable && (now - sDozeRawChangedMs) >= DOZE_DEBOUNCE_MS) {
            sDozeStable = raw;
        }
        return sDozeStable;
    }

    /**
     * True only when the cover panel is unambiguously awake (display ON + interactive, AOD flag
     * clear). Unlike !isCoverDozing() this ignores the lagging innerChildScale heuristic, so it is
     * a reliable "the user has woken the screen" edge even while One UI is still cross-fading the
     * AOD clock out to the keyguard.
     */
    private static boolean isCoverStronglyAwake() {
        if (sAodShowState) return false;
        if (!sInteractive) return false;
        int st = sCoverDisplayState;
        return st != Display.STATE_DOZE
                && st != Display.STATE_DOZE_SUSPEND
                && st != Display.STATE_OFF;
    }

    private static float getDensity(View v) {
        try {
            if (v != null && v.getResources() != null && v.getResources().getDisplayMetrics() != null) {
                float d = v.getResources().getDisplayMetrics().density;
                if (d > 0f) return d;
            }
        } catch (Throwable ignored) {
        }
        return 2.0f;
    }

    private static float computeIdealDisplayScale(View v, int pw, int ph) {
        float density = getDensity(v);
        if (density <= 0f) return 1.0f;

        // Zero Binder IPC: physical dimensions are cached once at observer startup
        int physW = sPhysCached ? sCachedPhysW : FLIP5_PHYS_W;
        int physH = sPhysCached ? sCachedPhysH : FLIP5_PHYS_H;

        float stockDensity = (physW == FLIP5_PHYS_W && physH == FLIP5_PHYS_H)
                ? FLIP5_STOCK_DENSITY
                : density;
        float stockDpW = physW / stockDensity;
        float stockDpH = physH / stockDensity;

        if ((pw > ph) != (stockDpW > stockDpH)) {
            float tmp = stockDpW;
            stockDpW = stockDpH;
            stockDpH = tmp;
        }

        float curDpW = pw / density;
        float curDpH = ph / density;
        return Math.min(curDpW / stockDpW, curDpH / stockDpH);
    }

    /**
     * Safe insets (left, top, right, bottom) the window actually received for the current rotation,
     * in the view's own pixel space. Reliable inside the compat-sandboxed Cover Home where
     * Display.getRotation() is pinned to portrait. Empty when nothing is reported yet.
     */
    private static int[] coverWindowSafeInsets(View v) {
        try {
            WindowInsets wi = v.getRootWindowInsets();
            if (wi != null) {
                DisplayCutout dc = wi.getDisplayCutout();
                if (dc != null) {
                    return new int[] { Math.max(0, dc.getSafeInsetLeft()), Math.max(0, dc.getSafeInsetTop()),
                            Math.max(0, dc.getSafeInsetRight()), Math.max(0, dc.getSafeInsetBottom()) };
                }
            }
        } catch (Throwable ignored) {
        }
        return new int[] { 0, 0, 0, 0 };
    }

    private static void applyClockContainerTransform(View container, boolean forceAod) {
        try {
            ViewParent vp = container.getParent();
            if (!(vp instanceof ViewGroup)) return;
            ViewGroup parent = (ViewGroup) vp;

            int cw = container.getWidth();
            int ch = container.getHeight();
            int pw = parent.getWidth();
            int ph = parent.getHeight();
            if (cw <= 0 || ch <= 0 || pw <= 0 || ph <= 0) return;

            HomeAodConfig cfg = getConfig(container);
            float d = getDensity(container);

            // Detect Samsung's dozeScale (< 1.0) on child ModuleClockView during AOD
            float innerChildScale = 1.0f;
            if (container instanceof ViewGroup && ((ViewGroup) container).getChildCount() == 1) {
                View child = ((ViewGroup) container).getChildAt(0);
                if (child != null) {
                    float csx = child.getScaleX();
                    float csy = child.getScaleY();
                    float cs = Math.min(csx, csy);
                    if (cs > 0.25f && cs < 0.99f) {
                        innerChildScale = cs;
                    }
                }
            }

            boolean dozing = isCoverDozing(container, innerChildScale);

            // The AOD clock (forceAod) is force-scaled huge for AOD. When the panel wakes, One UI
            // cross-fades it out to the keyguard; if we keep scaling it huge during that cross-fade
            // it drags a giant clock across the appearing lock screen (the hard glitch on AOD exit).
            // So the instant the cover is awake, bow it out cleanly (fade to 0, drop our scaling) and
            // hide our AOD badges. isCoverStronglyAwake() is the immediate edge (0 ms, so no lingering
            // overlap); `!dozing` (debounced) keeps it bowed out through any brief wake-time signal
            // blip. It re-inflates with a proper doze-in fade only once the panel genuinely dozes.
            if (forceAod) {
                if (isCoverStronglyAwake() || !dozing) {
                    DozeTween cur = sDozeAnim.get(container);
                    if (cur != null) {
                        cur.cancel();
                        sDozeAnim.remove(container);
                    }
                    if (container.getAlpha() != 0f) {
                        container.setAlpha(0f);
                    }
                    sLastDozeState.put(container, Boolean.FALSE);
                    sDimmedByAod.remove(container);
                    syncAodNotifBarOnDraw(container, false, cfg);
                    return;
                }
                dozing = true;
            }
            float userScaleMult = (dozing ? cfg.aodScalePct : cfg.homeScalePct) / 100f;
            float offsetX = (dozing ? cfg.aodOffsetXDp : cfg.homeOffsetXDp) * d;
            float offsetY = (dozing ? cfg.aodOffsetYDp : cfg.homeOffsetYDp) * d;

            float idealScale = computeIdealDisplayScale(container, pw, ph);
            float maxFitScale = Math.min(pw / (float) cw, ph / (float) ch);
            float baseAutoScale = Math.min(idealScale, maxFitScale);
            if (baseAutoScale < 0.5f) baseAutoScale = 0.5f;
            if (baseAutoScale > 2.5f) baseAutoScale = 2.5f;

            // Cover Home draws edge to edge over the notch (cutout mode ALWAYS) and, being compat-
            // sandboxed, cannot trust Display.getRotation(); the window's own cutout insets are the
            // only reliable per-rotation signal. When the cameras take a strip off a side (90/270)
            // or the top (180), fit and re-centre the whole home into what is left so no widget,
            // app-grid tile or shortcut lands under the lenses. The bottom notch (0) is left to the
            // stock design, which already reserves room there.
            int[] ci = coverWindowSafeInsets(container);
            int insL = ci[0], insT = ci[1], insR = ci[2];
            if (insL > 0 || insR > 0 || insT > 0) {
                float safeW = Math.max(1f, pw - insL - insR);
                float safeH = Math.max(1f, ph - insT);
                baseAutoScale *= Math.min(safeW / pw, safeH / ph);
                offsetX += (insL - insR) * 0.5f;
                offsetY += insT * 0.5f;
            }

            float desiredNetScale = baseAutoScale * userScaleMult;
            if (desiredNetScale < 0.35f) desiredNetScale = 0.35f;
            if (desiredNetScale > 3.2f) desiredNetScale = 3.2f;

            float targetScale = desiredNetScale / innerChildScale;
            if (targetScale > 3.6f) targetScale = 3.6f;

            float pivotX = cw * 0.5f;
            float pivotY = ch * 0.5f;

            // AOD opacity (my feature) target, tracked so wake restores full alpha.
            float targetAlpha = (dozing && cfg.aodOpacityPct < 100) ? cfg.aodOpacityPct / 100f : 1.0f;
            if (dozing && cfg.aodOpacityPct < 100) {
                sDimmedByAod.add(container);
            } else {
                sDimmedByAod.remove(container);
            }

            // On a doze<->wake transition, tween scale/offset/alpha smoothly. While the tween is
            // running it owns those three properties, so we skip the direct snap writes below.
            boolean animating = handleDozeAnimation(container, dozing, targetScale,
                    pivotX, pivotY, offsetX, offsetY, targetAlpha);

            if (!animating) {
                boolean scaleChanged = Math.abs(container.getScaleX() - targetScale) > 0.004f
                        || Math.abs(container.getScaleY() - targetScale) > 0.004f
                        || Math.abs(container.getPivotX() - pivotX) > 0.5f
                        || Math.abs(container.getPivotY() - pivotY) > 0.5f;

                if (scaleChanged || Math.abs(offsetX) > 0.5f || Math.abs(offsetY) > 0.5f) {
                    disableClipAncestors(container, 3);
                }

                if (scaleChanged) {
                    container.setPivotX(pivotX);
                    container.setPivotY(pivotY);
                    container.setScaleX(targetScale);
                    container.setScaleY(targetScale);

                    if (!sLoggedHomeApplied) {
                        sLoggedHomeApplied = true;
                        XposedBridge.log(TAG + "Scaled " + getResourceEntryNameSafe(container)
                                + " from " + cw + "x" + ch + " to fit " + pw + "x" + ph
                                + " (net=" + desiredNetScale + ", childScale=" + innerChildScale
                                + ", applied=" + targetScale + ")");
                    }
                }

                applyZeroDriftOffset(container, offsetX, offsetY);

                if (Math.abs(container.getAlpha() - targetAlpha) > 0.01f) {
                    container.setAlpha(targetAlpha);
                }
            }

            // Apply AOD custom clock text color during doze and restore stock color on wake
            // Fast-path skip when awake and no colors were tinted (zero tree walk on 60fps Home frames!)
            int customColor = (dozing && cfg.aodColorIdx > 0 && cfg.aodColorIdx < AOD_COLOR_VALUES.length)
                    ? AOD_COLOR_VALUES[cfg.aodColorIdx]
                    : 0;
            if (customColor != 0 || !sOrigTextColors.isEmpty()) {
                applyAodTextColorRecursive(container, customColor);
            }

            // Track clock container & keep persistent AOD notification badges anchored below the clock
            synchronized (sTrackedClockContainers) {
                sTrackedClockContainers.add(container);
            }
            syncAodNotifBarOnDraw(container, dozing, cfg);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "applyClockContainerTransform error: " + t);
        }
    }

    private static boolean isEditPresentMode(Object arg) {
        if (arg == null) return false;
        String cls = arg.getClass().getName();
        if (!cls.endsWith("PresentMode")) return false;
        String name = String.valueOf(arg);
        return "Edit".equals(name)
                || "DragEdit".equals(name)
                || "DragMapView".equals(name)
                || "AddWidget".equals(name)
                || "AodClockEdit".equals(name)
                || "AodWidgetScaleEdit".equals(name);
    }

    /**
     * Smoothly tweens a view's scale, offset-delta and alpha at true VSync-locked 60fps
     * (via Choreographer, completely immune to global animator_duration_scale) when entering
     * or leaving AOD. Updates live targets mid-flight if Samsung adjusts inner child dozeScale.
     */
    private static boolean handleDozeAnimation(final View c, boolean dozing,
            final float toScale, final float px, final float py,
            final float toDx, final float toDy, final float toAlpha) {
        return handleDozeAnimation(c, dozing, toScale, px, py, toDx, toDy, toAlpha, true);
    }

    private static boolean handleDozeAnimation(final View c, boolean dozing,
            final float toScale, final float px, final float py,
            final float toDx, final float toDy, final float toAlpha, boolean bloomOnWake) {
        try {
            Boolean prev = sLastDozeState.get(c);
            sLastDozeState.put(c, dozing);
            DozeTween cur = sDozeAnim.get(c);

            if (!c.isAttachedToWindow()) {
                if (cur != null) {
                    cur.cancel();
                    sDozeAnim.remove(c);
                }
                return false;
            }

            boolean transition = prev != null && prev.booleanValue() != dozing;
            if (!transition) {
                if (cur != null && cur.running) {
                    // Retarget live if Samsung updates innerChildScale / dimensions mid-tween!
                    cur.updateTarget(toScale, px, py, toDx, toDy, toAlpha);
                    return true;
                }
                return false;
            }

            if (cur != null) {
                cur.cancel();
                sDozeAnim.remove(c);
            }

            float fromScale = c.getScaleX();
            if (fromScale <= 0.1f) fromScale = toScale;
            float[] st = sOffsetTracker.get(c);
            float fromDx = st != null ? st[2] : 0f;
            float fromDy = st != null ? st[3] : 0f;
            float fromAlpha = c.getAlpha();

            // AOD -> Bright wake: start the tween from the view's ACTUAL current scale/alpha so it
            // converges smoothly from wherever the clock really is. We must NOT inject a fake dimmed
            // + shrunk start here: on this device One UI finishes its own wake scale-up/brighten
            // before our doze-out transition fires, so forcing alpha down to ~0.5 and scale below
            // target made the already-shown locked clock visibly dim, shrink and re-inflate right as
            // the AOD animation ended (the "hard glitch" on exit). Converging from the real state is
            // a no-op when Samsung already settled it, and a clean ease otherwise.

            c.setPivotX(px);
            c.setPivotY(py);
            disableClipAncestors(c, 3);

            long durNs = dozing ? DOZE_IN_NS : DOZE_OUT_NS;
            PathInterpolator interp = dozing ? DOZE_IN_INTERP : DOZE_OUT_INTERP;
            DozeTween tween = new DozeTween(c, dozing, durNs, interp,
                    fromScale, toScale, px, py, fromDx, toDx, fromDy, toDy, fromAlpha, toAlpha);
            sDozeAnim.put(c, tween);
            Choreographer.getInstance().postFrameCallback(tween);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void applyAodTextColorRecursive(View node, int customColor) {
        if (node == null) return;
        if (node instanceof TextView) {
            TextView tv = (TextView) node;
            if (customColor != 0) {
                if (!sOrigTextColors.containsKey(tv)) {
                    sOrigTextColors.put(tv, tv.getTextColors());
                }
                if (tv.getCurrentTextColor() != customColor) {
                    tv.setTextColor(customColor);
                }
            } else {
                ColorStateList orig = sOrigTextColors.remove(tv);
                if (orig != null) {
                    tv.setTextColor(orig);
                }
            }
            return;
        }
        if (node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            int count = vg.getChildCount();
            for (int i = 0; i < count; i++) {
                applyAodTextColorRecursive(vg.getChildAt(i), customColor);
            }
        }
    }

    private static void applyLockIconTransform(View lockContainer) {
        try {
            HomeAodConfig cfg = getConfig(lockContainer);
            float d = getDensity(lockContainer);

            if (!cfg.lockShow) {
                sHiddenByUser.add(lockContainer);
                if (lockContainer.getAlpha() > 0.01f) {
                    lockContainer.setAlpha(0f);
                }
                return;
            } else if (sHiddenByUser.remove(lockContainer)) {
                lockContainer.setAlpha(1f);
            }

            float dy = cfg.lockOffsetYDp * d;
            if (Math.abs(dy) > 0.5f) {
                disableClipAncestors(lockContainer, 3);
            }
            applyZeroDriftOffset(lockContainer, 0f, dy);
        } catch (Throwable ignored) {
        }
    }

    private static void applyAodTimeTransform(View timeArea) {
        try {
            int w = timeArea.getWidth();
            int h = timeArea.getHeight();
            if (w <= 0 || h <= 0) return;

            HomeAodConfig cfg = getConfig(timeArea);
            float d = getDensity(timeArea);
            boolean dozing = isCoverDozing(timeArea, 1.0f);

            float scale = dozing ? (cfg.aodTimeScalePct / 100f) : 1.0f;
            float dx = dozing ? (cfg.aodTimeOffsetXDp * d) : 0f;
            float dy = dozing ? (cfg.aodTimeOffsetYDp * d) : 0f;

            if (Math.abs(scale - 1.0f) > 0.005f || Math.abs(dx) > 0.5f || Math.abs(dy) > 0.5f) {
                disableClipAncestors(timeArea, 4);
            }

            float px = w * 0.5f;
            float py = h * 0.5f;
            if (handleDozeAnimation(timeArea, dozing, scale, px, py, dx, dy, timeArea.getAlpha(), false)) {
                return;
            }
            if (Math.abs(timeArea.getScaleX() - scale) > 0.004f
                    || Math.abs(timeArea.getScaleY() - scale) > 0.004f
                    || Math.abs(timeArea.getPivotX() - px) > 0.5f
                    || Math.abs(timeArea.getPivotY() - py) > 0.5f) {
                timeArea.setPivotX(px);
                timeArea.setPivotY(py);
                timeArea.setScaleX(scale);
                timeArea.setScaleY(scale);
            }

            applyZeroDriftOffset(timeArea, dx, dy);
        } catch (Throwable ignored) {
        }
    }

    private static void applyDozeModuleTransform(View dozeModule) {
        try {
            int w = dozeModule.getWidth();
            int h = dozeModule.getHeight();
            if (w <= 0 || h <= 0) return;

            HomeAodConfig cfg = getConfig(dozeModule);
            float d = getDensity(dozeModule);

            if (!cfg.aodWidgetsShow) {
                sHiddenByUser.add(dozeModule);
                if (dozeModule.getAlpha() > 0.01f) {
                    dozeModule.setAlpha(0f);
                }
                return;
            } else if (sHiddenByUser.remove(dozeModule)) {
                dozeModule.setAlpha(1f);
            }

            float targetScale = cfg.aodWidgetsScalePct / 100f;
            float dx = cfg.aodWidgetsOffsetXDp * d;
            float dy = cfg.aodWidgetsOffsetYDp * d;

            disableClipAncestors(dozeModule, 4);

            float px = w * 0.5f;
            if (Math.abs(dozeModule.getScaleX() - targetScale) > 0.005f
                    || Math.abs(dozeModule.getScaleY() - targetScale) > 0.005f
                    || Math.abs(dozeModule.getPivotX() - px) > 0.5f
                    || Math.abs(dozeModule.getPivotY()) > 0.5f) {
                float oldScale = dozeModule.getScaleX();
                dozeModule.setPivotX(px);
                dozeModule.setPivotY(0f);
                dozeModule.setScaleX(targetScale);
                dozeModule.setScaleY(targetScale);

                if (!sLoggedAodApplied) {
                    sLoggedAodApplied = true;
                    XposedBridge.log(TAG + "Set AOD common_doze_root_module scale from "
                            + oldScale + " to " + targetScale);
                }
            }

            applyZeroDriftOffset(dozeModule, dx, dy);
        } catch (Throwable ignored) {
        }
    }

    private static void applyEdgeIndicatorTransform(View indicator, boolean alignEnd) {
        try {
            HomeAodConfig cfg = getConfig(indicator);
            float d = getDensity(indicator);
            boolean dozing = isCoverDozing(indicator, 1.0f);

            boolean hideNow = dozing && !cfg.aodTopShow;
            float targetAlpha = hideNow ? 0f : 1f;
            if (hideNow) {
                sHiddenByUser.add(indicator);
            } else {
                sHiddenByUser.remove(indicator);
            }

            int w = indicator.getWidth();
            int h = indicator.getHeight();
            if (w <= 0 || h <= 0) return;

            View root = indicator.getRootView();
            int pw = root != null ? root.getWidth() : 1040;
            int ph = root != null ? root.getHeight() : 1000;
            if (pw <= 0 || ph <= 0) return;

            float baseScale = computeIdealDisplayScale(indicator, pw, ph);
            if (baseScale > 1.5f) baseScale = 1.5f;
            float scale = dozing ? (baseScale * (cfg.aodTopScalePct / 100f)) : baseScale;
            if (scale < 0.5f) scale = 0.5f;
            if (scale > 2.2f) scale = 2.2f;

            disableClipAncestors(indicator, 3);

            float px = alignEnd ? (float) w : 0f;
            float dy = dozing ? (cfg.aodTopOffsetYDp * d) : 0f;
            if (handleDozeAnimation(indicator, dozing, scale, px, 0f, 0f, dy, targetAlpha, false)) {
                return;
            }
            if (Math.abs(indicator.getAlpha() - targetAlpha) > 0.01f) {
                indicator.setAlpha(targetAlpha);
            }
            if (Math.abs(indicator.getScaleX() - scale) > 0.01f
                    || Math.abs(indicator.getScaleY() - scale) > 0.01f
                    || Math.abs(indicator.getPivotX() - px) > 0.5f) {
                indicator.setPivotX(px);
                indicator.setPivotY(0f);
                indicator.setScaleX(scale);
                indicator.setScaleY(scale);
            }

            applyZeroDriftOffset(indicator, 0f, dy);
        } catch (Throwable ignored) {
        }
    }

    private static Field sBlurInfoField;
    private static Field sBlurModeField;
    private static boolean sBlurFieldsLookedUp;

    /** Clearing blur that is not there still costs a redraw and a log line, so look first. */
    private static boolean hasSemBlur(View v) {
        try {
            if (!sBlurFieldsLookedUp) {
                sBlurFieldsLookedUp = true;
                Field info = View.class.getDeclaredField("mBlurInfo");
                Field mode = View.class.getDeclaredField("mBlurMode");
                info.setAccessible(true);
                mode.setAccessible(true);
                sBlurModeField = mode;
                sBlurInfoField = info;
            }
            if (sBlurInfoField == null) return true;
            return sBlurInfoField.get(v) != null || sBlurModeField.getInt(v) != -1;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static void clearSemBlurInfo(View v) {
        if (v == null || isBouncerBlurTarget(v)) return;
        try {
            if (!sSemSetBlurInfoLookedUp) {
                sSemSetBlurInfoLookedUp = true;
                for (Method m : View.class.getMethods()) {
                    if ("semSetBlurInfo".equals(m.getName()) && m.getParameterTypes().length == 1) {
                        sSemSetBlurInfoMethod = m;
                        break;
                    }
                }
            }
            if (sSemSetBlurInfoMethod != null && hasSemBlur(v)) {
                sSemSetBlurInfoMethod.invoke(v, new Object[] { null });
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Non-null transparent Drawable that ignores all tint/alpha/colorFilter mutations.
     * Samsung AODService (e.g. InformativeCustomClockView / aod.U4.e) calls
     * shortcut_background_container.getBackground().setTint(...) without a null check;
     * setting null triggers a fatal SystemUI NPE -> RescueParty reboot loop.
     */
    private static final class TransparentNoOpDrawable extends Drawable {
        @Override
        public void draw(Canvas canvas) {
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
        }

        @Override
        public void setTint(int tintColor) {
        }

        @Override
        public void setTintList(ColorStateList tint) {
        }

        @Override
        public void setTintMode(PorterDuff.Mode tintMode) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSPARENT;
        }
    }

    /**
     * Enlarges the 1x1 Cover Home shortcut icon (e.g. Camera, stock 54dp inside a 76dp cell)
     * to 88% of the cell (~67dp -> ~195px visual diameter) so it visually matches the other
     * 1x1 cover widgets (Moon ~205px, Gauges ~180px) at crisp native vector/drawable resolution.
     */
    private static void resizeShortcutIconToMatchWidgets(View bgContainer) {
        if (!(bgContainer instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) bgContainer;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View ch = vg.getChildAt(i);
            if (ch == null) continue;
            if (NAME_SHORTCUT_ICON.equals(getResourceEntryNameSafe(ch))
                    || ch instanceof android.widget.ImageView) {
                resizeShortcutIconView(ch);
            }
        }
    }

    private static void resizeShortcutIconView(View iconView) {
        if (iconView == null) return;
        try {
            int cellPx = 0;
            ViewParent p = iconView.getParent();
            for (int depth = 0; depth < 3 && p instanceof View; depth++) {
                View pv = (View) p;
                if (pv.getWidth() > 0 && pv.getHeight() > 0) {
                    cellPx = Math.min(pv.getWidth(), pv.getHeight());
                    break;
                }
                ViewGroup.LayoutParams plp = pv.getLayoutParams();
                if (plp != null && plp.width > 0 && plp.height > 0) {
                    cellPx = Math.min(plp.width, plp.height);
                    break;
                }
                p = pv.getParent();
            }
            if (cellPx <= 0) {
                cellPx = Math.round(76f * getDensity(iconView));
            }
            int targetPx = Math.round(cellPx * 0.88f);
            if (targetPx <= 0) return;

            ViewGroup.LayoutParams lp = iconView.getLayoutParams();
            if (lp != null && (Math.abs(lp.width - targetPx) > 1 || Math.abs(lp.height - targetPx) > 1)) {
                lp.width = targetPx;
                lp.height = targetPx;
                iconView.setLayoutParams(lp);
                disableClipAncestors(iconView, 2);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void stripViewBackdrop(View v) {
        if (v == null) return;
        try {
            Drawable bg = v.getBackground();
            if (bg != null && !(bg instanceof TransparentNoOpDrawable)) {
                v.setBackground(new TransparentNoOpDrawable());
            }
            if (v.getElevation() != 0f) {
                v.setElevation(0f);
            }
            clearSemBlurInfo(v);
        } catch (Throwable ignored) {
        }
    }

    private static void stripCardViewBackdrop(View v) {
        if (v == null) return;
        try {
            if (v.getClass().getSimpleName().contains("CardView")) {
                XposedHelpers.callMethod(v, "setCardBackgroundColor", Integer.valueOf(Color.TRANSPARENT));
                XposedHelpers.callMethod(v, "setCardElevation", Float.valueOf(0f));
                try {
                    XposedHelpers.callMethod(v, "setMaxCardElevation", Float.valueOf(0f));
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        stripViewBackdrop(v);
    }

    /**
     * Strips Samsung's translucent grey blur/dim/card container drawn around widgets on the
     * main Cover Home screen (ComplicationWidgetHostViewContainer + CardView + shadow + @android:id/background),
     * leaving widget icons, progress rings, and text crisp on pure OLED black / wallpaper.
     */
    private static void stripComplicationWidgetGrey(View container) {
        if (container == null) return;
        try {
            stripViewBackdrop(container);
            try {
                XposedHelpers.setBooleanField(container, "enableBlur", false);
            } catch (Throwable ignored) {
            }
            try {
                XposedHelpers.setObjectField(container, "blurBGColor", Integer.valueOf(Color.TRANSPARENT));
            } catch (Throwable ignored) {
            }
            try {
                XposedHelpers.setObjectField(container, "aodDimColor", Integer.valueOf(Color.TRANSPARENT));
            } catch (Throwable ignored) {
            }

            // Hide blurView, dimView, previewDimView fields
            String[] bgFields = new String[] { "blurView", "dimView", "previewDimView" };
            for (String fn : bgFields) {
                try {
                    Object fObj = XposedHelpers.getObjectField(container, fn);
                    if (fObj instanceof View) {
                        View bv = (View) fObj;
                        bv.setVisibility(View.GONE);
                        bv.setAlpha(0f);
                        stripViewBackdrop(bv);
                    }
                } catch (Throwable ignored) {
                }
            }

            // Hide any plain View / ComplicationDimView children inside ComplicationWidgetHostViewContainer
            if (container instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) container;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    View ch = vg.getChildAt(i);
                    if (ch == null) continue;
                    if (ch.getClass() == View.class
                            || "ComplicationDimView".equals(ch.getClass().getSimpleName())) {
                        ch.setVisibility(View.GONE);
                        ch.setAlpha(0f);
                        stripViewBackdrop(ch);
                    } else {
                        stripViewBackdrop(ch);
                        if (ch instanceof ViewGroup) {
                            ViewGroup inner = (ViewGroup) ch;
                            for (int j = 0; j < inner.getChildCount(); j++) {
                                stripViewBackdrop(inner.getChildAt(j));
                            }
                        }
                    }
                }
            }

            // Strip outer Glance/AppWidget @android:id/background card fill without touching icons/text/progress
            View widgetBg = container.findViewById(android.R.id.background);
            if (widgetBg != null) {
                stripViewBackdrop(widgetBg);
            }

            // Strip parent CardView (contents_container) and grandparent shadow_container
            ViewParent p = container.getParent();
            if (p instanceof View) {
                stripCardViewBackdrop((View) p);
                ViewParent gp = p.getParent();
                if (gp instanceof View) {
                    stripViewBackdrop((View) gp);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isBouncerContentView(View node) {
        if (node == null) return false;
        String simple = node.getClass().getSimpleName();
        return "SubLauncherBouncerSecurityContainer".equals(simple)
                || "SubLauncherBouncerPatternContainer".equals(simple);
    }

    /**
     * Scales the top-left Back button and top-center Lock icon bar inside SubLauncherBouncerView
     * using edge/top pivots so they grow proportionally without ever clipping off-screen.
     */
    private static void applyBouncerChromeTransform(View bouncerView) {
        try {
            if (!(bouncerView instanceof ViewGroup) || !bouncerView.isShown()) return;
            View root = bouncerView.getRootView();
            int rootW = (root != null && root.getWidth() > 0) ? root.getWidth() : bouncerView.getWidth();
            int rootH = (root != null && root.getHeight() > 0) ? root.getHeight() : bouncerView.getHeight();
            if (rootW <= 0 || rootH <= 0) return;

            float idealScale = computeIdealDisplayScale(bouncerView, rootW, rootH);
            if (idealScale < 1.04f) return;

            ViewGroup vg = (ViewGroup) bouncerView;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View ch = vg.getChildAt(i);
                if (ch == null || ch.getVisibility() != View.VISIBLE) continue;
                String s = ch.getClass().getSimpleName();
                if ("SubLauncherBouncerSecurityContainer".equals(s)
                        || "SubLauncherBouncerPatternContainer".equals(s)) {
                    continue;
                }
                int cw = ch.getWidth();
                int chH = ch.getHeight();
                if (cw <= 0 || chH <= 0) continue;

                // Top-left back button frame (small square anchored top-left)
                if (cw < rootW * 0.28f && chH < rootH * 0.25f && ch.getTop() < rootH * 0.25f) {
                    float sc = Math.min(idealScale, 1.42f);
                    if (Math.abs(ch.getScaleX() - sc) > 0.008f || Math.abs(ch.getPivotX()) > 0.5f) {
                        ch.setPivotX(0f);
                        ch.setPivotY(0f);
                        ch.setScaleX(sc);
                        ch.setScaleY(sc);
                    }
                } else if (cw >= rootW * 0.80f && chH < rootH * 0.30f && ch.getTop() < rootH * 0.25f) {
                    // Top-center lock icon / lockout header bar
                    float sc = Math.min(idealScale, 1.35f);
                    float px = cw * 0.5f;
                    if (Math.abs(ch.getScaleX() - sc) > 0.008f || Math.abs(ch.getPivotX() - px) > 1.0f) {
                        ch.setPivotX(px);
                        ch.setPivotY(0f);
                        ch.setScaleX(sc);
                        ch.setScaleY(sc);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Scales & centers Samsung's Cover Screen Passcode / PIN / Pattern / Password Bouncer
     * to fit custom Display 1 wm size (1040x1000) cleanly above the bottom camera cutout.
     * Skips android.widget.Space layout spacers (which stretch to bottom=rootH) and uses a
     * transform-invariant parent-offset walk for 100% zero-drift centering across frames.
     */
    private static void applyBouncerScaleTransform(View bouncer) {
        try {
            if (bouncer == null || !bouncer.isShown()) return;
            int w = bouncer.getWidth();
            int h = bouncer.getHeight();
            if (w <= 0 || h <= 0) return;

            View root = bouncer.getRootView();
            int rootW = (root != null && root.getWidth() > 0) ? root.getWidth() : 1040;
            int rootH = (root != null && root.getHeight() > 0) ? root.getHeight() : 1000;

            // Rotation-aware camera cutout clearance on all 4 sides (bottom in rot 0, right in rot 90, top in rot 180, left in rot 270)
            int[] cutout = getCoverCutoutInsetsPx(bouncer);
            int safeL = cutout[0];
            int safeT = cutout[1];
            int safeR = rootW - cutout[2];
            int safeB = rootH - cutout[3];
            int safeW = Math.max(200, safeR - safeL);
            int safeH = Math.max(200, safeB - safeT);
            float idealScale = computeIdealDisplayScale(bouncer, safeW, safeH);
            if (idealScale < 1.04f && safeW == rootW && safeT == 0) return; // Stock resolution upright -> no scaling needed

            // Measure actual visual content bounds (STRICTLY skipping android.widget.Space spacers!)
            // Also exclude full-width message/bio header strips from inflating contentW so a wide
            // text banner never shrinks fitScaleW back down to 1.0x!
            int minL = 0, minT = 0, maxR = w, maxB = h;
            boolean foundVisualChild = false;
            if (bouncer instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) bouncer;
                int cMinL = Integer.MAX_VALUE, cMinT = Integer.MAX_VALUE;
                int cMaxR = Integer.MIN_VALUE, cMaxB = Integer.MIN_VALUE;
                int narrowMinL = Integer.MAX_VALUE, narrowMaxR = Integer.MIN_VALUE;
                boolean hasNarrowChild = false;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    View ch = vg.getChildAt(i);
                    if (ch == null || ch.getVisibility() != View.VISIBLE) continue;
                    if (ch instanceof android.widget.Space) continue;
                    if (ch.getWidth() <= 0 || ch.getHeight() <= 0) continue;
                    int cw = ch.getWidth();
                    int chH = ch.getHeight();
                    if (ch.getTop() < cMinT) cMinT = ch.getTop();
                    if (ch.getBottom() > cMaxB) cMaxB = ch.getBottom();
                    if (ch.getLeft() < cMinL) cMinL = ch.getLeft();
                    if (ch.getRight() > cMaxR) cMaxR = ch.getRight();
                    boolean isWideBanner = (cw >= rootW * 0.78f && chH < rootH * 0.28f);
                    if (!isWideBanner && cw < rootW * 0.85f) {
                        if (ch.getLeft() < narrowMinL) narrowMinL = ch.getLeft();
                        if (ch.getRight() > narrowMaxR) narrowMaxR = ch.getRight();
                        hasNarrowChild = true;
                    }
                    foundVisualChild = true;
                }
                if (foundVisualChild && cMaxB > cMinT) {
                    minT = cMinT;
                    maxB = cMaxB;
                    if (hasNarrowChild && narrowMaxR > narrowMinL) {
                        minL = narrowMinL;
                        maxR = narrowMaxR;
                    } else if (cMaxR > cMinL) {
                        minL = cMinL;
                        maxR = cMaxR;
                    }
                }
            }
            if (!foundVisualChild && w >= rootW * 0.90f && h >= safeH * 0.90f) {
                return; // Empty full-screen wrapper (e.g. unused PatternContainer during PIN mode)
            }

            int contentW = Math.max(1, maxR - minL);
            int contentH = Math.max(1, maxB - minT);

            // Fit comfortably inside [safeW x safeH] with clean top breathing room for lock icon/back btn
            float fitScaleW = (safeW * 0.94f) / (float) contentW;
            float fitScaleH = (safeH * 0.86f) / (float) contentH;
            float targetScale = Math.min(idealScale, Math.min(fitScaleW, fitScaleH));
            if (targetScale < 0.72f) targetScale = 0.72f;
            if (targetScale > 1.75f) targetScale = 1.75f;

            float pivotX = (minL + maxR) * 0.5f;
            float pivotY = (minT + maxB) * 0.5f;

            // Transform-invariant parent-offset walk up to root (100% zero-drift under scaleX/Y & tx/ty!)
            float baseX = 0f;
            float baseY = 0f;
            View cur = bouncer;
            while (cur != null && cur != root) {
                baseX += cur.getLeft();
                baseY += cur.getTop();
                ViewParent p = cur.getParent();
                cur = (p instanceof View) ? (View) p : null;
            }
            float baseContentCenterX = baseX + pivotX;
            float baseContentCenterY = baseY + pivotY;

            float desiredCenterX = safeL + safeW * 0.5f;
            float desiredCenterY = safeT + safeH * 0.53f;
            boolean shiftedCutout = (safeL > 0 || safeT > 0 || cutout[2] > 0);
            float dx = (targetScale > 1.02f || targetScale < 0.98f || shiftedCutout) ? (desiredCenterX - baseContentCenterX) : 0f;
            float dy = (targetScale > 1.02f || targetScale < 0.98f || shiftedCutout) ? (desiredCenterY - baseContentCenterY) : 0f;

            disableClipAncestors(bouncer, 4);

            boolean changed = Math.abs(bouncer.getScaleX() - targetScale) > 0.005f
                    || Math.abs(bouncer.getScaleY() - targetScale) > 0.005f
                    || Math.abs(bouncer.getPivotX() - pivotX) > 1.0f
                    || Math.abs(bouncer.getPivotY() - pivotY) > 1.0f;
            if (changed) {
                bouncer.setPivotX(pivotX);
                bouncer.setPivotY(pivotY);
                bouncer.setScaleX(targetScale);
                bouncer.setScaleY(targetScale);
                XposedBridge.log(TAG + "Scaled Cover Bouncer " + bouncer.getClass().getSimpleName()
                        + " content=" + contentW + "x" + contentH + " (box=" + minL + "," + minT
                        + ".." + maxR + "," + maxB + ") -> scale=" + targetScale
                        + " dy=" + Math.round(dy) + " (root=" + rootW + "x" + rootH + ")");
            }
            if (Math.abs(bouncer.getTranslationX() - dx) > 0.8f) {
                bouncer.setTranslationX(dx);
            }
            if (Math.abs(bouncer.getTranslationY() - dy) > 0.8f) {
                bouncer.setTranslationY(dy);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Applies a relative translation delta (dx, dy) on top of Samsung's own base translationX/Y
     * without ever drifting across repeated layout / onPreDraw passes.
     */
    private static void applyZeroDriftOffset(View v, float dx, float dy) {
        float curTx = v.getTranslationX();
        float curTy = v.getTranslationY();
        float[] state = sOffsetTracker.get(v);
        if (state == null) {
            state = new float[] { curTx, curTy, 0f, 0f };
            sOffsetTracker.put(v, state);
        } else {
            // If Samsung changed the view's base translation externally, re-anchor base!
            if (Math.abs(curTx - (state[0] + state[2])) > 0.6f) {
                state[0] = curTx;
            }
            if (Math.abs(curTy - (state[1] + state[3])) > 0.6f) {
                state[1] = curTy;
            }
        }
        float desiredTx = state[0] + dx;
        float desiredTy = state[1] + dy;
        state[2] = dx;
        state[3] = dy;

        if (Math.abs(v.getTranslationX() - desiredTx) > 0.3f) {
            v.setTranslationX(desiredTx);
        }
        if (Math.abs(v.getTranslationY() - desiredTy) > 0.3f) {
            v.setTranslationY(desiredTy);
        }
    }

    private static void disableClipAncestors(View v, int depth) {
        if (v instanceof ViewGroup) {
            disableClip((ViewGroup) v);
        }
        ViewParent p = v.getParent();
        for (int i = 0; i < depth && p instanceof ViewGroup; i++) {
            disableClip((ViewGroup) p);
            p = p.getParent();
        }
    }

    private static void disableClip(ViewGroup vg) {
        // CRITICAL: Only call setClipChildren/setClipToPadding when actually true!
        // Unconditional calls inside onPreDraw() invalidate the parent ViewGroup every frame!
        if (vg.getClipChildren()) {
            vg.setClipChildren(false);
        }
        if (vg.getClipToPadding()) {
            vg.setClipToPadding(false);
        }
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    static boolean isWidgetEditLocked(Context ctx) {
        if (!sWidgetEditLockLoaded && ctx != null) {
            try {
                ContentResolver cr = ctx.getContentResolver();
                if (cr != null) {
                    sWidgetEditLocked = Settings.Secure.getInt(cr, KEY_WIDGET_EDIT_LOCK, 1) != 0;
                    sWidgetEditLockLoaded = true;
                }
            } catch (Throwable ignored) {
            }
        }
        return sWidgetEditLocked;
    }

    static void setWidgetEditLocked(Context ctx, boolean locked) {
        sWidgetEditLocked = locked;
        sWidgetEditLockLoaded = true;
        if (ctx != null) {
            try {
                ContentResolver cr = ctx.getContentResolver();
                if (cr != null) {
                    Settings.Secure.putInt(cr, KEY_WIDGET_EDIT_LOCK, locked ? 1 : 0);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    static boolean toggleWidgetEditLocked(Context ctx) {
        boolean next = !isWidgetEditLocked(ctx);
        setWidgetEditLocked(ctx, next);
        return next;
    }

    private static boolean isBouncerClass(Object o) {
        return o != null && o.getClass().getName()
                .startsWith("com.samsung.android.app.sublauncher.presentation.view.bouncer.");
    }

    /** True if v is the Cover passcode screen root, inside it, or wraps it (up to depth 6). */
    private static boolean isBouncerBlurTarget(View v) {
        if (v == null) return false;
        if (isBouncerClass(v)) return true;
        ViewParent p = v.getParent();
        for (int i = 0; i < 12 && p != null; i++) {
            if (isBouncerClass(p)) return true;
            p = p.getParent();
        }
        return containsBouncerDescendant(v, 0, new int[] { 0 }, false);
    }

    private static boolean hasVisibleBouncerInRoot(View v) {
        if (v == null) return false;
        View root = v.getRootView();
        if (root == null) return false;
        return containsBouncerDescendant(root, 0, new int[] { 0 }, true);
    }

    private static boolean containsBouncerDescendant(View node, int depth, int[] visited, boolean requireVisible) {
        if (node == null || depth > 7 || visited[0] > 90) return false;
        visited[0]++;
        if (isBouncerClass(node)) {
            if (!requireVisible) return true;
            return node.isShown() && node.getAlpha() > 0.01f;
        }
        if (node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            int n = vg.getChildCount();
            for (int i = 0; i < n; i++) {
                if (containsBouncerDescendant(vg.getChildAt(i), depth + 1, visited, requireVisible)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasBouncerContainerAncestor(View v) {
        if (v == null) return false;
        ViewParent p = v.getParent();
        for (int i = 0; i < 8 && p != null; i++) {
            if ("SubLauncherBouncerContainer".equals(p.getClass().getSimpleName())) {
                return true;
            }
            p = p.getParent();
        }
        return false;
    }

    private static boolean isAnyBouncerActuallyShown() {
        synchronized (sTrackedBouncerViews) {
            for (View bv : sTrackedBouncerViews) {
                if (bv != null && bv.isAttachedToWindow() && bv.isShown() && bv.getAlpha() > 0.01f) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isAnyCoverBouncerVisible() {
        return sBouncerOpen;
    }

    private static void applySemBlurInfoRaw(View v, Object blurInfo) {
        if (v == null) return;
        try {
            if (!sSemSetBlurInfoLookedUp) {
                sSemSetBlurInfoLookedUp = true;
                for (Method m : View.class.getMethods()) {
                    if ("semSetBlurInfo".equals(m.getName()) && m.getParameterTypes().length == 1) {
                        sSemSetBlurInfoMethod = m;
                        break;
                    }
                }
            }
            if (sSemSetBlurInfoMethod != null) {
                sReplayingBlur = true;
                try {
                    sSemSetBlurInfoMethod.invoke(v, new Object[] { blurInfo });
                } finally {
                    sReplayingBlur = false;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Pre-builds 24 immutable SemBlurInfo frames (radius 6..150, dark tint 0x04..0x48) ONCE
     * so VSync 60fps open/close animations do zero per-frame reflection or object allocation.
     */
    private static Object[] getBouncerBlurSteps() {
        if (sBouncerBlurStepsBuilt) return sBouncerBlurSteps;
        sBouncerBlurStepsBuilt = true;
        try {
            Class<?> builderCls = Class.forName("android.view.SemBlurInfo$Builder");
            Object[] steps = new Object[BLUR_STEP_COUNT + 1];
            steps[0] = null;
            for (int i = 1; i <= BLUR_STEP_COUNT; i++) {
                float t = i / (float) BLUR_STEP_COUNT;
                int radius = Math.max(4, Math.round(t * 150f));
                int tintAlpha = Math.round(t * 0x48);
                Object builder = XposedHelpers.newInstance(builderCls, Integer.valueOf(0));
                XposedHelpers.callMethod(builder, "setRadius", Integer.valueOf(radius));
                try {
                    XposedHelpers.callMethod(builder, "setBackgroundColor",
                            Integer.valueOf(Color.argb(tintAlpha, 0, 0, 0)));
                } catch (Throwable ignored) {
                }
                steps[i] = XposedHelpers.callMethod(builder, "build");
            }
            sBouncerBlurSteps = steps;
        } catch (Throwable ignored) {
            sBouncerBlurSteps = null;
        }
        return sBouncerBlurSteps;
    }

    /** Picks a single attached target view for the passcode blur (never stacking 2+ blurs). */
    private static View pickSingleBlurTarget(View bouncerView) {
        synchronized (sSavedSubLauncherBlur) {
            for (View v : sSavedSubLauncherBlur.keySet()) {
                if (v != null && v.isAttachedToWindow() && !isBouncerBlurTarget(v)) {
                    return v;
                }
            }
        }
        return bouncerView;
    }

    private static void forceClearAllBouncerBlurAndRestoreOled() {
        sBouncerBlurProgress = 0f;
        sLastAppliedBlurStep = 0;
        View cur = sActiveBlurTargetRef != null ? sActiveBlurTargetRef.get() : null;
        if (cur != null) {
            applySemBlurInfoRaw(cur, null);
        }
        sActiveBlurTargetRef = null;
        synchronized (sTrackedBouncerViews) {
            for (View bv : sTrackedBouncerViews) {
                if (bv != null) {
                    applySemBlurInfoRaw(bv, null);
                }
            }
        }
        synchronized (sSavedSubLauncherBlur) {
            for (View bv : sSavedSubLauncherBlur.keySet()) {
                if (bv != null) {
                    applySemBlurInfoRaw(bv, null);
                }
            }
        }
        synchronized (sTrackedMainViews) {
            for (View mv : sTrackedMainViews) {
                if (mv != null && mv.isAttachedToWindow()) {
                    applyPureOledPageBackdrop(mv);
                }
            }
        }
    }

    private static void setBouncerBlurTargetState(final View bouncerView, final boolean open) {
        if (bouncerView != null) {
            synchronized (sTrackedBouncerViews) {
                sTrackedBouncerViews.add(bouncerView);
            }
        }
        sHandler.removeCallbacks(sBlurCloseWatchdog);

        if (open == sBouncerShowing && open == sBouncerOpen) {
            return;
        }

        // Hand the passcode screen back to Samsung's native blur engine instead of the old
        // custom Choreographer animator (which left the bouncer unblurred on One UI 8.5).
        // While the bouncer is up, the semSetBlurInfo hook passes everything through
        // (sBouncerShowing) and applyPureOledPageBackdrop bails (sBouncerOpen), so the real
        // Gaussian blur of the wallpaper renders. On close, restore pure OLED black pages.
        sBouncerShowing = open;
        sBouncerOpen = open;
        sBouncerBlurAnimRunning = false;
        Choreographer.getInstance().removeFrameCallback(sBlurFrameCb);
        sHandler.post(new Runnable() {
            @Override
            public void run() {
                refreshAllAodNotifBars();
            }
        });

        if (!open) {
            final Runnable reblack = new Runnable() {
                @Override public void run() {
                    synchronized (sTrackedMainViews) {
                        for (View mv : sTrackedMainViews) {
                            if (mv != null && mv.isAttachedToWindow()) {
                                applyPureOledPageBackdrop(mv);
                            }
                        }
                    }
                }
            };
            sHandler.post(reblack);
            sHandler.postDelayed(reblack, 120L);
        }
    }

    private static boolean isInsideSubLauncher(View v) {
        if (v == null) return false;
        String cls = v.getClass().getName();
        if (cls.startsWith("com.samsung.android.app.sublauncher.")
                || cls.startsWith("com.samsung.android.app.facewidget.complication.")) {
            return true;
        }
        ViewParent p = v.getParent();
        for (int i = 0; i < 8 && p != null; i++) {
            String pn = p.getClass().getName();
            if (pn.startsWith("com.samsung.android.app.sublauncher.")) {
                return true;
            }
            p = p.getParent();
        }
        return false;
    }

    private static void setBlack(View v) {
        android.graphics.drawable.Drawable bg = v.getBackground();
        if (bg instanceof android.graphics.drawable.ColorDrawable
                && ((android.graphics.drawable.ColorDrawable) bg).getColor() == Color.BLACK) return;
        v.setBackgroundColor(Color.BLACK);
    }

    private static void applyPureOledPageBackdrop(View mainView) {
        try {
            synchronized (sTrackedMainViews) {
                sTrackedMainViews.add(mainView);
            }
            if (sBouncerOpen || sBouncerBlurAnimRunning || hasVisibleBouncerInRoot(mainView)) {
                return;
            }
            clearSemBlurInfo(mainView);
            setBlack(mainView);
            View root = mainView.getRootView();
            if (root != null) {
                clearSemBlurInfo(root);
                setBlack(root);
            }
            if (mainView instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) mainView;
                int count = vg.getChildCount();
                for (int i = 0; i < count; i++) {
                    View ch = vg.getChildAt(i);
                    if (ch != null && ch.getClass() == View.class) {
                        clearSemBlurInfo(ch);
                        if (i == 0) {
                            // Full-screen backdrop behind page cards: pure OLED black (no Gaussian blur/grey)
                            setBlack(ch);
                        } else {
                            // Overlay blur/dim scrims: transparent so page transitions stay pure OLED black
                            stripViewBackdrop(ch);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static String swapShortcutToBottomLeft(String json) {
        if (json == null || !json.contains("\"shortcut\"")) return null;
        try {
            JSONArray arr = new JSONArray(json);
            int shortcutIdx = -1;
            int leftIdx = -1;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String uri = o.optString("uri", "");
                int x = o.optInt("x", -1);
                int y = o.optInt("y", -1);
                if ("shortcut".equals(uri) && y == 2 && x == 3) {
                    shortcutIdx = i;
                } else if (y == 2 && x == 0 && o.optInt("width", 1) == 1 && o.optInt("height", 1) == 1) {
                    leftIdx = i;
                }
            }
            if (shortcutIdx < 0) return null;
            arr.getJSONObject(shortcutIdx).put("x", 0);
            if (leftIdx >= 0) {
                arr.getJSONObject(leftIdx).put("x", 3);
            }
            return arr.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String toChineseNum(int n) {
        if (n <= 0) return "";
        if (n < 10) return CN_DIGITS[n];
        if (n == 10) return "\u5341";
        if (n < 20) return "\u5341" + CN_DIGITS[n - 10];
        int tens = n / 10;
        int ones = n % 10;
        return CN_DIGITS[tens] + "\u5341" + (ones == 0 ? "" : CN_DIGITS[ones]);
    }

    private static String formatChineseDate2Lines() {
        try {
            Class<?> ccCls = Class.forName("android.icu.util.ChineseCalendar");
            Object cc = ccCls.getDeclaredConstructor().newInstance();
            int fMonth = ccCls.getField("MONTH").getInt(null);
            int fDay = ccCls.getField("DAY_OF_MONTH").getInt(null);
            int fLeap = ccCls.getField("IS_LEAP_MONTH").getInt(null);
            Method getM = ccCls.getMethod("get", int.class);
            int lunarMonth = ((Integer) getM.invoke(cc, fMonth)) + 1;
            int lunarDay = (Integer) getM.invoke(cc, fDay);
            int isLeap = (Integer) getM.invoke(cc, fLeap);
            String mStr = (isLeap != 0 ? "\u95F0" : "") + toChineseNum(lunarMonth) + "\u6708";
            String dStr = toChineseNum(lunarDay) + "\u65E5";
            return mStr + "\n" + dStr;
        } catch (Throwable ignored) {
            Calendar cal = Calendar.getInstance();
            int month = cal.get(Calendar.MONTH) + 1;
            int day = cal.get(Calendar.DAY_OF_MONTH);
            return toChineseNum(month) + "\u6708\n" + toChineseNum(day) + "\u65E5";
        }
    }

    private static boolean hasDescendantEntryName(View node, String target, int depth) {
        if (node == null || depth > 10) return false;
        if (target.equals(getResourceEntryNameSafe(node))) return true;
        if (node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            int n = vg.getChildCount();
            for (int i = 0; i < n; i++) {
                if (hasDescendantEntryName(vg.getChildAt(i), target, depth + 1)) return true;
            }
        }
        return false;
    }

    private static void ensureHomeClockChineseDate(View compContainer) {
        if (!(compContainer instanceof FrameLayout)) return;
        try {
            // Only attach to the stock Cover Home 2x1 Clock+Date widget (has BOTH common_hourMin and common_date)
            if (!hasDescendantEntryName(compContainer, "common_hourMin", 0)
                    || !hasDescendantEntryName(compContainer, "common_date", 0)) {
                return;
            }
            FrameLayout fl = (FrameLayout) compContainer;
            View existing = fl.findViewWithTag(CN_DATE_TAG);
            TextView tv;
            if (existing instanceof TextView) {
                tv = (TextView) existing;
            } else {
                Context ctx = fl.getContext();
                tv = new TextView(ctx);
                tv.setTag(CN_DATE_TAG);
                tv.setClickable(false);
                tv.setFocusable(false);
                tv.setTextColor(0xD8FFFFFF);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
                tv.setIncludeFontPadding(false);
                tv.setMaxLines(2);
                tv.setLineSpacing(0f, 0.90f);
                tv.setGravity(Gravity.END | Gravity.TOP);
                tv.setLetterSpacing(0.01f);
                tv.setShadowLayer(2f, 0f, 1f, 0x66000000);
                try {
                    tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, 600, false));
                } catch (Throwable ignored) {
                    tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                }
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT);
                lp.gravity = Gravity.TOP | Gravity.END;
                lp.topMargin = 14;
                lp.rightMargin = 14;
                fl.addView(tv, lp);
            }
            String text = formatChineseDate2Lines();
            if (!text.equals(tv.getText() != null ? tv.getText().toString() : "")) {
                tv.setText(text);
            }
            // bringToFront() always requests a layout, and every layout triggers a rescan that lands
            // back here. Unconditional, that was an endless full relayout about six times a second.
            if (fl.indexOfChild(tv) != fl.getChildCount() - 1) {
                tv.bringToFront();
            }
        } catch (Throwable ignored) {
        }
    }

    /** Returns { left, top, right, bottom } cutout clearance in px for Display 1 at current rotation. */
    private static int[] getCoverCutoutInsetsPx(View v) {
        return CoverGeometry.insets(v != null ? v.getContext() : null);
    }

    private static View findNowBarRootContainer(View mediaCard) {
        if (mediaCard == null) return null;
        View cur = mediaCard;
        View prev = mediaCard;
        for (int i = 0; i < 10 && cur != null; i++) {
            String name = getResourceEntryNameSafe(cur);
            if ("sublauncher_nowbar_root_container".equals(name)) {
                return cur;
            }
            String simple = cur.getClass().getSimpleName();
            if ("SubLauncherNowBarRootview".equals(simple) || "SubLauncherNowBarMainview".equals(simple)) {
                return prev;
            }
            ViewParent p = cur.getParent();
            prev = cur;
            cur = (p instanceof View) ? (View) p : null;
        }
        return null;
    }

    private static View findNowBarCanvasRoot(View from) {
        View cur = from;
        for (int i = 0; i < 12 && cur != null; i++) {
            String simple = cur.getClass().getSimpleName();
            if ("SubLauncherNowBarRootview".equals(simple) || "SubLauncherNowBarMainview".equals(simple)) {
                return cur;
            }
            ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        return from != null ? from.getRootView() : null;
    }

    private static View getNowBarMediaCardContainer(View mediaCard) {
        if (mediaCard == null) return null;
        try {
            Object cv = XposedHelpers.callMethod(mediaCard, "getCardViewContainer");
            if (cv instanceof View) return (View) cv;
        } catch (Throwable ignored) {
        }
        return mediaCard;
    }

    private static boolean isNowBarMediaCardLayoutExpanded(View mediaCard) {
        if (mediaCard == null) return false;
        try {
            Object st = XposedHelpers.callMethod(mediaCard, "getCardState");
            if (st instanceof Integer && ((Integer) st).intValue() == 0) {
                View cv0 = getNowBarMediaCardContainer(mediaCard);
                if (cv0 == null || cv0.getHeight() < 420) return false;
            }
        } catch (Throwable ignored) {
        }
        View cv = getNowBarMediaCardContainer(mediaCard);
        if (cv == null || cv.getWidth() < 480 || cv.getHeight() < 420) return false;
        try {
            Object expRoot = XposedHelpers.callMethod(mediaCard, "getExpandContentRootView");
            if (expRoot instanceof View) {
                return ((View) expRoot).getVisibility() == View.VISIBLE;
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    private static void resetViewTransformClean(View v) {
        if (v == null) return;
        if (Math.abs(v.getScaleX() - 1f) > 0.002f) v.setScaleX(1f);
        if (Math.abs(v.getScaleY() - 1f) > 0.002f) v.setScaleY(1f);
        if (Math.abs(v.getTranslationX()) > 0.3f) v.setTranslationX(0f);
        if (Math.abs(v.getTranslationY()) > 0.3f) v.setTranslationY(0f);
        try {
            v.resetPivot();
        } catch (Throwable ignored) {
        }
    }

    private static void resetZeroMarginsIfDirty(View v) {
        if (v == null) return;
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            boolean dirty = mlp.leftMargin != 0 || mlp.topMargin != 0
                    || mlp.rightMargin != 0 || mlp.bottomMargin != 0
                    || mlp.getMarginStart() != 0 || mlp.getMarginEnd() != 0;
            if (dirty) {
                mlp.leftMargin = 0;
                mlp.topMargin = 0;
                mlp.rightMargin = 0;
                mlp.bottomMargin = 0;
                mlp.setMarginStart(0);
                mlp.setMarginEnd(0);
                v.setLayoutParams(mlp);
            }
        }
    }

    private static void cancelNowBarSpringAnimations(View mediaCard) {
        if (mediaCard == null) return;
        String[] springFields = { "b1", "c1", "d1", "e1", "f1", "i1" };
        for (String f : springFields) {
            try {
                Object anim = XposedHelpers.getObjectField(mediaCard, f);
                if (anim != null) {
                    XposedHelpers.callMethod(anim, "d");
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void resetNowBarContainer(View rc) {
        if (rc == null) return;
        float shift = nowBarNotchShift(rc);
        if (shift > 0f && Math.abs(rc.getTranslationX() - shift) <= 0.5f
                && Math.abs(rc.getTranslationY()) <= 0.3f && Math.abs(rc.getScaleX() - 1f) <= 0.002f) return;
        resetViewTransformClean(rc);
        if (shift > 0f) rc.setTranslationX(shift);
    }

    /** The music pill lives bottom-left, which is where the cameras are in one sideways rotation. */
    private static float nowBarNotchShift(View rc) {
        return coverWindowSafeInsets(rc)[0];
    }

    /**
     * Ensures the collapsed Cover Home music pill sits at its exact native bottom-left position
     * after returning from the expanded media player or launching/returning from any widget/app.
     *
     * Fixes:
     *  1. Stale pivotX/Y (350,339) or scale/tx/ty left on sublauncher_nowbar_root_container.
     *  2. Samsung's collapse SpringAnimations (c1/d1/f1 on stack_background_cardview U0)
     *     overwriting U0 tx/ty/scale after e1/Zs1 ends on 1188x1142 displays.
     *  3. Negative margins (-28,-42) left on cardViewContainer or marginStart (+28) left on
     *     normalContentRootView when a collapse transition is interrupted by launching an app.
     */
    private static void sanitizeCollapsedNowBar(View mediaCard, View rc) {
        if (rc != null) {
            resetNowBarContainer(rc);
            if (rc instanceof ViewGroup) {
                ViewGroup rvg = (ViewGroup) rc;
                for (int i = 0; i < rvg.getChildCount(); i++) {
                    View ch = rvg.getChildAt(i);
                    if (ch != null && "sublauncher_nowbar_card_container".equals(getResourceEntryNameSafe(ch))) {
                        resetViewTransformClean(ch);
                    }
                }
            }
        }
        if (mediaCard == null) return;
        if (isNowBarMediaCardLayoutExpanded(mediaCard)) return;

        // Cancel any lingering collapse SpringAnimations (c1/d1/f1) so they cannot re-shift U0/r1
        cancelNowBarSpringAnimations(mediaCard);

        resetViewTransformClean(mediaCard);

        View cv = getNowBarMediaCardContainer(mediaCard);
        if (cv != null && cv != mediaCard) {
            resetViewTransformClean(cv);
            resetZeroMarginsIfDirty(cv);
        }

        try {
            Object normObj = XposedHelpers.callMethod(mediaCard, "getNormalContentRootView");
            if (normObj instanceof View) {
                View normV = (View) normObj;
                resetViewTransformClean(normV);
                resetZeroMarginsIfDirty(normV);
                if (normV.getVisibility() != View.VISIBLE) {
                    normV.setVisibility(View.VISIBLE);
                }
                if (normV.getAlpha() < 0.99f) {
                    normV.setAlpha(1f);
                }
            }
        } catch (Throwable ignored) {
        }

        // Reset stack_background_cardview (U0) and normal_content_childview (r1)
        try {
            Object u0 = XposedHelpers.getObjectField(mediaCard, "U0");
            if (u0 instanceof View) {
                resetViewTransformClean((View) u0);
            }
        } catch (Throwable ignored) {
        }
        try {
            Object r1 = XposedHelpers.getObjectField(mediaCard, "r1");
            if (r1 instanceof View) {
                resetViewTransformClean((View) r1);
            }
        } catch (Throwable ignored) {
        }

        // Also keep SubLauncherNowBarCardStackView clean when awake (never disturb AOD burn-in shift)
        try {
            ViewParent p = mediaCard.getParent();
            if (p instanceof View && "SubLauncherNowBarCardStackView".equals(p.getClass().getSimpleName())) {
                View stack = (View) p;
                if (Math.abs(stack.getScaleX() - 1f) > 0.002f) stack.setScaleX(1f);
                if (Math.abs(stack.getScaleY() - 1f) > 0.002f) stack.setScaleY(1f);
                if (!isCoverDozing(stack, 1f)) {
                    if (Math.abs(stack.getTranslationX()) > 0.3f) stack.setTranslationX(0f);
                    if (Math.abs(stack.getTranslationY()) > 0.3f) stack.setTranslationY(0f);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void applyNowBarProgress(View rc, float p) {
        if (rc == null) return;
        if (p <= 0.001f) {
            resetNowBarContainer(rc);
            return;
        }
        if (Math.abs(rc.getPivotX() - sNowBarTargetPivotX) > 0.5f) {
            rc.setPivotX(sNowBarTargetPivotX);
        }
        if (Math.abs(rc.getPivotY() - sNowBarTargetPivotY) > 0.5f) {
            rc.setPivotY(sNowBarTargetPivotY);
        }
        float s = 1f + (sNowBarTargetScale - 1f) * p;
        rc.setScaleX(s);
        rc.setScaleY(s);
        rc.setTranslationX(sNowBarTargetTx * p + nowBarNotchShift(rc) * (1f - p));
        rc.setTranslationY(sNowBarTargetTy * p);
    }

    private static boolean computeNowBarExpandTargets(View mediaCard, View rc, View canvas) {
        if (mediaCard == null || rc == null || canvas == null) return false;
        View cv = getNowBarMediaCardContainer(mediaCard);
        if (cv == null) return false;
        int cw = cv.getWidth();
        int ch = cv.getHeight();
        int canvasW = canvas.getWidth();
        int canvasH = canvas.getHeight();
        if (cw < 480 || ch < 420 || canvasW < 600 || canvasH < 600) return false;

        // Walk layout offsets from cardView up to rootContainer (ignores scale/translation feedback loops)
        float relLeft = 0f;
        float relTop = 0f;
        View cur = cv;
        boolean reachedRc = false;
        for (int i = 0; i < 10 && cur != null; i++) {
            if (cur == rc) {
                reachedRc = true;
                break;
            }
            relLeft += cur.getLeft();
            relTop += cur.getTop();
            ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        if (!reachedRc) return false;

        // Walk layout offsets from rootContainer up to full-screen canvasRoot
        float rcLeft = 0f;
        float rcTop = 0f;
        cur = rc;
        for (int i = 0; i < 6 && cur != null && cur != canvas; i++) {
            rcLeft += cur.getLeft();
            rcTop += cur.getTop();
            ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }

        float cardInRcX = relLeft + cw * 0.5f;
        float cardInRcY = relTop + ch * 0.5f;
        float cardInCanvasX = rcLeft + cardInRcX;
        float cardInCanvasY = rcTop + cardInRcY;

        float sx = canvasW / (float) cw;
        float sy = canvasH / (float) ch;
        float minS = Math.min(sx, sy);
        float maxS = Math.max(sx, sy);
        // Uniform scale covering all 4 edges cleanly (keeps album art & buttons 100% circular, zero black strips)
        float scale = Math.min(maxS, minS * 1.04f);
        if (scale < 1.02f) scale = 1.0f;
        if (scale > 2.2f) scale = 2.2f;

        sNowBarTargetPivotX = cardInRcX;
        sNowBarTargetPivotY = cardInRcY;
        sNowBarTargetScale = scale;
        sNowBarTargetTx = (canvasW * 0.5f) - cardInCanvasX;
        sNowBarTargetTy = (canvasH * 0.5f) - cardInCanvasY;

        disableClipAncestors(cv, 6);
        return true;
    }

    private static void ensureNowBarLayoutWatchers(final View mediaCard, final View rc) {
        final View cv = getNowBarMediaCardContainer(mediaCard);
        View.OnLayoutChangeListener listener = new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                    int ol, int ot, int or, int ob) {
                if (l == ol && t == ot && r == or && b == ob) return;
                View mc = sNowBarMediaCardRef != null ? sNowBarMediaCardRef.get() : mediaCard;
                View rootC = sNowBarRootContRef != null ? sNowBarRootContRef.get() : rc;
                if (mc == null || rootC == null || !rootC.isAttachedToWindow()) return;
                if (sNowBarMediaExpanded) {
                    View canvas = findNowBarCanvasRoot(rootC);
                    if (computeNowBarExpandTargets(mc, rootC, canvas)) {
                        if (!sNowBarAnimRunning && sNowBarProgress < 0.99f) {
                            startNowBarAnimation(rootC, true);
                        } else if (!sNowBarAnimRunning) {
                            applyNowBarProgress(rootC, 1f);
                        }
                    } else if (!isNowBarMediaCardLayoutExpanded(mc) && !sNowBarViProcessing) {
                        // Card collapsed without going through u(false): clear stale expand state immediately
                        sNowBarMediaExpanded = false;
                        sNowBarAnimRunning = false;
                        Choreographer.getInstance().removeFrameCallback(sNowBarFrameCb);
                        sNowBarProgress = 0f;
                        sanitizeCollapsedNowBar(mc, rootC);
                    }
                } else {
                    View cardV = getNowBarMediaCardContainer(mc);
                    if (!sNowBarAnimRunning || (cardV != null && cardV.getHeight() > 0 && cardV.getHeight() < 350)) {
                        sNowBarAnimRunning = false;
                        Choreographer.getInstance().removeFrameCallback(sNowBarFrameCb);
                        sNowBarProgress = 0f;
                        resetNowBarContainer(rootC);
                        if (!sNowBarViProcessing && !isNowBarMediaCardLayoutExpanded(mc)) {
                            sanitizeCollapsedNowBar(mc, rootC);
                        }
                    }
                }
            }
        };
        if (rc != null && sHookedNowBarViews.add(rc)) {
            rc.addOnLayoutChangeListener(listener);
        }
        if (cv != null && sHookedNowBarViews.add(cv)) {
            cv.addOnLayoutChangeListener(listener);
        }
    }

    private static void startNowBarAnimation(View rc, boolean expand) {
        if (rc == null || !rc.isAttachedToWindow()) return;
        Choreographer.getInstance().removeFrameCallback(sNowBarFrameCb);
        sNowBarAnimFrom = sNowBarProgress;
        sNowBarAnimTo = expand ? 1.0f : 0.0f;
        long baseMs = expand ? 260L : 200L;
        long durMs = Math.max(50L, Math.round(baseMs * Math.abs(sNowBarAnimTo - sNowBarAnimFrom)));
        sNowBarAnimDurNs = durMs * 1_000_000L;
        sNowBarAnimStartNs = 0L;
        sNowBarAnimRunning = true;
        Choreographer.getInstance().postFrameCallback(sNowBarFrameCb);
    }

    private static void onNowBarMediaExpandChanged(final View mediaCard, final boolean expand) {
        if (mediaCard == null) return;
        sHandler.removeCallbacks(sNowBarCollapseGuard);
        sHandler.removeCallbacks(sNowBarPostCollapseSanitize);
        sNowBarMediaCardRef = new WeakReference<>(mediaCard);
        final View rc = findNowBarRootContainer(mediaCard);
        if (rc != null) {
            sNowBarRootContRef = new WeakReference<>(rc);
            ensureNowBarLayoutWatchers(mediaCard, rc);
        }

        sNowBarMediaExpanded = expand;
        if (expand) {
            if (rc == null) return;
            View canvas = findNowBarCanvasRoot(rc);
            if (computeNowBarExpandTargets(mediaCard, rc, canvas)) {
                XposedBridge.log(TAG + "NowBar Media expand -> scale=" + sNowBarTargetScale
                        + " tx=" + Math.round(sNowBarTargetTx) + " ty=" + Math.round(sNowBarTargetTy)
                        + " pivot=" + Math.round(sNowBarTargetPivotX) + "," + Math.round(sNowBarTargetPivotY));
                startNowBarAnimation(rc, true);
            } else {
                // LayoutParams were just updated to 708x678; compute & start on next layout frame (~16ms)
                rc.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!sNowBarMediaExpanded || !rc.isAttachedToWindow()) return;
                        View canvasNow = findNowBarCanvasRoot(rc);
                        if (computeNowBarExpandTargets(mediaCard, rc, canvasNow)) {
                            XposedBridge.log(TAG + "NowBar Media expand(post) -> scale=" + sNowBarTargetScale
                                    + " tx=" + Math.round(sNowBarTargetTx) + " ty=" + Math.round(sNowBarTargetTy)
                                    + " pivot=" + Math.round(sNowBarTargetPivotX) + "," + Math.round(sNowBarTargetPivotY));
                            startNowBarAnimation(rc, true);
                        }
                    }
                });
            }
        } else {
            View targetRc = rc != null ? rc : (sNowBarRootContRef != null ? sNowBarRootContRef.get() : null);
            if (targetRc != null && targetRc.isAttachedToWindow() && sNowBarProgress > 0.01f) {
                startNowBarAnimation(targetRc, false);
                sHandler.postDelayed(sNowBarCollapseGuard, 260L);
                sHandler.postDelayed(sNowBarPostCollapseSanitize, 580L);
            } else {
                sNowBarAnimRunning = false;
                Choreographer.getInstance().removeFrameCallback(sNowBarFrameCb);
                sNowBarProgress = 0f;
                if (targetRc != null) {
                    resetNowBarContainer(targetRc);
                }
                if (!sNowBarViProcessing && !isNowBarMediaCardLayoutExpanded(mediaCard)) {
                    sanitizeCollapsedNowBar(mediaCard, targetRc);
                } else {
                    sHandler.postDelayed(sNowBarPostCollapseSanitize, 580L);
                }
            }
        }
    }

    private static void syncNowBarMediaCardState(View mediaCard) {
        if (mediaCard == null) return;
        View rc = findNowBarRootContainer(mediaCard);
        if (rc == null) return;
        sNowBarMediaCardRef = new WeakReference<>(mediaCard);
        sNowBarRootContRef = new WeakReference<>(rc);
        ensureNowBarLayoutWatchers(mediaCard, rc);

        if (isNowBarMediaCardLayoutExpanded(mediaCard)) {
            sNowBarMediaExpanded = true;
            View canvas = findNowBarCanvasRoot(rc);
            if (computeNowBarExpandTargets(mediaCard, rc, canvas)) {
                if (!sNowBarAnimRunning) {
                    sNowBarProgress = 1f;
                    applyNowBarProgress(rc, 1f);
                }
            }
        } else if (!sNowBarViProcessing) {
            // Card layout is collapsed and not animating: always clear any stale expanded flag/transform
            sNowBarMediaExpanded = false;
            sNowBarAnimRunning = false;
            Choreographer.getInstance().removeFrameCallback(sNowBarFrameCb);
            sNowBarProgress = 0f;
            sanitizeCollapsedNowBar(mediaCard, rc);
        }
    }

    private static String getResourceEntryNameSafe(View v) {
        int id = v.getId();
        if (id == View.NO_ID || id == 0) return null;
        String cached = sResNameCache.get(id);
        if (cached != null) {
            return cached.isEmpty() ? null : cached;
        }
        try {
            Resources res = v.getResources();
            if (res != null) {
                String name = res.getResourceEntryName(id);
                sResNameCache.put(id, name != null ? name : "");
                return name;
            }
        } catch (Throwable ignored) {
            sResNameCache.put(id, "");
        }
        return null;
    }

    // =========================================================================
    // Persistent Animated AOD Notification Badges (App Logo + Count under Clock)
    // =========================================================================

    private static boolean isIgnoredAodNotifPkg(String pkg) {
        if (TextUtils.isEmpty(pkg)) return true;
        return "android".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "com.samsung.android.app.aodservice".equals(pkg);
    }

    /**
     * Called when Keyguard locks (or screen turns off into a lock session): starts a clean lock
     * session at count=0 and snapshots existing pre-lock notifications so ONLY notifications
     * arriving from THIS lock moment onward are shown and counted.
     */
    public static void onDeviceLocked(final Context ctx) {
        sHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (sDeviceLocked) {
                        // Already inside the current lock session: preserve accumulated notifications!
                        refreshAllAodNotifBars();
                        return;
                    }
                    sDeviceLocked = true;
                    sLockSessionStartMs = System.currentTimeMillis();
                    sLockedNotifs.clear();
                    sPreLockKeyPostTimes.clear();
                    try {
                        Map<String, Long> snap = CoverNotificationShade.snapshotNotificationPostTimes();
                        if (snap != null) sPreLockKeyPostTimes.putAll(snap);
                    } catch (Throwable ignored) {
                    }
                    sAodNotifGen++;
                    refreshAllAodNotifBars();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /**
     * Called when a notification arrives or updates while locked / on AOD.
     * Counts ONLY notifications arriving since THIS lock moment (sLockSessionStartMs) and
     * persists them across the current lock session until unlock.
     */
    public static void onLockedNotificationArrived(
            final Context ctx, final String pkg, final String notifKey, final long postTimeMs) {
        if (isIgnoredAodNotifPkg(pkg)) return;
        final long arrivalWallMs = System.currentTimeMillis();
        sHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean lockedOrDozing = sDeviceLocked
                            || sAodShowState
                            || !sInteractive
                            || sCoverDisplayState == Display.STATE_DOZE
                            || sCoverDisplayState == Display.STATE_DOZE_SUSPEND
                            || CoverNotificationShade.isLockedNow(ctx);
                    if (!lockedOrDozing) return;

                    if (!sDeviceLocked) {
                        sDeviceLocked = true;
                        sLockSessionStartMs = arrivalWallMs - 500L;
                        sLockedNotifs.clear();
                        sPreLockKeyPostTimes.clear();
                        try {
                            Map<String, Long> snap = CoverNotificationShade.snapshotNotificationPostTimes();
                            if (snap != null) sPreLockKeyPostTimes.putAll(snap);
                        } catch (Throwable ignored) {
                        }
                        if (!TextUtils.isEmpty(notifKey)) {
                            sPreLockKeyPostTimes.remove(notifKey);
                        }
                    }

                    long effPostMs = postTimeMs > 0L ? postTimeMs : arrivalWallMs;
                    // Strictly ignore notifications posted BEFORE this lock session started
                    if (postTimeMs > 0L && postTimeMs < sLockSessionStartMs) {
                        return;
                    }
                    String keyId = !TextUtils.isEmpty(notifKey) ? notifKey : (pkg + "#" + effPostMs);
                    Long preLockTime = sPreLockKeyPostTimes.get(keyId);
                    if (preLockTime != null && effPostMs <= preLockTime.longValue()) {
                        return;
                    }

                    long now = SystemClock.uptimeMillis();
                    AodNotifEntry e = sLockedNotifs.get(pkg);
                    boolean changed = false;
                    if (e == null) {
                        e = new AodNotifEntry(pkg);
                        e.arrivedKeyTimes.put(keyId, Long.valueOf(effPostMs));
                        e.count = 1;
                        e.lastArrivedMs = now;
                        e.animType = 1; // New app pop-in animation
                        e.animSeq = ++sAodAnimSeqCounter;
                        sLockedNotifs.put(pkg, e);
                        changed = true;
                    } else {
                        Long prevKeyPost = e.arrivedKeyTimes.get(keyId);
                        if (prevKeyPost == null) {
                            e.arrivedKeyTimes.put(keyId, Long.valueOf(effPostMs));
                            e.count += 1;
                            e.lastArrivedMs = now;
                            e.animType = 2; // Count-bump pulse animation
                            e.animSeq = ++sAodAnimSeqCounter;
                            changed = true;
                        } else if (effPostMs > prevKeyPost.longValue()) {
                            // Strictly newer message posted into the same conversation key
                            e.arrivedKeyTimes.put(keyId, Long.valueOf(effPostMs));
                            e.count += 1;
                            e.lastArrivedMs = now;
                            e.animType = 2;
                            e.animSeq = ++sAodAnimSeqCounter;
                            changed = true;
                        }
                    }

                    if (changed) {
                        sAodNotifGen++;
                        refreshAllAodNotifBars();
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /**
     * Called the exact moment the user unlocks the device: fades out and clears persisted AOD badges.
     */
    public static void onDeviceUnlocked() {
        sHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    sDeviceLocked = false;
                    sLockSessionStartMs = 0L;
                    boolean hadAny = !sLockedNotifs.isEmpty();
                    sLockedNotifs.clear();
                    sPreLockKeyPostTimes.clear();
                    sAodNotifGen++;
                    if (hadAny) {
                        fadeOutAllAodNotifBars();
                    } else {
                        refreshAllAodNotifBars();
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static boolean isClockCurrentlyDozing(View clockContainer) {
        if (clockContainer == null) return false;
        if (NAME_AOD_CLOCK_CONTAINER.equals(getResourceEntryNameSafe(clockContainer))) {
            return true;
        }
        float innerChildScale = 1.0f;
        if (clockContainer instanceof ViewGroup && ((ViewGroup) clockContainer).getChildCount() == 1) {
            View child = ((ViewGroup) clockContainer).getChildAt(0);
            if (child != null) {
                float cs = Math.min(child.getScaleX(), child.getScaleY());
                if (cs > 0.25f && cs < 0.99f) innerChildScale = cs;
            }
        }
        return isCoverDozing(clockContainer, innerChildScale);
    }

    private static FrameLayout findAodOverlayHost(View clockContainer) {
        if (clockContainer == null) return null;
        FrameLayout best = null;
        ViewParent p = clockContainer.getParent();
        while (p instanceof View) {
            if (p instanceof FrameLayout) {
                best = (FrameLayout) p;
            }
            p = p.getParent();
        }
        return best;
    }

    private static boolean getVisualRectInAncestor(View target, View ancestor, RectF out) {
        if (target == null || ancestor == null) return false;
        int w = target.getWidth();
        int h = target.getHeight();
        if (w <= 0 || h <= 0) return false;
        out.set(0f, 0f, w, h);
        View v = target;
        int guard = 0;
        while (v != null && v != ancestor && guard < 24) {
            v.getMatrix().mapRect(out);
            out.offset(v.getLeft() - v.getScrollX(), v.getTop() - v.getScrollY());
            ViewParent vp = v.getParent();
            if (!(vp instanceof View)) return false;
            v = (View) vp;
            guard++;
        }
        return v == ancestor;
    }

    private static void accumulateClockTextBounds(View node, View host, RectF acc, boolean[] hasAny) {
        if (node == null || node.getVisibility() != View.VISIBLE || node.getAlpha() < 0.05f) return;
        if (node instanceof TextView) {
            CharSequence txt = ((TextView) node).getText();
            if (txt != null && txt.length() > 0 && node.getWidth() > 0 && node.getHeight() > 0) {
                if (getVisualRectInAncestor(node, host, sScratchNodeRect)) {
                    // Ignore tiny peripheral corner text far from clock height or degenerate rects
                    if (sScratchNodeRect.height() >= 10f && sScratchNodeRect.width() >= 6f) {
                        if (!hasAny[0]) {
                            acc.set(sScratchNodeRect);
                            hasAny[0] = true;
                        } else {
                            acc.union(sScratchNodeRect);
                        }
                    }
                }
            }
            return;
        }
        if (node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            int n = vg.getChildCount();
            for (int i = 0; i < n; i++) {
                accumulateClockTextBounds(vg.getChildAt(i), host, acc, hasAny);
            }
        }
    }

    private static int[] getCoverCutoutInsetsLocal(Context ctx) {
        return CoverGeometry.insets(ctx);
    }

    /**
     * Hot-path position & visibility sync called from applyClockContainerTransform (onPreDraw safe:
     * performs ZERO view-hierarchy mutations and ZERO requestLayout calls directly).
     */
    private static void syncAodNotifBarOnDraw(View clockContainer, boolean dozing, HomeAodConfig cfg) {
        FrameLayout host = findAodOverlayHost(clockContainer);
        if (host == null) return;
        int hostW = host.getWidth();
        int hostH = host.getHeight();
        if (hostW <= 0 || hostH <= 0) return;

        View existing = host.findViewWithTag(AOD_NOTIF_BAR_TAG);
        // Show ONLY on AOD (just the clock, never overlapping the awake Cover Home widgets!)
        boolean shouldShow = dozing
                && sDeviceLocked
                && !sLockedNotifs.isEmpty()
                && !sBouncerShowing
                && !sNowBarMediaExpanded
                && clockContainer.isAttachedToWindow()
                && clockContainer.isShown();

        if (!shouldShow) {
            if (existing != null && existing.getVisibility() != View.GONE) {
                if (!dozing) {
                    cancelBadgeAnim(existing);
                }
                if (!sActiveBadgeAnims.containsKey(existing)) {
                    existing.setVisibility(View.GONE);
                }
            }
            return;
        }

        // Compute visual rect of the clock digits/date inside hostRoot
        boolean[] hasText = new boolean[] { false };
        sScratchClockRect.setEmpty();
        accumulateClockTextBounds(clockContainer, host, sScratchClockRect, hasText);
        if (!hasText[0]) {
            if (!getVisualRectInAncestor(clockContainer, host, sScratchClockRect)) {
                return;
            }
        }

        // Hide cleanly if user swiped horizontally away from the clock page (e.g., to notifications/apps)
        float cx = sScratchClockRect.centerX();
        if (cx < hostW * 0.16f || cx > hostW * 0.84f) {
            if (existing != null && existing.getVisibility() != View.GONE) {
                existing.setVisibility(View.GONE);
            }
            return;
        }

        // Queue one-shot rebuild off onPreDraw if bar is missing or notification generation changed
        Integer renderedGen = existing != null ? sBarRenderedGen.get(existing) : null;
        if (existing == null || renderedGen == null || renderedGen.intValue() != sAodNotifGen) {
            if (!sAodNotifRebuildQueued) {
                sAodNotifRebuildQueued = true;
                sHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        sAodNotifRebuildQueued = false;
                        refreshAllAodNotifBars();
                    }
                });
            }
            if (existing == null) return;
        }

        if (existing.getVisibility() != View.VISIBLE) {
            existing.setVisibility(View.VISIBLE);
        }

        float d = getDensity(clockContainer);
        int[] cut = getCoverCutoutInsetsLocal(clockContainer.getContext());
        float barH = existing.getHeight() > 0 ? existing.getHeight() : (76f * d);
        float gapPx = 16f * d;
        float desiredY = sScratchClockRect.bottom + gapPx;
        float minY = Math.max(cut[1] + 40f * d, hostH * 0.40f);
        float maxY = Math.max(minY, hostH - cut[3] - barH - 14f * d);
        float targetY = Math.max(minY, Math.min(maxY, desiredY));
        float targetX = (cut[0] - cut[2]) * 0.5f;

        if (Math.abs(existing.getTranslationY() - targetY) > 0.75f) {
            existing.setTranslationY(targetY);
        }
        if (Math.abs(existing.getTranslationX() - targetX) > 0.75f) {
            existing.setTranslationX(targetX);
        }

        float targetAlpha = (dozing && cfg != null && cfg.aodOpacityPct < 100)
                ? Math.max(0.25f, cfg.aodOpacityPct / 100f)
                : 1.0f;
        if (!sActiveBadgeAnims.containsKey(existing) && Math.abs(existing.getAlpha() - targetAlpha) > 0.02f) {
            existing.setAlpha(targetAlpha);
        }
    }

    private static void refreshAllAodNotifBars() {
        List<View> clocks;
        synchronized (sTrackedClockContainers) {
            clocks = new ArrayList<>(sTrackedClockContainers);
        }
        Set<FrameLayout> visitedHosts = new HashSet<>();
        for (View cc : clocks) {
            if (cc == null || !cc.isAttachedToWindow()) continue;
            FrameLayout host = findAodOverlayHost(cc);
            if (host == null || !visitedHosts.add(host)) continue;
            rebuildOrUpdateAodNotifBar(host, cc);
        }
    }

    private static void fadeOutAllAodNotifBars() {
        List<View> clocks;
        synchronized (sTrackedClockContainers) {
            clocks = new ArrayList<>(sTrackedClockContainers);
        }
        Set<FrameLayout> visitedHosts = new HashSet<>();
        for (View cc : clocks) {
            if (cc == null || !cc.isAttachedToWindow()) continue;
            FrameLayout host = findAodOverlayHost(cc);
            if (host == null || !visitedHosts.add(host)) continue;
            View bar = host.findViewWithTag(AOD_NOTIF_BAR_TAG);
            if (bar instanceof LinearLayout && bar.getVisibility() == View.VISIBLE) {
                animateBarFadeOutAndClear((LinearLayout) bar);
            }
        }
    }

    private static void rebuildOrUpdateAodNotifBar(final FrameLayout host, final View clockContainer) {
        if (host == null || clockContainer == null) return;
        Context ctx = host.getContext();
        float d = getDensity(clockContainer);

        View existingView = host.findViewWithTag(AOD_NOTIF_BAR_TAG);
        boolean dozingNow = isClockCurrentlyDozing(clockContainer);
        boolean shouldShow = dozingNow
                && sDeviceLocked
                && !sLockedNotifs.isEmpty()
                && !sBouncerShowing
                && !sNowBarMediaExpanded;

        if (!shouldShow) {
            if (existingView != null) {
                cancelBadgeAnim(existingView);
                existingView.setVisibility(View.GONE);
                if (!sDeviceLocked && existingView instanceof LinearLayout) {
                    ((LinearLayout) existingView).removeAllViews();
                    Map<String, Integer> animMap = sBarAnimatedSeq.get(existingView);
                    if (animMap != null) animMap.clear();
                }
                sBarRenderedGen.put(existingView, Integer.valueOf(sAodNotifGen));
            }
            return;
        }

        LinearLayout bar;
        boolean newlyCreatedBar = false;
        if (existingView instanceof LinearLayout) {
            bar = (LinearLayout) existingView;
        } else {
            bar = new LinearLayout(ctx);
            bar.setTag(AOD_NOTIF_BAR_TAG);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
            bar.setClipChildren(false);
            bar.setClipToPadding(false);
            bar.setClickable(false);
            bar.setFocusable(false);
            bar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            host.addView(bar, lp);
            newlyCreatedBar = true;
        }

        cancelBadgeAnim(bar);

        Map<String, Integer> seenSeq = sBarAnimatedSeq.get(bar);
        if (seenSeq == null) {
            seenSeq = new LinkedHashMap<>();
            sBarAnimatedSeq.put(bar, seenSeq);
        }

        List<AodNotifEntry> entries = new ArrayList<>(sLockedNotifs.values());
        int totalApps = entries.size();
        int visibleApps = Math.min(totalApps, AOD_NOTIF_MAX_APPS);
        int overflowApps = Math.max(0, totalApps - visibleApps);

        // Adapt icon size gently to screen width so 5 items never crowd on narrower rotations
        int hostW = host.getWidth() > 0 ? host.getWidth() : 1040;
        int[] cut = getCoverCutoutInsetsLocal(ctx);
        int availW = Math.max(Math.round(220f * d), hostW - cut[0] - cut[2] - Math.round(28f * d));
        int colsTotal = visibleApps + (overflowApps > 0 ? 1 : 0);
        float idealSlotDp = 56f;
        float scaleFit = Math.min(1.12f, Math.max(0.76f, (availW / d) / Math.max(240f, colsTotal * idealSlotDp + 24f)));

        int boxPx = Math.round(42f * d * scaleFit);
        int gapXPx = Math.round(16f * d * scaleFit);
        float countSp = 17f * scaleFit;
        float cornerPx = 12f * d * scaleFit;

        bar.removeAllViews();
        final List<View> animNewViews = new ArrayList<>();
        final List<View> animBumpViews = new ArrayList<>();

        for (int i = 0; i < visibleApps; i++) {
            AodNotifEntry e = entries.get(i);
            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            col.setClipChildren(false);
            col.setClipToPadding(false);

            // Clean borderless app logo directly on pure OLED black (no white border)
            ImageView iv = new ImageView(ctx);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            Drawable appLogo = CoverNotificationShade.loadAppIconForPackage(ctx, e.pkg);
            if (appLogo != null) {
                iv.setImageDrawable(appLogo);
            }
            col.addView(iv, new LinearLayout.LayoutParams(boxPx, boxPx));

            TextView cntTv = new TextView(ctx);
            cntTv.setText(e.count > 99 ? "99+" : String.valueOf(Math.max(1, e.count)));
            cntTv.setTextColor(Color.WHITE);
            cntTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, countSp);
            cntTv.setIncludeFontPadding(false);
            cntTv.setGravity(Gravity.CENTER);
            try {
                cntTv.setFontFeatureSettings("tnum");
                cntTv.setTypeface(Typeface.create(Typeface.SANS_SERIF, 700, false));
            } catch (Throwable ignored) {
                cntTv.setTypeface(Typeface.DEFAULT_BOLD);
            }
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.topMargin = Math.round(5f * d * scaleFit);
            col.addView(cntTv, cLp);

            LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) colLp.leftMargin = gapXPx;
            bar.addView(col, colLp);

            Integer prevAnimSeq = seenSeq.get(e.pkg);
            if (e.animSeq > 0 && (prevAnimSeq == null || prevAnimSeq.intValue() != e.animSeq)) {
                seenSeq.put(e.pkg, Integer.valueOf(e.animSeq));
                if (e.animType == 1) {
                    animNewViews.add(col);
                } else if (e.animType == 2) {
                    animBumpViews.add(col);
                }
            } else if (prevAnimSeq == null) {
                seenSeq.put(e.pkg, Integer.valueOf(e.animSeq));
            }
        }

        if (overflowApps > 0) {
            LinearLayout moreCol = new LinearLayout(ctx);
            moreCol.setOrientation(LinearLayout.VERTICAL);
            moreCol.setGravity(Gravity.CENTER_HORIZONTAL);

            TextView moreBox = new TextView(ctx);
            moreBox.setText("+" + overflowApps);
            moreBox.setTextColor(Color.WHITE);
            moreBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f * scaleFit);
            moreBox.setGravity(Gravity.CENTER);
            try {
                moreBox.setTypeface(Typeface.create(Typeface.SANS_SERIF, 700, false));
            } catch (Throwable ignored) {
                moreBox.setTypeface(Typeface.DEFAULT_BOLD);
            }
            GradientDrawable moreBg = new GradientDrawable();
            moreBg.setShape(GradientDrawable.RECTANGLE);
            moreBg.setCornerRadius(cornerPx);
            moreBg.setColor(0xFF181818);
            moreBox.setBackground(moreBg);
            moreCol.addView(moreBox, new LinearLayout.LayoutParams(boxPx, boxPx));

            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mLp.leftMargin = gapXPx;
            bar.addView(moreCol, mLp);
        }

        sBarRenderedGen.put(bar, Integer.valueOf(sAodNotifGen));
        bar.setVisibility(View.VISIBLE);
        bar.setScaleX(1f);
        bar.setScaleY(1f);
        bar.setAlpha(1f);
        bar.requestLayout();
        bar.invalidate();

        // Position cleanly once measured
        final LinearLayout finalBar = bar;
        final float finalD = d;
        bar.post(new Runnable() {
            @Override
            public void run() {
                if (clockContainer.isAttachedToWindow()) {
                    HomeAodConfig cfg = getConfig(clockContainer);
                    syncAodNotifBarOnDraw(clockContainer, isClockCurrentlyDozing(clockContainer), cfg);
                }
            }
        });

        // Kick off crisp 60fps Choreographer arrival animation for newly arrived or incremented badges
        for (View v : animNewViews) {
            playBadgePopInAnim(v, finalD);
        }
        for (View v : animBumpViews) {
            playBadgeBumpAnim(v, finalD);
        }
        if (newlyCreatedBar && animNewViews.isEmpty() && animBumpViews.isEmpty()) {
            playBarGentleAppear(finalBar, finalD);
        }
    }

    private static void cancelBadgeAnim(View target) {
        Choreographer.FrameCallback old = sActiveBadgeAnims.remove(target);
        if (old != null) {
            try {
                Choreographer.getInstance().removeFrameCallback(old);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * True when the cover panel is dozing / non-interactive (AOD). In that state the display
     * latches only a few frames per second and SystemUI is frozen between content pushes, so a
     * multi-frame Choreographer animation cannot play smoothly and can get STUCK mid-animation
     * (e.g. a badge frozen at 0.42 scale / 0.25 alpha) until the next wake. We therefore render
     * badges straight to their final state on AOD instead of animating them.
     */
    private static boolean isAodFrozenContext() {
        return !sInteractive
                || sAodShowState
                || sCoverDisplayState == Display.STATE_DOZE
                || sCoverDisplayState == Display.STATE_DOZE_SUSPEND
                || sCoverDisplayState == Display.STATE_OFF;
    }

    private static void playBadgePopInAnim(final View v, final float d) {
        cancelBadgeAnim(v);
        if (isAodFrozenContext()) {
            // AOD: snap to final crisp state (no frozen half-scale badges)
            v.setScaleX(1f);
            v.setScaleY(1f);
            v.setTranslationY(0f);
            v.setAlpha(1f);
            return;
        }
        final float startDy = 22f * d;
        v.setScaleX(0.42f);
        v.setScaleY(0.42f);
        v.setTranslationY(startDy);
        v.setAlpha(0.25f);
        final long durNs = 440_000_000L;
        final long startNs = System.nanoTime();
        final Choreographer.FrameCallback cb = new Choreographer.FrameCallback() {
            @Override
            public void doFrame(long frameTimeNanos) {
                if (sActiveBadgeAnims.get(v) != this) return;
                if (!v.isAttachedToWindow()) {
                    sActiveBadgeAnims.remove(v);
                    return;
                }
                float raw = (System.nanoTime() - startNs) / (float) durNs;
                if (raw >= 1f) {
                    sActiveBadgeAnims.remove(v);
                    v.setScaleX(1f);
                    v.setScaleY(1f);
                    v.setTranslationY(0f);
                    v.setAlpha(1f);
                    return;
                }
                float t = Math.max(0f, raw);
                float pop = AOD_BADGE_POP_INTERP.getInterpolation(t);
                float sc = 0.42f + 0.58f * pop;
                v.setScaleX(sc);
                v.setScaleY(sc);
                v.setTranslationY(startDy * (1f - Math.min(1.12f, pop)));
                v.setAlpha(Math.min(1f, 0.25f + 0.75f * Math.min(1f, t * 2.2f)));
                Choreographer.getInstance().postFrameCallback(this);
            }
        };
        sActiveBadgeAnims.put(v, cb);
        Choreographer.getInstance().postFrameCallback(cb);
    }

    private static void playBadgeBumpAnim(final View v, final float d) {
        cancelBadgeAnim(v);
        if (isAodFrozenContext()) {
            v.setScaleX(1f);
            v.setScaleY(1f);
            v.setTranslationY(0f);
            return;
        }
        final float liftPx = 7f * d;
        final long durNs = 340_000_000L;
        final long startNs = System.nanoTime();
        final Choreographer.FrameCallback cb = new Choreographer.FrameCallback() {
            @Override
            public void doFrame(long frameTimeNanos) {
                if (sActiveBadgeAnims.get(v) != this) return;
                if (!v.isAttachedToWindow()) {
                    sActiveBadgeAnims.remove(v);
                    return;
                }
                float raw = (System.nanoTime() - startNs) / (float) durNs;
                if (raw >= 1f) {
                    sActiveBadgeAnims.remove(v);
                    v.setScaleX(1f);
                    v.setScaleY(1f);
                    v.setTranslationY(0f);
                    return;
                }
                float pulse = (float) Math.sin(Math.PI * Math.max(0f, raw));
                float sc = 1f + 0.24f * pulse;
                v.setScaleX(sc);
                v.setScaleY(sc);
                v.setTranslationY(-liftPx * pulse);
                Choreographer.getInstance().postFrameCallback(this);
            }
        };
        sActiveBadgeAnims.put(v, cb);
        Choreographer.getInstance().postFrameCallback(cb);
    }

    private static void playBarGentleAppear(final View bar, final float d) {
        cancelBadgeAnim(bar);
        if (isAodFrozenContext()) {
            bar.setAlpha(1f);
            bar.setScaleX(1f);
            bar.setScaleY(1f);
            return;
        }
        bar.setAlpha(0.35f);
        bar.setScaleX(0.92f);
        bar.setScaleY(0.92f);
        final long durNs = 280_000_000L;
        final long startNs = System.nanoTime();
        final Choreographer.FrameCallback cb = new Choreographer.FrameCallback() {
            @Override
            public void doFrame(long frameTimeNanos) {
                if (sActiveBadgeAnims.get(bar) != this) return;
                if (!bar.isAttachedToWindow()) {
                    sActiveBadgeAnims.remove(bar);
                    return;
                }
                float raw = (System.nanoTime() - startNs) / (float) durNs;
                if (raw >= 1f) {
                    sActiveBadgeAnims.remove(bar);
                    bar.setAlpha(1f);
                    bar.setScaleX(1f);
                    bar.setScaleY(1f);
                    return;
                }
                float t = DOZE_OUT_INTERP.getInterpolation(Math.max(0f, raw));
                bar.setAlpha(0.35f + 0.65f * t);
                float sc = 0.92f + 0.08f * t;
                bar.setScaleX(sc);
                bar.setScaleY(sc);
                Choreographer.getInstance().postFrameCallback(this);
            }
        };
        sActiveBadgeAnims.put(bar, cb);
        Choreographer.getInstance().postFrameCallback(cb);
    }

    private static void animateBarFadeOutAndClear(final LinearLayout bar) {
        cancelBadgeAnim(bar);
        final float startA = bar.getAlpha();
        final long durNs = 220_000_000L;
        final long startNs = System.nanoTime();
        final Choreographer.FrameCallback cb = new Choreographer.FrameCallback() {
            @Override
            public void doFrame(long frameTimeNanos) {
                if (sActiveBadgeAnims.get(bar) != this) return;
                if (!bar.isAttachedToWindow() || sDeviceLocked) {
                    sActiveBadgeAnims.remove(bar);
                    return;
                }
                float raw = (System.nanoTime() - startNs) / (float) durNs;
                if (raw >= 1f) {
                    sActiveBadgeAnims.remove(bar);
                    bar.setVisibility(View.GONE);
                    bar.setAlpha(1f);
                    bar.setScaleX(1f);
                    bar.setScaleY(1f);
                    bar.removeAllViews();
                    Map<String, Integer> animMap = sBarAnimatedSeq.get(bar);
                    if (animMap != null) animMap.clear();
                    sBarRenderedGen.put(bar, Integer.valueOf(sAodNotifGen));
                    return;
                }
                float t = AOD_BADGE_OUT_INTERP.getInterpolation(Math.max(0f, raw));
                bar.setAlpha(startA * (1f - t));
                float sc = 1f - 0.10f * t;
                bar.setScaleX(sc);
                bar.setScaleY(sc);
                Choreographer.getInstance().postFrameCallback(this);
            }
        };
        sActiveBadgeAnims.put(bar, cb);
        Choreographer.getInstance().postFrameCallback(cb);
    }
}
