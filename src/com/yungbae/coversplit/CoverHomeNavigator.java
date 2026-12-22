package com.yungbae.coversplit;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.BatchedInputEventReceiver;
import android.view.Choreographer;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.InputMonitor;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Native-grade Android Gesture Navigation Bar for Galaxy Z Flip Cover Screen (Display 1).
 *
 * Uses Android's real gesture architecture:
 *  - Non-touchable floating Android gesture handle (FLAG_NOT_TOUCHABLE) so it NEVER blocks
 *    taps on app buttons, keyboards, or scrubbers near the bottom edge.
 *  - Display 1 SPY InputMonitor + BatchedInputEventReceiver synced to VSync (Choreographer),
 *    calling pilferPointers() ONLY once an actual swipe gesture passes touch slop.
 *  - Full Android default gesture set:
 *      * Swipe up               -> Home on Display 1 (drag back down to cancel)
 *      * Swipe up & hold        -> Recents on Display 1 (MotionPauseDetector + haptic tick)
 *      * Swipe left / right     -> Quick-switch recent apps on Display 1 (4s carousel session)
 *  - Cutout-aware & rotation-aware across all orientations of Display 1.
 */
public final class CoverHomeNavigator {
    private static final String TAG = "CoverSplit:Nav: ";
    private static final int COVER_DISPLAY_ID = 1;
    private static final int TYPE_NAVIGATION_BAR_PANEL = 2024;

    private static final int STATE_IDLE = 0;
    private static final int STATE_PENDING = 1;
    private static final int STATE_SWIPE_UP = 2;
    private static final int STATE_SWIPE_HORIZ = 3;

    private static final long HOLD_DELAY_MS = 200L;
    private static final long QUICK_SWITCH_SESSION_MS = 4000L;

    private static volatile CoverHomeNavigator sInstance;
    private static volatile Object sRecentsInstance;
    private static volatile Object sLauncherProxyService;

    private final Context mBaseCtx;
    private final Context mCoverCtx;
    private final DisplayManager mDm;
    private final KeyguardManager mKm;
    private final ActivityManager mAm;
    private final ClassLoader mClassLoader;
    private final WindowManager mWm;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private volatile float mDensity;

    /** Invisible 1x1 view: vibration needs an attached window on this display. */
    private View mHapticView;
    private WindowManager.LayoutParams mLp;
    private boolean mAttached;
    private boolean mHiddenByQuickPanel;
    private volatile boolean mNativeLauncherGesturesReady;
    private boolean mLauncherHandshakeRegistered;

    // Display 1 contour-aware bottom gesture region (updated on display change / rotation)
    private int mDispW = 1040;
    private int mDispH = 1000;
    private boolean mHasBottomCutout = false;
    private final Rect mBottomCutoutRect = new Rect();

    // Live gesture tracking state
    private int mGestureState = STATE_IDLE;
    private int mActivePointerId = MotionEvent.INVALID_POINTER_ID;
    private float mDownX;
    private float mDownY;
    private float mHoldAnchorX;
    private float mHoldAnchorY;
    private boolean mInHoldZone;
    private boolean mRecentsTriggered;
    private boolean mUsingLiveEngine;
    private boolean mClosingNotifShade;
    private boolean mLockedUnlockPending;
    private VelocityTracker mVt;

    // Quick-switch recent app carousel session (matches Android Launcher quick-switch)
    private final List<Integer> mSwitchSessionTaskIds = new ArrayList<>();
    private int mSwitchSessionIndex = 0;
    private long mSwitchSessionTimeMs = 0L;
    private int mTouchSeq;
    private int mHapticIndex = Integer.MIN_VALUE;

    private final Runnable mHoldRunnable = new Runnable() {
        @Override
        public void run() {
            if (mGestureState != STATE_SWIPE_UP || mRecentsTriggered) return;
            mRecentsTriggered = true;
            mUsingLiveEngine = false;
            performTick();
            // Runs immediately when no card is being dragged.
            CoverGestureEngine.settleForRecents(new Runnable() {
                @Override
                public void run() {
                    triggerRecents();
                }
            });
        }
    };

    private CoverHomeNavigator(Context baseCtx, Context coverCtx, DisplayManager dm, ClassLoader cl) {
        mBaseCtx = (baseCtx != null && baseCtx.getApplicationContext() != null)
                ? baseCtx.getApplicationContext() : baseCtx;
        mCoverCtx = coverCtx;
        mDm = dm;
        mKm = (KeyguardManager) coverCtx.getSystemService(Context.KEYGUARD_SERVICE);
        mAm = (ActivityManager) coverCtx.getSystemService(Context.ACTIVITY_SERVICE);
        mClassLoader = cl;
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
    }

    public static synchronized void ensureStarted(Context baseCtx, ClassLoader cl) {
        if (sInstance != null && sInstance.mAttached) return;
        try {
            DisplayManager dm = (DisplayManager) baseCtx.getSystemService(Context.DISPLAY_SERVICE);
            Display coverDisplay = dm != null ? dm.getDisplay(COVER_DISPLAY_ID) : null;
            if (coverDisplay == null) return;

            Context coverCtx = baseCtx.createDisplayContext(coverDisplay);
            if (sInstance == null) {
                sInstance = new CoverHomeNavigator(baseCtx, coverCtx, dm, cl);
            }
            sInstance.attachOnMain();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "ensureStarted error: " + t);
        }
    }

    public static void setRecentsInstance(Object recents) {
        sRecentsInstance = recents;
    }

    public static void setLauncherProxyService(Object proxyService) {
        sLauncherProxyService = proxyService;
    }

    public static boolean isCoverOnlyActive() {
        CoverHomeNavigator inst = sInstance;
        if (inst == null || inst.mDm == null) return false;
        try {
            Display d1 = inst.mDm.getDisplay(COVER_DISPLAY_ID);
            // Inner screen (display 0) is DEAD: ignore its state, gate only on the cover being ON.
            // See memory "zflip-inner-screen-dead".
            return d1 != null && d1.getState() == Display.STATE_ON;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void setQuickPanelExpanded(final boolean expanded) {
        CoverImeHideButton.setQuickPanelVisible(expanded);
        final CoverHomeNavigator inst = sInstance;
        if (inst == null) return;
        inst.notifyLauncherPanelState(expanded);
        inst.mHandler.post(new Runnable() {
            @Override
            public void run() {
                inst.mHiddenByQuickPanel = expanded;
                if (expanded) {
                    inst.cancelActiveGesture();
                }
            }
        });
    }

    private void updateDisplayGeometry() {
        Display d = CoverGeometry.display(mBaseCtx);
        CoverGeometry g = CoverGeometry.of(d);
        if (d != null) {
            DisplayMetrics dm = new DisplayMetrics();
            d.getRealMetrics(dm);
            if (dm.density > 0f) mDensity = dm.density;
        }
        mDispW = g.width;
        mDispH = g.height;
        mHasBottomCutout = g.bottom > 0;
        if (mHasBottomCutout) {
            if (g.notch.bottom >= g.height - dp(12) && g.notch.width() > 0) {
                mBottomCutoutRect.set(g.notch);
            } else {
                mBottomCutoutRect.set(g.width / 2, g.height - g.bottom, g.width, g.height);
            }
        } else {
            mBottomCutoutRect.setEmpty();
        }
    }

    private void attachOnMain() {
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mAttached || mWm == null) return;
                try {
                    updateDisplayGeometry();
                    mHapticView = new View(mCoverCtx);
                    mLp = new WindowManager.LayoutParams(
                            1,
                            1,
                            TYPE_NAVIGATION_BAR_PANEL,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                                    | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                            PixelFormat.TRANSLUCENT);
                    mLp.gravity = Gravity.BOTTOM | Gravity.LEFT;
                    mLp.setTitle("CoverHomeNavigator");
                    try {
                        XposedHelpers.setIntField(mLp, "layoutInDisplayCutoutMode", 3);
                    } catch (Throwable ignored) {
                    }
                    try {
                        int pf = XposedHelpers.getIntField(mLp, "privateFlags");
                        XposedHelpers.setIntField(mLp, "privateFlags", pf | 0x20000000);
                    } catch (Throwable ignored) {
                    }
                    mWm.addView(mHapticView, mLp);

                    CoverTaskState.ensureStarted();
                    CoverGestureRouter.register(mCoverCtx, CoverGestureRouter.SLOT_NAV,
                            new CoverGestureRouter.Target() {
                                @Override
                                public boolean onCoverTouch(MotionEvent ev) {
                                    handleSpyMotionEvent(ev);
                                    return mGestureState != STATE_IDLE;
                                }
                            });
                    mAttached = true;

                    if (mDm != null) {
                        mDm.registerDisplayListener(new DisplayManager.DisplayListener() {
                            @Override public void onDisplayAdded(int displayId) {}
                            @Override public void onDisplayRemoved(int displayId) {}
                            @Override
                            public void onDisplayChanged(int displayId) {
                                if (displayId == COVER_DISPLAY_ID) updateDisplayGeometry();
                            }
                        }, mHandler);
                    }

                    XposedBridge.log(TAG + "Home gestures attached (" + mDispW + "x" + mDispH + ")");
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "attachOnMain error: " + t);
                }
            }
        });
    }

    private boolean isCoverDisplayOnAndUnlocked() {
        if (mKm != null) {
            try {
                if (mKm.isKeyguardLocked()) return false;
            } catch (Throwable ignored) {
            }
        }
        if (mDm != null) {
            try {
                Display d = mDm.getDisplay(COVER_DISPLAY_ID);
                if (d != null && d.getState() != Display.STATE_ON) return false;
            } catch (Throwable ignored) {
            }
        }
        return true;
    }

    private boolean isCoverDisplayInteractive() {
        if (mHiddenByQuickPanel) return false;
        return isCoverDisplayOnAndUnlocked();
    }

    /** True when the cover is locked (secure keyguard up) but its display is ON — the only state in
     *  which we honor a bottom-edge swipe-up as a request to raise the unlock bouncer. */
    private boolean isCoverLockedScreenOn() {
        try {
            if (mKm == null || !mKm.isKeyguardLocked()) return false;
        } catch (Throwable ignored) {
            return false;
        }
        if (mDm != null) {
            try {
                Display d = mDm.getDisplay(COVER_DISPLAY_ID);
                if (d == null || d.getState() != Display.STATE_ON) return false;
            } catch (Throwable ignored) {
                return false;
            }
        }
        return true;
    }

    /**
     * Full-width stepped contour hit-test for Galaxy Z Flip Cover Screen bottom edge:
     *  - Unobstructed bottom ear (left side in rot 0): covers the entire ear + generous buffer above it.
     *  - Above bottom camera notch (right side in rot 0): hugs the physical glass lip right above the cameras.
     *  - Seamless bridge across the center seam so swiping up from bottom-left, center, OR bottom-right works effortlessly.
     *  - Flat bottom edge (rot 90/180/270): full width along the bottom 40dp strip.
     */
    private boolean isInBottomGestureZone(float x, float y) {
        if (x < -dp(8) || x > mDispW + dp(8) || y > mDispH + dp(12)) {
            return false;
        }
        if (mHasBottomCutout && mBottomCutoutRect.width() > 0 && mBottomCutoutRect.top > dp(40)) {
            int seamPad = dp(18);
            boolean overCutoutX = (x >= mBottomCutoutRect.left - seamPad)
                    && (x <= mBottomCutoutRect.right + seamPad);
            if (overCutoutX) {
                // Physical bottom glass ends at mBottomCutoutRect.top (~908px) -> grab strip [top - 32dp .. dispH]
                int topAboveCutout = Math.max(0, mBottomCutoutRect.top - dp(32));
                return y >= topAboveCutout;
            }
            // Unobstructed bottom ear (e.g. left half 0..528): grab entire ear + 12dp above cutout line
            int earTop = Math.min(mDispH - dp(56), mBottomCutoutRect.top - dp(12));
            return y >= Math.max(0, earTop);
        }
        return y >= Math.max(0, mDispH - dp(40));
    }

    private void registerLauncherHandshake() {
        if (mLauncherHandshakeRegistered) return;
        mLauncherHandshakeRegistered = true;
        try {
            IntentFilter filter = new IntentFilter(CoverLauncherHook.ACTION_LAUNCHER_GESTURES_READY);
            BroadcastReceiver rx = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null) return;
                    int ver = intent.getIntExtra("version", 0);
                    int pid = intent.getIntExtra("pid", -1);
                    if (ver >= CoverLauncherHook.PROTOCOL_VERSION) {
                        if (!mNativeLauncherGesturesReady) {
                            mNativeLauncherGesturesReady = true;
                            cancelActiveGesture();
                            XposedBridge.log(TAG + "Stock inner-screen gesture engine confirmed live on D1 "
                                    + "(TouchWizHome pid=" + pid + ", proto=" + ver + ") — yielding cover-home-nav");
                        }
                        notifyLauncherPanelState(mHiddenByQuickPanel);
                    }
                }
            };
            // API 33+ requires RECEIVER_EXPORTED (2) for cross-process broadcasts
            XposedHelpers.callMethod(mCoverCtx, "registerReceiver", rx, filter, Integer.valueOf(2));
        } catch (Throwable t) {
            XposedBridge.log(TAG + "registerLauncherHandshake error: " + t);
        }
        pingLauncherHook();
        mHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!mNativeLauncherGesturesReady) {
                    pingLauncherHook();
                }
            }
        }, 1800L);
    }

    private void pingLauncherHook() {
        try {
            Intent ping = new Intent(CoverLauncherHook.ACTION_PING_LAUNCHER_HOOK);
            ping.setPackage("com.sec.android.app.launcher");
            mCoverCtx.sendBroadcast(ping);
        } catch (Throwable ignored) {
        }
    }

    private void notifyLauncherPanelState(boolean expanded) {
        try {
            Intent st = new Intent(CoverLauncherHook.ACTION_COVER_PANEL_STATE);
            st.setPackage("com.sec.android.app.launcher");
            st.putExtra("expanded", expanded);
            mCoverCtx.sendBroadcast(st);
        } catch (Throwable ignored) {
        }
    }

    private boolean handleSpyMotionEvent(MotionEvent event) {
        int action = event.getActionMasked();

        if (action == MotionEvent.ACTION_DOWN) {
            cancelActiveGesture();
            mTouchSeq++;
            // Cheapest test first: most touches are nowhere near the edge and cost nothing more.
            if (!isInBottomGestureZone(event.getX(0), event.getY(0))) return false;
            mLockedUnlockPending = false;
            boolean notifOpen = CoverNotificationShade.isOpen();
            if (notifOpen) {
                // Allow closing Notification Shade from the bottom edge even on lockscreen
                if (mDm != null) {
                    try {
                        Display d = mDm.getDisplay(COVER_DISPLAY_ID);
                        if (d != null && d.getState() != Display.STATE_ON) return false;
                    } catch (Throwable ignored) {
                    }
                }
            } else {
                if (!isCoverDisplayInteractive()) {
                    // Swipe-up-to-unlock is DISABLED (CoverBouncerUnlock.ENABLED=false): its
                    // requestBouncerWithIntent call left the cover in a state where the native
                    // overview (swipe-up-and-hold Recents) would not resume afterward. With it off,
                    // the bottom-edge gesture bar behaves exactly as before the feature. On a locked
                    // cover we simply ignore the gesture, as the pre-feature build did.
                    if (!CoverBouncerUnlock.ENABLED || !isCoverLockedScreenOn()) return false;
                    mLockedUnlockPending = true;
                }
            }
            if (CoverSpotlight.isOpen()) return false;

            float x = event.getX(0);
            float y = event.getY(0);
            mGestureState = STATE_PENDING;
            mActivePointerId = event.getPointerId(0);
            mDownX = x;
            mDownY = y;
            mHoldAnchorX = x;
            mHoldAnchorY = y;
            mInHoldZone = false;
            mRecentsTriggered = false;
            mUsingLiveEngine = false;
            mClosingNotifShade = notifOpen;

            if (mVt != null) mVt.recycle();
            mVt = VelocityTracker.obtain();
            mVt.addMovement(event);
            return false; // Never consume ACTION_DOWN — let taps pass straight to the app!
        }

        if (mGestureState == STATE_IDLE) {
            return false;
        }

        // Locked-screen unlock swipe runs its own minimal path and never touches the nav logic below.
        if (mLockedUnlockPending) {
            return handleLockedUnlockMotion(event, action);
        }

        // Multi-touch cancels single-finger nav gesture cleanly
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if (mGestureState == STATE_PENDING) {
                cancelActiveGesture();
            }
            return false;
        }

        int ptrIdx = event.findPointerIndex(mActivePointerId);
        if (ptrIdx < 0) ptrIdx = 0;
        float curX = event.getX(ptrIdx);
        float curY = event.getY(ptrIdx);
        float dx = curX - mDownX;
        float dy = mDownY - curY; // positive when swiping UP

        if (action == MotionEvent.ACTION_MOVE) {
            if (mVt != null) mVt.addMovement(event);

            if (mGestureState == STATE_PENDING) {
                // Below this a finger is just tapping. The old 3.5dp stole taps from bottom buttons,
                // and typing needs even more room because the keyboard's last row sits on this edge.
                float slop = dp(CoverImeHideButton.isImeVisible() ? 14f : 7f);
                float dist = (float) Math.hypot(dx, dy);
                if (dist < slop) {
                    return false;
                }
                // Downward motion -> definitely not a bottom-edge nav gesture
                if (dy < -dp(6) && Math.abs(dy) > Math.abs(dx)) {
                    cancelActiveGesture();
                    return false;
                }
                // Classify direction: generous upward cone (handles natural one-handed curved thumb flicks!)
                if (dy >= Math.abs(dx) * 0.6f) {
                    if (mClosingNotifShade) {
                        // Home swipe-up while Notification Shade is open -> close Notification Shade immediately!
                        pilferPointersSafe();
                        performTick();
                        CoverNotificationShade.closeFromExternal();
                        mGestureState = STATE_IDLE;
                        mClosingNotifShade = false;
                        mActivePointerId = MotionEvent.INVALID_POINTER_ID;
                        return true;
                    }
                    mGestureState = STATE_SWIPE_UP;
                    pilferPointersSafe();
                    mUsingLiveEngine = CoverGestureEngine.continueSession();
                    // While a session runs, home is already resumed underneath, so ask the engine first.
                    boolean onHomeOrRecents = mUsingLiveEngine || CoverTaskState.isHomeTop() || CoverTaskState.isRecentsTop();
                    if (!onHomeOrRecents && CoverGestureEngine.isAvailable()) {
                        mUsingLiveEngine = CoverGestureEngine.beginLiveSwipeHome(
                                mBaseCtx, mClassLoader, new Runnable() {
                                    @Override
                                    public void run() {
                                        triggerHome();
                                    }
                                });
                    }
                } else if (Math.abs(dx) >= dp(8) && Math.abs(dx) > Math.abs(dy) * 1.35f) {
                    mGestureState = STATE_SWIPE_HORIZ;
                    pilferPointersSafe();
                } else if (dist >= dp(22)) {
                    cancelActiveGesture();
                    return false;
                } else {
                    return false;
                }
            }

            if (mGestureState == STATE_SWIPE_UP) {
                if (!mRecentsTriggered && mUsingLiveEngine) {
                    CoverGestureEngine.updateDrag(dx, dy);
                }

                // Refined MotionPauseDetector: only triggers Recents when user genuinely pauses
                // after lifting clearly off the bottom edge (never steals Home swipes!).
                if (!mRecentsTriggered) {
                    if (dy >= dp(44)) {
                        float vyAbs = 0f;
                        float vxAbs = 0f;
                        if (mVt != null) {
                            mVt.computeCurrentVelocity(1000);
                            vyAbs = Math.abs(mVt.getYVelocity());
                            vxAbs = Math.abs(mVt.getXVelocity());
                        }
                        if (!mInHoldZone) {
                            mInHoldZone = true;
                            mHoldAnchorX = curX;
                            mHoldAnchorY = curY;
                            mHandler.removeCallbacks(mHoldRunnable);
                            mHandler.postDelayed(mHoldRunnable, HOLD_DELAY_MS);
                        } else if (vyAbs > dp(180) || vxAbs > dp(220)
                                || Math.hypot(curX - mHoldAnchorX, curY - mHoldAnchorY) > dp(14)) {
                            // Still moving -> keep finger-following alive and reset pause timer
                            mHoldAnchorX = curX;
                            mHoldAnchorY = curY;
                            mHandler.removeCallbacks(mHoldRunnable);
                            mHandler.postDelayed(mHoldRunnable, HOLD_DELAY_MS);
                        }
                    } else if (mInHoldZone && dy < dp(24)) {
                        // User dragged back down -> cancel hold
                        mInHoldZone = false;
                        mHandler.removeCallbacks(mHoldRunnable);
                    }
                }
                return true;
            }

            if (mGestureState == STATE_SWIPE_HORIZ) {
                return true;
            }
            return false;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            mHandler.removeCallbacks(mHoldRunnable);
            float vx = 0f;
            float vy = 0f;
            if (mVt != null) {
                mVt.addMovement(event);
                mVt.computeCurrentVelocity(1000);
                vx = mVt.getXVelocity();
                vy = mVt.getYVelocity(); // negative when flinging UP
                mVt.recycle();
                mVt = null;
            }

            int finishedState = mGestureState;
            boolean wasRecents = mRecentsTriggered;
            boolean wasLiveEngine = mUsingLiveEngine;
            boolean wasClosingNotif = mClosingNotifShade;
            mGestureState = STATE_IDLE;
            mActivePointerId = MotionEvent.INVALID_POINTER_ID;
            mInHoldZone = false;
            mRecentsTriggered = false;
            mUsingLiveEngine = false;
            mClosingNotifShade = false;

            if (action == MotionEvent.ACTION_UP) {
                boolean fastFlickHome = (finishedState == STATE_PENDING)
                        && dy >= dp(10) && dy >= Math.abs(dx) * 0.45f;
                if (wasClosingNotif) {
                    if (fastFlickHome || dy >= dp(10) || vy < -dp(180)) {
                        pilferPointersSafe();
                        performTick();
                        CoverNotificationShade.closeFromExternal();
                    }
                    return true;
                }
                if ((finishedState == STATE_SWIPE_UP || fastFlickHome) && !wasRecents) {
                    // A real flick, or a real drag that was not being pulled back down.
                    boolean flick = vy < -dp(260) && dy >= dp(10);
                    boolean dragged = dy >= dp(48) && vy < dp(200);
                    if (flick || dragged) {
                        if (fastFlickHome) {
                            pilferPointersSafe();
                        }
                        performTick();
                        if (fastFlickHome && !wasLiveEngine) {
                            wasLiveEngine = CoverGestureEngine.continueSession();
                            boolean onHomeOrRecents = wasLiveEngine
                                    || CoverTaskState.isHomeTop() || CoverTaskState.isRecentsTop();
                            if (!onHomeOrRecents && CoverGestureEngine.isAvailable()) {
                                wasLiveEngine = CoverGestureEngine.beginLiveSwipeHome(
                                        mBaseCtx, mClassLoader, new Runnable() {
                                            @Override
                                            public void run() {
                                                triggerHome();
                                            }
                                        });
                                if (wasLiveEngine) {
                                    CoverGestureEngine.updateDrag(dx, dy);
                                }
                            }
                        }
                        if (wasLiveEngine) {
                            clearSwitchSession();
                            CoverLauncherEngine.notifyHomeGestureTriggered();
                            CoverGestureEngine.commitGoHome(vx, vy);
                        } else {
                            triggerHome();
                        }
                    } else {
                        if (wasLiveEngine) CoverGestureEngine.cancelToApp();
                    }
                } else if (finishedState == STATE_SWIPE_HORIZ) {
                    if (dx >= dp(42) || vx > dp(380)) {
                        performTick();
                        switchRecentAppOnCover(+1); // Swipe right -> previous app (stock Android)
                    } else if (dx <= -dp(42) || vx < -dp(380)) {
                        performTick();
                        switchRecentAppOnCover(-1); // Swipe left -> next app (stock Android)
                    }
                }
            } else if (finishedState == STATE_SWIPE_UP && !wasRecents) {
                if (wasLiveEngine) CoverGestureEngine.cancelToApp();
            }

            return finishedState == STATE_SWIPE_UP || finishedState == STATE_SWIPE_HORIZ;
        }

        return false;
    }

    private void pilferPointersSafe() {
        CoverGestureRouter.pilfer();
    }

    private void clearSwitchSession() {
        synchronized (mSwitchSessionTaskIds) {
            mSwitchSessionTaskIds.clear();
            mSwitchSessionIndex = 0;
        }
    }

    private void cancelActiveGesture() {
        mHandler.removeCallbacks(mHoldRunnable);
        if (mVt != null) {
            mVt.recycle();
            mVt = null;
        }
        mGestureState = STATE_IDLE;
        mActivePointerId = MotionEvent.INVALID_POINTER_ID;
        mInHoldZone = false;
        mRecentsTriggered = false;
        mClosingNotifShade = false;
        mLockedUnlockPending = false;
        if (mUsingLiveEngine) {
            CoverGestureEngine.cancelToApp();
            mUsingLiveEngine = false;
        }
    }

    /**
     * Minimal locked-screen gesture: a clear bottom-edge swipe-up raises the cover unlock bouncer.
     * Runs only while {@link #mLockedUnlockPending} is set (cover locked + display on, no notif shade).
     * It never bypasses authentication — it asks the system to start the (locked) cover Home, which
     * makes the keyguard present its PIN/pattern bouncer; Home resumes after the user authenticates.
     */
    private boolean handleLockedUnlockMotion(MotionEvent event, int action) {
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            cancelActiveGesture();
            return false;
        }
        int idx = event.findPointerIndex(mActivePointerId);
        if (idx < 0) idx = 0;
        if (action == MotionEvent.ACTION_MOVE) {
            if (mGestureState == STATE_PENDING) {
                float dy = event.getY(idx) - mDownY;
                float dx = event.getX(idx) - mDownX;
                if (Math.abs(dx) > dp(26) && Math.abs(dx) > Math.abs(dy)) {
                    // Clearly horizontal — not an unlock swipe; release it to the system.
                    cancelActiveGesture();
                    return false;
                }
                if (dy < -dp(24) && Math.abs(dy) > Math.abs(dx) * 1.3f) {
                    mGestureState = STATE_SWIPE_UP;
                    pilferPointersSafe();
                    performTick();
                    triggerUnlock();
                    return true;
                }
            }
            return mGestureState == STATE_SWIPE_UP;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            boolean consumed = mGestureState == STATE_SWIPE_UP;
            cancelActiveGesture();
            return consumed;
        }
        return false;
    }

    /**
     * Raise the cover unlock bouncer. Primary path asks Samsung's own cover bouncer controller
     * (SubLauncherBouncer on Display 1) to present the PIN/pattern pad and open cover Home after
     * authentication; the keyguard enforces auth. Until that controller is captured we fall back
     * to launching cover Home, which at least works when the cover is already unlockable.
     */
    private void triggerUnlock() {
        XposedBridge.log(TAG + "Gesture -> Unlock bouncer (Display 1)");
        if (CoverBouncerUnlock.requestCoverHomeUnlock(mCoverCtx)) return;
        // Controller not captured yet (the cover PIN pad has not been shown since boot). Do NOT
        // launchCoverHomeIntent() here: that raises the generic Display-0 keyguard bouncer, which is
        // dark while folded AND latches isKeyguardShowing=true, which then blocks native recents /
        // home on the cover. A no-op is correct - the controller is captured on the first normal
        // cover unlock and every swipe after that works.
        XposedBridge.log(TAG + "cover bouncer controller not ready yet - no-op (avoid Display-0 bouncer)");
    }

    private int dp(float v) {
        return Math.round(v * mDensity);
    }

    private void triggerHome() {
        // Reset quick-switch carousel when returning Home
        clearSwitchSession();
        XposedBridge.log(TAG + "Gesture -> Home (Display 1)");

        // Synchronize CoverLauncherEngine for a silky VSync-locked 60fps Home arrival animation
        CoverLauncherEngine.notifyHomeGestureTriggered();

        // If Recents (ACTIVITY_TYPE_RECENTS = 3) is currently on top, launch Cover Home directly
        // alongside KEYCODE_HOME so dismissing Recents is instant!
        boolean recentsTop = CoverTaskState.isRecentsTop();
        boolean sent = injectKeyOnDisplay(KeyEvent.KEYCODE_HOME, COVER_DISPLAY_ID);
        if (!sent || recentsTop) {
            launchCoverHomeIntent();
            if (!sent) return;
        }
        // Safety net for freeform/focus edge cases. The old check ran after 70ms, before a normal
        // transition finishes, so it often launched Home a second time and restarted the animation.
        final int seq = mTouchSeq;
        mHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (seq != mTouchSeq) return;
                CoverTaskState.checkHomeTop(new CoverTaskState.HomeCheck() {
                    @Override
                    public void onResult(boolean homeTop) {
                        if (!homeTop && seq == mTouchSeq) launchCoverHomeIntent();
                    }
                });
            }
        }, 600L);
    }

    private void launchCoverHomeIntent() {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory("android.intent.category.SECONDARY_HOME");
            home.setClassName("com.android.systemui", "com.android.systemui.subscreen.SubHomeActivity");
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            ActivityOptions opts = ActivityOptions.makeBasic();
            XposedHelpers.callMethod(opts, "setLaunchDisplayId", COVER_DISPLAY_ID);
            mCoverCtx.startActivity(home, opts.toBundle());
        } catch (Throwable t) {
            XposedBridge.log(TAG + "launchCoverHomeIntent failed: " + t);
        }
    }

    private void triggerRecents() {
        clearSwitchSession();
        XposedBridge.log(TAG + "Gesture -> Native One UI Recents (Display 1)");

        // 1. Primary path: invoke One UI's native ILauncherProxy.onOverviewToggle() directly.
        //    TouchInteractionService -> OverviewEventHandler -> GestureInputHandler(displayId=1)
        //    reloads live recent tasks/thumbnails and opens native One UI Recents on Display 1.
        //    Calling ILauncherProxy directly avoids any Display 0 keyguard bounce while unlocked.
        if (triggerNativeOverviewToggleViaProxy()) {
            moveRecentsToCover();
            return;
        }

        // 2. Fallback: SystemUI Recents.toggleRecentApps()
        Object recents = sRecentsInstance;
        if (recents != null) {
            try {
                XposedHelpers.callMethod(recents, "toggleRecentApps");
                moveRecentsToCover();
                return;
            } catch (Throwable t) {
                XposedBridge.log(TAG + "Recents.toggleRecentApps() failed: " + t);
            }
        }

        // 3. Last-resort fallback: launch RecentsActivity directly on Display 1
        try {
            Intent recentsIntent = new Intent(Intent.ACTION_MAIN);
            recentsIntent.addCategory(Intent.CATEGORY_DEFAULT);
            recentsIntent.setClassName("com.sec.android.app.launcher", "com.android.quickstep.RecentsActivity");
            recentsIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ActivityOptions opts = ActivityOptions.makeBasic();
            XposedHelpers.callMethod(opts, "setLaunchDisplayId", COVER_DISPLAY_ID);
            mCoverCtx.startActivity(recentsIntent, opts.toBundle());
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Fallback RecentsActivity start failed: " + t);
        }
    }

    /**
     * Native One UI overview/Recents launches RecentsActivity via a dedicated recents transition
     * that bypasses LaunchParamsUtil.getPreferredLaunchTaskDisplayArea, so the task gets created on
     * the main display (display 0 - DEAD on this device) and, being single-instance, is reused
     * there forever: invisible. Reparent the recents root task to the cover (display 1) right after
     * the toggle. Idempotent and retried a few times because the overview launch is async/animated;
     * once moved, the single-instance task stays on display 1 for subsequent toggles. See memory
     * "zflip-inner-screen-dead".
     */
    private void moveRecentsToCover() {
        final long[] delays = {120L, 350L, 700L};
        for (long delay : delays) {
            mHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        Object atmSvc = XposedHelpers.callStaticMethod(
                                Class.forName("android.app.ActivityTaskManager"), "getService");
                        if (atmSvc == null) return;
                        java.util.List<?> infos =
                                (java.util.List<?>) XposedHelpers.callMethod(atmSvc, "getAllRootTaskInfos");
                        if (infos == null) return;
                        for (Object info : infos) {
                            if (info == null) continue;
                            android.content.ComponentName top =
                                    (android.content.ComponentName) XposedHelpers.getObjectField(info, "topActivity");
                            if (top == null
                                    || !"com.android.quickstep.RecentsActivity".equals(top.getClassName())) {
                                continue;
                            }
                            int displayId = XposedHelpers.getIntField(info, "displayId");
                            int taskId = XposedHelpers.getIntField(info, "taskId");
                            if (displayId != COVER_DISPLAY_ID) {
                                XposedHelpers.callMethod(atmSvc, "moveRootTaskToDisplay",
                                        taskId, COVER_DISPLAY_ID);
                                XposedBridge.log(TAG + "Moved RecentsActivity task " + taskId
                                        + " from display " + displayId + " -> " + COVER_DISPLAY_ID);
                            }
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "moveRecentsToCover failed: " + t);
                    }
                }
            }, delay);
        }
    }

    private boolean triggerNativeOverviewToggleViaProxy() {
        try {
            Object proxySvc = sLauncherProxyService;
            if (proxySvc == null && sRecentsInstance != null) {
                try {
                    Object impl = XposedHelpers.getObjectField(sRecentsInstance, "mImpl");
                    if (impl != null) {
                        proxySvc = XposedHelpers.getObjectField(impl, "mLauncherProxyService");
                    }
                } catch (Throwable ignored) {
                }
            }
            if (proxySvc == null) {
                XposedBridge.log(TAG + "LauncherProxyService not captured yet");
                return false;
            }
            Object launcherProxy = XposedHelpers.getObjectField(proxySvc, "mLauncherProxy");
            if (launcherProxy == null) {
                XposedBridge.log(TAG + "mLauncherProxy is null (retrying bind)");
                try {
                    XposedHelpers.callMethod(proxySvc, "startConnectionToCurrentUser");
                } catch (Throwable ignored) {
                }
                return false;
            }
            XposedHelpers.callMethod(launcherProxy, "onOverviewToggle");
            // Also notify LauncherProxyListeners just like OverviewProxyRecentsImpl does
            try {
                Object callbacks = XposedHelpers.getObjectField(proxySvc, "mConnectionCallbacks");
                if (callbacks instanceof List) {
                    List<?> list = (List<?>) callbacks;
                    for (int i = list.size() - 1; i >= 0; i--) {
                        Object cb = list.get(i);
                        if (cb != null) {
                            try {
                                XposedHelpers.callMethod(cb, "onToggleRecentApps");
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "triggerNativeOverviewToggleViaProxy failed: " + t);
            return false;
        }
    }

    /**
     * Quick-switch between recent standard apps running on Display 1 (matches Android gesture bar).
     * direction = +1 (swipe right -> previous app), -1 (swipe left -> next app).
     */
    private void switchRecentAppOnCover(final int direction) {
        final boolean fromHome = CoverTaskState.isHomeTop();
        CoverTaskState.background(new Runnable() {
            @Override
            public void run() {
                synchronized (mSwitchSessionTaskIds) {
                    switchRecentAppInBackground(direction, fromHome);
                }
            }
        });
    }

    private void switchRecentAppInBackground(int direction, boolean fromHome) {
        try {
            long now = SystemClock.uptimeMillis();
            boolean sessionFresh = !mSwitchSessionTaskIds.isEmpty()
                    && (now - mSwitchSessionTimeMs) <= QUICK_SWITCH_SESSION_MS;

            if (!sessionFresh) {
                mSwitchSessionTaskIds.clear();
                mSwitchSessionIndex = 0;

                Class<?> atmClass = XposedHelpers.findClass("android.app.ActivityTaskManager", mClassLoader);
                Object atm = XposedHelpers.callStaticMethod(atmClass, "getInstance");
                List<?> tasks = (List<?>) XposedHelpers.callMethod(atm, "getTasks", 25);
                if (tasks != null) {
                    for (Object task : tasks) {
                        if (task == null) continue;
                        int displayId = XposedHelpers.getIntField(task, "displayId");
                        if (displayId != COVER_DISPLAY_ID) continue;
                        int actType = (Integer) XposedHelpers.callMethod(task, "getActivityType");
                        if (actType != 1) continue; // ACTIVITY_TYPE_STANDARD only
                        int taskId = XposedHelpers.getIntField(task, "taskId");
                        if (taskId > 0 && !mSwitchSessionTaskIds.contains(taskId)) {
                            mSwitchSessionTaskIds.add(taskId);
                        }
                    }
                }
            }

            if (mSwitchSessionTaskIds.isEmpty()) return;

            int targetIdx;
            if (!sessionFresh && fromHome) {
                // On Cover Home: swipe right jumps straight into the most recent app (index 0)
                targetIdx = (direction > 0) ? 0 : -1;
            } else {
                targetIdx = mSwitchSessionIndex + direction;
            }

            if (targetIdx < 0 || targetIdx >= mSwitchSessionTaskIds.size()) {
                return;
            }

            int targetTaskId = mSwitchSessionTaskIds.get(targetIdx);
            mSwitchSessionIndex = targetIdx;
            mSwitchSessionTimeMs = now;
            XposedBridge.log(TAG + "Gesture -> QuickSwitch dir=" + direction + " taskId=" + targetTaskId);

            if (mAm != null) {
                mAm.moveTaskToFront(targetTaskId, 0);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "switchRecentAppOnCover error: " + t);
        }
    }

    private boolean injectKeyOnDisplay(int keyCode, int displayId) {
        try {
            Class<?> imgClass = XposedHelpers.findClass("android.hardware.input.InputManagerGlobal", mClassLoader);
            Object img = XposedHelpers.callStaticMethod(imgClass, "getInstance");
            if (img == null) return false;
            long now = SystemClock.uptimeMillis();
            int flags = KeyEvent.FLAG_FROM_SYSTEM | KeyEvent.FLAG_VIRTUAL_HARD_KEY;
            KeyEvent down = new KeyEvent(
                    now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, InputDevice.SOURCE_KEYBOARD);
            KeyEvent up = new KeyEvent(
                    now, now, KeyEvent.ACTION_UP, keyCode, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, InputDevice.SOURCE_KEYBOARD);
            XposedHelpers.callMethod(down, "setDisplayId", displayId);
            XposedHelpers.callMethod(up, "setDisplayId", displayId);
            boolean r1 = (Boolean) XposedHelpers.callMethod(img, "injectInputEvent", down, 0);
            boolean r2 = (Boolean) XposedHelpers.callMethod(img, "injectInputEvent", up, 0);
            return r1 && r2;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "injectKeyOnDisplay(" + keyCode + ") error: " + t);
            return false;
        }
    }

    private void performTick() {
        View v = mHapticView;
        if (v == null) return;
        if (mHapticIndex == Integer.MIN_VALUE) {
            mHapticIndex = HapticFeedbackConstants.CLOCK_TICK;
            try {
                Object idx = XposedHelpers.callStaticMethod(
                        HapticFeedbackConstants.class, "semGetVibrationIndex", 1);
                if (idx instanceof Integer) mHapticIndex = (Integer) idx;
            } catch (Throwable ignored) {
            }
        }
        v.performHapticFeedback(mHapticIndex);
    }
}
