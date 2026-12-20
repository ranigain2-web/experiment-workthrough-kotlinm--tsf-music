package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.ArtistPrior
import com.tsf.music.core.mindbeat.GenreExplorer as GenreCfg
import com.tsf.music.core.mindbeat.GENRE_PRIORS
import kotlin.math.ceil
import kotlin.math.sqrt

/** Pure port of `src/ai/genreExplorer.ts` (F26) — deterministic, no network, no Random. */
data class GenreBubble(
    val genre: String,
    val x: Double,
    val y: Double,
    val radius: Double,
    val energy: Double,
    val valence: Double,
)

data class ScreenBox(val left: Double, val top: Double, val size: Double)

data class ArtProbe(val uri: String, val needsProbe: Boolean)

/** mulberry32 — 32-bit state, Int overflow wraps exactly like JS `| 0`. */
fun mulberry32(seed: Int): () -> Double {
    var a = seed
    return {
        a = a + 0x6d2b79f5
        var t = (a xor (a ushr 15)) * (1 or a)
        t = (t + (t xor (t ushr 7)) * (61 or t)) xor t
        ((t xor (t ushr 14)).toLong() and 0xFFFF_FFFFL) / 4294967296.0
    }
}

private fun clamp01(v: Double): Double = if (v.isFinite()) Math.max(0.0, Math.min(1.0, v)) else 0.0

/**
 * Stratified scatter + deterministic relaxation. Same genres + seed ⇒ the
 * same map on every device (law G2). Unknown keys get the neutral 0.5 prior.
 */
fun genreMapLayout(
    genres: List<String>?,
    seed: Int,
    priors: Map<String, ArtistPrior> = GENRE_PRIORS,
): Map<String, GenreBubble> {
    val keys = (genres ?: priors.keys.toList()).filter { it.isNotEmpty() }
    if (keys.isEmpty()) return emptyMap()
    val rand = mulberry32(seed)
    val space = GenreCfg.SPACE.toDouble()
    val cols = ceil(sqrt(keys.size.toDouble()))
    val cell = space / cols
    val neutral = ArtistPrior(0.5, 0.5, com.tsf.music.core.mindbeat.TempoClass.MID)

    val bubbles = keys.mapIndexed { i, genre ->
        val prior = priors[genre] ?: neutral
        val cx = (i % cols) * cell + cell / 2.0
        val cy = (i / cols) * cell + cell / 2.0
        val radius = GenreCfg.MIN_RADIUS + (GenreCfg.MAX_RADIUS - GenreCfg.MIN_RADIUS) * clamp01(prior.energy)
        GenreBubble(
            genre = genre,
            x = Math.min(space - radius, Math.max(radius, cx + (rand() - 0.5) * cell * 0.6)),
            y = Math.min(space - radius, Math.max(radius, cy + (rand() - 0.5) * cell * 0.6)),
            radius = radius,
            energy = prior.energy,
            valence = prior.valence,
        )
    }.toMutableList()

    for (pass in 0 until GenreCfg.RELAX_PASSES) {
        for (i in bubbles.indices) {
            for (j in i + 1 until bubbles.size) {
                val a = bubbles[i]
                val b = bubbles[j]
                val dx = b.x - a.x
                val dy = b.y - a.y
                val dist = sqrt(dx * dx + dy * dy).takeIf { it > 0.0 } ?: 0.001
                val overlap = a.radius + b.radius + GenreCfg.RELAX_GAP - dist
                if (overlap > 0) {
                    val push = overlap / 2.0
                    val ux = dx / dist
                    val uy = dy / dist
                    bubbles[i] = a.copy(
                        x = Math.max(a.radius, Math.min(space - a.radius, a.x - ux * push)),
                        y = Math.max(a.radius, Math.min(space - a.radius, a.y - uy * push)),
                    )
                    bubbles[j] = b.copy(
                        x = Math.max(b.radius, Math.min(space - b.radius, b.x + ux * push)),
                        y = Math.max(b.radius, Math.min(space - b.radius, b.y + uy * push)),
                    )
                }
            }
        }
    }
    return bubbles.associateBy { it.genre }
}

/** Affine pan/zoom transform back onto the fixed viewport. */
fun mapToScreen(
    bubble: GenreBubble,
    zoom: Double,
    panX: Double,
    panY: Double,
    viewport: Double,
): ScreenBox {
    val scale = zoom * (viewport / GenreCfg.SPACE)
    return ScreenBox(
        left = (bubble.x - bubble.radius) * scale + panX,
        top = (bubble.y - bubble.radius) * scale + panY,
        size = bubble.radius * 2 * scale,
    )
}

/** A miss is cached for the whole run — '' is the honest "known no art" result. */
fun cachedGenreArt(cache: MutableMap<String, String>, genre: String): ArtProbe =
    if (!cache.containsKey(genre)) ArtProbe("", true) else ArtProbe(cache[genre] ?: "", false)

fun storeGenreArt(cache: MutableMap<String, String>, genre: String, probe: String?) {
    cache[genre] = probe ?: ""
}
