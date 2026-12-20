package com.tsf.music.core.mindbeat

import java.util.Locale

/**
 * BAR 3.7 — dynamic intelligent home feed queries. Pure port of
 * `mindbeat.feedSongQueries()` + `searchVibeContext()` in `src/ai/mindbeat.ts`.
 */

fun feedSongQueries(profile: TasteProfile, session: SessionState?, disabled: Boolean): List<String> {
    if (disabled) return emptyList()
    val queries = mutableListOf<String>()
    val vibe = session?.vibe?.wire ?: VibeState.WARMUP.wire
    val vibeWords: Map<String, List<String>> = mapOf(
        "WIND_DOWN" to listOf("lofi", "soft", "melancholy", "unplugged"),
        "PEAK" to listOf("party", "workout", "high energy"),
        "FLOW" to listOf("hits", "vibes"),
        "SKIP_STORM" to listOf("calm", "smooth"),
    )
    val moodWords = vibeWords[vibe] ?: emptyList()
    // Real genre affinities only — internal __mood buckets are excluded.
    val genres = profile.genres.entries
        .filter { (g, e) -> !g.startsWith("__") && e.w > 0.5 }
        .sortedByDescending { it.value.w }
        .take(3)
        .map { it.key }
    val langs = profile.languages.entries
        .sortedByDescending { it.value.w }
        .take(2)
        .map { it.key }
    for (g in genres) {
        if (moodWords.isNotEmpty()) queries.add("${moodWords[0]} $g")
        queries.add("$g songs")
    }
    for (l in langs) {
        if (moodWords.size > 1) queries.add("${moodWords[1]} $l songs")
        queries.add("$l ${if (vibe == "PEAK") "party" else "hits"}")
    }
    return queries
        .map { it.replace(Regex("\\s+"), " ").trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .take(12)
}

data class SearchVibeContext(
    val targetEnergy: Double,
    val maxBonus: Double,
)

fun searchVibeContext(session: SessionState?, disabled: Boolean): SearchVibeContext? {
    if (disabled) return null
    val vibe = session?.vibe?.wire ?: return null
    val target = SearchVibe.TARGET_ENERGY[vibe] ?: return null
    return SearchVibeContext(targetEnergy = target, maxBonus = SearchVibe.MAX_BONUS)
}
