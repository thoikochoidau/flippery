package com.yungbae.coversplit;

import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.UserManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.DisplayCutout;
import android.view.Display;
import android.view.Gravity;
import android.view.WindowInsets;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.animation.Interpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Native 60fps OLED Monochrome App Folder Widget for Galaxy Z Flip Cover Screen (Display 1).
 *
 * Features:
 *  - Filters: Name (A-Z + 60fps macOS Dock genie-scale pure-white sliding alphabet bar on any side),
 *    Recently Added (true install time + relative age tags), and Favourites (persistent ★ system).
 *  - View Modes: Grid (3-6 cols) AND sleek editorial List mode, 1-tap switchable.
 *  - Deep Icon & Label Customization: size, frame (squircle/circle/raw), corner roundness, opacity,
 *    monochrome B&W filter, label size/style/lines, backdrop, details bar.
 *  - Real Custom Folders with live 2x2 icon previews & smooth 60fps folder expansion sheet.
 *  - Live 60fps Drag-and-Drop Edit Mode: reorder apps/folders, drop app onto folder to add, or drop
 *    app onto app to create a new folder on the spot!
 */
public final class CoverAppFolderWidget {
    private static final String TAG = CoverAppFolderStore.TAG;
    private static final String PROVIDER_PKG = "com.yungbae.coversplit";
    private static final String PROVIDER_CLS_PART = "CoverAppFolderWidgetProvider";
    private static final String TARGET_WIDGET_COMPONENT =
            "com.yungbae.coversplit/com.yungbae.coversplit.CoverAppFolderWidgetProvider";
    private static final String POWERFLIP_PKG = "com.powerflip.cover";
    private static final String POWERFLIP_CLS_PART = "CoverWidgetProvider";
    private static final String KEY_AUTO_WIDGET_DONE = "coversplit_auto_widget_done";
    private static final Uri SUBSCREEN_WIDGET_URI =
            Uri.parse("content://com.samsung.android.app.aodservice.provider.subscreen/widget");
    private static final String NATIVE_HOST_TAG = "coversplit_native_app_folder";
    private static final int CTRL_TAG_KEY = 0x7f090001;

    private static final Set<ClassLoader> sHookedAutoWidgetCls =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<ClassLoader, Boolean>()));
    private static volatile WeakReference<Object> sCoverWidgetFacadeRef = null;
    private static volatile boolean sAutoWidgetDoneMem = false;
    private static final AtomicBoolean sAutoWidgetRunning = new AtomicBoolean(false);

    private static final Interpolator FOLDER_OPEN_CURVE = new PathInterpolator(0.14f, 1.0f, 0.26f, 1.0f);

    private static final Set<AppFolderController> sActiveControllers =
            Collections.newSetFromMap(new WeakHashMap<AppFolderController, Boolean>());
    private static final Runnable sNotifBadgeRefresh = new Runnable() {
        @Override
        public void run() {
            Map<String, Integer> latest = CoverNotificationShade.getPackageNotificationCounts();
            List<AppFolderController> snap;
            synchronized (sActiveControllers) {
                snap = new ArrayList<>(sActiveControllers);
            }
            for (AppFolderController ctrl : snap) {
                if (ctrl != null) {
                    ctrl.onNotificationCountsUpdated(latest);
                }
            }
        }
    };

    public static void notifyNotificationsChanged() {
        CoverAppFolderStore.sMain.removeCallbacks(sNotifBadgeRefresh);
        CoverAppFolderStore.sMain.postDelayed(sNotifBadgeRefresh, 220L);
    }

    private CoverAppFolderWidget() {
    }

    public static boolean isCustomizerOpen() {
        return CoverAppFolderCustomizer.isOpen();
    }

    public static void dismissCustomizerIfOpen() {
        CoverAppFolderCustomizer.dismissIfOpen();
    }

    public static void installHooks(final ClassLoader cl) {
        try {
            Class<?> hostViewClass = XposedHelpers.findClassIfExists(
                    "android.appwidget.AppWidgetHostView", cl);
            if (hostViewClass == null) return;

            XposedBridge.hookAllMethods(hostViewClass, "setAppWidget", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!(param.thisObject instanceof AppWidgetHostView)) return;
                        AppWidgetHostView hv = (AppWidgetHostView) param.thisObject;
                        if (isOurCoverWidget(hv.getAppWidgetInfo())) {
                            attachNativeFolder(hv);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "setAppWidget hook error: " + t);
                    }
                }
            });

            XposedBridge.hookAllMethods(hostViewClass, "updateAppWidget", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!(param.thisObject instanceof AppWidgetHostView)) return;
                        AppWidgetHostView hv = (AppWidgetHostView) param.thisObject;
                        if (isOurCoverWidget(hv.getAppWidgetInfo())) {
                            attachNativeFolder(hv);
                            param.setResult(null);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "updateAppWidget hook error: " + t);
                    }
                }
            });

            XposedBridge.hookAllMethods(hostViewClass, "onAttachedToWindow", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!(param.thisObject instanceof AppWidgetHostView)) return;
                        AppWidgetHostView hv = (AppWidgetHostView) param.thisObject;
                        if (isOurCoverWidget(hv.getAppWidgetInfo())) {
                            attachNativeFolder(hv);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });

            XposedBridge.log(TAG + "Hooked AppWidgetHostView for native 60fps CoverSplit Apps widget");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking AppWidgetHostView: " + t);
        }
    }

    /**
     * Installs first-time automatic Cover Screen widget provisioning hooks into Samsung's
     * AODService/SubLauncher plugin ClassLoader (inside com.android.systemui).
     *
     * On a brand-new device setting up flippery for the first time (coversplit_auto_widget_done != 1),
     * automatically enables CoverAppFolderWidgetProvider as a Cover Screen widget page and places
     * it in slot 0 right next to Cover Home. Idempotent: never duplicates an existing Apps Grid
     * widget and respects later manual removal once marked provisioned.
     */
    public static void installAodAutoWidgetHooks(final ClassLoader aodCl) {
        if (aodCl == null || !sHookedAutoWidgetCls.add(aodCl)) return;
        if (sAutoWidgetDoneMem) return;
        try {
            Class<?> facadeCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.aodservice.common.tile.CoverWidgetFacade", aodCl);
            if (facadeCls != null) {
                XC_MethodHook captureFacade = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (sAutoWidgetDoneMem) return;
                        Object facade = param.thisObject;
                        if (facade == null) return;
                        WeakReference<Object> cur = sCoverWidgetFacadeRef;
                        if (cur == null || cur.get() != facade) {
                            sCoverWidgetFacadeRef = new WeakReference<>(facade);
                        }
                        scheduleAutoWidgetProvision(getSystemUiContextSafe(), 1500L, 0);
                    }
                };
                try {
                    XposedBridge.hookAllConstructors(facadeCls, captureFacade);
                } catch (Throwable ignored) {
                }
                // Also hook live query/update methods so an already-constructed CoverWidgetFacade
                // instance is captured immediately on its next call without hardcoding obfuscated names.
                int hookedMethods = 0;
                Set<String> hookedNames = new HashSet<>();
                for (Method m : facadeCls.getDeclaredMethods()) {
                    if (Modifier.isStatic(m.getModifiers()) || m.isSynthetic() || m.isBridge()) continue;
                    Class<?>[] pts = m.getParameterTypes();
                    Class<?> rt = m.getReturnType();
                    boolean match = (pts.length == 0 && (rt == int.class || List.class.isAssignableFrom(rt) || rt == void.class))
                            || (pts.length == 2 && pts[0] == int.class && pts[1] == Bundle.class && rt == void.class)
                            || (pts.length == 1 && pts[0] == int.class && rt.getName().endsWith(".ITileContent"));
                    if (match && hookedNames.add(m.getName())) {
                        try {
                            XposedBridge.hookAllMethods(facadeCls, m.getName(), captureFacade);
                            hookedMethods++;
                        } catch (Throwable ignored) {
                        }
                    }
                }
                XposedBridge.log(TAG + "AutoWidget: hooked CoverWidgetFacade (" + hookedMethods + " methods)");
            }
            // Schedule an initial check even if CoverWidgetFacade isn't present (One UI fallback via SubScreenProvider)
            scheduleAutoWidgetProvision(getSystemUiContextSafe(), 2500L, 0);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "AutoWidget hook error: " + t);
        }
    }

    private static Context getSystemUiContextSafe() {
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Object app = XposedHelpers.callStaticMethod(atCls, "currentApplication");
            if (app instanceof Context) return ((Context) app).getApplicationContext();
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void markAutoWidgetDone(Context ctx) {
        sAutoWidgetDoneMem = true;
        if (ctx == null) ctx = getSystemUiContextSafe();
        if (ctx == null) return;
        try {
            ContentResolver cr = ctx.getContentResolver();
            if (Settings.Secure.getInt(cr, KEY_AUTO_WIDGET_DONE, 0) != 1) {
                Settings.Secure.putInt(cr, KEY_AUTO_WIDGET_DONE, 1);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void scheduleAutoWidgetProvision(final Context ctx, long delayMs, final int attempt) {
        if (sAutoWidgetDoneMem) return;
        if (!sAutoWidgetRunning.compareAndSet(false, true)) return;
        CoverAppFolderStore.sMain.postDelayed(new Runnable() {
            @Override
            public void run() {
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            runAutoWidgetProvision(ctx != null ? ctx : getSystemUiContextSafe(), attempt);
                        } catch (Throwable err) {
                            XposedBridge.log(TAG + "AutoWidget provision error: " + err);
                            sAutoWidgetRunning.set(false);
                        }
                    }
                }, "CoverSplit-AutoWidget");
                t.setDaemon(true);
                t.start();
            }
        }, Math.max(250L, delayMs));
    }

    private static void retryAutoWidgetLater(Context ctx, long delayMs, int nextAttempt) {
        sAutoWidgetRunning.set(false);
        if (!sAutoWidgetDoneMem && nextAttempt <= 8) {
            scheduleAutoWidgetProvision(ctx, delayMs, nextAttempt);
        }
    }

    private static void runAutoWidgetProvision(final Context ctx, final int attempt) {
        if (sAutoWidgetDoneMem) {
            sAutoWidgetRunning.set(false);
            return;
        }
        if (ctx == null) {
            retryAutoWidgetLater(null, 3000L, attempt + 1);
            return;
        }
        ContentResolver cr = ctx.getContentResolver();
        try {
            if (Settings.Secure.getInt(cr, KEY_AUTO_WIDGET_DONE, 0) == 1) {
                sAutoWidgetDoneMem = true;
                sAutoWidgetRunning.set(false);
                return;
            }
        } catch (Throwable ignored) {
        }

        // Wait until Direct Boot finishes and CE storage is unlocked
        try {
            UserManager um = (UserManager) ctx.getSystemService(Context.USER_SERVICE);
            if (um != null && !um.isUserUnlocked()) {
                retryAutoWidgetLater(ctx, 4000L, attempt + 1);
                return;
            }
        } catch (Throwable ignored) {
        }

        final Object facade = (sCoverWidgetFacadeRef != null) ? sCoverWidgetFacadeRef.get() : null;

        // 1. Check if Apps Grid widget is already active (only query facade if live; never call
        //    SubScreenProvider.query before SubScreenProvider.update because query terminates its facade!)
        String existing = (facade != null) ? findEnabledFlipperyWidget(null, facade) : null;
        if (existing != null) {
            markAutoWidgetDone(ctx);
            sAutoWidgetRunning.set(false);
            XposedBridge.log(TAG + "AutoWidget: Cover Screen Apps Grid already active (" + existing + "); marked provisioned.");
            return;
        }

        // Best-effort enable Samsung Cover Screen Labs apps flag for fresh devices
        try {
            if (Settings.System.getInt(cr, "large_cover_screen_apps", 0) != 1) {
                Settings.System.putInt(cr, "large_cover_screen_apps", 1);
            }
        } catch (Throwable ignored) {
        }

        // 2. Primary Path: live CoverWidgetFacade inside com.android.systemui (signature-matched, no obfuscated names)
        if (facade != null) {
            Class<?> fCls = facade.getClass();
            Method isAvailM = findUniqueMethod(fCls, boolean.class, String.class);
            final Method enableM = findUniqueMethod(fCls, void.class, String.class, boolean.class);
            final Method moveM = findUniqueMethod(fCls, boolean.class, int.class, int.class);
            final Method pkgUpdateM = findUniqueMethod(fCls, void.class, int.class, String.class);

            boolean available = false;
            if (isAvailM != null) {
                try {
                    available = Boolean.TRUE.equals(isAvailM.invoke(facade, TARGET_WIDGET_COMPONENT));
                } catch (Throwable ignored) {
                }
            }

            if (!available) {
                if (attempt == 1 && pkgUpdateM != null) {
                    CoverAppFolderStore.sMain.post(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                pkgUpdateM.invoke(facade, 0, PROVIDER_PKG);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                }
                if (attempt < 5) {
                    XposedBridge.log(TAG + "AutoWidget: waiting for CoverWidgetFacade provider scan (attempt " + attempt + ")");
                    retryAutoWidgetLater(ctx, 3000L, attempt + 1);
                    return;
                }
            }

            if (available && enableM != null) {
                XposedBridge.log(TAG + "AutoWidget: enabling " + TARGET_WIDGET_COMPONENT + " via live CoverWidgetFacade...");
                CoverAppFolderStore.sMain.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            enableM.invoke(facade, TARGET_WIDGET_COMPONENT, Boolean.TRUE);
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "AutoWidget: facade enable error: " + t);
                        }
                    }
                });
                // Verify & move newly-enabled Apps Grid widget to slot 0 (1 swipe left from Cover Home)
                CoverAppFolderStore.sMain.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        Thread vt = new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    String nowEnabled = findEnabledFlipperyWidget(ctx, facade);
                                    if (nowEnabled != null) {
                                        if (moveM != null && nowEnabled.contains(PROVIDER_CLS_PART)) {
                                            moveFlipperyWidgetToFirstSlot(facade, moveM);
                                        }
                                        markAutoWidgetDone(ctx);
                                        sAutoWidgetRunning.set(false);
                                        XposedBridge.log(TAG + "AutoWidget: automatically set Apps Grid as Cover Screen widget (" + nowEnabled + ")");
                                    } else {
                                        retryAutoWidgetLater(ctx, 3500L, attempt + 1);
                                    }
                                } catch (Throwable t) {
                                    XposedBridge.log(TAG + "AutoWidget verify error: " + t);
                                    retryAutoWidgetLater(ctx, 3500L, attempt + 1);
                                }
                            }
                        }, "CoverSplit-AutoWidgetVerify");
                        vt.setDaemon(true);
                        vt.start();
                    }
                }, 900L);
                return;
            }
        }

        // 3. Fallback Path: Samsung SubScreenProvider official ContentProvider API
        try {
            ContentValues cv = new ContentValues();
            cv.put("enable", TARGET_WIDGET_COMPONENT);
            cr.update(SUBSCREEN_WIDGET_URI, cv, null, null);
            String after = findEnabledFlipperyWidget(ctx, facade);
            if (after != null) {
                markAutoWidgetDone(ctx);
                sAutoWidgetRunning.set(false);
                XposedBridge.log(TAG + "AutoWidget: automatically set Apps Grid via SubScreenProvider (" + after + ")");
                return;
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "AutoWidget SubScreenProvider fallback error: " + t);
        }

        retryAutoWidgetLater(ctx, 4000L, attempt + 1);
    }

    private static void moveFlipperyWidgetToFirstSlot(final Object facade, final Method moveM) {
        if (facade == null || moveM == null) return;
        CoverAppFolderStore.sMain.post(new Runnable() {
            @Override
            public void run() {
                try {
                    Class<?> fCls = facade.getClass();
                    Method countM = findUniqueMethod(fCls, int.class);
                    Method getAtM = findUniqueTileContentAtMethod(fCls);
                    if (countM == null || getAtM == null) return;
                    Object cntObj = countM.invoke(facade);
                    int count = (cntObj instanceof Integer) ? (Integer) cntObj : 0;
                    for (int i = 0; i < count; i++) {
                        Object tile = getAtM.invoke(facade, i);
                        if (tile == null) continue;
                        Object compObj = XposedHelpers.callMethod(tile, "getComponentName");
                        String comp = (compObj instanceof String) ? (String) compObj : null;
                        if (comp != null && comp.contains(PROVIDER_CLS_PART)) {
                            if (i > 0) {
                                Object idObj = XposedHelpers.callMethod(tile, "getId");
                                if (idObj instanceof Integer) {
                                    int tileId = (Integer) idObj;
                                    moveM.invoke(facade, tileId, 0);
                                    XposedBridge.log(TAG + "AutoWidget: moved Apps Grid widget (tileId=" + tileId + ") to slot 0");
                                }
                            }
                            return;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static String findEnabledFlipperyWidget(Context ctx, Object facade) {
        // 1. Query official SubScreenProvider first
        if (ctx != null) {
            Cursor c = null;
            try {
                c = ctx.getContentResolver().query(SUBSCREEN_WIDGET_URI, null, null, null, null);
                if (c != null) {
                    int col = c.getColumnIndex("enable");
                    if (col < 0) col = 0;
                    while (c.moveToNext()) {
                        String comp = c.getString(col);
                        if (isFlipperyWidgetComponent(comp)) {
                            return comp;
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null) {
                    try { c.close(); } catch (Throwable ignored) {}
                }
            }
        }
        // 2. Also inspect live CoverWidgetFacade visible tiles (handles any case where provider is unavailable)
        if (facade != null) {
            try {
                Class<?> fCls = facade.getClass();
                Method countM = findUniqueMethod(fCls, int.class);
                Method getAtM = findUniqueTileContentAtMethod(fCls);
                if (countM != null && getAtM != null) {
                    Object cntObj = countM.invoke(facade);
                    int count = (cntObj instanceof Integer) ? (Integer) cntObj : 0;
                    for (int i = 0; i < count; i++) {
                        Object tile = getAtM.invoke(facade, i);
                        if (tile == null) continue;
                        Object compObj = XposedHelpers.callMethod(tile, "getComponentName");
                        String comp = (compObj instanceof String) ? (String) compObj : null;
                        if (isFlipperyWidgetComponent(comp)) {
                            return comp;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean isFlipperyWidgetComponent(String comp) {
        if (TextUtils.isEmpty(comp)) return false;
        if (TARGET_WIDGET_COMPONENT.equals(comp)) return true;
        if (comp.contains(PROVIDER_PKG) && comp.contains(PROVIDER_CLS_PART)) return true;
        return comp.contains(POWERFLIP_PKG) && comp.contains(POWERFLIP_CLS_PART);
    }

    private static Method findUniqueMethod(Class<?> cls, Class<?> retType, Class<?>... paramTypes) {
        if (cls == null) return null;
        Method found = null;
        for (Method m : cls.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || m.isSynthetic() || m.isBridge()) continue;
            if (m.getReturnType() != retType) continue;
            Class<?>[] pts = m.getParameterTypes();
            if (pts.length != paramTypes.length) continue;
            boolean ok = true;
            for (int i = 0; i < pts.length; i++) {
                if (pts[i] != paramTypes[i]) {
                    ok = false;
                    break;
                }
            }
            if (!ok) continue;
            if (found != null) return null; // Not unique
            found = m;
        }
        if (found != null) {
            try { found.setAccessible(true); } catch (Throwable ignored) {}
        }
        return found;
    }

    private static Method findUniqueTileContentAtMethod(Class<?> cls) {
        if (cls == null) return null;
        Method found = null;
        for (Method m : cls.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || m.isSynthetic() || m.isBridge()) continue;
            Class<?>[] pts = m.getParameterTypes();
            if (pts.length != 1 || pts[0] != int.class) continue;
            if (!m.getReturnType().getName().endsWith(".ITileContent")) continue;
            if (found != null) return null;
            found = m;
        }
        if (found != null) {
            try { found.setAccessible(true); } catch (Throwable ignored) {}
        }
        return found;
    }

    private static boolean isOurCoverWidget(AppWidgetProviderInfo info) {
        if (info == null || info.provider == null) return false;
        String pkg = info.provider.getPackageName();
        String cls = info.provider.getClassName();
        if (pkg == null || cls == null) return false;
        if (PROVIDER_PKG.equals(pkg) && cls.contains(PROVIDER_CLS_PART)) return true;
        return POWERFLIP_PKG.equals(pkg) && cls.contains(POWERFLIP_CLS_PART);
    }

    private static void attachNativeFolder(final AppWidgetHostView hostView) {
        if (hostView == null) return;
        CoverAppFolderStore.initContext(hostView.getContext());
        if (!sAutoWidgetDoneMem) {
            markAutoWidgetDone(hostView.getContext());
        }
        CoverAppFolderStore.sMain.post(new Runnable() {
            @Override
            public void run() {
                try {
                    View existing = hostView.findViewWithTag(NATIVE_HOST_TAG);
                    if (existing != null) {
                        Object ctrl = existing.getTag(CTRL_TAG_KEY);
                        if (ctrl instanceof AppFolderController) {
                            ((AppFolderController) ctrl).reloadAndRender();
                        }
                        return;
                    }
                    hostView.removeAllViews();
                    hostView.setPadding(0, 0, 0, 0);

                    Context c = hostView.getContext();
                    float density = CoverAppFolderStore.getDensity(c);
                    AppFolderController ctrl = new AppFolderController(c, density);
                    View root = ctrl.getRootView();
                    root.setTag(NATIVE_HOST_TAG);
                    root.setTag(CTRL_TAG_KEY, ctrl);
                    CoverAppFolderStore.addListener(ctrl);
                    synchronized (sActiveControllers) {
                        sActiveControllers.add(ctrl);
                    }

                    hostView.addView(root, new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
                    ctrl.reloadAndRender();
                    XposedBridge.log(TAG + "Mounted native 60fps OLED App Folder inside Cover AppWidgetHostView");
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "attachNativeFolder error: " + t);
                }
            }
        });
    }

    // =========================================================================
    // Unified Display Entry (either an App or a User Folder)
    // =========================================================================

    private static final class DisplayEntry {
        final String token; // app.key OR "folder:" + folder.id
        final CoverAppFolderStore.AppItem app;
        final CoverAppFolderStore.FolderItem folder;

        DisplayEntry(CoverAppFolderStore.AppItem app) {
            this.token = app.key;
            this.app = app;
            this.folder = null;
        }

        DisplayEntry(CoverAppFolderStore.FolderItem folder) {
            this.token = folder.token();
            this.app = null;
            this.folder = folder;
        }

        boolean isFolder() {
            return folder != null;
        }

        String displayName() {
            return folder != null ? folder.name : app.label;
        }
    }

    private static final class RenderedSlot {
        final DisplayEntry entry;
        final View view;
        final int index;

        RenderedSlot(DisplayEntry entry, View view, int index) {
            this.entry = entry;
            this.view = view;
            this.index = index;
        }
    }

    // =========================================================================
    // Main Native 60fps Controller
    // =========================================================================

    private static final class AppFolderController implements CoverAppFolderStore.StoreListener {
        private final Context mCtx;
        private final float mD;

        private final FrameLayout mRoot;
        private final LinearLayout mMainCol;
        private final LinearLayout mHudHeader;

        // Normal header
        private final LinearLayout mNormalHeader;
        private final TextView mTabName;
        private final TextView mTabRecent;
        private final TextView mTabFav;
        private final ImageView mViewModeBtn;
        private final ImageView mEditBtn;
        private final ImageView mSearchBtn;

        // Edit Mode header
        private final LinearLayout mEditHeader;
        private final TextView mAddFolderBtn;
        private final TextView mDoneEditBtn;

        // Live rotation / width tracking so narrow-side rotations never collapse icons or header
        private int mLastRootW = -1;
        private int mLastRootH = -1;
        private int mLastRot = -1;
        private final Runnable mRelayoutOnResize = new Runnable() {
            @Override
            public void run() {
                if (!mRoot.isAttachedToWindow()) return;
                applyCutoutPaddingForRotation();
                adaptHeaderForWidth();
                renderContentOnly();
                if (mOpenFolderId != null && mFolderModalLayer.getVisibility() == View.VISIBLE) {
                    CoverAppFolderStore.FolderItem found = findFolderById(mOpenFolderId);
                    if (found != null) {
                        populateFolderModal(found);
                    }
                }
            }
        };

        // Details bar
        private final TextView mDetailsTv;

        // Content host (dynamically arranges ScrollView + 4-side macOS Dock Index Bar)
        private final FrameLayout mBodyHost;
        private final SmartVerticalScrollView mGridScroll;
        private final LinearLayout mGridContainer;
        private final TextView mEmptyTv;
        private final CoverDockIndexBar mDockBar;

        // Floating Edit Action Dock, Drag Ghost overlay, Folder Modal overlay & Toast
        private final LinearLayout mEditActionBar;
        private final FrameLayout mDragOverlay;
        private final FrameLayout mFolderModalLayer;
        private final TextView mToastPill;

        // Edit Mode Header toggle pills
        private final TextView mEditMovePill;
        private final TextView mEditDragPill;
        private final TextView mEditGroupPill;

        // Live 60fps Drag & Drop Edit state (active when mCfg.dragDropEdit is enabled)
        private static final int DROP_NONE = 0;
        private static final int DROP_REORDER = 1;
        private static final int DROP_FOLDER_ADD = 2;
        private static final int DROP_FOLDER_CREATE = 3;
        private static final long DRAG_HOLD_MS = 160L;

        private RenderedSlot mDraggingSlot = null;
        private View mDragGhost = null;
        private int mDragGhostW = 0;
        private int mDragGhostH = 0;
        private int mDragHoverIdx = -1;
        private int mDragHoverAction = DROP_NONE;
        private float mDragLastRawX = 0f;
        private float mDragLastRawY = 0f;
        private boolean mDragAutoScrollRunning = false;
        private final int[] mTmpLoc = new int[2];
        private final Choreographer.FrameCallback mDragAutoScrollCb = new Choreographer.FrameCallback() {
            @Override
            public void doFrame(long frameTimeNanos) {
                if (!mDragAutoScrollRunning || mDraggingSlot == null || mDragGhost == null) {
                    mDragAutoScrollRunning = false;
                    return;
                }
                mBodyHost.getLocationOnScreen(mTmpLoc);
                int bodyTop = mTmpLoc[1];
                int bodyBot = bodyTop + mBodyHost.getHeight();
                int edge = dp(44);
                int delta = 0;
                if (mDragLastRawY < bodyTop + edge) {
                    float ratio = Math.min(1f, Math.max(0.15f, (bodyTop + edge - mDragLastRawY) / (float) Math.max(1, edge)));
                    delta = -Math.round(dp(12) * ratio);
                } else if (mDragLastRawY > bodyBot - edge) {
                    float ratio = Math.min(1f, Math.max(0.15f, (mDragLastRawY - (bodyBot - edge)) / (float) Math.max(1, edge)));
                    delta = Math.round(dp(12) * ratio);
                }
                if (delta != 0) {
                    int before = mGridScroll.getScrollY();
                    mGridScroll.scrollBy(0, delta);
                    if (mGridScroll.getScrollY() != before) {
                        updateDragHover(mDragLastRawX, mDragLastRawY);
                    }
                }
                Choreographer.getInstance().postFrameCallback(this);
            }
        };

        private CoverAppFolderStore.Config mCfg;
        private int mActiveTab;
        private char mActiveLetter = 0;
        private boolean mEditMode = false;
        private boolean mGroupSelectMode = false;
        private String mSelectedToken = null;
        private final List<String> mGroupSelectedAppKeys = new ArrayList<>();

        private List<String> mFavKeys = new ArrayList<>();
        private Map<String, Integer> mNotifCounts = Collections.emptyMap();
        private Set<String> mHiddenKeys = new HashSet<>();
        private List<String> mCustomOrder = new ArrayList<>();
        private List<CoverAppFolderStore.FolderItem> mFolders = new ArrayList<>();
        private final List<DisplayEntry> mCurrentEntries = new ArrayList<>();
        private final List<RenderedSlot> mRenderedSlots = new ArrayList<>();
        private final List<Character> mDockLetters = new ArrayList<>();
        private final Map<Character, View> mLetterAnchorViews = new HashMap<>();

        // Smooth VSync continuous scroll target (for liquid 60fps Dock scrubbing)
        private float mSmoothScrollTargetY = -1f;
        private boolean mSmoothScrollRunning = false;
        private long mSmoothScrollLastNs = 0L;
        private final Choreographer.FrameCallback mSmoothScrollCb = new Choreographer.FrameCallback() {
            @Override
            public void doFrame(long frameTimeNanos) {
                if (!mSmoothScrollRunning || mSmoothScrollTargetY < 0f) {
                    mSmoothScrollRunning = false;
                    return;
                }
                float dt = (mSmoothScrollLastNs > 0L)
                        ? Math.min(0.04f, Math.max(0.004f, (frameTimeNanos - mSmoothScrollLastNs) / 1_000_000_000f))
                        : 0.0167f;
                mSmoothScrollLastNs = frameTimeNanos;

                int maxY = Math.max(0, mGridContainer.getHeight() - mGridScroll.getHeight());
                float target = Math.max(0f, Math.min(maxY, mSmoothScrollTargetY));
                float cur = mGridScroll.getScrollY();
                float diff = target - cur;
                if (Math.abs(diff) < 1.0f) {
                    mGridScroll.scrollTo(0, Math.round(target));
                    mSmoothScrollRunning = false;
                    mSmoothScrollLastNs = 0L;
                    return;
                }
                float k = 1f - (float) Math.exp(-24f * dt);
                int nextY = Math.round(cur + diff * k);
                if (nextY == mGridScroll.getScrollY()) {
                    nextY = Math.round(cur + Math.signum(diff));
                }
                mGridScroll.scrollTo(0, Math.max(0, Math.min(maxY, nextY)));
                Choreographer.getInstance().postFrameCallback(this);
            }
        };

        // Expanded Folder modal animation state
        private Choreographer.FrameCallback mFolderAnimCb;
        private String mOpenFolderId;

        private final Runnable mHideToastRunnable = new Runnable() {
            @Override
            public void run() {
                mToastPill.animate().alpha(0f).setDuration(180L).withEndAction(new Runnable() {
                    @Override public void run() { mToastPill.setVisibility(View.GONE); }
                }).start();
            }
        };

        AppFolderController(Context ctx, float density) {
            mCtx = ctx;
            mD = density;
            mCfg = CoverAppFolderStore.loadConfig(ctx);
            mActiveTab = CoverAppFolderStore.loadLastTab(ctx, mCfg.defaultTab);
            if (mActiveTab == CoverAppFolderStore.TAB_RECENT) {
                CoverAppFolderStore.refreshSystemRecentsAsync(mCtx, false, new Runnable() {
                    @Override public void run() {
                        if (mActiveTab == CoverAppFolderStore.TAB_RECENT) {
                            renderContentOnly();
                        }
                    }
                });
            }

            mRoot = new FrameLayout(ctx);
            mRoot.setClipChildren(true);
            mRoot.setClipToPadding(true);

            mMainCol = new LinearLayout(ctx);
            mMainCol.setOrientation(LinearLayout.VERTICAL);
            mMainCol.setClipChildren(true);
            mMainCol.setClipToPadding(true);
            mMainCol.setPadding(dp(11), dp(11), dp(11), 0);

            // Solid elevated HUD header so scrolled / bouncing icons NEVER bleed or collapse into HUD!
            mHudHeader = new LinearLayout(ctx);
            mHudHeader.setOrientation(LinearLayout.VERTICAL);
            mHudHeader.setElevation(dp(6));
            mHudHeader.setClickable(true);
            mMainCol.addView(mHudHeader, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // 1A. Normal Header: [A-Z] [RECENT] [★]   [Grid/List] [Edit] [⌕] [⚙]
            mNormalHeader = new LinearLayout(ctx);
            mNormalHeader.setOrientation(LinearLayout.HORIZONTAL);
            mNormalHeader.setGravity(Gravity.CENTER_VERTICAL);

            mTabName = makeFilterPill("A\u2013Z", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    mActiveTab = CoverAppFolderStore.TAB_NAME;
                    CoverAppFolderStore.saveLastTab(mCtx, mActiveTab);
                    mActiveLetter = 0;
                    renderAll();
                    smoothScrollToY(0f);
                }
            });
            mTabRecent = makeFilterPill("RECENT", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    mActiveTab = CoverAppFolderStore.TAB_RECENT;
                    CoverAppFolderStore.saveLastTab(mCtx, mActiveTab);
                    mActiveLetter = 0;
                    renderAll();
                    mGridScroll.scrollTo(0, 0);
                    // Sync live with Android/One UI system recent tasks in background
                    CoverAppFolderStore.refreshSystemRecentsAsync(mCtx, true, new Runnable() {
                        @Override public void run() {
                            if (mActiveTab == CoverAppFolderStore.TAB_RECENT) {
                                renderContentOnly();
                            }
                        }
                    });
                }
            });
            mTabFav = makeFilterPill("\u2605", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    mActiveTab = CoverAppFolderStore.TAB_FAV;
                    CoverAppFolderStore.saveLastTab(mCtx, mActiveTab);
                    mActiveLetter = 0;
                    renderAll();
                    mGridScroll.scrollTo(0, 0);
                }
            });

            addHView(mNormalHeader, mTabName, dp(44), dp(6));
            addHView(mNormalHeader, mTabRecent, dp(44), dp(6));
            addHView(mNormalHeader, mTabFav, dp(44), 0);
            mNormalHeader.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));

            mViewModeBtn = makeCircleBtn(new ViewModeGlyphDrawable(CoverAppFolderStore.COL_WHITE, dp(1.8f), false));
            mViewModeBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    mCfg.viewMode = (mCfg.viewMode == CoverAppFolderStore.VIEW_GRID)
                            ? CoverAppFolderStore.VIEW_LIST : CoverAppFolderStore.VIEW_GRID;
                    CoverAppFolderStore.saveViewMode(mCtx, mCfg.viewMode);
                }
            });
            addHBtn(mNormalHeader, mViewModeBtn, dp(44), dp(6));

            mEditBtn = makeCircleBtn(new EditMoveGlyphDrawable(CoverAppFolderStore.COL_WHITE, dp(1.8f)));
            mEditBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    setEditMode(true);
                }
            });
            addHBtn(mNormalHeader, mEditBtn, dp(44), dp(6));

            mSearchBtn = makeCircleBtn(new SearchGlyphDrawable(CoverAppFolderStore.COL_WHITE, dp(1.9f)));
            mSearchBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    CoverSpotlight.openNow();
                }
            });
            addHBtn(mNormalHeader, mSearchBtn, dp(44), 0);

            mHudHeader.addView(mNormalHeader, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // 1B. Edit Mode Header: [TAP] [DRAG] [GROUP]   [+ FOLDER] [DONE]
            mEditHeader = new LinearLayout(ctx);
            mEditHeader.setOrientation(LinearLayout.HORIZONTAL);
            mEditHeader.setGravity(Gravity.CENTER_VERTICAL);
            mEditHeader.setVisibility(View.GONE);

            mEditMovePill = makeFilterPill("TAP", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    cancelActiveDrag();
                    mGroupSelectMode = false;
                    mGroupSelectedAppKeys.clear();
                    if (mCfg.dragDropEdit) {
                        mCfg.dragDropEdit = false;
                        CoverAppFolderStore.saveDragDropEdit(mCtx, false);
                    }
                    refreshEditHeaderPills();
                    refreshEditActionBar();
                    renderContentOnly();
                    showToast("Tap item to select  \u00B7  Tap destination to move");
                }
            });
            mEditDragPill = makeFilterPill("DRAG", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    cancelActiveDrag();
                    mGroupSelectMode = false;
                    mGroupSelectedAppKeys.clear();
                    mSelectedToken = null;
                    if (!mCfg.dragDropEdit) {
                        mCfg.dragDropEdit = true;
                        CoverAppFolderStore.saveDragDropEdit(mCtx, true);
                    }
                    refreshEditHeaderPills();
                    refreshEditActionBar();
                    renderContentOnly();
                    showToast("Hold & drag icons to reorder or group");
                }
            });
            mEditGroupPill = makeFilterPill("GROUP", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    cancelActiveDrag();
                    if (!mGroupSelectMode) {
                        mGroupSelectMode = true;
                        mSelectedToken = null;
                        refreshEditHeaderPills();
                        refreshEditActionBar();
                        renderContentOnly();
                    }
                }
            });
            addHView(mEditHeader, mEditMovePill, dp(42), dp(5));
            addHView(mEditHeader, mEditDragPill, dp(42), dp(5));
            addHView(mEditHeader, mEditGroupPill, dp(42), 0);
            mEditHeader.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));

            mAddFolderBtn = makeFilterPill("+ FOLDER", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    CoverAppFolderCustomizer.showFolderNameDialog(mCtx, null, null, null);
                }
            });
            styleFilterPill(mAddFolderBtn, false);
            addHView(mEditHeader, mAddFolderBtn, dp(42), dp(6));

            mDoneEditBtn = makeFilterPill("DONE", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    setEditMode(false);
                }
            });
            styleFilterPill(mDoneEditBtn, true);
            addHView(mEditHeader, mDoneEditBtn, dp(42), 0);
            refreshEditHeaderPills();

            mHudHeader.addView(mEditHeader, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // 2. Straight-up tabular Details Bar
            mDetailsTv = new TextView(ctx);
            mDetailsTv.setTextColor(CoverAppFolderStore.COL_TEXT_MUTED);
            mDetailsTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            mDetailsTv.setLetterSpacing(0.10f);
            mDetailsTv.setSingleLine(true);
            mDetailsTv.setEllipsize(TextUtils.TruncateAt.END);
            try {
                mDetailsTv.setFontFeatureSettings("tnum");
                mDetailsTv.setTypeface(Typeface.create(Typeface.SANS_SERIF, 600, false));
            } catch (Throwable ignored) {
            }
            LinearLayout.LayoutParams detLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            detLp.topMargin = dp(5);
            detLp.leftMargin = dp(2);
            mHudHeader.addView(mDetailsTv, detLp);

            // Subtle divider
            View div = new View(ctx);
            div.setBackgroundColor(CoverAppFolderStore.COL_DIVIDER);
            LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.7f)));
            divLp.topMargin = dp(6);
            divLp.bottomMargin = dp(4);
            mHudHeader.addView(div, divLp);

            // 3. Body Host (contains strictly-clipped bouncy ScrollView + 4-side macOS Dock Name Bar)
            mBodyHost = new FrameLayout(ctx);
            mBodyHost.setClipChildren(false);
            mBodyHost.setClipToPadding(true);

            mGridScroll = new SmartVerticalScrollView(ctx, mD);
            mGridScroll.setVerticalScrollBarEnabled(false);
            // Disable Android's RenderNode EdgeEffect stretch (which bled icons over the HUD)
            // and use our own strictly-clipped 60fps Hand-Strength Spring Bounce instead!
            mGridScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            mGridScroll.setClipChildren(true);
            mGridScroll.setClipToPadding(true);
            mGridScroll.setOutlineProvider(ViewOutlineProvider.BOUNDS);
            mGridScroll.setClipToOutline(true);

            FrameLayout gridHost = new FrameLayout(ctx);
            mGridContainer = new LinearLayout(ctx);
            mGridContainer.setOrientation(LinearLayout.VERTICAL);
            mGridContainer.setPadding(0, 0, 0, dp(22));
            gridHost.addView(mGridContainer, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            mEmptyTv = new TextView(ctx);
            mEmptyTv.setTextColor(CoverAppFolderStore.COL_TEXT_MUTED);
            mEmptyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
            mEmptyTv.setGravity(Gravity.CENTER);
            mEmptyTv.setPadding(dp(16), dp(42), dp(16), dp(42));
            mEmptyTv.setVisibility(View.GONE);
            gridHost.addView(mEmptyTv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            mGridScroll.addView(gridHost, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            mDockBar = new CoverDockIndexBar(ctx, mD);
            mDockBar.setOnDockScrubListener(new CoverDockIndexBar.OnDockScrubListener() {
                @Override
                public void onDockScrub(char letter, int index, float exactPos, boolean isUserScrubbing) {
                    mActiveLetter = letter;
                    scrollContinuouslyToDockPos(exactPos);
                }
            });

            // Sync Dock bar highlight live as user manually scrolls the continuous list
            mGridScroll.setOnScrollChangeListener(new View.OnScrollChangeListener() {
                @Override
                public void onScrollChange(View v, int scrollX, int scrollY, int oldScrollX, int oldScrollY) {
                    if (mSmoothScrollRunning || mActiveTab != CoverAppFolderStore.TAB_NAME) return;
                    syncDockToScrollY(scrollY);
                }
            });

            mBodyHost.addView(mGridScroll);
            mBodyHost.addView(mDockBar);
            mMainCol.addView(mBodyHost, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            mRoot.addView(mMainCol, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // 4. Floating Tap-to-Move / Tap-to-Group Bottom Action Bar (zero drag!)
            mEditActionBar = new LinearLayout(ctx);
            mEditActionBar.setOrientation(LinearLayout.HORIZONTAL);
            mEditActionBar.setGravity(Gravity.CENTER);
            mEditActionBar.setPadding(dp(8), dp(6), dp(8), dp(6));
            mEditActionBar.setBackground(CoverAppFolderStore.roundedStrokeBg(
                    0xF2000000, 0x66FFFFFF, dp(26), Math.max(1, dp(1.2f))));
            mEditActionBar.setElevation(dp(10));
            mEditActionBar.setClickable(true);
            mEditActionBar.setVisibility(View.GONE);
            FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            barLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            barLp.bottomMargin = dp(10);
            mRoot.addView(mEditActionBar, barLp);

            // 4B. Floating 60fps Drag & Drop Ghost Overlay (non-clickable, sits above grid)
            mDragOverlay = new FrameLayout(ctx);
            mDragOverlay.setClipChildren(false);
            mDragOverlay.setClipToPadding(false);
            mDragOverlay.setVisibility(View.GONE);
            mRoot.addView(mDragOverlay, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // 5. Expanded Folder Modal Layer (60fps VSync zoom-open right inside widget)
            mFolderModalLayer = new FrameLayout(ctx);
            mFolderModalLayer.setVisibility(View.GONE);
            mRoot.addView(mFolderModalLayer, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // 6. Monochrome Micro-Toast
            mToastPill = new TextView(ctx);
            mToastPill.setTextColor(CoverAppFolderStore.COL_BLACK);
            mToastPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            mToastPill.setGravity(Gravity.CENTER);
            mToastPill.setPadding(dp(16), dp(9), dp(16), dp(9));
            mToastPill.setBackground(CoverAppFolderStore.roundedBg(CoverAppFolderStore.COL_WHITE, dp(16)));
            mToastPill.setElevation(dp(8));
            mToastPill.setVisibility(View.GONE);
            setBold(mToastPill);
            FrameLayout.LayoutParams toastLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            toastLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            toastLp.bottomMargin = dp(48);
            mRoot.addView(mToastPill, toastLp);

            // Re-adapt padding, header compaction, and clamped icon sizing cleanly on rotation/resize
            mRoot.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int l, int t, int r, int b,
                        int ol, int ot, int or, int ob) {
                    int w = r - l;
                    int h = b - t;
                    int rot = getCoverRotation();
                    if (w > 0 && h > 0 && (w != mLastRootW || h != mLastRootH || rot != mLastRot)) {
                        mLastRootW = w;
                        mLastRootH = h;
                        mLastRot = rot;
                        CoverAppFolderStore.sMain.removeCallbacks(mRelayoutOnResize);
                        CoverAppFolderStore.sMain.postDelayed(mRelayoutOnResize, 45L);
                    }
                }
            });
            // The sandboxed window pins Display.getRotation(), so a 90<->270 flip keeps the same width
            // and the layout listener alone can miss it. The cutout always moves on rotation, so re-pad
            // whenever the window insets are dispatched.
            mRoot.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    CoverAppFolderStore.sMain.removeCallbacks(mRelayoutOnResize);
                    CoverAppFolderStore.sMain.postDelayed(mRelayoutOnResize, 45L);
                    return insets;
                }
            });
            mRoot.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) {}
                @Override public void onViewDetachedFromWindow(View v) {
                    cancelActiveDrag();
                }
            });
            applyCutoutPaddingForRotation();
        }

        private int getCoverRotation() {
            try {
                Display d = mRoot != null ? mRoot.getDisplay() : null;
                if (d == null) {
                    DisplayManager dm = (DisplayManager) mCtx.getSystemService(Context.DISPLAY_SERVICE);
                    if (dm != null) d = dm.getDisplay(1);
                }
                if (d != null) return d.getRotation();
            } catch (Throwable ignored) {
            }
            return Surface.ROTATION_0;
        }

        private int[] getCoverCutoutInsetsPx() {
            try {
                WindowInsets wi = mRoot != null ? mRoot.getRootWindowInsets() : null;
                if (wi != null) {
                    DisplayCutout dc = wi.getDisplayCutout();
                    if (dc != null) {
                        int l = Math.max(0, dc.getSafeInsetLeft());
                        int t = Math.max(0, dc.getSafeInsetTop());
                        int r = Math.max(0, dc.getSafeInsetRight());
                        int b = Math.max(0, dc.getSafeInsetBottom());
                        if ((l | t | r | b) != 0) return new int[] { l, t, r, b };
                    }
                }
            } catch (Throwable ignored) {
            }
            return CoverGeometry.insets(mCtx);
        }

        /** How much of the bottom of this page lies beside or under the cameras. */
        private int bottomNotchPx() {
            int b = getCoverCutoutInsetsPx()[3];
            if (b <= 0) return 0;
            if (mRoot.getHeight() <= 0 || !mRoot.isAttachedToWindow()) return b;
            CoverGeometry g = CoverGeometry.current(mCtx);
            if (g.bottom <= 0 || g.height <= 0) return b;
            int[] loc = new int[2];
            mRoot.getLocationOnScreen(loc);
            return Math.max(0, Math.min(b, loc[1] + mRoot.getHeight() - (g.height - g.bottom)));
        }

        private int gridBottomPad() {
            int notch = bottomNotchPx();
            // A bottom dock already lifts the list above the cameras.
            if (mGridScroll.getLayoutParams() instanceof FrameLayout.LayoutParams
                    && ((FrameLayout.LayoutParams) mGridScroll.getLayoutParams()).bottomMargin > 0) notch = 0;
            return (mEditMode ? dp(72) : dp(8)) + notch;
        }

        private void applyCutoutPaddingForRotation() {
            int[] cut = getCoverCutoutInsetsPx();
            int padL = dp(11) + cut[0];
            int padT = dp(11) + cut[1];
            int padR = dp(11) + cut[2];
            // Full vertical length: keep bottom padding 0 so the scroll viewport runs edge-to-edge
            // all the way to the bottom of the cover screen without cutting off app icons!
            int padB = 0;
            if (mMainCol.getPaddingLeft() != padL || mMainCol.getPaddingTop() != padT
                    || mMainCol.getPaddingRight() != padR || mMainCol.getPaddingBottom() != padB) {
                mMainCol.setPadding(padL, padT, padR, padB);
            }
            FrameLayout.LayoutParams barLp = (FrameLayout.LayoutParams) mEditActionBar.getLayoutParams();
            int barB = dp(10) + bottomNotchPx();
            if (barLp.bottomMargin != barB) {
                barLp.bottomMargin = barB;
                mEditActionBar.setLayoutParams(barLp);
            }
            int gridB = gridBottomPad();
            if (mGridContainer.getPaddingBottom() != gridB) mGridContainer.setPadding(0, 0, 0, gridB);
        }

        private int getAvailableInnerWidthPx() {
            int rootW = mRoot.getWidth();
            if (rootW <= 0) {
                try {
                    DisplayManager dm = (DisplayManager) mCtx.getSystemService(Context.DISPLAY_SERVICE);
                    Display d = dm != null ? dm.getDisplay(1) : null;
                    if (d != null) {
                        Point sz = new Point();
                        d.getRealSize(sz);
                        if (sz.x > 0) rootW = sz.x;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (rootW <= 0) rootW = 1000;
            return Math.max(dp(180), rootW - mMainCol.getPaddingLeft() - mMainCol.getPaddingRight());
        }

        private int computeEffectiveGridIconPx(int cols, int availWidthPx) {
            int req = dp(mCfg.iconDp);
            int safeCols = Math.max(1, cols);
            int cellPadH = (safeCols >= 5) ? dp(4) : dp(8);
            int maxBox = Math.max(dp(26), (availWidthPx / safeCols) - cellPadH - dp(2));
            return Math.min(req, maxBox);
        }

        private void adaptHeaderForWidth() {
            int innerW = getAvailableInnerWidthPx();
            boolean ultraNarrow = innerW < dp(355);
            boolean compact = innerW < dp(420);

            int btnSize = ultraNarrow ? dp(34) : (compact ? dp(38) : dp(44));
            int btnGap = ultraNarrow ? dp(3) : (compact ? dp(4) : dp(6));
            int pillH = btnSize;
            int pillPadH = ultraNarrow ? dp(8) : (compact ? dp(11) : dp(15));
            int pillMinW = ultraNarrow ? dp(34) : (compact ? dp(40) : dp(48));
            float pillSp = ultraNarrow ? 12.5f : (compact ? 13.5f : 15.5f);
            int iconPad = ultraNarrow ? dp(7) : (compact ? dp(8) : dp(10));

            mTabRecent.setText(ultraNarrow ? "REC" : "RECENT");
            TextView[] normalPills = new TextView[] { mTabName, mTabRecent, mTabFav };
            for (int i = 0; i < normalPills.length; i++) {
                TextView tv = normalPills[i];
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, pillSp);
                tv.setPadding(pillPadH, 0, pillPadH, 0);
                tv.setMinWidth(pillMinW);
                if (tv.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) tv.getLayoutParams();
                    lp.height = pillH;
                    lp.rightMargin = (i < normalPills.length - 1) ? btnGap : 0;
                    tv.setLayoutParams(lp);
                }
            }
            ImageView[] circleBtns = new ImageView[] { mViewModeBtn, mEditBtn, mSearchBtn };
            for (int i = 0; i < circleBtns.length; i++) {
                ImageView iv = circleBtns[i];
                iv.setPadding(iconPad, iconPad, iconPad, iconPad);
                if (iv.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) iv.getLayoutParams();
                    lp.width = btnSize;
                    lp.height = btnSize;
                    lp.rightMargin = (i < circleBtns.length - 1) ? btnGap : 0;
                    iv.setLayoutParams(lp);
                }
            }
            TextView[] editPills = new TextView[] { mEditMovePill, mEditDragPill, mEditGroupPill, mAddFolderBtn, mDoneEditBtn };
            mEditGroupPill.setText(ultraNarrow ? "GRP" : "GROUP");
            mAddFolderBtn.setText(ultraNarrow ? "+DIR" : (compact ? "+DIR" : "+ FOLDER"));
            int editPadH = ultraNarrow ? dp(6) : (compact ? dp(8) : dp(12));
            int editMinW = ultraNarrow ? dp(28) : (compact ? dp(34) : dp(42));
            float editSp = ultraNarrow ? 11.5f : (compact ? 12.5f : 13.5f);
            int editGap = ultraNarrow ? dp(2) : (compact ? dp(4) : dp(5));
            for (int i = 0; i < editPills.length; i++) {
                TextView tv = editPills[i];
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, editSp);
                tv.setPadding(editPadH, 0, editPadH, 0);
                tv.setMinWidth(editMinW);
                if (tv.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) tv.getLayoutParams();
                    lp.height = Math.min(pillH, dp(40));
                    lp.rightMargin = (i == 0 || i == 1 || i == 3) ? editGap : 0;
                    tv.setLayoutParams(lp);
                }
            }
        }

        View getRootView() {
            return mRoot;
        }

        @Override
        public void onStoreChanged() {
            reloadAndRender();
            if (mOpenFolderId != null && mFolderModalLayer.getVisibility() == View.VISIBLE) {
                CoverAppFolderStore.FolderItem found = findFolderById(mOpenFolderId);
                if (found != null) {
                    populateFolderModal(found);
                } else {
                    closeFolderModal(false);
                }
            }
        }

        void reloadAndRender() {
            mCfg = CoverAppFolderStore.loadConfig(mCtx);
            if (!mEditMode) {
                mActiveTab = CoverAppFolderStore.loadLastTab(mCtx, mCfg.defaultTab);
            }
            mFavKeys = CoverAppFolderStore.loadFavs(mCtx);
            mNotifCounts = CoverNotificationShade.getPackageNotificationCounts();
            mHiddenKeys = new HashSet<>(CoverAppFolderStore.loadHidden(mCtx));
            mCustomOrder = CoverAppFolderStore.loadCustomOrder(mCtx);
            mFolders = CoverAppFolderStore.loadFolders(mCtx);
            if (CoverAppFolderStore.getAllApps().isEmpty() && !CoverAppFolderStore.isLoading()) {
                CoverAppFolderStore.refreshAppIndexAsync(mCtx);
            }
            renderAll();
        }

        void onNotificationCountsUpdated(Map<String, Integer> latest) {
            if (latest == null) latest = Collections.emptyMap();
            if (latest.equals(mNotifCounts)) return;
            mNotifCounts = latest;
            if (!mRoot.isAttachedToWindow()) return;
            renderAll();
            if (mOpenFolderId != null && mFolderModalLayer.getVisibility() == View.VISIBLE) {
                CoverAppFolderStore.FolderItem found = findFolderById(mOpenFolderId);
                if (found != null) {
                    populateFolderModal(found);
                }
            }
        }

        private int getNotifCountForPkg(String pkg) {
            if (pkg == null || mNotifCounts == null) return 0;
            Integer v = mNotifCounts.get(pkg);
            return v != null ? v.intValue() : 0;
        }

        private int getNotifCountForFolder(
                CoverAppFolderStore.FolderItem folder,
                Map<String, CoverAppFolderStore.AppItem> appMap) {
            if (folder == null || folder.appKeys == null || mNotifCounts == null || mNotifCounts.isEmpty()) {
                return 0;
            }
            int total = 0;
            Set<String> seenPkgs = new HashSet<>();
            for (String k : folder.appKeys) {
                CoverAppFolderStore.AppItem ai = appMap.get(k);
                if (ai != null && ai.packageName != null && seenPkgs.add(ai.packageName)) {
                    total += getNotifCountForPkg(ai.packageName);
                }
            }
            return total;
        }

        private void setEditMode(boolean edit) {
            if (mEditMode == edit) return;
            cancelActiveDrag();
            mEditMode = edit;
            mGroupSelectMode = false;
            mSelectedToken = null;
            mGroupSelectedAppKeys.clear();
            refreshEditHeaderPills();
            if (edit) {
                if (mActiveTab == CoverAppFolderStore.TAB_RECENT) {
                    mActiveTab = CoverAppFolderStore.TAB_NAME;
                }
                mActiveLetter = 0;
                closeFolderModal(false);
                showToast(mCfg.dragDropEdit
                        ? "Hold & drag icons to reorder or group"
                        : "Tap item to select  \u00B7  Tap destination to move");
            }
            renderAll();
        }

        private void refreshEditHeaderPills() {
            if (mEditMovePill != null) styleFilterPill(mEditMovePill, !mGroupSelectMode && !mCfg.dragDropEdit);
            if (mEditDragPill != null) styleFilterPill(mEditDragPill, !mGroupSelectMode && mCfg.dragDropEdit);
            if (mEditGroupPill != null) styleFilterPill(mEditGroupPill, mGroupSelectMode);
        }

        private void applySurfaceStyle() {
            int bgCol = (mCfg.surfaceStyle == CoverAppFolderStore.SURFACE_OLED) ? CoverAppFolderStore.COL_BLACK
                    : (mCfg.surfaceStyle == CoverAppFolderStore.SURFACE_OBSIDIAN
                        ? CoverAppFolderStore.COL_OBSIDIAN : Color.TRANSPARENT);
            mHudHeader.setBackgroundColor(bgCol);
            if (mCfg.showBorder && mCfg.surfaceStyle != CoverAppFolderStore.SURFACE_TRANSPARENT) {
                mRoot.setBackground(CoverAppFolderStore.roundedStrokeBg(
                        bgCol, CoverAppFolderStore.COL_STROKE_SUBTLE, dp(24), Math.max(1, dp(1))));
            } else if (bgCol != Color.TRANSPARENT) {
                mRoot.setBackgroundColor(bgCol);
            } else {
                mRoot.setBackground(null);
            }
        }

        private void layoutDockAndScroll(boolean showDock) {
            int side = showDock ? mCfg.dockSide : CoverAppFolderStore.DOCK_OFF;
            if (side == CoverAppFolderStore.DOCK_OFF) {
                mDockBar.setVisibility(View.GONE);
                FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                mGridScroll.setLayoutParams(slp);
                return;
            }

            mDockBar.setVisibility(View.VISIBLE);
            mDockBar.configure(side, mCfg.dockSizeSp, mCfg.dockScalePct);

            int vDockW = dp(48); // generous margin so lush 24dp genie wave bows freely!
            int vContentMargin = dp(24);
            int hDockH = dp(36);

            FrameLayout.LayoutParams scLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            FrameLayout.LayoutParams dkLp;

            if (side == CoverAppFolderStore.DOCK_RIGHT) {
                scLp.rightMargin = vContentMargin;
                dkLp = new FrameLayout.LayoutParams(vDockW, ViewGroup.LayoutParams.MATCH_PARENT);
                dkLp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
                dkLp.bottomMargin = bottomNotchPx(); // letters must stay above the cameras
            } else if (side == CoverAppFolderStore.DOCK_LEFT) {
                scLp.leftMargin = vContentMargin;
                dkLp = new FrameLayout.LayoutParams(vDockW, ViewGroup.LayoutParams.MATCH_PARENT);
                dkLp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
            } else if (side == CoverAppFolderStore.DOCK_TOP) {
                scLp.topMargin = hDockH;
                dkLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, hDockH);
                dkLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            } else { // DOCK_BOTTOM
                int notch = bottomNotchPx();
                scLp.bottomMargin = hDockH + notch;
                dkLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, hDockH);
                dkLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                dkLp.bottomMargin = notch;
            }
            mGridScroll.setLayoutParams(scLp);
            mDockBar.setLayoutParams(dkLp);
            mDockBar.bringToFront();
        }

        private void renderAll() {
            applySurfaceStyle();
            applyCutoutPaddingForRotation();
            adaptHeaderForWidth();
            mNormalHeader.setVisibility(mEditMode ? View.GONE : View.VISIBLE);
            mEditHeader.setVisibility(mEditMode ? View.VISIBLE : View.GONE);
            refreshEditHeaderPills();

            styleFilterPill(mTabName, mActiveTab == CoverAppFolderStore.TAB_NAME);
            styleFilterPill(mTabRecent, mActiveTab == CoverAppFolderStore.TAB_RECENT);
            styleFilterPill(mTabFav, mActiveTab == CoverAppFolderStore.TAB_FAV);

            mViewModeBtn.setImageDrawable(new ViewModeGlyphDrawable(
                    CoverAppFolderStore.COL_WHITE, dp(1.3f), mCfg.viewMode == CoverAppFolderStore.VIEW_LIST));

            List<CoverAppFolderStore.AppItem> visibleApps = getVisibleApps();
            boolean showDock = !mEditMode
                    && mActiveTab == CoverAppFolderStore.TAB_NAME
                    && mCfg.dockSide != CoverAppFolderStore.DOCK_OFF
                    && !visibleApps.isEmpty();
            layoutDockAndScroll(showDock);

            mDockLetters.clear();
            mDockLetters.add(Character.valueOf((char) 0));
            if (showDock) {
                LinkedHashSet<Character> letters = new LinkedHashSet<>();
                for (CoverAppFolderStore.AppItem it : visibleApps) {
                    letters.add(Character.valueOf(it.firstLetter));
                }
                List<Character> sorted = new ArrayList<>(letters);
                Collections.sort(sorted, new Comparator<Character>() {
                    @Override public int compare(Character a, Character b) {
                        if (a == '#') return 1;
                        if (b == '#') return -1;
                        return Character.compare(a, b);
                    }
                });
                mDockLetters.addAll(sorted);
                mDockBar.setLetters(sorted, mActiveLetter);
            }

            renderContentOnly();
        }

        private float getAnchorYForDockIndex(int dockIdx) {
            if (dockIdx <= 0 || dockIdx >= mDockLetters.size()) return 0f;
            char ch = mDockLetters.get(dockIdx).charValue();
            View anchor = mLetterAnchorViews.get(Character.valueOf(ch));
            if (anchor != null) {
                return Math.max(0f, anchor.getTop());
            }
            // Fallback proportional position if anchor hasn't laid out yet
            int maxY = Math.max(0, mGridContainer.getHeight() - mGridScroll.getHeight());
            return maxY * (dockIdx / (float) Math.max(1, mDockLetters.size() - 1));
        }

        private void scrollContinuouslyToDockPos(float exactPos) {
            int n = mDockLetters.size();
            if (n <= 1) return;
            float clamped = Math.max(0f, Math.min(n - 1f, exactPos));
            int i0 = (int) Math.floor(clamped);
            int i1 = Math.min(n - 1, i0 + 1);
            float frac = clamped - i0;

            float y0 = getAnchorYForDockIndex(i0);
            float y1 = getAnchorYForDockIndex(i1);
            float targetY = (i0 == i1) ? y0 : (y0 + (y1 - y0) * frac);
            smoothScrollToY(targetY);
        }

        private void smoothScrollToY(float targetY) {
            mSmoothScrollTargetY = targetY;
            if (!mSmoothScrollRunning) {
                mSmoothScrollRunning = true;
                mSmoothScrollLastNs = 0L;
                Choreographer.getInstance().postFrameCallback(mSmoothScrollCb);
            }
        }

        private void syncDockToScrollY(int scrollY) {
            if (scrollY <= dp(8)) {
                mActiveLetter = 0;
                mDockBar.setSelectedLetterSilently((char) 0);
                return;
            }
            char best = 0;
            int bestTop = -1;
            int threshold = scrollY + dp(20);
            for (int i = 1; i < mDockLetters.size(); i++) {
                char c = mDockLetters.get(i).charValue();
                View v = mLetterAnchorViews.get(Character.valueOf(c));
                if (v != null && v.getTop() <= threshold && v.getTop() >= bestTop) {
                    bestTop = v.getTop();
                    best = c;
                }
            }
            if (best != mActiveLetter) {
                mActiveLetter = best;
                mDockBar.setSelectedLetterSilently(best);
            }
        }

        private List<CoverAppFolderStore.AppItem> getVisibleApps() {
            List<CoverAppFolderStore.AppItem> out = new ArrayList<>();
            for (CoverAppFolderStore.AppItem it : CoverAppFolderStore.getAllApps()) {
                if (!mHiddenKeys.contains(it.key)) out.add(it);
            }
            return out;
        }

        private void renderContentOnly() {
            List<CoverAppFolderStore.AppItem> allVisible = getVisibleApps();
            Map<String, Integer> favOrder = new HashMap<>();
            for (int i = 0; i < mFavKeys.size(); i++) favOrder.put(mFavKeys.get(i), Integer.valueOf(i));

            Map<String, Integer> customIdx = new HashMap<>();
            for (int i = 0; i < mCustomOrder.size(); i++) customIdx.put(mCustomOrder.get(i), Integer.valueOf(i));

            // Collect keys tucked inside user folders (so they don't duplicate on A-Z when not filtered)
            Set<String> inAnyFolder = new HashSet<>();
            for (CoverAppFolderStore.FolderItem f : mFolders) {
                inAnyFolder.addAll(f.appKeys);
            }

            mCurrentEntries.clear();

            if (mActiveTab == CoverAppFolderStore.TAB_FAV) {
                List<CoverAppFolderStore.AppItem> favApps = new ArrayList<>();
                for (CoverAppFolderStore.AppItem it : allVisible) {
                    if (favOrder.containsKey(it.key)) favApps.add(it);
                }
                Collections.sort(favApps, new Comparator<CoverAppFolderStore.AppItem>() {
                    @Override public int compare(CoverAppFolderStore.AppItem a, CoverAppFolderStore.AppItem b) {
                        Integer ia = favOrder.get(a.key);
                        Integer ib = favOrder.get(b.key);
                        return Integer.compare(ia != null ? ia : 9999, ib != null ? ib : 9999);
                    }
                });
                for (CoverAppFolderStore.AppItem it : favApps) mCurrentEntries.add(new DisplayEntry(it));
            } else if (mActiveTab == CoverAppFolderStore.TAB_RECENT) {
                List<CoverAppFolderStore.AppItem> rec = new ArrayList<>(allVisible);
                Collections.sort(rec, new Comparator<CoverAppFolderStore.AppItem>() {
                    @Override public int compare(CoverAppFolderStore.AppItem a, CoverAppFolderStore.AppItem b) {
                        // 1. Exact System Recent Tasks stack order (ActivityTaskManager.getRecentTasks)
                        int ra = CoverAppFolderStore.getSystemRecentRank(a.packageName);
                        int rb = CoverAppFolderStore.getSystemRecentRank(b.packageName);
                        if (ra != rb) return Integer.compare(ra, rb);
                        // 2. Real last-used timestamp (UsageStatsManager / launch tracker)
                        long ua = CoverAppFolderStore.getSystemLastUsedMs(a.packageName);
                        long ub = CoverAppFolderStore.getSystemLastUsedMs(b.packageName);
                        if (ua != ub) return Long.compare(ub, ua);
                        // 3. Fallback for never-opened apps: install time -> A-Z
                        int cmp = Long.compare(b.firstInstallTime, a.firstInstallTime);
                        return cmp != 0 ? cmp : a.labelLower.compareTo(b.labelLower);
                    }
                });
                for (CoverAppFolderStore.AppItem it : rec) mCurrentEntries.add(new DisplayEntry(it));
            } else {
                // TAB_NAME: Always continuous unbroken A-Z list/grid (Dock bar scrolls smoothly!)
                for (CoverAppFolderStore.FolderItem f : mFolders) {
                    mCurrentEntries.add(new DisplayEntry(f));
                }
                for (CoverAppFolderStore.AppItem it : allVisible) {
                    if (!inAnyFolder.contains(it.key)) {
                        mCurrentEntries.add(new DisplayEntry(it));
                    }
                }

                final boolean useCustom = !customIdx.isEmpty();
                final boolean pinFavs = mCfg.pinFavsFirst && !useCustom;
                Collections.sort(mCurrentEntries, new Comparator<DisplayEntry>() {
                    @Override
                    public int compare(DisplayEntry a, DisplayEntry b) {
                        if (useCustom) {
                            Integer ca = customIdx.get(a.token);
                            Integer cb = customIdx.get(b.token);
                            if (ca != null && cb != null) return Integer.compare(ca, cb);
                            if (ca != null) return -1;
                            if (cb != null) return 1;
                        }
                        // Keep folders cleanly at top by default when no custom order overrides
                        if (a.isFolder() != b.isFolder()) return a.isFolder() ? -1 : 1;
                        if (pinFavs && !a.isFolder() && !b.isFolder()) {
                            Integer fa = favOrder.get(a.app.key);
                            Integer fb = favOrder.get(b.app.key);
                            if (fa != null && fb == null) return -1;
                            if (fa == null && fb != null) return 1;
                            if (fa != null && fb != null) return Integer.compare(fa, fb);
                        }
                        return a.displayName().toLowerCase(Locale.ROOT)
                                .compareTo(b.displayName().toLowerCase(Locale.ROOT));
                    }
                });
            }

            updateDetailsBar(allVisible, favOrder);
            mGridContainer.setPadding(0, 0, 0, gridBottomPad());
            renderEntries(favOrder);
            refreshEditActionBar();
        }

        private void updateDetailsBar(List<CoverAppFolderStore.AppItem> allVisible, Map<String, Integer> favOrder) {
            if (!mCfg.showDetails && !mEditMode) {
                mDetailsTv.setVisibility(View.GONE);
                return;
            }
            mDetailsTv.setVisibility(View.VISIBLE);
            if (mEditMode) {
                if (mGroupSelectMode) {
                    int cnt = mGroupSelectedAppKeys.size();
                    mDetailsTv.setText(cnt == 0
                            ? "TAP APPS TO GROUP INTO A FOLDER"
                            : (cnt + " SELECTED  \u00B7  TAP MAKE FOLDER OR TAP A FOLDER"));
                } else if (mSelectedToken != null) {
                    mDetailsTv.setText("TAP ANY SLOT TO MOVE HERE  \u00B7  OR USE \u25C0 \u25B6 BELOW");
                } else {
                    mDetailsTv.setText("TAP AN APP OR FOLDER TO SELECT & MOVE");
                }
                return;
            }
            int favCount = 0;
            for (CoverAppFolderStore.AppItem it : allVisible) {
                if (favOrder.containsKey(it.key)) favCount++;
            }
            if (mActiveTab == CoverAppFolderStore.TAB_FAV) {
                mDetailsTv.setText(favCount + (favCount == 1 ? " FAVOURITE" : " FAVOURITES")
                        + "  \u00B7  HOLD APP FOR OPTIONS");
            } else if (mActiveTab == CoverAppFolderStore.TAB_RECENT) {
                String topInfo = "";
                if (!mCurrentEntries.isEmpty() && !mCurrentEntries.get(0).isFolder()) {
                    long usedMs = CoverAppFolderStore.getSystemLastUsedMs(mCurrentEntries.get(0).app.packageName);
                    if (usedMs > 0L) {
                        topInfo = "  \u00B7  LAST " + CoverAppFolderStore.formatRecentAge(usedMs).toUpperCase(Locale.ROOT);
                    }
                }
                mDetailsTv.setText("SYSTEM RECENTS" + topInfo);
            } else {
                String fPart = mFolders.isEmpty() ? "" : ("  \u00B7  " + mFolders.size()
                        + (mFolders.size() == 1 ? " FOLDER" : " FOLDERS"));
                mDetailsTv.setText(allVisible.size() + " APPS" + fPart + "  \u00B7  " + favCount + " FAV");
            }
        }

        private void renderEntries(Map<String, Integer> favOrder) {
            mGridContainer.removeAllViews();
            mRenderedSlots.clear();
            mLetterAnchorViews.clear();

            if (mCurrentEntries.isEmpty()) {
                mEmptyTv.setVisibility(View.VISIBLE);
                if (CoverAppFolderStore.getAllApps().isEmpty()) {
                    mEmptyTv.setText("Loading apps...");
                } else if (mActiveTab == CoverAppFolderStore.TAB_FAV) {
                    mEmptyTv.setText("No favourites yet\nLong-press any app to \u2605 star it");
                } else {
                    mEmptyTv.setText("No matching apps");
                }
                return;
            }
            mEmptyTv.setVisibility(View.GONE);

            Map<String, CoverAppFolderStore.AppItem> appMap = CoverAppFolderStore.getAppMap();
            int rowGap = dp(mCfg.rowGapDp);

            if (mCfg.viewMode == CoverAppFolderStore.VIEW_LIST) {
                for (int i = 0; i < mCurrentEntries.size(); i++) {
                    DisplayEntry e = mCurrentEntries.get(i);
                    View row = buildListRow(e, favOrder, appMap);
                    if (!e.isFolder()) {
                        Character ch = Character.valueOf(e.app.firstLetter);
                        if (!mLetterAnchorViews.containsKey(ch)) {
                            mLetterAnchorViews.put(ch, row);
                        }
                    }
                    RenderedSlot slot = new RenderedSlot(e, row, i);
                    mRenderedSlots.add(slot);
                    attachSlotInteractions(slot);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.bottomMargin = Math.max(dp(4), rowGap / 2);
                    mGridContainer.addView(row, lp);
                }
            } else {
                int cols = mCfg.columns;
                int total = mCurrentEntries.size();
                int scrollAvailW = mGridScroll.getWidth();
                if (scrollAvailW <= 0) {
                    int dockSub = (mDockBar.getVisibility() == View.VISIBLE
                            && (mCfg.dockSide == CoverAppFolderStore.DOCK_RIGHT
                                    || mCfg.dockSide == CoverAppFolderStore.DOCK_LEFT))
                            ? dp(24) : 0;
                    scrollAvailW = Math.max(dp(160), getAvailableInnerWidthPx() - dockSub);
                }
                int effBoxPx = computeEffectiveGridIconPx(cols, scrollAvailW);
                for (int i = 0; i < total; i += cols) {
                    LinearLayout row = new LinearLayout(mCtx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setWeightSum(cols);
                    for (int c = 0; c < cols; c++) {
                        int idx = i + c;
                        if (idx < total) {
                            DisplayEntry e = mCurrentEntries.get(idx);
                            if (!e.isFolder()) {
                                Character ch = Character.valueOf(e.app.firstLetter);
                                if (!mLetterAnchorViews.containsKey(ch)) {
                                    mLetterAnchorViews.put(ch, row);
                                }
                            }
                            View cell = buildGridCell(e, favOrder, appMap, rowGap, effBoxPx, cols);
                            RenderedSlot slot = new RenderedSlot(e, cell, idx);
                            mRenderedSlots.add(slot);
                            attachSlotInteractions(slot);
                            row.addView(cell, new LinearLayout.LayoutParams(
                                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
                        } else {
                            row.addView(new View(mCtx), new LinearLayout.LayoutParams(0, 1, 1f));
                        }
                    }
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.bottomMargin = 0;
                    mGridContainer.addView(row, rlp);
                }
            }
        }

        // =====================================================================
        // Grid Cell & List Row Builders (Apps + 2x2 Preview Folders)
        // =====================================================================

        private View buildGridCell(
                DisplayEntry entry, Map<String, Integer> favOrder,
                Map<String, CoverAppFolderStore.AppItem> appMap, int rowGapPx, int boxPx, int cols) {
            LinearLayout cell = new LinearLayout(mCtx);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            int topPad = dp(3) + Math.max(0, rowGapPx / 2);
            int botPad = dp(3) + Math.max(0, rowGapPx - rowGapPx / 2);
            int sidePad = (cols >= 5) ? dp(2) : dp(4);
            cell.setPadding(sidePad, topPad, sidePad, botPad);
            cell.setClickable(true);
            cell.setLongClickable(true);
            if (mEditMode) {
                boolean isSel = isEntrySelectedInEdit(entry);
                if (isSel) {
                    cell.setBackground(CoverAppFolderStore.roundedStrokeBg(
                            0x30FFFFFF, CoverAppFolderStore.COL_WHITE, dp(16), Math.max(2, dp(2f))));
                    cell.setScaleX(1.05f);
                    cell.setScaleY(1.05f);
                } else {
                    cell.setBackground(CoverAppFolderStore.roundedStrokeBg(
                            0x10FFFFFF, 0x38FFFFFF, dp(14), Math.max(1, dp(0.8f))));
                }
            }

            View iconBox = entry.isFolder()
                    ? buildFolderPreviewBox(entry.folder, appMap, boxPx, true)
                    : buildAppIconBox(entry.app, getNotifCountForPkg(entry.app.packageName), boxPx);
            iconBox.setTag("coversplit_app_anim_target");
            cell.addView(iconBox, new LinearLayout.LayoutParams(boxPx, boxPx));

            if (mCfg.showLabels) {
                TextView lbl = createStyledLabel(entry.displayName(), Gravity.CENTER_HORIZONTAL);
                LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lLp.topMargin = dp(4);
                cell.addView(lbl, lLp);
            }

            if (mCfg.showDetails) {
                String sub = null;
                if (entry.isFolder()) {
                    int cnt = entry.folder.appKeys.size();
                    sub = cnt + (cnt == 1 ? " app" : " apps");
                } else if (mActiveTab == CoverAppFolderStore.TAB_RECENT) {
                    long usedMs = CoverAppFolderStore.getSystemLastUsedMs(entry.app.packageName);
                    if (usedMs > 0L) {
                        sub = CoverAppFolderStore.formatRecentAge(usedMs);
                    } else if (CoverAppFolderStore.getSystemRecentRank(entry.app.packageName) < Integer.MAX_VALUE) {
                        sub = "recent";
                    }
                }
                if (sub != null) {
                    TextView meta = new TextView(mCtx);
                    meta.setText(sub);
                    meta.setTextColor(CoverAppFolderStore.COL_TEXT_MUTED);
                    meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                    meta.setSingleLine(true);
                    meta.setGravity(Gravity.CENTER_HORIZONTAL);
                    meta.setIncludeFontPadding(false);
                    LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    mLp.topMargin = dp(2);
                    cell.addView(meta, mLp);
                }
            }

            return cell;
        }

        private View buildListRow(
                DisplayEntry entry, Map<String, Integer> favOrder,
                Map<String, CoverAppFolderStore.AppItem> appMap) {
            LinearLayout row = new LinearLayout(mCtx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(9), dp(7), dp(10), dp(7));
            row.setClickable(true);
            row.setLongClickable(true);
            boolean isSelRow = mEditMode && isEntrySelectedInEdit(entry);
            row.setBackground(CoverAppFolderStore.roundedStrokeBg(
                    isSelRow ? 0x30FFFFFF : CoverAppFolderStore.COL_CARD,
                    isSelRow ? CoverAppFolderStore.COL_WHITE
                            : (mEditMode ? 0x52FFFFFF : CoverAppFolderStore.COL_STROKE_SUBTLE),
                    dp(15), Math.max(1, dp(isSelRow ? 2f : 0.8f))));

            int boxPx = Math.min(dp(mCfg.listIconDp), Math.max(dp(28), getAvailableInnerWidthPx() / 4));
            boolean isFav = !entry.isFolder() && favOrder.containsKey(entry.app.key);
            int rowNotifCount = entry.isFolder()
                    ? getNotifCountForFolder(entry.folder, appMap)
                    : getNotifCountForPkg(entry.app.packageName);
            View iconBox = entry.isFolder()
                    ? buildFolderPreviewBox(entry.folder, appMap, boxPx, false)
                    : buildAppIconBox(entry.app, 0, boxPx);
            LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(boxPx, boxPx);
            iLp.rightMargin = dp(10);
            row.addView(iconBox, iLp);

            LinearLayout textCol = new LinearLayout(mCtx);
            textCol.setOrientation(LinearLayout.VERTICAL);

            TextView lbl = createStyledLabel(entry.displayName(), Gravity.START);
            lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(15.5f, mCfg.labelSp + 2.5f));
            textCol.addView(lbl);

            if (mCfg.showDetails) {
                String detail = null;
                if (entry.isFolder()) {
                    detail = entry.folder.appKeys.size() + " apps inside";
                } else if (mActiveTab == CoverAppFolderStore.TAB_RECENT) {
                    long usedMs = CoverAppFolderStore.getSystemLastUsedMs(entry.app.packageName);
                    if (usedMs > 0L) {
                        detail = "Used " + CoverAppFolderStore.formatRecentAge(usedMs);
                    } else if (CoverAppFolderStore.getSystemRecentRank(entry.app.packageName) < Integer.MAX_VALUE) {
                        detail = "Recently opened";
                    }
                } else if (isFav) {
                    detail = "Favourite";
                }
                if (detail != null) {
                    TextView sub = new TextView(mCtx);
                    sub.setText(detail);
                    sub.setTextColor(CoverAppFolderStore.COL_TEXT_MUTED);
                    sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                    sub.setSingleLine(true);
                    textCol.addView(sub);
                }
            }
            row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (mEditMode) {
                TextView badge = new TextView(mCtx);
                if (isSelRow) {
                    badge.setText("\u2713");
                    badge.setTextColor(CoverAppFolderStore.COL_WHITE);
                    badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                } else if (!mGroupSelectMode && mSelectedToken != null) {
                    badge.setText("\u21B5");
                    badge.setTextColor(0xAAFFFFFF);
                    badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                } else {
                    badge.setText(mGroupSelectMode ? "\u25CB" : "\u21C5");
                    badge.setTextColor(CoverAppFolderStore.COL_TEXT_SEC);
                    badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                }
                row.addView(badge);
            } else if (entry.isFolder()) {
                if (rowNotifCount > 0) {
                    LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, dp(20));
                    bLp.rightMargin = dp(6);
                    row.addView(buildNotifCountBadge(rowNotifCount, dp(72)), bLp);
                }
                TextView chev = new TextView(mCtx);
                chev.setText("\u203A");
                chev.setTextColor(CoverAppFolderStore.COL_TEXT_MUTED);
                chev.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
                row.addView(chev);
            } else if (rowNotifCount > 0) {
                row.addView(buildNotifCountBadge(rowNotifCount, dp(72)),
                        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(20)));
            }
            return row;
        }

        private View buildAppIconBox(CoverAppFolderStore.AppItem item, int notifCount, int boxPx) {
            FrameLayout box = new FrameLayout(mCtx);
            ImageView iv = new ImageView(mCtx);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setAlpha(mCfg.iconAlphaPct / 100f);
            if (mCfg.monochromeIcons) iv.setColorFilter(CoverAppFolderStore.sMonoFilter);
            else iv.clearColorFilter();

            if (mCfg.iconFrame == CoverAppFolderStore.FRAME_SQUIRCLE) {
                float rad = boxPx * (mCfg.iconRadiusPct / 100f);
                box.setBackground(CoverAppFolderStore.roundedStrokeBg(
                        CoverAppFolderStore.COL_CARD, CoverAppFolderStore.COL_STROKE,
                        rad, Math.max(1, dp(0.9f))));
                int inset = Math.max(dp(4), Math.round(boxPx * 0.14f));
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                lp.setMargins(inset, inset, inset, inset);
                box.addView(iv, lp);
            } else if (mCfg.iconFrame == CoverAppFolderStore.FRAME_CIRCLE) {
                GradientDrawable circ = new GradientDrawable();
                circ.setShape(GradientDrawable.OVAL);
                circ.setColor(CoverAppFolderStore.COL_CARD);
                circ.setStroke(Math.max(1, dp(0.9f)), CoverAppFolderStore.COL_STROKE);
                box.setBackground(circ);
                int inset = Math.max(dp(5), Math.round(boxPx * 0.17f));
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                lp.setMargins(inset, inset, inset, inset);
                box.addView(iv, lp);
            } else {
                box.addView(iv, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }

            CoverAppFolderStore.bindAppIconAsync(mCtx, iv, item, boxPx);

            if (notifCount > 0) {
                addNotifBadgeToIconBox(box, notifCount, boxPx);
            }
            return box;
        }

        private TextView buildNotifCountBadge(int count, int boxPx) {
            String txt = count > 99 ? "99+" : String.valueOf(count);
            int badgeH = Math.max(dp(18), Math.min(dp(26), Math.round(boxPx * 0.27f)));
            float textSp = Math.max(9.5f, Math.min(12.5f, (badgeH / mD) * 0.56f));

            TextView badge = new TextView(mCtx);
            badge.setText(txt);
            badge.setTextColor(CoverAppFolderStore.COL_BLACK);
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
            badge.setGravity(Gravity.CENTER);
            badge.setSingleLine(true);
            badge.setIncludeFontPadding(false);
            badge.setMinWidth(badgeH);
            badge.setMinimumWidth(badgeH);
            int hPad = txt.length() > 1 ? dp(5) : dp(3);
            badge.setPadding(hPad, 0, hPad, 0);
            try {
                badge.setFontFeatureSettings("tnum");
            } catch (Throwable ignored) {
            }
            try {
                badge.setTypeface(Typeface.create(Typeface.SANS_SERIF, 700, false));
            } catch (Throwable ignored) {
                badge.setTypeface(Typeface.DEFAULT_BOLD);
            }
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.RECTANGLE);
            bg.setCornerRadius(dp(99));
            bg.setColor(CoverAppFolderStore.COL_WHITE);
            bg.setStroke(Math.max(1, dp(1.2f)), CoverAppFolderStore.COL_BLACK);
            badge.setBackground(bg);
            return badge;
        }

        private void addNotifBadgeToIconBox(FrameLayout box, int count, int boxPx) {
            if (count <= 0) return;
            int badgeH = Math.max(dp(18), Math.min(dp(26), Math.round(boxPx * 0.27f)));
            TextView badge = buildNotifCountBadge(count, boxPx);
            FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, badgeH);
            bLp.gravity = Gravity.TOP | Gravity.END;
            box.addView(badge, bLp);
        }

        private View buildFolderPreviewBox(
                CoverAppFolderStore.FolderItem folder,
                Map<String, CoverAppFolderStore.AppItem> appMap,
                int boxPx,
                boolean showBadge) {
            FrameLayout box = new FrameLayout(mCtx);
            float rad = boxPx * (mCfg.iconFrame == CoverAppFolderStore.FRAME_CIRCLE
                    ? 0.5f : (mCfg.iconRadiusPct / 100f));
            box.setBackground(CoverAppFolderStore.roundedStrokeBg(
                    CoverAppFolderStore.COL_CARD, 0x62FFFFFF, rad, Math.max(1, dp(1.0f))));

            int pad = Math.max(dp(4), Math.round(boxPx * 0.14f));
            LinearLayout grid = new LinearLayout(mCtx);
            grid.setOrientation(LinearLayout.VERTICAL);
            grid.setPadding(pad, pad, pad, pad);

            int gap = Math.max(1, dp(2));
            for (int r = 0; r < 2; r++) {
                LinearLayout row = new LinearLayout(mCtx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int c = 0; c < 2; c++) {
                    int idx = r * 2 + c;
                    ImageView mini = new ImageView(mCtx);
                    mini.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    mini.setAlpha(mCfg.iconAlphaPct / 100f);
                    if (mCfg.monochromeIcons) mini.setColorFilter(CoverAppFolderStore.sMonoFilter);
                    if (idx < folder.appKeys.size()) {
                        CoverAppFolderStore.AppItem ai = appMap.get(folder.appKeys.get(idx));
                        if (ai != null) {
                            CoverAppFolderStore.bindAppIconAsync(mCtx, mini, ai, boxPx / 2);
                        }
                    }
                    LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                    if (c == 0) mLp.rightMargin = gap;
                    row.addView(mini, mLp);
                }
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
                if (r == 0) rLp.bottomMargin = gap;
                grid.addView(row, rLp);
            }
            box.addView(grid, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            if (showBadge) {
                int folderNotifCount = getNotifCountForFolder(folder, appMap);
                if (folderNotifCount > 0) {
                    addNotifBadgeToIconBox(box, folderNotifCount, boxPx);
                }
            }
            return box;
        }

        private TextView createStyledLabel(String rawText, int gravity) {
            TextView tv = new TextView(mCtx);
            String txt = (mCfg.labelStyle == CoverAppFolderStore.LABEL_UPPER)
                    ? rawText.toUpperCase(Locale.ROOT) : rawText;
            tv.setText(txt);
            tv.setTextColor(CoverAppFolderStore.COL_WHITE);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, mCfg.labelSp);
            tv.setMaxLines(mCfg.labelLines);
            tv.setSingleLine(mCfg.labelLines == 1);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setGravity(gravity);
            tv.setIncludeFontPadding(false);
            if (mCfg.labelStyle == CoverAppFolderStore.LABEL_UPPER) {
                tv.setLetterSpacing(0.05f);
            }
            try {
                int weight = (mCfg.labelStyle == CoverAppFolderStore.LABEL_BOLD) ? 700 : 500;
                tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, weight, false));
            } catch (Throwable ignored) {
            }
            return tv;
        }

        // =====================================================================
        // Slot Interactions & Tap-to-Move / Tap-to-Group Edit Mode (Zero Drag)
        // =====================================================================

        private static final Interpolator TAP_BOUNCE_INTERP = new OvershootInterpolator(2.6f);

        private static final long FAST_HOLD_MS = 420L;

        private void attachSlotInteractions(final RenderedSlot slot) {
            final View animTargetFound = slot.view.findViewWithTag("coversplit_app_anim_target");
            final View animTarget = (animTargetFound != null) ? animTargetFound : slot.view;
            if (!mEditMode) {
                final float[] downRaw = new float[2];
                final boolean[] holdFired = new boolean[1];
                final boolean[] moved = new boolean[1];
                final Runnable holdTask = new Runnable() {
                    @Override public void run() {
                        if (mEditMode || !slot.view.isAttachedToWindow() || moved[0]) return;
                        holdFired[0] = true;
                        ViewParent p = slot.view.getParent();
                        while (p != null) {
                            p.requestDisallowInterceptTouchEvent(true);
                            p = p.getParent();
                        }
                        animTarget.animate().cancel();
                        animTarget.animate().scaleX(1f).scaleY(1f).setDuration(180L)
                                .setInterpolator(TAP_BOUNCE_INTERP).start();
                        try {
                            slot.view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        } catch (Throwable ignored) {
                        }
                        if (slot.entry.isFolder()) {
                            CoverAppFolderCustomizer.showFolderAppsPicker(mCtx, slot.entry.folder, null);
                        } else {
                            boolean isFav = mFavKeys.contains(slot.entry.app.key);
                            CoverAppFolderCustomizer.showAppContextMenu(
                                    mCtx, slot.entry.app, isFav,
                                    new Runnable() {
                                        @Override public void run() { setEditMode(true); }
                                    },
                                    new CoverAppFolderCustomizer.ToastCallback() {
                                        @Override public void showToast(String msg) {
                                            AppFolderController.this.showToast(msg);
                                        }
                                    });
                        }
                    }
                };
                slot.view.setOnLongClickListener(null);
                slot.view.setLongClickable(false);
                slot.view.setOnTouchListener(new View.OnTouchListener() {
                    @Override public boolean onTouch(View v, MotionEvent ev) {
                        int a = ev.getActionMasked();
                        if (a == MotionEvent.ACTION_DOWN) {
                            downRaw[0] = ev.getRawX();
                            downRaw[1] = ev.getRawY();
                            holdFired[0] = false;
                            moved[0] = false;
                            CoverAppFolderStore.sMain.removeCallbacks(holdTask);
                            CoverAppFolderStore.sMain.postDelayed(holdTask, FAST_HOLD_MS);
                            // Scale only the inner icon visual so the clickable cell hitbox NEVER shrinks!
                            animTarget.animate().cancel();
                            animTarget.animate().scaleX(0.90f).scaleY(0.90f).setDuration(60L)
                                    .setInterpolator(null).start();
                        } else if (a == MotionEvent.ACTION_MOVE) {
                            float dx = Math.abs(ev.getRawX() - downRaw[0]);
                            float dy = Math.abs(ev.getRawY() - downRaw[1]);
                            if (!moved[0] && (dy > dp(8) || Math.hypot(dx, dy) > dp(10))) {
                                moved[0] = true;
                                CoverAppFolderStore.sMain.removeCallbacks(holdTask);
                                v.setPressed(false);
                                animTarget.animate().cancel();
                                animTarget.animate().scaleX(1f).scaleY(1f).setDuration(140L)
                                        .setInterpolator(null).start();
                            }
                        } else if (a == MotionEvent.ACTION_UP) {
                            CoverAppFolderStore.sMain.removeCallbacks(holdTask);
                            float dx = Math.abs(ev.getRawX() - downRaw[0]);
                            float dy = Math.abs(ev.getRawY() - downRaw[1]);
                            if (dy > dp(8) || Math.hypot(dx, dy) > dp(10)) {
                                moved[0] = true;
                            }
                            animTarget.animate().cancel();
                            animTarget.animate().scaleX(1f).scaleY(1f).setDuration(220L)
                                    .setInterpolator(TAP_BOUNCE_INTERP).start();
                            if (holdFired[0] || moved[0]) {
                                holdFired[0] = false;
                                v.setPressed(false);
                                return true; // Consume UP so swipe/drag/hold never triggers tap launch
                            }
                        } else if (a == MotionEvent.ACTION_CANCEL) {
                            CoverAppFolderStore.sMain.removeCallbacks(holdTask);
                            moved[0] = true;
                            holdFired[0] = false;
                            v.setPressed(false);
                            animTarget.animate().cancel();
                            animTarget.animate().scaleX(1f).scaleY(1f).setDuration(220L)
                                    .setInterpolator(TAP_BOUNCE_INTERP).start();
                        }
                        return false;
                    }
                });
                slot.view.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (holdFired[0] || moved[0]) return;
                        CoverAppFolderStore.tick(v);
                        if (slot.entry.isFolder()) {
                            openFolderModal(slot.entry.folder);
                        } else {
                            CoverAppFolderStore.launchAppOnCover(mCtx, slot.entry.app);
                        }
                    }
                });
                return;
            }

            // Edit Mode: Supports both Tap-to-Move / Tap-to-Group AND optional 60fps Drag & Drop Edit!
            slot.view.setOnLongClickListener(null);
            slot.view.setLongClickable(false);
            if (!mGroupSelectMode && mCfg.dragDropEdit) {
                final float[] downRaw = new float[2];
                final boolean[] dragStarted = new boolean[1];
                final boolean[] editMoved = new boolean[1];
                final Runnable dragHoldTask = new Runnable() {
                    @Override public void run() {
                        if (!mEditMode || mGroupSelectMode || !mCfg.dragDropEdit || editMoved[0]) return;
                        if (!slot.view.isAttachedToWindow()) return;
                        dragStarted[0] = true;
                        startActiveDrag(slot, downRaw[0], downRaw[1]);
                    }
                };
                slot.view.setOnTouchListener(new View.OnTouchListener() {
                    @Override public boolean onTouch(View v, MotionEvent ev) {
                        int a = ev.getActionMasked();
                        if (a == MotionEvent.ACTION_DOWN) {
                            downRaw[0] = ev.getRawX();
                            downRaw[1] = ev.getRawY();
                            dragStarted[0] = false;
                            editMoved[0] = false;
                            CoverAppFolderStore.sMain.removeCallbacks(dragHoldTask);
                            CoverAppFolderStore.sMain.postDelayed(dragHoldTask, DRAG_HOLD_MS);
                            v.animate().cancel();
                            v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(55L).start();
                            return false;
                        } else if (a == MotionEvent.ACTION_MOVE) {
                            if (dragStarted[0] && mDraggingSlot == slot) {
                                moveActiveDrag(ev.getRawX(), ev.getRawY());
                                return true;
                            }
                            float dx = Math.abs(ev.getRawX() - downRaw[0]);
                            float dy = Math.abs(ev.getRawY() - downRaw[1]);
                            if (!dragStarted[0] && !editMoved[0]
                                    && (dy > dp(8) || Math.hypot(dx, dy) > dp(10))) {
                                editMoved[0] = true;
                                CoverAppFolderStore.sMain.removeCallbacks(dragHoldTask);
                                v.setPressed(false);
                                float targetSc = isEntrySelectedInEdit(slot.entry) ? 1.05f : 1f;
                                v.animate().cancel();
                                v.animate().scaleX(targetSc).scaleY(targetSc).setDuration(120L).start();
                            }
                            return false;
                        } else if (a == MotionEvent.ACTION_UP) {
                            CoverAppFolderStore.sMain.removeCallbacks(dragHoldTask);
                            if (dragStarted[0] && mDraggingSlot == slot) {
                                dragStarted[0] = false;
                                finishActiveDrag(ev.getRawX(), ev.getRawY());
                                return true;
                            }
                            float dx = Math.abs(ev.getRawX() - downRaw[0]);
                            float dy = Math.abs(ev.getRawY() - downRaw[1]);
                            if (dy > dp(8) || Math.hypot(dx, dy) > dp(10)) {
                                editMoved[0] = true;
                            }
                            float targetSc = isEntrySelectedInEdit(slot.entry) ? 1.05f : 1f;
                            v.animate().cancel();
                            v.animate().scaleX(targetSc).scaleY(targetSc).setDuration(160L)
                                    .setInterpolator(TAP_BOUNCE_INTERP).start();
                            if (editMoved[0]) {
                                v.setPressed(false);
                                return true;
                            }
                            return false;
                        } else if (a == MotionEvent.ACTION_CANCEL) {
                            CoverAppFolderStore.sMain.removeCallbacks(dragHoldTask);
                            editMoved[0] = true;
                            if (dragStarted[0] && mDraggingSlot == slot) {
                                dragStarted[0] = false;
                                cancelActiveDrag();
                                return true;
                            }
                            v.setPressed(false);
                            float targetSc = isEntrySelectedInEdit(slot.entry) ? 1.05f : 1f;
                            v.animate().cancel();
                            v.animate().scaleX(targetSc).scaleY(targetSc).setDuration(140L).start();
                            return false;
                        }
                        return false;
                    }
                });
                slot.view.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (dragStarted[0] || editMoved[0] || mDraggingSlot != null) return;
                        CoverAppFolderStore.tick(v);
                        handleEditSlotTap(slot);
                    }
                });
                return;
            }

            final float[] editDownRaw = new float[2];
            final boolean[] editTapMoved = new boolean[1];
            slot.view.setOnTouchListener(new View.OnTouchListener() {
                @Override public boolean onTouch(View v, MotionEvent ev) {
                    int a = ev.getActionMasked();
                    if (a == MotionEvent.ACTION_DOWN) {
                        editDownRaw[0] = ev.getRawX();
                        editDownRaw[1] = ev.getRawY();
                        editTapMoved[0] = false;
                        v.animate().cancel();
                        v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(55L).start();
                    } else if (a == MotionEvent.ACTION_MOVE) {
                        float dx = Math.abs(ev.getRawX() - editDownRaw[0]);
                        float dy = Math.abs(ev.getRawY() - editDownRaw[1]);
                        if (!editTapMoved[0] && (dy > dp(8) || Math.hypot(dx, dy) > dp(10))) {
                            editTapMoved[0] = true;
                            v.setPressed(false);
                            float targetSc = isEntrySelectedInEdit(slot.entry) ? 1.05f : 1f;
                            v.animate().cancel();
                            v.animate().scaleX(targetSc).scaleY(targetSc).setDuration(120L).start();
                        }
                    } else if (a == MotionEvent.ACTION_UP) {
                        float dx = Math.abs(ev.getRawX() - editDownRaw[0]);
                        float dy = Math.abs(ev.getRawY() - editDownRaw[1]);
                        if (dy > dp(8) || Math.hypot(dx, dy) > dp(10)) {
                            editTapMoved[0] = true;
                        }
                        float targetSc = isEntrySelectedInEdit(slot.entry) ? 1.05f : 1f;
                        v.animate().cancel();
                        v.animate().scaleX(targetSc).scaleY(targetSc).setDuration(160L)
                                .setInterpolator(TAP_BOUNCE_INTERP).start();
                        if (editTapMoved[0]) {
                            v.setPressed(false);
                            return true;
                        }
                    } else if (a == MotionEvent.ACTION_CANCEL) {
                        editTapMoved[0] = true;
                        v.setPressed(false);
                        float targetSc = isEntrySelectedInEdit(slot.entry) ? 1.05f : 1f;
                        v.animate().cancel();
                        v.animate().scaleX(targetSc).scaleY(targetSc).setDuration(160L)
                                .setInterpolator(TAP_BOUNCE_INTERP).start();
                    }
                    return false;
                }
            });
            slot.view.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (editTapMoved[0]) return;
                    CoverAppFolderStore.tick(v);
                    handleEditSlotTap(slot);
                }
            });
        }

        private void startActiveDrag(RenderedSlot slot, float rawX, float rawY) {
            if (slot == null || slot.view == null) return;
            cancelActiveDrag();

            // Lock parent scroll & SubLauncher pager for smooth 360-degree dragging
            ViewParent p = slot.view.getParent();
            while (p != null) {
                p.requestDisallowInterceptTouchEvent(true);
                p = p.getParent();
            }

            try {
                slot.view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            } catch (Throwable ignored) {
                CoverAppFolderStore.tick(slot.view);
            }

            mSelectedToken = null;
            refreshEditActionBar();

            mDraggingSlot = slot;
            mDragHoverIdx = -1;
            mDragHoverAction = DROP_NONE;
            mDragLastRawX = rawX;
            mDragLastRawY = rawY;

            slot.view.animate().cancel();
            slot.view.setScaleX(1f);
            slot.view.setScaleY(1f);
            slot.view.setAlpha(0.22f);

            View ghost = buildDragGhostView(slot.entry);
            int specW = View.MeasureSpec.makeMeasureSpec(Math.max(dp(64), slot.view.getWidth()), View.MeasureSpec.AT_MOST);
            int specH = View.MeasureSpec.makeMeasureSpec(Math.max(dp(64), slot.view.getHeight()), View.MeasureSpec.AT_MOST);
            ghost.measure(specW, specH);
            mDragGhostW = Math.max(dp(56), ghost.getMeasuredWidth());
            mDragGhostH = Math.max(dp(56), ghost.getMeasuredHeight());

            mDragOverlay.removeAllViews();
            FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(mDragGhostW, mDragGhostH);
            mDragOverlay.addView(ghost, glp);
            mDragOverlay.setVisibility(View.VISIBLE);
            mDragOverlay.bringToFront();

            mDragGhost = ghost;
            ghost.setScaleX(1.0f);
            ghost.setScaleY(1.0f);
            ghost.animate().scaleX(1.12f).scaleY(1.12f).setDuration(110L)
                    .setInterpolator(TAP_BOUNCE_INTERP).start();

            positionDragGhost(rawX, rawY);

            mDragAutoScrollRunning = true;
            Choreographer.getInstance().removeFrameCallback(mDragAutoScrollCb);
            Choreographer.getInstance().postFrameCallback(mDragAutoScrollCb);
        }

        private View buildDragGhostView(DisplayEntry entry) {
            LinearLayout card = new LinearLayout(mCtx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER);
            card.setPadding(dp(8), dp(7), dp(8), dp(7));
            card.setBackground(CoverAppFolderStore.roundedStrokeBg(
                    0xEE000000, 0xCCFFFFFF, dp(18), Math.max(1, dp(1.5f))));
            card.setElevation(dp(14));

            int iconPx = Math.min(dp(56), Math.max(dp(40), dp(mCfg.iconDp)));
            Map<String, CoverAppFolderStore.AppItem> appMap = CoverAppFolderStore.getAppMap();
            View iconBox = entry.isFolder()
                    ? buildFolderPreviewBox(entry.folder, appMap, iconPx, false)
                    : buildAppIconBox(entry.app, 0, iconPx);
            card.addView(iconBox, new LinearLayout.LayoutParams(iconPx, iconPx));

            TextView lbl = createStyledLabel(entry.displayName(), Gravity.CENTER);
            lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            lbl.setMaxWidth(iconPx + dp(28));
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = dp(4);
            card.addView(lbl, llp);
            return card;
        }

        private void positionDragGhost(float rawX, float rawY) {
            if (mDragGhost == null) return;
            mRoot.getLocationOnScreen(mTmpLoc);
            float gx = (rawX - mTmpLoc[0]) - (mDragGhostW * 0.5f);
            float gy = (rawY - mTmpLoc[1]) - (mDragGhostH * 0.55f);
            mDragGhost.setTranslationX(gx);
            mDragGhost.setTranslationY(gy);
        }

        private void moveActiveDrag(float rawX, float rawY) {
            if (mDraggingSlot == null || mDragGhost == null) return;
            mDragLastRawX = rawX;
            mDragLastRawY = rawY;
            positionDragGhost(rawX, rawY);
            updateDragHover(rawX, rawY);
        }

        private void updateDragHover(float rawX, float rawY) {
            if (mDraggingSlot == null) return;
            int srcIdx = mDraggingSlot.index;
            boolean srcIsFolder = mDraggingSlot.entry.isFolder();
            boolean canFolder = !srcIsFolder && (mActiveTab != CoverAppFolderStore.TAB_FAV);

            int bestIdx = -1;
            int bestAction = DROP_NONE;
            float bestDistSq = Float.MAX_VALUE;
            int slop = dp(12);

            for (int i = 0; i < mRenderedSlots.size(); i++) {
                RenderedSlot s = mRenderedSlots.get(i);
                if (s == null || s.view == null || !s.view.isAttachedToWindow()) continue;
                s.view.getLocationOnScreen(mTmpLoc);
                int l = mTmpLoc[0];
                int t = mTmpLoc[1];
                int w = s.view.getWidth();
                int h = s.view.getHeight();
                if (w <= 0 || h <= 0) continue;
                int r = l + w;
                int b = t + h;

                if (rawX >= l - slop && rawX <= r + slop && rawY >= t - slop && rawY <= b + slop) {
                    float cx = l + w * 0.5f;
                    float cy = t + h * 0.5f;
                    float dx = rawX - cx;
                    float dy = rawY - cy;
                    float d2 = dx * dx + dy * dy;
                    if (d2 < bestDistSq) {
                        bestDistSq = d2;
                        bestIdx = s.index;
                        if (s.index == srcIdx) {
                            bestAction = DROP_NONE;
                        } else if (canFolder && s.entry.isFolder()
                                && Math.abs(dx) <= w * 0.34f && Math.abs(dy) <= h * 0.34f) {
                            bestAction = DROP_FOLDER_ADD;
                        } else if (canFolder && !s.entry.isFolder()
                                && Math.abs(dx) <= w * 0.24f && Math.abs(dy) <= h * 0.24f) {
                            bestAction = DROP_FOLDER_CREATE;
                        } else {
                            bestAction = DROP_REORDER;
                        }
                    }
                }
            }

            if (bestIdx == srcIdx) {
                bestIdx = -1;
                bestAction = DROP_NONE;
            }

            if (bestIdx != mDragHoverIdx || bestAction != mDragHoverAction) {
                clearDragHoverVisual(mDragHoverIdx);
                mDragHoverIdx = bestIdx;
                mDragHoverAction = bestAction;
                applyDragHoverVisual(mDragHoverIdx, mDragHoverAction);
                if (bestAction != DROP_NONE) {
                    CoverAppFolderStore.tick(mRoot);
                }
            }
        }

        private void clearDragHoverVisual(int slotIdx) {
            if (slotIdx < 0 || slotIdx >= mRenderedSlots.size()) return;
            RenderedSlot s = mRenderedSlots.get(slotIdx);
            if (s == null || s.view == null || s == mDraggingSlot) return;
            s.view.animate().cancel();
            s.view.animate().scaleX(1f).scaleY(1f).setDuration(110L).start();
            if (mCfg.viewMode == CoverAppFolderStore.VIEW_LIST) {
                s.view.setBackground(CoverAppFolderStore.roundedStrokeBg(
                        CoverAppFolderStore.COL_CARD, 0x52FFFFFF, dp(15), Math.max(1, dp(0.8f))));
            } else {
                s.view.setBackground(CoverAppFolderStore.roundedStrokeBg(
                        0x0AFFFFFF, 0x26FFFFFF, dp(14), Math.max(1, dp(0.8f))));
            }
        }

        private void applyDragHoverVisual(int slotIdx, int action) {
            if (slotIdx < 0 || slotIdx >= mRenderedSlots.size() || action == DROP_NONE) return;
            RenderedSlot s = mRenderedSlots.get(slotIdx);
            if (s == null || s.view == null || s == mDraggingSlot) return;
            boolean isFolderDrop = (action == DROP_FOLDER_ADD || action == DROP_FOLDER_CREATE);
            float sc = isFolderDrop ? 1.10f : 1.04f;
            int fillCol = isFolderDrop ? 0x36FFFFFF : 0x1EFFFFFF;
            int strokeCol = isFolderDrop ? CoverAppFolderStore.COL_WHITE : 0x99FFFFFF;
            int strokeW = Math.max(2, dp(isFolderDrop ? 2.2f : 1.4f));
            s.view.animate().cancel();
            s.view.animate().scaleX(sc).scaleY(sc).setDuration(110L).start();
            s.view.setBackground(CoverAppFolderStore.roundedStrokeBg(
                    fillCol, strokeCol, dp(16), strokeW));
        }

        private void finishActiveDrag(float rawX, float rawY) {
            if (mDraggingSlot == null) return;
            updateDragHover(rawX, rawY);

            RenderedSlot src = mDraggingSlot;
            int targetIdx = mDragHoverIdx;
            int action = mDragHoverAction;

            cancelActiveDrag();

            if (action == DROP_NONE || targetIdx < 0 || targetIdx >= mCurrentEntries.size() || targetIdx == src.index) {
                return;
            }
            DisplayEntry targetEntry = mCurrentEntries.get(targetIdx);
            if (targetEntry == null) return;

            CoverAppFolderStore.tick(mRoot);
            if (action == DROP_FOLDER_ADD && !src.entry.isFolder() && targetEntry.isFolder()) {
                CoverAppFolderStore.addAppToFolder(mCtx, targetEntry.folder.id, src.entry.app.key);
                showToast("Added to " + targetEntry.folder.name);
            } else if (action == DROP_FOLDER_CREATE && !src.entry.isFolder() && !targetEntry.isFolder()) {
                List<String> keys = new ArrayList<>(2);
                keys.add(targetEntry.app.key);
                keys.add(src.entry.app.key);
                // Preserve target slot position in custom order
                List<String> newOrder = new ArrayList<>();
                for (DisplayEntry e : mCurrentEntries) newOrder.add(e.token);
                CoverAppFolderStore.FolderItem created =
                        CoverAppFolderStore.createFolder(mCtx, "Folder", keys);
                if (created != null) {
                    int tPos = newOrder.indexOf(targetEntry.token);
                    if (tPos >= 0) {
                        newOrder.set(tPos, created.token());
                    }
                    newOrder.remove(src.entry.token);
                    CoverAppFolderStore.saveCustomOrder(mCtx, newOrder);
                    showToast("Created folder");
                    CoverAppFolderCustomizer.showFolderNameDialog(mCtx, created, null, null);
                }
            } else {
                moveEntryOrder(src.index, targetIdx);
            }
        }

        private void cancelActiveDrag() {
            mDragAutoScrollRunning = false;
            Choreographer.getInstance().removeFrameCallback(mDragAutoScrollCb);
            if (mDragHoverIdx >= 0) {
                clearDragHoverVisual(mDragHoverIdx);
                mDragHoverIdx = -1;
            }
            mDragHoverAction = DROP_NONE;
            if (mDraggingSlot != null && mDraggingSlot.view != null) {
                mDraggingSlot.view.setAlpha(1f);
                ViewParent p = mDraggingSlot.view.getParent();
                while (p != null) {
                    p.requestDisallowInterceptTouchEvent(false);
                    p = p.getParent();
                }
            }
            mDraggingSlot = null;
            mDragGhost = null;
            if (mDragOverlay != null) {
                mDragOverlay.removeAllViews();
                mDragOverlay.setVisibility(View.GONE);
            }
        }

        private boolean isEntrySelectedInEdit(DisplayEntry entry) {
            if (entry == null) return false;
            if (mGroupSelectMode) {
                return !entry.isFolder() && mGroupSelectedAppKeys.contains(entry.app.key);
            }
            return mSelectedToken != null && mSelectedToken.equals(entry.token);
        }

        private int findSelectedEntryIndex() {
            if (mSelectedToken == null) return -1;
            for (int i = 0; i < mCurrentEntries.size(); i++) {
                if (mSelectedToken.equals(mCurrentEntries.get(i).token)) return i;
            }
            return -1;
        }

        private void handleEditSlotTap(RenderedSlot slot) {
            if (slot == null || slot.entry == null) return;
            if (mGroupSelectMode) {
                if (slot.entry.isFolder()) {
                    if (!mGroupSelectedAppKeys.isEmpty()) {
                        for (String key : mGroupSelectedAppKeys) {
                            CoverAppFolderStore.addAppToFolder(mCtx, slot.entry.folder.id, key);
                        }
                        int n = mGroupSelectedAppKeys.size();
                        mGroupSelectedAppKeys.clear();
                        showToast("Added " + n + (n == 1 ? " app" : " apps") + " to " + slot.entry.folder.name);
                        refreshEditActionBar();
                        renderContentOnly();
                    } else {
                        CoverAppFolderCustomizer.showFolderAppsPicker(mCtx, slot.entry.folder, null);
                    }
                    return;
                }
                String key = slot.entry.app.key;
                if (mGroupSelectedAppKeys.contains(key)) {
                    mGroupSelectedAppKeys.remove(key);
                } else {
                    mGroupSelectedAppKeys.add(key);
                }
                refreshEditActionBar();
                renderContentOnly();
                return;
            }

            // MOVE mode:
            // 1. Nothing selected yet -> select this item
            if (mSelectedToken == null) {
                mSelectedToken = slot.entry.token;
                refreshEditActionBar();
                renderContentOnly();
                return;
            }
            // 2. Tapped the already-selected item -> deselect
            if (mSelectedToken.equals(slot.entry.token)) {
                mSelectedToken = null;
                refreshEditActionBar();
                renderContentOnly();
                return;
            }
            // 3. Tapped another slot -> move selected item straight to this destination!
            int fromIdx = findSelectedEntryIndex();
            int toIdx = slot.index;
            if (fromIdx >= 0 && toIdx >= 0 && fromIdx != toIdx) {
                moveEntryOrder(fromIdx, toIdx);
                mSelectedToken = null;
                refreshEditActionBar();
            } else {
                mSelectedToken = slot.entry.token;
                refreshEditActionBar();
                renderContentOnly();
            }
        }

        private void moveEntryOrder(int fromIdx, int toIdx) {
            if (fromIdx == toIdx || fromIdx < 0 || toIdx < 0) return;
            if (mActiveTab == CoverAppFolderStore.TAB_FAV) {
                List<String> newFavs = new ArrayList<>();
                for (DisplayEntry e : mCurrentEntries) {
                    if (!e.isFolder()) newFavs.add(e.app.key);
                }
                if (fromIdx < newFavs.size() && toIdx < newFavs.size()) {
                    String moved = newFavs.remove(fromIdx);
                    newFavs.add(toIdx, moved);
                    CoverAppFolderStore.saveFavs(mCtx, newFavs);
                    showToast("Moved in Favourites");
                }
            } else {
                List<String> newOrder = new ArrayList<>();
                for (DisplayEntry e : mCurrentEntries) newOrder.add(e.token);
                if (fromIdx < newOrder.size() && toIdx < newOrder.size()) {
                    String moved = newOrder.remove(fromIdx);
                    newOrder.add(toIdx, moved);
                    CoverAppFolderStore.saveCustomOrder(mCtx, newOrder);
                    showToast("Moved to slot " + (toIdx + 1));
                }
            }
        }

        private void refreshEditActionBar() {
            if (mEditActionBar == null) return;
            mEditActionBar.removeAllViews();
            if (!mEditMode) {
                mEditActionBar.setVisibility(View.GONE);
                return;
            }
            if (mGroupSelectMode) {
                int cnt = mGroupSelectedAppKeys.size();
                if (cnt == 0) {
                    mEditActionBar.setVisibility(View.GONE);
                    return;
                }
                TextView makeBtn = makeFilterPill("MAKE FOLDER (" + cnt + ")", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        CoverAppFolderStore.tick(v);
                        List<String> keys = new ArrayList<>(mGroupSelectedAppKeys);
                        mGroupSelectedAppKeys.clear();
                        CoverAppFolderStore.FolderItem created =
                                CoverAppFolderStore.createFolder(mCtx, "Folder", keys);
                        showToast("Created folder (" + keys.size() + " apps)");
                        CoverAppFolderCustomizer.showFolderNameDialog(mCtx, created, null, null);
                        refreshEditActionBar();
                    }
                });
                styleFilterPill(makeBtn, true);
                addHView(mEditActionBar, makeBtn, dp(38), dp(6));

                TextView clrBtn = makeFilterPill("CLEAR", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        CoverAppFolderStore.tick(v);
                        mGroupSelectedAppKeys.clear();
                        refreshEditActionBar();
                        renderContentOnly();
                    }
                });
                styleFilterPill(clrBtn, false);
                addHView(mEditActionBar, clrBtn, dp(38), 0);
                mEditActionBar.setVisibility(View.VISIBLE);
                return;
            }

            final int idx = findSelectedEntryIndex();
            if (idx < 0) {
                mEditActionBar.setVisibility(View.GONE);
                return;
            }
            final DisplayEntry sel = mCurrentEntries.get(idx);

            TextView topBtn = makeFilterPill("\u21E4 TOP", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    if (idx > 0) moveEntryOrder(idx, 0);
                }
            });
            styleFilterPill(topBtn, false);
            addHView(mEditActionBar, topBtn, dp(38), dp(5));

            TextView leftBtn = makeFilterPill("\u25C0", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    if (idx > 0) moveEntryOrder(idx, idx - 1);
                }
            });
            styleFilterPill(leftBtn, false);
            addHView(mEditActionBar, leftBtn, dp(38), dp(5));

            TextView rightBtn = makeFilterPill("\u25B6", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    if (idx < mCurrentEntries.size() - 1) moveEntryOrder(idx, idx + 1);
                }
            });
            styleFilterPill(rightBtn, false);
            addHView(mEditActionBar, rightBtn, dp(38), dp(5));

            if (sel.isFolder()) {
                TextView appsBtn = makeFilterPill("APPS", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        CoverAppFolderStore.tick(v);
                        CoverAppFolderCustomizer.showFolderAppsPicker(mCtx, sel.folder, null);
                    }
                });
                styleFilterPill(appsBtn, false);
                addHView(mEditActionBar, appsBtn, dp(38), dp(5));
            } else {
                TextView grpBtn = makeFilterPill("+ FOLDER", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        CoverAppFolderStore.tick(v);
                        mGroupSelectMode = true;
                        mGroupSelectedAppKeys.clear();
                        mGroupSelectedAppKeys.add(sel.app.key);
                        mSelectedToken = null;
                        refreshEditHeaderPills();
                        refreshEditActionBar();
                        renderContentOnly();
                    }
                });
                styleFilterPill(grpBtn, false);
                addHView(mEditActionBar, grpBtn, dp(38), dp(5));
            }

            TextView deselBtn = makeFilterPill("\u2715", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    mSelectedToken = null;
                    refreshEditActionBar();
                    renderContentOnly();
                }
            });
            styleFilterPill(deselBtn, true);
            addHView(mEditActionBar, deselBtn, dp(38), 0);
            mEditActionBar.setVisibility(View.VISIBLE);
        }

        // =====================================================================
        // 60fps Expanded Folder Overlay (inside widget)
        // =====================================================================

        private CoverAppFolderStore.FolderItem findFolderById(String id) {
            if (id == null) return null;
            for (CoverAppFolderStore.FolderItem f : mFolders) {
                if (id.equals(f.id)) return f;
            }
            return null;
        }

        private void openFolderModal(CoverAppFolderStore.FolderItem folder) {
            if (folder == null) return;
            mOpenFolderId = folder.id;
            populateFolderModal(folder);

            cancelFolderAnim();
            mFolderModalLayer.setVisibility(View.VISIBLE);
            mFolderModalLayer.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            mFolderModalLayer.setAlpha(0f);
            mFolderModalLayer.setScaleX(0.88f);
            mFolderModalLayer.setScaleY(0.88f);

            // True 60fps damped spring pop-in for expanded folder
            final float[] pos = new float[] { 0f };
            final float[] vel = new float[] { 3.8f };
            final long[] lastNs = new long[] { 0L };
            mFolderAnimCb = new Choreographer.FrameCallback() {
                @Override
                public void doFrame(long frameTimeNanos) {
                    if (mFolderAnimCb != this) return;
                    float dt = (lastNs[0] > 0L)
                            ? Math.min(0.032f, Math.max(0.004f, (frameTimeNanos - lastNs[0]) / 1_000_000_000f))
                            : 0.0167f;
                    lastNs[0] = frameTimeNanos;

                    float acc = (1f - pos[0]) * 320f - vel[0] * 21f;
                    vel[0] += acc * dt;
                    pos[0] += vel[0] * dt;

                    if (Math.abs(1f - pos[0]) < 0.003f && Math.abs(vel[0]) < 0.02f) {
                        mFolderAnimCb = null;
                        mFolderModalLayer.setLayerType(View.LAYER_TYPE_NONE, null);
                        mFolderModalLayer.setAlpha(1f);
                        mFolderModalLayer.setScaleX(1f);
                        mFolderModalLayer.setScaleY(1f);
                        return;
                    }
                    float p = pos[0];
                    mFolderModalLayer.setAlpha(Math.max(0f, Math.min(1f, p * 1.4f)));
                    float sc = 0.88f + 0.12f * p;
                    mFolderModalLayer.setScaleX(sc);
                    mFolderModalLayer.setScaleY(sc);
                    Choreographer.getInstance().postFrameCallback(this);
                }
            };
            Choreographer.getInstance().postFrameCallback(mFolderAnimCb);
        }

        private void closeFolderModal(boolean animate) {
            mOpenFolderId = null;
            cancelFolderAnim();
            if (!animate || mFolderModalLayer.getVisibility() != View.VISIBLE) {
                mFolderModalLayer.setVisibility(View.GONE);
                mFolderModalLayer.removeAllViews();
                return;
            }
            mFolderModalLayer.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            final long durNs = 140_000_000L;
            final long[] startNs = new long[] { -1L };
            mFolderAnimCb = new Choreographer.FrameCallback() {
                @Override
                public void doFrame(long frameTimeNanos) {
                    if (mFolderAnimCb != this) return;
                    if (startNs[0] < 0L) startNs[0] = frameTimeNanos;
                    float raw = (frameTimeNanos - startNs[0]) / (float) durNs;
                    if (raw >= 1f) {
                        mFolderAnimCb = null;
                        mFolderModalLayer.setLayerType(View.LAYER_TYPE_NONE, null);
                        mFolderModalLayer.setVisibility(View.GONE);
                        mFolderModalLayer.removeAllViews();
                        return;
                    }
                    float t = 1f - Math.max(0f, raw);
                    mFolderModalLayer.setAlpha(t);
                    float sc = 0.94f + 0.06f * t;
                    mFolderModalLayer.setScaleX(sc);
                    mFolderModalLayer.setScaleY(sc);
                    Choreographer.getInstance().postFrameCallback(this);
                }
            };
            Choreographer.getInstance().postFrameCallback(mFolderAnimCb);
        }

        private void cancelFolderAnim() {
            if (mFolderAnimCb != null) {
                try {
                    Choreographer.getInstance().removeFrameCallback(mFolderAnimCb);
                } catch (Throwable ignored) {
                }
                mFolderAnimCb = null;
            }
            mFolderModalLayer.setLayerType(View.LAYER_TYPE_NONE, null);
        }

        private void populateFolderModal(final CoverAppFolderStore.FolderItem folder) {
            mFolderModalLayer.removeAllViews();
            mFolderModalLayer.setBackgroundColor(0xE0000000);
            mFolderModalLayer.setClickable(true);
            mFolderModalLayer.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { closeFolderModal(true); }
            });

            LinearLayout card = new LinearLayout(mCtx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(CoverAppFolderStore.roundedStrokeBg(
                    CoverAppFolderStore.COL_BLACK, 0x56FFFFFF, dp(22), Math.max(1, dp(1))));
            card.setPadding(dp(12), dp(12), dp(12), dp(12));
            card.setClickable(true);

            // Header: Folder Name + [+ Apps] + [Rename] + [×]
            LinearLayout head = new LinearLayout(mCtx);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);

            TextView title = new TextView(mCtx);
            title.setText(folder.name);
            title.setTextColor(CoverAppFolderStore.COL_WHITE);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f);
            setBold(title);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView addBtn = makeFilterPill("+ APPS", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    CoverAppFolderCustomizer.showFolderAppsPicker(mCtx, folder, null);
                }
            });
            styleFilterPill(addBtn, false);
            addHView(head, addBtn, dp(40), dp(6));

            TextView renBtn = makeFilterPill("RENAME", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    CoverAppFolderCustomizer.showFolderNameDialog(mCtx, folder, null, null);
                }
            });
            styleFilterPill(renBtn, false);
            addHView(head, renBtn, dp(40), dp(6));

            TextView closeBtn = makeFilterPill("\u00D7", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    closeFolderModal(true);
                }
            });
            styleFilterPill(closeBtn, true);
            addHView(head, closeBtn, dp(40), 0);
            card.addView(head);

            View div = new View(mCtx);
            div.setBackgroundColor(CoverAppFolderStore.COL_DIVIDER);
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.8f)));
            dLp.topMargin = dp(9);
            dLp.bottomMargin = dp(9);
            card.addView(div, dLp);

            ScrollView sc = new SmartVerticalScrollView(mCtx, mD);
            sc.setVerticalScrollBarEnabled(false);
            sc.setOverScrollMode(View.OVER_SCROLL_NEVER);
            sc.setClipChildren(true);
            sc.setClipToPadding(true);
            sc.setOutlineProvider(ViewOutlineProvider.BOUNDS);
            sc.setClipToOutline(true);
            LinearLayout grid = new LinearLayout(mCtx);
            grid.setOrientation(LinearLayout.VERTICAL);

            Map<String, CoverAppFolderStore.AppItem> appMap = CoverAppFolderStore.getAppMap();
            List<CoverAppFolderStore.AppItem> items = new ArrayList<>();
            for (String k : folder.appKeys) {
                CoverAppFolderStore.AppItem ai = appMap.get(k);
                if (ai != null) items.add(ai);
            }

            if (items.isEmpty()) {
                TextView empty = new TextView(mCtx);
                empty.setText("Folder is empty\nTap + APPS to add apps");
                empty.setTextColor(CoverAppFolderStore.COL_TEXT_MUTED);
                empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(dp(12), dp(28), dp(12), dp(28));
                grid.addView(empty);
            } else {
                int cols = Math.min(4, Math.max(3, mCfg.columns));
                int[] modalCut = getCoverCutoutInsetsPx();
                int modalAvailW = Math.max(dp(180),
                        (mRoot.getWidth() > 0 ? mRoot.getWidth() : 1000)
                                - modalCut[0] - modalCut[2] - dp(56));
                int boxPx = computeEffectiveGridIconPx(cols, modalAvailW);
                for (int i = 0; i < items.size(); i += cols) {
                    LinearLayout row = new LinearLayout(mCtx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setWeightSum(cols);
                    for (int c = 0; c < cols; c++) {
                        int idx = i + c;
                        if (idx < items.size()) {
                            final CoverAppFolderStore.AppItem ai = items.get(idx);
                            LinearLayout cell = new LinearLayout(mCtx);
                            cell.setOrientation(LinearLayout.VERTICAL);
                            cell.setGravity(Gravity.CENTER_HORIZONTAL);
                            cell.setPadding(dp(4), dp(8), dp(4), dp(8));
                            cell.addView(buildAppIconBox(ai, getNotifCountForPkg(ai.packageName), boxPx),
                                    new LinearLayout.LayoutParams(boxPx, boxPx));
                            if (mCfg.showLabels) {
                                TextView lbl = createStyledLabel(ai.label, Gravity.CENTER_HORIZONTAL);
                                LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                                lLp.topMargin = dp(4);
                                cell.addView(lbl, lLp);
                            }
                            final float[] cellDown = new float[2];
                            final boolean[] cellMoved = new boolean[1];
                            cell.setOnTouchListener(new View.OnTouchListener() {
                                @Override public boolean onTouch(View v, MotionEvent ev) {
                                    int a = ev.getActionMasked();
                                    if (a == MotionEvent.ACTION_DOWN) {
                                        cellDown[0] = ev.getRawX();
                                        cellDown[1] = ev.getRawY();
                                        cellMoved[0] = false;
                                    } else if (a == MotionEvent.ACTION_MOVE) {
                                        float dx = Math.abs(ev.getRawX() - cellDown[0]);
                                        float dy = Math.abs(ev.getRawY() - cellDown[1]);
                                        if (!cellMoved[0] && (dy > dp(8) || Math.hypot(dx, dy) > dp(10))) {
                                            cellMoved[0] = true;
                                            v.setPressed(false);
                                        }
                                    } else if (a == MotionEvent.ACTION_UP) {
                                        float dx = Math.abs(ev.getRawX() - cellDown[0]);
                                        float dy = Math.abs(ev.getRawY() - cellDown[1]);
                                        if (dy > dp(8) || Math.hypot(dx, dy) > dp(10)) {
                                            cellMoved[0] = true;
                                        }
                                        if (cellMoved[0]) {
                                            v.setPressed(false);
                                            return true;
                                        }
                                    } else if (a == MotionEvent.ACTION_CANCEL) {
                                        cellMoved[0] = true;
                                        v.setPressed(false);
                                    }
                                    return false;
                                }
                            });
                            cell.setOnClickListener(new View.OnClickListener() {
                                @Override public void onClick(View v) {
                                    if (cellMoved[0]) return;
                                    CoverAppFolderStore.tick(v);
                                    closeFolderModal(false);
                                    CoverAppFolderStore.launchAppOnCover(mCtx, ai);
                                }
                            });
                            cell.setOnLongClickListener(new View.OnLongClickListener() {
                                @Override public boolean onLongClick(View v) {
                                    CoverAppFolderStore.tick(v);
                                    CoverAppFolderStore.removeAppFromFolder(mCtx, folder.id, ai.key);
                                    showToast("Removed " + ai.label + " from " + folder.name);
                                    return true;
                                }
                            });
                            row.addView(cell, new LinearLayout.LayoutParams(
                                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
                        } else {
                            row.addView(new View(mCtx), new LinearLayout.LayoutParams(0, 1, 1f));
                        }
                    }
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.bottomMargin = 0;
                    grid.addView(row, rlp);
                }
            }

            sc.addView(grid, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            card.addView(sc, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            int[] modalCut = getCoverCutoutInsetsPx();
            FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.gravity = Gravity.CENTER;
            cLp.setMargins(
                    dp(16) + modalCut[0],
                    dp(20) + modalCut[1],
                    dp(16) + modalCut[2],
                    Math.max(dp(20) + modalCut[3], (getCoverRotation() == Surface.ROTATION_0) ? dp(52) : dp(20)));
            mFolderModalLayer.addView(card, cLp);
        }

        private void showToast(String msg) {
            CoverAppFolderStore.sMain.removeCallbacks(mHideToastRunnable);
            mToastPill.setText(msg);
            mToastPill.setAlpha(0f);
            mToastPill.setVisibility(View.VISIBLE);
            mToastPill.animate().alpha(1f).setDuration(130L).start();
            CoverAppFolderStore.sMain.postDelayed(mHideToastRunnable, 1700L);
        }

        private TextView makeFilterPill(String label, View.OnClickListener l) {
            TextView tv = new TextView(mCtx);
            tv.setText(label);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
            tv.setLetterSpacing(0.05f);
            tv.setGravity(Gravity.CENTER);
            tv.setIncludeFontPadding(false);
            tv.setPadding(dp(15), 0, dp(15), 0);
            tv.setMinWidth(dp(48));
            setBold(tv);
            tv.setOnClickListener(l);
            return tv;
        }

        private void styleFilterPill(TextView tv, boolean active) {
            tv.setTextColor(active ? CoverAppFolderStore.COL_BLACK : CoverAppFolderStore.COL_WHITE);
            if (active) {
                tv.setBackground(CoverAppFolderStore.roundedBg(CoverAppFolderStore.COL_WHITE, dp(22)));
            } else {
                tv.setBackground(CoverAppFolderStore.roundedStrokeBg(
                        CoverAppFolderStore.COL_BLACK, CoverAppFolderStore.COL_STROKE,
                        dp(22), Math.max(1, dp(1.1f))));
            }
        }

        private ImageView makeCircleBtn(Drawable glyph) {
            ImageView iv = new ImageView(mCtx);
            iv.setImageDrawable(glyph);
            iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            int pad = dp(10);
            iv.setPadding(pad, pad, pad, pad);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(CoverAppFolderStore.COL_BLACK);
            bg.setStroke(Math.max(1, dp(1.1f)), CoverAppFolderStore.COL_STROKE);
            iv.setBackground(bg);
            iv.setClickable(true);
            return iv;
        }

        private void addHView(LinearLayout row, View v, int h, int rightMargin) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h);
            lp.rightMargin = rightMargin;
            row.addView(v, lp);
        }

        private void addHBtn(LinearLayout row, View v, int size, int rightMargin) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            lp.rightMargin = rightMargin;
            row.addView(v, lp);
        }

        private int dp(float v) {
            return CoverAppFolderStore.dp(mD, v);
        }

        private void setBold(TextView tv) {
            try {
                tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, 700, false));
            } catch (Throwable ignored) {
                tv.setTypeface(Typeface.DEFAULT_BOLD);
            }
        }
    }

    // =========================================================================
    // Smart Scroll & Crisp Monochrome Vector Icons
    // =========================================================================

    /**
     * 60fps Hand-Strength Spring ScrollView:
     *  - Strictly clips content to its own bounds (icons never bleed into the HUD).
     *  - Tracks real finger velocity (VelocityTracker) so both manual edge pulls AND
     *    high-speed flings into the top/bottom edge bounce proportionally to hand strength
     *    via a damped harmonic spring (a = -k*x - c*v) running on Choreographer VSync.
     */
    private static final class SmartVerticalScrollView extends ScrollView {
        private final float mDensity;
        private final float mSlop;
        private float mDownX;
        private float mDownY;
        private float mLastY;
        private int mAxis = 0;

        // Hand-strength velocity & spring physics state
        private VelocityTracker mVt;
        private boolean mDraggingBounce = false;
        private boolean mDragConsumed = false;
        private boolean mChildCancelSent = false;
        private int mBounceSign = 0; // +1 = top pull-down, -1 = bottom pull-up
        private float mBounceY = 0f;
        private float mBounceVel = 0f;
        private float mFlingTrackVel = 0f;
        private long mLastFlingTrackMs = 0L;
        private int mLastScrollY = 0;
        private boolean mSpringRunning = false;
        private long mLastSpringNs = 0L;

        private final Choreographer.FrameCallback mSpringCb = new Choreographer.FrameCallback() {
            @Override
            public void doFrame(long frameTimeNanos) {
                if (!mSpringRunning) return;
                float dt = (mLastSpringNs > 0L)
                        ? Math.min(0.032f, Math.max(0.004f, (frameTimeNanos - mLastSpringNs) / 1_000_000_000f))
                        : 0.0167f;
                mLastSpringNs = frameTimeNanos;

                // Underdamped harmonic spring: snappy & physically elastic
                float stiffness = 270f;
                float damping = 18.5f;
                float acc = -mBounceY * stiffness - mBounceVel * damping;
                mBounceVel += acc * dt;
                mBounceY += mBounceVel * dt;

                float maxBounce = 110f * mDensity;
                if (mBounceY > maxBounce) {
                    mBounceY = maxBounce;
                    mBounceVel *= 0.2f;
                } else if (mBounceY < -maxBounce) {
                    mBounceY = -maxBounce;
                    mBounceVel *= 0.2f;
                }

                applyBounceVisual();

                if (Math.abs(mBounceY) < 0.45f && Math.abs(mBounceVel) < 8f) {
                    mBounceY = 0f;
                    mBounceVel = 0f;
                    mSpringRunning = false;
                    mLastSpringNs = 0L;
                    applyBounceVisual();
                    return;
                }
                Choreographer.getInstance().postFrameCallback(this);
            }
        };

        SmartVerticalScrollView(Context context, float density) {
            super(context);
            mDensity = density;
            float s = 16f;
            try {
                s = ViewConfiguration.get(context).getScaledTouchSlop();
            } catch (Throwable ignored) {
            }
            mSlop = Math.max(9f * density, s);
            setOverScrollMode(View.OVER_SCROLL_NEVER);
            setClipChildren(true);
            setClipToPadding(true);
        }

        private int getMaxScrollY() {
            if (getChildCount() == 0) return 0;
            View child = getChildAt(0);
            int contentH = child.getHeight() + getPaddingTop() + getPaddingBottom();
            return Math.max(0, contentH - getHeight());
        }

        private void applyBounceVisual() {
            if (getChildCount() > 0) {
                View ch = getChildAt(0);
                if (ch != null) {
                    ch.setTranslationY(mBounceY);
                }
            }
        }

        private void startSpringLoop() {
            if (!mSpringRunning) {
                mSpringRunning = true;
                mLastSpringNs = 0L;
                Choreographer.getInstance().postFrameCallback(mSpringCb);
            }
        }

        private void stopSpringLoop() {
            if (mSpringRunning) {
                mSpringRunning = false;
                mLastSpringNs = 0L;
                try {
                    Choreographer.getInstance().removeFrameCallback(mSpringCb);
                } catch (Throwable ignored) {
                }
            }
        }

        private void triggerImpactBounce(float velocityPxPerSec) {
            // Convert hand fling speed into proportional elastic impulse!
            float maxImpulse = 1550f * mDensity;
            float impulse = velocityPxPerSec * 0.42f;
            if (impulse > maxImpulse) impulse = maxImpulse;
            if (impulse < -maxImpulse) impulse = -maxImpulse;
            if (Math.abs(impulse) < 45f * mDensity) return;
            mBounceVel = impulse;
            startSpringLoop();
        }

        @Override
        public void fling(int velocityY) {
            super.fling(velocityY);
            // Positive velocityY scrolls DOWN (content moves UP -> negative bounce at bottom edge)
            // Negative velocityY scrolls UP (content moves DOWN -> positive bounce at top edge)
            mFlingTrackVel = -velocityY;
            mLastFlingTrackMs = android.os.SystemClock.uptimeMillis();
            mLastScrollY = getScrollY();
        }

        @Override
        protected void onScrollChanged(int l, int t, int oldl, int oldt) {
            super.onScrollChanged(l, t, oldl, oldt);
            long now = android.os.SystemClock.uptimeMillis();
            if (mLastFlingTrackMs > 0L && now > mLastFlingTrackMs) {
                float dtSec = (now - mLastFlingTrackMs) / 1000f;
                if (dtSec > 0.002f && dtSec < 0.15f) {
                    // Instantaneous content velocity (positive = moving down toward top edge)
                    float instVel = (oldt - t) / dtSec;
                    mFlingTrackVel = mFlingTrackVel * 0.55f + instVel * 0.45f;
                }
            }
            mLastFlingTrackMs = now;
            mLastScrollY = t;
        }

        @Override
        protected void onOverScrolled(int scrollX, int scrollY, boolean clampedX, boolean clampedY) {
            int prevY = getScrollY();
            super.onOverScrolled(scrollX, scrollY, clampedX, clampedY);
            if (clampedY && !mDraggingBounce && Math.abs(mFlingTrackVel) > 120f * mDensity) {
                int maxY = getMaxScrollY();
                boolean hitTop = (scrollY <= 0 && mFlingTrackVel > 0f && prevY >= 0);
                boolean hitBot = (scrollY >= maxY && mFlingTrackVel < 0f && prevY <= maxY);
                if (hitTop || hitBot) {
                    float impact = mFlingTrackVel;
                    mFlingTrackVel = 0f;
                    triggerImpactBounce(impact);
                }
            }
        }

        private void cancelChildTouch(MotionEvent ev) {
            if (mChildCancelSent || ev == null) return;
            mChildCancelSent = true;
            MotionEvent cancel = MotionEvent.obtain(ev);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(cancel);
            cancel.recycle();
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_MOVE) {
                // Never steal a slightly jittery thumb tap as a scroll until vertical travel exceeds mSlop!
                if (mAxis != 1) {
                    return false;
                }
                if (mDraggingBounce || getMaxScrollY() == 0) {
                    return true;
                }
            }
            return super.onInterceptTouchEvent(ev);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            int action = ev.getActionMasked();
            if (mVt == null) mVt = VelocityTracker.obtain();
            mVt.addMovement(ev);

            if (action == MotionEvent.ACTION_DOWN) {
                mDownX = ev.getX();
                mDownY = ev.getY();
                mLastY = mDownY;
                mAxis = 0;
                mDraggingBounce = false;
                mDragConsumed = false;
                mChildCancelSent = false;
                mBounceSign = 0;
                mFlingTrackVel = 0f;
                stopSpringLoop();
                // Protect taps from accidental interception by Samsung's outer Cover Home widget pager
                // until a deliberate horizontal swipe is confirmed!
                disallowParent(true);
            } else if (action == MotionEvent.ACTION_MOVE) {
                float y = ev.getY();
                float dyStep = y - mLastY;
                mLastY = y;

                if (mAxis == 0) {
                    float dx = Math.abs(ev.getX() - mDownX);
                    float dy = Math.abs(y - mDownY);
                    float horizThresh = Math.max(20f * mDensity, mSlop * 1.35f);
                    if (dy > mSlop && dy > dx * 1.15f) {
                        mAxis = 1;
                        mDragConsumed = true;
                        disallowParent(true);
                    } else if (dx > horizThresh && dx > dy * 1.45f) {
                        mAxis = 2;
                        mDragConsumed = true;
                        disallowParent(false);
                    }
                }

                if (mAxis == 1) {
                    int sy = getScrollY();
                    int maxY = getMaxScrollY();
                    // At bottom pulling UP -> rubber-band bounce; at top pulling DOWN -> bounce
                    boolean atBottomPullUp = (sy >= maxY && dyStep < 0f);
                    boolean atTopPullDown = (sy <= 0 && dyStep > 0f);
                    if (!mDraggingBounce && (atBottomPullUp || atTopPullDown)) {
                        mDraggingBounce = true;
                        mDragConsumed = true;
                        mBounceSign = atTopPullDown ? 1 : -1;
                        cancelChildTouch(ev);
                    }
                    if (mDraggingBounce) {
                        // Progressive rubber-band resistance; seamlessly exits if user reverses back!
                        float maxPull = 96f * mDensity;
                        boolean pullingOut = (mBounceSign > 0 && dyStep > 0f) || (mBounceSign < 0 && dyStep < 0f);
                        float factor = pullingOut
                                ? (0.44f * (1f - Math.min(0.82f, Math.abs(mBounceY) / maxPull)))
                                : 0.65f;
                        mBounceY += dyStep * factor;
                        if ((mBounceSign < 0 && mBounceY >= 0f) || (mBounceSign > 0 && mBounceY <= 0f)) {
                            mBounceY = 0f;
                            mDraggingBounce = false;
                            mBounceSign = 0;
                            applyBounceVisual();
                            // Let super.dispatchTouchEvent resume normal scrolling immediately!
                        } else {
                            applyBounceVisual();
                            return true;
                        }
                    } else if (maxY == 0) {
                        // Non-scrollable short grid (e.g. Favourites): cancel child so vertical swipe never clicks
                        cancelChildTouch(ev);
                        return true;
                    }
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                float releaseVy = 0f;
                if (mVt != null) {
                    mVt.computeCurrentVelocity(1000, 7000f * mDensity);
                    releaseVy = mVt.getYVelocity();
                    mVt.recycle();
                    mVt = null;
                }
                boolean wasBounce = mDraggingBounce || Math.abs(mBounceY) > 0.5f;
                boolean wasDrag = mDragConsumed || mAxis != 0;
                boolean hadCancel = mChildCancelSent;
                if (wasBounce) {
                    mDraggingBounce = false;
                    mBounceSign = 0;
                    // Hand release velocity feeds directly into the rebound spring!
                    mBounceVel = Math.max(-1200f * mDensity, Math.min(1200f * mDensity, releaseVy * 0.35f));
                    startSpringLoop();
                }
                mAxis = 0;
                mDragConsumed = false;
                disallowParent(false);
                if (action == MotionEvent.ACTION_UP && (wasBounce || hadCancel || (wasDrag && getMaxScrollY() == 0))) {
                    cancelChildTouch(ev);
                    mChildCancelSent = false;
                    return true;
                }
                mChildCancelSent = false;
            }
            return super.dispatchTouchEvent(ev);
        }

        private void disallowParent(boolean disallow) {
            ViewParent p = getParent();
            while (p != null) {
                p.requestDisallowInterceptTouchEvent(disallow);
                p = p.getParent();
            }
        }
    }

    private static final class SearchGlyphDrawable extends Drawable {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        SearchGlyphDrawable(int color, float stroke) {
            mPaint.setColor(color);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(stroke);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width(), h = b.height();
            if (w <= 0f || h <= 0f) return;
            float r = Math.min(w, h) * 0.30f;
            float cx = b.left + w * 0.42f;
            float cy = b.top + h * 0.42f;
            canvas.drawCircle(cx, cy, r, mPaint);
            float off = r * 0.72f;
            canvas.drawLine(cx + off, cy + off, b.right - w * 0.12f, b.bottom - h * 0.12f, mPaint);
        }

        @Override public void setAlpha(int alpha) { mPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { mPaint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static final class SlidersGlyphDrawable extends Drawable {
        private final Paint mLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mDot = new Paint(Paint.ANTI_ALIAS_FLAG);

        SlidersGlyphDrawable(int color, float stroke) {
            mLine.setColor(color);
            mLine.setStyle(Paint.Style.STROKE);
            mLine.setStrokeWidth(stroke);
            mLine.setStrokeCap(Paint.Cap.ROUND);
            mDot.setColor(color);
            mDot.setStyle(Paint.Style.FILL);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width(), h = b.height();
            if (w <= 0f || h <= 0f) return;
            float x1 = b.left + w * 0.14f, x2 = b.right - w * 0.14f;
            float r = Math.min(w, h) * 0.11f;
            float[] ys = new float[]{ b.top + h * 0.25f, b.top + h * 0.50f, b.top + h * 0.75f };
            float[] ks = new float[]{ 0.35f, 0.70f, 0.42f };
            for (int i = 0; i < 3; i++) {
                canvas.drawLine(x1, ys[i], x2, ys[i], mLine);
                canvas.drawCircle(x1 + (x2 - x1) * ks[i], ys[i], r, mDot);
            }
        }

        @Override public void setAlpha(int alpha) { mLine.setAlpha(alpha); mDot.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { mLine.setColorFilter(cf); mDot.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static final class ViewModeGlyphDrawable extends Drawable {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean mIsList;

        ViewModeGlyphDrawable(int color, float stroke, boolean isList) {
            mIsList = isList;
            mPaint.setColor(color);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(stroke);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width(), h = b.height();
            if (w <= 0f || h <= 0f) return;
            if (mIsList) {
                // Show 2x2 grid icon (tap to switch to Grid)
                float g = w * 0.14f;
                float s = (w - g * 3f) * 0.5f;
                canvas.drawRect(b.left + g, b.top + g, b.left + g + s, b.top + g + s, mPaint);
                canvas.drawRect(b.left + g * 2 + s, b.top + g, b.right - g, b.top + g + s, mPaint);
                canvas.drawRect(b.left + g, b.top + g * 2 + s, b.left + g + s, b.bottom - g, mPaint);
                canvas.drawRect(b.left + g * 2 + s, b.top + g * 2 + s, b.right - g, b.bottom - g, mPaint);
            } else {
                // Show 3 list lines icon (tap to switch to List)
                float x1 = b.left + w * 0.16f, x2 = b.right - w * 0.16f;
                canvas.drawLine(x1, b.top + h * 0.25f, x2, b.top + h * 0.25f, mPaint);
                canvas.drawLine(x1, b.top + h * 0.50f, x2, b.top + h * 0.50f, mPaint);
                canvas.drawLine(x1, b.top + h * 0.75f, x2, b.top + h * 0.75f, mPaint);
            }
        }

        @Override public void setAlpha(int alpha) { mPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { mPaint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static final class EditMoveGlyphDrawable extends Drawable {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();

        EditMoveGlyphDrawable(int color, float stroke) {
            mPaint.setColor(color);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(stroke);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width(), h = b.height();
            if (w <= 0f || h <= 0f) return;
            mPath.reset();
            // Crisp minimalist diagonal pencil glyph
            mPath.moveTo(b.left + w * 0.18f, b.top + h * 0.82f);
            mPath.lineTo(b.left + w * 0.24f, b.top + h * 0.58f);
            mPath.lineTo(b.left + w * 0.66f, b.top + h * 0.16f);
            mPath.lineTo(b.left + w * 0.84f, b.top + h * 0.34f);
            mPath.lineTo(b.left + w * 0.42f, b.top + h * 0.76f);
            mPath.close();
            canvas.drawPath(mPath, mPaint);
        }

        @Override public void setAlpha(int alpha) { mPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { mPaint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
