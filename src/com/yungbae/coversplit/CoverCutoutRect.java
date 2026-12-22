package com.yungbae.coversplit;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Insets;
import android.graphics.Rect;
import android.os.Binder;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.DisplayCutout;
import android.view.WindowManager;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Keeps apps on the cover screen out of the camera notch, in all four rotations.
 *
 * Samsung decides each window's notch behaviour in DisplayCutoutController.adjustCutoutMode(). On the
 * cover screen it always hands windows back their own preference, and modern apps ask to draw behind
 * the notch. We change that one answer to Samsung's own "hide camera cutout" policy. The system then
 * lays the window out natively and tells the app the same thing, so both agree on the frame.
 *
 * Earlier versions resized frames after the fact in three other hooks, and Samsung undid them on
 * every relayout.
 */
public final class CoverCutoutRect {
    private static final String TAG = "CoverSplit:CutoutRect: ";
    public static final String KEY_CUTOUT_RECT_APPS = "coversplit_cutout_rect";

    private static final int MODE_NEVER = 2;
    /** Values Samsung uses for a package set to "hide camera cutout". */
    private static final int POLICY_HIDE = 2;
    private static final int RESULT_POLICY_APPLIED = 0x200000;
    private static final int ACTIVITY_TYPE_STANDARD = 1;

    private static volatile boolean sEnabled = true;
    private static volatile boolean sObserving;
    private static volatile boolean sLoggedApplied;
    private static volatile boolean sLoggedError;

    private CoverCutoutRect() {
    }

    public static boolean isEnabled(Context ctx) {
        if (ctx == null) return sEnabled;
        try {
            return Settings.Global.getInt(ctx.getContentResolver(), KEY_CUTOUT_RECT_APPS, 1) != 0;
        } catch (Throwable ignored) {
            return sEnabled;
        }
    }

    public static void setEnabled(Context ctx, boolean enabled) {
        sEnabled = enabled;
        if (ctx == null) return;
        try {
            Settings.Global.putInt(ctx.getContentResolver(), KEY_CUTOUT_RECT_APPS, enabled ? 1 : 0);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "could not save setting: " + t);
        }
    }

    /** Android scales the notch as if the picture always filled the glass; give it the real position. */
    private static void installStockNotch(ClassLoader cl) {
        try {
            Class<?> dc = XposedHelpers.findClass("com.android.server.wm.DisplayContent", cl);
            XposedBridge.hookAllMethods(dc, "updateBaseDisplayCutout", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object content = param.thisObject;
                        if (param.hasThrowable()
                                || XposedHelpers.getIntField(content, "mDisplayId") != CoverGeometry.DISPLAY_ID
                                || XposedHelpers.getObjectField(content, "mBaseDisplayCutout") == null) return;
                        Object info = XposedHelpers.getObjectField(content, "mNonOverrideDisplayInfo");
                        if (!CoverGeometry.isStockPanel(
                                (Integer) XposedHelpers.callMethod(info, "getNaturalWidth"),
                                (Integer) XposedHelpers.callMethod(info, "getNaturalHeight"))) return;
                        int w = (Integer) param.args[0];
                        int h = (Integer) param.args[1];
                        Rect n = CoverGeometry.stockNotch(w, h);
                        XposedHelpers.setObjectField(content, "mBaseDisplayCutout", n.isEmpty() ? null
                                : new DisplayCutout(Insets.of(0, 0, 0, h - n.top), null, null, null, n));
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "stock notch failed: " + t);
                    }
                }
            });
            XposedBridge.log(TAG + "Notch is computed from the stock panel for every resolution");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "stock notch hook failed: " + t);
        }
    }

    public static void installSystemServerHooks(final ClassLoader cl) {
        installStockNotch(cl);
        Class<?> ctl = XposedHelpers.findClassIfExists("com.android.server.wm.DisplayCutoutController", cl);
        if (ctl == null) {
            XposedBridge.log(TAG + "DisplayCutoutController not found; apps keep their own notch behaviour");
            return;
        }
        try {
            XposedBridge.hookAllMethods(ctl, "adjustCutoutMode", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.hasThrowable() || param.args.length < 2) return;
                        Object ws = param.args[0];
                        if (!isCoverAppWindow(ws)) return;
                        ensureObserver(ws);
                        if (!sEnabled) return;

                        WindowManager.LayoutParams attrs =
                                (WindowManager.LayoutParams) XposedHelpers.getObjectField(ws, "mAttrs");
                        attrs.layoutInDisplayCutoutMode = MODE_NEVER;
                        if (param.args.length > 2 && param.args[2] != null) {
                            XposedHelpers.setIntField(param.args[2], "cutoutPolicy", POLICY_HIDE);
                        }
                        param.setResult(((Integer) param.getResult()) | RESULT_POLICY_APPLIED);
                        if (!sLoggedApplied) {
                            sLoggedApplied = true;
                            XposedBridge.log(TAG + "active, first window: " + attrs.packageName);
                        }
                    } catch (Throwable t) {
                        if (!sLoggedError) {
                            sLoggedError = true;
                            XposedBridge.log(TAG + "apply failed: " + t);
                        }
                    }
                }
            });
            XposedBridge.log(TAG + "Hooked DisplayCutoutController.adjustCutoutMode");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook failed: " + t);
        }
    }

    /** Real app activities on the cover screen only: never home, recents, keyboard or system overlays. */
    private static boolean isCoverAppWindow(Object ws) {
        if ((Integer) XposedHelpers.callMethod(ws, "getDisplayId") != CoverGeometry.DISPLAY_ID) return false;
        if (XposedHelpers.getObjectField(ws, "mActivityRecord") == null) return false;
        if ((Integer) XposedHelpers.callMethod(ws, "getActivityType") != ACTIVITY_TYPE_STANDARD) return false;
        WindowManager.LayoutParams lp =
                (WindowManager.LayoutParams) XposedHelpers.getObjectField(ws, "mAttrs");
        return lp.type >= WindowManager.LayoutParams.FIRST_APPLICATION_WINDOW
                && lp.type <= WindowManager.LayoutParams.LAST_SUB_WINDOW
                && lp.type != WindowManager.LayoutParams.TYPE_APPLICATION_STARTING
                && lp.packageName != null
                && !isExcludedSystemPackage(lp.packageName);
    }

    /** System screens that draw their own full-size layout (same list as v11). */
    private static boolean isExcludedSystemPackage(String pkg) {
        return "android".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "com.sec.android.app.launcher".equals(pkg)
                || "com.samsung.android.app.aodservice".equals(pkg)
                || "com.samsung.android.app.clockpack".equals(pkg)
                || "com.samsung.android.app.dressroom".equals(pkg)
                || "com.samsung.android.honeyboard".equals(pkg)
                || "com.android.permissioncontroller".equals(pkg)
                || "com.google.android.permissioncontroller".equals(pkg)
                || "com.android.intentresolver".equals(pkg)
                || "com.android.packageinstaller".equals(pkg)
                || "com.google.android.packageinstaller".equals(pkg)
                || "com.samsung.android.dynamiclock".equals(pkg)
                || "com.samsung.android.themecenter".equals(pkg)
                || "com.samsung.android.app.smartcapture".equals(pkg)
                || "com.samsung.android.app.cocktailbarservice".equals(pkg)
                || "com.samsung.android.incallui".equals(pkg)
                || "com.samsung.android.app.telephonyui".equals(pkg)
                || "com.android.keychain".equals(pkg)
                || "com.android.vpndialogs".equals(pkg)
                || pkg.startsWith("com.samsung.android.app.subui")
                || pkg.startsWith("com.samsung.android.biometrics")
                || pkg.startsWith("com.samsung.android.wallpaper")
                || pkg.startsWith("com.samsung.android.knox")
                || pkg.startsWith("com.google.android.inputmethod");
    }

    /** Retries until it works: the settings provider is not up yet during early boot. */
    private static void ensureObserver(Object ws) {
        if (sObserving) return;
        long id = Binder.clearCallingIdentity();
        try {
            Object wms = XposedHelpers.getObjectField(ws, "mWmService");
            Context ctx = (Context) XposedHelpers.getObjectField(wms, "mContext");
            final ContentResolver cr = ctx.getContentResolver();
            sEnabled = Settings.Global.getInt(cr, KEY_CUTOUT_RECT_APPS, 1) != 0;
            cr.registerContentObserver(Settings.Global.getUriFor(KEY_CUTOUT_RECT_APPS), false,
                    new ContentObserver(new Handler(Looper.getMainLooper())) {
                        @Override
                        public void onChange(boolean selfChange) {
                            sEnabled = Settings.Global.getInt(cr, KEY_CUTOUT_RECT_APPS, 1) != 0;
                        }
                    });
            sObserving = true;
        } catch (Throwable ignored) {
        } finally {
            Binder.restoreCallingIdentity(id);
        }
    }
}
