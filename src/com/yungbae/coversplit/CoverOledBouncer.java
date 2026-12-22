package com.yungbae.coversplit;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.OvalShape;
import android.graphics.drawable.shapes.RoundRectShape;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Pure Black & White OLED Lockscreen Passcode (PIN / Password / Pattern) theme
 * for Galaxy Z Flip 5 (Android 16 / One UI 8.5):
 *
 *  - Cover Screen (Display 1): hooks AODService SubLauncherBouncer* views
 *    (SubLauncherBouncerContainer, SubLauncherBouncerView, SubLauncherBouncerSecurityContainer,
 *    SubLauncherPinInputView, PinNumPadKey, PinTextView, SubLauncherPasswordInputView,
 *    SubLauncherLockPatternView, SubLauncherBouncerIconView, SubLauncherBouncerMessageView).
 *  - Inner Screen (Display 0): hooks SystemUI Keyguard bouncer views
 *    (KeyguardBouncerContainer, KeyguardSecSecurityContainer, KeyguardSecPINView,
 *    KeyguardSecPinBasedInputView, KeyguardSecPasswordView, KeyguardSecPatternView,
 *    SecNumPadKey, SecPasswordTextView, SecLockPatternView, BouncerKeyguardMessageArea,
 *    SecLockIconView).
 *
 * Aesthetic (matches flippery / Control Center / Notification Shade / App Grid):
 *  - Pure #FF000000 OLED black backdrop (strips Samsung's gray blur/wallpaper wash).
 *  - Pure #FF000000 black circular keys with crisp #52FFFFFF white rim & #55FFFFFF white press ripple.
 *  - Pure #FFFFFFFF white digits, PIN dots, password text, pattern path/dots, icons & messages
 *    with muted #99FFFFFF secondary hints/klondike letters.
 *  - Live toggleable via Settings.Global "coversplit_oled_bouncer" (default ON).
 */
public final class CoverOledBouncer {

    private static final String TAG = "CoverSplit:OledBouncer: ";
    public static final String KEY_OLED_BOUNCER = "coversplit_oled_bouncer";

    private static final int COL_BLACK = 0xFF000000;
    private static final int COL_WHITE = 0xFFFFFFFF;
    private static final int COL_SUBTEXT = 0x9EFFFFFF;
    private static final int COL_RIM = 0x52FFFFFF;
    private static final int COL_RIM_STRONG = 0x70FFFFFF;
    private static final int COL_RIM_SUBTLE = 0x3AFFFFFF;
    private static final int COL_RIPPLE = 0x55FFFFFF;

    private static final Set<ClassLoader> sHookedAodClassLoaders =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<ClassLoader, Boolean>()));
    private static volatile boolean sSystemUiHooked = false;
    private static volatile Method sSemSetBlurInfoMethod = null;
    private static volatile boolean sSemSetBlurInfoChecked = false;
    private static volatile boolean sCachedEnabled = true;
    private static volatile long sLastSettingCheckMs = 0L;

    private CoverOledBouncer() {
    }

    public static boolean isEnabled(Context ctx) {
        long now = System.currentTimeMillis();
        if (ctx != null && (now - sLastSettingCheckMs > 1200L)) {
            sLastSettingCheckMs = now;
            try {
                sCachedEnabled = Settings.Global.getInt(ctx.getContentResolver(), KEY_OLED_BOUNCER, 1) != 0;
            } catch (Throwable ignored) {
                sCachedEnabled = true;
            }
        }
        return sCachedEnabled;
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

    private static int dp(Context ctx, float v) {
        return Math.round(v * getDensity(ctx));
    }

    private static void clearSemBlur(View v) {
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
                sSemSetBlurInfoMethod.invoke(v, new Object[]{ null });
            }
        } catch (Throwable ignored) {
        }
    }

    private static Drawable makeOledCircleKeyDrawable(Context ctx, int strokeColor, float strokeDp) {
        GradientDrawable content = new GradientDrawable();
        content.setShape(GradientDrawable.OVAL);
        content.setColor(COL_BLACK);
        content.setStroke(Math.max(1, dp(ctx, strokeDp)), strokeColor);

        ShapeDrawable mask = new ShapeDrawable(new OvalShape());
        mask.getPaint().setColor(COL_WHITE);

        return new RippleDrawable(ColorStateList.valueOf(COL_RIPPLE), content, mask);
    }

    private static Drawable makeOledPillDrawable(Context ctx, int fillColor, int strokeColor, float strokeDp, float radiusDp) {
        float r = dp(ctx, radiusDp);
        GradientDrawable content = new GradientDrawable();
        content.setShape(GradientDrawable.RECTANGLE);
        content.setCornerRadius(r);
        content.setColor(fillColor);
        if (strokeColor != 0) {
            content.setStroke(Math.max(1, dp(ctx, strokeDp)), strokeColor);
        }

        float[] radii = new float[]{ r, r, r, r, r, r, r, r };
        ShapeDrawable mask = new ShapeDrawable(new RoundRectShape(radii, null, null));
        mask.getPaint().setColor(COL_WHITE);

        return new RippleDrawable(ColorStateList.valueOf(COL_RIPPLE), content, mask);
    }

    private static void tintImageViewWhite(ImageView iv) {
        if (iv == null) return;
        try {
            iv.setImageTintList(ColorStateList.valueOf(COL_WHITE));
            iv.setColorFilter(COL_WHITE, PorterDuff.Mode.SRC_IN);
            Drawable d = iv.getDrawable();
            if (d != null) {
                d.mutate().setTint(COL_WHITE);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void tintLottieWhite(View v) {
        if (v == null) return;
        try {
            if (v instanceof ImageView) {
                ((ImageView) v).setColorFilter(new PorterDuffColorFilter(COL_WHITE, PorterDuff.Mode.SRC_ATOP));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void applyPureBlackBackdrop(View v) {
        if (v == null) return;
        clearSemBlur(v);
        try {
            Drawable cur = v.getBackground();
            if (!(cur instanceof ColorDrawable) || ((ColorDrawable) cur).getColor() != COL_BLACK) {
                v.setBackground(new ColorDrawable(COL_BLACK));
            }
            v.setBackgroundTintList(null);
        } catch (Throwable ignored) {
        }
    }

    // =========================================================================
    // 1. COVER SCREEN (DISPLAY 1) — AODService SubLauncherBouncer* Hooks
    // =========================================================================

    public static void installAodHooks(final ClassLoader aodCl) {
        if (aodCl == null || !sHookedAodClassLoaders.add(aodCl)) return;
        int hooked = 0;

        // 1a. SubLauncherBouncerContainer (pure OLED black backdrop when visible)
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.sublauncher.presentation.view.bouncer.SubLauncherBouncerContainer", aodCl);
            if (cls != null) {
                XposedBridge.hookAllConstructors(cls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            styleCoverBouncerBackdrop((View) param.thisObject, false);
                        }
                    }
                });
                XposedBridge.hookAllMethods(cls, "onVisibleChanged", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!(param.thisObject instanceof View)) return;
                        boolean vis = param.args != null && param.args.length > 0 && Boolean.TRUE.equals(param.args[0]);
                        styleCoverBouncerBackdrop((View) param.thisObject, vis);
                    }
                });
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        // 1b. SubLauncherBouncerView & SubLauncherBouncerSecurityContainer
        try {
            Class<?> viewCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.sublauncher.presentation.view.bouncer.SubLauncherBouncerView", aodCl);
            if (viewCls != null) {
                XposedBridge.hookAllConstructors(viewCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            styleCoverBouncerBackdrop((View) param.thisObject, true);
                        }
                    }
                });
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        try {
            Class<?> secCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.sublauncher.presentation.view.bouncer.SubLauncherBouncerSecurityContainer", aodCl);
            if (secCls != null) {
                XposedBridge.hookAllMethods(secCls, "onFinishInflate", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            styleCoverBouncerBackdrop((View) param.thisObject, true);
                        }
                    }
                });
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        // 1c. SubLauncherPinInputView (keypad, dots, delete & OK buttons)
        try {
            Class<?> pinCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.sublauncher.presentation.view.bouncer.SubLauncherPinInputView", aodCl);
            if (pinCls != null) {
                XC_MethodHook stylePinAfter = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            styleCoverPinInputView((View) param.thisObject);
                        }
                    }
                };
                XposedBridge.hookAllMethods(pinCls, "updatePinStyle", stylePinAfter);
                XposedBridge.hookAllMethods(pinCls, "setPinBackground", stylePinAfter);
                XposedBridge.hookAllMethods(pinCls, "setOkButtonEnabled", stylePinAfter);
                XposedBridge.hookAllMethods(pinCls, "show", stylePinAfter);
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        // 1d. PinNumPadKey (individual digit keys 0..9 on Cover Screen)
        try {
            Class<?> keyCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.sublauncher.presentation.view.bouncer.PinNumPadKey", aodCl);
            if (keyCls != null) {
                XC_MethodHook keyAfter = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            styleCoverNumPadKey((View) param.thisObject);
                        }
                    }
                };
                XposedBridge.hookAllConstructors(keyCls, keyAfter);
                XposedBridge.hookAllMethods(keyCls, "setPinNumPadKeyText", keyAfter);
                XposedBridge.hookAllMethods(keyCls, "setPinNumPadKeyImage", keyAfter);
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        // 1e. PinTextView (Cover Screen PIN entry dots)
        try {
            Class<?> ptCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.sublauncher.presentation.view.bouncer.PinTextView", aodCl);
            if (ptCls != null) {
                XposedBridge.hookAllMethods(ptCls, "setPinTextViewColor", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!(param.thisObject instanceof View)) return;
                        if (!isEnabled(((View) param.thisObject).getContext())) return;
                        if (param.args != null && param.args.length > 0) {
                            param.args[0] = Integer.valueOf(COL_WHITE);
                        }
                    }
                });
                XposedBridge.hookAllConstructors(ptCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof TextView) {
                            styleCoverPinTextView((TextView) param.thisObject);
                        }
                    }
                });
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        // 1f. SubLauncherPasswordInputView (Cover Screen password field)
        try {
            Class<?> pwdCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.sublauncher.presentation.view.bouncer.SubLauncherPasswordInputView", aodCl);
            if (pwdCls != null) {
                XposedBridge.hookAllMethods(pwdCls, "updatePasswordColor", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!(param.thisObject instanceof View)) return;
                        if (!isEnabled(((View) param.thisObject).getContext())) return;
                        if (param.args != null && param.args.length >= 2) {
                            param.args[0] = Integer.valueOf(COL_WHITE);
                            param.args[1] = Boolean.FALSE;
                        }
                    }
                });
                XposedBridge.hookAllMethods(pwdCls, "updatePasswordViewColor", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            styleCoverPasswordInputView((View) param.thisObject);
                        }
                    }
                });
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        // 1g. SubLauncherLockPatternView (Cover Screen pattern lock)
        try {
            Class<?> patCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.sublauncher.presentation.view.bouncer.SubLauncherLockPatternView", aodCl);
            if (patCls != null) {
                XC_MethodHook patAfter = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            styleCoverPatternView((View) param.thisObject);
                        }
                    }
                };
                XposedBridge.hookAllMethods(patCls, "updateViewStyle", patAfter);
                XposedBridge.hookAllMethods(patCls, "setPathPaintColor", patAfter);
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        // 1h. SubLauncherBouncerIconView & SubLauncherBouncerMessageView
        try {
            Class<?> icoCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.sublauncher.presentation.view.bouncer.SubLauncherBouncerIconView", aodCl);
            if (icoCls != null) {
                XposedBridge.hookAllMethods(icoCls, "setIconColor", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!(param.thisObject instanceof View)) return;
                        if (!isEnabled(((View) param.thisObject).getContext())) return;
                        if (param.args != null && param.args.length > 0) {
                            param.args[0] = Integer.valueOf(COL_WHITE);
                        }
                    }
                });
                XposedBridge.hookAllMethods(icoCls, "updateIconColor", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View && isEnabled(((View) param.thisObject).getContext())) {
                            tintLottieWhite((View) param.thisObject);
                        }
                    }
                });
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        try {
            Class<?> msgCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.app.sublauncher.presentation.view.bouncer.SubLauncherBouncerMessageView", aodCl);
            if (msgCls != null) {
                XposedBridge.hookAllMethods(msgCls, "handleMessageUiStateChange", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View && isEnabled(((View) param.thisObject).getContext())) {
                            forceSubtreeMonochromeText((View) param.thisObject);
                        }
                    }
                });
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        if (hooked > 0) {
            XposedBridge.log(TAG + "Installed " + hooked + " Cover Screen OLED bouncer hooks on AOD plugin");
        }
    }

    public static void styleCoverNode(View node) {
        if (node == null || !isEnabled(node.getContext())) return;
        String simple = node.getClass().getSimpleName();
        if ("SubLauncherPinInputView".equals(simple)) {
            styleCoverPinInputView(node);
        } else if ("SubLauncherPasswordInputView".equals(simple)) {
            styleCoverPasswordInputView(node);
        } else if ("SubLauncherLockPatternView".equals(simple)) {
            styleCoverPatternView(node);
        } else if ("PinNumPadKey".equals(simple)) {
            styleCoverNumPadKey(node);
        } else if ("PinTextView".equals(simple) && node instanceof TextView) {
            styleCoverPinTextView((TextView) node);
        } else if ("SubLauncherBouncerIconView".equals(simple)) {
            tintLottieWhite(node);
        } else if ("SubLauncherBouncerMessageView".equals(simple)) {
            forceSubtreeMonochromeText(node);
        } else if (simple.contains("SubLauncherBouncer")) {
            styleCoverBouncerBackdrop(node, node.getVisibility() == View.VISIBLE);
        }
    }

    private static void styleCoverBouncerBackdrop(View bouncerView, boolean forceVisibleBackdrop) {
        if (bouncerView == null) return;
        Context ctx = bouncerView.getContext();
        if (!isEnabled(ctx)) return;
        if (!forceVisibleBackdrop && bouncerView.getVisibility() != View.VISIBLE) return;

        applyPureBlackBackdrop(bouncerView);
        // Walk up to SubLauncherBouncerContainer (never past it onto SubLauncher wallpaper!)
        ViewParent vp = bouncerView.getParent();
        for (int depth = 0; depth < 4 && vp instanceof View; depth++) {
            View pv = (View) vp;
            String name = pv.getClass().getSimpleName();
            if (name.contains("Bouncer")) {
                applyPureBlackBackdrop(pv);
                if (name.contains("SubLauncherBouncerContainer")) break;
            } else {
                break;
            }
            vp = pv.getParent();
        }
        // Clear any blur scrim child views inside the bouncer container
        if (bouncerView instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) bouncerView;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View ch = vg.getChildAt(i);
                if (ch == null) continue;
                String cn = ch.getClass().getSimpleName();
                if (cn.contains("Blur") || cn.contains("Scrim") || cn.contains("BouncerView")
                        || cn.contains("BouncerSecurityContainer")) {
                    clearSemBlur(ch);
                    if (cn.contains("Blur") || cn.contains("Scrim")) {
                        applyPureBlackBackdrop(ch);
                    }
                }
            }
        }
    }

    private static void styleCoverNumPadKey(View keyView) {
        if (keyView == null) return;
        Context ctx = keyView.getContext();
        if (!isEnabled(ctx)) return;
        try {
            clearSemBlur(keyView);
            keyView.setBackground(makeOledCircleKeyDrawable(ctx, COL_RIM, 1.15f));
            keyView.setBackgroundTintList(null);
            if (keyView instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) keyView;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    View ch = vg.getChildAt(i);
                    if (ch instanceof TextView) {
                        ((TextView) ch).setTextColor(COL_WHITE);
                    } else if (ch instanceof ImageView) {
                        tintImageViewWhite((ImageView) ch);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void styleCoverPinTextView(TextView tv) {
        if (tv == null || !isEnabled(tv.getContext())) return;
        try {
            tv.setTextColor(COL_WHITE);
            Object paintObj = XposedHelpers.getObjectField(tv, "drawPaint");
            if (paintObj instanceof Paint) {
                ((Paint) paintObj).setColor(COL_WHITE);
            }
            tv.invalidate();
        } catch (Throwable ignored) {
        }
    }

    private static void styleCoverPinInputView(View pinInputView) {
        if (pinInputView == null) return;
        Context ctx = pinInputView.getContext();
        if (!isEnabled(ctx)) return;
        try {
            styleCoverBouncerBackdrop(pinInputView, true);
            pinInputView.setBackground(null);

            Object buttonsObj = XposedHelpers.getObjectField(pinInputView, "numberButtons");
            if (buttonsObj instanceof List) {
                for (Object b : (List<?>) buttonsObj) {
                    if (b instanceof View) {
                        styleCoverNumPadKey((View) b);
                    }
                }
            }

            Object binding = XposedHelpers.getObjectField(pinInputView, "binding");
            if (binding != null) {
                try {
                    Object pt = XposedHelpers.getObjectField(binding, "i0");
                    if (pt instanceof TextView) {
                        styleCoverPinTextView((TextView) pt);
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Object delObj = XposedHelpers.getObjectField(binding, "V");
                    if (delObj instanceof ImageView) {
                        ImageView delBtn = (ImageView) delObj;
                        tintImageViewWhite(delBtn);
                        delBtn.setBackground(makeOledCircleKeyDrawable(ctx, COL_RIM_SUBTLE, 1.0f));
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Object okObj = XposedHelpers.getObjectField(binding, "g0");
                    if (okObj instanceof TextView) {
                        TextView okBtn = (TextView) okObj;
                        boolean okEn = false;
                        try {
                            okEn = XposedHelpers.getBooleanField(pinInputView, "okButtonEnabled");
                        } catch (Throwable ignored2) {
                            okEn = okBtn.isEnabled();
                        }
                        if (okEn) {
                            okBtn.setTextColor(COL_BLACK);
                            okBtn.setBackground(makeOledPillDrawable(ctx, COL_WHITE, COL_WHITE, 1.0f, 99f));
                        } else {
                            okBtn.setTextColor(0x55FFFFFF);
                            okBtn.setBackground(makeOledCircleKeyDrawable(ctx, COL_RIM_SUBTLE, 1.0f));
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void styleCoverPasswordInputView(View pwdView) {
        if (pwdView == null) return;
        Context ctx = pwdView.getContext();
        if (!isEnabled(ctx)) return;
        try {
            styleCoverBouncerBackdrop(pwdView, true);
            pwdView.setBackground(null);

            Object binding = XposedHelpers.getObjectField(pwdView, "binding");
            if (binding != null) {
                try {
                    Object box = XposedHelpers.getObjectField(binding, "a");
                    if (box instanceof View) {
                        ((View) box).setBackground(makeOledPillDrawable(ctx, COL_BLACK, COL_RIM_STRONG, 1.25f, 24f));
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Object et = XposedHelpers.getObjectField(binding, "b");
                    if (et instanceof TextView) {
                        TextView tv = (TextView) et;
                        tv.setTextColor(COL_WHITE);
                        tv.setHintTextColor(COL_SUBTEXT);
                    }
                } catch (Throwable ignored) {
                }
            }
            try {
                Object d1 = XposedHelpers.getObjectField(pwdView, "passwordShowingButtonImage");
                if (d1 instanceof Drawable) ((Drawable) d1).mutate().setTint(COL_WHITE);
            } catch (Throwable ignored) {
            }
            try {
                Object d2 = XposedHelpers.getObjectField(pwdView, "passwordHidingButtonImage");
                if (d2 instanceof Drawable) ((Drawable) d2).mutate().setTint(COL_WHITE);
            } catch (Throwable ignored) {
            }
            forceSubtreeMonochromeText(pwdView);
        } catch (Throwable ignored) {
        }
    }

    private static void styleCoverPatternView(View patView) {
        if (patView == null || !isEnabled(patView.getContext())) return;
        try {
            styleCoverBouncerBackdrop(patView, true);
            try { XposedHelpers.setBooleanField(patView, "isDecoPatternEnabled", false); } catch (Throwable ignored) {}
            try { XposedHelpers.setBooleanField(patView, "isWhiteWallpaper", false); } catch (Throwable ignored) {}
            try {
                XposedHelpers.callMethod(patView, "setColors",
                        Integer.valueOf(COL_WHITE), Integer.valueOf(COL_WHITE), Integer.valueOf(0x99FFFFFF));
            } catch (Throwable ignored) {
            }
            try {
                Object paintObj = XposedHelpers.getObjectField(patView, "mPathPaint");
                if (paintObj instanceof Paint) {
                    ((Paint) paintObj).setColor(COL_WHITE);
                }
            } catch (Throwable ignored) {
            }
            patView.invalidate();
        } catch (Throwable ignored) {
        }
    }

    // =========================================================================
    // 2. INNER SCREEN (DISPLAY 0) — SystemUI Keyguard Bouncer Hooks
    // =========================================================================

    public static void installSystemUiHooks(final ClassLoader cl) {
        if (cl == null || sSystemUiHooked) return;
        sSystemUiHooked = true;
        int hooked = 0;

        // 2a. KeyguardBouncerContainer (Window "Bouncer" root)
        try {
            Class<?> kbcCls = XposedHelpers.findClassIfExists("com.android.keyguard.KeyguardBouncerContainer", cl);
            if (kbcCls != null) {
                XC_MethodHook kbcHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            styleInnerBouncerContainer((View) param.thisObject);
                        }
                    }
                };
                XposedBridge.hookAllConstructors(kbcCls, kbcHook);
                XposedBridge.hookAllMethods(kbcCls, "checkBackInvokedCallback", kbcHook);
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        // 2b. KeyguardSecurityContainer & KeyguardSecSecurityContainer
        try {
            Class<?> scCls = XposedHelpers.findClassIfExists("com.android.keyguard.KeyguardSecurityContainer", cl);
            if (scCls != null) {
                XC_MethodHook scHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            styleInnerSecurityContainer((View) param.thisObject);
                        }
                    }
                };
                XposedBridge.hookAllMethods(scCls, "onFinishInflate", scHook);
                XposedBridge.hookAllMethods(scCls, "updateChildren", scHook);
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        // 2c. KeyguardSecPinBasedInputView & KeyguardSecPINView
        try {
            Class<?> pinBaseCls = XposedHelpers.findClassIfExists("com.android.keyguard.KeyguardSecPinBasedInputView", cl);
            if (pinBaseCls != null) {
                XC_MethodHook pinHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            styleInnerPinView((View) param.thisObject);
                        }
                    }
                };
                XposedBridge.hookAllMethods(pinBaseCls, "onFinishInflate", pinHook);
                XposedBridge.hookAllMethods(pinBaseCls, "onAttachedToWindow", pinHook);
                XposedBridge.hookAllMethods(pinBaseCls, "onVisibilityChanged", pinHook);
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        // 2d. SecNumPadKey (individual digit keys 0..9 on Inner Screen)
        try {
            Class<?> keyCls = XposedHelpers.findClassIfExists("com.android.keyguard.SecNumPadKey", cl);
            if (keyCls != null) {
                XC_MethodHook keyHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            styleInnerNumPadKey((View) param.thisObject);
                        }
                    }
                };
                XposedBridge.hookAllMethods(keyCls, "onFinishInflate", keyHook);
                XposedBridge.hookAllMethods(keyCls, "onAttachedToWindow", keyHook);
                XposedBridge.hookAllMethods(keyCls, "updateViewStyle", keyHook);
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        // 2e. SecPasswordTextView (PIN entry dots on Inner Screen)
        try {
            Class<?> ptCls = XposedHelpers.findClassIfExists("com.android.keyguard.SecPasswordTextView", cl);
            if (ptCls != null) {
                XC_MethodHook ptHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            styleInnerPasswordTextView((View) param.thisObject);
                        }
                    }
                };
                XposedBridge.hookAllMethods(ptCls, "onFinishInflate", ptHook);
                XposedBridge.hookAllMethods(ptCls, "updateStyle", ptHook);
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        // 2f. KeyguardSecPasswordView (Inner Screen password entry)
        try {
            Class<?> pwdCls = XposedHelpers.findClassIfExists("com.android.keyguard.KeyguardSecPasswordView", cl);
            if (pwdCls != null) {
                XC_MethodHook pwdHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            styleInnerPasswordView((View) param.thisObject);
                        }
                    }
                };
                XposedBridge.hookAllMethods(pwdCls, "onFinishInflate", pwdHook);
                XposedBridge.hookAllMethods(pwdCls, "onAttachedToWindow", pwdHook);
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        // 2g. KeyguardSecPatternView & SecLockPatternView (Inner Screen pattern lock)
        try {
            Class<?> patCls = XposedHelpers.findClassIfExists("com.android.keyguard.SecLockPatternView", cl);
            if (patCls != null) {
                XposedBridge.hookAllMethods(patCls, "updateViewStyle", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            styleInnerPatternView((View) param.thisObject);
                        }
                    }
                });
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        try {
            Class<?> patViewCls = XposedHelpers.findClassIfExists("com.android.keyguard.KeyguardSecPatternView", cl);
            if (patViewCls != null) {
                XC_MethodHook pvHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof View) {
                            styleInnerSecurityAncestorBackdrop((View) param.thisObject);
                            forceSubtreeMonochromeText((View) param.thisObject);
                        }
                    }
                };
                XposedBridge.hookAllMethods(patViewCls, "onFinishInflate", pvHook);
                XposedBridge.hookAllMethods(patViewCls, "onAttachedToWindow", pvHook);
                XposedBridge.hookAllMethods(patViewCls, "onVisibilityChanged", pvHook);
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        // 2h. BouncerKeyguardMessageArea & SecLockIconView
        try {
            Class<?> msgCls = XposedHelpers.findClassIfExists("com.android.keyguard.BouncerKeyguardMessageArea", cl);
            if (msgCls != null) {
                XC_MethodHook msgHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject instanceof TextView && isEnabled(((TextView) param.thisObject).getContext())) {
                            ((TextView) param.thisObject).setTextColor(COL_WHITE);
                        }
                    }
                };
                XposedBridge.hookAllMethods(msgCls, "onFinishInflate", msgHook);
                XposedBridge.hookAllMethods(msgCls, "onThemeChanged", msgHook);
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        try {
            Class<?> lockCls = XposedHelpers.findClassIfExists("com.android.keyguard.SecLockIconView", cl);
            if (lockCls != null) {
                XC_MethodHook lockHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!(param.thisObject instanceof View)) return;
                        View v = (View) param.thisObject;
                        if (!isEnabled(v.getContext())) return;
                        // Only force white tint when inside the bouncer hierarchy
                        if (isInsideBouncerHierarchy(v)) {
                            forceSubtreeMonochromeIcons(v);
                        }
                    }
                };
                XposedBridge.hookAllMethods(lockCls, "onFinishInflate", lockHook);
                XposedBridge.hookAllMethods(lockCls, "setVisibility", lockHook);
                hooked++;
            }
        } catch (Throwable ignored) {
        }

        XposedBridge.log(TAG + "Installed " + hooked + " Inner Screen SystemUI OLED bouncer hooks");
    }

    private static boolean isInsideBouncerHierarchy(View v) {
        ViewParent p = v != null ? v.getParent() : null;
        for (int i = 0; i < 8 && p instanceof View; i++) {
            String name = p.getClass().getSimpleName();
            if (name.contains("Bouncer") || name.contains("SecurityContainer")) return true;
            p = p.getParent();
        }
        return false;
    }

    private static void styleInnerBouncerContainer(View container) {
        if (container == null || !isEnabled(container.getContext())) return;
        applyPureBlackBackdrop(container);
    }

    private static void styleInnerSecurityContainer(View secContainer) {
        if (secContainer == null || !isEnabled(secContainer.getContext())) return;
        applyPureBlackBackdrop(secContainer);
        styleInnerSecurityAncestorBackdrop(secContainer);
    }

    private static void styleInnerSecurityAncestorBackdrop(View child) {
        if (child == null || !isEnabled(child.getContext())) return;
        ViewParent p = child.getParent();
        for (int depth = 0; depth < 8 && p instanceof View; depth++) {
            View pv = (View) p;
            String name = pv.getClass().getSimpleName();
            if (name.contains("KeyguardBouncerContainer") || name.contains("KeyguardSecSecurityContainer")
                    || name.contains("KeyguardSecurityContainer") || name.contains("KeyguardSecurityViewFlipper")
                    || name.contains("Bouncer")) {
                applyPureBlackBackdrop(pv);
                if (name.contains("KeyguardBouncerContainer")) break;
            }
            p = pv.getParent();
        }
    }

    private static void styleInnerNumPadKey(View keyView) {
        if (keyView == null) return;
        Context ctx = keyView.getContext();
        if (!isEnabled(ctx)) return;
        try {
            clearSemBlur(keyView);
            try {
                XposedHelpers.setObjectField(keyView, "mRecoilDrawable", null);
            } catch (Throwable ignored) {
            }
            keyView.setBackground(makeOledCircleKeyDrawable(ctx, COL_RIM, 1.2f));
            keyView.setBackgroundTintList(null);

            try {
                Object digitObj = XposedHelpers.getObjectField(keyView, "mDigitText");
                if (digitObj instanceof TextView) {
                    ((TextView) digitObj).setTextColor(COL_WHITE);
                }
            } catch (Throwable ignored) {
            }
            try {
                Object klondikeObj = XposedHelpers.getObjectField(keyView, "mKlondikeText");
                if (klondikeObj instanceof TextView) {
                    ((TextView) klondikeObj).setTextColor(COL_SUBTEXT);
                }
            } catch (Throwable ignored) {
            }
            try {
                Object imgObj = XposedHelpers.getObjectField(keyView, "mDigitImage");
                if (imgObj instanceof ImageView) {
                    tintImageViewWhite((ImageView) imgObj);
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    private static void styleInnerPasswordTextView(View ptView) {
        if (ptView == null || !isEnabled(ptView.getContext())) return;
        try {
            if (ptView instanceof TextView) {
                ((TextView) ptView).setTextColor(COL_WHITE);
            }
            Object p1 = null;
            try { p1 = XposedHelpers.getObjectField(ptView, "mDrawPaint"); } catch (Throwable ignored) {}
            if (p1 instanceof Paint) {
                ((Paint) p1).setColor(COL_WHITE);
            }
            ptView.invalidate();
        } catch (Throwable ignored) {
        }
    }

    private static void styleInnerPinView(View pinView) {
        if (pinView == null) return;
        Context ctx = pinView.getContext();
        if (!isEnabled(ctx)) return;
        try {
            styleInnerSecurityAncestorBackdrop(pinView);
            pinView.setBackground(new ColorDrawable(COL_BLACK));
            clearSemBlur(pinView);

            try {
                Object boxObj = XposedHelpers.getObjectField(pinView, "mPasswordEntryBoxLayout");
                if (boxObj instanceof View) {
                    View box = (View) boxObj;
                    clearSemBlur(box);
                    box.setBackground(makeOledPillDrawable(ctx, COL_BLACK, COL_RIM_SUBTLE, 1.0f, 22f));
                }
            } catch (Throwable ignored) {
            }

            try {
                Object ptObj = XposedHelpers.getObjectField(pinView, "mPasswordEntry");
                if (ptObj instanceof View) {
                    styleInnerPasswordTextView((View) ptObj);
                }
            } catch (Throwable ignored) {
            }

            try {
                Object btnsObj = XposedHelpers.getObjectField(pinView, "mButtons");
                if (btnsObj instanceof View[]) {
                    for (View b : (View[]) btnsObj) {
                        if (b != null) styleInnerNumPadKey(b);
                    }
                }
            } catch (Throwable ignored) {
            }

            try {
                Object delObj = XposedHelpers.getObjectField(pinView, "mDeleteButton");
                if (delObj instanceof View) {
                    styleInnerActionPadButton((View) delObj, ctx, false);
                }
            } catch (Throwable ignored) {
            }

            try {
                Object okObj = XposedHelpers.getObjectField(pinView, "mOkButton");
                if (okObj instanceof View) {
                    styleInnerActionPadButton((View) okObj, ctx, true);
                }
            } catch (Throwable ignored) {
            }

            styleInnerAuxButtons(pinView, ctx);
        } catch (Throwable ignored) {
        }
    }

    private static void styleInnerActionPadButton(View btn, Context ctx, boolean isOk) {
        if (btn == null) return;
        try {
            clearSemBlur(btn);
            btn.setBackground(makeOledCircleKeyDrawable(ctx, isOk ? COL_RIM_STRONG : COL_RIM_SUBTLE, 1.15f));
            btn.setBackgroundTintList(null);
            if (btn instanceof ImageView) {
                tintImageViewWhite((ImageView) btn);
            } else if (btn instanceof TextView) {
                ((TextView) btn).setTextColor(COL_WHITE);
            } else if (btn instanceof ViewGroup) {
                forceSubtreeMonochromeText(btn);
                forceSubtreeMonochromeIcons(btn);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void styleInnerPasswordView(View pwdView) {
        if (pwdView == null) return;
        Context ctx = pwdView.getContext();
        if (!isEnabled(ctx)) return;
        try {
            styleInnerSecurityAncestorBackdrop(pwdView);
            pwdView.setBackground(new ColorDrawable(COL_BLACK));
            clearSemBlur(pwdView);

            try {
                Object boxObj = XposedHelpers.getObjectField(pwdView, "mPasswordEntryBoxLayout");
                if (boxObj instanceof View) {
                    View box = (View) boxObj;
                    clearSemBlur(box);
                    box.setBackground(makeOledPillDrawable(ctx, COL_BLACK, COL_RIM_STRONG, 1.25f, 24f));
                }
            } catch (Throwable ignored) {
            }

            forceSubtreeMonochromeText(pwdView);
            forceSubtreeMonochromeIcons(pwdView);
            styleInnerAuxButtons(pwdView, ctx);
        } catch (Throwable ignored) {
        }
    }

    private static void styleInnerPatternView(View patView) {
        if (patView == null || !isEnabled(patView.getContext())) return;
        try {
            styleInnerSecurityAncestorBackdrop(patView);
            try { XposedHelpers.setBooleanField(patView, "mDecoPatternEnabled", false); } catch (Throwable ignored) {}
            try { XposedHelpers.setBooleanField(patView, "mIsWhiteWp", false); } catch (Throwable ignored) {}
            try {
                XposedHelpers.callMethod(patView, "setColors",
                        Integer.valueOf(COL_WHITE), Integer.valueOf(COL_WHITE), Integer.valueOf(0x99FFFFFF));
            } catch (Throwable ignored) {
            }
            patView.invalidate();
        } catch (Throwable ignored) {
        }
    }

    private static void styleInnerAuxButtons(View root, Context ctx) {
        if (!(root instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) root;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View ch = vg.getChildAt(i);
            if (ch == null) continue;
            String cn = ch.getClass().getSimpleName();
            if (cn.contains("NumPadKey") || cn.contains("NumPadButton")) continue;
            if (cn.contains("EmergencyButton") || (ch instanceof Button && !(ch instanceof EditText))) {
                TextView b = (TextView) ch;
                b.setTextColor(0xD8FFFFFF);
                b.setBackground(makeOledPillDrawable(ctx, COL_BLACK, COL_RIM_SUBTLE, 1.0f, 20f));
                b.setBackgroundTintList(null);
            } else if (ch instanceof TextView && !(ch instanceof EditText)) {
                ((TextView) ch).setTextColor(COL_WHITE);
            } else if (ch instanceof EditText) {
                EditText et = (EditText) ch;
                et.setTextColor(COL_WHITE);
                et.setHintTextColor(COL_SUBTEXT);
            } else if (ch instanceof ImageButton) {
                tintImageViewWhite((ImageButton) ch);
            } else if (ch instanceof ViewGroup) {
                styleInnerAuxButtons(ch, ctx);
            }
        }
    }

    private static void forceSubtreeMonochromeText(View node) {
        if (node == null) return;
        if (node instanceof EditText) {
            EditText et = (EditText) node;
            et.setTextColor(COL_WHITE);
            et.setHintTextColor(COL_SUBTEXT);
            return;
        }
        if (node instanceof TextView) {
            ((TextView) node).setTextColor(COL_WHITE);
            return;
        }
        if (node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            for (int i = 0; i < vg.getChildCount(); i++) {
                forceSubtreeMonochromeText(vg.getChildAt(i));
            }
        }
    }

    private static void forceSubtreeMonochromeIcons(View node) {
        if (node == null) return;
        if (node instanceof ImageView) {
            String cn = node.getClass().getSimpleName();
            if (cn.contains("Lottie")) {
                tintLottieWhite(node);
            } else {
                tintImageViewWhite((ImageView) node);
            }
            return;
        }
        if (node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            for (int i = 0; i < vg.getChildCount(); i++) {
                forceSubtreeMonochromeIcons(vg.getChildAt(i));
            }
        }
    }
}
