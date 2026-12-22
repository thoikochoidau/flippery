package com.yungbae.coversplit;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Samsung One UI 7/8 styled in-panel Customizer for the Cover Screen Control Center.
 *
 * Features:
 *  - Authentic One UI dark grouped cards (22dp radius, hairline dividers, Samsung Blue #387AFF,
 *    native-style pill switches, clean One UI typography & sliders).
 *  - Scroll-safe TouchClaimingScrollView + isOpen() hook guard so SubScreenQSEventHandler
 *    never steals vertical drags while scrolling Layout or Tiles lists.
 */
public final class CoverControlCenterCustomizer {
    private static final String OVERLAY_TAG = "coversplit_cc_customizer";
    private static volatile WeakReference<View> sOverlayRef = new WeakReference<>(null);
    private static int sLastTab = 0;
    private static final ExecutorService sThumbExec = Executors.newSingleThreadExecutor();
    private static final Handler sUiHandler = new Handler(Looper.getMainLooper());

    // Pure OLED Black & Monochrome Editorial Palette
    private static final int COL_SCRIM = 0xD4000000;
    private static final int COL_SHEET_BG = 0xFF000000;
    private static final int COL_SHEET_STROKE = 0x3DFFFFFF;
    private static final int COL_CARD_BG = 0xFF0A0A0A;
    private static final int COL_CARD_ELEVATED = 0xFF161616;
    private static final int COL_DIVIDER = 0x22FFFFFF;
    private static final int COL_ACCENT = 0xFFFFFFFF;
    private static final int COL_ACCENT_SOFT = 0x24FFFFFF;
    private static final int COL_TEXT_PRIMARY = 0xFFFFFFFF;
    private static final int COL_TEXT_SECONDARY = 0xA8FFFFFF;
    private static final int COL_TEXT_SECTION = 0x80FFFFFF;
    private static final int COL_TRACK_OFF = 0xFF282828;

    public static boolean isOpen() {
        View v = sOverlayRef.get();
        return v != null && v.isAttachedToWindow() && v.getVisibility() == View.VISIBLE;
    }

    public static void dismissIfOpen() {
        View v = sOverlayRef.get();
        if (v != null && v.getParent() instanceof ViewGroup) {
            ((ViewGroup) v.getParent()).removeView(v);
        }
        sOverlayRef = new WeakReference<>(null);
    }

    /**
     * Lightweight Basic Control Center customize sheet triggered by the Control Center header pen icon.
     * Provides quick access to Android Settings, the flippery APK Tweak Control Center, basic module
     * toggles (Brightness/Media), Quick Settings button order/visibility, and Pinned App shortcuts.
     */
    public static void showBasic(final ViewGroup root, final Context ctx) {
        if (root == null || ctx == null) return;
        dismissIfOpen();

        final float d = CoverControlCenter.getDensity(ctx);
        final CoverControlCenter.Config cfg = CoverControlCenter.loadConfig(ctx);

        final FrameLayout backdrop = new FrameLayout(ctx) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                disallowAncestors(this);
                return super.dispatchTouchEvent(ev);
            }
        };
        backdrop.setTag(OVERLAY_TAG);
        backdrop.setBackgroundColor(COL_SCRIM);
        backdrop.setClickable(true);
        backdrop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissIfOpen();
            }
        });

        final LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(roundedStrokeBg(COL_SHEET_BG, COL_SHEET_STROKE, dp(d, 26), Math.max(1, dp(d, 1))));
        sheet.setPadding(dp(d, 16), dp(d, 10), dp(d, 16), dp(d, 14));
        sheet.setClickable(true);
        sheet.setElevation(dp(d, 12));

        View handle = new View(ctx);
        handle.setBackground(roundedBg(0x38FFFFFF, dp(d, 2)));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(dp(d, 36), dp(d, 4));
        hLp.gravity = Gravity.CENTER_HORIZONTAL;
        hLp.bottomMargin = dp(d, 10);
        sheet.addView(handle, hLp);

        LinearLayout titleBar = new LinearLayout(ctx);
        titleBar.setOrientation(LinearLayout.HORIZONTAL);
        titleBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleTv = new TextView(ctx);
        titleTv.setText("Control Center");
        titleTv.setTextColor(COL_TEXT_PRIMARY);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20.5f);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        titleBar.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView doneBtn = makeActionPill(ctx, d, "Done", COL_ACCENT, Color.BLACK);
        doneBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                dismissIfOpen();
            }
        });
        titleBar.addView(doneBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 42)));
        sheet.addView(titleBar);

        // Quick-access row: Android Settings app + flippery APK Tweak Control Center
        LinearLayout quickRow = new LinearLayout(ctx);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qrLp.topMargin = dp(d, 12);
        qrLp.bottomMargin = dp(d, 8);

        TextView sysSettingsBtn = makeSecondaryButton(ctx, d, "\u2699 Settings");
        sysSettingsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                dismissIfOpen();
                CoverControlCenter.collapseSubscreenPanel();
                CoverControlCenter.launchIntentOnCoverDisplay(ctx,
                        new android.content.Intent(android.provider.Settings.ACTION_SETTINGS));
            }
        });
        LinearLayout.LayoutParams ssLp = new LinearLayout.LayoutParams(0, dp(d, 46), 1f);
        ssLp.rightMargin = dp(d, 8);
        quickRow.addView(sysSettingsBtn, ssLp);

        TextView tweakCenterBtn = makeSecondaryButton(ctx, d, "flippery Tweaks");
        tweakCenterBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                dismissIfOpen();
                CoverControlCenter.collapseSubscreenPanel();
                android.content.Intent i = new android.content.Intent();
                i.setClassName("com.yungbae.coversplit", "com.yungbae.coversplit.KaboomActivity");
                CoverControlCenter.launchIntentOnCoverDisplay(ctx, i);
            }
        });
        quickRow.addView(tweakCenterBtn, new LinearLayout.LayoutParams(0, dp(d, 46), 1f));
        sheet.addView(quickRow, qrLp);

        TouchClaimingScrollView scroll = new TouchClaimingScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setScrollbarFadingEnabled(true);
        scroll.setFillViewport(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_ALWAYS);

        LinearLayout page = new LinearLayout(ctx);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(0, 0, 0, dp(d, 10));

        // 1. Basic panel modules (Brightness & Media)
        page.addView(makeSectionHeader(ctx, d, "Basic modules"));
        LinearLayout modCard = makeGroupedCard(ctx, d);
        modCard.addView(buildSwitchRow(ctx, d, "Brightness slider", "Show brightness bar",
                cfg.showBrightness, new OnBoolChange() {
                    @Override
                    public void onChanged(boolean checked) {
                        cfg.showBrightness = checked;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        modCard.addView(makeDivider(ctx, d));
        modCard.addView(buildSwitchRow(ctx, d, "Media player", "Show album cover & playback controls",
                cfg.showMedia, new OnBoolChange() {
                    @Override
                    public void onChanged(boolean checked) {
                        cfg.showMedia = checked;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        modCard.addView(makeDivider(ctx, d));
        modCard.addView(buildSwitchRow(ctx, d, "Keep apps out of the notch",
                "Reopen an app to apply",
                CoverCutoutRect.isEnabled(ctx), new OnBoolChange() {
                    @Override
                    public void onChanged(boolean checked) {
                        CoverCutoutRect.setEnabled(ctx, checked);
                        CoverControlCenter.refreshCutoutShiftHeaderButton(ctx);
                    }
                }));
        page.addView(modCard);

        // 2. Quick Settings Buttons (Add/Remove/Reorder)
        page.addView(makeSectionHeader(ctx, d, "Quick settings buttons"));
        LinearLayout topBtns = new LinearLayout(ctx);
        topBtns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbLp.bottomMargin = dp(d, 8);

        final LinearLayout listCard = makeGroupedCard(ctx, d);
        TextView syncBtn = makeSecondaryButton(ctx, d, "Sync main screen");
        syncBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                CoverControlCenter.syncSubscreenTilesFromMain(ctx, true);
                populateTileList(ctx, d, listCard);
            }
        });
        LinearLayout.LayoutParams syncLp = new LinearLayout.LayoutParams(0, dp(d, 46), 1f);
        syncLp.rightMargin = dp(d, 8);
        topBtns.addView(syncBtn, syncLp);

        TextView nativeBtn = makeSecondaryButton(ctx, d, "Drag reorder");
        nativeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                dismissIfOpen();
                CoverControlCenter.launchNativeTileReorder(ctx);
            }
        });
        topBtns.addView(nativeBtn, new LinearLayout.LayoutParams(0, dp(d, 46), 1f));
        page.addView(topBtns, tbLp);

        LinearLayout filterCard = makeGroupedCard(ctx, d);
        filterCard.addView(buildLabeledChoiceRow(ctx, d, "Filter tiles",
                new String[] { "All", "Active", "Hidden" }, sTileFilterMode,
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        sTileFilterMode = val;
                        populateTileList(ctx, d, listCard);
                    }
                }));
        LinearLayout.LayoutParams fcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fcLp.bottomMargin = dp(d, 8);
        page.addView(filterCard, fcLp);

        populateTileList(ctx, d, listCard);
        page.addView(listCard);

        // 3. Pinned App Shortcuts (Quick Add/Clear/Reorder)
        page.addView(makeSectionHeader(ctx, d, "Pinned app shortcuts"));
        final LinearLayout appListCard = makeGroupedCard(ctx, d);
        LinearLayout appTopRow = new LinearLayout(ctx);
        appTopRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams atLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        atLp.bottomMargin = dp(d, 8);

        TextView addAppsBtn = makeActionPill(ctx, d, "+ Add apps", COL_ACCENT, Color.BLACK);
        addAppsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                showAppPickerOverlay(root, ctx, d, new Runnable() {
                    @Override
                    public void run() {
                        populateAppShortcutsCard(ctx, d, appListCard);
                    }
                });
            }
        });
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(0, dp(d, 46), 1.3f);
        addLp.rightMargin = dp(d, 8);
        appTopRow.addView(addAppsBtn, addLp);

        TextView clearAppsBtn = makeSecondaryButton(ctx, d, "Clear apps");
        clearAppsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                CoverControlCenter.saveAppButtonKeys(ctx, new ArrayList<String>());
                populateAppShortcutsCard(ctx, d, appListCard);
            }
        });
        appTopRow.addView(clearAppsBtn, new LinearLayout.LayoutParams(0, dp(d, 46), 1f));
        page.addView(appTopRow, atLp);

        populateAppShortcutsCard(ctx, d, appListCard);
        page.addView(appListCard);

        scroll.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        int rootH = root.getHeight();
        int targetH = rootH > 0 ? Math.min(dp(d, 445), Math.max(dp(d, 340), rootH - dp(d, 54))) : dp(d, 425);
        FrameLayout.LayoutParams sheetLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, targetH);
        sheetLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        sheetLp.setMargins(dp(d, 10), dp(d, 22), dp(d, 10), dp(d, 34));
        backdrop.addView(sheet, sheetLp);
        CoverGeometry.keepClear(sheet, dp(d, 10), dp(d, 22), dp(d, 10), dp(d, 34));

        root.addView(backdrop, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        sOverlayRef = new WeakReference<View>(backdrop);
    }

    public static void show(final ViewGroup root, final Context ctx) {
        if (root == null || ctx == null) return;
        dismissIfOpen();

        final float d = CoverControlCenter.getDensity(ctx);
        final CoverControlCenter.Config cfg = CoverControlCenter.loadConfig(ctx);
        final CoverHomeClockFix.HomeAodConfig haCfg = CoverHomeClockFix.loadConfig(ctx);

        // Full-screen dim backdrop (tap outside sheet to close)
        final FrameLayout backdrop = new FrameLayout(ctx) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                disallowAncestors(this);
                return super.dispatchTouchEvent(ev);
            }
        };
        backdrop.setTag(OVERLAY_TAG);
        backdrop.setBackgroundColor(COL_SCRIM);
        backdrop.setClickable(true);
        backdrop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissIfOpen();
            }
        });

        // Main One UI bottom sheet card
        final LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(roundedStrokeBg(COL_SHEET_BG, COL_SHEET_STROKE, dp(d, 26), Math.max(1, dp(d, 1))));
        sheet.setPadding(dp(d, 16), dp(d, 10), dp(d, 16), dp(d, 14));
        sheet.setClickable(true);
        sheet.setElevation(dp(d, 12));

        // Subtle One UI sheet handle pill
        View handle = new View(ctx);
        handle.setBackground(roundedBg(0x38FFFFFF, dp(d, 2)));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(dp(d, 36), dp(d, 4));
        hLp.gravity = Gravity.CENTER_HORIZONTAL;
        hLp.bottomMargin = dp(d, 10);
        sheet.addView(handle, hLp);

        // Header bar: Title + Reset + Done (One UI style)
        LinearLayout titleBar = new LinearLayout(ctx);
        titleBar.setOrientation(LinearLayout.HORIZONTAL);
        titleBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleTv = new TextView(ctx);
        titleTv.setText("Cover edit");
        titleTv.setTextColor(COL_TEXT_PRIMARY);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        titleBar.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView resetBtn = makeActionPill(ctx, d, "Reset", COL_CARD_ELEVATED, COL_TEXT_PRIMARY);
        LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 44));
        resetLp.rightMargin = dp(d, 8);
        titleBar.addView(resetBtn, resetLp);

        TextView doneBtn = makeActionPill(ctx, d, "Done", COL_ACCENT, Color.BLACK);
        doneBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                dismissIfOpen();
            }
        });
        titleBar.addView(doneBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 44)));
        sheet.addView(titleBar);

        // One UI segmented pill tab bar (Panel | Buttons | Home | AOD)
        LinearLayout tabTrack = new LinearLayout(ctx);
        tabTrack.setOrientation(LinearLayout.HORIZONTAL);
        tabTrack.setBackground(roundedBg(COL_CARD_BG, dp(d, 22)));
        tabTrack.setPadding(dp(d, 4), dp(d, 4), dp(d, 4), dp(d, 4));
        LinearLayout.LayoutParams tabTrackLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tabTrackLp.topMargin = dp(d, 12);
        tabTrackLp.bottomMargin = dp(d, 12);

        final TextView panelTab = makeTabButton(ctx, d, "Panel", sLastTab == 0);
        final TextView tilesTab = makeTabButton(ctx, d, "Buttons", sLastTab == 1);
        final TextView homeTab = makeTabButton(ctx, d, "Home", sLastTab == 2);
        final TextView aodTab = makeTabButton(ctx, d, "AOD", sLastTab == 3);
        tabTrack.addView(panelTab, new LinearLayout.LayoutParams(0, dp(d, 46), 1f));
        tabTrack.addView(tilesTab, new LinearLayout.LayoutParams(0, dp(d, 46), 1f));
        tabTrack.addView(homeTab, new LinearLayout.LayoutParams(0, dp(d, 46), 1f));
        tabTrack.addView(aodTab, new LinearLayout.LayoutParams(0, dp(d, 46), 1f));
        sheet.addView(tabTrack, tabTrackLp);

        // Scroll-safe One UI ScrollView
        final TouchClaimingScrollView scroll = new TouchClaimingScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setScrollbarFadingEnabled(true);
        scroll.setFillViewport(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_ALWAYS);

        final FrameLayout contentHost = new FrameLayout(ctx);
        final LinearLayout layoutPage = buildLayoutPage(root, ctx, d, cfg);
        final LinearLayout tilesPage = buildTilesPage(root, ctx, d, cfg);
        final LinearLayout homePage = buildHomePage(ctx, d, haCfg);
        final LinearLayout aodPage = buildAodPage(ctx, d, haCfg);

        final TextView[] allTabs = new TextView[] { panelTab, tilesTab, homeTab, aodTab };
        final View[] allPages = new View[] { layoutPage, tilesPage, homePage, aodPage };
        for (int i = 0; i < allPages.length; i++) {
            allPages[i].setVisibility(i == sLastTab ? View.VISIBLE : View.GONE);
            contentHost.addView(allPages[i], new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        scroll.addView(contentHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        for (int i = 0; i < allTabs.length; i++) {
            final int idx = i;
            allTabs[i].setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    tick(v);
                    sLastTab = idx;
                    for (int j = 0; j < allTabs.length; j++) {
                        styleTab(allTabs[j], d, j == idx);
                        allPages[j].setVisibility(j == idx ? View.VISIBLE : View.GONE);
                    }
                    scroll.scrollTo(0, 0);
                }
            });
        }

        resetBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                if (sLastTab == 0) {
                    CoverControlCenter.resetConfig(ctx);
                    CoverControlCenter.applyAllLayoutAdjustments(true);
                } else if (sLastTab == 1) {
                    CoverControlCenter.syncSubscreenTilesFromMain(ctx, true);
                    CoverControlCenter.applyAllLayoutAdjustments(true);
                } else if (sLastTab == 2) {
                    CoverHomeClockFix.resetHomeConfig(ctx);
                } else if (sLastTab == 3) {
                    CoverHomeClockFix.resetAodConfig(ctx);
                }
                show(root, ctx);
            }
        });

        // Sheet size adapts generously to Display 1 while clearing top edge & bottom camera cutout
        int rootH = root.getHeight();
        int targetH = rootH > 0 ? Math.min(dp(d, 445), Math.max(dp(d, 340), rootH - dp(d, 54))) : dp(d, 425);
        FrameLayout.LayoutParams sheetLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, targetH);
        sheetLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        sheetLp.setMargins(dp(d, 10), dp(d, 22), dp(d, 10), dp(d, 34));
        backdrop.addView(sheet, sheetLp);
        CoverGeometry.keepClear(sheet, dp(d, 10), dp(d, 22), dp(d, 10), dp(d, 34));

        root.addView(backdrop, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        sOverlayRef = new WeakReference<View>(backdrop);
    }

    private static LinearLayout buildLayoutPage(
            final ViewGroup root, final Context ctx, final float d, final CoverControlCenter.Config cfg) {
        LinearLayout page = new LinearLayout(ctx);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(0, 0, 0, dp(d, 14));

        // Section 0: Custom Control Center Background
        page.addView(makeSectionHeader(ctx, d, "Panel background"));
        LinearLayout bgCard = makeGroupedCard(ctx, d);
        bgCard.addView(buildLabeledChoiceRow(ctx, d, "Background style",
                CoverControlCenter.BG_STYLE_NAMES, cfg.bgStyle,
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.bgStyle = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyPanelBackground(ctx);
                    }
                }));
        bgCard.addView(makeDivider(ctx, d));
        bgCard.addView(buildBgColorSwatchRow(ctx, d, "Tint color",
                CoverControlCenter.BG_TINT_COLORS, cfg.bgColorIdx,
                new OnIntChange() {
                    @Override
                    public void onChanged(int idx) {
                        cfg.bgColorIdx = idx;
                        if (cfg.bgStyle == 0) cfg.bgStyle = 3;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyPanelBackground(ctx);
                    }
                }));
        bgCard.addView(makeDivider(ctx, d));
        bgCard.addView(buildSliderRow(ctx, d, "Opacity / Photo brightness", 15, 100, cfg.bgAlphaPct, "%",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.bgAlphaPct = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyPanelBackground(ctx);
                    }
                }));
        bgCard.addView(makeDivider(ctx, d));
        bgCard.addView(buildSliderRow(ctx, d, "Blur strength", 0, 220, cfg.bgBlurRadius, "",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.bgBlurRadius = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyPanelBackground(ctx);
                    }
                }));
        bgCard.addView(makeDivider(ctx, d));

        // Photo Picker row
        LinearLayout photoRow = new LinearLayout(ctx);
        photoRow.setOrientation(LinearLayout.VERTICAL);
        photoRow.setPadding(dp(d, 16), dp(d, 14), dp(d, 16), dp(d, 14));

        final TextView photoStatusTv = new TextView(ctx);
        String curName = !TextUtils.isEmpty(cfg.bgPhotoPath) ? new File(cfg.bgPhotoPath).getName() : "No photo selected";
        photoStatusTv.setText("Photo: " + curName);
        photoStatusTv.setTextColor(COL_TEXT_SECONDARY);
        photoStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        photoStatusTv.setSingleLine(true);
        photoStatusTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams psLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        psLp.bottomMargin = dp(d, 10);
        photoRow.addView(photoStatusTv, psLp);

        TextView pickPhotoBtn = makeActionPill(ctx, d, "Choose background photo", COL_ACCENT, Color.BLACK);
        pickPhotoBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                showPhotoPickerOverlay(root, ctx, d, cfg, new Runnable() {
                    @Override
                    public void run() {
                        String nm = !TextUtils.isEmpty(cfg.bgPhotoPath)
                                ? new File(cfg.bgPhotoPath).getName() : "No photo selected";
                        photoStatusTv.setText("Photo: " + nm);
                    }
                });
            }
        });
        photoRow.addView(pickPhotoBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 48)));
        bgCard.addView(photoRow);
        page.addView(bgCard);

        // Section 1: Position & Size
        page.addView(makeSectionHeader(ctx, d, "Position & sizing"));
        LinearLayout sizeCard = makeGroupedCard(ctx, d);
        sizeCard.addView(buildSliderRow(ctx, d, "Top spacing", 48, 110, cfg.topOffsetDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.topOffsetDp = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        sizeCard.addView(makeDivider(ctx, d));
        sizeCard.addView(buildSliderRow(ctx, d, "Button size", 48, 72, cfg.tileSizeDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.tileSizeDp = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        sizeCard.addView(makeDivider(ctx, d));
        sizeCard.addView(buildSliderRow(ctx, d, "Brightness gap", 4, 40, cfg.brightGapDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.brightGapDp = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        page.addView(sizeCard);

        // Section 2: Grid layout
        page.addView(makeSectionHeader(ctx, d, "Button grid"));
        LinearLayout gridCard = makeGroupedCard(ctx, d);
        gridCard.addView(buildChoiceRow(ctx, d, "Columns", new int[] { 3, 4, 5 }, cfg.columns,
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.columns = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(true);
                    }
                }));
        gridCard.addView(makeDivider(ctx, d));
        gridCard.addView(buildChoiceRow(ctx, d, "Rows per page", new int[] { 2, 3 }, cfg.rows,
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.rows = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(true);
                    }
                }));
        page.addView(gridCard);

        // Section 3: Media player
        page.addView(makeSectionHeader(ctx, d, "Media player"));
        LinearLayout mediaCard = makeGroupedCard(ctx, d);
        mediaCard.addView(buildSwitchRow(ctx, d, "Show media player", "Display media playback card in panel",
                cfg.showMedia, new OnBoolChange() {
                    @Override
                    public void onChanged(boolean checked) {
                        cfg.showMedia = checked;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        mediaCard.addView(makeDivider(ctx, d));
        mediaCard.addView(buildLabeledChoiceRow(ctx, d, "Position",
                CoverControlCenter.MEDIA_POS_NAMES, cfg.mediaPos,
                new OnIntChange() {
                    @Override
                    public void onChanged(int idx) {
                        cfg.mediaPos = idx;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        mediaCard.addView(makeDivider(ctx, d));
        mediaCard.addView(buildSliderRow(ctx, d, "Vertical offset", -40, 40, cfg.mediaOffsetYDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.mediaOffsetYDp = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        mediaCard.addView(makeDivider(ctx, d));
        mediaCard.addView(buildSliderRow(ctx, d, "Card height", 54, 110, cfg.mediaHeightDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.mediaHeightDp = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        page.addView(mediaCard);

        // Section 4: Modules & Display
        page.addView(makeSectionHeader(ctx, d, "Controls & display"));
        LinearLayout modCard = makeGroupedCard(ctx, d);
        modCard.addView(buildSwitchRow(ctx, d, "Brightness control", "Show brightness slider in quick panel",
                cfg.showBrightness, new OnBoolChange() {
                    @Override
                    public void onChanged(boolean checked) {
                        cfg.showBrightness = checked;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        modCard.addView(makeDivider(ctx, d));
        modCard.addView(buildSwitchRow(ctx, d, "Cover as main display", "Route inner screen apps to cover (D1 = D0)",
                CoverPrimaryDisplay.isEnabled(ctx), new OnBoolChange() {
                    @Override
                    public void onChanged(boolean checked) {
                        CoverPrimaryDisplay.setEnabled(ctx, checked);
                    }
                }));
        page.addView(modCard);

        // Section 4: Swipe Left Notif / Swipe Right Control Gesture
        page.addView(makeSectionHeader(ctx, d, "Swipe split gesture"));
        LinearLayout gestureCard = makeGroupedCard(ctx, d);
        gestureCard.addView(buildSwitchRow(ctx, d, "Left notif / Right control",
                "Pull top-left for notifications, top-right for controls, swipe between panels",
                cfg.swipeSplit, new OnBoolChange() {
                    @Override
                    public void onChanged(boolean checked) {
                        cfg.swipeSplit = checked;
                        CoverControlCenter.saveConfig(ctx, cfg);
                    }
                }));
        gestureCard.addView(makeDivider(ctx, d));
        gestureCard.addView(buildSliderRow(ctx, d, "Left / Right split", 25, 75, cfg.swipeSplitPct, "%",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.swipeSplitPct = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                    }
                }));
        page.addView(gestureCard);

        return page;
    }

    private static int sTileFilterMode = 0; // 0=All, 1=Active, 2=Available

    private static LinearLayout buildTilesPage(
            final ViewGroup root, final Context ctx, final float d, final CoverControlCenter.Config cfg) {
        final LinearLayout page = new LinearLayout(ctx);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(0, 0, 0, dp(d, 8));

        // ── SECTION 1: APP SHORTCUT BUTTONS IN CONTROL CENTER ──
        page.addView(makeSectionHeader(ctx, d, "App shortcut buttons"));

        final LinearLayout appListCard = makeGroupedCard(ctx, d);

        LinearLayout appTopRow = new LinearLayout(ctx);
        appTopRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams atLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        atLp.bottomMargin = dp(d, 8);

        TextView addAppsBtn = makeActionPill(ctx, d, "+ Add apps", COL_ACCENT, Color.BLACK);
        addAppsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                showAppPickerOverlay(root, ctx, d, new Runnable() {
                    @Override
                    public void run() {
                        populateAppShortcutsCard(ctx, d, appListCard);
                    }
                });
            }
        });
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(0, dp(d, 48), 1.3f);
        addLp.rightMargin = dp(d, 8);
        appTopRow.addView(addAppsBtn, addLp);

        TextView clearAppsBtn = makeSecondaryButton(ctx, d, "Clear apps");
        clearAppsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                CoverControlCenter.saveAppButtonKeys(ctx, new ArrayList<String>());
                populateAppShortcutsCard(ctx, d, appListCard);
            }
        });
        appTopRow.addView(clearAppsBtn, new LinearLayout.LayoutParams(0, dp(d, 48), 1f));
        page.addView(appTopRow, atLp);

        populateAppShortcutsCard(ctx, d, appListCard);
        page.addView(appListCard);

        // App shortcuts layout & style card
        page.addView(makeSectionHeader(ctx, d, "App buttons style"));
        LinearLayout appStyleCard = makeGroupedCard(ctx, d);
        appStyleCard.addView(buildLabeledChoiceRow(ctx, d, "Position",
                new String[] { "Above", "Below", "Hidden" }, cfg.appPos,
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.appPos = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        appStyleCard.addView(makeDivider(ctx, d));
        appStyleCard.addView(buildChoiceRow(ctx, d, "App columns", new int[] { 3, 4, 5, 6 }, cfg.appCols,
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.appCols = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        appStyleCard.addView(makeDivider(ctx, d));
        appStyleCard.addView(buildSliderRow(ctx, d, "App icon size", 36, 60, cfg.appSizeDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.appSizeDp = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        appStyleCard.addView(makeDivider(ctx, d));
        appStyleCard.addView(buildLabeledChoiceRow(ctx, d, "Frame style",
                new String[] { "Circle", "Squircle", "Glass", "Plain" }, cfg.appStyle,
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.appStyle = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        appStyleCard.addView(makeDivider(ctx, d));
        appStyleCard.addView(buildSwitchRow(ctx, d, "Show app labels", "Display app names under buttons",
                cfg.appLabels, new OnBoolChange() {
                    @Override
                    public void onChanged(boolean checked) {
                        cfg.appLabels = checked;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        appStyleCard.addView(makeDivider(ctx, d));
        appStyleCard.addView(buildSwitchRow(ctx, d, "Monochrome app icons", "Tint app icons white to match OLED theme",
                cfg.appMono, new OnBoolChange() {
                    @Override
                    public void onChanged(boolean checked) {
                        cfg.appMono = checked;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        page.addView(appStyleCard);

        // ── SECTION 2: BUTTON APPEARANCE & SPACING ──
        page.addView(makeSectionHeader(ctx, d, "Button appearance & spacing"));
        LinearLayout styleCard = makeGroupedCard(ctx, d);
        styleCard.addView(buildLabeledChoiceRow(ctx, d, "Button shape",
                new String[] { "Circle", "Squircle", "Rounded", "Square" }, cfg.tileShape,
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.tileShape = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.restyleAllCoverTiles();
                    }
                }));
        styleCard.addView(makeDivider(ctx, d));
        styleCard.addView(buildLabeledChoiceRow(ctx, d, "Active accent",
                CoverControlCenter.ACTIVE_COLOR_NAMES, cfg.activeColor,
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.activeColor = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.restyleAllCoverTiles();
                    }
                }));
        styleCard.addView(makeDivider(ctx, d));
        styleCard.addView(buildLabeledChoiceRow(ctx, d, "Inactive fill",
                new String[] { "OLED", "Dark", "Glass", "Clear" }, cfg.inactiveStyle,
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.inactiveStyle = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.restyleAllCoverTiles();
                    }
                }));
        styleCard.addView(makeDivider(ctx, d));
        styleCard.addView(buildLabeledChoiceRow(ctx, d, "Border rim",
                new String[] { "Off", "Thin", "Med", "Bold" }, cfg.rimWidth,
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.rimWidth = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.restyleAllCoverTiles();
                    }
                }));
        styleCard.addView(makeDivider(ctx, d));
        styleCard.addView(buildSliderRow(ctx, d, "Icon scale", 30, 62, cfg.iconScalePct, "%",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.iconScalePct = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        styleCard.addView(makeDivider(ctx, d));
        styleCard.addView(buildSliderRow(ctx, d, "Row spacing", 6, 28, cfg.vGapDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.vGapDp = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        styleCard.addView(makeDivider(ctx, d));
        styleCard.addView(buildSliderRow(ctx, d, "Column gap (0=Auto)", 0, 28, cfg.hGapDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.hGapDp = val;
                        CoverControlCenter.saveConfig(ctx, cfg);
                        CoverControlCenter.applyAllLayoutAdjustments(false);
                    }
                }));
        page.addView(styleCard);

        // ── SECTION 3: QUICK SETTINGS BUTTONS ──
        page.addView(makeSectionHeader(ctx, d, "Quick settings buttons"));

        // Quick action pills
        LinearLayout topBtns = new LinearLayout(ctx);
        topBtns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbLp.bottomMargin = dp(d, 8);

        final LinearLayout listCard = makeGroupedCard(ctx, d);

        TextView syncBtn = makeSecondaryButton(ctx, d, "Sync main screen");
        syncBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                CoverControlCenter.syncSubscreenTilesFromMain(ctx, true);
                populateTileList(ctx, d, listCard);
            }
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, dp(d, 48), 1f);
        sLp.rightMargin = dp(d, 8);
        topBtns.addView(syncBtn, sLp);

        TextView nativeBtn = makeSecondaryButton(ctx, d, "Drag reorder");
        nativeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                dismissIfOpen();
                CoverControlCenter.launchNativeTileReorder(ctx);
            }
        });
        topBtns.addView(nativeBtn, new LinearLayout.LayoutParams(0, dp(d, 48), 1f));
        page.addView(topBtns, tbLp);

        // Filter chips (All / Active / Hidden)
        LinearLayout filterCard = makeGroupedCard(ctx, d);
        filterCard.addView(buildLabeledChoiceRow(ctx, d, "Filter tiles",
                new String[] { "All", "Active", "Hidden" }, sTileFilterMode,
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        sTileFilterMode = val;
                        populateTileList(ctx, d, listCard);
                    }
                }));
        LinearLayout.LayoutParams fcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fcLp.bottomMargin = dp(d, 8);
        page.addView(filterCard, fcLp);

        populateTileList(ctx, d, listCard);
        page.addView(listCard);
        return page;
    }

    private static void populateAppShortcutsCard(final Context ctx, final float d, final LinearLayout card) {
        card.removeAllViews();
        final List<String> keys = CoverControlCenter.getAppButtonKeys(ctx);
        if (keys.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText("No app buttons added yet. Tap \"+ Add apps\" to pin apps directly to Control Center.");
            empty.setTextColor(COL_TEXT_SECONDARY);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            empty.setPadding(dp(d, 16), dp(d, 16), dp(d, 16), dp(d, 16));
            card.addView(empty);
            return;
        }
        for (int i = 0; i < keys.size(); i++) {
            final int idx = i;
            final String key = keys.get(i);
            CoverControlCenter.AppShortcutItem item = CoverControlCenter.resolveAppShortcut(ctx, key);
            if (i > 0) card.addView(makeDivider(ctx, d));

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(d, 14), dp(d, 12), dp(d, 12), dp(d, 12));

            ImageView iv = new ImageView(ctx);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            if (item != null && item.icon != null) {
                iv.setImageDrawable(item.icon);
            }
            LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(d, 38), dp(d, 38));
            ivLp.rightMargin = dp(d, 12);
            row.addView(iv, ivLp);

            TextView name = new TextView(ctx);
            name.setText(item != null ? item.label : key);
            name.setTextColor(COL_TEXT_PRIMARY);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
            name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView upBtn = makeCircleArrow(ctx, d, "↑", idx > 0);
            upBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (idx <= 0) return;
                    tick(v);
                    List<String> updated = new ArrayList<>(keys);
                    Collections.swap(updated, idx, idx - 1);
                    CoverControlCenter.saveAppButtonKeys(ctx, updated);
                    populateAppShortcutsCard(ctx, d, card);
                }
            });
            LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(dp(d, 42), dp(d, 42));
            uLp.rightMargin = dp(d, 6);
            row.addView(upBtn, uLp);

            TextView dnBtn = makeCircleArrow(ctx, d, "↓", idx < keys.size() - 1);
            dnBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (idx >= keys.size() - 1) return;
                    tick(v);
                    List<String> updated = new ArrayList<>(keys);
                    Collections.swap(updated, idx, idx + 1);
                    CoverControlCenter.saveAppButtonKeys(ctx, updated);
                    populateAppShortcutsCard(ctx, d, card);
                }
            });
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(d, 42), dp(d, 42));
            dLp.rightMargin = dp(d, 6);
            row.addView(dnBtn, dLp);

            TextView rmBtn = makeCircleArrow(ctx, d, "×", true);
            rmBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    tick(v);
                    List<String> updated = new ArrayList<>(keys);
                    updated.remove(idx);
                    CoverControlCenter.saveAppButtonKeys(ctx, updated);
                    populateAppShortcutsCard(ctx, d, card);
                }
            });
            row.addView(rmBtn, new LinearLayout.LayoutParams(dp(d, 42), dp(d, 42)));

            card.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private static void showAppPickerOverlay(
            final ViewGroup root, final Context ctx, final float d, final Runnable onDone) {
        if (root == null || ctx == null) return;
        final String PICKER_TAG = "coversplit_cc_app_picker";
        View old = root.findViewWithTag(PICKER_TAG);
        if (old != null && old.getParent() instanceof ViewGroup) {
            ((ViewGroup) old.getParent()).removeView(old);
        }

        final FrameLayout scrim = new FrameLayout(ctx) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                disallowAncestors(this);
                return super.dispatchTouchEvent(ev);
            }
        };
        scrim.setTag(PICKER_TAG);
        scrim.setBackgroundColor(0xE0000000);
        scrim.setClickable(true);

        final LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(roundedStrokeBg(COL_SHEET_BG, COL_SHEET_STROKE, dp(d, 24), Math.max(1, dp(d, 1))));
        sheet.setPadding(dp(d, 14), dp(d, 12), dp(d, 14), dp(d, 12));
        sheet.setClickable(true);

        LinearLayout hdr = new LinearLayout(ctx);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(ctx);
        title.setText("Add apps");
        title.setTextColor(COL_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        hdr.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView done = makeActionPill(ctx, d, "Done", COL_ACCENT, Color.BLACK);
        done.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                if (scrim.getParent() instanceof ViewGroup) {
                    ((ViewGroup) scrim.getParent()).removeView(scrim);
                }
                if (onDone != null) onDone.run();
            }
        });
        hdr.addView(done, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 44)));
        sheet.addView(hdr);

        // Quick A-Z bucket filter chips
        final String[] buckets = new String[] { "All", "A-F", "G-M", "N-S", "T-Z" };
        final int[] activeBucket = new int[] { 0 };
        final LinearLayout listHost = makeGroupedCard(ctx, d);
        final List<CoverControlCenter.AppShortcutItem> allApps = CoverControlCenter.loadAllLaunchableApps(ctx);
        final List<String> selected = new ArrayList<>(CoverControlCenter.getAppButtonKeys(ctx));

        final Runnable renderApps = new Runnable() {
            @Override
            public void run() {
                listHost.removeAllViews();
                int added = 0;
                for (int i = 0; i < allApps.size(); i++) {
                    final CoverControlCenter.AppShortcutItem app = allApps.get(i);
                    char ch = !TextUtils.isEmpty(app.label) ? Character.toUpperCase(app.label.charAt(0)) : ' ';
                    int b = activeBucket[0];
                    if (b == 1 && (ch < 'A' || ch > 'F')) continue;
                    if (b == 2 && (ch < 'G' || ch > 'M')) continue;
                    if (b == 3 && (ch < 'N' || ch > 'S')) continue;
                    if (b == 4 && (ch < 'T' || ch > 'Z')) continue;

                    if (added > 0) listHost.addView(makeDivider(ctx, d));
                    added++;

                    final boolean isSel = selected.contains(app.key);
                    LinearLayout row = new LinearLayout(ctx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(d, 14), dp(d, 12), dp(d, 14), dp(d, 12));

                    ImageView iv = new ImageView(ctx);
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    if (app.icon != null) iv.setImageDrawable(app.icon);
                    LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(d, 38), dp(d, 38));
                    ivLp.rightMargin = dp(d, 12);
                    row.addView(iv, ivLp);

                    TextView nm = new TextView(ctx);
                    nm.setText(app.label);
                    nm.setTextColor(isSel ? COL_TEXT_PRIMARY : COL_TEXT_SECONDARY);
                    nm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
                    nm.setSingleLine(true);
                    nm.setEllipsize(TextUtils.TruncateAt.END);
                    row.addView(nm, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    final OneUiSwitch sw = new OneUiSwitch(ctx, d, isSel);
                    View.OnClickListener click = new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            tick(v);
                            if (selected.contains(app.key)) {
                                selected.remove(app.key);
                                sw.setChecked(false);
                                nm.setTextColor(COL_TEXT_SECONDARY);
                            } else {
                                selected.add(app.key);
                                sw.setChecked(true);
                                nm.setTextColor(COL_TEXT_PRIMARY);
                            }
                            CoverControlCenter.saveAppButtonKeys(ctx, selected);
                        }
                    };
                    sw.setOnClickListener(click);
                    row.setOnClickListener(click);
                    row.addView(sw, new LinearLayout.LayoutParams(dp(d, 56), dp(d, 32)));
                    listHost.addView(row, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
            }
        };

        LinearLayout chipBar = new LinearLayout(ctx);
        chipBar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbLp.topMargin = dp(d, 12);
        cbLp.bottomMargin = dp(d, 10);
        final TextView[] chipViews = new TextView[buckets.length];
        for (int i = 0; i < buckets.length; i++) {
            final int bi = i;
            TextView chip = makeChoiceChip(ctx, d, buckets[i], i == 0);
            chipViews[i] = chip;
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    tick(v);
                    activeBucket[0] = bi;
                    for (int j = 0; j < chipViews.length; j++) {
                        styleChoiceChip(chipViews[j], d, j == bi);
                    }
                    renderApps.run();
                }
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(d, 42), 1f);
            if (i > 0) clp.leftMargin = dp(d, 5);
            chipBar.addView(chip, clp);
        }
        sheet.addView(chipBar, cbLp);

        TouchClaimingScrollView sv = new TouchClaimingScrollView(ctx);
        sv.setVerticalScrollBarEnabled(true);
        sv.addView(listHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        renderApps.run();

        int rootH = root.getHeight();
        int targetH = rootH > 0 ? Math.min(dp(d, 445), Math.max(dp(d, 340), rootH - dp(d, 54))) : dp(d, 425);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, targetH);
        slp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        slp.setMargins(dp(d, 10), dp(d, 22), dp(d, 10), dp(d, 34));
        scrim.addView(sheet, slp);
        CoverGeometry.keepClear(sheet, dp(d, 10), dp(d, 22), dp(d, 10), dp(d, 34));
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (scrim.getParent() instanceof ViewGroup) {
                    ((ViewGroup) scrim.getParent()).removeView(scrim);
                }
                if (onDone != null) onDone.run();
            }
        });

        root.addView(scrim, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private static void populateTileList(final Context ctx, final float d, final LinearLayout listCard) {
        listCard.removeAllViews();

        final List<String> active = CoverControlCenter.getSpecList(ctx, "sysui_sub_qs_tiles");
        List<String> mainSpecs = CoverControlCenter.getSpecList(ctx, "sysui_qs_tiles");

        Set<String> allSet = new LinkedHashSet<>();
        allSet.addAll(active);
        allSet.addAll(mainSpecs);
        allSet.add("ScreenCapture");
        final List<String> allSpecs = new ArrayList<>(allSet);

        int shownCount = 0;
        for (int i = 0; i < allSpecs.size(); i++) {
            final String spec = allSpecs.get(i);
            final boolean isActive = active.contains(spec);
            final int activeIdx = active.indexOf(spec);
            if (sTileFilterMode == 1 && !isActive) continue;
            if (sTileFilterMode == 2 && isActive) continue;

            if (shownCount > 0) {
                listCard.addView(makeDivider(ctx, d));
            }
            shownCount++;

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(d, 16), dp(d, 14), dp(d, 14), dp(d, 14));

            // Title + active position subtitle
            LinearLayout textCol = new LinearLayout(ctx);
            textCol.setOrientation(LinearLayout.VERTICAL);
            TextView name = new TextView(ctx);
            name.setText(friendlyTileName(spec));
            name.setTextColor(isActive ? COL_TEXT_PRIMARY : COL_TEXT_SECONDARY);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
            name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(name);

            if (isActive) {
                TextView posTv = new TextView(ctx);
                posTv.setText("Position " + (activeIdx + 1));
                posTv.setTextColor(COL_TEXT_SECTION);
                posTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                textCol.addView(posTv);
            }
            row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            // Up / Down reorder circular buttons for active tiles
            if (isActive) {
                TextView upBtn = makeCircleArrow(ctx, d, "↑", activeIdx > 0);
                upBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (activeIdx <= 0) return;
                        tick(v);
                        List<String> updated = new ArrayList<>(active);
                        Collections.swap(updated, activeIdx, activeIdx - 1);
                        CoverControlCenter.saveCustomSubTiles(ctx, updated);
                        populateTileList(ctx, d, listCard);
                    }
                });
                LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(dp(d, 42), dp(d, 42));
                uLp.rightMargin = dp(d, 6);
                row.addView(upBtn, uLp);

                TextView dnBtn = makeCircleArrow(ctx, d, "↓", activeIdx < active.size() - 1);
                dnBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (activeIdx < 0 || activeIdx >= active.size() - 1) return;
                        tick(v);
                        List<String> updated = new ArrayList<>(active);
                        Collections.swap(updated, activeIdx, activeIdx + 1);
                        CoverControlCenter.saveCustomSubTiles(ctx, updated);
                        populateTileList(ctx, d, listCard);
                    }
                });
                LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(d, 42), dp(d, 42));
                dLp.rightMargin = dp(d, 10);
                row.addView(dnBtn, dLp);
            }

            // One UI Switch
            final OneUiSwitch sw = new OneUiSwitch(ctx, d, isActive);
            View.OnClickListener toggleClick = new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    tick(v);
                    List<String> updated = new ArrayList<>(active);
                    if (isActive) {
                        if (updated.size() > 1) {
                            updated.remove(spec);
                        }
                    } else {
                        updated.add(spec);
                    }
                    CoverControlCenter.saveCustomSubTiles(ctx, updated);
                    populateTileList(ctx, d, listCard);
                }
            };
            sw.setOnClickListener(toggleClick);
            textCol.setOnClickListener(toggleClick);
            row.addView(sw, new LinearLayout.LayoutParams(dp(d, 58), dp(d, 34)));

            listCard.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private static String friendlyTileName(String spec) {
        if (spec == null) return "";
        if ("Wifi".equalsIgnoreCase(spec)) return "Wi-Fi";
        if ("Bluetooth".equalsIgnoreCase(spec)) return "Bluetooth";
        if ("SoundMode".equalsIgnoreCase(spec)) return "Sound";
        if ("RotationLock".equalsIgnoreCase(spec)) return "Auto rotate";
        if ("AirplaneMode".equalsIgnoreCase(spec)) return "Flight mode";
        if ("Flashlight".equalsIgnoreCase(spec)) return "Flashlight";
        if ("MobileData".equalsIgnoreCase(spec)) return "Mobile data";
        if ("Hotspot".equalsIgnoreCase(spec)) return "Mobile Hotspot";
        if ("Location".equalsIgnoreCase(spec)) return "Location";
        if ("BlueLightFilter".equalsIgnoreCase(spec)) return "Eye comfort shield";
        if ("UiModeNight".equalsIgnoreCase(spec)) return "Dark mode";
        if ("Dnd".equalsIgnoreCase(spec)) return "Do not disturb";
        if ("DeviceControl".equalsIgnoreCase(spec)) return "SmartThings";
        if ("ScreenCapture".equalsIgnoreCase(spec)) return "Take screenshot";
        if ("ScreenRecorder".equalsIgnoreCase(spec)) return "Screen recorder";

        String s = spec;
        if (s.startsWith("custom(") && s.endsWith(")")) {
            s = s.substring(7, s.length() - 1);
            int slash = s.lastIndexOf('/');
            if (slash >= 0 && slash < s.length() - 1) s = s.substring(slash + 1);
            int dot = s.lastIndexOf('.');
            if (dot >= 0 && dot < s.length() - 1) s = s.substring(dot + 1);
            s = s.replace("TileService", "").replace("QuickTile", "").replace("Tile", "");
            if (s.startsWith("Sec")) s = s.substring(3);
            if (s.startsWith("Se")) s = s.substring(2);
            if ("MC".equals(s)) return "Multi control";
            if ("YourPhone".equals(s)) return "Link to Windows";
            if ("DeviceVisibility".equals(s)) return "Quick Share";
            if ("SmartMirroring".equals(s)) return "Smart View";
            if ("BatteryMode".equals(s)) return "Power saving";
            if ("LifestyleMode".equals(s)) return "Modes & Routines";
            if ("Auracast".equals(s)) return "Audio broadcast";
            if ("MyDevice".equals(s)) return "Nearby devices";
        }
        return s.replaceAll("([a-z])([A-Z])", "$1 $2");
    }

    private interface OnIntChange {
        void onChanged(int val);
    }

    private interface OnBoolChange {
        void onChanged(boolean checked);
    }

    private static LinearLayout buildHomePage(
            final Context ctx, final float d, final CoverHomeClockFix.HomeAodConfig cfg) {
        LinearLayout page = new LinearLayout(ctx);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(0, 0, 0, dp(d, 8));

        // Section 1: Cover Home Widget
        page.addView(makeSectionHeader(ctx, d, "Cover home widget"));
        LinearLayout homeCard = makeGroupedCard(ctx, d);
        homeCard.addView(buildSliderRow(ctx, d, "Widget scale", 65, 130, cfg.homeScalePct, "%",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.homeScalePct = val;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        homeCard.addView(makeDivider(ctx, d));
        homeCard.addView(buildSliderRow(ctx, d, "Horizontal offset", -120, 120, cfg.homeOffsetXDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.homeOffsetXDp = val;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        homeCard.addView(makeDivider(ctx, d));
        homeCard.addView(buildSliderRow(ctx, d, "Vertical offset", -120, 120, cfg.homeOffsetYDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.homeOffsetYDp = val;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        homeCard.addView(makeDivider(ctx, d));
        homeCard.addView(buildSwitchRow(ctx, d, "Widget edit lock", "Block system long-press widget editor",
                CoverHomeClockFix.isWidgetEditLocked(ctx), new OnBoolChange() {
                    @Override
                    public void onChanged(boolean val) {
                        CoverHomeClockFix.setWidgetEditLocked(ctx, val);
                    }
                }));
        page.addView(homeCard);

        // Section 2: Lock Icon
        page.addView(makeSectionHeader(ctx, d, "Lock icon"));
        LinearLayout lockCard = makeGroupedCard(ctx, d);
        lockCard.addView(buildSwitchRow(ctx, d, "Show lock icon",
                "Display padlock indicator at top center", cfg.lockShow,
                new OnBoolChange() {
                    @Override
                    public void onChanged(boolean checked) {
                        cfg.lockShow = checked;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        lockCard.addView(makeDivider(ctx, d));
        lockCard.addView(buildSliderRow(ctx, d, "Lock icon Y offset", -40, 80, cfg.lockOffsetYDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.lockOffsetYDp = val;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        page.addView(lockCard);

        return page;
    }

    private static LinearLayout buildAodPage(
            final Context ctx, final float d, final CoverHomeClockFix.HomeAodConfig cfg) {
        LinearLayout page = new LinearLayout(ctx);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(0, 0, 0, dp(d, 8));

        // Section 1: AOD Mode & Appearance
        page.addView(makeSectionHeader(ctx, d, "AOD mode & style"));
        LinearLayout styleCard = makeGroupedCard(ctx, d);
        styleCard.addView(buildLabeledChoiceRow(ctx, d, "Display mode",
                new String[] { "Off", "Tap", "Always" },
                CoverHomeClockFix.getAodMode(ctx),
                new OnIntChange() {
                    @Override
                    public void onChanged(int mode) {
                        CoverHomeClockFix.setAodMode(ctx, mode);
                    }
                }));
        styleCard.addView(makeDivider(ctx, d));
        styleCard.addView(buildColorSwatchRow(ctx, d, "Clock color",
                CoverHomeClockFix.AOD_COLOR_VALUES, cfg.aodColorIdx,
                new OnIntChange() {
                    @Override
                    public void onChanged(int idx) {
                        cfg.aodColorIdx = idx;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        styleCard.addView(makeDivider(ctx, d));
        styleCard.addView(buildSliderRow(ctx, d, "AOD brightness", 30, 100, cfg.aodOpacityPct, "%",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.aodOpacityPct = val;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        page.addView(styleCard);

        // Section 2: AOD Overall Layout
        page.addView(makeSectionHeader(ctx, d, "AOD overall"));
        LinearLayout aodCard = makeGroupedCard(ctx, d);
        aodCard.addView(buildSliderRow(ctx, d, "Overall scale", 55, 140, cfg.aodScalePct, "%",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.aodScalePct = val;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        aodCard.addView(makeDivider(ctx, d));
        aodCard.addView(buildSliderRow(ctx, d, "Horizontal offset", -120, 120, cfg.aodOffsetXDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.aodOffsetXDp = val;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        aodCard.addView(makeDivider(ctx, d));
        aodCard.addView(buildSliderRow(ctx, d, "Vertical offset", -140, 140, cfg.aodOffsetYDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.aodOffsetYDp = val;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        page.addView(aodCard);

        // Section 2: AOD Clock Time
        page.addView(makeSectionHeader(ctx, d, "AOD clock time"));
        LinearLayout timeCard = makeGroupedCard(ctx, d);
        timeCard.addView(buildSliderRow(ctx, d, "Clock size", 55, 150, cfg.aodTimeScalePct, "%",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.aodTimeScalePct = val;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        timeCard.addView(makeDivider(ctx, d));
        timeCard.addView(buildSliderRow(ctx, d, "Clock X offset", -100, 100, cfg.aodTimeOffsetXDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.aodTimeOffsetXDp = val;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        timeCard.addView(makeDivider(ctx, d));
        timeCard.addView(buildSliderRow(ctx, d, "Clock Y offset", -120, 120, cfg.aodTimeOffsetYDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.aodTimeOffsetYDp = val;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        page.addView(timeCard);

        // Section 3: AOD Complication Widgets Row
        page.addView(makeSectionHeader(ctx, d, "AOD widgets row"));
        LinearLayout rowCard = makeGroupedCard(ctx, d);
        rowCard.addView(buildSwitchRow(ctx, d, "Show AOD widgets",
                "Display home clock, notifications & date tiles", cfg.aodWidgetsShow,
                new OnBoolChange() {
                    @Override
                    public void onChanged(boolean checked) {
                        cfg.aodWidgetsShow = checked;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        rowCard.addView(makeDivider(ctx, d));
        rowCard.addView(buildSliderRow(ctx, d, "Widgets scale", 50, 135, cfg.aodWidgetsScalePct, "%",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.aodWidgetsScalePct = val;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        rowCard.addView(makeDivider(ctx, d));
        rowCard.addView(buildSliderRow(ctx, d, "Widgets X offset", -100, 100, cfg.aodWidgetsOffsetXDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.aodWidgetsOffsetXDp = val;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        rowCard.addView(makeDivider(ctx, d));
        rowCard.addView(buildSliderRow(ctx, d, "Widgets Y offset", -120, 120, cfg.aodWidgetsOffsetYDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.aodWidgetsOffsetYDp = val;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        page.addView(rowCard);

        // Section 4: AOD Top Status Indicators
        page.addView(makeSectionHeader(ctx, d, "AOD top status bar"));
        LinearLayout topCard = makeGroupedCard(ctx, d);
        topCard.addView(buildSwitchRow(ctx, d, "Show top indicators",
                "Notification icons & battery percentage on AOD", cfg.aodTopShow,
                new OnBoolChange() {
                    @Override
                    public void onChanged(boolean checked) {
                        cfg.aodTopShow = checked;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        topCard.addView(makeDivider(ctx, d));
        topCard.addView(buildSliderRow(ctx, d, "Indicators scale", 60, 150, cfg.aodTopScalePct, "%",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.aodTopScalePct = val;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        topCard.addView(makeDivider(ctx, d));
        topCard.addView(buildSliderRow(ctx, d, "Indicators Y offset", -20, 80, cfg.aodTopOffsetYDp, "dp",
                new OnIntChange() {
                    @Override
                    public void onChanged(int val) {
                        cfg.aodTopOffsetYDp = val;
                        CoverHomeClockFix.saveConfig(ctx, cfg);
                    }
                }));
        page.addView(topCard);

        return page;
    }

    private static String formatSliderValue(int min, int val, String unit) {
        if (min < 0 && val > 0) {
            return "+" + val + unit;
        }
        return val + unit;
    }

    private static void showPhotoPickerOverlay(
            final ViewGroup root, final Context ctx, final float d,
            final CoverControlCenter.Config cfg, final Runnable onPicked) {
        if (root == null || ctx == null) return;
        final String PICKER_TAG = "coversplit_cc_photo_picker";
        View old = root.findViewWithTag(PICKER_TAG);
        if (old != null && old.getParent() instanceof ViewGroup) {
            ((ViewGroup) old.getParent()).removeView(old);
        }

        final FrameLayout scrim = new FrameLayout(ctx) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                disallowAncestors(this);
                return super.dispatchTouchEvent(ev);
            }
        };
        scrim.setTag(PICKER_TAG);
        scrim.setBackgroundColor(0xE6000000);
        scrim.setClickable(true);

        final LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(roundedStrokeBg(COL_SHEET_BG, COL_SHEET_STROKE, dp(d, 24), Math.max(1, dp(d, 1))));
        sheet.setPadding(dp(d, 14), dp(d, 14), dp(d, 14), dp(d, 14));
        sheet.setClickable(true);

        LinearLayout hdr = new LinearLayout(ctx);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(ctx);
        title.setText("Choose photo");
        title.setTextColor(COL_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        hdr.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = makeActionPill(ctx, d, "Close", COL_CARD_ELEVATED, COL_TEXT_PRIMARY);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                if (scrim.getParent() instanceof ViewGroup) {
                    ((ViewGroup) scrim.getParent()).removeView(scrim);
                }
            }
        });
        hdr.addView(closeBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 44)));
        sheet.addView(hdr);

        final LinearLayout grid = new LinearLayout(ctx);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(0, dp(d, 12), 0, dp(d, 8));

        final TextView loadingTv = new TextView(ctx);
        loadingTv.setText("Loading photos from Pictures, DCIM & Download...");
        loadingTv.setTextColor(COL_TEXT_SECONDARY);
        loadingTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        loadingTv.setGravity(Gravity.CENTER);
        loadingTv.setPadding(dp(d, 12), dp(d, 40), dp(d, 12), dp(d, 40));
        grid.addView(loadingTv);

        TouchClaimingScrollView sv = new TouchClaimingScrollView(ctx);
        sv.setVerticalScrollBarEnabled(true);
        sv.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        int rootH = root.getHeight();
        int targetH = rootH > 0 ? Math.min(dp(d, 445), Math.max(dp(d, 340), rootH - dp(d, 54))) : dp(d, 425);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, targetH);
        slp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        slp.setMargins(dp(d, 10), dp(d, 22), dp(d, 10), dp(d, 34));
        scrim.addView(sheet, slp);
        CoverGeometry.keepClear(sheet, dp(d, 10), dp(d, 22), dp(d, 10), dp(d, 34));
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (scrim.getParent() instanceof ViewGroup) {
                    ((ViewGroup) scrim.getParent()).removeView(scrim);
                }
            }
        });
        root.addView(scrim, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        sThumbExec.execute(new Runnable() {
            @Override
            public void run() {
                final List<String> paths = CoverControlCenter.scanRecentPhotos(42);
                sUiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!scrim.isAttachedToWindow()) return;
                        grid.removeAllViews();
                        if (paths.isEmpty()) {
                            TextView empty = new TextView(ctx);
                            empty.setText("No images found in /sdcard/Pictures, /sdcard/DCIM, /sdcard/Download, or /sdcard/CoverSplit.");
                            empty.setTextColor(COL_TEXT_SECONDARY);
                            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
                            empty.setGravity(Gravity.CENTER);
                            empty.setPadding(dp(d, 12), dp(d, 40), dp(d, 12), dp(d, 40));
                            grid.addView(empty);
                            return;
                        }
                        int cols = 2;
                        int tileH = dp(d, 148);
                        for (int i = 0; i < paths.size(); i += cols) {
                            LinearLayout row = new LinearLayout(ctx);
                            row.setOrientation(LinearLayout.HORIZONTAL);
                            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                            rlp.bottomMargin = dp(d, 10);
                            for (int c = 0; c < cols; c++) {
                                int idx = i + c;
                                if (idx < paths.size()) {
                                    final String path = paths.get(idx);
                                    boolean selected = path.equals(cfg.bgPhotoPath);
                                    FrameLayout tile = new FrameLayout(ctx);
                                    tile.setBackground(roundedStrokeBg(
                                            COL_CARD_BG,
                                            selected ? COL_ACCENT : 0x33FFFFFF,
                                            dp(d, 16),
                                            selected ? Math.max(3, dp(d, 2.5f)) : Math.max(1, dp(d, 1))));
                                    tile.setPadding(dp(d, 3), dp(d, 3), dp(d, 3), dp(d, 3));
                                    tile.setClipToOutline(true);

                                    final ImageView iv = new ImageView(ctx);
                                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                                    tile.addView(iv, new FrameLayout.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                                    tile.setOnClickListener(new View.OnClickListener() {
                                        @Override
                                        public void onClick(View v) {
                                            tick(v);
                                            cfg.bgPhotoPath = path;
                                            cfg.bgStyle = 4; // Photo mode
                                            CoverControlCenter.saveConfig(ctx, cfg);
                                            CoverControlCenter.applyPanelBackground(ctx);
                                            if (scrim.getParent() instanceof ViewGroup) {
                                                ((ViewGroup) scrim.getParent()).removeView(scrim);
                                            }
                                            if (onPicked != null) onPicked.run();
                                        }
                                    });

                                    final WeakReference<ImageView> ivRef = new WeakReference<>(iv);
                                    sThumbExec.execute(new Runnable() {
                                        @Override
                                        public void run() {
                                            final Bitmap bmp = CoverControlCenter.decodePhotoThumbnail(path, dp(d, 180));
                                            if (bmp != null) {
                                                sUiHandler.post(new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        ImageView target = ivRef.get();
                                                        if (target != null && target.isAttachedToWindow()) {
                                                            target.setImageBitmap(bmp);
                                                        }
                                                    }
                                                });
                                            }
                                        }
                                    });

                                    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, tileH, 1f);
                                    if (c > 0) tlp.leftMargin = dp(d, 10);
                                    row.addView(tile, tlp);
                                } else {
                                    LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, tileH, 1f);
                                    sp.leftMargin = dp(d, 10);
                                    row.addView(new View(ctx), sp);
                                }
                            }
                            grid.addView(row, rlp);
                        }
                    }
                });
            }
        });
    }

    private static View buildBgColorSwatchRow(
            Context ctx, final float d, String label, final int[] colors, int selectedIdx,
            final OnIntChange listener) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(d, 16), dp(d, 14), dp(d, 16), dp(d, 14));

        TextView nameTv = new TextView(ctx);
        nameTv.setText(label);
        nameTv.setTextColor(COL_TEXT_PRIMARY);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
        nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nLp.bottomMargin = dp(d, 12);
        wrap.addView(nameTv, nLp);

        LinearLayout swatches = new LinearLayout(ctx);
        swatches.setOrientation(LinearLayout.HORIZONTAL);
        swatches.setGravity(Gravity.CENTER_VERTICAL);

        final TextView[] dots = new TextView[colors.length];
        for (int i = 0; i < colors.length; i++) {
            final int idx = i;
            final TextView dot = new TextView(ctx);
            dot.setGravity(Gravity.CENTER);
            dots[i] = dot;
            styleBgTintSwatch(dot, d, colors[i], i == selectedIdx);
            dot.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    tick(v);
                    for (int j = 0; j < dots.length; j++) {
                        styleBgTintSwatch(dots[j], d, colors[j], j == idx);
                    }
                    if (listener != null) listener.onChanged(idx);
                }
            });
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(d, 40), dp(d, 40));
            if (i < colors.length - 1) dLp.rightMargin = dp(d, 10);
            swatches.addView(dot, dLp);
        }
        wrap.addView(swatches);
        return wrap;
    }

    private static void styleBgTintSwatch(TextView dot, float d, int color, boolean selected) {
        dot.setText(selected ? "✓" : "");
        dot.setTextColor(Color.WHITE);
        dot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        dot.setTypeface(Typeface.DEFAULT_BOLD);
        dot.setBackground(roundedStrokeBg(
                color,
                selected ? Color.WHITE : 0x55FFFFFF,
                dp(d, 20), selected ? Math.max(3, dp(d, 2.5f)) : Math.max(1, dp(d, 1.2f))));
    }

    private static View makeSectionHeader(Context ctx, float d, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(COL_TEXT_SECTION);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setPadding(dp(d, 14), dp(d, 14), dp(d, 14), dp(d, 8));
        return tv;
    }

    private static LinearLayout makeGroupedCard(Context ctx, float d) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundedBg(COL_CARD_BG, dp(d, 22)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(d, 8);
        card.setLayoutParams(lp);
        return card;
    }

    private static View makeDivider(Context ctx, float d) {
        View div = new View(ctx);
        div.setBackgroundColor(COL_DIVIDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(d, 0.75f)));
        lp.leftMargin = dp(d, 16);
        lp.rightMargin = dp(d, 16);
        div.setLayoutParams(lp);
        return div;
    }

    private static View buildSliderRow(
            Context ctx, float d, String label, final int min, int max, int cur, final String unit,
            final OnIntChange listener) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(d, 16), dp(d, 14), dp(d, 16), dp(d, 12));

        LinearLayout hdr = new LinearLayout(ctx);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);

        TextView nameTv = new TextView(ctx);
        nameTv.setText(label);
        nameTv.setTextColor(COL_TEXT_PRIMARY);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
        nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        hdr.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView valTv = new TextView(ctx);
        valTv.setText(formatSliderValue(min, cur, unit));
        valTv.setTextColor(0xFF70A5FF);
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        valTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        valTv.setPadding(dp(d, 10), dp(d, 4), dp(d, 10), dp(d, 4));
        valTv.setBackground(roundedBg(COL_ACCENT_SOFT, dp(d, 12)));
        hdr.addView(valTv);
        wrap.addView(hdr);

        SeekBar sb = new SeekBar(ctx);
        sb.setMax(max - min);
        sb.setProgress(Math.max(0, Math.min(max - min, cur - min)));
        sb.setProgressTintList(ColorStateList.valueOf(COL_ACCENT));
        sb.setProgressBackgroundTintList(ColorStateList.valueOf(COL_TRACK_OFF));
        sb.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        sb.setSplitTrack(false);
        sb.setMinimumHeight(dp(d, 44));
        sb.setPadding(dp(d, 12), dp(d, 10), dp(d, 12), dp(d, 10));
        final float[] sbDown = new float[2];
        sb.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        sbDown[0] = event.getX();
                        sbDown[1] = event.getY();
                        break;
                    case MotionEvent.ACTION_MOVE:
                        float dx = Math.abs(event.getX() - sbDown[0]);
                        float dy = Math.abs(event.getY() - sbDown[1]);
                        if (dx > dy && dx > dp(d, 6)) {
                            disallowAncestors(v);
                        }
                        break;
                }
                return false;
            }
        });
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int v = min + progress;
                valTv.setText(formatSliderValue(min, v, unit));
                if (fromUser && listener != null) {
                    listener.onChanged(v);
                }
            }
            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 46));
        sbLp.topMargin = dp(d, 6);
        wrap.addView(sb, sbLp);

        return wrap;
    }

    private static View buildChoiceRow(
            Context ctx, final float d, String label, final int[] options, int current,
            final OnIntChange listener) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(d, 16), dp(d, 14), dp(d, 16), dp(d, 14));

        TextView nameTv = new TextView(ctx);
        nameTv.setText(label);
        nameTv.setTextColor(COL_TEXT_PRIMARY);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
        nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        row.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView[] btns = new TextView[options.length];
        for (int i = 0; i < options.length; i++) {
            final int val = options[i];
            final TextView btn = makeChoiceChip(ctx, d, String.valueOf(val), val == current);
            btns[i] = btn;
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    tick(v);
                    for (int j = 0; j < btns.length; j++) {
                        styleChoiceChip(btns[j], d, options[j] == val);
                    }
                    if (listener != null) listener.onChanged(val);
                }
            });
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(d, 52), dp(d, 44));
            if (i < options.length - 1) bLp.rightMargin = dp(d, 8);
            row.addView(btn, bLp);
        }
        return row;
    }

    private static View buildLabeledChoiceRow(
            Context ctx, final float d, String label, final String[] labels, int currentIdx,
            final OnIntChange listener) {
        // Stack label above full-width chunky pills (auto-wrapping to 2 rows when > 4 options)
        // so every chip is effortlessly tappable by human fingers!
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(d, 16), dp(d, 14), dp(d, 16), dp(d, 14));

        TextView nameTv = new TextView(ctx);
        nameTv.setText(label);
        nameTv.setTextColor(COL_TEXT_PRIMARY);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
        nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nLp.bottomMargin = dp(d, 10);
        wrap.addView(nameTv, nLp);

        final TextView[] btns = new TextView[labels.length];
        int maxPerRow = (labels.length <= 4) ? labels.length : 3;
        for (int start = 0; start < labels.length; start += maxPerRow) {
            LinearLayout chipRow = new LinearLayout(ctx);
            chipRow.setOrientation(LinearLayout.HORIZONTAL);
            int end = Math.min(labels.length, start + maxPerRow);
            for (int i = start; i < end; i++) {
                final int idx = i;
                final TextView btn = makeChoiceChip(ctx, d, labels[i], idx == currentIdx);
                btn.setPadding(dp(d, 8), 0, dp(d, 8), 0);
                btn.setSingleLine(true);
                btn.setEllipsize(TextUtils.TruncateAt.END);
                btns[i] = btn;
                btn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        tick(v);
                        for (int j = 0; j < btns.length; j++) {
                            if (btns[j] != null) styleChoiceChip(btns[j], d, j == idx);
                        }
                        if (listener != null) listener.onChanged(idx);
                    }
                });
                LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, dp(d, 44), 1f);
                if (i < end - 1) bLp.rightMargin = dp(d, 8);
                chipRow.addView(btn, bLp);
            }
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (start > 0) rLp.topMargin = dp(d, 8);
            wrap.addView(chipRow, rLp);
        }
        return wrap;
    }

    private static View buildColorSwatchRow(
            Context ctx, final float d, String label, final int[] colors, int selectedIdx,
            final OnIntChange listener) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(d, 16), dp(d, 14), dp(d, 16), dp(d, 14));

        TextView nameTv = new TextView(ctx);
        nameTv.setText(label);
        nameTv.setTextColor(COL_TEXT_PRIMARY);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
        nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nLp.bottomMargin = dp(d, 12);
        wrap.addView(nameTv, nLp);

        LinearLayout swatches = new LinearLayout(ctx);
        swatches.setOrientation(LinearLayout.HORIZONTAL);
        swatches.setGravity(Gravity.CENTER_VERTICAL);

        final TextView[] dots = new TextView[colors.length];
        for (int i = 0; i < colors.length; i++) {
            final int idx = i;
            final TextView dot = new TextView(ctx);
            dot.setGravity(Gravity.CENTER);
            if (i == 0) {
                dot.setText("Auto");
                dot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
                dot.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            }
            dots[i] = dot;
            styleColorSwatch(dot, d, colors[i], i == selectedIdx);
            dot.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    tick(v);
                    for (int j = 0; j < dots.length; j++) {
                        styleColorSwatch(dots[j], d, colors[j], j == idx);
                    }
                    if (listener != null) listener.onChanged(idx);
                }
            });
            LinearLayout.LayoutParams dLp = (i == 0)
                    ? new LinearLayout.LayoutParams(dp(d, 64), dp(d, 38))
                    : new LinearLayout.LayoutParams(dp(d, 38), dp(d, 38));
            if (i < colors.length - 1) dLp.rightMargin = dp(d, 8);
            swatches.addView(dot, dLp);
        }
        wrap.addView(swatches);
        return wrap;
    }

    private static void styleColorSwatch(TextView dot, float d, int color, boolean selected) {
        if (color == 0) {
            dot.setTextColor(selected ? Color.BLACK : COL_TEXT_SECONDARY);
            dot.setBackground(roundedStrokeBg(
                    selected ? COL_ACCENT : COL_CARD_ELEVATED,
                    selected ? Color.WHITE : 0x44FFFFFF,
                    dp(d, 19), selected ? Math.max(2, dp(d, 2)) : Math.max(1, dp(d, 1))));
        } else {
            dot.setBackground(roundedStrokeBg(
                    color,
                    selected ? Color.WHITE : 0x44FFFFFF,
                    dp(d, 19), selected ? Math.max(3, dp(d, 2.5f)) : Math.max(1, dp(d, 1))));
        }
    }

    private static View buildSwitchRow(
            Context ctx, float d, String title, String subtitle, boolean initial,
            final OnBoolChange listener) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(d, 16), dp(d, 15), dp(d, 16), dp(d, 15));

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView titleTv = new TextView(ctx);
        titleTv.setText(title);
        titleTv.setTextColor(COL_TEXT_PRIMARY);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        textCol.addView(titleTv);

        if (!TextUtils.isEmpty(subtitle)) {
            TextView subTv = new TextView(ctx);
            subTv.setText(subtitle);
            subTv.setTextColor(COL_TEXT_SECTION);
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sLp.topMargin = dp(d, 3);
            textCol.addView(subTv, sLp);
        }
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.rightMargin = dp(d, 12);
        row.addView(textCol, tLp);

        final OneUiSwitch sw = new OneUiSwitch(ctx, d, initial);
        View.OnClickListener click = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tick(v);
                boolean next = !sw.isChecked();
                sw.setChecked(next);
                if (listener != null) listener.onChanged(next);
            }
        };
        row.setOnClickListener(click);
        sw.setOnClickListener(click);
        row.addView(sw, new LinearLayout.LayoutParams(dp(d, 58), dp(d, 34)));
        return row;
    }

    private static TextView makeActionPill(Context ctx, float d, String text, int bgColor, int textColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(d, 18), dp(d, 8), dp(d, 18), dp(d, 8));
        tv.setBackground(roundedBg(bgColor, dp(d, 22)));
        return tv;
    }

    private static TextView makeSecondaryButton(Context ctx, float d, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(COL_TEXT_PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(roundedBg(COL_CARD_ELEVATED, dp(d, 22)));
        return tv;
    }

    private static TextView makeTabButton(Context ctx, float d, String text, boolean selected) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        styleTab(tv, d, selected);
        return tv;
    }

    private static void styleTab(TextView tv, float d, boolean selected) {
        tv.setTextColor(selected ? Color.BLACK : COL_TEXT_SECONDARY);
        tv.setBackground(selected ? roundedBg(COL_ACCENT, dp(d, 19)) : null);
    }

    private static TextView makeChoiceChip(Context ctx, float d, String text, boolean selected) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        styleChoiceChip(tv, d, selected);
        return tv;
    }

    private static void styleChoiceChip(TextView tv, float d, boolean selected) {
        tv.setTextColor(selected ? Color.BLACK : COL_TEXT_SECONDARY);
        tv.setBackground(roundedBg(selected ? COL_ACCENT : COL_CARD_ELEVATED, dp(d, 18)));
    }

    private static TextView makeCircleArrow(Context ctx, float d, String arrow, boolean enabled) {
        TextView tv = new TextView(ctx);
        tv.setText(arrow);
        tv.setTextColor(enabled ? COL_TEXT_PRIMARY : 0x38FFFFFF);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(roundedBg(enabled ? COL_CARD_ELEVATED : 0x10FFFFFF, dp(d, 21)));
        return tv;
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

    private static void disallowAncestors(View v) {
        ViewParent p = v.getParent();
        while (p != null) {
            p.requestDisallowInterceptTouchEvent(true);
            p = p.getParent();
        }
    }

    private static int dp(float d, float v) {
        return Math.round(v * d);
    }

    private static void tick(View v) {
        try {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        } catch (Throwable ignored) {
        }
    }

    /**
     * ScrollView that aggressively claims touch streams so SubScreenQuickPanelWindowView
     * cannot intercept vertical scroll gestures.
     */
    private static final class TouchClaimingScrollView extends ScrollView {
        TouchClaimingScrollView(Context context) {
            super(context);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            disallowAncestors(this);
            return super.dispatchTouchEvent(ev);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            disallowAncestors(this);
            return super.onInterceptTouchEvent(ev);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            disallowAncestors(this);
            return super.onTouchEvent(ev);
        }
    }

    /**
     * Crisp custom-drawn Samsung One UI pill toggle switch.
     */
    private static final class OneUiSwitch extends View {
        private final float mDensity;
        private final Paint mTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mThumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mTrackRect = new RectF();
        private boolean mChecked;

        OneUiSwitch(Context ctx, float density, boolean checked) {
            super(ctx);
            mDensity = density;
            mChecked = checked;
            mThumbPaint.setColor(Color.WHITE);
            setClickable(true);
        }

        boolean isChecked() {
            return mChecked;
        }

        void setChecked(boolean checked) {
            if (mChecked != checked) {
                mChecked = checked;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;

            float r = h * 0.5f;
            mTrackRect.set(0f, 0f, w, h);
            mTrackPaint.setColor(mChecked ? COL_ACCENT : COL_TRACK_OFF);
            canvas.drawRoundRect(mTrackRect, r, r, mTrackPaint);

            float inset = 2.5f * mDensity;
            float thumbR = Math.max(2f, r - inset);
            float cx = mChecked ? (w - r) : r;
            mThumbPaint.setColor(mChecked ? Color.BLACK : 0xFFDADADA);
            canvas.drawCircle(cx, r, thumbR, mThumbPaint);
        }
    }
}
