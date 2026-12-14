package com.fourierwatch.clock.lyrics

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Two glow colours sampled from the album sleeve: the dominant colour and a
 * second, clearly different one. While a track plays the minute pen takes the
 * dominant colour and the hour pen the second; the current lyric line borrows
 * the dominant one for a faint halo. Sampling runs once per decoded sleeve and
 * is cached by bitmap identity, so a frame never scans pixels.
 */
data class CoverGlowColors(val primary: Int, val secondary: Int)

object CoverGlow {

    private const val BUCKETS = 24
    private const val MIN_SATURATION = 0.18f
    private const val MIN_VALUE = 0.12f
    private const val MAX_VALUE = 0.97f

    private var cachedBitmap: Bitmap? = null
    private var cachedDark = false
    private var cachedColors: CoverGlowColors? = null

    @Synchronized
    fun of(bitmap: Bitmap, dark: Boolean): CoverGlowColors? {
        if (cachedBitmap === bitmap && cachedDark == dark) return cachedColors
        val colors = runCatching { sample(bitmap, dark) }.getOrNull()
        cachedBitmap = bitmap
        cachedDark = dark
        cachedColors = colors
        return colors
    }

    private fun sample(bitmap: Bitmap, dark: Boolean): CoverGlowColors? {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null
        // A sleeve is decoded at 320 px; ~48 samples across is enough to find
        // its dominant hue without walking every pixel.
        val step = max(1, min(width, height) / 48)
        val weight = FloatArray(BUCKETS)
        val red = FloatArray(BUCKETS)
        val green = FloatArray(BUCKETS)
        val blue = FloatArray(BUCKETS)
        val hsv = FloatArray(3)

        var y = step / 2
        while (y < height) {
            var x = step / 2
            while (x < width) {
                val pixel = bitmap.getPixel(x, y)
                if ((pixel ushr 24) and 0xFF >= 128) {
                    Color.colorToHSV(pixel, hsv)
                    val saturation = hsv[1]
                    val value = hsv[2]
                    if (saturation >= MIN_SATURATION && value in MIN_VALUE..MAX_VALUE) {
                        val bucket = (hsv[0] / (360f / BUCKETS)).toInt().coerceIn(0, BUCKETS - 1)
                        // Vivid, mid-bright pixels weigh most; pastels still count.
                        val w = saturation * saturation * value
                        weight[bucket] += w
                        red[bucket] += Color.red(pixel) * w
                        green[bucket] += Color.green(pixel) * w
                        blue[bucket] += Color.blue(pixel) * w
                    }
                }
                x += step
            }
            y += step
        }

        val ranked = (0 until BUCKETS)
            .filter { weight[it] > 0f }
            .sortedByDescending { weight[it] }
        if (ranked.isEmpty()) return null
        val primaryBucket = ranked.first()
        val primary = average(red, green, blue, weight, primaryBucket) ?: return null
        val secondaryBucket = ranked.drop(1).firstOrNull { hueGap(it, primaryBucket) >= 60f }
        val secondary = secondaryBucket
            ?.let { average(red, green, blue, weight, it) }
            ?: rotateHue(primary, 42f)
        return CoverGlowColors(glow(primary, dark), glow(secondary, dark))
    }

    private fun average(
        red: FloatArray,
        green: FloatArray,
        blue: FloatArray,
        weight: FloatArray,
        bucket: Int,
    ): Int? {
        val total = weight[bucket]
        if (total <= 0f) return null
        return Color.rgb(
            (red[bucket] / total).roundToInt().coerceIn(0, 255),
            (green[bucket] / total).roundToInt().coerceIn(0, 255),
            (blue[bucket] / total).roundToInt().coerceIn(0, 255),
        )
    }

    private fun hueGap(a: Int, b: Int): Float {
        val centreA = (a + 0.5f) * 360f / BUCKETS
        val centreB = (b + 0.5f) * 360f / BUCKETS
        val diff = abs(centreA - centreB)
        return min(diff, 360f - diff)
    }

    private fun rotateHue(color: Int, degrees: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[0] = (hsv[0] + degrees) % 360f
        return Color.HSVToColor(hsv)
    }

    /**
     * A glow lives on the black AOD, so a dark sleeve colour is lifted into a
     * luminous range. On paper the same hue is kept deep enough to read as an
     * ink haze rather than a highlight.
     */
    private fun glow(color: Int, dark: Boolean): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        if (dark) {
            hsv[1] = hsv[1].coerceAtLeast(0.45f)
            hsv[2] = hsv[2].coerceIn(0.62f, 0.92f)
        } else {
            hsv[1] = hsv[1].coerceAtLeast(0.55f)
            hsv[2] = hsv[2].coerceIn(0.38f, 0.60f)
        }
        return Color.HSVToColor(hsv)
    }
}
