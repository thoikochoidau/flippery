package com.yungbae.coversplit;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Live Top 3 Crypto (BTC, ETH, SOL) + Fear & Greed Index fetcher and RemoteViews renderer
 * for both 1x1 and 2x1 Lockscreen / Cover Screen / Home Screen widgets.
 */
public final class CryptoWidgetUpdater {
    public static final String ACTION_REFRESH = "com.yungbae.coversplit.ACTION_CRYPTO_REFRESH";

    private static final String PREFS = "coversplit_crypto_cache";
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();

    private static final int COLOR_GREEN = 0xFF30D158;
    private static final int COLOR_RED = 0xFFFF453A;
    private static final int COLOR_ORANGE = 0xFFFF9F0A;
    private static final int COLOR_YELLOW = 0xFFFFD60A;
    private static final int COLOR_EX_GREEN = 0xFF00E676;

    static final class Snapshot {
        double btcPrice, btcChg;
        double ethPrice, ethChg;
        double solPrice, solChg;
        int fgValue;
        String fgLabel;
        String updatedTime;
        boolean hasCrypto;
        boolean hasFg;
    }

    public static void renderCachedAndRefresh(final Context ctx, final android.content.BroadcastReceiver.PendingResult pr) {
        if (ctx == null) {
            if (pr != null) try { pr.finish(); } catch (Throwable ignored) {}
            return;
        }
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        // 1. Immediately push cached snapshot so widgets never look blank
        try {
            Snapshot cached = loadCache(appCtx);
            pushToAllWidgets(appCtx, cached);
        } catch (Throwable ignored) {
        }

        // 2. Fetch fresh live prices + Fear & Greed on background thread
        EXEC.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Snapshot snap = loadCache(appCtx);
                    boolean updated = false;
                    if (fetchBinanceTop3(snap) || fetchCoinGeckoTop3(snap)) {
                        snap.hasCrypto = true;
                        updated = true;
                    }
                    if (fetchFearAndGreed(snap)) {
                        snap.hasFg = true;
                        updated = true;
                    }
                    if (updated) {
                        snap.updatedTime = new SimpleDateFormat("HH:mm", Locale.US).format(new Date());
                        saveCache(appCtx, snap);
                    }
                    pushToAllWidgets(appCtx, snap);
                } catch (Throwable ignored) {
                } finally {
                    if (pr != null) {
                        try { pr.finish(); } catch (Throwable ignored) {}
                    }
                }
            }
        });
    }

    private static String httpGet(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "CoverSplitWidget/1.0");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line);
            }
            br.close();
            return sb.toString();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    private static boolean fetchBinanceTop3(Snapshot snap) {
        String body = httpGet("https://api.binance.com/api/v3/ticker/24hr?symbols=%5B%22BTCUSDT%22,%22ETHUSDT%22,%22SOLUSDT%22%5D");
        if (body == null || body.isEmpty()) return false;
        try {
            JSONArray arr = new JSONArray(body);
            int hits = 0;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String sym = o.optString("symbol", "");
                double price = Double.parseDouble(o.optString("lastPrice", "0"));
                double chg = Double.parseDouble(o.optString("priceChangePercent", "0"));
                if ("BTCUSDT".equals(sym)) {
                    snap.btcPrice = price;
                    snap.btcChg = chg;
                    hits++;
                } else if ("ETHUSDT".equals(sym)) {
                    snap.ethPrice = price;
                    snap.ethChg = chg;
                    hits++;
                } else if ("SOLUSDT".equals(sym)) {
                    snap.solPrice = price;
                    snap.solChg = chg;
                    hits++;
                }
            }
            return hits >= 3;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean fetchCoinGeckoTop3(Snapshot snap) {
        String body = httpGet("https://api.coingecko.com/api/v3/simple/price?ids=bitcoin,ethereum,solana&vs_currencies=usd&include_24hr_change=true");
        if (body == null || body.isEmpty()) return false;
        try {
            JSONObject root = new JSONObject(body);
            JSONObject btc = root.optJSONObject("bitcoin");
            JSONObject eth = root.optJSONObject("ethereum");
            JSONObject sol = root.optJSONObject("solana");
            if (btc == null || eth == null || sol == null) return false;
            snap.btcPrice = btc.optDouble("usd", 0.0);
            snap.btcChg = btc.optDouble("usd_24h_change", 0.0);
            snap.ethPrice = eth.optDouble("usd", 0.0);
            snap.ethChg = eth.optDouble("usd_24h_change", 0.0);
            snap.solPrice = sol.optDouble("usd", 0.0);
            snap.solChg = sol.optDouble("usd_24h_change", 0.0);
            return snap.btcPrice > 0.0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean fetchFearAndGreed(Snapshot snap) {
        String body = httpGet("https://api.alternative.me/fng/?limit=1");
        if (body == null || body.isEmpty()) return false;
        try {
            JSONObject root = new JSONObject(body);
            JSONArray data = root.optJSONArray("data");
            if (data == null || data.length() == 0) return false;
            JSONObject item = data.getJSONObject(0);
            snap.fgValue = Integer.parseInt(item.optString("value", "50"));
            snap.fgLabel = item.optString("value_classification", "Neutral");
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Snapshot loadCache(Context ctx) {
        Snapshot s = new Snapshot();
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        s.hasCrypto = sp.getBoolean("hasCrypto", false);
        s.btcPrice = Double.longBitsToDouble(sp.getLong("btcPrice", Double.doubleToLongBits(0.0)));
        s.btcChg = Double.longBitsToDouble(sp.getLong("btcChg", Double.doubleToLongBits(0.0)));
        s.ethPrice = Double.longBitsToDouble(sp.getLong("ethPrice", Double.doubleToLongBits(0.0)));
        s.ethChg = Double.longBitsToDouble(sp.getLong("ethChg", Double.doubleToLongBits(0.0)));
        s.solPrice = Double.longBitsToDouble(sp.getLong("solPrice", Double.doubleToLongBits(0.0)));
        s.solChg = Double.longBitsToDouble(sp.getLong("solChg", Double.doubleToLongBits(0.0)));
        s.hasFg = sp.getBoolean("hasFg", false);
        s.fgValue = sp.getInt("fgValue", 50);
        s.fgLabel = sp.getString("fgLabel", "Neutral");
        s.updatedTime = sp.getString("updatedTime", "--:--");
        return s;
    }

    private static void saveCache(Context ctx, Snapshot s) {
        SharedPreferences.Editor ed = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        ed.putBoolean("hasCrypto", s.hasCrypto);
        ed.putLong("btcPrice", Double.doubleToLongBits(s.btcPrice));
        ed.putLong("btcChg", Double.doubleToLongBits(s.btcChg));
        ed.putLong("ethPrice", Double.doubleToLongBits(s.ethPrice));
        ed.putLong("ethChg", Double.doubleToLongBits(s.ethChg));
        ed.putLong("solPrice", Double.doubleToLongBits(s.solPrice));
        ed.putLong("solChg", Double.doubleToLongBits(s.solChg));
        ed.putBoolean("hasFg", s.hasFg);
        ed.putInt("fgValue", s.fgValue);
        ed.putString("fgLabel", s.fgLabel != null ? s.fgLabel : "Neutral");
        ed.putString("updatedTime", s.updatedTime != null ? s.updatedTime : "--:--");
        ed.apply();
    }

    private static int fgColor(int val) {
        if (val <= 25) return COLOR_RED;
        if (val <= 45) return COLOR_ORANGE;
        if (val <= 55) return COLOR_YELLOW;
        if (val <= 75) return COLOR_GREEN;
        return COLOR_EX_GREEN;
    }

    private static String shortFgLabel(String label) {
        if (label == null || label.isEmpty()) return "Neutral";
        if ("Extreme Fear".equalsIgnoreCase(label)) return "Ex.Fear";
        if ("Extreme Greed".equalsIgnoreCase(label)) return "Ex.Greed";
        return label;
    }

    private static String formatCompactPrice(double p) {
        if (p <= 0.0) return "--";
        if (p >= 10000.0) return String.format(Locale.US, "%.1fK", p / 1000.0);
        if (p >= 1000.0) return String.format(Locale.US, "%.2fK", p / 1000.0);
        if (p >= 100.0) return String.format(Locale.US, "%.0f", p);
        return String.format(Locale.US, "%.1f", p);
    }

    private static String formatWidePrice(double p) {
        if (p <= 0.0) return "--";
        if (p >= 10000.0) return String.format(Locale.US, "$%.1fK", p / 1000.0);
        if (p >= 1000.0) return String.format(Locale.US, "$%,.0f", p);
        if (p >= 10.0) return String.format(Locale.US, "$%.1f", p);
        return String.format(Locale.US, "$%.2f", p);
    }

    private static String formatChgCompact(double c) {
        return String.format(Locale.US, "%+.0f%%", c);
    }

    private static String formatChgWide(double c) {
        return String.format(Locale.US, "%+.1f%%", c);
    }

    private static int idOf(Resources res, String pkg, String type, String name) {
        return res.getIdentifier(name, type, pkg);
    }

    private static PendingIntent refreshPi(Context ctx, Class<?> providerCls, int reqCode) {
        Intent i = new Intent(ctx, providerCls);
        i.setAction(ACTION_REFRESH);
        return PendingIntent.getBroadcast(
                ctx, reqCode, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static void pushToAllWidgets(Context ctx, Snapshot s) {
        AppWidgetManager awm = AppWidgetManager.getInstance(ctx);
        if (awm == null) return;
        Resources res = ctx.getResources();
        String pkg = ctx.getPackageName();

        // 1x1 widgets
        ComponentName cn1 = new ComponentName(ctx, CryptoMini1x1WidgetProvider.class);
        int[] ids1 = awm.getAppWidgetIds(cn1);
        if (ids1 != null && ids1.length > 0) {
            int layout1 = idOf(res, pkg, "layout", "widget_crypto_1x1");
            if (layout1 != 0) {
                RemoteViews rv = new RemoteViews(pkg, layout1);
                bindCommon(rv, res, pkg, s, true);
                int fgValId = idOf(res, pkg, "id", "fg_value");
                if (fgValId != 0) {
                    String txt = s.hasFg ? (s.fgValue + " " + shortFgLabel(s.fgLabel)) : "--";
                    rv.setTextViewText(fgValId, txt);
                    rv.setTextColor(fgValId, s.hasFg ? fgColor(s.fgValue) : 0xCCFFFFFF);
                }
                int rootId = idOf(res, pkg, "id", "crypto_root");
                if (rootId != 0) {
                    rv.setOnClickPendingIntent(rootId, refreshPi(ctx, CryptoMini1x1WidgetProvider.class, 4101));
                }
                awm.updateAppWidget(ids1, rv);
            }
        }

        // 2x1 widgets
        ComponentName cn2 = new ComponentName(ctx, CryptoMini2x1WidgetProvider.class);
        int[] ids2 = awm.getAppWidgetIds(cn2);
        if (ids2 != null && ids2.length > 0) {
            int layout2 = idOf(res, pkg, "layout", "widget_crypto_2x1");
            if (layout2 != 0) {
                RemoteViews rv = new RemoteViews(pkg, layout2);
                bindCommon(rv, res, pkg, s, false);
                int fgCol = s.hasFg ? fgColor(s.fgValue) : 0xCCFFFFFF;
                int scoreId = idOf(res, pkg, "id", "fg_score");
                int stateId = idOf(res, pkg, "id", "fg_state");
                int timeId = idOf(res, pkg, "id", "fg_time");
                if (scoreId != 0) {
                    rv.setTextViewText(scoreId, s.hasFg ? String.valueOf(s.fgValue) : "--");
                    rv.setTextColor(scoreId, fgCol);
                }
                if (stateId != 0) {
                    rv.setTextViewText(stateId, s.hasFg ? shortFgLabel(s.fgLabel) : "Loading");
                    rv.setTextColor(stateId, fgCol);
                }
                if (timeId != 0) {
                    rv.setTextViewText(timeId, s.updatedTime != null ? s.updatedTime : "--:--");
                }
                int rootId = idOf(res, pkg, "id", "crypto_root");
                if (rootId != 0) {
                    rv.setOnClickPendingIntent(rootId, refreshPi(ctx, CryptoMini2x1WidgetProvider.class, 4102));
                }
                awm.updateAppWidget(ids2, rv);
            }
        }
    }

    private static void bindCommon(RemoteViews rv, Resources res, String pkg, Snapshot s, boolean compact) {
        bindRow(rv, res, pkg, "c1", s.hasCrypto, s.btcPrice, s.btcChg, compact);
        bindRow(rv, res, pkg, "c2", s.hasCrypto, s.ethPrice, s.ethChg, compact);
        bindRow(rv, res, pkg, "c3", s.hasCrypto, s.solPrice, s.solChg, compact);
    }

    private static void bindRow(RemoteViews rv, Resources res, String pkg, String prefix,
                                boolean ok, double price, double chg, boolean compact) {
        int pId = idOf(res, pkg, "id", prefix + "_price");
        int cId = idOf(res, pkg, "id", prefix + "_chg");
        if (pId != 0) {
            rv.setTextViewText(pId, ok ? (compact ? formatCompactPrice(price) : formatWidePrice(price)) : "--");
        }
        if (cId != 0) {
            rv.setTextViewText(cId, ok ? (compact ? formatChgCompact(chg) : formatChgWide(chg)) : "--");
            rv.setTextColor(cId, !ok ? 0x99FFFFFF : (chg >= 0.0 ? COLOR_GREEN : COLOR_RED));
        }
    }
}
