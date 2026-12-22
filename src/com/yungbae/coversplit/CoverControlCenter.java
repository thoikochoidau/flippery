package com.yungbae.coversplit;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Native Cover Screen Control Center (SubScreenQuickPanel) layout fix + customization for Display 1.
 * - Unlocks all inner-screen QS tiles in SubscreenTilesInteractorImpl.
 * - Fixes elements collapsing into the status bar header (SubScreenQuickPanelHeader) and
 *   expands SubScreenQuickPanelRootView cleanly across Display 1 while respecting the camera cutout.
 * - Adds a clean Edit (pencil) icon in the header to customize spacing, grid (columns/rows/tile size),
 *   brightness/media visibility, and active cover tiles.
 */
public final class CoverControlCenter {
    private static final String TAG = "CoverSplit:CC: ";
    private static final String EDIT_BTN_TAG = "coversplit_cc_edit_btn";
    private static final String APP_BAR_TAG = "coversplit_cc_app_bar";
    private static final String BG_LAYER_TAG = "coversplit_cc_bg_layer";

    // Persistent customization keys in Settings.Secure
    static final String KEY_TOP_OFFSET_DP = "coversplit_cc_top_dp";
    static final String KEY_BRIGHT_GAP_DP = "coversplit_cc_bright_gap_dp";
    static final String KEY_COLUMNS = "coversplit_cc_cols";
    static final String KEY_ROWS = "coversplit_cc_rows";
    static final String KEY_TILE_SIZE_DP = "coversplit_cc_tile_dp";
    static final String KEY_SHOW_BRIGHTNESS = "coversplit_cc_show_bright";
    static final String KEY_SHOW_MEDIA = "coversplit_cc_show_media";
    static final String KEY_MEDIA_POS = "coversplit_cc_media_pos";             // 0=Top, 1=Mid, 2=Bottom
    static final String KEY_MEDIA_OFFSET_Y_DP = "coversplit_cc_media_offset_y"; // -40..+40
    static final String KEY_MEDIA_HEIGHT_DP = "coversplit_cc_media_height";     // 54..110
    static final String KEY_USER_EDITED_TILES = "coversplit_cc_user_tiles";

    // Swipe-left Notif / Swipe-right Control gesture
    static final String KEY_SWIPE_SPLIT = "coversplit_cc_swipe_split";
    static final String KEY_SWIPE_SPLIT_PCT = "coversplit_cc_split_pct";

    // Extended Button customization
    static final String KEY_TILE_SHAPE = "coversplit_cc_tile_shape";         // 0=Circle, 1=Squircle, 2=Rounded, 3=Square
    static final String KEY_ACTIVE_COLOR = "coversplit_cc_active_color";     // 0=White, 1=Blue, 2=Mint, 3=Amber, 4=Coral, 5=Violet
    static final String KEY_INACTIVE_STYLE = "coversplit_cc_inactive_style"; // 0=OLED Rim, 1=Dark Fill, 2=Glass, 3=Minimal
    static final String KEY_ICON_SCALE_PCT = "coversplit_cc_icon_scale_pct"; // 30..62
    static final String KEY_VGAP_DP = "coversplit_cc_vgap_dp";               // 6..28
    static final String KEY_HGAP_DP = "coversplit_cc_hgap_dp";               // 0=Auto, 6..28
    static final String KEY_RIM_WIDTH = "coversplit_cc_rim_width";           // 0..3

    // App Shortcut Buttons inside Control Center
    static final String KEY_APP_BUTTONS = "coversplit_cc_app_buttons";       // comma-separated pkg/cls or pkg
    static final String KEY_APP_POS = "coversplit_cc_app_pos";               // 0=Above tiles, 1=Below tiles, 2=Hidden
    static final String KEY_APP_SIZE_DP = "coversplit_cc_app_size_dp";       // 36..60
    static final String KEY_APP_COLS = "coversplit_cc_app_cols";             // 3..6
    static final String KEY_APP_STYLE = "coversplit_cc_app_style";           // 0=Circle, 1=Squircle, 2=Glass, 3=Plain
    static final String KEY_APP_LABELS = "coversplit_cc_app_labels";         // 0/1
    static final String KEY_APP_MONO = "coversplit_cc_app_mono";             // 0/1

    // Custom Control Center Panel Background
    static final String KEY_BG_STYLE = "coversplit_cc_bg_style";             // 0=Stock, 1=OLED, 2=Blur, 3=Tint, 4=Photo
    static final String KEY_BG_COLOR_IDX = "coversplit_cc_bg_color";         // 0..6
    static final String KEY_BG_ALPHA_PCT = "coversplit_cc_bg_alpha";         // 15..100
    static final String KEY_BG_BLUR_RADIUS = "coversplit_cc_bg_blur";        // 0..220
    static final String KEY_BG_PHOTO_PATH = "coversplit_cc_bg_photo";        // absolute file path

    static final String[] BG_STYLE_NAMES = new String[] {
            "Stock", "OLED", "Blur", "Tint", "Photo"
    };
    static final String[] MEDIA_POS_NAMES = new String[] {
            "Top", "Mid", "Bottom"
    };
    static final int[] BG_TINT_COLORS = new int[] {
            0xFF000000, // 0: Pure Black
            0xFF141820, // 1: Slate
            0xFF0D1B3E, // 2: Deep Navy
            0xFF0A2A22, // 3: Forest
            0xFF2D0E1B, // 4: Burgundy
            0xFF211238, // 5: Midnight Plum
            0xFF2B1C10  // 6: Espresso
    };

    static final int[] ACTIVE_BG_COLORS = new int[] {
            0xFFFFFFFF, // White
            0xFF387AFF, // Samsung Blue
            0xFF2EE6A6, // Mint
            0xFFFFB547, // Amber
            0xFFFF5E6C, // Coral
            0xFFA97BFF  // Violet
    };
    static final int[] ACTIVE_ICON_COLORS = new int[] {
            0xFF000000, // on White
            0xFFFFFFFF, // on Blue
            0xFF000000, // on Mint
            0xFF000000, // on Amber
            0xFFFFFFFF, // on Coral
            0xFFFFFFFF  // on Violet
    };
    static final String[] ACTIVE_COLOR_NAMES = new String[] {
            "White", "Blue", "Mint", "Amber", "Coral", "Violet"
    };

    // Sensible defaults tuned for Flip 5 Cover Screen (clears 42dp status bar cleanly)
    static final int DEF_TOP_OFFSET_DP = 64;
    static final int DEF_BRIGHT_GAP_DP = 14;
    static final int DEF_COLUMNS = 4;
    static final int DEF_ROWS = 2;
    static final int DEF_TILE_SIZE_DP = 60;
    static final boolean DEF_SHOW_BRIGHTNESS = true;
    static final boolean DEF_SHOW_MEDIA = true;
    static final int DEF_MEDIA_POS = 2;
    static final int DEF_MEDIA_OFFSET_Y_DP = 0;
    static final int DEF_MEDIA_HEIGHT_DP = 74;
    static final boolean DEF_SWIPE_SPLIT = true;
    static final int DEF_SWIPE_SPLIT_PCT = 50;
    static final int DEF_TILE_SHAPE = 0;
    static final int DEF_ACTIVE_COLOR = 0;
    static final int DEF_INACTIVE_STYLE = 0;
    static final int DEF_ICON_SCALE_PCT = 44;
    static final int DEF_VGAP_DP = 14;
    static final int DEF_HGAP_DP = 0;
    static final int DEF_RIM_WIDTH = 1;
    static final int DEF_APP_POS = 1;
    static final int DEF_APP_SIZE_DP = 46;
    static final int DEF_APP_COLS = 4;
    static final int DEF_APP_STYLE = 0;
    static final boolean DEF_APP_LABELS = true;
    static final boolean DEF_APP_MONO = false;
    static final int DEF_BG_STYLE = 1;
    static final int DEF_BG_COLOR_IDX = 0;
    static final int DEF_BG_ALPHA_PCT = 100;
    static final int DEF_BG_BLUR_RADIUS = 130;

    static final class Config {
        int topOffsetDp = DEF_TOP_OFFSET_DP;
        int brightGapDp = DEF_BRIGHT_GAP_DP;
        int columns = DEF_COLUMNS;
        int rows = DEF_ROWS;
        int tileSizeDp = DEF_TILE_SIZE_DP;
        boolean showBrightness = DEF_SHOW_BRIGHTNESS;
        boolean showMedia = DEF_SHOW_MEDIA;
        int mediaPos = DEF_MEDIA_POS;
        int mediaOffsetYDp = DEF_MEDIA_OFFSET_Y_DP;
        int mediaHeightDp = DEF_MEDIA_HEIGHT_DP;
        boolean swipeSplit = DEF_SWIPE_SPLIT;
        int swipeSplitPct = DEF_SWIPE_SPLIT_PCT;
        int tileShape = DEF_TILE_SHAPE;
        int activeColor = DEF_ACTIVE_COLOR;
        int inactiveStyle = DEF_INACTIVE_STYLE;
        int iconScalePct = DEF_ICON_SCALE_PCT;
        int vGapDp = DEF_VGAP_DP;
        int hGapDp = DEF_HGAP_DP;
        int rimWidth = DEF_RIM_WIDTH;
        int appPos = DEF_APP_POS;
        int appSizeDp = DEF_APP_SIZE_DP;
        int appCols = DEF_APP_COLS;
        int appStyle = DEF_APP_STYLE;
        boolean appLabels = DEF_APP_LABELS;
        boolean appMono = DEF_APP_MONO;
        int bgStyle = DEF_BG_STYLE;
        int bgColorIdx = DEF_BG_COLOR_IDX;
        int bgAlphaPct = DEF_BG_ALPHA_PCT;
        int bgBlurRadius = DEF_BG_BLUR_RADIUS;
        String bgPhotoPath = "";
    }

    static final class AppShortcutItem {
        final String key; // "pkg/cls"
        final String pkg;
        final String cls;
        final String label;
        final Drawable icon;

        AppShortcutItem(String key, String pkg, String cls, String label, Drawable icon) {
            this.key = key;
            this.pkg = pkg;
            this.cls = cls;
            this.label = label;
            this.icon = icon;
        }
    }

    private static volatile Config sCachedConfig = new Config();
    private static volatile long sLastConfigLoadMs = 0L;
    private static final float[] sCcSwipeDown = new float[2];
    private static boolean sCcSwipeArmed = false;

    // 60fps hand-strength spring bounce physics matching CoverNotificationShade
    private static ValueAnimator sPanelSpringAnim = null;
    private static float sLastExpFrac = 0f;
    private static long sLastExpNs = 0L;
    private static float sMeasuredDragVelPxPerSec = 0f;
    private static boolean sWasExpandedForSpring = false;

    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());
    private static volatile String sLastSyncedMainTiles = null;

    private static volatile WeakReference<Object> sWindowCtrlRef = new WeakReference<>(null);
    private static volatile WeakReference<ViewGroup> sParentLayoutRef = new WeakReference<>(null);
    private static volatile WeakReference<LinearLayout> sQsPanelRef = new WeakReference<>(null);
    private static volatile WeakReference<ViewGroup> sHeaderRef = new WeakReference<>(null);
    private static volatile ClassLoader sClassLoader;

    // Inverted OLED Monochrome QS tile tracking (ON = white button + black icon, OFF = black button + white icon)
    private static final Set<Class<?>> sHookedTileViewClasses =
            Collections.synchronizedSet(new HashSet<Class<?>>());
    private static final Set<Class<?>> sHookedIconViewClasses =
            Collections.synchronizedSet(new HashSet<Class<?>>());
    private static final WeakHashMap<View, Integer> sCoverTileStates = new WeakHashMap<>();
    private static final WeakHashMap<View, WeakReference<View>> sCoverIconToTile = new WeakHashMap<>();
    private static final WeakHashMap<TextView, Boolean> sScaledTextViews = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> sMediaListenersAttached = new WeakHashMap<>();
    private static Runnable sPendingMediaRestyle = null;

    // Custom Control Center background state & decoded photo cache
    private static volatile Method sSemSetBlurInfoMethod;
    private static volatile boolean sSemSetBlurInfoChecked = false;
    private static volatile boolean sBgCurrentlyCleared = true;
    private static volatile int sAppliedBgKey = 0;
    private static volatile boolean sCustomBgWasApplied = false;
    private static volatile Drawable sSavedStockRootBg = null;
    private static volatile boolean sSavedStockRootBgSet = false;
    private static volatile String sCachedBgPhotoPath = null;
    private static volatile Bitmap sCachedBgPhotoBmp = null;

    public static void installHooks(final ClassLoader cl) {
        sClassLoader = cl;

        // 1. Unlock ALL inner-screen QS tiles in Samsung's native SubscreenQSHost
        try {
            Class<?> subInteractorClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.qs.pipeline.domain.interactor.SubscreenTilesInteractorImpl", cl);
            if (subInteractorClass != null) {
                XposedBridge.hookAllMethods(subInteractorClass, "isUnsupportedTile", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(Boolean.FALSE);
                    }
                });
                XposedBridge.log(TAG + "Unlocked all native inner-screen QS tiles");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SubscreenTilesInteractorImpl: " + t);
        }

        // 2. Hook SubScreenQuickPanelWindowController for startup, expansion & root view height
        try {
            Class<?> qpWinCtrlClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.subscreen.SubScreenQuickPanelWindowController", cl);
            if (qpWinCtrlClass != null) {
                XposedBridge.hookAllConstructors(qpWinCtrlClass, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            sWindowCtrlRef = new WeakReference<>(param.thisObject);
                            Context ctx = (Context) XposedHelpers.getObjectField(param.thisObject, "mContext");
                            if (ctx != null) {
                                syncSubscreenTilesFromMain(ctx, false);
                                CoverHomeNavigator.ensureStarted(ctx, cl);
                                CoverNotificationShade.ensureStarted(ctx);
                                CoverForceRotate.ensureStarted(ctx);
                            }
                            clearQuickPanelOrientationLock(param.thisObject);
                            syncMaxExpandedHeight(param.thisObject);
                            fixRootViewHeightFromCtrl(param.thisObject);
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "SubScreenQuickPanelWindowController.<init> error: " + t);
                        }
                    }
                });

                XposedHelpers.findAndHookMethod(
                        qpWinCtrlClass,
                        "updatePanelExpansion",
                        float.class,
                        boolean.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    sWindowCtrlRef = new WeakReference<>(param.thisObject);
                                    clearQuickPanelOrientationLock(param.thisObject);
                                    syncMaxExpandedHeight(param.thisObject);
                                    boolean expanded = XposedHelpers.getBooleanField(param.thisObject, "mPanelExpanded");
                                    boolean fullyExpanded = false;
                                    try {
                                        fullyExpanded = XposedHelpers.getBooleanField(param.thisObject, "mPanelFullyExpanded");
                                    } catch (Throwable ignored2) {
                                    }
                                    boolean tracking = (param.args != null && param.args.length >= 2 && Boolean.TRUE.equals(param.args[1]));
                                    float rawExp = (param.args != null && param.args.length >= 1 && param.args[0] instanceof Float)
                                            ? (Float) param.args[0] : (expanded ? 1f : 0f);
                                    float expFrac = expanded ? 1f : 0f;
                                    try {
                                        Object efObj = XposedHelpers.getObjectField(param.thisObject, "mExpandedFraction");
                                        if (efObj instanceof Float) {
                                            expFrac = (Float) efObj;
                                        }
                                    } catch (Throwable ignored2) {
                                    }
                                    long nowNs = System.nanoTime();
                                    if (tracking) {
                                        cancelPanelSpring(false);
                                        if (sLastExpNs > 0L) {
                                            float dt = (nowNs - sLastExpNs) / 1_000_000_000f;
                                            if (dt > 0.002f && dt < 0.12f) {
                                                float dExp = rawExp - sLastExpFrac;
                                                // Convert expansion delta (either 0..1 frac or px) into px/s
                                                float pxDelta = (Math.abs(rawExp) <= 1.5f && Math.abs(sLastExpFrac) <= 1.5f)
                                                        ? dExp * 1000f : dExp;
                                                float instVel = pxDelta / dt;
                                                sMeasuredDragVelPxPerSec = sMeasuredDragVelPxPerSec * 0.45f + instVel * 0.55f;
                                            }
                                        }
                                        sLastExpFrac = rawExp;
                                        sLastExpNs = nowNs;
                                    }

                                    CoverHomeNavigator.setQuickPanelExpanded(expanded);
                                    if (!expanded || expFrac <= 0.01f) {
                                        sWasExpandedForSpring = false;
                                        sMeasuredDragVelPxPerSec = 0f;
                                        sLastExpNs = 0L;
                                        cancelPanelSpring(true);
                                        hidePanelBackgroundAndClearBlur();
                                        CoverControlCenterCustomizer.dismissIfOpen();
                                    } else {
                                        Context ctx = (Context) XposedHelpers.getObjectField(param.thisObject, "mContext");
                                        if (ctx != null) {
                                            syncPanelBackgroundWithExpansion(ctx, expFrac);
                                            syncSubscreenTilesFromMain(ctx, false);
                                        }
                                        applyAllLayoutAdjustments(false);
                                        if (fullyExpanded && !tracking && !sWasExpandedForSpring) {
                                            sWasExpandedForSpring = true;
                                            runPanelOpenSpring(ctx, sMeasuredDragVelPxPerSec);
                                        }
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        });

                XposedHelpers.findAndHookMethod(
                        qpWinCtrlClass,
                        "createPanelHeightAnimatorAndRun",
                        float.class,
                        boolean.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    boolean expanding = (param.args != null && param.args.length >= 2 && Boolean.TRUE.equals(param.args[1]));
                                    if (expanding) {
                                        Context ctx = (Context) XposedHelpers.getObjectField(param.thisObject, "mContext");
                                        sWasExpandedForSpring = true;
                                        float vel = sMeasuredDragVelPxPerSec;
                                        if (vel < 450f) vel = 1200f * getDensity(ctx);
                                        runPanelOpenSpring(ctx, vel);
                                    } else {
                                        sWasExpandedForSpring = false;
                                        cancelPanelSpring(true);
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        });

                XposedBridge.log(TAG + "Hooked SubScreenQuickPanelWindowController");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SubScreenQuickPanelWindowController: " + t);
        }

        // 2b. Hook SubScreenQuickPanelWindowController$2.onDisplayChanged & SubScreenQuickPanelRootView
        //     so stock 720px XML height & rotation dimens never shrink the Control Center back down
        try {
            Class<?> dispCbClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.subscreen.SubScreenQuickPanelWindowController$2", cl);
            if (dispCbClass != null) {
                XposedBridge.hookAllMethods(dispCbClass, "onDisplayChanged", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object outer = XposedHelpers.getObjectField(param.thisObject, "this$0");
                            if (outer != null) {
                                sWindowCtrlRef = new WeakReference<>(outer);
                                syncMaxExpandedHeight(outer);
                                fixRootViewHeightFromCtrl(outer);
                            }
                            applyAllLayoutAdjustments(false);
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } catch (Throwable ignored) {
        }

        try {
            Class<?> rootViewClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.subscreen.SubScreenQuickPanelRootView", cl);
            if (rootViewClass != null) {
                XC_MethodHook rootFillHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.thisObject instanceof View) {
                                View rv = (View) param.thisObject;
                                ensureFullScreenContainer(rv);
                                if (isPanelExpanded()) {
                                    applyPanelBackground(rv.getContext());
                                } else {
                                    hidePanelBackgroundAndClearBlur();
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                };
                XposedBridge.hookAllMethods(rootViewClass, "onFinishInflate", rootFillHook);
                XposedBridge.hookAllMethods(rootViewClass, "onAttachedToWindow", rootFillHook);
            }
        } catch (Throwable ignored) {
        }

        // 2c. Disable Samsung's SecCoverBlurController when custom OLED/background is active
        //     so stock Cover blur can NEVER get stuck after closing Control Center!
        try {
            Class<?> coverBlurClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.blur.SecCoverBlurController", cl);
            if (coverBlurClass != null) {
                XposedBridge.hookAllMethods(coverBlurClass, "applyBlur", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Context ctx = (Context) XposedHelpers.getObjectField(param.thisObject, "mContext");
                            Config cfg = ctx != null ? loadConfig(ctx) : null;
                            if (cfg == null || cfg.bgStyle != 0 || !isPanelExpanded()) {
                                Object rvObj = XposedHelpers.getObjectField(param.thisObject, "mRootView");
                                if (rvObj instanceof View) {
                                    setSemBlurInfoSafe((View) rvObj, null);
                                }
                                param.setResult(null);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + "Hooked SecCoverBlurController.applyBlur (zero stuck blur on close)");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SecCoverBlurController: " + t);
        }

        // 3. Hook SubScreenQuickPanelHeader to add a native-style Edit (Customize) icon
        try {
            Class<?> headerClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.phone.SubScreenQuickPanelHeader", cl);
            if (headerClass != null) {
                XposedHelpers.findAndHookMethod(headerClass, "onFinishInflate", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.thisObject instanceof ViewGroup) {
                                ViewGroup header = (ViewGroup) param.thisObject;
                                sHeaderRef = new WeakReference<>(header);
                                setupHeaderAndEditButton(header);
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "SubScreenQuickPanelHeader.onFinishInflate error: " + t);
                        }
                    }
                });
                XposedBridge.log(TAG + "Hooked SubScreenQuickPanelHeader");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SubScreenQuickPanelHeader: " + t);
        }

        // 4. Hook SubscreenParentLayout to fix root height, media panel position & visibility
        try {
            Class<?> parentClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.qp.SubscreenParentLayout", cl);
            if (parentClass != null) {
                XposedHelpers.findAndHookMethod(parentClass, "onFinishInflate", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.thisObject instanceof ViewGroup) {
                                ViewGroup parent = (ViewGroup) param.thisObject;
                                sParentLayoutRef = new WeakReference<>(parent);
                                sMainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        applyAllLayoutAdjustments(false);
                                    }
                                });
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "SubscreenParentLayout.onFinishInflate error: " + t);
                        }
                    }
                });

                XposedHelpers.findAndHookMethod(
                        parentClass,
                        "calculateYPos",
                        Resources.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                try {
                                    if (!(param.thisObject instanceof View)) return;
                                    View v = (View) param.thisObject;
                                    int y = computeMediaPanelY(v);
                                    if (y > 0) {
                                        param.setResult(Integer.valueOf(y));
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        });

                XposedHelpers.findAndHookMethod(
                        parentClass,
                        "calculateXPos",
                        Resources.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                try {
                                    if (!(param.thisObject instanceof View)) return;
                                    View v = (View) param.thisObject;
                                    int x = computeMediaPanelX(v);
                                    if (x >= 0) {
                                        param.setResult(Integer.valueOf(x));
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        });

                XposedBridge.hookAllMethods(parentClass, "onConfigurationChanged", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.thisObject instanceof ViewGroup) {
                                sParentLayoutRef = new WeakReference<>((ViewGroup) param.thisObject);
                                applyAllLayoutAdjustments(false);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });

                XposedBridge.log(TAG + "Hooked SubscreenParentLayout");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SubscreenParentLayout: " + t);
        }

        // 5. Hook SubroomQuickSettingsQSPanelBaseView to fix top clearance below status bar & spacing
        try {
            Class<?> qsPanelBaseClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.qp.SubroomQuickSettingsQSPanelBaseView", cl);
            if (qsPanelBaseClass != null) {
                XposedHelpers.findAndHookMethod(qsPanelBaseClass, "onFinishInflate", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.thisObject instanceof LinearLayout) {
                                sQsPanelRef = new WeakReference<>((LinearLayout) param.thisObject);
                                applyQsPanelLayout((LinearLayout) param.thisObject, false);
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "SubroomQuickSettingsQSPanelBaseView.onFinishInflate error: " + t);
                        }
                    }
                });

                XposedBridge.hookAllMethods(qsPanelBaseClass, "updateResources$1", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.thisObject instanceof LinearLayout) {
                                sQsPanelRef = new WeakReference<>((LinearLayout) param.thisObject);
                                applyQsPanelLayout((LinearLayout) param.thisObject, false);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });

                XposedBridge.hookAllMethods(qsPanelBaseClass, "onConfigurationChanged", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.thisObject instanceof LinearLayout) {
                                sQsPanelRef = new WeakReference<>((LinearLayout) param.thisObject);
                                applyAllLayoutAdjustments(false);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });

                XposedBridge.log(TAG + "Hooked SubroomQuickSettingsQSPanelBaseView");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SubroomQuickSettingsQSPanelBaseView: " + t);
        }

        // 6. Hook SubscreenTileLayout (updateResources, onMeasure, layoutTileRecords$1) so custom
        //    columns, rows, spacing & tile size are never overwritten by Samsung's hardcoded dimens
        try {
            Class<?> tileLayoutClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.qp.SubscreenTileLayout", cl);
            if (tileLayoutClass != null) {
                XposedHelpers.findAndHookMethod(tileLayoutClass, "updateResources", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.thisObject instanceof View) {
                                applyTileLayoutMetrics((View) param.thisObject);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });

                XposedHelpers.findAndHookMethod(
                        tileLayoutClass,
                        "onMeasure",
                        int.class,
                        int.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    if (param.thisObject instanceof ViewGroup) {
                                        enforceTileLayoutMeasure((ViewGroup) param.thisObject);
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        });

                XposedBridge.hookAllMethods(tileLayoutClass, "layoutTileRecords$1", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (param.thisObject instanceof View) {
                                applyTileLayoutMetrics((View) param.thisObject);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });

                // Replace Samsung's no-op SubscreenTileLayout$1 long-click listener with true
                // inner-screen behavior: holding any QS tile opens its native Settings screen on Display 1.
                XposedBridge.hookAllMethods(tileLayoutClass, "addTile", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args == null || param.args.length < 1 || param.args[0] == null) return;
                            attachTileLongClick(param.args[0]);
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "addTile long-click attach error: " + t);
                        }
                    }
                });

                XposedBridge.log(TAG + "Hooked SubscreenTileLayout (updateResources/onMeasure/layout/longClick)");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SubscreenTileLayout: " + t);
        }

        // 7. Hook SubScreenQSEventHandler:
        //    (a) Never steal touches while CoverControlCenterCustomizer is open (fixes scrolling!)
        //    (b) Split top-edge swipe down: RIGHT half opens Control Center, LEFT half opens Notifications!
        try {
            Class<?> qsHandlerClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.subscreen.SubScreenQSEventHandler", cl);
            if (qsHandlerClass != null) {
                XC_MethodHook customizerTouchGuard = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (CoverControlCenterCustomizer.isOpen() || CoverSpotlight.isOpen()) {
                            param.setResult(Boolean.FALSE);
                        }
                    }
                };
                XposedBridge.hookAllMethods(qsHandlerClass, "onInterceptTouchEvent", customizerTouchGuard);
                XposedBridge.hookAllMethods(qsHandlerClass, "onTouchEvent", customizerTouchGuard);
                XposedBridge.hookAllMethods(qsHandlerClass, "onCommonTouchEvent", customizerTouchGuard);

                // Samsung's own gesture monitor. The old split hooked a two-line private method that the
                // compiler folds into its caller, so it was often skipped and both panels raced for the
                // same finger. Here the whole swipe is refused at the door when it is not Samsung's.
                XposedBridge.hookAllMethods(qsHandlerClass, "handleTouchEvent", new XC_MethodHook() {
                    private boolean mRefused;

                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            MotionEvent ev = (MotionEvent) param.args[0];
                            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                                mRefused = belongsElsewhere(param.thisObject, ev.getX());
                                // Samsung opens this panel only when upright; let it open in any rotation.
                                XposedHelpers.setBooleanField(param.thisObject, "mIsRotation0", true);
                            }
                            if (mRefused) param.setResult(Boolean.FALSE);
                        } catch (Throwable ignored) {
                        }
                    }
                });

                XposedBridge.log(TAG + "Hooked SubScreenQSEventHandler (customizer scroll guard + right-half QS split)");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SubScreenQSEventHandler: " + t);
        }

        // Belt-and-suspenders: never let SubScreenQuickPanelWindowView intercept touches while Customizer is open
        // + Swipe RIGHT from left edge / header while Control Center is open -> switch smoothly to Notifications!
        try {
            Class<?> winViewClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.subscreen.SubScreenQuickPanelWindowView", cl);
            if (winViewClass != null) {
                XposedBridge.hookAllMethods(winViewClass, "onInterceptTouchEvent", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (CoverControlCenterCustomizer.isOpen() || CoverSpotlight.isOpen()) {
                            param.setResult(Boolean.FALSE);
                        }
                    }
                });
                XposedBridge.hookAllMethods(winViewClass, "dispatchTouchEvent", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (CoverControlCenterCustomizer.isOpen() || CoverSpotlight.isOpen()) return;
                            if (!(param.thisObject instanceof View)) return;
                            if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof MotionEvent)) return;
                            View winView = (View) param.thisObject;
                            Context ctx = winView.getContext();
                            if (!isSwipeSplitEnabled(ctx) || !isPanelExpanded()) return;
                            MotionEvent ev = (MotionEvent) param.args[0];
                            int act = ev.getActionMasked();
                            float d = getDensity(ctx);
                            int w = winView.getWidth() > 0 ? winView.getWidth() : 1040;
                            if (act == MotionEvent.ACTION_DOWN) {
                                sCcSwipeDown[0] = ev.getRawX();
                                sCcSwipeDown[1] = ev.getRawY();
                                // Arm swipe-right switch from top header zone OR left edge (doesn't clash with tile paging!)
                                sCcSwipeArmed = (sCcSwipeDown[1] <= d * 80f) || (sCcSwipeDown[0] <= w * 0.24f);
                            } else if (act == MotionEvent.ACTION_MOVE && sCcSwipeArmed) {
                                float dx = ev.getRawX() - sCcSwipeDown[0];
                                float dy = ev.getRawY() - sCcSwipeDown[1];
                                if (Math.abs(dy) > d * 42f && Math.abs(dy) > Math.abs(dx)) {
                                    sCcSwipeArmed = false;
                                } else if (dx > d * 64f && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                                    sCcSwipeArmed = false;
                                    collapseSubscreenPanel();
                                    CoverNotificationShade.openFromExternal();
                                    param.setResult(Boolean.TRUE);
                                }
                            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                                sCcSwipeArmed = false;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } catch (Throwable ignored) {
        }

        // 8. Fix Auto-Rotate (SRotationLockTile) for Cover Display (Display 1):
        //    Stock RotationLockControllerImpl only calls freezeRotation/thawRotation for Display 0,
        //    leaving Display 1 permanently USER_ROTATION_LOCKED. Sync Display 1 via IWindowManager
        //    and update CoverHomeNavigator's orientation policy so auto-rotate works even if a
        //    lower-layer overlay sets SCREEN_ORIENTATION_LOCKED.
        //    NOTE: R8 reorders parameters on One UI (e.g. setRotationLocked(String, boolean),
        //    setRotationLockedAtAngle(int, String, boolean)), so scan param.args by type!
        try {
            Class<?> rotCtrlClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.policy.RotationLockControllerImpl", cl);
            if (rotCtrlClass != null) {
                XC_MethodHook rotSyncHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args == null || param.args.length == 0) return;
                            Boolean lockedObj = null;
                            int angle = -1;
                            for (Object arg : param.args) {
                                if (arg instanceof Boolean && lockedObj == null) {
                                    lockedObj = (Boolean) arg;
                                } else if (arg instanceof Integer) {
                                    angle = (Integer) arg;
                                }
                            }
                            if (lockedObj != null) {
                                syncCoverDisplayRotationLock(lockedObj, angle);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                };
                XposedBridge.hookAllMethods(rotCtrlClass, "setRotationLocked", rotSyncHook);
                XposedBridge.hookAllMethods(rotCtrlClass, "setRotationLockedAtAngle", rotSyncHook);
                XposedBridge.log(TAG + "Hooked RotationLockControllerImpl -> sync Display 1 auto-rotate");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking RotationLockControllerImpl: " + t);
        }

        // 9. Hook QSMediaCornerRoundedView & SecMediaControlPanel so Display 1 Control Center media
        //    never clips left/right with Samsung's 34dp pill path, stale 212dp mWidth/mRect, or tints album art.
        try {
            Class<?> mediaCardClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.media.QSMediaCornerRoundedView", cl);
            if (mediaCardClass != null) {
                XC_MethodHook mediaAttachHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (!(param.thisObject instanceof View)) return;
                            View card = (View) param.thisObject;
                            ViewGroup parent = sParentLayoutRef.get();
                            if (parent != null && isDescendantOf(card, parent)) {
                                neutralizeCoverMediaCornerClip(card, card.getContext(), dp(card.getContext(), 20));
                                scheduleMediaRestyle(parent);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                };
                XposedBridge.hookAllMethods(mediaCardClass, "onAttachedToWindow", mediaAttachHook);
                XposedBridge.hookAllMethods(mediaCardClass, "onVisibilityChanged", mediaAttachHook);
                XposedBridge.hookAllMethods(mediaCardClass, "onSizeChanged", mediaAttachHook);
                XposedBridge.hookAllMethods(mediaCardClass, "setClipBounds", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (!(param.thisObject instanceof View)) return;
                            View card = (View) param.thisObject;
                            ViewGroup parent = sParentLayoutRef.get();
                            if (parent != null && isDescendantOf(card, parent)) {
                                if (param.args != null && param.args.length >= 1) {
                                    param.args[0] = null;
                                }
                                neutralizeCoverMediaCornerClip(card, card.getContext(), dp(card.getContext(), 20));
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + "Hooked QSMediaCornerRoundedView for live cover media art & clip fix");
            }
        } catch (Throwable ignored) {
        }

        try {
            Class<?> mediaCtrlClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.media.SecMediaControlPanel", cl);
            if (mediaCtrlClass != null) {
                XposedBridge.hookAllMethods(mediaCtrlClass, "updateWidth", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object mType = XposedHelpers.getObjectField(param.thisObject, "mType");
                            if (mType == null) return;
                            Object isCoverQs = XposedHelpers.callMethod(mType, "getSupportCoverQuickPanelMedia");
                            if (Boolean.TRUE.equals(isCoverQs)) {
                                ViewGroup parent = sParentLayoutRef.get();
                                if (parent != null) {
                                    Context pCtx = parent.getContext();
                                    LayoutMetrics lm = computeLayoutMetrics(pCtx, loadConfig(pCtx), parent);
                                    if (lm.mediaW > 0) {
                                        XposedHelpers.setIntField(param.thisObject, "mWidth", lm.mediaW);
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + "Hooked SecMediaControlPanel.updateWidth for full cover media width");
            }
        } catch (Throwable ignored) {
        }
    }

    static Config loadConfig(Context ctx) {
        Config cfg = new Config();
        if (ctx == null) return cfg;
        try {
            ContentResolver cr = ctx.getContentResolver();
            cfg.topOffsetDp = clamp(Settings.Secure.getInt(cr, KEY_TOP_OFFSET_DP, DEF_TOP_OFFSET_DP), 48, 120);
            cfg.brightGapDp = clamp(Settings.Secure.getInt(cr, KEY_BRIGHT_GAP_DP, DEF_BRIGHT_GAP_DP), 4, 48);
            cfg.columns = clamp(Settings.Secure.getInt(cr, KEY_COLUMNS, DEF_COLUMNS), 3, 5);
            cfg.rows = clamp(Settings.Secure.getInt(cr, KEY_ROWS, DEF_ROWS), 2, 3);
            cfg.tileSizeDp = clamp(Settings.Secure.getInt(cr, KEY_TILE_SIZE_DP, DEF_TILE_SIZE_DP), 46, 74);
            cfg.showBrightness = Settings.Secure.getInt(cr, KEY_SHOW_BRIGHTNESS, DEF_SHOW_BRIGHTNESS ? 1 : 0) != 0;
            cfg.showMedia = Settings.Secure.getInt(cr, KEY_SHOW_MEDIA, DEF_SHOW_MEDIA ? 1 : 0) != 0;
            cfg.mediaPos = clamp(Settings.Secure.getInt(cr, KEY_MEDIA_POS, DEF_MEDIA_POS), 0, 2);
            cfg.mediaOffsetYDp = clamp(Settings.Secure.getInt(cr, KEY_MEDIA_OFFSET_Y_DP, DEF_MEDIA_OFFSET_Y_DP), -40, 40);
            cfg.mediaHeightDp = clamp(Settings.Secure.getInt(cr, KEY_MEDIA_HEIGHT_DP, DEF_MEDIA_HEIGHT_DP), 54, 110);
            cfg.swipeSplit = Settings.Secure.getInt(cr, KEY_SWIPE_SPLIT, DEF_SWIPE_SPLIT ? 1 : 0) != 0;
            cfg.swipeSplitPct = clamp(Settings.Secure.getInt(cr, KEY_SWIPE_SPLIT_PCT, DEF_SWIPE_SPLIT_PCT), 25, 75);
            cfg.tileShape = clamp(Settings.Secure.getInt(cr, KEY_TILE_SHAPE, DEF_TILE_SHAPE), 0, 3);
            cfg.activeColor = clamp(Settings.Secure.getInt(cr, KEY_ACTIVE_COLOR, DEF_ACTIVE_COLOR), 0, ACTIVE_BG_COLORS.length - 1);
            cfg.inactiveStyle = clamp(Settings.Secure.getInt(cr, KEY_INACTIVE_STYLE, DEF_INACTIVE_STYLE), 0, 3);
            cfg.iconScalePct = clamp(Settings.Secure.getInt(cr, KEY_ICON_SCALE_PCT, DEF_ICON_SCALE_PCT), 30, 62);
            cfg.vGapDp = clamp(Settings.Secure.getInt(cr, KEY_VGAP_DP, DEF_VGAP_DP), 6, 28);
            cfg.hGapDp = clamp(Settings.Secure.getInt(cr, KEY_HGAP_DP, DEF_HGAP_DP), 0, 28);
            cfg.rimWidth = clamp(Settings.Secure.getInt(cr, KEY_RIM_WIDTH, DEF_RIM_WIDTH), 0, 3);
            cfg.appPos = clamp(Settings.Secure.getInt(cr, KEY_APP_POS, DEF_APP_POS), 0, 2);
            cfg.appSizeDp = clamp(Settings.Secure.getInt(cr, KEY_APP_SIZE_DP, DEF_APP_SIZE_DP), 36, 60);
            cfg.appCols = clamp(Settings.Secure.getInt(cr, KEY_APP_COLS, DEF_APP_COLS), 3, 6);
            cfg.appStyle = clamp(Settings.Secure.getInt(cr, KEY_APP_STYLE, DEF_APP_STYLE), 0, 3);
            cfg.appLabels = Settings.Secure.getInt(cr, KEY_APP_LABELS, DEF_APP_LABELS ? 1 : 0) != 0;
            cfg.appMono = Settings.Secure.getInt(cr, KEY_APP_MONO, DEF_APP_MONO ? 1 : 0) != 0;
            cfg.bgStyle = clamp(Settings.Secure.getInt(cr, KEY_BG_STYLE, DEF_BG_STYLE), 0, 4);
            cfg.bgColorIdx = clamp(Settings.Secure.getInt(cr, KEY_BG_COLOR_IDX, DEF_BG_COLOR_IDX), 0, BG_TINT_COLORS.length - 1);
            cfg.bgAlphaPct = clamp(Settings.Secure.getInt(cr, KEY_BG_ALPHA_PCT, DEF_BG_ALPHA_PCT), 15, 100);
            cfg.bgBlurRadius = clamp(Settings.Secure.getInt(cr, KEY_BG_BLUR_RADIUS, DEF_BG_BLUR_RADIUS), 0, 220);
            String photo = Settings.Secure.getString(cr, KEY_BG_PHOTO_PATH);
            cfg.bgPhotoPath = photo != null ? photo : "";
        } catch (Throwable ignored) {
        }
        sCachedConfig = cfg;
        sLastConfigLoadMs = System.currentTimeMillis();
        return cfg;
    }

    static Config getConfigCached(Context ctx) {
        long now = System.currentTimeMillis();
        if (ctx != null && (now - sLastConfigLoadMs > 800L)) {
            return loadConfig(ctx);
        }
        return sCachedConfig;
    }

    static boolean isSwipeSplitEnabled(Context ctx) {
        return getConfigCached(ctx).swipeSplit;
    }

    static int getSwipeSplitPct(Context ctx) {
        return getConfigCached(ctx).swipeSplitPct;
    }

    static void saveConfig(Context ctx, Config cfg) {
        if (ctx == null || cfg == null) return;
        try {
            ContentResolver cr = ctx.getContentResolver();
            Settings.Secure.putInt(cr, KEY_TOP_OFFSET_DP, clamp(cfg.topOffsetDp, 48, 120));
            Settings.Secure.putInt(cr, KEY_BRIGHT_GAP_DP, clamp(cfg.brightGapDp, 4, 48));
            Settings.Secure.putInt(cr, KEY_COLUMNS, clamp(cfg.columns, 3, 5));
            Settings.Secure.putInt(cr, KEY_ROWS, clamp(cfg.rows, 2, 3));
            Settings.Secure.putInt(cr, KEY_TILE_SIZE_DP, clamp(cfg.tileSizeDp, 46, 74));
            Settings.Secure.putInt(cr, KEY_SHOW_BRIGHTNESS, cfg.showBrightness ? 1 : 0);
            Settings.Secure.putInt(cr, KEY_SHOW_MEDIA, cfg.showMedia ? 1 : 0);
            Settings.Secure.putInt(cr, KEY_MEDIA_POS, clamp(cfg.mediaPos, 0, 2));
            Settings.Secure.putInt(cr, KEY_MEDIA_OFFSET_Y_DP, clamp(cfg.mediaOffsetYDp, -40, 40));
            Settings.Secure.putInt(cr, KEY_MEDIA_HEIGHT_DP, clamp(cfg.mediaHeightDp, 54, 110));
            Settings.Secure.putInt(cr, KEY_SWIPE_SPLIT, cfg.swipeSplit ? 1 : 0);
            Settings.Secure.putInt(cr, KEY_SWIPE_SPLIT_PCT, clamp(cfg.swipeSplitPct, 25, 75));
            Settings.Secure.putInt(cr, KEY_TILE_SHAPE, clamp(cfg.tileShape, 0, 3));
            Settings.Secure.putInt(cr, KEY_ACTIVE_COLOR, clamp(cfg.activeColor, 0, ACTIVE_BG_COLORS.length - 1));
            Settings.Secure.putInt(cr, KEY_INACTIVE_STYLE, clamp(cfg.inactiveStyle, 0, 3));
            Settings.Secure.putInt(cr, KEY_ICON_SCALE_PCT, clamp(cfg.iconScalePct, 30, 62));
            Settings.Secure.putInt(cr, KEY_VGAP_DP, clamp(cfg.vGapDp, 6, 28));
            Settings.Secure.putInt(cr, KEY_HGAP_DP, clamp(cfg.hGapDp, 0, 28));
            Settings.Secure.putInt(cr, KEY_RIM_WIDTH, clamp(cfg.rimWidth, 0, 3));
            Settings.Secure.putInt(cr, KEY_APP_POS, clamp(cfg.appPos, 0, 2));
            Settings.Secure.putInt(cr, KEY_APP_SIZE_DP, clamp(cfg.appSizeDp, 36, 60));
            Settings.Secure.putInt(cr, KEY_APP_COLS, clamp(cfg.appCols, 3, 6));
            Settings.Secure.putInt(cr, KEY_APP_STYLE, clamp(cfg.appStyle, 0, 3));
            Settings.Secure.putInt(cr, KEY_APP_LABELS, cfg.appLabels ? 1 : 0);
            Settings.Secure.putInt(cr, KEY_APP_MONO, cfg.appMono ? 1 : 0);
            Settings.Secure.putInt(cr, KEY_BG_STYLE, clamp(cfg.bgStyle, 0, 4));
            Settings.Secure.putInt(cr, KEY_BG_COLOR_IDX, clamp(cfg.bgColorIdx, 0, BG_TINT_COLORS.length - 1));
            Settings.Secure.putInt(cr, KEY_BG_ALPHA_PCT, clamp(cfg.bgAlphaPct, 15, 100));
            Settings.Secure.putInt(cr, KEY_BG_BLUR_RADIUS, clamp(cfg.bgBlurRadius, 0, 220));
            Settings.Secure.putString(cr, KEY_BG_PHOTO_PATH, cfg.bgPhotoPath != null ? cfg.bgPhotoPath : "");
            sCachedConfig = cfg;
            sLastConfigLoadMs = System.currentTimeMillis();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "saveConfig error: " + t);
        }
    }

    static List<String> getAppButtonKeys(Context ctx) {
        return getSpecList(ctx, KEY_APP_BUTTONS);
    }

    static void saveAppButtonKeys(Context ctx, List<String> keys) {
        if (ctx == null) return;
        try {
            StringBuilder sb = new StringBuilder();
            if (keys != null) {
                for (String k : keys) {
                    if (k == null || k.trim().isEmpty()) continue;
                    if (sb.length() > 0) sb.append(',');
                    sb.append(k.trim());
                }
            }
            Settings.Secure.putString(ctx.getContentResolver(), KEY_APP_BUTTONS, sb.toString());
            applyAllLayoutAdjustments(false);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "saveAppButtonKeys error: " + t);
        }
    }

    static List<AppShortcutItem> loadAllLaunchableApps(Context ctx) {
        List<AppShortcutItem> out = new ArrayList<>();
        if (ctx == null) return out;
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> ris = pm.queryIntentActivities(main, 0);
            if (ris == null) return out;
            Set<String> seen = new HashSet<>();
            for (ResolveInfo ri : ris) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                String cls = ri.activityInfo.name;
                if (TextUtils.isEmpty(pkg) || TextUtils.isEmpty(cls)) continue;
                String key = pkg + "/" + cls;
                if (!seen.add(key)) continue;
                CharSequence lblCs = null;
                try {
                    lblCs = ri.loadLabel(pm);
                } catch (Throwable ignored) {
                }
                String label = !TextUtils.isEmpty(lblCs) ? lblCs.toString() : pkg;
                Drawable icon = null;
                try {
                    icon = ri.loadIcon(pm);
                } catch (Throwable ignored) {
                }
                out.add(new AppShortcutItem(key, pkg, cls, label, icon));
            }
            Collections.sort(out, new java.util.Comparator<AppShortcutItem>() {
                @Override
                public int compare(AppShortcutItem a, AppShortcutItem b) {
                    return a.label.compareToIgnoreCase(b.label);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "loadAllLaunchableApps error: " + t);
        }
        return out;
    }

    static AppShortcutItem resolveAppShortcut(Context ctx, String key) {
        if (ctx == null || TextUtils.isEmpty(key)) return null;
        try {
            PackageManager pm = ctx.getPackageManager();
            String pkg = key;
            String cls = null;
            int slash = key.indexOf('/');
            if (slash > 0 && slash < key.length() - 1) {
                pkg = key.substring(0, slash);
                cls = key.substring(slash + 1);
            }
            Intent intent;
            if (cls != null) {
                intent = new Intent(Intent.ACTION_MAIN);
                intent.addCategory(Intent.CATEGORY_LAUNCHER);
                intent.setComponent(new ComponentName(pkg, cls));
            } else {
                intent = pm.getLaunchIntentForPackage(pkg);
            }
            if (intent == null) return null;
            ResolveInfo ri = pm.resolveActivity(intent, 0);
            String label = pkg;
            Drawable icon = null;
            if (ri != null) {
                CharSequence l = ri.loadLabel(pm);
                if (!TextUtils.isEmpty(l)) label = l.toString();
                icon = ri.loadIcon(pm);
                if (cls == null && ri.activityInfo != null) {
                    cls = ri.activityInfo.name;
                }
            } else {
                icon = pm.getApplicationIcon(pkg);
                CharSequence l = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
                if (!TextUtils.isEmpty(l)) label = l.toString();
            }
            return new AppShortcutItem(key, pkg, cls != null ? cls : "", label, icon);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static void launchAppShortcutOnCover(Context ctx, String key) {
        if (ctx == null || TextUtils.isEmpty(key)) return;
        CoverControlCenterCustomizer.dismissIfOpen();
        collapseSubscreenPanel();
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent intent = null;
            int slash = key.indexOf('/');
            if (slash > 0 && slash < key.length() - 1) {
                String pkg = key.substring(0, slash);
                String cls = key.substring(slash + 1);
                intent = new Intent(Intent.ACTION_MAIN);
                intent.addCategory(Intent.CATEGORY_LAUNCHER);
                intent.setComponent(new ComponentName(pkg, cls));
            } else {
                intent = pm.getLaunchIntentForPackage(key);
            }
            if (intent != null) {
                launchIntentOnCoverDisplay(ctx, intent);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "launchAppShortcutOnCover error: " + t);
        }
    }

    static void resetConfig(Context ctx) {
        saveConfig(ctx, new Config());
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    static float getDensity(Context ctx) {
        try {
            if (ctx != null && ctx.getResources() != null && ctx.getResources().getDisplayMetrics() != null) {
                float d = ctx.getResources().getDisplayMetrics().density;
                if (d > 0f) return d;
            }
        } catch (Throwable ignored) {
        }
        return 2.0f;
    }

    private static int dp(Context ctx, float v) {
        return Math.round(v * getDensity(ctx));
    }

    /**
     * Mirrors inner screen's sysui_qs_tiles to sysui_sub_qs_tiles unless the user has
     * manually customized their cover tiles (or force==true).
     */
    public static void syncSubscreenTilesFromMain(Context ctx, boolean force) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            if (!force && Settings.Secure.getInt(cr, KEY_USER_EDITED_TILES, 0) != 0) {
                return;
            }
            String mainTiles = Settings.Secure.getString(cr, "sysui_qs_tiles");
            if (TextUtils.isEmpty(mainTiles)) return;
            if (!force && mainTiles.equals(sLastSyncedMainTiles)) return;

            String subTiles = Settings.Secure.getString(cr, "sysui_sub_qs_tiles");
            Set<String> ordered = new LinkedHashSet<>();
            for (String spec : mainTiles.split(",")) {
                String trimmed = spec.trim();
                if (!trimmed.isEmpty() && !trimmed.contains("DesktopModeTile")) {
                    ordered.add(trimmed);
                }
            }

            StringBuilder sb = new StringBuilder();
            for (String s : ordered) {
                if (sb.length() > 0) sb.append(',');
                sb.append(s);
            }
            String synced = sb.toString();
            if (!synced.equals(subTiles)) {
                Settings.Secure.putString(cr, "sysui_sub_qs_tiles", synced);
                XposedBridge.log(TAG + "Mirrored " + ordered.size() + " inner QS tiles to sysui_sub_qs_tiles");
            }
            if (force) {
                Settings.Secure.putInt(cr, KEY_USER_EDITED_TILES, 0);
            }
            sLastSyncedMainTiles = mainTiles;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "syncSubscreenTilesFromMain error: " + t);
        }
    }

    static void saveCustomSubTiles(Context ctx, List<String> specs) {
        if (ctx == null || specs == null || specs.isEmpty()) return;
        try {
            StringBuilder sb = new StringBuilder();
            for (String s : specs) {
                if (s == null || s.trim().isEmpty()) continue;
                if (sb.length() > 0) sb.append(',');
                sb.append(s.trim());
            }
            ContentResolver cr = ctx.getContentResolver();
            Settings.Secure.putInt(cr, KEY_USER_EDITED_TILES, 1);
            Settings.Secure.putString(cr, "sysui_sub_qs_tiles", sb.toString());
        } catch (Throwable t) {
            XposedBridge.log(TAG + "saveCustomSubTiles error: " + t);
        }
    }

    static void launchNativeTileReorder(Context ctx) {
        if (ctx == null || sClassLoader == null) return;
        try {
            Class<?> depClass = XposedHelpers.findClass("com.android.systemui.Dependency", sClassLoader);
            Class<?> utilClass = XposedHelpers.findClass("com.android.systemui.qp.util.SubscreenUtil", sClassLoader);
            java.lang.reflect.Field f = depClass.getDeclaredField("sDependency");
            f.setAccessible(true);
            Object dep = f.get(null);
            Object util = XposedHelpers.callMethod(dep, "getDependencyInner", utilClass);
            if (util != null) {
                XposedHelpers.callMethod(util, "startActivity", ctx,
                        "com.android.systemui.qp.customize.SubscreenCustomizerActivity");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "launchNativeTileReorder error: " + t);
        }
    }

    private static void attachTileLongClick(final Object tileRecord) {
        if (tileRecord == null) return;
        final Object tile;
        final Object tileView;
        try {
            tile = XposedHelpers.getObjectField(tileRecord, "tile");
            tileView = XposedHelpers.getObjectField(tileRecord, "tileView");
        } catch (Throwable ignored) {
            return;
        }
        if (tile == null || tileView == null) return;

        View.OnLongClickListener listener = new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                handleTileLongClick(v, tile);
                return true;
            }
        };

        try {
            Object icon = XposedHelpers.callMethod(tileView, "getIcon");
            if (icon instanceof View) {
                ((View) icon).setLongClickable(true);
                ((View) icon).setOnLongClickListener(listener);
            }
        } catch (Throwable ignored) {
        }
        try {
            Object iconFrame = XposedHelpers.getObjectField(tileView, "mIconFrame");
            if (iconFrame instanceof View) {
                ((View) iconFrame).setLongClickable(true);
                ((View) iconFrame).setOnLongClickListener(listener);
            }
        } catch (Throwable ignored) {
        }
        if (tileView instanceof View) {
            ((View) tileView).setLongClickable(true);
            ((View) tileView).setOnLongClickListener(listener);
            registerAndStyleMonochromeTile((View) tileView, tile);
        }
    }

    private static void registerAndStyleMonochromeTile(final View tileView, Object tile) {
        if (tileView == null) return;
        int initState = 1;
        try {
            Object stObj = XposedHelpers.callMethod(tile, "getState");
            if (stObj != null) {
                initState = XposedHelpers.getIntField(stObj, "state");
            }
        } catch (Throwable ignored) {
        }
        sCoverTileStates.put(tileView, Integer.valueOf(initState));
        hookTileViewClassForMonochrome(tileView.getClass());

        try {
            Object iconObj = null;
            try {
                iconObj = XposedHelpers.getObjectField(tileView, "mIcon");
            } catch (Throwable ignored) {
            }
            if (!(iconObj instanceof View)) {
                try {
                    iconObj = XposedHelpers.callMethod(tileView, "getIcon");
                } catch (Throwable ignored) {
                }
            }
            if (iconObj instanceof View) {
                View iconView = (View) iconObj;
                sCoverIconToTile.put(iconView, new WeakReference<>(tileView));
                hookIconViewClassForMonochrome(iconView.getClass());
            }
        } catch (Throwable ignored) {
        }

        final int stFinal = initState;
        applyInvertedMonochromeTile(tileView, stFinal);
        tileView.post(new Runnable() {
            @Override
            public void run() {
                Integer cur = sCoverTileStates.get(tileView);
                applyInvertedMonochromeTile(tileView, cur != null ? cur : stFinal);
            }
        });
    }

    private static void hookTileViewClassForMonochrome(Class<?> cls) {
        if (cls == null || !sHookedTileViewClasses.add(cls)) return;
        XC_MethodHook stateHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    if (!(param.thisObject instanceof View)) return;
                    final View tv = (View) param.thisObject;
                    if (!sCoverTileStates.containsKey(tv)) return;
                    if (param.args == null || param.args.length < 1 || param.args[0] == null) return;
                    final int st = XposedHelpers.getIntField(param.args[0], "state");
                    sCoverTileStates.put(tv, Integer.valueOf(st));
                    applyInvertedMonochromeTile(tv, st);
                    // Re-apply next frame too in case Samsung's tile state animator re-tints mBg/mIcon
                    tv.post(new Runnable() {
                        @Override
                        public void run() {
                            Integer latest = sCoverTileStates.get(tv);
                            if (latest != null) {
                                applyInvertedMonochromeTile(tv, latest);
                            }
                        }
                    });
                } catch (Throwable ignored) {
                }
            }
        };
        try {
            XposedBridge.hookAllMethods(cls, "handleStateChanged", stateHook);
        } catch (Throwable ignored) {
        }
        try {
            XposedBridge.hookAllMethods(cls, "onStateChanged", stateHook);
        } catch (Throwable ignored) {
        }
    }

    private static void hookIconViewClassForMonochrome(Class<?> cls) {
        if (cls == null || !sHookedIconViewClasses.add(cls)) return;
        XC_MethodHook iconHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    if (!(param.thisObject instanceof View)) return;
                    View iconView = (View) param.thisObject;
                    WeakReference<View> ref = sCoverIconToTile.get(iconView);
                    View tv = ref != null ? ref.get() : null;
                    if (tv == null) return;
                    Integer st = sCoverTileStates.get(tv);
                    if (st != null) {
                        Config cfg = getConfigCached(iconView.getContext());
                        int activeIcon = ACTIVE_ICON_COLORS[clamp(cfg.activeColor, 0, ACTIVE_ICON_COLORS.length - 1)];
                        tintIconSubtree(iconView, st == 2 ? activeIcon : (st == 0 ? 0x88FFFFFF : Color.WHITE));
                    }
                } catch (Throwable ignored) {
                }
            }
        };
        try {
            XposedBridge.hookAllMethods(cls, "setIcon", iconHook);
        } catch (Throwable ignored) {
        }
        try {
            XposedBridge.hookAllMethods(cls, "updateIcon", iconHook);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Customizable OLED styling for Cover Control Center QS tiles (shape, active accent, inactive surface, rim).
     */
    private static void applyInvertedMonochromeTile(View tileView, int state) {
        if (tileView == null) return;
        Context ctx = tileView.getContext();
        Config cfg = getConfigCached(ctx);
        boolean active = (state == 2);
        int colorIdx = clamp(cfg.activeColor, 0, ACTIVE_BG_COLORS.length - 1);
        int activeBg = ACTIVE_BG_COLORS[colorIdx];
        int activeIcon = ACTIVE_ICON_COLORS[colorIdx];
        int iconColor = active ? activeIcon : (state == 0 ? 0x88FFFFFF : Color.WHITE);

        // 1. Style button background (mBg) with user's chosen shape, active color, inactive surface & rim
        try {
            View bg = null;
            try {
                Object o = XposedHelpers.getObjectField(tileView, "mBg");
                if (o instanceof View) bg = (View) o;
            } catch (Throwable ignored) {
            }
            if (bg != null) {
                GradientDrawable shape = new GradientDrawable();
                if (cfg.tileShape == 0) {
                    shape.setShape(GradientDrawable.OVAL);
                } else {
                    shape.setShape(GradientDrawable.RECTANGLE);
                    float ns = computeNaturalScale(ctx, null);
                    float radiusDp = (cfg.tileShape == 1) ? 18f : ((cfg.tileShape == 2) ? 12f : 6f);
                    shape.setCornerRadius(Math.round(dp(ctx, radiusDp) * ns));
                }
                if (active) {
                    shape.setColor(activeBg);
                } else {
                    if (cfg.inactiveStyle == 0) {
                        shape.setColor(0xFF000000);
                    } else if (cfg.inactiveStyle == 1) {
                        shape.setColor(0xFF1A1A1C);
                    } else if (cfg.inactiveStyle == 2) {
                        shape.setColor(0x2AFFFFFF);
                    } else {
                        shape.setColor(Color.TRANSPARENT);
                    }
                    if (cfg.rimWidth > 0 && cfg.inactiveStyle != 3) {
                        float rimDp = (cfg.rimWidth == 1) ? 1.0f : ((cfg.rimWidth == 2) ? 1.5f : 2.0f);
                        shape.setStroke(Math.max(1, dp(ctx, rimDp)), 0x52FFFFFF);
                    }
                }
                bg.setBackgroundTintList(null);
                if (bg instanceof ImageView) {
                    ImageView bgIv = (ImageView) bg;
                    bgIv.setImageTintList(null);
                    bgIv.clearColorFilter();
                    bgIv.setImageDrawable(shape);
                    bgIv.setBackground(null);
                } else {
                    bg.setBackground(shape);
                }
            }
        } catch (Throwable ignored) {
        }

        // 2. Style tile icon (mIcon)
        try {
            View iconView = null;
            try {
                Object o = XposedHelpers.getObjectField(tileView, "mIcon");
                if (o instanceof View) iconView = (View) o;
            } catch (Throwable ignored) {
            }
            if (iconView == null) {
                try {
                    Object o = XposedHelpers.callMethod(tileView, "getIcon");
                    if (o instanceof View) iconView = (View) o;
                } catch (Throwable ignored) {
                }
            }
            if (iconView != null) {
                tintIconSubtree(iconView, iconColor);
            }
        } catch (Throwable ignored) {
        }
    }

    static void restyleAllCoverTiles() {
        sMainHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    for (java.util.Map.Entry<View, Integer> e : new ArrayList<>(sCoverTileStates.entrySet())) {
                        View tv = e.getKey();
                        Integer st = e.getValue();
                        if (tv != null && st != null) {
                            applyInvertedMonochromeTile(tv, st);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static void tintIconSubtree(View v, int color) {
        if (v == null) return;
        if (v instanceof ImageView) {
            ImageView iv = (ImageView) v;
            iv.setImageTintList(ColorStateList.valueOf(color));
            iv.setColorFilter(color, PorterDuff.Mode.SRC_IN);
            try {
                Drawable d = iv.getDrawable();
                if (d != null) {
                    d.mutate().setTint(color);
                }
            } catch (Throwable ignored) {
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                tintIconSubtree(vg.getChildAt(i), color);
            }
        }
    }

    private static void styleMonochromeBrightnessBar(View root, int barH) {
        if (root == null) return;
        Context ctx = root.getContext();
        String clsName = root.getClass().getSimpleName();
        if (root instanceof SeekBar) {
            SeekBar sb = (SeekBar) root;
            int h = barH > 0 ? barH : dp(ctx, 48);
            float radius = h * 0.5f;

            GradientDrawable bgTrack = new GradientDrawable();
            bgTrack.setShape(GradientDrawable.RECTANGLE);
            bgTrack.setCornerRadius(radius);
            bgTrack.setColor(0xFF000000);
            bgTrack.setStroke(Math.max(1, dp(ctx, 1.2f)), 0x56FFFFFF);

            GradientDrawable progFill = new GradientDrawable();
            progFill.setShape(GradientDrawable.RECTANGLE);
            progFill.setCornerRadius(radius);
            progFill.setColor(0xFFFFFFFF);

            ClipDrawable progClip = new ClipDrawable(progFill, Gravity.START, ClipDrawable.HORIZONTAL);
            LayerDrawable layers = new LayerDrawable(new Drawable[] { bgTrack, progClip });
            layers.setId(0, android.R.id.background);
            layers.setId(1, android.R.id.progress);

            sb.setProgressTintList(null);
            sb.setProgressBackgroundTintList(null);
            sb.setThumbTintList(null);
            sb.setSplitTrack(false);
            sb.setProgressDrawable(layers);
            sb.setThumb(new ColorDrawable(Color.TRANSPARENT));
            sb.setThumbOffset(0);
            sb.setPadding(0, 0, 0, 0);
            return;
        }
        if (clsName.contains("LottieAnimationView")) {
            if (root instanceof ImageView) {
                ImageView iv = (ImageView) root;
                iv.setColorFilter(new PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_ATOP));
                GradientDrawable badge = new GradientDrawable();
                badge.setShape(GradientDrawable.OVAL);
                badge.setColor(0xFF000000);
                badge.setStroke(Math.max(1, dp(ctx, 1.0f)), 0x52FFFFFF);
                iv.setBackground(badge);
                int pad = dp(ctx, 4);
                iv.setPadding(pad, pad, pad, pad);
            }
            return;
        }
        if (root instanceof ImageView) {
            ImageView iv = (ImageView) root;
            iv.setImageTintList(ColorStateList.valueOf(Color.WHITE));
            iv.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
            GradientDrawable badge = new GradientDrawable();
            badge.setShape(GradientDrawable.OVAL);
            badge.setColor(0xFF000000);
            badge.setStroke(Math.max(1, dp(ctx, 1.0f)), 0x52FFFFFF);
            iv.setBackground(badge);
            return;
        }
        if (root instanceof ViewGroup) {
            setSemBlurInfoSafe(root, null);
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                styleMonochromeBrightnessBar(vg.getChildAt(i), barH);
            }
        }
    }

    private static void forceHeaderMonochrome(View node) {
        if (node == null) return;
        Object tag = node.getTag();
        if (EDIT_BTN_TAG.equals(tag)
                || "coversplit_cc_edit_lock_btn".equals(tag)
                || "coversplit_cc_settings_btn".equals(tag)
                || "coversplit_cc_cutout_shift_btn".equals(tag)) {
            return;
        }
        if (node instanceof TextView) {
            ((TextView) node).setTextColor(Color.WHITE);
            return;
        }
        if (node instanceof ImageView) {
            ImageView iv = (ImageView) node;
            iv.setImageTintList(ColorStateList.valueOf(Color.WHITE));
            iv.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
            return;
        }
        if (node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            for (int i = 0; i < vg.getChildCount(); i++) {
                forceHeaderMonochrome(vg.getChildAt(i));
            }
        }
    }

    private static boolean isDescendantOf(View child, View ancestor) {
        if (child == null || ancestor == null) return false;
        ViewParent p = child.getParent();
        int depth = 0;
        while (p instanceof View && depth < 12) {
            if (p == ancestor) return true;
            p = p.getParent();
            depth++;
        }
        return false;
    }

    private static void scheduleMediaRestyle(final ViewGroup parentLayout) {
        if (parentLayout == null) return;
        if (sPendingMediaRestyle != null) {
            sMainHandler.removeCallbacks(sPendingMediaRestyle);
        }
        sPendingMediaRestyle = new Runnable() {
            @Override
            public void run() {
                sPendingMediaRestyle = null;
                applyMediaPanelLayout(parentLayout);
            }
        };
        sMainHandler.postDelayed(sPendingMediaRestyle, 60L);
    }

    private static String getResourceEntryNameSafe(Context ctx, int id) {
        if (ctx == null || id == View.NO_ID || id == 0) return "";
        try {
            String n = ctx.getResources().getResourceEntryName(id);
            return n != null ? n.toLowerCase(Locale.US) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean isShaderViewOrWrapper(View node) {
        if (node == null) return false;
        String cls = node.getClass().getName();
        if (cls.contains("AGSLShader") || cls.contains("ShaderView")) {
            return true;
        }
        if (node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            if (vg.getChildCount() == 1) {
                View ch = vg.getChildAt(0);
                if (ch != null) {
                    String cCls = ch.getClass().getName();
                    if (cCls.contains("AGSLShader") || cCls.contains("ShaderView")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isAlbumArtImageView(ImageView iv, Context ctx) {
        if (iv == null) return false;
        if (iv instanceof ImageButton) return false;
        String cls = iv.getClass().getName();
        if (cls.contains("CachingIconView") || cls.contains("ActionButton")) return false;
        if (cls.contains("ShapeableImageView")) return true;

        String entry = getResourceEntryNameSafe(ctx, iv.getId());
        if (!entry.isEmpty()) {
            if (entry.contains("album") || entry.contains("artwork")
                    || entry.contains("cover") || entry.contains("media_art")
                    || entry.contains("thumb")) {
                return true;
            }
            if (entry.contains("action") || entry.contains("button")
                    || entry.contains("btn") || entry.contains("app_icon")
                    || entry.contains("output") || entry.contains("device")) {
                return false;
            }
        }

        if (iv.getScaleType() == ImageView.ScaleType.CENTER_CROP || iv.getClipToOutline()) {
            return true;
        }
        try {
            Drawable d = iv.getDrawable();
            if (d instanceof BitmapDrawable) {
                int minSz = dp(ctx, 28);
                int w = iv.getWidth() > 0 ? iv.getWidth()
                        : (iv.getLayoutParams() != null ? iv.getLayoutParams().width : 0);
                int h = iv.getHeight() > 0 ? iv.getHeight()
                        : (iv.getLayoutParams() != null ? iv.getLayoutParams().height : 0);
                if ((w >= minSz && h >= minSz) || (d.getIntrinsicWidth() >= minSz && d.getIntrinsicHeight() >= minSz)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isAlbumArtContainer(ViewGroup vg, Context ctx) {
        if (vg == null) return false;
        String entry = getResourceEntryNameSafe(ctx, vg.getId());
        if (entry.contains("album") || entry.contains("artwork")
                || entry.contains("cover") || entry.contains("thumb")) {
            return true;
        }
        int n = vg.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = vg.getChildAt(i);
            if (c == null) continue;
            if (c.getClass().getName().contains("ShapeableImageView")) {
                return true;
            }
        }
        if (vg.getClipToOutline() && n > 0) {
            for (int i = 0; i < n; i++) {
                View c = vg.getChildAt(i);
                if (c instanceof ImageView && !(c instanceof ImageButton)
                        && !c.getClass().getName().contains("CachingIconView")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static GradientDrawable makeRoundedSolidDrawable(Context ctx, int color, float radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(dp(ctx, radiusDp));
        gd.setColor(color);
        return gd;
    }

    private static GradientDrawable makeOvalSolidDrawable(int color) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(color);
        return gd;
    }

    private static void neutralizeCoverMediaCornerClip(View card, Context ctx, int radiusPx) {
        if (card == null) return;
        try {
            XposedHelpers.setBooleanField(card, "mIsCornerRound", false);
        } catch (Throwable ignored) {
        }
        try {
            XposedHelpers.setIntField(card, "mRadius", Math.max(0, radiusPx));
        } catch (Throwable ignored) {
        }
        try {
            XposedHelpers.setIntField(card, "mHeight", 0);
        } catch (Throwable ignored) {
        }
        try {
            Object rectObj = XposedHelpers.getObjectField(card, "mRect");
            if (rectObj instanceof android.graphics.RectF) {
                ((android.graphics.RectF) rectObj).setEmpty();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void styleMonochromeMediaPanel(final View mediaView, final Context ctx, final int mediaH) {
        if (mediaView == null) return;
        try {
            if (mediaView instanceof ViewGroup && !Boolean.TRUE.equals(sMediaListenersAttached.get(mediaView))) {
                sMediaListenersAttached.put(mediaView, Boolean.TRUE);
                ((ViewGroup) mediaView).setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                    @Override
                    public void onChildViewAdded(View parent, View child) {
                        ViewGroup p = sParentLayoutRef.get();
                        if (p != null) {
                            scheduleMediaRestyle(p);
                        }
                    }

                    @Override
                    public void onChildViewRemoved(View parent, View child) {
                    }
                });
            }

            setSemBlurInfoSafe(mediaView, null);
            int cardRadiusPx = mediaH > 0
                    ? Math.min(dp(ctx, 20), Math.max(dp(ctx, 12), mediaH / 2 - dp(ctx, 2)))
                    : dp(ctx, 20);
            GradientDrawable cardBg = new GradientDrawable();
            cardBg.setShape(GradientDrawable.RECTANGLE);
            cardBg.setCornerRadius(cardRadiusPx);
            cardBg.setColor(0xFF000000);
            cardBg.setStroke(Math.max(1, dp(ctx, 1.2f)), 0x4AFFFFFF);
            mediaView.setBackground(cardBg);
            mediaView.setBackgroundTintList(null);
            mediaView.setPadding(0, 0, 0, 0);
            mediaView.setClipBounds(null);
            mediaView.setClipToOutline(true);

            int artPx = mediaH > 0
                    ? clamp(Math.round(mediaH * 0.68f), dp(ctx, 34), dp(ctx, 72))
                    : 0;
            styleMediaSubtree(mediaView, ctx, artPx, cardRadiusPx, true);
        } catch (Throwable ignored) {
        }
    }

    private static void styleMediaSubtree(View node, Context ctx, int artPx, int cardRadiusPx, boolean isRoot) {
        if (node == null) return;
        setSemBlurInfoSafe(node, null);

        // Hide Samsung's colorful AGSL animated background shader so our pure OLED card stays clean
        if (!isRoot && isShaderViewOrWrapper(node)) {
            node.setAlpha(0f);
            if (node.getVisibility() != View.GONE) {
                node.setVisibility(View.GONE);
            }
            return;
        }

        if (!isRoot && node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            String clsName = vg.getClass().getSimpleName();
            String entry = getResourceEntryNameSafe(ctx, vg.getId());
            if (clsName.contains("QSMediaCornerRoundedView")) {
                // Disable Samsung's 34dp pill clipPath & stale mRect bounds; keep transparent so mMediaPanelView's
                // 20dp black card + 1.2dp white border renders cleanly with zero left/right cutouts!
                neutralizeCoverMediaCornerClip(vg, ctx, cardRadiusPx);
                vg.setBackground(null);
                vg.setBackgroundTintList(null);
                vg.setPadding(0, 0, 0, 0);
                vg.setClipBounds(null);
                ViewGroup.LayoutParams lp = vg.getLayoutParams();
                if (lp != null && (lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                        || lp.height != ViewGroup.LayoutParams.MATCH_PARENT)) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                    vg.setLayoutParams(lp);
                }
            } else if (clsName.contains("CustomViewPager") || clsName.contains("ViewPager")) {
                // Enforce full width & height and zero page margin so pager never clips or offsets content
                vg.setBackground(null);
                vg.setBackgroundTintList(null);
                vg.setPadding(0, 0, 0, 0);
                vg.setClipToPadding(false);
                try {
                    XposedHelpers.callMethod(vg, "setPageMargin", Integer.valueOf(0));
                } catch (Throwable ignored) {
                }
                ViewGroup.LayoutParams lp = vg.getLayoutParams();
                if (lp != null && (lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                        || lp.height != ViewGroup.LayoutParams.MATCH_PARENT)) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                    vg.setLayoutParams(lp);
                }
            } else if (isAlbumArtContainer(vg, ctx)) {
                // Preserve a valid circular outline (matches MediaCircularImageView & sec_cover_qs_media_outline_album_bg)
                vg.setBackground(makeOvalSolidDrawable(0xFF141414));
                vg.setBackgroundTintList(null);
                ViewGroup.LayoutParams lp = vg.getLayoutParams();
                if (artPx > 0 && lp != null && lp.width > 0 && lp.height > 0
                        && (lp.width != artPx || lp.height != artPx)) {
                    lp.width = artPx;
                    lp.height = artPx;
                    vg.setLayoutParams(lp);
                }
            } else if ("cover_panel_media_player".equals(entry)) {
                // Symmetric horizontal margins inside our 20dp rounded card so neither left album art nor right controls clip
                if (!vg.getClipToOutline() && vg.getBackground() != null) {
                    vg.setBackground(null);
                }
                vg.setBackgroundTintList(null);
                vg.setPadding(0, 0, 0, 0);
                if (vg instanceof LinearLayout) {
                    ((LinearLayout) vg).setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                }
                ViewGroup.LayoutParams lp = vg.getLayoutParams();
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                    int sideM = dp(ctx, 14);
                    if (mlp.width != ViewGroup.LayoutParams.MATCH_PARENT
                            || mlp.height != ViewGroup.LayoutParams.MATCH_PARENT
                            || mlp.getMarginStart() != sideM || mlp.getMarginEnd() != sideM) {
                        mlp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                        mlp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                        mlp.setMarginStart(sideM);
                        mlp.setMarginEnd(sideM);
                        vg.setLayoutParams(mlp);
                    }
                }
            } else if ("cover_panel_media_player_header".equals(entry)) {
                // CRITICAL: convert MATCH_PARENT -> 0dp + weight=1f so title & buttons fill remaining width
                // cleanly instead of overflowing past the right edge by artPx!
                if (!vg.getClipToOutline() && vg.getBackground() != null) {
                    vg.setBackground(null);
                }
                vg.setBackgroundTintList(null);
                ViewGroup.LayoutParams lp = vg.getLayoutParams();
                if (lp instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams llp = (LinearLayout.LayoutParams) lp;
                    int startGap = dp(ctx, 10);
                    if (llp.width != 0 || llp.weight != 1f || llp.getMarginStart() != startGap || llp.getMarginEnd() != 0) {
                        llp.width = 0;
                        llp.weight = 1f;
                        llp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                        llp.setMarginStart(startGap);
                        llp.setMarginEnd(0);
                        vg.setLayoutParams(llp);
                    }
                }
            } else {
                // Never strip background from any view with clipToOutline=true
                if (!vg.getClipToOutline() && vg.getBackground() != null) {
                    vg.setBackground(null);
                }
                vg.setBackgroundTintList(null);
                if ("subscreen_media_player_container".equals(entry)) {
                    ViewGroup.LayoutParams lp = vg.getLayoutParams();
                    if (lp != null && (lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                            || lp.height != ViewGroup.LayoutParams.MATCH_PARENT)) {
                        lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                        lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                        vg.setLayoutParams(lp);
                    }
                }
            }
        }

        if (node instanceof TextView) {
            TextView tv = (TextView) node;
            float sp = tv.getTextSize() / Math.max(1f, getDensity(ctx));
            tv.setTextColor(sp >= 14f ? Color.WHITE : 0xB8FFFFFF);
            return;
        }

        if (node instanceof SeekBar) {
            SeekBar sb = (SeekBar) node;
            sb.setProgressTintList(ColorStateList.valueOf(Color.WHITE));
            sb.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
            return;
        }

        if (node instanceof ImageView) {
            ImageView iv = (ImageView) node;
            if (isAlbumArtImageView(iv, ctx)) {
                // Restore full crisp album cover art (never tint solid white or overwrite crossfade alpha)
                iv.setImageTintList(null);
                iv.clearColorFilter();
                try {
                    if (iv.getForeground() != null) {
                        iv.setForeground(null);
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Drawable d = iv.getDrawable();
                    if (d != null) {
                        d.clearColorFilter();
                        d.setTintList(null);
                    }
                } catch (Throwable ignored) {
                }
                if (iv.getClipToOutline() && iv.getBackground() == null) {
                    iv.setBackground(makeOvalSolidDrawable(0xFF141414));
                }
                ViewGroup.LayoutParams lp = iv.getLayoutParams();
                if (artPx > 0 && lp != null && lp.width > 0 && lp.height > 0
                        && (lp.width != artPx || lp.height != artPx)) {
                    lp.width = artPx;
                    lp.height = artPx;
                    iv.setLayoutParams(lp);
                }
            } else {
                iv.setImageTintList(ColorStateList.valueOf(Color.WHITE));
                iv.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
            }
            return;
        }

        if (node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            for (int i = 0; i < vg.getChildCount(); i++) {
                styleMediaSubtree(vg.getChildAt(i), ctx, artPx, cardRadiusPx, false);
            }
        }
    }

    private static void scaleBrightnessBarHeight(View brightRoot, int barH, float natScale) {
        if (brightRoot == null || barH <= 0) return;
        try {
            Context ctx = brightRoot.getContext();
            if (brightRoot instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) brightRoot;
                // SubroomBrightnessSettingsView's first LinearLayout child holds the fixed XML dimen height
                if (vg.getChildCount() > 0) {
                    View innerRow = vg.getChildAt(0);
                    ViewGroup.LayoutParams rlp = innerRow.getLayoutParams();
                    if (rlp != null && rlp.height != barH) {
                        rlp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                        rlp.height = barH;
                        innerRow.setLayoutParams(rlp);
                    }
                }
            }
            scaleBrightnessSubtree(brightRoot, barH, ctx, natScale);
        } catch (Throwable ignored) {
        }
    }

    private static void scaleBrightnessSubtree(View node, int barH, Context ctx, float natScale) {
        if (node == null) return;
        String clsName = node.getClass().getSimpleName();
        if (node instanceof SeekBar) {
            SeekBar sb = (SeekBar) node;
            try {
                XposedHelpers.callMethod(sb, "setMinHeight", Integer.valueOf(barH));
                XposedHelpers.callMethod(sb, "setMaxHeight", Integer.valueOf(barH));
            } catch (Throwable ignored) {
            }
            ViewGroup.LayoutParams lp = sb.getLayoutParams();
            if (lp != null && lp.height != ViewGroup.LayoutParams.MATCH_PARENT && lp.height != barH) {
                lp.height = barH;
                sb.setLayoutParams(lp);
            }
            return;
        }
        if (clsName.contains("LottieAnimationView")) {
            int iconSz = Math.round(dp(ctx, 24) * Math.min(natScale, 1.45f));
            ViewGroup.LayoutParams lp = node.getLayoutParams();
            if (lp != null && (lp.width != iconSz || lp.height != iconSz)) {
                lp.width = iconSz;
                lp.height = iconSz;
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ((ViewGroup.MarginLayoutParams) lp).setMarginStart(Math.round(dp(ctx, 14) * natScale));
                }
                node.setLayoutParams(lp);
            }
            return;
        }
        if (node instanceof ImageView && !(node instanceof SeekBar)) {
            int btnSz = Math.round(dp(ctx, 32) * Math.min(natScale, 1.45f));
            ViewGroup.LayoutParams lp = node.getLayoutParams();
            if (lp != null && lp.width > 0 && lp.height > 0 && (lp.width != btnSz || lp.height != btnSz)) {
                lp.width = btnSz;
                lp.height = btnSz;
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ((ViewGroup.MarginLayoutParams) lp).setMarginEnd(Math.round(dp(ctx, 10) * natScale));
                }
                node.setLayoutParams(lp);
            }
            return;
        }
        if (node instanceof ViewGroup) {
            if (clsName.contains("SubscreenBrightnessTouchEnhancerView")
                    || clsName.contains("BrightnessVolumeRoundedView")) {
                ViewGroup.LayoutParams lp = node.getLayoutParams();
                if (lp != null && lp.height != barH && lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                    lp.height = barH;
                    node.setLayoutParams(lp);
                }
            }
            ViewGroup vg = (ViewGroup) node;
            for (int i = 0; i < vg.getChildCount(); i++) {
                scaleBrightnessSubtree(vg.getChildAt(i), barH, ctx, natScale);
            }
        }
    }

    private static void handleTileLongClick(View view, Object tile) {
        if (view == null || tile == null) return;
        Context ctx = view.getContext();
        try {
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        } catch (Throwable ignored) {
        }

        String spec = "";
        try {
            Object s = XposedHelpers.callMethod(tile, "getTileSpec");
            if (s != null) spec = s.toString();
        } catch (Throwable ignored) {
        }

        Intent intent = null;
        try {
            Object res = XposedHelpers.callMethod(tile, "getLongClickIntent");
            if (res instanceof Intent) {
                intent = new Intent((Intent) res);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "getLongClickIntent(" + spec + ") error: " + t);
        }

        if (intent == null) {
            intent = getFallbackSettingsIntent(spec);
        }

        CoverControlCenterCustomizer.dismissIfOpen();
        collapseSubscreenPanel();

        if (intent != null) {
            boolean locked = false;
            try {
                KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
                locked = km != null && km.isKeyguardLocked();
            } catch (Throwable ignored) {
            }

            if (locked) {
                try {
                    Object starter = XposedHelpers.getObjectField(tile, "mActivityStarter");
                    if (starter != null) {
                        XposedHelpers.callMethod(starter, "postStartActivityDismissingKeyguard", intent, 0);
                        XposedBridge.log(TAG + "Tile long-click [" + spec + "] -> ActivityStarter (locked)");
                        return;
                    }
                } catch (Throwable ignored) {
                }
            }

            if (launchIntentOnCoverDisplay(ctx, intent)) {
                XposedBridge.log(TAG + "Tile long-click [" + spec + "] -> " + intent);
                return;
            }
        }

        // Fallback: invoke native QSTile.longClick(null)
        try {
            tile.getClass().getMethod("longClick",
                    XposedHelpers.findClass("com.android.systemui.animation.Expandable", sClassLoader))
                    .invoke(tile, (Object) null);
            XposedBridge.log(TAG + "Tile long-click [" + spec + "] -> native tile.longClick(null)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Tile long-click fallback failed [" + spec + "]: " + t);
        }
    }

    private static Intent getFallbackSettingsIntent(String spec) {
        if (spec == null) return null;
        if ("Dnd".equals(spec)) return new Intent("android.settings.ZEN_MODE_SETTINGS");
        if ("AirplaneMode".equals(spec)) return new Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS);
        if ("RotationLock".equals(spec)) return new Intent(Settings.ACTION_DISPLAY_SETTINGS);
        if ("BlueLightFilter".equals(spec)) return new Intent("android.settings.NIGHT_DISPLAY_SETTINGS");
        if ("UiModeNight".equals(spec)) return new Intent(Settings.ACTION_DISPLAY_SETTINGS);
        if ("SoundMode".equals(spec)) return new Intent(Settings.ACTION_SOUND_SETTINGS);
        if ("Wifi".equals(spec)) return new Intent(Settings.ACTION_WIFI_SETTINGS);
        if ("Bluetooth".equals(spec)) return new Intent(Settings.ACTION_BLUETOOTH_SETTINGS);
        if ("Location".equals(spec)) return new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS);
        if ("MobileData".equals(spec)) return new Intent(Settings.ACTION_DATA_ROAMING_SETTINGS);
        if ("Hotspot".equals(spec)) return new Intent("android.settings.TETHER_SETTINGS");
        return null;
    }

    static void collapseSubscreenPanel() {
        try {
            if (sClassLoader != null) {
                Class<?> depClass = XposedHelpers.findClass("com.android.systemui.Dependency", sClassLoader);
                Class<?> utilClass = XposedHelpers.findClass("com.android.systemui.qp.util.SubscreenUtil", sClassLoader);
                java.lang.reflect.Field f = depClass.getDeclaredField("sDependency");
                f.setAccessible(true);
                Object dep = f.get(null);
                Object util = XposedHelpers.callMethod(dep, "getDependencyInner", utilClass);
                if (util != null) {
                    XposedHelpers.callMethod(util, "closeSubscreenPanel");
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Object ctrl = sWindowCtrlRef.get();
            if (ctrl != null) {
                XposedHelpers.callMethod(ctrl, "collapsePanel");
            }
        } catch (Throwable ignored) {
        }
    }

    static boolean launchIntentOnCoverDisplay(Context ctx, Intent rawIntent) {
        if (ctx == null || rawIntent == null) return false;
        try {
            Intent intent = new Intent(rawIntent);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            ActivityOptions opts = ActivityOptions.makeBasic();
            XposedHelpers.callMethod(opts, "setLaunchDisplayId", 1);
            ctx.startActivity(intent, opts.toBundle());
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "launchIntentOnCoverDisplay error: " + t);
            return false;
        }
    }

    static boolean isPanelExpanded() {
        Object ctrl = sWindowCtrlRef.get();
        if (ctrl == null) return false;
        try {
            if (XposedHelpers.getBooleanField(ctrl, "mPanelExpanded")) return true;
            if (XposedHelpers.getBooleanField(ctrl, "mPanelFullyExpanded")) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void cancelPanelSpring(boolean resetTranslation) {
        if (sPanelSpringAnim != null) {
            try {
                sPanelSpringAnim.cancel();
            } catch (Throwable ignored) {
            }
            sPanelSpringAnim = null;
        }
        if (resetTranslation) {
            ViewGroup parent = sParentLayoutRef.get();
            if (parent != null) {
                parent.setTranslationY(0f);
                parent.setLayerType(View.LAYER_TYPE_NONE, null);
            }
            ViewGroup header = sHeaderRef.get();
            if (header != null) {
                header.setTranslationY(0f);
            }
        }
    }

    /**
     * Matches CoverNotificationShade's exact 60fps hand-strength spring bounce feel:
     * stiffness = 250f, damping = 18.5f, maxOvershoot = 42dp, hardware-layer accelerated.
     */
    private static void runPanelOpenSpring(Context ctx, float velocityPxPerSec) {
        final ViewGroup parent = sParentLayoutRef.get();
        if (parent == null) return;
        final ViewGroup header = sHeaderRef.get();
        cancelPanelSpring(false);

        final float d = getDensity(ctx != null ? ctx : parent.getContext());
        final float maxOver = 42f * d;
        final float startVel = Math.max(620f * d, Math.min(3400f * d, Math.max(0f, velocityPxPerSec)));
        // Start slightly above 0 (if already settled) so the bounce glides smoothly past 0 and rebounds
        final float[] yPos = new float[] { Math.min(-18f * d, parent.getTranslationY()) };
        final float[] yVel = new float[] { startVel };
        final long[] lastNs = new long[] { 0L };

        parent.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        final ValueAnimator driver = ValueAnimator.ofFloat(0f, 1f);
        driver.setDuration(1200L);
        sPanelSpringAnim = driver;
        driver.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                if (!parent.isAttachedToWindow()) {
                    driver.cancel();
                    return;
                }
                long nowNs = System.nanoTime();
                float dt = (lastNs[0] > 0L)
                        ? Math.min(0.032f, Math.max(0.004f, (nowNs - lastNs[0]) / 1_000_000_000f))
                        : 0.0167f;
                lastNs[0] = nowNs;

                float acc = -yPos[0] * 250f - yVel[0] * 18.5f;
                yVel[0] += acc * dt;
                yPos[0] += yVel[0] * dt;
                if (yPos[0] > maxOver) {
                    yPos[0] = maxOver;
                    yVel[0] *= 0.25f;
                }

                parent.setTranslationY(yPos[0]);
                if (header != null && header.isAttachedToWindow()) {
                    header.setTranslationY(yPos[0] * 0.45f);
                }

                if (Math.abs(yPos[0]) < 0.4f && Math.abs(yVel[0]) < 6f) {
                    parent.setTranslationY(0f);
                    if (header != null) header.setTranslationY(0f);
                    driver.cancel();
                }
            }
        });
        driver.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (sPanelSpringAnim == driver) {
                    sPanelSpringAnim = null;
                }
                parent.setTranslationY(0f);
                parent.setLayerType(View.LAYER_TYPE_NONE, null);
                if (header != null) {
                    header.setTranslationY(0f);
                }
            }
        });
        driver.start();
    }

    static void expandSubscreenPanel() {
        sMainHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    Object ctrl = sWindowCtrlRef.get();
                    if (ctrl != null) {
                        ctrl.getClass().getMethod("animateExpandSettingsPanel", String.class)
                                .invoke(ctrl, (Object) null);
                    }
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "expandSubscreenPanel error: " + t);
                }
            }
        });
    }

    private static boolean belongsElsewhere(Object handler, float x) {
        if (CoverControlCenterCustomizer.isOpen() || CoverNotificationShade.isOpen()
                || CoverSpotlight.isOpen()) return true;
        if (isPanelExpanded()) return false; // an open panel can be closed from anywhere
        Context ctx = getContextFromEventHandler(handler);
        if (ctx == null || !isSwipeSplitEnabled(ctx)) return false;
        return x < CoverGeometry.current(ctx).width * (getSwipeSplitPct(ctx) / 100f);
    }

    private static Context getContextFromEventHandler(Object qsEventHandler) {
        try {
            Object ctxSupplier = XposedHelpers.getObjectField(qsEventHandler, "mContextSupplier");
            if (ctxSupplier != null) {
                Object ctxObj = XposedHelpers.callMethod(ctxSupplier, "get");
                if (ctxObj instanceof Context) return (Context) ctxObj;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    

    private static void clearQuickPanelOrientationLock(Object windowCtrl) {
        if (windowCtrl == null) return;
        try {
            Object lpObj = XposedHelpers.getObjectField(windowCtrl, "mLp");
            if (lpObj instanceof WindowManager.LayoutParams) {
                WindowManager.LayoutParams lp = (WindowManager.LayoutParams) lpObj;
                if (lp.screenOrientation != android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
                    lp.screenOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
                    Object wmObj = XposedHelpers.getObjectField(windowCtrl, "mWindowManager");
                    Object viewObj = XposedHelpers.getObjectField(windowCtrl, "mSubScreenQsWindowView");
                    if (wmObj instanceof WindowManager && viewObj instanceof View && ((View) viewObj).isAttachedToWindow()) {
                        ((WindowManager) wmObj).updateViewLayout((View) viewObj, lp);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    static void syncCoverDisplayRotationLock(boolean locked, int angle) {
        CoverForceRotate.setForceAutoRotate(!locked);
    }

    static ViewGroup getRootWindowView() {
        Object ctrl = sWindowCtrlRef.get();
        if (ctrl != null) {
            try {
                Object v = XposedHelpers.getObjectField(ctrl, "mSubScreenQsWindowView");
                if (v instanceof ViewGroup) return (ViewGroup) v;
            } catch (Throwable ignored) {
            }
            try {
                Object v = XposedHelpers.getObjectField(ctrl, "mSubScreenQuickPanelWindowView");
                if (v instanceof ViewGroup) return (ViewGroup) v;
            } catch (Throwable ignored) {
            }
        }
        ViewGroup parent = sParentLayoutRef.get();
        if (parent != null) {
            ViewParent p = parent.getParent();
            while (p != null) {
                if (p instanceof ViewGroup && p.getClass().getSimpleName().contains("SubScreenQuickPanelWindowView")) {
                    return (ViewGroup) p;
                }
                p = p.getParent();
            }
            if (parent.getRootView() instanceof ViewGroup) {
                return (ViewGroup) parent.getRootView();
            }
        }
        return null;
    }

    private static void ensureFullScreenContainer(View v) {
        if (v == null) return;
        try {
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            if (lp != null && (lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                    || lp.height != ViewGroup.LayoutParams.MATCH_PARENT)) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                v.setLayoutParams(lp);
            }
            if (v instanceof LinearLayout
                    && v.getClass().getSimpleName().contains("SubScreenQuickPanelRootView")) {
                ((LinearLayout) v).setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void fixRootViewHeightFromCtrl(Object ctrl) {
        if (ctrl == null) return;
        try {
            Object winObj = XposedHelpers.getObjectField(ctrl, "mSubScreenQsWindowView");
            if (winObj instanceof ViewGroup) {
                ViewGroup winView = (ViewGroup) winObj;
                for (int i = 0; i < winView.getChildCount(); i++) {
                    View ch = winView.getChildAt(i);
                    if (ch != null && ch.getClass().getSimpleName().contains("SubScreenQuickPanelRootView")) {
                        ensureFullScreenContainer(ch);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Object qsObj = XposedHelpers.getObjectField(ctrl, "mQSPanel");
            if (qsObj instanceof View) {
                ensureFullScreenContainer((View) qsObj);
                if (qsObj instanceof ViewGroup) {
                    fixRootViewHeight((ViewGroup) qsObj);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void syncMaxExpandedHeight(Object ctrl) {
        if (ctrl == null) return;
        try {
            Context ctx = null;
            try {
                Object c = XposedHelpers.getObjectField(ctrl, "mContext");
                if (c instanceof Context) ctx = (Context) c;
            } catch (Throwable ignored) {
            }
            int[] wh = getCoverDisplaySize(ctx, null);
            int dispH = wh[1];
            if (dispH > 0) {
                Object curObj = XposedHelpers.getObjectField(ctrl, "mMaxExpandedHeight");
                float cur = (curObj instanceof Float) ? ((Float) curObj).floatValue() : 0f;
                if (Math.abs(cur - dispH) > 1f) {
                    XposedHelpers.setObjectField(ctrl, "mMaxExpandedHeight", Float.valueOf((float) dispH));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void setupHeaderAndEditButton(final ViewGroup header) {
        Context ctx = header.getContext();
        LayoutMetrics lm = computeLayoutMetrics(ctx, loadConfig(ctx), header);

        // Keep the status bar cleanly anchored at the top, aligned flush with safe cutout rails
        ViewGroup.LayoutParams hlp = header.getLayoutParams();
        if (hlp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) hlp;
            mlp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            mlp.topMargin = lm.headerTopMargin;
            mlp.height = lm.headerHeight;
            header.setLayoutParams(mlp);
        }
        header.setPaddingRelative(lm.contentStart, 0, lm.contentEnd, 0);
        enlargeSubtreeText(header, 16.5f * Math.min(lm.natScale, 1.25f), 1.20f);
        forceHeaderMonochrome(header);

        // Clean up legacy widget-edit-lock header button (lives in flippery Tweak Control Center)
        View oldLock = header.findViewWithTag("coversplit_cc_edit_lock_btn");
        if (oldLock != null && oldLock.getParent() instanceof ViewGroup) {
            ((ViewGroup) oldLock.getParent()).removeView(oldLock);
        }

        int hdrBtnPx = clamp(Math.round(dp(ctx, 42) * Math.min(lm.natScale, 1.15f)), dp(ctx, 34), dp(ctx, 48));
        int hdrBtnPad = Math.max(dp(ctx, 7), Math.round(hdrBtnPx * 0.22f));

        View existingCutout = header.findViewWithTag("coversplit_cc_cutout_shift_btn");
        View existingSettings = header.findViewWithTag("coversplit_cc_settings_btn");
        View existingEdit = header.findViewWithTag(EDIT_BTN_TAG);
        if (existingEdit != null && existingSettings != null && existingCutout != null) {
            for (View hb : new View[] { existingCutout, existingSettings, existingEdit }) {
                hb.setPadding(hdrBtnPad, hdrBtnPad, hdrBtnPad, hdrBtnPad);
                ViewGroup.LayoutParams blp = hb.getLayoutParams();
                if (blp != null && (blp.width != hdrBtnPx || blp.height != hdrBtnPx)) {
                    blp.width = hdrBtnPx;
                    blp.height = hdrBtnPx;
                    hb.setLayoutParams(blp);
                }
            }
            if (existingCutout instanceof ImageView) {
                styleCutoutShiftHeaderButton((ImageView) existingCutout, ctx, CoverCutoutRect.isEnabled(ctx));
            }
            return;
        }
        LinearLayout rightContainer = null;
        if (header.getChildCount() > 0 && header.getChildAt(0) instanceof LinearLayout) {
            LinearLayout innerRow = (LinearLayout) header.getChildAt(0);
            if (innerRow.getChildCount() >= 2 && innerRow.getChildAt(innerRow.getChildCount() - 1) instanceof LinearLayout) {
                rightContainer = (LinearLayout) innerRow.getChildAt(innerRow.getChildCount() - 1);
            }
        }
        if (rightContainer == null) return;

        // 0. Global Camera Cutout Screen Shift toggle (pure notch-free rectangle ON/OFF)
        if (existingCutout == null) {
            final ImageView cutoutBtn = new ImageView(ctx);
            cutoutBtn.setTag("coversplit_cc_cutout_shift_btn");
            cutoutBtn.setContentDescription("Keep apps out of the camera notch");
            cutoutBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            cutoutBtn.setPadding(hdrBtnPad, hdrBtnPad, hdrBtnPad, hdrBtnPad);
            styleCutoutShiftHeaderButton(cutoutBtn, ctx, CoverCutoutRect.isEnabled(ctx));
            cutoutBtn.setClickable(true);
            cutoutBtn.setFocusable(true);
            cutoutBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    } catch (Throwable ignored) {
                    }
                    Context c = v.getContext();
                    boolean next = !CoverCutoutRect.isEnabled(c);
                    CoverCutoutRect.setEnabled(c, next);
                    styleCutoutShiftHeaderButton(cutoutBtn, c, next);
                }
            });
            LinearLayout.LayoutParams cutLp = new LinearLayout.LayoutParams(hdrBtnPx, hdrBtnPx);
            cutLp.setMarginStart(dp(ctx, 8));
            cutLp.gravity = Gravity.CENTER_VERTICAL;
            rightContainer.addView(cutoutBtn, cutLp);
        }

        // 1. Settings gear button (1-tap -> Android Settings app; long-press -> flippery Tweak Control Center)
        if (existingSettings == null) {
            ImageView settingsBtn = new ImageView(ctx);
            settingsBtn.setTag("coversplit_cc_settings_btn");
            settingsBtn.setContentDescription("Open Settings");
            settingsBtn.setImageDrawable(new SettingsGearDrawable(Color.WHITE, getDensity(ctx)));
            settingsBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            settingsBtn.setPadding(hdrBtnPad, hdrBtnPad, hdrBtnPad, hdrBtnPad);
            GradientDrawable sbg = new GradientDrawable();
            sbg.setShape(GradientDrawable.OVAL);
            sbg.setColor(0xFF000000);
            sbg.setStroke(Math.max(1, dp(ctx, 1.2f)), 0x52FFFFFF);
            settingsBtn.setBackground(sbg);
            settingsBtn.setClickable(true);
            settingsBtn.setFocusable(true);
            settingsBtn.setLongClickable(true);
            settingsBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    } catch (Throwable ignored) {
                    }
                    CoverControlCenterCustomizer.dismissIfOpen();
                    collapseSubscreenPanel();
                    launchIntentOnCoverDisplay(v.getContext(), new Intent(Settings.ACTION_SETTINGS));
                }
            });
            settingsBtn.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    try {
                        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    } catch (Throwable ignored) {
                    }
                    CoverControlCenterCustomizer.dismissIfOpen();
                    collapseSubscreenPanel();
                    Intent tweakIntent = new Intent();
                    tweakIntent.setClassName("com.yungbae.coversplit", "com.yungbae.coversplit.KaboomActivity");
                    launchIntentOnCoverDisplay(v.getContext(), tweakIntent);
                    return true;
                }
            });
            LinearLayout.LayoutParams setLp = new LinearLayout.LayoutParams(hdrBtnPx, hdrBtnPx);
            setLp.setMarginStart(dp(ctx, 8));
            setLp.gravity = Gravity.CENTER_VERTICAL;
            rightContainer.addView(settingsBtn, setLp);
        }

        // 2. Pen icon (1-tap -> Basic Control Center customize; long-press -> Android Settings app)
        if (existingEdit == null) {
            ImageView editBtn = new ImageView(ctx);
            editBtn.setTag(EDIT_BTN_TAG);
            editBtn.setContentDescription("Basic Control Center Customize");
            editBtn.setImageDrawable(new PencilDrawable(Color.WHITE, getDensity(ctx)));
            editBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            editBtn.setPadding(hdrBtnPad, hdrBtnPad, hdrBtnPad, hdrBtnPad);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(0xFF000000);
            bg.setStroke(Math.max(1, dp(ctx, 1.2f)), 0x52FFFFFF);
            editBtn.setBackground(bg);
            editBtn.setClickable(true);
            editBtn.setFocusable(true);
            editBtn.setLongClickable(true);
            editBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    } catch (Throwable ignored) {
                    }
                    ViewGroup root = getRootWindowView();
                    if (root != null) {
                        CoverControlCenterCustomizer.showBasic(root, v.getContext());
                    }
                }
            });
            editBtn.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    try {
                        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    } catch (Throwable ignored) {
                    }
                    CoverControlCenterCustomizer.dismissIfOpen();
                    collapseSubscreenPanel();
                    launchIntentOnCoverDisplay(v.getContext(), new Intent(Settings.ACTION_SETTINGS));
                    return true;
                }
            });
            LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(hdrBtnPx, hdrBtnPx);
            btnLp.setMarginStart(dp(ctx, 8));
            btnLp.gravity = Gravity.CENTER_VERTICAL;
            rightContainer.addView(editBtn, btnLp);
        }
    }

    static void refreshCutoutShiftHeaderButton(Context ctx) {
        ViewGroup header = sHeaderRef.get();
        if (header == null || ctx == null) return;
        View v = header.findViewWithTag("coversplit_cc_cutout_shift_btn");
        if (v instanceof ImageView) {
            styleCutoutShiftHeaderButton((ImageView) v, ctx, CoverCutoutRect.isEnabled(ctx));
        }
    }

    private static void styleCutoutShiftHeaderButton(ImageView btn, Context ctx, boolean active) {
        if (btn == null || ctx == null) return;
        btn.setImageDrawable(new CutoutShiftDrawable(active ? Color.BLACK : Color.WHITE, getDensity(ctx), active));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(active ? Color.WHITE : 0xFF000000);
        bg.setStroke(Math.max(1, dp(ctx, 1.2f)), active ? Color.WHITE : 0x52FFFFFF);
        btn.setBackground(bg);
    }

    /** Crisp monochrome icon representing a pure rectangle shifted cleanly above the camera cutout. */
    private static final class CutoutShiftDrawable extends Drawable {
        private final Paint mStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mMuted = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean mActive;

        CutoutShiftDrawable(int color, float d, boolean active) {
            mActive = active;
            mStroke.setColor(color);
            mStroke.setStyle(Paint.Style.STROKE);
            mStroke.setStrokeWidth(Math.max(1.8f, 1.65f * d));
            mStroke.setStrokeCap(Paint.Cap.ROUND);
            mStroke.setStrokeJoin(Paint.Join.ROUND);

            mFill.setColor(color);
            mFill.setStyle(Paint.Style.FILL);

            mMuted.setColor(active ? 0x55000000 : 0x55FFFFFF);
            mMuted.setStyle(Paint.Style.STROKE);
            mMuted.setStrokeWidth(Math.max(1.2f, 1.15f * d));
            mMuted.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            if (w <= 0f || h <= 0f) return;
            float l = b.left + w * 0.10f;
            float r = b.right - w * 0.10f;
            float t = b.top + h * 0.12f;
            float splitY = b.top + h * 0.70f;
            float bot = b.bottom - h * 0.12f;
            float rad = Math.min(w, h) * 0.11f;

            // Upper notch-free rectangle (solid/highlighted border)
            android.graphics.RectF upper = new android.graphics.RectF(l, t, r, splitY);
            canvas.drawRoundRect(upper, rad, rad, mStroke);

            // Bottom cutout strip indicator (two tiny camera dots below the shifted rectangle)
            float dotY = (splitY + bot) * 0.56f;
            float dotR = Math.max(1.6f, Math.min(w, h) * 0.055f);
            canvas.drawCircle(b.left + w * 0.62f, dotY, dotR, mFill);
            canvas.drawCircle(b.left + w * 0.78f, dotY, dotR, mFill);
            // Subtle baseline on bottom-left ear when inactive, or crisp upward shift chevron when active
            if (mActive) {
                float cx = (l + r) * 0.5f;
                float cy = (t + splitY) * 0.50f;
                float sz = Math.min(w, h) * 0.14f;
                canvas.drawLine(cx - sz, cy + sz * 0.35f, cx, cy - sz * 0.45f, mStroke);
                canvas.drawLine(cx, cy - sz * 0.45f, cx + sz, cy + sz * 0.35f, mStroke);
            } else {
                canvas.drawLine(l + w * 0.06f, dotY, b.left + w * 0.46f, dotY, mMuted);
            }
        }

        @Override public void setAlpha(int alpha) { mStroke.setAlpha(alpha); mFill.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { mStroke.setColorFilter(cf); mFill.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static final class SettingsGearDrawable extends Drawable {
        private final Paint mStroke = new Paint(Paint.ANTI_ALIAS_FLAG);

        SettingsGearDrawable(int color, float d) {
            mStroke.setColor(color);
            mStroke.setStyle(Paint.Style.STROKE);
            mStroke.setStrokeWidth(Math.max(1.8f, 1.7f * d));
            mStroke.setStrokeCap(Paint.Cap.ROUND);
            mStroke.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float r = Math.min(b.width(), b.height()) * 0.5f;
            if (r <= 0f) return;
            canvas.drawCircle(cx, cy, r * 0.32f, mStroke);
            canvas.drawCircle(cx, cy, r * 0.62f, mStroke);
            for (int i = 0; i < 8; i++) {
                double ang = i * (Math.PI / 4.0);
                float cos = (float) Math.cos(ang);
                float sin = (float) Math.sin(ang);
                canvas.drawLine(
                        cx + cos * r * 0.64f, cy + sin * r * 0.64f,
                        cx + cos * r * 0.86f, cy + sin * r * 0.86f,
                        mStroke);
            }
        }

        @Override public void setAlpha(int alpha) { mStroke.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { mStroke.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static final class PadlockDrawable extends Drawable {
        private final Paint mStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean mLocked;

        PadlockDrawable(int color, float d, boolean locked) {
            mLocked = locked;
            mStroke.setColor(color);
            mStroke.setStyle(Paint.Style.STROKE);
            mStroke.setStrokeWidth(Math.max(1.8f, 1.7f * d));
            mStroke.setStrokeCap(Paint.Cap.ROUND);
            mStroke.setStrokeJoin(Paint.Join.ROUND);
            mFill.setColor(color);
            mFill.setStyle(Paint.Style.FILL);
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            float cx = b.left + w * 0.5f;
            float bodyL = b.left + w * 0.22f;
            float bodyR = b.left + w * 0.78f;
            float bodyT = b.top + h * 0.48f;
            float bodyB = b.top + h * 0.86f;
            float rad = w * 0.10f;
            canvas.drawRoundRect(new android.graphics.RectF(bodyL, bodyT, bodyR, bodyB), rad, rad, mStroke);
            // Keyhole dot
            canvas.drawCircle(cx, (bodyT + bodyB) * 0.5f, Math.max(1.5f, w * 0.06f), mFill);
            // Shackle arch
            float shR = w * 0.17f;
            float shT = b.top + h * 0.16f;
            float shB = bodyT;
            android.graphics.RectF arch = new android.graphics.RectF(cx - shR, shT, cx + shR, shT + shR * 2f);
            if (mLocked) {
                canvas.drawArc(arch, 180f, 180f, false, mStroke);
                canvas.drawLine(cx - shR, shT + shR, cx - shR, shB, mStroke);
                canvas.drawLine(cx + shR, shT + shR, cx + shR, shB, mStroke);
            } else {
                // Unlocked: open shackle lifted slightly on right
                canvas.drawArc(arch, 180f, 150f, false, mStroke);
                canvas.drawLine(cx - shR, shT + shR, cx - shR, shB, mStroke);
            }
        }

        @Override public void setAlpha(int alpha) { mStroke.setAlpha(alpha); mFill.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { mStroke.setColorFilter(cf); mFill.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    static void applyAllLayoutAdjustments(final boolean redistributeTiles) {
        sMainHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    ViewGroup header = sHeaderRef.get();
                    if (header != null) {
                        setupHeaderAndEditButton(header);
                    }

                    ViewGroup parent = sParentLayoutRef.get();
                    if (parent != null) {
                        fixRootViewHeight(parent);
                        applyMediaPanelLayout(parent);
                    }

                    LinearLayout qsPanel = sQsPanelRef.get();
                    if (qsPanel != null) {
                        applyQsPanelLayout(qsPanel, redistributeTiles);
                    }

                    Context bgCtx = header != null ? header.getContext()
                            : (parent != null ? parent.getContext()
                            : (qsPanel != null ? qsPanel.getContext() : null));
                    if (bgCtx != null) {
                        applyPanelBackground(bgCtx);
                    }
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "applyAllLayoutAdjustments error: " + t);
                }
            }
        });
    }

    private static void enlargeSubtreeText(View node, float minSp, float scaleMult) {
        if (node == null) return;
        if (node instanceof TextView) {
            TextView tv = (TextView) node;
            if (!Boolean.TRUE.equals(sScaledTextViews.get(tv))) {
                sScaledTextViews.put(tv, Boolean.TRUE);
                try {
                    float curPx = tv.getTextSize();
                    float minPx = TypedValue.applyDimension(
                            TypedValue.COMPLEX_UNIT_SP, minSp,
                            tv.getResources().getDisplayMetrics());
                    float targetPx = Math.max(minPx, curPx * scaleMult);
                    if (targetPx > curPx + 0.5f) {
                        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, targetPx);
                    }
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        if (node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            for (int i = 0; i < vg.getChildCount(); i++) {
                enlargeSubtreeText(vg.getChildAt(i), minSp, scaleMult);
            }
        }
    }

    private static void setSemBlurInfoSafe(View v, Object blurInfo) {
        if (v == null) return;
        try {
            if (!sSemSetBlurInfoChecked) {
                sSemSetBlurInfoChecked = true;
                for (Method m : View.class.getMethods()) {
                    if ("semSetBlurInfo".equals(m.getName()) && m.getParameterTypes().length == 1) {
                        sSemSetBlurInfoMethod = m;
                        break;
                    }
                }
            }
            if (sSemSetBlurInfoMethod != null) {
                sSemSetBlurInfoMethod.invoke(v, new Object[] { blurInfo });
            }
        } catch (Throwable ignored) {
        }
    }

    private static Object buildSemBlurInfo(int radius, int bgColor) {
        try {
            Class<?> builderCls = Class.forName("android.view.SemBlurInfo$Builder");
            Object builder = builderCls.getConstructor(int.class).newInstance(Integer.valueOf(0));
            XposedHelpers.callMethod(builder, "setRadius", Integer.valueOf(Math.max(0, Math.min(250, radius))));
            if (bgColor != 0) {
                try {
                    XposedHelpers.callMethod(builder, "setBackgroundColor", Integer.valueOf(bgColor));
                } catch (Throwable ignored) {
                }
            }
            return XposedHelpers.callMethod(builder, "build");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void applyViewBlurEffect(View v, float blurPx) {
        if (v == null) return;
        try {
            if (blurPx <= 0.5f) {
                View.class.getMethod("setRenderEffect", Class.forName("android.graphics.RenderEffect"))
                        .invoke(v, (Object) null);
            } else {
                Class<?> reCls = Class.forName("android.graphics.RenderEffect");
                Object eff = XposedHelpers.callStaticMethod(
                        reCls, "createBlurEffect",
                        Float.valueOf(blurPx), Float.valueOf(blurPx), Shader.TileMode.CLAMP);
                XposedHelpers.callMethod(v, "setRenderEffect", eff);
            }
        } catch (Throwable ignored) {
        }
    }

    private static Bitmap loadBgPhotoCached(String path) {
        if (TextUtils.isEmpty(path)) return null;
        if (path.equals(sCachedBgPhotoPath) && sCachedBgPhotoBmp != null && !sCachedBgPhotoBmp.isRecycled()) {
            return sCachedBgPhotoBmp;
        }
        try {
            File f = new File(path);
            if (!f.isFile() || !f.canRead()) return null;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bounds);
            int w = bounds.outWidth;
            int h = bounds.outHeight;
            if (w <= 0 || h <= 0) return null;
            int sample = 1;
            while ((w / sample) > 1200 || (h / sample) > 1200) {
                sample <<= 1;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp = BitmapFactory.decodeFile(path, opts);
            if (bmp != null) {
                Bitmap old = sCachedBgPhotoBmp;
                sCachedBgPhotoPath = path;
                sCachedBgPhotoBmp = bmp;
                if (old != null && old != bmp && !old.isRecycled()) {
                    old.recycle();
                }
            }
            return bmp;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "loadBgPhotoCached failed: " + t);
            return null;
        }
    }

    static Bitmap decodePhotoThumbnail(String path, int targetPx) {
        if (TextUtils.isEmpty(path)) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bounds);
            int w = bounds.outWidth;
            int h = bounds.outHeight;
            if (w <= 0 || h <= 0) return null;
            int sample = 1;
            int req = Math.max(96, targetPx);
            while ((w / (sample * 2)) >= req && (h / (sample * 2)) >= req) {
                sample <<= 1;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(path, opts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static List<String> scanRecentPhotos(int maxCount) {
        List<File> found = new ArrayList<>();
        String[] dirs = new String[] {
                "/sdcard/CoverSplit",
                "/sdcard/Pictures",
                "/sdcard/DCIM/Camera",
                "/sdcard/DCIM/Screenshots",
                "/sdcard/DCIM",
                "/sdcard/Download"
        };
        Set<String> seen = new HashSet<>();
        for (String p : dirs) {
            collectImageFiles(new File(p), found, seen, 0);
        }
        Collections.sort(found, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        List<String> out = new ArrayList<>();
        int lim = Math.min(maxCount, found.size());
        for (int i = 0; i < lim; i++) {
            out.add(found.get(i).getAbsolutePath());
        }
        return out;
    }

    private static void collectImageFiles(File dir, List<File> out, Set<String> seen, int depth) {
        if (dir == null || depth > 2 || !dir.isDirectory()) return;
        String dn = dir.getName();
        if (dn != null && dn.startsWith(".")) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (f == null) continue;
            if (f.isDirectory()) {
                collectImageFiles(f, out, seen, depth + 1);
            } else if (f.isFile() && f.length() > 1024L) {
                String low = f.getName().toLowerCase(Locale.US);
                if (low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".png") || low.endsWith(".webp")) {
                    String abs = f.getAbsolutePath();
                    if (seen.add(abs)) {
                        out.add(f);
                    }
                }
            }
        }
    }

    static void hidePanelBackgroundAndClearBlur() {
        sBgCurrentlyCleared = true;
        try {
            ViewGroup root = getRootWindowView();
            if (root != null) {
                setSemBlurInfoSafe(root, null);
                View existingLayer = root.findViewWithTag(BG_LAYER_TAG);
                if (existingLayer != null) {
                    setSemBlurInfoSafe(existingLayer, null);
                    existingLayer.setAlpha(0f);
                    existingLayer.setVisibility(View.GONE);
                }
                for (int i = 0; i < root.getChildCount(); i++) {
                    View ch = root.getChildAt(i);
                    if (ch != null) {
                        setSemBlurInfoSafe(ch, null);
                    }
                }
            }
            ViewGroup parent = sParentLayoutRef.get();
            if (parent != null) {
                setSemBlurInfoSafe(parent, null);
                ViewParent vp = parent.getParent();
                while (vp instanceof View) {
                    setSemBlurInfoSafe((View) vp, null);
                    vp = vp.getParent();
                }
            }
            LinearLayout qsPanel = sQsPanelRef.get();
            if (qsPanel != null) {
                setSemBlurInfoSafe(qsPanel, null);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void syncPanelBackgroundWithExpansion(Context ctx, float expFrac) {
        if (ctx == null) return;
        float clamped = Math.max(0f, Math.min(1f, expFrac));
        Config cfg = loadConfig(ctx);
        int key = (cfg.bgStyle * 31) ^ (cfg.bgColorIdx * 131) ^ (cfg.bgAlphaPct * 977)
                ^ (cfg.bgBlurRadius * 17) ^ (cfg.bgPhotoPath != null ? cfg.bgPhotoPath.hashCode() : 0);
        if (sBgCurrentlyCleared || key != sAppliedBgKey) {
            applyPanelBackground(ctx);
        }
        ViewGroup root = getRootWindowView();
        if (root == null) return;
        View layer = root.findViewWithTag(BG_LAYER_TAG);
        if (layer != null) {
            if (clamped <= 0.01f) {
                setSemBlurInfoSafe(layer, null);
                layer.setAlpha(0f);
                layer.setVisibility(View.GONE);
                sBgCurrentlyCleared = true;
            } else {
                // Fade cleanly like Notification Shade; drop SemBlurInfo before full collapse so blur never lingers
                if (clamped < 0.12f) {
                    setSemBlurInfoSafe(layer, null);
                }
                layer.setVisibility(View.VISIBLE);
                layer.setAlpha(clamped);
            }
        }
    }

    static void applyPanelBackground(Context ctx) {
        if (ctx == null) return;
        ViewGroup root = getRootWindowView();
        if (root == null) return;
        Config cfg = loadConfig(ctx);
        sAppliedBgKey = (cfg.bgStyle * 31) ^ (cfg.bgColorIdx * 131) ^ (cfg.bgAlphaPct * 977)
                ^ (cfg.bgBlurRadius * 17) ^ (cfg.bgPhotoPath != null ? cfg.bgPhotoPath.hashCode() : 0);
        sBgCurrentlyCleared = false;

        if (!sSavedStockRootBgSet) {
            sSavedStockRootBgSet = true;
            sSavedStockRootBg = root.getBackground();
        }

        View existingLayer = root.findViewWithTag(BG_LAYER_TAG);

        if (cfg.bgStyle == 0) {
            // Stock Samsung translucent background
            if (existingLayer != null && existingLayer.getParent() instanceof ViewGroup) {
                ((ViewGroup) existingLayer.getParent()).removeView(existingLayer);
            }
            if (sCustomBgWasApplied) {
                sCustomBgWasApplied = false;
                root.setBackground(sSavedStockRootBg);
                setSemBlurInfoSafe(root, null);
                ViewGroup parent = sParentLayoutRef.get();
                if (parent != null && parent.getParent() instanceof View) {
                    setSemBlurInfoSafe((View) parent.getParent(), null);
                }
            }
            return;
        }

        sCustomBgWasApplied = true;
        // Clear stock background/blur on root & every Quick Panel container so OLED black has zero gray haze
        root.setBackground(null);
        setSemBlurInfoSafe(root, null);
        for (int i = 0; i < root.getChildCount(); i++) {
            View ch = root.getChildAt(i);
            if (ch != null && !BG_LAYER_TAG.equals(ch.getTag())) {
                ch.setBackground(null);
                setSemBlurInfoSafe(ch, null);
            }
        }
        ViewGroup parent = sParentLayoutRef.get();
        if (parent != null) {
            parent.setBackground(null);
            setSemBlurInfoSafe(parent, null);
            ViewParent vp = parent.getParent();
            while (vp instanceof View) {
                View pv = (View) vp;
                if (pv == root) break;
                pv.setBackground(null);
                setSemBlurInfoSafe(pv, null);
                vp = pv.getParent();
            }
        }
        LinearLayout qsPanel = sQsPanelRef.get();
        if (qsPanel != null) {
            qsPanel.setBackground(null);
            setSemBlurInfoSafe(qsPanel, null);
        }

        FrameLayout bgLayer;
        if (existingLayer instanceof FrameLayout) {
            bgLayer = (FrameLayout) existingLayer;
        } else {
            if (existingLayer != null && existingLayer.getParent() instanceof ViewGroup) {
                ((ViewGroup) existingLayer.getParent()).removeView(existingLayer);
            }
            bgLayer = new FrameLayout(root.getContext());
            bgLayer.setTag(BG_LAYER_TAG);
            bgLayer.setClickable(false);
            bgLayer.setFocusable(false);
            root.addView(bgLayer, 0, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        bgLayer.removeAllViews();
        bgLayer.setVisibility(View.VISIBLE);
        bgLayer.setAlpha(1f);
        setSemBlurInfoSafe(bgLayer, null);

        int baseRgb = BG_TINT_COLORS[clamp(cfg.bgColorIdx, 0, BG_TINT_COLORS.length - 1)] & 0x00FFFFFF;
        int alpha255 = Math.max(0, Math.min(255, Math.round(cfg.bgAlphaPct * 2.55f)));

        if (cfg.bgStyle == 1) {
            // Pure OLED Black
            bgLayer.setBackground(new ColorDrawable(Color.argb(alpha255, 0, 0, 0)));
        } else if (cfg.bgStyle == 2) {
            // Frosted Gaussian Blur behind Control Center
            int frostAlpha = Math.max(20, Math.min(235, Math.round(alpha255 * 0.72f)));
            int tintArgb = (frostAlpha << 24) | baseRgb;
            Object blurInfo = cfg.bgBlurRadius > 0 ? buildSemBlurInfo(cfg.bgBlurRadius, tintArgb) : null;
            if (blurInfo != null) {
                bgLayer.setBackground(new ColorDrawable(Color.TRANSPARENT));
                setSemBlurInfoSafe(bgLayer, blurInfo);
            } else {
                bgLayer.setBackground(new ColorDrawable(tintArgb));
            }
        } else if (cfg.bgStyle == 3) {
            // Custom Tinted Color (+ optional subtle blur if radius > 0)
            int tintArgb = (alpha255 << 24) | baseRgb;
            if (cfg.bgBlurRadius > 0 && cfg.bgAlphaPct < 98) {
                Object blurInfo = buildSemBlurInfo(cfg.bgBlurRadius, tintArgb);
                if (blurInfo != null) {
                    bgLayer.setBackground(new ColorDrawable(Color.TRANSPARENT));
                    setSemBlurInfoSafe(bgLayer, blurInfo);
                } else {
                    bgLayer.setBackground(new ColorDrawable(tintArgb));
                }
            } else {
                bgLayer.setBackground(new ColorDrawable(tintArgb));
            }
        } else if (cfg.bgStyle == 4) {
            // Custom Photo Background + optional blur + legibility dim scrim
            bgLayer.setBackground(new ColorDrawable(0xFF000000));
            Bitmap bmp = loadBgPhotoCached(cfg.bgPhotoPath);
            if (bmp != null && !bmp.isRecycled()) {
                ImageView iv = new ImageView(root.getContext());
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setImageBitmap(bmp);
                if (cfg.bgBlurRadius > 0) {
                    applyViewBlurEffect(iv, cfg.bgBlurRadius * 0.22f);
                }
                bgLayer.addView(iv, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                // Dim scrim for crisp white tile/text contrast (higher Opacity = brighter photo)
                int scrimAlpha = Math.max(24, Math.min(220, Math.round((105 - cfg.bgAlphaPct) * 2.3f)));
                View scrim = new View(root.getContext());
                scrim.setBackgroundColor(Color.argb(scrimAlpha, 0, 0, 0));
                bgLayer.addView(scrim, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            } else {
                bgLayer.setBackground(new ColorDrawable((alpha255 << 24) | baseRgb));
            }
        }
    }

    private static final class LayoutMetrics {
        int dispW;
        int dispH;
        int leftCutout;
        int topCutout;
        int rightCutout;
        int bottomCutout;
        int safeH;
        float natScale;
        int sidePad;
        int contentStart;
        int contentEnd;
        int contentW;
        int headerTopMargin;
        int headerHeight;
        int topMarginPx;
        int topContentMargin;
        int cellPx;
        int hGap;
        int vGap;
        int gridW;
        int gridH;
        int gridStartMargin;
        int gridEndMargin;
        int indTopMargin;
        int indBottomMargin;
        int indTotalH;
        int brightTopGap;
        int brightTopMargin;
        int brightBarH;
        int brightBottomGap;
        int appBarH;
        int mediaGap;
        int mediaW;
        int mediaH;
        int mediaY;
        boolean mediaFits;
    }

    private static boolean isPageIndicatorGone() {
        try {
            LinearLayout panel = sQsPanelRef.get();
            if (panel == null) return false;
            View indicator = (View) XposedHelpers.getObjectField(panel, "mFooterPageIndicator");
            if (indicator == null) return false;
            if (indicator.getVisibility() == View.GONE) return true;
            if (indicator.getParent() instanceof View && ((View) indicator.getParent()).getVisibility() == View.GONE) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static int[] getCoverDisplaySize(Context ctx, View refView) {
        if (refView != null) {
            try {
                View root = refView.getRootView();
                if (root != null && root.getWidth() > 0 && root.getHeight() > 0) {
                    return new int[] { root.getWidth(), root.getHeight() };
                }
            } catch (Throwable ignored) {
            }
            if (refView.getWidth() > 0 && refView.getHeight() > 0) {
                ViewParent vp = refView.getParent();
                if (vp instanceof View && ((View) vp).getWidth() > 0 && ((View) vp).getHeight() > 0) {
                    View pv = (View) vp;
                    if (pv.getWidth() >= 600 && pv.getHeight() >= 600) {
                        return new int[] { pv.getWidth(), pv.getHeight() };
                    }
                }
            }
        }
        if (ctx != null) {
            try {
                DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
                Display d1 = dm != null ? dm.getDisplay(1) : null;
                if (d1 != null) {
                    Point pt = new Point();
                    d1.getRealSize(pt);
                    if (pt.x > 0 && pt.y > 0) {
                        return new int[] { pt.x, pt.y };
                    }
                }
            } catch (Throwable ignored) {
            }
            try {
                if (ctx.getResources() != null && ctx.getResources().getDisplayMetrics() != null) {
                    int w = ctx.getResources().getDisplayMetrics().widthPixels;
                    int h = ctx.getResources().getDisplayMetrics().heightPixels;
                    if (w > 0 && h > 0) return new int[] { w, h };
                }
            } catch (Throwable ignored) {
            }
        }
        return new int[] { 1040, 1000 };
    }

    /** Returns 4-side cutout insets { left, top, right, bottom } in px for Display 1 at current rotation. */
    private static int[] getCoverCutoutInsets(Context ctx) {
        return CoverGeometry.insets(ctx);
    }

    private static float computeNaturalScale(Context ctx, View refView) {
        int[] wh = getCoverDisplaySize(ctx, refView);
        int[] cut = getCoverCutoutInsets(ctx);
        float d = getDensity(ctx);
        float availWDp = Math.max(200f, (wh[0] - cut[0] - cut[2]) / d);
        float usableHDp = Math.max(200f, (wh[1] - cut[1] - cut[3]) / d);
        float sW = availWDp / 352f;
        float sH = usableHDp / 308f;
        float s = Math.min(sW, sH);
        return Math.max(0.85f, Math.min(1.65f, s));
    }

    private static LayoutMetrics computeLayoutMetrics(Context ctx, Config cfg, View refView) {
        LayoutMetrics lm = new LayoutMetrics();
        int[] wh = getCoverDisplaySize(ctx, refView);
        lm.dispW = wh[0];
        lm.dispH = wh[1];
        int[] cut = getCoverCutoutInsets(ctx);
        lm.leftCutout = cut[0];
        lm.topCutout = cut[1];
        lm.rightCutout = cut[2];
        lm.bottomCutout = cut[3];
        lm.safeH = Math.max(dp(ctx, 220), lm.dispH - lm.bottomCutout);

        float d = getDensity(ctx);
        int usableW = Math.max(dp(ctx, 200), lm.dispW - lm.leftCutout - lm.rightCutout);
        float availWDp = usableW / d;
        float usableHDp = Math.max(200f, (lm.safeH - lm.topCutout) / d);
        lm.natScale = Math.max(0.85f, Math.min(1.65f, Math.min(availWDp / 352f, usableHDp / 308f)));

        // Unified full-width content rail inside the notch-free horizontal band
        lm.sidePad = Math.max(dp(ctx, 14), Math.round(usableW * 0.044f));
        lm.contentStart = lm.leftCutout + lm.sidePad;
        lm.contentEnd = lm.rightCutout + lm.sidePad;
        lm.contentW = Math.max(dp(ctx, 180), lm.dispW - lm.contentStart - lm.contentEnd);

        // Header geometry
        float hdrScale = Math.min(lm.natScale, 1.28f);
        lm.headerTopMargin = lm.topCutout + Math.round(dp(ctx, 8) * hdrScale);
        lm.headerHeight = Math.round(dp(ctx, 42) * hdrScale);
        int headerBottom = lm.headerTopMargin + lm.headerHeight;

        // Top margin below status header (respects user slider scaled proportionally)
        int minTop = headerBottom + Math.round(dp(ctx, 10) * hdrScale);
        int reqTop = lm.topCutout + Math.round(dp(ctx, cfg.topOffsetDp) * Math.min(lm.natScale, 1.25f));
        lm.topMarginPx = Math.max(minTop, reqTop);

        // Page indicator
        lm.indTopMargin = Math.round(dp(ctx, 7) * Math.min(lm.natScale, 1.25f));
        lm.indBottomMargin = Math.round(dp(ctx, 3) * Math.min(lm.natScale, 1.25f));
        lm.indTotalH = lm.indTopMargin + Math.round(dp(ctx, 12) * Math.min(lm.natScale, 1.25f)) + lm.indBottomMargin;
        int actualIndH = isPageIndicatorGone() ? 0 : lm.indTotalH;

        // Brightness slider (full contentW, naturally scaled pill height)
        lm.brightBarH = Math.round(dp(ctx, 42) * Math.min(lm.natScale, 1.38f));
        lm.brightTopGap = Math.round(dp(ctx, cfg.brightGapDp) * Math.min(lm.natScale, 1.25f));
        lm.brightBottomGap = Math.round(dp(ctx, 8) * Math.min(lm.natScale, 1.25f));
        int brightTotal = cfg.showBrightness ? (lm.brightTopGap + lm.brightBarH + lm.brightBottomGap) : dp(ctx, 6);

        // App shortcuts bar
        lm.appBarH = computeAppBarHeightPx(ctx, cfg, lm.natScale, lm.contentW);

        // Media panel reservation (full contentW, customizable height & slot: Top / Mid / Bottom)
        lm.mediaGap = Math.round(dp(ctx, 8) * Math.min(lm.natScale, 1.25f));
        int reqMediaH = Math.round(dp(ctx, cfg.mediaHeightDp) * Math.min(lm.natScale, 1.18f));
        int desiredMediaH = reqMediaH;
        int mediaReserve = cfg.showMedia ? (lm.mediaGap + desiredMediaH) : 0;

        // Tile sizing: scale user's tileSizeDp proportionally by natScale, clamped to fit BOTH width & safe height
        int minHGap = Math.round(dp(ctx, 10) * lm.natScale);
        int desiredCell = Math.round(dp(ctx, cfg.tileSizeDp) * lm.natScale);
        int maxCellW = (lm.contentW - Math.max(0, cfg.columns - 1) * minHGap) / Math.max(1, cfg.columns);

        int bottomMarginSafe = dp(ctx, 8);
        int usableBottom = lm.safeH - bottomMarginSafe;
        int desiredVGap = Math.round(dp(ctx, cfg.vGapDp) * Math.min(lm.natScale, 1.35f));
        int availForGrid = usableBottom - lm.topMarginPx - actualIndH - lm.appBarH - brightTotal - mediaReserve;
        if (cfg.showMedia && availForGrid < cfg.rows * dp(ctx, 42)) {
            // Try a more compact media bar before shrinking tiles too much
            desiredMediaH = Math.min(reqMediaH, Math.round(dp(ctx, 56) * Math.min(lm.natScale, 1.12f)));
            mediaReserve = lm.mediaGap + desiredMediaH;
            availForGrid = usableBottom - lm.topMarginPx - actualIndH - lm.appBarH - brightTotal - mediaReserve;
        }
        int vGap = desiredVGap;
        int maxCellH = (availForGrid - Math.max(0, cfg.rows - 1) * vGap - dp(ctx, 6)) / Math.max(1, cfg.rows);
        if (maxCellH < desiredCell && cfg.rows > 1) {
            vGap = Math.max(dp(ctx, 8), Math.round(vGap * 0.65f));
            maxCellH = (availForGrid - Math.max(0, cfg.rows - 1) * vGap - dp(ctx, 6)) / Math.max(1, cfg.rows);
        }
        int cellPx = Math.min(desiredCell, maxCellW);
        if (maxCellH > dp(ctx, 36)) {
            cellPx = Math.min(cellPx, maxCellH);
        }
        cellPx = Math.max(dp(ctx, 38), cellPx);

        // Horizontal tile gap: fill contentW edge-to-edge cleanly when Auto (hGapDp == 0)
        int hGap;
        if (cfg.hGapDp > 0) {
            int reqH = Math.round(dp(ctx, cfg.hGapDp) * lm.natScale);
            int maxH = (cfg.columns > 1) ? Math.max(dp(ctx, 6), (lm.contentW - cfg.columns * cellPx) / (cfg.columns - 1)) : 0;
            hGap = Math.min(reqH, maxH);
        } else if (cfg.columns > 1) {
            int rawGap = (lm.contentW - cfg.columns * cellPx) / (cfg.columns - 1);
            int maxNaturalGap = Math.round(cellPx * 0.72f);
            hGap = clamp(rawGap, minHGap, Math.max(minHGap, maxNaturalGap));
        } else {
            hGap = 0;
        }

        // If extra vertical room remains (e.g., 2 rows with media off & no app bar), open up vertical rhythm naturally
        int gridH = cfg.rows * cellPx + Math.max(0, cfg.rows - 1) * vGap;
        int usedBottom = lm.topMarginPx + gridH + dp(ctx, 6) + actualIndH + lm.appBarH + brightTotal + mediaReserve;
        int slack = usableBottom - usedBottom;
        if (slack > dp(ctx, 20)) {
            int extraTop = Math.min(dp(ctx, 24), slack / 4);
            int extraVGap = (cfg.rows > 1) ? Math.min(dp(ctx, 16), slack / (cfg.rows * 3)) : 0;
            int extraBrightGap = cfg.showBrightness ? Math.min(dp(ctx, 20), slack / 4) : 0;
            lm.topMarginPx += extraTop;
            vGap += extraVGap;
            lm.brightTopGap += extraBrightGap;
            brightTotal = cfg.showBrightness ? (lm.brightTopGap + lm.brightBarH + lm.brightBottomGap) : dp(ctx, 6);
            gridH = cfg.rows * cellPx + Math.max(0, cfg.rows - 1) * vGap;
        }

        lm.cellPx = cellPx;
        lm.hGap = hGap;
        lm.vGap = vGap;
        lm.gridW = cfg.columns * cellPx + Math.max(0, cfg.columns - 1) * hGap;
        lm.gridH = gridH;
        int gridExtra = Math.max(0, (lm.contentW - lm.gridW) / 2);
        lm.gridStartMargin = lm.contentStart + gridExtra;
        lm.gridEndMargin = lm.contentEnd + gridExtra;

        // Final media size & vertical slot placement (0=Top, 1=Mid, 2=Bottom) + fine Y offset
        int contentBlockAboveMid = lm.gridH + dp(ctx, 6) + actualIndH + lm.appBarH;
        int nonMediaH = contentBlockAboveMid + brightTotal;
        int availForMedia = usableBottom - lm.topMarginPx - nonMediaH - lm.mediaGap;
        lm.mediaW = lm.contentW;
        lm.mediaFits = cfg.showMedia && availForMedia >= dp(ctx, 48);
        lm.mediaH = lm.mediaFits
                ? clamp(Math.min(reqMediaH, availForMedia), dp(ctx, 48), Math.max(dp(ctx, 48), Math.min(Math.round(dp(ctx, 128) * lm.natScale), availForMedia)))
                : 0;

        int mediaSlot = lm.mediaFits ? (lm.mediaH + lm.mediaGap) : 0;
        int baseMediaY;
        if (cfg.mediaPos == 0) {
            // Top: right below status bar header, pushing tiles/apps down cleanly
            baseMediaY = lm.topMarginPx;
            lm.topContentMargin = lm.topMarginPx + mediaSlot;
            lm.brightTopMargin = lm.brightTopGap;
        } else if (cfg.mediaPos == 1) {
            // Mid: between tiles/app-shortcuts and brightness slider
            lm.topContentMargin = lm.topMarginPx;
            baseMediaY = lm.topMarginPx + contentBlockAboveMid + lm.mediaGap;
            lm.brightTopMargin = lm.brightTopGap + mediaSlot;
        } else {
            // Bottom (default): below brightness slider
            lm.topContentMargin = lm.topMarginPx;
            lm.brightTopMargin = lm.brightTopGap;
            baseMediaY = lm.topMarginPx + contentBlockAboveMid + brightTotal + lm.mediaGap;
        }

        int offsetPx = Math.round(dp(ctx, cfg.mediaOffsetYDp) * Math.min(lm.natScale, 1.25f));
        int minMediaY = headerBottom + dp(ctx, 4);
        int maxMediaY = Math.max(minMediaY, usableBottom - lm.mediaH);
        lm.mediaY = clamp(baseMediaY + offsetPx, minMediaY, maxMediaY);

        return lm;
    }

    private static void fixRootViewHeight(ViewGroup parentLayout) {
        if (parentLayout == null) return;
        // Walk ALL ancestors up to SubScreenQuickPanelWindowView so SubScreenQuickPanelRootView
        // (hardcoded 720px in XML) and any intermediate wrapper always fill 100% of Display 1.
        ensureFullScreenContainer(parentLayout);
        ViewParent vp = parentLayout.getParent();
        while (vp instanceof View) {
            View v = (View) vp;
            String cls = v.getClass().getSimpleName();
            if (cls.contains("SubScreenQuickPanelWindowView")) {
                break;
            }
            ensureFullScreenContainer(v);
            vp = v.getParent();
        }
        Object ctrl = sWindowCtrlRef.get();
        if (ctrl != null) {
            syncMaxExpandedHeight(ctrl);
        }
    }

    private static void applyTileLayoutMetrics(View tileLayout) {
        Context ctx = tileLayout.getContext();
        Config cfg = loadConfig(ctx);
        LayoutMetrics lm = computeLayoutMetrics(ctx, cfg, tileLayout);

        try {
            XposedHelpers.setIntField(tileLayout, "mColumns", cfg.columns);
            XposedHelpers.setIntField(tileLayout, "mMaxAllowedRows", cfg.rows);
            XposedHelpers.setIntField(tileLayout, "mRows", cfg.rows);
            XposedHelpers.setIntField(tileLayout, "mCellWidth", lm.cellPx);
            XposedHelpers.setIntField(tileLayout, "mCellHeight", lm.cellPx);
            XposedHelpers.setIntField(tileLayout, "mMaxCellHeight", lm.cellPx);
            XposedHelpers.setIntField(tileLayout, "mCellMarginHorizontal", lm.hGap);
            XposedHelpers.setIntField(tileLayout, "mCellMarginVertical", lm.vGap);
            XposedHelpers.setIntField(tileLayout, "mTileVerticalMargin", lm.vGap);
        } catch (Throwable ignored) {
        }
    }

    private static void enforceTileLayoutMeasure(ViewGroup tileLayout) {
        applyTileLayoutMetrics(tileLayout);
        Context ctx = tileLayout.getContext();
        Config cfg = loadConfig(ctx);
        LayoutMetrics lm = computeLayoutMetrics(ctx, cfg, tileLayout);

        int cellPx = lm.cellPx;
        int iconPx = Math.round(cellPx * (cfg.iconScalePct / 100f));
        int gridW = lm.gridW;
        int gridH = lm.gridH;

        int childSpec = View.MeasureSpec.makeMeasureSpec(cellPx, View.MeasureSpec.EXACTLY);
        try {
            Object recordsObj = XposedHelpers.getObjectField(tileLayout, "mRecords");
            if (recordsObj instanceof List) {
                List<?> records = (List<?>) recordsObj;
                for (Object rec : records) {
                    if (rec == null) continue;
                    Object tvObj = XposedHelpers.getObjectField(rec, "tileView");
                    if (!(tvObj instanceof View)) continue;
                    View tv = (View) tvObj;
                    if (tv.getVisibility() == View.GONE) continue;
                    try {
                        View bg = (View) XposedHelpers.getObjectField(tv, "mBg");
                        if (bg != null && bg.getLayoutParams() != null) {
                            bg.getLayoutParams().width = cellPx;
                            bg.getLayoutParams().height = cellPx;
                            bg.setLayoutParams(bg.getLayoutParams());
                        }
                        View icon = (View) XposedHelpers.getObjectField(tv, "mIcon");
                        if (icon != null && icon.getLayoutParams() != null) {
                            icon.getLayoutParams().width = iconPx;
                            icon.getLayoutParams().height = iconPx;
                            icon.setLayoutParams(icon.getLayoutParams());
                        }
                    } catch (Throwable ignored) {
                    }
                    tv.measure(childSpec, childSpec);
                    Integer curSt = sCoverTileStates.get(tv);
                    if (curSt != null) {
                        applyInvertedMonochromeTile(tv, curSt);
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        try {
            XposedHelpers.callMethod(tileLayout, "setMeasuredDimension", gridW, gridH);
        } catch (Throwable ignored) {
        }
    }

    private static void applyQsPanelLayout(LinearLayout panel, boolean redistributeTiles) {
        Context ctx = panel.getContext();
        Config cfg = loadConfig(ctx);

        ensureFullScreenContainer(panel);
        if (panel.getParent() instanceof ViewGroup) {
            fixRootViewHeight((ViewGroup) panel.getParent());
        }

        LayoutMetrics lm = computeLayoutMetrics(ctx, cfg, panel);

        List<String> appKeys = getAppButtonKeys(ctx);
        boolean showAppsAbove = (cfg.appPos == 0 && !appKeys.isEmpty());

        // 1. Tile container: spans full content rail (or centered if custom narrow gap)
        View qsContainer = null;
        try {
            qsContainer = (View) XposedHelpers.getObjectField(panel, "mQuickSettingsContainer");
            if (qsContainer != null && qsContainer.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) qsContainer.getLayoutParams();
                lp.width = lm.gridW;
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                lp.topMargin = showAppsAbove ? dp(ctx, 10) : lm.topContentMargin;
                lp.bottomMargin = 0;
                lp.setMarginStart(lm.gridStartMargin);
                lp.setMarginEnd(lm.gridEndMargin);
                lp.gravity = Gravity.START;
                qsContainer.setLayoutParams(lp);
            }
        } catch (Throwable ignored) {
        }

        // 2. Tile pages: apply column/row/tile size & exact page height
        int pageHeight = lm.gridH + dp(ctx, 6);
        try {
            Object tileLayout = XposedHelpers.getObjectField(panel, "mTileLayout");
            if (tileLayout != null && tileLayout.getClass().getSimpleName().contains("SubscreenPagedTileLayout")) {
                XposedHelpers.setIntField(tileLayout, "mPageHeight", pageHeight);
                Object pagesObj = XposedHelpers.getObjectField(tileLayout, "mPages");
                if (pagesObj instanceof List) {
                    List<?> pages = (List<?>) pagesObj;
                    for (Object page : pages) {
                        if (page instanceof View) {
                            applyTileLayoutMetrics((View) page);
                            ((View) page).requestLayout();
                        }
                    }
                }
                if (redistributeTiles) {
                    try {
                        XposedHelpers.setBooleanField(tileLayout, "mDistributeTiles", true);
                    } catch (Throwable ignored2) {
                    }
                    try {
                        XposedHelpers.callMethod(tileLayout, "distributeTiles");
                    } catch (Throwable ignored2) {
                    }
                }
                if (tileLayout instanceof View) {
                    View tv = (View) tileLayout;
                    ViewGroup.LayoutParams tlp = tv.getLayoutParams();
                    if (tlp != null) {
                        tlp.width = lm.gridW;
                        tlp.height = pageHeight;
                        tv.setLayoutParams(tlp);
                    }
                    tv.requestLayout();
                }
            }
        } catch (Throwable ignored) {
        }

        // 3. Page indicator spacing & monochrome white dots
        try {
            View indicator = (View) XposedHelpers.getObjectField(panel, "mFooterPageIndicator");
            if (indicator != null) {
                try {
                    XposedHelpers.callMethod(indicator, "setDefaultColor", Integer.valueOf(0x4DFFFFFF));
                } catch (Throwable ignored2) {
                }
                try {
                    XposedHelpers.callMethod(indicator, "setActiveColor", Integer.valueOf(Color.WHITE));
                } catch (Throwable ignored2) {
                }
                if (indicator.getParent() instanceof View) {
                    View indWrapper = (View) indicator.getParent();
                    if (indWrapper.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                        LinearLayout.LayoutParams ilp = (LinearLayout.LayoutParams) indWrapper.getLayoutParams();
                        ilp.topMargin = lm.indTopMargin;
                        ilp.bottomMargin = lm.indBottomMargin;
                        indWrapper.setLayoutParams(ilp);
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 4. Brightness slider: full contentW flush with header & tiles, naturally scaled bar height
        try {
            View bright = (View) XposedHelpers.getObjectField(panel, "mBrightnessView");
            if (bright != null) {
                View brightWrapper = (bright.getParent() instanceof View && bright.getParent() != panel)
                        ? (View) bright.getParent() : bright;
                brightWrapper.setVisibility(cfg.showBrightness ? View.VISIBLE : View.GONE);
                if (brightWrapper.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) brightWrapper.getLayoutParams();
                    blp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    blp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                    blp.topMargin = lm.brightTopMargin;
                    blp.bottomMargin = lm.brightBottomGap;
                    blp.setMarginStart(lm.contentStart);
                    blp.setMarginEnd(lm.contentEnd);
                    brightWrapper.setLayoutParams(blp);
                }
                if (bright != brightWrapper && bright.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams ilp = (LinearLayout.LayoutParams) bright.getLayoutParams();
                    ilp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    ilp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                    ilp.topMargin = 0;
                    ilp.bottomMargin = 0;
                    bright.setLayoutParams(ilp);
                }
                scaleBrightnessBarHeight(bright, lm.brightBarH, lm.natScale);
                styleMonochromeBrightnessBar(bright, lm.brightBarH);
            }
        } catch (Throwable ignored) {
        }

        // 5. App Shortcut Buttons bar/grid (full contentW rail)
        updateAppShortcutBar(panel, qsContainer, cfg, appKeys, lm);

        // Keep native media panel aligned below brightness, app shortcuts & tiles
        ViewGroup parent = sParentLayoutRef.get();
        if (parent != null) {
            applyMediaPanelLayout(parent);
        }

        restyleAllCoverTiles();
        panel.requestLayout();
    }

    private static void updateAppShortcutBar(
            LinearLayout panel, View qsContainer, Config cfg,
            List<String> appKeys, LayoutMetrics lm) {
        if (panel == null) return;
        Context ctx = panel.getContext();
        View existing = panel.findViewWithTag(APP_BAR_TAG);
        if (existing != null) {
            panel.removeView(existing);
        }
        if (cfg.appPos == 2 || appKeys == null || appKeys.isEmpty()) {
            return;
        }

        LinearLayout bar = new LinearLayout(ctx);
        bar.setTag(APP_BAR_TAG);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setGravity(Gravity.CENTER_HORIZONTAL);

        int barW = lm.contentW;
        int cols = Math.max(3, Math.min(6, cfg.appCols));
        int btnPx = Math.round(dp(ctx, cfg.appSizeDp) * Math.min(lm.natScale, 1.35f));
        int iconPad = (cfg.appStyle == 3) ? dp(ctx, 2) : Math.round(dp(ctx, 8) * Math.min(lm.natScale, 1.35f));
        int minGap = dp(ctx, 6);
        if (cols * btnPx + (cols - 1) * minGap > barW) {
            btnPx = Math.max(dp(ctx, 32), (barW - minGap * (cols - 1)) / cols);
        }
        int colGap = Math.max(minGap, (barW - cols * btnPx) / Math.max(1, cols - 1));

        int total = appKeys.size();
        int numRows = (total + cols - 1) / cols;
        for (int r = 0; r < numRows; r++) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (r > 0) rlp.topMargin = dp(ctx, 8);

            for (int c = 0; c < cols; c++) {
                int idx = r * cols + c;
                if (idx >= total) break;
                final String key = appKeys.get(idx);
                AppShortcutItem item = resolveAppShortcut(ctx, key);
                if (item == null) continue;

                LinearLayout cell = new LinearLayout(ctx);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                cell.setClickable(true);
                cell.setFocusable(true);
                cell.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        try {
                            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        } catch (Throwable ignored) {
                        }
                        launchAppShortcutOnCover(v.getContext(), key);
                    }
                });

                FrameLayout iconWrap = new FrameLayout(ctx);
                if (cfg.appStyle != 3) {
                    GradientDrawable bg = new GradientDrawable();
                    if (cfg.appStyle == 0) {
                        bg.setShape(GradientDrawable.OVAL);
                        bg.setColor(0xFF000000);
                        bg.setStroke(Math.max(1, dp(ctx, 1.0f)), 0x52FFFFFF);
                    } else if (cfg.appStyle == 1) {
                        bg.setShape(GradientDrawable.RECTANGLE);
                        bg.setCornerRadius(Math.round(dp(ctx, 14) * Math.min(lm.natScale, 1.35f)));
                        bg.setColor(0xFF0F0F10);
                        bg.setStroke(Math.max(1, dp(ctx, 1.0f)), 0x45FFFFFF);
                    } else {
                        bg.setShape(GradientDrawable.RECTANGLE);
                        bg.setCornerRadius(Math.round(dp(ctx, 14) * Math.min(lm.natScale, 1.35f)));
                        bg.setColor(0x28FFFFFF);
                    }
                    iconWrap.setBackground(bg);
                }

                ImageView iv = new ImageView(ctx);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                if (item.icon != null) {
                    Drawable d = item.icon.mutate();
                    if (cfg.appMono) {
                        d.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_ATOP);
                    }
                    iv.setImageDrawable(d);
                }
                FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                ivLp.setMargins(iconPad, iconPad, iconPad, iconPad);
                iconWrap.addView(iv, ivLp);
                cell.addView(iconWrap, new LinearLayout.LayoutParams(btnPx, btnPx));

                if (cfg.appLabels) {
                    TextView tv = new TextView(ctx);
                    tv.setText(item.label);
                    tv.setTextColor(0xF0FFFFFF);
                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f * Math.min(lm.natScale, 1.2f));
                    tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                    tv.setSingleLine(true);
                    tv.setEllipsize(TextUtils.TruncateAt.END);
                    tv.setGravity(Gravity.CENTER_HORIZONTAL);
                    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                            btnPx + dp(ctx, 16), ViewGroup.LayoutParams.WRAP_CONTENT);
                    tlp.topMargin = dp(ctx, 4);
                    cell.addView(tv, tlp);
                }

                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (c > 0) clp.setMarginStart(Math.max(dp(ctx, 4), colGap - (cfg.appLabels ? dp(ctx, 16) : 0)));
                row.addView(cell, clp);
            }
            bar.addView(row, rlp);
        }

        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(barW, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.setMarginStart(lm.contentStart);
        barLp.setMarginEnd(lm.contentEnd);
        barLp.gravity = Gravity.START;

        int insertIdx = panel.getChildCount();
        if (cfg.appPos == 0) {
            barLp.topMargin = lm.topContentMargin;
            barLp.bottomMargin = dp(ctx, 4);
            insertIdx = (qsContainer != null && panel.indexOfChild(qsContainer) >= 0)
                    ? panel.indexOfChild(qsContainer) : 0;
        } else {
            barLp.topMargin = dp(ctx, 8);
            barLp.bottomMargin = dp(ctx, 4);
            // Insert right before brightness view if found, otherwise append at end
            try {
                View bright = (View) XposedHelpers.getObjectField(panel, "mBrightnessView");
                if (bright != null) {
                    View bw = (bright.getParent() instanceof View && bright.getParent() != panel)
                            ? (View) bright.getParent() : bright;
                    int bIdx = panel.indexOfChild(bw);
                    if (bIdx >= 0) insertIdx = bIdx;
                }
            } catch (Throwable ignored) {
            }
        }
        panel.addView(bar, Math.max(0, Math.min(insertIdx, panel.getChildCount())), barLp);
    }

    private static int computeAppBarHeightPx(Context ctx, Config cfg, float natScale, int contentW) {
        if (cfg.appPos == 2) return 0;
        List<String> keys = getAppButtonKeys(ctx);
        if (keys.isEmpty()) return 0;
        int cols = Math.max(3, Math.min(6, cfg.appCols));
        int rows = (keys.size() + cols - 1) / cols;
        int btnPx = Math.round(dp(ctx, cfg.appSizeDp) * Math.min(natScale, 1.35f));
        int minGap = dp(ctx, 6);
        if (cols * btnPx + (cols - 1) * minGap > contentW) {
            btnPx = Math.max(dp(ctx, 32), (contentW - minGap * (cols - 1)) / cols);
        }
        int rowH = btnPx + (cfg.appLabels ? Math.round(dp(ctx, 22) * Math.min(natScale, 1.2f)) : 0);
        return dp(ctx, 14) + rows * rowH + Math.max(0, rows - 1) * dp(ctx, 8);
    }

    private static int computeMediaPanelY(View parentView) {
        Context ctx = parentView.getContext();
        Config cfg = loadConfig(ctx);
        LayoutMetrics lm = computeLayoutMetrics(ctx, cfg, parentView);
        return lm.mediaY;
    }

    private static int computeMediaPanelX(View parentView) {
        Context ctx = parentView.getContext();
        Config cfg = loadConfig(ctx);
        LayoutMetrics lm = computeLayoutMetrics(ctx, cfg, parentView);
        return lm.contentStart;
    }

    private static void applyMediaPanelLayout(ViewGroup parentLayout) {
        try {
            Context ctx = parentLayout.getContext();
            Config cfg = loadConfig(ctx);
            View mediaView = (View) XposedHelpers.getObjectField(parentLayout, "mMediaPanelView");
            if (mediaView == null) return;

            LayoutMetrics lm = computeLayoutMetrics(ctx, cfg, parentLayout);
            if (!lm.mediaFits) {
                mediaView.setVisibility(View.GONE);
            } else {
                mediaView.setVisibility(View.VISIBLE);
                ViewGroup.LayoutParams mlp = mediaView.getLayoutParams();
                boolean lpChanged = false;
                if (mlp != null) {
                    if (mlp.width != lm.mediaW || mlp.height != lm.mediaH) {
                        mlp.width = lm.mediaW;
                        mlp.height = lm.mediaH;
                        lpChanged = true;
                    }
                    if (mlp instanceof FrameLayout.LayoutParams) {
                        FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) mlp;
                        int wantGrav = Gravity.TOP | Gravity.START;
                        if (flp.gravity != wantGrav || flp.leftMargin != 0 || flp.rightMargin != 0
                                || flp.topMargin != 0 || flp.bottomMargin != 0) {
                            flp.gravity = wantGrav;
                            flp.leftMargin = 0;
                            flp.rightMargin = 0;
                            flp.topMargin = 0;
                            flp.bottomMargin = 0;
                            lpChanged = true;
                        }
                    }
                    if (lpChanged) {
                        mediaView.setLayoutParams(mlp);
                    }
                }
                mediaView.setTranslationX(lm.contentStart);
                mediaView.setTranslationY(lm.mediaY);
                enlargeSubtreeText(mediaView, 14.5f * Math.min(lm.natScale, 1.15f), 1.12f);
                styleMonochromeMediaPanel(mediaView, ctx, lm.mediaH);
            }
        } catch (Throwable ignored) {
        }
    }

    static List<String> getSpecList(Context ctx, String settingsKey) {
        List<String> list = new ArrayList<>();
        try {
            String raw = Settings.Secure.getString(ctx.getContentResolver(), settingsKey);
            if (!TextUtils.isEmpty(raw)) {
                for (String s : raw.split(",")) {
                    String t = s.trim();
                    if (!t.isEmpty() && !list.contains(t)) {
                        list.add(t);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return list;
    }

    /**
     * Clean native-style pencil vector drawable for the header Edit button.
     */
    private static final class PencilDrawable extends Drawable {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final float mDensity;

        PencilDrawable(int color, float density) {
            mDensity = density;
            mPaint.setColor(color);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setStrokeWidth(Math.max(1.5f, 1.6f * density));
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            if (w <= 0 || h <= 0) return;
            float s = Math.min(w, h);
            float ox = b.left + (w - s) * 0.5f;
            float oy = b.top + (h - s) * 0.5f;

            mPath.reset();
            // Pencil body diagonal
            mPath.moveTo(ox + s * 0.18f, oy + s * 0.82f);
            mPath.lineTo(ox + s * 0.24f, oy + s * 0.60f);
            mPath.lineTo(ox + s * 0.66f, oy + s * 0.18f);
            mPath.lineTo(ox + s * 0.82f, oy + s * 0.34f);
            mPath.lineTo(ox + s * 0.40f, oy + s * 0.76f);
            mPath.close();
            canvas.drawPath(mPath, mPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            mPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            mPaint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
