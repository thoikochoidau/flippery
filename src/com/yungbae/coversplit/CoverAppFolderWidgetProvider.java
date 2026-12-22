package com.yungbae.coversplit;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.widget.RemoteViews;

/**
 * Samsung Cover Screen AppWidgetProvider for CoverSplit Apps.
 *
 * Declares a real sub_screen Cover Widget so users can add/position "CoverSplit Apps"
 * directly in Cover Screen -> Widgets (e.g. swipe left from the main Cover Home clock).
 * When hosted inside SystemUI's SubLauncherWindow, CoverAppFolderWidget replaces the
 * static placeholder with our native 60fps in-process OLED Monochrome App Folder UI.
 */
public class CoverAppFolderWidgetProvider extends AppWidgetProvider {

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        if (context == null || appWidgetManager == null || appWidgetIds == null) return;
        int layoutId = context.getResources().getIdentifier(
                "cover_app_folder_placeholder", "layout", context.getPackageName());
        if (layoutId == 0) return;
        for (int id : appWidgetIds) {
            try {
                RemoteViews rv = new RemoteViews(context.getPackageName(), layoutId);
                appWidgetManager.updateAppWidget(id, rv);
            } catch (Throwable ignored) {
            }
        }
    }
}
