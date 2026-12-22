package com.yungbae.coversplit;

import android.content.Context;
import android.view.Display;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.os.Handler;
import android.os.Looper;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Tells the home-screen fixer when a page swipe is in progress, so layout scans wait for it to end.
 */
public final class CoverLauncherEngine {
    private static final String TAG = "CoverSplit:Engine: ";

    private static final Handler sMain = new Handler(Looper.getMainLooper());
    private static final Set<Class<?>> sHookedTouchClasses =
            Collections.synchronizedSet(new HashSet<Class<?>>());

    private static volatile boolean sScrollingPages = false;
    private static volatile float sDensity = 2.0f;
    private static float sTouchDownX = 0f;
    private static float sTouchDownY = 0f;

    private static final Runnable sClearScrollingRunnable = new Runnable() {
        @Override
        public void run() {
            sScrollingPages = false;
        }
    };

    private CoverLauncherEngine() {
    }

    public static boolean isScrollingPages() {
        return sScrollingPages;
    }

    public static void notifyHomeGestureTriggered() {
        // Keep Cover Home transition strictly native & glitch-free (visual feedback is rendered
        // smoothly at 60fps by CoverHomeNavigator's OLED monochrome GestureHandleView).
        sScrollingPages = false;
        sMain.removeCallbacks(sClearScrollingRunnable);
    }

    public static void installHooks(final ClassLoader cl) {
        CoverHomeEvents.add(new CoverHomeEvents.Listener() {
            @Override
            void onWindowAdded(View root, WindowManager.LayoutParams lp, String title, Display d) {
                if (title.contains("SubLauncherWindow")) {
                    updateDensity(root.getContext());
                    hookSubLauncherTouchClass(root.getClass());
                } else if (title.contains("SecondaryHomeHandle1")) {
                    root.setAlpha(0f); // the stock home bar is replaced by gestures
                }
            }
        });
    }

    

    private static void updateDensity(Context ctx) {
        if (ctx == null) return;
        try {
            if (ctx.getResources() != null && ctx.getResources().getDisplayMetrics() != null) {
                float d = ctx.getResources().getDisplayMetrics().density;
                if (d > 0f) sDensity = d;
            }
        } catch (Throwable ignored) {
        }
    }

    private static void hookSubLauncherTouchClass(Class<?> cls) {
        if (cls == null || !sHookedTouchClasses.add(cls)) return;
        try {
            XposedBridge.hookAllMethods(cls, "dispatchTouchEvent", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args == null || param.args.length < 1) return;
                        if (!(param.args[0] instanceof MotionEvent)) return;
                        MotionEvent ev = (MotionEvent) param.args[0];
                        int action = ev.getActionMasked();
                        if (action == MotionEvent.ACTION_DOWN) {
                            sTouchDownX = ev.getX();
                            sTouchDownY = ev.getY();
                            sMain.removeCallbacks(sClearScrollingRunnable);
                        } else if (action == MotionEvent.ACTION_MOVE) {
                            float dx = Math.abs(ev.getX() - sTouchDownX);
                            float dy = Math.abs(ev.getY() - sTouchDownY);
                            if (dx > 8f * sDensity && dx > dy * 0.9f) {
                                sScrollingPages = true;
                            }
                        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                            if (sScrollingPages) {
                                sMain.removeCallbacks(sClearScrollingRunnable);
                                sMain.postDelayed(sClearScrollingRunnable, 380L);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }
}
