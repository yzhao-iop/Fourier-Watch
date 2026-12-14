package com.fourierwatch.clock.aod

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Records the module's "loaded into the AOD host" broadcast. A manifest
 * receiver, because that broadcast is sent while the settings page is closed
 * (at boot, and when the hosts are restarted), and the status should survive
 * to the next time the page is opened.
 */
class AodStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AodStatus.ACTION_LOADED) AodStatusStore.recordLoaded(context)
    }
}
