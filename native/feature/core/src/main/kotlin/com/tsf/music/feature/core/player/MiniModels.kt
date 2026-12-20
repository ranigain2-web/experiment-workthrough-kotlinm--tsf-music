package com.tsf.music.feature.core.player

import com.tsf.music.core.model.Track

/** Instant-tap mini-bar contract (port of `src/player/miniModel.ts`). */
data class MiniDisplay(
    val shown: Track?,
    val tuning: Boolean,
)

fun miniDisplay(active: Track?, optimistic: Track?): MiniDisplay = when {
    active != null -> MiniDisplay(active, tuning = false)
    optimistic != null -> MiniDisplay(optimistic, tuning = true)
    else -> MiniDisplay(null, tuning = false)
}

const val DOUBLE_TAP_MS = 320L

fun isDoubleTap(now: Long, lastAt: Long, windowMs: Long = DOUBLE_TAP_MS): Boolean {
    if (lastAt <= 0L) return false
    val gap = now - lastAt
    return gap >= 0L && gap <= windowMs
}

/**
 * Honest crate like-batch selection: not-yet-favorited rows only,
 * deduped by id, input order preserved (never un-like a favorite).
 */
fun pickUnfavorited(tracks: List<Track>, favoriteIds: Set<String>): List<Track> {
    val seen = HashSet<String>()
    val fresh = ArrayList<Track>()
    for (track in tracks) {
        if (track.id.isEmpty()) continue
        if (favoriteIds.contains(track.id)) continue
        if (!seen.add(track.id)) continue
        fresh += track
    }
    return fresh
}
