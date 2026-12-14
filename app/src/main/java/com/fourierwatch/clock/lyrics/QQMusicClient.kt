package com.fourierwatch.clock.lyrics

import android.util.Base64
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import org.json.JSONArray
import org.json.JSONObject

/**
 * QQ Music's public `musicu.fcg` endpoints, the third lyric source.
 *
 * QQ answers both the original and a timed translation (`trans`) as base64
 * LRC when the request asks for plain lyrics (`qrc=0, crypt=0`). Asking for
 * QRC would return an encrypted payload whose decryption is not worth porting:
 * the face shows one line at a time and never uses word-level timing.
 *
 * Search answers from several hosts depending on region and network. The
 * desktop endpoint on `u.y.qq.com` is tried first, then the mobile lite
 * payload, the `shu6` desktop host, a lite GET and finally the web search;
 * each attempt is isolated so one dead host cannot hide the others.
 */
object QQMusicClient {

    private const val TAG = "FourierLyrics"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:109.0) Gecko/20100101 Firefox/115.0"
    private const val REFERER = "https://y.qq.com/n/ryqq/search"
    private const val ORIGIN = "https://y.qq.com"
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 8_000

    private const val MUSICU_URL = "https://u.y.qq.com/cgi-bin/musicu.fcg"
    private const val MUSICU_DESKTOP_URL = "https://shu6.y.qq.com/cgi-bin/musicu.fcg"
    private const val WEB_SEARCH_URL = "https://c.y.qq.com/soso/fcgi-bin/search_for_qq_cp"

    /** Rows this far below the best score are still probed for a lyric. */
    private const val PROBE_SCORE_SLACK = 0.15

    data class Track(
        /** The timed original LRC. */
        val lrc: String,
        /** The raw `trans` lane, timed to [lrc]; empty when the song has none. */
        val translation: String,
        val instrumental: Boolean,
    )

    /**
     * Finds the best QQ Music entry for the playing track. Returns null when no
     * candidate scores above [LyricMatch.MATCH_FLOOR] or none carries timed text.
     */
    fun fetch(title: String, artist: String, album: String?, durationSec: Long): Track? {
        if (title.isBlank()) return null
        val ranked = search(title.trim(), artist.trim(), durationSec)
        if (ranked.isEmpty()) return null
        var instrumental: Track? = null
        for ((row, _) in ranked) {
            val track = runCatching { lyric(row, title, artist, album, durationSec) }
                .getOrNull() ?: continue
            if (track.instrumental) {
                if (instrumental == null) instrumental = track
                continue
            }
            if (LyricsParser.parse(track.lrc).size < 2) continue
            return track
        }
        return instrumental
    }

    private data class Row(
        val mid: String,
        val songId: Long,
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
    )

    /**
     * Searches the raw pair first, then the suffix-stripped core title with the
     * lead artist, then the title alone. Stops early once a confident match is
     * seen; otherwise returns the rows worth probing, best first.
     */
    private fun search(title: String, artist: String, durationSec: Long): List<Pair<Row, Double>> {
        val coreTitle = LrclibClient.cleanTitle(title)
        val leadArtist = LrclibClient.primaryArtist(artist)
        val queries = buildList {
            if (artist.isNotBlank()) add(title to artist)
            if (coreTitle != title || leadArtist != artist) add(coreTitle to leadArtist)
            add(title to "")
        }.distinct()

        val bestByMid = LinkedHashMap<String, Pair<Row, Double>>()
        var bestScore = 0.0
        for ((queryTitle, queryArtist) in queries) {
            val keyword = "$queryTitle $queryArtist".trim()
            if (keyword.isBlank()) continue
            val rows = searchSongs(keyword)
            rows.forEachIndexed { index, row ->
                val score = LyricMatch.score(
                    title = title,
                    artist = artist,
                    durationSec = durationSec,
                    candidateTitle = row.title,
                    candidateArtists = LyricMatch.artistNames(row.artist),
                    candidateDurationMs = row.durationMs,
                    rank = index,
                )
                val key = row.mid.ifBlank { row.songId.toString() }
                if (score > (bestByMid[key]?.second ?: 0.0)) bestByMid[key] = row to score
                if (score > bestScore) bestScore = score
            }
            if (bestScore >= LyricMatch.CONFIDENT_SCORE) break
        }

        val ranked = bestByMid.values
            .filter { it.second >= LyricMatch.MATCH_FLOOR }
            .sortedByDescending { it.second }
        if (ranked.isEmpty()) return emptyList()
        val probeFloor = maxOf(LyricMatch.MATCH_FLOOR, ranked.first().second - PROBE_SCORE_SLACK)
        return ranked.filter { it.second >= probeFloor }.take(LyricMatch.PROBE_LIMIT)
    }

    /** First endpoint that returns rows wins; failures are isolated per strategy. */
    private fun searchSongs(keyword: String): List<Row> {
        val strategies = listOf<() -> List<Row>>(
            { searchDesktop(keyword, MUSICU_URL) },
            { searchLitePost(keyword) },
            { searchDesktop(keyword, MUSICU_DESKTOP_URL) },
            { searchLiteGet(keyword) },
            { searchWeb(keyword) },
        )
        for (strategy in strategies) {
            val rows = runCatching { strategy() }.getOrNull()
            if (!rows.isNullOrEmpty()) return rows
        }
        return emptyList()
    }

    private fun searchDesktop(keyword: String, url: String): List<Row> {
        val payload = JSONObject().apply {
            put("comm", desktopComm())
            put("req", JSONObject().apply {
                put("module", "music.search.SearchCgiService")
                put("method", "DoSearchForQQMusicDesktop")
                put("param", JSONObject().apply {
                    put("search_id", System.currentTimeMillis().toString())
                    put("query", keyword)
                    put("search_type", 0)
                    put("num_per_page", 10)
                    put("page_num", 1)
                    put("grp", 1)
                })
            })
        }
        return rowsOf(postJson(url, payload))
    }

    private fun searchLitePost(keyword: String): List<Row> {
        val payload = JSONObject().apply {
            put("comm", qqComm())
            put("req_0", JSONObject().apply {
                put("module", "music.search.SearchCgiService")
                put("method", "DoSearchForQQMusicLite")
                put("param", JSONObject().apply {
                    put("search_id", System.currentTimeMillis().toString())
                    put("remoteplace", "search.android.keyboard")
                    put("query", keyword)
                    put("search_type", 0)
                    put("num_per_page", 10)
                    put("page_num", 1)
                    put("highlight", 0)
                    put("nqc_flag", 0)
                    put("page_id", 1)
                    put("grp", 1)
                })
            })
        }
        return rowsOf(postJson(MUSICU_URL, payload))
    }

    private fun searchLiteGet(keyword: String): List<Row> {
        val payload = JSONObject().apply {
            put("comm", JSONObject().apply {
                put("ct", "19")
                put("cv", "1859")
                put("uin", "0")
            })
            put("req", JSONObject().apply {
                put("module", "music.search.SearchCgiService")
                put("method", "DoSearchForQQMusicLite")
                put("param", JSONObject().apply {
                    put("search_type", 0)
                    put("query", keyword)
                    put("page_num", 1)
                    put("num_per_page", 10)
                })
            })
        }
        val url = "$MUSICU_URL?format=json&data=" + encode(payload.toString())
        return rowsOf(getJson(url))
    }

    private fun searchWeb(keyword: String): List<Row> {
        val url = "$WEB_SEARCH_URL?format=json&aggr=1&w=" + encode(keyword) + "&n=10&p=1"
        val root = getJson(url) ?: return emptyList()
        val list = root.optJSONObject("data")
            ?.optJSONObject("song")
            ?.optJSONArray("list")
            ?: return emptyList()
        val rows = mutableListOf<Row>()
        for (index in 0 until list.length()) {
            val item = list.optJSONObject(index) ?: continue
            val mid = item.optString("songmid")
            val title = item.optString("songname")
            if (mid.isBlank() || title.isBlank()) continue
            rows += Row(
                mid = mid,
                songId = item.optLong("songid"),
                title = title,
                artist = webArtists(item.optJSONArray("singer")),
                album = item.optString("albumname"),
                durationMs = item.optLong("interval").takeIf { it > 0L }?.times(1_000L) ?: 0L,
            )
        }
        return rows
    }

    /**
     * Reads the musicu song list and the `grp` versions of each row (live,
     * remaster, another album) so scoring can pick the edition the player has.
     */
    private fun rowsOf(root: JSONObject?): List<Row> {
        if (root == null) return emptyList()
        val bodies = listOfNotNull(
            root.optJSONObject("req_0")?.optJSONObject("data")?.optJSONObject("body"),
            root.optJSONObject("req")?.optJSONObject("data")?.optJSONObject("body"),
            root.optJSONObject("data")?.optJSONObject("body"),
        )
        for (body in bodies) {
            val list = body.optJSONObject("song")?.optJSONArray("list")
            val items = if (list != null && list.length() > 0) list else body.optJSONArray("item_song")
            if (items != null && items.length() > 0) return expand(items)
        }
        return emptyList()
    }

    private fun expand(items: JSONArray): List<Row> {
        val rows = mutableListOf<Row>()
        val seen = HashSet<String>()
        fun add(item: JSONObject?) {
            val row = item?.let(::rowOf) ?: return
            val key = row.mid.ifBlank { row.songId.toString() }
            if (key.isNotBlank() && key != "0" && seen.add(key)) rows += row
        }
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            add(item)
            val group = item.optJSONArray("grp") ?: continue
            for (groupIndex in 0 until group.length()) add(group.optJSONObject(groupIndex))
        }
        return rows
    }

    private fun rowOf(item: JSONObject): Row? {
        val mid = item.optString("mid").ifBlank { item.optString("songmid") }
        val title = item.optString("title").ifBlank { item.optString("name") }
        if (mid.isBlank() || title.isBlank()) return null
        val songId = item.optLong("id").takeIf { it > 0L } ?: item.optLong("songid")
        val album = item.optJSONObject("album")?.let {
            it.optString("name").ifBlank { it.optString("title") }
        }.orEmpty()
        val interval = item.optLong("interval")
        val durationMs = if (interval > 0L) interval * 1_000L else item.optLong("interval_ms")
        return Row(
            mid = mid,
            songId = songId,
            title = title,
            artist = musicuArtists(item.optJSONArray("singer")),
            album = album,
            durationMs = durationMs,
        )
    }

    private fun musicuArtists(singers: JSONArray?): String {
        if (singers == null) return ""
        val names = mutableListOf<String>()
        for (index in 0 until singers.length()) {
            val name = singers.optJSONObject(index)?.optString("name").orEmpty().trim()
            if (name.isNotEmpty()) names += name
        }
        return names.joinToString("/")
    }

    private fun webArtists(singers: JSONArray?): String {
        if (singers == null) return ""
        val names = mutableListOf<String>()
        for (index in 0 until singers.length()) {
            val name = singers.optJSONObject(index)?.optString("name").orEmpty().trim()
            if (name.isNotEmpty()) names += name
        }
        return names.joinToString("/")
    }

    private fun lyric(
        row: Row,
        title: String,
        artist: String,
        album: String?,
        durationSec: Long,
    ): Track? {
        val attempts = listOf(
            MUSICU_URL to qqComm(),
            MUSICU_URL to desktopComm(),
            MUSICU_DESKTOP_URL to desktopComm(),
        )
        for ((url, comm) in attempts) {
            val root = runCatching {
                postJson(url, lyricPayload(row, title, artist, album, durationSec, comm))
            }.getOrNull() ?: continue
            val data = root.optJSONObject("req_0")?.optJSONObject("data")
                ?: root.optJSONObject("req")?.optJSONObject("data")
                ?: continue
            val lrc = decodeLyric(data.optString("lyric"))
            if (lrc.isBlank()) {
                if (data.optInt("nolyric", 0) == 1 || data.optInt("pureMusic", 0) == 1) {
                    return Track("", "", true)
                }
                continue
            }
            val lines = LyricsParser.parse(lrc)
            if (lines.size < 2) {
                if (LyricMatch.looksInstrumental(lrc)) return Track("", "", true)
                continue
            }
            return Track(lrc, decodeLyric(data.optString("trans")), false)
        }
        return null
    }

    private fun lyricPayload(
        row: Row,
        title: String,
        artist: String,
        album: String?,
        durationSec: Long,
        comm: JSONObject,
    ): JSONObject = JSONObject().apply {
        put("comm", comm)
        put("req_0", JSONObject().apply {
            put("module", "music.musichallSong.PlayLyricInfo")
            put("method", "GetPlayLyricInfo")
            put("param", JSONObject().apply {
                put("songMID", row.mid)
                put("songID", row.songId)
                put("songName", base64(title))
                put("singerName", base64(artist))
                album?.takeIf { it.isNotBlank() }?.let { put("albumName", base64(it)) }
                if (durationSec > 0L) put("interval", durationSec)
                // Plain LRC, not QRC: the face uses line timing only.
                put("crypt", 0)
                put("qrc", 0)
                put("roma", 0)
                put("trans", 1)
                put("cv", 2111)
                put("ct", 19)
                put("lrc_t", 0)
                put("qrc_t", 0)
                put("roma_t", 0)
                put("trans_t", 0)
                put("type", 0)
            })
        })
    }

    private fun qqComm(): JSONObject = JSONObject().apply {
        put("ct", "11")
        put("cv", "1003006")
        put("v", "1003006")
        put("os_ver", "15")
        put("phonetype", "24122RKC7C")
        put("tmeAppID", "qqmusiclight")
        put("nettype", "NETWORK_WIFI")
    }

    private fun desktopComm(): JSONObject = JSONObject().apply {
        put("ct", "19")
        put("cv", "1873")
        put("uin", "0")
    }

    private fun base64(value: String): String =
        Base64.encodeToString(value.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)

    /**
     * QQ returns base64 LRC. A value that is not base64 is kept as-is, so a
     * changed endpoint that starts returning plain text still works.
     */
    private fun decodeLyric(value: String): String {
        if (value.isBlank()) return ""
        val bytes = runCatching { Base64.decode(value, Base64.DEFAULT) }.getOrNull()
            ?: return value
        val text = decodeText(bytes)
        return if (text.contains('\n') || text.contains("[00:") || text.contains("[ti:")) {
            text
        } else {
            text.ifBlank { value }
        }
    }

    private fun postJson(url: String, payload: JSONObject): JSONObject? {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(url).openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Referer", REFERER)
            connection.setRequestProperty("Origin", ORIGIN)
            connection.setRequestProperty("Accept", "application/json, text/plain, */*")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.outputStream.use { it.write(payload.toString().toByteArray(StandardCharsets.UTF_8)) }
            val body = readText(connection) ?: return null
            if (body.isBlank()) null else JSONObject(body)
        } catch (e: Exception) {
            Log.w(TAG, "QQ Music request failed: ${e.message}")
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun getJson(url: String): JSONObject? {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(url).openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Referer", "https://y.qq.com/")
            val body = readText(connection) ?: return null
            if (body.isBlank()) null else JSONObject(body)
        } catch (e: Exception) {
            Log.w(TAG, "QQ Music search failed: ${e.message}")
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun readText(connection: HttpURLConnection): String? {
        val code = connection.responseCode
        if (code !in 200..299) {
            Log.w(TAG, "QQ Music $code for ${connection.url}")
            return null
        }
        val bytes = connection.inputStream.use { it.readBytes() }
        return decodeText(bytes)
    }

    /**
     * QQ hosts answer in UTF-8, but a regional mirror has been seen returning
     * GB18030. Strict UTF-8 first keeps mojibake out; GB18030 is the fallback
     * that still renders Chinese text.
     */
    private fun decodeText(bytes: ByteArray): String {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return runCatching { decoder.decode(ByteBuffer.wrap(bytes)).toString() }
            .getOrElse { String(bytes, Charset.forName("GB18030")) }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())
}
