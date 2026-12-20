package com.tsf.music.core.audio

import com.tsf.music.core.mindbeat.hash32

/**
 * D44 — artist-spread shuffle, verbatim port of
 * `src/player/spreadShuffle.ts`. Determinism flows only from the
 * injected seeded rng (mulberry32 via mindbeat `seededRandom`).
 */
data class SpreadTrack(val id: String, val artist: String)

object SpreadShuffleCore {
    private val ARTIST_SPLIT = Regex("[,&]")
    private val WHITESPACE = Regex("\\s+")

    fun artistGroupKey(artist: String?): String {
        val first = (artist ?: "").split(ARTIST_SPLIT).firstOrNull()?.trim() ?: ""
        return first.lowercase().replace(WHITESPACE, " ")
    }

    private fun <T> fisherYatesInPlace(arr: MutableList<T>, rng: () -> Double) {
        for (i in arr.size - 1 downTo 1) {
            val j = Math.floor(rng() * (i + 1)).toInt()
            val tmp = arr[i]
            arr[i] = arr[j]
            arr[j] = tmp
        }
    }

    fun <T> spreadShuffle(tracks: List<T>, artistOf: (T) -> String, rng: () -> Double): List<T> {
        if (tracks.isEmpty()) return emptyList()
        val groups = LinkedHashMap<String, MutableList<T>>()
        for (t in tracks) {
            val raw = artistGroupKey(artistOf(t))
            val key = raw.ifEmpty { "\u0000unknown" }
            groups.getOrPut(key) { ArrayList() }.add(t)
        }
        for (g in groups.values) fisherYatesInPlace(g, rng)

        val remaining = LinkedHashMap<String, MutableList<T>>()
        for ((k, v) in groups) remaining[k] = v
        val lastPickTurn = HashMap<String, Int>()
        val out = ArrayList<T>(tracks.size)
        val total = tracks.size
        for (turn in 0 until total) {
            var bestKey: String? = null
            var bestWeight = -1.0
            for ((artist, group) in remaining) {
                if (group.isEmpty()) continue
                val since = turn - (lastPickTurn[artist] ?: -1)
                val jitter = 0.5 + rng()
                val weight = since.toDouble() * group.size.toDouble() * jitter
                if (weight > bestWeight) {
                    bestWeight = weight
                    bestKey = artist
                }
            }
            val key = bestKey ?: break
            val pickGroup = remaining.getValue(key)
            val track = pickGroup.removeAt(0)
            if (pickGroup.isEmpty()) remaining.remove(key)
            lastPickTurn[key] = turn
            out.add(track)
        }
        return out
    }

    fun spreadShuffleTrackInputs(tracks: List<SpreadTrack>, rng: () -> Double): List<SpreadTrack> =
        spreadShuffle(tracks, { it.artist }, rng)

    fun shuffleSeedFor(ids: List<String>, epochMs: Long, hash32: (String) -> Int): Int =
        hash32("${ids.joinToString(",")}|${Math.floor(epochMs / 1024.0).toLong()}")

    fun shuffleSeedFor(ids: List<String>, epochMs: Long): Int =
        shuffleSeedFor(ids, epochMs, ::hash32)
}
