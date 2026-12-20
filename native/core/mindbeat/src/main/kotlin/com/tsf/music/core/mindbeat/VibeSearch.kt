package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Vibe Search (§9.8) — the NLP mode for Search, ported verbatim from
 * `src/ai/surfaces/search.ts`.
 */

data class VibeShortcut(val label: String, val query: String)

data class VibeResult(
    val tracks: List<Track>,
    val intent: Intent,
    val shortcut: VibeShortcut? = null,
)

/** Levenshtein-lite: single-edit tolerance for typo'd moods ("sahd"→"sad"). */
private fun fuzzyMood(word: String): String? {
    val w = word.lowercase(Locale.ROOT)
    for (mo in MOOD_PRIORS) {
        for (mword in mo.words) {
            if (editDistance(w, mword) <= 1 && w.length >= 3) return mo.key
        }
    }
    return null
}

private fun editDistance(a: String, b: String): Int {
    if (abs(a.length - b.length) > 1) return 9
    val dp = Array(a.length + 1) { IntArray(b.length + 1) }
    for (i in 0..a.length) dp[i][0] = i
    for (j in 0..b.length) dp[0][j] = j
    for (i in 1..a.length) {
        for (j in 1..b.length) {
            dp[i][j] = minOf(
                dp[i - 1][j] + 1,
                dp[i][j - 1] + 1,
                dp[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1,
            )
        }
    }
    return dp[a.length][b.length]
}

suspend fun vibeSearch(catalog: CatalogApi, query: String, limit: Int = 20): VibeResult {
    var intent = parseIntent(query)

    // Typo rescue: if nothing parsed, try fuzzy mood words.
    if (intent.moods.isEmpty() && intent.artists.isEmpty()) {
        val hit = query.lowercase(Locale.ROOT)
            .split(Regex("\\s+"))
            .mapNotNull { fuzzyMood(it) }
            .firstOrNull()
        if (hit != null) intent = parseIntent(hit)
    }

    // Similarity shortcut: "songs like X" / "X jaise gaane".
    val lower = query.lowercase(Locale.ROOT)
    val likeMatch = Regex("(?:songs? like|like|jaise gaane)\\s+(.+)").find(lower)
        ?: Regex("(.+?)\\s+(?:jaise gaane|type songs?|similar)").find(lower)
    var shortcut: VibeShortcut? = null
    if (likeMatch != null) {
        val term = likeMatch.groupValues[1].trim()
        shortcut = VibeShortcut(label = "More like $term", query = term)
    }

    val searchQueries = mutableListOf<String>()
    if (shortcut != null) searchQueries.add(shortcut.query)
    if (intent.artists.isNotEmpty()) searchQueries.addAll(intent.artists.take(2))
    val moodBits = intent.moods.mapNotNull { k -> MOOD_PRIORS.find { it.key == k } }
    if (moodBits.isNotEmpty()) {
        searchQueries.add(
            "${moodBits.joinToString(" ") { it.key }} ${intent.languages.firstOrNull() ?: ""} songs".trim(),
        )
    }
    if (searchQueries.isEmpty()) searchQueries.add(query)

    val perQueryLimit = ceil(limit * 0.8).toInt()
    val results = coroutineScope {
        searchQueries.take(4).map { q ->
            async {
                try {
                    catalog.search(q, perQueryLimit)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    emptyList()
                }
            }
        }.awaitAll()
    }

    val seen = HashSet<String>()
    val tracks = mutableListOf<Track>()
    for (r in results) {
        for (t in r) {
            if (!seen.add(t.id)) continue
            tracks.add(t)
        }
    }

    val targetE = intent.energyTarget
        ?: (if (moodBits.isNotEmpty()) moodBits.sumOf { it.energy } / moodBits.size else 0.5)
    val targetV = if (moodBits.isNotEmpty()) moodBits.sumOf { it.valence } / moodBits.size else 0.5
    val ranked = tracks
        .map { t ->
            val f = estimateFeatures(artist = t.artist, title = t.title, album = t.album)
            var s = 0.0
            if (intent.artists.any { t.artist.lowercase(Locale.ROOT).contains(it.lowercase(Locale.ROOT)) }) s += 6.0
            s += maxOf(0.0, 5.0 - abs(f.energy - targetE) * 10.0)
            s += maxOf(0.0, 4.0 - abs(f.valence - targetV) * 8.0)
            t to s
        }
        .sortedWith(compareByDescending<Pair<Track, Double>> { it.second })
        .map { it.first }
        .take(limit)

    return VibeResult(tracks = ranked, intent = intent, shortcut = shortcut)
}
