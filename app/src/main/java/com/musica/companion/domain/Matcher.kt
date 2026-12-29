package com.musica.companion.domain

import com.musica.companion.data.AlbumSummary
import com.musica.companion.data.LocalAudio
import com.musica.companion.data.MatchResult
import com.musica.companion.data.MatchStatus
import com.musica.companion.data.TrackRef
import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

/**
 * Pure, Android-independent matching logic.
 *
 * Spotify metadata (titles/artists/albums) is compared against the user's own
 * locally stored audio files. No audio is downloaded, recorded, or decoded.
 */
object Matcher {

    const val OWNED_THRESHOLD = 0.84
    const val MAYBE_THRESHOLD = 0.68

    // Filler words and guest-credit markers only; title words like mix/edit/version/single stay meaningful.
    private val noiseTokens = setOf(
        "the", "a", "an", "and", "of", "in", "on", "to", "for", "with",
        "feat", "ft", "featuring",
    )

    // Tags that describe packaging/metadata rather than a different recording.
    private val metadataTags = setOf(
        "remaster", "remastered", "remastering", "deluxe", "bonus", "track", "explicit", "clean",
        "official", "video", "audio", "lyrics", "hd", "hq", "hi", "res", "lossless",
        "edition", "anniversary", "expanded", "reissue", "version", "from",
    )

    private val bracketedNoise = Regex("""\(([^)]*)\)|\[([^\]]*)\]""", RegexOption.IGNORE_CASE)

    private fun isMetadataOnlyBracket(inner: String): Boolean {
        val words = inner.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return false
        return words.all { it in metadataTags || it.matches(Regex("\\d{2,4}")) }
    }

    /** Lowercase, de-accent, strip edition packaging tags while keeping meaningful mix/edit/live tags. */
    fun normalize(input: String): String {
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFKD)
        val ascii = decomposed.replace(Regex("\\p{M}"), "")
            .lowercase()
            .replace('&', ' ')
            .replace("feat.", " feat ")
            .replace("ft.", " ft ")
        val unbracketed = bracketedNoise.replace(ascii) { m ->
            val inner = (m.groupValues[1].ifEmpty { m.groupValues[2] })
            if (isMetadataOnlyBracket(inner)) " " else " $inner "
        }
        val cleaned = unbracketed.replace(Regex("[^a-z0-9\\s]"), " ")
        return cleaned.replace(Regex("\\s+"), " ").trim()
    }

    fun tokens(normalized: String): Set<String> =
        normalized.split(' ')
            .filter { it.isNotBlank() && it !in noiseTokens }
            .toSet()

    private fun dice(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val intersection = a.intersect(b).size
        return 2.0 * intersection / (a.size + b.size)
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(min(prev[j] + 1, curr[j - 1] + 1), prev[j - 1] + cost)
            }
            val swap = prev; prev = curr; curr = swap
        }
        return prev[b.length]
    }

    private fun charSimilarity(a: String, b: String): Double {
        if (a.isEmpty() && b.isEmpty()) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val dist = levenshtein(a, b)
        return 1.0 - dist.toDouble() / max(a.length, b.length)
    }

    /** Similarity of two song titles, tolerant of remaster suffixes and punctuation. */
    fun titleSimilarity(left: String, right: String): Double {
        val a = normalize(left)
        val b = normalize(right)
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0

        val ta = tokens(a)
        val tb = tokens(b)
        val tokenScore = dice(ta, tb)
        val charScore = charSimilarity(a, b)

        // No containment bonus: extra words like "Edit", "Live", "Remix" describe a different cut.
        return min(1.0, 0.62 * tokenScore + 0.38 * charScore)
    }

    private fun splitArtists(value: String): List<String> =
        value.split(Regex("""\s*(?:,|&|\band\b|\bfeat\.?\b|\bft\.?\b|\bfeaturing\b|\bx\b|\bvs\.?\b)\s*""", RegexOption.IGNORE_CASE))
            .map { normalize(it) }
            .filter { it.isNotBlank() }

    /** Similarity of two artist credit strings, handling multi-artist credits. */
    fun artistSimilarity(left: String, right: String): Double {
        val a = normalize(left)
        val b = normalize(right)
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0

        val artistsA = splitArtists(left)
        val artistsB = splitArtists(right)
        var best = 0.0
        for (x in artistsA) {
            for (y in artistsB) {
                val t = dice(tokens(x), tokens(y)) * 0.6 + charSimilarity(x, y) * 0.4
                if (t > best) best = t
            }
        }
        val full = dice(tokens(a), tokens(b)) * 0.6 + charSimilarity(a, b) * 0.4
        return max(best, full)
    }

    /** Overall confidence that a Spotify track and a local file are the same recording. */
    fun score(spotify: TrackRef, local: LocalAudio): Double {
        val title = titleSimilarity(spotify.title, local.title)
        val artist = artistSimilarity(spotify.artist, local.artist)
        val spotifyArtistUnknown = spotify.artist.isBlank() ||
            spotify.artist.equals("Unknown artist", ignoreCase = true)
        val localArtistUnknown = local.artist.isBlank() ||
            local.artist.equals("Unknown artist", ignoreCase = true)

        // When either side has no artist metadata, judge on title alone; otherwise
        // artist disagreement protects against covers of the same song.
        var result = if (spotifyArtistUnknown || localArtistUnknown) {
            title
        } else {
            0.68 * title + 0.32 * artist
        }

        // A matching album adds a small confidence boost.
        if (spotify.album.isNotBlank() && local.album.isNotBlank()) {
            val albumSim = titleSimilarity(spotify.album, local.album)
            if (albumSim >= 0.8) result += 0.04
        }

        // Same title by a completely different artist is usually a cover, not the track.
        if (!spotifyArtistUnknown && !localArtistUnknown && artist < 0.30) {
            result = min(result, 0.58)
        }

        return min(1.0, result)
    }

    /**
     * Matches every Spotify track to its best local file using a token inverted
     * index so large libraries stay fast.
     */
    fun match(spotify: List<TrackRef>, local: List<LocalAudio>): List<MatchResult> {
        val index = HashMap<String, MutableList<Int>>()
        val localNormTitles = ArrayList<String>(local.size)
        for ((i, file) in local.withIndex()) {
            val norm = normalize(file.title)
            localNormTitles.add(norm)
            for (token in tokens(norm)) {
                index.getOrPut(token) { mutableListOf() }.add(i)
            }
        }

        return spotify.map { track ->
            val trackTokens = tokens(normalize(track.title))
            val candidates = HashSet<Int>()
            // Use rarest tokens first and skip very common words ("love", "night") once we have candidates.
            val sortedTokens = trackTokens.filter { index.containsKey(it) }.sortedBy { index[it]!!.size }
            var usedTokens = 0
            for (token in sortedTokens) {
                val postings = index[token]!!
                if (candidates.isNotEmpty() && postings.size > 400) continue
                candidates.addAll(postings)
                usedTokens++
                if (candidates.size >= 1_500 || usedTokens >= 4) break
            }
            // Fallback for CJK/identifier-only titles with no latin tokens.
            if (candidates.isEmpty() && local.isNotEmpty()) {
                val exact = normalize(track.title)
                localNormTitles.forEachIndexed { idx, t -> if (t == exact) candidates.add(idx) }
            }

            var bestConfidence = 0.0
            var bestFile: LocalAudio? = null
            for (idx in candidates) {
                val s = score(track, local[idx])
                if (s > bestConfidence) {
                    bestConfidence = s
                    bestFile = local[idx]
                }
            }
            val status = when {
                bestConfidence >= OWNED_THRESHOLD -> MatchStatus.OWNED
                bestConfidence >= MAYBE_THRESHOLD -> MatchStatus.MAYBE
                else -> MatchStatus.MISSING
            }
            MatchResult(
                track = track,
                status = status,
                confidence = bestConfidence,
                matchedLocal = if (status == MatchStatus.MISSING) null else bestFile,
            )
        }
    }

    /** Aggregates track results into album-level ownership (60% coverage = album owned). */
    fun albumSummaries(results: List<MatchResult>): List<AlbumSummary> {
        return results
            .filter { it.track.album.isNotBlank() }
            .groupBy { normalize("${it.track.artist}::${it.track.album}") }
            .map { (_, group) ->
                val first = group.first().track
                val owned = group.count { it.status == MatchStatus.OWNED }
                val maybe = group.count { it.status == MatchStatus.MAYBE }
                val coverage = owned.toFloat() / group.size
                val status = when {
                    coverage >= 0.60f -> MatchStatus.OWNED
                    (owned + maybe).toFloat() / group.size >= 0.60f -> MatchStatus.MAYBE
                    else -> MatchStatus.MISSING
                }
                AlbumSummary(
                    artist = first.artist,
                    album = first.album,
                    totalTracks = group.size,
                    ownedTracks = owned,
                    status = status,
                )
            }
            .sortedWith(compareBy({ it.artist }, { it.album }))
    }

    /** Shopping checklist: only confirmed MISSING tracks, with album names when known. */
    fun checklistText(results: List<MatchResult>): String = buildString {
        appendLine("# Musica Companion - missing tracks (Artist - Title - Album)")
        appendLine("# Buy DRM-free copies on Bandcamp, Amazon MP3, Qobuz or iTunes Store")
        appendLine()
        results.filter { it.status == MatchStatus.MISSING }
            .sortedWith(compareBy({ it.track.artist }, { it.track.title }))
            .forEach { result ->
                val album = result.track.album.takeIf {
                    it.isNotBlank() && !it.equals("Unknown Album", ignoreCase = true)
                }
                appendLine(
                    listOfNotNull(
                        result.track.artist.takeIf { it.isNotBlank() },
                        result.track.title,
                        album,
                    ).joinToString(" - "),
                )
            }
    }
}
