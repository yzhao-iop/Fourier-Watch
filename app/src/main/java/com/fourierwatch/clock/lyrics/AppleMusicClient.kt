package com.fourierwatch.clock.lyrics

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import org.json.JSONObject

/**
 * Apple Music's public catalogue, the fourth lyric source.
 *
 * The iTunes Search API finds the track id, and the keyless paxsenix Apple
 * Music endpoint returns its lyric. That endpoint serves line-timed LRC
 * directly (`lrc`), word-timed LRC (`elrc`) and TTML; the first two are used
 * as they are and TTML is converted, so the face always gets line times.
 *
 * Storefront matters: the US catalogue does not carry most Chinese-language
 * originals, so a title containing CJK is searched in Taiwan first and the US
 * second; everything else goes the other way round. Apple carries no
 * translation lane for these tracks, so the service keeps the original only.
 */
object AppleMusicClient {

    private const val TAG = "FourierLyrics"
    private const val USER_AGENT = "FourierWatch/1.0 (Android AOD clock)"
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 8_000

    private const val SEARCH_URL = "https://itunes.apple.com/search"
    private const val LYRIC_URL = "https://lyrics.paxsenix.org/apple-music/lyrics"

    /** Apple rows are matched more strictly: one wrong id returns another song's lyric. */
    private const val MATCH_THRESHOLD = 0.65

    /** One empty upload must not deny the track, so the top rows are probed. */
    private const val PROBE_LIMIT = 2

    private val CJK = Regex("[\\u3040-\\u30ff\\u3400-\\u4dbf\\u4e00-\\u9fff\\uac00-\\ud7af]")

    data class Track(
        /** The timed original LRC. */
        val lrc: String,
    )

    /**
     * Finds the best Apple Music entry for the playing track. Returns null when
     * no candidate scores above [MATCH_THRESHOLD] or no lyric endpoint answers.
     */
    fun fetch(title: String, artist: String, durationSec: Long): Track? {
        if (title.isBlank()) return null
        for (country in storefronts(title)) {
            val lrc = try {
                fetchFromStorefront(title.trim(), artist.trim(), durationSec, country)
            } catch (e: RateLimitedException) {
                Log.w(TAG, "Apple Music lyric endpoint is rate-limited; skipping")
                return null
            }
            if (lrc != null) return Track(lrc)
        }
        return null
    }

    private fun fetchFromStorefront(
        title: String,
        artist: String,
        durationSec: Long,
        country: String,
    ): String? {
        val ranked = search(title, artist, durationSec, country)
        for (row in ranked) {
            val lrc = try {
                lyric(row.trackId)
            } catch (e: RateLimitedException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Apple Music lyric failed: ${e.message}")
                null
            } ?: continue
            if (LyricsParser.parse(lrc).size >= 2) return lrc
        }
        return null
    }

    /** CJK titles are searched in Taiwan first; the US storefront misses most of them. */
    private fun storefronts(title: String): List<String> =
        if (CJK.containsMatchIn(title)) listOf("TW", "US") else listOf("US", "TW")

    private data class Row(
        val trackId: Long,
        val title: String,
        val artist: String,
        val durationMs: Long,
    )

    private fun search(
        title: String,
        artist: String,
        durationSec: Long,
        country: String,
    ): List<Row> {
        val term = "$title $artist".trim()
        val url = "$SEARCH_URL?term=" + encode(term) +
            "&entity=song&limit=20&country=$country"
        val root = getJson(url) ?: return emptyList()
        val results = root.optJSONArray("results") ?: return emptyList()
        val scored = mutableListOf<Pair<Row, Double>>()
        for (index in 0 until results.length()) {
            val item = results.optJSONObject(index) ?: continue
            val trackId = item.optLong("trackId")
            val trackName = item.optString("trackName")
            if (trackId <= 0L || trackName.isBlank()) continue
            val row = Row(
                trackId = trackId,
                title = trackName,
                artist = item.optString("artistName"),
                durationMs = item.optLong("trackTimeMillis"),
            )
            val score = LyricMatch.score(
                title = title,
                artist = artist,
                durationSec = durationSec,
                candidateTitle = row.title,
                candidateArtists = LyricMatch.artistNames(row.artist),
                candidateDurationMs = row.durationMs,
                rank = index,
            )
            if (score >= MATCH_THRESHOLD) scored += row to score
        }
        return scored.sortedByDescending { it.second }.take(PROBE_LIMIT).map { it.first }
    }

    /**
     * The keyless lyric endpoint. `lrc` is already line-timed; `elrc` is
     * word-timed (the parser drops the word tags); TTML is converted when both
     * are missing. A 404 means the id has no lyric, a 429 stops the source.
     */
    private fun lyric(trackId: Long): String? {
        val root = getJson("$LYRIC_URL?id=$trackId&ttml=false") ?: return null
        val lrc = root.optString("lrc")
        if (LyricsParser.parse(lrc).size >= 2) return lrc
        val enhanced = root.optString("elrc")
        if (LyricsParser.parse(enhanced).size >= 2) return enhanced
        val converted = ttmlToLrc(root.optString("ttmlContent"))
        if (LyricsParser.parse(converted).size >= 2) return converted
        return null
    }

    /** TTML `<p begin>` rows become LRC lines; word-level `<span>` timing is dropped. */
    private fun ttmlToLrc(ttml: String): String {
        if (ttml.isBlank()) return ""
        val rows = Regex(
            "<p\\b[^>]*\\bbegin=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</p>",
            RegexOption.IGNORE_CASE,
        )
        return rows.findAll(ttml).mapNotNull { match ->
            val stamp = toLrcStamp(match.groupValues[1]) ?: return@mapNotNull null
            val text = decodeXml(match.groupValues[2].replace(Regex("<[^>]+>"), "")).trim()
            if (text.isBlank()) null else "[$stamp]$text"
        }.joinToString("\n")
    }

    private fun toLrcStamp(value: String): String? {
        val parts = value.split(":")
        if (parts.size == 1) {
            val totalSeconds = value.removeSuffix("s").toDoubleOrNull() ?: return null
            val minutes = (totalSeconds / 60).toInt()
            val seconds = totalSeconds - minutes * 60
            return "%02d:%06.3f".format(java.util.Locale.ROOT, minutes, seconds)
        }
        val seconds = parts.last().toDoubleOrNull() ?: return null
        val minutes = (parts[parts.size - 2].toIntOrNull() ?: return null) +
            if (parts.size > 2) (parts[parts.size - 3].toIntOrNull() ?: 0) * 60 else 0
        return "%02d:%06.3f".format(java.util.Locale.ROOT, minutes, seconds)
    }

    private fun decodeXml(value: String): String = value
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")

    private class RateLimitedException : Exception()

    private fun getJson(url: String): JSONObject? {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(url).openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", USER_AGENT)
            val code = connection.responseCode
            if (code == 429) throw RateLimitedException()
            if (code !in 200..299) {
                Log.w(TAG, "Apple Music $code for ${connection.url}")
                return null
            }
            val body = connection.inputStream.bufferedReader(StandardCharsets.UTF_8)
                .use { it.readText() }
            if (body.isBlank()) null else JSONObject(body)
        } catch (e: RateLimitedException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Apple Music request failed: ${e.message}")
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())
}
