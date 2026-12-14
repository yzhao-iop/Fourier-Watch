package com.fourierwatch.clock.settings

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import com.fourierwatch.clock.lyrics.LyricsKeys
import com.fourierwatch.clock.pomodoro.PomodoroPlan
import com.fourierwatch.clock.render.ClockStyle
import com.fourierwatch.clock.render.Palette

enum class ThemeMode(val key: String, val label: String) {
    SYSTEM("system", "跟随系统"),
    LIGHT("light", "浅色"),
    DARK("dark", "深色");

    fun resolve(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        fun fromKey(key: String?): ThemeMode =
            entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

data class ClockSettings(
    val palette: Palette = Palette.INK,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val showEpicycles: Boolean = true,
    val use24Hour: Boolean = true,
    val glow: Float = 1f,
    val burnInDrift: Boolean = true,
    val aodEnabled: Boolean = true,
    val fourierHour: Boolean = true,
    val fourierMinute: Boolean = true,
    val pomodoroFocus: Int = 25,
    val pomodoroShort: Int = 5,
    val pomodoroLong: Int = 15,
    val pomodoroAutoStart: Boolean = true,
    val lyricsEnabled: Boolean = true,
    val lyricsTranslation: Boolean = true,
    val coverGlow: Boolean = true,
    val lyricGlow: Boolean = true,
) {
    fun toStyle(): ClockStyle = ClockStyle(
        palette = palette,
        showEpicycles = showEpicycles,
        use24Hour = use24Hour,
        glow = glow,
        burnInDrift = burnInDrift,
        fourierHour = fourierHour,
        fourierMinute = fourierMinute,
        coverGlow = coverGlow,
        lyricGlow = lyricGlow,
    )

    fun toPomodoroPlan(): PomodoroPlan = PomodoroPlan(
        focusMinutes = pomodoroFocus,
        shortBreakMinutes = pomodoroShort,
        longBreakMinutes = pomodoroLong,
        autoStart = pomodoroAutoStart,
    )

    fun isDark(context: Context): Boolean {
        val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return themeMode.resolve(uiMode == Configuration.UI_MODE_NIGHT_YES)
    }

    fun save(context: Context) = save(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

    fun save(prefs: SharedPreferences) {
        prefs.edit()
            .putString(KEY_PALETTE, palette.key)
            .putString(KEY_THEME_MODE, themeMode.key)
            .putBoolean(KEY_EPICYCLES, showEpicycles)
            .putBoolean(KEY_24H, use24Hour)
            .putFloat(KEY_GLOW, glow)
            .putBoolean(KEY_DRIFT, burnInDrift)
            .putBoolean(KEY_AOD, aodEnabled)
            .putBoolean(KEY_FOURIER_HOUR, fourierHour)
            .putBoolean(KEY_FOURIER_MINUTE, fourierMinute)
            .putInt(KEY_POMODORO_FOCUS, pomodoroFocus)
            .putInt(KEY_POMODORO_SHORT, pomodoroShort)
            .putInt(KEY_POMODORO_LONG, pomodoroLong)
            .putBoolean(KEY_POMODORO_AUTO, pomodoroAutoStart)
            .putBoolean(LyricsKeys.ENABLED, lyricsEnabled)
            .putBoolean(LyricsKeys.TRANSLATION_ENABLED, lyricsTranslation)
            .putBoolean(KEY_COVER_GLOW, coverGlow)
            .putBoolean(KEY_LYRIC_GLOW, lyricGlow)
            .apply()
    }

    companion object {
        const val PREFS = "fourier_settings"
        private const val KEY_PALETTE = "palette"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_EPICYCLES = "show_epicycles"
        private const val KEY_24H = "use_24_hour"
        private const val KEY_GLOW = "glow"
        private const val KEY_DRIFT = "burn_in_drift"
        private const val KEY_AOD = "aod_enabled"
        private const val KEY_FOURIER_HOUR = "fourier_hour"
        private const val KEY_FOURIER_MINUTE = "fourier_minute"
        private const val KEY_POMODORO_FOCUS = "pomodoro_focus"
        private const val KEY_POMODORO_SHORT = "pomodoro_short"
        private const val KEY_POMODORO_LONG = "pomodoro_long"
        private const val KEY_POMODORO_AUTO = "pomodoro_auto_start"
        private const val KEY_COVER_GLOW = "cover_glow"
        private const val KEY_LYRIC_GLOW = "lyric_glow"

        fun load(context: Context): ClockSettings =
            load(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

        fun load(prefs: SharedPreferences?): ClockSettings {
            if (prefs == null) return ClockSettings()
            return ClockSettings(
                palette = Palette.fromKey(prefs.getString(KEY_PALETTE, null)),
                themeMode = ThemeMode.fromKey(prefs.getString(KEY_THEME_MODE, null)),
                showEpicycles = prefs.getBoolean(KEY_EPICYCLES, true),
                use24Hour = prefs.getBoolean(KEY_24H, true),
                glow = prefs.getFloat(KEY_GLOW, 1f),
                burnInDrift = prefs.getBoolean(KEY_DRIFT, true),
                aodEnabled = prefs.getBoolean(KEY_AOD, true),
                fourierHour = prefs.getBoolean(KEY_FOURIER_HOUR, true),
                fourierMinute = prefs.getBoolean(KEY_FOURIER_MINUTE, true),
                pomodoroFocus = prefs.getInt(KEY_POMODORO_FOCUS, 25).coerceIn(5, 90),
                pomodoroShort = prefs.getInt(KEY_POMODORO_SHORT, 5).coerceIn(1, 30),
                pomodoroLong = prefs.getInt(KEY_POMODORO_LONG, 15).coerceIn(5, 60),
                pomodoroAutoStart = prefs.getBoolean(KEY_POMODORO_AUTO, true),
                lyricsEnabled = prefs.getBoolean(LyricsKeys.ENABLED, true),
                lyricsTranslation = prefs.getBoolean(LyricsKeys.TRANSLATION_ENABLED, true),
                coverGlow = prefs.getBoolean(KEY_COVER_GLOW, true),
                lyricGlow = prefs.getBoolean(KEY_LYRIC_GLOW, true),
            )
        }
    }
}
