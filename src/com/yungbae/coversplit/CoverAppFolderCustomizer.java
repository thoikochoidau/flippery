package com.yungbae.coversplit;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.hardware.display.DisplayManager;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Full OLED Monochrome Customizer, Folder Creator/Editor, and Long-Press Action Menu
 * for CoverSplit Apps on Display 1 (TYPE_SYSTEM_DIALOG so Display 1 IME sits cleanly on top).
 */
final class CoverAppFolderCustomizer {
    private static final int TYPE_SYSTEM_DIALOG = 2008;

    private static volatile WeakReference<View> sOverlayRef = new WeakReference<>(null);
    private static volatile WeakReference<WindowManager> sWmRef = new WeakReference<>(null);
    private static int sLastTab = 0;

    interface ToastCallback {
        void showToast(String msg);
    }

    private interface OnIntChange { void onChange(int val); }
    private interface OnBoolChange { void onChange(boolean val); }

    private CoverAppFolderCustomizer() {
    }

    static boolean isOpen() {
        View v = sOverlayRef.get();
        return v != null && v.isAttachedToWindow();
    }

    static void dismissIfOpen() {
        View v = sOverlayRef.get();
        WindowManager wm = sWmRef.get();
        if (v != null && wm != null && v.isAttachedToWindow()) {
            try {
                wm.removeViewImmediate(v);
            } catch (Throwable ignored) {
                try {
                    wm.removeView(v);
                } catch (Throwable ignored2) {
                }
            }
        }
        sOverlayRef = new WeakReference<>(null);
    }

    private static Context resolveCoverContext(Context baseCtx) {
        try {
            DisplayManager dm = (DisplayManager) baseCtx.getSystemService(Context.DISPLAY_SERVICE);
            Display cover = dm != null ? dm.getDisplay(CoverAppFolderStore.COVER_DISPLAY_ID) : null;
            if (cover != null) return baseCtx.createDisplayContext(cover);
        } catch (Throwable ignored) {
        }
        return baseCtx;
    }

    private static void mountOverlay(Context coverCtx, View overlay, String title, boolean needIme) {
        dismissIfOpen();
        WindowManager wm = (WindowManager) coverCtx.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                TYPE_SYSTEM_DIALOG,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.preferredRefreshRate = 60f;
        lp.setTitle(title);
        if (needIme) {
            lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING;
        }
        try {
            XposedHelpers.setIntField(lp, "layoutInDisplayCutoutMode", 3);
        } catch (Throwable ignored) {
        }
        try {
            wm.addView(overlay, lp);
            overlay.requestFocus();
            sOverlayRef = new WeakReference<>(overlay);
            sWmRef = new WeakReference<>(wm);
        } catch (Throwable t) {
            XposedBridge.log(CoverAppFolderStore.TAG + "mountOverlay error: " + t);
        }
    }

    private static FrameLayout createBackdrop(Context ctx) {
        FrameLayout backdrop = new FrameLayout(ctx) {
            @Override
            public boolean dispatchKeyEvent(KeyEvent event) {
                if ((event.getKeyCode() == KeyEvent.KEYCODE_BACK || event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE)
                        && event.getAction() == KeyEvent.ACTION_UP) {
                    dismissIfOpen();
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
        };
        backdrop.setBackgroundColor(0xDC000000);
        backdrop.setClickable(true);
        backdrop.setFocusableInTouchMode(true);
        backdrop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissIfOpen();
            }
        });
        return backdrop;
    }

    // =========================================================================
    // 1. Main 4-Tab Customizer (Layout / Icons / Dock / Apps)
    // =========================================================================

    static void showMainCustomizer(final Context baseCtx, final Runnable onEnterEditMode) {
        if (baseCtx == null) return;
        final Context ctx = resolveCoverContext(baseCtx);
        final float d = CoverAppFolderStore.getDensity(ctx);
        final CoverAppFolderStore.Config cfg = CoverAppFolderStore.loadConfig(ctx);

        FrameLayout backdrop = createBackdrop(ctx);
        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(CoverAppFolderStore.roundedStrokeBg(
                CoverAppFolderStore.COL_BLACK, 0x48FFFFFF, dp(d, 24), Math.max(1, dp(d, 1))));
        sheet.setPadding(dp(d, 13), dp(d, 11), dp(d, 13), dp(d, 13));
        sheet.setClickable(true);

        // Header
        LinearLayout titleRow = new LinearLayout(ctx);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleTv = new TextView(ctx);
        titleTv.setText("Customize");
        titleTv.setTextColor(CoverAppFolderStore.COL_WHITE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20.5f);
        setBold(titleTv);
        titleRow.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (onEnterEditMode != null) {
            TextView editBtn = makePill(ctx, d, "Reorder", CoverAppFolderStore.COL_BLACK, CoverAppFolderStore.COL_WHITE, true);
            editBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    dismissIfOpen();
                    onEnterEditMode.run();
                }
            });
            LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 44));
            eLp.rightMargin = dp(d, 6);
            titleRow.addView(editBtn, eLp);
        }

        TextView resetBtn = makePill(ctx, d, "Reset", CoverAppFolderStore.COL_BLACK, CoverAppFolderStore.COL_WHITE, true);
        resetBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                CoverAppFolderStore.tick(v);
                CoverAppFolderStore.saveConfig(ctx, new CoverAppFolderStore.Config());
                showMainCustomizer(baseCtx, onEnterEditMode);
            }
        });
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 44));
        rLp.rightMargin = dp(d, 6);
        titleRow.addView(resetBtn, rLp);

        TextView doneBtn = makePill(ctx, d, "Done", CoverAppFolderStore.COL_WHITE, CoverAppFolderStore.COL_BLACK, false);
        doneBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                CoverAppFolderStore.tick(v);
                dismissIfOpen();
            }
        });
        titleRow.addView(doneBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 44)));
        sheet.addView(titleRow);

        // 4 Tabs: Layout | Icons | Dock | Apps
        LinearLayout tabBar = new LinearLayout(ctx);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackground(CoverAppFolderStore.roundedStrokeBg(
                CoverAppFolderStore.COL_CARD, CoverAppFolderStore.COL_STROKE_SUBTLE, dp(d, 20), Math.max(1, dp(d, 0.9f))));
        tabBar.setPadding(dp(d, 4), dp(d, 4), dp(d, 4), dp(d, 4));

        final TextView[] tabs = new TextView[] {
                makeTabBtn(ctx, "Layout"),
                makeTabBtn(ctx, "Icons"),
                makeTabBtn(ctx, "Dock"),
                makeTabBtn(ctx, "Apps")
        };
        for (TextView t : tabs) {
            tabBar.addView(t, new LinearLayout.LayoutParams(0, dp(d, 46), 1f));
        }
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbLp.topMargin = dp(d, 12);
        tbLp.bottomMargin = dp(d, 12);
        sheet.addView(tabBar, tbLp);

        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        final LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final Runnable[] renderTab = new Runnable[1];
        renderTab[0] = new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < tabs.length; i++) {
                    styleTabBtn(tabs[i], d, sLastTab == i);
                }
                body.removeAllViews();
                if (sLastTab == 0) {
                    populateLayoutTab(ctx, d, body, cfg);
                } else if (sLastTab == 1) {
                    populateIconsTab(ctx, d, body, cfg);
                } else if (sLastTab == 2) {
                    populateDockTab(ctx, d, body, cfg);
                } else {
                    populateAppsFoldersTab(baseCtx, ctx, d, body, renderTab[0], onEnterEditMode);
                }
            }
        };

        for (int i = 0; i < tabs.length; i++) {
            final int idx = i;
            tabs[i].setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    sLastTab = idx;
                    renderTab[0].run();
                }
            });
        }
        renderTab[0].run();

        FrameLayout.LayoutParams sLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        sLp.setMargins(dp(d, 10), dp(d, 12), dp(d, 10), dp(d, 34));
        backdrop.addView(sheet, sLp);
        CoverGeometry.keepClear(sheet, dp(d, 10), dp(d, 12), dp(d, 10), dp(d, 34));

        mountOverlay(ctx, backdrop, "CoverAppFolderCustomizer", false);
    }

    private static void populateLayoutTab(
            final Context ctx, float d, LinearLayout body, final CoverAppFolderStore.Config cfg) {
        body.addView(buildToggleRow(ctx, d, "Rectangle apps (skip cutout)",
                "Keep apps above camera cutout band (reopen an app to apply)",
                CoverCutoutRect.isEnabled(ctx), new OnBoolChange() {
                    @Override public void onChange(boolean v) {
                        CoverCutoutRect.setEnabled(ctx, v);
                    }
                }));

        body.addView(buildChoiceRow(ctx, d, "View mode",
                new String[]{"Grid", "List"}, cfg.viewMode,
                new OnIntChange() {
                    @Override public void onChange(int idx) { cfg.viewMode = idx; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildChoiceRow(ctx, d, "Grid columns",
                new String[]{"2", "3", "4", "5", "6"}, cfg.columns - 2,
                new OnIntChange() {
                    @Override public void onChange(int idx) { cfg.columns = 2 + idx; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildSliderRow(ctx, d, "Row spacing", cfg.rowGapDp, 4, 24, "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) { cfg.rowGapDp = val; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildChoiceRow(ctx, d, "Default tab",
                new String[]{"A\u2013Z", "Recent", "\u2605 Fav"}, CoverAppFolderStore.loadLastTab(ctx, cfg.defaultTab),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        cfg.defaultTab = idx;
                        CoverAppFolderStore.saveLastTab(ctx, idx);
                        CoverAppFolderStore.saveConfig(ctx, cfg);
                    }
                }));

        body.addView(buildChoiceRow(ctx, d, "Backdrop",
                new String[]{"OLED", "Obsidian", "Clear"}, cfg.surfaceStyle,
                new OnIntChange() {
                    @Override public void onChange(int idx) { cfg.surfaceStyle = idx; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildToggleRow(ctx, d, "Pin favourites first", "Keep starred apps above A\u2013Z list",
                cfg.pinFavsFirst, new OnBoolChange() {
                    @Override public void onChange(boolean v) { cfg.pinFavsFirst = v; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildToggleRow(ctx, d, "Details & badges", "Status bar, \u2605 badges & install age",
                cfg.showDetails, new OnBoolChange() {
                    @Override public void onChange(boolean v) { cfg.showDetails = v; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildToggleRow(ctx, d, "Hairline border", "Crisp 1dp white frame around widget",
                cfg.showBorder, new OnBoolChange() {
                    @Override public void onChange(boolean v) { cfg.showBorder = v; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildToggleRow(ctx, d, "Drag & drop edit", "Hold & drag icons in Edit Mode to reorder or group",
                cfg.dragDropEdit, new OnBoolChange() {
                    @Override public void onChange(boolean v) {
                        cfg.dragDropEdit = v;
                        CoverAppFolderStore.saveConfig(ctx, cfg);
                    }
                }));

        body.addView(buildToggleRow(ctx, d, "Widget edit lock", "Block system long-press widget editor",
                CoverHomeClockFix.isWidgetEditLocked(ctx), new OnBoolChange() {
                    @Override public void onChange(boolean v) { CoverHomeClockFix.setWidgetEditLocked(ctx, v); }
                }));
    }

    private static void populateIconsTab(
            final Context ctx, float d, LinearLayout body, final CoverAppFolderStore.Config cfg) {
        body.addView(buildSliderRow(ctx, d, "Grid icon size", cfg.iconDp, 30, 96, "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) { cfg.iconDp = val; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildSliderRow(ctx, d, "List icon size", cfg.listIconDp, 24, 84, "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) { cfg.listIconDp = val; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildChoiceRow(ctx, d, "Icon frame",
                new String[]{"Squircle", "Circle", "Raw"}, cfg.iconFrame,
                new OnIntChange() {
                    @Override public void onChange(int idx) { cfg.iconFrame = idx; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildSliderRow(ctx, d, "Squircle roundness", cfg.iconRadiusPct, 10, 50, "%",
                new OnIntChange() {
                    @Override public void onChange(int val) { cfg.iconRadiusPct = val; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildSliderRow(ctx, d, "Icon opacity", cfg.iconAlphaPct, 55, 100, "%",
                new OnIntChange() {
                    @Override public void onChange(int val) { cfg.iconAlphaPct = val; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildToggleRow(ctx, d, "Monochrome B&W icons", "High-contrast grayscale icon filter",
                cfg.monochromeIcons, new OnBoolChange() {
                    @Override public void onChange(boolean v) { cfg.monochromeIcons = v; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildToggleRow(ctx, d, "Show app labels", "Display names below/beside icons",
                cfg.showLabels, new OnBoolChange() {
                    @Override public void onChange(boolean v) { cfg.showLabels = v; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildSliderRow(ctx, d, "Label size", cfg.labelSp, 9, 15, "sp",
                new OnIntChange() {
                    @Override public void onChange(int val) { cfg.labelSp = val; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildChoiceRow(ctx, d, "Label style",
                new String[]{"Regular", "Bold", "UPPER"}, cfg.labelStyle,
                new OnIntChange() {
                    @Override public void onChange(int idx) { cfg.labelStyle = idx; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildChoiceRow(ctx, d, "Label lines",
                new String[]{"1 Line", "2 Lines"}, cfg.labelLines - 1,
                new OnIntChange() {
                    @Override public void onChange(int idx) { cfg.labelLines = 1 + idx; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));
    }

    private static void populateDockTab(
            final Context ctx, float d, LinearLayout body, final CoverAppFolderStore.Config cfg) {
        TextView info = new TextView(ctx);
        info.setText("Pure white A\u2013Z dock bar. Slide your finger smoothly across letters for 60fps macOS genie magnification.");
        info.setTextColor(CoverAppFolderStore.COL_TEXT_MUTED);
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        info.setPadding(dp(d, 6), dp(d, 2), dp(d, 6), dp(d, 12));
        body.addView(info);

        body.addView(buildChoiceRow(ctx, d, "Dock side & orientation",
                new String[]{"Right", "Left", "Top", "Bottom", "Off"}, cfg.dockSide,
                new OnIntChange() {
                    @Override public void onChange(int idx) { cfg.dockSide = idx; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildSliderRow(ctx, d, "Genie scale strength", cfg.dockScalePct, 130, 280, "%",
                new OnIntChange() {
                    @Override public void onChange(int val) { cfg.dockScalePct = val; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));

        body.addView(buildSliderRow(ctx, d, "Base letter size", cfg.dockSizeSp, 9, 16, "sp",
                new OnIntChange() {
                    @Override public void onChange(int val) { cfg.dockSizeSp = val; CoverAppFolderStore.saveConfig(ctx, cfg); }
                }));
    }

    private static void populateAppsFoldersTab(
            final Context baseCtx, final Context ctx, float d, LinearLayout body,
            final Runnable rebuild, final Runnable onEnterEditMode) {
        // "+ New Folder" prominent inverted button
        TextView newFolderBtn = makePill(ctx, d, "+ Create New Folder",
                CoverAppFolderStore.COL_WHITE, CoverAppFolderStore.COL_BLACK, false);
        newFolderBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                CoverAppFolderStore.tick(v);
                showFolderNameDialog(baseCtx, null, null, new Runnable() {
                    @Override
                    public void run() {
                        showMainCustomizer(baseCtx, onEnterEditMode);
                    }
                });
            }
        });
        LinearLayout.LayoutParams nfLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 48));
        nfLp.bottomMargin = dp(d, 12);
        body.addView(newFolderBtn, nfLp);

        // Existing folders
        List<CoverAppFolderStore.FolderItem> folders = CoverAppFolderStore.loadFolders(ctx);
        if (!folders.isEmpty()) {
            body.addView(makeSectionTitle(ctx, d, "FOLDERS (" + folders.size() + ")"));
            for (final CoverAppFolderStore.FolderItem folder : folders) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(CoverAppFolderStore.roundedStrokeBg(
                        CoverAppFolderStore.COL_CARD, CoverAppFolderStore.COL_STROKE_SUBTLE,
                        dp(d, 16), Math.max(1, dp(d, 0.8f))));
                row.setPadding(dp(d, 14), dp(d, 12), dp(d, 10), dp(d, 12));

                LinearLayout infoCol = new LinearLayout(ctx);
                infoCol.setOrientation(LinearLayout.VERTICAL);
                TextView fn = new TextView(ctx);
                fn.setText(folder.name);
                fn.setTextColor(CoverAppFolderStore.COL_WHITE);
                fn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
                setBold(fn);
                infoCol.addView(fn);

                TextView fc = new TextView(ctx);
                fc.setText(folder.appKeys.size() + (folder.appKeys.size() == 1 ? " app" : " apps"));
                fc.setTextColor(CoverAppFolderStore.COL_TEXT_MUTED);
                fc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                infoCol.addView(fc);
                row.addView(infoCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView appsBtn = makePill(ctx, d, "Apps", CoverAppFolderStore.COL_BLACK, CoverAppFolderStore.COL_WHITE, true);
                appsBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        CoverAppFolderStore.tick(v);
                        showFolderAppsPicker(baseCtx, folder, new Runnable() {
                            @Override public void run() { showMainCustomizer(baseCtx, onEnterEditMode); }
                        });
                    }
                });
                LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 42));
                aLp.rightMargin = dp(d, 6);
                row.addView(appsBtn, aLp);

                TextView renBtn = makePill(ctx, d, "Rename", CoverAppFolderStore.COL_BLACK, CoverAppFolderStore.COL_WHITE, true);
                renBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        CoverAppFolderStore.tick(v);
                        showFolderNameDialog(baseCtx, folder, null, new Runnable() {
                            @Override public void run() { showMainCustomizer(baseCtx, onEnterEditMode); }
                        });
                    }
                });
                LinearLayout.LayoutParams rnLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 42));
                rnLp.rightMargin = dp(d, 6);
                row.addView(renBtn, rnLp);

                TextView delBtn = makePill(ctx, d, "\u00D7", CoverAppFolderStore.COL_ELEVATED, CoverAppFolderStore.COL_WHITE, false);
                delBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        CoverAppFolderStore.tick(v);
                        CoverAppFolderStore.deleteFolder(ctx, folder.id);
                        rebuild.run();
                    }
                });
                row.addView(delBtn, new LinearLayout.LayoutParams(dp(d, 42), dp(d, 42)));

                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = dp(d, 8);
                body.addView(row, rlp);
            }
        }

        // Favourites + All Apps
        final List<String> favs = CoverAppFolderStore.loadFavs(ctx);
        final List<String> hidden = CoverAppFolderStore.loadHidden(ctx);
        List<CoverAppFolderStore.AppItem> all = CoverAppFolderStore.getAllApps();
        Map<String, CoverAppFolderStore.AppItem> byKey = CoverAppFolderStore.getAppMap();

        if (!favs.isEmpty()) {
            body.addView(makeSectionTitle(ctx, d, "FAVOURITES (" + favs.size() + ")"));
            for (int i = 0; i < favs.size(); i++) {
                final int idx = i;
                final String key = favs.get(i);
                CoverAppFolderStore.AppItem item = byKey.get(key);
                if (item == null) continue;
                body.addView(buildAppManageRow(ctx, d, item, true, hidden.contains(key),
                        idx > 0, idx < favs.size() - 1,
                        new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                CoverAppFolderStore.tick(v);
                                Collections.swap(favs, idx, idx - 1);
                                CoverAppFolderStore.saveFavs(ctx, favs);
                                rebuild.run();
                            }
                        },
                        new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                CoverAppFolderStore.tick(v);
                                Collections.swap(favs, idx, idx + 1);
                                CoverAppFolderStore.saveFavs(ctx, favs);
                                rebuild.run();
                            }
                        },
                        new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                CoverAppFolderStore.tick(v);
                                favs.remove(key);
                                CoverAppFolderStore.saveFavs(ctx, favs);
                                rebuild.run();
                            }
                        },
                        new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                CoverAppFolderStore.tick(v);
                                if (hidden.contains(key)) hidden.remove(key);
                                else hidden.add(key);
                                CoverAppFolderStore.saveHidden(ctx, hidden);
                                rebuild.run();
                            }
                        }));
            }
        }

        body.addView(makeSectionTitle(ctx, d, "ALL APPS (" + all.size() + ")"));
        for (final CoverAppFolderStore.AppItem item : all) {
            if (favs.contains(item.key)) continue;
            body.addView(buildAppManageRow(ctx, d, item, false, hidden.contains(item.key),
                    false, false, null, null,
                    new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            CoverAppFolderStore.tick(v);
                            favs.add(item.key);
                            CoverAppFolderStore.saveFavs(ctx, favs);
                            rebuild.run();
                        }
                    },
                    new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            CoverAppFolderStore.tick(v);
                            if (hidden.contains(item.key)) hidden.remove(item.key);
                            else hidden.add(item.key);
                            CoverAppFolderStore.saveHidden(ctx, hidden);
                            rebuild.run();
                        }
                    }));
        }
    }

    // =========================================================================
    // 2. Folder Create / Rename Dialog (with Display 1 Keyboard + Presets)
    // =========================================================================

    static void showFolderNameDialog(
            final Context baseCtx,
            final CoverAppFolderStore.FolderItem existing,
            final List<String> initialKeys,
            final Runnable onDone) {
        final Context ctx = resolveCoverContext(baseCtx);
        final float d = CoverAppFolderStore.getDensity(ctx);
        FrameLayout backdrop = createBackdrop(ctx);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(CoverAppFolderStore.roundedStrokeBg(
                CoverAppFolderStore.COL_BLACK, 0x52FFFFFF, dp(d, 22), Math.max(1, dp(d, 1))));
        card.setPadding(dp(d, 16), dp(d, 14), dp(d, 16), dp(d, 14));
        card.setClickable(true);

        TextView heading = new TextView(ctx);
        heading.setText(existing != null ? "Rename Folder" : "New Folder");
        heading.setTextColor(CoverAppFolderStore.COL_WHITE);
        heading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        setBold(heading);
        card.addView(heading);

        final EditText input = new EditText(ctx) {
            @Override
            public boolean onKeyPreIme(int keyCode, KeyEvent event) {
                if (keyCode == KeyEvent.KEYCODE_BACK && event != null && event.getAction() == KeyEvent.ACTION_UP) {
                    dismissIfOpen();
                    return true;
                }
                return super.onKeyPreIme(keyCode, event);
            }
        };
        input.setHint("Folder name...");
        input.setHintTextColor(0x66FFFFFF);
        input.setTextColor(CoverAppFolderStore.COL_WHITE);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18.5f);
        input.setSingleLine(true);
        input.setPadding(dp(d, 14), dp(d, 12), dp(d, 14), dp(d, 12));
        input.setBackground(CoverAppFolderStore.roundedStrokeBg(
                CoverAppFolderStore.COL_CARD, 0x4DFFFFFF, dp(d, 16), Math.max(1, dp(d, 1))));
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        if (existing != null) {
            input.setText(existing.name);
            input.setSelection(existing.name.length());
        }
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inLp.topMargin = dp(d, 12);
        card.addView(input, inLp);

        // Quick editorial preset chips (chunky human-hand pills)
        LinearLayout presets = new LinearLayout(ctx);
        presets.setOrientation(LinearLayout.HORIZONTAL);
        String[] presetNames = new String[]{"Social", "Media", "Tools", "Work", "Games"};
        for (int pi = 0; pi < presetNames.length; pi++) {
            final String pn = presetNames[pi];
            TextView chip = makePill(ctx, d, pn, CoverAppFolderStore.COL_CARD, CoverAppFolderStore.COL_TEXT_SEC, true);
            chip.setPadding(dp(d, 4), 0, dp(d, 4), 0);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    input.setText(pn);
                    input.setSelection(pn.length());
                }
            });
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, dp(d, 40), 1f);
            if (pi < presetNames.length - 1) cLp.rightMargin = dp(d, 5);
            presets.addView(chip, cLp);
        }
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.topMargin = dp(d, 10);
        card.addView(presets, pLp);

        final Runnable commit = new Runnable() {
            @Override
            public void run() {
                String name = input.getText() != null ? input.getText().toString().trim() : "";
                if (name.isEmpty()) name = "Folder";
                hideIme(ctx, input);
                if (existing != null) {
                    CoverAppFolderStore.renameFolder(ctx, existing.id, name);
                    dismissIfOpen();
                    if (onDone != null) onDone.run();
                } else {
                    CoverAppFolderStore.FolderItem created = CoverAppFolderStore.createFolder(ctx, name, initialKeys);
                    dismissIfOpen();
                    if (initialKeys == null || initialKeys.isEmpty()) {
                        showFolderAppsPicker(baseCtx, created, onDone);
                    } else if (onDone != null) {
                        onDone.run();
                    }
                }
            }
        };

        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                commit.run();
                return true;
            }
        });

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);

        TextView cancelBtn = makePill(ctx, d, "Cancel", CoverAppFolderStore.COL_BLACK, CoverAppFolderStore.COL_WHITE, true);
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { hideIme(ctx, input); dismissIfOpen(); }
        });
        LinearLayout.LayoutParams caLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 46));
        caLp.rightMargin = dp(d, 10);
        btnRow.addView(cancelBtn, caLp);

        TextView saveBtn = makePill(ctx, d, existing != null ? "Save" : "Create",
                CoverAppFolderStore.COL_WHITE, CoverAppFolderStore.COL_BLACK, false);
        saveBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { CoverAppFolderStore.tick(v); commit.run(); }
        });
        btnRow.addView(saveBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 46)));

        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = dp(d, 12);
        card.addView(btnRow, bLp);

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        cardLp.setMargins(dp(d, 18), dp(d, 26), dp(d, 18), 0);
        backdrop.addView(card, cardLp);
        CoverGeometry.keepClear(card, dp(d, 18), dp(d, 26), dp(d, 18), 0);

        mountOverlay(ctx, backdrop, "CoverFolderNameDialog", true);
        input.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    input.requestFocus();
                    InputMethodManager imm = (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
                } catch (Throwable ignored) {
                }
            }
        }, 80L);
    }

    // =========================================================================
    // 3. Folder Multi-Select App Picker
    // =========================================================================

    static void showFolderAppsPicker(
            final Context baseCtx, final CoverAppFolderStore.FolderItem folder, final Runnable onDone) {
        if (baseCtx == null || folder == null) return;
        final Context ctx = resolveCoverContext(baseCtx);
        final float d = CoverAppFolderStore.getDensity(ctx);
        FrameLayout backdrop = createBackdrop(ctx);

        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(CoverAppFolderStore.roundedStrokeBg(
                CoverAppFolderStore.COL_BLACK, 0x48FFFFFF, dp(d, 24), Math.max(1, dp(d, 1))));
        sheet.setPadding(dp(d, 14), dp(d, 12), dp(d, 14), dp(d, 14));
        sheet.setClickable(true);

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(ctx);
        title.setText(folder.name + "  \u00B7  Select Apps");
        title.setTextColor(CoverAppFolderStore.COL_WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19.5f);
        setBold(title);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView done = makePill(ctx, d, "Done", CoverAppFolderStore.COL_WHITE, CoverAppFolderStore.COL_BLACK, false);
        done.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                CoverAppFolderStore.tick(v);
                dismissIfOpen();
                if (onDone != null) onDone.run();
            }
        });
        top.addView(done, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 44)));
        sheet.addView(top);

        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);

        final List<String> selected = new ArrayList<>(folder.appKeys);
        for (final CoverAppFolderStore.AppItem item : CoverAppFolderStore.getAllApps()) {
            final boolean[] inFolder = new boolean[]{ selected.contains(item.key) };
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(CoverAppFolderStore.roundedStrokeBg(
                    CoverAppFolderStore.COL_CARD, CoverAppFolderStore.COL_STROKE_SUBTLE,
                    dp(d, 16), Math.max(1, dp(d, 0.8f))));
            row.setPadding(dp(d, 14), dp(d, 12), dp(d, 14), dp(d, 12));

            ImageView iv = new ImageView(ctx);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            CoverAppFolderStore.bindAppIconAsync(ctx, iv, item, dp(d, 38));
            LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(d, 38), dp(d, 38));
            iLp.rightMargin = dp(d, 12);
            row.addView(iv, iLp);

            TextView name = new TextView(ctx);
            name.setText(item.label);
            name.setTextColor(CoverAppFolderStore.COL_WHITE);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            final TextView check = new TextView(ctx);
            check.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
            check.setGravity(Gravity.CENTER);
            setBold(check);
            styleCheckPill(check, d, inFolder[0]);
            row.addView(check, new LinearLayout.LayoutParams(dp(d, 40), dp(d, 40)));

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    CoverAppFolderStore.tick(v);
                    inFolder[0] = !inFolder[0];
                    if (inFolder[0]) {
                        CoverAppFolderStore.addAppToFolder(ctx, folder.id, item.key);
                        if (!selected.contains(item.key)) selected.add(item.key);
                    } else {
                        CoverAppFolderStore.removeAppFromFolder(ctx, folder.id, item.key);
                        selected.remove(item.key);
                    }
                    styleCheckPill(check, d, inFolder[0]);
                }
            });

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(d, 8);
            list.addView(row, rlp);
        }

        scroll.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scLp.topMargin = dp(d, 12);
        sheet.addView(scroll, scLp);

        FrameLayout.LayoutParams sLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        sLp.setMargins(dp(d, 10), dp(d, 12), dp(d, 10), dp(d, 34));
        backdrop.addView(sheet, sLp);
        CoverGeometry.keepClear(sheet, dp(d, 10), dp(d, 12), dp(d, 10), dp(d, 34));
        mountOverlay(ctx, backdrop, "CoverFolderAppsPicker", false);
    }

    // =========================================================================
    // 4. Long-Press OLED Context Action Menu & Quick Folder Picker
    // =========================================================================

    static void showAppContextMenu(
            final Context baseCtx,
            final CoverAppFolderStore.AppItem item,
            final boolean isFav,
            final Runnable onEnterEditMode,
            final ToastCallback toastCb) {
        if (baseCtx == null || item == null) return;
        final Context ctx = resolveCoverContext(baseCtx);
        final float d = CoverAppFolderStore.getDensity(ctx);
        FrameLayout backdrop = createBackdrop(ctx);

        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(CoverAppFolderStore.roundedStrokeBg(
                CoverAppFolderStore.COL_BLACK, 0x52FFFFFF, dp(d, 22), Math.max(1, dp(d, 1))));
        sheet.setPadding(dp(d, 14), dp(d, 14), dp(d, 14), dp(d, 12));
        sheet.setClickable(true);

        // App Header
        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        CoverAppFolderStore.bindAppIconAsync(ctx, iv, item, dp(d, 40));
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(d, 40), dp(d, 40));
        iLp.rightMargin = dp(d, 12);
        head.addView(iv, iLp);

        TextView title = new TextView(ctx);
        title.setText(item.label);
        title.setTextColor(CoverAppFolderStore.COL_WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19.5f);
        setBold(title);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sheet.addView(head);

        View div = new View(ctx);
        div.setBackgroundColor(CoverAppFolderStore.COL_DIVIDER);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(d, 0.8f)));
        dLp.topMargin = dp(d, 10);
        dLp.bottomMargin = dp(d, 8);
        sheet.addView(div, dLp);

        sheet.addView(makeMenuAction(ctx, d,
                isFav ? "\u2605  Remove from Favourites" : "\u2605  Add to Favourites", !isFav,
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        CoverAppFolderStore.tick(v);
                        boolean added = CoverAppFolderStore.toggleFavourite(ctx, item.key);
                        dismissIfOpen();
                        if (toastCb != null) {
                            toastCb.showToast(added ? ("\u2605 " + item.label + " favourited")
                                    : ("Removed " + item.label + " from Favourites"));
                        }
                    }
                }));

        sheet.addView(makeMenuAction(ctx, d, "+  Add to Folder", false,
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        CoverAppFolderStore.tick(v);
                        showAddAppToFolderDialog(baseCtx, item, toastCb);
                    }
                }));

        if (onEnterEditMode != null) {
            sheet.addView(makeMenuAction(ctx, d, "\u2195  Reorder & Group Apps", false,
                    new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            CoverAppFolderStore.tick(v);
                            dismissIfOpen();
                            onEnterEditMode.run();
                        }
                    }));
        }

        sheet.addView(makeMenuAction(ctx, d, "\u24D8  App Info", false,
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        CoverAppFolderStore.tick(v);
                        dismissIfOpen();
                        CoverAppFolderStore.launchAppInfoOnCover(ctx, item.packageName);
                    }
                }));

        sheet.addView(makeMenuAction(ctx, d, "\u2715  Hide from Folder", false,
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        CoverAppFolderStore.tick(v);
                        CoverAppFolderStore.hideApp(ctx, item.key);
                        dismissIfOpen();
                        if (toastCb != null) toastCb.showToast("Hidden " + item.label);
                    }
                }));

        FrameLayout.LayoutParams sLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.gravity = Gravity.CENTER;
        sLp.setMargins(dp(d, 28), dp(d, 20), dp(d, 28), dp(d, 48));
        backdrop.addView(sheet, sLp);
        CoverGeometry.keepClear(sheet, dp(d, 28), dp(d, 20), dp(d, 28), dp(d, 48));
        mountOverlay(ctx, backdrop, "CoverAppContextMenu", false);
    }

    private static void showAddAppToFolderDialog(
            final Context baseCtx, final CoverAppFolderStore.AppItem item, final ToastCallback toastCb) {
        final Context ctx = resolveCoverContext(baseCtx);
        final float d = CoverAppFolderStore.getDensity(ctx);
        final List<CoverAppFolderStore.FolderItem> folders = CoverAppFolderStore.loadFolders(ctx);

        if (folders.isEmpty()) {
            List<String> keys = new ArrayList<>();
            keys.add(item.key);
            showFolderNameDialog(baseCtx, null, keys, new Runnable() {
                @Override public void run() {
                    if (toastCb != null) toastCb.showToast("Created folder with " + item.label);
                }
            });
            return;
        }

        FrameLayout backdrop = createBackdrop(ctx);
        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(CoverAppFolderStore.roundedStrokeBg(
                CoverAppFolderStore.COL_BLACK, 0x52FFFFFF, dp(d, 22), Math.max(1, dp(d, 1))));
        sheet.setPadding(dp(d, 14), dp(d, 14), dp(d, 14), dp(d, 12));
        sheet.setClickable(true);

        TextView head = new TextView(ctx);
        head.setText("Add " + item.label + " to...");
        head.setTextColor(CoverAppFolderStore.COL_WHITE);
        head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f);
        setBold(head);
        sheet.addView(head);

        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lLp.topMargin = dp(d, 10);

        for (final CoverAppFolderStore.FolderItem f : folders) {
            list.addView(makeMenuAction(ctx, d,
                    f.name + "  (" + f.appKeys.size() + ")", false,
                    new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            CoverAppFolderStore.tick(v);
                            CoverAppFolderStore.addAppToFolder(ctx, f.id, item.key);
                            dismissIfOpen();
                            if (toastCb != null) toastCb.showToast("Added to " + f.name);
                        }
                    }));
        }

        list.addView(makeMenuAction(ctx, d, "+  Create New Folder", true,
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        CoverAppFolderStore.tick(v);
                        List<String> keys = new ArrayList<>();
                        keys.add(item.key);
                        showFolderNameDialog(baseCtx, null, keys, new Runnable() {
                            @Override public void run() {
                                if (toastCb != null) toastCb.showToast("Created folder with " + item.label);
                            }
                        });
                    }
                }));

        sheet.addView(list, lLp);

        FrameLayout.LayoutParams sLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.gravity = Gravity.CENTER;
        sLp.setMargins(dp(d, 28), dp(d, 20), dp(d, 28), dp(d, 48));
        backdrop.addView(sheet, sLp);
        CoverGeometry.keepClear(sheet, dp(d, 28), dp(d, 20), dp(d, 28), dp(d, 48));
        mountOverlay(ctx, backdrop, "CoverAddToFolderDialog", false);
    }

    // =========================================================================
    // UI Primitive Helpers (Pure OLED B&W Inverted Design)
    // =========================================================================

    private static View makeMenuAction(Context ctx, float d, String text, boolean inverted, View.OnClickListener l) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(inverted ? CoverAppFolderStore.COL_BLACK : CoverAppFolderStore.COL_WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        if (inverted) setBold(tv);
        tv.setGravity(Gravity.CENTER_VERTICAL);
        tv.setMinHeight(dp(d, 52));
        tv.setPadding(dp(d, 16), dp(d, 13), dp(d, 16), dp(d, 13));
        if (inverted) {
            tv.setBackground(CoverAppFolderStore.roundedBg(CoverAppFolderStore.COL_WHITE, dp(d, 16)));
        } else {
            tv.setBackground(CoverAppFolderStore.roundedStrokeBg(
                    CoverAppFolderStore.COL_CARD, CoverAppFolderStore.COL_STROKE_SUBTLE,
                    dp(d, 16), Math.max(1, dp(d, 0.9f))));
        }
        tv.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(d, 8);
        tv.setLayoutParams(lp);
        return tv;
    }

    private static View buildAppManageRow(
            Context ctx, float d, CoverAppFolderStore.AppItem item, boolean isFav, boolean isHidden,
            boolean canUp, boolean canDown,
            View.OnClickListener onUp, View.OnClickListener onDown,
            View.OnClickListener onFav, View.OnClickListener onHide) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(CoverAppFolderStore.roundedStrokeBg(
                CoverAppFolderStore.COL_CARD, CoverAppFolderStore.COL_STROKE_SUBTLE,
                dp(d, 16), Math.max(1, dp(d, 0.8f))));
        row.setPadding(dp(d, 12), dp(d, 11), dp(d, 10), dp(d, 11));

        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        CoverAppFolderStore.bindAppIconAsync(ctx, iv, item, dp(d, 36));
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(d, 36), dp(d, 36));
        iLp.rightMargin = dp(d, 11);
        row.addView(iv, iLp);

        TextView name = new TextView(ctx);
        name.setText(item.label);
        name.setTextColor(isHidden ? CoverAppFolderStore.COL_TEXT_MUTED : CoverAppFolderStore.COL_WHITE);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (isFav) {
            TextView upBtn = makeMiniBtn(ctx, d, "\u25B2", canUp ? CoverAppFolderStore.COL_WHITE : 0x33FFFFFF,
                    CoverAppFolderStore.COL_ELEVATED, false);
            if (canUp && onUp != null) upBtn.setOnClickListener(onUp);
            LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(dp(d, 38), dp(d, 38));
            uLp.leftMargin = dp(d, 5);
            row.addView(upBtn, uLp);

            TextView dnBtn = makeMiniBtn(ctx, d, "\u25BC", canDown ? CoverAppFolderStore.COL_WHITE : 0x33FFFFFF,
                    CoverAppFolderStore.COL_ELEVATED, false);
            if (canDown && onDown != null) dnBtn.setOnClickListener(onDown);
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(d, 38), dp(d, 38));
            dLp.leftMargin = dp(d, 5);
            row.addView(dnBtn, dLp);
        }

        TextView favBtn = makeMiniBtn(ctx, d, "\u2605",
                isFav ? CoverAppFolderStore.COL_BLACK : CoverAppFolderStore.COL_WHITE,
                isFav ? CoverAppFolderStore.COL_WHITE : CoverAppFolderStore.COL_BLACK, !isFav);
        favBtn.setOnClickListener(onFav);
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(dp(d, 40), dp(d, 40));
        fLp.leftMargin = dp(d, 6);
        row.addView(favBtn, fLp);

        TextView hideBtn = makePill(ctx, d, isHidden ? "Hidden" : "Show",
                isHidden ? CoverAppFolderStore.COL_ELEVATED : CoverAppFolderStore.COL_BLACK,
                isHidden ? CoverAppFolderStore.COL_TEXT_MUTED : CoverAppFolderStore.COL_WHITE, true);
        hideBtn.setOnClickListener(onHide);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 40));
        hLp.leftMargin = dp(d, 6);
        row.addView(hideBtn, hLp);

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(d, 8);
        row.setLayoutParams(rlp);
        return row;
    }

    private static View buildChoiceRow(
            Context ctx, final float d, String label, String[] options, int selectedIdx,
            final OnIntChange listener) {
        LinearLayout card = makeControlCard(ctx, d);
        TextView title = new TextView(ctx);
        title.setText(label);
        title.setTextColor(CoverAppFolderStore.COL_WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        card.addView(title);

        final TextView[] btns = new TextView[options.length];
        int maxPerRow = (options.length <= 4) ? options.length : 3;
        for (int start = 0; start < options.length; start += maxPerRow) {
            LinearLayout chips = new LinearLayout(ctx);
            chips.setOrientation(LinearLayout.HORIZONTAL);
            int end = Math.min(options.length, start + maxPerRow);
            for (int i = start; i < end; i++) {
                final int idx = i;
                TextView tv = new TextView(ctx);
                tv.setText(options[i]);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                tv.setGravity(Gravity.CENTER);
                tv.setSingleLine(true);
                setBold(tv);
                styleChoiceChip(tv, d, i == selectedIdx);
                tv.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        CoverAppFolderStore.tick(v);
                        for (int j = 0; j < btns.length; j++) {
                            if (btns[j] != null) styleChoiceChip(btns[j], d, j == idx);
                        }
                        listener.onChange(idx);
                    }
                });
                btns[i] = tv;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(d, 44), 1f);
                if (i < end - 1) lp.rightMargin = dp(d, 8);
                chips.addView(tv, lp);
            }
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.topMargin = (start == 0) ? dp(d, 10) : dp(d, 8);
            card.addView(chips, cLp);
        }
        return card;
    }

    private static void styleChoiceChip(TextView tv, float d, boolean selected) {
        tv.setTextColor(selected ? CoverAppFolderStore.COL_BLACK : CoverAppFolderStore.COL_WHITE);
        if (selected) {
            tv.setBackground(CoverAppFolderStore.roundedBg(CoverAppFolderStore.COL_WHITE, dp(d, 17)));
        } else {
            tv.setBackground(CoverAppFolderStore.roundedStrokeBg(
                    CoverAppFolderStore.COL_BLACK, CoverAppFolderStore.COL_STROKE,
                    dp(d, 17), Math.max(1, dp(d, 1.0f))));
        }
    }

    private static View buildSliderRow(
            Context ctx, float d, String label, int current, final int min, int max, final String suffix,
            final OnIntChange listener) {
        LinearLayout card = makeControlCard(ctx, d);
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(ctx);
        title.setText(label);
        title.setTextColor(CoverAppFolderStore.COL_WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView valTv = new TextView(ctx);
        valTv.setText(current + suffix);
        valTv.setTextColor(CoverAppFolderStore.COL_WHITE);
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        setBold(valTv);
        valTv.setPadding(dp(d, 10), dp(d, 4), dp(d, 10), dp(d, 4));
        valTv.setBackground(CoverAppFolderStore.roundedStrokeBg(
                CoverAppFolderStore.COL_BLACK, CoverAppFolderStore.COL_STROKE,
                dp(d, 12), Math.max(1, dp(d, 0.9f))));
        top.addView(valTv);
        card.addView(top);

        SeekBar sb = new SeekBar(ctx);
        sb.setMax(max - min);
        sb.setProgress(CoverAppFolderStore.clamp(current - min, 0, max - min));
        sb.setProgressTintList(ColorStateList.valueOf(CoverAppFolderStore.COL_WHITE));
        sb.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF2A2A2A));
        sb.setThumbTintList(ColorStateList.valueOf(CoverAppFolderStore.COL_WHITE));
        sb.setMinimumHeight(dp(d, 44));
        sb.setPadding(dp(d, 12), dp(d, 10), dp(d, 12), dp(d, 10));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int val = min + progress;
                valTv.setText(val + suffix);
                if (fromUser) listener.onChange(val);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 46));
        sLp.topMargin = dp(d, 6);
        card.addView(sb, sLp);
        return card;
    }

    private static View buildToggleRow(
            Context ctx, final float d, String title, String subtitle, boolean initial,
            final OnBoolChange listener) {
        LinearLayout card = makeControlCard(ctx, d);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextColor(CoverAppFolderStore.COL_WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        textCol.addView(t);

        if (!TextUtils.isEmpty(subtitle)) {
            TextView sub = new TextView(ctx);
            sub.setText(subtitle);
            sub.setTextColor(CoverAppFolderStore.COL_TEXT_MUTED);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sLp.topMargin = dp(d, 3);
            textCol.addView(sub, sLp);
        }
        card.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final boolean[] state = new boolean[]{ initial };
        final TextView pill = new TextView(ctx);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        pill.setGravity(Gravity.CENTER);
        setBold(pill);
        styleTogglePill(pill, d, initial);

        View.OnClickListener click = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                CoverAppFolderStore.tick(v);
                state[0] = !state[0];
                styleTogglePill(pill, d, state[0]);
                listener.onChange(state[0]);
            }
        };
        card.setOnClickListener(click);
        pill.setOnClickListener(click);

        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(dp(d, 68), dp(d, 40));
        pLp.leftMargin = dp(d, 10);
        card.addView(pill, pLp);
        return card;
    }

    private static void styleTogglePill(TextView tv, float d, boolean on) {
        tv.setText(on ? "ON" : "OFF");
        tv.setTextColor(on ? CoverAppFolderStore.COL_BLACK : CoverAppFolderStore.COL_WHITE);
        if (on) {
            tv.setBackground(CoverAppFolderStore.roundedBg(CoverAppFolderStore.COL_WHITE, dp(d, 20)));
        } else {
            tv.setBackground(CoverAppFolderStore.roundedStrokeBg(
                    CoverAppFolderStore.COL_BLACK, CoverAppFolderStore.COL_STROKE,
                    dp(d, 20), Math.max(1, dp(d, 1.0f))));
        }
    }

    private static void styleCheckPill(TextView tv, float d, boolean checked) {
        tv.setText(checked ? "\u2713" : "");
        tv.setTextColor(CoverAppFolderStore.COL_BLACK);
        if (checked) {
            tv.setBackground(CoverAppFolderStore.roundedBg(CoverAppFolderStore.COL_WHITE, dp(d, 20)));
        } else {
            tv.setBackground(CoverAppFolderStore.roundedStrokeBg(
                    CoverAppFolderStore.COL_BLACK, CoverAppFolderStore.COL_STROKE,
                    dp(d, 20), Math.max(1, dp(d, 1.0f))));
        }
    }

    private static LinearLayout makeControlCard(Context ctx, float d) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(CoverAppFolderStore.roundedStrokeBg(
                CoverAppFolderStore.COL_CARD, CoverAppFolderStore.COL_STROKE_SUBTLE,
                dp(d, 18), Math.max(1, dp(d, 0.9f))));
        card.setPadding(dp(d, 15), dp(d, 13), dp(d, 15), dp(d, 13));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(d, 9);
        card.setLayoutParams(lp);
        return card;
    }

    private static TextView makeSectionTitle(Context ctx, float d, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(CoverAppFolderStore.COL_TEXT_MUTED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        tv.setLetterSpacing(0.08f);
        tv.setPadding(dp(d, 6), dp(d, 10), dp(d, 6), dp(d, 7));
        setBold(tv);
        return tv;
    }

    private static TextView makeTabBtn(Context ctx, String label) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tv.setGravity(Gravity.CENTER);
        setBold(tv);
        return tv;
    }

    private static void styleTabBtn(TextView tv, float d, boolean selected) {
        tv.setTextColor(selected ? CoverAppFolderStore.COL_BLACK : CoverAppFolderStore.COL_TEXT_SEC);
        tv.setBackground(selected ? CoverAppFolderStore.roundedBg(CoverAppFolderStore.COL_WHITE, dp(d, 16)) : null);
    }

    private static TextView makePill(Context ctx, float d, String text, int bg, int fg, boolean stroke) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(d, 14), 0, dp(d, 14), 0);
        setBold(tv);
        if (stroke) {
            tv.setBackground(CoverAppFolderStore.roundedStrokeBg(
                    bg, CoverAppFolderStore.COL_STROKE, dp(d, 20), Math.max(1, dp(d, 1.0f))));
        } else {
            tv.setBackground(CoverAppFolderStore.roundedBg(bg, dp(d, 20)));
        }
        return tv;
    }

    private static TextView makeMiniBtn(Context ctx, float d, String text, int fg, int bg, boolean stroke) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tv.setGravity(Gravity.CENTER);
        tv.setIncludeFontPadding(false);
        if (stroke) {
            tv.setBackground(CoverAppFolderStore.roundedStrokeBg(
                    bg, CoverAppFolderStore.COL_STROKE, dp(d, 18), Math.max(1, dp(d, 1.0f))));
        } else {
            tv.setBackground(CoverAppFolderStore.roundedBg(bg, dp(d, 18)));
        }
        return tv;
    }

    private static void hideIme(Context ctx, View v) {
        try {
            InputMethodManager imm = (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && v != null && v.getWindowToken() != null) {
                imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void setBold(TextView tv) {
        try {
            tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, 700, false));
        } catch (Throwable ignored) {
            tv.setTypeface(Typeface.DEFAULT_BOLD);
        }
    }

    private static int dp(float d, float v) {
        return CoverAppFolderStore.dp(d, v);
    }
}
