package com.yungbae.coversplit;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;


import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Floating "Hide Keyboard" button on the bottom-left side of Galaxy Z Flip Cover Screen (Display 1),
 * positioned right in the unobstructed bottom-left folder-tab area where the home gesture slider sits.
 *
 * Behavior:
 *  - Only appears while the soft keyboard (IME) is visible on Display 1 (via CommandQueue.setImeWindowStatus).
 *  - Automatically hides when IME closes, Quick Panel / Notification Shade opens, keyguard locks, or screen turns off.
 *  - Uses FLAG_NOT_FOCUSABLE so it never steals text focus from the active editor.
 *  - Tapping dismisses ONLY the soft keyboard via InputMethodManager.semForceHideSoftInput() / forceHideSoftInput()
 *    (with KEYCODE_BACK fallback only if force-hide fails), so double-tapping never navigates back in the app.
 *  - Dynamically repositions across resolution changes and all 4 rotations using DisplayCutout geometry.
 */
public final class CoverImeHideButton {

    private static final String TAG = "CoverSplit:ImeHide: ";
    private static final int COVER_DISPLAY_ID = 1;
    private static final int TYPE_NAVIGATION_BAR_PANEL = 2024;
    private static final int PRIVATE_FLAG_TRUSTED_OVERLAY = 0x20000000;
    private static final int IME_VISIBLE_BIT = 0x2;
    public static final String KEY_IME_HIDE_BTN = "coversplit_ime_hide_btn";

    private static volatile CoverImeHideButton sInstance;
    private static volatile boolean sImeVisibleOnCover = false;
    private static volatile boolean sQuickPanelVisible = false;
    private static volatile boolean sEnabled = true;

    private final Context mCoverCtx;
    private final Context mAppCtx;
    private final WindowManager mWm;
    private final DisplayManager mDm;
    private final PowerManager mPm;
    private final KeyguardManager mKm;
    private final ClassLoader mClassLoader;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private float mDensity = 2.0f;

    private FrameLayout mRootView;
    private WindowManager.LayoutParams mLp;
    private boolean mAttached;
    private boolean mShown;

    private CoverImeHideButton(Context coverCtx, Context appCtx, ClassLoader cl) {
        mCoverCtx = coverCtx;
        mAppCtx = appCtx;
        mClassLoader = cl;
        mWm = (WindowManager) coverCtx.getSystemService(Context.WINDOW_SERVICE);
        mDm = (DisplayManager) appCtx.getSystemService(Context.DISPLAY_SERVICE);
        mPm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
        mKm = (KeyguardManager) appCtx.getSystemService(Context.KEYGUARD_SERVICE);
        updateDensity();
    }

    public static void installHooks(final ClassLoader cl) {
        try {
            Class<?> cqClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.CommandQueue", cl);
            if (cqClass != null) {
                XposedBridge.hookAllMethods(cqClass, "setImeWindowStatus", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args == null || param.args.length < 2) return;
                            if (!(param.args[0] instanceof Integer) || !(param.args[1] instanceof Integer)) return;
                            int displayId = ((Integer) param.args[0]).intValue();
                            int vis = ((Integer) param.args[1]).intValue();
                            if (displayId == COVER_DISPLAY_ID
                                    || (displayId == Display.DEFAULT_DISPLAY && CoverHomeNavigator.isCoverOnlyActive())) {
                                boolean imeVis = (vis & IME_VISIBLE_BIT) != 0;
                                if (sImeVisibleOnCover != imeVis) {
                                    sImeVisibleOnCover = imeVis;
                                    notifyStateChanged();
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + "Hooked CommandQueue.setImeWindowStatus for Display 1 hide-keyboard button");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking CommandQueue: " + t);
        }
    }

    public static synchronized void ensureStarted(Context baseCtx, ClassLoader cl) {
        if (sInstance != null && sInstance.mAttached) return;
        if (baseCtx == null) return;
        try {
            DisplayManager dm = (DisplayManager) baseCtx.getSystemService(Context.DISPLAY_SERVICE);
            Display coverDisplay = dm != null ? dm.getDisplay(COVER_DISPLAY_ID) : null;
            if (coverDisplay == null) return;

            Context coverCtx = baseCtx.createDisplayContext(coverDisplay);
            Context appCtx = baseCtx.getApplicationContext() != null ? baseCtx.getApplicationContext() : baseCtx;
            if (sInstance == null) {
                sInstance = new CoverImeHideButton(coverCtx, appCtx, cl);
            }
            sInstance.attachOnMain();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "ensureStarted error: " + t);
        }
    }

    public static void setQuickPanelVisible(boolean visible) {
        if (sQuickPanelVisible == visible) return;
        sQuickPanelVisible = visible;
        notifyStateChanged();
    }

    public static void notifyStateChanged() {
        final CoverImeHideButton inst = sInstance;
        if (inst == null) return;
        inst.mHandler.post(new Runnable() {
            @Override
            public void run() {
                inst.refreshVisibilityOnMain();
            }
        });
    }

    private void updateDensity() {
        try {
            if (mCoverCtx.getResources() != null && mCoverCtx.getResources().getDisplayMetrics() != null) {
                float d = mCoverCtx.getResources().getDisplayMetrics().density;
                if (d > 0f) mDensity = d;
            }
        } catch (Throwable ignored) {
        }
    }

    private int dp(float v) {
        return Math.round(v * mDensity);
    }

    private void attachOnMain() {
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mAttached || mWm == null) return;
                try {
                    updateDensity();
                    loadEnabledSetting();
                    registerSettingObserver();
                    registerScreenReceiver();

                    int btnW = dp(52);
                    int btnH = dp(30);

                    mRootView = new FrameLayout(mCoverCtx);
                    mRootView.setClickable(true);
                    mRootView.setFocusable(false);

                    GradientDrawable pillBg = new GradientDrawable();
                    pillBg.setShape(GradientDrawable.RECTANGLE);
                    pillBg.setCornerRadius(btnH * 0.5f);
                    pillBg.setColor(0xD0121212);
                    pillBg.setStroke(Math.max(1, dp(1f)), 0x48FFFFFF);
                    mRootView.setBackground(pillBg);

                    ChevronDownView icon = new ChevronDownView(mCoverCtx, mDensity);
                    FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(dp(20), dp(12));
                    iconLp.gravity = Gravity.CENTER;
                    mRootView.addView(icon, iconLp);

                    mRootView.setOnTouchListener(new View.OnTouchListener() {
                        @Override
                        public boolean onTouch(View v, MotionEvent ev) {
                            int a = ev.getActionMasked();
                            if (a == MotionEvent.ACTION_DOWN) {
                                v.animate().scaleX(0.88f).scaleY(0.88f).setDuration(80L)
                                        .setInterpolator(new DecelerateInterpolator()).start();
                            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                                v.animate().scaleX(1f).scaleY(1f).setDuration(180L)
                                        .setInterpolator(new OvershootInterpolator(1.4f)).start();
                            }
                            return false;
                        }
                    });
                    mRootView.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            try {
                                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                            } catch (Throwable ignored) {
                            }
                            dismissSoftKeyboard();
                        }
                    });

                    mLp = new WindowManager.LayoutParams(
                            btnW,
                            btnH,
                            TYPE_NAVIGATION_BAR_PANEL,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                                    | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                            PixelFormat.TRANSLUCENT);
                    mLp.setTitle("CoverImeHideButton");
                    updateLayoutGeometry(mLp);
                    try {
                        XposedHelpers.setIntField(mLp, "layoutInDisplayCutoutMode", 3);
                    } catch (Throwable ignored) {
                    }
                    try {
                        int pf = XposedHelpers.getIntField(mLp, "privateFlags");
                        XposedHelpers.setIntField(mLp, "privateFlags", pf | PRIVATE_FLAG_TRUSTED_OVERLAY);
                    } catch (Throwable ignored) {
                    }

                    mRootView.setAlpha(0f);
                    mRootView.setVisibility(View.GONE);
                    mWm.addView(mRootView, mLp);
                    mAttached = true;

                    if (mDm != null) {
                        mDm.registerDisplayListener(new DisplayManager.DisplayListener() {
                            @Override public void onDisplayAdded(int displayId) {}
                            @Override public void onDisplayRemoved(int displayId) {}
                            @Override
                            public void onDisplayChanged(int displayId) {
                                if (displayId == COVER_DISPLAY_ID && mAttached && mRootView != null && mLp != null) {
                                    updateDensity();
                                    int oldX = mLp.x;
                                    int oldY = mLp.y;
                                    int oldW = mLp.width;
                                    int oldH = mLp.height;
                                    updateLayoutGeometry(mLp);
                                    if (mLp.x != oldX || mLp.y != oldY || mLp.width != oldW || mLp.height != oldH) {
                                        try {
                                            mWm.updateViewLayout(mRootView, mLp);
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                }
                            }
                        }, mHandler);
                    }

                    refreshVisibilityOnMain();
                    XposedBridge.log(TAG + "Attached Display 1 Hide Keyboard button at (" + mLp.x + "," + mLp.y + ")");
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "attachOnMain error: " + t);
                }
            }
        });
    }

    /**
     * Positions the Hide Keyboard pill in the unobstructed bottom-left folder-tab zone
     * where the home slider sits (centered inside [zoneLeft..zoneRight], clear of both the
     * rounded screen corner and the camera cutout).
     */
    private void updateLayoutGeometry(WindowManager.LayoutParams lp) {
        CoverGeometry g = CoverGeometry.current(mAppCtx);
        int zoneLeft = g.left;
        int zoneRight = g.left + g.safeWidth() / 2;
        // Upright, the free glass is the strip beside the cameras.
        if (g.bottom > 0 && g.notch.left > g.width / 4) zoneRight = g.notch.left;

        lp.width = dp(52);
        lp.height = dp(30);
        lp.gravity = Gravity.BOTTOM | Gravity.LEFT;
        lp.x = Math.max(zoneLeft + dp(12), zoneLeft + (zoneRight - zoneLeft - lp.width) / 2);
        lp.y = Math.max(dp(5), (g.bottom - lp.height) / 2);
    }

    private void loadEnabledSetting() {
        try {
            sEnabled = Settings.Global.getInt(mAppCtx.getContentResolver(), KEY_IME_HIDE_BTN, 1) != 0;
        } catch (Throwable ignored) {
            sEnabled = true;
        }
    }

    private void registerSettingObserver() {
        try {
            final ContentResolver cr = mAppCtx.getContentResolver();
            Uri uri = Settings.Global.getUriFor(KEY_IME_HIDE_BTN);
            if (uri != null) {
                cr.registerContentObserver(uri, false, new ContentObserver(mHandler) {
                    @Override
                    public void onChange(boolean selfChange) {
                        loadEnabledSetting();
                        refreshVisibilityOnMain();
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    private void registerScreenReceiver() {
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            mAppCtx.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent != null && Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                        sImeVisibleOnCover = false;
                        setButtonShown(false, false);
                    } else {
                        refreshVisibilityOnMain();
                    }
                }
            }, filter);
        } catch (Throwable ignored) {
        }
    }

    static boolean isImeVisible() {
        return sImeVisibleOnCover;
    }

    private boolean shouldShow() {
        if (!sEnabled) return false;
        if (!sImeVisibleOnCover) return false;
        if (sQuickPanelVisible) return false;
        if (CoverControlCenter.isPanelExpanded()) return false;
        if (CoverNotificationShade.isOpen()) return false;
        try {
            if (mPm != null && !mPm.isInteractive()) return false;
        } catch (Throwable ignored) {
        }
        try {
            if (mKm != null && mKm.isKeyguardLocked()) return false;
        } catch (Throwable ignored) {
        }
        return true;
    }

    private void refreshVisibilityOnMain() {
        if (!mAttached || mRootView == null) return;
        setButtonShown(shouldShow(), true);
    }

    private void setButtonShown(boolean show, boolean animate) {
        if (mRootView == null) return;
        if (show == mShown) return;
        mShown = show;
        mRootView.animate().cancel();
        if (show) {
            mRootView.setVisibility(View.VISIBLE);
            if (animate) {
                mRootView.setAlpha(0f);
                mRootView.setTranslationY(dp(10));
                mRootView.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setDuration(150L)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            } else {
                mRootView.setAlpha(1f);
                mRootView.setTranslationY(0f);
            }
        } else {
            if (animate) {
                mRootView.animate()
                        .alpha(0f)
                        .translationY(dp(10))
                        .setDuration(120L)
                        .withEndAction(new Runnable() {
                            @Override
                            public void run() {
                                if (!mShown && mRootView != null) {
                                    mRootView.setVisibility(View.GONE);
                                }
                            }
                        })
                        .start();
            } else {
                mRootView.setAlpha(0f);
                mRootView.setTranslationY(0f);
                mRootView.setVisibility(View.GONE);
            }
        }
    }

    private void dismissSoftKeyboard() {
        boolean hidden = false;
        // 1. Samsung native semForceHideSoftInput() / forceHideSoftInput() — hides ONLY IME, never navigates back
        try {
            InputMethodManager imm = (InputMethodManager) mCoverCtx.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                try {
                    Object res = XposedHelpers.callMethod(imm, "semForceHideSoftInput");
                    if (Boolean.TRUE.equals(res)) hidden = true;
                } catch (Throwable ignored) {
                }
                if (!hidden) {
                    try {
                        Object res = XposedHelpers.callMethod(imm, "forceHideSoftInput");
                        if (Boolean.TRUE.equals(res)) hidden = true;
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        if (!hidden) {
            try {
                InputMethodManager appImm = (InputMethodManager) mAppCtx.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (appImm != null) {
                    try {
                        Object res = XposedHelpers.callMethod(appImm, "semForceHideSoftInput");
                        if (Boolean.TRUE.equals(res)) hidden = true;
                    } catch (Throwable ignored) {
                    }
                    if (!hidden) {
                        try {
                            Object res = XposedHelpers.callMethod(appImm, "forceHideSoftInput");
                            if (Boolean.TRUE.equals(res)) hidden = true;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 2. Direct IInputMethodManager binder call
        if (!hidden) {
            try {
                Class<?> smClass = Class.forName("android.os.ServiceManager");
                IBinder b = (IBinder) XposedHelpers.callStaticMethod(smClass, "getService", "input_method");
                if (b != null) {
                    Class<?> stubClass = Class.forName("com.android.internal.view.IInputMethodManager$Stub");
                    Object svc = XposedHelpers.callStaticMethod(stubClass, "asInterface", b);
                    if (svc != null) {
                        XposedHelpers.callMethod(svc, "forceHideSoftInput");
                        hidden = true;
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 3. Final fallback ONLY if force-hide failed while IME is still visible
        if (!hidden && sImeVisibleOnCover) {
            injectBackKeyOnCover();
        }
    }

    private void injectBackKeyOnCover() {
        try {
            Class<?> imgClass = XposedHelpers.findClass("android.hardware.input.InputManagerGlobal", mClassLoader);
            Object img = XposedHelpers.callStaticMethod(imgClass, "getInstance");
            if (img == null) return;
            long now = SystemClock.uptimeMillis();
            int flags = KeyEvent.FLAG_FROM_SYSTEM | KeyEvent.FLAG_VIRTUAL_HARD_KEY;
            KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK,
                    0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, InputDevice.SOURCE_KEYBOARD);
            KeyEvent up = new KeyEvent(now, now + 15, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK,
                    0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, InputDevice.SOURCE_KEYBOARD);
            try {
                XposedHelpers.callMethod(down, "setDisplayId", COVER_DISPLAY_ID);
                XposedHelpers.callMethod(up, "setDisplayId", COVER_DISPLAY_ID);
            } catch (Throwable ignored) {
            }
            XposedHelpers.callMethod(img, "injectInputEvent", down, 0);
            XposedHelpers.callMethod(img, "injectInputEvent", up, 0);
        } catch (Throwable ignored) {
        }
    }

    private static final class ChevronDownView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();

        ChevronDownView(Context context, float density) {
            super(context);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setColor(0xFFFFFFFF);
            mPaint.setStrokeWidth(Math.max(2.2f, 2.2f * density));
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            float padX = w * 0.16f;
            float padY = h * 0.20f;
            mPath.reset();
            mPath.moveTo(padX, padY);
            mPath.lineTo(w * 0.5f, h - padY);
            mPath.lineTo(w - padX, padY);
            canvas.drawPath(mPath, mPaint);
        }
    }
}
