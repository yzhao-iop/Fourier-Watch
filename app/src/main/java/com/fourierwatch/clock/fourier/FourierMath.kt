package com.fourierwatch.clock.fourier

import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * One rotating vector in the epicycle chain.
 *
 * The contour point is reconstructed as:
 *   p(t) = sum(c_k * e^(i * 2*pi * k * t))
 * where c_k = re + i * im.
 */
data class Harmonic(
    val freq: Int,
    val re: Float,
    val im: Float,
    val amplitude: Float,
)

class FourierContour(
    val harmonics: List<Harmonic>,
    val path: Path,
    val length: Float,
    /** Horizontal centre in glyph units; used to draw the digits left to right. */
    val centerX: Float,
)

class FourierGlyph(
    val text: String,
    val contours: List<FourierContour>,
    /** Width in units of the normalized glyph height (height is always 1). */
    val width: Float,
)

/**
 * Turns a font outline into a set of Fourier contours.
 *
 * A glyph such as 8 has two closed contours (outer + inner). Each contour gets
 * its own epicycle chain, which is why the clock shows two pens tracing at once.
 */
object FourierGlyphFactory {

    private const val SAMPLES = 256
    private const val MAX_FREQ = 48

    fun build(char: Char, typeface: Typeface): FourierGlyph = build(char.toString(), typeface)

    fun build(text: String, typeface: Typeface): FourierGlyph {
        val paint = textPaint(typeface)
        val raw = Path()
        paint.getTextPath(text, 0, text.length, 0f, 0f, raw)
        return fromPath(raw, text)
    }

    private fun textPaint(typeface: Typeface) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = typeface
        textSize = 300f
    }

    private fun fromPath(raw: Path, text: String): FourierGlyph {
        val bounds = RectF()
        raw.computeBounds(bounds, true)
        if (bounds.width() <= 0f || bounds.height() <= 0f) {
            return FourierGlyph(text, emptyList(), 0.30f * text.length)
        }

        val height = bounds.height().coerceAtLeast(1f)
        val scale = 1f / height
        val matrix = Matrix().apply {
            setTranslate(-bounds.centerX(), -bounds.centerY())
            postScale(scale, scale)
        }
        val normalized = Path(raw).apply { transform(matrix) }
        val normalizedWidth = bounds.width() * scale

        val contours = ArrayList<FourierContour>(2)
        val measure = PathMeasure(normalized, false)
        val position = FloatArray(2)
        do {
            val length = measure.length
            if (length < 0.002f) continue

            val xs = FloatArray(SAMPLES)
            val ys = FloatArray(SAMPLES)
            for (i in 0 until SAMPLES) {
                measure.getPosTan(length * i / SAMPLES, position, null)
                xs[i] = position[0]
                ys[i] = position[1]
            }

            val contourPath = Path().apply {
                moveTo(xs[0], ys[0])
                for (i in 1 until SAMPLES) lineTo(xs[i], ys[i])
                close()
            }
            val contourBounds = RectF()
            contourPath.computeBounds(contourBounds, true)
            contours += FourierContour(
                harmonics = dft(xs, ys),
                path = contourPath,
                length = length,
                centerX = contourBounds.centerX(),
            )
        } while (measure.nextContour())

        return FourierGlyph(text, contours, normalizedWidth)
    }

    private fun dft(xs: FloatArray, ys: FloatArray): List<Harmonic> {
        val n = xs.size
        val result = ArrayList<Harmonic>(MAX_FREQ * 2 + 1)
        for (k in -MAX_FREQ..MAX_FREQ) {
            var re = 0.0
            var im = 0.0
            for (i in 0 until n) {
                val angle = -2.0 * PI * k * i / n
                val c = cos(angle)
                val s = sin(angle)
                re += xs[i] * c - ys[i] * s
                im += xs[i] * s + ys[i] * c
            }
            re /= n
            im /= n
            val amplitude = hypot(re, im).toFloat()
            if (amplitude > 1e-5f || k == 0) {
                result += Harmonic(k, re.toFloat(), im.toFloat(), amplitude)
            }
        }
        return result.sortedByDescending { it.amplitude }
    }
}
