package com.fourierwatch.clock.render

/**
 * The ink used for the plotted minute. Paper, grid, ink and the signal colour
 * are shared by every palette so the face keeps one visual identity; a palette
 * only changes the gradient of the minute glyph.
 */
enum class Palette(
    val key: String,
    val label: String,
    val lightStart: Int,
    val lightEnd: Int,
    val darkStart: Int,
    val darkEnd: Int,
) {
    INK(
        key = "ink",
        label = "墨",
        lightStart = 0xFF16324A.toInt(),
        lightEnd = 0xFF2E6F8E.toInt(),
        darkStart = 0xFFA9D6F5.toInt(),
        darkEnd = 0xFFD9C7FF.toInt(),
    ),
    COBALT(
        key = "cobalt",
        label = "钴",
        lightStart = 0xFF1D4ED8.toInt(),
        lightEnd = 0xFF6D28D9.toInt(),
        darkStart = 0xFF7FB4FF.toInt(),
        darkEnd = 0xFFC4B5FD.toInt(),
    ),
    VERMILION(
        key = "vermilion",
        label = "朱",
        lightStart = 0xFF9A3412.toInt(),
        lightEnd = 0xFFE8590C.toInt(),
        darkStart = 0xFFFFA07A.toInt(),
        darkEnd = 0xFFFFD08A.toInt(),
    ),
    JADE(
        key = "jade",
        label = "青",
        lightStart = 0xFF115E59.toInt(),
        lightEnd = 0xFF0E7490.toInt(),
        darkStart = 0xFF7BE0C3.toInt(),
        darkEnd = 0xFF7DD3FC.toInt(),
    );

    fun start(dark: Boolean): Int = if (dark) darkStart else lightStart
    fun end(dark: Boolean): Int = if (dark) darkEnd else lightEnd

    companion object {
        fun fromKey(key: String?): Palette = when (key) {
            "AURORA" -> COBALT
            "EMBER" -> VERMILION
            "MINT" -> JADE
            "MONO" -> INK
            else -> entries.firstOrNull { it.key == key } ?: INK
        }
    }
}

/**
 * Resolved colours for one face. Light is drafting paper; dark is pure-black
 * AOD paper, so an OLED panel lights only the grid, the ink and the pen.
 */
data class FaceTheme(
    val background: Int,
    val plate: Int,
    val gridMinor: Int,
    val gridMajor: Int,
    val axis: Int,
    val ink: Int,
    val inkMuted: Int,
    val signal: Int,
    val glyphStart: Int,
    val glyphEnd: Int,
    /**
     * The hour pen's halo while a sleeve colours the face. Null keeps the hour
     * purely in ink, as it is when nothing is playing.
     */
    val signalAlt: Int? = null,
) {
    companion object {
        fun of(palette: Palette, dark: Boolean): FaceTheme = if (dark) {
            // Pure black: this face is the always-on display, so the OLED
            // panel should light only the grid, the ink and the pen.
            FaceTheme(
                background = 0xFF000000.toInt(),
                plate = 0xFF000000.toInt(),
                gridMinor = 0xFF131C24.toInt(),
                gridMajor = 0xFF1E2A35.toInt(),
                axis = 0xFF3B4B59.toInt(),
                ink = 0xFFE9EFF4.toInt(),
                inkMuted = 0xFF7E8C99.toInt(),
                signal = 0xFFFF8A5B.toInt(),
                glyphStart = palette.darkStart,
                glyphEnd = palette.darkEnd,
            )
        } else {
            FaceTheme(
                background = 0xFFF1F4EF.toInt(),
                plate = 0xFFF9FAF7.toInt(),
                gridMinor = 0xFFE3E8E1.toInt(),
                gridMajor = 0xFFD1D8D0.toInt(),
                axis = 0xFF94A096.toInt(),
                ink = 0xFF18211D.toInt(),
                inkMuted = 0xFF64716A.toInt(),
                signal = 0xFFC2410C.toInt(),
                glyphStart = palette.lightStart,
                glyphEnd = palette.lightEnd,
            )
        }
    }
}

data class ClockStyle(
    val palette: Palette = Palette.INK,
    val showEpicycles: Boolean = true,
    val use24Hour: Boolean = true,
    val glow: Float = 1f,
    val burnInDrift: Boolean = true,
    /** Trace the hour with its Fourier series; off draws the raw outline. */
    val fourierHour: Boolean = true,
    /** Trace the minute with its Fourier series; off draws the raw outline. */
    val fourierMinute: Boolean = true,
    /** Let a playing track's sleeve colour the pen halos. */
    val coverGlow: Boolean = true,
    /** Give the current lyric line a faint halo in the sleeve's dominant colour. */
    val lyricGlow: Boolean = true,
)
