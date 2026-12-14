package com.fourierwatch.clock.lyrics

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import org.json.JSONArray
import org.json.JSONObject

/**
 * NetEase Cloud Music's public web endpoints, used as the second lyric source.
 * Unlike LRCLIB they carry a timed translation lane (`tlyric`) for many songs,
 * and they cover much of the Chinese catalogue. This is the same mechanism the
 * ColorOS Live Lyrics Providers ecosystem uses to translate Spotify: the
 * player itself has no translation, so the universal provider fetches NetEase /
 * QQ / Kugou lyrics, whose payload includes the translated lines.
 *
 * The lookup is best-effort: a blocked or changed endpoint degrades to "no
 * translation" (and no fallback lyric), never to an error on the face.
 */
object NetEaseClient {

    private const val TAG = "FourierLyrics"
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64)"
    private const val REFERER = "https://music.163.com/"
    private const val COOKIE = "os=pc; appver=8.9.70"
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 8_000

    data class Track(
        /** NetEase's own timed original. */
        val lrc: String,
        /** The raw `tlyric` lane, timed to [lrc]; empty when the song has none. */
        val translation: String,
        val instrumental: Boolean,
    )

    /**
     * Finds the best NetEase entry for the playing track. Returns null when no
     * candidate scores above [LyricMatch.MATCH_FLOOR] or none carries timed text.
     */
    fun fetch(title: String, artist: String, album: String?, durationSec: Long): Track? {
        if (title.isBlank()) return null
        val ranked = search(title.trim(), artist.trim(), durationSec)
        if (ranked.isEmpty()) return null
        var instrumental: Track? = null
        for (candidate in ranked.take(LyricMatch.PROBE_LIMIT)) {
            val json = runCatching { lyric(candidate.id) }.getOrNull() ?: continue
            val lrc = json.optJSONObject("lrc")?.optString("lyric").orEmpty()
            val translation = json.optJSONObject("tlyric")?.optString("lyric").orEmpty()
            val lines = LyricsParser.parse(lrc)
            if (json.optBoolean("nolyric", false) ||
                (lines.size < 2 && LyricMatch.looksInstrumental(lrc))
            ) {
                if (instrumental == null) instrumental = Track("", "", true)
                continue
            }
            if (lines.size < 2) continue
            return Track(lrc, translation, false)
        }
        return instrumental
    }

    /** Re-stamps the translation lane onto the primary lyric's line times. */
    fun align(primaryLrc: String, translationLrc: String): String =
        LyricMatch.align(primaryLrc, translationLrc)

    private class Candidate(
        val id: Long,
        val score: Double,
    )

    /**
     * Searches the raw pair first, then the suffix-stripped core title with the
     * lead artist, then the title alone. Stops early once a confident match is
     * seen; otherwise returns every row above [MATCH_FLOOR], best first.
     */
    private fun search(title: String, artist: String, durationSec: Long): List<Candidate> {
        val coreTitle = LrclibClient.cleanTitle(title)
        val leadArtist = LrclibClient.primaryArtist(artist)
        val queries = buildList {
            if (artist.isNotBlank()) add(title to artist)
            if (coreTitle != title || leadArtist != artist) add(coreTitle to leadArtist)
            add(title to "")
        }.distinct()

        val bestById = LinkedHashMap<Long, Candidate>()
        var bestScore = 0.0
        for ((queryTitle, queryArtist) in queries) {
            val keyword = "$queryTitle $queryArtist".trim()
            if (keyword.isBlank()) continue
            val songs = runCatching { searchSongs(keyword) }.getOrNull() ?: continue
            for (index in 0 until songs.length()) {
                val song = songs.optJSONObject(index) ?: continue
                val id = song.optLong("id")
                if (id <= 0L) continue
                val score = score(title, artist, durationSec, song, index)
                if (score > (bestById[id]?.score ?: 0.0)) {
                    bestById[id] = Candidate(id, score)
                    if (score > bestScore) bestScore = score
                }
            }
            if (bestScore >= LyricMatch.CONFIDENT_SCORE) break
        }
        return bestById.values
            .filter { it.score >= LyricMatch.MATCH_FLOOR }
            .sortedByDescending { it.score }
    }

    private fun searchSongs(keyword: String): JSONArray {
        val body = "s=" + encode(keyword) + "&type=1&offset=0&limit=10&total=true"
        val attempts = listOf(
            "https://music.163.com/api/cloudsearch/pc",
            "https://music.163.com/api/search/get/web",
        )
        var lastError: Exception? = null
        for (url in attempts) {
            try {
                val json = JSONObject(post(url, body) ?: continue)
                val songs = json.optJSONObject("result")?.optJSONArray("songs")
                if (songs != null && songs.length() > 0) return songs
            } catch (e: Exception) {
                lastError = e
            }
        }
        lastError?.let { throw it }
        return JSONArray()
    }

    private fun lyric(songId: Long): JSONObject {
        val url = "https://music.163.com/api/song/lyric/v1?id=$songId" +
            "&cp=false&lv=-1&kv=-1&tv=-1&rv=-1&yv=-1"
        val body = get(url) ?: throw IllegalStateException("empty lyric response")
        return JSONObject(body)
    }

    private fun score(
        title: String,
        artist: String,
        durationSec: Long,
        song: JSONObject,
        rank: Int,
    ): Double = LyricMatch.score(
        title = title,
        artist = artist,
        durationSec = durationSec,
        candidateTitle = song.optString("name"),
        candidateArtists = artistNames(song),
        candidateDurationMs = durationMs(song),
        rank = rank,
    )

    private fun artistNames(song: JSONObject): Set<String> {
        val artists = song.optJSONArray("ar") ?: song.optJSONArray("artists")
            ?: return emptySet()
        val names = linkedSetOf<String>()
        for (index in 0 until artists.length()) {
            val name = LyricMatch.clean(artists.optJSONObject(index)?.optString("name").orEmpty())
            if (name.isNotEmpty()) names.add(name)
        }
        return names
    }

    private fun durationMs(song: JSONObject): Long {
        val dt = song.optLong("dt")
        if (dt > 0L) return dt
        return song.optLong("duration")
    }

    private fun post(url: String, body: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(url).openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Referer", REFERER)
            connection.setRequestProperty("Cookie", COOKIE)
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            read(connection)
        } catch (e: Exception) {
            Log.w(TAG, "NetEase search failed: ${e.message}")
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun get(url: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(url).openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Referer", REFERER)
            connection.setRequestProperty("Cookie", COOKIE)
            read(connection)
        } catch (e: Exception) {
            Log.w(TAG, "NetEase lyric failed: ${e.message}")
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun read(connection: HttpURLConnection): String? {
        val code = connection.responseCode
        if (code !in 200..299) {
            Log.w(TAG, "NetEase $code for ${connection.url}")
            return null
        }
        return connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())
}
