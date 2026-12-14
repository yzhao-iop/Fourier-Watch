package com.fourierwatch.clock.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.fourierwatch.clock.fourier.Harmonic
import kotlin.math.min

/**
 * The measured furniture of the plotting sheet: grid, axes, corner ticks,
 * formula and the real harmonic spectrum. Everything here is drawn from the
 * current minute's coefficients rather than decoration.
 */
class FaceChrome {

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("serif", Typeface.ITALIC)
        textAlign = Paint.Align.LEFT
    }
    private val mono = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("monospace", Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
    }

    // The spectrum's bars depend only on the minute glyph, which changes once
    // a minute; the filtered, sorted list and its peak are kept between frames.
    private var barsSource: List<Harmonic>? = null
    private var bars: List<Harmonic> = emptyList()
    private var barsPeak = 1f

    fun drawPlot(canvas: Canvas, plot: RectF, theme: FaceTheme) {
        val radius = plot.width() * 0.012f
        fill.color = theme.plate
        canvas.drawRoundRect(plot, radius, radius, fill)

        val cell = min(plot.width(), plot.height()) / 8f
        val cx = plot.centerX()
        val cy = plot.centerY()

        stroke.shader = null
        stroke.strokeWidth = 1f
        for (i in 1..7) {
            if (i == 4) continue
            stroke.color = if (i % 2 == 0) theme.gridMajor else theme.gridMinor
            val x = plot.left + cell * i
            val y = plot.top + cell * i
            canvas.drawLine(x, plot.top + cell * 0.25f, x, plot.bottom - cell * 0.25f, stroke)
            canvas.drawLine(plot.left + cell * 0.25f, y, plot.right - cell * 0.25f, y, stroke)
        }

        stroke.color = theme.axis
        stroke.strokeWidth = 1.6f
        canvas.drawLine(plot.left + cell * 0.25f, cy, plot.right - cell * 0.25f, cy, stroke)
        canvas.drawLine(cx, plot.top + cell * 0.25f, cx, plot.bottom - cell * 0.25f, stroke)

        stroke.color = theme.axis
        stroke.alpha = 120
        stroke.strokeWidth = 1.4f
        canvas.drawRoundRect(plot, radius, radius, stroke)
        stroke.alpha = 255

        // Axis ticks, one per grid cell.
        stroke.strokeWidth = 1.2f
        for (i in 0..8) {
            val x = plot.left + cell * i
            val y = plot.top + cell * i
            if (i != 4) {
                canvas.drawLine(x, cy - cell * 0.06f, x, cy + cell * 0.06f, stroke)
                canvas.drawLine(cx - cell * 0.06f, y, cx + cell * 0.06f, y, stroke)
            }
        }

        // Corner registration marks.
        stroke.color = theme.axis
        stroke.strokeWidth = 1.4f
        val arm = cell * 0.20f
        val inset = cell * 0.16f
        val l = plot.left + inset
        val t = plot.top + inset
        val r = plot.right - inset
        val b = plot.bottom - inset
        canvas.drawLine(l, t, l + arm, t, stroke)
        canvas.drawLine(l, t, l, t + arm, stroke)
        canvas.drawLine(r, t, r - arm, t, stroke)
        canvas.drawLine(r, t, r, t + arm, stroke)
        canvas.drawLine(l, b, l + arm, b, stroke)
        canvas.drawLine(l, b, l, b - arm, stroke)
        canvas.drawLine(r, b, r - arm, b, stroke)
        canvas.drawLine(r, b, r, b - arm, stroke)

        text.textAlign = Paint.Align.LEFT
        text.textSize = cell * 0.20f
        text.color = theme.inkMuted
        text.alpha = 190
        canvas.drawText("Im", cx + cell * 0.12f, plot.top + cell * 0.34f, text)
        text.textAlign = Paint.Align.RIGHT
        canvas.drawText("Re", plot.right - cell * 0.12f, cy + cell * 0.30f, text)
        text.textAlign = Paint.Align.LEFT
        text.alpha = 255
    }

    fun drawFormula(canvas: Canvas, left: Float, baseline: Float, right: Float, theme: FaceTheme, size: Float) {
        drawFormulaLine(canvas, left, baseline, theme, size)
        mono.textSize = size * 0.50f
        mono.textAlign = Paint.Align.RIGHT
        mono.color = theme.inkMuted
        canvas.drawText("|k| ≤ 48", right, baseline, mono)
        mono.textAlign = Paint.Align.LEFT
    }

    /** The equation alone, left-aligned, for a margin too narrow to end it with the range. */
    fun drawFormulaLine(canvas: Canvas, left: Float, baseline: Float, theme: FaceTheme, size: Float) {
        text.textAlign = Paint.Align.LEFT
        text.textSize = size
        text.color = theme.ink
        text.alpha = 235

        var x = left
        val head = "z(t) = Σ c"
        canvas.drawText(head, x, baseline, text)
        x += text.measureText(head)

        text.textSize = size * 0.62f
        text.color = theme.inkMuted
        canvas.drawText("k", x, baseline + size * 0.17f, text)
        x += text.measureText("k")

        text.textSize = size
        text.color = theme.ink
        val gap = " e"
        canvas.drawText(gap, x, baseline, text)
        x += text.measureText(gap)

        text.textSize = size * 0.62f
        text.color = theme.inkMuted
        canvas.drawText("i2πkt", x, baseline - size * 0.28f, text)
    }

    /** The harmonic range as a muted monospace note under the equation. */
    fun drawRange(canvas: Canvas, left: Float, baseline: Float, theme: FaceTheme, size: Float) {
        mono.textSize = size
        mono.textAlign = Paint.Align.LEFT
        mono.color = theme.inkMuted
        mono.alpha = 200
        canvas.drawText("|k| ≤ 48", left, baseline, mono)
        mono.alpha = 255
    }

    fun drawShortFormula(canvas: Canvas, left: Float, baseline: Float, theme: FaceTheme, size: Float) {
        text.textAlign = Paint.Align.LEFT
        text.textSize = size
        text.color = theme.inkMuted
        text.alpha = 220

        var x = left
        val head = "Σ c"
        canvas.drawText(head, x, baseline, text)
        x += text.measureText(head)
        text.textSize = size * 0.62f
        canvas.drawText("k", x, baseline + size * 0.16f, text)
        x += text.measureText("k")
        text.textSize = size
        canvas.drawText(" e", x, baseline, text)
        x += text.measureText(" e")
        text.textSize = size * 0.62f
        canvas.drawText("i2πkt", x, baseline - size * 0.26f, text)
        text.alpha = 255
    }

    /** Width of the short formula exactly as [drawShortFormula] lays it out. */
    fun shortFormulaWidth(size: Float): Float {
        text.textAlign = Paint.Align.LEFT
        text.textSize = size
        var width = text.measureText("Σ c")
        text.textSize = size * 0.62f
        width += text.measureText("k")
        text.textSize = size
        width += text.measureText(" e")
        text.textSize = size * 0.62f
        width += text.measureText("i2πkt")
        return width
    }

    fun drawSpectrum(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        harmonics: List<Harmonic>,
        theme: FaceTheme,
        labelSize: Float = (bottom - top) * 0.24f,
        grid: Boolean = false,
    ) {
        val bars = barsFor(harmonics)
        if (bars.isEmpty()) return
        val peak = barsPeak
        val slot = (right - left) / 48f
        val barWidth = slot * 0.56f
        val height = bottom - top

        if (grid) {
            stroke.shader = null
            stroke.color = theme.axis
            stroke.alpha = 36
            stroke.strokeWidth = 1f
            for (i in 1..3) {
                val y = bottom - height * i / 4f
                canvas.drawLine(left, y, right, y, stroke)
            }
            stroke.alpha = 255
        }

        for (h in bars) {
            val level = (h.amplitude / peak).coerceIn(0f, 1f)
            val barHeight = (height * level).coerceAtLeast(1.2f)
            fill.color = if (h.amplitude >= peak * 0.999f) theme.signal else theme.axis
            fill.alpha = if (h.amplitude >= peak * 0.999f) 235 else 195
            val x = left + slot * (h.freq - 1) + (slot - barWidth) / 2f
            canvas.drawRect(x, bottom - barHeight, x + barWidth, bottom, fill)
        }
        fill.alpha = 255

        stroke.shader = null
        stroke.color = theme.axis
        stroke.alpha = 120
        stroke.strokeWidth = 1f
        canvas.drawLine(left, bottom, right, bottom, stroke)
        stroke.alpha = 255

        text.textAlign = Paint.Align.LEFT
        text.textSize = labelSize
        text.color = theme.inkMuted
        text.alpha = 200
        val labelBaseline = top - labelSize * 0.75f
        var lx = left
        canvas.drawText("|c", lx, labelBaseline, text)
        lx += text.measureText("|c")
        text.textSize = labelSize * 0.66f
        canvas.drawText("k", lx, labelBaseline + text.textSize * 0.55f, text)
        lx += text.measureText("k")
        text.textSize = labelSize
        canvas.drawText("|", lx, labelBaseline, text)

        mono.textSize = labelSize
        mono.textAlign = Paint.Align.RIGHT
        mono.color = theme.inkMuted
        mono.alpha = 190
        canvas.drawText("k", right, bottom + labelSize * 0.95f, mono)
        mono.textAlign = Paint.Align.LEFT
        mono.alpha = 255
        text.alpha = 255
    }

    /** The positive harmonics, ordered by frequency, rebuilt only when the glyph changes. */
    private fun barsFor(harmonics: List<Harmonic>): List<Harmonic> {
        if (harmonics === barsSource) return bars
        bars = harmonics.filter { it.freq in 1..48 }.sortedBy { it.freq }
        barsPeak = bars.maxOfOrNull { it.amplitude }?.coerceAtLeast(1e-5f) ?: 1e-5f
        barsSource = harmonics
        return bars
    }
}
