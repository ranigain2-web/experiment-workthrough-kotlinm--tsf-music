package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.SessionRecord
import com.tsf.music.core.mindbeat.STREAM_COUNT_SECONDS
import com.tsf.music.core.model.ListenGrade

/** Tri-state rewind: an unavailable ledger is NOT an empty one (F21). */
enum class RewindState { UNAVAILABLE, EMPTY, SUMMARY }

data class RewindView(val state: RewindState, val summary: WrappedSummary? = null)

/** The 30-day audit box — exact 30-second stream rule, no new definition. */
data class StatsAudit(
    val minutes: Int,
    val streams: Int,
    val songs: Int,
    val streakDays: Int,
    val skipRate: Double,
    val sessions: Int,
)

const val STATS_RADAR_UNAVAILABLE = "THE LEDGER IS UNAVAILABLE — THE RADAR SITS THIS ONE OUT"
const val STATS_RADAR_COLD = "PLAY SOME MUSIC (30 SECONDS +) AND THE RADAR TAKES SHAPE"
const val STATS_RADAR_FOOT = "ENERGY · VIBE · RANGE · FINDS · LOYALTY · ERAS — FROM %d COUNTED STREAMS"
const val STATS_SESSION_LOST = "THAT SESSION LOST ITS SPINE — CANNOT RESUME HONESTLY"
const val STATS_BRAIN_OFF = "THE BRAIN IS SWITCHED OFF — DECADE RADIO NEEDS IT ON"

fun rewindView(available: Boolean, listens: List<ListenRecord>, now: Long): RewindView {
    if (!available) return RewindView(RewindState.UNAVAILABLE)
    val summary = buildWrapped(listens, 30, now) ?: return RewindView(RewindState.EMPTY)
    return RewindView(RewindState.SUMMARY, summary)
}

/** `stats()` parity: 30-day window, 30-second rule, skip = instant/early only. */
fun statsAudit(
    listens: List<ListenRecord>,
    sessions: List<SessionRecord>,
    now: Long,
    rangeDays: Int = 30,
): StatsAudit {
    val floorTs = now - rangeDays * 86_400_000L
    val window = listens.filter { it.startedTs >= floorTs }
    val streams = window.count { it.listenedMs >= STREAM_COUNT_SECONDS * 1000.0 }
    val minutes = window.sumOf { it.listenedMs } / 60_000.0
    val songs = window
        .filter { it.listenedMs >= STREAM_COUNT_SECONDS * 1000.0 && !it.title.isNullOrEmpty() }
        .map { it.trackId }
        .toSet().size
    val skipped = window.count { it.grade == ListenGrade.INSTANT_REJECT || it.grade == ListenGrade.EARLY_SKIP }
    val dayKeys = window
        .filter { it.listenedMs >= STREAM_COUNT_SECONDS * 1000.0 }
        .map { localDayKeyOf(it.startedTs) }
        .toSet()
    var streak = 0
    var cursor = localDayKeyOf(now)
    while (cursor in dayKeys && streak < 365) {
        streak += 1
        cursor = previousDayKey(cursor)
    }
    return StatsAudit(
        minutes = kotlin.math.floor(minutes + 0.5).toInt(),
        streams = streams,
        songs = songs,
        streakDays = streak,
        skipRate = if (streams > 0) skipped.toDouble() / streams else 0.0,
        sessions = sessions.size,
    )
}

/** Radar has a real six-axis shape only after the 30-second rule admits a listen. */
fun radarIsEmpty(axes: RadarAxes): Boolean =
    axes.energy == 0.0 && axes.valence == 0.0 && axes.diversity == 0.0 &&
        axes.discovery == 0.0 && axes.loyalty == 0.0 && axes.eraSpread == 0.0

private fun localDayKeyOf(ts: Long): Int {
    val cal = java.util.Calendar.getInstance().apply { timeInMillis = ts }
    return cal.get(java.util.Calendar.YEAR) * 10000 +
        (cal.get(java.util.Calendar.MONTH) + 1) * 100 + cal.get(java.util.Calendar.DAY_OF_MONTH)
}

private fun previousDayKey(key: Int): Int {
    val cal = java.util.Calendar.getInstance().apply {
        clear()
        set(key / 10000, (key % 10000) / 100 - 1, key % 100, 12, 0, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }
    cal.add(java.util.Calendar.DATE, -1)
    return cal.get(java.util.Calendar.YEAR) * 10000 +
        (cal.get(java.util.Calendar.MONTH) + 1) * 100 + cal.get(java.util.Calendar.DAY_OF_MONTH)
}
