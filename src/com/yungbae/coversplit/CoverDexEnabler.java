package com.yungbae.coversplit;

import android.view.Display;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Baked-in One UI 8.5 (Android 16) Samsung DeX Enabler for Galaxy Z Flip 5 (SM-F731B).
 *
 * Unlocks Samsung's built-in Desktop Experience across USB-C HDMI/DP external displays,
 * Wireless DeX (Smart View / WFD), trusted virtual displays (scrcpy --new-display), and
 * Settings -> Connected devices -> Samsung DeX, while strictly keeping Display 0 (inner)
 * and Display 1 (cover) in normal phone mode.
 */
public final class CoverDexEnabler {
    private static final String TAG = "CoverSplit:DeX: ";

    private static final int FLAG_PRIVATE = 0x4;
    private static final int FLAG_TRUSTED = 0x80;
    private static final int FLAG_ALLOWS_CONTENT_MODE_SWITCH = 0x8000;
    private static final int FLAG_EXTERNAL_DEX_HOSTING = 0x20000;
    private static final int FLAG_WIRELESS_DEX_DISPLAY = 0x4000000;

    private static final int TYPE_EXTERNAL = 2;
    private static final int TYPE_WIFI = 3;
    private static final int TYPE_OVERLAY = 4;
    private static final int TYPE_VIRTUAL = 5;

    private static final int WINDOWING_MODE_FREEFORM = 5;

    private static final Set<String> ENABLED_DESKTOP_FLAGS = new HashSet<>(Arrays.asList(
            "ENABLE_DESKTOP_WINDOWING_MODE",
            "ENABLE_PROJECTED_DISPLAY_DESKTOP_MODE",
            "ENABLE_DISPLAY_CONTENT_MODE_MANAGEMENT",
            "ENABLE_MULTIPLE_DESKTOPS_BACKEND",
            "ENABLE_MULTIPLE_DESKTOPS_FRONTEND",
            "ENTER_DESKTOP_BY_DEFAULT_ON_FREEFORM_DISPLAYS",
            "ENABLE_DISPLAY_WINDOWING_MODE_SWITCHING",
            "ENABLE_DESKTOP_WINDOWING_TASKBAR_RUNNING_APPS",
            "ENABLE_DESKTOP_APP_LAUNCH_TRANSITIONS",
            "ENABLE_CONNECTED_DISPLAYS_WINDOW_DRAG",
            "ENABLE_CONNECTED_DISPLAYS_PIP",
            "ENABLE_DESKTOP_TASKBAR_ON_FREEFORM_DISPLAYS",
            "ENABLE_DESKTOP_WINDOWING_WALLPAPER_ACTIVITY",
            "ENABLE_EXTERNAL_DISPLAY_DESKTOP_MODE"
    ));

    private CoverDexEnabler() {
    }

    public static void handlePackage(String pkg, ClassLoader cl) {
        if (pkg == null || cl == null) return;
        if ("android".equals(pkg)) {
            hookSemFloatingFeature(cl);
            hookDesktopFlags(cl);
            hookSystemServer(cl);
        } else if ("com.android.systemui".equals(pkg)) {
            hookSemFloatingFeature(cl);
            hookDesktopFlags(cl);
            hookSystemUi(cl);
        } else if ("com.sec.android.app.launcher".equals(pkg)) {
            hookSemFloatingFeature(cl);
            hookDesktopFlags(cl);
            hookSecLauncher(cl);
        } else if ("com.android.settings".equals(pkg)) {
            hookSemFloatingFeature(cl);
            hookDesktopFlags(cl);
            hookSecSettings(cl);
        } else if ("com.samsung.android.smartmirroring".equals(pkg)) {
            hookSemFloatingFeature(cl);
        }
    }

    private static void hookSemFloatingFeature(ClassLoader cl) {
        try {
            Class<?> ffClass = XposedHelpers.findClassIfExists(
                    "com.samsung.android.feature.SemFloatingFeature", cl);
            if (ffClass == null) return;

            XposedBridge.hookAllMethods(ffClass, "getBoolean", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) return;
                    String key = (String) param.args[0];
                    if ("SEC_FLOATING_FEATURE_COMMON_SUPPORT_DESKTOP_WINDOWING".equals(key)
                            || "SEC_FLOATING_FEATURE_COMMON_SUPPORT_KNOX_DESKTOP".equals(key)) {
                        param.setResult(Boolean.TRUE);
                    }
                }
            });

            XposedBridge.hookAllMethods(ffClass, "getString", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) return;
                    String key = (String) param.args[0];
                    if ("SEC_FLOATING_FEATURE_COMMON_CONFIG_DEX_MODE".equals(key)) {
                        param.setResult("dual,wireless");
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookSemFloatingFeature error: " + t);
        }
    }

    private static void hookDesktopFlags(ClassLoader cl) {
        String[] flagClasses = new String[] {
                "android.window.DesktopModeFlags",
                "android.window.DesktopExperienceFlags"
        };
        for (String clsName : flagClasses) {
            try {
                Class<?> cls = XposedHelpers.findClassIfExists(clsName, cl);
                if (cls == null) continue;
                XposedBridge.hookAllMethods(cls, "isTrue", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (Boolean.TRUE.equals(param.getResult())) return;
                            if (param.thisObject instanceof Enum) {
                                String name = ((Enum<?>) param.thisObject).name();
                                if (ENABLED_DESKTOP_FLAGS.contains(name)) {
                                    param.setResult(Boolean.TRUE);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + "hookDesktopFlags(" + clsName + ") error: " + t);
            }
        }
    }

    private static boolean isEligibleSecondaryType(int type, int flags) {
        if ((flags & FLAG_PRIVATE) != 0) return false;
        if (type == TYPE_EXTERNAL || type == TYPE_WIFI || type == TYPE_OVERLAY) return true;
        if ((flags & FLAG_WIRELESS_DEX_DISPLAY) != 0) return true;
        if (type == TYPE_VIRTUAL && (flags & FLAG_TRUSTED) != 0) return true;
        return false;
    }

    private static void hookSystemServer(ClassLoader cl) {
        try {
            Class<?> ldClass = XposedHelpers.findClassIfExists(
                    "com.android.server.display.LogicalDisplay", cl);
            if (ldClass != null) {
                XposedBridge.hookAllMethods(ldClass, "validateCanHostTasksLocked", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            int displayId = XposedHelpers.getIntField(param.thisObject, "mDisplayId");
                            if (displayId <= 1) return;
                            Object device = XposedHelpers.getObjectField(param.thisObject, "mPrimaryDisplayDevice");
                            if (device != null && Boolean.TRUE.equals(
                                    XposedHelpers.callMethod(device, "shouldOnlyMirror"))) {
                                return;
                            }
                            Object baseInfo = XposedHelpers.getObjectField(param.thisObject, "mBaseDisplayInfo");
                            if (baseInfo != null) {
                                int type = XposedHelpers.getIntField(baseInfo, "type");
                                int flags = XposedHelpers.getIntField(baseInfo, "flags");
                                if (isEligibleSecondaryType(type, flags)) {
                                    param.setResult(Boolean.TRUE);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });

                XposedBridge.hookAllMethods(ldClass, "updateLocked", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            int displayId = XposedHelpers.getIntField(param.thisObject, "mDisplayId");
                            if (displayId <= 1) return;
                            Object baseInfo = XposedHelpers.getObjectField(param.thisObject, "mBaseDisplayInfo");
                            if (baseInfo == null) return;
                            int type = XposedHelpers.getIntField(baseInfo, "type");
                            int flags = XposedHelpers.getIntField(baseInfo, "flags");
                            if (!isEligibleSecondaryType(type, flags)) return;

                            XposedHelpers.setBooleanField(param.thisObject, "mCanHostTasks", true);
                            int newFlags = flags | FLAG_EXTERNAL_DEX_HOSTING | FLAG_ALLOWS_CONTENT_MODE_SWITCH;
                            if (newFlags != flags) {
                                XposedHelpers.setIntField(baseInfo, "flags", newFlags);
                            }
                            try {
                                Object overrideInfo = XposedHelpers.getObjectField(param.thisObject, "mOverrideDisplayInfo");
                                if (overrideInfo != null) {
                                    int oflags = XposedHelpers.getIntField(overrideInfo, "flags");
                                    XposedHelpers.setIntField(overrideInfo, "flags",
                                            oflags | FLAG_EXTERNAL_DEX_HOSTING | FLAG_ALLOWS_CONTENT_MODE_SWITCH);
                                }
                            } catch (Throwable ignored2) {
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + "Hooked LogicalDisplay (DeX external/virtual displays)");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking LogicalDisplay: " + t);
        }

        try {
            Class<?> dcClass = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.DisplayContent", cl);
            if (dcClass != null) {
                XposedBridge.hookAllMethods(dcClass, "allowContentModeSwitch", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            int displayId = XposedHelpers.getIntField(param.thisObject, "mDisplayId");
                            if (displayId == 0 || displayId == 1) {
                                param.setResult(Boolean.FALSE);
                                return;
                            }
                            if (Boolean.TRUE.equals(param.getResult())) return;
                            boolean priv = Boolean.TRUE.equals(XposedHelpers.callMethod(param.thisObject, "isPrivate"));
                            if (priv) return;
                            Object disp = XposedHelpers.getObjectField(param.thisObject, "mDisplay");
                            if (disp != null && Boolean.TRUE.equals(XposedHelpers.callMethod(disp, "isTrusted"))) {
                                param.setResult(Boolean.TRUE);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });

                XposedBridge.hookAllMethods(dcClass, "isWindowingModeSupported", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (Boolean.TRUE.equals(param.getResult())) return;
                            if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof Integer)) return;
                            int mode = (Integer) param.args[0];
                            if (mode != WINDOWING_MODE_FREEFORM) return;
                            int displayId = XposedHelpers.getIntField(param.thisObject, "mDisplayId");
                            if (displayId <= 1) return;
                            boolean priv = Boolean.TRUE.equals(XposedHelpers.callMethod(param.thisObject, "isPrivate"));
                            if (!priv) {
                                param.setResult(Boolean.TRUE);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking DisplayContent: " + t);
        }

        try {
            Class<?> wmsClass = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.WindowManagerService", cl);
            if (wmsClass != null) {
                XposedBridge.hookAllMethods(wmsClass, "isEligibleForDesktopMode", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof Integer)) return;
                            int displayId = (Integer) param.args[0];
                            if (displayId == 0 || displayId == 1) {
                                param.setResult(Boolean.FALSE);
                                return;
                            }
                            if (Boolean.TRUE.equals(param.getResult())) return;
                            Object root = XposedHelpers.getObjectField(param.thisObject, "mRoot");
                            if (root == null) return;
                            Object dc = XposedHelpers.callMethod(root, "getDisplayContent", displayId);
                            if (dc == null) return;
                            boolean priv = Boolean.TRUE.equals(XposedHelpers.callMethod(dc, "isPrivate"));
                            Object disp = XposedHelpers.getObjectField(dc, "mDisplay");
                            boolean trusted = disp != null && Boolean.TRUE.equals(XposedHelpers.callMethod(disp, "isTrusted"));
                            if (!priv && trusted) {
                                param.setResult(Boolean.TRUE);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking WindowManagerService: " + t);
        }
    }

    private static void hookSystemUi(ClassLoader cl) {
        // NEVER touch com.android.systemui.BasicRune eagerly here!
        try {
            Class<?> dsClass = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.shared.desktopmode.DesktopStateImpl", cl);
            if (dsClass != null) {
                XposedBridge.hookAllConstructors(dsClass, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            XposedHelpers.setBooleanField(param.thisObject, "canEnterDesktopMode", true);
                            XposedHelpers.setBooleanField(param.thisObject, "enableMultipleDesktops", true);
                            XposedHelpers.setBooleanField(param.thisObject, "enterDesktopByDefaultOnFreeformDisplay", true);
                            XposedHelpers.setBooleanField(param.thisObject, "enforceDeviceRestrictions", false);
                            XposedHelpers.setBooleanField(param.thisObject, "isFreeformEnabled", true);
                        } catch (Throwable ignored) {
                        }
                    }
                });

                XposedBridge.hookAllMethods(dsClass, "isDesktopModeRestrictedOnDisplay", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args != null && param.args.length >= 1 && param.args[0] instanceof Integer) {
                                if (((Integer) param.args[0]) > 1) {
                                    param.setResult(Boolean.FALSE);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });

                XposedBridge.hookAllMethods(dsClass, "isDesktopModeSupportedOnDisplay", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args == null || param.args.length < 1 || param.args[0] == null) return;
                            int displayId = -1;
                            if (param.args[0] instanceof Integer) {
                                displayId = (Integer) param.args[0];
                            } else if (param.args[0] instanceof Display) {
                                displayId = ((Display) param.args[0]).getDisplayId();
                            }
                            if (displayId == 0 || displayId == 1) {
                                param.setResult(Boolean.FALSE);
                            } else if (displayId > 1) {
                                param.setResult(Boolean.TRUE);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + "Hooked DesktopStateImpl (baked-in ZFlipDeX)");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking DesktopStateImpl: " + t);
        }
    }

    private static void setStaticBool(Class<?> cls, String fieldName, boolean val) {
        try {
            Field f = cls.getDeclaredField(fieldName);
            f.setAccessible(true);
            f.setBoolean(null, val);
        } catch (Throwable ignored) {
        }
    }

    private static void hookSecLauncher(ClassLoader cl) {
        try {
            Class<?> runeClass = XposedHelpers.findClassIfExists("com.honeyspace.common.Rune", cl);
            if (runeClass != null) {
                setStaticBool(runeClass, "SUPPORT_DESKTOP_WINDOWING", true);
                setStaticBool(runeClass, "SUPPORT_DESKTOP_MODE", true);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void hookSecSettings(ClassLoader cl) {
        try {
            Class<?> runeClass = XposedHelpers.findClassIfExists("com.samsung.android.settings.Rune", cl);
            if (runeClass != null) {
                XposedBridge.hookAllMethods(runeClass, "supportDesktopMode", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(Boolean.TRUE);
                    }
                });
                setStaticBool(runeClass, "SUPPORT_DUAL_DESKTOP_MODE", true);
                setStaticBool(runeClass, "SUPPORT_WIRELESS_DESKTOP_MODE", true);
                XposedBridge.log(TAG + "Unlocked SecSettings Samsung DeX menu");
            }
        } catch (Throwable ignored) {
        }
    }
}
