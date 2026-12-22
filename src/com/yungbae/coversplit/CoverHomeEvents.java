package com.yungbae.coversplit;

import android.app.Activity;
import android.view.Display;
import android.view.View;
import android.view.WindowManager;

import java.util.concurrent.CopyOnWriteArrayList;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * One hook per event, shared by every feature. Four classes used to hook the same SubHomeActivity
 * lifecycle and WindowManagerGlobal.addView methods independently.
 */
final class CoverHomeEvents {
    private static final String TAG = "CoverSplit:Events: ";

    static class Listener {
        void onCreate(Activity a) {}
        void onResume(Activity a) {}
        void onPause(Activity a) {}
        void onStop(Activity a) {}
        void onDestroy(Activity a) {}
        void onNewIntent(Activity a) {}
        void onConfigurationChanged(Activity a) {}
        void beforeWindowAdded(View root, WindowManager.LayoutParams lp, String title) {}
        void onWindowAdded(View root, WindowManager.LayoutParams lp, String title, Display display) {}
        void onWindowRemoved(View root) {}
    }

    private static final CopyOnWriteArrayList<Listener> sListeners = new CopyOnWriteArrayList<>();
    private static boolean sInstalled;

    private CoverHomeEvents() {
    }

    static void add(Listener l) {
        sListeners.addIfAbsent(l);
    }

    static synchronized void install(ClassLoader cl) {
        if (sInstalled) return;
        sInstalled = true;
        Class<?> home = XposedHelpers.findClassIfExists("com.android.systemui.subscreen.SubHomeActivity", cl);
        if (home != null) {
            for (final String m : new String[] { "onCreate", "onResume", "onPause", "onStop",
                    "onDestroy", "onNewIntent", "onConfigurationChanged" }) {
                try {
                    XposedBridge.hookAllMethods(home, m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.thisObject instanceof Activity) dispatch(m, (Activity) param.thisObject);
                        }
                    });
                } catch (Throwable t) {
                    XposedBridge.log(TAG + m + " hook failed: " + t);
                }
            }
        } else {
            XposedBridge.log(TAG + "SubHomeActivity not found");
        }

        Class<?> wmg = XposedHelpers.findClassIfExists("android.view.WindowManagerGlobal", cl);
        if (wmg == null) return;
        try {
            XposedBridge.hookAllMethods(wmg, "addView", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    WindowManager.LayoutParams lp = params(param.args);
                    if (lp == null) return;
                    String title = titleOf(lp);
                    for (Listener l : sListeners) {
                        try {
                            l.beforeWindowAdded((View) param.args[0], lp, title);
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "beforeWindowAdded: " + t);
                        }
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable()) return;
                    WindowManager.LayoutParams lp = params(param.args);
                    if (lp == null) return;
                    View root = (View) param.args[0];
                    Display d = (param.args.length > 2 && param.args[2] instanceof Display)
                            ? (Display) param.args[2] : root.getDisplay();
                    String title = titleOf(lp);
                    for (Listener l : sListeners) {
                        try {
                            l.onWindowAdded(root, lp, title, d);
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "onWindowAdded: " + t);
                        }
                    }
                }
            });
            XposedBridge.hookAllMethods(wmg, "removeView", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof View)) return;
                    for (Listener l : sListeners) {
                        try {
                            l.onWindowRemoved((View) param.args[0]);
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "onWindowRemoved: " + t);
                        }
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "window hooks failed: " + t);
        }
    }

    private static WindowManager.LayoutParams params(Object[] args) {
        if (args == null || args.length < 2 || !(args[0] instanceof View)
                || !(args[1] instanceof WindowManager.LayoutParams)) return null;
        return (WindowManager.LayoutParams) args[1];
    }

    private static String titleOf(WindowManager.LayoutParams lp) {
        CharSequence t = lp.getTitle();
        return t != null ? t.toString() : "";
    }

    private static void dispatch(String m, Activity a) {
        if ("onResume".equals(m)) CoverTaskState.setHomeResumed(true);
        // onStop included: some SystemUI builds' SubHomeActivity overrides onResume but not onPause,
        // so hookAllMethods silently binds zero pause hooks and the resumed flag would latch forever.
        else if ("onPause".equals(m) || "onStop".equals(m) || "onDestroy".equals(m)) CoverTaskState.setHomeResumed(false);
        for (Listener l : sListeners) {
            try {
                switch (m) {
                    case "onCreate": l.onCreate(a); break;
                    case "onResume": l.onResume(a); break;
                    case "onPause": l.onPause(a); break;
                    case "onStop": l.onStop(a); break;
                    case "onDestroy": l.onDestroy(a); break;
                    case "onNewIntent": l.onNewIntent(a); break;
                    default: l.onConfigurationChanged(a); break;
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + m + ": " + t);
            }
        }
    }
}
