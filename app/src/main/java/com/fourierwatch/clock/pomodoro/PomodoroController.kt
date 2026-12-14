package com.fourierwatch.clock.pomodoro

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.fourierwatch.clock.MainActivity
import com.fourierwatch.clock.R
import com.fourierwatch.clock.settings.ClockSettings

/**
 * Actions on the pomodoro cycle, plus the alarm and notification side effects
 * that keep it correct when the app is not in front.
 */
object PomodoroController {

    fun prefs(context: Context) = PomodoroStore.prefs(context)

    fun start(context: Context, plan: PomodoroPlan): PomodoroState {
        val state = PomodoroStore.start(prefs(context), plan, System.currentTimeMillis())
        syncAlarm(context, state)
        PomodoroNotifier.cancel(context)
        return state
    }

    fun pause(context: Context, plan: PomodoroPlan): PomodoroState {
        val prefs = prefs(context)
        val before = PomodoroStore.read(prefs)
        val state = PomodoroStore.pause(prefs, plan, System.currentTimeMillis())
        syncAlarm(context, state)
        when {
            // The pause landed after the phase ran out: the store moved on to
            // the next phase and paused it at full length. That phase is
            // waiting for the user, so it gets the reminder the tick path
            // would have posted had the alarm fired first.
            state.phase != before.phase && state.phase != PomodoroPhase.IDLE &&
                !state.running -> PomodoroNotifier.notify(context, state, plan)
            // An ordinary pause: the phase-end notification describes a
            // running phase and is stale, so it goes away with the alarm.
            before.running && !state.running -> PomodoroNotifier.cancel(context)
        }
        return state
    }

    fun reset(context: Context): PomodoroState {
        val state = PomodoroStore.reset(prefs(context))
        syncAlarm(context, state)
        PomodoroNotifier.cancel(context)
        return state
    }

    fun skip(context: Context, plan: PomodoroPlan): PomodoroState {
        val state = PomodoroStore.skip(prefs(context), plan, System.currentTimeMillis())
        syncAlarm(context, state)
        if (!state.running && state.phase != PomodoroPhase.IDLE) {
            // Auto-start is off, so the next phase is waiting for the user.
            // Leave the reminder that can start it, exactly as a phase that
            // ended on its own would.
            PomodoroNotifier.notify(context, state, plan)
        } else {
            // The old phase's reminder must not outlive the phase the user skipped.
            PomodoroNotifier.cancel(context)
        }
        return state
    }

    /** Advances an expired phase and tells the user which phase is next. */
    fun tick(context: Context, plan: PomodoroPlan): PomodoroState {
        val prefs = prefs(context)
        val before = PomodoroStore.read(prefs)
        val after = PomodoroStore.tick(prefs, plan, System.currentTimeMillis())
        if (after.phase != before.phase || after.running != before.running || after.endsAt != before.endsAt) {
            if (after.phase != PomodoroPhase.IDLE) PomodoroNotifier.notify(context, after, plan)
            syncAlarm(context, after)
        }
        return after
    }

    /** Re-arms the phase alarm after a reboot, or completes a phase that expired while off. */
    fun restore(context: Context, plan: PomodoroPlan) {
        val state = PomodoroStore.read(prefs(context))
        if (state.phase == PomodoroPhase.IDLE) return
        if (!state.running) {
            // A paused phase that sits at its full length is one the cycle
            // handed over with auto-start off (or a skip): its 开始 reminder
            // is the only way to start it, and a reboot or app update drops
            // it. A phase paused part-way is the user's own doing and stays
            // quiet until they come back to it.
            if (state.totalMs > 0L && state.remainingMs >= state.totalMs) {
                PomodoroNotifier.notify(context, state, plan)
            }
            return
        }
        if (state.endsAt <= System.currentTimeMillis()) {
            tick(context, plan)
        } else {
            PomodoroScheduler.schedule(context, state.endsAt)
        }
    }

    private fun syncAlarm(context: Context, state: PomodoroState) {
        if (state.running && state.phase != PomodoroPhase.IDLE) {
            PomodoroScheduler.schedule(context, state.endsAt)
        } else {
            PomodoroScheduler.cancel(context)
        }
    }
}

/**
 * Schedules the phase-end alarm. setAlarmClock is used whenever the platform
 * allows it because it is exempt from Doze, so a phase ends on time. Exact
 * alarms need SCHEDULE_EXACT_ALARM on Android 12/12L and USE_EXACT_ALARM on
 * Android 13+; if neither is granted, the alarm falls back to an inexact
 * idle-safe alarm that Doze may delay by minutes.
 */
object PomodoroScheduler {

    const val ACTION_ALARM = "com.fourierwatch.clock.action.POMODORO_ALARM"
    const val ACTION_START = "com.fourierwatch.clock.action.POMODORO_START"
    private const val REQUEST = 7301

    fun schedule(context: Context, triggerAt: Long) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val show = PendingIntent.getActivity(
            context,
            REQUEST,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            flags,
        )
        val alarm = PendingIntent.getBroadcast(
            context,
            REQUEST,
            Intent(context, PomodoroReceiver::class.java).setAction(ACTION_ALARM),
            flags,
        )
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            manager.canScheduleExactAlarms()
        val ok = exact && runCatching {
            manager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, show), alarm)
        }.isSuccess
        if (!ok) {
            runCatching { manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, alarm) }
        }
    }

    fun cancel(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val alarm = PendingIntent.getBroadcast(
            context,
            REQUEST,
            Intent(context, PomodoroReceiver::class.java).setAction(ACTION_ALARM),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching { manager.cancel(alarm) }
    }
}

class PomodoroReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val plan = ClockSettings.load(context).toPomodoroPlan()
        when (intent.action) {
            PomodoroScheduler.ACTION_ALARM -> PomodoroController.tick(context, plan)
            PomodoroScheduler.ACTION_START -> PomodoroController.start(context, plan)
            else -> return
        }
    }
}

object PomodoroNotifier {

    private const val CHANNEL = "fourier_pomodoro"
    private const val ID = 43

    fun notify(context: Context, state: PomodoroState, plan: PomodoroPlan) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(manager)
        val title: String
        val text: String
        when (state.phase) {
            PomodoroPhase.FOCUS -> {
                title = "休息结束"
                text = if (state.running) {
                    "开始第 ${state.completedFocus + 1} 轮专注"
                } else {
                    "点按开始第 ${state.completedFocus + 1} 轮专注"
                }
            }
            PomodoroPhase.SHORT_BREAK -> {
                title = "专注结束"
                text = if (state.running) {
                    "短休 ${plan.shortBreakMinutes} 分钟"
                } else {
                    "短休 ${plan.shortBreakMinutes} 分钟，点按开始"
                }
            }
            PomodoroPhase.LONG_BREAK -> {
                title = "一组专注完成"
                text = if (state.running) {
                    "长休 ${plan.longBreakMinutes} 分钟"
                } else {
                    "长休 ${plan.longBreakMinutes} 分钟，点按开始"
                }
            }
            PomodoroPhase.IDLE -> return
        }
        val open = PendingIntent.getActivity(
            context,
            ID,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_fourier)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        if (!state.running) {
            val start = PendingIntent.getBroadcast(
                context,
                ID + 1,
                Intent(context, PomodoroReceiver::class.java)
                    .setAction(PomodoroScheduler.ACTION_START),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, "开始", start)
        }
        runCatching { manager.notify(ID, builder.build()) }
    }

    fun cancel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.cancel(ID) }
    }

    private fun ensureChannel(manager: NotificationManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL,
            "番茄钟",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "专注与休息结束提醒"
        }
        manager.createNotificationChannel(channel)
    }
}
