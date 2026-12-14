package com.fourierwatch.clock.aod

import android.content.Context

/**
 * Durable record of what the module last did, written by the status receiver
 * and by the 息屏 page, and read when the page opens. Kept out of
 * `fourier_settings` so the settings mirror never carries transient status.
 */
object AodStatusStore {
    private const val PREFS = "fourier_aod_status"
    private const val KEY_LOADED = "module_loaded"
    private const val KEY_ATTACH_WALL = "attach_wall"

    fun loaded(context: Context): Boolean = prefs(context).getBoolean(KEY_LOADED, false)

    fun lastAttachWall(context: Context): Long = prefs(context).getLong(KEY_ATTACH_WALL, 0L)

    fun recordLoaded(context: Context) {
        prefs(context).edit().putBoolean(KEY_LOADED, true).apply()
    }

    fun recordAttached(context: Context, wall: Long) {
        prefs(context).edit().putLong(KEY_ATTACH_WALL, wall).apply()
    }

    /**
     * Called when the hosts are restarted or the APK changes. Both fields are
     * dropped: an attach time from the previous module would otherwise read as
     * if the new build had already taken over.
     */
    fun clear(context: Context) {
        prefs(context).edit()
            .putBoolean(KEY_LOADED, false)
            .remove(KEY_ATTACH_WALL)
            .apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
