package com.yungbae.d0d1swap;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraManager;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.SparseIntArray;
import android.util.TypedValue;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * SwapD0D1 (v4.0 — Blackout-Proof, Full App-Launch Fix, Bottom-Left Cutout 3-Button Nav,
 * Reversed Stock Control Center + Separate Implanted Swap-Back Button, Notch Rect & Auto-Check).
 *
 * Key guarantees:
 *  1. Pauses CoverSplit's `coversplit_d1_as_d0` (0) while D0 is active and restores it (1) on exit
 *     so apps tapped on Display 0 ALWAYS open visibly on Display 0 instead of hiding on Display 1.
 *  2. Shrunk 3 separate OLED nav buttons (Back / Home / Recents) nestled cleanly inside the
 *     bottom-left cutout area (x=0..520, y=908..1000) right beside the dual cameras.
 *  3. Reverses One UI 8.5 stock Control Center / Notifications (`split_quick_panel=1`,
 *     `split_quick_panel_reversed=1`) and implants a dedicated separate `⇄ D1` button inside
 *     `SecQSPanelComposeRoot` (visible only inside the stock Control Center).
 *  4. Applies exact Notch Rectangle Rule (`1040x908`) with pure OLED black camera mask.
 *  5. Persists chosen mode across lock/unlock, SystemUI restarts, and reboots with 4s auto-check.
 */
public final class SwapD0D1Hook implements IXposedHookLoadPackage {

    private static final String TAG = "SwapD0D1: ";
    private static final String SYSTEMUI_PKG = "com.android.systemui";
    private static final String LAUNCHER_PKG = "com.sec.android.app.launcher";
    private static final String SAMSUNG_CAMERA_PKG = "com.sec.android.app.camera";
    private static final String TAG_COVER_BTN = "d0d1swap_cover_btn";
    private static final String TAG_STOCK_CC_BTN = "d0d1swap_stock_cc_btn";

    private static final String ACTION_TOGGLE = "com.yungbae.d0d1swap.ACTION_TOGGLE";
    private static final String ACTION_RESET = "com.yungbae.d0d1swap.ACTION_RESET";
    private static final String ACTION_ASPECT = "com.yungbae.d0d1swap.ACTION_ASPECT";
    private static final String ACTION_ENSURE = "com.yungbae.d0d1swap.ACTION_ENSURE";
    private static final String ACTION_ROTATE_TOGGLE = "com.yungbae.d0d1swap.ACTION_ROTATE_TOGGLE";
    private static final String ACTION_ROTATE_SET = "com.yungbae.d0d1swap.ACTION_ROTATE_SET";
    private static final String ACTION_CAMERA_HANDOFF = "com.yungbae.d0d1swap.ACTION_CAMERA_HANDOFF";
    private static final String ACTION_NAV_BTN = "com.yungbae.d0d1swap.ACTION_NAV_BTN";

    // Persisted settings (Settings.Secure)
    private static final String SETTING_SWAP_ACTIVE = "d0d1swap_active";
    private static final String SETTING_PERSISTED_MODE = "d0d1swap_persisted_mode";
    private static final String SETTING_FILL_COVER = "d0d1swap_fill_cover";
    private static final String SETTING_SAVED_D1_AS_D0 = "d0d1swap_saved_d1_as_d0";
    private static final String SETTING_SAVED_IME_HIDE = "d0d1swap_saved_ime_hide";

    // One UI 8.5 stock Quick Panel split & reverse settings (Settings.Secure)
    private static final String KEY_SPLIT_QUICK_PANEL = "split_quick_panel";
    private static final String KEY_SPLIT_QUICK_PANEL_REVERSED = "split_quick_panel_reversed";

    // CoverSplit global settings (Settings.Global)
    private static final String KEY_D1_AS_D0 = "coversplit_d1_as_d0";
    private static final String KEY_IME_HIDE_BTN = "coversplit_ime_hide_btn";
    private static final String KEY_CUTOUT_RECT_APPS = "coversplit_cutout_rect";
    private static final String KEY_GLOBAL_CUTOUT_SHIFT = "coversplit_global_cutout_shift";
    private static final String KEY_TOUCH_LOCKED = "coversplit_touch_locked";

    private static final int TYPE_NAVIGATION_BAR_PANEL = 2024;
    private static final int PRIVATE_FLAG_TRUSTED_OVERLAY = 0x20000000;

    // Stock Galaxy Z Flip 5 Cover Screen geometry fallback (748x720, bottom notch = 66px)
    private static final double STOCK_NOTCH_RATIO = 66.0 / 720.0;
    private static final double STOCK_CAMERA_LEFT_RATIO = 526.0 / 1040.0;

    private static final int RECEIVER_EXPORTED_FLAG = 2;
    private static final int STATE_DUAL = 4; // Both Display 0 (ON) and Display 1 (ON) — NEVER state 3!
    private static final int INJECT_MODE_ASYNC = 0;
    private static final int WAKE_REASON_APPLICATION = 2;
    private static final long AUTO_CHECK_INTERVAL_MS = 4000L;

    private static volatile Handler sMain;

    private static Handler getMainHandler() {
        Handler h = sMain;
        if (h == null) {
            Looper l = Looper.getMainLooper();
            if (l != null) {
                h = new Handler(l);
                sMain = h;
            }
        }
        return h;
    }

    private static final Executor sMainExec = new Executor() {
        @Override
        public void execute(Runnable command) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                command.run();
            } else {
                Handler h = getMainHandler();
                if (h != null) h.post(command);
                else command.run();
            }
        }
    };

    private static volatile boolean sInitialized = false;
    private static volatile Context sAppCtx;
    private static volatile Object sDsm;
    private static volatile Object sWmService;
    private static volatile Object sInputMgrGlobal;

    // Live & persisted state
    private static volatile boolean sD0Active = false;
    private static volatile boolean sPersistedD0Mode = false;
    private static volatile boolean sPausedForCamera = false;
    private static volatile boolean sCameraSeenForegroundOnD1 = false;
    private static volatile long sCameraHandoffAtMs = 0L;
    private static volatile boolean sCameraWatcherRunning = false;
    private static volatile long sSuppressSwapLockUntilMs = 0L;
    private static volatile boolean sLauncherTopOnD0 = false;
    private static volatile boolean sFillCoverMode = true;
    private static volatile boolean sUsedBaseOverride = false;
    private static volatile boolean sUsedStateRequest = false;
    private static volatile int sDualReassertGen = 0;
    private static volatile int sDualCancelStreak = 0;
    private static volatile long sLastDualCancelMs = 0L;
    private static volatile int sSavedD0Density = 320;

    // Clean touch injection clock & diagnostics (strictly monotonic, zero addBatch)
    private static long sInjectDownTime = 0L;
    private static long sSrcDownTime = 0L;
    private static long sLastInjectEventTime = 0L;
    private static float sTouchDownX = 0f;
    private static float sTouchDownY = 0f;
    private static int sTouchMoveCount = 0;
    private static long sLastTouchLogMs = 0L;

    // Notch-safe target dimensions (4-rotation-aware) & camera-free cutout bar geometry
    private static volatile int sD1FullW = 1040;
    private static volatile int sD1FullH = 1000;
    private static volatile int sD1Rotation = 0; // Surface.ROTATION_0/90/180/270
    private static volatile int sNotchSide = 3;  // 0=left, 1=top, 2=right, 3=bottom
    private static volatile int sNotchPx = 92;
    private static volatile int sNavPocketLen = 520;
    private static volatile boolean sNavAtEnd = false; // false=START/TOP, true=END/BOTTOM
    private static volatile int sNaturalSafeW = 1040;  // Always ROTATION_0 natural coords (1040x908)
    private static volatile int sNaturalSafeH = 908;
    private static volatile int sSafeRectW = 1040;     // Current-rotation safe rect
    private static volatile int sSafeRectH = 908;

    // Mirror overlay & geometry
    private static WindowManager sD1WindowManager;
    private static FrameLayout sOverlayRoot;
    private static SurfaceView sMirrorView;
    private static FrameLayout sBottomBar;
    private static LinearLayout sLeftNavContainer;
    private static Object sMirrorSc; // android.view.SurfaceControl
    private static volatile int sViewW = 1040;
    private static volatile int sViewH = 908;
    private static volatile int sD0W = 1040;
    private static volatile int sD0H = 908;
    private static volatile float sScale = 1f;
    private static volatile float sOffX = 0f;
    private static volatile float sOffY = 0f;

    private static DisplayManager.DisplayListener sDisplayListener;
    private static Runnable sReassertRunnable;
    private static Runnable sAutoCheckRunnable;
    private static boolean sAutoCheckScheduled = false;

    private static volatile WeakReference<Object> sSubPanelCtrlRef = new WeakReference<>(null);
    private static volatile WeakReference<ImageView> sCoverBtnRef = new WeakReference<>(null);
    private static volatile WeakReference<FrameLayout> sStockComposeRootRef = new WeakReference<>(null);
    private static final ConcurrentHashMap<String, Integer> sMonitorChannelDisplay = new ConcurrentHashMap<>();

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        final ClassLoader cl = lpparam.classLoader;
        if (LAUNCHER_PKG.equals(lpparam.packageName)) {
            hookLauncherForD0(cl);
            return;
        }
        if (!SYSTEMUI_PKG.equals(lpparam.packageName)) return;
        XposedBridge.log(TAG + "Loaded v9.0 (Unlocked Swap + Hinge Disabled While Swapped + Native Home Gesture & Home Bar) into com.android.systemui");

        GlobalForceRotateController.installHooks(cl);
        hookPreventSwapLock(cl);
        hookStockControlCenterDisplayMode(cl);
        hookTransparentHomeNavigation(cl);
        hookRemoveNotchArrowInBoxButtons(cl);
        hookCoverControlCenterHeader(cl);
        hookStockComposeControlCenter(cl);
        hookSubScreenPanelController(cl);
        hookBlockD1GestureMonitors(cl);
        hookTaskStackChanges(cl);
    }

    // =========================================================================
    // 0. One UI Launcher Hook:
    //    (a) Keep Recents & Launcher focused on Display 0 while swapped
    //    (b) Shield Launcher's Display 1 `[Gesture Monitor] extra-swipe-up` channels
    //        while swapped so they never interfere with D0 app-grid swipes!
    // =========================================================================
    private static volatile Context sLauncherCtx;
    private static volatile boolean sLauncherD0Active = false;
    private static volatile boolean sLauncherObsRegistered = false;

    private static void ensureLauncherObserver(Context ctx) {
        if (sLauncherObsRegistered || ctx == null) return;
        sLauncherObsRegistered = true;
        sLauncherD0Active = getSecureInt(ctx, SETTING_SWAP_ACTIVE, 0) == 1;
        try {
            final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            ContentResolver cr = app.getContentResolver();
            Handler h = getMainHandler();
            if (cr != null && h != null) {
                Uri uri = Settings.Secure.getUriFor(SETTING_SWAP_ACTIVE);
                if (uri != null) {
                    cr.registerContentObserver(uri, false, new ContentObserver(h) {
                        @Override
                        public void onChange(boolean selfChange) {
                            sLauncherD0Active = getSecureInt(app, SETTING_SWAP_ACTIVE, 0) == 1;
                        }
                    });
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void hookLauncherForD0(ClassLoader cl) {
        try {
            Class<?> appCls = XposedHelpers.findClassIfExists("android.app.Application", cl);
            if (appCls != null) {
                XposedBridge.hookAllMethods(appCls, "onCreate", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof Context) {
                            sLauncherCtx = ((Context) param.thisObject).getApplicationContext();
                            ensureLauncherObserver(sLauncherCtx);
                        }
                    }
                });
            }
            Class<?> wmWrapCls = XposedHelpers.findClassIfExists(
                    "com.honeyspace.sdk.SystemWindowManagerWrapper", cl);
            if (wmWrapCls != null) {
                XposedBridge.hookAllMethods(wmWrapCls, "getFocusedDisplayId", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Context ctx = sLauncherCtx;
                            if (ctx == null) {
                                Class<?> atCls = Class.forName("android.app.ActivityThread");
                                ctx = (Context) XposedHelpers.callStaticMethod(atCls, "currentApplication");
                                if (ctx != null) {
                                    sLauncherCtx = ctx;
                                    ensureLauncherObserver(ctx);
                                }
                            }
                            if (sLauncherD0Active) {
                                param.setResult(Integer.valueOf(0));
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + "Hooked Launcher SystemWindowManagerWrapper.getFocusedDisplayId -> D0 while swapped");
            }

            // Shield ONLY Display 1 `[Gesture Monitor]` channels while swapped (ANR-free).
            // Leave Display 0's `[Gesture Monitor] swipe-up` 100% ACTIVE so native Home gesture,
            // Recents swipe-up-and-hold, and bottom quick-switch work smoothly on swapped D0!
            Class<?> recvCls = XposedHelpers.findClassIfExists("android.view.InputEventReceiver", cl);
            if (recvCls != null) {
                XposedBridge.hookAllMethods(recvCls, "dispatchInputEvent", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!sLauncherD0Active) return;
                        try {
                            if (param.args == null || param.args.length < 2) return;
                            int seq = ((Integer) param.args[0]).intValue();
                            Object ev = param.args[1];
                            if (ev == null) return;
                            int dispId = ((Integer) XposedHelpers.callMethod(ev, "getDisplayId")).intValue();
                            if (dispId != 1) return;
                            Object ch = XposedHelpers.getObjectField(param.thisObject, "mInputChannel");
                            if (ch == null) return;
                            String name = (String) XposedHelpers.callMethod(ch, "getName");
                            if (name == null || !name.contains("[Gesture Monitor]")) return;
                            SparseIntArray seqMap = (SparseIntArray) XposedHelpers.getObjectField(param.thisObject, "mSeqMap");
                            int seqNum = ((Integer) XposedHelpers.callMethod(ev, "getSequenceNumber")).intValue();
                            if (seqMap != null) {
                                seqMap.put(seqNum, seq);
                            }
                            XposedHelpers.callMethod(param.thisObject, "finishInputEvent", ev, Boolean.FALSE);
                            param.setResult(null);
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + "Hooked Launcher InputEventReceiver (D1-only gesture shield; D0 home swipe-up active)");
            }

            // PRE-LAUNCH CAMERA INTERCEPTION:
            // One UI 8.5 HoneySpace Launcher launches icons via IActivityTaskManager$Stub$Proxy.startActivity
            // (as well as Instrumentation/ContextImpl/LauncherApps). Intercept ALL entry points BEFORE
            // Camera ever reaches system_server -> zero double camera init, zero zombie D0 task!
            XC_MethodHook interceptCameraLaunch = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null) return;
                    try {
                        Context ctx = sLauncherCtx;
                        if (ctx == null) {
                            Class<?> atCls = Class.forName("android.app.ActivityThread");
                            ctx = (Context) XposedHelpers.callStaticMethod(atCls, "currentApplication");
                            if (ctx != null) {
                                sLauncherCtx = ctx;
                                ensureLauncherObserver(ctx);
                            }
                        }
                        if (!sLauncherD0Active) return;
                        Intent found = null;
                        for (Object arg : param.args) {
                            if (arg instanceof Intent) {
                                found = (Intent) arg;
                                break;
                            }
                        }
                        if (found != null && isSamsungCameraIntent(found) && ctx != null) {
                            Intent handoff = new Intent(ACTION_CAMERA_HANDOFF);
                            handoff.setPackage(SYSTEMUI_PKG);
                            handoff.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
                            ctx.sendBroadcast(handoff);
                            XposedBridge.log(TAG + "Intercepted Launcher Camera launch pre-start -> instant Cover Camera handoff");
                            // IActivityTaskManager.startActivity returns int (START_SUCCESS=0), void/ActivityResult returns null
                            Object mObj = null;
                            try { mObj = XposedHelpers.getObjectField(param, "method"); } catch (Throwable ignored) {}
                            if (mObj instanceof Method
                                    && ((Method) mObj).getReturnType() == int.class) {
                                param.setResult(Integer.valueOf(0));
                            } else {
                                param.setResult(null);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            };
            Class<?> atmProxyCls = XposedHelpers.findClassIfExists("android.app.IActivityTaskManager$Stub$Proxy", cl);
            if (atmProxyCls != null) {
                try { XposedBridge.hookAllMethods(atmProxyCls, "startActivity", interceptCameraLaunch); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(atmProxyCls, "startActivityAsUser", interceptCameraLaunch); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(atmProxyCls, "startActivityWithFeature", interceptCameraLaunch); } catch (Throwable ignored) {}
            }
            Class<?> instrCls = XposedHelpers.findClassIfExists("android.app.Instrumentation", cl);
            if (instrCls != null) {
                XposedBridge.hookAllMethods(instrCls, "execStartActivity", interceptCameraLaunch);
            }
            Class<?> ctxImplCls = XposedHelpers.findClassIfExists("android.app.ContextImpl", cl);
            if (ctxImplCls != null) {
                try { XposedBridge.hookAllMethods(ctxImplCls, "startActivity", interceptCameraLaunch); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(ctxImplCls, "startActivityAsUser", interceptCameraLaunch); } catch (Throwable ignored) {}
            }
            Class<?> laCls = XposedHelpers.findClassIfExists("android.content.pm.LauncherApps", cl);
            if (laCls != null) {
                XposedBridge.hookAllMethods(laCls, "startMainActivity", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args == null || param.args.length < 1) return;
                        try {
                            Context ctx = sLauncherCtx;
                            if (ctx == null) {
                                Class<?> atCls = Class.forName("android.app.ActivityThread");
                                ctx = (Context) XposedHelpers.callStaticMethod(atCls, "currentApplication");
                                if (ctx != null) {
                                    sLauncherCtx = ctx;
                                    ensureLauncherObserver(ctx);
                                }
                            }
                            if (!sLauncherD0Active || ctx == null) return;
                            if (param.args[0] instanceof ComponentName) {
                                ComponentName cn = (ComponentName) param.args[0];
                                if (SAMSUNG_CAMERA_PKG.equals(cn.getPackageName())) {
                                    Intent handoff = new Intent(ACTION_CAMERA_HANDOFF);
                                    handoff.setPackage(SYSTEMUI_PKG);
                                    handoff.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
                                    ctx.sendBroadcast(handoff);
                                    XposedBridge.log(TAG + "Intercepted LauncherApps.startMainActivity(Camera) -> instant Cover Camera handoff");
                                    param.setResult(null);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
            XposedBridge.log(TAG + "Hooked Launcher Camera pre-launch intercept (IActivityTaskManager + Instrumentation + LauncherApps)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookLauncherForD0 error: " + t);
        }
    }

    private static boolean isSamsungCameraIntent(Intent intent) {
        if (intent == null) return false;
        ComponentName cn = intent.getComponent();
        if (cn != null && SAMSUNG_CAMERA_PKG.equals(cn.getPackageName())) {
            return true;
        }
        String pkg = intent.getPackage();
        if (SAMSUNG_CAMERA_PKG.equals(pkg)) {
            return true;
        }
        String act = intent.getAction();
        return "android.media.action.STILL_IMAGE_CAMERA".equals(act)
                || "android.media.action.STILL_IMAGE_CAMERA_SECURE".equals(act)
                || "android.media.action.VIDEO_CAMERA".equals(act);
    }

    // =========================================================================
    // 0a. Keep Phone Unlocked After Every Swap (Defeat Samsung `device_folded` Lock):
    //     When swapping back D0 -> D1 cancels STATE_DUAL (4 -> 0), Samsung's
    //     SEC_FEATURE_FLIP_COVER_DISPLAY fires PowerManagerService.goToSleep(device_folded),
    //     which calls into KeyguardViewMediator to lock the phone. During our brief
    //     swap-transition window (`sSuppressSwapLockUntilMs`), suppress Keyguard locking
    //     and immediately keep Display 1 awake so the phone ALWAYS stays unlocked after
    //     every swap! (Real Power-button sleep outside swap transitions still locks normally.)
    // =========================================================================
    private static boolean isSwapLockSuppressed() {
        return SystemClock.uptimeMillis() < sSuppressSwapLockUntilMs;
    }

    private static void hookPreventSwapLock(ClassLoader cl) {
        try {
            Class<?> kvmCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.keyguard.KeyguardViewMediator", cl);
            if (kvmCls == null) {
                XposedBridge.log(TAG + "KeyguardViewMediator not found");
                return;
            }
            XC_MethodHook skipDuringSwap = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (isSwapLockSuppressed()) {
                        param.setResult(null);
                    }
                }
            };
            try { XposedBridge.hookAllMethods(kvmCls, "doKeyguardLocked", skipDuringSwap); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(kvmCls, "doKeyguardTimeout", skipDuringSwap); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(kvmCls, "onStartedGoingToSleep", skipDuringSwap); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(kvmCls, "onFinishedGoingToSleep", skipDuringSwap); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(kvmCls, "maybeHandlePendingLock", skipDuringSwap); } catch (Throwable ignored) {}
            try {
                XposedBridge.hookAllMethods(kvmCls, "setPendingLock", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isSwapLockSuppressed() && param.args != null && param.args.length >= 1
                                && param.args[0] instanceof Boolean && ((Boolean) param.args[0]).booleanValue()) {
                            param.args[0] = Boolean.FALSE;
                        }
                    }
                });
            } catch (Throwable ignored) {}
            try {
                XposedBridge.hookAllMethods(kvmCls, "setShowingLocked", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isSwapLockSuppressed() && param.args != null && param.args.length >= 1
                                && param.args[0] instanceof Boolean && ((Boolean) param.args[0]).booleanValue()) {
                            param.setResult(null);
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (isSwapLockSuppressed()) return;
                        if (param.args != null && param.args.length >= 1 && param.args[0] instanceof Boolean) {
                            GlobalForceRotateController.onKeyguardOrScreenChanged(
                                    (Boolean) param.args[0], "KeyguardViewMediator");
                        }
                    }
                });
            } catch (Throwable ignored) {}
            XposedBridge.log(TAG + "Hooked KeyguardViewMediator -> phone stays unlocked after every D0 <-> D1 swap");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookPreventSwapLock error: " + t);
        }
    }

    // =========================================================================
    // 0b. Fix Missing Stock Control Center Tiles when Folded Closed:
    //     One UI 8.5's SecQsUiDisplayModeInteractor switches uiDisplayMode to COVER
    //     whenever the clamshell hinge is closed, causing SecQSPanelResourcePickHelper
    //     ("need to prepare suitable picker for COVER") & Compose QS to omit all tiles
    //     and sliders on Display 0! Force UiDisplayMode.NORMAL so Stock CC renders 100%!
    // =========================================================================
    private static void hookStockControlCenterDisplayMode(ClassLoader cl) {
        try {
            final Class<?> interactorCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.util.SecQsUiDisplayModeInteractor", cl);
            final Class<?> modeEnumCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.util.SecQsUiDisplayModeInteractor$UiDisplayMode", cl);
            if (interactorCls == null || modeEnumCls == null) {
                XposedBridge.log(TAG + "SecQsUiDisplayModeInteractor not found");
                return;
            }
            Object normalVal = null;
            try {
                normalVal = modeEnumCls.getField("NORMAL").get(null);
            } catch (Throwable ignored) {
            }
            final Object normalMode = normalVal;
            if (normalMode == null) return;

            XposedBridge.hookAllMethods(interactorCls, "isFolded", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(Boolean.FALSE);
                }
            });

            XposedBridge.hookAllMethods(interactorCls, "updateUiDisplayMode", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object res = param.getResult();
                    if (res == null || "COVER".equals(res.toString())) {
                        param.setResult(normalMode);
                        try {
                            Object flow = XposedHelpers.getObjectField(param.thisObject, "_uiDisplayMode");
                            if (flow != null) {
                                XposedHelpers.callMethod(flow, "setValue", normalMode);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            });

            // Also ensure SecQSPanelResourcePickHelper.getTargetPicker() never falls into COVER error
            Class<?> pickHelperCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.qs.panelresource.SecQSPanelResourcePickHelper", cl);
            if (pickHelperCls != null) {
                XposedBridge.hookAllMethods(pickHelperCls, "getTargetPicker", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object lazy = XposedHelpers.getObjectField(param.thisObject, "normalPicker$delegate");
                            if (lazy != null) {
                                Object picker = XposedHelpers.callMethod(lazy, "getValue");
                                if (picker != null) {
                                    param.setResult(picker);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }

            XposedBridge.log(TAG + "Hooked SecQsUiDisplayModeInteractor + SecQSPanelResourcePickHelper -> NORMAL (fixes missing stock CC tiles)");

            // ALSO fix One UI 8.5 Landscape Quick Panel tile collapse at 1040x908 (w520dp x h454dp):
            // In ORIENTATION_LANDSCAPE at 454dp height, Compose QS renders SecQuickSettingHeaderLandscape
            // (Power + Settings rail only) and clips/hides the entire tile grid!
            // Forcing ORIENTATION_PORTRAIT on SecQSPanelComposeRoot when the display is square-ish
            // (1040x908 / D0 mode) makes the full Stock Control Center tile grid render cleanly in ALL 4 rotations!
            Class<?> viewCls = XposedHelpers.findClassIfExists("android.view.View", cl);
            Class<?> composeRootCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.samsung.quicksetting.view.SecQSPanelComposeRoot", cl);
            if (viewCls != null && composeRootCls != null) {
                final Class<?> targetRootCls = composeRootCls;
                XC_MethodHook forcePortraitConfigHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (!targetRootCls.isInstance(param.thisObject)) return;
                            if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof Configuration)) return;
                            Configuration orig = (Configuration) param.args[0];
                            if (shouldForcePortraitForStockCc(orig)) {
                                param.args[0] = makePortraitConfigCopy(orig);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                };
                XposedBridge.hookAllMethods(viewCls, "dispatchConfigurationChanged", forcePortraitConfigHook);
                XposedBridge.hookAllMethods(composeRootCls, "onConfigurationChanged", forcePortraitConfigHook);

                // Also guard AndroidComposeView.onConfigurationChanged when inside SecQSPanelComposeRoot
                Class<?> acvCls = XposedHelpers.findClassIfExists(
                        "androidx.compose.ui.platform.AndroidComposeView", cl);
                if (acvCls != null) {
                    XposedBridge.hookAllMethods(acvCls, "onConfigurationChanged", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!(param.thisObject instanceof View)) return;
                                if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof Configuration)) return;
                                View v = (View) param.thisObject;
                                if (!isInsideSecQsComposeRoot(v, targetRootCls)) return;
                                Configuration orig = (Configuration) param.args[0];
                                if (shouldForcePortraitForStockCc(orig)) {
                                    param.args[0] = makePortraitConfigCopy(orig);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                }
                XposedBridge.log(TAG + "Hooked SecQSPanelComposeRoot/AndroidComposeView -> portrait config at 1040x908 (restores full Stock CC tiles in all rotations)");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookStockControlCenterDisplayMode error: " + t);
        }
    }

    private static boolean shouldForcePortraitForStockCc(Configuration cfg) {
        if (cfg == null) return false;
        if (cfg.orientation != Configuration.ORIENTATION_LANDSCAPE) return false;
        // Trigger whenever swapped D0 mode is active OR display is square-ish (e.g. 520dp x 454dp)
        if (sD0Active) return true;
        int w = cfg.screenWidthDp;
        int h = cfg.screenHeightDp;
        return w > 0 && h > 0 && w <= 600 && h <= 540;
    }

    private static Configuration makePortraitConfigCopy(Configuration orig) {
        Configuration copy = new Configuration(orig);
        copy.orientation = Configuration.ORIENTATION_PORTRAIT;
        if (copy.screenWidthDp > copy.screenHeightDp) {
            int maxDim = copy.screenWidthDp;
            copy.screenHeightDp = Math.max(copy.screenHeightDp, maxDim);
        }
        return copy;
    }

    private static boolean isInsideSecQsComposeRoot(View v, Class<?> composeRootCls) {
        if (v == null || composeRootCls == null) return false;
        Object cur = v;
        for (int depth = 0; depth < 6 && cur != null; depth++) {
            if (composeRootCls.isInstance(cur)) return true;
            if (cur instanceof View) {
                cur = ((View) cur).getParent();
            } else {
                break;
            }
        }
        return false;
    }

    private static void nudgeStockComposeRootPortraitConfig() {
        FrameLayout cr = sStockComposeRootRef.get();
        if (cr == null) return;
        try {
            Configuration cur = cr.getResources() != null ? cr.getResources().getConfiguration() : null;
            if (cur != null && shouldForcePortraitForStockCc(cur)) {
                cr.dispatchConfigurationChanged(makePortraitConfigCopy(cur));
            }
        } catch (Throwable ignored) {
        }
    }

    // =========================================================================
    // 0c. Visual-Only: Make Home Navigation Pill / Handle Completely Transparent
    //     on BOTH Display 0 and Display 1 (zero change to gesture function,
    //     hit areas, insets, swipe-up Home/Recents, or left/right quick-switch!)
    // =========================================================================
    private static void hookTransparentHomeNavigation(ClassLoader cl) {
        XC_MethodHook skipDrawHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setResult(null);
            }
        };

        String[] handleViewClasses = new String[] {
                "com.android.systemui.navigationbar.gestural.NavigationHandle",
                "com.android.systemui.navigationbar.gestural.NavigationHintHandle",
                "com.android.systemui.navigationbar.gestural.QuickswitchOrientedNavHandle"
        };
        int hookedCount = 0;
        for (String clsName : handleViewClasses) {
            try {
                Class<?> c = XposedHelpers.findClassIfExists(clsName, cl);
                if (c != null) {
                    XposedBridge.hookAllMethods(c, "onDraw", skipDrawHook);
                    XposedBridge.hookAllMethods(c, "draw", skipDrawHook);
                    hookedCount++;
                }
            } catch (Throwable ignored) {
            }
        }

        try {
            Class<?> hintDrCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.navigationbar.gestural.GestureHintDrawable", cl);
            if (hintDrCls != null) {
                XposedBridge.hookAllMethods(hintDrCls, "draw", skipDrawHook);
                hookedCount++;
            }
        } catch (Throwable ignored) {
        }

        // Also make NavigationBarView (and SamsungNavigationBarView) 100% visually transparent
        // via alpha=0f while keeping View.VISIBLE, insets, bounds & gesture handling 100% intact!
        String[] navBarClasses = new String[] {
                "com.android.systemui.navigationbar.views.NavigationBarView",
                "com.android.systemui.navigationbar.views.SamsungNavigationBarView",
                "com.android.systemui.navigationbar.views.NavigationBarFrame"
        };
        for (String clsName : navBarClasses) {
            try {
                final Class<?> navCls = XposedHelpers.findClassIfExists(clsName, cl);
                if (navCls != null) {
                    XC_MethodHook zeroAlphaHook = new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (param.thisObject instanceof View) {
                                    View v = (View) param.thisObject;
                                    v.setBackgroundColor(Color.TRANSPARENT);
                                    if (v.getAlpha() != 0f) {
                                        v.setAlpha(0f);
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    };
                    try { XposedBridge.hookAllMethods(navCls, "onAttachedToWindow", zeroAlphaHook); } catch (Throwable ignored) {}
                    try { XposedBridge.hookAllMethods(navCls, "onFinishInflate", zeroAlphaHook); } catch (Throwable ignored) {}
                    try { XposedBridge.hookAllMethods(navCls, "onLayout", zeroAlphaHook); } catch (Throwable ignored) {}
                    try {
                        XposedBridge.hookAllMethods(navCls, "setBackground", new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (param.args != null && param.args.length >= 1) {
                                    param.args[0] = null;
                                }
                            }
                        });
                    } catch (Throwable ignored) {}
                    hookedCount++;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            final Class<?> navBaseCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.navigationbar.views.NavigationBarView", cl);
            Class<?> viewCls = XposedHelpers.findClassIfExists("android.view.View", cl);
            if (navBaseCls != null && viewCls != null) {
                XposedBridge.hookAllMethods(viewCls, "setAlpha", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (navBaseCls.isInstance(param.thisObject)
                                && param.args != null && param.args.length >= 1) {
                            param.args[0] = Float.valueOf(0f);
                        }
                    }
                });
            }
        } catch (Throwable ignored) {
        }

        XposedBridge.log(TAG + "Hooked " + hookedCount + " home-navigation visual classes -> 100% transparent on D0 + D1 (function unchanged)");
    }

    // =========================================================================
    // 0d. Remove the "Arrow in a Box" Buttons on the Home Bar / Notch:
    //     1) CoverLauncherAppCompatUIWindowManager / CoverLauncherAppCompatUILayout
    //        (Samsung Cover Screen square box with diagonal expand arrows `[⤢]`)
    //     2) UserAspectRatioSettingsWindowManager / UserAspectRatioSettingsLayout
    //        & MultiTaskingAppCompatUILayout (aspect-ratio / restart arrow-in-box)
    //     3) RotationButtonController / FloatingRotationButton
    //        (curved rotation-suggestion arrow in a box on the bottom corner/notch)
    // =========================================================================
    private static void hookRemoveNotchArrowInBoxButtons(ClassLoader cl) {
        int hooked = 0;
        XC_MethodHook returnFalse = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setResult(Boolean.FALSE);
            }
        };
        XC_MethodHook skipCall = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setResult(null);
            }
        };
        XC_MethodHook forceGoneView = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.thisObject instanceof View) {
                    View v = (View) param.thisObject;
                    v.setVisibility(View.GONE);
                    v.setAlpha(0f);
                }
            }
        };

        // 1. Samsung Cover Screen CompatUI aspect-ratio box `[⤢]` on the notch
        try {
            Class<?> clWm = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.compatui.coverlauncher.CoverLauncherAppCompatUIWindowManager", cl);
            if (clWm != null) {
                try { XposedBridge.hookAllMethods(clWm, "eligibleToShowLayout", returnFalse); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(clWm, "createLayout", skipCall); } catch (Throwable ignored) {}
                hooked++;
            }
            Class<?> clLay = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.compatui.coverlauncher.CoverLauncherAppCompatUILayout", cl);
            if (clLay != null) {
                try { XposedBridge.hookAllMethods(clLay, "setButtonVisibility", skipCall); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(clLay, "refreshButtonVisibility", forceGoneView); } catch (Throwable ignored) {}
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        // 2. Android / Samsung UserAspectRatio & MultiTasking CompatUI arrow-in-box buttons
        try {
            Class<?> uarWm = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.compatui.UserAspectRatioSettingsWindowManager", cl);
            if (uarWm != null) {
                try { XposedBridge.hookAllMethods(uarWm, "eligibleToShowLayout", returnFalse); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(uarWm, "shouldShowUserAspectRatioSettingsButton", returnFalse); } catch (Throwable ignored) {}
                hooked++;
            }
            Class<?> uarLay = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.compatui.UserAspectRatioSettingsLayout", cl);
            if (uarLay != null) {
                try { XposedBridge.hookAllMethods(uarLay, "setViewVisibility", skipCall); } catch (Throwable ignored) {}
                hooked++;
            }
            Class<?> mtLay = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.compatui.MultiTaskingAppCompatUILayout", cl);
            if (mtLay != null) {
                try { XposedBridge.hookAllMethods(mtLay, "setButtonVisibility", skipCall); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(mtLay, "refreshButtonVisibility", forceGoneView); } catch (Throwable ignored) {}
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        // 3. Floating Rotation-Suggestion Button (arrow in box on home bar corner)
        try {
            Class<?> rbc = XposedHelpers.findClassIfExists(
                    "com.android.systemui.shared.rotation.RotationButtonController", cl);
            if (rbc != null) {
                try { XposedBridge.hookAllMethods(rbc, "canShowRotationButton", returnFalse); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(rbc, "showAndLogRotationSuggestion", skipCall); } catch (Throwable ignored) {}
                try {
                    XposedBridge.hookAllMethods(rbc, "setRotateSuggestionButtonState", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args != null && param.args.length >= 1 && param.args[0] instanceof Boolean) {
                                if (((Boolean) param.args[0]).booleanValue()) {
                                    param.args[0] = Boolean.FALSE;
                                }
                            }
                        }
                    });
                } catch (Throwable ignored) {}
                hooked++;
            }
            Class<?> frbView = XposedHelpers.findClassIfExists(
                    "com.android.systemui.shared.rotation.FloatingRotationButtonView", cl);
            if (frbView != null) {
                try { XposedBridge.hookAllMethods(frbView, "onWindowVisibilityChanged", forceGoneView); } catch (Throwable ignored) {}
                try { XposedBridge.hookAllMethods(frbView, "onMeasure", forceGoneView); } catch (Throwable ignored) {}
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        XposedBridge.log(TAG + "Hooked " + hooked + " arrow-in-box notch/compat/rotation-suggestion classes -> permanently suppressed");
    }

    // =========================================================================
    // 1. Cover Screen (Display 1) Control Center round top button
    // =========================================================================
    private static void hookCoverControlCenterHeader(ClassLoader cl) {
        try {
            Class<?> headerCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.phone.SubScreenQuickPanelHeader", cl);
            if (headerCls == null) {
                XposedBridge.log(TAG + "SubScreenQuickPanelHeader not found");
                return;
            }
            XC_MethodHook attachHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        final ViewGroup header = (ViewGroup) param.thisObject;
                        ensureControllerInit(header.getContext());
                        header.post(new Runnable() {
                            @Override
                            public void run() {
                                ensureCoverHeaderButton(header);
                            }
                        });
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "Cover header hook error: " + t);
                    }
                }
            };
            XposedHelpers.findAndHookMethod(headerCls, "onFinishInflate", attachHook);
            try {
                XposedBridge.hookAllMethods(headerCls, "onAttachedToWindow", attachHook);
            } catch (Throwable ignored) {
            }
            XposedBridge.log(TAG + "Hooked SubScreenQuickPanelHeader (D1 round top swap button)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SubScreenQuickPanelHeader: " + t);
        }
    }

    private static void ensureCoverHeaderButton(ViewGroup header) {
        if (header == null) return;
        Context ctx = header.getContext();
        if (ctx == null) return;

        LinearLayout rightContainer = findCoverRightContainer(header);
        if (rightContainer == null) return;

        int btnPx = dp(ctx, 42);
        int btnPad = Math.max(dp(ctx, 7), Math.round(btnPx * 0.22f));

        View refBtn = header.findViewWithTag("coversplit_cc_settings_btn");
        if (refBtn == null) refBtn = header.findViewWithTag("coversplit_cc_edit_btn");
        if (refBtn != null && refBtn.getLayoutParams() != null && refBtn.getLayoutParams().width > 0) {
            btnPx = refBtn.getLayoutParams().width;
            btnPad = refBtn.getPaddingLeft() > 0
                    ? refBtn.getPaddingLeft()
                    : Math.max(dp(ctx, 7), Math.round(btnPx * 0.22f));
        }

        View existing = header.findViewWithTag(TAG_COVER_BTN);
        if (existing instanceof ImageView) {
            ImageView iv = (ImageView) existing;
            sCoverBtnRef = new WeakReference<>(iv);
            iv.setPadding(btnPad, btnPad, btnPad, btnPad);
            ViewGroup.LayoutParams lp = iv.getLayoutParams();
            if (lp != null && (lp.width != btnPx || lp.height != btnPx)) {
                lp.width = btnPx;
                lp.height = btnPx;
                iv.setLayoutParams(lp);
            }
            styleRoundButton(iv, ctx, sPersistedD0Mode || sD0Active);
            return;
        }

        final ImageView btn = new ImageView(ctx);
        btn.setTag(TAG_COVER_BTN);
        btn.setContentDescription("Swap Display D0 / D1");
        btn.setScaleType(ImageView.ScaleType.FIT_XY);
        btn.setPadding(btnPad, btnPad, btnPad, btnPad);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setLongClickable(true);
        styleRoundButton(btn, ctx, sPersistedD0Mode || sD0Active);

        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hapticTick(v);
                collapseSubscreenPanel();
                final Context c = v.getContext();
                Handler h = getMainHandler();
                if (h != null) {
                    h.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            userToggleSwap(c);
                        }
                    }, 90L);
                } else {
                    userToggleSwap(c);
                }
            }
        });
        btn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                hapticLong(v);
                toggleAspectMode(v.getContext());
                return true;
            }
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(btnPx, btnPx);
        lp.setMarginStart(dp(ctx, 8));
        lp.gravity = Gravity.CENTER_VERTICAL;

        int insertIdx = rightContainer.getChildCount();
        for (int i = 0; i < rightContainer.getChildCount(); i++) {
            Object t = rightContainer.getChildAt(i).getTag();
            if ("coversplit_cc_cutout_shift_btn".equals(t)
                    || "coversplit_cc_settings_btn".equals(t)
                    || "coversplit_cc_edit_btn".equals(t)) {
                insertIdx = i;
                break;
            }
        }
        rightContainer.addView(btn, insertIdx, lp);
        sCoverBtnRef = new WeakReference<>(btn);
        XposedBridge.log(TAG + "Attached D1 Control Center round top button (size=" + btnPx + "px)");
    }

    private static LinearLayout findCoverRightContainer(ViewGroup header) {
        if (header.getChildCount() > 0 && header.getChildAt(0) instanceof LinearLayout) {
            LinearLayout innerRow = (LinearLayout) header.getChildAt(0);
            if (innerRow.getChildCount() >= 2
                    && innerRow.getChildAt(innerRow.getChildCount() - 1) instanceof LinearLayout) {
                return (LinearLayout) innerRow.getChildAt(innerRow.getChildCount() - 1);
            }
        }
        return null;
    }

    // =========================================================================
    // 2. Separate Dedicated Swap-Back Button inside Stock Control Center
    //    (One UI 8.5 SecQSPanelComposeRoot — appears ONLY inside stock CC!)
    // =========================================================================
    private static void hookStockComposeControlCenter(ClassLoader cl) {
        try {
            Class<?> composeRootCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.samsung.quicksetting.view.SecQSPanelComposeRoot", cl);
            if (composeRootCls == null) {
                XposedBridge.log(TAG + "SecQSPanelComposeRoot not found");
                return;
            }
            XC_MethodHook hook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!(param.thisObject instanceof FrameLayout)) return;
                        final FrameLayout root = (FrameLayout) param.thisObject;
                        ensureControllerInit(root.getContext());
                        sStockComposeRootRef = new WeakReference<>(root);
                        root.post(new Runnable() {
                            @Override
                            public void run() {
                                ensureStockControlCenterSeparateButton(root);
                            }
                        });
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "SecQSPanelComposeRoot hook error: " + t);
                    }
                }
            };
            XposedBridge.hookAllConstructors(composeRootCls, hook);
            try { XposedBridge.hookAllMethods(composeRootCls, "onAttachedToWindow", hook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(composeRootCls, "setVisibility", hook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(composeRootCls, "onConfigurationChanged", hook); } catch (Throwable ignored) {}
            XposedBridge.log(TAG + "Hooked SecQSPanelComposeRoot (separate swap-back button in stock CC)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SecQSPanelComposeRoot: " + t);
        }
    }

    private static void ensureStockControlCenterSeparateButton(FrameLayout composeRoot) {
        if (composeRoot == null) return;
        Context ctx = composeRoot.getContext();
        if (ctx == null) return;

        View existing = composeRoot.findViewWithTag(TAG_STOCK_CC_BTN);
        if (existing != null) {
            existing.setVisibility(View.VISIBLE);
            existing.bringToFront();
            return;
        }

        // Crisp separate OLED pill button ("⇄ D1") placed cleanly at top-left of stock Control Center
        // (opposite Samsung's Power / Edit / Settings buttons on the top-right — never overlaps anything!)
        final LinearLayout pill = new LinearLayout(ctx);
        pill.setTag(TAG_STOCK_CC_BTN);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setClickable(true);
        pill.setFocusable(true);
        pill.setLongClickable(true);
        pill.setContentDescription("Swap Back to Cover Screen (D1)");
        pill.setPadding(dp(ctx, 12), dp(ctx, 7), dp(ctx, 14), dp(ctx, 7));

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(ctx, 20));
        bg.setColor(0xE6FFFFFF); // Crisp high-contrast white pill inside dark Control Center
        bg.setStroke(Math.max(1, dp(ctx, 1)), 0xFFFFFFFF);
        pill.setBackground(bg);
        try {
            pill.setElevation(dp(ctx, 8));
            pill.setTranslationZ(dp(ctx, 8));
        } catch (Throwable ignored) {
        }

        ImageView icon = new ImageView(ctx);
        int iconPx = dp(ctx, 18);
        icon.setScaleType(ImageView.ScaleType.FIT_XY);
        icon.setImageDrawable(new SwapDisplayDrawable(0xFF000000, getDensity(ctx), iconPx));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconPx, iconPx);
        iconLp.setMarginEnd(dp(ctx, 6));
        pill.addView(icon, iconLp);

        TextView label = new TextView(ctx);
        label.setText("D1");
        label.setTextColor(0xFF000000);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setIncludeFontPadding(false);
        pill.addView(label);

        pill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hapticTick(v);
                collapseStockShade();
                final Context c = v.getContext();
                Handler h = getMainHandler();
                if (h != null) {
                    h.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            userToggleSwap(c);
                        }
                    }, 80L);
                } else {
                    userToggleSwap(c);
                }
            }
        });
        pill.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                hapticLong(v);
                toggleAspectMode(v.getContext());
                return true;
            }
        });

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        lp.topMargin = dp(ctx, 26);
        lp.setMarginEnd(dp(ctx, 176));
        composeRoot.addView(pill, lp);
        pill.bringToFront();
        XposedBridge.log(TAG + "Implanted separate '⇄ D1' button inside stock Control Center (SecQSPanelComposeRoot)");
    }

    private static void collapseStockShade() {
        try {
            Class<?> smCls = Class.forName("android.os.ServiceManager");
            Object binder = XposedHelpers.callStaticMethod(smCls, "getService", "statusbar");
            if (binder != null) {
                Class<?> stubCls = Class.forName("com.android.internal.statusbar.IStatusBarService$Stub");
                Object svc = XposedHelpers.callStaticMethod(stubCls, "asInterface", binder);
                if (svc != null) {
                    XposedHelpers.callMethod(svc, "collapsePanels");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void hookSubScreenPanelController(ClassLoader cl) {
        try {
            Class<?> ctrlCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.subscreen.SubScreenQuickPanelWindowController", cl);
            if (ctrlCls != null) {
                XposedBridge.hookAllConstructors(ctrlCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        sSubPanelCtrlRef = new WeakReference<>(param.thisObject);
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    private static void collapseSubscreenPanel() {
        Object ctrl = sSubPanelCtrlRef.get();
        if (ctrl == null) return;
        try {
            XposedHelpers.callMethod(ctrl, "collapsePanel");
        } catch (Throwable ignored) {
        }
    }

    /**
     * CRITICAL FIX FOR TOUCH STEALING ON DISPLAY 1:
     * While D0 mirror mode is active (`sD0Active == true`), Display 1's `[Gesture Monitor]`
     * channels (e.g. CoverSplit's `flippery-gestures`, Samsung's `quickpanel`, `edge-swipe`,
     * `extra-swipe-up`) would otherwise steal top/bottom/edge swipes from `SwapD0D1Mirror`,
     * canceling our touch stream and popping up D1's Cover Shade/Control Center over D0!
     *
     * Swallowing `displayId == 1` events ONLY on `[Gesture Monitor]` channels while `sD0Active`
     * gives 100% uninterrupted touch delivery to `SwapD0D1Mirror` -> Display 0, while keeping
     * Display 0's own gesture monitors working natively and restoring D1 gestures on exit.
     */
    private static void hookBlockD1GestureMonitors(ClassLoader cl) {
        try {
            Class<?> recvCls = XposedHelpers.findClassIfExists("android.view.InputEventReceiver", cl);
            if (recvCls != null) {
                XposedBridge.hookAllMethods(recvCls, "dispatchInputEvent", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!sD0Active) return;
                        try {
                            if (param.args == null || param.args.length < 2) return;
                            int seq = ((Integer) param.args[0]).intValue();
                            Object ev = param.args[1];
                            if (ev == null) return;
                            int dispId = ((Integer) XposedHelpers.callMethod(ev, "getDisplayId")).intValue();
                            Object ch = XposedHelpers.getObjectField(param.thisObject, "mInputChannel");
                            if (ch == null) return;
                            String name = (String) XposedHelpers.callMethod(ch, "getName");
                            if (name == null || !name.contains("[Gesture Monitor]")) return;
                            sMonitorChannelDisplay.put(name, Integer.valueOf(dispId));
                            // 1) Swallow ALL Display 1 gesture monitors while D0 active
                            // 2) On Display 0, swallow `edge-swipe` while One UI Launcher is foreground
                            //    so right-edge leftward swipes across the Home/App Grid are NEVER stolen
                            //    or canceled by EdgeBackGestureHandler!
                            boolean blockThis = (dispId == 1)
                                    || (dispId == 0 && sLauncherTopOnD0 && name.contains("edge-swipe"));
                            if (blockThis) {
                                // CRITICAL: Register seq in mSeqMap BEFORE finishInputEvent (exact AOSP
                                // dispatchInputEvent contract) so InputDispatcher ALWAYS receives immediate ACK
                                // and NEVER hits a 10s ANR timeout!
                                SparseIntArray seqMap = (SparseIntArray) XposedHelpers.getObjectField(param.thisObject, "mSeqMap");
                                int seqNum = ((Integer) XposedHelpers.callMethod(ev, "getSequenceNumber")).intValue();
                                if (seqMap != null) {
                                    seqMap.put(seqNum, seq);
                                }
                                XposedHelpers.callMethod(param.thisObject, "finishInputEvent", ev, Boolean.FALSE);
                                param.setResult(null);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }

            Class<?> monCls = XposedHelpers.findClassIfExists("android.view.InputMonitor", cl);
            if (monCls != null) {
                XposedBridge.hookAllMethods(monCls, "pilferPointers", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!sD0Active) return;
                        try {
                            Object ch = XposedHelpers.getObjectField(param.thisObject, "mInputChannel");
                            if (ch == null) return;
                            String name = (String) XposedHelpers.callMethod(ch, "getName");
                            if (name == null) return;
                            Integer lastDisp = sMonitorChannelDisplay.get(name);
                            if (name.contains("flippery") || (lastDisp != null && lastDisp.intValue() == 1)) {
                                param.setResult(null);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
            XposedBridge.log(TAG + "Hooked InputEventReceiver/InputMonitor (D1 gesture-monitor shield while D0 active)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookBlockD1GestureMonitors error: " + t);
        }
    }

    /**
     * Hook SystemUI's existing TaskStackChangeListeners$Impl so we get INSTANT task-stack
     * notifications (zero polling delay, zero onTouch Binder IPC!) for:
     *  (a) Updating `sLauncherTopOnD0` cleanly off the touch hot-path
     *  (b) Instant swap-back to D0 the millisecond Cover Camera exits on Display 1!
     */
    private static void hookTaskStackChanges(ClassLoader cl) {
        try {
            Class<?> implCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.shared.system.TaskStackChangeListeners$Impl", cl);
            if (implCls == null) return;
            XC_MethodHook onStackChanged = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Handler h = getMainHandler();
                    if (h != null) {
                        h.removeCallbacks(sTaskStackChangedRunnable);
                        h.postDelayed(sTaskStackChangedRunnable, 60L);
                    }
                }
            };
            try { XposedBridge.hookAllMethods(implCls, "onTaskStackChanged", onStackChanged); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(implCls, "onTaskMovedToFront", onStackChanged); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(implCls, "onTaskRemovalStarted", onStackChanged); } catch (Throwable ignored) {}
            XposedBridge.log(TAG + "Hooked TaskStackChangeListeners$Impl (instant Camera exit & D0 top-task tracking)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookTaskStackChanges error: " + t);
        }
    }

    private static final Runnable sTaskStackChangedRunnable = new Runnable() {
        @Override
        public void run() {
            Context ctx = sAppCtx;
            if (ctx == null) return;
            if (sD0Active) {
                String top0 = getTopVisiblePackageOnDisplay(ctx, 0);
                sLauncherTopOnD0 = LAUNCHER_PKG.equals(top0);
                if (SAMSUNG_CAMERA_PKG.equals(top0)) {
                    handoffCameraToCoverDisplay(true);
                }
            } else if (sPausedForCamera) {
                handleCameraActivityCheck();
            }
        }
    };

    // =========================================================================
    // 3. System Services Init, Reversed Stock CC/Noti, Persistence & Receivers
    // =========================================================================
    private static synchronized void ensureControllerInit(Context ctx) {
        if (sInitialized || ctx == null) return;
        sInitialized = true;
        sAppCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;

        // Clear live active flag on fresh SystemUI startup
        setSecureInt(sAppCtx, SETTING_SWAP_ACTIVE, 0);
        sPersistedD0Mode = getSecureInt(sAppCtx, SETTING_PERSISTED_MODE, 0) != 0;
        sFillCoverMode = getSecureInt(sAppCtx, SETTING_FILL_COVER, 1) != 0;

        // If SystemUI died while D0 mode was active, make sure coversplit_d1_as_d0 isn't left stuck at 0
        if (!sPersistedD0Mode) {
            restoreCoverPrimaryDisplayRouting(sAppCtx);
        }

        // Apply reversed stock Control Center / Notification sides (Left=Control Center, Right=Noti)
        ensureReversedStockQuickPanel(sAppCtx);

        try {
            sDsm = sAppCtx.getSystemService("device_state");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "DeviceStateManager lookup error: " + t);
        }

        try {
            Class<?> wmgCls = Class.forName("android.view.WindowManagerGlobal");
            sWmService = XposedHelpers.callStaticMethod(wmgCls, "getWindowManagerService");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "WindowManagerService lookup error: " + t);
        }

        try {
            Class<?> imgCls = Class.forName("android.hardware.input.InputManagerGlobal");
            sInputMgrGlobal = XposedHelpers.callStaticMethod(imgCls, "getInstance");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "InputManagerGlobal lookup error: " + t);
        }

        // Start Unified Global Force-Rotate Controller (D0 + D1, clears any stale fixedToUserRotation=2)
        GlobalForceRotateController.setOnRotationAppliedCallback(new Runnable() {
            @Override
            public void run() {
                if (sD0Active) {
                    refreshNotchRectGeometry();
                    updateOverlayNotchLayout();
                    updateMirrorTransform();
                    emitTouchPortState(true);
                    Handler mh = getMainHandler();
                    if (mh != null) {
                        mh.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (sD0Active) {
                                    refreshNotchRectGeometry();
                                    updateOverlayNotchLayout();
                                    updateMirrorTransform();
                                    nudgeStockComposeRootPortraitConfig();
                                }
                            }
                        }, 220L);
                    }
                }
            }
        });
        GlobalForceRotateController.ensureStarted(sAppCtx);
        emitTouchPortState(false); // Always release touch_port on fresh SystemUI startup
        registerCameraAvailabilityWatcher(sAppCtx);
        registerCutoutSettingsObserver(sAppCtx);

        try {
            BroadcastReceiver rx = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null) return;
                    String action = intent.getAction();
                    if (ACTION_TOGGLE.equals(action)) {
                        userToggleSwap(sAppCtx);
                    } else if (ACTION_RESET.equals(action)) {
                        userDisableSwap("reset broadcast");
                    } else if (ACTION_ASPECT.equals(action)) {
                        toggleAspectMode(sAppCtx);
                    } else if (ACTION_ENSURE.equals(action)) {
                        runAutoCheck("ensure broadcast");
                    } else if (ACTION_ROTATE_TOGGLE.equals(action)) {
                        GlobalForceRotateController.setGlobalForceRotate(
                                !GlobalForceRotateController.isGlobalRotateEnabled(), -1, "broadcast");
                    } else if (ACTION_ROTATE_SET.equals(action)) {
                        boolean en = intent.getBooleanExtra("enabled", true);
                        int angle = intent.getIntExtra("angle", -1);
                        GlobalForceRotateController.setGlobalForceRotate(en, angle, "broadcast");
                    } else if (ACTION_CAMERA_HANDOFF.equals(action)) {
                        if (sD0Active || sPersistedD0Mode) {
                            handoffCameraToCoverDisplay(false);
                        }
                    } else if (ACTION_NAV_BTN.equals(action)) {
                        int btn = intent.getIntExtra("btn", -1);
                        if (btn == 0) {
                            injectKeyToDisplay0(KeyEvent.KEYCODE_BACK);
                        } else if (btn == 1) {
                            goHomeOnDisplay0();
                        } else if (btn == 2) {
                            openRecentsOnDisplay0();
                        }
                    } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                        // Ignore synthetic `device_folded` sleep pulse triggered during swap-back to D1!
                        if (isSwapLockSuppressed()) {
                            wakeDisplay1();
                        } else {
                            GlobalForceRotateController.onKeyguardOrScreenChanged(Boolean.TRUE, "ACTION_SCREEN_OFF");
                            if (sD0Active || sUsedBaseOverride || sUsedStateRequest) {
                                pauseD0ForSleep("screen off");
                            }
                        }
                    } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
                        GlobalForceRotateController.onKeyguardOrScreenChanged(Boolean.FALSE, "ACTION_USER_PRESENT");
                        if (sPersistedD0Mode) {
                            scheduleRestoreCheck(180L);
                        }
                    } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                        GlobalForceRotateController.onKeyguardOrScreenChanged(null, "ACTION_SCREEN_ON");
                        if (sPersistedD0Mode) {
                            scheduleRestoreCheck(450L);
                        }
                    }
                }
            };
            IntentFilter f = new IntentFilter();
            f.addAction(ACTION_TOGGLE);
            f.addAction(ACTION_RESET);
            f.addAction(ACTION_ASPECT);
            f.addAction(ACTION_ENSURE);
            f.addAction(ACTION_ROTATE_TOGGLE);
            f.addAction(ACTION_ROTATE_SET);
            f.addAction(ACTION_CAMERA_HANDOFF);
            f.addAction(ACTION_NAV_BTN);
            f.addAction(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_USER_PRESENT);
            try {
                XposedHelpers.callMethod(sAppCtx, "registerReceiver", rx, f, Integer.valueOf(RECEIVER_EXPORTED_FLAG));
            } catch (Throwable ignored) {
                sAppCtx.registerReceiver(rx, f);
            }
            XposedBridge.log(TAG + "Initialized v4.0 (persistedD0=" + sPersistedD0Mode
                    + ", fillCover=" + sFillCoverMode + ", splitReversed=1)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "BroadcastReceiver register error: " + t);
        }

        if (sPersistedD0Mode) {
            scheduleRestoreCheck(1500L);
            startAutoCheckLoop();
        }
    }

    private static void ensureReversedStockQuickPanel(Context ctx) {
        if (ctx == null) return;
        try {
            if (getSecureInt(ctx, KEY_SPLIT_QUICK_PANEL, -1) != 1) {
                setSecureInt(ctx, KEY_SPLIT_QUICK_PANEL, 1);
            }
            if (getSecureInt(ctx, KEY_SPLIT_QUICK_PANEL_REVERSED, -1) != 1) {
                setSecureInt(ctx, KEY_SPLIT_QUICK_PANEL_REVERSED, 1);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * CRITICAL FIX FOR "NONE OF THE APPS OPENED":
     * CoverSplit's CoverPrimaryDisplay (`coversplit_d1_as_d0=1`) checks `d0.state != STATE_ON`
     * in system_server and redirects EVERY Display 0 activity launch to Display 1 (hidden behind
     * our mirror overlay!). Because dead Panel 0 (`SDC_000000`) can report `state=OFF` even while
     * `committedState=ON` in DUAL mode, we pause `coversplit_d1_as_d0=0` while D0 mode is active
     * and cleanly restore it on exit!
     */
    private static void pauseCoverPrimaryDisplayRouting(Context ctx) {
        if (ctx == null) return;
        try {
            int cur = getGlobalInt(ctx, KEY_D1_AS_D0, 1);
            if (cur != 0) {
                setSecureInt(ctx, SETTING_SAVED_D1_AS_D0, cur);
                setGlobalInt(ctx, KEY_D1_AS_D0, 0);
                XposedBridge.log(TAG + "Paused coversplit_d1_as_d0 (1 -> 0) so apps open natively on Display 0");
            }
            // Also pause CoverSplit's D1 CoverImeHideButton while D0 is active so it NEVER floats
            // over our bottom-left 3-button cutout nav bar!
            int curIme = getGlobalInt(ctx, KEY_IME_HIDE_BTN, 1);
            if (curIme != 0) {
                setSecureInt(ctx, SETTING_SAVED_IME_HIDE, curIme);
                setGlobalInt(ctx, KEY_IME_HIDE_BTN, 0);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "pauseCoverPrimaryDisplayRouting error: " + t);
        }
    }

    private static void restoreCoverPrimaryDisplayRouting(Context ctx) {
        if (ctx == null) return;
        try {
            int saved = getSecureInt(ctx, SETTING_SAVED_D1_AS_D0, 1);
            int target = saved != 0 ? 1 : 0;
            if (getGlobalInt(ctx, KEY_D1_AS_D0, 1) != target) {
                setGlobalInt(ctx, KEY_D1_AS_D0, target);
                XposedBridge.log(TAG + "Restored coversplit_d1_as_d0 -> " + target);
            }
            int savedIme = getSecureInt(ctx, SETTING_SAVED_IME_HIDE, 1);
            int targetIme = savedIme != 0 ? 1 : 0;
            if (getGlobalInt(ctx, KEY_IME_HIDE_BTN, 1) != targetIme) {
                setGlobalInt(ctx, KEY_IME_HIDE_BTN, targetIme);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "restoreCoverPrimaryDisplayRouting error: " + t);
        }
    }

    private static void registerCutoutSettingsObserver(Context ctx) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            Handler h = getMainHandler();
            if (cr == null || h == null) return;
            ContentObserver obs = new ContentObserver(h) {
                @Override
                public void onChange(boolean selfChange) {
                    if (sD0Active) {
                        refreshNotchRectGeometry();
                        applyD0SizeAndDensity();
                        updateOverlayNotchLayout();
                        emitTouchPortState(true);
                        Handler mh = getMainHandler();
                        if (mh != null) {
                            mh.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    updateMirrorTransform();
                                }
                            }, 200L);
                        }
                    }
                }
            };
            Uri u1 = Settings.Global.getUriFor(KEY_CUTOUT_RECT_APPS);
            Uri u2 = Settings.Global.getUriFor(KEY_GLOBAL_CUTOUT_SHIFT);
            Uri u3 = Settings.Global.getUriFor(KEY_TOUCH_LOCKED);
            if (u1 != null) cr.registerContentObserver(u1, false, obs);
            if (u2 != null) cr.registerContentObserver(u2, false, obs);
            if (u3 != null) cr.registerContentObserver(u3, false, obs);
        } catch (Throwable ignored) {
        }
    }

    private static void emitTouchPortState(boolean enable) {
        if (!enable || !sD0Active || !isDeviceInteractiveAndUnlocked()) {
            XposedBridge.log(TAG + "TOUCH_PORT=0");
            return;
        }
        Context ctx = sAppCtx;
        if (ctx != null && getGlobalInt(ctx, KEY_TOUCH_LOCKED, 0) != 0) {
            // Respect Flippery Touch Lock (hold volume buttons to lock touch)
            XposedBridge.log(TAG + "TOUCH_PORT=0");
            return;
        }
        boolean isRot90 = (sD1Rotation == 1 || sD1Rotation == 3);
        int natW = isRot90 ? sD1FullH : sD1FullW;
        int natH = isRot90 ? sD1FullW : sD1FullH;
        if (natW < 200) natW = 1040;
        if (natH < 200) natH = 1000;
        XposedBridge.log(TAG + "TOUCH_PORT=1 rot=" + (sD1Rotation & 3)
                + " fw=" + natW + " fh=" + natH
                + " notch=" + Math.max(0, sNotchPx)
                + " pocket=" + Math.max(100, sNavPocketLen));
    }

    private static boolean isTouchPortActive() {
        java.io.FileInputStream fis = null;
        try {
            fis = new java.io.FileInputStream("/dev/.d0d1swap_touch_port_active");
            int b = fis.read();
            return b == '1';
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (fis != null) {
                try { fis.close(); } catch (Throwable ignored) {}
            }
        }
    }

    // =========================================================================
    // 4. User Intent Controls (Persist Mode) & Auto-Check Self-Heal Loop
    // =========================================================================
    private static void userToggleSwap(Context ctx) {
        ensureControllerInit(ctx);
        runOnMain(new Runnable() {
            @Override
            public void run() {
                sPausedForCamera = false;
                if (sD0Active || sPersistedD0Mode) {
                    sPersistedD0Mode = false;
                    setSecureInt(sAppCtx, SETTING_PERSISTED_MODE, 0);
                    stopAutoCheckLoop();
                    exitD0ModeOnMain("user swapped back to D1", false, false, false, true);
                } else {
                    sPersistedD0Mode = true;
                    setSecureInt(sAppCtx, SETTING_PERSISTED_MODE, 1);
                    enterD0Mode();
                    startAutoCheckLoop();
                }
            }
        });
    }

    private static void userDisableSwap(final String reason) {
        runOnMain(new Runnable() {
            @Override
            public void run() {
                sPausedForCamera = false;
                sPersistedD0Mode = false;
                setSecureInt(sAppCtx, SETTING_PERSISTED_MODE, 0);
                stopAutoCheckLoop();
                exitD0ModeOnMain(reason, false, false, false, true);
            }
        });
    }

    private static void pauseD0ForSleep(final String reason) {
        runOnMain(new Runnable() {
            @Override
            public void run() {
                exitD0ModeOnMain("paused (" + reason + "), persisted=" + sPersistedD0Mode, false);
            }
        });
    }

    private static void scheduleRestoreCheck(long delayMs) {
        Handler h = getMainHandler();
        if (h == null) return;
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                runAutoCheck("wake/boot restore");
            }
        }, delayMs);
    }

    private static void startAutoCheckLoop() {
        Handler h = getMainHandler();
        if (h == null || sAutoCheckScheduled) return;
        sAutoCheckScheduled = true;
        sAutoCheckRunnable = new Runnable() {
            @Override
            public void run() {
                if (!sPersistedD0Mode) {
                    sAutoCheckScheduled = false;
                    return;
                }
                runAutoCheck("periodic");
                Handler mh = getMainHandler();
                if (mh != null && sPersistedD0Mode) {
                    mh.postDelayed(this, AUTO_CHECK_INTERVAL_MS);
                } else {
                    sAutoCheckScheduled = false;
                }
            }
        };
        h.postDelayed(sAutoCheckRunnable, AUTO_CHECK_INTERVAL_MS);
    }

    private static void stopAutoCheckLoop() {
        Handler h = getMainHandler();
        if (h != null && sAutoCheckRunnable != null) {
            h.removeCallbacks(sAutoCheckRunnable);
        }
        sAutoCheckScheduled = false;
    }

    private static boolean isDeviceInteractiveAndUnlocked() {
        Context ctx = sAppCtx;
        if (ctx == null) return false;
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) return false;
            KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked()) return false;
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            Display d1 = dm != null ? dm.getDisplay(1) : null;
            return d1 != null && d1.getState() == Display.STATE_ON;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void runAutoCheck(final String trigger) {
        runOnMain(new Runnable() {
            @Override
            public void run() {
                Context ctx = sAppCtx;
                if (ctx == null) return;

                boolean persisted = getSecureInt(ctx, SETTING_PERSISTED_MODE, 0) != 0;
                sPersistedD0Mode = persisted;

                // Keep reversed stock Control Center / Noti & separate button intact
                ensureReversedStockQuickPanel(ctx);
                FrameLayout cr = sStockComposeRootRef.get();
                if (cr != null) {
                    ensureStockControlCenterSeparateButton(cr);
                }

                if (!persisted) {
                    if (sD0Active) {
                        exitD0ModeOnMain("auto-check: persisted mode is 0", false);
                    } else {
                        restoreCoverPrimaryDisplayRouting(ctx);
                    }
                    stopAutoCheckLoop();
                    return;
                }

                if (!isDeviceInteractiveAndUnlocked()) {
                    return;
                }

                // If Samsung Camera is actively foreground on Display 1 (or Display 0), handle cleanly
                if (sPausedForCamera) {
                    long elapsed = SystemClock.uptimeMillis() - sCameraHandoffAtMs;
                    boolean camOnD1 = isCameraTopOnDisplay1(ctx);
                    if (camOnD1) {
                        sCameraSeenForegroundOnD1 = true;
                        GlobalForceRotateController.setCameraLockActive(true);
                        return;
                    }
                    if (!sCameraSeenForegroundOnD1 && elapsed < 3500L) {
                        // Still cold-starting Cover Camera on Display 1
                        GlobalForceRotateController.setCameraLockActive(true);
                        return;
                    }
                    // Cover Camera has exited! Restore swapped D0 mode immediately!
                    sPausedForCamera = false;
                    sCameraSeenForegroundOnD1 = false;
                    GlobalForceRotateController.setCameraLockActive(false);
                    XposedBridge.log(TAG + "Auto-check: Cover Camera exited -> restoring swapped D0 mode");
                } else if (sD0Active && SAMSUNG_CAMERA_PKG.equals(getTopVisiblePackageOnDisplay(ctx, 0))) {
                    handoffCameraToCoverDisplay(true);
                    return;
                } else if (!sD0Active && isCameraTopOnDisplay1(ctx)) {
                    sPausedForCamera = true;
                    sCameraSeenForegroundOnD1 = true;
                    GlobalForceRotateController.setCameraLockActive(true);
                    scheduleCameraExitPoll();
                    return;
                }

                startAutoCheckLoop();

                if (!sD0Active) {
                    XposedBridge.log(TAG + "Auto-check (" + trigger + "): restoring persisted D0 mode");
                    enterD0Mode();
                    return;
                }

                // Verify live health & self-heal any drift
                try {
                    // Always keep coversplit_d1_as_d0=0 while D0 mode is active so apps NEVER vanish to D1
                    if (getGlobalInt(ctx, KEY_D1_AS_D0, 0) != 0) {
                        setGlobalInt(ctx, KEY_D1_AS_D0, 0);
                        XposedBridge.log(TAG + "Auto-check: re-paused coversplit_d1_as_d0 -> 0");
                    }

                    DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
                    Display d1 = dm != null ? dm.getDisplay(1) : null;
                    Display d0 = dm != null ? dm.getDisplay(0) : null;
                    int st1 = d1 != null ? d1.getState() : -1;
                    int st0 = d0 != null ? d0.getState() : -1;

                    if (st1 != Display.STATE_ON) {
                        pauseD0ForSleep("auto-check: D1 not ON");
                        return;
                    }
                    if (st0 != Display.STATE_ON) {
                        activateDualState();
                        wakeDisplay0();
                    }
                    GlobalForceRotateController.verifyAndHealHealth();
                    refreshNotchRectGeometry();
                    if (sFillCoverMode && d0 != null) {
                        Point p0 = new Point();
                        d0.getRealSize(p0);
                        boolean matchDirect = Math.abs(p0.x - sNaturalSafeW) <= 4 && Math.abs(p0.y - sNaturalSafeH) <= 4;
                        boolean matchTransposed = Math.abs(p0.x - sNaturalSafeH) <= 4 && Math.abs(p0.y - sNaturalSafeW) <= 4;
                        if (!matchDirect && !matchTransposed) {
                            XposedBridge.log(TAG + "Auto-check: D0 size drifted (" + p0.x + "x" + p0.y
                                    + " != " + sNaturalSafeW + "x" + sNaturalSafeH + ") -> fixing");
                            applyD0SizeAndDensity();
                        }
                    }
                    if (sOverlayRoot == null || !sOverlayRoot.isAttachedToWindow()) {
                        if (d1 != null) showMirrorOverlayOnD1(ctx, d1);
                    } else if (!isMirrorValid()) {
                        attachMirrorSurface();
                    } else {
                        updateOverlayNotchLayout();
                        updateMirrorTransform();
                    }
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "Auto-check error: " + t);
                }
            }
        });
    }

    // =========================================================================
    // 5. Notch Rectangle Rule & Bottom-Left Cutout Computation
    // =========================================================================
    private static boolean isNotchRectEnabled(Context ctx) {
        if (ctx == null) return true;
        try {
            ContentResolver cr = ctx.getContentResolver();
            int apps = Settings.Global.getInt(cr, KEY_CUTOUT_RECT_APPS, 1);
            int global = Settings.Global.getInt(cr, KEY_GLOBAL_CUTOUT_SHIFT, 1);
            return apps != 0 || global != 0;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static void refreshNotchRectGeometry() {
        Context ctx = sAppCtx;
        if (ctx == null) return;
        try {
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            Display d1 = dm != null ? dm.getDisplay(1) : null;
            if (d1 == null) return;

            Point d1Size = new Point();
            d1.getRealSize(d1Size);
            int rot = d1.getRotation() & 3;
            sD1Rotation = rot;
            if (d1Size.x > 200 && d1Size.y > 200) {
                sD1FullW = d1Size.x;
                sD1FullH = d1Size.y;
            }

            // Natural (ROTATION_0) full Display 1 dimensions (e.g. 1040x1000)
            boolean isRotated90or270 = (rot == 1 || rot == 3);
            int natFullW = isRotated90or270 ? sD1FullH : sD1FullW;
            int natFullH = isRotated90or270 ? sD1FullW : sD1FullH;

            // Z Flip 5 physical camera cutout is on BOTTOM (side=3) in ROTATION_0,
            // rotating CCW: 0->bottom(3), 90->right(2), 180->top(1), 270->left(0).
            int notchSide = (3 - rot + 4) & 3;
            int notchPx = 0;
            int pocketLen = (int) Math.round(natFullW * STOCK_CAMERA_LEFT_RATIO);
            // Free camera-less pocket position along the cutout strip:
            // rot 0 (bottom): cameras right -> nav at START (left)
            // rot 90 (right): cameras top -> nav at END (bottom)
            // rot 180 (top): cameras left -> nav at END (right)
            // rot 270 (left): cameras bottom -> nav at START (top)
            boolean navAtEnd = (rot == 1 || rot == 2);

            if (isNotchRectEnabled(ctx)) {
                double aspect = (double) natFullH / (double) Math.max(1, natFullW);
                if (aspect >= 0.92) {
                    try {
                        DisplayCutout cutout = (DisplayCutout) XposedHelpers.callMethod(d1, "getCutout");
                        if (cutout != null) {
                            int inset = 0;
                            Rect br = null;
                            if (notchSide == 3) {
                                inset = cutout.getSafeInsetBottom();
                                br = (Rect) XposedHelpers.callMethod(cutout, "getBoundingRectBottom");
                            } else if (notchSide == 2) {
                                inset = cutout.getSafeInsetRight();
                                br = (Rect) XposedHelpers.callMethod(cutout, "getBoundingRectRight");
                            } else if (notchSide == 1) {
                                inset = cutout.getSafeInsetTop();
                                br = (Rect) XposedHelpers.callMethod(cutout, "getBoundingRectTop");
                            } else {
                                inset = cutout.getSafeInsetLeft();
                                br = (Rect) XposedHelpers.callMethod(cutout, "getBoundingRectLeft");
                            }
                            if (inset > 0 && inset < Math.min(sD1FullW, sD1FullH) / 3) {
                                notchPx = inset;
                            }
                            if (br != null && !br.isEmpty()) {
                                if (notchSide == 3 || notchSide == 1) {
                                    int leftFree = br.left - 4;
                                    int rightFree = sD1FullW - br.right - 4;
                                    if (leftFree >= rightFree && leftFree > sD1FullW / 4) {
                                        pocketLen = leftFree;
                                        navAtEnd = false;
                                    } else if (rightFree > sD1FullW / 4) {
                                        pocketLen = rightFree;
                                        navAtEnd = true;
                                    }
                                } else {
                                    int topFree = br.top - 4;
                                    int botFree = sD1FullH - br.bottom - 4;
                                    if (topFree >= botFree && topFree > sD1FullH / 4) {
                                        pocketLen = topFree;
                                        navAtEnd = false;
                                    } else if (botFree > sD1FullH / 4) {
                                        pocketLen = botFree;
                                        navAtEnd = true;
                                    }
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    if (notchPx <= 0) {
                        notchPx = (int) Math.round(natFullH * STOCK_NOTCH_RATIO);
                    }
                }
            }

            int natSafeH = Math.max(320, (natFullH - notchPx) & ~1);
            int realNotchPx = Math.max(0, natFullH - natSafeH);
            sNotchSide = notchSide;
            sNotchPx = realNotchPx;
            sNavAtEnd = navAtEnd;
            sNavPocketLen = Math.max(240, Math.min(natFullW - 100, pocketLen));
            sNaturalSafeW = natFullW;
            sNaturalSafeH = natSafeH;
            sSafeRectW = isRotated90or270 ? natSafeH : natFullW;
            sSafeRectH = isRotated90or270 ? natFullW : natSafeH;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "refreshNotchRectGeometry error: " + t);
        }
    }

    // =========================================================================
    // 6. Blackout-Proof D0 <-> D1 Swap Engine (State 4 DUAL + SurfaceControl Mirror)
    // =========================================================================
    private static void enterD0Mode() {
        if (sD0Active) return;
        Context ctx = sAppCtx;
        if (ctx == null || sDsm == null || sWmService == null) {
            XposedBridge.log(TAG + "enterD0Mode aborted: missing system service");
            return;
        }

        DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
        if (dm == null) return;
        Display d1 = dm.getDisplay(1);
        Display d0 = dm.getDisplay(Display.DEFAULT_DISPLAY);
        if (d1 == null) return;

        refreshNotchRectGeometry();

        try {
            if (d0 != null) {
                android.util.DisplayMetrics dm0 = new android.util.DisplayMetrics();
                d0.getRealMetrics(dm0);
                if (dm0.densityDpi >= 120 && dm0.densityDpi <= 640) {
                    sSavedD0Density = dm0.densityDpi;
                }
            }
        } catch (Throwable ignored) {
        }

        sD0Active = true;
        setSecureInt(ctx, SETTING_SWAP_ACTIVE, 1);
        emitTouchPortState(true);

        // CRITICAL: Pause CoverPrimaryDisplay D0->D1 redirect so ALL apps open on Display 0!
        pauseCoverPrimaryDisplayRouting(ctx);
        ensureReversedStockQuickPanel(ctx);

        refreshAllButtons();
        XposedBridge.log(TAG + "Entering D0 mode (D1=" + sD1FullW + "x" + sD1FullH + " rot=" + sD1Rotation
                + ", naturalSafe=" + sNaturalSafeW + "x" + sNaturalSafeH
                + ", liveSafe=" + sSafeRectW + "x" + sSafeRectH
                + ", notchSide=" + sNotchSide + " px=" + sNotchPx + ")");

        // Align Display 0 & Display 1 via GlobalForceRotateController (defeats STATE_DUAL ROTATION_180
        // bug WITHOUT ever clobbering Settings.System.accelerometer_rotation!)
        GlobalForceRotateController.onEnterD0Mode();
        applyD0SizeAndDensity();

        if (!sUsedStateRequest && !sUsedBaseOverride) {
            if (!activateDualState()) {
                exitD0ModeOnMain("failed to request DUAL state", true);
                return;
            }
        }

        wakeDisplay0();
        registerDisplayListener(dm);
        showMirrorOverlayOnD1(ctx, d1);

        Handler h = getMainHandler();
        if (h != null) {
            cancelPendingRunnables();
            // Fast 100ms transform sync so touch mapping catches Display 0 size update immediately
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!sD0Active) return;
                    refreshNotchRectGeometry();
                    updateOverlayNotchLayout();
                    updateMirrorTransform();
                    String top0 = getTopVisiblePackageOnDisplay(sAppCtx, 0);
                    sLauncherTopOnD0 = LAUNCHER_PKG.equals(top0);
                }
            }, 100L);
            sReassertRunnable = new Runnable() {
                @Override
                public void run() {
                    if (!sD0Active) return;
                    GlobalForceRotateController.onD0RotationChanged();
                    ensureD0AwakeOrFallback();
                    refreshNotchRectGeometry();
                    updateOverlayNotchLayout();
                    updateMirrorTransform();
                    String top0 = getTopVisiblePackageOnDisplay(sAppCtx, 0);
                    sLauncherTopOnD0 = LAUNCHER_PKG.equals(top0);
                    FrameLayout cr = sStockComposeRootRef.get();
                    if (cr != null) {
                        ensureStockControlCenterSeparateButton(cr);
                        nudgeStockComposeRootPortraitConfig();
                    }
                }
            };
            h.postDelayed(sReassertRunnable, 420L);
        }
    }

    private static boolean activateDualState() {
        try {
            final int gen = ++sDualReassertGen;
            Class<?> reqCls = Class.forName("android.hardware.devicestate.DeviceStateRequest");
            Class<?> reqCbCls = Class.forName("android.hardware.devicestate.DeviceStateRequest$Callback");
            Object req = XposedHelpers.callMethod(
                    XposedHelpers.callStaticMethod(reqCls, "newBuilder", Integer.valueOf(STATE_DUAL)),
                    "build");

            Object cb = Proxy.newProxyInstance(
                    reqCbCls.getClassLoader(),
                    new Class<?>[]{ reqCbCls },
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            String m = method.getName();
                            if ("onRequestActivated".equals(m)) {
                                XposedBridge.log(TAG + "DUAL state (4) activated (hinge mechanic disabled while swapped)");
                            } else if ("onRequestCanceled".equals(m)) {
                                XposedBridge.log(TAG + "DUAL state (4) request canceled");
                                if (gen != sDualReassertGen) {
                                    return null;
                                }
                                if (isSwapLockSuppressed()) {
                                    wakeDisplay1();
                                } else if (sD0Active && sPersistedD0Mode) {
                                    sUsedBaseOverride = false;
                                    sUsedStateRequest = false;
                                    if (!isDeviceInteractiveAndUnlocked()) {
                                        return null;
                                    }
                                    long now = SystemClock.uptimeMillis();
                                    if (now - sLastDualCancelMs < 3000L) {
                                        sDualCancelStreak++;
                                    } else {
                                        sDualCancelStreak = 1;
                                    }
                                    sLastDualCancelMs = now;
                                    if (sDualCancelStreak > 3) {
                                        XposedBridge.log(TAG + "DUAL state canceled " + sDualCancelStreak
                                                + "x in <3s -> safely returning to Cover D1 (anti-storm guard)");
                                        sDualCancelStreak = 0;
                                        Handler mh = getMainHandler();
                                        if (mh != null) {
                                            mh.post(new Runnable() {
                                                @Override
                                                public void run() {
                                                    if (sD0Active) {
                                                        exitD0ModeOnMain("DUAL state repeatedly canceled",
                                                                false, false, false, true);
                                                    }
                                                }
                                            });
                                        }
                                        return null;
                                    }
                                    final long delayMs = 150L * sDualCancelStreak;
                                    Handler mh = getMainHandler();
                                    if (mh != null) {
                                        mh.postDelayed(new Runnable() {
                                            @Override
                                            public void run() {
                                                if (gen == sDualReassertGen && sD0Active && sPersistedD0Mode
                                                        && !sUsedBaseOverride && !sUsedStateRequest
                                                        && isDeviceInteractiveAndUnlocked()) {
                                                    activateDualState();
                                                    wakeDisplay0();
                                                }
                                            }
                                        }, delayMs);
                                    }
                                }
                            } else if ("equals".equals(m)) {
                                return proxy == (args != null && args.length > 0 ? args[0] : null);
                            } else if ("hashCode".equals(m)) {
                                return System.identityHashCode(proxy);
                            }
                            return null;
                        }
                    });

            // CRITICAL: Use `requestBaseStateOverride(STATE_DUAL)` so DeviceStateManagerService
            // COMPLETELY IGNORES all physical hinge / Hall / angle sensor changes while swapped!
            // Opening, half-opening, or closing the hinge does NOTHING until user swaps back!
            // On swap-back, `sSuppressSwapLockUntilMs` + `wakeDisplay1()` prevents Samsung's
            // `device_folded` sleep/lock so the phone stays 100% awake and unlocked!
            try {
                XposedHelpers.callMethod(sDsm, "requestBaseStateOverride", req, sMainExec, cb);
                sUsedBaseOverride = true;
                return true;
            } catch (Throwable baseErr) {
                XposedHelpers.callMethod(sDsm, "requestState", req, sMainExec, cb);
                sUsedStateRequest = true;
                return true;
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "activateDualState error: " + t);
            return false;
        }
    }

    private static void requestDualViaStateRequest() {
        try {
            Class<?> reqCls = Class.forName("android.hardware.devicestate.DeviceStateRequest");
            Class<?> reqCbCls = Class.forName("android.hardware.devicestate.DeviceStateRequest$Callback");
            Object req = XposedHelpers.callMethod(
                    XposedHelpers.callStaticMethod(reqCls, "newBuilder", Integer.valueOf(STATE_DUAL)),
                    "build");
            Object cb = Proxy.newProxyInstance(
                    reqCbCls.getClassLoader(),
                    new Class<?>[]{ reqCbCls },
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if ("equals".equals(method.getName())) {
                                return proxy == (args != null && args.length > 0 ? args[0] : null);
                            } else if ("hashCode".equals(method.getName())) {
                                return System.identityHashCode(proxy);
                            }
                            return null;
                        }
                    });
            XposedHelpers.callMethod(sDsm, "requestState", req, sMainExec, cb);
            sUsedStateRequest = true;
        } catch (Throwable ignored) {
        }
    }

    private static void ensureD0AwakeOrFallback() {
        try {
            DisplayManager dm = (DisplayManager) sAppCtx.getSystemService(Context.DISPLAY_SERVICE);
            Display d0 = dm != null ? dm.getDisplay(0) : null;
            if (d0 == null || d0.getState() != Display.STATE_ON) {
                wakeDisplay0();
                if (!sUsedStateRequest) {
                    requestDualViaStateRequest();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void wakeDisplay0() {
        try {
            PowerManager pm = (PowerManager) sAppCtx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                long now = SystemClock.uptimeMillis();
                try {
                    XposedHelpers.callMethod(pm, "wakeUp",
                            Long.valueOf(now), Integer.valueOf(WAKE_REASON_APPLICATION), "SwapD0D1", Integer.valueOf(0));
                } catch (Throwable t1) {
                    XposedHelpers.callMethod(pm, "wakeUp",
                            Long.valueOf(now), Integer.valueOf(WAKE_REASON_APPLICATION), "SwapD0D1");
                }
            }
        } catch (Throwable ignored) {
        }
        injectKeyToDisplay0(224); // KEYCODE_WAKEUP
    }

    private static void applyD0SizeAndDensity() {
        if (sWmService == null) return;
        try {
            if (sFillCoverMode) {
                // ALWAYS pass ROTATION_0 natural dimensions (1040x908) — Android transposes to 908x1040 in rot 90/270!
                XposedHelpers.callMethod(sWmService, "setForcedDisplaySize",
                        Integer.valueOf(0), Integer.valueOf(sNaturalSafeW), Integer.valueOf(sNaturalSafeH));
                XposedHelpers.callMethod(sWmService, "setForcedDisplayDensityForUser",
                        Integer.valueOf(0), Integer.valueOf(320), Integer.valueOf(0));
            } else {
                XposedHelpers.callMethod(sWmService, "clearForcedDisplaySize", Integer.valueOf(0));
                XposedHelpers.callMethod(sWmService, "setForcedDisplayDensityForUser",
                        Integer.valueOf(0), Integer.valueOf(sSavedD0Density > 0 ? sSavedD0Density : 320), Integer.valueOf(0));
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "applyD0SizeAndDensity error: " + t);
        }
    }

    private static void restoreD0SizeAndDensity() {
        if (sWmService == null) return;
        try {
            XposedHelpers.callMethod(sWmService, "clearForcedDisplaySize", Integer.valueOf(0));
            if (sSavedD0Density > 0) {
                XposedHelpers.callMethod(sWmService, "setForcedDisplayDensityForUser",
                        Integer.valueOf(0), Integer.valueOf(sSavedD0Density), Integer.valueOf(0));
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "restoreD0SizeAndDensity error: " + t);
        }
    }

    private static void toggleAspectMode(Context ctx) {
        ensureControllerInit(ctx);
        sFillCoverMode = !sFillCoverMode;
        setSecureInt(sAppCtx, SETTING_FILL_COVER, sFillCoverMode ? 1 : 0);
        if (sD0Active) {
            refreshNotchRectGeometry();
            applyD0SizeAndDensity();
            updateOverlayNotchLayout();
            Handler h = getMainHandler();
            if (h != null) {
                h.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        updateMirrorTransform();
                    }
                }, 250L);
            }
        }
        showToast(sFillCoverMode ? "D0 mode: Notch-Safe Cover (1:1)" : "D0 mode: Notch-Safe Portrait (9:16)");
    }

    private static void wakeDisplay1() {
        try {
            Context ctx = sAppCtx;
            if (ctx == null) return;
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                long now = SystemClock.uptimeMillis();
                try {
                    XposedHelpers.callMethod(pm, "wakeUp",
                            Long.valueOf(now), Integer.valueOf(WAKE_REASON_APPLICATION), "SwapD0D1", Integer.valueOf(1));
                } catch (Throwable t1) {
                    XposedHelpers.callMethod(pm, "wakeUp",
                            Long.valueOf(now), Integer.valueOf(WAKE_REASON_APPLICATION), "SwapD0D1");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void exitD0ModeOnMain(String reason, boolean showErrorToast) {
        exitD0ModeOnMain(reason, showErrorToast, false, false, false);
    }

    private static void exitD0ModeOnMain(String reason, boolean showErrorToast,
                                         boolean preserveD0Size, boolean smoothCurtainFade) {
        exitD0ModeOnMain(reason, showErrorToast, preserveD0Size, smoothCurtainFade, false);
    }

    private static void exitD0ModeOnMain(String reason, boolean showErrorToast,
                                         boolean preserveD0Size, boolean smoothCurtainFade,
                                         boolean keepAwakeAndUnlocked) {
        boolean wasActive = sD0Active || sUsedBaseOverride || sUsedStateRequest || sOverlayRoot != null;
        if (keepAwakeAndUnlocked && wasActive) {
            // Suppress Keyguard locking during the 4 -> 0 fold-state cancel pulse
            sSuppressSwapLockUntilMs = SystemClock.uptimeMillis() + 2200L;
        }
        sD0Active = false;
        sDualReassertGen++;
        sDualCancelStreak = 0;
        setSecureInt(sAppCtx, SETTING_SWAP_ACTIVE, 0);
        emitTouchPortState(false);
        restoreCoverPrimaryDisplayRouting(sAppCtx);
        cancelPendingRunnables();
        unregisterDisplayListener();

        if (smoothCurtainFade && sOverlayRoot != null) {
            fadeOutMirrorOverlaySmoothly();
        } else {
            removeMirrorOverlay();
        }

        // Skip resizing Display 0 back to 1080x1920 during temporary Camera handoff:
        // avoids TWO full Launcher/app relayout storms (on Camera open AND on Camera exit)!
        if (!preserveD0Size) {
            restoreD0SizeAndDensity();
        }

        // Phase 1: Hold Display 1 at its current Cover angle while canceling STATE_DUAL -> STATE_CLOSED
        // so Display 1 NEVER reads STATE_DUAL's 180-deg inverted SensorHub event during the ~200ms switchover!
        boolean canceledDual = false;
        if (sUsedStateRequest || sUsedBaseOverride) {
            GlobalForceRotateController.onExitD0ModeHoldD1ForSensorHub();
            canceledDual = true;
        }

        if (sDsm != null) {
            if (sUsedStateRequest) {
                try { XposedHelpers.callMethod(sDsm, "cancelStateRequest"); } catch (Throwable ignored) {}
                sUsedStateRequest = false;
            }
            if (sUsedBaseOverride) {
                try { XposedHelpers.callMethod(sDsm, "cancelBaseStateOverride"); } catch (Throwable ignored) {}
                sUsedBaseOverride = false;
            }
        }

        if (canceledDual) {
            // Phase 2: Thaw Display 1 after SensorHub auto_rotation settles into true STATE_CLOSED Cover frame!
            Handler rh = getMainHandler();
            if (rh != null) {
                rh.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (!sD0Active) {
                            GlobalForceRotateController.onExitD0Mode();
                        }
                    }
                }, 280L);
            } else {
                GlobalForceRotateController.onExitD0Mode();
            }
        } else {
            GlobalForceRotateController.onExitD0Mode();
        }

        if (keepAwakeAndUnlocked && wasActive) {
            // Immediately counter Samsung's `goToSleep(device_folded)` so Display 1 stays
            // awake and 100% unlocked after swapping back or handing off to Cover Camera!
            wakeDisplay1();
            Handler h = getMainHandler();
            if (h != null) {
                Runnable wakeAgain = new Runnable() {
                    @Override
                    public void run() {
                        if (isSwapLockSuppressed()) {
                            wakeDisplay1();
                        }
                    }
                };
                h.postDelayed(wakeAgain, 25L);
                h.postDelayed(wakeAgain, 100L);
                h.postDelayed(wakeAgain, 260L);
                h.postDelayed(wakeAgain, 450L);
            }
        }

        refreshAllButtons();
        if (wasActive) {
            XposedBridge.log(TAG + "Exited D0 mode cleanly (reason=" + reason
                    + ", preserveD0Size=" + preserveD0Size + ", fade=" + smoothCurtainFade
                    + ", keepUnlocked=" + keepAwakeAndUnlocked + ")");
        }
        if (showErrorToast) {
            showToast("D0 Swap canceled: " + reason);
        }
    }

    /**
     * Smooth OLED curtain fade when handing off to Cover Camera:
     * Immediately releases the D0 mirror SurfaceControl, turns the overlay solid OLED black &
     * touch-pass-through so touches go directly to Cover Camera, holds for 150ms while Camera
     * renders its first frame underneath, then smoothly fades out over 130ms -> ZERO flash of
     * Cover Home or previous Display 1 app!
     */
    private static void fadeOutMirrorOverlaySmoothly() {
        releaseMirrorSc();
        final FrameLayout dyingRoot = sOverlayRoot;
        final WindowManager wm = sD1WindowManager;
        sOverlayRoot = null;
        sMirrorView = null;
        sBottomBar = null;
        sLeftNavContainer = null;
        if (dyingRoot == null || wm == null) return;

        try {
            dyingRoot.removeAllViews();
            dyingRoot.setBackgroundColor(Color.BLACK);
            ViewGroup.LayoutParams lp = dyingRoot.getLayoutParams();
            if (lp instanceof WindowManager.LayoutParams) {
                WindowManager.LayoutParams wlp = (WindowManager.LayoutParams) lp;
                wlp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                wm.updateViewLayout(dyingRoot, wlp);
            }
            dyingRoot.animate()
                    .alpha(0f)
                    .setStartDelay(110L)
                    .setDuration(110L)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                wm.removeViewImmediate(dyingRoot);
                            } catch (Throwable t) {
                                try { wm.removeView(dyingRoot); } catch (Throwable ignored) {}
                            }
                        }
                    })
                    .start();
        } catch (Throwable t) {
            try { wm.removeViewImmediate(dyingRoot); } catch (Throwable ignored) {}
        }
    }

    private static void cancelPendingRunnables() {
        Handler h = getMainHandler();
        if (h == null) return;
        if (sReassertRunnable != null) {
            h.removeCallbacks(sReassertRunnable);
            sReassertRunnable = null;
        }
    }

    // =========================================================================
    // 7. Notch-Safe Mirror Overlay + Bottom-Left Cutout 3-Button Nav Bar
    // =========================================================================
    private static void showMirrorOverlayOnD1(Context appCtx, Display d1) {
        removeMirrorOverlay();
        try {
            Context d1Ctx = appCtx.createDisplayContext(d1);
            sD1WindowManager = (WindowManager) d1Ctx.getSystemService(Context.WINDOW_SERVICE);
            if (sD1WindowManager == null) return;

            final FrameLayout root = new FrameLayout(d1Ctx);
            root.setBackgroundColor(Color.TRANSPARENT);

            // 1. Live D0 SurfaceView strictly inside notch-free rectangle (4-rotation aware!)
            final SurfaceView sv = new SurfaceView(d1Ctx);
            FrameLayout.LayoutParams svLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            root.addView(sv, svLp);

            // 2. Dynamic camera-cutout strip (pure OLED black):
            //    Automatically tracks whichever edge the camera notch is on (0=bottom, 90=right, 180=top, 270=left)
            //    and places the 3 shrunk separate OLED nav buttons inside the camera-free half!
            //    Touches starting on the open strip forward cleanly to Display 0's bottom edge (y = sD0H-4)
            //    so swiping up from the very bottom bezel triggers Display 0's native Home/Recents gesture!
            final FrameLayout bottomBar = new FrameLayout(d1Ctx);
            bottomBar.setBackgroundColor(Color.BLACK);
            bottomBar.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View v, MotionEvent ev) {
                    if (ev != null && sMirrorView != null) {
                        MotionEvent mapped = MotionEvent.obtain(ev);
                        try {
                            float offsetX = v.getLeft() - sMirrorView.getLeft();
                            float offsetY = v.getTop() - sMirrorView.getTop();
                            mapped.offsetLocation(offsetX, offsetY);
                            injectTouchToDisplay0(sMirrorView, mapped);
                        } finally {
                            mapped.recycle();
                        }
                    }
                    return true;
                }
            });

            LinearLayout navRow = buildBottomLeftThreeButtonNav(d1Ctx);
            bottomBar.addView(navRow, new FrameLayout.LayoutParams(
                    sNavPocketLen, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START | Gravity.CENTER_VERTICAL));

            root.addView(bottomBar, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(0, sNotchPx), Gravity.BOTTOM));

            sv.getHolder().addCallback(new SurfaceHolder.Callback() {
                @Override
                public void surfaceCreated(SurfaceHolder holder) {
                    sViewW = Math.max(1, sv.getWidth());
                    sViewH = Math.max(1, sv.getHeight());
                    attachMirrorSurface();
                }

                @Override
                public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                    sViewW = Math.max(1, width);
                    sViewH = Math.max(1, height);
                    if (!isMirrorValid()) {
                        attachMirrorSurface();
                    } else {
                        updateMirrorTransform();
                    }
                }

                @Override
                public void surfaceDestroyed(SurfaceHolder holder) {
                    releaseMirrorSc();
                }
            });

            sv.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                           int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    int w = right - left;
                    int h = bottom - top;
                    if (w > 0 && h > 0 && (w != sViewW || h != sViewH)) {
                        sViewW = w;
                        sViewH = h;
                        updateMirrorTransform();
                    }
                }
            });

            sv.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View v, MotionEvent ev) {
                    injectTouchToDisplay0(v, ev);
                    return true;
                }
            });

            WindowManager.LayoutParams wlp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    TYPE_NAVIGATION_BAR_PANEL,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.TRANSLUCENT);
            wlp.gravity = Gravity.TOP | Gravity.START;
            wlp.setTitle("SwapD0D1Mirror");
            try {
                XposedHelpers.setIntField(wlp, "layoutInDisplayCutoutMode", 3);
            } catch (Throwable ignored) {
            }
            try {
                int pf = XposedHelpers.getIntField(wlp, "privateFlags");
                XposedHelpers.setIntField(wlp, "privateFlags", pf | PRIVATE_FLAG_TRUSTED_OVERLAY);
            } catch (Throwable ignored) {
            }

            try {
                sD1WindowManager.addView(root, wlp);
            } catch (Throwable typeErr) {
                wlp.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
                sD1WindowManager.addView(root, wlp);
            }
            sOverlayRoot = root;
            sMirrorView = sv;
            sBottomBar = bottomBar;
            sLeftNavContainer = navRow;
            updateOverlayNotchLayout();
            XposedBridge.log(TAG + "Added 4-rotation notch-safe D0 mirror + 3-button cutout nav (side="
                    + sNotchSide + ", px=" + sNotchPx + ", pocket=" + sNavPocketLen + ")");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "showMirrorOverlayOnD1 error: " + t);
            exitD0ModeOnMain("overlay failed: " + t.getClass().getSimpleName(), true);
        }
    }

    private static LinearLayout buildBottomLeftThreeButtonNav(final Context ctx) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int padH = dp(ctx, 8);
        int padV = dp(ctx, 5);
        row.setPadding(padH, padV, padH, padV);

        // 3 separate shrunk OLED pill buttons inside the left bottom cutout:
        // [ ◁ Back ]  [ ○ Home ]  [ ▢ Recents ]
        View btnBack = makeCompactNavButton(ctx, NavIconDrawable.TYPE_BACK, "Back (Display 0)", new Runnable() {
            @Override
            public void run() {
                injectKeyToDisplay0(KeyEvent.KEYCODE_BACK);
            }
        });
        View btnHome = makeCompactNavButton(ctx, NavIconDrawable.TYPE_HOME, "Home (Display 0)", new Runnable() {
            @Override
            public void run() {
                goHomeOnDisplay0();
            }
        });
        View btnRecents = makeCompactNavButton(ctx, NavIconDrawable.TYPE_RECENTS, "Recents (Display 0)", new Runnable() {
            @Override
            public void run() {
                openRecentsOnDisplay0();
            }
        });

        int gap = dp(ctx, 6);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        lp1.setMarginEnd(gap);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        lp2.setMarginEnd(gap);
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);

        row.addView(btnBack, lp1);
        row.addView(btnHome, lp2);
        row.addView(btnRecents, lp3);
        return row;
    }

    private static View makeCompactNavButton(final Context ctx, final int iconType, String desc, final Runnable action) {
        final FrameLayout pill = new FrameLayout(ctx);
        pill.setContentDescription(desc);
        pill.setClickable(true);
        pill.setFocusable(true);
        pill.setBackground(null);

        final ImageView iv = new ImageView(ctx);
        int iconPx = dp(ctx, 18);
        iv.setScaleType(ImageView.ScaleType.FIT_XY);
        iv.setImageDrawable(new NavIconDrawable(iconType, 0xFFFFFFFF, getDensity(ctx), iconPx));
        FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER);
        pill.addView(iv, ivLp);

        pill.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        iv.setAlpha(0.45f);
                        hapticTick(v);
                        return true;
                    case MotionEvent.ACTION_UP:
                        iv.setAlpha(1.0f);
                        if (ev.getX() >= -12 && ev.getX() <= v.getWidth() + 12
                                && ev.getY() >= -12 && ev.getY() <= v.getHeight() + 12) {
                            action.run();
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        iv.setAlpha(1.0f);
                        return true;
                }
                return false;
            }
        });
        return pill;
    }

    private static void injectKeyToDisplay0(int keyCode) {
        if (sInputMgrGlobal == null) return;
        try {
            long now = SystemClock.uptimeMillis();
            KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0,
                    0, -1, 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD);
            KeyEvent up = new KeyEvent(now, now + 15, KeyEvent.ACTION_UP, keyCode, 0,
                    0, -1, 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD);
            XposedHelpers.callMethod(down, "setDisplayId", Integer.valueOf(0));
            XposedHelpers.callMethod(up, "setDisplayId", Integer.valueOf(0));
            XposedHelpers.callMethod(sInputMgrGlobal, "injectInputEvent", down, Integer.valueOf(INJECT_MODE_ASYNC));
            XposedHelpers.callMethod(sInputMgrGlobal, "injectInputEvent", up, Integer.valueOf(INJECT_MODE_ASYNC));
        } catch (Throwable t) {
            XposedBridge.log(TAG + "injectKeyToDisplay0(" + keyCode + ") error: " + t);
        }
    }

    private static void goHomeOnDisplay0() {
        // Collapse stock shade if open, then fire a single clean HOME launch on Display 0
        // (avoids double-HOME animation glitches caused by firing both KEYCODE_HOME + startActivity)
        collapseStockShade();
        try {
            Context ctx = sAppCtx;
            if (ctx != null) {
                Intent home = new Intent(Intent.ACTION_MAIN);
                home.addCategory(Intent.CATEGORY_HOME);
                home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                ActivityOptions opts = ActivityOptions.makeBasic();
                XposedHelpers.callMethod(opts, "setLaunchDisplayId", Integer.valueOf(0));
                ctx.startActivity(home, opts.toBundle());
                return;
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "goHomeOnDisplay0 startActivity error: " + t);
        }
        injectKeyToDisplay0(KeyEvent.KEYCODE_HOME);
    }

    private static void openRecentsOnDisplay0() {
        collapseStockShade();
        injectKeyToDisplay0(KeyEvent.KEYCODE_APP_SWITCH);
    }

    private static void updateOverlayNotchLayout() {
        int side = sNotchSide; // 0=left, 1=top, 2=right, 3=bottom
        int px = Math.max(0, sNotchPx);
        boolean isHorizontalStrip = (side == 1 || side == 3);

        if (sMirrorView != null) {
            ViewGroup.LayoutParams lp = sMirrorView.getLayoutParams();
            if (lp instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
                int ml = (side == 0) ? px : 0;
                int mt = (side == 1) ? px : 0;
                int mr = (side == 2) ? px : 0;
                int mb = (side == 3) ? px : 0;
                if (flp.leftMargin != ml || flp.topMargin != mt || flp.rightMargin != mr || flp.bottomMargin != mb) {
                    flp.setMargins(ml, mt, mr, mb);
                    sMirrorView.setLayoutParams(flp);
                }
            }
        }
        if (sBottomBar != null) {
            ViewGroup.LayoutParams lp = sBottomBar.getLayoutParams();
            if (lp instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
                int wantW = isHorizontalStrip ? ViewGroup.LayoutParams.MATCH_PARENT : px;
                int wantH = isHorizontalStrip ? px : ViewGroup.LayoutParams.MATCH_PARENT;
                int wantG = (side == 0) ? Gravity.LEFT
                        : (side == 1) ? Gravity.TOP
                        : (side == 2) ? Gravity.RIGHT
                        : Gravity.BOTTOM;
                if (flp.width != wantW || flp.height != wantH || flp.gravity != wantG) {
                    flp.width = wantW;
                    flp.height = wantH;
                    flp.gravity = wantG;
                    sBottomBar.setLayoutParams(flp);
                }
            }
            sBottomBar.setVisibility(px > 0 ? View.VISIBLE : View.GONE);
        }
        if (sLeftNavContainer != null) {
            Context ctx = sLeftNavContainer.getContext();
            int wantOrient = isHorizontalStrip ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL;
            if (sLeftNavContainer.getOrientation() != wantOrient) {
                sLeftNavContainer.setOrientation(wantOrient);
                int gap = dp(ctx, 6);
                int count = sLeftNavContainer.getChildCount();
                for (int i = 0; i < count; i++) {
                    View ch = sLeftNavContainer.getChildAt(i);
                    LinearLayout.LayoutParams clp = isHorizontalStrip
                            ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                            : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
                    if (i < count - 1) {
                        if (isHorizontalStrip) clp.setMarginEnd(gap);
                        else clp.bottomMargin = gap;
                    }
                    ch.setLayoutParams(clp);
                }
            }
            ViewGroup.LayoutParams lp = sLeftNavContainer.getLayoutParams();
            if (lp instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
                int wantW = isHorizontalStrip ? sNavPocketLen : ViewGroup.LayoutParams.MATCH_PARENT;
                int wantH = isHorizontalStrip ? ViewGroup.LayoutParams.MATCH_PARENT : sNavPocketLen;
                int wantG = isHorizontalStrip
                        ? ((sNavAtEnd ? Gravity.END : Gravity.START) | Gravity.CENTER_VERTICAL)
                        : ((sNavAtEnd ? Gravity.BOTTOM : Gravity.TOP) | Gravity.CENTER_HORIZONTAL);
                if (flp.width != wantW || flp.height != wantH || flp.gravity != wantG) {
                    flp.width = wantW;
                    flp.height = wantH;
                    flp.gravity = wantG;
                    sLeftNavContainer.setLayoutParams(flp);
                }
            }
        }
    }

    private static void attachMirrorSurface() {
        if (!sD0Active || sMirrorView == null || sWmService == null) return;
        try {
            Object hostSc = XposedHelpers.callMethod(sMirrorView, "getSurfaceControl");
            if (!isScValid(hostSc)) return;
            releaseMirrorSc();
            Class<?> scCls = Class.forName("android.view.SurfaceControl");
            Class<?> txCls = Class.forName("android.view.SurfaceControl$Transaction");
            Object mirrorSc = XposedHelpers.newInstance(scCls);
            boolean ok = ((Boolean) XposedHelpers.callMethod(sWmService, "mirrorDisplay",
                    Integer.valueOf(0), mirrorSc)).booleanValue();
            if (!ok || !isScValid(mirrorSc)) {
                try { XposedHelpers.callMethod(mirrorSc, "release"); } catch (Throwable ignored) {}
                return;
            }
            sMirrorSc = mirrorSc;
            Object tx = XposedHelpers.newInstance(txCls);
            try {
                XposedHelpers.callMethod(tx, "reparent", mirrorSc, hostSc);
                XposedHelpers.callMethod(tx, "setLayer", mirrorSc, Integer.valueOf(1));
                XposedHelpers.callMethod(tx, "show", mirrorSc);
                XposedHelpers.callMethod(tx, "apply");
            } finally {
                try { XposedHelpers.callMethod(tx, "close"); } catch (Throwable ignored) {}
            }
            updateMirrorTransform();
            XposedBridge.log(TAG + "Attached SurfaceFlinger live mirror for Display 0 -> Display 1");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "attachMirrorSurface error: " + t);
        }
    }

    private static void updateMirrorTransform() {
        if (!isMirrorValid()) return;
        try {
            DisplayManager dm = (DisplayManager) sAppCtx.getSystemService(Context.DISPLAY_SERVICE);
            Display d0 = dm != null ? dm.getDisplay(0) : null;
            Display d1 = dm != null ? dm.getDisplay(1) : null;
            if (d0 != null) {
                Point p = new Point();
                d0.getRealSize(p);
                if (p.x > 0 && p.y > 0) {
                    sD0W = p.x;
                    sD0H = p.y;
                }
            }
            if (sMirrorView != null && sMirrorView.getWidth() > 0 && sMirrorView.getHeight() > 0) {
                sViewW = sMirrorView.getWidth();
                sViewH = sMirrorView.getHeight();
            } else {
                sViewW = Math.max(1, sSafeRectW);
                sViewH = Math.max(1, sSafeRectH);
            }

            float sx = (float) sViewW / (float) Math.max(1, sD0W);
            float sy = (float) sViewH / (float) Math.max(1, sD0H);
            float scale = Math.min(sx, sy);
            float offX = (sViewW - sD0W * scale) * 0.5f;
            float offY = (sViewH - sD0H * scale) * 0.5f;

            sScale = scale;
            sOffX = offX;
            sOffY = offY;

            Class<?> txCls = Class.forName("android.view.SurfaceControl$Transaction");
            Object tx = XposedHelpers.newInstance(txCls);
            try {
                XposedHelpers.callMethod(tx, "setCrop", sMirrorSc, new Rect(0, 0, sD0W, sD0H));
                XposedHelpers.callMethod(tx, "setMatrix", sMirrorSc,
                        Float.valueOf(scale), Float.valueOf(0f),
                        Float.valueOf(0f), Float.valueOf(scale));
                XposedHelpers.callMethod(tx, "setPosition", sMirrorSc,
                        Float.valueOf(offX), Float.valueOf(offY));
                XposedHelpers.callMethod(tx, "show", sMirrorSc);
                XposedHelpers.callMethod(tx, "apply");
            } finally {
                try { XposedHelpers.callMethod(tx, "close"); } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "updateMirrorTransform error: " + t);
        }
    }

    private static boolean isScValid(Object sc) {
        if (sc == null) return false;
        try {
            return Boolean.TRUE.equals(XposedHelpers.callMethod(sc, "isValid"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isMirrorValid() {
        return isScValid(sMirrorSc);
    }

    private static void releaseMirrorSc() {
        Object sc = sMirrorSc;
        sMirrorSc = null;
        if (sc != null) {
            try {
                Class<?> scCls = Class.forName("android.view.SurfaceControl");
                Class<?> txCls = Class.forName("android.view.SurfaceControl$Transaction");
                Object tx = XposedHelpers.newInstance(txCls);
                try {
                    XposedHelpers.callMethod(tx, "reparent",
                            new Class<?>[]{ scCls, scCls }, sc, null);
                    XposedHelpers.callMethod(tx, "apply");
                } finally {
                    try { XposedHelpers.callMethod(tx, "close"); } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {
            }
            try {
                XposedHelpers.callMethod(sc, "release");
            } catch (Throwable ignored) {
            }
        }
    }

    private static void removeMirrorOverlay() {
        releaseMirrorSc();
        if (sOverlayRoot != null && sD1WindowManager != null) {
            try {
                sD1WindowManager.removeViewImmediate(sOverlayRoot);
            } catch (Throwable t) {
                try { sD1WindowManager.removeView(sOverlayRoot); } catch (Throwable ignored) {}
            }
        }
        sOverlayRoot = null;
        sMirrorView = null;
        sBottomBar = null;
        sLeftNavContainer = null;
    }

    /**
     * Clean, native-feeling Display 1 -> Display 0 touch forwarding:
     *  - NEVER uses MotionEvent.addBatch() (AOSP InputDispatcher::injectInputEvent does NOT
     *    properly dispatch batched history samples, causing real-finger swipes to drop MOVE/UP!)
     *  - NEVER copies raw Display 1 digitizer PointerCoords (`touchMajor`/`touchMinor`/`size`/
     *    `pressure=0`/`xPrecision=5.476`), which triggered PalmMotion and broke touch slop!
     *  - Instead emits clean single-sample MotionEvents (matching InnerMirror TouchBridge) with
     *    monotonic Display-0-clock timestamps preserving exact inter-sample millisecond deltas,
     *    unrolling up to the last 2 historical samples + current sample on ACTION_MOVE for 100%
     *    native VelocityTracker fling & horizontal/vertical swipe feel across the entire screen!
     */
    private static void injectTouchToDisplay0(View view, MotionEvent ev) {
        if (!sD0Active || sInputMgrGlobal == null || ev == null) return;
        // Native kernel touch_port daemon handles Display 0 touch directly via /dev/uinput!
        if (isTouchPortActive()) return;
        int count = ev.getPointerCount();
        if (count <= 0) return;

        // Always keep view dimensions fresh (zero stale transform!)
        if (view != null) {
            int vw = view.getWidth();
            int vh = view.getHeight();
            if (vw > 0 && vh > 0 && (vw != sViewW || vh != sViewH)) {
                sViewW = vw;
                sViewH = vh;
                float sx = (float) sViewW / (float) Math.max(1, sD0W);
                float sy = (float) sViewH / (float) Math.max(1, sD0H);
                sScale = Math.min(sx, sy);
                sOffX = (sViewW - sD0W * sScale) * 0.5f;
                sOffY = (sViewH - sD0H * sScale) * 0.5f;
            }
        }

        float scale = sScale > 0.01f ? sScale : 1f;
        float offX = sOffX;
        float offY = sOffY;
        float maxX = Math.max(1, sD0W - 1);
        float maxY = Math.max(1, sD0H - 1);

        int action = ev.getAction();
        int actionMasked = ev.getActionMasked();

        if (actionMasked == MotionEvent.ACTION_DOWN) {
            long now = SystemClock.uptimeMillis();
            sInjectDownTime = now;
            sLastInjectEventTime = now;
            sSrcDownTime = ev.getDownTime();
            sTouchDownX = clampCoord((ev.getX(0) - offX) / scale, maxX);
            sTouchDownY = clampCoord((ev.getY(0) - offY) / scale, maxY);
            sTouchMoveCount = 0;
        }

        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
        for (int i = 0; i < count; i++) {
            props[i] = new MotionEvent.PointerProperties();
            props[i].id = ev.getPointerId(i);
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].pressure = 1.0f;
            coords[i].size = 0.1f;
        }

        int histSize = ev.getHistorySize();
        if (actionMasked == MotionEvent.ACTION_MOVE && histSize > 0) {
            // Unroll up to the 2 most recent historical samples + current sample as CLEAN
            // individual single-sample MotionEvents (NEVER addBatch!)
            int startH = Math.max(0, histSize - 2);
            for (int h = startH; h < histSize; h++) {
                for (int i = 0; i < count; i++) {
                    coords[i].x = clampCoord((ev.getHistoricalX(i, h) - offX) / scale, maxX);
                    coords[i].y = clampCoord((ev.getHistoricalY(i, h) - offY) / scale, maxY);
                }
                long t = mapMonotonicTime(ev.getHistoricalEventTime(h));
                injectCleanSingleMotionEvent(sInjectDownTime, t, action, count, props, coords, ev.getMetaState());
                sTouchMoveCount++;
            }
        }

        for (int i = 0; i < count; i++) {
            coords[i].x = clampCoord((ev.getX(i) - offX) / scale, maxX);
            coords[i].y = clampCoord((ev.getY(i) - offY) / scale, maxY);
        }
        long eventTime = mapMonotonicTime(ev.getEventTime());
        injectCleanSingleMotionEvent(sInjectDownTime, eventTime, action, count, props, coords, ev.getMetaState());
        if (actionMasked == MotionEvent.ACTION_MOVE) {
            sTouchMoveCount++;
        } else if (actionMasked == MotionEvent.ACTION_UP || actionMasked == MotionEvent.ACTION_CANCEL) {
            float endX = coords[0].x;
            float endY = coords[0].y;
            float dist = Math.abs(endX - sTouchDownX) + Math.abs(endY - sTouchDownY);
            long now = SystemClock.uptimeMillis();
            if (dist > 40f && now - sLastTouchLogMs > 3000L) {
                sLastTouchLogMs = now;
                XposedBridge.log(TAG + "Touch swipe (" + (actionMasked == MotionEvent.ACTION_CANCEL ? "CANCEL" : "UP")
                        + "): (" + Math.round(sTouchDownX) + "," + Math.round(sTouchDownY)
                        + ")->(" + Math.round(endX) + "," + Math.round(endY)
                        + ") moves=" + sTouchMoveCount + " view=" + sViewW + "x" + sViewH
                        + " d0=" + sD0W + "x" + sD0H + " scale=" + sScale);
            }
        }
    }

    private static long mapMonotonicTime(long srcEventTime) {
        long delta = srcEventTime - sSrcDownTime;
        if (delta < 0L) delta = 0L;
        long target = sInjectDownTime + delta;
        if (target < sLastInjectEventTime) {
            target = sLastInjectEventTime;
        }
        sLastInjectEventTime = target;
        return target;
    }

    private static float clampCoord(float val, float maxVal) {
        if (val < 0f) return 0f;
        if (val > maxVal) return maxVal;
        return val;
    }

    private static void injectCleanSingleMotionEvent(long downTime, long eventTime, int action,
                                                     int count,
                                                     MotionEvent.PointerProperties[] props,
                                                     MotionEvent.PointerCoords[] coords,
                                                     int metaState) {
        MotionEvent cloned = null;
        try {
            cloned = MotionEvent.obtain(
                    downTime,
                    eventTime,
                    action,
                    count,
                    props,
                    coords,
                    metaState,
                    0,
                    1.0f,
                    1.0f,
                    0,
                    0,
                    InputDevice.SOURCE_TOUCHSCREEN,
                    0);
            XposedHelpers.callMethod(cloned, "setDisplayId", Integer.valueOf(0));
            XposedHelpers.callMethod(sInputMgrGlobal, "injectInputEvent",
                    cloned, Integer.valueOf(INJECT_MODE_ASYNC));
        } catch (Throwable t) {
            XposedBridge.log(TAG + "injectTouchToDisplay0 error: " + t);
        } finally {
            if (cloned != null) cloned.recycle();
        }
    }

    // =========================================================================
    // 7b. Samsung Camera Instant Pre-Intercept Handoff & Guaranteed Swap-Back
    //     - Launcher intercepts Samsung Camera BEFORE it starts on Display 0
    //     - Fallback catches Camera opened from anywhere else (and clears D0 back to Home
    //       so NO zombie Camera task EVER lingers on Display 0!)
    //     - Checks ONLY Display 1's top visible task + TaskStackChangeListeners + CameraManager
    //       so exiting Cover Camera restores swapped D0 mode INSTANTLY every single time!
    // =========================================================================
    private static void registerCameraAvailabilityWatcher(final Context ctx) {
        if (ctx == null) return;
        try {
            CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            if (cm == null) return;
            cm.registerAvailabilityCallback(new CameraManager.AvailabilityCallback() {
                @Override
                public void onCameraUnavailable(String cameraId) {
                    Handler h = getMainHandler();
                    if (h != null) {
                        h.post(new Runnable() {
                            @Override
                            public void run() {
                                handleCameraActivityCheck();
                            }
                        });
                    }
                }

                @Override
                public void onCameraAvailable(String cameraId) {
                    Handler h = getMainHandler();
                    if (h != null) {
                        h.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                handleCameraActivityCheck();
                            }
                        }, 80L);
                    }
                }
            }, getMainHandler());
            XposedBridge.log(TAG + "Registered CameraManager watcher (instant Cover Camera handoff + auto-swap-back)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "registerCameraAvailabilityWatcher error: " + t);
        }
    }

    private static void handleCameraActivityCheck() {
        Context ctx = sAppCtx;
        if (ctx == null) return;

        // Case 1: Currently in swapped D0 mode and Camera somehow opened on Display 0 (non-Launcher entry)
        if (sD0Active) {
            if (SAMSUNG_CAMERA_PKG.equals(getTopVisiblePackageOnDisplay(ctx, 0))) {
                handoffCameraToCoverDisplay(true);
            }
            return;
        }

        // Case 2: Paused for Cover Camera -> two-phase state machine:
        //   Phase A: wait until Cover Camera is actually seen foreground on D1 (up to 3.5s cold-start grace)
        //   Phase B: the instant Cover Camera is NO LONGER top visible on D1, restore swapped D0 mode!
        if (sPausedForCamera) {
            long elapsed = SystemClock.uptimeMillis() - sCameraHandoffAtMs;
            if (isCameraTopOnDisplay1(ctx)) {
                sCameraSeenForegroundOnD1 = true;
                GlobalForceRotateController.setCameraLockActive(true);
                scheduleCameraExitPoll();
                return;
            }
            if (!sCameraSeenForegroundOnD1 && elapsed < 3500L) {
                GlobalForceRotateController.setCameraLockActive(true);
                scheduleCameraExitPoll();
                return;
            }
            sPausedForCamera = false;
            sCameraSeenForegroundOnD1 = false;
            sCameraWatcherRunning = false;
            GlobalForceRotateController.setCameraLockActive(false);
            if (sPersistedD0Mode && isDeviceInteractiveAndUnlocked() && !sD0Active) {
                XposedBridge.log(TAG + "Cover Camera exited on Display 1 -> instantly restoring swapped D0 mode");
                enterD0Mode();
            }
            return;
        }

        // Case 3: Not currently in D0 -> track Cover Camera upright lock AND restore D0 if persisted
        if (isCameraTopOnDisplay1(ctx)) {
            if (sPersistedD0Mode) {
                sPausedForCamera = true;
                sCameraSeenForegroundOnD1 = true;
                scheduleCameraExitPoll();
            }
            GlobalForceRotateController.setCameraLockActive(true);
        } else {
            GlobalForceRotateController.setCameraLockActive(false);
            if (sPersistedD0Mode && isDeviceInteractiveAndUnlocked() && !sD0Active) {
                XposedBridge.log(TAG + "Cover Camera closed while persistedD0=true -> restoring swapped D0 mode");
                enterD0Mode();
            }
        }
    }

    private static void launchCoverCameraOnDisplay1(Context ctx) {
        if (ctx == null) return;
        try {
            Intent cam = new Intent();
            cam.setComponent(new ComponentName(SAMSUNG_CAMERA_PKG, "com.sec.android.app.camera.Camera"));
            cam.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            ActivityOptions opts = ActivityOptions.makeBasic();
            XposedHelpers.callMethod(opts, "setLaunchDisplayId", Integer.valueOf(1));
            ctx.startActivity(cam, opts.toBundle());
        } catch (Throwable t) {
            XposedBridge.log(TAG + "launchCoverCameraOnDisplay1 error: " + t);
        }
    }

    private static void handoffCameraToCoverDisplay(boolean clearD0Task) {
        final Context ctx = sAppCtx;
        if (ctx == null) return;
        if (sPausedForCamera && (SystemClock.uptimeMillis() - sCameraHandoffAtMs) < 500L) {
            return;
        }
        sPausedForCamera = true;
        sCameraSeenForegroundOnD1 = false;
        sCameraHandoffAtMs = SystemClock.uptimeMillis();
        XposedBridge.log(TAG + "Zero-lock Cover Camera handoff -> STATE_CLOSED(0) on Display 1 (clearD0Task=" + clearD0Task + ")");

        // 1) If Camera somehow launched on Display 0 (non-Launcher fallback), move Display 0 home
        //    so NO zombie Camera task lingers on Display 0
        if (clearD0Task) {
            goHomeOnDisplay0();
        }

        // 2) Drop cleanly to STATE_CLOSED (0) WITH Keyguard lock suppression + wakeDisplay1()!
        //    CRITICAL: In STATE_DUAL (4), Samsung SensorHub's `auto_rotation` (0x0000010f) is
        //    180 deg INVERTED (inner-screen frame!) and Camera16 enters `isMainScreen:true`,
        //    breaking BOTH Camera UI rotation and photo/video EXIF rotation!
        //    Dropping to STATE_CLOSED (0) with keepAwakeAndUnlocked=true keeps the phone 100%
        //    awake & unlocked while restoring true Cover Screen SensorHub orientation (0/90/180/270)
        //    and native Cover QuickShot mode (`isMainScreen:false`), while preserveD0Size=true
        //    makes returning to D0 instantaneous!
        exitD0ModeOnMain("Camera handoff -> native Cover Camera (STATE_CLOSED)",
                false, true /*preserveD0Size*/, true /*smoothCurtainFade*/, true /*keepAwakeAndUnlocked*/);

        // 3) Launch native Cover Camera directly on Display 1 after 60ms so STATE_CLOSED (0)
        //    is already committed before Camera16.initializeCameraMode() reads DeviceState,
        //    and re-assert once at 320ms if Samsung's folded pulse momentarily deferred focus.
        Handler h = getMainHandler();
        if (h != null) {
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!sPausedForCamera) return;
                    wakeDisplay1();
                    launchCoverCameraOnDisplay1(ctx);
                }
            }, 60L);
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!sPausedForCamera) return;
                    wakeDisplay1();
                    GlobalForceRotateController.setCameraLockActive(true);
                    if (!isCameraTopOnDisplay1(ctx)) {
                        launchCoverCameraOnDisplay1(ctx);
                    }
                }
            }, 320L);
        } else {
            launchCoverCameraOnDisplay1(ctx);
            GlobalForceRotateController.setCameraLockActive(true);
        }

        scheduleCameraExitPoll();
    }

    private static void scheduleCameraExitPoll() {
        if (sCameraWatcherRunning) return;
        final Handler h = getMainHandler();
        if (h == null) return;
        sCameraWatcherRunning = true;
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!sPausedForCamera) {
                    sCameraWatcherRunning = false;
                    return;
                }
                Context ctx = sAppCtx;
                long elapsed = SystemClock.uptimeMillis() - sCameraHandoffAtMs;
                boolean camOnD1 = ctx != null && isCameraTopOnDisplay1(ctx);
                if (camOnD1) {
                    sCameraSeenForegroundOnD1 = true;
                    h.postDelayed(this, 220L);
                } else if (!sCameraSeenForegroundOnD1 && elapsed < 3500L) {
                    h.postDelayed(this, 220L);
                } else {
                    sCameraWatcherRunning = false;
                    handleCameraActivityCheck();
                }
            }
        }, 220L);
    }

    private static boolean isCameraTopOnDisplay1(Context ctx) {
        return SAMSUNG_CAMERA_PKG.equals(getTopVisiblePackageOnDisplay(ctx, 1));
    }

    /**
     * Strictly returns the TOP VISIBLE task's package on the requested displayId (0 or 1),
     * NEVER mixing tasks across displays! Fixes the v7.0 bug where a paused Camera task on
     * Display 0 tricked SystemUI into thinking Cover Camera was still open forever!
     */
    @SuppressWarnings({"deprecation", "unchecked"})
    private static String getTopVisiblePackageOnDisplay(Context ctx, int targetDisplayId) {
        if (ctx == null) return null;
        java.util.List<?> tasks = null;
        try {
            Class<?> atmCls = Class.forName("android.app.ActivityTaskManager");
            Object svc = XposedHelpers.callStaticMethod(atmCls, "getService");
            if (svc != null) {
                tasks = (java.util.List<?>) XposedHelpers.callMethod(svc, "getTasks", Integer.valueOf(12));
            }
        } catch (Throwable ignored) {
        }
        if (tasks == null) {
            try {
                ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    tasks = am.getRunningTasks(12);
                }
            } catch (Throwable ignored) {
            }
        }
        if (tasks == null) return null;
        for (Object obj : tasks) {
            if (obj == null) continue;
            try {
                int dispId = -1;
                try {
                    dispId = XposedHelpers.getIntField(obj, "displayId");
                } catch (Throwable ignored) {
                }
                if (dispId != targetDisplayId) continue;

                boolean visible = true;
                try {
                    visible = XposedHelpers.getBooleanField(obj, "isVisible");
                } catch (Throwable t1) {
                    try {
                        visible = Boolean.TRUE.equals(XposedHelpers.callMethod(obj, "isVisible"));
                    } catch (Throwable ignored) {
                    }
                }
                if (!visible) continue;

                Object topAct = XposedHelpers.getObjectField(obj, "topActivity");
                if (topAct instanceof ComponentName) {
                    return ((ComponentName) topAct).getPackageName();
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void registerDisplayListener(DisplayManager dm) {
        unregisterDisplayListener();
        sDisplayListener = new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int displayId) {}
            @Override public void onDisplayRemoved(int displayId) {}

            @Override
            public void onDisplayChanged(int displayId) {
                if (!sD0Active) return;
                if (displayId == 0) {
                    GlobalForceRotateController.onD0RotationChanged();
                    refreshNotchRectGeometry();
                    updateOverlayNotchLayout();
                    updateMirrorTransform();
                } else if (displayId == 1) {
                    try {
                        DisplayManager dmNow = (DisplayManager) sAppCtx.getSystemService(Context.DISPLAY_SERVICE);
                        Display d1Now = dmNow != null ? dmNow.getDisplay(1) : null;
                        if (d1Now != null && d1Now.getState() != Display.STATE_ON) {
                            if (!isSwapLockSuppressed()) {
                                GlobalForceRotateController.onKeyguardOrScreenChanged(
                                        Boolean.TRUE, "D1-state-" + d1Now.getState());
                                pauseD0ForSleep("D1 turned off/doze (state=" + d1Now.getState() + ")");
                            }
                        } else {
                            GlobalForceRotateController.onD0RotationChanged();
                            refreshNotchRectGeometry();
                            updateOverlayNotchLayout();
                            updateMirrorTransform();
                            emitTouchPortState(true);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        };
        try {
            dm.registerDisplayListener(sDisplayListener, getMainHandler());
        } catch (Throwable ignored) {
        }
    }

    private static void unregisterDisplayListener() {
        if (sDisplayListener != null && sAppCtx != null) {
            try {
                DisplayManager dm = (DisplayManager) sAppCtx.getSystemService(Context.DISPLAY_SERVICE);
                if (dm != null) dm.unregisterDisplayListener(sDisplayListener);
            } catch (Throwable ignored) {
            }
        }
        sDisplayListener = null;
    }

    private static void refreshAllButtons() {
        runOnMain(new Runnable() {
            @Override
            public void run() {
                boolean active = sPersistedD0Mode || sD0Active;
                ImageView cb = sCoverBtnRef.get();
                if (cb != null) styleRoundButton(cb, cb.getContext(), active);
                FrameLayout cr = sStockComposeRootRef.get();
                if (cr != null) ensureStockControlCenterSeparateButton(cr);
            }
        });
    }

    // =========================================================================
    // 8. Utilities & Crisp Vector Drawables
    // =========================================================================
    private static void runOnMain(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            Handler h = getMainHandler();
            if (h != null) h.post(r);
            else r.run();
        }
    }

    private static int getSecureInt(Context ctx, String key, int defVal) {
        if (ctx == null) return defVal;
        try {
            return Settings.Secure.getInt(ctx.getContentResolver(), key, defVal);
        } catch (Throwable ignored) {
            return defVal;
        }
    }

    private static void setSecureInt(Context ctx, String key, int val) {
        if (ctx == null) return;
        try {
            Settings.Secure.putInt(ctx.getContentResolver(), key, val);
        } catch (Throwable ignored) {
        }
    }

    private static int getGlobalInt(Context ctx, String key, int defVal) {
        if (ctx == null) return defVal;
        try {
            return Settings.Global.getInt(ctx.getContentResolver(), key, defVal);
        } catch (Throwable ignored) {
            return defVal;
        }
    }

    private static void setGlobalInt(Context ctx, String key, int val) {
        if (ctx == null) return;
        try {
            Settings.Global.putInt(ctx.getContentResolver(), key, val);
        } catch (Throwable ignored) {
        }
    }

    private static void showToast(final String msg) {
        final Context ctx = sAppCtx;
        if (ctx == null) return;
        runOnMain(new Runnable() {
            @Override
            public void run() {
                try {
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static void styleRoundButton(ImageView iv, Context ctx, boolean active) {
        if (iv == null || ctx == null) return;
        float dens = getDensity(ctx);
        int intrinsic = Math.max(24, dp(ctx, 24));
        iv.setScaleType(ImageView.ScaleType.FIT_XY);
        iv.setColorFilter((ColorFilter) null);
        try { iv.setImageTintList(null); } catch (Throwable ignored) {}
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        if (active) {
            bg.setColor(0xFFFFFFFF);
            bg.setStroke(Math.max(1, dp(ctx, 1.2f)), 0xFFFFFFFF);
            iv.setImageDrawable(new SwapDisplayDrawable(0xFF000000, dens, intrinsic));
        } else {
            bg.setColor(0xFF000000);
            bg.setStroke(Math.max(1, dp(ctx, 1.2f)), 0x52FFFFFF);
            iv.setImageDrawable(new SwapDisplayDrawable(0xFFFFFFFF, dens, intrinsic));
        }
        iv.setBackground(bg);
    }

    private static final class SwapDisplayDrawable extends Drawable {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final float mDens;
        private final int mIntrinsic;

        SwapDisplayDrawable(int color, float dens, int intrinsic) {
            mDens = dens;
            mIntrinsic = intrinsic;
            mPaint.setColor(color);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override public int getIntrinsicWidth() { return mIntrinsic; }
        @Override public int getIntrinsicHeight() { return mIntrinsic; }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;

            float s = Math.min(w, h);
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float stroke = Math.max(1.6f * mDens, s * 0.105f);
            mPaint.setStrokeWidth(stroke);

            float halfW = s * 0.34f;
            float rowOff = s * 0.17f;
            float head = s * 0.16f;

            float yTop = cy - rowOff;
            mPath.reset();
            mPath.moveTo(cx - halfW, yTop);
            mPath.lineTo(cx + halfW, yTop);
            mPath.moveTo(cx + halfW - head, yTop - head);
            mPath.lineTo(cx + halfW, yTop);
            mPath.lineTo(cx + halfW - head, yTop + head);
            canvas.drawPath(mPath, mPaint);

            float yBot = cy + rowOff;
            mPath.reset();
            mPath.moveTo(cx + halfW, yBot);
            mPath.lineTo(cx - halfW, yBot);
            mPath.moveTo(cx - halfW + head, yBot - head);
            mPath.lineTo(cx - halfW, yBot);
            mPath.lineTo(cx - halfW + head, yBot + head);
            canvas.drawPath(mPath, mPaint);
        }

        @Override public void setAlpha(int alpha) { mPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { /* preserve crisp black/white contrast against header tints */ }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static final class NavIconDrawable extends Drawable {
        static final int TYPE_BACK = 0;
        static final int TYPE_HOME = 1;
        static final int TYPE_RECENTS = 2;

        private final int mType;
        private final float mDens;
        private final int mIntrinsic;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final RectF mRect = new RectF();

        NavIconDrawable(int type, int color, float dens, int intrinsic) {
            mType = type;
            mDens = dens;
            mIntrinsic = intrinsic;
            mPaint.setColor(color);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override public int getIntrinsicWidth() { return mIntrinsic; }
        @Override public int getIntrinsicHeight() { return mIntrinsic; }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;

            float s = Math.min(w, h);
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            mPaint.setStrokeWidth(Math.max(1.7f * mDens, s * 0.11f));

            if (mType == TYPE_BACK) {
                float dx = s * 0.22f;
                float dy = s * 0.30f;
                mPath.reset();
                mPath.moveTo(cx + dx * 0.7f, cy - dy);
                mPath.lineTo(cx - dx, cy);
                mPath.lineTo(cx + dx * 0.7f, cy + dy);
                canvas.drawPath(mPath, mPaint);
            } else if (mType == TYPE_HOME) {
                canvas.drawCircle(cx, cy, s * 0.31f, mPaint);
            } else {
                float r = s * 0.29f;
                mRect.set(cx - r, cy - r, cx + r, cy + r);
                canvas.drawRoundRect(mRect, s * 0.10f, s * 0.10f, mPaint);
            }
        }

        @Override public void setAlpha(int alpha) { mPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { /* preserve crisp black/white contrast against header tints */ }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static float getDensity(Context ctx) {
        try {
            if (ctx != null && ctx.getResources() != null && ctx.getResources().getDisplayMetrics() != null) {
                float d = ctx.getResources().getDisplayMetrics().density;
                if (d > 0f) return d;
            }
        } catch (Throwable ignored) {
        }
        return 2.0f;
    }

    private static int dp(Context ctx, float v) {
        return Math.round(v * getDensity(ctx));
    }

    private static void hapticTick(View v) {
        try { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); } catch (Throwable ignored) {}
    }

    private static void hapticLong(View v) {
        try { v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); } catch (Throwable ignored) {}
    }
}
