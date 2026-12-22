package com.yungbae.coversplit;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Raise Samsung's OWN cover-screen bouncer (the SubLauncherBouncer PIN / pattern pad on
 * Display 1) so a locked-cover bottom-edge swipe-up can unlock to the cover Home.
 *
 * <p>Why this exists: the generic keyguard bouncer lives on Display 0 (the inner screen),
 * which is powered off while the phone is folded, so any ordinary {@code startActivity} /
 * keyguard-dismiss from a locked cover shows nothing. The real cover PIN pad is driven only
 * by Samsung's SubLauncher plugin, which is loaded inside {@code com.android.systemui} — the
 * same process as {@link CoverHomeNavigator} — via:
 *
 * <pre>
 *   com.samsung.android.app.sublauncher.presentation.plugin.controller
 *       .SubLauncherBouncerViewController
 *           #requestBouncerWithIntent(android.content.Intent, android.app.PendingIntent)
 * </pre>
 *
 * That public method branches on the intent's {@code coverHomeBouncer} extra and the lock state:
 * <ul>
 *   <li><b>Locked + coverHomeBouncer=true</b> (what we use, matching Samsung's OWN cover-home
 *       unlock in {@code SubLauncherSubRoomNotification.requestCoverPopup}) &rarr; the controller
 *       calls {@code subScreenCallbackRepository.startSubHomeActivity()}, which runs the SYSTEM
 *       cover keyguard: the PIN / pattern pad appears on Display 1 and, on success, the keyguard is
 *       FULLY dismissed and cover Home resumes. It also arms coroutine jobs that send the cached
 *       PendingIntent after unlock.</li>
 *   <li><b>Locked + coverHomeBouncer=false</b> &rarr; {@code showWindowBouncer()} shows a plugin
 *       overlay PIN pad with "notification / quick-panel" semantics; {@code semDismissKeyguard()}
 *       is NOT called on success, so the global keyguard stays latched ({@code isKeyguardShowing}
 *       remains true) and the native overview/recents gesture is blocked afterwards. We do NOT use
 *       this path.</li>
 *   <li><b>Already unlockable</b> &rarr; {@code semDismissKeyguard()} + sends the PendingIntent
 *       immediately.</li>
 * </ul>
 * The post-unlock launch auto-targets the controller's own display (the cover), so the
 * PendingIntent lands on Display 1. This NEVER bypasses authentication: the system's own
 * bouncer verifies the credential; we only ask it to appear and hand it where to go afterwards.
 */
final class CoverBouncerUnlock {

    /**
     * Master switch for the whole swipe-up-to-unlock feature. ENABLED (the smooth v1 behaviour).
     *
     * <p>A locked-cover bottom-edge swipe-up calls {@link #requestCoverHomeUnlock(Context)} ->
     * {@code requestBouncerWithIntent} with {@code coverHomeBouncer=false}, which runs
     * {@code showWindowBouncer()} and presents the cover PIN pad on Display 1 (the smooth "home
     * button" the user liked).
     *
     * <p>Recents interaction: the earlier recents breakage was the old
     * {@code launchCoverHomeIntent()} fallback raising a keyguard bouncer on the DEAD display 0
     * (see memory "zflip-inner-screen-dead"), which wedged the window state so the native overview
     * could not resume {@code RecentsActivity} afterward. That fallback is now a safe no-op, so the
     * smooth unlock and the swipe-up-and-hold Recents gesture should coexist. If recents still
     * breaks after a clean unlock, the next suspect is the post-unlock PendingIntent launch below.
     */
    static final boolean ENABLED = true;

    private static final String TAG = "CoverSplit:BouncerUnlock: ";

    private static final String CONTROLLER_CLS =
            "com.samsung.android.app.sublauncher.presentation.plugin.controller."
                    + "SubLauncherBouncerViewController";

    /** The one live controller instance, captured from the SubLauncher plugin classloader. */
    private static volatile Object sController;

    private static final Handler sMain = new Handler(Looper.getMainLooper());

    private static final Set<ClassLoader> sHookedAodClassLoaders =
            Collections.newSetFromMap(new WeakHashMap<ClassLoader, Boolean>());

    private CoverBouncerUnlock() {
    }

    /**
     * Install the capture hooks on the SubLauncher plugin classloader (called from
     * {@code CoverHomeClockFix.ensureAodPluginHooks}, inside com.android.systemui).
     * We latch the controller instance from its constructor and from the keyguard /
     * unlock lifecycle callbacks, so a live instance is captured well before any swipe,
     * and re-captured on every screen-on in case it is recreated.
     */
    static void installAodHooks(final ClassLoader aodCl) {
        if (aodCl == null || !sHookedAodClassLoaders.add(aodCl)) return;
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(CONTROLLER_CLS, aodCl);
            if (cls == null) {
                XposedBridge.log(TAG + "controller class not found in this classloader");
                return;
            }
            XC_MethodHook capture = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject != null && param.thisObject != sController) {
                        sController = param.thisObject;
                        XposedBridge.log(TAG + "controller captured");
                    }
                }
            };
            XposedBridge.hookAllConstructors(cls, capture);
            // Public plugin lifecycle callbacks — fire on every keyguard show / unlock.
            try {
                XposedHelpers.findAndHookMethod(cls, "onKeyguardShowingChanged",
                        boolean.class, capture);
            } catch (Throwable ignored) {
            }
            try {
                XposedHelpers.findAndHookMethod(cls, "onUnlockedChanged",
                        boolean.class, capture);
            } catch (Throwable ignored) {
            }
            XposedBridge.log(TAG + "capture hooks installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "installAodHooks error: " + t);
        }
    }

    /** @return true once the cover bouncer controller has been captured. */
    static boolean isReady() {
        return sController != null;
    }

    /**
     * Ask Samsung's cover bouncer to appear (if the cover needs authentication) and to open the
     * cover Home on Display 1 once the user authenticates — or, if the cover is already
     * unlockable, to dismiss and open it straight away.
     *
     * @return true if the request was dispatched to the captured controller; false if the
     *         controller is not available yet (the caller should fall back).
     */
    static boolean requestCoverHomeUnlock(final Context coverCtx) {
        final Object controller = sController;
        if (controller == null || coverCtx == null) return false;
        sMain.post(new Runnable() {
            @Override
            public void run() {
                try {
                    // Post-unlock destination: the cover Home, on the cover display.
                    Intent home = new Intent(Intent.ACTION_MAIN);
                    home.addCategory("android.intent.category.SECONDARY_HOME");
                    home.setClassName("com.android.systemui",
                            "com.android.systemui.subscreen.SubHomeActivity");
                    home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);

                    PendingIntent pi = PendingIntent.getActivity(
                            coverCtx, 0, home,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);

                    // coverHomeBouncer=false -> the controller's showWindowBouncer() path, which
                    // presents the cover PIN pad directly on Display 1 and, after auth, sends OUR
                    // PendingIntent (cover Home). This is the smooth v1 behaviour the user asked for.
                    // (true instead routes through startSubHomeActivity(), which is SKIPPED when
                    // SubHome is already resumed behind the lock - so the pad often never shows.)
                    Intent fillIntent = new Intent();
                    fillIntent.putExtra("coverHomeBouncer", false);

                    XposedHelpers.callMethod(controller, "requestBouncerWithIntent",
                            fillIntent, pi);
                    XposedBridge.log(TAG + "requestBouncerWithIntent dispatched");
                } catch (Throwable t) {
                    XposedBridge.log(TAG + "requestCoverHomeUnlock error: " + t);
                }
            }
        });
        return true;
    }
}
