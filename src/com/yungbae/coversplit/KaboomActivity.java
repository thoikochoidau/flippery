package com.yungbae.coversplit;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.AssetManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * CoverSplit KABOOM v9.0 — Root-Gated All-in-One 1-Click Installer & Complete Settings Hub
 * for Galaxy Z Flip 5 (One UI 8.5 / Android 16).
 *
 * Security / Root Gate:
 *  - Verifies real root (`su -c id` -> `uid=0`) on launch before unlocking ANY installer or tweak tab.
 *  - If root is missing or denied, stays locked on an OLED Root Required screen with a Retry button.
 *
 * Features baked into one standalone APK:
 *  - Tab 1 (KABOOM): 1-Click full provisioning of a freshly rooted Z Flip 5 (NeoZygisk + Vector LSPosed
 *    + no_cover_decor + zflip_dex_enabler + auto Vector module/scope enable + host display 1040x1000@320dpi
 *    + 120Hz + 0.4x animations + safe DeX/multi-window + exact host CoverSplit UI preset).
 *  - Tab 2 (DISPLAY): Cover/Inner resolution & DPI, font scale, animation speed, 120Hz, D1=D0,
 *    Rectangle Cutout mode, Widget Edit Lock, Samsung DeX, Multi-Window.
 *  - Tab 3 (PANEL): Control Center background (Stock/OLED/Blur/Tint/Photo + built-in root Photo Picker),
 *    grid, tile shape/accent/fill/rim/spacing, brightness/media, swipe-split, app shortcuts.
 *  - Tab 4 (HOME): Cover Home widget scale/offsets, lock icon, AOD mode/color/brightness/scale/offsets/widgets.
 *  - Tab 5 (APPS): Cover App Grid layout, icons, labels, and macOS genie A-Z dock.
 */
public class KaboomActivity extends Activity {
    private static final int COL_BG = 0xFF000000;
    private static final int COL_CARD = 0xFF0C0C0C;
    private static final int COL_ELEV = 0xFF1A1A1A;
    private static final int COL_STROKE = 0x38FFFFFF;
    private static final int COL_DIV = 0x22FFFFFF;
    private static final int COL_WHITE = 0xFFFFFFFF;
    private static final int COL_SEC = 0xB0FFFFFF;
    private static final int COL_MUTED = 0x7AFFFFFF;
    private static final int COL_TRACK_OFF = 0xFF2B2B2B;
    private static final int COL_OK = 0xFF34D399;
    private static final int COL_WARN = 0xFFFBBF24;
    private static final int COL_ERR = 0xFFF87171;

    private static final String[] KABOOM_ASSETS = {
            "kaboom.sh",
            "zygisksu.tar",
            "zygisk_vector.tar",
            "no_cover_decor/module.prop",
            "no_cover_decor/system.prop",
            "zflip_dex_enabler/module.prop",
            "zflip_dex_enabler/system.prop",
            "zflip_dex_enabler/post-fs-data.sh",
            "zflip_dex_enabler/service.sh",
    };

    private static final String[] TAB_NAMES = { "SETUP", "DISPLAY", "PANEL", "HOME", "APPS" };

    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final ExecutorService mExec = Executors.newSingleThreadExecutor();
    private final ExecutorService mThumbExec = Executors.newSingleThreadExecutor();

    private float mD = 2.0f;
    private volatile boolean mRootVerified = false;
    private volatile boolean mBusy = false;
    private int mActiveTab = 0;

    // Live system status read from `kaboom.sh status`
    private final Map<String, String> mStatus = new HashMap<>();

    // Root views
    private FrameLayout mRootFrame;
    private LinearLayout mGateView;
    private TextView mGateTitleTv;
    private TextView mGateDetailTv;
    private TextView mGateRetryBtn;

    private LinearLayout mHubView;
    private TextView[] mTabBtns;
    private ScrollView mScroll;
    private LinearLayout mTabBody;
    private TextView mToastTv;

    // Live references on KABOOM tab
    private TextView mKaboomBtn;
    private TextView mAddGridPageBtn;
    private TextView mKaboomStatusTv;
    private TextView mKaboomSubTv;
    private TextView mKaboomRebootBtn;
    private TextView mKaboomLogTv;
    private LinearLayout mReadinessCard;
    private final StringBuilder mConsoleLog = new StringBuilder();
    private boolean mArmed = false;
    private boolean mNeedReboot = false;

    private final Runnable mHideToast = new Runnable() {
        @Override public void run() {
            if (mToastTv != null) mToastTv.setVisibility(View.GONE);
        }
    };

    private interface OnIntChange { void onChange(int val); }
    private interface OnBoolChange { void onChange(boolean val); }
    private interface LineSink { void onLine(String line); }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mD = getResources().getDisplayMetrics().density;
        if (mD <= 0f) mD = 2.0f;

        requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = getWindow();
        if (w != null) {
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setStatusBarColor(COL_BG);
            w.setNavigationBarColor(COL_BG);
            w.getDecorView().setBackgroundColor(COL_BG);
        }

        mRootFrame = new FrameLayout(this);
        mRootFrame.setBackgroundColor(COL_BG);

        buildRootGateUi();
        buildHubUi();
        buildToastPill();

        mGateView.setVisibility(View.VISIBLE);
        mHubView.setVisibility(View.GONE);
        setContentView(mRootFrame);

        verifyRootOnStart();
    }

    @Override
    public void onBackPressed() {
        String[] overlays = {
                "kaboom_photo_picker",
                "kaboom_tile_editor",
                "kaboom_cc_apps_picker",
                "kaboom_folder_apps_mgr"
        };
        if (mRootFrame != null) {
            for (String tag : overlays) {
                View ov = mRootFrame.findViewWithTag(tag);
                if (ov != null) {
                    mRootFrame.removeView(ov);
                    return;
                }
            }
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mExec.shutdownNow();
        mThumbExec.shutdownNow();
    }

    // =========================================================================
    // 1. Strict Root Verification Gate
    // =========================================================================

    private void buildRootGateUi() {
        mGateView = new LinearLayout(this);
        mGateView.setOrientation(LinearLayout.VERTICAL);
        mGateView.setGravity(Gravity.CENTER);
        mGateView.setPadding(dp(24), dp(32), dp(24), dp(48));
        mGateView.setBackgroundColor(COL_BG);

        TextView badge = new TextView(this);
        badge.setText("ROOT");
        badge.setTextColor(COL_WHITE);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
        badge.setLetterSpacing(0.16f);
        badge.setGravity(Gravity.CENTER);
        setHeavyFont(badge);
        badge.setBackground(roundedStrokeBg(COL_CARD, COL_WHITE, dp(52), Math.max(2, dp(2f))));
        mGateView.addView(badge, new LinearLayout.LayoutParams(dp(104), dp(104)));

        mGateTitleTv = new TextView(this);
        mGateTitleTv.setText("CHECKING ROOT ACCESS...");
        mGateTitleTv.setTextColor(COL_WHITE);
        mGateTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        mGateTitleTv.setGravity(Gravity.CENTER);
        setHeavyFont(mGateTitleTv);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(22);
        mGateView.addView(mGateTitleTv, tLp);

        mGateDetailTv = new TextView(this);
        mGateDetailTv.setText("Verifying superuser (uid=0) via KernelSU / Magisk / DFRoot...");
        mGateDetailTv.setTextColor(COL_SEC);
        mGateDetailTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        mGateDetailTv.setGravity(Gravity.CENTER);
        mGateDetailTv.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = dp(10);
        mGateView.addView(mGateDetailTv, dLp);

        mGateRetryBtn = makePill("RETRY ROOT CHECK", COL_WHITE, COL_BG, false);
        mGateRetryBtn.setVisibility(View.GONE);
        mGateRetryBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                verifyRootOnStart();
            }
        });
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        rLp.topMargin = dp(26);
        mGateView.addView(mGateRetryBtn, rLp);

        TextView gateCredit = new TextView(this);
        gateCredit.setText("by yung bae  \u00B7  IG @ruination111  \u00B7  FB thoikochoidau\nhttps://github.com/thoikochoidau");
        gateCredit.setTextColor(COL_MUTED);
        gateCredit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        gateCredit.setGravity(Gravity.CENTER);
        gateCredit.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams gcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gcLp.topMargin = dp(28);
        mGateView.addView(gateCredit, gcLp);

        mRootFrame.addView(mGateView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void verifyRootOnStart() {
        mRootVerified = false;
        mGateTitleTv.setText("CHECKING ROOT ACCESS...");
        mGateTitleTv.setTextColor(COL_WHITE);
        mGateDetailTv.setText("Requesting uid=0 root permission to unlock flippery...");
        mGateRetryBtn.setVisibility(View.GONE);

        mExec.execute(new Runnable() {
            @Override public void run() {
                final SuResult idRes = execSu("id", null);
                final boolean ok = idRes.ok && idRes.out.contains("uid=0");
                if (!ok) {
                    mMain.post(new Runnable() {
                        @Override public void run() {
                            mRootVerified = false;
                            mGateView.setVisibility(View.VISIBLE);
                            mHubView.setVisibility(View.GONE);
                            mGateTitleTv.setText("ROOT ACCESS REQUIRED");
                            mGateTitleTv.setTextColor(COL_ERR);
                            String reason = TextUtils.isEmpty(idRes.out.trim())
                                    ? "Superuser (su) was denied or not found on this device."
                                    : idRes.out.trim();
                            mGateDetailTv.setText("flippery requires a rooted device (KernelSU / Magisk / DFRoot) to install modules and modify system display & UI settings.\n\n" + reason);
                            mGateRetryBtn.setVisibility(View.VISIBLE);
                        }
                    });
                    return;
                }

                // Extract scripts once and read live status snapshot
                try {
                    File dir = extractKaboomAssets(false);
                    refreshStatusSync(dir);
                } catch (Throwable ignored) {
                }

                mMain.post(new Runnable() {
                    @Override public void run() {
                        mRootVerified = true;
                        mGateView.setVisibility(View.GONE);
                        mHubView.setVisibility(View.VISIBLE);
                        renderActiveTab();
                    }
                });
            }
        });
    }

    // =========================================================================
    // 2. Main 5-Tab Human-Hand OLED Control Hub
    // =========================================================================

    private void buildHubUi() {
        mHubView = new LinearLayout(this);
        mHubView.setOrientation(LinearLayout.VERTICAL);
        mHubView.setBackgroundColor(COL_BG);
        mHubView.setPadding(dp(12), dp(12), dp(12), dp(36)); // bottom clearance for Flip5 cutout

        // Top Header Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(4), dp(4), dp(4), dp(10));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView titleTv = new TextView(this);
        titleTv.setText("flippery");
        titleTv.setTextColor(COL_WHITE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
        setHeavyFont(titleTv);
        titleCol.addView(titleTv);

        TextView subTv = new TextView(this);
        subTv.setText("v10.3  \u00B7  TWEAK CONTROL CENTER  \u00B7  ROOT UID=0");
        subTv.setTextColor(COL_OK);
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        subTv.setLetterSpacing(0.08f);
        setMediumFont(subTv);
        titleCol.addView(subTv);
        topBar.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView reloadUiBtn = makePill("\u21BB UI", COL_ELEV, COL_WHITE, true);
        reloadUiBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (mBusy) return;
                tick(v);
                runKaboomMode("restart_ui", "RESTARTING SYSTEMUI...");
            }
        });
        topBar.addView(reloadUiBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        mHubView.addView(topBar);

        // Segmented 5-Tab Bar (48dp tall, generous human-hand touch targets)
        LinearLayout tabTrack = new LinearLayout(this);
        tabTrack.setOrientation(LinearLayout.HORIZONTAL);
        tabTrack.setBackground(roundedStrokeBg(COL_CARD, COL_STROKE, dp(22), Math.max(1, dp(1))));
        tabTrack.setPadding(dp(4), dp(4), dp(4), dp(4));

        mTabBtns = new TextView[TAB_NAMES.length];
        for (int i = 0; i < TAB_NAMES.length; i++) {
            final int idx = i;
            TextView tv = new TextView(this);
            tv.setText(TAB_NAMES[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);
            setHeavyFont(tv);
            tv.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    tick(v);
                    mActiveTab = idx;
                    renderActiveTab();
                }
            });
            mTabBtns[i] = tv;
            tabTrack.addView(tv, new LinearLayout.LayoutParams(0, dp(46), 1f));
        }
        LinearLayout.LayoutParams ttLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ttLp.bottomMargin = dp(12);
        mHubView.addView(tabTrack, ttLp);

        mScroll = new ScrollView(this);
        mScroll.setVerticalScrollBarEnabled(true);
        mScroll.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        mTabBody = new LinearLayout(this);
        mTabBody.setOrientation(LinearLayout.VERTICAL);
        mTabBody.setPadding(0, 0, 0, dp(24));
        mScroll.addView(mTabBody, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        mHubView.addView(mScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        mRootFrame.addView(mHubView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void buildToastPill() {
        mToastTv = new TextView(this);
        mToastTv.setTextColor(COL_BG);
        mToastTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        mToastTv.setGravity(Gravity.CENTER);
        mToastTv.setPadding(dp(20), dp(10), dp(20), dp(10));
        mToastTv.setBackground(roundedBg(COL_WHITE, dp(22)));
        mToastTv.setElevation(dp(10));
        mToastTv.setVisibility(View.GONE);
        setHeavyFont(mToastTv);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        lp.bottomMargin = dp(52);
        mRootFrame.addView(mToastTv, lp);
    }

    private void showToast(final String msg) {
        mMain.post(new Runnable() {
            @Override public void run() {
                if (mToastTv == null) return;
                mMain.removeCallbacks(mHideToast);
                mToastTv.setText(msg);
                mToastTv.setVisibility(View.VISIBLE);
                mMain.postDelayed(mHideToast, 1800L);
            }
        });
    }

    private void renderActiveTab() {
        if (!mRootVerified) return;
        for (int i = 0; i < mTabBtns.length; i++) {
            boolean sel = (i == mActiveTab);
            mTabBtns[i].setTextColor(sel ? COL_BG : COL_SEC);
            mTabBtns[i].setBackground(sel ? roundedBg(COL_WHITE, dp(18)) : null);
        }
        mTabBody.removeAllViews();
        mScroll.scrollTo(0, 0);

        if (mActiveTab == 0) {
            buildKaboomTab(mTabBody);
        } else if (mActiveTab == 1) {
            buildDisplayTab(mTabBody);
        } else if (mActiveTab == 2) {
            buildPanelTab(mTabBody);
        } else if (mActiveTab == 3) {
            buildHomeAodTab(mTabBody);
        } else {
            buildAppsTab(mTabBody);
        }
    }

    // =========================================================================
    // TAB 1: ONE-CLICK KABOOM INSTALLER & LIVE SYSTEM STATUS
    // =========================================================================

    private void buildKaboomTab(LinearLayout body) {
        // Hero 1-Click KABOOM Card
        LinearLayout hero = makeCard();
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setPadding(dp(18), dp(22), dp(18), dp(20));

        int btnSize = dp(164);
        mKaboomBtn = new TextView(this);
        mKaboomBtn.setText(mBusy ? "..." : (mArmed ? "ARMED" : "let's fucking go"));
        mKaboomBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
        mKaboomBtn.setLetterSpacing(0.04f);
        mKaboomBtn.setLineSpacing(dp(2), 1f);
        mKaboomBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
        mKaboomBtn.setGravity(Gravity.CENTER);
        mKaboomBtn.setIncludeFontPadding(false);
        setHeavyFont(mKaboomBtn);
        styleKaboomButton(mBusy, mArmed);
        mKaboomBtn.setClickable(true);
        mKaboomBtn.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.93f).scaleY(0.93f).setDuration(90L)
                            .setInterpolator(new DecelerateInterpolator()).start();
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(220L)
                            .setInterpolator(new OvershootInterpolator(1.5f)).start();
                }
                return false;
            }
        });
        mKaboomBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (mBusy) return;
                tick(v);
                runKaboomMode("apply", "STARTING 1-CLICK FULL INSTALL...");
            }
        });
        hero.addView(mKaboomBtn, new LinearLayout.LayoutParams(btnSize, btnSize));

        // Dedicated 1-Click Button directly below "let's fucking go" to add Apps Grid page on Cover Screen
        boolean gridPageActive = "1".equals(mStatus.get("cover_widget"));
        mAddGridPageBtn = makePill(
                gridPageActive ? "\u2713 APPS GRID PAGE ACTIVE  \u00B7  RE-ADD" : "+ ADD APPS GRID PAGE TO COVER",
                gridPageActive ? COL_ELEV : COL_WHITE,
                gridPageActive ? COL_OK : COL_BG,
                gridPageActive);
        mAddGridPageBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (mBusy) return;
                tick(v);
                addAppsGridPageOneClick();
            }
        });
        LinearLayout.LayoutParams agLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        agLp.topMargin = dp(18);
        hero.addView(mAddGridPageBtn, agLp);

        mKaboomStatusTv = new TextView(this);
        mKaboomStatusTv.setText(mNeedReboot
                ? "ONE-TIME REBOOT REQUIRED TO ACTIVATE BOOT MODULES"
                : "ONE TAP INSTALLS ZYGISK + VECTOR + ALL UI MODS");
        mKaboomStatusTv.setTextColor(mNeedReboot ? COL_WARN : COL_WHITE);
        mKaboomStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        mKaboomStatusTv.setGravity(Gravity.CENTER);
        setMediumFont(mKaboomStatusTv);
        LinearLayout.LayoutParams ksLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ksLp.topMargin = dp(16);
        hero.addView(mKaboomStatusTv, ksLp);

        mKaboomSubTv = new TextView(this);
        mKaboomSubTv.setText("D1 1040\u00D71000 @ 320DPI \u00B7 120Hz \u00B7 0.4\u00D7 \u00B7 OLED Cover OS \u00B7 DeX");
        mKaboomSubTv.setTextColor(COL_SEC);
        mKaboomSubTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mKaboomSubTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(6);
        hero.addView(mKaboomSubTv, subLp);

        mKaboomRebootBtn = makePill("REBOOT NOW TO ACTIVATE", COL_WHITE, COL_BG, false);
        mKaboomRebootBtn.setVisibility(mNeedReboot ? View.VISIBLE : View.GONE);
        mKaboomRebootBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                showToast("Rebooting...");
                mExec.execute(new Runnable() {
                    @Override public void run() {
                        execSu("sync && (svc power reboot || reboot)", null);
                    }
                });
            }
        });
        LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        rbLp.topMargin = dp(16);
        hero.addView(mKaboomRebootBtn, rbLp);
        body.addView(hero);

        // Quick Actions
        body.addView(makeSectionHeader("QUICK ACTIONS"));
        LinearLayout actRow1 = new LinearLayout(this);
        actRow1.setOrientation(LinearLayout.HORIZONTAL);
        TextView presetBtn = makePill("Apply Host Preset", COL_CARD, COL_WHITE, true);
        presetBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (mBusy) return;
                tick(v);
                runKaboomMode("preset", "APPLYING EXACT HOST PRESET...");
            }
        });
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, dp(50), 1f);
        pLp.rightMargin = dp(8);
        actRow1.addView(presetBtn, pLp);

        TextView revertBtn = makePill("Revert All", COL_CARD, COL_ERR, true);
        revertBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (mBusy) return;
                tick(v);
                runKaboomMode("revert", "REVERTING DISPLAYS & MODULES...");
            }
        });
        actRow1.addView(revertBtn, new LinearLayout.LayoutParams(0, dp(50), 1f));
        LinearLayout.LayoutParams r1Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r1Lp.bottomMargin = dp(10);
        body.addView(actRow1, r1Lp);

        // Live System Readiness Dashboard
        body.addView(makeSectionHeader("SYSTEM READINESS"));
        mReadinessCard = makeCard();
        populateReadinessCard();
        body.addView(mReadinessCard);

        // Live Install Console Log
        body.addView(makeSectionHeader("INSTALLER LOG"));
        LinearLayout logCard = makeCard();
        mKaboomLogTv = new TextView(this);
        mKaboomLogTv.setText(mConsoleLog.length() > 0 ? mConsoleLog.toString() : "Ready. Tap \"let's fucking go\" to install & configure every mod.");
        mKaboomLogTv.setTextColor(COL_SEC);
        mKaboomLogTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        mKaboomLogTv.setTypeface(Typeface.MONOSPACE);
        logCard.addView(mKaboomLogTv);
        body.addView(logCard);

        // Credits Card
        body.addView(makeSectionHeader("CREDITS"));
        LinearLayout creditCard = makeCard();
        TextView authorTv = new TextView(this);
        authorTv.setText("Created by yung bae");
        authorTv.setTextColor(COL_WHITE);
        authorTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        setHeavyFont(authorTv);
        creditCard.addView(authorTv);

        TextView creditSub = new TextView(this);
        creditSub.setText("Instagram: @ruination111\nFacebook: https://www.facebook.com/thoikochoidau\nGitHub: https://github.com/thoikochoidau");
        creditSub.setTextColor(COL_SEC);
        creditSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        creditSub.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams csLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        csLp.topMargin = dp(6);
        csLp.bottomMargin = dp(12);
        creditCard.addView(creditSub, csLp);

        LinearLayout linkRow = new LinearLayout(this);
        linkRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView igBtn = makePill("IG @ruination111", COL_ELEV, COL_WHITE, true);
        igBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                openExternalUrl("https://www.instagram.com/ruination111");
            }
        });
        LinearLayout.LayoutParams igLp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        igLp.rightMargin = dp(8);
        linkRow.addView(igBtn, igLp);

        TextView fbBtn = makePill("Facebook", COL_ELEV, COL_WHITE, true);
        fbBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                openExternalUrl("https://www.facebook.com/thoikochoidau");
            }
        });
        LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        fbLp.rightMargin = dp(8);
        linkRow.addView(fbBtn, fbLp);

        TextView ghBtn = makePill("GitHub", COL_WHITE, COL_BG, false);
        ghBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                openExternalUrl("https://github.com/thoikochoidau");
            }
        });
        linkRow.addView(ghBtn, new LinearLayout.LayoutParams(0, dp(48), 1f));
        creditCard.addView(linkRow);
        body.addView(creditCard);
    }

    private void openExternalUrl(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            showToast(url);
        }
    }

    private void populateReadinessCard() {
        if (mReadinessCard == null) return;
        mReadinessCard.removeAllViews();
        addStatusRow(mReadinessCard, "Root Superuser", "uid=0", true);
        mReadinessCard.addView(makeDivider());
        addStatusRow(mReadinessCard, "Zygisk Engine",
                "1".equals(mStatus.get("zygisk")) ? "INSTALLED" : "WILL INSTALL",
                "1".equals(mStatus.get("zygisk")));
        mReadinessCard.addView(makeDivider());
        boolean vecInstalled = "1".equals(mStatus.get("vector"));
        boolean vecLive = "1".equals(mStatus.get("vector_live"));
        addStatusRow(mReadinessCard, "Vector LSPosed",
                vecLive ? "ACTIVE" : (vecInstalled ? "REBOOT NEEDED" : "WILL INSTALL"),
                vecLive);
        mReadinessCard.addView(makeDivider());
        addStatusRow(mReadinessCard, "flippery Scope",
                "1".equals(mStatus.get("module_enabled")) ? "ENABLED" : "AUTO-ENABLE",
                "1".equals(mStatus.get("module_enabled")));
        mReadinessCard.addView(makeDivider());
        addStatusRow(mReadinessCard, "Cover Mask Fix",
                "1".equals(mStatus.get("no_cover_decor")) ? "INSTALLED" : "WILL INSTALL",
                "1".equals(mStatus.get("no_cover_decor")));
        mReadinessCard.addView(makeDivider());
        addStatusRow(mReadinessCard, "Samsung DeX Module",
                "1".equals(mStatus.get("dex_module")) ? "INSTALLED" : "WILL INSTALL",
                "1".equals(mStatus.get("dex_module")));
        mReadinessCard.addView(makeDivider());
        String d1Sz = mStatus.containsKey("d1_size") ? mStatus.get("d1_size") : "?";
        String d1Dpi = mStatus.containsKey("d1_dpi") ? mStatus.get("d1_dpi") : "?";
        addStatusRow(mReadinessCard, "Cover Display (D1)",
                d1Sz + " @ " + d1Dpi + "dpi",
                "1040x1000".equals(d1Sz));
        mReadinessCard.addView(makeDivider());
        String cw = mStatus.get("cover_widget");
        boolean cwOk = "1".equals(cw) || "2".equals(cw);
        addStatusRow(mReadinessCard, "Apps Grid Cover Page",
                "1".equals(cw) ? "ACTIVE" : ("2".equals(cw) ? "LINKED" : "TAP ADD PAGE"),
                cwOk);
    }

    private void addStatusRow(LinearLayout card, String label, String val, boolean ok) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), dp(10), dp(2), dp(10));

        TextView name = new TextView(this);
        name.setText(label);
        name.setTextColor(COL_WHITE);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView pill = new TextView(this);
        pill.setText(val);
        pill.setTextColor(ok ? COL_BG : COL_WHITE);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        setHeavyFont(pill);
        pill.setPadding(dp(12), dp(5), dp(12), dp(5));
        pill.setBackground(roundedBg(ok ? COL_OK : COL_ELEV, dp(12)));
        row.addView(pill);
        card.addView(row);
    }

    // =========================================================================
    // TAB 2: DISPLAY, SPEED, CUTOUT & SYSTEM TWEAKS
    // =========================================================================

    private void buildDisplayTab(LinearLayout body) {
        body.addView(makeSectionHeader("DISPLAY RESOLUTION & DENSITY"));
        LinearLayout dispCard = makeCard();

        String curSz = mStatus.containsKey("d1_size") ? mStatus.get("d1_size") : "1040x1000";
        int szIdx = "748x720".equals(curSz) ? 2 : ("900x866".equals(curSz) ? 1 : 0);
        dispCard.addView(buildChoiceRow("Cover Resolution (D1)",
                new String[]{ "1040x1000", "900x866", "748x720" }, szIdx,
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        String cmd = (idx == 2) ? "wm size reset -d 1"
                                : (idx == 1 ? "wm size 900x866 -d 1" : "wm size 1040x1000 -d 1");
                        mStatus.put("d1_size", idx == 2 ? "748x720" : (idx == 1 ? "900x866" : "1040x1000"));
                        runRootCmdAsync(cmd, "Updated Display 1 size");
                    }
                }));
        dispCard.addView(makeDivider());

        int d1Dpi = parseIntSafe(mStatus.get("d1_dpi"), 320);
        dispCard.addView(buildSliderRow("Cover DPI (Display 1)", 240, 420, d1Dpi, " dpi",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        mStatus.put("d1_dpi", String.valueOf(val));
                        runRootCmdAsync("wm density " + val + " -d 1", "Cover DPI: " + val);
                    }
                }));
        dispCard.addView(makeDivider());

        int d0Dpi = parseIntSafe(mStatus.get("d0_dpi"), 320);
        dispCard.addView(buildSliderRow("Inner Screen DPI (Display 0)", 280, 480, d0Dpi, " dpi",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        mStatus.put("d0_dpi", String.valueOf(val));
                        runRootCmdAsync("wm density " + val + " -d 0", "Inner DPI: " + val);
                    }
                }));
        dispCard.addView(makeDivider());

        float fontScale = readSystemFloat("font_scale", 0.8f);
        int fIdx = fontScale < 0.85f ? 0 : (fontScale < 0.95f ? 1 : (fontScale < 1.05f ? 2 : 3));
        final String[] fontVals = { "0.8", "0.9", "1.0", "1.1" };
        dispCard.addView(buildChoiceRow("Global Font Scale", fontVals, fIdx,
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("system", "font_scale", fontVals[idx], "Font scale " + fontVals[idx]);
                    }
                }));
        body.addView(dispCard);

        body.addView(makeSectionHeader("PERFORMANCE & ANIMATIONS"));
        LinearLayout perfCard = makeCard();

        float animScale = readGlobalFloat("animator_duration_scale", 0.4f);
        int aIdx = animScale < 0.45f ? 0 : (animScale < 0.65f ? 1 : (animScale < 0.88f ? 2 : 3));
        final String[] animVals = { "0.4", "0.5", "0.75", "1.0" };
        perfCard.addView(buildChoiceRow("System Animation Scale",
                new String[]{ "0.4\u00D7", "0.5\u00D7", "0.75\u00D7", "1.0\u00D7" }, aIdx,
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        String v = animVals[idx];
                        runRootCmdAsync(
                                "settings put global window_animation_scale " + v
                                + " && settings put global transition_animation_scale " + v
                                + " && settings put global animator_duration_scale " + v,
                                "Animation scale " + v + "x");
                    }
                }));
        perfCard.addView(makeDivider());

        boolean hz120 = readSecureInt("refresh_rate_mode", 2) == 2;
        perfCard.addView(buildToggleRow("120Hz Refresh Lock", "Keep high refresh rate enabled", hz120,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        String cmd = on
                                ? "settings put secure refresh_rate_mode 2 && settings put system min_refresh_rate 120.0 && settings put system peak_refresh_rate 120.0"
                                : "settings put secure refresh_rate_mode 0 && settings delete system min_refresh_rate && settings delete system peak_refresh_rate";
                        runRootCmdAsync(cmd, on ? "120Hz enabled" : "60Hz default");
                    }
                }));
        body.addView(perfCard);

        body.addView(makeSectionHeader("COVER OS & DEX MODS"));
        LinearLayout sysCard = makeCard();
        sysCard.addView(buildToggleRow("Cover as Main Display (D1 = D0)",
                "Route inner-screen apps & notifications to cover screen",
                readGlobalInt("coversplit_d1_as_d0", 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("global", "coversplit_d1_as_d0", on ? "1" : "0",
                                "D1=D0 " + (on ? "ON" : "OFF"));
                    }
                }));
        sysCard.addView(makeDivider());
        sysCard.addView(buildToggleRow("Rectangle Apps (Skip Cutout)",
                "Keep cover apps cleanly inside the notch-free rectangle across any resolution (stock ratio)",
                readGlobalInt("coversplit_cutout_rect", 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("global", "coversplit_cutout_rect", on ? "1" : "0",
                                "Rectangle apps " + (on ? "ON" : "OFF"));
                    }
                }));
        sysCard.addView(makeDivider());
        sysCard.addView(buildToggleRow("Lock Cover Widget Edit",
                "Block accidental long-press widget editing on Cover Home",
                readSecureInt("coversplit_widget_edit_lock", 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("secure", "coversplit_widget_edit_lock", on ? "1" : "0",
                                "Widget edit lock " + (on ? "ON" : "OFF"));
                    }
                }));
        sysCard.addView(makeDivider());
        sysCard.addView(buildToggleRow("Volume Touch Lock",
                "Hold Vol Up + Vol Down (~1s) to lock/unlock touch input",
                readGlobalInt("coversplit_touch_lock_enabled", 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("global", "coversplit_touch_lock_enabled", on ? "1" : "0",
                                "Volume touch lock " + (on ? "ON" : "OFF"));
                    }
                }));
        sysCard.addView(makeDivider());
        sysCard.addView(buildToggleRow("Hide Keyboard Button",
                "Show hide-keyboard pill on left bottom edge (home slider zone) when IME is open",
                readGlobalInt("coversplit_ime_hide_btn", 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("global", "coversplit_ime_hide_btn", on ? "1" : "0",
                                "Hide keyboard button " + (on ? "ON" : "OFF"));
                    }
                }));
        sysCard.addView(makeDivider());
        sysCard.addView(buildToggleRow("OLED Lockscreen Passcode",
                "Pure black & white OLED PIN, Password & Pattern unlock screen",
                readGlobalInt("coversplit_oled_bouncer", 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("global", "coversplit_oled_bouncer", on ? "1" : "0",
                                "OLED passcode " + (on ? "ON" : "OFF"));
                    }
                }));
        sysCard.addView(makeDivider());
        sysCard.addView(buildToggleRow("Samsung DeX Enabler",
                "USB-C, Wireless & virtual display DeX (keeps Display 0 & 1 fullscreen)",
                readSystemInt("dex_mode_enabled", 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        String v = on ? "1" : "0";
                        runRootCmdAsync(
                                "settings put system dex_mode_enabled " + v
                                + " && settings put system autorun_dex_mode " + v
                                + " && settings put global force_desktop_mode_on_external_displays 0"
                                + " && settings put global enable_freeform_support 0",
                                "Samsung DeX " + (on ? "ON" : "OFF"));
                    }
                }));
        sysCard.addView(makeDivider());
        sysCard.addView(buildToggleRow("Force Multi-Window Resizing",
                "Allow any app to open in Cover Split-Screen",
                readGlobalInt("force_resizable_activities", 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        String v = on ? "1" : "0";
                        runRootCmdAsync(
                                "settings put global force_resizable_activities " + v
                                + " && settings put global enable_non_resizable_multi_window " + v,
                                "Multi-window resize " + (on ? "ON" : "OFF"));
                    }
                }));
        body.addView(sysCard);

        TextView applyUiBtn = makePill("APPLY & RESTART SYSTEMUI", COL_WHITE, COL_BG, false);
        applyUiBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (mBusy) return;
                tick(v);
                runKaboomMode("restart_ui", "RESTARTING SYSTEMUI...");
            }
        });
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        aLp.topMargin = dp(8);
        body.addView(applyUiBtn, aLp);
    }

    // =========================================================================
    // TAB 3: CONTROL CENTER & CUSTOM BACKGROUND TWEAKS
    // =========================================================================

    private void buildPanelTab(LinearLayout body) {
        body.addView(makeSectionHeader("CONTROL CENTER BACKGROUND"));
        LinearLayout bgCard = makeCard();
        bgCard.addView(buildChoiceRow("Background Style",
                CoverControlCenter.BG_STYLE_NAMES,
                clamp(readSecureInt(CoverControlCenter.KEY_BG_STYLE, 1), 0, 4),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", CoverControlCenter.KEY_BG_STYLE, String.valueOf(idx),
                                "Panel BG: " + CoverControlCenter.BG_STYLE_NAMES[idx]);
                    }
                }));
        bgCard.addView(makeDivider());
        bgCard.addView(buildSwatchRow("Tint Color",
                CoverControlCenter.BG_TINT_COLORS, false,
                clamp(readSecureInt(CoverControlCenter.KEY_BG_COLOR_IDX, 0), 0, CoverControlCenter.BG_TINT_COLORS.length - 1),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", CoverControlCenter.KEY_BG_COLOR_IDX, String.valueOf(idx), "Tint updated");
                    }
                }));
        bgCard.addView(makeDivider());
        bgCard.addView(buildSliderRow("Opacity / Photo Brightness", 15, 100,
                readSecureInt(CoverControlCenter.KEY_BG_ALPHA_PCT, 100), "%",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverControlCenter.KEY_BG_ALPHA_PCT, String.valueOf(val), null);
                    }
                }));
        bgCard.addView(makeDivider());
        bgCard.addView(buildSliderRow("Blur Strength", 0, 220,
                readSecureInt(CoverControlCenter.KEY_BG_BLUR_RADIUS, 130), "",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverControlCenter.KEY_BG_BLUR_RADIUS, String.valueOf(val), null);
                    }
                }));
        bgCard.addView(makeDivider());

        String curPhoto = readSecureString(CoverControlCenter.KEY_BG_PHOTO_PATH, "");
        final TextView photoLabel = new TextView(this);
        photoLabel.setText("Photo: " + (TextUtils.isEmpty(curPhoto) ? "None selected" : new File(curPhoto).getName()));
        photoLabel.setTextColor(COL_SEC);
        photoLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        photoLabel.setSingleLine(true);
        photoLabel.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        photoLabel.setPadding(dp(2), dp(12), dp(2), dp(10));
        bgCard.addView(photoLabel);

        TextView pickBtn = makePill("CHOOSE BACKGROUND PHOTO", COL_WHITE, COL_BG, false);
        pickBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                showRootPhotoPicker(new Runnable() {
                    @Override public void run() {
                        String p = readSecureString(CoverControlCenter.KEY_BG_PHOTO_PATH, "");
                        photoLabel.setText("Photo: " + (TextUtils.isEmpty(p) ? "None selected" : new File(p).getName()));
                    }
                });
            }
        });
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        pbLp.bottomMargin = dp(4);
        bgCard.addView(pickBtn, pbLp);
        body.addView(bgCard);

        body.addView(makeSectionHeader("GRID & POSITION"));
        LinearLayout gridCard = makeCard();
        gridCard.addView(buildNumChoiceRow("Columns", new int[]{ 3, 4, 5 },
                readSecureInt(CoverControlCenter.KEY_COLUMNS, 4),
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverControlCenter.KEY_COLUMNS, String.valueOf(val), "Columns: " + val);
                    }
                }));
        gridCard.addView(makeDivider());
        gridCard.addView(buildNumChoiceRow("Rows per page", new int[]{ 2, 3 },
                readSecureInt(CoverControlCenter.KEY_ROWS, 2),
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverControlCenter.KEY_ROWS, String.valueOf(val), "Rows: " + val);
                    }
                }));
        gridCard.addView(makeDivider());
        gridCard.addView(buildSliderRow("Button size", 48, 72,
                readSecureInt(CoverControlCenter.KEY_TILE_SIZE_DP, 60), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverControlCenter.KEY_TILE_SIZE_DP, String.valueOf(val), null);
                    }
                }));
        gridCard.addView(makeDivider());
        gridCard.addView(buildSliderRow("Top spacing", 48, 110,
                readSecureInt(CoverControlCenter.KEY_TOP_OFFSET_DP, 64), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverControlCenter.KEY_TOP_OFFSET_DP, String.valueOf(val), null);
                    }
                }));
        gridCard.addView(makeDivider());
        gridCard.addView(buildSliderRow("Brightness gap", 4, 40,
                readSecureInt(CoverControlCenter.KEY_BRIGHT_GAP_DP, 14), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverControlCenter.KEY_BRIGHT_GAP_DP, String.valueOf(val), null);
                    }
                }));
        gridCard.addView(makeDivider());
        gridCard.addView(buildSliderRow("Row spacing", 6, 28,
                readSecureInt(CoverControlCenter.KEY_VGAP_DP, 14), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverControlCenter.KEY_VGAP_DP, String.valueOf(val), null);
                    }
                }));
        gridCard.addView(makeDivider());
        gridCard.addView(buildSliderRow("Column gap (0=Auto)", 0, 28,
                readSecureInt(CoverControlCenter.KEY_HGAP_DP, 0), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverControlCenter.KEY_HGAP_DP, String.valueOf(val), null);
                    }
                }));
        body.addView(gridCard);

        body.addView(makeSectionHeader("BUTTON STYLE"));
        LinearLayout styleCard = makeCard();
        styleCard.addView(buildChoiceRow("Button shape",
                new String[]{ "Circle", "Squircle", "Rounded", "Square" },
                readSecureInt(CoverControlCenter.KEY_TILE_SHAPE, 0),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", CoverControlCenter.KEY_TILE_SHAPE, String.valueOf(idx), null);
                    }
                }));
        styleCard.addView(makeDivider());
        styleCard.addView(buildChoiceRow("Active accent",
                CoverControlCenter.ACTIVE_COLOR_NAMES,
                readSecureInt(CoverControlCenter.KEY_ACTIVE_COLOR, 0),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", CoverControlCenter.KEY_ACTIVE_COLOR, String.valueOf(idx), null);
                    }
                }));
        styleCard.addView(makeDivider());
        styleCard.addView(buildChoiceRow("Inactive fill",
                new String[]{ "OLED", "Dark", "Glass", "Clear" },
                readSecureInt(CoverControlCenter.KEY_INACTIVE_STYLE, 0),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", CoverControlCenter.KEY_INACTIVE_STYLE, String.valueOf(idx), null);
                    }
                }));
        styleCard.addView(makeDivider());
        styleCard.addView(buildChoiceRow("Border rim",
                new String[]{ "Off", "Thin", "Med", "Bold" },
                readSecureInt(CoverControlCenter.KEY_RIM_WIDTH, 1),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", CoverControlCenter.KEY_RIM_WIDTH, String.valueOf(idx), null);
                    }
                }));
        styleCard.addView(makeDivider());
        styleCard.addView(buildSliderRow("Icon scale", 30, 62,
                readSecureInt(CoverControlCenter.KEY_ICON_SCALE_PCT, 44), "%",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverControlCenter.KEY_ICON_SCALE_PCT, String.valueOf(val), null);
                    }
                }));
        body.addView(styleCard);

        body.addView(makeSectionHeader("MODULES & SWIPE SPLIT"));
        LinearLayout modCard = makeCard();
        modCard.addView(buildToggleRow("Brightness slider", "Show brightness bar in Control Center",
                readSecureInt(CoverControlCenter.KEY_SHOW_BRIGHTNESS, 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("secure", CoverControlCenter.KEY_SHOW_BRIGHTNESS, on ? "1" : "0", null);
                    }
                }));
        modCard.addView(makeDivider());
        modCard.addView(buildToggleRow("Left Notif / Right Control",
                "Pull top-left for notifications, top-right for controls",
                readSecureInt(CoverControlCenter.KEY_SWIPE_SPLIT, 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("secure", CoverControlCenter.KEY_SWIPE_SPLIT, on ? "1" : "0", null);
                    }
                }));
        modCard.addView(makeDivider());
        modCard.addView(buildSliderRow("Left / Right split point", 25, 75,
                readSecureInt(CoverControlCenter.KEY_SWIPE_SPLIT_PCT, 50), "%",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverControlCenter.KEY_SWIPE_SPLIT_PCT, String.valueOf(val), null);
                    }
                }));
        body.addView(modCard);

        body.addView(makeSectionHeader("MEDIA PLAYER"));
        LinearLayout mediaCard = makeCard();
        mediaCard.addView(buildToggleRow("Show media player", "Display album art & playback controls",
                readSecureInt(CoverControlCenter.KEY_SHOW_MEDIA, 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("secure", CoverControlCenter.KEY_SHOW_MEDIA, on ? "1" : "0", null);
                    }
                }));
        mediaCard.addView(makeDivider());
        mediaCard.addView(buildChoiceRow("Media position",
                new String[]{ "Top", "Mid", "Bottom" },
                clamp(readSecureInt(CoverControlCenter.KEY_MEDIA_POS, 2), 0, 2),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", CoverControlCenter.KEY_MEDIA_POS, String.valueOf(idx), null);
                    }
                }));
        mediaCard.addView(makeDivider());
        mediaCard.addView(buildSliderRow("Vertical offset", -40, 40,
                readSecureInt(CoverControlCenter.KEY_MEDIA_OFFSET_Y_DP, 0), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverControlCenter.KEY_MEDIA_OFFSET_Y_DP, String.valueOf(val), null);
                    }
                }));
        mediaCard.addView(makeDivider());
        mediaCard.addView(buildSliderRow("Card height", 54, 110,
                readSecureInt(CoverControlCenter.KEY_MEDIA_HEIGHT_DP, 54), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverControlCenter.KEY_MEDIA_HEIGHT_DP, String.valueOf(val), null);
                    }
                }));
        body.addView(mediaCard);

        body.addView(makeSectionHeader("QUICK SETTINGS TILES"));
        LinearLayout qsCard = makeCard();
        TextView editTilesBtn = makePill("EDIT & REORDER QUICK TILES", COL_WHITE, COL_BG, false);
        editTilesBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                showQsTilesManagerSheet();
            }
        });
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        etLp.bottomMargin = dp(8);
        qsCard.addView(editTilesBtn, etLp);

        TextView syncTilesBtn = makePill("Sync Tiles from Inner Screen", COL_ELEV, COL_WHITE, true);
        syncTilesBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                runRootCmdAsync(
                        "MT=$(settings get secure sysui_qs_tiles); "
                        + "[ -n \"$MT\" ] && [ \"$MT\" != \"null\" ] && settings put secure sysui_sub_qs_tiles \"$MT\" "
                        + "&& settings put secure " + CoverControlCenter.KEY_USER_EDITED_TILES + " 0",
                        "Synced Quick Tiles from inner screen");
            }
        });
        qsCard.addView(syncTilesBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));
        body.addView(qsCard);

        body.addView(makeSectionHeader("PINNED APP SHORTCUTS"));
        LinearLayout appCard = makeCard();
        TextView choosePinBtn = makePill("CHOOSE PINNED SHORTCUT APPS", COL_WHITE, COL_BG, false);
        choosePinBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                showPinnedAppsManagerSheet();
            }
        });
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        cpLp.bottomMargin = dp(10);
        appCard.addView(choosePinBtn, cpLp);
        appCard.addView(makeDivider());
        appCard.addView(buildChoiceRow("Position", new String[]{ "Above", "Below", "Hidden" },
                readSecureInt(CoverControlCenter.KEY_APP_POS, 1),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", CoverControlCenter.KEY_APP_POS, String.valueOf(idx), null);
                    }
                }));
        appCard.addView(makeDivider());
        appCard.addView(buildNumChoiceRow("App columns", new int[]{ 3, 4, 5, 6 },
                readSecureInt(CoverControlCenter.KEY_APP_COLS, 4),
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverControlCenter.KEY_APP_COLS, String.valueOf(val), null);
                    }
                }));
        appCard.addView(makeDivider());
        appCard.addView(buildSliderRow("App icon size", 36, 60,
                readSecureInt(CoverControlCenter.KEY_APP_SIZE_DP, 46), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverControlCenter.KEY_APP_SIZE_DP, String.valueOf(val), null);
                    }
                }));
        appCard.addView(makeDivider());
        appCard.addView(buildChoiceRow("Frame style", new String[]{ "Circle", "Squircle", "Glass", "Plain" },
                readSecureInt(CoverControlCenter.KEY_APP_STYLE, 0),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", CoverControlCenter.KEY_APP_STYLE, String.valueOf(idx), null);
                    }
                }));
        appCard.addView(makeDivider());
        appCard.addView(buildToggleRow("Show app labels", "Display app names under shortcuts",
                readSecureInt(CoverControlCenter.KEY_APP_LABELS, 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("secure", CoverControlCenter.KEY_APP_LABELS, on ? "1" : "0", null);
                    }
                }));
        appCard.addView(makeDivider());
        appCard.addView(buildToggleRow("Monochrome app icons", "Tint app icons white",
                readSecureInt(CoverControlCenter.KEY_APP_MONO, 0) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("secure", CoverControlCenter.KEY_APP_MONO, on ? "1" : "0", null);
                    }
                }));
        body.addView(appCard);

        TextView resetPanelBtn = makePill("Reset Control Center Defaults", COL_CARD, COL_ERR, true);
        resetPanelBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                resetControlCenterDefaults();
            }
        });
        LinearLayout.LayoutParams rpLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        rpLp.topMargin = dp(4);
        body.addView(resetPanelBtn, rpLp);
    }

    // =========================================================================
    // TAB 4: COVER HOME & AOD TWEAKS
    // =========================================================================

    private void buildHomeAodTab(LinearLayout body) {
        body.addView(makeSectionHeader("COVER HOME WIDGET"));
        LinearLayout homeCard = makeCard();
        homeCard.addView(buildSliderRow("Widget scale", 65, 130,
                readSecureInt(CoverHomeClockFix.KEY_HOME_SCALE_PCT, 100), "%",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_HOME_SCALE_PCT, String.valueOf(val), null);
                    }
                }));
        homeCard.addView(makeDivider());
        homeCard.addView(buildSliderRow("Horizontal offset", -120, 120,
                readSecureInt(CoverHomeClockFix.KEY_HOME_OFFSET_X, 0), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_HOME_OFFSET_X, String.valueOf(val), null);
                    }
                }));
        homeCard.addView(makeDivider());
        homeCard.addView(buildSliderRow("Vertical offset", -120, 120,
                readSecureInt(CoverHomeClockFix.KEY_HOME_OFFSET_Y, 0), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_HOME_OFFSET_Y, String.valueOf(val), null);
                    }
                }));
        homeCard.addView(makeDivider());
        homeCard.addView(buildToggleRow("Show lock icon", "Display padlock at top center",
                readSecureInt(CoverHomeClockFix.KEY_LOCK_SHOW, 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_LOCK_SHOW, on ? "1" : "0", null);
                    }
                }));
        homeCard.addView(makeDivider());
        homeCard.addView(buildSliderRow("Lock icon Y offset", -40, 80,
                readSecureInt(CoverHomeClockFix.KEY_LOCK_OFFSET_Y, 0), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_LOCK_OFFSET_Y, String.valueOf(val), null);
                    }
                }));
        body.addView(homeCard);

        body.addView(makeSectionHeader("AOD MODE & APPEARANCE"));
        LinearLayout aodStyleCard = makeCard();
        int aodMode = (readSystemInt("aod_mode", 1) == 0) ? 0
                : (readSystemInt("aod_tap_to_show_mode", 0) != 0 ? 1 : 2);
        aodStyleCard.addView(buildChoiceRow("AOD display mode",
                new String[]{ "Off", "Tap", "Always" }, aodMode,
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        String cmd = (idx == 0)
                                ? "settings put system aod_mode 0 && settings put system aod_tap_to_show_mode 0"
                                : (idx == 1
                                ? "settings put system aod_mode 1 && settings put system aod_tap_to_show_mode 1"
                                : "settings put system aod_mode 1 && settings put system aod_tap_to_show_mode 0");
                        runRootCmdAsync(cmd, "AOD mode updated");
                    }
                }));
        aodStyleCard.addView(makeDivider());
        aodStyleCard.addView(buildSwatchRow("AOD clock color",
                CoverHomeClockFix.AOD_COLOR_VALUES, true,
                clamp(readSecureInt(CoverHomeClockFix.KEY_AOD_COLOR_IDX, 0), 0, CoverHomeClockFix.AOD_COLOR_VALUES.length - 1),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_AOD_COLOR_IDX, String.valueOf(idx), null);
                    }
                }));
        aodStyleCard.addView(makeDivider());
        aodStyleCard.addView(buildSliderRow("AOD brightness", 30, 100,
                readSecureInt(CoverHomeClockFix.KEY_AOD_OPACITY_PCT, 100), "%",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_AOD_OPACITY_PCT, String.valueOf(val), null);
                    }
                }));
        body.addView(aodStyleCard);

        body.addView(makeSectionHeader("AOD OVERALL & CLOCK TIME"));
        LinearLayout aodPosCard = makeCard();
        aodPosCard.addView(buildSliderRow("AOD overall scale", 55, 140,
                readSecureInt(CoverHomeClockFix.KEY_AOD_SCALE_PCT, 101), "%",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_AOD_SCALE_PCT, String.valueOf(val), null);
                    }
                }));
        aodPosCard.addView(makeDivider());
        aodPosCard.addView(buildSliderRow("AOD X offset", -120, 120,
                readSecureInt(CoverHomeClockFix.KEY_AOD_OFFSET_X, 0), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_AOD_OFFSET_X, String.valueOf(val), null);
                    }
                }));
        aodPosCard.addView(makeDivider());
        aodPosCard.addView(buildSliderRow("AOD Y offset", -140, 140,
                readSecureInt(CoverHomeClockFix.KEY_AOD_OFFSET_Y, 21), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_AOD_OFFSET_Y, String.valueOf(val), null);
                    }
                }));
        aodPosCard.addView(makeDivider());
        aodPosCard.addView(buildSliderRow("AOD clock size", 55, 150,
                readSecureInt(CoverHomeClockFix.KEY_AOD_TIME_SCALE_PCT, 150), "%",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_AOD_TIME_SCALE_PCT, String.valueOf(val), null);
                    }
                }));
        aodPosCard.addView(makeDivider());
        aodPosCard.addView(buildSliderRow("AOD clock X offset", -100, 100,
                readSecureInt(CoverHomeClockFix.KEY_AOD_TIME_OFFSET_X, -1), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_AOD_TIME_OFFSET_X, String.valueOf(val), null);
                    }
                }));
        aodPosCard.addView(makeDivider());
        aodPosCard.addView(buildSliderRow("AOD clock Y offset", -120, 120,
                readSecureInt(CoverHomeClockFix.KEY_AOD_TIME_OFFSET_Y, 0), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_AOD_TIME_OFFSET_Y, String.valueOf(val), null);
                    }
                }));
        body.addView(aodPosCard);

        body.addView(makeSectionHeader("AOD WIDGETS & TOP BAR"));
        LinearLayout aodWCard = makeCard();
        aodWCard.addView(buildToggleRow("Show AOD widgets row", "Show complications row on AOD",
                readSecureInt(CoverHomeClockFix.KEY_AOD_WIDGETS_SHOW, 0) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_AOD_WIDGETS_SHOW, on ? "1" : "0", null);
                    }
                }));
        aodWCard.addView(makeDivider());
        aodWCard.addView(buildSliderRow("AOD widgets scale", 50, 135,
                readSecureInt(CoverHomeClockFix.KEY_AOD_WIDGETS_SCALE_PCT, 95), "%",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_AOD_WIDGETS_SCALE_PCT, String.valueOf(val), null);
                    }
                }));
        aodWCard.addView(makeDivider());
        aodWCard.addView(buildSliderRow("AOD widgets X offset", -100, 100,
                readSecureInt(CoverHomeClockFix.KEY_AOD_WIDGETS_OFFSET_X, 0), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_AOD_WIDGETS_OFFSET_X, String.valueOf(val), null);
                    }
                }));
        aodWCard.addView(makeDivider());
        aodWCard.addView(buildSliderRow("AOD widgets Y offset", -120, 120,
                readSecureInt(CoverHomeClockFix.KEY_AOD_WIDGETS_OFFSET_Y, 0), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_AOD_WIDGETS_OFFSET_Y, String.valueOf(val), null);
                    }
                }));
        aodWCard.addView(makeDivider());
        aodWCard.addView(buildToggleRow("Show AOD top indicators", "Notification icons & battery on AOD",
                readSecureInt(CoverHomeClockFix.KEY_AOD_TOP_SHOW, 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_AOD_TOP_SHOW, on ? "1" : "0", null);
                    }
                }));
        aodWCard.addView(makeDivider());
        aodWCard.addView(buildSliderRow("Top indicators scale", 60, 150,
                readSecureInt(CoverHomeClockFix.KEY_AOD_TOP_SCALE_PCT, 100), "%",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_AOD_TOP_SCALE_PCT, String.valueOf(val), null);
                    }
                }));
        aodWCard.addView(makeDivider());
        aodWCard.addView(buildSliderRow("Top indicators Y offset", -20, 80,
                readSecureInt(CoverHomeClockFix.KEY_AOD_TOP_OFFSET_Y, 0), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", CoverHomeClockFix.KEY_AOD_TOP_OFFSET_Y, String.valueOf(val), null);
                    }
                }));
        body.addView(aodWCard);

        TextView resetHomeBtn = makePill("Reset Home & AOD Defaults", COL_CARD, COL_ERR, true);
        resetHomeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                resetHomeAodDefaults();
            }
        });
        LinearLayout.LayoutParams rhLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        rhLp.topMargin = dp(4);
        body.addView(resetHomeBtn, rhLp);
    }

    // =========================================================================
    // TAB 5: COVER APP GRID, ICONS & GENIE DOCK TWEAKS
    // =========================================================================

    private void buildAppsTab(LinearLayout body) {
        body.addView(makeSectionHeader("APP GRID LAYOUT"));
        LinearLayout layCard = makeCard();
        layCard.addView(buildChoiceRow("View mode", new String[]{ "Grid", "List" },
                readSecureInt("coversplit_folder_view_mode", 0),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", "coversplit_folder_view_mode", String.valueOf(idx), null);
                    }
                }));
        layCard.addView(makeDivider());
        layCard.addView(buildChoiceRow("Grid columns", new String[]{ "2", "3", "4", "5", "6" },
                clamp(readSecureInt("coversplit_folder_cols", 4) - 2, 0, 4),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", "coversplit_folder_cols", String.valueOf(2 + idx), null);
                    }
                }));
        layCard.addView(makeDivider());
        layCard.addView(buildSliderRow("Row spacing", 4, 24,
                readSecureInt("coversplit_folder_rowgap_dp", 15), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", "coversplit_folder_rowgap_dp", String.valueOf(val), null);
                    }
                }));
        layCard.addView(makeDivider());
        layCard.addView(buildChoiceRow("Default tab", new String[]{ "A\u2013Z", "Recent", "\u2605 Fav" },
                readSecureInt("coversplit_folder_def_tab", 0),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", "coversplit_folder_def_tab", String.valueOf(idx), null);
                    }
                }));
        layCard.addView(makeDivider());
        layCard.addView(buildChoiceRow("Backdrop", new String[]{ "OLED", "Obsidian", "Clear" },
                readSecureInt("coversplit_folder_surface", 0),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", "coversplit_folder_surface", String.valueOf(idx), null);
                    }
                }));
        layCard.addView(makeDivider());
        layCard.addView(buildToggleRow("Pin favourites first", "Keep favourite apps at the top",
                readSecureInt("coversplit_folder_pin_favs", 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("secure", "coversplit_folder_pin_favs", on ? "1" : "0", null);
                    }
                }));
        layCard.addView(makeDivider());
        layCard.addView(buildToggleRow("Details & badges", "Show status bar & live unread badges",
                readSecureInt("coversplit_folder_details", 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("secure", "coversplit_folder_details", on ? "1" : "0", null);
                    }
                }));
        layCard.addView(makeDivider());
        layCard.addView(buildToggleRow("Hairline border", "Crisp 1dp white frame around widget",
                readSecureInt("coversplit_folder_border", 0) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("secure", "coversplit_folder_border", on ? "1" : "0", null);
                    }
                }));
        layCard.addView(makeDivider());
        layCard.addView(buildToggleRow("Drag & drop edit", "Hold & drag icons in Edit Mode to reorder or group",
                readSecureInt("coversplit_folder_edit_drag", 0) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("secure", "coversplit_folder_edit_drag", on ? "1" : "0", null);
                    }
                }));
        body.addView(layCard);

        body.addView(makeSectionHeader("ICONS & LABELS"));
        LinearLayout iconCard = makeCard();
        iconCard.addView(buildSliderRow("Grid icon size", 30, 96,
                readSecureInt("coversplit_folder_icon_dp", 96), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", "coversplit_folder_icon_dp", String.valueOf(val), null);
                    }
                }));
        iconCard.addView(makeDivider());
        iconCard.addView(buildSliderRow("List icon size", 24, 84,
                readSecureInt("coversplit_folder_list_icon_dp", 42), "dp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", "coversplit_folder_list_icon_dp", String.valueOf(val), null);
                    }
                }));
        iconCard.addView(makeDivider());
        iconCard.addView(buildChoiceRow("Icon frame", new String[]{ "Squircle", "Circle", "Raw" },
                readSecureInt("coversplit_folder_frame", 2),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", "coversplit_folder_frame", String.valueOf(idx), null);
                    }
                }));
        iconCard.addView(makeDivider());
        iconCard.addView(buildSliderRow("Squircle roundness", 10, 50,
                readSecureInt("coversplit_folder_radius_pct", 10), "%",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", "coversplit_folder_radius_pct", String.valueOf(val), null);
                    }
                }));
        iconCard.addView(makeDivider());
        iconCard.addView(buildSliderRow("Icon opacity", 55, 100,
                readSecureInt("coversplit_folder_icon_alpha", 100), "%",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", "coversplit_folder_icon_alpha", String.valueOf(val), null);
                    }
                }));
        iconCard.addView(makeDivider());
        iconCard.addView(buildToggleRow("Monochrome B&W icons", "High-contrast grayscale icon filter",
                readSecureInt("coversplit_folder_mono", 0) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("secure", "coversplit_folder_mono", on ? "1" : "0", null);
                    }
                }));
        iconCard.addView(makeDivider());
        iconCard.addView(buildToggleRow("Show app labels", "Display app names under/beside icons",
                readSecureInt("coversplit_folder_labels", 1) != 0,
                new OnBoolChange() {
                    @Override public void onChange(boolean on) {
                        putSettingAsync("secure", "coversplit_folder_labels", on ? "1" : "0", null);
                    }
                }));
        iconCard.addView(makeDivider());
        iconCard.addView(buildSliderRow("Label size", 9, 15,
                readSecureInt("coversplit_folder_label_sp", 11), "sp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", "coversplit_folder_label_sp", String.valueOf(val), null);
                    }
                }));
        iconCard.addView(makeDivider());
        iconCard.addView(buildChoiceRow("Label style", new String[]{ "Regular", "Bold", "UPPER" },
                readSecureInt("coversplit_folder_label_style", 0),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", "coversplit_folder_label_style", String.valueOf(idx), null);
                    }
                }));
        iconCard.addView(makeDivider());
        iconCard.addView(buildChoiceRow("Label lines", new String[]{ "1 Line", "2 Lines" },
                clamp(readSecureInt("coversplit_folder_label_lines", 1) - 1, 0, 1),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", "coversplit_folder_label_lines", String.valueOf(1 + idx), null);
                    }
                }));
        body.addView(iconCard);

        body.addView(makeSectionHeader("A\u2013Z GENIE DOCK"));
        LinearLayout dockCard = makeCard();
        dockCard.addView(buildChoiceRow("Dock side", new String[]{ "Right", "Left", "Top", "Bottom", "Off" },
                readSecureInt("coversplit_folder_dock_side", 0),
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        putSettingAsync("secure", "coversplit_folder_dock_side", String.valueOf(idx), null);
                    }
                }));
        dockCard.addView(makeDivider());
        dockCard.addView(buildSliderRow("Genie magnification", 130, 280,
                readSecureInt("coversplit_folder_dock_scale", 185), "%",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", "coversplit_folder_dock_scale", String.valueOf(val), null);
                    }
                }));
        dockCard.addView(makeDivider());
        dockCard.addView(buildSliderRow("Base letter size", 9, 16,
                readSecureInt("coversplit_folder_dock_sp", 13), "sp",
                new OnIntChange() {
                    @Override public void onChange(int val) {
                        putSettingAsync("secure", "coversplit_folder_dock_sp", String.valueOf(val), null);
                    }
                }));
        body.addView(dockCard);

        body.addView(makeSectionHeader("APPS, FAVOURITES & HIDDEN"));
        LinearLayout orgCard = makeCard();
        TextView mgrBtn = makePill("MANAGE FAVOURITES & HIDDEN APPS", COL_WHITE, COL_BG, false);
        mgrBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                showFolderAppsManagerSheet();
            }
        });
        orgCard.addView(mgrBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        body.addView(orgCard);

        TextView resetAppsBtn = makePill("Reset Apps Grid Defaults", COL_CARD, COL_ERR, true);
        resetAppsBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                resetAppsGridDefaults();
            }
        });
        LinearLayout.LayoutParams raLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        raLp.topMargin = dp(4);
        body.addView(resetAppsBtn, raLp);
    }

    // =========================================================================
    // 1-Click Add Apps Grid Page to Cover Screen (Atomic Root SQLite Engine)
    // =========================================================================

    private void addAppsGridPageOneClick() {
        if (!mRootVerified) {
            verifyRootOnStart();
            return;
        }
        mBusy = true;
        if (mAddGridPageBtn != null) {
            mAddGridPageBtn.setText("ADDING APPS GRID PAGE...");
        }
        if (mKaboomStatusTv != null) {
            mKaboomStatusTv.setText("ADDING APPS GRID PAGE TO COVER SCREEN...");
            mKaboomStatusTv.setTextColor(COL_WHITE);
        }
        appendLog("> 1-CLICK ADD APPS GRID PAGE TO COVER SCREEN...");

        mExec.execute(new Runnable() {
            @Override public void run() {
                final String TARGET = "com.yungbae.coversplit/com.yungbae.coversplit.CoverAppFolderWidgetProvider";
                final String DB_DIR = "/data/data/com.samsung.android.app.aodservice/databases";
                final String DB_PATH = DB_DIR + "/logs";
                boolean ok = false;
                String msg = "";
                try {
                    execSu("settings put system large_cover_screen_apps 1", null);

                    SuResult ownerRes = execSu(
                            "[ -f " + DB_PATH + " ] && stat -c '%u:%g' " + DB_PATH
                            + " || stat -c '%u:%g' /data/data/com.samsung.android.app.aodservice", null);
                    String owner = ownerRes.ok ? ownerRes.out.trim() : "";
                    if (!owner.contains(":")) owner = "";

                    File workDir = new File(getCacheDir(), "cover_widget_db");
                    if (workDir.exists()) {
                        File[] old = workDir.listFiles();
                        if (old != null) for (File f : old) f.delete();
                    } else {
                        workDir.mkdirs();
                    }
                    File localDb = new File(workDir, "logs");

                    SuResult copyRes = execSu(
                            "if [ -f " + DB_PATH + " ]; then "
                            + "cp -f " + DB_PATH + " " + shellQuote(localDb.getAbsolutePath()) + " && "
                            + "([ -f " + DB_PATH + "-wal ] && cp -f " + DB_PATH + "-wal " + shellQuote(localDb.getAbsolutePath() + "-wal") + " || true) && "
                            + "([ -f " + DB_PATH + "-shm ] && cp -f " + DB_PATH + "-shm " + shellQuote(localDb.getAbsolutePath() + "-shm") + " || true) && "
                            + "chmod 666 " + shellQuote(workDir.getAbsolutePath()) + "/* && echo DB_COPIED; "
                            + "else echo DB_MISSING; fi", null);

                    if (copyRes.ok && copyRes.out.contains("DB_COPIED") && localDb.length() > 4096) {
                        appendLog("OPENING SUBLAUNCHER WIDGET DATABASE...");
                        SQLiteDatabase db = SQLiteDatabase.openDatabase(
                                localDb.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE);
                        try {
                            Cursor ck = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null);
                            if (ck != null) ck.close();

                            boolean hasTable = false;
                            Cursor tc = db.rawQuery(
                                    "SELECT name FROM sqlite_master WHERE type='table' AND name='table_sub_launcher_settings'", null);
                            if (tc != null) {
                                hasTable = tc.moveToFirst();
                                tc.close();
                            }
                            if (!hasTable) {
                                throw new IllegalStateException("table_sub_launcher_settings not found");
                            }

                            upsertDashWidgetList(db, "all_widgets_list", TARGET, false, true);
                            String newEnabled = upsertDashWidgetList(db, "enable_widgets_list", TARGET, true, false);
                            appendLog("UPDATED enable_widgets_list -> " + newEnabled);

                            // CRITICAL: strip any existing (stale/orphaned) appWidgetId entry for our
                            // provider from enable_widgets_id_list. If an AppWidgetService prune has
                            // invalidated the bound id, the Cover launcher keeps pointing at the dead id
                            // and never shows the Apps Grid page — adding to enable_widgets_list alone is
                            // NOT enough. Clearing our stale id forces the launcher to bind a FRESH valid
                            // id on its next load, which is what actually restores the widget.
                            String cleanedIds = removeProviderFromDashIdList(db, "enable_widgets_id_list", TARGET);
                            appendLog("CLEARED stale id, enable_widgets_id_list -> " + cleanedIds);

                            Cursor ck2 = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null);
                            if (ck2 != null) ck2.close();
                        } finally {
                            db.close();
                        }
                        new File(localDb.getAbsolutePath() + "-wal").delete();
                        new File(localDb.getAbsolutePath() + "-shm").delete();

                        appendLog("APPLYING ATOMICALLY & RELOADING COVER SCREEN...");
                        String chownCmd = !TextUtils.isEmpty(owner)
                                ? ("chown " + owner + " " + DB_PATH + " && ") : "";
                        SuResult applyRes = execSu(
                                "am force-stop com.samsung.android.app.aodservice 2>/dev/null || true; "
                                + "PID=$(pidof com.android.systemui); "
                                + "[ -n \"$PID\" ] && kill $PID; "
                                + "cp -f " + shellQuote(localDb.getAbsolutePath()) + " " + DB_PATH + " && "
                                + "rm -f " + DB_PATH + "-wal " + DB_PATH + "-shm && "
                                + chownCmd
                                + "chmod 660 " + DB_PATH + " && "
                                + "(restorecon " + DB_PATH + " 2>/dev/null || true) && "
                                + "settings put secure coversplit_auto_widget_done 1 && "
                                + "sync && echo APPLIED_OK", null);
                        ok = applyRes.ok && applyRes.out.contains("APPLIED_OK");
                        msg = ok ? "APPS GRID PAGE ADDED TO COVER SCREEN!" : ("DB write failed: " + applyRes.out.trim());
                    } else {
                        appendLog("USING SUBSCREEN PROVIDER FALLBACK...");
                        SuResult fbRes = execSu(
                                "am force-stop com.samsung.android.app.aodservice 2>/dev/null || true; "
                                + "content update --uri content://com.samsung.android.app.aodservice.provider.subscreen/widget "
                                + "--bind enable:s:" + TARGET + " && "
                                + "settings put secure coversplit_auto_widget_done 1 && "
                                + "PID=$(pidof com.android.systemui); [ -n \"$PID\" ] && kill $PID; "
                                + "echo FB_OK", null);
                        ok = fbRes.ok && fbRes.out.contains("FB_OK");
                        msg = ok ? "APPS GRID PAGE REQUESTED (COVER RELOADED)" : ("Provider update failed: " + fbRes.out.trim());
                    }
                    // Cleanup temp cache
                    File[] rem = workDir.listFiles();
                    if (rem != null) for (File f : rem) f.delete();
                } catch (Throwable t) {
                    ok = false;
                    msg = "Error: " + t.getMessage();
                }

                final boolean finalOk = ok;
                final String finalMsg = msg;
                mMain.post(new Runnable() {
                    @Override public void run() {
                        mBusy = false;
                        if (finalOk) {
                            mStatus.put("cover_widget", "1");
                            appendLog("DONE: " + finalMsg);
                        } else {
                            appendLog("ERR: " + finalMsg);
                        }
                        if (mAddGridPageBtn != null) {
                            boolean active = "1".equals(mStatus.get("cover_widget"));
                            mAddGridPageBtn.setText(active
                                    ? "\u2713 APPS GRID PAGE ACTIVE  \u00B7  RE-ADD"
                                    : "+ ADD APPS GRID PAGE TO COVER");
                            mAddGridPageBtn.setTextColor(active ? COL_OK : COL_BG);
                            mAddGridPageBtn.setBackground(active
                                    ? roundedStrokeBg(COL_ELEV, COL_STROKE, dp(22), Math.max(1, dp(1.1f)))
                                    : roundedBg(COL_WHITE, dp(22)));
                        }
                        if (mKaboomStatusTv != null) {
                            mKaboomStatusTv.setText(finalMsg);
                            mKaboomStatusTv.setTextColor(finalOk ? COL_OK : COL_ERR);
                        }
                        populateReadinessCard();
                        showToast(finalOk ? "Apps Grid page added!" : "Add page failed");
                    }
                });
            }
        });
    }

    private static String upsertDashWidgetList(SQLiteDatabase db, String settingKey, String target,
            boolean prepend, boolean onlyIfRowExists) {
        boolean exists = false;
        String current = "";
        Cursor c = db.rawQuery(
                "SELECT SETTING_VALUE FROM table_sub_launcher_settings WHERE SETTING_KEY = ?",
                new String[]{ settingKey });
        if (c != null) {
            if (c.moveToFirst()) {
                exists = true;
                String v = c.getString(0);
                if (v != null) current = v.trim();
            }
            c.close();
        }
        if (onlyIfRowExists && !exists) return current;

        LinkedHashSet<String> items = new LinkedHashSet<>();
        if (prepend) items.add(target);
        if (!TextUtils.isEmpty(current)) {
            for (String part : current.split("-")) {
                String p = part.trim();
                if (!p.isEmpty()) items.add(p);
            }
        }
        if (!prepend) items.add(target);

        StringBuilder joined = new StringBuilder();
        for (String it : items) {
            if (joined.length() > 0) joined.append('-');
            joined.append(it);
        }
        String nextVal = joined.toString();
        if (exists) {
            db.execSQL("UPDATE table_sub_launcher_settings SET SETTING_VALUE = ? WHERE SETTING_KEY = ?",
                    new Object[]{ nextVal, settingKey });
        } else {
            db.execSQL("INSERT INTO table_sub_launcher_settings (SETTING_KEY, SETTING_VALUE) VALUES (?, ?)",
                    new Object[]{ settingKey, nextVal });
        }
        return nextVal;
    }

    /**
     * Removes every entry for {@code providerTarget} from a Cover-launcher "dash id-list"
     * (a "-"-separated list whose entries are "pkg/cls" or "pkg/cls;appWidgetId"), leaving all
     * other providers untouched. This is what clears a stale/orphaned appWidgetId left behind by
     * an AppWidgetService prune: once our provider has no id in enable_widgets_id_list but IS in
     * enable_widgets_list, the Cover launcher binds a fresh valid id on its next load and the Apps
     * Grid page reappears. Verified on-device: dead id 1367 -> launcher re-bound fresh id after clear.
     */
    private static String removeProviderFromDashIdList(SQLiteDatabase db, String settingKey, String providerTarget) {
        boolean exists = false;
        String current = "";
        Cursor c = db.rawQuery(
                "SELECT SETTING_VALUE FROM table_sub_launcher_settings WHERE SETTING_KEY = ?",
                new String[]{ settingKey });
        if (c != null) {
            if (c.moveToFirst()) {
                exists = true;
                String v = c.getString(0);
                if (v != null) current = v.trim();
            }
            c.close();
        }
        if (!exists || TextUtils.isEmpty(current)) return current;

        StringBuilder joined = new StringBuilder();
        for (String part : current.split("-")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            int semi = p.indexOf(';');
            String providerOnly = semi >= 0 ? p.substring(0, semi) : p;
            if (providerOnly.equals(providerTarget)) continue; // drop stale id for our provider
            if (joined.length() > 0) joined.append('-');
            joined.append(p);
        }
        String nextVal = joined.toString();
        db.execSQL("UPDATE table_sub_launcher_settings SET SETTING_VALUE = ? WHERE SETTING_KEY = ?",
                new Object[]{ nextVal, settingKey });
        return nextVal;
    }

    // =========================================================================
    // Tweak Control Center Interactive Managers (Tiles, Pinned Apps, Folder Apps)
    // =========================================================================

    private static final class SimpleAppEntry {
        final String key;
        final String label;
        final Drawable icon;
        SimpleAppEntry(String key, String label, Drawable icon) {
            this.key = key;
            this.label = label;
            this.icon = icon;
        }
    }

    private List<SimpleAppEntry> loadInstalledLauncherApps() {
        List<SimpleAppEntry> list = new ArrayList<>();
        try {
            PackageManager pm = getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN, null);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> ris = pm.queryIntentActivities(main, 0);
            Set<String> seen = new LinkedHashSet<>();
            for (ResolveInfo ri : ris) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                String cls = ri.activityInfo.name;
                if (TextUtils.isEmpty(pkg) || TextUtils.isEmpty(cls)) continue;
                String key = pkg + "/" + cls;
                if (!seen.add(key)) continue;
                CharSequence lblCs = ri.loadLabel(pm);
                String lbl = (lblCs != null && lblCs.length() > 0) ? lblCs.toString().trim() : pkg;
                Drawable ic = null;
                try { ic = ri.loadIcon(pm); } catch (Throwable ignored) {}
                list.add(new SimpleAppEntry(key, lbl, ic));
            }
            Collections.sort(list, new Comparator<SimpleAppEntry>() {
                @Override public int compare(SimpleAppEntry a, SimpleAppEntry b) {
                    return a.label.compareToIgnoreCase(b.label);
                }
            });
        } catch (Throwable ignored) {
        }
        return list;
    }

    private static List<String> splitCsvList(String raw) {
        List<String> out = new ArrayList<>();
        if (TextUtils.isEmpty(raw)) return out;
        for (String s : raw.split(",")) {
            String t = s.trim();
            if (!t.isEmpty() && !out.contains(t)) out.add(t);
        }
        return out;
    }

    private static String joinCsvList(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (String it : items) {
            if (TextUtils.isEmpty(it)) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(it);
        }
        return sb.toString();
    }

    private static String friendlyTileName(String spec) {
        if (TextUtils.isEmpty(spec)) return "";
        if (spec.startsWith("custom(") && spec.endsWith(")")) {
            String inner = spec.substring(7, spec.length() - 1);
            int slash = inner.lastIndexOf('/');
            String tail = (slash >= 0) ? inner.substring(slash + 1) : inner;
            int dot = tail.lastIndexOf('.');
            if (dot >= 0) tail = tail.substring(dot + 1);
            return tail.replace("TileService", "").replace("QuickSettings", "").trim();
        }
        return spec;
    }

    private void showQsTilesManagerSheet() {
        final String TAG_OV = "kaboom_tile_editor";
        View old = mRootFrame.findViewWithTag(TAG_OV);
        if (old != null) mRootFrame.removeView(old);

        final FrameLayout scrim = new FrameLayout(this);
        scrim.setTag(TAG_OV);
        scrim.setBackgroundColor(0xE8000000);
        scrim.setClickable(true);

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(roundedStrokeBg(COL_BG, COL_STROKE, dp(24), Math.max(1, dp(1))));
        sheet.setPadding(dp(14), dp(14), dp(14), dp(14));
        sheet.setClickable(true);

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("Quick Settings Tiles");
        title.setTextColor(COL_WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19.5f);
        setHeavyFont(title);
        hdr.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = makePill("Done", COL_WHITE, COL_BG, false);
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                mRootFrame.removeView(scrim);
            }
        });
        hdr.addView(close, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)));
        sheet.addView(hdr);

        final List<String> activeTiles = new ArrayList<>(splitCsvList(readSecureString("sysui_sub_qs_tiles", "")));
        final LinkedHashSet<String> allPool = new LinkedHashSet<>(activeTiles);
        allPool.addAll(splitCsvList(readSecureString("sysui_qs_tiles", "")));
        String[] stockDefaults = {
                "Wifi", "Bluetooth", "SoundMode", "RotationLock", "AirplaneMode", "Flashlight",
                "MobileData", "Hotspot", "Location", "Dnd", "UiModeNight", "BlueLightFilter",
                "PowerSaving", "NFC", "Sync", "ScreenCapture", "ReduceBrightColors", "CameraToggle", "MicrophoneToggle"
        };
        for (String d : stockDefaults) allPool.add(d);

        final int[] filterMode = { 0 }; // 0=All, 1=Active, 2=Hidden
        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(0, dp(8), 0, dp(8));

        final Runnable[] renderRef = new Runnable[1];
        final Runnable saveTiles = new Runnable() {
            @Override public void run() {
                String csv = joinCsvList(activeTiles);
                runRootCmdAsync(
                        "settings put secure sysui_sub_qs_tiles " + shellQuote(csv)
                        + " && settings put secure " + CoverControlCenter.KEY_USER_EDITED_TILES + " 1",
                        null);
            }
        };

        renderRef[0] = new Runnable() {
            @Override public void run() {
                listBox.removeAllViews();
                List<String> shown = new ArrayList<>();
                if (filterMode[0] == 1) {
                    shown.addAll(activeTiles);
                } else if (filterMode[0] == 2) {
                    for (String s : allPool) if (!activeTiles.contains(s)) shown.add(s);
                } else {
                    shown.addAll(activeTiles);
                    for (String s : allPool) if (!activeTiles.contains(s)) shown.add(s);
                }
                for (int i = 0; i < shown.size(); i++) {
                    final String spec = shown.get(i);
                    final int activeIdx = activeTiles.indexOf(spec);
                    final boolean isActive = activeIdx >= 0;
                    if (i > 0) listBox.addView(makeDivider());

                    LinearLayout row = new LinearLayout(KaboomActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(4), dp(8), dp(4), dp(8));

                    TextView nm = new TextView(KaboomActivity.this);
                    nm.setText((isActive ? ((activeIdx + 1) + ". ") : "") + friendlyTileName(spec));
                    nm.setTextColor(isActive ? COL_WHITE : COL_MUTED);
                    nm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
                    nm.setSingleLine(true);
                    nm.setEllipsize(TextUtils.TruncateAt.END);
                    row.addView(nm, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    if (isActive) {
                        TextView up = makePill("\u2191", COL_ELEV, activeIdx > 0 ? COL_WHITE : COL_MUTED, true);
                        up.setPadding(dp(10), 0, dp(10), 0);
                        up.setOnClickListener(new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                if (activeIdx <= 0) return;
                                tick(v);
                                Collections.swap(activeTiles, activeIdx, activeIdx - 1);
                                saveTiles.run();
                                renderRef[0].run();
                            }
                        });
                        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(dp(40), dp(38));
                        uLp.rightMargin = dp(6);
                        row.addView(up, uLp);

                        TextView dn = makePill("\u2193", COL_ELEV, activeIdx < activeTiles.size() - 1 ? COL_WHITE : COL_MUTED, true);
                        dn.setPadding(dp(10), 0, dp(10), 0);
                        dn.setOnClickListener(new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                if (activeIdx >= activeTiles.size() - 1) return;
                                tick(v);
                                Collections.swap(activeTiles, activeIdx, activeIdx + 1);
                                saveTiles.run();
                                renderRef[0].run();
                            }
                        });
                        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(40), dp(38));
                        dLp.rightMargin = dp(6);
                        row.addView(dn, dLp);
                    }

                    TextView tog = makePill(isActive ? "ON" : "OFF",
                            isActive ? COL_WHITE : COL_CARD,
                            isActive ? COL_BG : COL_SEC, !isActive);
                    tog.setPadding(dp(12), 0, dp(12), 0);
                    tog.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            tick(v);
                            if (isActive) {
                                activeTiles.remove(spec);
                            } else {
                                activeTiles.add(spec);
                            }
                            saveTiles.run();
                            renderRef[0].run();
                        }
                    });
                    row.addView(tog, new LinearLayout.LayoutParams(dp(64), dp(38)));
                    listBox.addView(row);
                }
            }
        };

        View filterView = buildChoiceRow("Filter", new String[]{ "All", "Active", "Hidden" }, 0,
                new OnIntChange() {
                    @Override public void onChange(int idx) {
                        filterMode[0] = idx;
                        renderRef[0].run();
                    }
                });
        sheet.addView(filterView);

        ScrollView sv = new ScrollView(this);
        sv.addView(listBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        slp.setMargins(dp(10), dp(20), dp(10), dp(40));
        scrim.addView(sheet, slp);
        mRootFrame.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        renderRef[0].run();
    }

    private void showPinnedAppsManagerSheet() {
        final String TAG_OV = "kaboom_cc_apps_picker";
        View old = mRootFrame.findViewWithTag(TAG_OV);
        if (old != null) mRootFrame.removeView(old);

        final FrameLayout scrim = new FrameLayout(this);
        scrim.setTag(TAG_OV);
        scrim.setBackgroundColor(0xE8000000);
        scrim.setClickable(true);

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(roundedStrokeBg(COL_BG, COL_STROKE, dp(24), Math.max(1, dp(1))));
        sheet.setPadding(dp(14), dp(14), dp(14), dp(14));
        sheet.setClickable(true);

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("Pinned Control Center Apps");
        title.setTextColor(COL_WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f);
        setHeavyFont(title);
        hdr.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = makePill("Done", COL_WHITE, COL_BG, false);
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                mRootFrame.removeView(scrim);
            }
        });
        hdr.addView(close, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)));
        sheet.addView(hdr);

        final EditText search = new EditText(this);
        search.setHint("Search apps...");
        search.setHintTextColor(COL_MUTED);
        search.setTextColor(COL_WHITE);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        search.setSingleLine(true);
        search.setPadding(dp(14), dp(10), dp(14), dp(10));
        search.setBackground(roundedStrokeBg(COL_CARD, COL_STROKE, dp(16), Math.max(1, dp(1))));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        sLp.topMargin = dp(10);
        sLp.bottomMargin = dp(8);
        sheet.addView(search, sLp);

        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        TextView loading = new TextView(this);
        loading.setText("Loading installed apps...");
        loading.setTextColor(COL_SEC);
        loading.setGravity(Gravity.CENTER);
        loading.setPadding(dp(12), dp(36), dp(12), dp(36));
        listBox.addView(loading);

        ScrollView sv = new ScrollView(this);
        sv.addView(listBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        slp.setMargins(dp(10), dp(20), dp(10), dp(40));
        scrim.addView(sheet, slp);
        mRootFrame.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final List<String> pinned = new ArrayList<>(splitCsvList(readSecureString(CoverControlCenter.KEY_APP_BUTTONS, "")));
        mThumbExec.execute(new Runnable() {
            @Override public void run() {
                final List<SimpleAppEntry> all = loadInstalledLauncherApps();
                final Map<String, SimpleAppEntry> byKey = new HashMap<>();
                for (SimpleAppEntry e : all) byKey.put(e.key, e);

                mMain.post(new Runnable() {
                    @Override public void run() {
                        if (!scrim.isAttachedToWindow()) return;
                        final Runnable[] render = new Runnable[1];
                        render[0] = new Runnable() {
                            @Override public void run() {
                                listBox.removeAllViews();
                                String q = search.getText() != null ? search.getText().toString().trim().toLowerCase(Locale.US) : "";

                                if (!pinned.isEmpty() && q.isEmpty()) {
                                    listBox.addView(makeSectionHeader("PINNED (" + pinned.size() + ")"));
                                    for (int i = 0; i < pinned.size(); i++) {
                                        final int idx = i;
                                        final String k = pinned.get(i);
                                        SimpleAppEntry e = byKey.get(k);
                                        LinearLayout row = new LinearLayout(KaboomActivity.this);
                                        row.setOrientation(LinearLayout.HORIZONTAL);
                                        row.setGravity(Gravity.CENTER_VERTICAL);
                                        row.setPadding(dp(4), dp(7), dp(4), dp(7));

                                        ImageView iv = new ImageView(KaboomActivity.this);
                                        if (e != null && e.icon != null) iv.setImageDrawable(e.icon);
                                        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(34), dp(34));
                                        iLp.rightMargin = dp(10);
                                        row.addView(iv, iLp);

                                        TextView tv = new TextView(KaboomActivity.this);
                                        tv.setText(e != null ? e.label : k);
                                        tv.setTextColor(COL_WHITE);
                                        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
                                        tv.setSingleLine(true);
                                        tv.setEllipsize(TextUtils.TruncateAt.END);
                                        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                                        TextView up = makePill("\u2191", COL_ELEV, idx > 0 ? COL_WHITE : COL_MUTED, true);
                                        up.setPadding(dp(10), 0, dp(10), 0);
                                        up.setOnClickListener(new View.OnClickListener() {
                                            @Override public void onClick(View v) {
                                                if (idx <= 0) return;
                                                tick(v);
                                                Collections.swap(pinned, idx, idx - 1);
                                                putSettingAsync("secure", CoverControlCenter.KEY_APP_BUTTONS, joinCsvList(pinned), null);
                                                render[0].run();
                                            }
                                        });
                                        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(dp(38), dp(36));
                                        uLp.rightMargin = dp(5);
                                        row.addView(up, uLp);

                                        TextView rm = makePill("\u00D7", COL_CARD, COL_ERR, true);
                                        rm.setPadding(dp(10), 0, dp(10), 0);
                                        rm.setOnClickListener(new View.OnClickListener() {
                                            @Override public void onClick(View v) {
                                                tick(v);
                                                pinned.remove(k);
                                                putSettingAsync("secure", CoverControlCenter.KEY_APP_BUTTONS, joinCsvList(pinned), null);
                                                render[0].run();
                                            }
                                        });
                                        row.addView(rm, new LinearLayout.LayoutParams(dp(38), dp(36)));
                                        listBox.addView(row);
                                        listBox.addView(makeDivider());
                                    }
                                }

                                listBox.addView(makeSectionHeader("ALL APPS"));
                                for (final SimpleAppEntry e : all) {
                                    if (!q.isEmpty() && !e.label.toLowerCase(Locale.US).contains(q)
                                            && !e.key.toLowerCase(Locale.US).contains(q)) continue;
                                    final boolean isPin = pinned.contains(e.key);
                                    LinearLayout row = new LinearLayout(KaboomActivity.this);
                                    row.setOrientation(LinearLayout.HORIZONTAL);
                                    row.setGravity(Gravity.CENTER_VERTICAL);
                                    row.setPadding(dp(4), dp(7), dp(4), dp(7));

                                    ImageView iv = new ImageView(KaboomActivity.this);
                                    if (e.icon != null) iv.setImageDrawable(e.icon);
                                    LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(34), dp(34));
                                    iLp.rightMargin = dp(10);
                                    row.addView(iv, iLp);

                                    TextView tv = new TextView(KaboomActivity.this);
                                    tv.setText(e.label);
                                    tv.setTextColor(COL_WHITE);
                                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
                                    tv.setSingleLine(true);
                                    tv.setEllipsize(TextUtils.TruncateAt.END);
                                    row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                                    TextView btn = makePill(isPin ? "PINNED" : "+ PIN",
                                            isPin ? COL_WHITE : COL_CARD,
                                            isPin ? COL_BG : COL_WHITE, !isPin);
                                    btn.setPadding(dp(12), 0, dp(12), 0);
                                    btn.setOnClickListener(new View.OnClickListener() {
                                        @Override public void onClick(View v) {
                                            tick(v);
                                            if (isPin) pinned.remove(e.key);
                                            else pinned.add(e.key);
                                            putSettingAsync("secure", CoverControlCenter.KEY_APP_BUTTONS, joinCsvList(pinned), null);
                                            render[0].run();
                                        }
                                    });
                                    row.addView(btn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
                                    listBox.addView(row);
                                    listBox.addView(makeDivider());
                                }
                            }
                        };
                        search.addTextChangedListener(new TextWatcher() {
                            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                            @Override public void afterTextChanged(Editable s) { render[0].run(); }
                        });
                        render[0].run();
                    }
                });
            }
        });
    }

    private void showFolderAppsManagerSheet() {
        final String TAG_OV = "kaboom_folder_apps_mgr";
        View old = mRootFrame.findViewWithTag(TAG_OV);
        if (old != null) mRootFrame.removeView(old);

        final FrameLayout scrim = new FrameLayout(this);
        scrim.setTag(TAG_OV);
        scrim.setBackgroundColor(0xE8000000);
        scrim.setClickable(true);

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(roundedStrokeBg(COL_BG, COL_STROKE, dp(24), Math.max(1, dp(1))));
        sheet.setPadding(dp(14), dp(14), dp(14), dp(14));
        sheet.setClickable(true);

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("Favourites & Hidden Apps");
        title.setTextColor(COL_WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f);
        setHeavyFont(title);
        hdr.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = makePill("Done", COL_WHITE, COL_BG, false);
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                mRootFrame.removeView(scrim);
            }
        });
        hdr.addView(close, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)));
        sheet.addView(hdr);

        final EditText search = new EditText(this);
        search.setHint("Search apps...");
        search.setHintTextColor(COL_MUTED);
        search.setTextColor(COL_WHITE);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        search.setSingleLine(true);
        search.setPadding(dp(14), dp(10), dp(14), dp(10));
        search.setBackground(roundedStrokeBg(COL_CARD, COL_STROKE, dp(16), Math.max(1, dp(1))));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        sLp.topMargin = dp(10);
        sLp.bottomMargin = dp(8);
        sheet.addView(search, sLp);

        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        TextView loading = new TextView(this);
        loading.setText("Loading installed apps...");
        loading.setTextColor(COL_SEC);
        loading.setGravity(Gravity.CENTER);
        loading.setPadding(dp(12), dp(36), dp(12), dp(36));
        listBox.addView(loading);

        ScrollView sv = new ScrollView(this);
        sv.addView(listBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        slp.setMargins(dp(10), dp(20), dp(10), dp(40));
        scrim.addView(sheet, slp);
        mRootFrame.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final List<String> favs = new ArrayList<>(splitCsvList(readSecureString("coversplit_folder_favs", "")));
        final List<String> hidden = new ArrayList<>(splitCsvList(readSecureString("coversplit_folder_hidden", "")));

        mThumbExec.execute(new Runnable() {
            @Override public void run() {
                final List<SimpleAppEntry> all = loadInstalledLauncherApps();
                mMain.post(new Runnable() {
                    @Override public void run() {
                        if (!scrim.isAttachedToWindow()) return;
                        final Runnable[] render = new Runnable[1];
                        render[0] = new Runnable() {
                            @Override public void run() {
                                listBox.removeAllViews();
                                String q = search.getText() != null ? search.getText().toString().trim().toLowerCase(Locale.US) : "";
                                for (final SimpleAppEntry e : all) {
                                    if (!q.isEmpty() && !e.label.toLowerCase(Locale.US).contains(q)
                                            && !e.key.toLowerCase(Locale.US).contains(q)) continue;
                                    final boolean isFav = favs.contains(e.key);
                                    final boolean isHid = hidden.contains(e.key);

                                    LinearLayout row = new LinearLayout(KaboomActivity.this);
                                    row.setOrientation(LinearLayout.HORIZONTAL);
                                    row.setGravity(Gravity.CENTER_VERTICAL);
                                    row.setPadding(dp(4), dp(7), dp(4), dp(7));

                                    ImageView iv = new ImageView(KaboomActivity.this);
                                    if (e.icon != null) iv.setImageDrawable(e.icon);
                                    iv.setAlpha(isHid ? 0.35f : 1f);
                                    LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(34), dp(34));
                                    iLp.rightMargin = dp(10);
                                    row.addView(iv, iLp);

                                    TextView tv = new TextView(KaboomActivity.this);
                                    tv.setText(e.label);
                                    tv.setTextColor(isHid ? COL_MUTED : COL_WHITE);
                                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
                                    tv.setSingleLine(true);
                                    tv.setEllipsize(TextUtils.TruncateAt.END);
                                    row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                                    TextView favBtn = makePill("\u2605",
                                            isFav ? COL_WHITE : COL_CARD,
                                            isFav ? COL_BG : COL_SEC, !isFav);
                                    favBtn.setPadding(dp(12), 0, dp(12), 0);
                                    favBtn.setOnClickListener(new View.OnClickListener() {
                                        @Override public void onClick(View v) {
                                            tick(v);
                                            if (isFav) favs.remove(e.key);
                                            else favs.add(e.key);
                                            putSettingAsync("secure", "coversplit_folder_favs", joinCsvList(favs), null);
                                            render[0].run();
                                        }
                                    });
                                    LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(dp(44), dp(36));
                                    fLp.rightMargin = dp(6);
                                    row.addView(favBtn, fLp);

                                    TextView hidBtn = makePill(isHid ? "HIDDEN" : "SHOW",
                                            isHid ? COL_ELEV : COL_CARD,
                                            isHid ? COL_ERR : COL_SEC, true);
                                    hidBtn.setPadding(dp(10), 0, dp(10), 0);
                                    hidBtn.setOnClickListener(new View.OnClickListener() {
                                        @Override public void onClick(View v) {
                                            tick(v);
                                            if (isHid) hidden.remove(e.key);
                                            else hidden.add(e.key);
                                            putSettingAsync("secure", "coversplit_folder_hidden", joinCsvList(hidden), null);
                                            render[0].run();
                                        }
                                    });
                                    row.addView(hidBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
                                    listBox.addView(row);
                                    listBox.addView(makeDivider());
                                }
                            }
                        };
                        search.addTextChangedListener(new TextWatcher() {
                            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                            @Override public void afterTextChanged(Editable s) { render[0].run(); }
                        });
                        render[0].run();
                    }
                });
            }
        });
    }

    private void resetControlCenterDefaults() {
        String cmd = "settings put secure " + CoverControlCenter.KEY_BG_STYLE + " 1"
                + " && settings put secure " + CoverControlCenter.KEY_BG_COLOR_IDX + " 0"
                + " && settings put secure " + CoverControlCenter.KEY_BG_ALPHA_PCT + " 100"
                + " && settings put secure " + CoverControlCenter.KEY_BG_BLUR_RADIUS + " 130"
                + " && settings put secure " + CoverControlCenter.KEY_TOP_OFFSET_DP + " 64"
                + " && settings put secure " + CoverControlCenter.KEY_BRIGHT_GAP_DP + " 14"
                + " && settings put secure " + CoverControlCenter.KEY_COLUMNS + " 4"
                + " && settings put secure " + CoverControlCenter.KEY_ROWS + " 2"
                + " && settings put secure " + CoverControlCenter.KEY_TILE_SIZE_DP + " 60"
                + " && settings put secure " + CoverControlCenter.KEY_VGAP_DP + " 14"
                + " && settings put secure " + CoverControlCenter.KEY_HGAP_DP + " 0"
                + " && settings put secure " + CoverControlCenter.KEY_TILE_SHAPE + " 0"
                + " && settings put secure " + CoverControlCenter.KEY_ACTIVE_COLOR + " 0"
                + " && settings put secure " + CoverControlCenter.KEY_INACTIVE_STYLE + " 0"
                + " && settings put secure " + CoverControlCenter.KEY_RIM_WIDTH + " 1"
                + " && settings put secure " + CoverControlCenter.KEY_ICON_SCALE_PCT + " 44"
                + " && settings put secure " + CoverControlCenter.KEY_SHOW_BRIGHTNESS + " 1"
                + " && settings put secure " + CoverControlCenter.KEY_SHOW_MEDIA + " 1"
                + " && settings put secure " + CoverControlCenter.KEY_MEDIA_POS + " 2"
                + " && settings put secure " + CoverControlCenter.KEY_MEDIA_OFFSET_Y_DP + " 0"
                + " && settings put secure " + CoverControlCenter.KEY_MEDIA_HEIGHT_DP + " 54"
                + " && settings put secure " + CoverControlCenter.KEY_SWIPE_SPLIT + " 1"
                + " && settings put secure " + CoverControlCenter.KEY_SWIPE_SPLIT_PCT + " 50";
        runRootCmdAsync(cmd, "Control Center reset to defaults");
        mMain.postDelayed(new Runnable() { @Override public void run() { renderActiveTab(); } }, 350L);
    }

    private void resetHomeAodDefaults() {
        String cmd = "settings put secure " + CoverHomeClockFix.KEY_HOME_SCALE_PCT + " 100"
                + " && settings put secure " + CoverHomeClockFix.KEY_HOME_OFFSET_X + " 0"
                + " && settings put secure " + CoverHomeClockFix.KEY_HOME_OFFSET_Y + " 0"
                + " && settings put secure " + CoverHomeClockFix.KEY_LOCK_SHOW + " 1"
                + " && settings put secure " + CoverHomeClockFix.KEY_LOCK_OFFSET_Y + " 0"
                + " && settings put secure " + CoverHomeClockFix.KEY_AOD_SCALE_PCT + " 101"
                + " && settings put secure " + CoverHomeClockFix.KEY_AOD_OFFSET_X + " 0"
                + " && settings put secure " + CoverHomeClockFix.KEY_AOD_OFFSET_Y + " 21"
                + " && settings put secure " + CoverHomeClockFix.KEY_AOD_OPACITY_PCT + " 100"
                + " && settings put secure " + CoverHomeClockFix.KEY_AOD_COLOR_IDX + " 0"
                + " && settings put secure " + CoverHomeClockFix.KEY_AOD_TIME_SCALE_PCT + " 150"
                + " && settings put secure " + CoverHomeClockFix.KEY_AOD_TIME_OFFSET_X + " -1"
                + " && settings put secure " + CoverHomeClockFix.KEY_AOD_TIME_OFFSET_Y + " 0"
                + " && settings put secure " + CoverHomeClockFix.KEY_AOD_WIDGETS_SHOW + " 0"
                + " && settings put secure " + CoverHomeClockFix.KEY_AOD_WIDGETS_SCALE_PCT + " 95"
                + " && settings put secure " + CoverHomeClockFix.KEY_AOD_WIDGETS_OFFSET_X + " 0"
                + " && settings put secure " + CoverHomeClockFix.KEY_AOD_WIDGETS_OFFSET_Y + " 0"
                + " && settings put secure " + CoverHomeClockFix.KEY_AOD_TOP_SHOW + " 1"
                + " && settings put secure " + CoverHomeClockFix.KEY_AOD_TOP_SCALE_PCT + " 100"
                + " && settings put secure " + CoverHomeClockFix.KEY_AOD_TOP_OFFSET_Y + " 0";
        runRootCmdAsync(cmd, "Home & AOD reset to defaults");
        mMain.postDelayed(new Runnable() { @Override public void run() { renderActiveTab(); } }, 350L);
    }

    private void resetAppsGridDefaults() {
        String cmd = "settings put secure coversplit_folder_view_mode 0"
                + " && settings put secure coversplit_folder_cols 4"
                + " && settings put secure coversplit_folder_icon_dp 96"
                + " && settings put secure coversplit_folder_list_icon_dp 42"
                + " && settings put secure coversplit_folder_rowgap_dp 15"
                + " && settings put secure coversplit_folder_def_tab 0"
                + " && settings put secure coversplit_folder_pin_favs 1"
                + " && settings put secure coversplit_folder_surface 0"
                + " && settings put secure coversplit_folder_frame 2"
                + " && settings put secure coversplit_folder_radius_pct 10"
                + " && settings put secure coversplit_folder_icon_alpha 100"
                + " && settings put secure coversplit_folder_mono 0"
                + " && settings put secure coversplit_folder_labels 0"
                + " && settings put secure coversplit_folder_label_sp 11"
                + " && settings put secure coversplit_folder_label_style 0"
                + " && settings put secure coversplit_folder_label_lines 1"
                + " && settings put secure coversplit_folder_details 1"
                + " && settings put secure coversplit_folder_border 0"
                + " && settings put secure coversplit_folder_edit_drag 0"
                + " && settings put secure coversplit_folder_dock_side 0"
                + " && settings put secure coversplit_folder_dock_scale 185"
                + " && settings put secure coversplit_folder_dock_sp 13";
        runRootCmdAsync(cmd, "Apps Grid reset to defaults");
        mMain.postDelayed(new Runnable() { @Override public void run() { renderActiveTab(); } }, 350L);
    }

    // =========================================================================
    // Built-in Root Photo Picker for Control Center Background
    // =========================================================================

    private void showRootPhotoPicker(final Runnable onPicked) {
        final String TAG_OV = "kaboom_photo_picker";
        View old = mRootFrame.findViewWithTag(TAG_OV);
        if (old != null) mRootFrame.removeView(old);

        final FrameLayout scrim = new FrameLayout(this);
        scrim.setTag(TAG_OV);
        scrim.setBackgroundColor(0xE8000000);
        scrim.setClickable(true);

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(roundedStrokeBg(COL_BG, COL_STROKE, dp(24), Math.max(1, dp(1))));
        sheet.setPadding(dp(14), dp(14), dp(14), dp(14));
        sheet.setClickable(true);

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("Choose photo");
        title.setTextColor(COL_WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        setHeavyFont(title);
        hdr.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = makePill("Close", COL_ELEV, COL_WHITE, false);
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                mRootFrame.removeView(scrim);
            }
        });
        hdr.addView(close, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        sheet.addView(hdr);

        final LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(0, dp(12), 0, dp(8));

        TextView loading = new TextView(this);
        loading.setText("Scanning Pictures, DCIM & Download via root...");
        loading.setTextColor(COL_SEC);
        loading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        loading.setGravity(Gravity.CENTER);
        loading.setPadding(dp(12), dp(40), dp(12), dp(40));
        grid.addView(loading);

        ScrollView sv = new ScrollView(this);
        sv.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        slp.setMargins(dp(10), dp(20), dp(10), dp(40));
        scrim.addView(sheet, slp);
        mRootFrame.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final String curPath = readSecureString(CoverControlCenter.KEY_BG_PHOTO_PATH, "");
        mThumbExec.execute(new Runnable() {
            @Override public void run() {
                SuResult r = execSu(
                        "for d in /sdcard/CoverSplit /sdcard/Pictures /sdcard/DCIM/Camera /sdcard/DCIM/Screenshots /sdcard/Download; do "
                        + "[ -d \"$d\" ] && find \"$d\" -maxdepth 2 -type f \\( -iname '*.jpg' -o -iname '*.jpeg' -o -iname '*.png' -o -iname '*.webp' \\) 2>/dev/null; "
                        + "done | head -n 36", null);
                final List<String> paths = new ArrayList<>();
                if (r.ok && r.out != null) {
                    for (String line : r.out.split("\n")) {
                        String t = line.trim();
                        if (!t.isEmpty() && !t.contains("/.") && !paths.contains(t)) {
                            paths.add(t);
                        }
                    }
                }
                final File cacheDir = new File(getCacheDir(), "bg_thumbs");
                cacheDir.mkdirs();

                mMain.post(new Runnable() {
                    @Override public void run() {
                        if (!scrim.isAttachedToWindow()) return;
                        grid.removeAllViews();
                        if (paths.isEmpty()) {
                            TextView empty = new TextView(KaboomActivity.this);
                            empty.setText("No images found in Pictures, DCIM, Download, or /sdcard/CoverSplit.");
                            empty.setTextColor(COL_SEC);
                            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
                            empty.setGravity(Gravity.CENTER);
                            empty.setPadding(dp(12), dp(40), dp(12), dp(40));
                            grid.addView(empty);
                            return;
                        }
                        int tileH = dp(148);
                        for (int i = 0; i < paths.size(); i += 2) {
                            LinearLayout row = new LinearLayout(KaboomActivity.this);
                            row.setOrientation(LinearLayout.HORIZONTAL);
                            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                            rlp.bottomMargin = dp(10);
                            for (int c = 0; c < 2; c++) {
                                int idx = i + c;
                                if (idx < paths.size()) {
                                    final String path = paths.get(idx);
                                    boolean sel = path.equals(curPath);
                                    FrameLayout tile = new FrameLayout(KaboomActivity.this);
                                    tile.setBackground(roundedStrokeBg(COL_CARD, sel ? COL_WHITE : COL_STROKE,
                                            dp(16), sel ? Math.max(3, dp(2.5f)) : Math.max(1, dp(1))));
                                    tile.setPadding(dp(3), dp(3), dp(3), dp(3));
                                    tile.setClipToOutline(true);

                                    final ImageView iv = new ImageView(KaboomActivity.this);
                                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                                    tile.addView(iv, new FrameLayout.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                                    tile.setOnClickListener(new View.OnClickListener() {
                                        @Override public void onClick(View v) {
                                            tick(v);
                                            String esc = shellQuote(path);
                                            runRootCmdAsync(
                                                    "settings put secure " + CoverControlCenter.KEY_BG_PHOTO_PATH + " " + esc
                                                    + " && settings put secure " + CoverControlCenter.KEY_BG_STYLE + " 4",
                                                    "Photo background applied");
                                            mRootFrame.removeView(scrim);
                                            if (onPicked != null) mMain.postDelayed(onPicked, 250L);
                                        }
                                    });

                                    final WeakReference<ImageView> ivRef = new WeakReference<>(iv);
                                    final int thumbId = idx;
                                    mThumbExec.execute(new Runnable() {
                                        @Override public void run() {
                                            Bitmap bmp = decodeThumbWithRootFallback(path, cacheDir, thumbId, dp(180));
                                            if (bmp != null) {
                                                final Bitmap ready = bmp;
                                                mMain.post(new Runnable() {
                                                    @Override public void run() {
                                                        ImageView target = ivRef.get();
                                                        if (target != null && target.isAttachedToWindow()) {
                                                            target.setImageBitmap(ready);
                                                        }
                                                    }
                                                });
                                            }
                                        }
                                    });

                                    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, tileH, 1f);
                                    if (c > 0) tlp.leftMargin = dp(10);
                                    row.addView(tile, tlp);
                                } else {
                                    LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, tileH, 1f);
                                    sp.leftMargin = dp(10);
                                    row.addView(new View(KaboomActivity.this), sp);
                                }
                            }
                            grid.addView(row, rlp);
                        }
                    }
                });
            }
        });
    }

    private Bitmap decodeThumbWithRootFallback(String path, File cacheDir, int id, int reqPx) {
        Bitmap b = CoverControlCenter.decodePhotoThumbnail(path, reqPx);
        if (b != null) return b;
        try {
            File tmp = new File(cacheDir, "t_" + id + ".img");
            execSu("cp -f " + shellQuote(path) + " " + shellQuote(tmp.getAbsolutePath())
                    + " && chmod 644 " + shellQuote(tmp.getAbsolutePath()), null);
            Bitmap res = CoverControlCenter.decodePhotoThumbnail(tmp.getAbsolutePath(), reqPx);
            tmp.delete();
            return res;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // =========================================================================
    // 3. KABOOM Script & Root Execution Engine
    // =========================================================================

    private void runKaboomMode(final String mode, final String firstStatus) {
        if (!mRootVerified) {
            verifyRootOnStart();
            return;
        }
        mBusy = true;
        if ("apply".equals(mode)) {
            mNeedReboot = false;
            mConsoleLog.setLength(0);
        }
        if (mKaboomBtn != null) {
            styleKaboomButton(true, false);
            mKaboomBtn.setText("...");
        }
        if (mKaboomStatusTv != null) {
            mKaboomStatusTv.setText(firstStatus);
            mKaboomStatusTv.setTextColor(COL_WHITE);
        }
        appendLog("> " + firstStatus);

        mExec.execute(new Runnable() {
            @Override public void run() {
                SuResult idRes = execSu("id", null);
                if (!idRes.ok || !idRes.out.contains("uid=0")) {
                    mMain.post(new Runnable() {
                        @Override public void run() {
                            mBusy = false;
                            verifyRootOnStart();
                        }
                    });
                    return;
                }
                final File dir;
                try {
                    dir = extractKaboomAssets("apply".equals(mode));
                } catch (Throwable t) {
                    final String err = String.valueOf(t.getMessage());
                    mMain.post(new Runnable() {
                        @Override public void run() {
                            mBusy = false;
                            if (mKaboomBtn != null) {
                                styleKaboomButton(false, false);
                                mKaboomBtn.setText("let's fucking go");
                            }
                            if (mKaboomStatusTv != null) {
                                mKaboomStatusTv.setText("ASSET EXTRACT FAILED");
                                mKaboomStatusTv.setTextColor(COL_ERR);
                            }
                            appendLog("ERR: " + err);
                        }
                    });
                    return;
                }

                final StringBuilder warns = new StringBuilder();
                final String[] done = { null };
                final boolean[] rebootReq = { false };
                SuResult res = execSu(
                        "sh " + shellQuote(dir.getAbsolutePath() + "/kaboom.sh") + " " + mode
                                + " " + shellQuote(dir.getAbsolutePath()) + " 2>&1",
                        new LineSink() {
                            @Override public void onLine(String line) {
                                if (line.startsWith("STEP:")) {
                                    final String msg = line.substring(5);
                                    appendLog(msg);
                                    mMain.post(new Runnable() {
                                        @Override public void run() {
                                            if (mKaboomStatusTv != null) mKaboomStatusTv.setText(msg);
                                        }
                                    });
                                } else if (line.startsWith("WARN:")) {
                                    String w = line.substring(5);
                                    appendLog("WARN: " + w);
                                    if (warns.length() > 0) warns.append(" \u00B7 ");
                                    warns.append(w);
                                } else if (line.startsWith("NEED_REBOOT:1")) {
                                    rebootReq[0] = true;
                                } else if (line.startsWith("DONE:")) {
                                    done[0] = line.substring(5);
                                    appendLog("DONE: " + done[0]);
                                }
                            }
                        });

                refreshStatusSync(dir);

                final boolean ok = (done[0] != null);
                final String finalMsg = ok ? done[0] : ("FAILED: " + (warns.length() > 0 ? warns.toString() : res.out.trim()));
                mMain.post(new Runnable() {
                    @Override public void run() {
                        mBusy = false;
                        if (ok && "apply".equals(mode)) mArmed = true;
                        if ("revert".equals(mode)) mArmed = false;
                        if (rebootReq[0]) mNeedReboot = true;
                        if (mKaboomBtn != null) {
                            styleKaboomButton(false, mArmed);
                            mKaboomBtn.setText(mArmed ? "ARMED" : "let's fucking go");
                        }
                        if (mKaboomStatusTv != null) {
                            mKaboomStatusTv.setText(finalMsg);
                            mKaboomStatusTv.setTextColor(ok ? (mNeedReboot ? COL_WARN : COL_OK) : COL_ERR);
                        }
                        if (mKaboomRebootBtn != null) {
                            mKaboomRebootBtn.setVisibility(mNeedReboot ? View.VISIBLE : View.GONE);
                        }
                        populateReadinessCard();
                        showToast(ok ? finalMsg : "Action failed");
                    }
                });
            }
        });
    }

    private void refreshStatusSync(File assetDir) {
        execSu("sh " + shellQuote(assetDir.getAbsolutePath() + "/kaboom.sh")
                + " status " + shellQuote(assetDir.getAbsolutePath()) + " 2>/dev/null",
                new LineSink() {
                    @Override public void onLine(String line) {
                        if (line.startsWith("STAT:")) {
                            int eq = line.indexOf('=', 5);
                            if (eq > 5) {
                                mStatus.put(line.substring(5, eq), line.substring(eq + 1).trim());
                            }
                        }
                    }
                });
    }

    private void appendLog(final String line) {
        mMain.post(new Runnable() {
            @Override public void run() {
                if (mConsoleLog.length() > 0) mConsoleLog.append('\n');
                mConsoleLog.append(line);
                if (mKaboomLogTv != null) {
                    mKaboomLogTv.setText(mConsoleLog.toString());
                }
            }
        });
    }

    private File extractKaboomAssets(boolean includeArchives) throws Exception {
        File dir = new File(getFilesDir(), "kaboom");
        AssetManager am = getAssets();
        for (String rel : KABOOM_ASSETS) {
            if (!includeArchives && rel.endsWith(".tar")) continue;
            File out = new File(dir, rel);
            File parent = out.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IllegalStateException("mkdir " + parent);
            }
            // Skip re-copying large tar archives if already extracted and non-empty
            if (rel.endsWith(".tar") && out.isFile() && out.length() > 100_000L) {
                continue;
            }
            InputStream in = am.open("kaboom/" + rel);
            FileOutputStream fos = new FileOutputStream(out);
            try {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                fos.getFD().sync();
            } finally {
                try { in.close(); } catch (Throwable ignored) {}
                fos.close();
            }
        }
        return dir;
    }

    private void putSettingAsync(final String table, final String key, final String val, final String toast) {
        runRootCmdAsync("settings put " + table + " " + key + " " + shellQuote(val), toast);
    }

    private void runRootCmdAsync(final String cmd, final String toast) {
        if (!mRootVerified) return;
        mExec.execute(new Runnable() {
            @Override public void run() {
                SuResult r = execSu(cmd, null);
                if (r.ok && !TextUtils.isEmpty(toast)) {
                    showToast(toast);
                } else if (!r.ok) {
                    showToast("Root write failed");
                }
            }
        });
    }

    private int readSecureInt(String key, int def) {
        try { return Settings.Secure.getInt(getContentResolver(), key, def); } catch (Throwable t) { return def; }
    }

    private String readSecureString(String key, String def) {
        try {
            String v = Settings.Secure.getString(getContentResolver(), key);
            return v != null ? v : def;
        } catch (Throwable t) { return def; }
    }

    private int readGlobalInt(String key, int def) {
        try { return Settings.Global.getInt(getContentResolver(), key, def); } catch (Throwable t) { return def; }
    }

    private float readGlobalFloat(String key, float def) {
        try { return Settings.Global.getFloat(getContentResolver(), key, def); } catch (Throwable t) { return def; }
    }

    private int readSystemInt(String key, int def) {
        try { return Settings.System.getInt(getContentResolver(), key, def); } catch (Throwable t) { return def; }
    }

    private float readSystemFloat(String key, float def) {
        try { return Settings.System.getFloat(getContentResolver(), key, def); } catch (Throwable t) { return def; }
    }

    private static int parseIntSafe(String s, int def) {
        if (TextUtils.isEmpty(s)) return def;
        try { return Integer.parseInt(s.trim()); } catch (Throwable ignored) { return def; }
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static String shellQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    // =========================================================================
    // 4. Human-Hand OLED UI Builders (Large Text & Generous Touch Targets)
    // =========================================================================

    private void styleKaboomButton(boolean busy, boolean armed) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        if (armed) {
            bg.setColor(COL_WHITE);
            mKaboomBtn.setTextColor(COL_BG);
        } else {
            bg.setColor(COL_BG);
            bg.setStroke(Math.max(3, dp(busy ? 3f : 2.2f)), busy ? 0x99FFFFFF : COL_WHITE);
            mKaboomBtn.setTextColor(COL_WHITE);
        }
        mKaboomBtn.setBackground(bg);
    }

    private TextView makeSectionHeader(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COL_MUTED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        tv.setLetterSpacing(0.08f);
        setHeavyFont(tv);
        tv.setPadding(dp(8), dp(14), dp(8), dp(8));
        return tv;
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundedStrokeBg(COL_CARD, COL_STROKE, dp(22), Math.max(1, dp(0.9f))));
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);
        return card;
    }

    private View makeDivider() {
        View div = new View(this);
        div.setBackgroundColor(COL_DIV);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.8f)));
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(4);
        div.setLayoutParams(lp);
        return div;
    }

    private View buildSliderRow(String label, final int min, int max, int cur, final String unit,
            final OnIntChange listener) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, dp(8), 0, dp(6));

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);

        TextView name = new TextView(this);
        name.setText(label);
        name.setTextColor(COL_WHITE);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        hdr.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView valTv = new TextView(this);
        valTv.setText((min < 0 && cur > 0 ? "+" : "") + cur + unit);
        valTv.setTextColor(COL_WHITE);
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        setHeavyFont(valTv);
        valTv.setPadding(dp(10), dp(4), dp(10), dp(4));
        valTv.setBackground(roundedStrokeBg(COL_BG, COL_STROKE, dp(12), Math.max(1, dp(0.9f))));
        hdr.addView(valTv);
        wrap.addView(hdr);

        final int clamped = clamp(cur, min, max);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        sb.setProgress(clamped - min);
        sb.setProgressTintList(ColorStateList.valueOf(COL_WHITE));
        sb.setProgressBackgroundTintList(ColorStateList.valueOf(COL_TRACK_OFF));
        sb.setThumbTintList(ColorStateList.valueOf(COL_WHITE));
        sb.setSplitTrack(false);
        sb.setMinimumHeight(dp(44));
        sb.setPadding(dp(12), dp(10), dp(12), dp(10));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            int latest = clamped;
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                latest = min + progress;
                valTv.setText((min < 0 && latest > 0 ? "+" : "") + latest + unit);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                if (listener != null) listener.onChange(latest);
            }
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        sLp.topMargin = dp(4);
        wrap.addView(sb, sLp);
        return wrap;
    }

    private View buildChoiceRow(String label, String[] options, int currentIdx, final OnIntChange listener) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, dp(8), 0, dp(8));

        TextView title = new TextView(this);
        title.setText(label);
        title.setTextColor(COL_WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.bottomMargin = dp(10);
        wrap.addView(title, tLp);

        final TextView[] btns = new TextView[options.length];
        int perRow = (options.length <= 4) ? options.length : 3;
        for (int start = 0; start < options.length; start += perRow) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            int end = Math.min(options.length, start + perRow);
            for (int i = start; i < end; i++) {
                final int idx = i;
                TextView tv = new TextView(this);
                tv.setText(options[i]);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                tv.setGravity(Gravity.CENTER);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                setHeavyFont(tv);
                styleChip(tv, i == currentIdx);
                tv.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        tick(v);
                        for (int j = 0; j < btns.length; j++) {
                            if (btns[j] != null) styleChip(btns[j], j == idx);
                        }
                        if (listener != null) listener.onChange(idx);
                    }
                });
                btns[i] = tv;
                LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
                if (i < end - 1) bLp.rightMargin = dp(8);
                row.addView(tv, bLp);
            }
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (start > 0) rLp.topMargin = dp(8);
            wrap.addView(row, rLp);
        }
        return wrap;
    }

    private View buildNumChoiceRow(String label, final int[] values, int currentVal, final OnIntChange listener) {
        String[] labels = new String[values.length];
        int selIdx = 0;
        for (int i = 0; i < values.length; i++) {
            labels[i] = String.valueOf(values[i]);
            if (values[i] == currentVal) selIdx = i;
        }
        return buildChoiceRow(label, labels, selIdx, new OnIntChange() {
            @Override public void onChange(int idx) {
                if (listener != null) listener.onChange(values[idx]);
            }
        });
    }

    private View buildSwatchRow(String label, final int[] colors, final boolean firstIsAuto,
            int selectedIdx, final OnIntChange listener) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, dp(8), 0, dp(8));

        TextView name = new TextView(this);
        name.setText(label);
        name.setTextColor(COL_WHITE);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nLp.bottomMargin = dp(10);
        wrap.addView(name, nLp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final TextView[] dots = new TextView[colors.length];
        for (int i = 0; i < colors.length; i++) {
            final int idx = i;
            TextView dot = new TextView(this);
            dot.setGravity(Gravity.CENTER);
            setHeavyFont(dot);
            dots[i] = dot;
            styleSwatch(dot, colors[i], firstIsAuto && i == 0, i == selectedIdx);
            dot.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    tick(v);
                    for (int j = 0; j < dots.length; j++) {
                        styleSwatch(dots[j], colors[j], firstIsAuto && j == 0, j == idx);
                    }
                    if (listener != null) listener.onChange(idx);
                }
            });
            LinearLayout.LayoutParams dLp = (firstIsAuto && i == 0)
                    ? new LinearLayout.LayoutParams(dp(64), dp(40))
                    : new LinearLayout.LayoutParams(dp(40), dp(40));
            if (i < colors.length - 1) dLp.rightMargin = dp(8);
            row.addView(dot, dLp);
        }
        wrap.addView(row);
        return wrap;
    }

    private void styleSwatch(TextView dot, int color, boolean isAuto, boolean sel) {
        if (isAuto) {
            dot.setText("Auto");
            dot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            dot.setTextColor(sel ? COL_BG : COL_SEC);
            dot.setBackground(roundedStrokeBg(sel ? COL_WHITE : COL_ELEV,
                    sel ? COL_WHITE : COL_STROKE, dp(20), sel ? Math.max(2, dp(2)) : Math.max(1, dp(1))));
        } else {
            dot.setText(sel ? "\u2713" : "");
            dot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
            dot.setTextColor(color == 0xFFFFFFFF ? COL_BG : COL_WHITE);
            dot.setBackground(roundedStrokeBg(color, sel ? COL_WHITE : 0x55FFFFFF,
                    dp(20), sel ? Math.max(3, dp(2.5f)) : Math.max(1, dp(1.2f))));
        }
    }

    private View buildToggleRow(String title, String subtitle, boolean initial, final OnBoolChange listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(COL_WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        textCol.addView(t);

        if (!TextUtils.isEmpty(subtitle)) {
            TextView sub = new TextView(this);
            sub.setText(subtitle);
            sub.setTextColor(COL_MUTED);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sLp.topMargin = dp(3);
            textCol.addView(sub, sLp);
        }
        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tcLp.rightMargin = dp(12);
        row.addView(textCol, tcLp);

        final SwitchView sw = new SwitchView(initial);
        View.OnClickListener click = new View.OnClickListener() {
            @Override public void onClick(View v) {
                tick(v);
                boolean next = !sw.checked;
                sw.setChecked(next);
                if (listener != null) listener.onChange(next);
            }
        };
        row.setOnClickListener(click);
        sw.setOnClickListener(click);
        row.addView(sw, new LinearLayout.LayoutParams(dp(58), dp(34)));
        return row;
    }

    private void styleChip(TextView tv, boolean sel) {
        tv.setTextColor(sel ? COL_BG : COL_WHITE);
        if (sel) {
            tv.setBackground(roundedBg(COL_WHITE, dp(18)));
        } else {
            tv.setBackground(roundedStrokeBg(COL_BG, COL_STROKE, dp(18), Math.max(1, dp(1))));
        }
    }

    private TextView makePill(String text, int bg, int fg, boolean stroke) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(16), 0, dp(16), 0);
        setHeavyFont(tv);
        tv.setBackground(stroke
                ? roundedStrokeBg(bg, COL_STROKE, dp(22), Math.max(1, dp(1.1f)))
                : roundedBg(bg, dp(22)));
        return tv;
    }

    private static GradientDrawable roundedBg(int color, float rad) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(rad);
        gd.setColor(color);
        return gd;
    }

    private static GradientDrawable roundedStrokeBg(int color, int strokeCol, float rad, int strokePx) {
        GradientDrawable gd = roundedBg(color, rad);
        gd.setStroke(strokePx, strokeCol);
        return gd;
    }

    private final class SwitchView extends View {
        private final Paint mTrack = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mThumb = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mRect = new RectF();
        boolean checked;

        SwitchView(boolean initial) {
            super(KaboomActivity.this);
            checked = initial;
            setClickable(true);
        }

        void setChecked(boolean c) {
            checked = c;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;
            float r = h * 0.5f;
            mRect.set(0f, 0f, w, h);
            mTrack.setColor(checked ? COL_WHITE : COL_TRACK_OFF);
            canvas.drawRoundRect(mRect, r, r, mTrack);
            float inset = 3f * mD;
            float thumbR = Math.max(2f, r - inset);
            float cx = checked ? (w - r) : r;
            mThumb.setColor(checked ? COL_BG : 0xFFDADADA);
            canvas.drawCircle(cx, r, thumbR, mThumb);
        }
    }

    private static final class SuResult {
        final boolean ok;
        final String out;
        SuResult(boolean ok, String out) {
            this.ok = ok;
            this.out = out != null ? out : "";
        }
    }

    private static SuResult execSu(String cmd, LineSink sink) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec("su");
            DataOutputStream os = new DataOutputStream(p.getOutputStream());
            os.writeBytes(cmd + "\n");
            os.writeBytes("exit\n");
            os.flush();
            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
                if (sink != null) sink.onLine(line);
            }
            int code = p.waitFor();
            return new SuResult(code == 0, sb.toString());
        } catch (Throwable t) {
            return new SuResult(false, t.toString());
        } finally {
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    private void tick(View v) {
        try { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); } catch (Throwable ignored) {}
    }

    private int dp(float v) {
        return Math.round(v * mD);
    }

    private static void setHeavyFont(TextView tv) {
        try {
            tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, 700, false));
        } catch (Throwable ignored) {
            tv.setTypeface(Typeface.DEFAULT_BOLD);
        }
    }

    private static void setMediumFont(TextView tv) {
        try {
            tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, 600, false));
        } catch (Throwable ignored) {
            tv.setTypeface(Typeface.DEFAULT_BOLD);
        }
    }
}
