package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.SafetyFilter
import com.tsf.music.core.model.Track
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * MOOD JOURNEY (MAGNUM OPUS · F14) — bounded drift from `from` to `to`.
 * Ported verbatim from `src/ai/moodJourney.ts` plus the facade pipeline
 * in `mindbeat.moodJourney()`.
 */

data class MoodSlot(
    val energy: Double,
    val valence: Double,
    /** 1-based slot index (for the honest UI when a slot is skipped). */
    val slot: Int,
)

data class AssignedSlot<T>(
    val slot: MoodSlot,
    val track: T,
)

data class SlotAssignment<T>(
    val picks: List<AssignedSlot<T>>,
    val skippedSlots: List<Int>,
)

data class MoodJourneyResult(
    val tracks: List<Track>,
    val plan: List<MoodSlot>,
    val skippedSlots: List<Int>,
)

private fun moodClamp01(v: Double): Double = if (v.isFinite()) v.coerceIn(0.0, 1.0) else 0.0

private fun stepToward(from: Double, to: Double): Double {
    val d = to - from
    if (abs(d) <= MoodJourney.MAX_STEP) return moodClamp01(to)
    return moodClamp01(from + Math.signum(d) * MoodJourney.MAX_STEP)
}

/**
 * THE WALK (pure): `count` slots from `from` toward `to`, each slot at most
 * `MoodJourney.MAX_STEP` away from the previous position per axis.
 */
fun planMoodPath(from: MoodPoint, to: MoodPoint, count: Int): List<MoodSlot> {
    val n = maxOf(0, count)
    if (n == 0) return emptyList()
    val out = ArrayList<MoodSlot>(n)
    var energy = moodClamp01(from.energy)
    var valence = moodClamp01(from.valence)
    for (i in 1..n) {
        energy = stepToward(energy, to.energy)
        valence = stepToward(valence, to.valence)
        out.add(MoodSlot(energy = energy, valence = valence, slot = i))
    }
    return out
}

/** Distance in the (energy, valence) proxy space (both axes weighted). */
fun moodDistance(a: MoodPoint, b: MoodPoint): Double {
    val de = a.energy - b.energy
    val dv = a.valence - b.valence
    return sqrt(de * de + dv * dv)
}

/**
 * THE MATCHER (pure): assign candidates to slots greedily — each slot (in
 * order) takes its nearest unused candidate within `MAX_CANDIDATE_DISTANCE`.
 * Slots with no candidate in reach are skipped honestly.
 */
fun <T> assignSlots(
    slots: List<MoodSlot>,
    candidates: List<T>,
    idOf: (T) -> String,
    featureOf: (T) -> MoodPoint,
): SlotAssignment<T> {
    val used = HashSet<String>()
    val picks = mutableListOf<AssignedSlot<T>>()
    val skipped = mutableListOf<Int>()
    for (slot in slots) {
        var best: T? = null
        var bestDist = Double.POSITIVE_INFINITY
        for (c in candidates) {
            if (used.contains(idOf(c))) continue
            val d = moodDistance(MoodPoint(slot.energy, slot.valence), featureOf(c))
            if (d < bestDist) {
                bestDist = d
                best = c
            }
        }
        if (best != null && bestDist <= MoodJourney.MAX_CANDIDATE_DISTANCE) {
            used.add(idOf(best))
            picks.add(AssignedSlot(slot, best))
        } else {
            skipped.add(slot.slot)
        }
    }
    return SlotAssignment(picks = picks, skippedSlots = skipped)
}

fun assignSlots(
    slots: List<MoodSlot>,
    candidates: List<Track>,
    featureOf: (Track) -> MoodPoint,
): SlotAssignment<Track> = assignSlots(slots, candidates, { it.id }, featureOf)

/**
 * Facade pipeline: affinity pool (top artists) sourced through [CatalogApi],
 * reconciled + cleaned at the merge point, matched to the bounded path.
 * Kill switch → silent empty result without touching the catalog.
 */
suspend fun buildMoodJourney(
    ctx: SurfaceCtx,
    from: MoodPoint,
    to: MoodPoint,
    count: Int = MoodJourney.DEFAULT_COUNT,
): MoodJourneyResult {
    if (ctx.disabled) return MoodJourneyResult(emptyList(), emptyList(), emptyList())
    val plan = planMoodPath(from, to, count)
    if (plan.isEmpty()) return MoodJourneyResult(emptyList(), emptyList(), emptyList())

    val artists = mutableListOf<String>()
    for (rank in topArtists(ctx.profile, ctx.now, MoodJourney.ARTIST_POOL)) {
        val name = rank.artist.split(Regex(",|&"))[0].trim()
        if (name.isNotEmpty() && artists.none { it.equals(name, ignoreCase = true) }) artists.add(name)
    }

    val candidates = mutableListOf<Track>()
    for (artist in artists) {
        if (candidates.size >= MoodJourney.CANDIDATE_CAP) break
        val rows = try {
            ctx.api.artistTracks(artist, MoodJourney.ROWS_PER_ARTIST)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }
        candidates.addAll(rows)
    }
    val clean = SafetyFilter.filterClean(reconcileSoundAlikeRecordings(candidates))
    if (clean.isEmpty()) {
        return MoodJourneyResult(emptyList(), plan, plan.map { it.slot })
    }
    val assignment = assignSlots(plan, clean) { track ->
        val f = estimateFeatures(artist = track.artist, title = track.title, album = track.album)
        MoodPoint(energy = f.energy, valence = f.valence)
    }
    return MoodJourneyResult(
        tracks = assignment.picks.map { it.track.copy(isRecommended = true) },
        plan = plan,
        skippedSlots = assignment.skippedSlots,
    )
}
