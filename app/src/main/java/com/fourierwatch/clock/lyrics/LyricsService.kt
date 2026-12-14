package com.fourierwatch.clock.lyrics

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.util.Log
import com.fourierwatch.clock.settings.ClockSettings
import java.util.concurrent.Executors

/**
 * Reads the active player's MediaSession (Spotify and any other player that
 * publishes one), resolves timed lyrics from LRCLIB, NetEase, QQ Music and
 * Apple Music, and mirrors a compact playback anchor into `fourier_settings`.
 * The face in the AOD process then advances the lyric from the wall clock on
 * its own, without network access.
 *
 * The service is bound by the system once the user grants notification access;
 * it has no UI and stops writing as soon as no session is active.
 */
class LyricsService : NotificationListenerService() {

    private class Registration(
        val controller: MediaController,
        val callback: MediaController.Callback,
    )

    private val handler = Handler(Looper.getMainLooper())

    /**
     * Lookups for different tracks may overlap: a slow catalogue must not
     * hold the next track's query behind it. Only the result carrying the
     * current generation is applied, so overlap cannot publish stale text.
     */
    private val io = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "fourier-lyrics").apply { isDaemon = true }
    }

    /** Sleeves decode on their own thread so the lyric lookup never waits for one. */
    private val coverIo = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "fourier-cover").apply { isDaemon = true }
    }
    private val registered = LinkedHashMap<MediaSession.Token, Registration>()

    private var connected = false
    private var activeController: MediaController? = null

    /** Written on the main thread, read by the lookup thread to drop stale work. */
    @Volatile
    private var trackKey: String? = null

    /**
     * Bumped on every track change and on clear. A lookup or cover encode
     * carries the generation it started with and is dropped once it moves,
     * which also catches an A → B → A switch that returns to the same key.
     */
    @Volatile
    private var lookupGeneration = 0L
    private var trackKind = LyricKind.NONE
    private var trackLrc = ""
    private var trackTranslation = ""
    private var trackCover = ""

    private val sessionListener =
        MediaSessionManager.OnActiveSessionsChangedListener { refreshSessions() }

    private val reanchor = Runnable { onAnyChange() }

    private val prefs by lazy {
        getSharedPreferences(ClockSettings.PREFS, Context.MODE_PRIVATE)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        val manager = getSystemService(MediaSessionManager::class.java)
        if (manager == null) {
            Log.w(TAG, "no MediaSessionManager in this process")
            return
        }
        try {
            manager.addOnActiveSessionsChangedListener(
                sessionListener,
                ComponentName(this, LyricsService::class.java),
                handler,
            )
        } catch (e: Exception) {
            Log.w(TAG, "cannot observe media sessions: ${e.message}")
        }
        refreshSessions()
    }

    override fun onListenerDisconnected() {
        connected = false
        handler.removeCallbacks(reanchor)
        removeSessionListener()
        unregisterAll()
        clear()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        connected = false
        handler.removeCallbacks(reanchor)
        removeSessionListener()
        unregisterAll()
        clear()
        io.shutdownNow()
        coverIo.shutdownNow()
        super.onDestroy()
    }

    /**
     * The framework reconnects the service after a rebind; removing the
     * listener first keeps a single registration instead of stacking a new
     * one on every connect.
     */
    private fun removeSessionListener() {
        val manager = getSystemService(MediaSessionManager::class.java) ?: return
        runCatching { manager.removeOnActiveSessionsChangedListener(sessionListener) }
            .onFailure { Log.w(TAG, "cannot stop observing media sessions: ${it.message}") }
    }

    private fun refreshSessions() {
        if (!connected) return
        val manager = getSystemService(MediaSessionManager::class.java) ?: return
        val component = ComponentName(this, LyricsService::class.java)
        val sessions = try {
            manager.getActiveSessions(component)
        } catch (e: Exception) {
            Log.w(TAG, "cannot list media sessions: ${e.message}")
            emptyList()
        }
        val live = sessions.mapTo(HashSet()) { it.sessionToken }

        val iterator = registered.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in live) {
                runCatching { entry.value.controller.unregisterCallback(entry.value.callback) }
                iterator.remove()
            }
        }
        for (session in sessions) {
            if (registered.containsKey(session.sessionToken)) continue
            val controller = MediaController(this, session.sessionToken)
            val callback = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) = onAnyChange()
                override fun onPlaybackStateChanged(state: PlaybackState?) = onAnyChange()
                override fun onSessionDestroyed() = onAnyChange()
            }
            controller.registerCallback(callback, handler)
            registered[session.sessionToken] = Registration(controller, callback)
        }
        onAnyChange()
    }

    private fun unregisterAll() {
        for (registration in registered.values) {
            runCatching { registration.controller.unregisterCallback(registration.callback) }
        }
        registered.clear()
        activeController = null
    }

    /**
     * Picks the session worth showing: a playing session with a title first,
     * then any session with a title. Recomputing on every event keeps a paused
     * Spotify from shadowing a playing video or vice versa.
     */
    private fun onAnyChange() {
        handler.removeCallbacks(reanchor)
        if (!connected) return
        val controllers = registered.values.map { it.controller }
        val best = controllers.firstOrNull { isPlaying(it) && hasTitle(it) }
            ?: controllers.firstOrNull { hasTitle(it) }
        activeController = best
        if (best == null) {
            clear()
            return
        }
        publish(best)
        if (isPlaying(best)) handler.postDelayed(reanchor, REANCHOR_MS)
    }

    private fun publish(controller: MediaController) {
        val metadata = controller.metadata ?: run { clear(); return }
        val title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: ""
        val artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: ""
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        if (cleanTitle.isEmpty()) {
            clear()
            return
        }
        val album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM)
        val duration = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION)
        val state = controller.playbackState
        val playing = state?.state == PlaybackState.STATE_PLAYING
        val position = positionOf(state, playing)
        val key = "$cleanTitle\u0000$cleanArtist\u0000${duration / 1000L}"

        if (key != trackKey) {
            trackKey = key
            lookupGeneration++
            val generation = lookupGeneration
            trackKind = LyricKind.LOADING
            trackLrc = ""
            trackTranslation = ""
            trackCover = ""
            write(cleanTitle, cleanArtist, LyricKind.LOADING, "", "", position, playing, trackCover)
            lookup(key, generation, cleanTitle, cleanArtist, album, duration)
            encodeCover(key, generation, metadata)
        } else {
            write(
                cleanTitle, cleanArtist, trackKind, trackLrc, trackTranslation,
                position, playing, trackCover,
            )
        }
    }

    /**
     * The sleeve is encoded off the main thread and written once it is ready;
     * the first write of a track carries none, so the face appears at once and
     * gains the cover a moment later.
     */
    private fun encodeCover(key: String, generation: Long, metadata: MediaMetadata) {
        coverIo.execute {
            val artUri = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                ?: metadata.getString(MediaMetadata.METADATA_KEY_ART_URI)
            val result = runCatching { CoverArt.encode(metadata, contentResolver) }
            result.exceptionOrNull()?.let {
                Log.w(TAG, "cover encode failed: uri=$artUri", it)
            }
            val encoded = result.getOrNull()
            handler.post {
                if (!isCurrent(key, generation) || encoded.isNullOrEmpty()) return@post
                trackCover = encoded
                val controller = activeController
                if (controller != null && hasTitle(controller)) publish(controller)
            }
        }
    }

    /**
     * The player's reported position is the position at its last update, and
     * some players (notably Chinese music apps) refresh it rarely. Extrapolate
     * with the elapsed real time and the playback speed so the anchor is the
     * position now, not the position when the player last spoke.
     */
    private fun positionOf(state: PlaybackState?, playing: Boolean): Long {
        val base = state?.position?.coerceAtLeast(0L) ?: 0L
        if (!playing) return base
        val updatedAt = state?.lastPositionUpdateTime ?: 0L
        if (updatedAt <= 0L) return base
        val elapsed = SystemClock.elapsedRealtime() - updatedAt
        if (elapsed <= 0L) return base
        val speed = state?.playbackSpeed?.takeIf { it > 0f } ?: 1f
        return base + (elapsed * speed).toLong()
    }

    /**
     * Four sources in priority order: LRCLIB, NetEase, QQ Music, Apple Music.
     * The first timed original wins and is published at once, so the face
     * never waits for the slower catalogues. A source that reports an
     * instrumental track is remembered but never stops the walk — an empty
     * upload in one catalogue must not deny a real lyric in the next one.
     *
     * The translation lane is chased separately: NetEase's `tlyric` is
     * aligned onto the chosen original, and when it has none QQ's `trans` is
     * aligned instead. Alignment re-stamps each translated line onto the
     * original line it belongs to, so one timestamp lookup drives both lanes.
     *
     * Each stage re-checks the track key and generation and stops when the
     * player moved on, so a slow source cannot publish stale text.
     */
    private fun lookup(
        key: String,
        generation: Long,
        title: String,
        artist: String,
        album: String?,
        durationMs: Long,
    ) {
        io.execute {
            val durationSec = durationMs / 1000L
            var original: String? = null
            var translation = ""
            var instrumental = false

            // 1. LRCLIB: the cleanest timed original, published immediately.
            val lrclib = runCatching {
                LrclibClient.fetch(title, artist, album, durationSec)
            }.getOrNull()
            if (!isCurrent(key, generation)) return@execute
            if (lrclib != null) {
                when (lrclib.kind) {
                    LyricKind.SYNCED -> {
                        original = lrclib.lrc
                        postResult(key, generation, LyricKind.SYNCED, lrclib.lrc, "")
                    }
                    LyricKind.INSTRUMENTAL -> instrumental = true
                    else -> Unit
                }
            }

            // 2. NetEase: the original when LRCLIB missed, and the first
            //    translation lane in every case.
            val netEase = runCatching {
                NetEaseClient.fetch(title, artist, album, durationSec)
            }.getOrNull()
            if (!isCurrent(key, generation)) return@execute
            if (netEase != null) {
                if (netEase.instrumental) instrumental = true
                if (netEase.lrc.isNotBlank()) {
                    if (original == null) {
                        original = netEase.lrc
                        postResult(key, generation, LyricKind.SYNCED, netEase.lrc, "")
                    }
                    val aligned = LyricMatch.alignAcross(
                        original.orEmpty(), netEase.lrc, netEase.translation,
                    )
                    if (aligned.isNotBlank()) {
                        translation = aligned
                        postResult(key, generation, LyricKind.SYNCED, original.orEmpty(), translation)
                    }
                }
            }

            // 3. QQ Music: an original when both above missed, and a
            //    translation when NetEase had none. Skipped entirely when the
            //    face already has both lanes.
            if (original == null || translation.isBlank()) {
                val qq = runCatching {
                    QQMusicClient.fetch(title, artist, album, durationSec)
                }.getOrNull()
                if (!isCurrent(key, generation)) return@execute
                if (qq != null) {
                    if (qq.instrumental) instrumental = true
                    if (qq.lrc.isNotBlank()) {
                        if (original == null) {
                            original = qq.lrc
                            postResult(key, generation, LyricKind.SYNCED, qq.lrc, "")
                        }
                        if (translation.isBlank()) {
                            val aligned = LyricMatch.alignAcross(
                                original.orEmpty(), qq.lrc, qq.translation,
                            )
                            if (aligned.isNotBlank()) {
                                translation = aligned
                                postResult(key, generation, LyricKind.SYNCED, original.orEmpty(), translation)
                            }
                        }
                    }
                }
            }

            // 4. Apple Music: the last timed original. It carries no
            //    translation lane; the two above were already asked.
            if (original == null) {
                val apple = runCatching {
                    AppleMusicClient.fetch(title, artist, durationSec)
                }.getOrNull()
                if (!isCurrent(key, generation)) return@execute
                if (apple != null && apple.lrc.isNotBlank()) {
                    original = apple.lrc
                    postResult(key, generation, LyricKind.SYNCED, apple.lrc, "")
                }
            }

            if (original == null) {
                postResult(
                    key,
                    generation,
                    if (instrumental) LyricKind.INSTRUMENTAL else LyricKind.NONE,
                    "",
                    "",
                )
            }
        }
    }

    private fun postResult(
        key: String,
        generation: Long,
        kind: LyricKind,
        lrc: String,
        translation: String,
    ) {
        handler.post {
            if (!isCurrent(key, generation)) return@post
            trackKind = kind
            trackLrc = lrc
            trackTranslation = translation
            val controller = activeController
            if (controller == null || !hasTitle(controller)) {
                clear()
            } else {
                // Re-read the player so the anchor is fresh at the moment
                // the lyric text becomes available.
                publish(controller)
            }
        }
    }

    /** True while [key] is still the playing track and no newer lookup started. */
    private fun isCurrent(key: String, generation: Long): Boolean =
        trackKey == key && lookupGeneration == generation

    private fun write(
        title: String,
        artist: String,
        kind: LyricKind,
        lrc: String,
        translation: String,
        positionMs: Long,
        playing: Boolean,
        cover: String,
    ) {
        prefs.edit()
            .putBoolean(LyricsKeys.ACTIVE, true)
            .putString(LyricsKeys.TITLE, title)
            .putString(LyricsKeys.ARTIST, artist)
            .putString(LyricsKeys.KIND, kind.key)
            .putString(LyricsKeys.LRC, lrc)
            .putString(LyricsKeys.TRANSLATION, translation)
            .putString(LyricsKeys.COVER, cover)
            .putLong(LyricsKeys.ANCHOR_POSITION, positionMs)
            .putLong(LyricsKeys.ANCHOR_WALL, System.currentTimeMillis())
            .putBoolean(LyricsKeys.PLAYING, playing)
            .apply()
    }

    private fun clear() {
        handler.removeCallbacks(reanchor)
        activeController = null
        trackKey = null
        lookupGeneration++
        trackKind = LyricKind.NONE
        trackLrc = ""
        trackTranslation = ""
        trackCover = ""
        if (!prefs.getBoolean(LyricsKeys.ACTIVE, false)) return
        prefs.edit()
            .putBoolean(LyricsKeys.ACTIVE, false)
            .putString(LyricsKeys.TITLE, "")
            .putString(LyricsKeys.ARTIST, "")
            .putString(LyricsKeys.KIND, LyricKind.NONE.key)
            .putString(LyricsKeys.LRC, "")
            .putString(LyricsKeys.TRANSLATION, "")
            .putString(LyricsKeys.COVER, "")
            .putLong(LyricsKeys.ANCHOR_POSITION, 0L)
            .putLong(LyricsKeys.ANCHOR_WALL, 0L)
            .putBoolean(LyricsKeys.PLAYING, false)
            .apply()
    }

    private fun hasTitle(controller: MediaController): Boolean {
        val metadata = controller.metadata ?: return false
        val title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        return !title.isNullOrBlank()
    }

    private fun isPlaying(controller: MediaController): Boolean =
        controller.playbackState?.state == PlaybackState.STATE_PLAYING

    private companion object {
        const val TAG = "FourierLyrics"

        /** Corrects slow drift between Spotify's reported position and ours. */
        const val REANCHOR_MS = 20_000L
    }
}
