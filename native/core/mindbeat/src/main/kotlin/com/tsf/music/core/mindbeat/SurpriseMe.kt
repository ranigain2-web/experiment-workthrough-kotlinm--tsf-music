package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.SafetyFilter
import com.tsf.music.core.model.Track
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

/**
 * SURPRISE ME (Wave C · C3) — the honest escape hatch from the filter
 * bubble, ported verbatim from `src/ai/surfaces/surpriseMe.ts`.
 */

/** Deterministic string hash (xmur3) → 32-bit unsigned seed for mulberry32. */
fun hashSeed(seed: String): Long {
    var h = 1779033703 xor seed.length
    for (ch in seed) {
        h = (h xor ch.code) * 3432918353L.toInt()
        h = (h shl 13) or (h ushr 19)
    }
    h = (h xor (h ushr 16)) * 2246822507L.toInt()
    h = (h xor (h ushr 13)) * 3266489909L.toInt()
    h = h xor (h ushr 16)
    return h.toLong() and 0xFFFFFFFFL
}

/** The profile's top-N genre names (normalized lowercase). */
fun topGenres(profile: TasteProfile, n: Int): List<String> {
    return profile.genres.entries
        .sortedByDescending { it.value.w }
        .take(n)
        .map { it.key.trim().lowercase(Locale.ROOT) }
        .filter { it.isNotEmpty() }
}

data class SurpriseOpts(
    val now: Long? = null,
    val seed: String? = null,
    val excludeIds: List<String> = emptyList(),
)

/**
 * Pick ONE surprise track from the catalog pool. Returns null honestly
 * when nothing qualifies.
 */
fun pickSurprise(
    profile: TasteProfile,
    session: SessionState,
    catalog: List<Track>,
    opts: SurpriseOpts = SurpriseOpts(),
    disabled: Boolean = false,
): Track? {
    if (disabled) return null
    val now = opts.now ?: System.currentTimeMillis()
    val exclude = opts.excludeIds.toSet()
    val sessionEnergy = sessionEnergyOf(session)
    val bubble = topGenres(profile, SURPRISE_TOP_GENRE_COUNT)
    val profileHasGenres = bubble.isNotEmpty()

    val clean = SafetyFilter.filterClean(catalog)
    val qualifying = mutableListOf<Track>()
    for (track in clean) {
        if (exclude.contains(track.id)) continue
        val energy = estimateFeatures(
            artist = track.artist,
            title = track.title,
            album = track.album,
        ).energy
        if (abs(energy - sessionEnergy) > SURPRISE_ENERGY_BAND) continue
        if (artistAffinity(profile, track.artist, now) >= SURPRISE_AFFINITY_FLOOR) continue
        val genre = (track.genre ?: "").trim().lowercase(Locale.ROOT)
        if (profileHasGenres && (genre.isEmpty() || bubble.contains(genre))) continue
        qualifying.add(track)
    }

    if (qualifying.isEmpty()) return null
    val seed = opts.seed ?: "${session.id}:$now"
    val rand = seededRandom(hashSeed(seed))
    val idx = floor(rand() * qualifying.size).toInt()
    return qualifying.getOrNull(idx)
}
