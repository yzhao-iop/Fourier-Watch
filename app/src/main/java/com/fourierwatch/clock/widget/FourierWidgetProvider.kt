package com.fourierwatch.clock.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context

class FourierWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        WidgetRenderer.updateIds(context, appWidgetIds)
        WidgetService.start(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle,
    ) {
        WidgetRenderer.updateIds(context, intArrayOf(appWidgetId))
    }

    override fun onEnabled(context: Context) {
        WidgetService.start(context)
    }

    override fun onDisabled(context: Context) {
        WidgetService.stop(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        WidgetRenderer.forget(appWidgetIds)
        if (!WidgetService.hasWidgets(context)) {
            WidgetService.stop(context)
        }
    }
}
