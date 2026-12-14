package com.fourierwatch.clock.lyrics

import kotlin.math.abs

/**
 * Song matching and translation alignment shared by the network lyric
 * sources (NetEase, QQ Music, Apple Music).
 *
 * The sources index the same recording differently: titles carry edition
 * suffixes, artists are split across fields, and durations are rounded. One
 * scorer keeps the acceptance bar identical across catalogues, so a source
 * cannot win a track another source would reject. A source may apply a higher
 * floor of its own when its catalogue is noisier.
 */
internal object LyricMatch {

    /** Lowest score that still counts as the same recording. */
    const val MATCH_FLOOR = 0.45

    /** At or above this score the search stops and accepts the row. */
    const val CONFIDENT_SCORE = 0.75

    /** One empty upload must not deny the track, so the top rows are probed. */
    const val PROBE_LIMIT = 3

    /** Longest gap a translation line may have from its original line. */
    private const val MAX_ALIGN_WINDOW_MS = 1_500L

    /** Grid offsets are bucketed this coarsely so a few ms of jitter still agree. */
    private const val OFFSET_BUCKET_MS = 100L

    /** Largest catalogue-to-catalogue grid shift considered; beyond it the match is suspect. */
    private const val MAX_GRID_OFFSET_MS = 20_000L

    /**
     * Scores one catalogue row against the playing track.
     *
     * The work name decides which song this is; edition labels only refine a
     * core that already matches, so "(Live)" cannot lift another song. A
     * duration within a few seconds adds confidence, a duration far off
     * subtracts it, and a missing duration leans on title and artist alone.
     */
    fun score(
        title: String,
        artist: String,
        durationSec: Long,
        candidateTitle: String,
        candidateArtists: Set<String>,
        candidateDurationMs: Long,
        rank: Int,
    ): Double {
        val targetTitle = clean(title)
        val candidateCleanTitle = clean(candidateTitle)
        if (targetTitle.isEmpty() || candidateCleanTitle.isEmpty()) return 0.0

        val coreTarget = clean(LrclibClient.cleanTitle(title))
        val coreCandidate = clean(LrclibClient.cleanTitle(candidateTitle))
        val titleScore = if (coreTarget.isNotEmpty() && coreCandidate.isNotEmpty()) {
            val core = similarity(coreTarget, coreCandidate)
            if (core >= 0.9) {
                core * 0.7 + similarity(targetTitle, candidateCleanTitle) * 0.3
            } else {
                core
            }
        } else {
            similarity(targetTitle, candidateCleanTitle)
        }
        if (titleScore < 0.35) return 0.0

        val targetArtists = artistNames(artist)
        var artistScore = 0.5
        if (targetArtists.isNotEmpty() && candidateArtists.isNotEmpty()) {
            artistScore = bestArtistScore(targetArtists, candidateArtists)
            if (artistScore < 0.35) return 0.0
        }

        val durationBonus = if (durationSec > 0L && candidateDurationMs > 0L) {
            val diff = abs(candidateDurationMs / 1000L - durationSec)
            when {
                diff <= 3L -> 0.2
                diff <= 8L -> 0.1
                diff > 35L -> -0.3
                else -> 0.0
            }
        } else {
            0.0
        }

        val durationKnown = durationSec > 0L
        val titleWeight = if (durationKnown) 0.6 else 0.75
        val artistWeight = if (durationKnown) 0.2 else 0.25
        val rankBonus = when (rank) {
            0 -> 0.03
            1 -> 0.02
            2 -> 0.01
            else -> 0.0
        }
        return (titleScore * titleWeight + artistScore * artistWeight +
            durationBonus + rankBonus).coerceIn(0.0, 1.0)
    }

    /** Every credited name in a player string, normalized for comparison. */
    fun artistNames(artist: String): Set<String> {
        val names = linkedSetOf<String>()
        artist.split("/", "、", "&", ",", "，", " feat. ", " ft. ", "feat.", "ft.")
            .map { clean(it) }
            .filterTo(names) { it.isNotEmpty() }
        return names
    }

    /** Lowercased letters and digits only; punctuation never affects a match. */
    fun clean(text: String): String =
        text.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), "")

    /**
     * Similarity of two cleaned strings. A shorter string contained in a
     * longer one counts highly when it covers at least half of it; otherwise
     * the Sørensen–Dice coefficient of character bigrams is used.
     */
    fun similarity(left: String, right: String): Double {
        if (left == right) return 1.0
        if (left.isEmpty() || right.isEmpty()) return 0.0
        val shorter = if (left.length <= right.length) left else right
        val longer = if (left.length <= right.length) right else left
        val contained = longer.contains(shorter) &&
            shorter.length >= 2 &&
            shorter.length.toDouble() / longer.length >= 0.5
        return if (contained) 0.85 else dice(left, right)
    }

    fun dice(left: String, right: String): Double {
        if (left.length < 2 || right.length < 2) return 0.0
        val pairsLeft = (0 until left.length - 1).map { left.substring(it, it + 2) }.toSet()
        val pairsRight = (0 until right.length - 1).map { right.substring(it, it + 2) }.toSet()
        val common = pairsLeft.intersect(pairsRight).size
        return 2.0 * common / (pairsLeft.size + pairsRight.size)
    }

    /** The best pairwise similarity between two credited-artist sets. */
    fun bestArtistScore(target: Set<String>, candidate: Set<String>): Double {
        if (target.any { it in candidate }) return 1.0
        var best = 0.0
        for (left in target) {
            for (right in candidate) {
                val score = similarity(left, right)
                if (score > best) best = score
            }
        }
        return best
    }

    /** True when a lyric body is a pure-music / karaoke notice, not real text. */
    fun looksInstrumental(lrc: String): Boolean {
        val lower = lrc.lowercase()
        return lower.contains("纯音乐") || lower.contains("純音樂") ||
            lower.contains("instrumental") || lower.contains("no lyrics") ||
            lower.contains("off vocal") || lower.contains("karaoke")
    }

    /**
     * Re-stamps a translation lane onto the primary lyric's line times, so the
     * face can resolve a line's translation with the same binary search it uses
     * for the lyric itself. Lines that have no translation, repeat the original
     * text, or sit farther than the local line spacing are dropped.
     *
     * Returns "" unless at least two lines could be aligned.
     */
    fun align(primaryLrc: String, translationLrc: String): String {
        if (primaryLrc.isBlank() || translationLrc.isBlank()) return ""
        val primary = LyricsParser.parse(primaryLrc)
        val translation = LyricsParser.parse(translationLrc)
        if (primary.isEmpty() || translation.isEmpty()) return ""

        val out = StringBuilder()
        var transIndex = 0
        var aligned = 0
        primary.forEachIndexed { index, line ->
            val window = alignmentWindow(primary, index)
            while (transIndex < translation.size &&
                translation[transIndex].timeMs < line.timeMs - window
            ) {
                transIndex++
            }
            // Take the nearest candidate inside the window, not the first one:
            // an extra translation line for a merged original line must not
            // steal this line's slot. When two primary lines share a timestamp
            // both consume their own candidate, and the face resolves the last
            // stamp for that timestamp — the same duplicate the face displays.
            var best = -1
            var bestDistance = Long.MAX_VALUE
            var scan = transIndex
            while (scan < translation.size && translation[scan].timeMs <= line.timeMs + window) {
                val distance = abs(translation[scan].timeMs - line.timeMs)
                if (distance < bestDistance) {
                    bestDistance = distance
                    best = scan
                }
                scan++
            }
            if (best < 0) return@forEachIndexed
            transIndex = best + 1
            val text = translation[best].text.trim()
            if (text.isEmpty() || text == "//" || text == line.text.trim()) return@forEachIndexed
            out.append('[').append(stamp(line.timeMs)).append(']').append(text).append('\n')
            aligned++
        }
        return if (aligned >= 2) out.toString() else ""
    }

    /**
     * Aligns a translation that is timed to [sourceLrc] onto [referenceLrc].
     *
     * Catalogues can time the same recording from a different intro offset, so
     * the line grid of [sourceLrc] is matched to [referenceLrc] first and the
     * translation is shifted by that offset before re-stamping. Without a
     * consistent grid shift the translation is dropped: a systematically
     * shifted lane is worse than no lane at all.
     */
    fun alignAcross(referenceLrc: String, sourceLrc: String, translationLrc: String): String {
        if (referenceLrc.isBlank() || sourceLrc.isBlank() || translationLrc.isBlank()) return ""
        val reference = LyricsParser.parse(referenceLrc)
        val source = LyricsParser.parse(sourceLrc)
        if (reference.isEmpty() || source.isEmpty()) return ""
        val offset = gridOffsetMs(source, reference) ?: return ""
        return align(referenceLrc, shift(translationLrc, offset))
    }

    /**
     * The shift that maps [source]'s line grid onto [reference]'s, found as the
     * most common line-to-line delta. Returns null unless enough lines share
     * one delta to trust it.
     */
    private fun gridOffsetMs(source: List<LyricLine>, reference: List<LyricLine>): Long? {
        if (source.size < 3 || reference.isEmpty()) return null
        val buckets = HashMap<Long, Int>()
        for (line in source) {
            for (ref in reference) {
                val delta = ref.timeMs - line.timeMs
                if (abs(delta) > MAX_GRID_OFFSET_MS) continue
                val bucket = Math.floorDiv(delta + OFFSET_BUCKET_MS / 2, OFFSET_BUCKET_MS) *
                    OFFSET_BUCKET_MS
                buckets[bucket] = (buckets[bucket] ?: 0) + 1
            }
        }
        val best = buckets.maxByOrNull { it.value } ?: return null
        return if (best.value >= maxOf(3, source.size / 3)) best.key else null
    }

    /** Re-stamps every translation line at its time plus [offsetMs]. */
    private fun shift(lrc: String, offsetMs: Long): String {
        if (offsetMs == 0L) return lrc
        val lines = LyricsParser.parse(lrc)
        if (lines.isEmpty()) return ""
        val out = StringBuilder()
        for (line in lines) {
            out.append('[').append(stamp((line.timeMs + offsetMs).coerceAtLeast(0L)))
                .append(']').append(line.text).append('\n')
        }
        return out.toString()
    }

    /**
     * Half the distance to the nearest neighbouring line, capped by the
     * alignment ceiling. Capping at the midpoint — with no fixed floor — is
     * what keeps two adjacent windows from claiming the same translation line.
     */
    private fun alignmentWindow(lines: List<LyricLine>, index: Int): Long {
        val current = lines[index].timeMs
        val gap = listOfNotNull(
            lines.getOrNull(index - 1)?.let { abs(current - it.timeMs) },
            lines.getOrNull(index + 1)?.let { abs(it.timeMs - current) },
        ).minOrNull() ?: return MAX_ALIGN_WINDOW_MS
        return (gap / 2).coerceIn(1L, MAX_ALIGN_WINDOW_MS)
    }

    private fun stamp(timeMs: Long): String =
        String.format(
            java.util.Locale.ROOT,
            "%02d:%02d.%03d",
            timeMs / 60_000,
            (timeMs % 60_000) / 1_000,
            timeMs % 1_000,
        )
}
