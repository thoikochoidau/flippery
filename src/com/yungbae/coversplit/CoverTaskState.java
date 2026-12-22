package com.yungbae.coversplit;

import android.app.ActivityManager;
import android.app.TaskStackListener;
import android.content.ComponentName;
import android.os.Handler;
import android.os.Looper;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Knows which task is on top of the cover screen without ever blocking the UI thread.
 *
 * The system tells us when the task stack changes; we read it once in the background and keep the
 * answer. This replaces the per-swipe and 650ms-polling getTasks() calls.
 */
final class CoverTaskState {
    private static final String TAG = "CoverSplit:Tasks: ";
    static final int TYPE_STANDARD = 1;
    static final int TYPE_HOME = 2;
    static final int TYPE_RECENTS = 3;

    private static final ExecutorService sExec = Executors.newSingleThreadExecutor();
    private static final Handler sMain = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Runnable> sListeners = new CopyOnWriteArrayList<>();
    private static final AtomicBoolean sQueued = new AtomicBoolean(false);

    private static volatile boolean sStarted;
    private static volatile boolean sHomeResumed;
    private static volatile int sTopType;
    private static TaskStackListener sListener;

    private CoverTaskState() {
    }

    static synchronized void ensureStarted() {
        if (sStarted) return;
        sStarted = true;
        try {
            sListener = new TaskStackListener() {
                @Override public void onTaskStackChanged() { refresh(); }
                @Override public void onTaskFocusChanged(int taskId, boolean focused) { refresh(); }
                @Override public void onTaskDisplayChanged(int taskId, int newDisplayId) { refresh(); }
            };
            XposedHelpers.callMethod(atm(), "registerTaskStackListener", sListener);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "task listener unavailable, using lifecycle only: " + t);
        }
        refresh();
    }

    /** Called on the UI thread whenever the top task on the cover screen changes. */
    static void addListener(Runnable r) {
        sListeners.addIfAbsent(r);
    }

    /** SubHomeActivity runs in this process, so its lifecycle is the fastest possible signal. */
    static void setHomeResumed(boolean resumed) {
        sHomeResumed = resumed;
        if (resumed) {
            publish(TYPE_HOME);
        }
        refresh();
    }

    static boolean isHomeTop() {
        // The task stack is authoritative: once a top type has resolved, trust it. Fall back to the
        // in-process SubHomeActivity lifecycle flag ONLY before any query has resolved (sTopType == 0),
        // so a latched sHomeResumed (e.g. a build whose SubHomeActivity never dispatches onPause) can
        // never report "home on top" while an app is actually frontmost on the cover.
        int t = sTopType;
        if (t != 0) return t == TYPE_HOME;
        return sHomeResumed;
    }

    static boolean isRecentsTop() {
        return !sHomeResumed && sTopType == TYPE_RECENTS;
    }

    /** Compact state string for diagnostics. */
    static String debugState() {
        return "topType=" + sTopType + ",homeResumed=" + sHomeResumed;
    }

    static void background(Runnable r) {
        sExec.execute(r);
    }

    static void refresh() {
        if (!sQueued.compareAndSet(false, true)) return;
        sExec.execute(new Runnable() {
            @Override
            public void run() {
                sQueued.set(false);
                int type = queryTopType();
                if (type != 0) publish(type);
            }
        });
    }

    /** Runs {@code onResult} on the UI thread with a fresh answer. */
    static void checkHomeTop(final HomeCheck onResult) {
        sExec.execute(new Runnable() {
            @Override
            public void run() {
                final int type = queryTopType();
                if (type != 0) publish(type);
                sMain.post(new Runnable() {
                    @Override
                    public void run() {
                        onResult.onResult(type == TYPE_HOME);
                    }
                });
            }
        });
    }

    interface HomeCheck {
        void onResult(boolean homeTop);
    }

    private static void publish(int type) {
        // Any concrete non-home top clears the latched home-resumed fast-path flag, so the lifecycle
        // signal can never override the authoritative task stack once an app/recents is frontmost.
        if (type != 0 && type != TYPE_HOME) sHomeResumed = false;
        if (sTopType == type) return;
        sTopType = type;
        sMain.post(new Runnable() {
            @Override
            public void run() {
                for (Runnable r : sListeners) {
                    try {
                        r.run();
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "listener error: " + t);
                    }
                }
            }
        });
    }

    private static Object atm() throws Throwable {
        return XposedHelpers.callStaticMethod(Class.forName("android.app.ActivityTaskManager"), "getInstance");
    }

    /** Never call on the UI thread. Returns 0 when nothing is visible on the cover screen. */
    private static int queryTopType() {
        try {
            List<?> tasks = (List<?>) XposedHelpers.callMethod(atm(), "getTasks", 16);
            if (tasks == null) return 0;
            for (Object o : tasks) {
                if (!(o instanceof ActivityManager.RunningTaskInfo)) continue;
                int displayId;
                try {
                    displayId = XposedHelpers.getIntField(o, "displayId");
                } catch (Throwable t) {
                    continue;
                }
                if (displayId != CoverGeometry.DISPLAY_ID) continue;
                // isVisible may be absent on some builds; a missing field must not abort the whole
                // query (which would freeze sTopType). Default to visible for the top cover task.
                boolean visible = true;
                try {
                    visible = XposedHelpers.getBooleanField(o, "isVisible");
                } catch (Throwable ignore) {
                    visible = true;
                }
                if (!visible) continue;
                ComponentName top = ((ActivityManager.RunningTaskInfo) o).topActivity;
                String cls = top != null ? top.getClassName() : "";
                if (cls.contains("SubHomeActivity") || cls.contains("SubLauncher")) return TYPE_HOME;
                if (cls.contains("RecentsActivity")) return TYPE_RECENTS;
                try {
                    return (Integer) XposedHelpers.callMethod(o, "getActivityType");
                } catch (Throwable t) {
                    return TYPE_STANDARD;
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }
}
