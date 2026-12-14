package com.fourierwatch.clock.lyrics

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64

/** Keys the player bridge writes into `fourier_settings` and the face reads. */
object LyricsKeys {
    const val ENABLED = "lyrics_enabled"
    const val ACTIVE = "lyrics_active"
    const val TITLE = "lyrics_title"
    const val ARTIST = "lyrics_artist"
    const val KIND = "lyrics_kind"
    const val LRC = "lyrics_lrc"
    const val ANCHOR_POSITION = "lyrics_anchor_pos"
    const val ANCHOR_WALL = "lyrics_anchor_wall"
    const val PLAYING = "lyrics_playing"

    /** The sleeve as a small base64 JPEG; empty when the player publishes none. */
    const val COVER = "lyrics_cover"

    /**
     * The translated lane, re-stamped onto the original line times so the face
     * resolves both with one lookup. Empty when the track has no translation.
     */
    const val TRANSLATION = "lyrics_translation"

    /** The user's translation toggle; mirrored from the settings app. */
    const val TRANSLATION_ENABLED = "lyrics_translation_enabled"
}

enum class LyricKind(val key: String) {
    /** A timed LRC is loaded and [LyricState.lrc] carries it. */
    SYNCED("synced"),

    /** The track is known; the lookup is still running. */
    LOADING("loading"),

    /** The track is instrumental; there is nothing to sing. */
    INSTRUMENTAL("instrumental"),

    /** No timed lyrics were found. */
    NONE("none");

    companion object {
        fun fromKey(key: String?): LyricKind =
            entries.firstOrNull { it.key == key } ?: NONE
    }
}

/** One timed line of an LRC file. */
data class LyricLine(val timeMs: Long, val text: String)

/**
 * Everything the face needs to draw one frame of the lyric margin. The current
 * line is resolved from the wall-clock anchor, so the AOD process can advance
 * the lyric without talking to the player or the network.
 */
data class LyricFrame(
    val title: String,
    val artist: String,
    val line: String?,
    val next: String?,
    val progress: Float,
    val playing: Boolean,
    val kind: LyricKind,
    /** The album sleeve, decoded once per track; null when the player has none. */
    val cover: Bitmap? = null,
    /** The translation of [line]; null when this line has none. */
    val translation: String? = null,
    /**
     * True while the track has a translation at all. The face reserves the
     * translation row for the whole track so the block never jumps as lines
     * with and without a translation alternate.
     */
    val hasTranslation: Boolean = false,
)

/**
 * A snapshot of the mirrored player state. [frameAt] extrapolates the playback
 * position from the anchor written by [LyricsService] and resolves the line.
 */
data class LyricState(
    val enabled: Boolean,
    val active: Boolean,
    val title: String,
    val artist: String,
    val kind: LyricKind,
    val lrc: String,
    val anchorPositionMs: Long,
    val anchorWallMs: Long,
    val playing: Boolean,
    val cover: String = "",
    val translation: String = "",
    val translationEnabled: Boolean = true,
) {
    fun positionAt(nowWallMs: Long): Long {
        val elapsed = if (playing) (nowWallMs - anchorWallMs).coerceAtLeast(0L) else 0L
        return anchorPositionMs + elapsed
    }

    fun frameAt(nowWallMs: Long): LyricFrame? {
        if (!enabled || !active) return null
        val sleeve = CoverCache.get(cover)
        val position = positionAt(nowWallMs)
        if (kind != LyricKind.SYNCED) {
            return LyricFrame(title, artist, null, null, 0f, playing, kind, sleeve)
        }
        val lines = LyricsParser.lines(lrc)
        if (lines.isEmpty()) {
            return LyricFrame(title, artist, null, null, 0f, playing, LyricKind.NONE, sleeve)
        }
        val translationLines =
            if (translationEnabled) LyricsParser.lines(translation) else emptyList()
        val hasTranslation = translationLines.isNotEmpty()

        // Last line whose timestamp has passed; before the first line the first
        // line is shown as a preview so the margin is never blank mid-song.
        var low = 0
        var high = lines.size - 1
        var index = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= position) {
                index = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        if (index < 0) {
            val first = lines.first()
            return LyricFrame(
                title = title,
                artist = artist,
                line = first.text,
                next = lines.getOrNull(1)?.text,
                translation = translationAt(translationLines, first.timeMs),
                progress = 0f,
                playing = playing,
                kind = LyricKind.SYNCED,
                cover = sleeve,
                hasTranslation = hasTranslation,
            )
        }

        val line = lines[index]
        val next = lines.getOrNull(index + 1)
        val span = if (next != null) (next.timeMs - line.timeMs).coerceAtLeast(1L) else 0L
        val progress = if (span > 0L) {
            ((position - line.timeMs).toFloat() / span).coerceIn(0f, 1f)
        } else {
            1f
        }
        return LyricFrame(
            title = title,
            artist = artist,
            line = line.text,
            next = next?.text,
            translation = translationAt(translationLines, line.timeMs),
            progress = progress,
            playing = playing,
            kind = LyricKind.SYNCED,
            cover = sleeve,
            hasTranslation = hasTranslation,
        )
    }

    companion object {
        /** Null only when there is no preferences source at all. */
        fun read(prefs: SharedPreferences?): LyricState? {
            if (prefs == null) return null
            return LyricState(
                enabled = prefs.getBoolean(LyricsKeys.ENABLED, true),
                active = prefs.getBoolean(LyricsKeys.ACTIVE, false),
                title = prefs.getString(LyricsKeys.TITLE, "").orEmpty(),
                artist = prefs.getString(LyricsKeys.ARTIST, "").orEmpty(),
                kind = LyricKind.fromKey(prefs.getString(LyricsKeys.KIND, null)),
                lrc = prefs.getString(LyricsKeys.LRC, "").orEmpty(),
                anchorPositionMs = prefs.getLong(LyricsKeys.ANCHOR_POSITION, 0L),
                anchorWallMs = prefs.getLong(LyricsKeys.ANCHOR_WALL, 0L),
                playing = prefs.getBoolean(LyricsKeys.PLAYING, false),
                cover = prefs.getString(LyricsKeys.COVER, "").orEmpty(),
                translation = prefs.getString(LyricsKeys.TRANSLATION, "").orEmpty(),
                translationEnabled = prefs.getBoolean(LyricsKeys.TRANSLATION_ENABLED, true),
            )
        }
    }
}

/**
 * The aligned translation lane carries the original line's exact timestamp,
 * so an equality search is enough; a line with no translation stays blank
 * instead of inheriting the previous line's.
 */
private fun translationAt(lines: List<LyricLine>, timeMs: Long): String? {
    if (lines.isEmpty()) return null
    var low = 0
    var high = lines.size - 1
    var found: String? = null
    while (low <= high) {
        val mid = (low + high) ushr 1
        val time = lines[mid].timeMs
        when {
            time < timeMs -> low = mid + 1
            time > timeMs -> high = mid - 1
            else -> {
                // The face shows the last of several lines that share a
                // timestamp; the translation lane must pick the same one.
                found = lines[mid].text
                low = mid + 1
            }
        }
    }
    return found
}

/**
 * Decodes the mirrored sleeve once per track. The face asks for the frame on
 * every draw, so decoding must not ride along; the last encoded string and its
 * bitmap are kept and only a new track's string is decoded.
 */
private object CoverCache {
    private var encoded: String? = null
    private var bitmap: Bitmap? = null

    @Synchronized
    fun get(source: String): Bitmap? {
        if (source.isEmpty()) return null
        if (source == encoded) return bitmap
        val decoded = runCatching {
            val bytes = Base64.decode(source, Base64.NO_WRAP)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
        encoded = source
        bitmap = decoded
        return decoded
    }
}

/**
 * Parses standard LRC. A line may carry several timestamps; metadata tags and
 * blank lyric lines are dropped. Enhanced word-level tags are stripped so the
 * text stays readable.
 */
object LyricsParser {

    private val TIME_TAG = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")
    private val WORD_TAG = Regex("<\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?>")

    /**
     * Two lanes are parsed per frame — the lyric and its translation — so the
     * cache keeps both instead of thrashing on every draw.
     */
    private const val CACHE_SIZE = 2
    private val cachedSources = ArrayDeque<String>(CACHE_SIZE)
    private val cachedLines = HashMap<String, List<LyricLine>>(CACHE_SIZE)

    @Synchronized
    fun lines(lrc: String): List<LyricLine> {
        cachedLines[lrc]?.let { return it }
        val parsed = parse(lrc)
        while (cachedSources.size >= CACHE_SIZE) {
            cachedLines.remove(cachedSources.removeFirst())
        }
        cachedSources.addLast(lrc)
        cachedLines[lrc] = parsed
        return parsed
    }

    fun parse(lrc: String): List<LyricLine> {
        if (lrc.isBlank()) return emptyList()
        val out = ArrayList<LyricLine>(96)
        for (raw in lrc.lineSequence()) {
            val tags = TIME_TAG.findAll(raw).toList()
            if (tags.isEmpty()) continue
            val text = WORD_TAG.replace(raw.substring(tags.last().range.last + 1), "")
                .trim()
            if (text.isEmpty()) continue
            for (tag in tags) {
                val groups = tag.groupValues
                val minutes = groups[1].toLongOrNull() ?: continue
                val seconds = groups[2].toLongOrNull() ?: continue
                val fraction = fractionMs(groups[3])
                out += LyricLine((minutes * 60L + seconds) * 1000L + fraction, text)
            }
        }
        out.sortBy { it.timeMs }
        return out
    }

    private fun fractionMs(raw: String): Long {
        if (raw.isEmpty()) return 0L
        return when (raw.length) {
            1 -> raw.toLongOrNull()?.times(100L) ?: 0L
            2 -> raw.toLongOrNull()?.times(10L) ?: 0L
            else -> raw.take(3).toLongOrNull() ?: 0L
        }
    }
}
