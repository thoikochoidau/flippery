package com.yungbae.coversplit;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Typeface;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Apple Watch (watchOS) style compact top-right floating clock for Display 1 (Cover Screen).
 *
 * Visibility rules:
 *  - Always visible in apps, split-screen, and overlays on Display 1.
 *  - Automatically hidden on the main Cover Home screen (SubHomeActivity / Launcher),
 *    when Control Center / Status Bar / Notification Shade is open, or during Lockscreen / AOD.
 *  - Completely non-touchable (FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE) so it never blocks
 *    taps on top-right app buttons.
 */
public final class CoverWatchClock {

    private static final String TAG = "CoverSplit:WatchClock: ";
    private static final int COVER_DISPLAY_ID = 1;
    private static final int TYPE_NAVIGATION_BAR_PANEL = 2024;
    private static final int PRIVATE_FLAG_TRUSTED_OVERLAY = 0x20000000;
    private static final long HEARTBEAT_MS = 2500L;
    private static final ExecutorService sQueryExec = Executors.newSingleThreadExecutor();

    private static volatile CoverWatchClock sInstance;
    private static volatile boolean sSubHomeResumed = false;
    private static volatile boolean sQuickPanelVisible = false;
    private static volatile boolean sTouchLocked = false;
    private static volatile Boolean sLightStatusBarHint = null;
    private static final int COL_CLOCK_LIGHT = 0xFFFFFFFF;
    private static final int COL_CLOCK_DARK  = 0xFF000000;

    private final Context mCoverCtx;
    private final Context mAppCtx;
    private final WindowManager mWm;
    private final PowerManager mPm;
    private final KeyguardManager mKm;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final float mDensity;

    private FrameLayout mRootView;
    private LinearLayout mRowView;
    private CoverTouchLock.LockIconView mLockIcon;
    private TextView mClockTv;
    private WindowManager.LayoutParams mLp;
    private BroadcastReceiver mReceiver;
    private DisplayManager.DisplayListener mDisplayListener;
    private boolean mAttached;
    private boolean mCurrentlyShown;
    private boolean mLockIconShown;
    private boolean mHeartbeatRunning;
    private String mLastTimeText = "";
    private volatile boolean mCachedTopIsHome;
    private volatile boolean mLumaInFlight;
    private volatile IBinder mDisplayToken;
    private boolean mDarkText = false;
    private boolean mHasFirstSample = false;
    private int mCurClockColor = COL_CLOCK_LIGHT;
    private ValueAnimator mColorAnim;
    private final ArgbEvaluator mArgbEval = new ArgbEvaluator();
    private boolean mLoggedCaptureErr = false;

    private final Runnable mHeartbeat = new Runnable() {
        @Override
        public void run() {
            if (!mAttached || !mHeartbeatRunning) return;
            // Pause polling completely while Cover Home is resumed (zero wakeups during Home swipes!)
            if (sSubHomeResumed && !sTouchLocked) {
                mCachedTopIsHome = true;
                refreshVisibilityOnMain();
                mHeartbeatRunning = false;
                return;
            }
            if (mCurrentlyShown) {
                sampleBackgroundLumaAsync();
            }
            refreshVisibilityOnMain();
            if (isInteractive()) {
                mHandler.postDelayed(this, HEARTBEAT_MS);
            } else {
                mHeartbeatRunning = false;
            }
        }
    };

    private CoverWatchClock(Context coverCtx, Context appCtx) {
        mCoverCtx = coverCtx;
        mAppCtx = appCtx;
        mWm = (WindowManager) coverCtx.getSystemService(Context.WINDOW_SERVICE);
        mPm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
        mKm = (KeyguardManager) appCtx.getSystemService(Context.KEYGUARD_SERVICE);
        float d = 2.0f;
        try {
            if (coverCtx.getResources() != null && coverCtx.getResources().getDisplayMetrics() != null) {
                float dens = coverCtx.getResources().getDisplayMetrics().density;
                if (dens > 0f) d = dens;
            }
        } catch (Throwable ignored) {
        }
        mDensity = d;
    }

    public static void installHooks(final ClassLoader cl) {
        // 1. Home lifecycle, and our own sheets opening or closing over an app
        CoverHomeEvents.add(new CoverHomeEvents.Listener() {
            @Override void onResume(Activity a) { sSubHomeResumed = true; notifyStateChanged(); }
            @Override void onPause(Activity a) { sSubHomeResumed = false; notifyStateChanged(); }

            @Override
            void onWindowAdded(View root, WindowManager.LayoutParams lp, String title, Display d) {
                if (title.startsWith("Cover") && !title.equals("CoverWatchClock")) notifyStateChanged();
            }

            @Override void onWindowRemoved(View root) { notifyStateChanged(); }
        });

        // 2. Start watch clock & track Control Center / Status Bar panel expansion
        try {
            Class<?> qpWinCtrlClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.subscreen.SubScreenQuickPanelWindowController", cl);
            if (qpWinCtrlClass != null) {
                XposedBridge.hookAllConstructors(qpWinCtrlClass, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object ctxObj = XposedHelpers.getObjectField(param.thisObject, "mContext");
                            if (ctxObj instanceof Context) {
                                ensureStarted((Context) ctxObj);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });

                XposedHelpers.findAndHookMethod(
                        qpWinCtrlClass,
                        "updatePanelExpansion",
                        float.class,
                        boolean.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    float frac = 0f;
                                    if (param.args != null && param.args.length >= 1 && param.args[0] instanceof Number) {
                                        frac = ((Number) param.args[0]).floatValue();
                                    }
                                    boolean expanded = false;
                                    try {
                                        expanded = XposedHelpers.getBooleanField(param.thisObject, "mPanelExpanded");
                                    } catch (Throwable ignored) {
                                    }
                                    boolean vis = expanded || frac > 0.02f;
                                    if (sQuickPanelVisible != vis) {
                                        sQuickPanelVisible = vis;
                                        notifyStateChanged();
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        });
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SubScreenQuickPanelWindowController: " + t);
        }

        // 4. Fallback appearance hint from CommandQueue.onSystemBarAttributesChanged (for secure/DRM windows)
        try {
            Class<?> cqClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.CommandQueue", cl);
            if (cqClass != null) {
                XposedBridge.hookAllMethods(cqClass, "onSystemBarAttributesChanged", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args == null || param.args.length < 2) return;
                            if (!(param.args[0] instanceof Integer) || !(param.args[1] instanceof Integer)) return;
                            int dispId = ((Integer) param.args[0]).intValue();
                            if (dispId != COVER_DISPLAY_ID) return;
                            int appearance = ((Integer) param.args[1]).intValue();
                            sLightStatusBarHint = Boolean.valueOf((appearance & 0x8) != 0);
                            notifyStateChanged();
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } catch (Throwable ignored) {
        }

        XposedBridge.log(TAG + "Installed hooks for borderless adaptive top-right cover clock");
    }

    public static synchronized void ensureStarted(Context baseCtx) {
        if (baseCtx != null) {
            CoverTouchLock.ensureSystemUiStarted(baseCtx);
        }
        if (sInstance != null && sInstance.mAttached) return;
        if (baseCtx == null) return;
        try {
            DisplayManager dm = (DisplayManager) baseCtx.getSystemService(Context.DISPLAY_SERVICE);
            Display coverDisplay = dm != null ? dm.getDisplay(COVER_DISPLAY_ID) : null;
            if (coverDisplay == null) return;

            Context coverCtx = baseCtx.createDisplayContext(coverDisplay);
            Context appCtx = baseCtx.getApplicationContext() != null ? baseCtx.getApplicationContext() : baseCtx;
            if (sInstance == null) {
                sInstance = new CoverWatchClock(coverCtx, appCtx);
            }
            sInstance.attachOnMain();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "ensureStarted error: " + t);
        }
    }

    public static void setTouchLocked(final boolean locked) {
        sTouchLocked = locked;
        final CoverWatchClock inst = sInstance;
        if (inst == null) return;
        inst.mHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!inst.mAttached) return;
                inst.updateTimeText();
                inst.refreshVisibilityOnMain();
                if (locked) {
                    inst.ensureHeartbeat();
                    inst.sampleBackgroundLumaAsync();
                    inst.mHandler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (inst.mAttached && inst.mCurrentlyShown) {
                                inst.sampleBackgroundLumaAsync();
                            }
                        }
                    }, 220L);
                }
            }
        });
    }

    public static void notifyStateChanged() {
        final CoverWatchClock inst = sInstance;
        if (inst == null) return;
        inst.mHandler.post(new Runnable() {
            @Override
            public void run() {
                if (sSubHomeResumed && !sTouchLocked) {
                    inst.mCachedTopIsHome = true;
                    inst.refreshVisibilityOnMain();
                } else {
                    if (sSubHomeResumed) {
                        inst.mCachedTopIsHome = true;
                    } else {
                        inst.refreshTopTaskAsync();
                    }
                    inst.updateTimeText();
                    inst.refreshVisibilityOnMain();
                    inst.ensureHeartbeat();
                }
            }
        });
    }

    private void refreshTopTaskAsync() {
        mCachedTopIsHome = CoverTaskState.isHomeTop();
    }

    private int dp(float v) {
        return Math.round(v * mDensity);
    }

    private void attachOnMain() {
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mAttached || mWm == null) return;
                try {
                    mRootView = new FrameLayout(mCoverCtx);
                    mRootView.setClickable(false);
                    mRootView.setFocusable(false);

                    mRowView = new LinearLayout(mCoverCtx);
                    mRowView.setOrientation(LinearLayout.HORIZONTAL);
                    mRowView.setGravity(Gravity.CENTER_VERTICAL);
                    mRowView.setClickable(false);
                    mRowView.setFocusable(false);

                    // Main clock — pure text, no border/pill; +1px larger than 14sp; color adapts dynamically (white/black)
                    mClockTv = new TextView(mCoverCtx);
                    mClockTv.setBackground(null);
                    mClockTv.setTextColor(mCurClockColor);
                    float clockPx = TypedValue.applyDimension(
                            TypedValue.COMPLEX_UNIT_SP, 14.0f,
                            mCoverCtx.getResources().getDisplayMetrics()) + 1.0f;
                    mClockTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, clockPx);
                    mClockTv.setIncludeFontPadding(false);
                    mClockTv.setSingleLine(true);
                    mClockTv.setGravity(Gravity.END);
                    mClockTv.setPadding(0, 0, 0, 0);
                    mClockTv.setLetterSpacing(-0.02f);
                    try {
                        mClockTv.setFontFeatureSettings("tnum");
                    } catch (Throwable ignored) {
                    }
                    try {
                        // Weight 600 (SemiBold) — authentic watchOS status-bar clock typography
                        mClockTv.setTypeface(Typeface.create(Typeface.SANS_SERIF, 600, false));
                    } catch (Throwable ignored) {
                        mClockTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                    }

                    // Small crisp padlock icon on the LEFT side of the floating clock (shown when Touch Lock is ON)
                    int iconH = Math.max(dp(11), Math.round(clockPx * 0.78f));
                    int iconW = Math.max(dp(9), Math.round(iconH * 0.84f));
                    mLockIcon = new CoverTouchLock.LockIconView(mCoverCtx, mCurClockColor);
                    mLockIcon.setTranslationY(-0.5f * mDensity);
                    mLockIcon.setAlpha(0f);
                    mLockIcon.setVisibility(View.GONE);
                    LinearLayout.LayoutParams lockLp = new LinearLayout.LayoutParams(iconW, iconH);
                    lockLp.gravity = Gravity.CENTER_VERTICAL;
                    lockLp.rightMargin = dp(4);
                    mRowView.addView(mLockIcon, lockLp);

                    LinearLayout.LayoutParams clockLp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT);
                    clockLp.gravity = Gravity.CENTER_VERTICAL;
                    mRowView.addView(mClockTv, clockLp);

                    mRootView.addView(mRowView, new FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                            FrameLayout.LayoutParams.WRAP_CONTENT));

                    mLp = new WindowManager.LayoutParams(
                            WindowManager.LayoutParams.WRAP_CONTENT,
                            WindowManager.LayoutParams.WRAP_CONTENT,
                            TYPE_NAVIGATION_BAR_PANEL,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                    | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                            PixelFormat.TRANSLUCENT);
                    mLp.gravity = Gravity.TOP | Gravity.RIGHT;
                    // Shifted a few px left (16dp vs 11dp) to align flush with the top bar + cutout clear
                    int[] cutOff = computeTopRightCutoutClearance();
                    mLp.x = dp(16) + cutOff[0];
                    mLp.y = dp(6) + cutOff[1];
                    mLp.setTitle("CoverWatchClock");
                    try {
                        XposedHelpers.setIntField(mLp, "layoutInDisplayCutoutMode", 3);
                    } catch (Throwable ignored) {
                    }
                    try {
                        int pf = XposedHelpers.getIntField(mLp, "privateFlags");
                        XposedHelpers.setIntField(mLp, "privateFlags", pf | PRIVATE_FLAG_TRUSTED_OVERLAY);
                    } catch (Throwable ignored) {
                    }

                    mRootView.setAlpha(0f);
                    mRootView.setVisibility(View.GONE);
                    mWm.addView(mRootView, mLp);
                    mAttached = true;

                    registerReceivers();
                    registerDisplayListener();
                    CoverTaskState.ensureStarted();
                    CoverTaskState.addListener(new Runnable() {
                        @Override
                        public void run() {
                            refreshTopTaskAsync();
                            refreshVisibilityOnMain();
                            // Let the new app finish drawing before picking black or white text.
                            mHandler.postDelayed(new Runnable() {
                                @Override public void run() { sampleBackgroundLumaAsync(); }
                            }, 350L);
                        }
                    });
                    mCachedTopIsHome = sSubHomeResumed;
                    refreshTopTaskAsync();
                    updateTimeText();
                    refreshVisibilityOnMain();
                    ensureHeartbeat();

                    XposedBridge.log(TAG + "Attached watchOS-style top-right clock on Display 1");
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "attachOnMain error: " + t);
                }
            }
        });
    }

    private void registerReceivers() {
        if (mReceiver != null) return;
        try {
            mReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    String action = intent != null ? intent.getAction() : null;
                    if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                        sTouchLocked = false;
                        mHeartbeatRunning = false;
                        mHandler.removeCallbacks(mHeartbeat);
                        setLockIconShown(false, false);
                        setClockShown(false, false);
                        return;
                    }
                    refreshTopTaskAsync();
                    updateTimeText();
                    refreshVisibilityOnMain();
                    ensureHeartbeat();
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_TIME_TICK);
            filter.addAction(Intent.ACTION_TIME_CHANGED);
            filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            mAppCtx.registerReceiver(mReceiver, filter);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "registerReceivers error: " + t);
        }
    }

    /** Returns { rightCutoutPx, topCutoutPx } so top-right clock stays clear of notch in rot 90 & 180. */
    private int[] computeTopRightCutoutClearance() {
        CoverGeometry g = CoverGeometry.current(mAppCtx);
        return new int[] { g.right, g.top };
    }

    private void updateCutoutPosition() {
        if (!mAttached || mLp == null || mRootView == null || mWm == null) return;
        try {
            int[] cutOff = computeTopRightCutoutClearance();
            int wantX = dp(16) + cutOff[0];
            int wantY = dp(6) + cutOff[1];
            if (mLp.x != wantX || mLp.y != wantY) {
                mLp.x = wantX;
                mLp.y = wantY;
                mWm.updateViewLayout(mRootView, mLp);
            }
        } catch (Throwable ignored) {
        }
    }

    private void registerDisplayListener() {
        if (mDisplayListener != null) return;
        try {
            DisplayManager dm = (DisplayManager) mAppCtx.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return;
            mDisplayListener = new DisplayManager.DisplayListener() {
                @Override public void onDisplayAdded(int displayId) {}
                @Override public void onDisplayRemoved(int displayId) {}
                @Override
                public void onDisplayChanged(int displayId) {
                    if (displayId == COVER_DISPLAY_ID) {
                        updateCutoutPosition();
                    }
                }
            };
            dm.registerDisplayListener(mDisplayListener, mHandler);
        } catch (Throwable ignored) {
        }
    }

    private void ensureHeartbeat() {
        if (!mAttached || mHeartbeatRunning || (sSubHomeResumed && !sTouchLocked)) return;
        if (!isInteractive()) return;
        mHeartbeatRunning = true;
        mHandler.removeCallbacks(mHeartbeat);
        mHandler.postDelayed(mHeartbeat, HEARTBEAT_MS);
    }

    private boolean isInteractive() {
        try {
            return mPm == null || mPm.isInteractive();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private boolean isKeyguardLocked() {
        try {
            return mKm != null && mKm.isKeyguardLocked();
        } catch (Throwable ignored) {
            return false;
        }
    }

    

    private boolean shouldShowClock() {
        if (!isInteractive()) return false;
        if (isKeyguardLocked()) return false;
        if (sSubHomeResumed || mCachedTopIsHome) return false;
        if (sQuickPanelVisible) return false;
        if (CoverControlCenter.isPanelExpanded()) return false;
        if (CoverControlCenterCustomizer.isOpen()) return false;
        if (CoverNotificationShade.isOpen()) return false;
        if (CoverSpotlight.isOpen()) return false;
        if (CoverAppFolderWidget.isCustomizerOpen()) return false;
        return true;
    }

    private void updateTimeText() {
        if (mClockTv == null) return;
        try {
            boolean is24 = DateFormat.is24HourFormat(mAppCtx);
            String pattern = is24 ? "HH:mm" : "h:mm";
            String formatted = new SimpleDateFormat(pattern, Locale.getDefault()).format(new Date());
            if (!formatted.equals(mLastTimeText)) {
                mLastTimeText = formatted;
                mClockTv.setText(formatted);
            }
        } catch (Throwable ignored) {
        }
    }

    private void refreshVisibilityOnMain() {
        if (!mAttached || mRootView == null) return;
        boolean showClock = shouldShowClock();
        boolean showLock = sTouchLocked && isInteractive();
        if (mClockTv != null) {
            int wantClockVis = showClock ? View.VISIBLE : View.GONE;
            if (mClockTv.getVisibility() != wantClockVis) {
                mClockTv.setVisibility(wantClockVis);
            }
        }
        if (mLockIcon != null) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) mLockIcon.getLayoutParams();
            int wantRightMargin = showClock ? dp(4) : 0;
            if (lp != null && lp.rightMargin != wantRightMargin) {
                lp.rightMargin = wantRightMargin;
                mLockIcon.setLayoutParams(lp);
            }
            setLockIconShown(showLock, mCurrentlyShown);
        }
        setClockShown(showClock || showLock, true);
    }

    private void setLockIconShown(boolean show, boolean animate) {
        if (mLockIcon == null) return;
        if (show == mLockIconShown) return;
        mLockIconShown = show;
        mLockIcon.animate().cancel();
        if (show) {
            mLockIcon.setVisibility(View.VISIBLE);
            if (animate) {
                mLockIcon.setAlpha(0f);
                mLockIcon.setScaleX(0.72f);
                mLockIcon.setScaleY(0.72f);
                mLockIcon.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(170L)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            } else {
                mLockIcon.setAlpha(1f);
                mLockIcon.setScaleX(1f);
                mLockIcon.setScaleY(1f);
            }
        } else {
            if (animate) {
                mLockIcon.animate()
                        .alpha(0f)
                        .scaleX(0.72f)
                        .scaleY(0.72f)
                        .setDuration(130L)
                        .withEndAction(new Runnable() {
                            @Override
                            public void run() {
                                if (!mLockIconShown && mLockIcon != null) {
                                    mLockIcon.setVisibility(View.GONE);
                                }
                            }
                        })
                        .start();
            } else {
                mLockIcon.setAlpha(0f);
                mLockIcon.setScaleX(1f);
                mLockIcon.setScaleY(1f);
                mLockIcon.setVisibility(View.GONE);
            }
        }
    }

    private IBinder resolveCoverDisplayToken() {
        IBinder tok = mDisplayToken;
        if (tok != null) return tok;
        try {
            Class<?> scClass = Class.forName("android.view.SurfaceControl");
            DisplayManager dm = (DisplayManager) mAppCtx.getSystemService(Context.DISPLAY_SERVICE);
            Display cover = dm != null ? dm.getDisplay(COVER_DISPLAY_ID) : null;
            if (cover != null) {
                try {
                    Object addr = XposedHelpers.callMethod(cover, "getAddress");
                    if (addr != null) {
                        Object t = XposedHelpers.callStaticMethod(scClass, "getDisplayToken", addr);
                        if (t instanceof IBinder) {
                            mDisplayToken = (IBinder) t;
                            return mDisplayToken;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            Object idsObj = XposedHelpers.callStaticMethod(scClass, "getPhysicalDisplayIds");
            if (idsObj instanceof long[]) {
                long[] ids = (long[]) idsObj;
                if (ids.length > 1) {
                    Object t = XposedHelpers.callStaticMethod(scClass, "getPhysicalDisplayToken", ids[1]);
                    if (t instanceof IBinder) {
                        mDisplayToken = (IBinder) t;
                        return mDisplayToken;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * Captures a tiny downscaled snapshot of Display 1 (excluding our own clock SurfaceControl)
     * off the main thread and computes perceptual luminance directly behind the clock + netspeed,
     * dynamically flipping pure text between black (light bg) and white (dark bg).
     */
    private void sampleBackgroundLumaAsync() {
        if (!mAttached || !mCurrentlyShown || mRootView == null || mLumaInFlight) return;
        final int viewW = mRootView.getWidth();
        final int viewH = mRootView.getHeight();
        if (viewW <= 0 || viewH <= 0) return;

        final int[] loc = new int[2];
        mRootView.getLocationOnScreen(loc);

        int dispW = 0;
        int dispH = 0;
        try {
            Display d = mRootView.getDisplay();
            if (d == null) {
                DisplayManager dm = (DisplayManager) mAppCtx.getSystemService(Context.DISPLAY_SERVICE);
                if (dm != null) d = dm.getDisplay(COVER_DISPLAY_ID);
            }
            if (d != null) {
                Point sz = new Point();
                d.getRealSize(sz);
                dispW = sz.x;
                dispH = sz.y;
            }
        } catch (Throwable ignored) {
        }
        if (dispW <= 0 || dispH <= 0) return;

        final float fx0 = Math.max(0f, Math.min(1f, (loc[0] - dp(4)) / (float) dispW));
        final float fy0 = Math.max(0f, Math.min(1f, (loc[1] - dp(2)) / (float) dispH));
        final float fx1 = Math.max(fx0, Math.min(1f, (loc[0] + viewW + dp(4)) / (float) dispW));
        final float fy1 = Math.max(fy0, Math.min(1f, (loc[1] + viewH + dp(2)) / (float) dispH));

        Object ownSc = null;
        try {
            Object vri = XposedHelpers.callMethod(mRootView, "getViewRootImpl");
            if (vri != null) {
                Object sc = XposedHelpers.callMethod(vri, "getSurfaceControl");
                if (sc != null) {
                    Object valid = XposedHelpers.callMethod(sc, "isValid");
                    if (Boolean.TRUE.equals(valid)) {
                        ownSc = sc;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        final Object excludeSc = ownSc;

        mLumaInFlight = true;
        sQueryExec.execute(new Runnable() {
            @Override
            public void run() {
                float luma = -1f;
                Bitmap hw = null;
                Bitmap sw = null;
                try {
                    IBinder token = resolveCoverDisplayToken();
                    if (token != null) {
                        Class<?> scCls = null;
                        Class<?> builderCls = null;
                        try {
                            scCls = Class.forName("android.window.ScreenCaptureInternal");
                            builderCls = Class.forName("android.window.ScreenCaptureInternal$DisplayCaptureArgs$Builder");
                        } catch (Throwable ignored) {
                            scCls = Class.forName("android.window.ScreenCapture");
                            builderCls = Class.forName("android.window.ScreenCapture$DisplayCaptureArgs$Builder");
                        }
                        Object builder = XposedHelpers.newInstance(builderCls, token);
                        try {
                            XposedHelpers.callMethod(builder, "setFrameScale", Float.valueOf(0.15f));
                        } catch (Throwable ignored) {
                            try {
                                XposedHelpers.setObjectField(builder, "mFrameScaleX", Float.valueOf(0.15f));
                                XposedHelpers.setObjectField(builder, "mFrameScaleY", Float.valueOf(0.15f));
                            } catch (Throwable ignored2) {
                            }
                        }
                        if (excludeSc != null) {
                            try {
                                // The window can go away between the check above and this thread. A dead
                                // layer makes build() throw, so leave it out instead.
                                android.view.SurfaceControl sc = (android.view.SurfaceControl) excludeSc;
                                if (sc.isValid()) {
                                    XposedHelpers.setObjectField(builder, "mExcludeLayers",
                                            new android.view.SurfaceControl[] { sc });
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        Object args = XposedHelpers.callMethod(builder, "build");
                        Object buf = XposedHelpers.callStaticMethod(scCls, "captureDisplay", args);
                        if (buf != null) {
                            Object bmpObj = XposedHelpers.callMethod(buf, "asBitmap");
                            if (bmpObj instanceof Bitmap) {
                                hw = (Bitmap) bmpObj;
                                sw = hw.copy(Bitmap.Config.ARGB_8888, false);
                                if (sw != null && sw.getWidth() > 0 && sw.getHeight() > 0) {
                                    int bw = sw.getWidth();
                                    int bh = sw.getHeight();
                                    int x0 = Math.max(0, Math.min(bw - 1, Math.round(fx0 * bw)));
                                    int y0 = Math.max(0, Math.min(bh - 1, Math.round(fy0 * bh)));
                                    int x1 = Math.max(x0 + 1, Math.min(bw, Math.round(fx1 * bw)));
                                    int y1 = Math.max(y0 + 1, Math.min(bh, Math.round(fy1 * bh)));
                                    double sumLuma = 0.0;
                                    int count = 0;
                                    for (int y = y0; y < y1; y++) {
                                        for (int x = x0; x < x1; x++) {
                                            int px = sw.getPixel(x, y);
                                            int r = (px >> 16) & 0xFF;
                                            int g = (px >> 8) & 0xFF;
                                            int b = px & 0xFF;
                                            sumLuma += (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
                                            count++;
                                        }
                                    }
                                    if (count > 0) {
                                        luma = (float) (sumLuma / count);
                                    }
                                }
                            }
                        }
                    }
                } catch (Throwable t) {
                    if (!mLoggedCaptureErr) {
                        mLoggedCaptureErr = true;
                        XposedBridge.log(TAG + "ScreenCapture luma sample fallback: " + t);
                    }
                } finally {
                    if (sw != null && !sw.isRecycled()) sw.recycle();
                    if (hw != null && !hw.isRecycled()) hw.recycle();
                    mLumaInFlight = false;
                }

                final float measuredLuma = luma;
                mHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!mAttached || mClockTv == null) return;
                        boolean targetDark = mDarkText;
                        if (measuredLuma >= 0f) {
                            if (!mHasFirstSample) {
                                mHasFirstSample = true;
                                targetDark = measuredLuma > 0.50f;
                            } else if (!mDarkText && measuredLuma > 0.56f) {
                                targetDark = true;
                            } else if (mDarkText && measuredLuma < 0.44f) {
                                targetDark = false;
                            }
                        } else if (sLightStatusBarHint != null) {
                            targetDark = sLightStatusBarHint.booleanValue();
                        }
                        setAdaptiveDarkText(targetDark);
                    }
                });
            }
        });
    }

    private void setAdaptiveDarkText(boolean dark) {
        int wantClock = dark ? COL_CLOCK_DARK : COL_CLOCK_LIGHT;
        if (dark == mDarkText && mCurClockColor == wantClock) return;
        mDarkText = dark;
        final int fromClock = mCurClockColor;
        final int toClock = wantClock;
        if (mColorAnim != null) {
            mColorAnim.cancel();
        }
        mColorAnim = ValueAnimator.ofFloat(0f, 1f);
        mColorAnim.setDuration(180L);
        mColorAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                float f = ((Float) animation.getAnimatedValue()).floatValue();
                mCurClockColor = ((Integer) mArgbEval.evaluate(f, fromClock, toClock)).intValue();
                if (mClockTv != null) mClockTv.setTextColor(mCurClockColor);
                if (mLockIcon != null) mLockIcon.setIconColor(mCurClockColor);
            }
        });
        mColorAnim.start();
    }

    private void setClockShown(boolean show, boolean animate) {
        if (mRootView == null) return;
        if (show == mCurrentlyShown) return;
        mCurrentlyShown = show;
        mRootView.animate().cancel();
        if (show) {
            mRootView.setVisibility(View.VISIBLE);
            mHandler.post(new Runnable() {
                @Override public void run() { sampleBackgroundLumaAsync(); }
            });
            mHandler.postDelayed(new Runnable() {
                @Override public void run() { sampleBackgroundLumaAsync(); }
            }, 220L);
            if (animate) {
                mRootView.animate().alpha(1f).setDuration(150L).start();
            } else {
                mRootView.setAlpha(1f);
            }
        } else {
            if (animate) {
                mRootView.animate()
                        .alpha(0f)
                        .setDuration(120L)
                        .withEndAction(new Runnable() {
                            @Override
                            public void run() {
                                if (!mCurrentlyShown && mRootView != null) {
                                    mRootView.setVisibility(View.GONE);
                                }
                            }
                        })
                        .start();
            } else {
                mRootView.setAlpha(0f);
                mRootView.setVisibility(View.GONE);
            }
        }
    }
}
