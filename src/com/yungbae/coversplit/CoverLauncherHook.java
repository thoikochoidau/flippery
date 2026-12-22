package com.yungbae.coversplit;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.view.Display;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Disables Samsung TouchWizHome's stock Cover Screen (Display 1) gesture monitors so
 * flippery's custom RecentsTransition-backed CoverGestureEngine inside SystemUI owns
 * 100% of Display 1 bottom gestures with zero monitor competition or double-handling.
 *
 * Keeps SystemWindowManagerWrapper.getFocusedDisplayId() -> Display 1 so native
 * One UI Recents continues to open directly on the Cover Screen.
 */
public final class CoverLauncherHook {
    private static final String TAG = "CoverSplit:Launcher: ";
    private static final int COVER_DISPLAY_ID = 1;

    static final int PROTOCOL_VERSION = 106;
    static final String ACTION_LAUNCHER_GESTURES_READY =
            "com.yungbae.coversplit.NATIVE_LAUNCHER_GESTURES_READY";
    static final String ACTION_PING_LAUNCHER_HOOK =
            "com.yungbae.coversplit.PING_LAUNCHER_HOOK";
    static final String ACTION_COVER_PANEL_STATE =
            "com.yungbae.coversplit.COVER_PANEL_STATE";

    private static volatile Context sAppCtx;

    private CoverLauncherHook() {
    }

    public static void installHooks(final ClassLoader cl) {
        XposedBridge.log(TAG + "Loaded into com.sec.android.app.launcher (flippery v12.0 — stock D1 gestures disabled)");

        // 1. Report Display 1 as focused display when Cover-only is active
        //    so native One UI Recents still targets Display 1 cleanly.
        try {
            Class<?> wmWrapClass = XposedHelpers.findClassIfExists(
                    "com.honeyspace.sdk.SystemWindowManagerWrapper", cl);
            if (wmWrapClass != null) {
                XposedBridge.hookAllMethods(wmWrapClass, "getFocusedDisplayId", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (isCoverOnlyActive()) {
                                param.setResult(Integer.valueOf(COVER_DISPLAY_ID));
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + "Hooked SystemWindowManagerWrapper.getFocusedDisplayId -> D1");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SystemWindowManagerWrapper: " + t);
        }

        // 2. Disable stock Display 1 GestureInputHandler & dispose extra-swipe-up monitors
        //    so flippery's custom CoverHomeNavigator + CoverGestureEngine has exclusive control.
        try {
            Class<?> gihClass = XposedHelpers.findClassIfExists(
                    "com.honeyspace.gesture.GestureInputHandler", cl);
            if (gihClass != null) {
                XposedBridge.hookAllConstructors(gihClass, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object ctxObj = XposedHelpers.getObjectField(param.thisObject, "context");
                            if (ctxObj instanceof Context && sAppCtx == null) {
                                Context c = (Context) ctxObj;
                                sAppCtx = c.getApplicationContext() != null ? c.getApplicationContext() : c;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });

                // NOTE: Do NOT dispose InputEventReceiver inside setMonitor — TouchInteractionService
                // cleans up its own DisplayResource on rotation/navMode changes and double-dispose
                // throws IllegalStateException. Short-circuiting onInputEvent() below makes the spy
                // monitor a 100% passive no-op without ever pilfering or crashing cleanup().
                XposedBridge.hookAllMethods(gihClass, "onInputEvent", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            int handlerDisp = getIntFieldSafe(param.thisObject, "displayId", 0);
                            int evDisp = (param.args != null && param.args.length >= 1
                                    && param.args[0] instanceof Integer)
                                    ? (Integer) param.args[0]
                                    : handlerDisp;
                            if (handlerDisp == COVER_DISPLAY_ID || evDisp == COVER_DISPLAY_ID) {
                                param.setResult(null);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });

                XposedBridge.log(TAG + "Disabled stock GestureInputHandler on Display 1 (custom engine active)");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed disabling GestureInputHandler on D1: " + t);
        }
    }

    private static boolean isCoverOnlyActive() {
        Context ctx = sAppCtx;
        if (ctx == null) return false;
        try {
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return false;
            Display d1 = dm.getDisplay(COVER_DISPLAY_ID);
            // The inner screen (display 0) is DEAD on this device, so its state is IGNORED: gate
            // only on the cover (display 1) being ON. This previously also required display 0 to be
            // OFF, so anything that spuriously woke the dead inner screen (notably the cover unlock
            // bouncer) flipped this false and made getFocusedDisplayId report display 0 - which sent
            // native Recents to the dead display. See memory "zflip-inner-screen-dead".
            return d1 != null && d1.getState() == Display.STATE_ON;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int getIntFieldSafe(Object obj, String fieldName, int def) {
        if (obj == null) return def;
        try {
            return XposedHelpers.getIntField(obj, fieldName);
        } catch (Throwable ignored) {
            return def;
        }
    }
}
