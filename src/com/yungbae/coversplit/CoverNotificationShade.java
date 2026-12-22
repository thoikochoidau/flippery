package com.yungbae.coversplit;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Samsung One UI 7/8 Notification Panel for Galaxy Z Flip Cover Screen (Display 1):
 *  1. Top-edge swipe down from the LEFT half anywhere on Display 1 opens a smooth
 *     translucent One UI Notification Shade (RIGHT half opens Control Center).
 *  2. Replaces the stock Cover Home swipe-left notification widget (SubscreenSubRoomNotification)
 *     with the same rich One UI Notification Panel.
 *  3. Backed directly by SystemUI's live NotifPipeline — shows real app icons, expanded message
 *     content, action buttons, swipe-to-dismiss, Clear All, and tapping any notification opens
 *     the source app directly on Display 1.
 */
public final class CoverNotificationShade {
    private static final String TAG = "CoverSplit:Notif: ";
    private static final int COVER_DISPLAY_ID = 1;
    private static final int TYPE_NAVIGATION_BAR_PANEL = 2024;
    private static final String EMBEDDED_TAG = "coversplit_oneui_notif_embedded";
    private static final Interpolator SPRING_INTERP = new PathInterpolator(0.2f, 0f, 0f, 1f);

    // Pure OLED Black & Monochrome Editorial notification tokens
    private static final int COL_SHADE_BG = 0xF5000000;
    private static final int COL_EMBEDDED_BG = 0xFF000000;
    private static final int COL_CARD_BG = 0xFF0A0A0A;
    private static final int COL_CARD_STROKE = 0x2EFFFFFF;
    private static final int COL_PILL_BG = 0xFF181818;
    private static final int COL_ACCENT = 0xFFFFFFFF;
    private static final int COL_TEXT_PRIMARY = 0xFFFFFFFF;
    private static final int COL_TEXT_SECONDARY = 0xC2FFFFFF;
    private static final int COL_TEXT_MUTED = 0x7AFFFFFF;

    private static final Handler sHandler = new Handler(Looper.getMainLooper());
    private static volatile CoverNotificationShade sInstance;
    private static volatile ClassLoader sClassLoader;

    // Live SystemUI notification references captured via hooks
    private static volatile Object sNotifPipeline;
    private static volatile Object sSubscreenNotifController;
    private static volatile Object sNotifInfoManager;
    private static volatile WeakReference<NotifPanelController> sEmbeddedCtrlRef = new WeakReference<>(null);
    private static volatile boolean sKeyguardObserverRegistered = false;
    private static volatile Boolean sKeyguardShowingHint = null;

    // Small icon/label cache per package
    private static final Map<String, Drawable> sAppIconCache = new HashMap<>();
    private static final Map<String, String> sAppLabelCache = new HashMap<>();

    private static final Runnable sRefreshRunnable = new Runnable() {
        @Override
        public void run() {
            refreshAllPanels(false);
        }
    };

    private static void refreshAllPanels(final boolean animateUnlock) {
        sHandler.post(new Runnable() {
            @Override
            public void run() {
                CoverNotificationShade inst = sInstance;
                if (inst != null && inst.mShadeOpen && inst.mShadePanelCtrl != null) {
                    inst.mShadePanelCtrl.refresh(animateUnlock);
                }
                NotifPanelController embedded = sEmbeddedCtrlRef.get();
                if (embedded != null && embedded.isAttached()) {
                    embedded.refresh(animateUnlock);
                }
            }
        });
    }

    public static boolean isLockedNow(Context ctx) {
        return isDeviceLocked(ctx);
    }

    public static Drawable loadAppIconForPackage(Context ctx, String pkg) {
        if (TextUtils.isEmpty(pkg)) return null;
        Drawable cached = sAppIconCache.get(pkg);
        if (cached != null) return cached;
        Context useCtx = ctx;
        if (useCtx == null && sInstance != null) {
            useCtx = sInstance.mCoverCtx;
        }
        if (useCtx == null) return null;
        try {
            PackageManager pm = useCtx.getPackageManager();
            if (pm != null) {
                Drawable d = pm.getApplicationIcon(pkg);
                if (d != null) {
                    if (sAppIconCache.size() > 80) sAppIconCache.clear();
                    sAppIconCache.put(pkg, d);
                    return d;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean isDeviceLocked(Context ctx) {
        if (sKeyguardShowingHint != null) {
            return sKeyguardShowingHint.booleanValue();
        }
        try {
            if (ctx != null) {
                KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
                if (km != null) return km.isKeyguardLocked();
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void ensureLockStateReceiver(Context ctx) {
        if (sKeyguardObserverRegistered || ctx == null) return;
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        synchronized (CoverNotificationShade.class) {
            if (sKeyguardObserverRegistered) return;
            sKeyguardObserverRegistered = true;
        }
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_USER_PRESENT);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            appCtx.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    String act = intent != null ? intent.getAction() : null;
                    if (Intent.ACTION_USER_PRESENT.equals(act)) {
                        sKeyguardShowingHint = Boolean.FALSE;
                        refreshAllPanels(true);
                        CoverHomeClockFix.onDeviceUnlocked();
                    } else if (Intent.ACTION_SCREEN_OFF.equals(act)) {
                        sKeyguardShowingHint = null;
                        refreshAllPanels(false);
                    } else if (Intent.ACTION_SCREEN_ON.equals(act)) {
                        sKeyguardShowingHint = null;
                        refreshAllPanels(false);
                    }
                }
            }, filter);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "ensureLockStateReceiver failed: " + t);
        }
    }

    private final Context mCoverCtx;
    private final DisplayManager mDm;
    private final WindowManager mWm;
    private final float mDensity;
    private final float mTouchSlop;

    private int mDispW = 1040;
    private int mDispH = 1000;
    private int mTopEdgePx = 60;

    private boolean mMonitorAttached;

    private FrameLayout mShadeRoot;
    private FrameLayout mShadeContent;
    private NotifPanelController mShadePanelCtrl;
    private boolean mShadeAttached;
    private volatile boolean mShadeOpen;
    private ValueAnimator mShadeAnim;

    // Top-left drag gesture tracking
    private int mGestureState = 0; // 0=idle, 1=pending, 2=dragging
    private int mActivePointerId = MotionEvent.INVALID_POINTER_ID;
    private float mDownX;
    private float mDownY;
    private VelocityTracker mVt;

    private CoverNotificationShade(Context coverCtx, DisplayManager dm) {
        mCoverCtx = coverCtx;
        mDm = dm;
        mWm = (WindowManager) coverCtx.getSystemService(Context.WINDOW_SERVICE);
        float d = 2.0f;
        try {
            if (coverCtx.getResources() != null && coverCtx.getResources().getDisplayMetrics() != null) {
                float dens = coverCtx.getResources().getDisplayMetrics().density;
                if (dens > 0f) d = dens;
            }
        } catch (Throwable ignored) {
        }
        mDensity = d;
        mTouchSlop = Math.max(12f, ViewConfiguration.get(coverCtx).getScaledTouchSlop() * 0.75f);
    }

    public static boolean isOpen() {
        CoverNotificationShade inst = sInstance;
        return inst != null && inst.mShadeOpen;
    }

    public static void openFromExternal() {
        sHandler.post(new Runnable() {
            @Override
            public void run() {
                CoverNotificationShade inst = sInstance;
                if (inst == null || inst.mShadeOpen) return;
                inst.updateDisplayGeometry();
                inst.mShadeOpen = true;
                CoverHomeNavigator.setQuickPanelExpanded(true);
                inst.attachShadeWindowIfNeeded();
                if (inst.mShadePanelCtrl != null) {
                    inst.mShadePanelCtrl.refresh();
                }
                if (inst.mShadeContent != null) {
                    inst.mShadeContent.setTranslationY(-inst.mDispH * 0.25f);
                }
                if (inst.mShadeRoot != null) {
                    inst.mShadeRoot.setAlpha(0.5f);
                }
                inst.animateShadeTo(true, 1400f * inst.mDensity);
            }
        });
    }

    public static void closeFromExternal() {
        sHandler.post(new Runnable() {
            @Override
            public void run() {
                CoverNotificationShade inst = sInstance;
                if (inst != null && inst.mShadeOpen) {
                    inst.animateShadeTo(false);
                }
            }
        });
    }

    public static void dismissIfOpen() {
        final CoverNotificationShade inst = sInstance;
        if (inst != null && inst.mShadeOpen) {
            sHandler.post(new Runnable() {
                @Override
                public void run() {
                    inst.animateShadeTo(false);
                }
            });
        }
    }

    public static void installHooks(final ClassLoader cl) {
        sClassLoader = cl;

        // 1. Capture live NotifPipeline from NotifPipeline.<init>
        try {
            Class<?> pipelineClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.notification.collection.NotifPipeline", cl);
            if (pipelineClass != null) {
                XposedBridge.hookAllConstructors(pipelineClass, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        sNotifPipeline = param.thisObject;
                    }
                });
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking NotifPipeline: " + t);
        }

        // 2. Capture SubscreenNotificationController & listen for live notification changes
        try {
            Class<?> ctrlClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.notification.SubscreenNotificationController", cl);
            if (ctrlClass != null) {
                XposedBridge.hookAllConstructors(ctrlClass, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        sSubscreenNotifController = param.thisObject;
                        try {
                            Object pipe = XposedHelpers.getObjectField(param.thisObject, "notifPipeline");
                            if (pipe != null) sNotifPipeline = pipe;
                        } catch (Throwable ignored) {
                        }
                        try {
                            Context ctx = (Context) XposedHelpers.getObjectField(param.thisObject, "context");
                            if (ctx != null) ensureStarted(ctx);
                        } catch (Throwable ignored) {
                        }
                    }
                });

                XC_MethodHook notifyAddedOrUpdatedHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        scheduleRefresh();
                        try {
                            if (param.args != null && param.args.length >= 1 && param.args[0] != null) {
                                StatusBarNotification sbn = extractSbn(param.args[0]);
                                dispatchArrivedSbnToAod(sbn);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                };
                XC_MethodHook notifyRemovedHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        scheduleRefresh();
                    }
                };
                XposedBridge.hookAllMethods(ctrlClass, "onEntryAdded", notifyAddedOrUpdatedHook);
                XposedBridge.hookAllMethods(ctrlClass, "onEntryRemoved", notifyRemovedHook);
                XposedBridge.hookAllMethods(ctrlClass, "onEntryUpdated", notifyAddedOrUpdatedHook);
                XposedBridge.log(TAG + "Hooked SubscreenNotificationController for live notifications");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SubscreenNotificationController: " + t);
        }

        // 2b. Hook NotifCollection.postNotification so EVERY incoming notification (even before
        //     subscreen filtering) immediately arrives on the AOD clock badge bar while locked.
        try {
            Class<?> collClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.notification.collection.NotifCollection", cl);
            if (collClass != null) {
                XposedBridge.hookAllMethods(collClass, "postNotification", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args == null || param.args.length < 1 || param.args[0] == null) return;
                            StatusBarNotification sbn = (param.args[0] instanceof StatusBarNotification)
                                    ? (StatusBarNotification) param.args[0]
                                    : extractSbn(param.args[0]);
                            dispatchArrivedSbnToAod(sbn);
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + "Hooked NotifCollection.postNotification for persistent AOD badges");
            }
        } catch (Throwable ignored) {
        }

        // 3. Capture SubscreenNotificationInfoManager for clean native dismissal
        try {
            Class<?> infoMgrClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.notification.SubscreenNotificationInfoManager", cl);
            if (infoMgrClass != null) {
                XposedBridge.hookAllConstructors(infoMgrClass, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        sNotifInfoManager = param.thisObject;
                    }
                });
            }
        } catch (Throwable ignored) {
        }

        // 4. Replace Cover Home swipe-left notification widget (SubscreenSubRoomNotification)
        //    with our One UI Notification Panel!
        try {
            Class<?> subRoomClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.notification.SubscreenSubRoomNotification", cl);
            if (subRoomClass != null) {
                XposedBridge.hookAllMethods(subRoomClass, "getView", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object res = param.getResult();
                            if (res instanceof ViewGroup) {
                                attachEmbeddedPanel((ViewGroup) res);
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "SubscreenSubRoomNotification.getView hook error: " + t);
                        }
                    }
                });

                XC_MethodHook openRefreshHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object mv = XposedHelpers.getObjectField(param.thisObject, "mMainView");
                            if (mv instanceof ViewGroup) {
                                attachEmbeddedPanel((ViewGroup) mv);
                            }
                        } catch (Throwable ignored) {
                        }
                        scheduleRefresh();
                    }
                };
                XposedBridge.hookAllMethods(subRoomClass, "onOpenStarted", openRefreshHook);
                XposedBridge.hookAllMethods(subRoomClass, "updateNotificationState", openRefreshHook);
                XposedBridge.log(TAG + "Hooked SubscreenSubRoomNotification (replaced swipe-left widget with One UI panel)");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking SubscreenSubRoomNotification: " + t);
        }

        // 5. Hook KeyguardStateControllerImpl for instant real-time lock/unlock transformation
        //    (triggers the exact moment fingerprint/face/PIN unlocks even while looking at the panel!)
        try {
            Class<?> kgCtrlClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.policy.KeyguardStateControllerImpl", cl);
            if (kgCtrlClass != null) {
                XposedBridge.hookAllMethods(kgCtrlClass, "notifyKeyguardState", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args == null || param.args.length < 1) return;
                            if (!(param.args[0] instanceof Boolean)) return;
                            boolean showing = (Boolean) param.args[0];
                            Boolean prev = sKeyguardShowingHint;
                            sKeyguardShowingHint = Boolean.valueOf(showing);
                            if (prev == null || prev.booleanValue() != showing) {
                                refreshAllPanels(!showing);
                                if (showing) {
                                    Context ctx = sInstance != null ? sInstance.mCoverCtx : null;
                                    CoverHomeClockFix.onDeviceLocked(ctx);
                                } else {
                                    CoverHomeClockFix.onDeviceUnlocked();
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + "Hooked KeyguardStateControllerImpl for live lock->unlock notification transform");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking KeyguardStateControllerImpl: " + t);
        }
    }

    public static synchronized void ensureStarted(Context baseCtx) {
        if (sInstance != null && sInstance.mMonitorAttached) return;
        if (baseCtx == null) return;
        try {
            DisplayManager dm = (DisplayManager) baseCtx.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return;
            Display cover = dm.getDisplay(COVER_DISPLAY_ID);
            if (cover == null) return;
            Context coverCtx = baseCtx.createDisplayContext(cover);
            if (sInstance == null) {
                sInstance = new CoverNotificationShade(coverCtx, dm);
            }
            ensureLockStateReceiver(baseCtx);
            sHandler.post(new Runnable() {
                @Override
                public void run() {
                    CoverNotificationShade inst = sInstance;
                    if (inst != null) inst.attachInputMonitor();
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "ensureStarted error: " + t);
        }
    }

    private static void dispatchArrivedSbnToAod(StatusBarNotification sbn) {
        if (sbn == null) return;
        Notification n = sbn.getNotification();
        if (n == null) return;
        if (sbn.isOngoing()
                || (n.flags & Notification.FLAG_ONGOING_EVENT) != 0
                || (n.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0) {
            return;
        }
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0 && sbn.isGroup()) {
            return;
        }
        String title = extractTitle(n);
        String body = extractBody(n);
        if (TextUtils.isEmpty(title) && TextUtils.isEmpty(body)) {
            return;
        }
        String pkg = sbn.getPackageName();
        if (TextUtils.isEmpty(pkg)) return;
        Context ctx = sInstance != null ? sInstance.mCoverCtx : null;
        CoverHomeClockFix.onLockedNotificationArrived(ctx, pkg, sbn.getKey(), sbn.getPostTime());
    }

    private static void scheduleRefresh() {
        sHandler.removeCallbacks(sRefreshRunnable);
        sHandler.postDelayed(sRefreshRunnable, 80L);
        try {
            CoverAppFolderWidget.notifyNotificationsChanged();
        } catch (Throwable ignored) {
        }
    }

    public static Map<String, Long> snapshotNotificationPostTimes() {
        Map<String, Long> out = new HashMap<>();
        Object pipeline = sNotifPipeline;
        if (pipeline == null) return out;
        try {
            Object raw = XposedHelpers.callMethod(pipeline, "getAllNotifs");
            if (!(raw instanceof Collection)) return out;
            for (Object entry : new ArrayList<>((Collection<?>) raw)) {
                StatusBarNotification sbn = extractSbn(entry);
                if (sbn != null && !TextUtils.isEmpty(sbn.getKey())) {
                    out.put(sbn.getKey(), Long.valueOf(sbn.getPostTime()));
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * Returns live unread notification counts per package name directly from SystemUI's
     * NotifPipeline (skips redundant group summaries and silent/ongoing foreground services).
     */
    public static Map<String, Integer> getPackageNotificationCounts() {
        Map<String, Integer> counts = new HashMap<>();
        Object pipeline = sNotifPipeline;
        if (pipeline == null) return counts;

        Collection<?> allEntries;
        try {
            Object raw = XposedHelpers.callMethod(pipeline, "getAllNotifs");
            if (!(raw instanceof Collection)) return counts;
            allEntries = (Collection<?>) raw;
        } catch (Throwable t) {
            return counts;
        }

        List<Object> snapshot;
        try {
            snapshot = new ArrayList<>(allEntries);
        } catch (Throwable t) {
            return counts;
        }

        // First pass: find groups that have individual child notifications
        Set<String> groupsWithChildren = new HashSet<>();
        for (Object entry : snapshot) {
            StatusBarNotification sbn = extractSbn(entry);
            if (sbn == null || sbn.getNotification() == null) continue;
            Notification n = sbn.getNotification();
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) == 0 && sbn.isGroup()) {
                groupsWithChildren.add(sbn.getGroupKey());
            }
        }

        for (Object entry : snapshot) {
            StatusBarNotification sbn = extractSbn(entry);
            if (sbn == null) continue;
            Notification n = sbn.getNotification();
            if (n == null) continue;

            // Skip ongoing / foreground service notifications (USB, VPN, music, Termux, etc.)
            if (sbn.isOngoing()
                    || (n.flags & Notification.FLAG_ONGOING_EVENT) != 0
                    || (n.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0) {
                continue;
            }

            // Skip redundant group summary when children are present
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0
                    && groupsWithChildren.contains(sbn.getGroupKey())) {
                continue;
            }

            // Skip empty silent placeholder notifications
            String title = extractTitle(n);
            String body = extractBody(n);
            if (TextUtils.isEmpty(title) && TextUtils.isEmpty(body)) {
                continue;
            }

            String pkg = sbn.getPackageName();
            if (TextUtils.isEmpty(pkg)) continue;
            int add = n.number > 1 ? n.number : 1;
            Integer cur = counts.get(pkg);
            counts.put(pkg, Integer.valueOf((cur == null ? 0 : cur.intValue()) + add));
        }
        return counts;
    }

    private void updateDisplayGeometry() {
        try {
            Display d = mDm.getDisplay(COVER_DISPLAY_ID);
            if (d != null) {
                Point size = new Point();
                d.getRealSize(size);
                if (size.x > 0 && size.y > 0) {
                    mDispW = size.x;
                    mDispH = size.y;
                }
            }
        } catch (Throwable ignored) {
        }
        // Upside down, the cameras cover part of the top edge; the zone starts below them.
        mTopEdgePx = Math.max(64, dp(mDensity, 44)) + CoverGeometry.current(mCoverCtx).top;
        if (mShadePanelCtrl != null) {
            mShadePanelCtrl.applyCutoutPadding();
        }
        NotifPanelController embedded = sEmbeddedCtrlRef.get();
        if (embedded != null && embedded.isAttached()) {
            embedded.applyCutoutPadding();
        }
    }

    private static int[] getCoverCutoutInsetsPx(Context ctx) {
        return CoverGeometry.insets(ctx);
    }

    private void attachInputMonitor() {
        if (mMonitorAttached) return;
        updateDisplayGeometry();
        mMonitorAttached = true;
        CoverGestureRouter.register(mCoverCtx, CoverGestureRouter.SLOT_SHADE, new CoverGestureRouter.Target() {
            @Override
            public boolean onCoverTouch(MotionEvent ev) {
                onMonitorMotionEvent(ev);
                return mGestureState != 0;
            }
        });
        mDm.registerDisplayListener(new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int displayId) {}
            @Override public void onDisplayRemoved(int displayId) {}
            @Override
            public void onDisplayChanged(int displayId) {
                if (displayId == COVER_DISPLAY_ID) updateDisplayGeometry();
            }
        }, sHandler);
    }

    private void onMonitorMotionEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                resetGesture();
                if (mShadeOpen
                        || CoverControlCenter.isPanelExpanded()
                        || CoverControlCenterCustomizer.isOpen()
                        || CoverSpotlight.isOpen()
                        || CoverAppFolderWidget.isCustomizerOpen()) {
                    return;
                }
                updateDisplayGeometry();
                float x = ev.getX();
                float y = ev.getY();
                // Top-LEFT zone triggers Notifications (top-RIGHT zone belongs to Control Center!)
                if (CoverControlCenter.isSwipeSplitEnabled(mCoverCtx)) {
                    float splitX = mDispW * (CoverControlCenter.getSwipeSplitPct(mCoverCtx) / 100f);
                    if (y <= mTopEdgePx && x >= 0f && x < splitX) {
                        mGestureState = 1; // pending
                        mActivePointerId = ev.getPointerId(0);
                        mDownX = x;
                        mDownY = y;
                        mVt = VelocityTracker.obtain();
                        mVt.addMovement(ev);
                    }
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                if (mGestureState == 0) return;
                int idx = ev.findPointerIndex(mActivePointerId);
                if (idx < 0) {
                    resetGesture();
                    return;
                }
                if (mVt != null) mVt.addMovement(ev);
                float x = ev.getX(idx);
                float y = ev.getY(idx);
                float dx = x - mDownX;
                float dy = y - mDownY;

                if (mGestureState == 1) {
                    if (Math.abs(dx) > mTouchSlop && Math.abs(dx) > Math.abs(dy)) {
                        resetGesture();
                        return;
                    }
                    if (dy > mTouchSlop && dy > Math.abs(dx) * 1.15f) {
                        mGestureState = 2; // dragging shade open!
                        CoverGestureRouter.pilfer();
                        beginDragOpen(dy);
                    }
                } else if (mGestureState == 2) {
                    updateDragProgress(dy);
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (mGestureState == 2) {
                    float vy = 0f;
                    if (mVt != null) {
                        mVt.addMovement(ev);
                        mVt.computeCurrentVelocity(1000);
                        vy = mVt.getYVelocity(mActivePointerId);
                    }
                    int idx = ev.findPointerIndex(mActivePointerId);
                    float dy = idx >= 0 ? (ev.getY(idx) - mDownY) : 0f;
                    boolean open = (action == MotionEvent.ACTION_UP)
                            && (dy > mDispH * 0.16f || vy > 600f);
                    animateShadeTo(open, vy);
                }
                resetGesture();
                break;
            }
        }
    }

    private void resetGesture() {
        mGestureState = 0;
        mActivePointerId = MotionEvent.INVALID_POINTER_ID;
        if (mVt != null) {
            mVt.recycle();
            mVt = null;
        }
    }

    private void ensureShadeWindow() {
        if (mShadeRoot != null) return;

        final float[] switchDownX = new float[1];
        final float[] switchDownY = new float[1];
        final boolean[] switchArmed = new boolean[1];
        mShadeRoot = new FrameLayout(mCoverCtx) {
            @Override
            public boolean dispatchKeyEvent(KeyEvent event) {
                int kc = event.getKeyCode();
                if ((kc == KeyEvent.KEYCODE_BACK || kc == KeyEvent.KEYCODE_HOME)
                        && event.getAction() == KeyEvent.ACTION_UP) {
                    animateShadeTo(false);
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }

            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                // Swipe LEFT from right edge or top bar in Notification Shade -> switch to Control Center!
                int act = ev.getActionMasked();
                if (act == MotionEvent.ACTION_DOWN) {
                    switchDownX[0] = ev.getRawX();
                    switchDownY[0] = ev.getRawY();
                    switchArmed[0] = CoverControlCenter.isSwipeSplitEnabled(mCoverCtx)
                            && (switchDownY[0] <= dp(mDensity, 96) || switchDownX[0] >= mDispW * 0.72f);
                } else if (act == MotionEvent.ACTION_MOVE && switchArmed[0]) {
                    float dx = ev.getRawX() - switchDownX[0];
                    float dy = ev.getRawY() - switchDownY[0];
                    if (Math.abs(dy) > dp(mDensity, 44) && Math.abs(dy) > Math.abs(dx)) {
                        switchArmed[0] = false;
                    } else if (dx < -dp(mDensity, 64) && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                        switchArmed[0] = false;
                        animateShadeTo(false);
                        CoverControlCenter.expandSubscreenPanel();
                        return true;
                    }
                } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                    switchArmed[0] = false;
                }
                return super.dispatchTouchEvent(ev);
            }
        };
        mShadeRoot.setBackgroundColor(COL_SHADE_BG);
        mShadeRoot.setFocusableInTouchMode(true);
        mShadeRoot.setClickable(true);

        mShadeContent = new FrameLayout(mCoverCtx);

        mShadePanelCtrl = new NotifPanelController(mCoverCtx, mDensity, true, new Runnable() {
            @Override
            public void run() {
                animateShadeTo(false);
            }
        });
        mShadeContent.addView(mShadePanelCtrl.getRootView(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Subtle floating bottom grab handle (overlaid at bottom center — never chops the notification list!)
        FrameLayout handleWrap = new FrameLayout(mCoverCtx);
        handleWrap.setPadding(0, dp(mDensity, 10), 0, dp(mDensity, 8));
        View handlePill = new View(mCoverCtx);
        handlePill.setBackground(roundedBg(0x66FFFFFF, dp(mDensity, 2.5f)));
        FrameLayout.LayoutParams hpLp = new FrameLayout.LayoutParams(dp(mDensity, 52), dp(mDensity, 5));
        hpLp.gravity = Gravity.CENTER;
        handleWrap.addView(handlePill, hpLp);

        final float[] closeDownY = new float[1];
        handleWrap.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        closeDownY[0] = ev.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dy = ev.getRawY() - closeDownY[0];
                        if (dy < 0f && mShadeContent != null) {
                            mShadeContent.setTranslationY(dy);
                            float frac = Math.max(0f, Math.min(1f, 1f + dy / Math.max(1f, mDispH)));
                            mShadeRoot.setAlpha(frac);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        float upDy = ev.getRawY() - closeDownY[0];
                        if (Math.abs(upDy) < dp(mDensity, 12) || upDy < -dp(mDensity, 45)) {
                            animateShadeTo(false);
                        } else {
                            animateShadeTo(true);
                        }
                        return true;
                }
                return false;
            }
        });
        FrameLayout.LayoutParams hwLp = new FrameLayout.LayoutParams(
                dp(mDensity, 160), ViewGroup.LayoutParams.WRAP_CONTENT);
        hwLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        mShadeContent.addView(handleWrap, hwLp);
        CoverGeometry.keepClear(handleWrap, 0, 0, 0, 0);

        mShadeRoot.addView(mShadeContent, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void attachShadeWindowIfNeeded() {
        ensureShadeWindow();
        if (mShadeAttached) return;
        try {
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    TYPE_NAVIGATION_BAR_PANEL,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.TRANSLUCENT);
            lp.layoutInDisplayCutoutMode = 3; // LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            lp.preferredRefreshRate = 60f;
            lp.setTitle("CoverNotificationShade");
            lp.gravity = Gravity.TOP | Gravity.START;
            mWm.addView(mShadeRoot, lp);
            mShadeAttached = true;
            mShadeRoot.requestFocus();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "attachShadeWindow error: " + t);
        }
    }

    private void detachShadeWindow() {
        if (!mShadeAttached || mShadeRoot == null) return;
        try {
            mWm.removeViewImmediate(mShadeRoot);
        } catch (Throwable ignored) {
            try {
                mWm.removeView(mShadeRoot);
            } catch (Throwable ignored2) {
            }
        }
        mShadeAttached = false;
    }

    private void beginDragOpen(float initialDy) {
        if (mShadeAnim != null) {
            mShadeAnim.cancel();
            mShadeAnim = null;
        }
        mShadeOpen = true;
        CoverHomeNavigator.setQuickPanelExpanded(true);
        attachShadeWindowIfNeeded();
        if (mShadePanelCtrl != null) {
            mShadePanelCtrl.refresh();
        }
        updateDragProgress(initialDy);
    }

    private void updateDragProgress(float dy) {
        if (mShadeRoot == null || mShadeContent == null) return;
        float frac = Math.max(0f, Math.min(1f, dy / Math.max(1f, mDispH * 0.65f)));
        mShadeRoot.setAlpha(0.15f + 0.85f * frac);
        mShadeContent.setTranslationY(-(1f - frac) * mDispH * 0.85f);
    }

    private void animateShadeTo(final boolean open) {
        animateShadeTo(open, open ? 900f * mDensity : -900f * mDensity);
    }

    private void animateShadeTo(final boolean open, float velocityPxPerSec) {
        if (mShadeAnim != null) {
            mShadeAnim.cancel();
            mShadeAnim = null;
        }
        if (mShadeRoot == null || mShadeContent == null) {
            mShadeOpen = false;
            CoverHomeNavigator.setQuickPanelExpanded(false);
            return;
        }

        if (open) {
            // True 60fps hand-strength spring physics: hard swipe bounces softly past 0 and rebounds!
            final float[] yPos = new float[] { mShadeContent.getTranslationY() };
            final float[] yVel = new float[] {
                    Math.max(450f * mDensity, Math.min(3400f * mDensity, Math.max(0f, velocityPxPerSec)))
            };
            final long[] lastNs = new long[] { 0L };
            final float maxOver = 42f * mDensity;
            mShadeContent.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            final ValueAnimator driver = ValueAnimator.ofFloat(0f, 1f);
            driver.setDuration(1200L);
            mShadeAnim = driver;
            driver.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator animation) {
                    if (mShadeContent == null || mShadeRoot == null) {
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

                    mShadeContent.setTranslationY(yPos[0]);
                    float a = 1f - Math.max(0f, Math.min(1f, -yPos[0] / Math.max(1f, mDispH * 0.7f)));
                    mShadeRoot.setAlpha(Math.max(0.15f, a));

                    if (Math.abs(yPos[0]) < 0.6f && Math.abs(yVel[0]) < 12f) {
                        mShadeContent.setTranslationY(0f);
                        mShadeRoot.setAlpha(1f);
                        driver.cancel();
                    }
                }
            });
            driver.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (mShadeContent != null) {
                        mShadeContent.setTranslationY(0f);
                        mShadeContent.setLayerType(View.LAYER_TYPE_NONE, null);
                    }
                    if (mShadeRoot != null) {
                        mShadeRoot.setAlpha(1f);
                        mShadeRoot.requestFocus();
                    }
                    if (mShadeAnim == driver) mShadeAnim = null;
                    mShadeOpen = true;
                }
            });
            driver.start();
            return;
        }

        final float startY = mShadeContent.getTranslationY();
        final float endY = -mDispH;
        final float startAlpha = mShadeRoot.getAlpha();
        final float endAlpha = 0f;

        mShadeContent.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        mShadeAnim = ValueAnimator.ofFloat(0f, 1f);
        mShadeAnim.setDuration(200L);
        mShadeAnim.setInterpolator(SPRING_INTERP);
        mShadeAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                float t = (Float) animation.getAnimatedValue();
                if (mShadeContent != null) {
                    mShadeContent.setTranslationY(startY + (endY - startY) * t);
                }
                if (mShadeRoot != null) {
                    mShadeRoot.setAlpha(startAlpha + (endAlpha - startAlpha) * t);
                }
            }
        });
        mShadeAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mShadeContent != null) {
                    mShadeContent.setLayerType(View.LAYER_TYPE_NONE, null);
                }
                mShadeAnim = null;
                mShadeOpen = false;
                detachShadeWindow();
                CoverHomeNavigator.setQuickPanelExpanded(false);
            }
        });
        mShadeAnim.start();
    }

    /**
     * Replaces Samsung's stock Cover Home swipe-left notification view (SubscreenSubRoomNotification.mMainView)
     * with our full One UI Notification Panel.
     */
    private static void attachEmbeddedPanel(final ViewGroup mainView) {
        if (mainView == null) return;
        sHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    View existing = mainView.findViewWithTag(EMBEDDED_TAG);
                    if (existing != null) {
                        for (int i = 0; i < mainView.getChildCount(); i++) {
                            View c = mainView.getChildAt(i);
                            if (c != existing) c.setVisibility(View.GONE);
                        }
                        existing.setVisibility(View.VISIBLE);
                        NotifPanelController ctrl = sEmbeddedCtrlRef.get();
                        if (ctrl != null) ctrl.refresh();
                        return;
                    }

                    // Ensure parent subroom container never chops the bottom of our Notification Center
                    try {
                        mainView.setPadding(0, 0, 0, 0);
                        mainView.setClipToPadding(false);
                    } catch (Throwable ignored) {
                    }

                    // Hide stock subroom children without removing them (avoids internal NPEs)
                    for (int i = 0; i < mainView.getChildCount(); i++) {
                        mainView.getChildAt(i).setVisibility(View.GONE);
                    }

                    Context ctx = mainView.getContext();
                    float d = CoverControlCenter.getDensity(ctx);
                    NotifPanelController ctrl = new NotifPanelController(ctx, d, false, null);
                    View panelView = ctrl.getRootView();
                    panelView.setTag(EMBEDDED_TAG);
                    mainView.addView(panelView, new ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    sEmbeddedCtrlRef = new WeakReference<>(ctrl);
                    ctrl.refresh();
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "attachEmbeddedPanel error: " + t);
                }
            }
        });
    }

    // =========================================================================
    // Live notification querying, launching on Display 1, and dismissal
    // =========================================================================

    private static final class NotifItem {
        Object entry;
        StatusBarNotification sbn;
        String key;
        String pkg;
        String appName;
        Drawable appIcon;
        String title;
        String body;
        long postTime;
        boolean clearable;
        boolean ongoing;
        PendingIntent contentIntent;
        Notification.Action[] actions;
        int flags;
    }

    private static List<NotifItem> queryLiveNotifications(Context ctx) {
        List<NotifItem> result = new ArrayList<>();
        Object pipeline = sNotifPipeline;
        if (pipeline == null) return result;

        Collection<?> allEntries;
        try {
            Object raw = XposedHelpers.callMethod(pipeline, "getAllNotifs");
            if (!(raw instanceof Collection)) return result;
            allEntries = (Collection<?>) raw;
        } catch (Throwable t) {
            return result;
        }

        // First pass: detect which group keys have individual child notifications so we skip
        // redundant FLAG_GROUP_SUMMARY wrappers.
        Set<String> groupsWithChildren = new HashSet<>();
        List<Object> snapshot = new ArrayList<>(allEntries);
        for (Object entry : snapshot) {
            StatusBarNotification sbn = extractSbn(entry);
            if (sbn == null || sbn.getNotification() == null) continue;
            if ((sbn.getNotification().flags & Notification.FLAG_GROUP_SUMMARY) == 0 && sbn.isGroup()) {
                groupsWithChildren.add(sbn.getGroupKey());
            }
        }

        PackageManager pm = ctx.getPackageManager();
        for (Object entry : snapshot) {
            StatusBarNotification sbn = extractSbn(entry);
            if (sbn == null) continue;
            Notification n = sbn.getNotification();
            if (n == null) continue;

            // Skip redundant group summary when children are present
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0
                    && groupsWithChildren.contains(sbn.getGroupKey())) {
                continue;
            }
            // Skip silent foreground service noise with empty title & body
            String title = extractTitle(n);
            String body = extractBody(n);
            if (TextUtils.isEmpty(title) && TextUtils.isEmpty(body)) {
                continue;
            }

            NotifItem item = new NotifItem();
            item.entry = entry;
            item.sbn = sbn;
            item.key = sbn.getKey();
            item.pkg = sbn.getPackageName();
            item.appName = getAppLabel(pm, item.pkg);
            item.appIcon = getAppIcon(ctx, pm, item.pkg, n);
            item.title = TextUtils.isEmpty(title) ? item.appName : title;
            item.body = body;
            item.postTime = sbn.getPostTime();
            item.clearable = sbn.isClearable();
            item.ongoing = sbn.isOngoing();
            item.contentIntent = n.contentIntent;
            item.actions = n.actions;
            item.flags = n.flags;
            result.add(item);
        }

        // Sort: non-ongoing first, then newest first
        Collections.sort(result, new Comparator<NotifItem>() {
            @Override
            public int compare(NotifItem a, NotifItem b) {
                if (a.ongoing != b.ongoing) {
                    return a.ongoing ? 1 : -1;
                }
                return Long.compare(b.postTime, a.postTime);
            }
        });
        return result;
    }

    private static StatusBarNotification extractSbn(Object entry) {
        if (entry == null) return null;
        try {
            Object sbn = XposedHelpers.getObjectField(entry, "mSbn");
            if (sbn instanceof StatusBarNotification) return (StatusBarNotification) sbn;
        } catch (Throwable ignored) {
        }
        try {
            Object sbn = XposedHelpers.callMethod(entry, "getSbn");
            if (sbn instanceof StatusBarNotification) return (StatusBarNotification) sbn;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String extractTitle(Notification n) {
        Bundle ex = n.extras;
        if (ex == null) return "";
        CharSequence conv = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
        CharSequence title = ex.getCharSequence(Notification.EXTRA_TITLE_BIG);
        if (TextUtils.isEmpty(title)) title = ex.getCharSequence(Notification.EXTRA_TITLE);
        if (!TextUtils.isEmpty(conv) && !TextUtils.isEmpty(title) && !conv.toString().equals(title.toString())) {
            return conv + " · " + title;
        }
        if (!TextUtils.isEmpty(title)) return title.toString().trim();
        if (!TextUtils.isEmpty(conv)) return conv.toString().trim();
        return "";
    }

    private static String extractBody(Notification n) {
        Bundle ex = n.extras;
        if (ex == null) return "";

        // 1. MessagingStyle messages (latest up to 3 lines)
        try {
            Parcelable[] msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (msgs != null && msgs.length > 0) {
                StringBuilder sb = new StringBuilder();
                int start = Math.max(0, msgs.length - 3);
                for (int i = start; i < msgs.length; i++) {
                    if (msgs[i] instanceof Bundle) {
                        Bundle mb = (Bundle) msgs[i];
                        CharSequence sender = mb.getCharSequence("sender");
                        CharSequence text = mb.getCharSequence("text");
                        if (!TextUtils.isEmpty(text)) {
                            if (sb.length() > 0) sb.append('\n');
                            if (!TextUtils.isEmpty(sender)) {
                                sb.append(sender).append(": ");
                            }
                            sb.append(text);
                        }
                    }
                }
                if (sb.length() > 0) return sb.toString().trim();
            }
        } catch (Throwable ignored) {
        }

        // 2. InboxStyle lines
        CharSequence[] lines = ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (lines != null && lines.length > 0) {
            StringBuilder sb = new StringBuilder();
            int limit = Math.min(lines.length, 4);
            for (int i = 0; i < limit; i++) {
                if (!TextUtils.isEmpty(lines[i])) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(lines[i]);
                }
            }
            if (sb.length() > 0) return sb.toString().trim();
        }

        // 3. BigTextStyle or standard text
        CharSequence big = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
        if (!TextUtils.isEmpty(big)) return big.toString().trim();
        CharSequence text = ex.getCharSequence(Notification.EXTRA_TEXT);
        if (!TextUtils.isEmpty(text)) return text.toString().trim();
        CharSequence sub = ex.getCharSequence(Notification.EXTRA_SUB_TEXT);
        if (!TextUtils.isEmpty(sub)) return sub.toString().trim();
        return "";
    }

    private static String getAppLabel(PackageManager pm, String pkg) {
        String cached = sAppLabelCache.get(pkg);
        if (cached != null) return cached;
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence l = pm.getApplicationLabel(ai);
            String label = l != null ? l.toString() : pkg;
            sAppLabelCache.put(pkg, label);
            return label;
        } catch (Throwable ignored) {
            return pkg;
        }
    }

    private static Drawable getAppIcon(Context ctx, PackageManager pm, String pkg, Notification n) {
        Drawable cached = sAppIconCache.get(pkg);
        if (cached != null) return cached;
        try {
            Drawable d = pm.getApplicationIcon(pkg);
            if (d != null) {
                if (sAppIconCache.size() > 80) sAppIconCache.clear();
                sAppIconCache.put(pkg, d);
                return d;
            }
        } catch (Throwable ignored) {
        }
        try {
            Icon small = n.getSmallIcon();
            if (small != null) return small.loadDrawable(ctx);
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void launchNotificationAppOnCover(Context ctx, NotifItem item, Runnable onClose) {
        if (ctx == null || item == null) return;
        if (onClose != null) onClose.run();

        boolean launched = false;
        ActivityOptions opts = ActivityOptions.makeBasic();
        try {
            XposedHelpers.callMethod(opts, "setLaunchDisplayId", COVER_DISPLAY_ID);
        } catch (Throwable ignored) {
        }
        try {
            // MODE_BACKGROUND_ACTIVITY_START_ALLOWED = 1 (required on Android 14+ for PendingIntent)
            XposedHelpers.callMethod(opts, "setPendingIntentBackgroundActivityStartMode", 1);
        } catch (Throwable ignored) {
        }
        Bundle optBundle = opts.toBundle();

        // 1. Fire PendingIntent directly onto Display 1 (opens the exact chat/screen!)
        if (item.contentIntent != null) {
            try {
                item.contentIntent.send(ctx, 0, null, null, null, null, optBundle);
                launched = true;
                XposedBridge.log(TAG + "Opened notification PendingIntent on Display 1: " + item.pkg);
            } catch (Throwable t) {
                XposedBridge.log(TAG + "PendingIntent.send failed for " + item.pkg + ", falling back to app launch: " + t);
            }
        }

        // 2. Fallback: launch the source app's launcher activity directly on Display 1
        if (!launched && !TextUtils.isEmpty(item.pkg)) {
            try {
                Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(item.pkg);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                    ctx.startActivity(launch, optBundle);
                    launched = true;
                    XposedBridge.log(TAG + "Launched app on Display 1: " + item.pkg);
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + "App launch fallback failed for " + item.pkg + ": " + t);
            }
        }

        if (launched && (item.flags & Notification.FLAG_AUTO_CANCEL) != 0 && item.clearable) {
            dismissNotification(item);
        }
    }

    private static void fireAction(Context ctx, Notification.Action action) {
        if (ctx == null || action == null || action.actionIntent == null) return;
        try {
            ActivityOptions opts = ActivityOptions.makeBasic();
            try {
                XposedHelpers.callMethod(opts, "setLaunchDisplayId", COVER_DISPLAY_ID);
            } catch (Throwable ignored) {
            }
            try {
                XposedHelpers.callMethod(opts, "setPendingIntentBackgroundActivityStartMode", 1);
            } catch (Throwable ignored) {
            }
            action.actionIntent.send(ctx, 0, null, null, null, null, opts.toBundle());
        } catch (Throwable t) {
            XposedBridge.log(TAG + "fireAction error: " + t);
        }
    }

    private static void dismissNotification(NotifItem item) {
        if (item == null || !item.clearable) return;
        // 1. Try Samsung's SubscreenNotificationInfoManager.removeNotification(entry)
        try {
            Object mgr = sNotifInfoManager;
            if (mgr != null && item.entry != null) {
                XposedHelpers.callMethod(mgr, "removeNotification", item.entry);
                scheduleRefresh();
                return;
            }
        } catch (Throwable ignored) {
        }
        // 2. Fallback: IStatusBarService.onNotificationClear
        try {
            Object barService = getStatusBarService();
            if (barService != null && item.sbn != null) {
                int userId = item.sbn.getUserId();
                XposedHelpers.callMethod(barService, "onNotificationClear",
                        item.pkg, userId, item.key, 0, 2, null);
                scheduleRefresh();
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "dismissNotification error: " + t);
        }
    }

    private static void clearAllClearable(List<NotifItem> items) {
        if (items == null || items.isEmpty()) return;
        for (NotifItem item : items) {
            if (item.clearable) {
                dismissNotification(item);
            }
        }
        scheduleRefresh();
    }

    private static Object getStatusBarService() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Object binder = XposedHelpers.callStaticMethod(sm, "getService", "statusbar");
            if (binder == null) return null;
            Class<?> stub = Class.forName("com.android.internal.statusbar.IStatusBarService$Stub");
            return XposedHelpers.callStaticMethod(stub, "asInterface", binder);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String formatRelativeTime(long postTimeMs) {
        long diff = Math.max(0L, System.currentTimeMillis() - postTimeMs);
        long mins = diff / 60000L;
        if (mins < 1) return "Now";
        if (mins < 60) return mins + "m";
        long hrs = mins / 60L;
        if (hrs < 24) return hrs + "h";
        return (hrs / 24L) + "d";
    }

    // =========================================================================
    // Reusable Samsung One UI 7/8 Notification Panel UI
    // =========================================================================

    private static final class NotifPanelController {
        private final Context mCtx;
        private final float mD;
        private final boolean mIsOverlayShade;
        private final Runnable mOnClose;

        private final FrameLayout mRoot;
        private final LinearLayout mNormalContainer;
        private final LinearLayout mLockedContainer;
        private final ImageView mLockedBellIv;
        private final BellDrawable mLockedBellDrawable;
        private final TextView mLockedCountTv;
        private final TextView mLockedLabelTv;
        private final TextView mLockedHintTv;
        private final TextView mTitleTv;
        private final TextView mCountBadge;
        private final TextView mClearAllBtn;
        private final ScrollView mScroll;
        private final LinearLayout mListContainer;
        private final TextView mEmptyView;
        private int mLastPadW = -1;
        private int mLastPadH = -1;
        private int mLastAvailW = 0;
        private int mLastAvailH = 0;
        private int mLastLockedCount = -1;

        private List<NotifItem> mLastItems = Collections.emptyList();
        private boolean mShowingLocked = false;
        private Choreographer.FrameCallback mUnlockAnimCb;

        NotifPanelController(Context ctx, float density, boolean isOverlayShade, Runnable onClose) {
            mCtx = ctx;
            mD = density;
            mIsOverlayShade = isOverlayShade;
            mOnClose = onClose;
            ensureLockStateReceiver(ctx);

            mRoot = new FrameLayout(ctx);
            mRoot.setBackgroundColor(isOverlayShade ? Color.TRANSPARENT : COL_EMBEDDED_BG);
            mRoot.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int l, int t, int r, int b,
                        int ol, int ot, int or, int ob) {
                    int w = r - l;
                    int h = b - t;
                    if (w > 0 && h > 0 && (w != mLastPadW || h != mLastPadH)) {
                        mLastPadW = w;
                        mLastPadH = h;
                        applyCutoutPadding();
                    }
                }
            });

            // 1. Normal unlocked notification container
            mNormalContainer = new LinearLayout(ctx);
            mNormalContainer.setOrientation(LinearLayout.VERTICAL);

            // Header: "Notifications" + count badge + "Clear all" pill
            LinearLayout header = new LinearLayout(ctx);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hLp.bottomMargin = dp(mD, 12);
            hLp.leftMargin = dp(mD, 4);
            hLp.rightMargin = dp(mD, 4);

            mTitleTv = new TextView(ctx);
            mTitleTv.setText("Notifications");
            mTitleTv.setTextColor(COL_TEXT_PRIMARY);
            mTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
            mTitleTv.setSingleLine(true);
            mTitleTv.setEllipsize(TextUtils.TruncateAt.END);
            mTitleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            header.addView(mTitleTv);

            mCountBadge = new TextView(ctx);
            mCountBadge.setTextColor(Color.BLACK);
            mCountBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
            mCountBadge.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            mCountBadge.setGravity(Gravity.CENTER);
            mCountBadge.setPadding(dp(mD, 11), dp(mD, 4), dp(mD, 11), dp(mD, 4));
            mCountBadge.setBackground(roundedBg(COL_ACCENT, dp(mD, 14)));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bLp.leftMargin = dp(mD, 10);
            header.addView(mCountBadge, bLp);

            View spacer = new View(ctx);
            header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

            mClearAllBtn = new TextView(ctx);
            mClearAllBtn.setText("Clear all");
            mClearAllBtn.setTextColor(COL_TEXT_PRIMARY);
            mClearAllBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
            mClearAllBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            mClearAllBtn.setGravity(Gravity.CENTER);
            mClearAllBtn.setPadding(dp(mD, 20), dp(mD, 11), dp(mD, 20), dp(mD, 11));
            mClearAllBtn.setMinHeight(dp(mD, 44));
            mClearAllBtn.setBackground(roundedStrokeBg(Color.BLACK, 0x4DFFFFFF, dp(mD, 22), Math.max(1, dp(mD, 1.2f))));
            mClearAllBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    } catch (Throwable ignored) {
                    }
                    clearAllClearable(mLastItems);
                }
            });
            header.addView(mClearAllBtn);
            mNormalContainer.addView(header, hLp);

            // Scrollable cards host (edge-to-edge all the way to the bottom — never chopped!)
            mScroll = new ScrollView(ctx);
            mScroll.setVerticalScrollBarEnabled(false);
            mScroll.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
            mScroll.setClipToPadding(false);

            FrameLayout bodyWrap = new FrameLayout(ctx);
            mListContainer = new LinearLayout(ctx);
            mListContainer.setOrientation(LinearLayout.VERTICAL);
            bodyWrap.addView(mListContainer, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            mEmptyView = new TextView(ctx);
            mEmptyView.setText("No notifications");
            mEmptyView.setTextColor(COL_TEXT_MUTED);
            mEmptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
            mEmptyView.setGravity(Gravity.CENTER);
            mEmptyView.setPadding(0, dp(mD, 80), 0, dp(mD, 80));
            mEmptyView.setVisibility(View.GONE);
            bodyWrap.addView(mEmptyView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            mScroll.addView(bodyWrap, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            mNormalContainer.addView(mScroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            mRoot.addView(mNormalContainer, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            // 2. Locked OLED hero privacy screen (giant Bell + AOD-clock-scale count + "Unlock for notifications")
            mLockedContainer = new LinearLayout(ctx);
            mLockedContainer.setOrientation(LinearLayout.VERTICAL);
            mLockedContainer.setGravity(Gravity.CENTER);
            mLockedContainer.setPadding(dp(mD, 16), dp(mD, 12), dp(mD, 16), dp(mD, 12));
            mLockedContainer.setVisibility(View.GONE);

            mLockedBellDrawable = new BellDrawable(Color.WHITE, mD);
            mLockedBellIv = new ImageView(ctx);
            mLockedBellIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            mLockedBellIv.setImageDrawable(mLockedBellDrawable);
            mLockedContainer.addView(mLockedBellIv, new LinearLayout.LayoutParams(
                    dp(mD, 100), dp(mD, 100)));

            mLockedCountTv = new TextView(ctx);
            mLockedCountTv.setTextColor(Color.WHITE);
            mLockedCountTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 108f);
            mLockedCountTv.setIncludeFontPadding(false);
            mLockedCountTv.setGravity(Gravity.CENTER);
            try {
                mLockedCountTv.setFontFeatureSettings("tnum");
                mLockedCountTv.setTypeface(Typeface.create(Typeface.SANS_SERIF, 700, false));
            } catch (Throwable ignored) {
                mLockedCountTv.setTypeface(Typeface.DEFAULT_BOLD);
            }
            LinearLayout.LayoutParams cntLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cntLp.topMargin = dp(mD, 8);
            mLockedContainer.addView(mLockedCountTv, cntLp);

            mLockedLabelTv = new TextView(ctx);
            mLockedLabelTv.setText("notifications");
            mLockedLabelTv.setTextColor(0xF0FFFFFF);
            mLockedLabelTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f);
            mLockedLabelTv.setLetterSpacing(0.02f);
            mLockedLabelTv.setGravity(Gravity.CENTER);
            try {
                mLockedLabelTv.setTypeface(Typeface.create(Typeface.SANS_SERIF, 600, false));
            } catch (Throwable ignored) {
                mLockedLabelTv.setTypeface(Typeface.DEFAULT_BOLD);
            }
            LinearLayout.LayoutParams lblLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lblLp.topMargin = dp(mD, 4);
            mLockedContainer.addView(mLockedLabelTv, lblLp);

            mLockedHintTv = new TextView(ctx);
            mLockedHintTv.setText("Unlock for notifications");
            mLockedHintTv.setTextColor(Color.WHITE);
            mLockedHintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
            mLockedHintTv.setLetterSpacing(0.02f);
            mLockedHintTv.setGravity(Gravity.CENTER);
            mLockedHintTv.setSingleLine(true);
            mLockedHintTv.setEllipsize(TextUtils.TruncateAt.END);
            try {
                mLockedHintTv.setTypeface(Typeface.create(Typeface.SANS_SERIF, 600, false));
            } catch (Throwable ignored) {
                mLockedHintTv.setTypeface(Typeface.DEFAULT_BOLD);
            }
            mLockedHintTv.setBackground(null);
            LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hintLp.topMargin = dp(mD, 14);
            mLockedContainer.addView(mLockedHintTv, hintLp);

            mRoot.addView(mLockedContainer, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            applyCutoutPadding();
        }

        void applyCutoutPadding() {
            int[] cut = getCoverCutoutInsetsPx(mCtx);
            int padL = dp(mD, 14) + cut[0];
            int padT = (mIsOverlayShade ? dp(mD, 16) : dp(mD, 18)) + cut[1];
            int padR = dp(mD, 14) + cut[2];
            // Keep bottom padding at 0 on mRoot so the notification list extends full-length
            // to the bottom edge with zero chop; apply scrollable breathing room inside mScroll.
            int padB = 0;
            if (mRoot.getPaddingLeft() != padL || mRoot.getPaddingTop() != padT
                    || mRoot.getPaddingRight() != padR || mRoot.getPaddingBottom() != padB) {
                mRoot.setPadding(padL, padT, padR, padB);
            }
            // The list may pass beside the cameras, but its last card must be able to scroll clear of them.
            int scrollPadB = (mIsOverlayShade ? dp(mD, 28) : dp(mD, 18)) + cut[3];
            if (mScroll.getPaddingBottom() != scrollPadB) {
                mScroll.setPadding(0, 0, 0, scrollPadB);
            }
            int availW = (mRoot.getWidth() > 0 ? mRoot.getWidth() : 1040) - padL - padR;
            int availH = (mRoot.getHeight() > 0 ? mRoot.getHeight() : 1000) - padT - cut[3];
            mLastAvailW = Math.max(dp(mD, 200), availW);
            mLastAvailH = Math.max(dp(mD, 200), availH);
            boolean compact = availW > 0 && availW < dp(mD, 390);
            mTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 18.5f : 22f);
            mClearAllBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 14.5f : 17f);
            mClearAllBtn.setPadding(
                    dp(mD, compact ? 14 : 20), dp(mD, compact ? 8 : 11),
                    dp(mD, compact ? 14 : 20), dp(mD, compact ? 8 : 11));
            updateLockedHeroScale(mLastLockedCount >= 0 ? mLastLockedCount : 0);
        }

        private void updateLockedHeroScale(int count) {
            float wDp = Math.max(220f, mLastAvailW / Math.max(1f, mD));
            float hDp = Math.max(220f, mLastAvailH / Math.max(1f, mD));
            // Scale to match Cover AOD clock presence (reduced 5% for clean breathing room)
            float scale = Math.min(wDp / 375f, hDp / 335f) * 0.95f;
            scale = Math.max(0.57f, Math.min(1.20f, scale));

            int bellDp = (count > 0) ? Math.round(84f * scale) : Math.round(112f * scale);
            int bellPx = dp(mD, bellDp);
            ViewGroup.LayoutParams bLp = mLockedBellIv.getLayoutParams();
            if (bLp != null && (bLp.width != bellPx || bLp.height != bellPx)) {
                bLp.width = bellPx;
                bLp.height = bellPx;
                mLockedBellIv.setLayoutParams(bLp);
            }
            mLockedBellDrawable.setActiveRing(count > 0);
            mLockedBellDrawable.setColor(count > 0 ? Color.WHITE : 0xCCFFFFFF);

            mLockedCountTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 94f * scale);
            mLockedLabelTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, (count > 0 ? 27f : 31f) * scale);
            mLockedHintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19.2f * scale);
            mLockedHintTv.setPadding(0, dp(mD, Math.round(4f * scale)), 0, dp(mD, Math.round(4f * scale)));
            mLockedHintTv.setBackground(null);

            if (mLockedCountTv.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) mLockedCountTv.getLayoutParams()).topMargin =
                        dp(mD, Math.round(6f * scale));
            }
            if (mLockedLabelTv.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) mLockedLabelTv.getLayoutParams()).topMargin =
                        dp(mD, Math.round((count > 0 ? 4f : 14f) * scale));
            }
            if (mLockedHintTv.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) mLockedHintTv.getLayoutParams()).topMargin =
                        dp(mD, Math.round(14f * scale));
            }
        }

        View getRootView() {
            return mRoot;
        }

        boolean isAttached() {
            return mRoot.isAttachedToWindow();
        }

        void refresh() {
            refresh(false);
        }

        void refresh(boolean animateUnlock) {
            applyCutoutPadding();
            List<NotifItem> items = queryLiveNotifications(mCtx);
            mLastItems = items;
            int count = items.size();
            boolean locked = isDeviceLocked(mCtx);

            if (locked) {
                cancelUnlockAnim();
                mShowingLocked = true;
                mListContainer.removeAllViews();
                mNormalContainer.setVisibility(View.GONE);
                mNormalContainer.setAlpha(0f);
                mNormalContainer.setScaleX(1f);
                mNormalContainer.setScaleY(1f);
                mNormalContainer.setTranslationY(0f);

                mLastLockedCount = count;
                if (count == 0) {
                    mLockedCountTv.setVisibility(View.GONE);
                    mLockedLabelTv.setText("No notifications");
                    mLockedLabelTv.setTextColor(0xCCFFFFFF);
                    mLockedHintTv.setText("Unlock for notifications");
                    mLockedHintTv.setTextColor(0xC0FFFFFF);
                    mLockedHintTv.setVisibility(View.VISIBLE);
                } else {
                    mLockedCountTv.setVisibility(View.VISIBLE);
                    mLockedCountTv.setText(String.valueOf(count));
                    mLockedLabelTv.setText(count == 1 ? "notification" : "notifications");
                    mLockedLabelTv.setTextColor(0xF0FFFFFF);
                    mLockedHintTv.setText("Unlock for notifications");
                    mLockedHintTv.setTextColor(Color.WHITE);
                    mLockedHintTv.setVisibility(View.VISIBLE);
                }
                updateLockedHeroScale(count);
                mLockedContainer.setAlpha(1f);
                mLockedContainer.setScaleX(1f);
                mLockedContainer.setScaleY(1f);
                mLockedContainer.setTranslationY(0f);
                mLockedContainer.setVisibility(View.VISIBLE);
                return;
            }

            // Unlocked -> populate full normal notifications
            boolean wasLocked = mShowingLocked;
            mShowingLocked = false;
            populateNormalList(items);

            if (wasLocked && animateUnlock && mRoot.isAttachedToWindow()) {
                playUnlockTransformAnimation();
            } else {
                cancelUnlockAnim();
                mLockedContainer.setVisibility(View.GONE);
                mNormalContainer.setVisibility(View.VISIBLE);
                mNormalContainer.setAlpha(1f);
                mNormalContainer.setScaleX(1f);
                mNormalContainer.setScaleY(1f);
                mNormalContainer.setTranslationY(0f);
            }
        }

        private void populateNormalList(List<NotifItem> items) {
            mListContainer.removeAllViews();
            int clearableCount = 0;
            for (NotifItem it : items) {
                if (it.clearable) clearableCount++;
            }

            if (items.isEmpty()) {
                mCountBadge.setVisibility(View.GONE);
                mClearAllBtn.setVisibility(View.GONE);
                mEmptyView.setVisibility(View.VISIBLE);
                return;
            }

            mEmptyView.setVisibility(View.GONE);
            mCountBadge.setVisibility(View.VISIBLE);
            mCountBadge.setText(String.valueOf(items.size()));
            mClearAllBtn.setVisibility(clearableCount > 0 ? View.VISIBLE : View.GONE);

            for (int i = 0; i < items.size(); i++) {
                View card = buildNotificationCard(items.get(i));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.bottomMargin = dp(mD, 9);
                mListContainer.addView(card, lp);
            }
        }

        private void cancelUnlockAnim() {
            if (mUnlockAnimCb != null) {
                try {
                    Choreographer.getInstance().removeFrameCallback(mUnlockAnimCb);
                } catch (Throwable ignored) {
                }
                mUnlockAnimCb = null;
            }
            mLockedContainer.setLayerType(View.LAYER_TYPE_NONE, null);
            mNormalContainer.setLayerType(View.LAYER_TYPE_NONE, null);
        }

        /**
         * VSync-locked 60fps live transformation: smoothly morphs the locked "notification(s)"
         * view into the full normal notifications list right as the phone unlocks!
         */
        private void playUnlockTransformAnimation() {
            cancelUnlockAnim();
            mLockedContainer.setVisibility(View.VISIBLE);
            mLockedContainer.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            mNormalContainer.setVisibility(View.VISIBLE);
            mNormalContainer.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            mNormalContainer.setAlpha(0f);
            mNormalContainer.setScaleX(0.95f);
            mNormalContainer.setScaleY(0.95f);
            mNormalContainer.setTranslationY(dp(mD, 18));

            final Interpolator outCurve = new PathInterpolator(0.4f, 0f, 0.2f, 1f);
            final Interpolator inCurve = new PathInterpolator(0.14f, 1f, 0.26f, 1f);
            final long durNs = 260_000_000L;
            final long[] startNs = new long[] { -1L };

            mUnlockAnimCb = new Choreographer.FrameCallback() {
                @Override
                public void doFrame(long frameTimeNanos) {
                    if (mUnlockAnimCb != this) return;
                    if (startNs[0] < 0L) startNs[0] = frameTimeNanos;
                    float raw = (frameTimeNanos - startNs[0]) / (float) durNs;
                    if (raw >= 1f) {
                        mUnlockAnimCb = null;
                        mLockedContainer.setLayerType(View.LAYER_TYPE_NONE, null);
                        mLockedContainer.setVisibility(View.GONE);
                        mLockedContainer.setAlpha(1f);
                        mLockedContainer.setScaleX(1f);
                        mLockedContainer.setScaleY(1f);
                        mLockedContainer.setTranslationY(0f);

                        mNormalContainer.setLayerType(View.LAYER_TYPE_NONE, null);
                        mNormalContainer.setAlpha(1f);
                        mNormalContainer.setScaleX(1f);
                        mNormalContainer.setScaleY(1f);
                        mNormalContainer.setTranslationY(0f);
                        return;
                    }

                    // Locked label exits over [0 .. 0.50]
                    float outRaw = Math.min(1f, raw / 0.50f);
                    float outT = outCurve.getInterpolation(outRaw);
                    mLockedContainer.setAlpha(1f - outT);
                    float outScale = 1f - 0.08f * outT;
                    mLockedContainer.setScaleX(outScale);
                    mLockedContainer.setScaleY(outScale);
                    mLockedContainer.setTranslationY(-dp(mD, 12) * outT);

                    // Normal notifications emerge over [0.15 .. 1.0]
                    float inRaw = Math.max(0f, Math.min(1f, (raw - 0.15f) / 0.85f));
                    float inT = inCurve.getInterpolation(inRaw);
                    mNormalContainer.setAlpha(inT);
                    float inScale = 0.95f + 0.05f * inT;
                    mNormalContainer.setScaleX(inScale);
                    mNormalContainer.setScaleY(inScale);
                    mNormalContainer.setTranslationY(dp(mD, 18) * (1f - inT));

                    Choreographer.getInstance().postFrameCallback(this);
                }
            };
            Choreographer.getInstance().postFrameCallback(mUnlockAnimCb);
        }

        private View buildNotificationCard(final NotifItem item) {
            final LinearLayout card = new LinearLayout(mCtx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(roundedStrokeBg(COL_CARD_BG, COL_CARD_STROKE, dp(mD, 22), Math.max(1, dp(mD, 1))));
            card.setPadding(dp(mD, 16), dp(mD, 15), dp(mD, 16), dp(mD, 15));
            card.setClickable(true);

            // Top meta row: App icon + App name + relative time + dismiss '×'
            LinearLayout topRow = new LinearLayout(mCtx);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            if (item.appIcon != null) {
                ImageView iconIv = new ImageView(mCtx);
                iconIv.setImageDrawable(item.appIcon);
                iconIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(mD, 28), dp(mD, 28));
                iLp.rightMargin = dp(mD, 10);
                topRow.addView(iconIv, iLp);
            }

            TextView appTv = new TextView(mCtx);
            appTv.setText(item.appName);
            appTv.setTextColor(COL_TEXT_MUTED);
            appTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
            appTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            appTv.setSingleLine(true);
            appTv.setEllipsize(TextUtils.TruncateAt.END);
            topRow.addView(appTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView timeTv = new TextView(mCtx);
            timeTv.setText(formatRelativeTime(item.postTime));
            timeTv.setTextColor(COL_TEXT_MUTED);
            timeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tLp.leftMargin = dp(mD, 10);
            topRow.addView(timeTv, tLp);

            if (item.clearable) {
                TextView dismissBtn = new TextView(mCtx);
                dismissBtn.setText("×");
                dismissBtn.setTextColor(COL_TEXT_PRIMARY);
                dismissBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
                dismissBtn.setTypeface(Typeface.DEFAULT_BOLD);
                dismissBtn.setGravity(Gravity.CENTER);
                dismissBtn.setBackground(roundedBg(0x20FFFFFF, dp(mD, 19)));
                dismissBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        try {
                            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        } catch (Throwable ignored) {
                        }
                        dismissNotification(item);
                    }
                });
                LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(mD, 38), dp(mD, 38));
                dLp.leftMargin = dp(mD, 10);
                topRow.addView(dismissBtn, dLp);
            }
            card.addView(topRow);

            // Title
            TextView titleTv = new TextView(mCtx);
            titleTv.setText(item.title);
            titleTv.setTextColor(COL_TEXT_PRIMARY);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18.5f);
            titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            titleTv.setMaxLines(2);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams ttLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ttLp.topMargin = dp(mD, 8);
            card.addView(titleTv, ttLp);

            // Body text (expandable on long messages)
            if (!TextUtils.isEmpty(item.body)) {
                final TextView bodyTv = new TextView(mCtx);
                bodyTv.setText(item.body);
                bodyTv.setTextColor(COL_TEXT_SECONDARY);
                bodyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
                bodyTv.setMaxLines(4);
                bodyTv.setEllipsize(TextUtils.TruncateAt.END);
                bodyTv.setLineSpacing(dp(mD, 3), 1f);
                LinearLayout.LayoutParams bdLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                bdLp.topMargin = dp(mD, 5);
                card.addView(bodyTv, bdLp);
            }

            // Notification action pills (skip remote-input-only actions)
            if (item.actions != null && item.actions.length > 0) {
                LinearLayout actRow = new LinearLayout(mCtx);
                actRow.setOrientation(LinearLayout.HORIZONTAL);
                int added = 0;
                for (final Notification.Action act : item.actions) {
                    if (act == null || TextUtils.isEmpty(act.title) || act.actionIntent == null) continue;
                    if (act.getRemoteInputs() != null && act.getRemoteInputs().length > 0) continue;
                    if (added >= 3) break;

                    TextView actBtn = new TextView(mCtx);
                    actBtn.setText(act.title);
                    actBtn.setTextColor(Color.WHITE);
                    actBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
                    actBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                    actBtn.setGravity(Gravity.CENTER);
                    actBtn.setPadding(dp(mD, 16), dp(mD, 10), dp(mD, 16), dp(mD, 10));
                    actBtn.setMinHeight(dp(mD, 42));
                    actBtn.setBackground(roundedStrokeBg(Color.BLACK, 0x4DFFFFFF, dp(mD, 18), Math.max(1, dp(mD, 1.1f))));
                    actBtn.setSingleLine(true);
                    actBtn.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            try {
                                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                            } catch (Throwable ignored) {
                            }
                            fireAction(mCtx, act);
                            scheduleRefresh();
                        }
                    });
                    LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (added > 0) aLp.leftMargin = dp(mD, 10);
                    actRow.addView(actBtn, aLp);
                    added++;
                }
                if (added > 0) {
                    LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    arLp.topMargin = dp(mD, 10);
                    card.addView(actRow, arLp);
                }
            }

            // Tap card -> open source app directly on Display 1!
            card.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    } catch (Throwable ignored) {
                    }
                    launchNotificationAppOnCover(mCtx, item, mIsOverlayShade ? mOnClose : null);
                }
            });

            return card;
        }
    }

    private static GradientDrawable roundedBg(int color, float radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(radiusPx);
        gd.setColor(color);
        return gd;
    }

    private static GradientDrawable roundedStrokeBg(int color, int strokeColor, float radiusPx, int strokePx) {
        GradientDrawable gd = roundedBg(color, radiusPx);
        gd.setStroke(strokePx, strokeColor);
        return gd;
    }

    /**
     * Crisp custom-drawn pure-OLED notification bell vector (scales cleanly to AOD-clock size).
     */
    private static final class BellDrawable extends Drawable {
        private final Paint mStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final RectF mArc = new RectF();
        private boolean mActiveRing = true;

        BellDrawable(int color, float density) {
            mStroke.setColor(color);
            mStroke.setStyle(Paint.Style.STROKE);
            mStroke.setStrokeCap(Paint.Cap.ROUND);
            mStroke.setStrokeJoin(Paint.Join.ROUND);
            mFill.setColor(color);
            mFill.setStyle(Paint.Style.FILL);
        }

        void setColor(int color) {
            if (mStroke.getColor() != color) {
                mStroke.setColor(color);
                mFill.setColor(color);
                invalidateSelf();
            }
        }

        void setActiveRing(boolean active) {
            if (mActiveRing != active) {
                mActiveRing = active;
                invalidateSelf();
            }
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            if (w <= 0f || h <= 0f) return;
            float s = Math.min(w, h);
            float ox = b.left + (w - s) * 0.5f;
            float oy = b.top + (h - s) * 0.5f;
            float sw = Math.max(3f, s * 0.068f);
            mStroke.setStrokeWidth(sw);

            // Top bell knob/loop
            canvas.drawCircle(ox + s * 0.50f, oy + s * 0.145f, s * 0.048f, mFill);

            // Bell dome & flared skirt
            mPath.reset();
            mPath.moveTo(ox + s * 0.24f, oy + s * 0.45f);
            mPath.cubicTo(
                    ox + s * 0.24f, oy + s * 0.24f,
                    ox + s * 0.36f, oy + s * 0.17f,
                    ox + s * 0.50f, oy + s * 0.17f);
            mPath.cubicTo(
                    ox + s * 0.64f, oy + s * 0.17f,
                    ox + s * 0.76f, oy + s * 0.24f,
                    ox + s * 0.76f, oy + s * 0.45f);
            mPath.cubicTo(
                    ox + s * 0.76f, oy + s * 0.60f,
                    ox + s * 0.82f, oy + s * 0.68f,
                    ox + s * 0.86f, oy + s * 0.74f);
            mPath.lineTo(ox + s * 0.14f, oy + s * 0.74f);
            mPath.cubicTo(
                    ox + s * 0.18f, oy + s * 0.68f,
                    ox + s * 0.24f, oy + s * 0.60f,
                    ox + s * 0.24f, oy + s * 0.45f);
            mPath.close();
            canvas.drawPath(mPath, mStroke);

            // Bottom clapper arc
            mArc.set(ox + s * 0.39f, oy + s * 0.73f, ox + s * 0.61f, oy + s * 0.91f);
            canvas.drawArc(mArc, 15f, 150f, false, mStroke);

            // Crisp ringing arcs on left/right shoulders when notifications are waiting
            if (mActiveRing) {
                float ringSw = Math.max(2.2f, s * 0.048f);
                mStroke.setStrokeWidth(ringSw);
                mArc.set(ox + s * 0.06f, oy + s * 0.16f, ox + s * 0.34f, oy + s * 0.50f);
                canvas.drawArc(mArc, 155f, 52f, false, mStroke);
                mArc.set(ox + s * 0.66f, oy + s * 0.16f, ox + s * 0.94f, oy + s * 0.50f);
                canvas.drawArc(mArc, 333f, 52f, false, mStroke);
            }
        }

        @Override public void setAlpha(int alpha) { mStroke.setAlpha(alpha); mFill.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { mStroke.setColorFilter(cf); mFill.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static int dp(float d, float v) {
        return Math.round(v * d);
    }
}
