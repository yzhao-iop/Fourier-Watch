package com.fourierwatch.clock.aod

/**
 * Status the injected module reports back to the settings app.
 *
 * Inside a hooked process the framework's remote-preferences store is a
 * read-only snapshot, so the module cannot write the app's preferences from
 * there. It broadcasts what it did instead; the 息屏 page shows the result,
 * which makes "did the module actually load into the AOD host, and did it
 * attach?" answerable without adb.
 */
object AodStatus {
    /**
     * Durable "the module loaded into a host" event. The app declares a
     * manifest receiver for it, so it is recorded even when the settings page
     * is not open — the module reloads at boot and when SystemUI restarts.
     */
    const val ACTION_LOADED = "com.fourierwatch.clock.action.AOD_LOADED"

    /**
     * Attach/detach events. Only the page's runtime receiver listens, so an
     * event fired while the app is dead does not start its process.
     */
    const val ACTION_EVENT = "com.fourierwatch.clock.action.AOD_EVENT"

    /** The settings app's application id. */
    const val APP_PACKAGE = "com.fourierwatch.clock"

    const val EXTRA_EVENT = "event"
    const val EXTRA_DETAIL = "detail"
    const val EXTRA_WALL = "wall"

    /** An overlay was attached to a host surface. */
    const val EVENT_ATTACHED = "attached"

    /** Overlays were removed because the screen came back. */
    const val EVENT_DETACHED = "detached"
}
