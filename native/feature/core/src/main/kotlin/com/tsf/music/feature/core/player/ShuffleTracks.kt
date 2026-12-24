package com.tsf.music.feature.core.player

import com.tsf.music.core.mindbeat.hash32
import com.tsf.music.core.mindbeat.seededRandom
import com.tsf.music.core.model.Track

/**
 * #108 — Collection/Playlist shuffle parity with TS `playShuffled`:
 * copies and permutes with Fisher-Yates driven only by the seeded
 * mulberry32 PRNG (G2). The seed can be injected for deterministic replay;
 * the production default derives a fresh seed per tap from the track ids
 * and the wall clock, mirroring `SpreadShuffleCore.shuffleSeedFor`.
 */
fun shuffleSeedFor(tracks: List<Track>, epochMs: Long): Int =
    hash32("${tracks.joinToString(",") { it.id }}|$epochMs")

fun defaultShuffleSeed(
    tracks: List<Track>,
    epochMs: Long = System.currentTimeMillis(),
): Int = shuffleSeedFor(tracks, epochMs)

fun <T> shuffledTracks(tracks: List<T>, seed: Int): List<T> {
    if (tracks.size < 2) return tracks.toList()
    val rng = seededRandom(seed)
    val out = tracks.toMutableList()
    for (i in out.lastIndex downTo 1) {
        val j = (rng() * (i + 1)).toInt().coerceIn(0, i)
        val tmp = out[i]
        out[i] = out[j]
        out[j] = tmp
    }
    return out
}
