package com.yungbae.d0d1swap;

import android.app.KeyguardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.database.ContentObserver;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import java.lang.ref.WeakReference;
import java.util.Collection;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Unified Systemwide Global Force-Rotate Controller for BOTH Display 0 (Inner/Swapped)
 * and Display 1 (Cover Screen), replacing the stock Rotate function on the stock Control Center.
 *
 * Fixes all root causes of broken systemwide rotation:
 *  1. Never leaves `fixedToUserRotation=2` stuck on Display 0 or Display 1 (explicitly resets to 0).
 *  2. Attaches always-on 1x1 transparent TYPE_NAVIGATION_BAR_PANEL (base layer 251000,
 *     PRIVATE_FLAG_TRUSTED_OVERLAY) orientation overlays on BOTH Display 0 AND Display 1:
 *       - Global Rotate ON  -> SCREEN_ORIENTATION_FULL_SENSOR (360 deg, all 4 orientations,
 *         ignoring app portrait/landscape locks and mAllowAllRotations=false on Display 0!)
 *       - Global Rotate OFF -> SCREEN_ORIENTATION_LOCKED (cleanly holds current angle on BOTH displays)
 *  3. Atomic ordering: updates BOTH overlays + ignoreOrientationRequest BEFORE calling
 *     thawDisplayRotation/freezeDisplayRotation so zero race/180-flip glitches occur.
 *  4. Replaces stock SRotationLockTile & RotationLockControllerImpl so tapping Rotate on
 *     the Stock Control Center (Panel, QQS, Detail Panel) or Cover Control Center directly
 *     drives this unified Global Force-Rotate controller across the entire system.
 *  5. Neutralizes DeviceStateRotationLockSettingController.readPersistedSetting so folding or
 *     switching DeviceState (0 <-> 4 DUAL) never silently corrupts the user's rotation toggle.
 */
public final class GlobalForceRotateController {

    private static final String TAG = "SwapD0D1:GlobalRot: ";
    private static final int DISPLAY_INNER = 0;
    private static final int DISPLAY_COVER = 1;
    private static final int TYPE_NAVIGATION_BAR_PANEL = 2024;
    private static final int PRIVATE_FLAG_TRUSTED_OVERLAY = 0x20000000;
    private static final String SETTING_GLOBAL_ROTATE = "d0d1swap_global_rotate";
    private static final String SETTING_LOCKED_ROT = "d0d1swap_locked_rot";

    private static volatile boolean sHooksInstalled = false;
    private static volatile boolean sStarted = false;
    private static volatile Context sAppCtx;
    private static volatile Object sWmService;
    private static volatile Handler sMain;

    private static volatile boolean sGlobalRotateEnabled = false;
    private static volatile int sLockedUserRot = 0; // Persisted locked rotation (0/1/2/3), NEVER overwritten by transient drift!
    private static volatile boolean sKeyguardOrAodActive = false;
    private static volatile boolean sCameraLockActive = false;
    private static volatile long sSuppressObserverUntilMs = 0L;
    private static volatile long sHoldD1ForSensorHubUntilMs = 0L;

    // Display 0 overlay
    private static WindowManager sWm0;
    private static View sOverlay0;
    private static WindowManager.LayoutParams sLp0;
    private static boolean sAttached0 = false;

    // Display 1 overlay (named with "CoverForceRotate" token so CoverHomeClockFix ignores it)
    private static WindowManager sWm1;
    private static View sOverlay1;
    private static WindowManager.LayoutParams sLp1;
    private static boolean sAttached1 = false;

    // Tracks whether SwapD0D1 is currently mirroring D0 -> D1 in STATE_DUAL (4).
    // In STATE_DUAL, Samsung's SensorHub flips Display 0's orientation 180 deg and forces Display 1
    // to ROTATION_180! Using hardware Sensor.TYPE_ACCELEROMETER (lsm6dsv, whose +X/+Y/+Z matches the
    // physical Cover Screen 1:1 when folded) drives BOTH Display 0 and Display 1 identically to Cover Screen!
    private static volatile boolean sDualMirrorActive = false;
    private static volatile int sLastSyncedD1Rot = -1;
    private static volatile int sLastVolRotEmitted = -1;
    private static DisplayManager.DisplayListener sVolRotDisplayListener;
    private static volatile int sCoverTargetRot = 0; // 0, 1, 2, 3 matching Cover Screen orientation
    private static volatile int sPendingRot = -1;
    private static volatile long sPendingRotSinceMs = 0L;
    private static volatile boolean sSensorRegistered = false;
    private static SensorManager sSensorMgr;
    private static SensorEventListener sAccelListener;
    private static volatile Runnable sOnRotationAppliedCallback;

    public static void setOnRotationAppliedCallback(Runnable cb) {
        sOnRotationAppliedCallback = cb;
    }

    public static int getCoverTargetRot() {
        return sCoverTargetRot;
    }

    private static ContentObserver sSettingsObserver;

    private static volatile WeakReference<Object> sRotCtrlRef = new WeakReference<>(null);
    private static volatile WeakReference<Object> sRotTileRef = new WeakReference<>(null);

    private GlobalForceRotateController() {
    }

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

    private static void runOnMain(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            Handler h = getMainHandler();
            if (h != null) h.post(r);
            else r.run();
        }
    }

    public static synchronized void installHooks(ClassLoader cl) {
        if (sHooksInstalled || cl == null) return;
        sHooksInstalled = true;

        // 1. Replace RotationLockControllerImpl (central controller for Stock CC, QQS, Detail View, Cover CC)
        try {
            Class<?> ctrlCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.policy.RotationLockControllerImpl", cl);
            if (ctrlCls != null) {
                XposedBridge.hookAllConstructors(ctrlCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        sRotCtrlRef = new WeakReference<>(param.thisObject);
                    }
                });

                XC_MethodHook replaceSetLock = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            sRotCtrlRef = new WeakReference<>(param.thisObject);
                            if (param.args == null || param.args.length == 0) return;
                            Boolean lockedObj = null;
                            int angle = -1;
                            String caller = "RotationLockController";
                            for (Object arg : param.args) {
                                if (arg instanceof Boolean && lockedObj == null) {
                                    lockedObj = (Boolean) arg;
                                } else if (arg instanceof Integer) {
                                    angle = ((Integer) arg).intValue();
                                } else if (arg instanceof String) {
                                    caller = (String) arg;
                                }
                            }
                            if (lockedObj == null) return;

                            ensureContextFromController(param.thisObject);
                            boolean enableGlobalRotate = !lockedObj.booleanValue();
                            setGlobalForceRotate(enableGlobalRotate, angle, caller);
                            param.setResult(null);
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "setRotationLocked hook error: " + t);
                        }
                    }
                };
                XposedBridge.hookAllMethods(ctrlCls, "setRotationLocked", replaceSetLock);
                XposedBridge.hookAllMethods(ctrlCls, "setRotationLockedAtAngle", replaceSetLock);

                XposedBridge.hookAllMethods(ctrlCls, "isRotationLocked", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (sStarted) {
                            param.setResult(Boolean.valueOf(!sGlobalRotateEnabled));
                        }
                    }
                });

                XposedBridge.log(TAG + "Replaced RotationLockControllerImpl -> Global Force-Rotate (D0 + D1)");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking RotationLockControllerImpl: " + t);
        }

        // 2. Replace Stock Control Center Rotate Tile (SRotationLockTile)
        try {
            Class<?> tileCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.qs.tiles.SRotationLockTile", cl);
            if (tileCls != null) {
                XposedBridge.hookAllConstructors(tileCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        sRotTileRef = new WeakReference<>(param.thisObject);
                        try {
                            Object ctxObj = XposedHelpers.getObjectField(param.thisObject, "mContext");
                            if (ctxObj instanceof Context) {
                                ensureStarted((Context) ctxObj);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });

                XposedBridge.hookAllMethods(tileCls, "handleClick", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            sRotTileRef = new WeakReference<>(param.thisObject);
                            Object ctxObj = XposedHelpers.getObjectField(param.thisObject, "mContext");
                            if (ctxObj instanceof Context) {
                                ensureStarted((Context) ctxObj);
                            }
                            boolean nextEnabled = !isGlobalRotateEnabled();
                            XposedBridge.log(TAG + "Stock CC SRotationLockTile clicked -> Global Rotate "
                                    + (nextEnabled ? "ON" : "OFF"));
                            setGlobalForceRotate(nextEnabled, -1, "SRotationLockTile");
                            param.setResult(null);
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "SRotationLockTile.handleClick error: " + t);
                        }
                    }
                });

                XposedBridge.hookAllMethods(tileCls, "handleUpdateState", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            sRotTileRef = new WeakReference<>(param.thisObject);
                            if (param.args == null || param.args.length < 1 || param.args[0] == null) return;
                            Object state = param.args[0];
                            boolean enabled = isGlobalRotateEnabled();
                            try {
                                XposedHelpers.setBooleanField(param.thisObject, "mRotationLocked", !enabled);
                            } catch (Throwable ignored) {
                            }
                            try {
                                XposedHelpers.setBooleanField(state, "value", enabled);
                            } catch (Throwable ignored) {
                            }
                            try {
                                // Tile.STATE_ACTIVE = 2, Tile.STATE_INACTIVE = 1
                                XposedHelpers.setIntField(state, "state", enabled ? 2 : 1);
                            } catch (Throwable ignored) {
                            }
                            try {
                                String label = enabled ? "Global rotate" : "Rotate locked";
                                XposedHelpers.setObjectField(state, "label", label);
                                XposedHelpers.setObjectField(state, "contentDescription", label);
                            } catch (Throwable ignored) {
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "SRotationLockTile.handleUpdateState error: " + t);
                        }
                    }
                });

                XposedBridge.log(TAG + "Replaced SRotationLockTile on Stock Control Center -> Global Force-Rotate");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SRotationLockTile: " + t);
        }

        // 3. Neutralize DeviceStateRotationLockSettingController so folding / DUAL state (0 <-> 4)
        //    never silently overwrites the user's Global Force-Rotate toggle!
        try {
            Class<?> dsRotCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.policy.DeviceStateRotationLockSettingController", cl);
            if (dsRotCls != null) {
                XposedBridge.hookAllMethods(dsRotCls, "readPersistedSetting", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(null);
                    }
                });
                XposedBridge.log(TAG + "Blocked DeviceStateRotationLockSettingController from clobbering rotation on state change");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking DeviceStateRotationLockSettingController: " + t);
        }
    }

    private static void ensureContextFromController(Object ctrl) {
        if (sStarted) return;
        try {
            Object rp = XposedHelpers.getObjectField(ctrl, "mRotationPolicy");
            if (rp != null) {
                Object ctxObj = XposedHelpers.getObjectField(rp, "context");
                if (ctxObj instanceof Context) {
                    ensureStarted((Context) ctxObj);
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Context ctx = (Context) XposedHelpers.callStaticMethod(atCls, "currentApplication");
            if (ctx != null) ensureStarted(ctx);
        } catch (Throwable ignored) {
        }
    }

    public static synchronized void ensureStarted(Context ctx) {
        if (ctx == null) return;
        if (sAppCtx == null) {
            sAppCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        }
        if (sWmService == null) {
            try {
                Class<?> wmgCls = Class.forName("android.view.WindowManagerGlobal");
                sWmService = XposedHelpers.callStaticMethod(wmgCls, "getWindowManagerService");
            } catch (Throwable ignored) {
            }
        }
        if (sStarted) return;
        sStarted = true;

        // Read persisted preference (falling back to live Settings.System.accelerometer_rotation)
        int saved = readSecureInt(sAppCtx, SETTING_GLOBAL_ROTATE, -1);
        boolean sysAuto = readSystemAutoRotate(sAppCtx);
        sGlobalRotateEnabled = (saved != -1) ? (saved != 0) : sysAuto;

        // Read persisted user locked rotation (default 0 upright; NEVER read corrupted Settings.System.user_rotation=2!)
        int savedRot = readSecureInt(sAppCtx, SETTING_LOCKED_ROT, -1);
        if (savedRot >= 0 && savedRot <= 3) {
            sLockedUserRot = savedRot;
        } else {
            sLockedUserRot = 0;
            writeSecureInt(sAppCtx, SETTING_LOCKED_ROT, 0);
        }
        sCoverTargetRot = sLockedUserRot;
        sKeyguardOrAodActive = queryKeyguardOrScreenOff(sAppCtx);

        runOnMain(new Runnable() {
            @Override
            public void run() {
                attachOverlaysOnMain();
                registerObserverOnMain();
                registerVolRotDisplayListenerOnMain();
                // Immediately heal any stale user_rotation=2 and sync BOTH D0 and D1
                applyGlobalRotateOnMain(sGlobalRotateEnabled, sGlobalRotateEnabled ? -1 : sLockedUserRot, "startup");
                emitVolRot(getDisplayRotation(DISPLAY_COVER, sLockedUserRot));
            }
        });
    }

    public static boolean isGlobalRotateEnabled() {
        Context ctx = sAppCtx;
        if (!sStarted && ctx != null) {
            return readSystemAutoRotate(ctx);
        }
        return sGlobalRotateEnabled;
    }

    /**
     * Called on Keyguard show/hide, ACTION_SCREEN_OFF, ACTION_SCREEN_ON, ACTION_USER_PRESENT,
     * and Display 1 DOZE/OFF transitions:
     *  - Whenever AOD (screen off/doze) or Cover Lockscreen (Keyguard + Cover Widgets) is active,
     *    HARD-PINS Display 1 upright (ROTATION_0) via fixedToUserRotation=2 + freezeDisplay(1, 0)
     *    so AOD and Lockscreen widgets NEVER rotate upside-down or sideways!
     *  - On unlock, cleanly restores either the user's exact persisted `sLockedUserRot` (when locked,
     *    with fixedToUserRotation=2 so CoverForceRotate's SCREEN_ORIENTATION_LOCKED can never trap a
     *    wrong angle!) or 360-deg auto-rotate (when unlocked).
     */
    public static void onKeyguardOrScreenChanged(final Boolean explicitKeyguardShowing, final String reason) {
        if (!sStarted || sAppCtx == null) return;
        runOnMain(new Runnable() {
            @Override
            public void run() {
                boolean nowLockedOrOff;
                if (explicitKeyguardShowing != null) {
                    nowLockedOrOff = explicitKeyguardShowing.booleanValue() || queryScreenOffOrDoze(sAppCtx);
                } else {
                    nowLockedOrOff = queryKeyguardOrScreenOff(sAppCtx);
                }
                sKeyguardOrAodActive = nowLockedOrOff;
                attachOverlaysOnMain();

                if (nowLockedOrOff) {
                    // Always hold AOD & Cover Lockscreen Widgets upright at ROTATION_0!
                    pinCoverUprightForKeyguardOrAodOnMain(reason);
                } else if (!sGlobalRotateEnabled) {
                    // Rotate is LOCKED -> always hard-enforce user's persisted locked angle on BOTH displays
                    enforceLockedRotationOnMain(sLockedUserRot, "unlock:" + reason);
                } else if (sDualMirrorActive) {
                    // Global Rotate ON + Swapped D0 -> resume Cover-aligned accel tracker
                    setIgnoreOrientation(DISPLAY_INNER, false);
                    setIgnoreOrientation(DISPLAY_COVER, true);
                    startCoverAccelSensorOnMain();
                    applyDualCoverRotationOnMain(sCoverTargetRot, true);
                } else {
                    // Global Rotate ON + Normal Cover Screen D1 -> release AOD/Lockscreen pin and thaw D1
                    if (System.currentTimeMillis() < sHoldD1ForSensorHubUntilMs) return;
                    clearFixedToUserRotation(DISPLAY_INNER);
                    clearFixedToUserRotation(DISPLAY_COVER);
                    updateOverlayOrientation(sWm0, sOverlay0, sLp0, sAttached0, true);
                    updateOverlayOrientation(sWm1, sOverlay1, sLp1, sAttached1, true);
                    setIgnoreOrientation(DISPLAY_INNER, true);
                    setIgnoreOrientation(DISPLAY_COVER, true);
                    thawDisplay(DISPLAY_COVER);
                    thawDisplay(DISPLAY_INNER);
                }
            }
        });
    }

    /**
     * Ensures Cover Camera on Display 1 rotates cleanly in true Cover Screen orientation:
     *  - Global Force-Rotate ON  -> Display 1 thawed + FULL_SENSOR + fixedToUserRotation=0
     *    so Cover Camera (QuickShot, isRotatableState=true) smoothly rotates 0/90/180/270!
     *  - Global Force-Rotate OFF -> Display 1 stays hard-pinned at `sLockedUserRot`
     *    (fixedToUserRotation=2) while Camera's native CameraOrientationEventManager rotates UI & EXIF!
     */
    public static void setCameraLockActive(final boolean active) {
        if (sCameraLockActive == active) return;
        sCameraLockActive = active;
        if (!sStarted || sAppCtx == null) return;
        runOnMain(new Runnable() {
            @Override
            public void run() {
                attachOverlaysOnMain();
                if (active) {
                    stopCoverAccelSensorOnMain();
                    if (!sGlobalRotateEnabled) {
                        enforceLockedRotationOnMain(sLockedUserRot, "camera-locked");
                        return;
                    }
                    if (System.currentTimeMillis() < sHoldD1ForSensorHubUntilMs) {
                        XposedBridge.log(TAG + "Camera foreground during SensorHub settle -> keeping D1 held until STATE_CLOSED settles");
                        return;
                    }
                    clearFixedToUserRotation(DISPLAY_COVER);
                    updateOverlayOrientation(sWm1, sOverlay1, sLp1, sAttached1, true);
                    setIgnoreOrientation(DISPLAY_COVER, true);
                    thawDisplay(DISPLAY_COVER);
                    XposedBridge.log(TAG + "Camera foreground on Cover D1 -> native Cover rotation active (globalRotate=true)");
                } else {
                    if (isKeyguardOrAodActiveNow()) {
                        pinCoverUprightForKeyguardOrAodOnMain("camera-closed-keyguard");
                        return;
                    }
                    if (!sGlobalRotateEnabled) {
                        enforceLockedRotationOnMain(sLockedUserRot, "camera-closed-locked");
                        return;
                    }
                    clearFixedToUserRotation(DISPLAY_COVER);
                    updateOverlayOrientation(sWm1, sOverlay1, sLp1, sAttached1, true);
                    setIgnoreOrientation(DISPLAY_COVER, true);
                    if (!sDualMirrorActive) {
                        thawDisplay(DISPLAY_COVER);
                    }
                    XposedBridge.log(TAG + "Camera closed -> restored Global Force-Rotate (enabled=true)");
                }
            }
        });
    }

    public static void setGlobalForceRotate(final boolean enabled, final int requestedAngle, final String caller) {
        runOnMain(new Runnable() {
            @Override
            public void run() {
                if (!sStarted && sAppCtx != null) {
                    ensureStarted(sAppCtx);
                }
                applyGlobalRotateOnMain(enabled, requestedAngle, caller);
            }
        });
    }

    public static void verifyAndHealHealth() {
        if (!sStarted || sAppCtx == null) return;
        if (sCameraLockActive) return;
        runOnMain(new Runnable() {
            @Override
            public void run() {
                attachOverlaysOnMain();
                if (isKeyguardOrAodActiveNow()) {
                    pinCoverUprightForKeyguardOrAodOnMain("health-keyguard-aod");
                    return;
                }
                boolean enabled = sGlobalRotateEnabled;
                if (!enabled) {
                    // Rotate is LOCKED -> hard-enforce persisted locked angle on BOTH D0 and D1!
                    enforceLockedRotationOnMain(sLockedUserRot, "health-locked");
                    return;
                }
                clearFixedToUserRotation(DISPLAY_INNER);
                if (sDualMirrorActive) {
                    setIgnoreOrientation(DISPLAY_INNER, false); // Let top-layer CoverForceRotateGlobalD0 drive exact Cover rotation!
                    startCoverAccelSensorOnMain();
                    applyDualCoverRotationOnMain(sCoverTargetRot, false);
                } else {
                    stopCoverAccelSensorOnMain();
                    updateOverlayOrientation(sWm0, sOverlay0, sLp0, sAttached0, true);
                    updateOverlayOrientation(sWm1, sOverlay1, sLp1, sAttached1, true);
                    clearFixedToUserRotation(DISPLAY_COVER);
                    setIgnoreOrientation(DISPLAY_INNER, true);
                    setIgnoreOrientation(DISPLAY_COVER, true);
                }
            }
        });
    }

    /**
     * Called when SwapD0D1 enters STATE_DUAL (4) D0 mirror mode.
     *  - Global Rotate ON  -> uses physical Cover-aligned accelerometer (lsm6dsv) for 360-deg sync.
     *  - Global Rotate OFF -> hard-enforces user's persisted `sLockedUserRot` on BOTH D0 and D1
     *    (NEVER copying a stale/drifted Display 1 rotation!).
     */
    public static void onEnterD0Mode() {
        sDualMirrorActive = true;
        sLastSyncedD1Rot = -1;
        sKeyguardOrAodActive = false;
        if (!sStarted || sAppCtx == null) return;
        if (sCameraLockActive) return;
        runOnMain(new Runnable() {
            @Override
            public void run() {
                attachOverlaysOnMain();
                sPendingRot = -1;

                if (sGlobalRotateEnabled) {
                    int d1StartRot = getDisplayRotation(DISPLAY_COVER, 0);
                    sCoverTargetRot = d1StartRot;
                    clearFixedToUserRotation(DISPLAY_INNER);
                    // MUST set ignoreOrientationRequest=false on Display 0 while in DUAL mirror mode so
                    // Display 0 obeys our top-layer CoverForceRotateGlobalD0 explicit Cover-aligned angle
                    setIgnoreOrientation(DISPLAY_INNER, false);
                    setIgnoreOrientation(DISPLAY_COVER, true);
                    applyDualCoverRotationOnMain(d1StartRot, true);
                    startCoverAccelSensorOnMain();
                } else {
                    // Rotate is LOCKED: NEVER overwrite sLockedUserRot with a transient Display 1 angle!
                    enforceLockedRotationOnMain(sLockedUserRot, "enter-d0-locked");
                }
            }
        });
    }

    /**
     * Re-asserts D0 + D1 alignment in STATE_DUAL (called on display changes / reassert timer).
     */
    public static void onD0RotationChanged() {
        if (!sDualMirrorActive || !sStarted || sAppCtx == null) return;
        runOnMain(new Runnable() {
            @Override
            public void run() {
                if (!sDualMirrorActive) return;
                if (sGlobalRotateEnabled) {
                    applyDualCoverRotationOnMain(sCoverTargetRot, false);
                } else {
                    enforceLockedRotationOnMain(sLockedUserRot, "d0-reassert-locked");
                }
            }
        });
    }

    /**
     * Phase 1 of exiting STATE_DUAL (4) -> STATE_CLOSED (0):
     * Stops the D0 accel tracker and holds Display 1 during the ~200ms SensorHub switchover
     * so Display 1 NEVER briefly flips to STATE_DUAL's inverted ROTATION_180!
     */
    public static void onExitD0ModeHoldD1ForSensorHub() {
        sDualMirrorActive = false;
        sLastSyncedD1Rot = -1;
        sHoldD1ForSensorHubUntilMs = System.currentTimeMillis() + 260L;
        stopCoverAccelSensorOnMain();
        if (!sStarted || sAppCtx == null) return;
        runOnMain(new Runnable() {
            @Override
            public void run() {
                attachOverlaysOnMain();
                if (isKeyguardOrAodActiveNow()) {
                    pinCoverUprightForKeyguardOrAodOnMain("exit-d0-hold-aod");
                    return;
                }
                if (!sGlobalRotateEnabled) {
                    enforceLockedRotationOnMain(sLockedUserRot, "exit-d0-hold-locked");
                    return;
                }
                clearFixedToUserRotation(DISPLAY_INNER);
                updateOverlayOrientation(sWm0, sOverlay0, sLp0, sAttached0, true);
                setIgnoreOrientation(DISPLAY_INNER, true);
                // Keep Display 1 held upright at current Cover angle until SensorHub settles to STATE_CLOSED
                setFixedToUserRotation(DISPLAY_COVER, 2);
                freezeDisplay(DISPLAY_COVER, sCoverTargetRot);
            }
        });
    }

    /**
     * Phase 2 (called ~280ms after cancelBaseStateOverride once SensorHub auto_rotation
     * has switched from STATE_DUAL inverted -> true Cover orientation):
     *  - If AOD / Lockscreen is active -> keeps Display 1 pinned upright (ROTATION_0).
     *  - If Rotate is LOCKED -> keeps BOTH Display 1 & Display 0 hard-pinned at `sLockedUserRot`
     *    (fixedToUserRotation=2, NEVER allowing drift or trapped wrong rotation!).
     *  - If Rotate is UNLOCKED and device is awake+unlocked -> releases hold & thaws Display 1.
     */
    public static void onExitD0Mode() {
        sDualMirrorActive = false;
        sLastSyncedD1Rot = -1;
        sHoldD1ForSensorHubUntilMs = 0L;
        stopCoverAccelSensorOnMain();
        if (!sStarted || sAppCtx == null) return;
        runOnMain(new Runnable() {
            @Override
            public void run() {
                if (sDualMirrorActive) return; // Re-entered D0 before delay fired
                attachOverlaysOnMain();
                if (isKeyguardOrAodActiveNow()) {
                    pinCoverUprightForKeyguardOrAodOnMain("exit-d0-aod");
                    return;
                }
                if (!sGlobalRotateEnabled) {
                    enforceLockedRotationOnMain(sLockedUserRot, "exit-d0-locked");
                    return;
                }
                clearFixedToUserRotation(DISPLAY_INNER);
                clearFixedToUserRotation(DISPLAY_COVER);
                updateOverlayOrientation(sWm0, sOverlay0, sLp0, sAttached0, true);
                updateOverlayOrientation(sWm1, sOverlay1, sLp1, sAttached1, true);
                setIgnoreOrientation(DISPLAY_INNER, true);
                setIgnoreOrientation(DISPLAY_COVER, true);
                thawDisplay(DISPLAY_COVER);
            }
        });
    }

    /**
     * Drives Display 0 to an explicit Cover-Screen rotation (0/1/2/3) via CoverForceRotateGlobalD0's
     * screenOrientation (WITHOUT calling freezeDisplayRotation(0) so accelerometer_rotation stays 1!)
     * and locks Display 1 to the exact same rotation (defeating Samsung's STATE_DUAL ROTATION_180 bug).
     */
    private static void applyDualCoverRotationOnMain(int targetRot, boolean force) {
        targetRot &= 3;
        sCoverTargetRot = targetRot;
        int d0Orient = mapRotationToDisplay0ScreenOrientation(targetRot);
        updateOverlayOrientation(sWm0, sOverlay0, sLp0, sAttached0, d0Orient);
        updateOverlayOrientation(sWm1, sOverlay1, sLp1, sAttached1, ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
        syncD1FixedRotationOnMain(targetRot, force);
        emitVolRot(targetRot);
        Runnable cb = sOnRotationAppliedCallback;
        if (cb != null) {
            try { cb.run(); } catch (Throwable ignored) {}
        }
    }

    /**
     * Maps desired Surface.ROTATION_0/90/180/270 to the exact ActivityInfo.SCREEN_ORIENTATION_*
     * constant for Display 0 based on Display 0's current natural orientation (landscape 1040x908
     * vs portrait 1080x1920/2640).
     */
    private static int mapRotationToDisplay0ScreenOrientation(int rot) {
        boolean naturalLandscape = isDisplay0NaturalLandscape();
        if (naturalLandscape) {
            // Verified live on Z Flip 5 Display 0 at 1040x908:
            // mLandscapeRotation=0, mUpsideDownRotation=1(90), mSeascapeRotation=2(180), mPortraitRotation=3(270)
            switch (rot & 3) {
                case 0: return ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
                case 1: return ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT;
                case 2: return ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE;
                case 3: return ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
            }
        } else {
            // Verified live on Z Flip 5 Display 0 at 1080x1920/2640:
            // mPortraitRotation=0, mLandscapeRotation=1(90), mUpsideDownRotation=2(180), mSeascapeRotation=3(270)
            switch (rot & 3) {
                case 0: return ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
                case 1: return ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
                case 2: return ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT;
                case 3: return ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE;
            }
        }
        return ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
    }

    private static boolean isDisplay0NaturalLandscape() {
        try {
            Context ctx = sAppCtx;
            if (ctx != null) {
                DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
                Display d0 = dm != null ? dm.getDisplay(DISPLAY_INNER) : null;
                if (d0 != null) {
                    Point p = new Point();
                    d0.getRealSize(p);
                    int r = d0.getRotation() & 3;
                    int natW = (r == 1 || r == 3) ? p.y : p.x;
                    int natH = (r == 1 || r == 3) ? p.x : p.y;
                    if (natW > 0 && natH > 0) {
                        return natW >= natH;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return true; // Default D0 swap mode is 1040x908 (landscape)
    }

    private static void startCoverAccelSensorOnMain() {
        if (sSensorRegistered || sAppCtx == null) return;
        try {
            if (sSensorMgr == null) {
                sSensorMgr = (SensorManager) sAppCtx.getSystemService(Context.SENSOR_SERVICE);
            }
            if (sSensorMgr == null) return;
            Sensor accel = sSensorMgr.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if (accel == null) return;

            if (sAccelListener == null) {
                sAccelListener = new SensorEventListener() {
                    @Override
                    public void onSensorChanged(SensorEvent event) {
                        if (!sDualMirrorActive || !sGlobalRotateEnabled || event == null || event.values == null || event.values.length < 3) {
                            return;
                        }
                        // Verified live on folded Galaxy Z Flip 5:
                        // Lower-half lsm6dsv is rotated 180 deg around X relative to the Cover Screen:
                        //   Cover UPRIGHT (ROTATION_0)     -> lsm6dsv = (-0.25, -8.99, -5.60)
                        //   Cover UPSIDE-DOWN (ROTATION_180) -> lsm6dsv = (~0, +8.99, -5.60)
                        //   Cover 90 CCW (ROTATION_90)     -> lsm6dsv = (+9.8, ~0, ~0)
                        //   Cover 90 CW  (ROTATION_270)    -> lsm6dsv = (-9.8, ~0, ~0)
                        // Transform Rx(180 deg) into Cover Screen frame: (cx = +ax, cy = -ay, cz = -az).
                        float cx = event.values[0];
                        float cy = -event.values[1];
                        float cz = -event.values[2];
                        // Standard AOSP OrientationEventListener math on Cover Screen frame (cx, cy, cz):
                        float x = -cx;
                        float y = -cy;
                        float z = -cz;
                        float magSq = x * x + y * y;
                        // Ignore when phone is nearly flat on a table (< ~27 deg tilt)
                        if (magSq * 4.0f < z * z) {
                            sPendingRot = -1;
                            return;
                        }
                        float angle = (float) (Math.atan2(-y, x) * 57.29577957855);
                        int orient = 90 - Math.round(angle);
                        while (orient >= 360) orient -= 360;
                        while (orient < 0) orient += 360;

                        int candidate = orientationDegreesToRotationWithHysteresis(orient, sCoverTargetRot);
                        if (candidate < 0 || candidate == sCoverTargetRot) {
                            sPendingRot = -1;
                            return;
                        }
                        long now = System.currentTimeMillis();
                        if (candidate != sPendingRot) {
                            sPendingRot = candidate;
                            sPendingRotSinceMs = now;
                        } else if (now - sPendingRotSinceMs >= 160L) {
                            final int applyRot = candidate;
                            final int degForLog = orient;
                            sPendingRot = -1;
                            runOnMain(new Runnable() {
                                @Override
                                public void run() {
                                    if (sDualMirrorActive && sGlobalRotateEnabled) {
                                        XposedBridge.log(TAG + "Cover-aligned accel -> rot=" + applyRot
                                                + " (orient=" + degForLog + " deg)");
                                        applyDualCoverRotationOnMain(applyRot, false);
                                    }
                                }
                            });
                        }
                    }

                    @Override
                    public void onAccuracyChanged(Sensor sensor, int accuracy) {
                    }
                };
            }

            sSensorMgr.registerListener(sAccelListener, accel, SensorManager.SENSOR_DELAY_UI, getMainHandler());
            sSensorRegistered = true;
            XposedBridge.log(TAG + "Started Cover-aligned accelerometer tracker for D0 mirror mode");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "startCoverAccelSensorOnMain error: " + t);
        }
    }

    private static void stopCoverAccelSensorOnMain() {
        if (!sSensorRegistered) return;
        sSensorRegistered = false;
        sPendingRot = -1;
        try {
            if (sSensorMgr != null && sAccelListener != null) {
                sSensorMgr.unregisterListener(sAccelListener);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Converts 0..359 deg orientation to Surface.ROTATION_0/90/180/270 with +/- 28 deg acceptance
     * cones (leaving a 34 deg hysteresis deadband between quadrants so rotation never jitters).
     */
    private static int orientationDegreesToRotationWithHysteresis(int deg, int currentRot) {
        // Quadrant centers:
        // ROTATION_0   (0) -> 0 deg
        // ROTATION_270 (3) -> 90 deg
        // ROTATION_180 (2) -> 180 deg
        // ROTATION_90  (1) -> 270 deg
        if (deg >= 332 || deg <= 28) return 0;
        if (deg >= 62 && deg <= 118) return 3;
        if (deg >= 152 && deg <= 208) return 2;
        if (deg >= 242 && deg <= 298) return 1;
        return currentRot;
    }

    private static void syncD1FixedRotationOnMain(int targetRot, boolean force) {
        targetRot &= 3;
        if (!force && sLastSyncedD1Rot == targetRot) {
            return;
        }
        sLastSyncedD1Rot = targetRot;
        // Display 1 ONLY (never Display 0!) -> does NOT touch Settings.System.accelerometer_rotation!
        setFixedToUserRotation(DISPLAY_COVER, 2);
        freezeDisplay(DISPLAY_COVER, targetRot);
        XposedBridge.log(TAG + "Synced D1+D0 rotation -> Cover rot=" + targetRot + " (STATE_DUAL upright lock)");
    }

    private static void attachOverlaysOnMain() {
        Context ctx = sAppCtx;
        if (ctx == null) return;
        DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
        if (dm == null) return;

        if (!sAttached0 || sOverlay0 == null) {
            try {
                Display d0 = dm.getDisplay(DISPLAY_INNER);
                if (d0 != null) {
                    Context c0 = ctx.createDisplayContext(d0);
                    sWm0 = (WindowManager) c0.getSystemService(Context.WINDOW_SERVICE);
                    if (sWm0 != null) {
                        sOverlay0 = createOverlayView(c0);
                        sLp0 = createOverlayParams("CoverForceRotateGlobalD0", sGlobalRotateEnabled);
                        sWm0.addView(sOverlay0, sLp0);
                        sAttached0 = true;
                        XposedBridge.log(TAG + "Attached Display 0 GlobalForceRotate overlay (enabled=" + sGlobalRotateEnabled + ")");
                    }
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + "attach Display 0 overlay error: " + t);
            }
        }

        if (!sAttached1 || sOverlay1 == null) {
            try {
                Display d1 = dm.getDisplay(DISPLAY_COVER);
                if (d1 != null) {
                    Context c1 = ctx.createDisplayContext(d1);
                    sWm1 = (WindowManager) c1.getSystemService(Context.WINDOW_SERVICE);
                    if (sWm1 != null) {
                        sOverlay1 = createOverlayView(c1);
                        sLp1 = createOverlayParams("CoverForceRotateGlobalD1", sGlobalRotateEnabled);
                        sWm1.addView(sOverlay1, sLp1);
                        sAttached1 = true;
                        XposedBridge.log(TAG + "Attached Display 1 GlobalForceRotate overlay (enabled=" + sGlobalRotateEnabled + ")");
                    }
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + "attach Display 1 overlay error: " + t);
            }
        }
    }

    private static View createOverlayView(Context displayCtx) {
        View v = new View(displayCtx);
        v.setBackgroundColor(0x00000000);
        v.setClickable(false);
        v.setFocusable(false);
        return v;
    }

    private static WindowManager.LayoutParams createOverlayParams(String title, boolean enabled) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                1,
                1,
                TYPE_NAVIGATION_BAR_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.x = 0;
        lp.y = 0;
        lp.screenOrientation = enabled
                ? ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                : ActivityInfo.SCREEN_ORIENTATION_LOCKED;
        lp.setTitle(title);
        try {
            XposedHelpers.setIntField(lp, "layoutInDisplayCutoutMode", 3);
        } catch (Throwable ignored) {
        }
        try {
            int pf = XposedHelpers.getIntField(lp, "privateFlags");
            XposedHelpers.setIntField(lp, "privateFlags", pf | PRIVATE_FLAG_TRUSTED_OVERLAY);
        } catch (Throwable ignored) {
        }
        return lp;
    }

    private static void updateOverlayOrientation(WindowManager wm, View v, WindowManager.LayoutParams lp,
                                                 boolean attached, boolean enabled) {
        int desired = enabled
                ? ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                : ActivityInfo.SCREEN_ORIENTATION_LOCKED;
        updateOverlayOrientation(wm, v, lp, attached, desired);
    }

    private static void updateOverlayOrientation(WindowManager wm, View v, WindowManager.LayoutParams lp,
                                                 boolean attached, int desiredOrientation) {
        if (!attached || wm == null || v == null || lp == null) return;
        if (v.getVisibility() != View.VISIBLE) {
            v.setVisibility(View.VISIBLE);
        }
        if (lp.screenOrientation != desiredOrientation) {
            lp.screenOrientation = desiredOrientation;
            try {
                wm.updateViewLayout(v, lp);
            } catch (Throwable t) {
                XposedBridge.log(TAG + "updateOverlayOrientation error: " + t);
            }
        }
    }

    private static void registerObserverOnMain() {
        if (sSettingsObserver != null || sAppCtx == null) return;
        try {
            ContentResolver cr = sAppCtx.getContentResolver();
            Handler h = getMainHandler();
            if (cr == null || h == null) return;
            sSettingsObserver = new ContentObserver(h) {
                @Override
                public void onChange(boolean selfChange) {
                    if (System.currentTimeMillis() < sSuppressObserverUntilMs) return;
                    boolean sysAuto = readSystemAutoRotate(sAppCtx);
                    if (sysAuto != sGlobalRotateEnabled) {
                        XposedBridge.log(TAG + "External Settings.System.accelerometer_rotation -> " + sysAuto);
                        applyGlobalRotateOnMain(sysAuto, -1, "SettingsObserver");
                    }
                }
            };
            cr.registerContentObserver(
                    Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION),
                    false,
                    sSettingsObserver);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "registerObserverOnMain error: " + t);
        }
    }

    private static void applyGlobalRotateOnMain(boolean enabled, int requestedAngle, String caller) {
        attachOverlaysOnMain();
        sGlobalRotateEnabled = enabled;
        sSuppressObserverUntilMs = System.currentTimeMillis() + 500L;

        Context ctx = sAppCtx;
        if (ctx != null) {
            writeSecureInt(ctx, SETTING_GLOBAL_ROTATE, enabled ? 1 : 0);
        }

        if (enabled) {
            if (isKeyguardOrAodActiveNow()) {
                // Keep AOD & Cover Lockscreen Widgets upright even if auto-rotate is enabled;
                // unlock will immediately thaw Display 1!
                pinCoverUprightForKeyguardOrAodOnMain("enable-while-locked:" + caller);
                // Ensure Settings.System.accelerometer_rotation stays 1 without freezing D0
                thawDisplay(DISPLAY_INNER);
                notifyRotationControllers(false);
                return;
            }

            // Step 1: Release fixedToUserRotation on D0 (and on D1 when not in DUAL mirror)
            clearFixedToUserRotation(DISPLAY_INNER);
            if (!sDualMirrorActive) {
                clearFixedToUserRotation(DISPLAY_COVER);
            }

            // Step 2: Update BOTH top-layer overlays FIRST
            if (sDualMirrorActive) {
                int d0Orient = mapRotationToDisplay0ScreenOrientation(sCoverTargetRot);
                updateOverlayOrientation(sWm0, sOverlay0, sLp0, sAttached0, d0Orient);
                updateOverlayOrientation(sWm1, sOverlay1, sLp1, sAttached1, ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
            } else {
                updateOverlayOrientation(sWm0, sOverlay0, sLp0, sAttached0, true);
                updateOverlayOrientation(sWm1, sOverlay1, sLp1, sAttached1, true);
            }

            // Step 3: Sync ignoreOrientationRequest on BOTH displays
            setIgnoreOrientation(DISPLAY_INNER, !sDualMirrorActive);
            setIgnoreOrientation(DISPLAY_COVER, true);

            // Step 4: Thaw BOTH displays cleanly
            if (!sDualMirrorActive) {
                stopCoverAccelSensorOnMain();
                thawDisplay(DISPLAY_COVER);
            }
            thawDisplay(DISPLAY_INNER);
            if (sDualMirrorActive) {
                startCoverAccelSensorOnMain();
                applyDualCoverRotationOnMain(sCoverTargetRot, true);
                Handler h = getMainHandler();
                if (h != null) {
                    h.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (sDualMirrorActive && sGlobalRotateEnabled) {
                                applyDualCoverRotationOnMain(sCoverTargetRot, true);
                            }
                        }
                    }, 180L);
                }
            }
            XposedBridge.log(TAG + "Global Force-Rotate ON (D0 + D1: Cover-aligned FULL_SENSOR + ignoreOrientation=true + thawed, dual="
                    + sDualMirrorActive + ", caller=" + caller + ")");
        } else {
            // Lock BOTH displays to the live angle the user is viewing and persist it!
            int lockRot;
            if (requestedAngle >= 0 && requestedAngle <= 3) {
                lockRot = requestedAngle;
            } else if (isKeyguardOrAodActiveNow()) {
                lockRot = sLockedUserRot;
            } else {
                lockRot = sDualMirrorActive ? sCoverTargetRot : getDisplayRotation(DISPLAY_COVER, sLockedUserRot);
            }
            lockRot &= 3;
            sLockedUserRot = lockRot;
            if (ctx != null) {
                writeSecureInt(ctx, SETTING_LOCKED_ROT, lockRot);
            }
            if (isKeyguardOrAodActiveNow()) {
                pinCoverUprightForKeyguardOrAodOnMain("lock-while-keyguard:" + caller);
            } else {
                enforceLockedRotationOnMain(lockRot, caller);
            }
            XposedBridge.log(TAG + "Global Force-Rotate OFF (D0 + D1: HARD-LOCKED fixedToUserRotation=2 at rot=" + lockRot
                    + ", dual=" + sDualMirrorActive + ", caller=" + caller + ")");
        }

        // Step 5: Notify Stock Control Center, QQS, Cover CC & Detail Views immediately
        notifyRotationControllers(!enabled);
    }

    /**
     * Hard-enforces a locked rotation (`targetRot`) on BOTH Display 1 AND Display 0 using
     * `setFixedToUserRotation(id, 2)` + `freezeDisplay(id, targetRot)` + `Settings.System.user_rotation`.
     * Because `mFixedToUserRotation=2` short-circuits AOSP DisplayRotation BEFORE checking
     * `SCREEN_ORIENTATION_LOCKED` on CoverForceRotate / CoverForceRotateGlobalD1, neither Display 1
     * nor Display 0 can EVER get trapped sideways or upside-down after swapping screens!
     */
    private static void enforceLockedRotationOnMain(int targetRot, String reason) {
        targetRot &= 3;
        stopCoverAccelSensorOnMain();
        sSuppressObserverUntilMs = System.currentTimeMillis() + 500L;
        sCoverTargetRot = targetRot;
        sLastSyncedD1Rot = targetRot;

        int d0Orient = mapRotationToDisplay0ScreenOrientation(targetRot);
        updateOverlayOrientation(sWm0, sOverlay0, sLp0, sAttached0, d0Orient);
        updateOverlayOrientation(sWm1, sOverlay1, sLp1, sAttached1, ActivityInfo.SCREEN_ORIENTATION_LOCKED);
        setIgnoreOrientation(DISPLAY_INNER, false);
        setIgnoreOrientation(DISPLAY_COVER, false);

        setFixedToUserRotation(DISPLAY_COVER, 2);
        setFixedToUserRotation(DISPLAY_INNER, 2);
        freezeDisplay(DISPLAY_COVER, targetRot);
        freezeDisplay(DISPLAY_INNER, targetRot);
        writeSystemUserRotation(sAppCtx, targetRot);
        emitVolRot(targetRot);
    }

    /**
     * Hard-pins Display 1 upright (ROTATION_0) during AOD (screen off/doze) and Cover Lockscreen
     * (Keyguard + Cover Screen Widgets) so they NEVER appear rotated sideways or upside-down!
     * Does NOT freeze Display 0 when Global Rotate is ON, so Settings.System.accelerometer_rotation
     * stays 1 cleanly.
     */
    private static void pinCoverUprightForKeyguardOrAodOnMain(String reason) {
        stopCoverAccelSensorOnMain();
        sSuppressObserverUntilMs = System.currentTimeMillis() + 500L;
        sLastSyncedD1Rot = 0;

        updateOverlayOrientation(sWm1, sOverlay1, sLp1, sAttached1, ActivityInfo.SCREEN_ORIENTATION_LOCKED);
        setIgnoreOrientation(DISPLAY_COVER, false);
        setFixedToUserRotation(DISPLAY_COVER, 2);
        freezeDisplay(DISPLAY_COVER, 0);
        writeSystemUserRotation(sAppCtx, 0);
        emitVolRot(0);

        if (!sGlobalRotateEnabled) {
            int d0Orient = mapRotationToDisplay0ScreenOrientation(0);
            updateOverlayOrientation(sWm0, sOverlay0, sLp0, sAttached0, d0Orient);
            setIgnoreOrientation(DISPLAY_INNER, false);
            setFixedToUserRotation(DISPLAY_INNER, 2);
            freezeDisplay(DISPLAY_INNER, 0);
        }
    }

    private static boolean isKeyguardOrAodActiveNow() {
        return sKeyguardOrAodActive || queryKeyguardOrScreenOff(sAppCtx);
    }

    private static boolean queryScreenOffOrDoze(Context ctx) {
        if (ctx == null) return false;
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) return true;
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            Display d1 = dm != null ? dm.getDisplay(DISPLAY_COVER) : null;
            if (d1 != null && d1.getState() != Display.STATE_ON) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean queryKeyguardOrScreenOff(Context ctx) {
        if (ctx == null) return false;
        if (queryScreenOffOrDoze(ctx)) return true;
        try {
            KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked()) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void emitVolRot(int rot) {
        int r = rot & 3;
        if (r == sLastVolRotEmitted) return;
        sLastVolRotEmitted = r;
        XposedBridge.log("SwapD0D1: VOL_ROT=" + r);
    }

    private static void registerVolRotDisplayListenerOnMain() {
        if (sVolRotDisplayListener != null || sAppCtx == null) return;
        try {
            final DisplayManager dm = (DisplayManager) sAppCtx.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return;
            sVolRotDisplayListener = new DisplayManager.DisplayListener() {
                @Override public void onDisplayAdded(int displayId) {}
                @Override public void onDisplayRemoved(int displayId) {}

                @Override
                public void onDisplayChanged(int displayId) {
                    if (displayId != DISPLAY_COVER) return;
                    if (sDualMirrorActive) {
                        emitVolRot(sCoverTargetRot);
                    } else {
                        emitVolRot(getDisplayRotation(DISPLAY_COVER, 0));
                    }
                }
            };
            dm.registerDisplayListener(sVolRotDisplayListener, getMainHandler());
        } catch (Throwable ignored) {
        }
    }

    private static void writeSystemUserRotation(Context ctx, int rot) {
        if (ctx == null) return;
        try {
            Settings.System.putInt(ctx.getContentResolver(), Settings.System.USER_ROTATION, rot & 3);
        } catch (Throwable ignored) {
        }
    }

    private static void notifyRotationControllers(final boolean locked) {
        Object ctrl = sRotCtrlRef.get();
        if (ctrl != null) {
            try {
                Object cbs = XposedHelpers.getObjectField(ctrl, "mCallbacks");
                if (cbs instanceof Collection) {
                    for (Object cb : (Collection<?>) cbs) {
                        if (cb == null) continue;
                        try {
                            XposedHelpers.callMethod(cb, "onRotationLockStateChanged",
                                    Boolean.valueOf(locked), Boolean.TRUE);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        Object tile = sRotTileRef.get();
        if (tile != null) {
            try {
                XposedHelpers.callMethod(tile, "refreshState");
            } catch (Throwable ignored) {
            }
        }
    }

    private static void clearFixedToUserRotation(int displayId) {
        setFixedToUserRotation(displayId, 0);
    }

    private static void setFixedToUserRotation(int displayId, int mode) {
        Object wm = getWmService();
        if (wm == null) return;
        try {
            XposedHelpers.callMethod(wm, "setFixedToUserRotation",
                    Integer.valueOf(displayId), Integer.valueOf(mode));
        } catch (Throwable ignored) {
        }
    }

    private static void setIgnoreOrientation(int displayId, boolean ignore) {
        Object wm = getWmService();
        if (wm == null) return;
        try {
            XposedHelpers.callMethod(wm, "setIgnoreOrientationRequest",
                    Integer.valueOf(displayId), Boolean.valueOf(ignore));
        } catch (Throwable t) {
            XposedBridge.log(TAG + "setIgnoreOrientationRequest(" + displayId + ", " + ignore + ") error: " + t);
        }
    }

    private static void thawDisplay(int displayId) {
        Object wm = getWmService();
        if (wm == null) return;
        try {
            XposedHelpers.callMethod(wm, "thawDisplayRotation",
                    Integer.valueOf(displayId), "GlobalForceRotate");
        } catch (Throwable t1) {
            try {
                XposedHelpers.callMethod(wm, "thawDisplayRotation", Integer.valueOf(displayId));
            } catch (Throwable t2) {
                XposedBridge.log(TAG + "thawDisplayRotation(" + displayId + ") error: " + t2);
            }
        }
    }

    private static void freezeDisplay(int displayId, int rot) {
        Object wm = getWmService();
        if (wm == null) return;
        try {
            XposedHelpers.callMethod(wm, "freezeDisplayRotation",
                    Integer.valueOf(displayId), Integer.valueOf(rot), "GlobalForceRotate");
        } catch (Throwable t1) {
            try {
                XposedHelpers.callMethod(wm, "freezeDisplayRotation",
                        Integer.valueOf(displayId), Integer.valueOf(rot));
            } catch (Throwable t2) {
                XposedBridge.log(TAG + "freezeDisplayRotation(" + displayId + ", " + rot + ") error: " + t2);
            }
        }
    }

    private static Object getWmService() {
        if (sWmService == null) {
            try {
                Class<?> wmgCls = Class.forName("android.view.WindowManagerGlobal");
                sWmService = XposedHelpers.callStaticMethod(wmgCls, "getWindowManagerService");
            } catch (Throwable ignored) {
            }
        }
        return sWmService;
    }

    private static int getDisplayRotation(int displayId, int fallback) {
        try {
            Context ctx = sAppCtx;
            if (ctx != null) {
                DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
                Display d = dm != null ? dm.getDisplay(displayId) : null;
                if (d != null) return d.getRotation();
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static boolean readSystemAutoRotate(Context ctx) {
        if (ctx == null) return false;
        try {
            return Settings.System.getInt(ctx.getContentResolver(),
                    Settings.System.ACCELEROMETER_ROTATION, 0) == 1;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int readSecureInt(Context ctx, String key, int defVal) {
        if (ctx == null) return defVal;
        try {
            return Settings.Secure.getInt(ctx.getContentResolver(), key, defVal);
        } catch (Throwable ignored) {
            return defVal;
        }
    }

    private static void writeSecureInt(Context ctx, String key, int val) {
        if (ctx == null) return;
        try {
            Settings.Secure.putInt(ctx.getContentResolver(), key, val);
        } catch (Throwable ignored) {
        }
    }
}
