package com.fourierwatch.clock.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.fourierwatch.clock.aod.AodStatusStore
import com.fourierwatch.clock.pomodoro.PomodoroController
import com.fourierwatch.clock.settings.ClockSettings

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            -> {
                // A new APK means the host processes still run the previous
                // module until they are restarted; drop the stale "loaded"
                // status so the 息屏 page asks for a restart instead of
                // claiming the new module is active.
                if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                    AodStatusStore.clear(context)
                }
                WidgetService.start(context)
                PomodoroController.restore(context, ClockSettings.load(context).toPomodoroPlan())
            }
        }
    }
}
