package com.yungbae.coversplit;

import android.app.Activity;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Mirrors the live camera viewfinder on the cover screen so the PREVIEW matches the final captured
 * photo (which comes out horizontally flipped for cover-screen shots on this device). Only the
 * on-screen preview is mirrored - the saved image is untouched.
 *
 * <p>First pass is diagnostic + naive: after the camera activity resumes it walks the view tree,
 * logs every TextureView / SurfaceView (class + size + position) and flips the full-screen preview
 * TextureView via scaleX = -1. The log reveals the exact preview view class/type if the naive flip
 * misses (e.g. if the preview turns out to be a SurfaceView, which scaleX cannot mirror).
 */
public final class CoverCameraMirror {
    private static final String TAG = "CoverSplit:CamMirror: ";
    private static final String CAMERA_PKG = "com.sec.android.app.camera";

    private CoverCameraMirror() {
    }

    public static void installHooks(final ClassLoader cl) {
        XposedBridge.log(TAG + "Loaded into " + CAMERA_PKG + " (flippery v12.0)");
        try {
            XposedBridge.hookAllMethods(Activity.class, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        final Activity act = (Activity) param.thisObject;
                        final Window win = act.getWindow();
                        if (win == null) return;
                        final View decor = win.getDecorView();
                        if (decor == null) return;
                        // Preview view may be created after onResume; retry a few times.
                        scheduleScan(decor, 400L);
                        scheduleScan(decor, 1200L);
                        scheduleScan(decor, 2500L);
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.log(TAG + "Hooked Activity.onResume (preview scan armed)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "installHooks failed: " + t);
        }
    }

    private static void scheduleScan(final View decor, long delayMs) {
        decor.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    int[] counts = new int[2]; // [0]=texture flipped, [1]=surface seen
                    scan(decor, 0, counts);
                    XposedBridge.log(TAG + "scan done: textureFlipped=" + counts[0]
                            + " surfaceViews=" + counts[1]);
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "scan failed: " + t);
                }
            }
        }, delayMs);
    }

    private static void scan(View v, int depth, int[] counts) {
        if (v == null) return;

        boolean isTexture = v instanceof TextureView;
        boolean isSurface = v instanceof SurfaceView;
        String cn = v.getClass().getName();
        boolean nameHint = cn.contains("Preview") || cn.contains("Texture")
                || cn.contains("Surface") || cn.contains("Viewfinder") || cn.contains("Camera");

        if (isSurface) counts[1]++;

        if (isTexture || isSurface || nameHint) {
            int[] loc = new int[2];
            try {
                v.getLocationOnScreen(loc);
            } catch (Throwable ignored) {
            }
            XposedBridge.log(TAG + "view[d" + depth + "] " + cn
                    + " " + v.getWidth() + "x" + v.getHeight()
                    + " @(" + loc[0] + "," + loc[1] + ")"
                    + (isTexture ? " [TextureView]" : "")
                    + (isSurface ? " [SurfaceView]" : ""));
        }

        // Naive mirror attempt: flip a reasonably large TextureView (the preview).
        if (isTexture) {
            View root = v.getRootView();
            int rw = root != null ? root.getWidth() : 0;
            int rh = root != null ? root.getHeight() : 0;
            boolean bigEnough = rw > 0 && rh > 0
                    && v.getWidth() >= rw * 0.5f && v.getHeight() >= rh * 0.5f;
            if (bigEnough) {
                try {
                    if (v.getScaleX() > 0f) {
                        v.setScaleX(-1f);
                        counts[0]++;
                        XposedBridge.log(TAG + "Mirrored TextureView (scaleX=-1): " + cn
                                + " " + v.getWidth() + "x" + v.getHeight());
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int n = g.getChildCount();
            for (int i = 0; i < n; i++) {
                scan(g.getChildAt(i), depth + 1, counts);
            }
        }
    }
}
