package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.ArtistPrior
import com.tsf.music.core.mindbeat.GenreExplorer as GenreCfg
import com.tsf.music.core.mindbeat.GENRE_PRIORS
import kotlinx.coroutines.CancellationException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sqrt
import java.util.logging.Level
import java.util.logging.Logger

private val genreBestEffortLogger: Logger = Logger.getLogger("com.tsf.music.feature.ai.best-effort")

private fun reportGenreArtFailure(stage: String, cause: Throwable) {
    genreBestEffortLogger.log(Level.FINE, "best-effort genre art failure: $stage", cause)
}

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

data class PanOffset(val x: Double, val y: Double)

data class MapPoint(val x: Double, val y: Double)

data class PinchUpdate(val zoom: Double, val distance: Double)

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
    val keys = (genres?.takeIf { it.isNotEmpty() } ?: priors.keys.toList()).filter { it.isNotEmpty() }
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

/** Per-app-run cache: a genre is probed once and a miss never re-probes (FIX-D3). */
object GenreArtRunCache {
    val entries: MutableMap<String, String> =
        java.util.Collections.synchronizedMap(LinkedHashMap<String, String>())
}

private fun finiteOrZero(v: Double): Double = if (v.isFinite()) v else 0.0

/** Pan clamp (±260dp per axis, G8 invalid input ⇒ 0). */
fun clampPan(x: Double, y: Double): PanOffset = PanOffset(
    finiteOrZero(x).coerceIn(-GenreCfg.PAN_CLAMP_PX.toDouble(), GenreCfg.PAN_CLAMP_PX.toDouble()),
    finiteOrZero(y).coerceIn(-GenreCfg.PAN_CLAMP_PX.toDouble(), GenreCfg.PAN_CLAMP_PX.toDouble()),
)

/**
 * Pan is `base + cumulativeDelta · damping` (critic P1-1) — cumulative from
 * gesture start, never a per-event accumulation, and clamped inside the map.
 */
fun panForDrag(base: PanOffset, dx: Double, dy: Double): PanOffset = clampPan(
    base.x + finiteOrZero(dx) * GenreCfg.PAN_DAMPING,
    base.y + finiteOrZero(dy) * GenreCfg.PAN_DAMPING,
)

/** Pinch zoom bounds; a non-finite input falls back to neutral zoom (G8). */
fun clampZoom(zoom: Double): Double =
    if (!zoom.isFinite()) 1.0 else zoom.coerceIn(GenreCfg.MIN_ZOOM, GenreCfg.MAX_ZOOM)

/**
 * One pinch step: the first two-finger move only arms the reference distance
 * (returns the unchanged zoom + distance); later moves scale by dist/prev.
 * A zero/invalid previous distance re-arms honestly instead of dividing by 0.
 */
fun pinchZoom(currentZoom: Double, previousDistance: Double?, distance: Double): PinchUpdate? {
    if (!distance.isFinite() || distance < 0.0) return null
    if (previousDistance == null || !previousDistance.isFinite() || previousDistance <= 0.0) {
        return PinchUpdate(clampZoom(currentZoom), distance)
    }
    val ratio = distance / previousDistance
    return PinchUpdate(clampZoom(currentZoom * ratio), distance)
}

/** Release classification: travel ≤6dp AND duration ≤500ms is a tap. */
fun isTapRelease(travel: Double, elapsedMs: Long): Boolean =
    travel.isFinite() && travel >= 0.0 && travel <= GenreCfg.TAP_SLOP_PX &&
        elapsedMs in 0..GenreCfg.TAP_MAX_MS.toLong()

/**
 * Screen-space hit test: nearest bubble CENTER within its circle wins, using
 * the exact same [mapToScreen] transform as rendering (critic P0-1/P2).
 */
fun hitTestGenre(
    bubbles: List<GenreBubble>,
    zoom: Double,
    panX: Double,
    panY: Double,
    tapX: Double,
    tapY: Double,
    viewport: Double = GenreCfg.VIEWPORT.toDouble(),
): GenreBubble? {
    if (!tapX.isFinite() || !tapY.isFinite()) return null
    var best: GenreBubble? = null
    var bestDist = Double.POSITIVE_INFINITY
    for (bubble in bubbles) {
        val box = mapToScreen(bubble, zoom, panX, panY, viewport)
        if (!box.size.isFinite() || box.size <= 0.0) continue
        val cx = box.left + box.size / 2.0
        val cy = box.top + box.size / 2.0
        val dist = hypot(tapX - cx, tapY - cy)
        if (dist <= box.size / 2.0 && dist < bestDist) {
            best = bubble
            bestDist = dist
        }
    }
    return best
}

/** Deterministic probe seed per genre: `genre.length * artProbeSeed` (32-bit wrap). */
fun genreArtProbeSeed(genre: String): Int = genre.length * GenreCfg.ART_PROBE_SEED

/** Rows requested by the deterministic art probe: 3 + floor(rand()·2). */
fun genreArtProbeRows(genre: String): Int {
    val rand = mulberry32(genreArtProbeSeed(genre))
    return GenreCfg.ART_PROBE_ROWS_MIN + floor(rand() * GenreCfg.ART_PROBE_ROWS_JITTER).toInt()
}

/** First artwork from the genre search rows, else the artist catalog fallback. */
interface GenreArtSource {
    suspend fun searchArt(query: String, limit: Int): String?
    suspend fun artistArt(genre: String, limit: Int): String?
}

/**
 * Resolve one genre's artwork after paint, once per run. A completed probe
 * (hit OR miss `''`) is stored unconditionally; cancellation is rethrown and
 * never cached as an honest miss. Search throw skips the artist fallback
 * (parity with TS: the outer catch owns that path), artist throw is swallowed
 * by the inner fallback only.
 */
suspend fun probeGenreArt(
    cache: MutableMap<String, String>,
    genre: String,
    source: GenreArtSource,
): String {
    val known = cachedGenreArt(cache, genre)
    if (!known.needsProbe) return known.uri
    var art = ""
    try {
        val rows = genreArtProbeRows(genre)
        art = source.searchArt("$genre songs", rows).orEmpty()
        if (art.isEmpty()) {
            art = try {
                source.artistArt(genre, 1).orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Exception) {
                reportGenreArtFailure("genre.art.artistFallback", t)
                ""
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Exception) {
        reportGenreArtFailure("genre.art.search", t)
        art = ""
    }
    storeGenreArt(cache, genre, art)
    return art
}

/**
 * Pure gesture tracker mirroring the PanResponder contract: grant snapshots
 * the pan base, moves are cumulative, pinch re-arms when fingers change,
 * release classifies a tap and hit-tests through [mapToScreen].
 */
class GenreMapGesture(
    private val bubbles: List<GenreBubble>,
    private val viewport: Double = GenreCfg.VIEWPORT.toDouble(),
    initialZoom: Double = 1.0,
    initialPan: PanOffset = PanOffset(0.0, 0.0),
) {
    var zoom: Double = clampZoom(initialZoom)
        private set
    var pan: PanOffset = clampPan(initialPan.x, initialPan.y)
        private set

    private val starts = LinkedHashMap<Long, MapPoint>()
    private var basePan = pan
    private var startMs = 0L
    private var pinchDistance: Double? = null

    val pointerCount: Int get() = starts.size

    fun down(id: Long, point: MapPoint, timeMs: Long) {
        if (starts.isEmpty()) {
            basePan = pan
            startMs = timeMs
            pinchDistance = null
        }
        starts[id] = MapPoint(finiteOrZero(point.x), finiteOrZero(point.y))
    }

    /** Feed the currently pressed pointers (insertion order = pointer down order). */
    fun move(active: Map<Long, MapPoint>) {
        if (active.isEmpty()) return
        if (active.size >= 2) {
            val pts = active.values.toList()
            val dist = hypot(pts[0].x - pts[1].x, pts[0].y - pts[1].y)
            val update = pinchZoom(zoom, pinchDistance, dist)
            if (update != null) {
                zoom = update.zoom
                pinchDistance = update.distance
            }
            return
        }
        pinchDistance = null
        val entry = active.entries.first()
        val start = starts[entry.key] ?: entry.value
        val point = entry.value
        pan = panForDrag(basePan, point.x - start.x, point.y - start.y)
    }

    /** Lift one pointer; the final lift returns the tapped bubble, if any. */
    fun lift(id: Long, point: MapPoint, timeMs: Long): GenreBubble? {
        val start = starts[id] ?: return null
        starts.remove(id)
        if (starts.isNotEmpty()) {
            if (starts.size < 2) pinchDistance = null
            return null
        }
        val travel = hypot(finiteOrZero(point.x) - start.x, finiteOrZero(point.y) - start.y)
        val elapsed = timeMs - startMs
        val tapped = isTapRelease(travel, elapsed)
        pinchDistance = null
        if (!tapped) return null
        return hitTestGenre(bubbles, zoom, pan.x, pan.y, point.x, point.y, viewport)
    }
}
