package com.yungbae.coversplit;

import android.app.ActivityOptions;
import android.app.Notification;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.view.Display;
import android.view.WindowManager;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Treats Cover Screen (Display 1) as the primary Display 0 whenever Display 0 (inner screen)
 * is OFF and Display 1 is ON — designed for Galaxy Z Flip devices with a broken inner screen.
 *
 * Strictly gated by:
 *   1. Display 1 == STATE_ON && Display 0 != STATE_ON (never breaks Display 0 if repaired/used).
 *   2. Live kill-switch: Settings.Global "coversplit_d1_as_d0" (default 1 = ON; set 0 to disable).
 *
 * SystemUI hooks (active immediately after SystemUI restart):
 *   - Routes QS tile long-presses, Settings, and Notification launches directly to Display 1.
 *   - Unlocks all cover notifications to launch apps directly on Display 1 (no "Open phone" block).
 *   - Unlocks extended/remote notification views on Display 1.
 *
 * system_server hooks (active system-wide after reboot):
 *   - LaunchParamsUtil.getPreferredLaunchTaskDisplayArea: redirects ALL Display 0 activity launches
 *     (apps, Settings, permissions, package installer, share sheets, deep links, existing D0 tasks)
 *     to Display 1 (excluding inner-only Home/Dream/AOD).
 *   - CoverLauncherPropertyController: unlocks ALL packages for Cover Screen (no allowlist limit).
 *   - WindowManagerService.addWindow: redirects Display 0 system dialogs, alerts, toasts, power
 *     dialogs, volume overlays, and floating app overlays to Display 1 (never touches D0 chrome).
 */
public final class CoverPrimaryDisplay {
    private static final String TAG = "CoverSplit:D1AsD0: ";
    private static final int COVER_DISPLAY_ID = 1;
    static final String SETTING_ENABLED = "coversplit_d1_as_d0";

    private static final String KEY_LAUNCH_DISPLAY_ID = "android.activity.launchDisplayId";
    private static volatile Context sSystemServerCtx;

    // Safe user-facing window types to redirect from Display 0 -> Display 1 when inner screen is OFF
    private static boolean isRedirectableOverlayType(int type) {
        switch (type) {
            case 2003: // TYPE_SYSTEM_ALERT (USB debug, VPN, Cast/Screen capture, system alerts)
            case 2005: // TYPE_TOAST
            case 2008: // TYPE_SYSTEM_DIALOG (GlobalActions / Power / Shutdown dialogs)
            case 2009: // TYPE_KEYGUARD_DIALOG
            case 2010: // TYPE_SYSTEM_ERROR (Crash / ANR / permission dialogs)
            case 2020: // TYPE_VOLUME_OVERLAY
            case 2038: // TYPE_APPLICATION_OVERLAY (Floating apps / chat heads / tools)
                return true;
            default:
                return false;
        }
    }

    public static boolean isEnabled(Context ctx) {
        if (ctx == null) return true;
        try {
            return Settings.Global.getInt(ctx.getContentResolver(), SETTING_ENABLED, 1) != 0;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setEnabled(Context ctx, boolean enabled) {
        if (ctx == null) return;
        try {
            Settings.Global.putInt(ctx.getContentResolver(), SETTING_ENABLED, enabled ? 1 : 0);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "setEnabled error: " + t);
        }
    }

    private static boolean isCoverOnlyActiveFromContext(Context ctx) {
        if (ctx == null) return false;
        if (!isEnabled(ctx)) return false;
        try {
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return false;
            Display d0 = dm.getDisplay(Display.DEFAULT_DISPLAY);
            Display d1 = dm.getDisplay(COVER_DISPLAY_ID);
            if (d1 == null) return false;
            return d1.getState() == Display.STATE_ON
                    && (d0 == null || d0.getState() != Display.STATE_ON);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isCoverOnlyActiveFromRoot(Object rwc, Context ctx) {
        if (rwc == null) return false;
        if (ctx != null && !isEnabled(ctx)) return false;
        try {
            Object dc0 = XposedHelpers.getObjectField(rwc, "mDefaultDisplay");
            Object dc1 = XposedHelpers.callMethod(rwc, "getDisplayContent", COVER_DISPLAY_ID);
            if (dc0 == null || dc1 == null) return false;
            Object info0 = XposedHelpers.getObjectField(dc0, "mDisplayInfo");
            Object info1 = XposedHelpers.getObjectField(dc1, "mDisplayInfo");
            if (info0 == null || info1 == null) return false;
            int state0 = XposedHelpers.getIntField(info0, "state");
            int state1 = XposedHelpers.getIntField(info1, "state");
            return state1 == Display.STATE_ON && state0 != Display.STATE_ON;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // =========================================================================
    // PART 1: SystemUI hooks (take effect immediately on SystemUI restart)
    // =========================================================================
    public static void installSystemUiHooks(final ClassLoader cl) {
        // 1. LegacyActivityStarterInternalImpl: route QS tile long-press, Settings & Notification
        //    activity starts to Display 1 whenever Display 1 is ON and Display 0 is OFF.
        try {
            Class<?> starterClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.phone.LegacyActivityStarterInternalImpl", cl);
            if (starterClass != null) {
                XposedBridge.hookAllMethods(starterClass, "getCurrentShadeDisplayId$1", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Context ctx = (Context) XposedHelpers.callMethod(param.thisObject, "getCurrentShadeContext$1");
                            if (ctx != null && isCoverOnlyActiveFromContext(ctx)) {
                                param.setResult(Integer.valueOf(COVER_DISPLAY_ID));
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });

                XC_MethodHook retargetOptionsHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Context ctx = (Context) XposedHelpers.callMethod(param.thisObject, "getCurrentShadeContext$1");
                            if (ctx == null || !isCoverOnlyActiveFromContext(ctx)) return;
                            if (param.args == null) return;
                            for (int i = 0; i < param.args.length; i++) {
                                Object arg = param.args[i];
                                if (arg instanceof ActivityOptions) {
                                    retargetActivityOptions((ActivityOptions) arg);
                                } else if (arg instanceof Bundle) {
                                    Bundle b = (Bundle) arg;
                                    int cur = b.getInt(KEY_LAUNCH_DISPLAY_ID, -1);
                                    if (cur <= 0) {
                                        b.putInt(KEY_LAUNCH_DISPLAY_ID, COVER_DISPLAY_ID);
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                };
                XposedBridge.hookAllMethods(starterClass, "startActivityDismissingKeyguard", retargetOptionsHook);
                XposedBridge.hookAllMethods(starterClass, "startPendingIntentDismissingKeyguard", retargetOptionsHook);

                XposedBridge.log(TAG + "Hooked LegacyActivityStarterInternalImpl -> Display 1");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking LegacyActivityStarterInternalImpl: " + t);
        }

        // 2. SubscreenDeviceModelB5: unlock ALL notifications to launch apps directly on Display 1
        //    (eliminates "Open phone to open app") and enable extended RemoteViews on Display 1.
        try {
            Class<?> modelB5Class = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.notification.SubscreenDeviceModelB5", cl);
            if (modelB5Class != null) {
                XposedBridge.hookAllMethods(modelB5Class, "isLaunchApp", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (Boolean.TRUE.equals(param.getResult())) return;
                            Context ctx = null;
                            try {
                                ctx = (Context) XposedHelpers.getObjectField(param.thisObject, "mContext");
                            } catch (Throwable ignored) {
                            }
                            if (ctx != null && !isEnabled(ctx)) return;

                            if (param.args != null && param.args.length >= 1 && param.args[0] != null) {
                                Object sbnObj = XposedHelpers.getObjectField(param.args[0], "mSbn");
                                if (sbnObj instanceof StatusBarNotification) {
                                    Notification n = ((StatusBarNotification) sbnObj).getNotification();
                                    if (n != null && n.contentIntent != null) {
                                        param.setResult(Boolean.TRUE);
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });

                XposedBridge.hookAllMethods(modelB5Class, "isSupportRemoteView", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (Boolean.TRUE.equals(param.getResult())) return;
                            Context ctx = null;
                            try {
                                ctx = (Context) XposedHelpers.getObjectField(param.thisObject, "mContext");
                            } catch (Throwable ignored) {
                            }
                            if (ctx != null && !isEnabled(ctx)) return;
                            param.setResult(Boolean.TRUE);
                        } catch (Throwable ignored) {
                        }
                    }
                });

                XposedBridge.log(TAG + "Hooked SubscreenDeviceModelB5 (unlock all notification launches & RemoteViews)");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SubscreenDeviceModelB5: " + t);
        }
    }

    private static void retargetActivityOptions(ActivityOptions opts) {
        try {
            int cur = (Integer) XposedHelpers.callMethod(opts, "getLaunchDisplayId");
            if (cur <= 0) {
                XposedHelpers.callMethod(opts, "setLaunchDisplayId", COVER_DISPLAY_ID);
            }
        } catch (Throwable ignored) {
        }
    }

    // =========================================================================
    // PART 2: system_server hooks (active system-wide after reboot)
    // =========================================================================
    public static void installSystemServerHooks(final ClassLoader cl) {
        // 1. Master Activity Display Router: LaunchParamsUtil.getPreferredLaunchTaskDisplayArea
        //    Whenever Display 1 is ON and Display 0 is OFF, redirect any activity that would
        //    launch onto Display 0 straight to Display 1 (keeping D0 internal Home/Dream/AOD safe).
        try {
            Class<?> lpUtilClass = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.LaunchParamsUtil", cl);
            if (lpUtilClass != null) {
                XposedBridge.hookAllMethods(lpUtilClass, "getPreferredLaunchTaskDisplayArea", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object resultTda = param.getResult();
                            if (resultTda == null) return;
                            int resultDisplayId = (Integer) XposedHelpers.callMethod(resultTda, "getDisplayId");
                            if (resultDisplayId != Display.DEFAULT_DISPLAY) return;

                            Object supervisor = (param.args != null && param.args.length > 0) ? param.args[0] : null;
                            if (supervisor == null) return;
                            Object rwc = XposedHelpers.getObjectField(supervisor, "mRootWindowContainer");
                            Object atm = XposedHelpers.getObjectField(supervisor, "mService");
                            Context ctx = atm != null ? (Context) XposedHelpers.getObjectField(atm, "mContext") : null;
                            if (ctx != null) sSystemServerCtx = ctx;

                            if (!isCoverOnlyActiveFromRoot(rwc, ctx)) return;

                            // Check the activity being launched (arg[5]) for inner-only system exclusions
                            Object activity = (param.args.length > 5) ? param.args[5] : null;
                            if (shouldKeepOnDisplay0(activity)) return;

                            Object dc1 = XposedHelpers.callMethod(rwc, "getDisplayContent", COVER_DISPLAY_ID);
                            if (dc1 == null) return;
                            Object tda1 = XposedHelpers.callMethod(dc1, "getDefaultTaskDisplayArea");
                            if (tda1 != null) {
                                param.setResult(tda1);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + "Hooked LaunchParamsUtil.getPreferredLaunchTaskDisplayArea (D0 -> D1)");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking LaunchParamsUtil: " + t);
        }

        // 2. Unlock ALL packages in Samsung's CoverLauncherPropertyController (removes allowlist block)
        try {
            Class<?> coverPropClass = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.CoverLauncherPropertyController", cl);
            if (coverPropClass != null) {
                XC_MethodHook allowAllAppsHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args == null || param.args.length < 1) return;
                            Object pkgObj = param.args[0];
                            if (!(pkgObj instanceof String) || TextUtils.isEmpty((String) pkgObj)) return;
                            Context ctx = sSystemServerCtx;
                            if (ctx != null && !isEnabled(ctx)) return;
                            param.setResult(Boolean.TRUE);
                        } catch (Throwable ignored) {
                        }
                    }
                };
                XposedBridge.hookAllMethods(coverPropClass, "isPackageEnabledForCoverLauncher", allowAllAppsHook);
                XposedBridge.hookAllMethods(coverPropClass, "isPackageEnabled", allowAllAppsHook);
                XposedBridge.log(TAG + "Hooked CoverLauncherPropertyController (all apps cover-enabled)");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking CoverLauncherPropertyController: " + t);
        }

        // 3. Redirect user-facing Display 0 system dialogs, alerts, toasts & floating overlays to Display 1
        try {
            Class<?> wmsClass = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.WindowManagerService", cl);
            if (wmsClass != null) {
                XposedBridge.hookAllMethods(wmsClass, "addWindow", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args == null || param.args.length < 5) return;
                            if (!(param.args[2] instanceof WindowManager.LayoutParams)) return;
                            if (!(param.args[4] instanceof Integer)) return;

                            int displayId = (Integer) param.args[4];
                            if (displayId != Display.DEFAULT_DISPLAY) return;

                            WindowManager.LayoutParams attrs = (WindowManager.LayoutParams) param.args[2];
                            if (!isRedirectableOverlayType(attrs.type)) return;

                            Object rwc = XposedHelpers.getObjectField(param.thisObject, "mRoot");
                            Context ctx = (Context) XposedHelpers.getObjectField(param.thisObject, "mContext");
                            if (ctx != null) sSystemServerCtx = ctx;
                            if (!isCoverOnlyActiveFromRoot(rwc, ctx)) return;

                            param.args[4] = Integer.valueOf(COVER_DISPLAY_ID);
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + "Hooked WindowManagerService.addWindow (D0 dialogs/overlays -> D1)");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking WindowManagerService.addWindow: " + t);
        }
    }

    private static boolean shouldKeepOnDisplay0(Object activityRecord) {
        if (activityRecord == null) return false;
        try {
            // Keep inner-screen HOME launcher & Dreams on Display 0 (Display 1 has SubHomeActivity)
            if ((Boolean) XposedHelpers.callMethod(activityRecord, "isActivityTypeHome")) {
                String pkg = (String) XposedHelpers.getObjectField(activityRecord, "packageName");
                if ("com.sec.android.app.launcher".equals(pkg)
                        || "com.android.systemui".equals(pkg)) {
                    return true;
                }
            }
            if ((Boolean) XposedHelpers.callMethod(activityRecord, "isActivityTypeDream")) {
                return true;
            }
            String pkg = (String) XposedHelpers.getObjectField(activityRecord, "packageName");
            if ("com.samsung.android.app.aodservice".equals(pkg)) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
