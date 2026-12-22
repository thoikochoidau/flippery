package com.yungbae.coversplit;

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
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.Display;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Volume-Combo Touch Input Lock for CoverSplit (Galaxy Z Flip 5, Android 16 / One UI 8.5).
 *
 * Behavior:
 *  - Hold BOTH Volume Up + Volume Down for ~1 second while screen is interactive to toggle
 *    touch input lock ON / OFF (same combo to release).
 *  - Prevents accidental volume changes & suppresses Android's VolUp+VolDown accessibility
 *    shortcut during the combo, while keeping single volume taps/holds and Power+VolDown
 *    screenshots completely normal.
 *  - Blocks ALL touchscreen / stylus MotionEvents inside InputManagerService.filterInputEvent
 *    (before apps, system bars, edge gestures, and SPY InputMonitors) across BOTH Cover Screen
 *    (Display 1) and Inner Screen (Display 0), while keeping hardware Volume & Power keys active.
 *  - Automatically unlocks touch whenever the screen turns off (sleep).
 *  - Displays a crisp small lock icon on the left side of CoverWatchClock (Display 1, sharing
 *    its adaptive white/black color) and a subtle top-right lock badge on Display 0 if active.
 */
public final class CoverTouchLock {

    private static final String TAG = "CoverSplit:TouchLock: ";

    public static final String KEY_TOUCH_LOCKED = "coversplit_touch_locked";
    public static final String KEY_TOUCH_LOCK_ENABLED = "coversplit_touch_lock_enabled";
    public static final String ACTION_TOUCH_LOCK_CHANGED = "com.yungbae.coversplit.ACTION_TOUCH_LOCK_CHANGED";
    public static final String EXTRA_LOCKED = "locked";

    private static final String SYSTEMUI_PKG = "com.android.systemui";
    private static final int FLAG_INTERACTIVE = 0x20000000;
    private static final int RECEIVER_EXPORTED_FLAG = 2;
    private static final int TYPE_NAVIGATION_BAR_PANEL = 2024;
    private static final int PRIVATE_FLAG_TRUSTED_OVERLAY = 0x20000000;

    private static final long HOLD_DURATION_MS = 1000L;
    private static final long COMBO_GRACE_MS = 130L;

    // =========================================================================
    // system_server state
    // =========================================================================
    private static final Object sKeyLock = new Object();
    private static volatile Object sIms;
    private static volatile Context sSysContext;
    private static volatile Handler sSysHandler;
    private static volatile PowerManager sSysPm;
    private static volatile boolean sSysInitialized = false;
    private static volatile boolean sFeatureEnabled = true;
    private static volatile boolean sTouchLocked = false;

    private static boolean sVolUpDown = false;
    private static boolean sVolDownDown = false;
    private static boolean sVolUpConsumedAtQueue = false;
    private static boolean sVolDownConsumedAtQueue = false;
    private static boolean sVolUpDispatched = false;
    private static boolean sVolDownDispatched = false;
    private static long sVolUpDownTime = -1L;
    private static long sVolDownDownTime = -1L;
    private static long sSuppressedVolUpDownTime = -1L;
    private static long sSuppressedVolDownDownTime = -1L;
    private static boolean sComboActive = false;
    private static boolean sComboTriggered = false;
    private static boolean sBypassComboDelay = false;

    private static final Runnable sHoldToggleRunnable = new Runnable() {
        @Override
        public void run() {
            final boolean newLocked;
            synchronized (sKeyLock) {
                if (!sVolUpDown || !sVolDownDown || !sComboActive || sComboTriggered) {
                    return;
                }
                if (!isSysInteractive()) {
                    return;
                }
                if (!sTouchLocked && !sFeatureEnabled) {
                    return;
                }
                sComboTriggered = true;
                newLocked = !sTouchLocked;
            }
            setTouchLockedInternal(newLocked, "vol_combo", true);
        }
    };

    // =========================================================================
    // SystemUI state
    // =========================================================================
    private static volatile boolean sUiStarted = false;
    private static volatile boolean sUiLocked = false;
    private static Context sUiAppCtx;
    private static Handler sUiHandler;
    private static Display0LockOverlay sD0Overlay;

    private CoverTouchLock() {
    }

    // =========================================================================
    // PART 1: system_server hooks (InputManagerService + PhoneWindowManager)
    // =========================================================================

    public static void installSystemServerHooks(final ClassLoader cl) {
        hookInputManagerService(cl);
        hookPhoneWindowManager(cl);
    }

    private static void hookInputManagerService(final ClassLoader cl) {
        try {
            Class<?> imsClass = XposedHelpers.findClassIfExists(
                    "com.android.server.input.InputManagerService", cl);
            if (imsClass == null) {
                XposedBridge.log(TAG + "InputManagerService class not found");
                return;
            }

            XposedBridge.hookAllConstructors(imsClass, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    captureIms(param.thisObject);
                }
            });

            XposedBridge.hookAllMethods(imsClass, "start", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    captureIms(param.thisObject);
                }
            });

            XposedBridge.hookAllMethods(imsClass, "systemRunning", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    captureIms(param.thisObject);
                    initSystemServerObservers();
                }
            });

            // 1. Intercept Vol Up + Vol Down hardware keys before queueing (beats Accessibility shortcut)
            XposedHelpers.findAndHookMethod(
                    imsClass,
                    "interceptKeyBeforeQueueing",
                    KeyEvent.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                captureIms(param.thisObject);
                                KeyEvent event = (KeyEvent) param.args[0];
                                int policyFlags = ((Integer) param.args[1]).intValue();
                                if (handleInterceptBeforeQueueing(event, policyFlags)) {
                                    param.setResult(Integer.valueOf(0));
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "interceptKeyBeforeQueueing error: " + t);
                            }
                        }
                    });

            // 2. Grace delay & combo suppression before dispatching (zero accidental volume change)
            XposedHelpers.findAndHookMethod(
                    imsClass,
                    "interceptKeyBeforeDispatching",
                    IBinder.class,
                    KeyEvent.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                KeyEvent event = (KeyEvent) param.args[1];
                                Long override = handleInterceptBeforeDispatching(event);
                                if (override != null) {
                                    param.setResult(override);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "interceptKeyBeforeDispatching error: " + t);
                            }
                        }
                    });

            // 3. Block all touchscreen/stylus MotionEvents cleanly at InputDispatcher level when locked
            XposedHelpers.findAndHookMethod(
                    imsClass,
                    "filterInputEvent",
                    InputEvent.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!sTouchLocked) return;
                            try {
                                Object evObj = param.args[0];
                                if (evObj instanceof MotionEvent) {
                                    MotionEvent me = (MotionEvent) evObj;
                                    int src = me.getSource();
                                    boolean isTouch =
                                            ((src & InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN)
                                            || ((src & InputDevice.SOURCE_STYLUS) == InputDevice.SOURCE_STYLUS);
                                    if (isTouch) {
                                        try {
                                            me.recycle();
                                        } catch (Throwable ignored) {
                                        }
                                        // false = filtered/consumed by InputFilter (dropped before windows & SPY monitors)
                                        param.setResult(Boolean.FALSE);
                                    }
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "filterInputEvent error: " + t);
                            }
                        }
                    });

            // 4. Preserve native InputFilter enabled state if an accessibility filter uninstalls while locked
            XposedBridge.hookAllMethods(imsClass, "setInputFilter", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (sTouchLocked) {
                        syncNativeInputFilter(param.thisObject, true);
                    }
                }
            });

            XposedBridge.log(TAG + "Hooked InputManagerService (VolUp+VolDown 1s Touch Lock)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking InputManagerService: " + t);
        }
    }

    private static void hookPhoneWindowManager(final ClassLoader cl) {
        try {
            Class<?> pwmClass = XposedHelpers.findClassIfExists(
                    "com.android.server.policy.PhoneWindowManager", cl);
            if (pwmClass == null) return;

            XposedBridge.hookAllMethods(pwmClass, "startedGoingToSleep", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        int displayGroupId = 0;
                        if (param.args != null && param.args.length >= 1 && param.args[0] instanceof Integer) {
                            displayGroupId = ((Integer) param.args[0]).intValue();
                        }
                        if (displayGroupId == 0) {
                            resetOnScreenOff("startedGoingToSleep");
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });

            XposedBridge.hookAllMethods(pwmClass, "screenTurnedOff", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        int displayGroupId = 0;
                        if (param.args != null && param.args.length >= 1 && param.args[0] instanceof Integer) {
                            displayGroupId = ((Integer) param.args[0]).intValue();
                        }
                        if (displayGroupId == 0) {
                            resetOnScreenOff("screenTurnedOff");
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });

            XposedBridge.log(TAG + "Hooked PhoneWindowManager sleep/screen-off auto-unlock");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed hooking PhoneWindowManager: " + t);
        }
    }

    private static void captureIms(Object ims) {
        if (ims == null) return;
        sIms = ims;
        if (sSysContext == null) {
            try {
                Object ctxObj = XposedHelpers.getObjectField(ims, "mContext");
                if (ctxObj instanceof Context) {
                    sSysContext = (Context) ctxObj;
                    sSysPm = (PowerManager) sSysContext.getSystemService(Context.POWER_SERVICE);
                }
            } catch (Throwable ignored) {
            }
        }
        if (sSysHandler == null) {
            try {
                Object hObj = XposedHelpers.getObjectField(ims, "mHandler");
                if (hObj instanceof Handler) {
                    sSysHandler = (Handler) hObj;
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void initSystemServerObservers() {
        if (sSysInitialized) return;
        final Context ctx = sSysContext;
        if (ctx == null) return;
        synchronized (CoverTouchLock.class) {
            if (sSysInitialized) return;
            sSysInitialized = true;
        }
        if (sSysHandler == null) {
            sSysHandler = new Handler(Looper.getMainLooper());
        }
        sSysHandler.post(new Runnable() {
            @Override
            public void run() {
                // Ensure boot starts cleanly unlocked
                writeTouchLockedSetting(ctx, false);

                // Observe live enable/disable toggle from CoverSplit settings
                try {
                    final ContentResolver cr = ctx.getContentResolver();
                    sFeatureEnabled = Settings.Global.getInt(cr, KEY_TOUCH_LOCK_ENABLED, 1) != 0;
                    Uri uri = Settings.Global.getUriFor(KEY_TOUCH_LOCK_ENABLED);
                    if (uri != null) {
                        cr.registerContentObserver(uri, false, new ContentObserver(sSysHandler) {
                            @Override
                            public void onChange(boolean selfChange) {
                                try {
                                    boolean en = Settings.Global.getInt(cr, KEY_TOUCH_LOCK_ENABLED, 1) != 0;
                                    sFeatureEnabled = en;
                                    if (!en && sTouchLocked) {
                                        setTouchLockedInternal(false, "disabled", false);
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        });
                    }
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "Failed registering enabled observer: " + t);
                }

                // Belt-and-suspenders screen-off auto-unlock receiver
                try {
                    IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
                    ctx.registerReceiver(new BroadcastReceiver() {
                        @Override
                        public void onReceive(Context context, Intent intent) {
                            resetOnScreenOff("ACTION_SCREEN_OFF");
                        }
                    }, filter);
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "Failed registering SCREEN_OFF receiver: " + t);
                }
            }
        });
    }

    private static boolean isSysInteractive() {
        try {
            PowerManager pm = sSysPm;
            if (pm == null && sSysContext != null) {
                pm = (PowerManager) sSysContext.getSystemService(Context.POWER_SERVICE);
                sSysPm = pm;
            }
            return pm != null && pm.isInteractive();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isPhysicalVolumeKey(KeyEvent event) {
        if (event == null) return false;
        int kc = event.getKeyCode();
        if (kc != KeyEvent.KEYCODE_VOLUME_UP && kc != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false;
        }
        // Ignore virtual/injected synthetic keys (deviceId < 0)
        return event.getDeviceId() >= 0;
    }

    /**
     * Returns true if the event should be consumed immediately before queueing.
     */
    private static boolean handleInterceptBeforeQueueing(KeyEvent event, int policyFlags) {
        if (event == null) return false;
        int kc = event.getKeyCode();
        int action = event.getAction();

        // Never delay Power+VolDown screenshot or Power+VolUp combos
        if (kc == KeyEvent.KEYCODE_POWER && action == KeyEvent.ACTION_DOWN) {
            synchronized (sKeyLock) {
                sBypassComboDelay = true;
                cancelHoldTimerLocked();
            }
            return false;
        }

        if (!isPhysicalVolumeKey(event)) return false;

        boolean isVolUp = (kc == KeyEvent.KEYCODE_VOLUME_UP);
        boolean interactive = ((policyFlags & FLAG_INTERACTIVE) != 0) || isSysInteractive();

        synchronized (sKeyLock) {
            // If feature is disabled and not currently locked/mid-press, stay completely transparent
            if (!sFeatureEnabled && !sTouchLocked && !sVolUpDown && !sVolDownDown
                    && !sComboActive && !sVolUpConsumedAtQueue && !sVolDownConsumedAtQueue) {
                return false;
            }

            if (action == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() != 0) {
                    return sComboActive;
                }
                if (!interactive) {
                    // Screen is OFF: never engage touch lock combo, never consume volume keys
                    if (isVolUp) {
                        sVolUpDown = false;
                        sVolUpConsumedAtQueue = false;
                    } else {
                        sVolDownDown = false;
                        sVolDownConsumedAtQueue = false;
                    }
                    cancelHoldTimerLocked();
                    return false;
                }

                long downTime = event.getDownTime();
                if (isVolUp) {
                    sVolUpDown = true;
                    sVolUpDownTime = downTime;
                } else {
                    sVolDownDown = true;
                    sVolDownDownTime = downTime;
                }

                if (sVolUpDown && sVolDownDown) {
                    // BOTH volume buttons are now held simultaneously!
                    sComboActive = true;
                    sBypassComboDelay = false;

                    // Suppress the first key cleanly in interceptKeyBeforeDispatching if not yet dispatched
                    if (isVolUp) {
                        if (!sVolDownDispatched && sVolDownDownTime >= 0L) {
                            sSuppressedVolDownDownTime = sVolDownDownTime;
                        }
                        sVolUpConsumedAtQueue = true;
                        sVolUpDispatched = false;
                    } else {
                        if (!sVolUpDispatched && sVolUpDownTime >= 0L) {
                            sSuppressedVolUpDownTime = sVolUpDownTime;
                        }
                        sVolDownConsumedAtQueue = true;
                        sVolDownDispatched = false;
                    }

                    // Start ~1 second hold timer (fires once per press pair)
                    if (!sComboTriggered) {
                        scheduleHoldTimerLocked();
                    }

                    // Consume 2nd key before queueing (prevents Accessibility VolUp+VolDown shortcut & volume tick)
                    return true;
                } else {
                    // First volume button down alone: allow queueing; dispatching waits briefly (130ms grace)
                    sBypassComboDelay = false;
                    if (isVolUp) {
                        sVolUpConsumedAtQueue = false;
                        sVolUpDispatched = false;
                    } else {
                        sVolDownConsumedAtQueue = false;
                        sVolDownDispatched = false;
                    }
                    return false;
                }
            } else if (action == KeyEvent.ACTION_UP) {
                cancelHoldTimerLocked();
                boolean wasConsumedAtQueue;
                if (isVolUp) {
                    sVolUpDown = false;
                    wasConsumedAtQueue = sVolUpConsumedAtQueue;
                    sVolUpConsumedAtQueue = false;
                } else {
                    sVolDownDown = false;
                    wasConsumedAtQueue = sVolDownConsumedAtQueue;
                    sVolDownConsumedAtQueue = false;
                }

                if (!sVolUpDown && !sVolDownDown) {
                    sComboActive = false;
                    sComboTriggered = false;
                    sBypassComboDelay = false;
                }

                // Only consume UP at queueing if its matching DOWN was consumed at queueing
                return wasConsumedAtQueue;
            }
        }
        return false;
    }

    /**
     * Returns:
     *  - -1L to consume the key before dispatching (combo active / suppressed downTime)
     *  - >0L delay in ms while waiting briefly for the second volume button
     *  - null to fall through to normal system dispatch
     */
    private static Long handleInterceptBeforeDispatching(KeyEvent event) {
        if (!isPhysicalVolumeKey(event)) return null;

        boolean isVolUp = (event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP);
        int action = event.getAction();
        long downTime = event.getDownTime();

        synchronized (sKeyLock) {
            long suppressedDt = isVolUp ? sSuppressedVolUpDownTime : sSuppressedVolDownDownTime;
            if (suppressedDt >= 0L && downTime == suppressedDt) {
                if (action == KeyEvent.ACTION_UP) {
                    if (isVolUp) {
                        sSuppressedVolUpDownTime = -1L;
                        sVolUpDispatched = false;
                    } else {
                        sSuppressedVolDownDownTime = -1L;
                        sVolDownDispatched = false;
                    }
                }
                return Long.valueOf(-1L);
            }

            if (action == KeyEvent.ACTION_DOWN) {
                boolean alreadyDispatched = isVolUp ? sVolUpDispatched : sVolDownDispatched;
                if (sComboActive) {
                    // Drop any repeat or un-dispatched down during active combo
                    if (event.getRepeatCount() == 0 && !alreadyDispatched) {
                        if (isVolUp) {
                            sSuppressedVolUpDownTime = downTime;
                        } else {
                            sSuppressedVolDownDownTime = downTime;
                        }
                    }
                    return Long.valueOf(-1L);
                }

                if (event.getRepeatCount() == 0 && !sBypassComboDelay && (sFeatureEnabled || sTouchLocked)) {
                    boolean thisHeld = isVolUp ? sVolUpDown : sVolDownDown;
                    boolean otherHeld = isVolUp ? sVolDownDown : sVolUpDown;
                    if (thisHeld && !otherHeld) {
                        long remaining = (downTime + COMBO_GRACE_MS) - SystemClock.uptimeMillis();
                        if (remaining > 0L && remaining <= COMBO_GRACE_MS) {
                            return Long.valueOf(remaining);
                        }
                    }
                }

                if (event.getRepeatCount() == 0) {
                    if (isVolUp) {
                        sVolUpDispatched = true;
                    } else {
                        sVolDownDispatched = true;
                    }
                }
            } else if (action == KeyEvent.ACTION_UP) {
                if (isVolUp) {
                    sVolUpDispatched = false;
                } else {
                    sVolDownDispatched = false;
                }
            }
        }
        return null;
    }

    private static void scheduleHoldTimerLocked() {
        Handler h = sSysHandler;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            sSysHandler = h;
        }
        h.removeCallbacks(sHoldToggleRunnable);
        h.postDelayed(sHoldToggleRunnable, HOLD_DURATION_MS);
    }

    private static void cancelHoldTimerLocked() {
        Handler h = sSysHandler;
        if (h != null) {
            h.removeCallbacks(sHoldToggleRunnable);
        }
    }

    private static void resetOnScreenOff(String reason) {
        synchronized (sKeyLock) {
            cancelHoldTimerLocked();
            sVolUpDown = false;
            sVolDownDown = false;
            sVolUpConsumedAtQueue = false;
            sVolDownConsumedAtQueue = false;
            sVolUpDispatched = false;
            sVolDownDispatched = false;
            sComboActive = false;
            sComboTriggered = false;
            sBypassComboDelay = false;
        }
        if (sTouchLocked) {
            setTouchLockedInternal(false, reason, false);
        }
    }

    private static void setTouchLockedInternal(final boolean locked, final String reason, final boolean haptic) {
        final Object ims = sIms;
        if (locked) {
            // Cancel any in-flight finger touches cleanly before dropping further touch events
            cancelCurrentTouchNative(ims);
            sTouchLocked = true;
            syncNativeInputFilter(ims, true);
        } else {
            sTouchLocked = false;
            syncNativeInputFilter(ims, false);
        }

        XposedBridge.log(TAG + "Touch lock -> " + (locked ? "LOCKED" : "UNLOCKED") + " (" + reason + ")");

        Handler h = sSysHandler;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            sSysHandler = h;
        }
        h.post(new Runnable() {
            @Override
            public void run() {
                Context ctx = sSysContext;
                if (ctx != null) {
                    writeTouchLockedSetting(ctx, locked);
                    sendStateBroadcast(ctx, locked);
                    if (haptic) {
                        playToggleHaptic(ctx, locked);
                    }
                }
            }
        });
    }

    private static void cancelCurrentTouchNative(Object ims) {
        if (ims == null) return;
        try {
            Object nativeObj = XposedHelpers.getObjectField(ims, "mNative");
            if (nativeObj != null) {
                XposedHelpers.callMethod(nativeObj, "cancelCurrentTouch");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "cancelCurrentTouchNative error: " + t);
        }
    }

    private static void syncNativeInputFilter(Object ims, boolean touchLocked) {
        if (ims == null) return;
        try {
            Object nativeObj = XposedHelpers.getObjectField(ims, "mNative");
            if (nativeObj == null) return;
            Object lock = null;
            try {
                lock = XposedHelpers.getObjectField(ims, "mInputFilterLock");
            } catch (Throwable ignored) {
            }
            if (lock != null) {
                synchronized (lock) {
                    Object existingFilter = XposedHelpers.getObjectField(ims, "mInputFilter");
                    boolean wantEnabled = touchLocked || (existingFilter != null);
                    XposedHelpers.callMethod(nativeObj, "setInputFilterEnabled", Boolean.valueOf(wantEnabled));
                }
            } else {
                Object existingFilter = XposedHelpers.getObjectField(ims, "mInputFilter");
                boolean wantEnabled = touchLocked || (existingFilter != null);
                XposedHelpers.callMethod(nativeObj, "setInputFilterEnabled", Boolean.valueOf(wantEnabled));
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "syncNativeInputFilter error: " + t);
        }
    }

    private static void writeTouchLockedSetting(Context ctx, boolean locked) {
        long ident = Binder.clearCallingIdentity();
        try {
            Settings.Global.putInt(ctx.getContentResolver(), KEY_TOUCH_LOCKED, locked ? 1 : 0);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "writeTouchLockedSetting error: " + t);
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private static void sendStateBroadcast(Context ctx, boolean locked) {
        long ident = Binder.clearCallingIdentity();
        try {
            Intent intent = new Intent(ACTION_TOUCH_LOCK_CHANGED);
            intent.setPackage(SYSTEMUI_PKG);
            intent.putExtra(EXTRA_LOCKED, locked);
            try {
                Object userAll = UserHandle.class.getField("ALL").get(null);
                XposedHelpers.callMethod(ctx, "sendBroadcastAsUser", intent, userAll);
            } catch (Throwable ignored) {
                ctx.sendBroadcast(intent);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "sendStateBroadcast error: " + t);
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private static void playToggleHaptic(Context ctx, boolean locked) {
        long ident = Binder.clearCallingIdentity();
        try {
            Vibrator vib = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            if (vib == null || !vib.hasVibrator()) return;
            if (locked) {
                // Firm double-tick for LOCKED
                try {
                    VibrationEffect eff = VibrationEffect.createWaveform(
                            new long[]{0L, 26L, 48L, 36L},
                            new int[]{0, 200, 0, 255},
                            -1);
                    vib.vibrate(eff);
                } catch (Throwable ignored) {
                    vib.vibrate(VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE));
                }
            } else {
                // Crisp single tick for UNLOCKED
                try {
                    VibrationEffect eff = VibrationEffect.createOneShot(24L, 180);
                    vib.vibrate(eff);
                } catch (Throwable ignored) {
                    vib.vibrate(VibrationEffect.createOneShot(24L, VibrationEffect.DEFAULT_AMPLITUDE));
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "playToggleHaptic error: " + t);
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    // =========================================================================
    // PART 2: SystemUI sync & Display 0 fallback lock indicator
    // =========================================================================

    public static void installSystemUiHooks(final ClassLoader cl) {
        try {
            Class<?> qpWinCtrlClass = XposedHelpers.findClassIfExists(
                    "com.android.systemui.subscreen.SubScreenQuickPanelWindowController", cl);
            if (qpWinCtrlClass != null) {
                XposedBridge.hookAllConstructors(qpWinCtrlClass, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object ctxObj = XposedHelpers.getObjectField(param.thisObject, "mContext");
                            if (ctxObj instanceof Context) {
                                ensureSystemUiStarted((Context) ctxObj);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean isTouchLockedUi() {
        return sUiLocked;
    }

    public static synchronized void ensureSystemUiStarted(Context baseCtx) {
        if (sUiStarted || baseCtx == null) return;
        sUiStarted = true;
        sUiAppCtx = baseCtx.getApplicationContext() != null ? baseCtx.getApplicationContext() : baseCtx;
        sUiHandler = new Handler(Looper.getMainLooper());

        sUiHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    sD0Overlay = new Display0LockOverlay(sUiAppCtx);
                    registerUiObservers(sUiAppCtx);
                    boolean initial = readTouchLockedSetting(sUiAppCtx);
                    applyUiLockState(initial);
                    XposedBridge.log(TAG + "SystemUI touch lock listener started (initial=" + initial + ")");
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "ensureSystemUiStarted error: " + t);
                }
            }
        });
    }

    private static boolean readTouchLockedSetting(Context ctx) {
        if (ctx == null) return false;
        try {
            return Settings.Global.getInt(ctx.getContentResolver(), KEY_TOUCH_LOCKED, 0) != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void registerUiObservers(final Context ctx) {
        // 1. Primary: Settings.Global ContentObserver (zero permission issues, survives restarts)
        try {
            final ContentResolver cr = ctx.getContentResolver();
            Uri uri = Settings.Global.getUriFor(KEY_TOUCH_LOCKED);
            if (uri != null) {
                cr.registerContentObserver(uri, false, new ContentObserver(sUiHandler) {
                    @Override
                    public void onChange(boolean selfChange) {
                        applyUiLockState(readTouchLockedSetting(ctx));
                    }
                });
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "registerUiObservers ContentObserver error: " + t);
        }

        // 2. Instant broadcast receiver + screen-off sync
        try {
            BroadcastReceiver rx = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null) return;
                    String action = intent.getAction();
                    if (ACTION_TOUCH_LOCK_CHANGED.equals(action)) {
                        boolean locked = intent.getBooleanExtra(EXTRA_LOCKED, readTouchLockedSetting(ctx));
                        applyUiLockState(locked);
                    } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                        applyUiLockState(false);
                    } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                        applyUiLockState(readTouchLockedSetting(ctx));
                    }
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(ACTION_TOUCH_LOCK_CHANGED);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            try {
                XposedHelpers.callMethod(ctx, "registerReceiver", rx, filter, Integer.valueOf(RECEIVER_EXPORTED_FLAG));
            } catch (Throwable ignored) {
                ctx.registerReceiver(rx, filter);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "registerUiObservers BroadcastReceiver error: " + t);
        }
    }

    private static void applyUiLockState(final boolean locked) {
        sUiLocked = locked;
        CoverWatchClock.setTouchLocked(locked);
        if (sD0Overlay != null) {
            sD0Overlay.setTouchLocked(locked);
        }
    }

    // =========================================================================
    // PART 3: Minimalist Crisp Vector Padlock Icon View (SF Symbols lock.fill)
    // =========================================================================

    public static final class LockIconView extends View {
        private final Paint mBodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mShacklePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mBodyRect = new RectF();
        private final Path mShacklePath = new Path();
        private final RectF mArchRect = new RectF();

        public LockIconView(Context context, int initialColor) {
            super(context);
            mBodyPaint.setStyle(Paint.Style.FILL);
            mBodyPaint.setColor(initialColor);

            mShacklePaint.setStyle(Paint.Style.STROKE);
            mShacklePaint.setStrokeCap(Paint.Cap.ROUND);
            mShacklePaint.setStrokeJoin(Paint.Join.ROUND);
            mShacklePaint.setColor(initialColor);

            setClickable(false);
            setFocusable(false);
        }

        public void setIconColor(int color) {
            if (mBodyPaint.getColor() == color) return;
            mBodyPaint.setColor(color);
            mShacklePaint.setColor(color);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            float fw = (float) w;
            float fh = (float) h;

            // Body occupies bottom 56% of icon height, crisp rounded rectangle
            float bodyTop = fh * 0.43f;
            float bodyBottom = fh * 0.96f;
            float bodyLeft = fw * 0.08f;
            float bodyRight = fw * 0.92f;
            float bodyRadius = Math.max(1.5f, fw * 0.16f);

            mBodyRect.set(bodyLeft, bodyTop, bodyRight, bodyBottom);

            // Shackle U-arch centered above body
            float stroke = Math.max(1.8f, fw * 0.155f);
            mShacklePaint.setStrokeWidth(stroke);

            float shackleRadius = (bodyRight - bodyLeft) * 0.28f;
            float cx = fw * 0.5f;
            float archTop = Math.max(stroke * 0.55f, fh * 0.07f);
            float archCy = archTop + shackleRadius;
            float legBottom = bodyTop + stroke * 0.35f;

            mShacklePath.reset();
            mShacklePath.moveTo(cx - shackleRadius, legBottom);
            mShacklePath.lineTo(cx - shackleRadius, archCy);
            mArchRect.set(cx - shackleRadius, archTop, cx + shackleRadius, archTop + shackleRadius * 2f);
            mShacklePath.arcTo(mArchRect, 180f, 180f, false);
            mShacklePath.lineTo(cx + shackleRadius, legBottom);

            canvas.drawPath(mShacklePath, mShacklePaint);
            canvas.drawRoundRect(mBodyRect, bodyRadius, bodyRadius, mBodyPaint);
        }
    }

    // =========================================================================
    // PART 4: Display 0 (Inner Screen) Compact Floating Lock Indicator
    //         Only visible when Touch Lock is ON and Inner Display 0 is ON.
    // =========================================================================

    private static final class Display0LockOverlay {
        private final Context mAppCtx;
        private final DisplayManager mDm;
        private final Handler mHandler = new Handler(Looper.getMainLooper());
        private WindowManager mWm;
        private FrameLayout mRoot;
        private boolean mAttached;
        private boolean mShown;
        private boolean mLocked;

        Display0LockOverlay(Context appCtx) {
            mAppCtx = appCtx;
            mDm = (DisplayManager) appCtx.getSystemService(Context.DISPLAY_SERVICE);
            if (mDm != null) {
                try {
                    mDm.registerDisplayListener(new DisplayManager.DisplayListener() {
                        @Override public void onDisplayAdded(int displayId) {}
                        @Override public void onDisplayRemoved(int displayId) {}
                        @Override
                        public void onDisplayChanged(int displayId) {
                            if (displayId == Display.DEFAULT_DISPLAY) {
                                refresh();
                            }
                        }
                    }, mHandler);
                } catch (Throwable ignored) {
                }
            }
        }

        void setTouchLocked(final boolean locked) {
            mHandler.post(new Runnable() {
                @Override
                public void run() {
                    mLocked = locked;
                    refresh();
                }
            });
        }

        private boolean isDisplay0On() {
            if (mDm == null) return false;
            try {
                Display d0 = mDm.getDisplay(Display.DEFAULT_DISPLAY);
                return d0 != null && d0.getState() == Display.STATE_ON;
            } catch (Throwable ignored) {
                return false;
            }
        }

        private void ensureAttached() {
            if (mAttached || mDm == null) return;
            try {
                Display d0 = mDm.getDisplay(Display.DEFAULT_DISPLAY);
                if (d0 == null) return;
                Context d0Ctx = mAppCtx.createDisplayContext(d0);
                mWm = (WindowManager) d0Ctx.getSystemService(Context.WINDOW_SERVICE);
                if (mWm == null) return;

                float dens = 3.0f;
                try {
                    if (d0Ctx.getResources() != null && d0Ctx.getResources().getDisplayMetrics() != null) {
                        float d = d0Ctx.getResources().getDisplayMetrics().density;
                        if (d > 0f) dens = d;
                    }
                } catch (Throwable ignored) {
                }
                int pillSize = Math.round(22f * dens);
                int iconW = Math.round(11f * dens);
                int iconH = Math.round(13f * dens);

                mRoot = new FrameLayout(d0Ctx);
                mRoot.setClickable(false);
                mRoot.setFocusable(false);

                GradientDrawable bg = new GradientDrawable();
                bg.setShape(GradientDrawable.OVAL);
                bg.setColor(0xA6000000);
                bg.setStroke(Math.max(1, Math.round(0.75f * dens)), 0x38FFFFFF);
                mRoot.setBackground(bg);

                LockIconView icon = new LockIconView(d0Ctx, 0xFFFFFFFF);
                FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(iconW, iconH);
                iconLp.gravity = Gravity.CENTER;
                mRoot.addView(icon, iconLp);

                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        pillSize,
                        pillSize,
                        TYPE_NAVIGATION_BAR_PANEL,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.RIGHT;
                lp.x = Math.round(14f * dens);
                lp.y = Math.round(40f * dens);
                lp.setTitle("CoverTouchLockD0");
                try {
                    XposedHelpers.setIntField(lp, "layoutInDisplayCutoutMode", 3);
                } catch (Throwable ignored) {
                }
                try {
                    int pf = XposedHelpers.getIntField(lp, "privateFlags");
                    XposedHelpers.setIntField(lp, "privateFlags", pf | PRIVATE_FLAG_TRUSTED_OVERLAY);
                } catch (Throwable ignored) {
                }

                mRoot.setAlpha(0f);
                mRoot.setVisibility(View.GONE);
                mWm.addView(mRoot, lp);
                mAttached = true;
            } catch (Throwable t) {
                XposedBridge.log(TAG + "Display0LockOverlay attach error: " + t);
            }
        }

        private void refresh() {
            boolean wantShow = mLocked && isDisplay0On();
            if (wantShow && !mAttached) {
                ensureAttached();
            }
            if (!mAttached || mRoot == null) return;
            if (wantShow == mShown) return;
            mShown = wantShow;
            mRoot.animate().cancel();
            if (wantShow) {
                mRoot.setVisibility(View.VISIBLE);
                mRoot.setScaleX(0.75f);
                mRoot.setScaleY(0.75f);
                mRoot.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(170L)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            } else {
                mRoot.animate()
                        .alpha(0f)
                        .scaleX(0.75f)
                        .scaleY(0.75f)
                        .setDuration(130L)
                        .withEndAction(new Runnable() {
                            @Override
                            public void run() {
                                if (!mShown && mRoot != null) {
                                    mRoot.setVisibility(View.GONE);
                                }
                            }
                        })
                        .start();
            }
        }
    }
}
