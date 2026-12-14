package com.fourierwatch.clock.lyrics

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Looks up timed lyrics on LRCLIB, the open, community-maintained lyrics
 * database. The lookup is best-effort: every failure degrades to "no synced
 * lyrics" rather than surfacing an error on the face.
 */
object LrclibClient {

    private const val TAG = "FourierLyrics"
    private const val BASE = "https://lrclib.net/api"
    private const val USER_AGENT = "FourierWatch/1.0 (Android AOD clock)"
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 8_000

    /** Player tags LRCLIB does not keep in its titles: "(Live)", " - Remastered 2011", "（伴奏）". */
    private val BRACKET_SUFFIX = Regex(
        "\\s*[（(\\[【]\\s*(?:live|remaster(?:ed)?|acoustic|demo|instrumental|伴奏|纯音乐|" +
            "现场版?|电视剧|电影|动画|主题曲|片头曲|片尾曲)[^）)\\]】]*[）)\\]】]\\s*$",
        RegexOption.IGNORE_CASE,
    )
    private val DASH_SUFFIX = Regex(
        "\\s+[-–—]\\s+(?:live|remaster(?:ed)?(?:\\s+\\d{4})?|acoustic|demo|instrumental)\\s*$",
        RegexOption.IGNORE_CASE,
    )

    data class Result(val kind: LyricKind, val lrc: String) {
        companion object {
            val NONE = Result(LyricKind.NONE, "")
            val INSTRUMENTAL = Result(LyricKind.INSTRUMENTAL, "")
        }
    }

    /**
     * Exact match first (title + artist + album + duration), then searches:
     * the player's own title/artist, the same pair with player suffixes
     * stripped and the primary artist only, and finally the title alone when a
     * duration can confirm the match. Chinese players commonly publish
     * "歌名（电视剧…片尾曲）" and "A/B" duets, which LRCLIB files under the
     * plain names; the variants let those sessions resolve.
     */
    fun fetch(
        title: String,
        artist: String,
        album: String?,
        durationSec: Long,
    ): Result {
        if (title.isBlank()) return Result.NONE
        val rawTitle = title.trim()
        val rawArtist = artist.trim()
        val cleanTitle = cleanTitle(rawTitle)
        val primaryArtist = primaryArtist(rawArtist)

        val exact = runCatching { get(rawTitle, rawArtist, album, durationSec) }.getOrNull()
        if (exact != null && exact.kind != LyricKind.NONE) return exact

        val rawSearch = runCatching { search(rawTitle, rawArtist, durationSec) }.getOrNull()
        if (rawSearch != null && rawSearch.kind != LyricKind.NONE) return rawSearch

        if (cleanTitle != rawTitle || primaryArtist != rawArtist) {
            val cleanSearch = runCatching {
                search(cleanTitle, primaryArtist, durationSec)
            }.getOrNull()
            if (cleanSearch != null && cleanSearch.kind != LyricKind.NONE) return cleanSearch
        }

        // Title alone can hit the wrong recording; accept it only when the
        // duration matches. Players that publish no duration get no guess.
        if (durationSec > 0L) {
            val titleOnly = runCatching {
                search(cleanTitle, "", durationSec, requireClose = true)
            }.getOrNull()
            if (titleOnly != null && titleOnly.kind != LyricKind.NONE) return titleOnly
        }
        return Result.NONE
    }

    internal fun cleanTitle(title: String): String {
        var result = title
        repeat(2) {
            result = result.replace(BRACKET_SUFFIX, "").replace(DASH_SUFFIX, "").trim()
        }
        return result.ifBlank { title }
    }

    /** "周杰伦/费玉清", "A & B", "A feat. B" — LRCLIB files the lead artist first. */
    internal fun primaryArtist(artist: String): String {
        val lead = artist
            .split("/", "、", "&", ",", "，", " feat. ", " ft. ", "feat.", "ft.")
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
        return lead ?: artist
    }

    private fun get(title: String, artist: String, album: String?, durationSec: Long): Result? {
        if (artist.isBlank()) return null
        val query = buildString {
            append("track_name=").append(encode(title))
            append("&artist_name=").append(encode(artist))
            if (!album.isNullOrBlank()) append("&album_name=").append(encode(album))
            if (durationSec > 0L) append("&duration=").append(durationSec)
        }
        val json = request("$BASE/get?$query") ?: return null
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return null
        return read(obj)
    }

    private fun search(
        title: String,
        artist: String,
        durationSec: Long,
        requireClose: Boolean = false,
    ): Result {
        val query = buildString {
            append("track_name=").append(encode(title))
            if (artist.isNotBlank()) append("&artist_name=").append(encode(artist))
        }
        val json = request("$BASE/search?$query") ?: return Result.NONE
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return Result.NONE
        var fallback: String? = null
        var instrumental = false
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val synced = obj.optString("syncedLyrics", "")
            if (synced.isNotBlank() && LyricsParser.parse(synced).isNotEmpty()) {
                val duration = obj.optLong("duration", -1L)
                val close = if (requireClose) {
                    durationSec > 0L && duration > 0L && abs(duration - durationSec) <= 5L
                } else {
                    durationSec <= 0L || duration <= 0L || abs(duration - durationSec) <= 5L
                }
                if (close) return Result(LyricKind.SYNCED, synced)
                if (!requireClose && fallback == null) fallback = synced
            }
            if (obj.optBoolean("instrumental", false)) instrumental = true
        }
        if (fallback != null) return Result(LyricKind.SYNCED, fallback)
        return if (instrumental) Result.INSTRUMENTAL else Result.NONE
    }

    private fun read(obj: JSONObject): Result? {
        val synced = obj.optString("syncedLyrics", "")
        if (synced.isNotBlank() && LyricsParser.parse(synced).isNotEmpty()) {
            return Result(LyricKind.SYNCED, synced)
        }
        if (obj.optBoolean("instrumental", false)) return Result.INSTRUMENTAL
        // A 200 with no syncedLyrics means the database knows the track but has
        // no timed text; there is no point in running a second lookup.
        return Result.NONE
    }

    private fun request(url: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(url).openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) return null
            if (code !in 200..299) {
                Log.w(TAG, "LRCLIB $code for $url")
                return null
            }
            connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        } catch (e: Exception) {
            Log.w(TAG, "LRCLIB lookup failed: ${e.message}")
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())
}
