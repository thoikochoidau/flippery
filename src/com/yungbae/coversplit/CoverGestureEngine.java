package com.yungbae.coversplit;

import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Choreographer;
import android.view.SurfaceControl;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Live swipe-up-to-home for the cover screen.
 *
 * Uses WM Shell's own recents transition in-process, so the real app surface follows the finger over
 * the real cover home. Everything below runs on the SystemUI thread, one transaction per frame.
 */
public final class CoverGestureEngine {
    private static final String TAG = "CoverSplit:Gesture: ";
    private static final int COVER_DISPLAY_ID = 1;
    private static final int ACTIVITY_TYPE_HOME = 2;
    private static final int ACTIVITY_TYPE_RECENTS = 3;

    private static final int STATE_IDLE = 0;
    private static final int STATE_STARTING = 1;
    private static final int STATE_DRAGGING = 2;
    private static final int STATE_ANIM_HOME = 3;
    private static final int STATE_ANIM_CANCEL = 4;

    private static final int PENDING_NONE = 0;
    private static final int PENDING_GO_HOME = 1;
    private static final int PENDING_CANCEL = 2;
    private static final int PENDING_ABORT_RECENTS = 3;

    // Physical bottom-left cutout ear center (30% from left)
    private static final float HOME_TARGET_X_RATIO = 0.30f;
    private static final float HOME_END_SCALE = 0.22f;
    private static final float BASE_CORNER_RADIUS_PX = 24f;
    private static final float DRAG_CORNER_RADIUS_PX = 68f;
    private static final float END_CORNER_RADIUS_PX = 76f;

    // Timings long enough to be seen at the cover panel's fixed 60Hz (12-16 frames).
    private static final long HOME_ANIM_MIN_MS = 200L;
    private static final long HOME_ANIM_MAX_MS = 260L;
    private static final long CANCEL_ANIM_MS = 200L;
    private static final long RECENTS_SETTLE_MS = 100L;
    /** The card eases from full screen to the finger instead of jumping when the system is ready. */
    private static final long CATCH_UP_MS = 90L;
    private static final long START_FALLBACK_TIMEOUT_MS = 450L;
    private static final long SESSION_WATCHDOG_MS = 2800L;

    // Starts at roughly the finger's speed and settles gently. The old curve covered more than half
    // the distance in its first frame, which looked like a teleport.
    private static final Interpolator SNAP_OUT_CURVE = new PathInterpolator(0.25f, 0.60f, 0.30f, 1.0f);
    private static final Interpolator SPRING_BACK_CURVE = new PathInterpolator(0.20f, 0.70f, 0.30f, 1.0f);

    private static final Handler sMain = Handler.createAsync(Looper.getMainLooper());

    /** Sentinel IBinder placed inside a real IRecentsAnimationRunner$Stub$Proxy instance. */
    private static final class CoverRunnerBinder extends Binder {
        final int gen;
        CoverRunnerBinder(int gen) {
            this.gen = gen;
        }
    }

    private static volatile boolean sRunnerHooksInstalled = false;
    private static volatile Class<?> sRunnerProxyClass;
    private static volatile Constructor<?> sRunnerProxyCtor;
    private static volatile Object sRecentsTransitionHandler;
    private static volatile PendingIntent sSubHomePendingIntent;
    private static volatile Object sAppThread;
    private static volatile boolean sLoggedFirstLiveTransition = false;

    // Active gesture session (UI thread only)
    private static int sState = STATE_IDLE;
    private static int sSessionGen = 0;
    private static int sPendingEnd = PENDING_NONE;
    private static Object sController;
    private static final List<SurfaceControl> sAppLeashes = new ArrayList<>();
    private static final List<SurfaceControl> sHomeLeashes = new ArrayList<>();
    private static SurfaceControl.Transaction sUiTx;
    private static Method sSetCornerRadius;
    private static boolean sCornerRadiusLookedUp;
    private static Runnable sFallbackHomeRunnable;
    private static Runnable sAfterCancel;
    /** Session whose Home was already sent another way; its late start must not bring the app back. */
    private static int sHomeFallbackGen = -1;

    // Display 1 cutout-safe geometry
    private static int sDispW = 1040;
    private static int sDispH = 1000;
    private static int sSafeL = 0;
    private static int sSafeT = 0;
    private static int sSafeR = 1040;
    private static int sSafeB = 908;
    private static final Rect sCropRect = new Rect();
    private static long sCatchUpStartNs = 0L;
    private static float sCatchUp = 1f;
    private static long sWatchdogFedMs = 0L;
    // Pose the card eases away from: full screen normally, or wherever a second swipe caught it.
    private static float sFromScale = 1f, sFromTx = 0f, sFromTy = 0f, sFromRadius = 0f, sFromProgress = 0f;

    // Live drag & animation state (UI thread only)
    private static float sLastDx = 0f;
    private static float sLastDy = 0f;
    private static float sReleaseVx = 0f;
    private static float sReleaseVy = 0f;

    private static float sCurScale = 1f;
    private static float sCurTx = 0f;
    private static float sCurTy = 0f;
    private static float sCurRadius = 0f;
    private static float sCurProgress = 0f;

    // Choreographer finish animation state
    private static long sAnimStartNs = 0L;
    private static long sAnimDurationMs = 150L;
    private static float sAnimFromScale = 1f;
    private static float sAnimFromTx = 0f;
    private static float sAnimFromTy = 0f;
    private static float sAnimFromRadius = BASE_CORNER_RADIUS_PX;
    private static float sAnimFromProgress = 0f;
    private static float sAnimEndTx = 0f;
    private static float sAnimEndTy = 0f;
    private static float sAnimKickVx = 0f;
    private static float sAnimKickVy = 0f;

    private static final Runnable sStartFallbackTimeout = new Runnable() {
        @Override
        public void run() {
            if (sState == STATE_STARTING && sPendingEnd == PENDING_GO_HOME) {
                XposedBridge.log(TAG + "startRecentsTransition timed out on fast flick -> fallback Home");
                Runnable fb = sFallbackHomeRunnable;
                sHomeFallbackGen = sSessionGen;
                resetSessionState(false);
                if (fb != null) fb.run();
            }
        }
    };

    private static final Runnable sWatchdogRunnable = new Runnable() {
        @Override
        public void run() {
            if (sState != STATE_IDLE) {
                XposedBridge.log(TAG + "Watchdog cleaning up stale transition (state=" + sState + ")");
                Object ctrl = sController;
                boolean toHome = (sState == STATE_ANIM_HOME || sPendingEnd == PENDING_GO_HOME);
                resetSessionState(false);
                if (ctrl != null) {
                    finishControllerAsync(ctrl, toHome);
                }
            }
        }
    };

    private static final Choreographer.FrameCallback sAnimFrameCb = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (sState != STATE_ANIM_HOME && sState != STATE_ANIM_CANCEL) {
                return;
            }
            if (sAnimStartNs == 0L) {
                sAnimStartNs = frameTimeNanos;
            }
            float elapsedMs = (frameTimeNanos - sAnimStartNs) / 1_000_000f;
            float raw = sAnimDurationMs > 0L ? (elapsedMs / sAnimDurationMs) : 1f;

            if (sState == STATE_ANIM_HOME) {
                if (raw >= 1f) {
                    applyFrame(HOME_END_SCALE, sAnimEndTx, sAnimEndTy, END_CORNER_RADIUS_PX, 0f, 1f);
                    Object ctrl = sController;
                    Runnable after = sAfterCancel;
                    resetSessionState(false);
                    if (ctrl != null) {
                        finishControllerAsync(ctrl, true);
                    }
                    if (after != null) after.run();
                    return;
                }
                float t = SNAP_OUT_CURVE.getInterpolation(Math.max(0f, raw));
                float scale = sAnimFromScale + (HOME_END_SCALE - sAnimFromScale) * t;
                // Smooth ballistic release-velocity arc that dies out cleanly before landing at 30% left
                float tSec = elapsedMs * 0.001f;
                float kickDecay = (1f - t) * (1f - t) * (float) Math.exp(-10f * tSec);
                float tx = sAnimFromTx + (sAnimEndTx - sAnimFromTx) * t + sAnimKickVx * tSec * kickDecay;
                float ty = sAnimFromTy + (sAnimEndTy - sAnimFromTy) * t + sAnimKickVy * tSec * kickDecay;
                float rad = sAnimFromRadius + (END_CORNER_RADIUS_PX - sAnimFromRadius) * t;
                // Stay solid for first 52% so the 30%-left slide reads clearly, then fade cleanly to 0
                float alpha;
                if (raw <= 0.52f) {
                    alpha = 1f;
                } else {
                    float aT = (raw - 0.52f) / 0.48f;
                    alpha = Math.max(0f, 1f - aT * aT);
                }
                float homeReveal = Math.min(1f, sAnimFromProgress + (1f - sAnimFromProgress) * t);
                applyFrame(scale, tx, ty, rad, alpha, homeReveal);
                Choreographer.getInstance().postFrameCallback(this);
            } else if (sState == STATE_ANIM_CANCEL) {
                if (raw >= 1f) {
                    applyFrame(1f, 0f, 0f, 0f, 1f, 0f);
                    restoreHomeLeashes();
                    Object ctrl = sController;
                    Runnable after = sAfterCancel;
                    resetSessionState(false);
                    if (ctrl != null) {
                        finishControllerAsync(ctrl, false);
                    }
                    if (after != null) after.run();
                    return;
                }
                float t = SPRING_BACK_CURVE.getInterpolation(Math.max(0f, raw));
                float k = 1f - t;
                float scale = 1f + (sAnimFromScale - 1f) * k;
                float tx = sAnimFromTx * k;
                float ty = sAnimFromTy * k;
                float rad = sAnimFromRadius * k;
                float homeReveal = sAnimFromProgress * k;
                applyFrame(scale, tx, ty, rad, 1f, homeReveal);
                Choreographer.getInstance().postFrameCallback(this);
            }
        }
    };

    /** Runs only for the first few frames after the system hands over the live app surface. */
    private static final Choreographer.FrameCallback sCatchUpCb = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (sState != STATE_DRAGGING || sCatchUp >= 1f) return;
            if (sCatchUpStartNs == 0L) sCatchUpStartNs = frameTimeNanos;
            float raw = (frameTimeNanos - sCatchUpStartNs) / (CATCH_UP_MS * 1_000_000f);
            float k = 1f - Math.min(1f, Math.max(0f, raw));
            sCatchUp = 1f - k * k;
            renderDrag();
            if (raw < 1f) {
                Choreographer.getInstance().postFrameCallback(this);
            } else {
                sCatchUp = 1f;
            }
        }
    };

    private CoverGestureEngine() {
    }

    public static void installHooks(final ClassLoader cl) {
        if (sRunnerHooksInstalled || cl == null) return;
        try {
            Class<?> proxyCls = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.recents.IRecentsAnimationRunner$Stub$Proxy", cl);
            if (proxyCls == null) {
                XposedBridge.log(TAG + "IRecentsAnimationRunner$Stub$Proxy not found");
                return;
            }
            Constructor<?> ctor = proxyCls.getDeclaredConstructor(IBinder.class);
            ctor.setAccessible(true);
            sRunnerProxyClass = proxyCls;
            sRunnerProxyCtor = ctor;

            XposedBridge.hookAllMethods(proxyCls, "onAnimationStart", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object remote = XposedHelpers.getObjectField(param.thisObject, "mRemote");
                        if (!(remote instanceof CoverRunnerBinder)) return;
                        final int gen = ((CoverRunnerBinder) remote).gen;
                        final Object ctrl = (param.args != null && param.args.length >= 1) ? param.args[0] : null;
                        final Object appsObj = (param.args != null && param.args.length >= 2) ? param.args[1] : null;
                        sMain.post(new Runnable() {
                            @Override
                            public void run() {
                                onTransitionStartedUi(gen, ctrl, appsObj);
                            }
                        });
                        param.setResult(null);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "onAnimationStart hook error: " + t);
                    }
                }
            });

            XposedBridge.hookAllMethods(proxyCls, "onAnimationCanceled", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object remote = XposedHelpers.getObjectField(param.thisObject, "mRemote");
                        if (!(remote instanceof CoverRunnerBinder)) return;
                        final int gen = ((CoverRunnerBinder) remote).gen;
                        sMain.post(new Runnable() {
                            @Override
                            public void run() {
                                onTransitionCanceledUi(gen);
                            }
                        });
                        param.setResult(null);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "onAnimationCanceled hook error: " + t);
                    }
                }
            });

            sRunnerHooksInstalled = true;
            XposedBridge.log(TAG + "Hooked IRecentsAnimationRunner$Stub$Proxy for zero-IPC live Cover gestures");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "installHooks error: " + t);
        }
    }

    public static void setRecentsTransitionHandler(Object rth) {
        if (rth != null) {
            sRecentsTransitionHandler = rth;
            XposedBridge.log(TAG + "Captured RecentsTransitionHandler for native-grade Cover gestures");
        }
    }

    public static boolean isAvailable() {
        return sRecentsTransitionHandler != null && sRunnerHooksInstalled && sRunnerProxyCtor != null;
    }

    public static boolean isSessionActive() {
        return sState != STATE_IDLE;
    }

    /**
     * A new swipe while the last one is still settling. Returns true if this session handles it.
     * Starting over instead used to send Home a second time while the first swipe put the app back.
     */
    public static boolean continueSession() {
        if (sState == STATE_IDLE) return false;
        sLastDx = 0f;
        sLastDy = 0f;
        if (sState == STATE_ANIM_CANCEL && sController != null) {
            Choreographer.getInstance().removeFrameCallback(sAnimFrameCb);
            float raw = sAnimStartNs == 0L ? 0f
                    : Math.min(1f, (System.nanoTime() - sAnimStartNs) / (Math.max(1L, sAnimDurationMs) * 1_000_000f));
            float k = 1f - SPRING_BACK_CURVE.getInterpolation(Math.max(0f, raw));
            sFromScale = 1f + (sAnimFromScale - 1f) * k;
            sFromTx = sAnimFromTx * k;
            sFromTy = sAnimFromTy * k;
            sFromRadius = sAnimFromRadius * k;
            sFromProgress = sAnimFromProgress * k;
            sAfterCancel = null;
            sCatchUp = 0f;
            sCatchUpStartNs = 0L;
            sState = STATE_DRAGGING;
            Choreographer.getInstance().postFrameCallback(sCatchUpCb);
        } else if (sState == STATE_STARTING && sPendingEnd != PENDING_GO_HOME) {
            sPendingEnd = PENDING_NONE;
            sAfterCancel = null;
        }
        // Already flying home: let it finish, the finger wants the same thing.
        return true;
    }

    /**
     * Begins a live RecentsTransitionHandler transient SubHomeActivity gesture on Display 1.
     * Must be called on the UI thread when swiping UP inside a standard Cover app.
     * Returns true if the live transition was started; false if unavailable (caller falls back).
     */
    public static boolean beginLiveSwipeHome(Context baseCtx, ClassLoader cl, Runnable fallbackHome) {
        Object rth = sRecentsTransitionHandler;
        if (rth == null || baseCtx == null || cl == null) {
            return false;
        }
        try {
            // If an animation was finishing, snap-finish it immediately so back-to-back swipes work!
            if (sState != STATE_IDLE) {
                Object prevCtrl = sController;
                boolean prevToHome = (sState == STATE_ANIM_HOME || sPendingEnd == PENDING_GO_HOME);
                resetSessionState(false);
                if (prevCtrl != null) {
                    finishControllerAsync(prevCtrl, prevToHome);
                }
            }

            if (!sRunnerHooksInstalled || sRunnerProxyCtor == null) {
                return false;
            }

            PendingIntent pi = getOrCreateSubHomePendingIntent(baseCtx);
            Object appThread = getOrFindApplicationThread(baseCtx, cl);
            if (pi == null || appThread == null) {
                return false;
            }

            CoverGeometry g = CoverGeometry.current(baseCtx);
            sDispW = g.width;
            sDispH = g.height;
            sSafeL = g.left;
            sSafeT = g.top;
            sSafeR = g.width - g.right;
            sSafeB = g.height - g.bottom;

            final int gen = ++sSessionGen;
            sState = STATE_STARTING;
            sPendingEnd = PENDING_NONE;
            sController = null;
            sAppLeashes.clear();
            sHomeLeashes.clear();
            sFallbackHomeRunnable = fallbackHome;
            sAfterCancel = null;
            sCatchUp = 0f;
            sCatchUpStartNs = 0L;
            sLastDx = 0f;
            sLastDy = 0f;
            sReleaseVx = 0f;
            sReleaseVy = 0f;
            sCurScale = 1f;
            sCurTx = 0f;
            sCurTy = 0f;
            sCurRadius = BASE_CORNER_RADIUS_PX;
            sCurProgress = 0f;

            // Construct a REAL IRecentsAnimationRunner$Stub$Proxy (required by R8 devirtualization in
            // RecentsTransitionHandler.startAnimation) carrying our sentinel CoverRunnerBinder!
            Object runnerProxy = sRunnerProxyCtor.newInstance(new CoverRunnerBinder(gen));

            final Intent subHomeIntent = buildSubHomeIntent();
            final Bundle optsBundle = buildTransientCoverOptions();
            final Object rthFinal = rth;
            final PendingIntent piFinal = pi;
            final Object appThreadFinal = appThread;
            final Object runnerFinal = runnerProxy;

            Executor exec = getShellExecutor(rthFinal);
            Runnable startTask = new Runnable() {
                @Override
                public void run() {
                    try {
                        XposedHelpers.callMethod(
                                rthFinal,
                                "startRecentsTransition",
                                piFinal,
                                subHomeIntent,
                                optsBundle,
                                null,
                                appThreadFinal,
                                runnerFinal);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "startRecentsTransition failed: " + t);
                        sMain.post(new Runnable() {
                            @Override
                            public void run() {
                                onTransitionCanceledUi(gen);
                            }
                        });
                    }
                }
            };
            if (exec != null) {
                exec.execute(startTask);
            } else {
                startTask.run();
            }

            sMain.removeCallbacks(sWatchdogRunnable);
            sMain.postDelayed(sWatchdogRunnable, SESSION_WATCHDOG_MS);
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "beginLiveSwipeHome error: " + t);
            resetSessionState(false);
            return false;
        }
    }

    /**
     * Updates 1:1 finger-following transform on every VSync ACTION_MOVE (UI thread).
     */
    public static void updateDrag(float dx, float dy) {
        if (sState != STATE_STARTING && sState != STATE_DRAGGING) return;
        sLastDx = dx;
        sLastDy = dy;
        // A finger that is still moving is not a stuck session, however slow the drag is.
        long now = android.os.SystemClock.uptimeMillis();
        if (now - sWatchdogFedMs > 500L) {
            sWatchdogFedMs = now;
            sMain.removeCallbacks(sWatchdogRunnable);
            sMain.postDelayed(sWatchdogRunnable, SESSION_WATCHDOG_MS);
        }
        // While catching up, the frame callback draws; two writers in one frame would stutter.
        if (sState == STATE_DRAGGING && sCatchUp >= 1f) {
            renderDrag();
        }
    }

    private static void renderDrag() {
        computeDragTransform(sLastDx, sLastDy);
        if (sCatchUp < 1f) {
            float k = 1f - sCatchUp;
            sCurScale = sCurScale * sCatchUp + sFromScale * k;
            sCurTx = sCurTx * sCatchUp + sFromTx * k;
            sCurTy = sCurTy * sCatchUp + sFromTy * k;
            sCurRadius = sCurRadius * sCatchUp + sFromRadius * k;
            sCurProgress = sCurProgress * sCatchUp + sFromProgress * k;
        }
        applyFrame(sCurScale, sCurTx, sCurTy, sCurRadius, 1f, sCurProgress);
    }

    /**
     * Commits swipe-up-to-Home: smoothly flies the live app card straight down-left to 30% from
     * the left (physical cutout lip) over the live Cover Home screen, then finishes atomically.
     */
    public static void commitGoHome(float vx, float vy) {
        if (sState == STATE_IDLE) return;
        sReleaseVx = vx;
        sReleaseVy = vy;
        if (sState == STATE_STARTING) {
            sPendingEnd = PENDING_GO_HOME;
            sMain.removeCallbacks(sStartFallbackTimeout);
            sMain.postDelayed(sStartFallbackTimeout, START_FALLBACK_TIMEOUT_MS);
            return;
        }
        if (sState == STATE_DRAGGING) {
            startHomeFlyOutAnimation(vx, vy);
        }
    }

    /**
     * Cancels drag and smoothly springs the app card back to full screen.
     */
    public static void cancelToApp() {
        if (sState == STATE_IDLE) return;
        if (sState == STATE_STARTING) {
            sPendingEnd = PENDING_CANCEL;
            return;
        }
        if (sState == STATE_DRAGGING) {
            startCancelSpringBackAnimation();
        }
    }

    /**
     * Settles the card back to full screen, then opens Recents on top of a steady picture.
     */
    public static void settleForRecents(Runnable openRecents) {
        if (sState == STATE_IDLE) {
            openRecents.run();
            return;
        }
        sAfterCancel = openRecents;
        if (sState == STATE_STARTING) {
            sPendingEnd = PENDING_ABORT_RECENTS;
            return;
        }
        if (sState == STATE_DRAGGING) {
            startCancelSpringBackAnimation();
            sAnimDurationMs = RECENTS_SETTLE_MS;
        }
    }

    // =========================================================================
    // Internal UI-thread callbacks & 60fps SurfaceControl compositor
    // =========================================================================

    private static void onTransitionStartedUi(int gen, Object ctrl, Object appsObj) {
        if (gen != sSessionGen || sState != STATE_STARTING) {
            // Stale callback -> finish cleanly so WM Shell never hangs. If Home was already sent
            // another way, agree with it instead of flashing the app back.
            finishControllerAsync(ctrl, gen == sHomeFallbackGen);
            return;
        }
        sMain.removeCallbacks(sStartFallbackTimeout);
        sController = ctrl;
        sAppLeashes.clear();
        sHomeLeashes.clear();

        if (appsObj != null && appsObj.getClass().isArray()) {
            int len = Array.getLength(appsObj);
            for (int i = 0; i < len; i++) {
                Object target = Array.get(appsObj, i);
                if (target == null) continue;
                Object leashObj = getFieldSafe(target, "leash");
                if (!(leashObj instanceof SurfaceControl)) continue;
                SurfaceControl leash = (SurfaceControl) leashObj;
                if (!leash.isValid()) continue;
                int actType = getTargetActivityType(target);
                if (actType == ACTIVITY_TYPE_HOME) {
                    sHomeLeashes.add(leash);
                } else if (actType != ACTIVITY_TYPE_RECENTS) {
                    sAppLeashes.add(leash);
                }
            }
        }

        if (!sLoggedFirstLiveTransition) {
            sLoggedFirstLiveTransition = true;
            XposedBridge.log(TAG + "Live RecentsTransition started on D1! appLeashes="
                    + sAppLeashes.size() + " homeLeashes=" + sHomeLeashes.size());
        }

        if (sAppLeashes.isEmpty()) {
            // Nothing to animate (already on Home or no closing app target)
            int pend = sPendingEnd;
            Runnable fb = sFallbackHomeRunnable;
            Runnable after = sAfterCancel;
            resetSessionState(false);
            finishControllerAsync(ctrl, pend == PENDING_GO_HOME);
            if (pend == PENDING_GO_HOME && fb != null) {
                fb.run();
            } else if (after != null) {
                after.run();
            }
            return;
        }

        // First frame is exactly what is on screen now: the full-size app.
        sState = STATE_DRAGGING;
        sCatchUp = 0f;
        sCatchUpStartNs = 0L;
        sFromScale = 1f;
        sFromTx = sFromTy = sFromRadius = sFromProgress = 0f;
        renderDrag();

        int pend = sPendingEnd;
        sPendingEnd = PENDING_NONE;
        if (pend == PENDING_GO_HOME) {
            startHomeFlyOutAnimation(sReleaseVx, sReleaseVy);
        } else if (pend == PENDING_CANCEL || pend == PENDING_ABORT_RECENTS) {
            startCancelSpringBackAnimation();
            sAnimDurationMs = 0L; // the card never moved, so there is nothing to animate back
        } else {
            Choreographer.getInstance().postFrameCallback(sCatchUpCb);
        }
    }

    private static void onTransitionCanceledUi(int gen) {
        if (gen != sSessionGen || sState == STATE_IDLE) return;
        int pend = sPendingEnd;
        Runnable fb = sFallbackHomeRunnable;
        Runnable after = sAfterCancel;
        resetSessionState(false);
        if (pend == PENDING_GO_HOME && fb != null) {
            fb.run();
        } else if (after != null) {
            after.run();
        }
    }

    private static void computeDragTransform(float dx, float dy) {
        float clampedDy = Math.max(0f, dy);
        float dispW = sDispW;
        float dispH = sDispH;

        // Snappy, responsive peel right off the bottom edge with silky upper resistance
        float normY = clampedDy / (dispH * 0.38f);
        float progress = 1f - (float) Math.exp(-1.75f * normY);

        float scale = 1f - 0.38f * progress;
        float maxLift = dispH * 0.45f;
        float liftY = maxLift * (1f - (float) Math.exp(-clampedDy / maxLift));

        float cropCenterX = (sSafeL + sSafeR) * 0.5f;
        float maxDx = dispW * 0.30f;
        float softDx = maxDx * (float) Math.tanh((dx * 0.78f) / maxDx);

        sCurScale = scale;
        sCurTx = cropCenterX * (1f - scale) + softDx;
        sCurTy = sSafeB * (1f - scale) - liftY;
        sCurRadius = BASE_CORNER_RADIUS_PX + (DRAG_CORNER_RADIUS_PX - BASE_CORNER_RADIUS_PX) * progress;
        sCurProgress = progress;
    }

    private static void startHomeFlyOutAnimation(float vx, float vy) {
        float cropCenterX = (sSafeL + sSafeR) * 0.5f;
        // Upright, the free glass is left of the cameras. Rotated, it is the middle of the safe area.
        float targetCenterX = sSafeB < sDispH ? sDispW * HOME_TARGET_X_RATIO : cropCenterX;

        sAnimFromScale = sCurScale;
        sAnimFromTx = sCurTx;
        sAnimFromTy = sCurTy;
        sAnimFromRadius = sCurRadius;
        sAnimFromProgress = sCurProgress;

        // Land cleanly at 30% from the left along the bottom edge (physical bottom-left cutout lip!)
        sAnimEndTx = targetCenterX - cropCenterX * HOME_END_SCALE;
        sAnimEndTy = sDispH - sSafeT * HOME_END_SCALE + sDispH * 0.025f;

        // Natural upward/horizontal flick impulse (clamped so it never overshoots wildly)
        sAnimKickVx = Math.max(-700f, Math.min(700f, vx * 0.20f));
        sAnimKickVy = Math.max(-950f, Math.min(200f, vy * 0.22f));

        float upSpeed = Math.max(0f, -vy);
        float speedFactor = Math.min(1f, upSpeed / 2600f);
        sAnimDurationMs = Math.round(HOME_ANIM_MAX_MS - (HOME_ANIM_MAX_MS - HOME_ANIM_MIN_MS) * speedFactor);
        sAnimStartNs = 0L;
        sState = STATE_ANIM_HOME;

        Choreographer.getInstance().removeFrameCallback(sCatchUpCb);
        Choreographer.getInstance().removeFrameCallback(sAnimFrameCb);
        Choreographer.getInstance().postFrameCallback(sAnimFrameCb);
    }

    private static void startCancelSpringBackAnimation() {
        sAnimFromScale = sCurScale;
        sAnimFromTx = sCurTx;
        sAnimFromTy = sCurTy;
        sAnimFromRadius = sCurRadius;
        sAnimFromProgress = sCurProgress;
        sAnimDurationMs = CANCEL_ANIM_MS;
        sAnimStartNs = 0L;
        sState = STATE_ANIM_CANCEL;

        Choreographer.getInstance().removeFrameCallback(sCatchUpCb);
        Choreographer.getInstance().removeFrameCallback(sAnimFrameCb);
        Choreographer.getInstance().postFrameCallback(sAnimFrameCb);
    }

    private static void applyFrame(float scale, float tx, float ty, float radius, float alpha, float homeReveal) {
        if (sUiTx == null) sUiTx = new SurfaceControl.Transaction();
        SurfaceControl.Transaction stx = sUiTx;
        try {
            // Slide the crop in with the drag, so the band beside the cameras does not vanish at once.
            float c = Math.min(1f, Math.max(0f, homeReveal) * 5f);
            sCropRect.set(Math.round(sSafeL * c), Math.round(sSafeT * c),
                    Math.round(sDispW + (sSafeR - sDispW) * c), Math.round(sDispH + (sSafeB - sDispH) * c));
            boolean touched = false;
            for (int i = 0; i < sAppLeashes.size(); i++) {
                SurfaceControl leash = sAppLeashes.get(i);
                if (!leash.isValid()) continue;
                stx.setVisibility(leash, true)
                        .setCrop(leash, sCropRect)
                        .setScale(leash, scale, scale)
                        .setPosition(leash, tx, ty)
                        .setAlpha(leash, alpha);
                setCornerRadius(stx, leash, radius);
                touched = true;
            }

            // Subtle depth reveal on live SubHomeActivity behind the dragging card
            float rev = Math.max(0f, Math.min(1f, homeReveal));
            float hScale = 0.94f + 0.06f * rev;
            for (int i = 0; i < sHomeLeashes.size(); i++) {
                SurfaceControl home = sHomeLeashes.get(i);
                if (!home.isValid()) continue;
                stx.setVisibility(home, true)
                        .setScale(home, hScale, hScale)
                        .setPosition(home, sDispW * 0.5f * (1f - hScale), sDispH * 0.5f * (1f - hScale))
                        .setAlpha(home, 0.84f + 0.16f * rev);
                touched = true;
            }
            if (touched) stx.apply();
        } catch (Throwable t) {
            // A surface died mid-frame. Drop the half-built transaction so it cannot leak into the next.
            try {
                stx.close();
            } catch (Throwable ignored) {
            }
            sUiTx = null;
        }
    }

    /** The full-size app covers home at this point, so this is invisible. */
    private static void restoreHomeLeashes() {
        try {
            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            for (SurfaceControl home : sHomeLeashes) {
                if (home.isValid()) t.setScale(home, 1f, 1f).setPosition(home, 0f, 0f).setAlpha(home, 1f);
            }
            t.apply();
            t.close();
        } catch (Throwable ignored) {
        }
    }

    private static void setCornerRadius(SurfaceControl.Transaction t, SurfaceControl sc, float r) throws Exception {
        if (!sCornerRadiusLookedUp) {
            sCornerRadiusLookedUp = true;
            try {
                sSetCornerRadius = SurfaceControl.Transaction.class.getMethod(
                        "setCornerRadius", SurfaceControl.class, float.class);
            } catch (Throwable e) {
                XposedBridge.log(TAG + "rounded corners unavailable: " + e);
            }
        }
        if (sSetCornerRadius != null) sSetCornerRadius.invoke(t, sc, r);
    }

    private static void resetSessionState(boolean bumpGen) {
        if (bumpGen) sSessionGen++;
        sMain.removeCallbacks(sStartFallbackTimeout);
        sMain.removeCallbacks(sWatchdogRunnable);
        try {
            Choreographer.getInstance().removeFrameCallback(sAnimFrameCb);
            Choreographer.getInstance().removeFrameCallback(sCatchUpCb);
        } catch (Throwable ignored) {
        }
        sState = STATE_IDLE;
        sPendingEnd = PENDING_NONE;
        sController = null;
        sAppLeashes.clear();
        sHomeLeashes.clear();
        sFallbackHomeRunnable = null;
        sAfterCancel = null;
        sCatchUp = 1f;
    }

    private static void finishControllerAsync(final Object ctrl, final boolean toHome) {
        if (ctrl == null) return;
        Object rth = sRecentsTransitionHandler;
        Executor exec = getShellExecutor(rth);
        Runnable finishTask = new Runnable() {
            @Override
            public void run() {
                try {
                    XposedHelpers.callMethod(
                            ctrl,
                            "finishInner",
                            Boolean.valueOf(toHome),
                            Boolean.FALSE,
                            null,
                            "CoverGestureEngine");
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "finishInner(toHome=" + toHome + ") error: " + t);
                    try {
                        XposedHelpers.callMethod(ctrl, "cancel", "CoverGestureEngine_fallback", Boolean.valueOf(toHome));
                    } catch (Throwable ignored) {
                    }
                }
            }
        };
        if (exec != null) {
            exec.execute(finishTask);
        } else {
            finishTask.run();
        }
    }

    // =========================================================================
    // Reflection / Intent / SystemUI Helpers
    // =========================================================================

    private static Executor getShellExecutor(Object rth) {
        if (rth == null) return null;
        try {
            Object ex = XposedHelpers.getObjectField(rth, "mExecutor");
            if (ex instanceof Executor) return (Executor) ex;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static PendingIntent getOrCreateSubHomePendingIntent(Context ctx) {
        if (sSubHomePendingIntent != null) return sSubHomePendingIntent;
        try {
            Intent base = new Intent();
            base.setPackage("com.android.systemui");
            ActivityOptions piOpts = ActivityOptions.makeBasic();
            try {
                XposedHelpers.callMethod(piOpts, "setPendingIntentCreatorBackgroundActivityStartMode", Integer.valueOf(1));
            } catch (Throwable ignored) {
            }
            // FLAG_MUTABLE (0x02000000) | FLAG_UPDATE_CURRENT (0x08000000)
            sSubHomePendingIntent = PendingIntent.getActivity(
                    ctx,
                    0,
                    base,
                    0x02000000 | PendingIntent.FLAG_UPDATE_CURRENT,
                    piOpts.toBundle());
        } catch (Throwable t) {
            XposedBridge.log(TAG + "getOrCreateSubHomePendingIntent error: " + t);
        }
        return sSubHomePendingIntent;
    }

    private static Intent buildSubHomeIntent() {
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory("android.intent.category.SECONDARY_HOME");
        home.setPackage("com.android.systemui");
        home.setComponent(new ComponentName(
                "com.android.systemui",
                "com.android.systemui.subscreen.SubHomeActivity"));
        home.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        return home;
    }

    private static Bundle buildTransientCoverOptions() {
        ActivityOptions opts = ActivityOptions.makeBasic();
        try {
            XposedHelpers.callMethod(opts, "setLaunchDisplayId", Integer.valueOf(COVER_DISPLAY_ID));
        } catch (Throwable ignored) {
        }
        try {
            XposedHelpers.callMethod(opts, "setPendingIntentBackgroundActivityStartMode", Integer.valueOf(1));
        } catch (Throwable ignored) {
        }
        try {
            XposedHelpers.callMethod(opts, "setTransientLaunch");
        } catch (Throwable ignored) {
        }
        return opts.toBundle();
    }

    private static Object getOrFindApplicationThread(Context ctx, ClassLoader cl) {
        if (sAppThread != null) return sAppThread;
        try {
            Object at = XposedHelpers.callMethod(ctx, "getIApplicationThread");
            if (at != null) {
                sAppThread = at;
                return at;
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> atClass = XposedHelpers.findClass("android.app.ActivityThread", cl);
            Object cur = XposedHelpers.callStaticMethod(atClass, "currentActivityThread");
            if (cur != null) {
                Object at = XposedHelpers.callMethod(cur, "getApplicationThread");
                if (at != null) {
                    sAppThread = at;
                    return at;
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "getIApplicationThread error: " + t);
        }
        return null;
    }

    private static int getTargetActivityType(Object remoteTarget) {
        try {
            Object wc = getFieldSafe(remoteTarget, "windowConfiguration");
            if (wc != null) {
                return (Integer) XposedHelpers.callMethod(wc, "getActivityType");
            }
            Object ti = getFieldSafe(remoteTarget, "taskInfo");
            if (ti != null) {
                return (Integer) XposedHelpers.callMethod(ti, "getActivityType");
            }
        } catch (Throwable ignored) {
        }
        return 1;
    }

    private static Object getFieldSafe(Object obj, String name) {
        if (obj == null) return null;
        try {
            return XposedHelpers.getObjectField(obj, name);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
