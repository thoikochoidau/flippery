package com.yungbae.coversplit;

import android.content.Context;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;

/**
 * The single source of truth for the cover screen's size, rotation and camera notch.
 *
 * Every overlay asks this class instead of keeping its own copy of the maths, so they all agree
 * in all four rotations and for any `wm size`. The notch is always worked out from the stock panel and
 * scaled to the current resolution. A snapshot is immutable and always read live:
 * the framework already caches DisplayInfo in-process, so there is nothing to invalidate here.
 */
final class CoverGeometry {
    static final int DISPLAY_ID = 1;

    // Z Flip 5 cover panel at its stock resolution, and its camera area: (379,654)-(748,720).
    private static final int STOCK_W = 748;
    private static final int STOCK_H = 720;
    private static final int STOCK_NOTCH_LEFT = 379;
    private static final int STOCK_NOTCH_TOP = 654;
    private static final int DEFAULT_W = 1040;
    private static final int DEFAULT_H = 1000;

    final int width;
    final int height;
    final int rotation;
    /** Notch-free insets for the current rotation. */
    final int left, top, right, bottom;
    /** Exact camera rectangle, or empty when unknown. */
    final Rect notch;

    private CoverGeometry(int w, int h, int rot, int l, int t, int r, int b, Rect notch) {
        width = w;
        height = h;
        rotation = rot;
        left = l;
        top = t;
        right = r;
        bottom = b;
        this.notch = notch;
    }

    static Display display(Context ctx) {
        if (ctx == null) return null;
        try {
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            return dm != null ? dm.getDisplay(DISPLAY_ID) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static CoverGeometry current(Context ctx) {
        return of(display(ctx));
    }

    static CoverGeometry of(Display d) {
        int w = DEFAULT_W;
        int h = DEFAULT_H;
        int rot = Surface.ROTATION_0;
        if (d != null) {
            try {
                Point sz = new Point();
                d.getRealSize(sz);
                if (sz.x > 0 && sz.y > 0) {
                    w = sz.x;
                    h = sz.y;
                }
                rot = d.getRotation();
            } catch (Throwable ignored) {
            }
        }
        if (d != null && !isStockPanel(d)) return reported(d, w, h, rot);

        boolean side = rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270;
        int natW = side ? h : w;
        int natH = side ? w : h;
        Rect n = stockNotch(natW, natH);
        if (n.isEmpty()) return new CoverGeometry(w, h, rot, 0, 0, 0, 0, n);
        int band = natH - n.top;
        switch (rot) {
            case Surface.ROTATION_90:
                return new CoverGeometry(w, h, rot, 0, 0, band, 0,
                        new Rect(n.top, natW - n.right, n.bottom, natW - n.left));
            case Surface.ROTATION_180:
                return new CoverGeometry(w, h, rot, 0, band, 0, 0,
                        new Rect(natW - n.right, natH - n.bottom, natW - n.left, natH - n.top));
            case Surface.ROTATION_270:
                return new CoverGeometry(w, h, rot, band, 0, 0, 0,
                        new Rect(natH - n.bottom, n.left, natH - n.top, n.right));
            default:
                return new CoverGeometry(w, h, rot, 0, 0, 0, band, n);
        }
    }

    /**
     * Where the cameras fall in an upright picture of the given size.
     *
     * The picture is scaled evenly until it fits the glass and centred, so a size whose shape differs
     * from the panel gets black bars. Those bars can cover part or all of the camera area; Android's
     * own numbers ignore them and are wrong for such sizes. Empty when the cameras miss the picture.
     */
    static Rect stockNotch(int natW, int natH) {
        if (natW <= 0 || natH <= 0) return new Rect();
        double scale = Math.min(STOCK_W / (double) natW, STOCK_H / (double) natH);
        double barX = (STOCK_W - natW * scale) / 2d;
        double barY = (STOCK_H - natH * scale) / 2d;
        Rect r = new Rect(
                (int) Math.floor((STOCK_NOTCH_LEFT - barX) / scale),
                (int) Math.floor((STOCK_NOTCH_TOP - barY) / scale),
                (int) Math.ceil((STOCK_W - barX) / scale),
                (int) Math.ceil((STOCK_H - barY) / scale));
        if (!r.intersect(0, 0, natW, natH) || r.width() < 3 || r.height() < 3) r.setEmpty();
        return r;
    }

    static boolean isStockPanel(int physW, int physH) {
        return (physW == STOCK_W && physH == STOCK_H) || (physW == STOCK_H && physH == STOCK_W);
    }

    private static boolean isStockPanel(Display d) {
        try {
            Display.Mode m = d.getMode();
            return m == null || isStockPanel(m.getPhysicalWidth(), m.getPhysicalHeight());
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** Another panel: there are no stock numbers for it, so use what the system reports. */
    private static CoverGeometry reported(Display d, int w, int h, int rot) {
        int l = 0, t = 0, r = 0, b = 0;
        Rect notch = new Rect();
        try {
            DisplayCutout dc = d.getCutout();
            if (dc != null) {
                l = Math.max(0, dc.getSafeInsetLeft());
                t = Math.max(0, dc.getSafeInsetTop());
                r = Math.max(0, dc.getSafeInsetRight());
                b = Math.max(0, dc.getSafeInsetBottom());
                for (Rect rc : dc.getBoundingRects()) {
                    if (rc != null && rc.width() * rc.height() > notch.width() * notch.height()) notch.set(rc);
                }
            }
        } catch (Throwable ignored) {
        }
        return new CoverGeometry(w, h, rot, l, t, r, b, notch);
    }

    /** { left, top, right, bottom } */
    int[] insets() {
        return new int[] { left, top, right, bottom };
    }

    static int[] insets(Context ctx) {
        return current(ctx).insets();
    }

    int safeWidth() {
        return Math.max(1, width - left - right);
    }

    int safeHeight() {
        return Math.max(1, height - top - bottom);
    }

    /**
     * Keeps a sheet or button out of the notch, now and after every rotation, until it is detached.
     * Base values are the normal gaps in px; a side that has the notch gets the notch plus a small gap.
     */
    static void keepClear(final View v, final int l, final int t, final int r, final int b) {
        final ViewGroup.LayoutParams lp0 = v.getLayoutParams();
        if (!(lp0 instanceof ViewGroup.MarginLayoutParams)) return;
        final int wantedHeight = lp0.height;
        final Runnable apply = new Runnable() {
            @Override
            public void run() {
                ViewGroup.LayoutParams cur = v.getLayoutParams();
                if (!(cur instanceof ViewGroup.MarginLayoutParams)) return;
                ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) cur;
                CoverGeometry g = current(v.getContext());
                int gap = Math.round(6f * v.getResources().getDisplayMetrics().density);
                int nl = g.left > 0 ? Math.max(l, g.left + gap) : l;
                int nt = g.top > 0 ? Math.max(t, g.top + gap) : t;
                int nr = g.right > 0 ? Math.max(r, g.right + gap) : r;
                int nb = g.bottom > 0 ? Math.max(b, g.bottom + gap) : b;
                int h = wantedHeight > 0 ? Math.min(wantedHeight, g.height - nt - nb) : wantedHeight;
                if (lp.leftMargin == nl && lp.topMargin == nt && lp.rightMargin == nr
                        && lp.bottomMargin == nb && lp.height == h) return;
                lp.setMargins(nl, nt, nr, nb);
                lp.height = h;
                v.setLayoutParams(lp);
            }
        };
        apply.run();
        final DisplayManager.DisplayListener dl = new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int displayId) {}
            @Override public void onDisplayRemoved(int displayId) {}
            @Override public void onDisplayChanged(int displayId) {
                if (displayId == DISPLAY_ID) apply.run();
            }
        };
        v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View x) {
                apply.run();
                DisplayManager dm = (DisplayManager) x.getContext().getSystemService(Context.DISPLAY_SERVICE);
                if (dm != null) dm.registerDisplayListener(dl, new Handler(Looper.getMainLooper()));
            }

            @Override
            public void onViewDetachedFromWindow(View x) {
                DisplayManager dm = (DisplayManager) x.getContext().getSystemService(Context.DISPLAY_SERVICE);
                if (dm != null) dm.unregisterDisplayListener(dl);
            }
        });
    }

    boolean sameAs(CoverGeometry o) {
        return o != null && width == o.width && height == o.height && rotation == o.rotation
                && left == o.left && top == o.top && right == o.right && bottom == o.bottom;
    }
}
