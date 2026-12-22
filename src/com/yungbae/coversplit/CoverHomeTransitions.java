package com.yungbae.coversplit;

import android.content.ComponentName;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.view.animation.Animation;
import android.view.animation.Interpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.PathInterpolator;
import android.view.animation.Transformation;

import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Cover-screen app launch and return animations (taps, Back, Home key).
 *
 * Swipes are not handled here: CoverGestureEngine owns the finger and the surface end to end.
 */
public final class CoverHomeTransitions {
    private static final String TAG = "CoverSplit:Transit: ";
    private static final int COVER_DISPLAY_ID = 1;

    // WindowManager.TRANSIT_* / TransitionInfo.Change modes
    private static final int MODE_OPEN = 1;
    private static final int MODE_CLOSE = 2;
    private static final int MODE_TO_FRONT = 3;
    private static final int MODE_TO_BACK = 4;

    // WindowConfiguration activity & windowing types
    private static final int ACTIVITY_TYPE_STANDARD = 1;
    private static final int ACTIVITY_TYPE_HOME = 2;
    private static final int ACTIVITY_TYPE_RECENTS = 3;
    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private static final int WINDOWING_MODE_PINNED = 2;
    private static final int WINDOWING_MODE_FREEFORM = 5;

    // TransitionAnimation.WALLPAPER_* constants (verified from framework.jar)
    private static final int WALLPAPER_OPEN = 2;
    private static final int WALLPAPER_CLOSE = 3;
    private static final int WALLPAPER_TRANSLUCENT_OPEN = 6;

    private static final long APP_EXIT_MS = 230L;
    private static final long APP_ENTER_MS = 250L;
    private static final long HOME_ENTER_MS = 230L;
    private static final long HOME_EXIT_MS = 230L;

    private static final Interpolator SNAP_OUT_CURVE = new PathInterpolator(0.25f, 0.60f, 0.30f, 1.0f);
    private static final Interpolator SNAP_IN_CURVE = new PathInterpolator(0.20f, 0.70f, 0.20f, 1.0f);
    private static final Interpolator LINEAR_CURVE = new LinearInterpolator();

    private static java.lang.reflect.Method sSetClipRect;
    private static volatile boolean sInstalled;

    private CoverHomeTransitions() {
    }

    public static void installHooks(final ClassLoader cl) {
        if (sInstalled) return;
        sInstalled = true;

        try {
            final Class<?> dthClass = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.transition.DefaultTransitionHandler", cl);
            if (dthClass == null) {
                XposedBridge.log(TAG + "DefaultTransitionHandler not found");
                return;
            }
            final Class<?> transitUtilClass = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.shared.TransitionUtil", cl);

            XposedBridge.hookAllMethods(dthClass, "loadAnimation", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args == null || param.args.length < 5) return;
                        Object origObj = param.getResult();
                        if (!(origObj instanceof Animation)) return;

                        int type = (param.args[0] instanceof Integer) ? (Integer) param.args[0] : 0;
                        Object info = param.args[1];
                        Object change = param.args[2];
                        int wallpaperTransit = (param.args[3] instanceof Integer) ? (Integer) param.args[3] : 0;
                        boolean isDream = (param.args[4] instanceof Boolean) && (Boolean) param.args[4];

                        if (info == null || change == null || isDream) return;

                        Animation replacement = maybeBuildCoverTransition(
                                param.thisObject, transitUtilClass, type, info, change, wallpaperTransit);
                        if (replacement != null) {
                            param.setResult(replacement);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "loadAnimation hook error: " + t);
                    }
                }
            });

            XposedBridge.log(TAG + "Hooked DefaultTransitionHandler (real-time finger-following + snappy bottom flyover)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed installing CoverHomeTransitions: " + t);
        }
    }

    private static Animation maybeBuildCoverTransition(
            Object handler,
            Class<?> transitUtilClass,
            int type,
            Object info,
            Object change,
            int wallpaperTransit) {

        int endDisplay = getIntCall(change, "getEndDisplayId", -1);
        int startDisplay = getIntCall(change, "getStartDisplayId", -1);
        if (endDisplay != COVER_DISPLAY_ID && startDisplay != COVER_DISPLAY_ID) {
            return null;
        }

        if (getBoolCall(info, "isKeyguardGoingAway", false)) {
            return null;
        }
        if (transitUtilClass != null) {
            try {
                if (Boolean.TRUE.equals(XposedHelpers.callStaticMethod(transitUtilClass, "isWallpaper", change))) {
                    return null;
                }
            } catch (Throwable ignored) {
            }
        }

        int mode = getIntCall(change, "getMode", 0);
        boolean isOpening = (mode == MODE_OPEN || mode == MODE_TO_FRONT);
        boolean isClosing = (mode == MODE_CLOSE || mode == MODE_TO_BACK);
        if (!isOpening && !isClosing) {
            return null;
        }

        Object changeTaskInfo = callSafe(change, "getTaskInfo");
        int changeWinMode = changeTaskInfo != null ? getIntCall(changeTaskInfo, "getWindowingMode", 1) : 1;
        if (changeWinMode == WINDOWING_MODE_PINNED || changeWinMode == WINDOWING_MODE_FREEFORM) {
            return null;
        }

        boolean hasRecents = false;
        boolean homeOpening = false;
        boolean homeClosing = false;
        boolean appOpening = false;
        boolean appClosing = false;

        Object changesObj = callSafe(info, "getChanges");
        if (changesObj instanceof List) {
            List<?> changes = (List<?>) changesObj;
            for (int i = 0; i < changes.size(); i++) {
                Object c = changes.get(i);
                if (c == null) continue;
                int cEndD = getIntCall(c, "getEndDisplayId", -1);
                int cStartD = getIntCall(c, "getStartDisplayId", -1);
                if (cEndD != COVER_DISPLAY_ID && cStartD != COVER_DISPLAY_ID) continue;

                int cMode = getIntCall(c, "getMode", 0);
                boolean cOpen = (cMode == MODE_OPEN || cMode == MODE_TO_FRONT);
                boolean cClose = (cMode == MODE_CLOSE || cMode == MODE_TO_BACK);
                Object ti = callSafe(c, "getTaskInfo");
                if (ti == null) continue;

                int actType = getIntCall(ti, "getActivityType", 0);
                if (actType == ACTIVITY_TYPE_RECENTS || isRecentsComponent(ti)) {
                    hasRecents = true;
                } else if (actType == ACTIVITY_TYPE_HOME || isSubHomeComponent(ti)) {
                    if (cOpen) homeOpening = true;
                    if (cClose) homeClosing = true;
                } else if (actType == ACTIVITY_TYPE_STANDARD) {
                    if (cOpen) appOpening = true;
                    if (cClose) appClosing = true;
                }
            }
        }

        if (hasRecents) {
            return null;
        }

        boolean isReturnToHome = !homeClosing && (
                (homeOpening && appClosing)
                        || wallpaperTransit == WALLPAPER_OPEN
                        || wallpaperTransit == WALLPAPER_TRANSLUCENT_OPEN
                        || (homeOpening && isClosing)
                        || (homeOpening && isHomeChange(changeTaskInfo))
        );

        boolean isLaunchFromHome = !homeOpening && (
                (homeClosing && appOpening)
                        || wallpaperTransit == WALLPAPER_CLOSE
                        || (homeClosing && isOpening)
                        || (homeClosing && isHomeChange(changeTaskInfo))
        );

        if (!isReturnToHome && !isLaunchFromHome) {
            return null;
        }

        boolean isHome = isHomeChange(changeTaskInfo);

        Rect bounds = null;
        try {
            Object bObj = callSafe(change, isClosing ? "getStartAbsBounds" : "getEndAbsBounds");
            if (bObj instanceof Rect) {
                bounds = (Rect) bObj;
            }
        } catch (Throwable ignored) {
        }

        CoverGeometry g = CoverGeometry.of(sCoverDisplay());
        int dispW = g.width;
        int dispH = g.height;
        int safeL = g.left;
        int safeT = g.top;
        int safeR = g.width - g.right;
        int safeB = g.height - g.bottom;

        int w = (bounds != null && bounds.width() > 0) ? bounds.width() : dispW;
        int h = (bounds != null && bounds.height() > 0) ? bounds.height() : dispH;
        int bLeft = (bounds != null) ? bounds.left : 0;
        int bTop = (bounds != null) ? bounds.top : 0;

        // Skip small popup/dialog windows over Cover Home
        if (!isHome && bounds != null && (w < dispW * 0.70f || h < dispH * 0.65f)) {
            return null;
        }

        // Compute surface-local cutout-safe crop rect so rounded corners hug actual app content
        boolean sameOrient = (w >= h) == (dispW >= dispH) || Math.abs(w - h) < 160;
        int cropL = sameOrient ? Math.max(0, safeL - bLeft) : 0;
        int cropT = sameOrient ? Math.max(0, safeT - bTop) : 0;
        int cropR = sameOrient ? Math.min(w, safeR - bLeft) : w;
        int cropB = sameOrient ? Math.min(h, safeB - bTop) : h;
        if (cropR <= cropL || cropB <= cropT) {
            cropL = 0; cropT = 0; cropR = w; cropB = h;
        }

        // Slide cleanly toward 30% from the left (physical bottom-left cutout lip)
        float landing = g.bottom > 0 ? dispW * 0.30f : (safeL + safeR) * 0.5f;
        float homeCenterX = sameOrient ? (landing - bLeft) : (w * 0.5f);
        float homeBottomY = sameOrient ? (dispH - bTop) : h;
        float cropCenterX = (cropL + cropR) * 0.5f;

        Animation anim;
        long durationMs;

        if (isReturnToHome) {
            if (!isHome && isClosing) {
                float endScale = 0.32f;
                float endTx = homeCenterX - cropCenterX * endScale;
                float endTy = homeBottomY - cropT * endScale + dispH * 0.04f;

                durationMs = APP_EXIT_MS;
                anim = new HomeFlyoverAnimation(
                        1.0f, endScale,
                        0f, endTx,
                        0f, endTy,
                        0f,
                        1.0f,
                        true, // fadeOut
                        cropL, cropT, cropR, cropB,
                        SNAP_OUT_CURVE);
                anim.setZAdjustment(Animation.ZORDER_TOP);
                enableRoundedCorners(anim);
            } else if (isHome && isOpening) {
                if (wallpaperTransit == 0 && (type == MODE_OPEN || type == MODE_TO_FRONT)) {
                    float startScale = 0.54f;
                    float startTx = homeCenterX - cropCenterX * startScale;
                    float startTy = homeBottomY - cropB * startScale + dispH * 0.12f;
                    durationMs = APP_ENTER_MS;
                    anim = new HomeFlyoverAnimation(
                            startScale, 1.0f,
                            startTx, 0f,
                            startTy, 0f,
                            0f,
                            0.0f,
                            false, // fadeIn
                            0, 0, w, h,
                            SNAP_IN_CURVE);
                    anim.setZAdjustment(Animation.ZORDER_TOP);
                    enableRoundedCorners(anim);
                } else {
                    durationMs = HOME_ENTER_MS;
                    anim = new DepthSettleAnimation(0.95f, 1.0f, 0.85f, 1.0f, SNAP_OUT_CURVE);
                    anim.setZAdjustment(Animation.ZORDER_NORMAL);
                }
            } else {
                return null;
            }
        } else {
            if (!isHome && isOpening) {
                float startScale = 0.54f;
                float startTx = homeCenterX - cropCenterX * startScale;
                float startTy = homeBottomY - cropB * startScale + dispH * 0.14f;
                durationMs = APP_ENTER_MS;
                anim = new HomeFlyoverAnimation(
                        startScale, 1.0f,
                        startTx, 0f,
                        startTy, 0f,
                        0f,
                        0.0f,
                        false, // fadeIn
                        cropL, cropT, cropR, cropB,
                        SNAP_IN_CURVE);
                anim.setZAdjustment(Animation.ZORDER_TOP);
                enableRoundedCorners(anim);
            } else if (isHome && isClosing) {
                durationMs = HOME_EXIT_MS;
                anim = new DepthSettleAnimation(1.0f, 0.95f, 1.0f, 1.0f, SNAP_OUT_CURVE);
                anim.setZAdjustment(Animation.ZORDER_NORMAL);
            } else {
                return null;
            }
        }

        // Respect animations-off (scale == 0), keep crisp wall-clock snappiness otherwise
        float animScale = 1.0f;
        try {
            Object scaleObj = XposedHelpers.getObjectField(handler, "mTransitionAnimationScaleSetting");
            if (scaleObj instanceof Float) {
                animScale = (Float) scaleObj;
            }
        } catch (Throwable ignored) {
        }
        long finalDurationMs = (animScale <= 0f) ? 0L
                : (animScale > 1.0f ? Math.round(durationMs * Math.min(animScale, 1.5f)) : durationMs);

        anim.setDuration(finalDurationMs);
        anim.setFillBefore(true);
        anim.setFillAfter(true);
        anim.setFillEnabled(true);
        anim.initialize(w, h, w, h);

        return anim;
    }

    /**
     * Exact matrix+alpha+clip animation that seamlessly continues from live finger-drag
     * coordinates (startScale, startTx, startTy) with zero pivot mismatch or frame-0 jump.
     */
    private static final class HomeFlyoverAnimation extends Animation {
        private final float mStartScale, mEndScale;
        private final float mStartTx, mEndTx;
        private final float mStartTy, mEndTy;
        private final float mArcLift;
        private final float mStartAlpha;
        private final boolean mFadeOut;
        private final int mCropL, mCropT, mCropR, mCropB;
        private final Interpolator mCurve;

        HomeFlyoverAnimation(
                float startScale, float endScale,
                float startTx, float endTx,
                float startTy, float endTy,
                float arcLift,
                float startAlpha,
                boolean fadeOut,
                int cropL, int cropT, int cropR, int cropB,
                Interpolator curve) {
            mStartScale = startScale;
            mEndScale = endScale;
            mStartTx = startTx;
            mEndTx = endTx;
            mStartTy = startTy;
            mEndTy = endTy;
            mArcLift = arcLift;
            mStartAlpha = startAlpha;
            mFadeOut = fadeOut;
            mCropL = cropL;
            mCropT = cropT;
            mCropR = cropR;
            mCropB = cropB;
            mCurve = curve;
            setInterpolator(LINEAR_CURVE);
        }

        @Override
        protected void applyTransformation(float rawTime, Transformation t) {
            float p = mCurve.getInterpolation(Math.max(0f, Math.min(1f, rawTime)));
            float s = mStartScale + (mEndScale - mStartScale) * p;
            float tx = mStartTx + (mEndTx - mStartTx) * p;
            float ty = mStartTy + (mEndTy - mStartTy) * p;
            if (mArcLift > 0f) {
                // Smooth ballistic upward lift that decays quadratically into the snap
                ty -= mArcLift * (4f * rawTime * (1f - rawTime)) * (1f - p);
            }

            Matrix m = t.getMatrix();
            m.setScale(s, s);
            m.postTranslate(tx, ty);

            float alpha;
            if (mFadeOut) {
                // Continuous fade starting from the exact live coasting alpha (zero brightness pop!)
                float fadeP = Math.max(0f, Math.min(1f, (rawTime - 0.12f) / 0.78f));
                alpha = mStartAlpha * (1f - fadeP);
            } else {
                alpha = Math.min(1f, rawTime / 0.24f);
            }
            t.setAlpha(alpha);

            if (mCropR > mCropL && mCropB > mCropT) {
                try {
                    if (sSetClipRect == null) {
                        sSetClipRect = Transformation.class.getMethod("setClipRect",
                                int.class, int.class, int.class, int.class);
                    }
                    sSetClipRect.invoke(t, mCropL, mCropT, mCropR, mCropB);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Subtle depth zoom for Cover Home behind the flying app card (zero horizontal X drift).
     */
    private static final class DepthSettleAnimation extends Animation {
        private final float mStartScale, mEndScale;
        private final float mStartAlpha, mEndAlpha;
        private final Interpolator mCurve;
        private float mHalfW, mHalfH;

        DepthSettleAnimation(float startScale, float endScale,
                             float startAlpha, float endAlpha, Interpolator curve) {
            mStartScale = startScale;
            mEndScale = endScale;
            mStartAlpha = startAlpha;
            mEndAlpha = endAlpha;
            mCurve = curve;
            setInterpolator(LINEAR_CURVE);
        }

        @Override
        public void initialize(int width, int height, int parentWidth, int parentHeight) {
            super.initialize(width, height, parentWidth, parentHeight);
            mHalfW = width * 0.5f;
            mHalfH = height * 0.5f;
        }

        @Override
        protected void applyTransformation(float rawTime, Transformation t) {
            float p = mCurve.getInterpolation(Math.max(0f, Math.min(1f, rawTime)));
            float s = mStartScale + (mEndScale - mStartScale) * p;
            t.getMatrix().setScale(s, s, mHalfW, mHalfH);
            if (mStartAlpha != mEndAlpha) {
                float a = mStartAlpha + (mEndAlpha - mStartAlpha) * Math.min(1f, rawTime / 0.55f);
                t.setAlpha(a);
            }
        }
    }

    private static void enableRoundedCorners(Animation anim) {
        try {
            XposedHelpers.callMethod(anim, "setHasRoundedCorners", Boolean.TRUE);
        } catch (Throwable ignored) {
        }
    }

    private static android.view.Display sCoverDisplay() {
        try {
            Object dmg = XposedHelpers.callStaticMethod(
                    Class.forName("android.hardware.display.DisplayManagerGlobal"), "getInstance");
            Object d = XposedHelpers.callMethod(dmg, "getRealDisplay", COVER_DISPLAY_ID);
            return d instanceof android.view.Display ? (android.view.Display) d : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isHomeChange(Object taskInfo) {
        if (taskInfo == null) return false;
        int actType = getIntCall(taskInfo, "getActivityType", 0);
        return actType == ACTIVITY_TYPE_HOME || isSubHomeComponent(taskInfo);
    }

    private static boolean isSubHomeComponent(Object taskInfo) {
        try {
            Object top = XposedHelpers.getObjectField(taskInfo, "topActivity");
            if (top instanceof ComponentName) {
                String cls = ((ComponentName) top).getClassName();
                if (cls != null && cls.contains("SubHomeActivity")) return true;
            }
            Object base = XposedHelpers.getObjectField(taskInfo, "baseActivity");
            if (base instanceof ComponentName) {
                String cls = ((ComponentName) base).getClassName();
                if (cls != null && cls.contains("SubHomeActivity")) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isRecentsComponent(Object taskInfo) {
        try {
            Object top = XposedHelpers.getObjectField(taskInfo, "topActivity");
            if (top instanceof ComponentName) {
                String cls = ((ComponentName) top).getClassName();
                if (cls != null && cls.contains("RecentsActivity")) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static Object callSafe(Object target, String method) {
        if (target == null) return null;
        try {
            return XposedHelpers.callMethod(target, method);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int getIntCall(Object target, String method, int fallback) {
        Object res = callSafe(target, method);
        return (res instanceof Integer) ? (Integer) res : fallback;
    }

    private static boolean getBoolCall(Object target, String method, boolean fallback) {
        Object res = callSafe(target, method);
        return (res instanceof Boolean) ? (Boolean) res : fallback;
    }
}
