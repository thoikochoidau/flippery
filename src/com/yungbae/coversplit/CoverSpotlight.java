package com.yungbae.coversplit;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Spotlight-style quick app search overlay for Galaxy Z Flip Cover Screen (Display 1).
 *
 * Gesture & animation:
 *  - Swipe down from the main Cover Home widget screen (body region below the top shade strip)
 *    smoothly pulls in a floating Spotlight search bar synced to VSync at 60-120fps.
 *  - Releasing past threshold (or flicking down) springs the bar open, auto-focuses the input,
 *    and raises the Cover Screen keyboard cleanly ABOVE the overlay (TYPE_SYSTEM_DIALOG < TYPE_INPUT_METHOD).
 *  - Typing live-filters installed launchable apps with smart prefix/word/initials/fuzzy ranking.
 *  - Hitting Enter / IME Go launches the top matched app directly on Display 1 and dismisses.
 */
public final class CoverSpotlight {
    private static final String TAG = "CoverSplit:Spotlight: ";
    private static final int COVER_DISPLAY_ID = 1;
    private static final String KEY_RECENT_APPS = "coversplit_spotlight_recent";
    private static final int MAX_VISIBLE_RESULTS = 6;
    private static final int MAX_RECENT_APPS = 8;

    // Window types below TYPE_INPUT_METHOD (2011, layer 131000) so the keyboard always renders above Spotlight
    private static final int TYPE_SYSTEM_DIALOG = 2008;
    private static final int TYPE_SYSTEM_ALERT = 2003;

    // Smooth iOS/One UI spring-like curves
    private static final Interpolator OPEN_INTERP = new PathInterpolator(0.16f, 1.0f, 0.3f, 1.0f);
    private static final Interpolator CLOSE_INTERP = new PathInterpolator(0.4f, 0.0f, 0.2f, 1.0f);

    // Pure OLED Black & White Monochrome Editorial Palette
    private static final int COL_BACKDROP = 0xE6000000;
    private static final int COL_BAR_BG = 0xFF060606;
    private static final int COL_BAR_STROKE = 0x52FFFFFF;
    private static final int COL_CARD_BG = 0xFA050505;
    private static final int COL_CARD_STROKE = 0x2EFFFFFF;
    private static final int COL_TOP_ROW_BG = 0xFFFFFFFF;
    private static final int COL_TOP_ROW_STROKE = 0xFFFFFFFF;
    private static final int COL_ROW_PRESSED = 0x22FFFFFF;
    private static final int COL_TEXT_PRIMARY = 0xFFFFFFFF;
    private static final int COL_TEXT_INVERTED = 0xFF000000;
    private static final int COL_TEXT_SECONDARY = 0xA6FFFFFF;
    private static final int COL_HINT = 0x66FFFFFF;
    private static final int COL_ACCENT = 0xFFFFFFFF;
    private static final int COL_ENTER_BADGE_BG = 0xFF000000;

    private static final int STATE_IDLE = 0;
    private static final int STATE_PENDING = 1;
    private static final int STATE_DRAGGING = 2;

    private static final Handler sMain = new Handler(Looper.getMainLooper());
    private static final ExecutorService sBgExec = Executors.newSingleThreadExecutor();

    private static volatile CoverSpotlight sInstance;
    private static volatile boolean sSubRoomNotifOpen = false;
    private static volatile WeakReference<View> sSubLauncherRootRef = new WeakReference<>(null);

    private static final class AppEntry {
        final String packageName;
        final String activityName;
        final String key;
        final String label;
        final String labelLower;
        final String pkgLower;
        final String[] words;
        final String initials;
        final String camelInitials;
        volatile Drawable icon;

        AppEntry(String pkg, String act, String label) {
            this.packageName = pkg;
            this.activityName = act;
            this.key = pkg + "/" + act;
            this.label = label;
            this.labelLower = label.toLowerCase(Locale.ROOT);
            this.pkgLower = pkg.toLowerCase(Locale.ROOT);
            this.words = this.labelLower.split("[\\s\\-_\\.]+");
            StringBuilder init = new StringBuilder();
            for (String w : this.words) {
                if (w != null && !w.isEmpty()) {
                    init.append(w.charAt(0));
                }
            }
            this.initials = init.toString();

            // CamelCase + word-start initials (e.g. "YouTube" -> "yt", "WhatsApp" -> "wa")
            StringBuilder camel = new StringBuilder();
            for (int i = 0; i < label.length(); i++) {
                char c = label.charAt(i);
                if (i == 0 || !Character.isLetterOrDigit(label.charAt(i - 1)) || Character.isUpperCase(c)) {
                    if (Character.isLetterOrDigit(c)) {
                        camel.append(Character.toLowerCase(c));
                    }
                }
            }
            this.camelInitials = camel.toString();
        }
    }

    private static final class ScoredEntry {
        final AppEntry entry;
        final int score;

        ScoredEntry(AppEntry entry, int score) {
            this.entry = entry;
            this.score = score;
        }
    }

    private static final class ResultRowHolder {
        final LinearLayout root;
        final ImageView iconView;
        final TextView titleView;
        final TextView enterBadge;
        final GradientDrawable normalBg;
        final GradientDrawable topBg;
        AppEntry boundEntry;

        ResultRowHolder(LinearLayout root, ImageView iconView, TextView titleView,
                        TextView enterBadge, GradientDrawable normalBg, GradientDrawable topBg) {
            this.root = root;
            this.iconView = iconView;
            this.titleView = titleView;
            this.enterBadge = enterBadge;
            this.normalBg = normalBg;
            this.topBg = topBg;
        }
    }

    private final Context mCoverCtx;
    private final Context mAppCtx;
    private final DisplayManager mDm;
    private final KeyguardManager mKm;
    private final WindowManager mWm;
    private final float mDensity;
    private final float mTouchSlop;

    private boolean mMonitorAttached;

    private int mDispW = 1040;
    private int mDispH = 1000;
    private int mTopExclusionPx = 96;
    private int mBottomExclusionPx = 88;
    private int mDragFullDistPx = 220;

    // Live pull-down gesture state
    private int mGestureState = STATE_IDLE;
    private int mActivePointerId = MotionEvent.INVALID_POINTER_ID;
    private float mDownX;
    private float mDownY;
    private VelocityTracker mVt;

    // Overlay views & animation state
    private FrameLayout mRootOverlay;
    private View mBackdropView;
    private LinearLayout mSheetContainer;
    private LinearLayout mSearchBar;
    private EditText mSearchInput;
    private View mClearBtn;
    private LinearLayout mResultsCard;
    private TextView mSectionHeader;
    private ScrollView mResultsScroll;
    private LinearLayout mResultsList;
    private TextView mEmptyView;
    private final List<ResultRowHolder> mRowPool = new ArrayList<>();

    private WindowManager.LayoutParams mLp;
    private boolean mWindowAdded;
    private volatile boolean mOpen;
    private volatile boolean mDragging;
    private float mProgress = 0f;
    private Choreographer.FrameCallback mVsyncAnimCb;
    private int mImeBottomInsetPx = 0;
    private long mLastLaunchMs = 0L;

    // App index & search state
    private volatile List<AppEntry> mAllApps = Collections.emptyList();
    private volatile boolean mAppsDirty = true;
    private volatile boolean mAppsLoading = false;
    private final List<AppEntry> mCurrentMatches = new ArrayList<>();
    private final LinkedList<String> mRecentKeys = new LinkedList<>();
    private final Map<String, Drawable> mIconCache = Collections.synchronizedMap(new HashMap<>());
    private boolean mReceiversRegistered;

    private CoverSpotlight(Context coverCtx, Context appCtx, DisplayManager dm) {
        mCoverCtx = coverCtx;
        mAppCtx = appCtx;
        mDm = dm;
        mKm = (KeyguardManager) appCtx.getSystemService(Context.KEYGUARD_SERVICE);
        mWm = (WindowManager) coverCtx.getSystemService(Context.WINDOW_SERVICE);

        float d = 2.0f;
        try {
            if (coverCtx.getResources() != null && coverCtx.getResources().getDisplayMetrics() != null) {
                float dens = coverCtx.getResources().getDisplayMetrics().density;
                if (dens > 0f) d = dens;
            }
        } catch (Throwable ignored) {
        }
        mDensity = d;
        float slop = 16f;
        try {
            slop = ViewConfiguration.get(coverCtx).getScaledTouchSlop();
        } catch (Throwable ignored) {
        }
        mTouchSlop = Math.max(dp(10), slop * 0.85f);
        loadRecentsFromSettings();
    }

    public static boolean isOpen() {
        CoverSpotlight inst = sInstance;
        return inst != null && (inst.mOpen || inst.mDragging);
    }

    public static void openNow() {
        final CoverSpotlight inst = sInstance;
        if (inst == null) return;
        sMain.post(new Runnable() {
            @Override
            public void run() {
                if (inst.mOpen || inst.mDragging) return;
                inst.updateDisplayGeometry();
                inst.beginInteractiveDrag(0f);
                inst.snapOpen();
            }
        });
    }

    public static void dismissIfOpen() {
        final CoverSpotlight inst = sInstance;
        if (inst != null && (inst.mOpen || inst.mDragging || inst.mWindowAdded)) {
            sMain.post(new Runnable() {
                @Override
                public void run() {
                    inst.dismiss(true);
                }
            });
        }
    }

    public static void installHooks(final ClassLoader cl) {
        // 1. Home lifecycle, and the launcher window (to tell the clock page from scrollable widgets)
        CoverHomeEvents.add(new CoverHomeEvents.Listener() {
            @Override void onResume(Activity a) { ensureStarted(a); }

            @Override
            void onWindowAdded(View root, WindowManager.LayoutParams lp, String title, Display d) {
                if (title.contains("SubLauncherWindow")) sSubLauncherRootRef = new WeakReference<>(root);
            }
        });

        // 2. Track swipe-left Notification Room open/close so we never hijack notification scrolling
        try {
            Class<?> subRoomClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.notification.SubscreenSubRoomNotification", cl);
            if (subRoomClass != null) {
                XposedBridge.hookAllMethods(subRoomClass, "onOpenStarted", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        sSubRoomNotifOpen = true;
                    }
                });
                XC_MethodHook closeHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        sSubRoomNotifOpen = false;
                    }
                };
                XposedBridge.hookAllMethods(subRoomClass, "onCloseStarted", closeHook);
                XposedBridge.hookAllMethods(subRoomClass, "onCloseFinished", closeHook);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SubscreenSubRoomNotification: " + t);
        }

        XposedBridge.log(TAG + "Installed Cover Spotlight hooks (homeTop-hardened, cam-mirror-diag)");
    }

    public static synchronized void ensureStarted(Context baseCtx) {
        if (sInstance != null && sInstance.mMonitorAttached) return;
        if (baseCtx == null) return;
        try {
            DisplayManager dm = (DisplayManager) baseCtx.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return;
            Display cover = dm.getDisplay(COVER_DISPLAY_ID);
            if (cover == null) return;

            Context coverCtx = baseCtx.createDisplayContext(cover);
            Context appCtx = baseCtx.getApplicationContext() != null ? baseCtx.getApplicationContext() : baseCtx;
            if (sInstance == null) {
                sInstance = new CoverSpotlight(coverCtx, appCtx, dm);
            }
            sMain.post(new Runnable() {
                @Override
                public void run() {
                    CoverSpotlight inst = sInstance;
                    if (inst != null) {
                        inst.startOnMain();
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "ensureStarted failed: " + t);
        }
    }

    private void startOnMain() {
        updateDisplayGeometry();
        registerReceivers();
        attachInputMonitor();
        refreshAppsAsync(false);
    }

    private void updateDisplayGeometry() {
        try {
            Display d = mDm.getDisplay(COVER_DISPLAY_ID);
            if (d != null) {
                Point size = new Point();
                d.getRealSize(size);
                if (size.x > 0 && size.y > 0) {
                    mDispW = size.x;
                    mDispH = size.y;
                }
            }
        } catch (Throwable ignored) {
        }
        // Stay cleanly below top notification/QS edge (30dp) and above bottom nav bar (36dp)
        CoverGeometry g = CoverGeometry.current(mCoverCtx);
        mTopExclusionPx = dp(46) + g.top;
        // Must not overlap the home gesture, which reaches 32dp above the cameras.
        mBottomExclusionPx = dp(44) + g.bottom;
        mDragFullDistPx = Math.max(160, Math.min(260, Math.round(mDispH * 0.22f)));
    }

    private void registerReceivers() {
        if (mReceiversRegistered) return;
        mReceiversRegistered = true;
        try {
            IntentFilter screenFilter = new IntentFilter();
            screenFilter.addAction(Intent.ACTION_SCREEN_OFF);
            mAppCtx.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (mOpen || mDragging || mWindowAdded) {
                        dismiss(false);
                    }
                }
            }, screenFilter);
        } catch (Throwable ignored) {
        }

        try {
            IntentFilter pkgFilter = new IntentFilter();
            pkgFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
            pkgFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
            pkgFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
            pkgFilter.addAction(Intent.ACTION_PACKAGE_CHANGED);
            pkgFilter.addDataScheme("package");
            mAppCtx.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    mAppsDirty = true;
                    refreshAppsAsync(false);
                }
            }, pkgFilter);
        } catch (Throwable ignored) {
        }
    }

    private void attachInputMonitor() {
        if (mMonitorAttached) return;
        mMonitorAttached = true;
        CoverTaskState.ensureStarted();
        CoverGestureRouter.register(mCoverCtx, CoverGestureRouter.SLOT_SPOTLIGHT, new CoverGestureRouter.Target() {
            @Override
            public boolean onCoverTouch(MotionEvent ev) {
                onMonitorMotionEvent(ev);
                return mGestureState != STATE_IDLE;
            }
        });
        mDm.registerDisplayListener(new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int displayId) {}
            @Override public void onDisplayRemoved(int displayId) {}
            @Override
            public void onDisplayChanged(int displayId) {
                if (displayId == COVER_DISPLAY_ID) {
                    updateDisplayGeometry();
                    applyNotchPadding();
                }
            }
        }, sMain);
    }

    /** Keeps the search bar and results out of the camera notch in every rotation. */
    private void applyNotchPadding() {
        if (mSheetContainer == null) return;
        CoverGeometry g = CoverGeometry.current(mCoverCtx);
        int l = dp(18) + g.left;
        int t = (g.top > 0 ? dp(12) : dp(24)) + g.top;
        int r = dp(18) + g.right;
        int b = dp(10) + g.bottom;
        if (mSheetContainer.getPaddingLeft() != l || mSheetContainer.getPaddingTop() != t
                || mSheetContainer.getPaddingRight() != r || mSheetContainer.getPaddingBottom() != b) {
            mSheetContainer.setPadding(l, t, r, b);
            updateResultsMaxHeight();
        }
    }

    // =========================================================================
    // Gesture detection (main Cover Home widget screen -> smooth interactive drag)
    // =========================================================================

    private void onMonitorMotionEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                resetGesture();
                if (mOpen || mDragging) return;
                updateDisplayGeometry();
                float x = ev.getX();
                float y = ev.getY();
                if (!canStartSpotlightGesture(x, y)) return;
                // Pre-warm an authoritative task-stack query now so a fresh top-type is ready by
                // the time this gesture commits to opening (re-checked at STATE_DRAGGING below).
                // The DOWN gate only saw the cached top-type.
                CoverTaskState.refresh();

                mGestureState = STATE_PENDING;
                mActivePointerId = ev.getPointerId(0);
                mDownX = x;
                mDownY = y;
                mVt = VelocityTracker.obtain();
                mVt.addMovement(ev);
                break;
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                // Multi-touch (e.g. pinch to zoom cover widgets): cancel immediately
                if (mGestureState == STATE_PENDING) {
                    resetGesture();
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                if (mGestureState == STATE_IDLE) return;
                int idx = ev.findPointerIndex(mActivePointerId);
                if (idx < 0) {
                    cancelDragIfNeeded();
                    resetGesture();
                    return;
                }
                if (mVt != null) mVt.addMovement(ev);
                float x = ev.getX(idx);
                float y = ev.getY(idx);
                float dx = x - mDownX;
                float dy = y - mDownY;

                if (mGestureState == STATE_PENDING) {
                    // Never steal horizontal swipes between Cover Home widget pages or upward swipes
                    if (Math.abs(dx) > mTouchSlop && Math.abs(dx) * 1.1f >= Math.abs(dy)) {
                        resetGesture();
                        return;
                    }
                    if (dy < -mTouchSlop) {
                        resetGesture();
                        return;
                    }
                    if (dy > mTouchSlop && dy > Math.abs(dx) * 1.4f) {
                        // Authoritative re-check before committing: the DOWN gate read the cached
                        // top-type, but the refresh() fired on DOWN has resolved by now. This closes
                        // the rare race where an app (e.g. Messenger) had just come to the front
                        // while the cache still showed Home, which let the Spotlight open over it.
                        if (!isCoverHomeTop()) {
                            resetGesture();
                            return;
                        }
                        mGestureState = STATE_DRAGGING;
                        mDragging = true;
                        CoverGestureRouter.pilfer();
                        beginInteractiveDrag(dy - mTouchSlop);
                    }
                } else if (mGestureState == STATE_DRAGGING) {
                    float effectiveDy = Math.max(0f, dy - mTouchSlop);
                    float progress = clamp01(effectiveDy / (float) mDragFullDistPx);
                    // Gentle rubber-band overscroll feel past 1.0
                    if (effectiveDy > mDragFullDistPx) {
                        float extra = (effectiveDy - mDragFullDistPx) / (float) mDragFullDistPx;
                        progress = 1f + Math.min(0.18f, extra * 0.14f);
                    }
                    applyVisualProgress(progress);
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (mGestureState == STATE_DRAGGING) {
                    float vy = 0f;
                    if (mVt != null) {
                        mVt.addMovement(ev);
                        mVt.computeCurrentVelocity(1000);
                        vy = mVt.getYVelocity(mActivePointerId);
                    }
                    int idx = ev.findPointerIndex(mActivePointerId);
                    float dy = idx >= 0 ? (ev.getY(idx) - mDownY) : 0f;
                    boolean shouldOpen = (action == MotionEvent.ACTION_UP)
                            && (dy > dp(44) || vy > 480f);
                    mDragging = false;
                    if (shouldOpen) {
                        snapOpen(vy);
                    } else {
                        dismiss(true);
                    }
                }
                resetGesture();
                break;
            }
        }
    }

    private void cancelDragIfNeeded() {
        if (mDragging) {
            mDragging = false;
            dismiss(true);
        }
    }

    private void resetGesture() {
        mGestureState = STATE_IDLE;
        mActivePointerId = MotionEvent.INVALID_POINTER_ID;
        if (mVt != null) {
            mVt.recycle();
            mVt = null;
        }
    }

    private boolean canStartSpotlightGesture(float downX, float downY) {
        if (downY <= mTopExclusionPx || downY >= mDispH - mBottomExclusionPx) return false;
        if (CoverNotificationShade.isOpen()) return false;
        if (CoverControlCenter.isPanelExpanded()) return false;
        if (CoverControlCenterCustomizer.isOpen()) return false;
        if (CoverAppFolderWidget.isCustomizerOpen()) return false;
        if (sSubRoomNotifOpen) return false;

        try {
            Display d = mDm.getDisplay(COVER_DISPLAY_ID);
            if (d != null && d.getState() != Display.STATE_ON) return false;
        } catch (Throwable ignored) {
        }
        try {
            if (mKm != null && mKm.isKeyguardLocked()) return false;
        } catch (Throwable ignored) {
        }

        if (!isCoverHomeTop()) {
            XposedBridge.log(TAG + "down-swipe ignored: cover home not frontmost (" + CoverTaskState.debugState() + ")");
            return false;
        }

        // Allow on main clock/widget screen (page 0), and on other Cover Home widget pages
        // only if touch isn't inside a vertically scrollable widget.
        View subRoot = sSubLauncherRootRef.get();
        if (subRoot != null && subRoot.isAttachedToWindow()) {
            if (isMainCoverClockOnScreen(subRoot)) {
                return true;
            }
            if (isTouchInVerticallyScrollableView(subRoot, downX, downY)) {
                return false;
            }
        }
        return true;
    }

    private boolean isCoverHomeTop() {
        return CoverTaskState.isHomeTop();
    }

    private boolean isMainCoverClockOnScreen(View root) {
        View clockContainer = findViewByResEntryName(root, "sub_launcher_clock_view_container");
        if (clockContainer == null || !clockContainer.isShown() || clockContainer.getWidth() <= 0) {
            return false;
        }
        int[] loc = new int[2];
        clockContainer.getLocationOnScreen(loc);
        float centerX = loc[0] + clockContainer.getWidth() * 0.5f;
        return centerX >= -mDispW * 0.15f && centerX <= mDispW * 1.15f;
    }

    private View findViewByResEntryName(View view, String targetName) {
        if (view == null) return null;
        int id = view.getId();
        if (id != View.NO_ID && id != 0) {
            try {
                String name = view.getResources().getResourceEntryName(id);
                if (targetName.equals(name)) return view;
            } catch (Throwable ignored) {
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View found = findViewByResEntryName(vg.getChildAt(i), targetName);
                if (found != null) return found;
            }
        }
        return null;
    }

    private boolean isTouchInVerticallyScrollableView(View view, float x, float y) {
        if (view == null || view.getVisibility() != View.VISIBLE) return false;
        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        if (x < loc[0] || x > loc[0] + view.getWidth()
                || y < loc[1] || y > loc[1] + view.getHeight()) {
            return false;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = vg.getChildCount() - 1; i >= 0; i--) {
                if (isTouchInVerticallyScrollableView(vg.getChildAt(i), x, y)) {
                    return true;
                }
            }
        }
        if (view instanceof ScrollView || view instanceof AbsListView
                || view instanceof CoverDockIndexBar
                || "coversplit_native_app_folder".equals(view.getTag())) {
            return true;
        }
        String clsName = view.getClass().getName();
        if (clsName.contains("RecyclerView") || clsName.contains("NestedScrollView")
                || clsName.contains("ScrollView")) {
            return true;
        }
        return view.canScrollVertically(-1) || view.canScrollVertically(1);
    }

    // =========================================================================
    // Interactive 60-120fps Spotlight Overlay & Transitions
    // =========================================================================

    private void ensureOverlayViews() {
        if (mRootOverlay != null) return;

        mRootOverlay = new FrameLayout(mCoverCtx) {
            @Override
            public boolean dispatchKeyEvent(KeyEvent event) {
                if ((event.getKeyCode() == KeyEvent.KEYCODE_BACK || event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE)
                        && event.getAction() == KeyEvent.ACTION_UP) {
                    dismiss(true);
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }

            @Override
            public void onWindowFocusChanged(boolean hasWindowFocus) {
                super.onWindowFocusChanged(hasWindowFocus);
                if (hasWindowFocus && mOpen && !mDragging) {
                    focusSearchAndShowIme();
                }
            }
        };
        mRootOverlay.setClipChildren(false);
        mRootOverlay.setClipToPadding(false);

        // Track IME height dynamically so results list never hides behind the keyboard
        mRootOverlay.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                try {
                    int imeBottom = 0;
                    try {
                        Class<?> typeCls = Class.forName("android.view.WindowInsets$Type");
                        Object imeMask = XposedHelpers.callStaticMethod(typeCls, "ime");
                        Object insObj = XposedHelpers.callMethod(insets, "getInsets", imeMask);
                        if (insObj != null) {
                            imeBottom = XposedHelpers.getIntField(insObj, "bottom");
                        }
                    } catch (Throwable ignored) {
                        imeBottom = insets.getSystemWindowInsetBottom();
                    }
                    if (imeBottom != mImeBottomInsetPx) {
                        mImeBottomInsetPx = imeBottom;
                        updateResultsMaxHeight();
                    }
                } catch (Throwable ignored) {
                }
                return insets;
            }
        });

        // Translucent dark scrim backdrop (tap outside or swipe up to dismiss)
        mBackdropView = new View(mCoverCtx);
        mBackdropView.setBackgroundColor(COL_BACKDROP);
        mBackdropView.setClickable(true);
        final float[] backdropDownY = new float[1];
        mBackdropView.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        backdropDownY[0] = ev.getRawY();
                        return true;
                    case MotionEvent.ACTION_UP:
                        float dy = ev.getRawY() - backdropDownY[0];
                        if (Math.abs(dy) < dp(24) || dy < -dp(24)) {
                            dismiss(true);
                        }
                        return true;
                }
                return false;
            }
        });
        mRootOverlay.addView(mBackdropView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Centered top Spotlight container
        mSheetContainer = new LinearLayout(mCoverCtx);
        mSheetContainer.setOrientation(LinearLayout.VERTICAL);
        mSheetContainer.setClipChildren(false);
        mSheetContainer.setClipToPadding(false);
        applyNotchPadding();

        // 1. Floating rounded Spotlight search bar
        mSearchBar = new LinearLayout(mCoverCtx);
        mSearchBar.setOrientation(LinearLayout.HORIZONTAL);
        mSearchBar.setGravity(Gravity.CENTER_VERTICAL);
        mSearchBar.setPadding(dp(14), dp(4), dp(10), dp(4));
        mSearchBar.setElevation(dp(10));
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(COL_BAR_BG);
        barBg.setCornerRadius(dp(24));
        barBg.setStroke(Math.max(1, dp(1)), COL_BAR_STROKE);
        mSearchBar.setBackground(barBg);

        // Vector-drawn crisp magnifier icon
        ImageView searchIcon = new ImageView(mCoverCtx);
        searchIcon.setImageDrawable(new SearchIconDrawable(COL_ACCENT, dp(1.8f)));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(20), dp(20));
        iconLp.rightMargin = dp(10);
        mSearchBar.addView(searchIcon, iconLp);

        // Focused Spotlight EditText (Back key pre-IME dismisses both keyboard & Spotlight in one tap!)
        mSearchInput = new EditText(mCoverCtx) {
            @Override
            public boolean onKeyPreIme(int keyCode, KeyEvent event) {
                if ((keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE)
                        && event != null && event.getAction() == KeyEvent.ACTION_UP) {
                    dismiss(true);
                    return true;
                }
                return super.onKeyPreIme(keyCode, event);
            }
        };
        mSearchInput.setBackground(null);
        mSearchInput.setHint("Search apps...");
        mSearchInput.setHintTextColor(COL_HINT);
        mSearchInput.setTextColor(COL_TEXT_PRIMARY);
        mSearchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        mSearchInput.setSingleLine(true);
        mSearchInput.setMaxLines(1);
        mSearchInput.setEllipsize(TextUtils.TruncateAt.END);
        mSearchInput.setPadding(0, dp(10), dp(4), dp(10));
        mSearchInput.setIncludeFontPadding(false);
        mSearchInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_FILTER
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        mSearchInput.setImeOptions(EditorInfo.IME_ACTION_GO
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        try {
            mSearchInput.setTypeface(Typeface.create(Typeface.SANS_SERIF, 500, false));
        } catch (Throwable ignored) {
        }

        mSearchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                String q = s != null ? s.toString() : "";
                if (mClearBtn != null) {
                    mClearBtn.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                }
                filterAndRender(q);
            }
        });

        mSearchInput.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_GO
                        || actionId == EditorInfo.IME_ACTION_SEARCH
                        || actionId == EditorInfo.IME_ACTION_DONE
                        || actionId == EditorInfo.IME_ACTION_SEND
                        || (actionId == EditorInfo.IME_NULL && event != null
                            && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                    launchTopMatch();
                    return true;
                }
                return false;
            }
        });

        mSearchInput.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (keyCode == KeyEvent.KEYCODE_ENTER
                        || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                        || keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN) {
                        launchTopMatch();
                    }
                    return true;
                }
                return false;
            }
        });

        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mSearchBar.addView(mSearchInput, inputLp);

        // Clear '×' button
        TextView clearTv = new TextView(mCoverCtx);
        clearTv.setText("\u00D7");
        clearTv.setTextColor(COL_TEXT_SECONDARY);
        clearTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        clearTv.setGravity(Gravity.CENTER);
        clearTv.setIncludeFontPadding(false);
        GradientDrawable clearBg = new GradientDrawable();
        clearBg.setShape(GradientDrawable.OVAL);
        clearBg.setColor(0x24FFFFFF);
        clearTv.setBackground(clearBg);
        clearTv.setVisibility(View.GONE);
        clearTv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mSearchInput != null) {
                    mSearchInput.setText("");
                    mSearchInput.requestFocus();
                }
            }
        });
        LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(dp(26), dp(26));
        clearLp.leftMargin = dp(6);
        mSearchBar.addView(clearTv, clearLp);
        mClearBtn = clearTv;

        mSheetContainer.addView(mSearchBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        // 2. Results dropdown card directly beneath the search bar
        mResultsCard = new LinearLayout(mCoverCtx);
        mResultsCard.setOrientation(LinearLayout.VERTICAL);
        mResultsCard.setPadding(dp(8), dp(8), dp(8), dp(8));
        mResultsCard.setElevation(dp(8));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(COL_CARD_BG);
        cardBg.setCornerRadius(dp(20));
        cardBg.setStroke(Math.max(1, dp(1)), COL_CARD_STROKE);
        mResultsCard.setBackground(cardBg);

        mSectionHeader = new TextView(mCoverCtx);
        mSectionHeader.setTextColor(COL_TEXT_SECONDARY);
        mSectionHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        mSectionHeader.setAllCaps(true);
        mSectionHeader.setLetterSpacing(0.08f);
        mSectionHeader.setPadding(dp(10), dp(2), dp(10), dp(6));
        try {
            mSectionHeader.setTypeface(Typeface.create(Typeface.SANS_SERIF, 600, false));
        } catch (Throwable ignored) {
        }
        mResultsCard.addView(mSectionHeader, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mResultsScroll = new ScrollView(mCoverCtx);
        mResultsScroll.setVerticalScrollBarEnabled(false);
        mResultsScroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);

        mResultsList = new LinearLayout(mCoverCtx);
        mResultsList.setOrientation(LinearLayout.VERTICAL);
        mResultsScroll.addView(mResultsList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Pre-build reusable result rows so live typing has ZERO view inflation lag
        mRowPool.clear();
        for (int i = 0; i < MAX_VISIBLE_RESULTS; i++) {
            ResultRowHolder holder = createResultRow();
            holder.root.setVisibility(View.GONE);
            mRowPool.add(holder);
            mResultsList.addView(holder.root);
        }

        mEmptyView = new TextView(mCoverCtx);
        mEmptyView.setText("No matching apps");
        mEmptyView.setTextColor(COL_TEXT_SECONDARY);
        mEmptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mEmptyView.setGravity(Gravity.CENTER);
        mEmptyView.setPadding(dp(12), dp(14), dp(12), dp(14));
        mEmptyView.setVisibility(View.GONE);
        mResultsList.addView(mEmptyView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mResultsCard.addView(mResultsScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.topMargin = dp(8);
        mSheetContainer.addView(mResultsCard, cardLp);

        FrameLayout.LayoutParams sheetLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sheetLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        mRootOverlay.addView(mSheetContainer, sheetLp);

        updateResultsMaxHeight();
    }

    private ResultRowHolder createResultRow() {
        final LinearLayout row = new LinearLayout(mCoverCtx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(7), dp(10), dp(7));
        row.setClickable(true);
        row.setFocusable(false);

        final GradientDrawable normalBg = new GradientDrawable();
        normalBg.setColor(Color.TRANSPARENT);
        normalBg.setCornerRadius(dp(14));

        final GradientDrawable topBg = new GradientDrawable();
        topBg.setColor(COL_TOP_ROW_BG);
        topBg.setCornerRadius(dp(14));
        topBg.setStroke(Math.max(1, dp(1)), COL_TOP_ROW_STROKE);

        row.setBackground(normalBg);

        ImageView iv = new ImageView(mCoverCtx);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(30), dp(30));
        ivLp.rightMargin = dp(11);
        row.addView(iv, ivLp);

        TextView title = new TextView(mCoverCtx);
        title.setTextColor(COL_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setIncludeFontPadding(false);
        try {
            title.setTypeface(Typeface.create(Typeface.SANS_SERIF, 500, false));
        } catch (Throwable ignored) {
        }
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(title, tLp);

        TextView badge = new TextView(mCoverCtx);
        badge.setText("\u21B5 Open");
        badge.setTextColor(COL_ACCENT);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        badge.setIncludeFontPadding(false);
        badge.setPadding(dp(8), dp(3), dp(8), dp(3));
        try {
            badge.setTypeface(Typeface.create(Typeface.SANS_SERIF, 600, false));
        } catch (Throwable ignored) {
        }
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(COL_ENTER_BADGE_BG);
        badgeBg.setCornerRadius(dp(8));
        badge.setBackground(badgeBg);
        badge.setVisibility(View.GONE);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.leftMargin = dp(8);
        row.addView(badge, bLp);

        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.bottomMargin = dp(2);
        row.setLayoutParams(rowLp);

        final ResultRowHolder holder = new ResultRowHolder(row, iv, title, badge, normalBg, topBg);
        row.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.975f).scaleY(0.975f).setDuration(70L).start();
                    if (v.getBackground() == normalBg) {
                        normalBg.setColor(COL_ROW_PRESSED);
                    }
                } else if (ev.getActionMasked() == MotionEvent.ACTION_UP
                        || ev.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(90L).start();
                    if (v.getBackground() == normalBg) {
                        normalBg.setColor(Color.TRANSPARENT);
                    }
                }
                return false;
            }
        });
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (holder.boundEntry != null) {
                    launchAppEntry(holder.boundEntry);
                }
            }
        });
        return holder;
    }

    private void updateResultsMaxHeight() {
        if (mResultsScroll == null) return;
        // Keep results comfortably above the soft keyboard on Display 1 (1040x1000)
        int reservedBottom = mImeBottomInsetPx > 0
                ? (mImeBottomInsetPx + dp(12))
                : Math.round(mDispH * 0.44f);
        int usedTop = mSheetContainer.getPaddingTop() + dp(48) + dp(8) + dp(34);
        final int usedW = mSheetContainer.getPaddingLeft() + mSheetContainer.getPaddingRight() + dp(16);
        int maxH = Math.max(dp(92), Math.min(dp(230), mDispH - reservedBottom - usedTop));
        ViewGroup.LayoutParams lp = mResultsScroll.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) {
            if (lp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                mResultsScroll.setLayoutParams(lp);
            }
        }
        // Constrain card height via ScrollView maxHeight measure helper if needed
        mResultsScroll.setTag(Integer.valueOf(maxH));
        // Enforce cap cleanly if content exceeds maxH
        mResultsScroll.post(new Runnable() {
            @Override
            public void run() {
                if (mResultsScroll == null || mResultsList == null) return;
                int cap = maxH;
                mResultsList.measure(
                        View.MeasureSpec.makeMeasureSpec(
                                Math.max(200, mDispW - usedW), View.MeasureSpec.AT_MOST),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                int desired = mResultsList.getMeasuredHeight();
                int targetH = desired > cap ? cap : ViewGroup.LayoutParams.WRAP_CONTENT;
                ViewGroup.LayoutParams clp = mResultsScroll.getLayoutParams();
                if (clp != null && clp.height != targetH) {
                    clp.height = targetH;
                    mResultsScroll.setLayoutParams(clp);
                }
            }
        });
    }

    private WindowManager.LayoutParams createLayoutParams(boolean focusable) {
        int flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        if (!focusable) {
            flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        }
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                TYPE_SYSTEM_DIALOG,
                flags,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.softInputMode = focusable
                ? (WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
                : WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED;
        lp.setTitle("CoverSpotlight");
        lp.preferredRefreshRate = 60f;
        try {
            XposedHelpers.setIntField(lp, "layoutInDisplayCutoutMode", 3);
        } catch (Throwable ignored) {
        }
        return lp;
    }

    private void attachOverlayWindow(boolean focusable) {
        ensureOverlayViews();
        if (mWindowAdded) return;
        mLp = createLayoutParams(focusable);
        try {
            mWm.addView(mRootOverlay, mLp);
            mWindowAdded = true;
        } catch (Throwable t1) {
            // Fallback to TYPE_SYSTEM_ALERT (also below TYPE_INPUT_METHOD)
            try {
                mLp.type = TYPE_SYSTEM_ALERT;
                mWm.addView(mRootOverlay, mLp);
                mWindowAdded = true;
            } catch (Throwable t2) {
                XposedBridge.log(TAG + "Failed adding Spotlight overlay: " + t1 + " / " + t2);
            }
        }
    }

    private void setWindowFocusable(boolean focusable) {
        if (!mWindowAdded || mRootOverlay == null || mLp == null) return;
        int baseFlags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        int newFlags = focusable
                ? baseFlags
                : (baseFlags | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        int newSoftInput = focusable
                ? (WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
                : WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN;
        if (mLp.flags == newFlags && mLp.softInputMode == newSoftInput) return;
        mLp.flags = newFlags;
        mLp.softInputMode = newSoftInput;
        try {
            mWm.updateViewLayout(mRootOverlay, mLp);
        } catch (Throwable ignored) {
        }
    }

    private void beginInteractiveDrag(float initialDy) {
        cancelRunningAnim();
        if (mAppsDirty || mAllApps.isEmpty()) {
            refreshAppsAsync(true);
        }
        ensureOverlayViews();
        // Reset text silently before attaching
        if (mSearchInput != null && mSearchInput.length() > 0) {
            mSearchInput.setText("");
        }
        filterAndRender("");
        // Attach non-focusable during finger drag so keyboard never pops prematurely & frames stay locked at 60-120fps
        attachOverlayWindow(false);
        enableHardwareLayers(true);
        CoverWatchClock.notifyStateChanged();

        float p = clamp01(Math.max(0f, initialDy) / (float) mDragFullDistPx);
        applyVisualProgress(p);
    }

    private void applyVisualProgress(float p) {
        mProgress = p;
        if (mRootOverlay == null) return;

        float clamped = clamp01(p);
        float overshoot = Math.max(0f, p - 1f);

        if (mBackdropView != null) {
            mBackdropView.setAlpha(clamped);
        }
        if (mSearchBar != null) {
            float barAlpha = clamp01(clamped * 1.45f);
            float barScale = 0.93f + 0.07f * clamped + overshoot * 0.04f;
            float barTransY = -dp(26) * (1f - clamped) + dp(14) * overshoot;
            mSearchBar.setAlpha(barAlpha);
            mSearchBar.setScaleX(barScale);
            mSearchBar.setScaleY(barScale);
            mSearchBar.setTranslationY(barTransY);
        }
        if (mResultsCard != null) {
            float cardP = clamp01((clamped - 0.14f) / 0.86f);
            float cardScale = 0.96f + 0.04f * cardP;
            float cardTransY = -dp(18) * (1f - cardP) + dp(16) * overshoot;
            mResultsCard.setAlpha(cardP);
            mResultsCard.setScaleX(cardScale);
            mResultsCard.setScaleY(cardScale);
            mResultsCard.setTranslationY(cardTransY);
        }
    }

    private void snapOpen() {
        snapOpen(720f * mDensity);
    }

    private void snapOpen(float velocityPxPerSec) {
        cancelRunningAnim();
        mOpen = true;
        performTick();
        setWindowFocusable(true);
        CoverWatchClock.notifyStateChanged();

        // True 60fps damped harmonic spring seeded by actual hand swipe velocity!
        final float[] pos = new float[] { mProgress };
        float normVel = velocityPxPerSec / Math.max(100f, (float) mDragFullDistPx);
        final float[] vel = new float[] { Math.max(2.2f, Math.min(14.0f, normVel)) };
        final long[] lastNs = new long[] { 0L };
        enableHardwareLayers(true);
        mVsyncAnimCb = new Choreographer.FrameCallback() {
            @Override
            public void doFrame(long frameTimeNanos) {
                if (mVsyncAnimCb != this) return;
                float dt = (lastNs[0] > 0L)
                        ? Math.min(0.032f, Math.max(0.004f, (frameTimeNanos - lastNs[0]) / 1_000_000_000f))
                        : 0.0167f;
                lastNs[0] = frameTimeNanos;

                float acc = (1f - pos[0]) * 265f - vel[0] * 18.5f;
                vel[0] += acc * dt;
                pos[0] += vel[0] * dt;
                if (pos[0] > 1.36f) {
                    pos[0] = 1.36f;
                    vel[0] *= 0.25f;
                }

                if (Math.abs(1f - pos[0]) < 0.003f && Math.abs(vel[0]) < 0.025f) {
                    mVsyncAnimCb = null;
                    enableHardwareLayers(false);
                    if (mOpen) {
                        applyVisualProgress(1f);
                        focusSearchAndShowIme();
                    }
                    return;
                }
                applyVisualProgress(pos[0]);
                Choreographer.getInstance().postFrameCallback(this);
            }
        };
        Choreographer.getInstance().postFrameCallback(mVsyncAnimCb);

        // Request focus & keyboard immediately (in parallel with snap animation for instant response!)
        focusSearchAndShowIme();
        sMain.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (mOpen && !mDragging) {
                    focusSearchAndShowIme();
                }
            }
        }, 75L);
        sMain.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (mOpen && !mDragging) {
                    focusSearchAndShowIme();
                }
            }
        }, 190L);
    }

    private void dismiss(boolean animate) {
        cancelRunningAnim();
        mOpen = false;
        mDragging = false;
        hideIme();
        if (mSearchInput != null) {
            mSearchInput.clearFocus();
        }
        setWindowFocusable(false);

        if (!mWindowAdded || mRootOverlay == null) {
            CoverWatchClock.notifyStateChanged();
            return;
        }

        if (!animate || mProgress <= 0.02f) {
            detachOverlayWindow();
            CoverWatchClock.notifyStateChanged();
            return;
        }

        enableHardwareLayers(true);
        final float startP = clamp01(mProgress);
        final long durNs = 145L * 1_000_000L;
        final long[] startNs = new long[] { -1L };
        mVsyncAnimCb = new Choreographer.FrameCallback() {
            @Override
            public void doFrame(long frameTimeNanos) {
                if (mVsyncAnimCb != this) return;
                if (startNs[0] < 0L) startNs[0] = frameTimeNanos;
                float raw = (frameTimeNanos - startNs[0]) / (float) durNs;
                if (raw >= 1f) {
                    mVsyncAnimCb = null;
                    enableHardwareLayers(false);
                    if (!mOpen && !mDragging) {
                        detachOverlayWindow();
                        CoverWatchClock.notifyStateChanged();
                    }
                    return;
                }
                float t = CLOSE_INTERP.getInterpolation(Math.max(0f, raw));
                applyVisualProgress(startP * (1f - t));
                Choreographer.getInstance().postFrameCallback(this);
            }
        };
        Choreographer.getInstance().postFrameCallback(mVsyncAnimCb);
    }

    private void detachOverlayWindow() {
        if (!mWindowAdded || mRootOverlay == null) return;
        try {
            mWm.removeViewImmediate(mRootOverlay);
        } catch (Throwable t) {
            try {
                mWm.removeView(mRootOverlay);
            } catch (Throwable ignored) {
            }
        }
        mWindowAdded = false;
        mProgress = 0f;
    }

    private void cancelRunningAnim() {
        if (mVsyncAnimCb != null) {
            try {
                Choreographer.getInstance().removeFrameCallback(mVsyncAnimCb);
            } catch (Throwable ignored) {
            }
            mVsyncAnimCb = null;
        }
    }

    private void enableHardwareLayers(boolean hw) {
        int type = hw ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE;
        if (mSearchBar != null) mSearchBar.setLayerType(type, null);
        if (mResultsCard != null) mResultsCard.setLayerType(type, null);
    }

    private void focusSearchAndShowIme() {
        if (mSearchInput == null || !mWindowAdded) return;
        try {
            mSearchInput.requestFocus();
            mSearchInput.setSelection(mSearchInput.length());
            InputMethodManager imm = (InputMethodManager) mCoverCtx.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(mSearchInput, InputMethodManager.SHOW_IMPLICIT);
            }
        } catch (Throwable ignored) {
        }
    }

    private void hideIme() {
        if (mSearchInput == null) return;
        try {
            InputMethodManager imm = (InputMethodManager) mCoverCtx.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && mSearchInput.getWindowToken() != null) {
                imm.hideSoftInputFromWindow(mSearchInput.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private void performTick() {
        try {
            if (mRootOverlay != null) {
                mRootOverlay.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        } catch (Throwable ignored) {
        }
    }

    // =========================================================================
    // Fast App Indexing, Smart Fuzzy Search & Display 1 Launch
    // =========================================================================

    private void refreshAppsAsync(final boolean rerenderWhenDone) {
        if (mAppsLoading) return;
        mAppsLoading = true;
        sBgExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    PackageManager pm = mAppCtx.getPackageManager();
                    Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
                    mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
                    List<ResolveInfo> infos = pm.queryIntentActivities(mainIntent, 0);

                    List<AppEntry> list = new ArrayList<>();
                    Set<String> seen = new HashSet<>();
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
                            AppEntry entry = new AppEntry(ai.packageName, ai.name, labelStr);
                            Drawable cached = mIconCache.get(key);
                            if (cached != null) {
                                entry.icon = cached;
                            }
                            list.add(entry);
                        }
                    }

                    Collections.sort(list, new Comparator<AppEntry>() {
                        @Override
                        public int compare(AppEntry a, AppEntry b) {
                            return a.labelLower.compareTo(b.labelLower);
                        }
                    });

                    mAllApps = list;
                    mAppsDirty = false;

                    // Pre-warm icons for recent apps in background
                    for (AppEntry e : list) {
                        if (mRecentKeys.contains(e.key) && e.icon == null) {
                            loadIconSync(e);
                        }
                    }

                    if (rerenderWhenDone) {
                        sMain.post(new Runnable() {
                            @Override
                            public void run() {
                                if (mOpen || mDragging) {
                                    String q = mSearchInput != null ? mSearchInput.getText().toString() : "";
                                    filterAndRender(q);
                                }
                            }
                        });
                    }
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "refreshAppsAsync error: " + t);
                } finally {
                    mAppsLoading = false;
                }
            }
        });
    }

    private Drawable loadIconSync(AppEntry entry) {
        if (entry == null) return null;
        Drawable cached = mIconCache.get(entry.key);
        if (cached != null) {
            entry.icon = cached;
            return cached;
        }
        try {
            PackageManager pm = mAppCtx.getPackageManager();
            Drawable raw = pm.getActivityIcon(new ComponentName(entry.packageName, entry.activityName));
            if (raw != null) {
                Drawable scaled = scaleDrawableToIcon(raw, dp(32));
                mIconCache.put(entry.key, scaled);
                entry.icon = scaled;
                return scaled;
            }
        } catch (Throwable ignored) {
        }
        try {
            PackageManager pm = mAppCtx.getPackageManager();
            Drawable raw = pm.getApplicationIcon(entry.packageName);
            if (raw != null) {
                Drawable scaled = scaleDrawableToIcon(raw, dp(32));
                mIconCache.put(entry.key, scaled);
                entry.icon = scaled;
                return scaled;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private Drawable scaleDrawableToIcon(Drawable src, int sizePx) {
        try {
            Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            src.setBounds(0, 0, sizePx, sizePx);
            src.draw(c);
            return new BitmapDrawable(mCoverCtx.getResources(), bmp);
        } catch (Throwable ignored) {
            return src;
        }
    }

    private void bindIconAsync(final ImageView iv, final AppEntry entry) {
        if (entry.icon != null) {
            iv.setImageDrawable(entry.icon);
            return;
        }
        iv.setImageDrawable(null);
        iv.setTag(entry.key);
        sBgExec.execute(new Runnable() {
            @Override
            public void run() {
                final Drawable d = loadIconSync(entry);
                if (d != null) {
                    sMain.post(new Runnable() {
                        @Override
                        public void run() {
                            if (entry.key.equals(iv.getTag())) {
                                iv.setImageDrawable(d);
                            }
                        }
                    });
                }
            }
        });
    }

    private void filterAndRender(String rawQuery) {
        if (mResultsList == null || mSectionHeader == null) return;
        String q = rawQuery != null ? rawQuery.trim().toLowerCase(Locale.ROOT) : "";
        List<AppEntry> all = mAllApps;
        mCurrentMatches.clear();

        if (q.isEmpty()) {
            // Show recently searched apps first, then top alphabetical apps
            Map<String, AppEntry> byKey = new HashMap<>(all.size());
            for (AppEntry e : all) byKey.put(e.key, e);
            for (String key : mRecentKeys) {
                AppEntry e = byKey.get(key);
                if (e != null && !mCurrentMatches.contains(e)) {
                    mCurrentMatches.add(e);
                    if (mCurrentMatches.size() >= MAX_VISIBLE_RESULTS) break;
                }
            }
            if (mCurrentMatches.isEmpty()) {
                for (int i = 0; i < Math.min(MAX_VISIBLE_RESULTS, all.size()); i++) {
                    mCurrentMatches.add(all.get(i));
                }
                mSectionHeader.setText("Apps");
            } else {
                mSectionHeader.setText("Recent");
            }
        } else {
            List<ScoredEntry> scored = new ArrayList<>();
            for (AppEntry e : all) {
                int s = scoreApp(e, q);
                if (s > 0) {
                    int recIdx = mRecentKeys.indexOf(e.key);
                    if (recIdx >= 0) {
                        s += Math.max(5, 36 - recIdx * 4);
                    }
                    scored.add(new ScoredEntry(e, s));
                }
            }
            Collections.sort(scored, new Comparator<ScoredEntry>() {
                @Override
                public int compare(ScoredEntry a, ScoredEntry b) {
                    if (b.score != a.score) return Integer.compare(b.score, a.score);
                    return a.entry.labelLower.compareTo(b.entry.labelLower);
                }
            });
            for (int i = 0; i < Math.min(MAX_VISIBLE_RESULTS, scored.size()); i++) {
                mCurrentMatches.add(scored.get(i).entry);
            }
            mSectionHeader.setText(mCurrentMatches.isEmpty() ? "Search" : "Top Match");
        }

        boolean hasQuery = !q.isEmpty();
        int count = mCurrentMatches.size();
        for (int i = 0; i < mRowPool.size(); i++) {
            ResultRowHolder holder = mRowPool.get(i);
            if (i < count) {
                AppEntry e = mCurrentMatches.get(i);
                holder.boundEntry = e;
                holder.titleView.setText(e.label);
                bindIconAsync(holder.iconView, e);

                boolean isTopMatch = (i == 0);
                holder.root.setBackground(isTopMatch ? holder.topBg : holder.normalBg);
                holder.titleView.setTextColor(isTopMatch ? COL_TEXT_INVERTED : COL_TEXT_PRIMARY);
                holder.enterBadge.setVisibility(isTopMatch ? View.VISIBLE : View.GONE);
                holder.enterBadge.setText(hasQuery ? "\u21B5 OPEN" : "\u21B5");
                holder.root.setVisibility(View.VISIBLE);
            } else {
                holder.boundEntry = null;
                holder.root.setVisibility(View.GONE);
            }
        }

        if (mEmptyView != null) {
            mEmptyView.setVisibility(count == 0 ? View.VISIBLE : View.GONE);
            mEmptyView.setText(all.isEmpty() ? "Loading apps..." : "No matching apps");
        }

        updateResultsMaxHeight();
    }

    private int scoreApp(AppEntry e, String q) {
        if (e.labelLower.equals(q)) return 1000;
        if (e.labelLower.startsWith(q)) {
            return 860 - Math.min(80, e.labelLower.length() - q.length());
        }
        // Word-start match (e.g. "maps" -> "Google Maps")
        for (String w : e.words) {
            if (w != null && w.startsWith(q)) {
                return 720 - Math.min(60, w.length() - q.length());
            }
        }
        // Initials / camelCase acronym match (e.g. "yt" -> "YouTube", "wa" -> "WhatsApp")
        if (q.length() >= 2) {
            if (e.initials.startsWith(q)) return 640;
            if (e.camelInitials.startsWith(q)) return 610;
        }
        // Substring match
        int idx = e.labelLower.indexOf(q);
        if (idx >= 0) {
            return 480 - Math.min(80, idx * 4);
        }
        // Ordered fuzzy subsequence match (e.g. "ig" -> "Instagram", "stg" -> "Settings")
        int qi = 0;
        int firstMatch = -1;
        int lastMatch = -1;
        for (int i = 0; i < e.labelLower.length() && qi < q.length(); i++) {
            if (e.labelLower.charAt(i) == q.charAt(qi)) {
                if (firstMatch < 0) firstMatch = i;
                lastMatch = i;
                qi++;
            }
        }
        if (qi == q.length()) {
            int span = Math.max(0, lastMatch - firstMatch + 1 - q.length());
            return Math.max(220, 340 - span * 8 - firstMatch * 3);
        }
        // Package name fallback
        if (e.pkgLower.contains(q)) {
            return 160;
        }
        return 0;
    }

    private void launchTopMatch() {
        if (mCurrentMatches.isEmpty()) return;
        launchAppEntry(mCurrentMatches.get(0));
    }

    private void launchAppEntry(AppEntry entry) {
        if (entry == null) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - mLastLaunchMs < 250L) return;
        mLastLaunchMs = now;

        recordRecentLaunch(entry.key);
        CoverAppFolderStore.recordAppLaunched(entry.packageName);
        performTick();
        hideIme();

        try {
            Intent launch = new Intent(Intent.ACTION_MAIN);
            launch.addCategory(Intent.CATEGORY_LAUNCHER);
            launch.setComponent(new ComponentName(entry.packageName, entry.activityName));
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);

            ActivityOptions opts = ActivityOptions.makeBasic();
            try {
                XposedHelpers.callMethod(opts, "setLaunchDisplayId", COVER_DISPLAY_ID);
            } catch (Throwable ignored) {
            }
            Bundle bundle = opts.toBundle();
            bundle.putInt("android.activity.launchDisplayId", COVER_DISPLAY_ID);
            mCoverCtx.startActivity(launch, bundle);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "launchAppEntry error for " + entry.key + ": " + t);
        }

        // Fast smooth fade out while the app opens right underneath
        dismiss(true);
    }

    private void loadRecentsFromSettings() {
        try {
            ContentResolver cr = mAppCtx.getContentResolver();
            String raw = Settings.Secure.getString(cr, KEY_RECENT_APPS);
            if (!TextUtils.isEmpty(raw)) {
                mRecentKeys.clear();
                for (String part : raw.split(",")) {
                    String s = part.trim();
                    if (!s.isEmpty() && !mRecentKeys.contains(s)) {
                        mRecentKeys.add(s);
                        if (mRecentKeys.size() >= MAX_RECENT_APPS) break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void recordRecentLaunch(String key) {
        if (TextUtils.isEmpty(key)) return;
        mRecentKeys.remove(key);
        mRecentKeys.addFirst(key);
        while (mRecentKeys.size() > MAX_RECENT_APPS) {
            mRecentKeys.removeLast();
        }
        final String serialized = TextUtils.join(",", mRecentKeys);
        sBgExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Settings.Secure.putString(mAppCtx.getContentResolver(), KEY_RECENT_APPS, serialized);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private int dp(float v) {
        return Math.max(1, Math.round(v * mDensity));
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    /** Crisp custom-drawn Spotlight magnifying glass icon (zero external drawable dependencies). */
    private static final class SearchIconDrawable extends Drawable {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        SearchIconDrawable(int color, float strokeWidth) {
            mPaint.setColor(color);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(strokeWidth);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            if (w <= 0f || h <= 0f) return;
            float r = Math.min(w, h) * 0.30f;
            float cx = b.left + w * 0.43f;
            float cy = b.top + h * 0.43f;
            canvas.drawCircle(cx, cy, r, mPaint);
            float startOff = r * 0.72f;
            canvas.drawLine(cx + startOff, cy + startOff, b.right - w * 0.14f, b.bottom - h * 0.14f, mPaint);
        }

        @Override public void setAlpha(int alpha) { mPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { mPaint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
