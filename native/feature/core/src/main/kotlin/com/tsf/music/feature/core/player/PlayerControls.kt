package com.tsf.music.feature.core.player

import com.tsf.music.core.model.Track
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

object QueueVibe {
    const val MISSING_ENERGY = 0.5
    const val MIN_TRACKS = 4
    const val MAX_ENERGY_STEP = 0.25
}

fun energyOf(trackId: String, features: Map<String, Double>): Double {
    val e = features[trackId]
    return if (e != null && e.isFinite()) max(0.0, min(1.0, e)) else QueueVibe.MISSING_ENERGY
}

private fun round3(v: Double): Double = kotlin.math.round(v * 1000.0) / 1000.0

fun largestEnergyStep(order: List<Track>, features: Map<String, Double>): Double {
    var mx = 0.0
    for (i in 1 until order.size) {
        val d = abs(energyOf(order[i].id, features) - energyOf(order[i - 1].id, features))
        if (d > mx) mx = d
    }
    return round3(mx)
}

fun stepWithinBound(largestStep: Double): Boolean = largestStep <= QueueVibe.MAX_ENERGY_STEP + 1e-9

data class OptimizeResult<T>(
    val order: List<T>,
    val largestStep: Double,
    val pinnedKept: Int,
)

/**
 * Smart queue reordering — exact port of `src/player/queueOptimizer.ts`.
 * Pinned tracks keep their slots; free slots walk nearest-energy with
 * ties → original index, bounded by MAX_ENERGY_STEP when possible.
 */
fun optimizeQueueByVibe(
    tracks: List<Track>,
    features: Map<String, Double>,
    pinned: List<String>,
    seedEnergy: Double? = null,
): OptimizeResult<Track> {
    val pinnedSet = pinned.toSet()
    val pinnedKept = tracks.count { pinnedSet.contains(it.id) }
    val result = arrayOfNulls<Track>(tracks.size)
    val remaining = ArrayList<Track>()
    tracks.forEachIndexed { i, t ->
        if (pinnedSet.contains(t.id)) result[i] = t else remaining.add(t)
    }
    var current = if (seedEnergy != null && seedEnergy.isFinite()) {
        max(0.0, min(1.0, seedEnergy))
    } else if (remaining.isNotEmpty()) {
        remaining.sumOf { energyOf(it.id, features) } / remaining.size
    } else {
        QueueVibe.MISSING_ENERGY
    }
    for (i in result.indices) {
        if (result[i] != null) continue
        if (remaining.isEmpty()) break
        var bestIdx = 0
        var bestDist = Double.POSITIVE_INFINITY
        var bestWithinBoundIdx = -1
        var bestWithinBoundDist = Double.POSITIVE_INFINITY
        for (j in remaining.indices) {
            val d = abs(energyOf(remaining[j].id, features) - current)
            if (d < bestDist) {
                bestDist = d
                bestIdx = j
            }
            if (d <= QueueVibe.MAX_ENERGY_STEP + 1e-9 && d < bestWithinBoundDist) {
                bestWithinBoundDist = d
                bestWithinBoundIdx = j
            }
        }
        val picked = remaining.removeAt(if (bestWithinBoundIdx >= 0) bestWithinBoundIdx else bestIdx)
        result[i] = picked
        current = energyOf(picked.id, features)
    }
    val order = result.filterNotNull()
    val walkMax = largestEnergyStep(order, features)
    val seedStep = if (seedEnergy != null && seedEnergy.isFinite() && order.isNotEmpty()) {
        abs(energyOf(order[0].id, features) - max(0.0, min(1.0, seedEnergy)))
    } else {
        0.0
    }
    return OptimizeResult(
        order = order,
        largestStep = round3(max(walkMax, seedStep)),
        pinnedKept = pinnedKept,
    )
}

/* ── Audio bookmarks (F7 pure core) ─────────────────────────────────── */

object BookmarkSpec {
    const val PER_TRACK_CAP = 50
    const val TOTAL_CAP = 500
    const val MAX_NOTE_CHARS = 120
    const val LONG_PRESS_MS = 550
    const val MOVE_TOLERANCE_PX = 10
    const val SNAP_MS = 1000
    const val DOT_HIT_PX = 14
    /** Hold-to-DELETE radius (TS `dotDeletePx`) — deliberately narrow vs the
     *  14px tap-to-JUMP radius so holding near a dot never silently deletes it. */
    const val DOT_HOLD_PX = 4
}

data class Bookmark(
    val id: String,
    val recordingKey: String,
    val positionMs: Double,
    val note: String,
    val createdAt: Long,
)

enum class PressVerdict(val wire: String) {
    SCRUB("scrub"),
    BOOKMARK("bookmark"),
}

fun bookmarkIdOf(recordingKey: String, positionMs: Double): String =
    "$recordingKey:${max(0.0, kotlin.math.round(positionMs / BookmarkSpec.SNAP_MS)).toLong()}"

fun snapBookmarkPosition(positionMs: Double): Double =
    max(0.0, kotlin.math.round(positionMs / BookmarkSpec.SNAP_MS) * BookmarkSpec.SNAP_MS)

fun sanitizeBookmarkNote(raw: String?): String =
    (raw ?: "")
        .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]"), "")
        .trim()
        .take(BookmarkSpec.MAX_NOTE_CHARS)

fun bookmarkTimeLabel(positionMs: Double): String {
    val totalSec = max(0L, kotlin.math.round(positionMs / 1000.0).toLong())
    val m = totalSec / 60
    val s = totalSec % 60
    return "$m:${s.toString().padStart(2, '0')}"
}

fun classifyPress(heldMs: Double, travelPx: Double): PressVerdict =
    if (heldMs >= BookmarkSpec.LONG_PRESS_MS && travelPx <= BookmarkSpec.MOVE_TOLERANCE_PX) {
        PressVerdict.BOOKMARK
    } else {
        PressVerdict.SCRUB
    }

/* ── Sleep / Focus / Playback rate / Crossfade pure contracts ───────── */

object SleepSpec {
    val CHOICES_MINUTES = listOf(15, 30, 45, 60)
    const val FADE_MS = 8000L
}

object FocusSpec {
    val CHOICES_MINUTES = listOf(15, 25, 45)
    const val DEFAULT_MINUTES = 25
    const val FADE_MS = 8000.0
    const val BREAK_MINUTES = 5
}

fun focusFadeFactor(remainingMs: Double): Double {
    if (!(FocusSpec.FADE_MS > 0.0)) return 1.0
    if (remainingMs >= FocusSpec.FADE_MS) return 1.0
    if (remainingMs <= 0.0) return 0.0
    return max(0.0, min(1.0, remainingMs / FocusSpec.FADE_MS))
}

fun focusEndAt(minutes: Int, now: Long): Long = now + max(1, minutes) * 60_000L

object PlaybackRateSpec {
    val ALLOWED: List<Double> = listOf(0.75, 1.0, 1.25, 1.5, 2.0)
    const val DEFAULT_RATE = 1.0
}

fun nearestAllowedRate(value: Double?): Double {
    val n = if (value != null && value.isFinite()) value else PlaybackRateSpec.DEFAULT_RATE
    var best = PlaybackRateSpec.ALLOWED[0]
    var bestDist = Double.POSITIVE_INFINITY
    for (r in PlaybackRateSpec.ALLOWED) {
        val d = abs(r - n)
        if (d < bestDist) {
            bestDist = d
            best = r
        }
    }
    return best
}

object CrossfadeSpec {
    const val MAX_SECONDS = 12
    val CHOICES_SECONDS = listOf(0, 2, 4, 6, 8, 12)
    const val DEFAULT_SECONDS = 0
    const val BACK_JUMP_TOLERANCE_SEC = 0.25
    const val CURVE = "cosine"
}

fun clampCrossfadeSeconds(raw: Any?): Int {
    val n = when (raw) {
        is Number -> raw.toDouble()
        is String -> raw.toDoubleOrNull() ?: Double.NaN
        else -> Double.NaN
    }
    if (!n.isFinite()) return 0
    return max(0, min(CrossfadeSpec.MAX_SECONDS, kotlin.math.round(n).toInt()))
}

fun fadeCurveFactor(progress: Double, curve: String = CrossfadeSpec.CURVE): Double {
    val p = max(0.0, min(1.0, progress))
    if (curve == "linear") return 1.0 - p
    if (p >= 1.0) return 0.0
    return cos((p * PI) / 2.0)
}

fun fadeFactorFor(positionSec: Double, durationSec: Double, fadeSeconds: Double): Double {
    if (!(fadeSeconds > 0.0) || !(durationSec > 0.0)) return 1.0
    val remaining = durationSec - positionSec
    if (remaining >= fadeSeconds) return 1.0
    if (remaining <= 0.0) return 0.0
    val progress = 1.0 - remaining / fadeSeconds
    return fadeCurveFactor(progress)
}
