package com.yungbae.coversplit;

import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.database.ContentObserver;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Force Auto-Rotate controller for the Galaxy Z Flip5 Cover Display (Display 1).
 *
 * Uses three coordinated layers so sensor auto-rotate works across ALL apps,
 * Cover Home, and Quick Panel, ignoring app orientation locks and lower-layer overlays:
 *   1. Always-visible 1x1 transparent TYPE_NAVIGATION_BAR_PANEL (base layer 251000)
 *      holding SCREEN_ORIENTATION_FULL_SENSOR when enabled, or SCREEN_ORIENTATION_LOCKED when disabled.
 *   2. IWindowManager.setIgnoreOrientationRequest(1, enabled) so Display 1 ignores
 *      portrait/landscape/nosensor activity requests when Force Auto-Rotate is enabled.
 *   3. IWindowManager.thawDisplayRotation(1) / freezeDisplayRotation(1, curRot) to keep
 *      Display 1's user rotation mode synced with the Control Center Rotate button.
 */
public final class CoverForceRotate {

    private static final String TAG = "CoverSplit:ForceRot: ";
    private static final int COVER_DISPLAY_ID = 1;
    private static final int TYPE_NAVIGATION_BAR_PANEL = 2024;
    private static final int PRIVATE_FLAG_TRUSTED_OVERLAY = 0x20000000;

    private static volatile CoverForceRotate sInstance;

    private final Context mCoverCtx;
    private final DisplayManager mDm;
    private final WindowManager mWm;
    private final Handler mHandler = new Handler(Looper.getMainLooper());

    private View mOverlayView;
    private WindowManager.LayoutParams mLp;
    private ContentObserver mObserver;
    private boolean mAttached;
    private Boolean mLastEnabled;

    private CoverForceRotate(Context coverCtx, DisplayManager dm) {
        mCoverCtx = coverCtx;
        mDm = dm;
        mWm = (WindowManager) coverCtx.getSystemService(Context.WINDOW_SERVICE);
    }

    public static synchronized void ensureStarted(Context baseCtx) {
        if (sInstance != null && sInstance.mAttached) return;
        if (baseCtx == null) return;
        try {
            DisplayManager dm = (DisplayManager) baseCtx.getSystemService(Context.DISPLAY_SERVICE);
            Display coverDisplay = dm != null ? dm.getDisplay(COVER_DISPLAY_ID) : null;
            if (coverDisplay == null) return;

            Context coverCtx = baseCtx.createDisplayContext(coverDisplay);
            if (sInstance == null) {
                sInstance = new CoverForceRotate(coverCtx, dm);
            }
            sInstance.attachOnMain();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "ensureStarted error: " + t);
        }
    }

    public static void setForceAutoRotate(final boolean enabled) {
        CoverForceRotate inst = sInstance;
        if (inst != null) {
            inst.applyAsync(enabled, true);
        } else {
            applyWindowManagerPolicy(enabled, -1);
        }
    }

    public static boolean isForceAutoRotateEnabled() {
        CoverForceRotate inst = sInstance;
        if (inst != null && inst.mLastEnabled != null) {
            return inst.mLastEnabled;
        }
        return false;
    }

    private void attachOnMain() {
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mAttached || mWm == null) return;
                try {
                    boolean autoRot = readSystemAutoRotate();

                    mOverlayView = new View(mCoverCtx);
                    mOverlayView.setBackgroundColor(0x00000000);
                    mOverlayView.setClickable(false);
                    mOverlayView.setFocusable(false);

                    mLp = new WindowManager.LayoutParams(
                            1,
                            1,
                            TYPE_NAVIGATION_BAR_PANEL,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                    | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
                            PixelFormat.TRANSLUCENT);
                    mLp.gravity = Gravity.TOP | Gravity.LEFT;
                    mLp.x = 0;
                    mLp.y = 0;
                    mLp.screenOrientation = autoRot
                            ? ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                            : ActivityInfo.SCREEN_ORIENTATION_LOCKED;
                    mLp.setTitle("CoverForceRotate");
                    try {
                        XposedHelpers.setIntField(mLp, "layoutInDisplayCutoutMode", 3);
                    } catch (Throwable ignored) {
                    }
                    try {
                        int pf = XposedHelpers.getIntField(mLp, "privateFlags");
                        XposedHelpers.setIntField(mLp, "privateFlags", pf | PRIVATE_FLAG_TRUSTED_OVERLAY);
                    } catch (Throwable ignored) {
                    }

                    mWm.addView(mOverlayView, mLp);
                    mAttached = true;

                    registerSettingObserver();
                    applyOnMain(autoRot, true);

                    XposedBridge.log(TAG + "Attached always-on Display 1 CoverForceRotate overlay (enabled=" + autoRot + ")");
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "attachOnMain error: " + t);
                }
            }
        });
    }

    private void registerSettingObserver() {
        if (mObserver != null) return;
        try {
            ContentResolver cr = mCoverCtx.getContentResolver();
            mObserver = new ContentObserver(mHandler) {
                @Override
                public void onChange(boolean selfChange) {
                    boolean autoRot = readSystemAutoRotate();
                    applyOnMain(autoRot, false);
                }
            };
            cr.registerContentObserver(
                    Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION),
                    false,
                    mObserver);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "registerSettingObserver error: " + t);
        }
    }

    private boolean readSystemAutoRotate() {
        try {
            return Settings.System.getInt(
                    mCoverCtx.getContentResolver(),
                    Settings.System.ACCELEROMETER_ROTATION,
                    0) == 1;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private int getCurrentCoverRotation() {
        try {
            Display d = mDm != null ? mDm.getDisplay(COVER_DISPLAY_ID) : null;
            if (d != null) return d.getRotation();
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private void applyAsync(final boolean enabled, final boolean force) {
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                applyOnMain(enabled, force);
            }
        });
    }

    private void applyOnMain(boolean enabled, boolean force) {
        if (!force && mLastEnabled != null && mLastEnabled == enabled) {
            return;
        }
        mLastEnabled = enabled;

        int lockRotation = enabled ? -1 : getCurrentCoverRotation();

        if (mAttached && mOverlayView != null && mLp != null && mWm != null) {
            int desired = enabled
                    ? ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                    : ActivityInfo.SCREEN_ORIENTATION_LOCKED;
            if (mOverlayView.getVisibility() != View.VISIBLE) {
                mOverlayView.setVisibility(View.VISIBLE);
            }
            if (mLp.screenOrientation != desired) {
                mLp.screenOrientation = desired;
                try {
                    mWm.updateViewLayout(mOverlayView, mLp);
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "updateViewLayout error: " + t);
                }
            }
        }

        applyWindowManagerPolicy(enabled, lockRotation);
    }

    private static void applyWindowManagerPolicy(boolean enabled, int lockRotation) {
        try {
            Class<?> wmgClass = Class.forName("android.view.WindowManagerGlobal");
            Object iwm = XposedHelpers.callStaticMethod(wmgClass, "getWindowManagerService");
            if (iwm == null) return;

            try {
                XposedHelpers.callMethod(iwm, "setIgnoreOrientationRequest", COVER_DISPLAY_ID, enabled);
            } catch (Throwable t) {
                XposedBridge.log(TAG + "setIgnoreOrientationRequest error: " + t);
            }

            if (enabled) {
                try {
                    XposedHelpers.callMethod(iwm, "thawDisplayRotation", COVER_DISPLAY_ID, "CoverSplit");
                } catch (Throwable t) {
                    XposedHelpers.callMethod(iwm, "thawDisplayRotation", COVER_DISPLAY_ID);
                }
                XposedBridge.log(TAG + "Force Auto-Rotate ON (Display 1: FULL_SENSOR + ignoreOrientationRequest=true + thaw)");
            } else {
                try {
                    XposedHelpers.callMethod(iwm, "freezeDisplayRotation", COVER_DISPLAY_ID, lockRotation, "CoverSplit");
                } catch (Throwable t) {
                    XposedHelpers.callMethod(iwm, "freezeDisplayRotation", COVER_DISPLAY_ID, lockRotation);
                }
                XposedBridge.log(TAG + "Force Auto-Rotate OFF (Display 1: LOCKED at rot=" + lockRotation + " + ignoreOrientationRequest=false)");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "applyWindowManagerPolicy error: " + t);
        }
    }
}
