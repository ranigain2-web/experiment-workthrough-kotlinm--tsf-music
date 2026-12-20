package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.Radar as RadarConfig
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

data class RadarAxes(
    val energy: Double,
    val valence: Double,
    val diversity: Double,
    val discovery: Double,
    val loyalty: Double,
    val eraSpread: Double,
)

val RADAR_AXIS_ORDER: List<String> = listOf(
    "energy",
    "valence",
    "diversity",
    "discovery",
    "loyalty",
    "eraSpread",
)

/** Exact axis labels from `src/components/RadarChart.tsx`. */
val RADAR_AXIS_LABELS: List<String> = listOf(
    "ENERGY",
    "VIBE",
    "RANGE",
    "FINDS",
    "LOYALTY",
    "ERAS",
)

data class RadarPoint(val x: Double, val y: Double)

data class RadarLabelPlacement(val left: Double, val top: Double)

data class RadarEdge(
    val left: Double,
    val top: Double,
    val width: Double,
    val rotate: Double,
)

data class RadarGeometry(
    val frame: List<RadarPoint>,
    val data: List<RadarPoint>,
    val frameEdges: List<RadarEdge>,
    val dataEdges: List<RadarEdge>,
    val center: RadarPoint,
    val spokes: List<RadarEdge>,
    val spokeLengths: List<Double>,
)

private fun clamp01(v: Double): Double = if (v.isFinite()) Math.max(0.0, Math.min(1.0, v)) else 0.0

private fun axisValue(axes: RadarAxes, axis: String): Double = when (axis) {
    "energy" -> axes.energy
    "valence" -> axes.valence
    "diversity" -> axes.diversity
    "discovery" -> axes.discovery
    "loyalty" -> axes.loyalty
    "eraSpread" -> axes.eraSpread
    else -> 0.0
}

fun computeRadarAxes(profile: TasteProfile, listens: List<ListenRecord>, now: Long): RadarAxes {
    val counted = listens.filter { it.listenedMs >= RadarConfig.MIN_STREAM_MS }
    if (counted.isEmpty()) {
        return RadarAxes(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
    }

    val energy = counted.sumOf { it.energy } / counted.size
    val valence = counted.sumOf { it.valence } / counted.size

    val artistSet = counted.map { it.artist.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
    val diversity = artistSet.size / RadarConfig.ARTIST_SATURATION

    val trackPlays = HashMap<String, Int>()
    for (l in counted) trackPlays[l.trackId] = (trackPlays[l.trackId] ?: 0) + 1
    val distinct = trackPlays.size
    var singlePlay = 0
    for (plays in trackPlays.values) if (plays == 1) singlePlay += 1
    val discovery = if (distinct > 0) singlePlay.toDouble() / distinct else 0.0

    val artistPlays = HashMap<String, Int>()
    for (l in counted) {
        val key = l.artist.trim().lowercase()
        if (key.isNotEmpty()) artistPlays[key] = (artistPlays[key] ?: 0) + 1
    }
    var topShare = 0.0
    for (plays in artistPlays.values) {
        topShare = Math.max(topShare, plays.toDouble() / counted.size)
    }
    val loyalty = topShare / RadarConfig.LOYALTY_SATURATION

    val decades = HashSet<String>()
    for (l in counted) {
        val year = l.year
        if (year != null && year > 1900) {
            decades.add(((year / 10) * 10).toString())
        }
    }
    val eraSpread = decades.size / RadarConfig.ERA_SATURATION

    return RadarAxes(
        energy = clamp01(energy),
        valence = clamp01(valence),
        diversity = clamp01(diversity),
        discovery = clamp01(discovery),
        loyalty = clamp01(loyalty),
        eraSpread = clamp01(eraSpread),
    )
}

private fun jsNumber(v: Double): String {
    if (!v.isFinite()) return "null"
    if (v == 0.0) return "0"
    if (v == floor(v) && Math.abs(v) < 1e21) return v.toLong().toString()
    val text = v.toString()
    return if (text.endsWith(".0")) text.dropLast(2) else text
}

fun radarAxisValues(axes: RadarAxes): List<Double> =
    RADAR_AXIS_ORDER.map { axisValue(axes, it) }

fun computeRadarAxesKey(axes: RadarAxes): String =
    radarAxisValues(axes).joinToString("|") { jsNumber(it) }

private fun pct(v: Double): String {
    val rounded = if (v.isFinite()) floor(v * 100.0 + 0.5).toInt() else 0
    return "$rounded%"
}

fun radarShareText(axes: RadarAxes): String = listOf(
    "MY TASTE RADAR — TSF MUSIC",
    "Energy ${pct(axes.energy)} · Vibe ${pct(axes.valence)} · Range ${pct(axes.diversity)}",
    "Finds ${pct(axes.discovery)} · Loyalty ${pct(axes.loyalty)} · Eras ${pct(axes.eraSpread)}",
).joinToString("\n")

private fun edgeBetween(a: RadarPoint, b: RadarPoint): RadarEdge {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val width = sqrt(dx * dx + dy * dy)
    val rotate = atan2(dy, dx) * 180.0 / Math.PI
    val mx = (a.x + b.x) / 2.0
    val my = (a.y + b.y) / 2.0
    return RadarEdge(mx - width / 2.0, my - 1.0, width, rotate)
}

fun radarGeometry(values: List<Double>, size: Int): RadarGeometry = radarGeometry(values, size.toDouble())

fun radarGeometry(values: List<Double>, size: Double): RadarGeometry {
    val cx = size / 2.0
    val cy = size / 2.0
    val maxRadius = size / 2.0 - 2.0
    val n = RADAR_AXIS_ORDER.size

    fun vertexAt(i: Int, radius: Double): RadarPoint {
        val angleDeg = -90.0 + (360.0 / n) * i
        val rad = angleDeg * Math.PI / 180.0
        return RadarPoint(cx + cos(rad) * radius, cy + sin(rad) * radius)
    }

    val frame = ArrayList<RadarPoint>(n)
    val data = ArrayList<RadarPoint>(n)
    for (i in 0 until n) {
        frame.add(vertexAt(i, maxRadius))
        val raw = values.getOrElse(i) { 0.0 }
        val v = Math.max(0.04, Math.min(1.0, raw))
        data.add(vertexAt(i, maxRadius * v))
    }

    val frameEdges = ArrayList<RadarEdge>(n)
    val dataEdges = ArrayList<RadarEdge>(n)
    for (i in 0 until n) {
        val j = (i + 1) % n
        frameEdges.add(edgeBetween(frame[i], frame[j]))
        dataEdges.add(edgeBetween(data[i], data[j]))
    }

    val spokes = frame.map { edgeBetween(RadarPoint(cx, cy), it) }
    val spokeLengths = frame.map { sqrt((it.x - cx) * (it.x - cx) + (it.y - cy) * (it.y - cy)) }
    return RadarGeometry(
        frame = frame,
        data = data,
        frameEdges = frameEdges,
        dataEdges = dataEdges,
        center = RadarPoint(cx, cy),
        spokes = spokes,
        spokeLengths = spokeLengths,
    )
}

fun radarChartGeometry(axes: RadarAxes, size: Double = RadarConfig.CHART_SIZE.toDouble()): RadarGeometry =
    radarGeometry(radarAxisValues(axes), size)

/** Axis label placement relative to each frame vertex (`RadarChart.tsx`). */
fun radarLabelPlacement(point: RadarPoint, size: Double): RadarLabelPlacement {
    val half = size / 2.0
    val left = point.x + when {
        point.x < half -> -34.0
        point.x > half -> 10.0
        else -> -14.0
    }
    val top = point.y + when {
        point.y < half -> -16.0
        point.y > half -> 4.0
        else -> -6.0
    }
    return RadarLabelPlacement(left, top)
}
