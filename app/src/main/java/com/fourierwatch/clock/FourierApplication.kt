package com.fourierwatch.clock

import android.app.Application
import com.fourierwatch.clock.xposed.AodPrefsBridge

/**
 * Registers the AOD preferences bridge as early as possible, so the settings
 * file is mirrored to the Xposed framework's remote store whenever the app
 * changes it, whether the change came from the UI, an alarm or a reboot.
 */
class FourierApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AodPrefsBridge.init(this)
    }
}
