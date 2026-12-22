package com.yungbae.coversplit;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.view.Display;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class CoverSplitHook implements IXposedHookLoadPackage {
    private static final String TAG = "CoverSplit: ";
    private static final int COVER_DISPLAY_ID = 1;
    private static final String KEY_LAUNCH_DISPLAY_ID = "android.activity.launchDisplayId";

    // MultiWindowManager MULTI_SPLIT_* flag constants
    private static final int MULTI_SPLIT_SUPPORT = 0x1;
    private static final int MULTI_SPLIT_NOT_SUPPORT = 0x2;
    private static final int MULTI_SPLIT_NOT_SUPPORT_BY_HOME = 0x4;
    private static final int MULTI_SPLIT_NONE_SPLIT = 0x8;
    private static final int MULTI_SPLIT_TWO_SPLIT = 0x10;
    private static final int MULTI_SPLIT_THREE_SPLIT = 0x20;
    private static final int MULTI_SPLIT_TOP_SIDE = 0x80;
    private static final int MULTI_SPLIT_RIGHT_SIDE = 0x100;
    private static final int MULTI_SPLIT_FEASIBLE = 0x800;

    // Cover screen divider tuning constants
    private static final float COVER_MIN_SPLIT_RATIO = 0.25f;
    private static final float COVER_CENTER_MAGNET_DP = 12f;
    private static final float COVER_CENTER_HAPTIC_DP = 6f;
    private static final float COVER_DISMISS_THRESHOLD_DP = 52f;
    private static final float COVER_TOUCH_THICKNESS_DP = 48f;
    private static final float COVER_TOUCH_MIN_LENGTH_DP = 280f;
    private static final float COVER_TOUCH_LENGTH_FRACTION = 0.60f;
    private static final float COVER_TOUCH_SLOP_DP = 4.5f;
    private static final float COVER_MOVE_THRESHOLD_DP = 5f;
    private static final Interpolator COVER_SNAP_INTERPOLATOR = new PathInterpolator(0.2f, 0f, 0f, 1f);

    private static final class CoverDragState {
        int dragStartDividerPos;
        int lastRenderedPos;
        boolean hasRenderedPos;
        boolean interruptedSnap;
        boolean inCenterZone;
        boolean inDismissZone;
        boolean gestureCancelled;
        ValueAnimator snapAnimator;
    }

    private static final Set<Object> sCoverSnapAlgorithms =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Map<Object, CoverDragState> sCoverDragStates =
            Collections.synchronizedMap(new WeakHashMap<>());

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.packageName == null) return;
        String pkg = lpparam.packageName;
        if ("com.android.systemui".equals(pkg)) {
            // SystemUI's helper processes (edge lighting, widget provider) show none of our UI.
            // Loading every hook there only cost memory and start-up time.
            if (!pkg.equals(lpparam.processName)) return;
            hookSystemUI(lpparam.classLoader);
            CoverDexEnabler.handlePackage(pkg, lpparam.classLoader);
        } else if ("android".equals(pkg) && "android".equals(lpparam.processName)) {
            hookSystemServer(lpparam.classLoader);
            CoverDexEnabler.handlePackage(pkg, lpparam.classLoader);
        } else if ("com.sec.android.app.launcher".equals(pkg)) {
            CoverLauncherHook.installHooks(lpparam.classLoader);
        } else if ("com.android.settings".equals(pkg)
                || "com.samsung.android.smartmirroring".equals(pkg)) {
            CoverDexEnabler.handlePackage(pkg, lpparam.classLoader);
        } else if ("com.sec.android.app.camera".equals(pkg)) {
            CoverCameraMirror.installHooks(lpparam.classLoader);
        }
    }

    private void hookSystemUI(ClassLoader cl) {
        if (XposedHelpers.findClassIfExists("com.android.wm.shell.splitscreen.StageCoordinator", cl) == null) {
            return;
        }
        XposedBridge.log(TAG + "Loaded into com.android.systemui (flippery v12.0)");

        // 1. Retarget StageCoordinator from Display 0 to Display 1 & fix launchDisplayId=0
        try {
            Class<?> stageCoordClass = XposedHelpers.findClass(
                    "com.android.wm.shell.splitscreen.StageCoordinator", cl);

            XposedBridge.hookAllConstructors(stageCoordClass, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args != null
                                && param.args.length >= 2
                                && param.args[0] instanceof Context
                                && param.args[1] instanceof Integer
                                && ((Integer) param.args[1]) == 0) {

                            Context baseCtx = (Context) param.args[0];
                            DisplayManager dm = (DisplayManager) baseCtx.getSystemService(Context.DISPLAY_SERVICE);
                            Display coverDisplay = dm != null ? dm.getDisplay(COVER_DISPLAY_ID) : null;
                            if (coverDisplay != null) {
                                param.args[1] = Integer.valueOf(COVER_DISPLAY_ID);
                                try {
                                    Context displayCtx = baseCtx.createDisplayContext(coverDisplay);
                                    if (displayCtx != null) {
                                        param.args[0] = displayCtx;
                                    }
                                } catch (Throwable t) {
                                    XposedBridge.log(TAG + "createDisplayContext failed: " + t);
                                }
                                XposedBridge.log(TAG + "Retargeted StageCoordinator.<init> to displayId=" + COVER_DISPLAY_ID);
                                CoverHomeNavigator.ensureStarted(baseCtx, cl);
                                CoverNotificationShade.ensureStarted(baseCtx);
                                CoverWatchClock.ensureStarted(baseCtx);
                                CoverTouchLock.ensureSystemUiStarted(baseCtx);
                                CoverImeHideButton.ensureStarted(baseCtx, cl);
                                CoverSpotlight.ensureStarted(baseCtx);
                                CoverControlCenter.syncSubscreenTilesFromMain(baseCtx, false);
                            } else {
                                XposedBridge.log(TAG + "Display 1 not found in DisplayManager");
                            }
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "StageCoordinator.<init> before error: " + t);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        XposedHelpers.setBooleanField(param.thisObject, "mIsFlipFolded", false);
                    } catch (Throwable ignored) {
                    }
                }
            });

            // CRITICAL FIX: StageCoordinator.addActivityOptions hardcodes options.setLaunchDisplayId(0),
            // conflicting with launchRootTask on Display 1. Overwrite to COVER_DISPLAY_ID.
            XposedBridge.hookAllMethods(stageCoordClass, "addActivityOptions", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args != null && param.args.length >= 1 && param.args[0] instanceof Bundle) {
                            Bundle bundle = (Bundle) param.args[0];
                            bundle.putInt(KEY_LAUNCH_DISPLAY_ID, COVER_DISPLAY_ID);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "addActivityOptions error: " + t);
                    }
                }
            });

            // Prevent flip-folded state from disabling split screen
            XposedHelpers.findAndHookMethod(
                    stageCoordClass,
                    "onFoldedStateChanged",
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.args[0] = Boolean.FALSE;
                        }
                    });

            // Treat Display 1 as a full split-capable display in StageCoordinator
            XposedHelpers.findAndHookMethod(
                    stageCoordClass,
                    "isInSubDisplay",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(Boolean.FALSE);
                        }
                    });

            XposedBridge.log(TAG + "Hooked StageCoordinator");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking StageCoordinator: " + t);
        }

        // 2. Patch SplitMultiDisplayHelper (hardcoded map.get(0) -> map.get(1) fallback 0)
        try {
            Class<?> helperClass = XposedHelpers.findClass(
                    "com.android.wm.shell.splitscreen.SplitMultiDisplayHelper", cl);

            XposedHelpers.findAndHookMethod(
                    helperClass,
                    "getDisplayRootTaskInfo",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Map<?, ?> map = (Map<?, ?>) XposedHelpers.getObjectField(
                                        param.thisObject, "displayTaskMap");
                                if (map != null) {
                                    Object h = map.get(Integer.valueOf(COVER_DISPLAY_ID));
                                    if (h == null) {
                                        h = map.get(Integer.valueOf(0));
                                    }
                                    Object info = h != null ? XposedHelpers.getObjectField(h, "rootTaskInfo") : null;
                                    param.setResult(info);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "getDisplayRootTaskInfo error: " + t);
                            }
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    helperClass,
                    "getDisplayRootTaskLeash",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Map<?, ?> map = (Map<?, ?>) XposedHelpers.getObjectField(
                                        param.thisObject, "displayTaskMap");
                                if (map != null) {
                                    Object h = map.get(Integer.valueOf(COVER_DISPLAY_ID));
                                    if (h == null) {
                                        h = map.get(Integer.valueOf(0));
                                    }
                                    Object leash = h != null ? XposedHelpers.getObjectField(h, "rootTaskLeash") : null;
                                    param.setResult(leash);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "getDisplayRootTaskLeash error: " + t);
                            }
                        }
                    });

            XposedBridge.log(TAG + "Hooked SplitMultiDisplayHelper");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SplitMultiDisplayHelper: " + t);
        }

        // 3. Patch SplitScreenController: isFlipFolded() = false & prefer Display 1 task for toggle split
        try {
            Class<?> sscClass = XposedHelpers.findClass(
                    "com.android.wm.shell.splitscreen.SplitScreenController", cl);

            XposedHelpers.findAndHookMethod(
                    sscClass,
                    "isFlipFolded",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(Boolean.FALSE);
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    sscClass,
                    "getToggleSplitScreenTarget",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Class<?> atmClass = XposedHelpers.findClass("android.app.ActivityTaskManager", cl);
                                Object atm = XposedHelpers.callStaticMethod(atmClass, "getInstance");
                                List<?> tasks = (List<?>) XposedHelpers.callMethod(atm, "getTasks", 99);
                                if (tasks != null) {
                                    Object fallback = null;
                                    for (Object task : tasks) {
                                        if (task == null) continue;
                                        int displayId = XposedHelpers.getIntField(task, "displayId");
                                        if (displayId != COVER_DISPLAY_ID) continue;
                                        int winMode = (Integer) XposedHelpers.callMethod(task, "getWindowingMode");
                                        int actType = (Integer) XposedHelpers.callMethod(task, "getActivityType");
                                        if (winMode == 1 && actType == 1) {
                                            boolean origMw = true;
                                            try {
                                                origMw = XposedHelpers.getBooleanField(task, "originallySupportedMultiWindow");
                                            } catch (Throwable ignored) {
                                            }
                                            if (origMw) {
                                                param.setResult(task);
                                                return;
                                            }
                                            if (fallback == null) {
                                                fallback = task;
                                            }
                                        }
                                    }
                                    if (fallback != null) {
                                        param.setResult(fallback);
                                    }
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "getToggleSplitScreenTarget error: " + t);
                            }
                        }
                    });

            XposedBridge.log(TAG + "Hooked SplitScreenController");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SplitScreenController: " + t);
        }

        // 4. Patch SplitLayout.isSplitScreenFeasible(boolean) -> true so compact cover dimensions never reject split
        try {
            Class<?> splitLayoutClass = XposedHelpers.findClass(
                    "com.android.wm.shell.common.split.SplitLayout", cl);

            XposedHelpers.findAndHookMethod(
                    splitLayoutClass,
                    "isSplitScreenFeasible",
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(Boolean.TRUE);
                        }
                    });

            XposedBridge.log(TAG + "Hooked SplitLayout.isSplitScreenFeasible");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SplitLayout: " + t);
        }

        // 5. Patch SplitDragPolicy.isInSubDisplay() -> false so drag-and-drop split targets work on Display 1
        try {
            Class<?> dragPolicyClass = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.draganddrop.SplitDragPolicy", cl);
            if (dragPolicyClass != null) {
                XposedHelpers.findAndHookMethod(
                        dragPolicyClass,
                        "isInSubDisplay",
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                param.setResult(Boolean.FALSE);
                            }
                        });
                XposedBridge.log(TAG + "Hooked SplitDragPolicy.isInSubDisplay");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SplitDragPolicy: " + t);
        }

        // 6. Fix DividerSnapAlgorithm inverted snap targets on nearly-square Cover Display (Display 1)
        //    and enable smooth free resizing with a gentle center 50/50 magnetic detent.
        hookCoverDividerSnapAlgorithm(cl);

        // 7. Enhance Cover Display divider ergonomics: larger touch grab region, lower drag deadzone,
        //    and prevent accidental DividerPanel popup while dragging.
        hookCoverDividerErgonomics(cl);

        // 8. Capture Recents & LauncherProxyService instances for Cover Home Navigator
        //    (uses One UI's native overview/recents toggle so tasks always stay fresh & updated)
        try {
            Class<?> recentsClass = XposedHelpers.findClassIfExists("com.android.systemui.recents.Recents", cl);
            if (recentsClass != null) {
                XposedBridge.hookAllConstructors(recentsClass, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        CoverHomeNavigator.setRecentsInstance(param.thisObject);
                    }
                });
                XposedBridge.log(TAG + "Hooked Recents for CoverHomeNavigator");
            }
            Class<?> proxySvcClass = XposedHelpers.findClassIfExists("com.android.systemui.LauncherProxyService", cl);
            if (proxySvcClass != null) {
                XposedBridge.hookAllConstructors(proxySvcClass, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        CoverHomeNavigator.setLauncherProxyService(param.thisObject);
                    }
                });
                XposedBridge.log(TAG + "Hooked LauncherProxyService for CoverHomeNavigator");
            }
            // Retarget native One UI Recents transitions from Display 0 -> Display 1
            // whenever Cover Display (1) is ON and Inner Display (0) is OFF.
            Class<?> rthClass = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.recents.RecentsTransitionHandler", cl);
            if (rthClass != null) {
                CoverGestureEngine.installHooks(cl);
                XposedBridge.hookAllConstructors(rthClass, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        CoverGestureEngine.setRecentsTransitionHandler(param.thisObject);
                    }
                });
                XposedBridge.hookAllMethods(rthClass, "startRecentsTransition", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (!CoverHomeNavigator.isCoverOnlyActive()) return;
                            if (param.args == null || param.args.length < 3) return;
                            Bundle opts = (param.args[2] instanceof Bundle)
                                    ? (Bundle) param.args[2]
                                    : new Bundle();
                            int curDisplay = opts.getInt(KEY_LAUNCH_DISPLAY_ID, 0);
                            if (curDisplay <= 0) {
                                opts.putInt(KEY_LAUNCH_DISPLAY_ID, COVER_DISPLAY_ID);
                                param.args[2] = opts;
                                XposedBridge.log(TAG + "Retargeted native RecentsTransitionHandler -> Display 1");
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "startRecentsTransition retarget error: " + t);
                        }
                    }
                });
                XposedBridge.log(TAG + "Hooked RecentsTransitionHandler.startRecentsTransition -> Display 1");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking Recents/LauncherProxyService: " + t);
        }

        // 9. Unlock all native inner-screen QS tiles on Cover Screen Control Center
        //    and wire Home Navigator visibility to Quick Panel expansion.
        CoverHomeEvents.install(cl);
        CoverControlCenter.installHooks(cl);

        // 10. Treat Cover Display (Display 1) as primary Display 0 for SystemUI activity starts
        //     and notifications when the inner screen (Display 0) is OFF.
        CoverPrimaryDisplay.installSystemUiHooks(cl);

        // 11. Scale Cover default home widget/clock container (sub_launcher_clock_view_container)
        //     and AOD views to fit custom Display 1 wm size / wm density cleanly.
        CoverHomeClockFix.installHooks(cl);

        // 12. Split top-edge swipe down (LEFT = One UI Notification Shade, RIGHT = Control Center)
        //     and replace Cover Home swipe-left notification widget with One UI Notification Panel.
        CoverNotificationShade.installHooks(cl);

        // 13. Apple Watch (watchOS) style compact top-right floating clock on Display 1
        //     (always visible in apps; automatically hidden on main Home screen & status bar/shades).
        CoverWatchClock.installHooks(cl);

        // 13b. Volume-combo Touch Lock SystemUI sync & lock icon indicator.
        CoverTouchLock.installSystemUiHooks(cl);

        // 13c. Bottom-left Hide Keyboard button on Display 1 (home slider zone while IME is visible).
        CoverImeHideButton.installHooks(cl);

        // 13d. Pure Black & White OLED Lockscreen Passcode (Inner Display 0 + Cover Display 1 via AOD plugin).
        CoverOledBouncer.installSystemUiHooks(cl);

        // 14. Spotlight quick app search gesture (swipe down from Cover Home main widget screen).
        CoverSpotlight.installHooks(cl);

        // 15. 60fps Performance, OLED Pure Black Canvas, Page-Swipe GPU Layer Booster,
        //     and VSync-locked Wake/Unlock/Home-Return Animation Engine.
        CoverLauncherEngine.installHooks(cl);

        // 15b. Bottom home-bar anchored Display 1 Home <-> App flyover transitions
        //      (replaces Samsung's right-edge horizontal slide on Cover Screen).
        CoverHomeTransitions.installHooks(cl);

        // 16. Native 60fps OLED Monochrome App Folder Cover Widget (A-Z / Recent / Favourites + Customizer).
        CoverAppFolderWidget.installHooks(cl);
    }

    private static boolean isCoverDisplayContext(Context ctx) {
        if (ctx == null) return false;
        try {
            Object d = XposedHelpers.callMethod(ctx, "getDisplay");
            if (d instanceof Display) {
                return ((Display) d).getDisplayId() == COVER_DISPLAY_ID;
            }
        } catch (Throwable ignored) {
        }
        try {
            Object id = XposedHelpers.callMethod(ctx, "getDisplayId");
            return id instanceof Integer && ((Integer) id) == COVER_DISPLAY_ID;
        } catch (Throwable ignored) {
            return false;
        }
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

    private static boolean computeCoverTouchRegion(Rect dividerBounds, float density, Rect outRect) {
        if (dividerBounds == null || outRect == null) return false;
        int w = dividerBounds.width();
        int h = dividerBounds.height();
        if (w <= 0 || h <= 0) return false;

        boolean verticalBar = h > w;
        int crossDim = verticalBar ? w : h;
        int longDim = verticalBar ? h : w;

        int thickness = Math.min(crossDim,
                Math.max(Math.round(COVER_TOUCH_THICKNESS_DP * density), (int) (crossDim * 0.88f)));
        int length = Math.min(longDim,
                Math.max(Math.round(COVER_TOUCH_MIN_LENGTH_DP * density), (int) (longDim * COVER_TOUCH_LENGTH_FRACTION)));

        int rw = verticalBar ? thickness : length;
        int rh = verticalBar ? length : thickness;
        int left = (w - rw) / 2;
        int top = (h - rh) / 2;
        outRect.set(left, top, left + rw, top + rh);
        return true;
    }

    private void hookCoverDividerSnapAlgorithm(final ClassLoader cl) {
        try {
            final Class<?> snapAlgClass = XposedHelpers.findClass(
                    "com.android.wm.shell.common.split.DividerSnapAlgorithm", cl);
            final Class<?> snapTargetClass = XposedHelpers.findClass(
                    "com.android.wm.shell.common.split.DividerSnapAlgorithm$SnapTarget", cl);

            XposedBridge.hookAllConstructors(snapAlgClass, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        // Only handle the 14-arg primary constructor (10-arg delegates to it)
                        if (param.args == null || param.args.length != 14) return;
                        if (!(param.args[8] instanceof Integer)) return;
                        int displayId = (Integer) param.args[8];
                        if (displayId != COVER_DISPLAY_ID) return;

                        boolean isMinimized = (param.args[9] instanceof Boolean) && (Boolean) param.args[9];
                        if (isMinimized) return;

                        Object alg = param.thisObject;
                        int displayWidth = XposedHelpers.getIntField(alg, "mDisplayWidth");
                        int displayHeight = XposedHelpers.getIntField(alg, "mDisplayHeight");
                        int dividerSize = XposedHelpers.getIntField(alg, "mDividerSize");
                        boolean isLeftRight = XposedHelpers.getBooleanField(alg, "mIsLeftRightSplit");
                        Rect insets = (Rect) XposedHelpers.getObjectField(alg, "mInsets");

                        int startInset = insets != null ? (isLeftRight ? insets.left : insets.top) : 0;
                        int endInset = insets != null ? (isLeftRight ? insets.right : insets.bottom) : 0;
                        int displaySize = isLeftRight ? displayWidth : displayHeight;
                        int usable = displaySize - startInset - endInset - dividerSize;
                        if (usable <= 0) return;

                        int minPane = Math.round(usable * COVER_MIN_SPLIT_RATIO);
                        int firstPos = startInset + minPane;
                        int midPos = startInset + (usable / 2);
                        int lastPos = displaySize - endInset - dividerSize - minPane;

                        if (firstPos >= midPos || midPos >= lastPos) return;

                        Object firstTarget = XposedHelpers.getObjectField(alg, "mFirstSplitTarget");
                        Object midTarget = XposedHelpers.getObjectField(alg, "mMiddleTarget");
                        Object lastTarget = XposedHelpers.getObjectField(alg, "mLastSplitTarget");
                        if (firstTarget == null || midTarget == null || lastTarget == null) return;

                        if (firstTarget != midTarget && lastTarget != midTarget) {
                            XposedHelpers.setIntField(firstTarget, "position", firstPos);
                            XposedHelpers.setIntField(midTarget, "position", midPos);
                            XposedHelpers.setIntField(lastTarget, "position", lastPos);
                        } else {
                            @SuppressWarnings("unchecked")
                            List<Object> targets = (List<Object>) XposedHelpers.getObjectField(alg, "mTargets");
                            if (targets != null) {
                                int midIdx = targets.indexOf(midTarget);
                                if (midIdx >= 0) {
                                    XposedHelpers.setIntField(midTarget, "position", midPos);
                                    Object newFirst = XposedHelpers.newInstance(snapTargetClass, firstPos, 0);
                                    Object newLast = XposedHelpers.newInstance(snapTargetClass, lastPos, 2);
                                    targets.add(midIdx + 1, newLast);
                                    targets.add(midIdx, newFirst);
                                    XposedHelpers.setObjectField(alg, "mFirstSplitTarget", newFirst);
                                    XposedHelpers.setObjectField(alg, "mLastSplitTarget", newLast);
                                }
                            }
                        }

                        XposedHelpers.setBooleanField(alg, "mFreeSnapMode", true);
                        sCoverSnapAlgorithms.add(alg);
                        XposedBridge.log(TAG + "Fixed Cover DividerSnapAlgorithm: ["
                                + firstPos + ", " + midPos + ", " + lastPos + "] (span=" + displaySize
                                + ", lr=" + isLeftRight + ")");
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "DividerSnapAlgorithm.<init> error: " + t);
                    }
                }
            });

            // Add a gentle magnetic detent around 50/50 center so users can easily re-center
            // while keeping full smooth free-position resizing across [25%..75%].
            XposedHelpers.findAndHookMethod(
                    snapAlgClass,
                    "snap",
                    int.class,
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object alg = param.thisObject;
                                if (!sCoverSnapAlgorithms.contains(alg)) return;

                                int pos = (Integer) param.args[0];
                                Object firstTarget = XposedHelpers.getObjectField(alg, "mFirstSplitTarget");
                                Object midTarget = XposedHelpers.getObjectField(alg, "mMiddleTarget");
                                Object lastTarget = XposedHelpers.getObjectField(alg, "mLastSplitTarget");
                                if (firstTarget == null || midTarget == null || lastTarget == null) return;

                                int firstPos = XposedHelpers.getIntField(firstTarget, "position");
                                int midPos = XposedHelpers.getIntField(midTarget, "position");
                                int lastPos = XposedHelpers.getIntField(lastTarget, "position");
                                int densityDpi = XposedHelpers.getIntField(alg, "mDensityDpi");
                                float density = densityDpi > 0 ? (densityDpi / 160f) : 2.0f;
                                int magnetPx = Math.round(COVER_CENTER_MAGNET_DP * density);

                                if (pos > firstPos && pos < lastPos && Math.abs(pos - midPos) <= magnetPx) {
                                    param.setResult(midTarget);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "DividerSnapAlgorithm.snap error: " + t);
                            }
                        }
                    });

            XposedBridge.log(TAG + "Hooked DividerSnapAlgorithm");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking DividerSnapAlgorithm: " + t);
        }
    }

    private void hookCoverDividerErgonomics(final ClassLoader cl) {
        // 7a. Expand touchable region in SplitWindowManager.init & setTouchRegion
        try {
            Class<?> swmClass = XposedHelpers.findClass(
                    "com.android.wm.shell.common.split.SplitWindowManager", cl);

            XposedBridge.hookAllMethods(swmClass, "init", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (XposedHelpers.getBooleanField(param.thisObject, "mIsCellDivider")) return;
                        Context ctx = (Context) XposedHelpers.getObjectField(param.thisObject, "mContext");
                        if (!isCoverDisplayContext(ctx)) return;

                        Object dividerView = XposedHelpers.getObjectField(param.thisObject, "mDividerView");
                        if (dividerView == null) return;
                        Rect dividerBounds = (Rect) XposedHelpers.getObjectField(dividerView, "mDividerBounds");
                        Rect expanded = new Rect();
                        if (computeCoverTouchRegion(dividerBounds, getDensity(ctx), expanded)) {
                            XposedHelpers.setIntField(dividerView, "mHandleRegionWidth", expanded.width());
                            XposedHelpers.setIntField(dividerView, "mHandleRegionHeight", expanded.height());
                            XposedHelpers.setBooleanField(dividerView, "mSetTouchRegion", true);
                            if (dividerView instanceof View) {
                                ((View) dividerView).requestLayout();
                            }
                            XposedBridge.log(TAG + "Expanded Cover divider handle region to "
                                    + expanded.width() + "x" + expanded.height()
                                    + " (bounds=" + dividerBounds + ")");
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "SplitWindowManager.init error: " + t);
                    }
                }
            });

            XposedHelpers.findAndHookMethod(
                    swmClass,
                    "setTouchRegion",
                    Rect.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (XposedHelpers.getBooleanField(param.thisObject, "mIsCellDivider")) return;
                                Context ctx = (Context) XposedHelpers.getObjectField(param.thisObject, "mContext");
                                if (!isCoverDisplayContext(ctx)) return;

                                Rect req = (Rect) param.args[0];
                                if (req == null || req.isEmpty()) return;

                                Object dividerView = XposedHelpers.getObjectField(param.thisObject, "mDividerView");
                                if (dividerView == null) return;
                                Rect dividerBounds = (Rect) XposedHelpers.getObjectField(dividerView, "mDividerBounds");
                                Rect expanded = new Rect();
                                if (computeCoverTouchRegion(dividerBounds, getDensity(ctx), expanded)) {
                                    XposedHelpers.setIntField(dividerView, "mHandleRegionWidth", expanded.width());
                                    XposedHelpers.setIntField(dividerView, "mHandleRegionHeight", expanded.height());
                                    param.args[0] = expanded;
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "SplitWindowManager.setTouchRegion error: " + t);
                            }
                        }
                    });

            XposedBridge.log(TAG + "Hooked SplitWindowManager touch region");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SplitWindowManager: " + t);
        }

        // 7b. Reduce DividerView drag touch slop & prevent accidental DividerPanel popup during drag
        try {
            Class<?> dividerViewClass = XposedHelpers.findClass(
                    "com.android.wm.shell.common.split.DividerView", cl);

            XposedBridge.hookAllConstructors(dividerViewClass, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!(param.thisObject instanceof View)) return;
                        Context ctx = ((View) param.thisObject).getContext();
                        if (!isCoverDisplayContext(ctx)) return;

                        int slop = Math.max(8, Math.round(COVER_TOUCH_SLOP_DP * getDensity(ctx)));
                        XposedHelpers.setIntField(param.thisObject, "mTouchSlop", slop);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "DividerView.<init> error: " + t);
                    }
                }
            });

            XposedHelpers.findAndHookMethod(
                    dividerViewClass,
                    "openDividerPanelIfNeeded",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!(param.thisObject instanceof View)) return;
                                Context ctx = ((View) param.thisObject).getContext();
                                if (!isCoverDisplayContext(ctx)) return;

                                boolean moving = XposedHelpers.getBooleanField(param.thisObject, "mMoving");
                                if (moving) {
                                    param.setResult(null);
                                    return;
                                }
                                Object ctrl = XposedHelpers.getObjectField(param.thisObject, "mDividerResizeController");
                                if (ctrl != null && (XposedHelpers.getBooleanField(ctrl, "mResizingRequested")
                                        || XposedHelpers.getBooleanField(ctrl, "mIsResizing"))) {
                                    param.setResult(null);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "openDividerPanelIfNeeded error: " + t);
                            }
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    dividerViewClass,
                    "onTouch",
                    View.class,
                    MotionEvent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!(param.thisObject instanceof View)) return;
                                if (!(param.args[1] instanceof MotionEvent)) return;
                                View dividerView = (View) param.thisObject;
                                Context ctx = dividerView.getContext();
                                if (!isCoverDisplayContext(ctx)) return;

                                if (handleCoverLiveDividerTouch(dividerView, (MotionEvent) param.args[1], ctx)) {
                                    param.setResult(Boolean.TRUE);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "DividerView.onTouch live drag error: " + t);
                            }
                        }
                    });

            XposedBridge.log(TAG + "Hooked DividerView (live real-time drag)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking DividerView: " + t);
        }

        // 7c. Lower DividerResizeController.mDefaultHandleMoveThreshold right as resize begins
        //     so dragging responds immediately without a 32px deadzone.
        try {
            Class<?> resizeLayoutClass = XposedHelpers.findClass(
                    "com.android.wm.shell.common.split.DividerResizeLayout", cl);

            XposedBridge.hookAllMethods(resizeLayoutClass, "init", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof View)) return;
                        View dividerView = (View) param.args[0];
                        Context ctx = dividerView.getContext();
                        if (!isCoverDisplayContext(ctx)) return;

                        Object ctrl = XposedHelpers.getObjectField(dividerView, "mDividerResizeController");
                        if (ctrl != null) {
                            int threshold = Math.max(6, Math.round(COVER_MOVE_THRESHOLD_DP * getDensity(ctx)));
                            XposedHelpers.setIntField(ctrl, "mDefaultHandleMoveThreshold", threshold);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "DividerResizeLayout.init error: " + t);
                    }
                }
            });

            XposedBridge.log(TAG + "Hooked DividerResizeLayout.init");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking DividerResizeLayout: " + t);
        }
    }

    private static CoverDragState getCoverDragState(Object dividerView) {
        synchronized (sCoverDragStates) {
            CoverDragState st = sCoverDragStates.get(dividerView);
            if (st == null) {
                st = new CoverDragState();
                sCoverDragStates.put(dividerView, st);
            }
            return st;
        }
    }

    private static void performCoverHaptic(View view, int semIndex, int fallbackConstant) {
        try {
            Object idx = XposedHelpers.callStaticMethod(
                    HapticFeedbackConstants.class, "semGetVibrationIndex", semIndex);
            if (idx instanceof Integer) {
                view.performHapticFeedback((Integer) idx);
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            view.performHapticFeedback(fallbackConstant);
        } catch (Throwable ignored) {
        }
    }

    private static void cancelGestureDetector(GestureDetector detector, MotionEvent sourceEvent) {
        if (detector == null || sourceEvent == null) return;
        MotionEvent cancelEvent = null;
        try {
            cancelEvent = MotionEvent.obtain(sourceEvent);
            cancelEvent.setAction(MotionEvent.ACTION_CANCEL);
            detector.onTouchEvent(cancelEvent);
        } catch (Throwable ignored) {
        } finally {
            if (cancelEvent != null) {
                cancelEvent.recycle();
            }
        }
    }

    private static void commitLiveDividerPosition(
            Object splitLayout,
            Object stageCoord,
            CoverDragState state,
            int targetPos,
            boolean isDismiss,
            boolean dismissEnd) {
        state.hasRenderedPos = false;
        if (isDismiss) {
            XposedHelpers.callMethod(stageCoord, "onSnappedToDismiss", 4, dismissEnd, false);
            return;
        }
        XposedHelpers.callMethod(splitLayout, "setDividePosition", targetPos, null, true);
        try {
            Object snapPosObj = XposedHelpers.callMethod(splitLayout, "calculateCurrentSnapPosition");
            Object splitState = XposedHelpers.getObjectField(splitLayout, "mSplitState");
            if (snapPosObj instanceof Integer && splitState != null) {
                XposedHelpers.callMethod(splitState, "set", (Integer) snapPosObj);
            }
        } catch (Throwable ignored) {
        }
        try {
            XposedHelpers.callMethod(stageCoord, "onLayoutSizeChanging", splitLayout, 0, 0, false);
        } catch (Throwable ignored) {
        }
    }

    private static boolean handleCoverLiveDividerTouch(
            final View dividerView, MotionEvent event, Context ctx) {
        if (XposedHelpers.getBooleanField(dividerView, "mIsCellDivider")) return false;
        final Object splitLayout = XposedHelpers.getObjectField(dividerView, "mSplitLayout");
        if (splitLayout == null) return false;
        if (!XposedHelpers.getBooleanField(dividerView, "mInteractive")) return false;

        final Object stageCoord = XposedHelpers.getObjectField(splitLayout, "mStageCoordinator");
        if (stageCoord == null) return false;
        if (XposedHelpers.getBooleanField(stageCoord, "mIsFlexPanelMode")) return false;
        try {
            if ((Boolean) XposedHelpers.callMethod(stageCoord, "isMultiSplitActive")) return false;
        } catch (Throwable ignored) {
        }

        // If stock DividerResizeController is somehow already active, let stock finish cleanly.
        Object resizeCtrl = XposedHelpers.getObjectField(dividerView, "mDividerResizeController");
        if (resizeCtrl != null
                && (XposedHelpers.getBooleanField(resizeCtrl, "mResizingRequested")
                || XposedHelpers.getBooleanField(resizeCtrl, "mIsResizing"))) {
            return false;
        }

        Object snapAlg = XposedHelpers.getObjectField(splitLayout, "mDividerSnapAlgorithm");
        Rect rootBounds = (Rect) XposedHelpers.getObjectField(splitLayout, "mRootBounds");
        if (snapAlg == null || rootBounds == null) return false;

        Object firstTarget = XposedHelpers.getObjectField(snapAlg, "mFirstSplitTarget");
        Object midTarget = XposedHelpers.getObjectField(snapAlg, "mMiddleTarget");
        Object lastTarget = XposedHelpers.getObjectField(snapAlg, "mLastSplitTarget");
        if (firstTarget == null || midTarget == null || lastTarget == null) return false;

        final boolean isVerticalDivider = (Boolean) XposedHelpers.callMethod(dividerView, "isVerticalDivision");
        final int dividerSize = XposedHelpers.getIntField(splitLayout, "mDividerSize");
        final int displaySpan = isVerticalDivider ? rootBounds.width() : rootBounds.height();
        if (displaySpan <= 0) return false;

        final int firstPos = XposedHelpers.getIntField(firstTarget, "position");
        final int midPos = XposedHelpers.getIntField(midTarget, "position");
        final int lastPos = XposedHelpers.getIntField(lastTarget, "position");

        Object dismissStartTarget = XposedHelpers.getObjectField(snapAlg, "mDismissStartTarget");
        Object dismissEndTarget = XposedHelpers.getObjectField(snapAlg, "mDismissEndTarget");
        final int dismissStartPos = dismissStartTarget != null
                ? XposedHelpers.getIntField(dismissStartTarget, "position") : -dividerSize;
        final int dismissEndPos = dismissEndTarget != null
                ? XposedHelpers.getIntField(dismissEndTarget, "position") : displaySpan;
        final int minDragPos = Math.min(dismissStartPos, -dividerSize);
        final int maxDragPos = Math.max(dismissEndPos, displaySpan);

        final float density = getDensity(ctx);
        final int magnetPx = Math.round(COVER_CENTER_MAGNET_DP * density);
        final int centerHapticPx = Math.round(COVER_CENTER_HAPTIC_DP * density);
        final int dismissThreshold = Math.max(Math.round(COVER_DISMISS_THRESHOLD_DP * density), firstPos / 2);

        final CoverDragState state = getCoverDragState(dividerView);
        GestureDetector gestureDetector = (GestureDetector) XposedHelpers.getObjectField(dividerView, "mGestureDetector");
        int action = event.getActionMasked();
        boolean moving = XposedHelpers.getBooleanField(dividerView, "mMoving");

        // Feed GestureDetector using original window-local coordinates BEFORE switching event to raw coords.
        if (action == MotionEvent.ACTION_DOWN) {
            state.gestureCancelled = false;
            if (gestureDetector != null) {
                gestureDetector.onTouchEvent(event);
            }
        } else if (!moving && !state.gestureCancelled && gestureDetector != null) {
            gestureDetector.onTouchEvent(event);
        }

        // Convert event to display-global raw coordinates so moving the divider leash never feeds back into touch coordinates.
        float rawX = event.getRawX();
        float rawY = event.getRawY();
        event.setLocation(rawX, rawY);
        int touchPos = Math.round(isVerticalDivider ? rawX : rawY);

        if (action == MotionEvent.ACTION_DOWN) {
            state.interruptedSnap = (state.snapAnimator != null);
            if (state.snapAnimator != null) {
                state.snapAnimator.cancel();
                state.snapAnimator = null;
            }
            Object flingAnim = XposedHelpers.getObjectField(splitLayout, "mDividerFlingAnimator");
            if (flingAnim instanceof ValueAnimator) {
                ((ValueAnimator) flingAnim).cancel();
            }

            int startDivPos = state.hasRenderedPos
                    ? state.lastRenderedPos
                    : XposedHelpers.getIntField(splitLayout, "mDividerPosition");
            state.dragStartDividerPos = startDivPos;
            state.lastRenderedPos = startDivPos;
            state.hasRenderedPos = true;
            state.inCenterZone = Math.abs(startDivPos - midPos) <= centerHapticPx;
            state.inDismissZone = false;

            VelocityTracker oldVt = (VelocityTracker) XposedHelpers.getObjectField(dividerView, "mVelocityTracker");
            if (oldVt != null) {
                oldVt.recycle();
            }
            VelocityTracker vt = VelocityTracker.obtain();
            vt.addMovement(event);
            XposedHelpers.setObjectField(dividerView, "mVelocityTracker", vt);

            View handle = (View) XposedHelpers.getObjectField(dividerView, "mHandle");
            if (handle != null) {
                int touchElevation = XposedHelpers.getIntField(dividerView, "mTouchElevation");
                handle.animate()
                        .setInterpolator(new DecelerateInterpolator())
                        .setDuration(120L)
                        .translationZ((float) touchElevation)
                        .start();
            }

            XposedHelpers.setBooleanField(dividerView, "mTouching", true);
            XposedHelpers.setIntField(dividerView, "mStartPos", touchPos);
            XposedHelpers.setBooleanField(dividerView, "mMoving", false);
            performCoverHaptic(dividerView, 1, HapticFeedbackConstants.CLOCK_TICK);
            return true;
        }

        VelocityTracker vt = (VelocityTracker) XposedHelpers.getObjectField(dividerView, "mVelocityTracker");
        if (vt == null) {
            return true;
        }

        if (action == MotionEvent.ACTION_MOVE) {
            vt.addMovement(event);
            int startPos = XposedHelpers.getIntField(dividerView, "mStartPos");
            int delta = touchPos - startPos;

            if (!moving) {
                int touchSlop = XposedHelpers.getIntField(dividerView, "mTouchSlop");
                if (Math.abs(delta) > touchSlop) {
                    moving = true;
                    XposedHelpers.setBooleanField(dividerView, "mMoving", true);
                    state.gestureCancelled = true;
                    cancelGestureDetector(gestureDetector, event);
                    try {
                        XposedHelpers.callMethod(stageCoord, "closeHandleMenuIfNeeded");
                    } catch (Throwable ignored) {
                    }
                    try {
                        Object panel = XposedHelpers.getObjectField(dividerView, "mDividerPanel");
                        if (panel != null) {
                            XposedHelpers.callMethod(panel, "removeDividerPanel");
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }

            if (moving) {
                int livePos = Math.max(minDragPos, Math.min(maxDragPos, state.dragStartDividerPos + delta));

                boolean nowInCenter = Math.abs(livePos - midPos) <= centerHapticPx;
                if (nowInCenter && !state.inCenterZone) {
                    performCoverHaptic(dividerView, 1, HapticFeedbackConstants.CLOCK_TICK);
                }
                state.inCenterZone = nowInCenter;

                boolean nowInDismiss = (livePos <= dismissThreshold)
                        || (livePos >= displaySpan - dividerSize - dismissThreshold);
                if (nowInDismiss && !state.inDismissZone) {
                    performCoverHaptic(dividerView, 1, HapticFeedbackConstants.CLOCK_TICK);
                }
                state.inDismissZone = nowInDismiss;

                if (livePos != state.lastRenderedPos) {
                    state.lastRenderedPos = livePos;
                    XposedHelpers.callMethod(splitLayout, "updateDividerBounds", livePos, false, false);
                }
            }
            return true;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            vt.addMovement(event);
            vt.computeCurrentVelocity(1000);
            float velocity = isVerticalDivider ? vt.getXVelocity() : vt.getYVelocity();
            vt.recycle();
            XposedHelpers.setObjectField(dividerView, "mVelocityTracker", null);

            XposedHelpers.callMethod(dividerView, "releaseTouching");
            XposedHelpers.setBooleanField(dividerView, "mMoving", false);

            if (!moving) {
                boolean wasInterrupted = state.interruptedSnap;
                state.interruptedSnap = false;
                if (wasInterrupted) {
                    int safePos = Math.max(firstPos, Math.min(lastPos, state.lastRenderedPos));
                    if (Math.abs(safePos - midPos) <= magnetPx) safePos = midPos;
                    commitLiveDividerPosition(splitLayout, stageCoord, state, safePos, false, false);
                } else {
                    state.hasRenderedPos = false;
                }
                return true;
            }
            state.interruptedSnap = false;

            int startPos = XposedHelpers.getIntField(dividerView, "mStartPos");
            int currentPos = Math.max(minDragPos, Math.min(maxDragPos, state.dragStartDividerPos + (touchPos - startPos)));
            if (currentPos != state.lastRenderedPos) {
                state.lastRenderedPos = currentPos;
                XposedHelpers.callMethod(splitLayout, "updateDividerBounds", currentPos, false, false);
            }

            float minDismissVel = 600f * density;
            final int targetPos;
            final boolean isDismiss;
            final boolean dismissEnd;

            if (action == MotionEvent.ACTION_CANCEL) {
                targetPos = state.dragStartDividerPos;
                isDismiss = false;
                dismissEnd = false;
            } else if (currentPos <= dismissThreshold || (currentPos < firstPos && velocity < -minDismissVel)) {
                targetPos = dismissStartPos;
                isDismiss = true;
                dismissEnd = false;
            } else if (currentPos >= displaySpan - dividerSize - dismissThreshold
                    || (currentPos > lastPos && velocity > minDismissVel)) {
                targetPos = dismissEndPos;
                isDismiss = true;
                dismissEnd = true;
            } else if (currentPos < firstPos) {
                targetPos = firstPos;
                isDismiss = false;
                dismissEnd = false;
            } else if (currentPos > lastPos) {
                targetPos = lastPos;
                isDismiss = false;
                dismissEnd = false;
            } else if (Math.abs(currentPos - midPos) <= magnetPx) {
                targetPos = midPos;
                isDismiss = false;
                dismissEnd = false;
            } else {
                targetPos = currentPos;
                isDismiss = false;
                dismissEnd = false;
            }

            if (!isDismiss && currentPos == targetPos) {
                commitLiveDividerPosition(splitLayout, stageCoord, state, targetPos, false, false);
                return true;
            }

            int dist = Math.abs(targetPos - currentPos);
            long durationMs = Math.max(90L, Math.min(220L, Math.round(dist * 0.55f)));
            final ValueAnimator anim = ValueAnimator.ofInt(currentPos, targetPos);
            anim.setDuration(durationMs);
            anim.setInterpolator(COVER_SNAP_INTERPOLATOR);
            final boolean[] cancelled = new boolean[] { false };
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator animation) {
                    try {
                        if (!dividerView.isAttachedToWindow()) {
                            animation.cancel();
                            return;
                        }
                        int p = (Integer) animation.getAnimatedValue();
                        state.lastRenderedPos = p;
                        XposedHelpers.callMethod(splitLayout, "updateDividerBounds", p, false, false);
                    } catch (Throwable t) {
                        animation.cancel();
                    }
                }
            });
            anim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationCancel(Animator animation) {
                    cancelled[0] = true;
                }

                @Override
                public void onAnimationEnd(Animator animation) {
                    if (state.snapAnimator == animation) {
                        state.snapAnimator = null;
                    }
                    if (cancelled[0] || !dividerView.isAttachedToWindow()) {
                        return;
                    }
                    try {
                        commitLiveDividerPosition(splitLayout, stageCoord, state, targetPos, isDismiss, dismissEnd);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "commitLiveDividerPosition error: " + t);
                    }
                }
            });
            state.snapAnimator = anim;
            anim.start();
            return true;
        }

        return true;
    }

    private void hookSystemServer(ClassLoader cl) {
        XposedBridge.log(TAG + "Loaded into system_server (android) (flippery v12.0)");

        // Redirect Display 0 activities, system dialogs/overlays & cover app restrictions to Display 1
        // whenever Display 1 is ON and Display 0 (inner screen) is OFF.
        CoverPrimaryDisplay.installSystemServerHooks(cl);

        // Enforce cutout-free rectangular app area on Display 1 (clamps app windows above camera cutout band).
        CoverCutoutRect.installSystemServerHooks(cl);

        // Volume Up + Volume Down (~1s hold) Touch Input Lock toggle (auto-unlocks on screen off).
        CoverTouchLock.installSystemServerHooks(cl);

        // Patch SplitScreenCoreController.getMultiSplitFlags() which hardcodes mDefaultDisplay (Display 0)
        // and KeyguardController.isKeyguardLocked(0). When Display 1 is ON and Display 0 is OFF,
        // compute flags against Display 1 instead.
        try {
            Class<?> coreCtrlClass = XposedHelpers.findClass(
                    "com.android.server.wm.SplitScreenCoreController", cl);

            XposedHelpers.findAndHookMethod(
                    coreCtrlClass,
                    "getMultiSplitFlags",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object atm = XposedHelpers.getObjectField(param.thisObject, "mAtm");
                                if (atm == null) return;
                                Object rwc = XposedHelpers.getObjectField(atm, "mRootWindowContainer");
                                if (rwc == null) return;

                                Object dc0 = XposedHelpers.getObjectField(rwc, "mDefaultDisplay");
                                Object dc1 = XposedHelpers.callMethod(rwc, "getDisplayContent", COVER_DISPLAY_ID);
                                if (dc0 == null || dc1 == null) return;

                                Object info0 = XposedHelpers.getObjectField(dc0, "mDisplayInfo");
                                Object info1 = XposedHelpers.getObjectField(dc1, "mDisplayInfo");
                                if (info0 == null || info1 == null) return;

                                int state0 = XposedHelpers.getIntField(info0, "state");
                                int state1 = XposedHelpers.getIntField(info1, "state");

                                // Inner screen (display 0) is DEAD: ignore its state and override
                                // whenever the cover (Display 1) is ON. Requiring Display 0 OFF here
                                // meant a spurious inner-screen wake (e.g. the unlock bouncer) sent
                                // launches/Recents to the dead display. See memory "zflip-inner-screen-dead".
                                if (state1 != Display.STATE_ON) {
                                    return;
                                }

                                Object tda1 = XposedHelpers.callMethod(dc1, "getDefaultTaskDisplayArea");
                                if (tda1 == null) return;

                                Object kgCtrl = XposedHelpers.getObjectField(atm, "mKeyguardController");
                                boolean kgLocked = kgCtrl != null
                                        && (Boolean) XposedHelpers.callMethod(kgCtrl, "isKeyguardLocked", COVER_DISPLAY_ID);

                                int flags;
                                if (kgLocked) {
                                    flags = MULTI_SPLIT_NOT_SUPPORT;
                                } else {
                                    Object topTask = XposedHelpers.callMethod(tda1, "getTopMostTask");
                                    if (topTask == null
                                            || (Boolean) XposedHelpers.callMethod(topTask, "isActivityTypeHome")
                                            || (Boolean) XposedHelpers.callMethod(topTask, "isActivityTypeRecents")) {
                                        flags = MULTI_SPLIT_NOT_SUPPORT_BY_HOME;
                                    } else {
                                        flags = MULTI_SPLIT_SUPPORT;
                                    }
                                }

                                if ((Boolean) XposedHelpers.callMethod(tda1, "isMultiSplitActive")) {
                                    flags |= MULTI_SPLIT_THREE_SPLIT;
                                } else if ((Boolean) XposedHelpers.callMethod(tda1, "isSplitScreenModeActivated")) {
                                    flags |= MULTI_SPLIT_TWO_SPLIT;
                                } else {
                                    flags |= MULTI_SPLIT_NONE_SPLIT;
                                }

                                int w = XposedHelpers.getIntField(info1, "logicalWidth");
                                int h = XposedHelpers.getIntField(info1, "logicalHeight");
                                flags |= (w > h) ? MULTI_SPLIT_RIGHT_SIDE : MULTI_SPLIT_TOP_SIDE;

                                if ((flags & (MULTI_SPLIT_SUPPORT | MULTI_SPLIT_NOT_SUPPORT_BY_HOME)) != 0) {
                                    flags |= MULTI_SPLIT_FEASIBLE;
                                }

                                param.setResult(Integer.valueOf(flags));
                            } catch (Throwable t) {
                                // Never crash system_server; fall back cleanly to stock implementation
                                XposedBridge.log(TAG + "getMultiSplitFlags error: " + t);
                            }
                        }
                    });

            XposedBridge.log(TAG + "Hooked SplitScreenCoreController.getMultiSplitFlags");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SplitScreenCoreController: " + t);
        }
    }
}
