package com.fourierwatch.clock.pomodoro

import android.content.Context
import android.content.SharedPreferences
import com.fourierwatch.clock.settings.ClockSettings

/** Which stretch of the pomodoro cycle is on the clock. */
enum class PomodoroPhase { IDLE, FOCUS, SHORT_BREAK, LONG_BREAK }

/** The durations and cadence a pomodoro run uses. */
data class PomodoroPlan(
    val focusMinutes: Int = 25,
    val shortBreakMinutes: Int = 5,
    val longBreakMinutes: Int = 15,
    val sessionsPerSet: Int = 4,
    val autoStart: Boolean = true,
) {
    fun durationMs(phase: PomodoroPhase): Long = when (phase) {
        PomodoroPhase.FOCUS -> focusMinutes * 60_000L
        PomodoroPhase.SHORT_BREAK -> shortBreakMinutes * 60_000L
        PomodoroPhase.LONG_BREAK -> longBreakMinutes * 60_000L
        PomodoroPhase.IDLE -> 0L
    }
}

/**
 * A snapshot of the running cycle. While [running] the remaining time is
 * derived from [endsAt]; while paused it is held in [remainingMs]. [totalMs]
 * is the full length of the current phase, used for the progress rule.
 */
data class PomodoroState(
    val phase: PomodoroPhase = PomodoroPhase.IDLE,
    val running: Boolean = false,
    val endsAt: Long = 0L,
    val remainingMs: Long = 0L,
    val totalMs: Long = 0L,
    val completedFocus: Int = 0,
) {
    fun remainingAt(now: Long): Long =
        if (running) (endsAt - now).coerceAtLeast(0L) else remainingMs
}

/**
 * Persists the pomodoro cycle in the same preferences file as the clock
 * settings, so the AOD process can read it through the libxposed remote
 * preferences bridge. All transitions are synchronized: the alarm receiver and
 * the in-app ticker can both call [tick] without double-advancing a phase.
 */
object PomodoroStore {

    private const val KEY_PHASE = "pomodoro_phase"
    private const val KEY_RUNNING = "pomodoro_running"
    private const val KEY_ENDS_AT = "pomodoro_ends_at"
    private const val KEY_REMAINING = "pomodoro_remaining"
    private const val KEY_TOTAL = "pomodoro_total"
    private const val KEY_COMPLETED = "pomodoro_completed"

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(ClockSettings.PREFS, Context.MODE_PRIVATE)

    fun read(prefs: SharedPreferences?): PomodoroState {
        if (prefs == null) return PomodoroState()
        val phase = when (prefs.getString(KEY_PHASE, null)) {
            "focus" -> PomodoroPhase.FOCUS
            "short" -> PomodoroPhase.SHORT_BREAK
            "long" -> PomodoroPhase.LONG_BREAK
            else -> PomodoroPhase.IDLE
        }
        return PomodoroState(
            phase = phase,
            running = prefs.getBoolean(KEY_RUNNING, false),
            endsAt = prefs.getLong(KEY_ENDS_AT, 0L),
            remainingMs = prefs.getLong(KEY_REMAINING, 0L),
            totalMs = prefs.getLong(KEY_TOTAL, 0L),
            completedFocus = prefs.getInt(KEY_COMPLETED, 0),
        )
    }

    private fun write(prefs: SharedPreferences, state: PomodoroState) {
        // apply() keeps the fsync off the caller's thread: the UI ticker, the
        // alarm receiver and the AOD bridge all write through here.
        prefs.edit()
            .putString(KEY_PHASE, phaseKey(state.phase))
            .putBoolean(KEY_RUNNING, state.running)
            .putLong(KEY_ENDS_AT, state.endsAt)
            .putLong(KEY_REMAINING, state.remainingMs)
            .putLong(KEY_TOTAL, state.totalMs)
            .putInt(KEY_COMPLETED, state.completedFocus)
            .apply()
    }

    private fun phaseKey(phase: PomodoroPhase): String = when (phase) {
        PomodoroPhase.FOCUS -> "focus"
        PomodoroPhase.SHORT_BREAK -> "short"
        PomodoroPhase.LONG_BREAK -> "long"
        PomodoroPhase.IDLE -> "idle"
    }

    /** Starts a new focus, or resumes a paused phase where it stopped. */
    @Synchronized
    fun start(prefs: SharedPreferences, plan: PomodoroPlan, now: Long): PomodoroState {
        val current = read(prefs)
        if (current.phase != PomodoroPhase.IDLE && current.running) return current
        val next = when {
            current.phase == PomodoroPhase.IDLE -> freshFocus(plan, now)
            current.remainingMs > 0L ->
                current.copy(running = true, endsAt = now + current.remainingMs)
            else -> {
                // The pause landed exactly when the phase ran out. Starting
                // again means taking the next phase, so the finished focus
                // still counts instead of being dropped by a fresh cycle.
                val advanced = advance(current, plan, now)
                advanced.copy(running = true, endsAt = now + advanced.totalMs, remainingMs = 0L)
            }
        }
        write(prefs, next)
        return next
    }

    private fun freshFocus(plan: PomodoroPlan, now: Long): PomodoroState {
        val total = plan.durationMs(PomodoroPhase.FOCUS)
        return PomodoroState(
            phase = PomodoroPhase.FOCUS,
            running = true,
            endsAt = now + total,
            remainingMs = 0L,
            totalMs = total,
            completedFocus = 0,
        )
    }

    @Synchronized
    fun pause(prefs: SharedPreferences, plan: PomodoroPlan, now: Long): PomodoroState {
        val current = read(prefs)
        if (!current.running || current.phase == PomodoroPhase.IDLE) return current
        val next = if (now >= current.endsAt) {
            // Paused at or past the end: the phase is over, so take the next
            // one paused at its full length rather than stranding a zero pause
            // that tick and restore both refuse to touch.
            val advanced = advance(current, plan, now)
            advanced.copy(running = false, endsAt = 0L, remainingMs = advanced.totalMs)
        } else {
            current.copy(running = false, endsAt = 0L, remainingMs = current.endsAt - now)
        }
        write(prefs, next)
        return next
    }

    @Synchronized
    fun reset(prefs: SharedPreferences): PomodoroState {
        val next = PomodoroState()
        write(prefs, next)
        return next
    }

    /** Ends the current phase early and moves to the next one. */
    @Synchronized
    fun skip(prefs: SharedPreferences, plan: PomodoroPlan, now: Long): PomodoroState {
        val current = read(prefs)
        if (current.phase == PomodoroPhase.IDLE) return current
        // A skipped focus was abandoned, not finished: it must not count
        // toward the four-session set or earn a long break.
        val next = advance(current, plan, now, countFocus = false)
        write(prefs, next)
        return next
    }

    /**
     * Called once a second by the UI and once by the phase alarm. Returns the
     * state that is current at [now], advancing exactly once when a phase has
     * run out. A second caller sees the already-advanced state and does nothing.
     */
    @Synchronized
    fun tick(prefs: SharedPreferences, plan: PomodoroPlan, now: Long): PomodoroState {
        val current = read(prefs)
        if (!current.running || current.phase == PomodoroPhase.IDLE) return current
        if (now < current.endsAt) return current
        val next = advance(current, plan, now)
        write(prefs, next)
        return next
    }

    private fun advance(
        current: PomodoroState,
        plan: PomodoroPlan,
        now: Long,
        countFocus: Boolean = true,
    ): PomodoroState {
        val completed = if (countFocus && current.phase == PomodoroPhase.FOCUS) {
            current.completedFocus + 1
        } else {
            current.completedFocus
        }
        val nextPhase = when (current.phase) {
            PomodoroPhase.FOCUS ->
                // Only a non-zero multiple ends a set: with completed == 0
                // the first focus of the set was skipped and nothing is owed,
                // so the break stays short.
                if (completed > 0 && completed % plan.sessionsPerSet == 0) {
                    PomodoroPhase.LONG_BREAK
                } else {
                    PomodoroPhase.SHORT_BREAK
                }
            PomodoroPhase.SHORT_BREAK,
            PomodoroPhase.LONG_BREAK,
            -> PomodoroPhase.FOCUS
            PomodoroPhase.IDLE -> PomodoroPhase.FOCUS
        }
        val nextCompleted = if (current.phase == PomodoroPhase.LONG_BREAK) 0 else completed
        val total = plan.durationMs(nextPhase)
        return PomodoroState(
            phase = nextPhase,
            running = plan.autoStart,
            endsAt = if (plan.autoStart) now + total else 0L,
            remainingMs = if (plan.autoStart) 0L else total,
            totalMs = total,
            completedFocus = nextCompleted,
        )
    }
}
