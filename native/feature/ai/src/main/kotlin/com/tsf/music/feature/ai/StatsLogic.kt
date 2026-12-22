package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.HistoricalTrack
import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.QueryLadder
import com.tsf.music.core.mindbeat.SessionRecord
import com.tsf.music.core.mindbeat.STREAM_COUNT_SECONDS
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Tri-state rewind: an unavailable ledger is NOT an empty one (F21). */
enum class RewindState { UNAVAILABLE, EMPTY, SUMMARY }

data class RewindView(val state: RewindState, val summary: WrappedSummary? = null)

/** Top song row: the real playable track plus its counted stream count. */
data class StatsTopTrack(
    val track: Track,
    val plays: Int,
)

/**
 * Top songs from the ledger's counted listens, mirroring `mindbeat.stats().topTracks`:
 * 30-second rule, grouped by trackId in insertion order (a track is created
 * only for a non-empty title), stable plays-descending order, capped at 10.
 */
fun statsTopTracks(listens: List<ListenRecord>, limit: Int = 10): List<StatsTopTrack> {
    val agg = LinkedHashMap<String, StatsTopTrack>()
    for (l in listens) {
        if (l.listenedMs < STREAM_COUNT_SECONDS * 1000.0) continue
        val existing = agg[l.trackId]
        if (existing != null) {
            agg[l.trackId] = existing.copy(plays = existing.plays + 1)
        } else {
            val title = l.title
            if (!title.isNullOrEmpty()) {
                agg[l.trackId] = StatsTopTrack(
                    track = Track(
                        id = l.trackId,
                        title = title,
                        artist = l.artist,
                        artwork = "",
                        duration = Math.round(l.durationMs / 1000.0).toDouble(),
                        source = TrackSource.SAAVN,
                        previewOnly = false,
                    ),
                    plays = 1,
                )
            }
        }
    }
    return agg.values.sortedByDescending { it.plays }.take(limit)
}

/** The 30-day audit box — exact 30-second stream rule, no new definition. */
data class StatsAudit(
    val minutes: Int,
    val streams: Int,
    val songs: Int,
    val streakDays: Int,
    val skipRate: Double,
    val sessions: Int,
)

const val STATS_LOADING = "CRUNCHING YOUR LISTENING DATA…"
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

/**
 * Stats audit over the supplied listens: 30-second stream rule, minutes summed
 * only over counted listens, and skipRate = instant/early skips ÷ all window
 * listens — the same math as `mindbeat.stats()`.
 *
 * `songs` and `streakDays` match the displayed `StatsScreen` values: `songs`
 * is the distinct titled counted tracks capped at 10 (TS `topTracks.length`),
 * and the streak mirrors the TS day walk, whose i=0 miss does not break — so
 * a streak ending yesterday survives until today gets a counted listen.
 *
 * Window: the F21 Stats screen labels a 30-day box (`THE 30-DAY AUDIT` /
 * `30-DAY WINDOW`), so the default stays 30 days — a documented deviation from
 * TS `stats()`, which fetches the 180-day retention window into that box.
 * Callers mirroring the raw 180-day fetch can pass `rangeDays = 180`.
 */
fun statsAudit(
    listens: List<ListenRecord>,
    sessions: List<SessionRecord>,
    now: Long,
    rangeDays: Int = 30,
): StatsAudit {
    val floorTs = now - rangeDays * 86_400_000L
    val window = listens.filter { it.startedTs >= floorTs }
    val counted = window.filter { it.listenedMs >= STREAM_COUNT_SECONDS * 1000.0 }
    val streams = counted.size
    val minutes = counted.sumOf { it.listenedMs } / 60_000.0
    val songs = minOf(
        10,
        counted
            .filter { !it.title.isNullOrEmpty() }
            .map { it.trackId }
            .toSet().size,
    )
    val skipped = window.count { it.grade == ListenGrade.INSTANT_REJECT || it.grade == ListenGrade.EARLY_SKIP }
    val dayKeys = counted.map { localDayKeyOf(it.startedTs) }.toSet()
    var streak = 0
    for (i in 0 until 365) {
        val dayKey = localDayKeyOf(now - i * 86_400_000L)
        if (dayKey in dayKeys) streak += 1
        else if (i > 0) break
    }
    return StatsAudit(
        minutes = kotlin.math.floor(minutes + 0.5).toInt(),
        streams = streams,
        songs = songs,
        streakDays = streak,
        skipRate = if (window.isNotEmpty()) skipped.toDouble() / window.size else 0.0,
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

// --- F21 presentation completion: listening clock, legacy fallback, toasts ---

/** Ledger-derived stats supplied by the caller (mirrors `mindbeat.stats()`). */
data class LedgerStats(
    val minutes: Int,
    val streams: Int,
    val topTrackCount: Int,
    val topArtists: List<ArtistPlay>,
    val byHour: List<Int>? = null,
    val streakDays: Int? = null,
    val skipRate: Double? = null,
    val sessions: Int? = null,
)

/** v2.1 legacy play-count fallback (mirrors `getStats()`). */
data class LegacyStats(
    val minutesEstimate: Int,
    val totalPlays: Int,
    val distinctTracks: Int,
    val topArtists: List<ArtistPlay>,
)

/** The merged audit view. Optional fields stay null while the ledger is young. */
data class MergedStats(
    val minutes: Int,
    val streams: Int,
    val songs: Int,
    val topArtists: List<ArtistPlay>,
    val byHour: List<Int>?,
    val streakDays: Int?,
    val skipRate: Double?,
    val sessions: Int?,
)

/**
 * §10.4 "never emptier than before": a RESOLVED-BUT-EMPTY ledger (0 counted
 * streams) must not zero out numbers legacy play counts can still provide.
 * `?:` alone cannot do this — 0 is not nullish — so maturity is explicit.
 * Ledger-only fields (clock/streak/skip/sessions) stay honestly null when the
 * ledger is not usable; they are never borrowed from legacy play counts.
 */
fun mergeStats(ledger: LedgerStats?, legacy: LegacyStats?): MergedStats {
    val artists = if (ledger?.topArtists?.isNotEmpty() == true) ledger.topArtists else (legacy?.topArtists ?: emptyList())
    if (ledger != null && ledger.streams > 0) {
        return MergedStats(
            minutes = ledger.minutes,
            streams = ledger.streams,
            songs = ledger.topTrackCount,
            topArtists = artists,
            byHour = ledger.byHour,
            streakDays = ledger.streakDays,
            skipRate = ledger.skipRate,
            sessions = ledger.sessions,
        )
    }
    return MergedStats(
        minutes = legacy?.minutesEstimate ?: ledger?.minutes ?: 0,
        streams = legacy?.totalPlays ?: ledger?.streams ?: 0,
        songs = legacy?.distinctTracks ?: ledger?.topTrackCount ?: 0,
        topArtists = artists,
        byHour = null,
        streakDays = null,
        skipRate = null,
        sessions = null,
    )
}

/** 24 local-hour buckets of 30-second-rule streams (the ledger's visible proof). */
fun listeningClockByHour(listens: List<ListenRecord>): List<Int> {
    val buckets = IntArray(24)
    for (l in listens) {
        if (l.listenedMs < STREAM_COUNT_SECONDS * 1000.0) continue
        val hour = Calendar.getInstance().apply { timeInMillis = l.startedTs }.get(Calendar.HOUR_OF_DAY)
        buckets[hour] += 1
    }
    return buckets.toList()
}

/** Night bars (22:00–04:59) are orange; the rest of the day is acid. */
fun statsClockNight(hour: Int): Boolean = hour >= 22 || hour < 5

/** Bar height in dp: min 3, otherwise the share of a 64px band (never zero). */
fun statsClockHeight(count: Int, max: Int): Float =
    maxOf(3f, (count.toFloat() / maxOf(1, max)) * 64f)

const val STATS_CLOCK_TITLE = "LISTENING CLOCK"
const val STATS_CLOCK_SUB = "STREAMS BY HOUR — 30S+ LISTENS ONLY"
const val STATS_SESSION_RESOLVE_FAILED = "COULD NOT START PLAYBACK — THE SESSION DID NOT RESOLVE"
const val STATS_RESUME_FAILED = "COULD NOT RESUME — TRY AGAIN"
const val STATS_DECADE_THIN_EMPTY = "NO RADIO SURVIVED FROM %s — TOO THIN"
const val STATS_DECADE_RESOLVE_FAILED = "COULD NOT START PLAYBACK — THE DECADE DID NOT RESOLVE"
const val STATS_DECADE_ERROR = "THE TIME MACHINE SPUTTERED — TRY AGAIN"
const val STATS_BUSY_RESUMING = "RESUMING…"
const val STATS_BUSY_DIALING = "DIALING THE DECADE…"

/** The resume toast reports the RESOLVED count, never the candidate count. */
fun statsResumeToast(queued: Int): String = "RESUMED · $queued SONGS · MOSTLY YOUR SESSION"

fun statsDecadeThinToast(exactRung: String): String =
    STATS_DECADE_THIN_EMPTY.format(exactRung.uppercase(Locale.US))

/** Thin years say so; undated rows get an honest disclosure, never fake era purity. */
fun statsDecadeToast(ladder: QueryLadder, queued: Int, undated: Int, thin: Boolean): String {
    val suffix = if (undated > 0) " · $undated UNDATED" else ""
    return if (thin) {
        "THE SOUND OF ${ladder.decadeStart}s · THIN CATALOG · $queued SONGS$suffix"
    } else {
        "THE SOUND OF ${ladder.decadeStart}s · $queued SONGS$suffix"
    }
}

fun statsSessionRowLabel(vibeLabel: String, seedCount: Int, dateText: String): String =
    "$vibeLabel · $seedCount TRACKS · $dateText"

/** Rows whose own year metadata is absent are disclosed, not silently dropped. */
fun statsUndatedCount(tracks: List<Track>): Int = tracks.count { track ->
    val year = track.year // captured local: cross-module public property cannot smart-cast
    year == null || year <= 0
}

// --- F21 Stats screen display helpers (TS StatsScreen/RewindCards parity) ---

/** `fmtMinutes` from `src/screens/StatsScreen.tsx`. */
fun formatStatsMinutes(minutes: Int): String {
    if (minutes < 60) return "$minutes min"
    val hours = minutes / 60
    val remainder = minutes % 60
    return if (remainder != 0) "${hours}h ${remainder}m" else "${hours}h"
}

/** JS `Math.round(skipRate * 100)`; non-finite values fall back to 0%. */
fun statsSkipPercent(skipRate: Double): Int =
    if (skipRate.isFinite()) Math.round(skipRate * 100.0).toInt() else 0

/** Exact singular/plural stream count copy used by artists, songs and Time Machine. */
fun statsStreamsLabel(plays: Int): String = "$plays ${if (plays == 1) "STREAM" else "STREAMS"}"

/**
 * `Artwork` word initials: ASCII letters/digits only, first two word starts,
 * uppercased. Non-ASCII names yield empty and render the fallback glyph.
 */
fun statsInitials(source: String): String {
    val cleaned = source.replace(Regex("[^A-Za-z0-9 ]"), " ")
    return cleaned.split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
        .take(2)
        .joinToString("") { it[0].uppercaseChar().toString() }
}

fun statsTimeMachineYear(dayStartTs: Long): Int =
    Calendar.getInstance().apply { timeInMillis = dayStartTs }.get(Calendar.YEAR)

/** `{year} · {Month day}` in the local calendar, matching `toLocaleDateString('en-US')`. */
fun statsTimeMachineTitle(dayStartTs: Long): String {
    val year = statsTimeMachineYear(dayStartTs)
    val monthDay = SimpleDateFormat("MMMM d", Locale.US).format(Date(dayStartTs))
    return "$year · $monthDay"
}

/** `fmtMinutes(Math.round(minutes)) · N STREAMS` for the Time Machine summary. */
fun statsTimeMachineSub(minutes: Double, streams: Int): String {
    val rounded = if (minutes.isFinite()) kotlin.math.floor(minutes + 0.5).toInt() else 0
    return "${formatStatsMinutes(rounded)} · ${statsStreamsLabel(streams)}"
}

fun statsTimeMachineTrackLine(track: HistoricalTrack): String =
    "▸ ${track.title} — ${track.artist}"

/** Decade-radio button label: busy while dialing, otherwise the Time Machine year. */
fun statsDecadeButtonLabel(busy: Boolean, year: Int): String =
    if (busy) STATS_BUSY_DIALING else "PLAY THE SOUND OF $year"
