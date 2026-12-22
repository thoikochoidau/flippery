package com.yungbae.coversplit;

import android.content.Context;
import android.hardware.input.InputManager;
import android.os.Looper;
import android.view.BatchedInputEventReceiver;
import android.view.Choreographer;
import android.view.InputEvent;
import android.view.InputMonitor;
import android.view.MotionEvent;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * One input monitor for every Flippery gesture on the cover screen.
 *
 * Home/recents, the notification shade and Spotlight used to run three separate monitors that saw
 * the same finger and could each steal it. Here a touch has exactly one owner, decided when the
 * finger lands, in a fixed order: bottom edge, then top edge, then the middle of the home screen.
 */
final class CoverGestureRouter {
    private static final String TAG = "CoverSplit:Router: ";

    static final int SLOT_NAV = 0;
    static final int SLOT_SHADE = 1;
    static final int SLOT_SPOTLIGHT = 2;
    private static final int SLOTS = 3;

    interface Target {
        /** Returns true while this target is still interested in the current touch. */
        boolean onCoverTouch(MotionEvent ev);
    }

    private static final Target[] sTargets = new Target[SLOTS];
    private static Target sOwner;
    private static InputMonitor sMonitor;
    private static BatchedInputEventReceiver sReceiver;

    private CoverGestureRouter() {
    }

    /** UI thread only. */
    static void register(Context coverCtx, int slot, Target target) {
        sTargets[slot] = target;
        if (sMonitor != null) return;
        try {
            InputManager im = (InputManager) coverCtx.getSystemService(Context.INPUT_SERVICE);
            Object mon = XposedHelpers.callMethod(im, "monitorGestureInput",
                    "flippery-gestures", CoverGeometry.DISPLAY_ID);
            if (!(mon instanceof InputMonitor)) {
                XposedBridge.log(TAG + "no input monitor: " + mon);
                return;
            }
            sMonitor = (InputMonitor) mon;
            sReceiver = new BatchedInputEventReceiver(
                    sMonitor.getInputChannel(), Looper.getMainLooper(), Choreographer.getInstance()) {
                @Override
                public void onInputEvent(InputEvent event) {
                    try {
                        if (event instanceof MotionEvent) dispatch((MotionEvent) event);
                    } catch (Throwable t) {
                        sOwner = null;
                        XposedBridge.log(TAG + "touch error: " + t);
                    } finally {
                        finishInputEvent(event, true);
                    }
                }
            };
            XposedBridge.log(TAG + "single gesture monitor attached");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "attach failed: " + t);
        }
    }

    private static void dispatch(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            sOwner = null;
            for (Target t : sTargets) {
                if (t != null && t.onCoverTouch(ev)) {
                    sOwner = t;
                    return;
                }
            }
            return;
        }
        Target owner = sOwner;
        if (owner == null) return;
        boolean keep = owner.onCoverTouch(ev);
        if (!keep || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            sOwner = null;
        }
    }

    /** Takes the finger away from the app underneath once a swipe is certain. */
    static void pilfer() {
        try {
            if (sMonitor != null) sMonitor.pilferPointers();
        } catch (Throwable ignored) {
        }
    }
}
