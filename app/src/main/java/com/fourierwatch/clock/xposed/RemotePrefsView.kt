package com.fourierwatch.clock.xposed

import android.content.SharedPreferences
import android.os.SystemClock

/**
 * A read-only [SharedPreferences] over the framework's remote preferences that
 * re-reads the framework snapshot at most every [refreshMs]. Inside a hooked
 * process the remote store is handed over as a snapshot, so without the
 * periodic re-read the AOD face would keep whatever was there when the AOD
 * process started and never see a phase change.
 */
internal class RemotePrefsView(
    private val refreshMs: Long = 2_000L,
    private val supplier: () -> SharedPreferences?,
) : SharedPreferences {

    @Volatile private var snapshot: SharedPreferences? = null
    @Volatile private var readAt = Long.MIN_VALUE
    @Volatile private var attempted = false

    private fun current(): SharedPreferences? {
        val now = SystemClock.elapsedRealtime()
        if (attempted && now - readAt < refreshMs) return snapshot
        // Stamp the attempt before making it: when the cross-process read
        // fails, the next getter must wait out refreshMs instead of retrying.
        // The face reads six keys per frame, so an unthrottled failure would
        // turn into a storm of binder calls on the render thread.
        attempted = true
        readAt = now
        val fresh = runCatching(supplier).getOrNull()
        if (fresh != null) snapshot = fresh
        return fresh ?: snapshot
    }

    // The typed getters swallow a type mismatch: an app version may have
    // stored a key with another type, and SharedPreferences' typed getters
    // throw ClassCastException for that. Inside SystemUI an uncaught throw
    // here would take the host process down, so every read falls back to the
    // caller's default instead.
    override fun getAll(): MutableMap<String, *> =
        runCatching { current()?.all?.toMutableMap() }.getOrNull()
            ?: mutableMapOf<String, Any>()

    override fun getString(key: String?, defValue: String?): String? =
        runCatching { current()?.getString(key, defValue) }.getOrNull() ?: defValue

    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        runCatching { current()?.getStringSet(key, defValues) }.getOrNull() ?: defValues

    override fun getInt(key: String?, defValue: Int): Int =
        runCatching { current()?.getInt(key, defValue) }.getOrNull() ?: defValue

    override fun getLong(key: String?, defValue: Long): Long =
        runCatching { current()?.getLong(key, defValue) }.getOrNull() ?: defValue

    override fun getFloat(key: String?, defValue: Float): Float =
        runCatching { current()?.getFloat(key, defValue) }.getOrNull() ?: defValue

    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        runCatching { current()?.getBoolean(key, defValue) }.getOrNull() ?: defValue

    override fun contains(key: String?): Boolean =
        runCatching { current()?.contains(key) }.getOrNull() ?: false

    override fun edit(): SharedPreferences.Editor = NoOpEditor

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    /** The AOD only reads; writes are dropped instead of reaching the framework. */
    private object NoOpEditor : SharedPreferences.Editor {
        override fun putString(key: String?, value: String?): SharedPreferences.Editor = this
        override fun putStringSet(
            key: String?,
            values: MutableSet<String>?,
        ): SharedPreferences.Editor = this
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = this
        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = this
        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = this
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = this
        override fun remove(key: String?): SharedPreferences.Editor = this
        override fun clear(): SharedPreferences.Editor = this
        override fun commit(): Boolean = false
        override fun apply() = Unit
    }
}
