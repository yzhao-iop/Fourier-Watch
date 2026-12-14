package com.fourierwatch.clock.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.SizeF
import android.widget.RemoteViews
import com.fourierwatch.clock.MainActivity
import com.fourierwatch.clock.R
import com.fourierwatch.clock.render.ClockStyle
import com.fourierwatch.clock.render.FaceTheme
import com.fourierwatch.clock.render.FourierClockRenderer
import com.fourierwatch.clock.settings.ClockSettings
import java.time.LocalDateTime
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Draws the compact Fourier clock into a widget bitmap and pushes it through
 * RemoteViews. Bitmaps are capped in pixel count so the binder transaction
 * stays well below the 1 MB RemoteViews limit.
 */
object WidgetRenderer {

    private const val TAG = "FourierWidget"
    private const val MAX_PIXELS = 170_000
    private const val MAX_VARIANTS = 4
    private const val DEFAULT_WIDTH_DP = 250
    private const val DEFAULT_HEIGHT_DP = 110
    private const val MIN_WIDTH_DP = 150
    private const val MIN_HEIGHT_DP = 64

    private val renderers = HashMap<Int, FourierClockRenderer>()
    private val surfaces = HashMap<SurfaceKey, Bitmap>()

    private data class SurfaceKey(val id: Int, val width: Int, val height: Int)

    @Synchronized
    fun updateAll(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(
            ComponentName(context, FourierWidgetProvider::class.java),
        )
        update(context, manager, ids)
    }

    @Synchronized
    fun updateIds(context: Context, ids: IntArray) {
        update(context, AppWidgetManager.getInstance(context), ids)
    }

    private fun update(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty()) return
        val settings = ClockSettings.load(context)
        val clockStyle = settings.toStyle()
        val dark = settings.isDark(context)
        val theme = FaceTheme.of(settings.palette, dark)
        val time = LocalDateTime.now()
        val nowMs = System.currentTimeMillis()
        val density = context.resources.displayMetrics.density

        for (id in ids) {
            val options = manager.getAppWidgetOptions(id)
            val sizes = widgetSizes(options)
            val dpSizes: List<Pair<Float, Float>> = when {
                sizes.size >= 2 -> sizes.map { it.width to it.height }
                sizes.size == 1 -> listOf(sizes.first().width to sizes.first().height)
                else -> listOf(fallbackSize(options))
            }
            val pixelSizes = dpSizes.map { (widthDp, heightDp) ->
                pixelSize(widthDp, heightDp, density)
            }
            pruneSurfaces(id, pixelSizes.toSet())
            val variants = pixelSizes.map { (widthPx, heightPx) ->
                renderView(context, id, widthPx, heightPx, time, nowMs, clockStyle, theme, dark)
            }
            val views = if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && variants.size >= 2
            ) {
                // Android 12+ hosts advertise every size the span can take;
                // hand them one layout per size. The host picks the one that
                // fits the view it actually laid out and re-picks on rotation
                // or resize, so neither the bitmap nor this process's
                // orientation has to guess the host's layout.
                val bySize = LinkedHashMap<SizeF, RemoteViews>()
                sizes.forEachIndexed { index, size -> bySize[size] = variants[index] }
                RemoteViews(bySize)
            } else {
                variants.first()
            }
            if (Log.isLoggable(TAG, Log.DEBUG)) {
                val described = sizes.joinToString { size -> "${size.width}x${size.height}" }
                Log.d(TAG, "sizes=[$described] variants=${pixelSizes.size}")
            }
            manager.updateAppWidget(id, views)
        }
    }

    private fun renderView(
        context: Context,
        id: Int,
        widthPx: Int,
        heightPx: Int,
        time: LocalDateTime,
        nowMs: Long,
        clockStyle: ClockStyle,
        theme: FaceTheme,
        dark: Boolean,
    ): RemoteViews {
        val bitmap = surfaceFor(id, widthPx, heightPx)
        bitmap.eraseColor(Color.TRANSPARENT)
        val canvas = Canvas(bitmap)

        val radius = min(widthPx, heightPx) * 0.14f
        val rect = RectF(0.75f, 0.75f, widthPx - 0.75f, heightPx - 0.75f)
        val card = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = theme.background
        }
        canvas.drawRoundRect(rect, radius, radius, card)

        val clip = Path().apply {
            addRoundRect(rect, radius, radius, Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(clip)
        renderers.getOrPut(id) { FourierClockRenderer(context) }.draw(
            canvas = canvas,
            width = widthPx.toFloat(),
            height = heightPx.toFloat(),
            time = time,
            style = clockStyle,
            nowMs = nowMs,
            compact = true,
            dark = dark,
            animate = false,
        )
        canvas.restore()

        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.4f
            color = theme.axis
            alpha = 190
        }
        canvas.drawRoundRect(rect, radius, radius, edge)

        val views = RemoteViews(context.packageName, R.layout.widget_fourier)
        views.setImageViewBitmap(R.id.widget_image, bitmap)
        views.setOnClickPendingIntent(R.id.widget_image, openApp(context))
        return views
    }

    /**
     * The distinct sizes the host advertises for this widget (API 31+). The
     * launcher lists the span's portrait and landscape sizes, each once per
     * supported rotation, so duplicates are collapsed here.
     */
    @Suppress("DEPRECATION")
    private fun widgetSizes(options: Bundle): List<SizeF> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return emptyList()
        val all = options.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
            ?: return emptyList()
        val distinct = all.distinctBy { it.width.toInt() to it.height.toInt() }
        if (distinct.size <= MAX_VARIANTS) return distinct
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "dropping ${distinct.size - MAX_VARIANTS} advertised sizes")
        }
        return distinct.sortedByDescending { it.width.toDouble() * it.height }.take(MAX_VARIANTS)
    }

    /** Pre-12 hosts advertise only the min/max box the widget fits in. */
    private fun fallbackSize(options: Bundle): Pair<Float, Float> {
        val width = max(
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, DEFAULT_WIDTH_DP),
            MIN_WIDTH_DP,
        ).toFloat()
        val height = max(
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, DEFAULT_HEIGHT_DP),
            MIN_HEIGHT_DP,
        ).toFloat()
        return width to height
    }

    /** The bitmap size for one advertised size, capped by pixel count. */
    private fun pixelSize(widthDp: Float, heightDp: Float, density: Float): Pair<Int, Int> {
        var widthPx = (widthDp * density).toInt().coerceAtLeast(1)
        var heightPx = (heightDp * density).toInt().coerceAtLeast(1)
        val pixels = widthPx.toLong() * heightPx
        if (pixels > MAX_PIXELS) {
            val scale = sqrt(MAX_PIXELS.toDouble() / pixels).toFloat()
            widthPx = (widthPx * scale).toInt().coerceAtLeast(1)
            heightPx = (heightPx * scale).toInt().coerceAtLeast(1)
        }
        return widthPx to heightPx
    }

    private fun surfaceFor(id: Int, width: Int, height: Int): Bitmap {
        val key = SurfaceKey(id, width, height)
        surfaces[key]?.let { return it }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        surfaces[key] = bitmap
        return bitmap
    }

    private fun pruneSurfaces(id: Int, keep: Set<Pair<Int, Int>>) {
        val stale = surfaces.keys.filter { key ->
            key.id == id && (key.width to key.height) !in keep
        }
        for (key in stale) surfaces.remove(key)?.recycle()
    }

    private fun openApp(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    @Synchronized
    fun forget(ids: IntArray) {
        for (id in ids) {
            renderers.remove(id)
            val stale = surfaces.keys.filter { it.id == id }
            for (key in stale) surfaces.remove(key)?.recycle()
        }
    }

    @Synchronized
    fun clear() {
        renderers.clear()
        surfaces.values.forEach { it.recycle() }
        surfaces.clear()
    }
}
