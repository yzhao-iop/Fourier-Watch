package com.fourierwatch.clock.xposed

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager
import android.util.Log
import com.fourierwatch.clock.settings.ClockSettings
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Pushes the app's settings file into the framework's remote-preferences
 * store. The AOD process reads that store through
 * `XposedInterface.getRemotePreferences`, which is read-only inside a hooked
 * app, so the values only appear there if the module app writes them through
 * the libxposed service.
 *
 * The bridge listens to the same SharedPreferences file the clock and the
 * pomodoro engine write, so every settings change and every phase transition
 * is mirrored without the callers knowing about it. Until the framework binds
 * the service (LSPosed delivers it through the service library's provider),
 * pushes are no-ops and the AOD keeps its defaults.
 */
object AodPrefsBridge {

    private const val TAG = "AodPrefsBridge"

    private val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "aod-prefs").apply { isDaemon = true }
    }

    // A binder write that fails is retried a few times with a pause; past
    // that, the next settings change or service bind carries it.
    private val retryDelayMs = 5_000L
    private val maxRetries = 3
    private var failures = 0

    @Volatile private var appContext: Context? = null
    @Volatile private var service: XposedService? = null
    private var initialized = false

    // Changes are collected as keys and drained by the writer thread, so a
    // lyric re-anchor that touches a handful of values does not re-send the
    // whole file — including the multi-KB LRC and the base64 sleeve — through
    // the binder. A full mirror is only made when the service binds or the
    // app opens.
    private val lock = Any()
    private val dirtyKeys = HashSet<String>()
    private var fullPending = false

    private val prefsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            synchronized(lock) {
                if (key == null) fullPending = true else dirtyKeys.add(key)
            }
            schedule()
        }

    private val serviceListener = object : XposedServiceHelper.OnServiceListener {
        override fun onServiceBind(service: XposedService) {
            this@AodPrefsBridge.service = service
            push()
        }

        override fun onServiceDied(service: XposedService) {
            if (this@AodPrefsBridge.service === service) {
                this@AodPrefsBridge.service = null
            }
        }
    }

    /** Call from Application.onCreate; later calls are ignored. */
    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val app = context.applicationContext
        appContext = app
        runCatching {
            app.getSharedPreferences(ClockSettings.PREFS, Context.MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(prefsListener)
        }.onFailure { Log.w(TAG, "prefs listener", it) }
        runCatching { XposedServiceHelper.registerListener(serviceListener) }
            .onFailure { Log.w(TAG, "service listener", it) }
    }

    /** Mirrors the current settings file to the framework store. */
    fun push() {
        if (appContext == null) return
        synchronized(lock) { fullPending = true }
        schedule()
    }

    private fun schedule() {
        runCatching { executor.execute { doPush() } }
    }

    private fun scheduleRetry() {
        runCatching {
            executor.schedule({ doPush() }, retryDelayMs, TimeUnit.MILLISECONDS)
        }
    }

    private fun doPush() {
        val context = appContext ?: return
        val service = service ?: return
        val users = context.getSystemService(UserManager::class.java) ?: return
        if (!users.isUserUnlocked) return
        // Take the pending work under the lock; keys added while the binder
        // write runs are picked up by the next queued run.
        val full: Boolean
        val keys: List<String>
        synchronized(lock) {
            full = fullPending
            if (!full && dirtyKeys.isEmpty()) return
            keys = ArrayList(dirtyKeys)
            dirtyKeys.clear()
            fullPending = false
        }
        runCatching {
            val local = context.getSharedPreferences(ClockSettings.PREFS, Context.MODE_PRIVATE)
            val editor = service.getRemotePreferences(ClockSettings.PREFS).edit()
            if (full) {
                editor.clear()
                for ((key, value) in local.all) {
                    if (value != null) put(editor, key, value)
                }
            } else {
                val all = local.all
                for (key in keys) {
                    val value = all[key]
                    if (value == null) editor.remove(key) else put(editor, key, value)
                }
            }
            // commit(), not apply(): the library's apply() commits on its own
            // executor and swallows a failed binder call, while commit() hands
            // the outcome back. This runs on the bridge's own thread, so the
            // synchronous binder call costs nothing visible.
            check(editor.commit()) { "remote preferences commit failed" }
            failures = 0
        }.onFailure {
            // Do not lose the update: retry the whole file after a pause.
            synchronized(lock) { fullPending = true }
            failures++
            Log.w(TAG, "push failed (attempt $failures)", it)
            if (failures <= maxRetries) scheduleRetry()
        }
    }

    private fun put(editor: SharedPreferences.Editor, key: String, value: Any) {
        when (value) {
            is String -> editor.putString(key, value)
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is Set<*> -> editor.putStringSet(
                key,
                value.filterIsInstance<String>().toMutableSet(),
            )
        }
    }
}
