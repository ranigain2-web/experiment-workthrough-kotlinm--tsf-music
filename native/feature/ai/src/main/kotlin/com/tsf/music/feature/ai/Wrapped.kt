package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.STREAM_COUNT_SECONDS
import com.tsf.music.core.mindbeat.Wrapped as WrappedConfig
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private const val DAY_MS = 86_400_000L

enum class AuraLabel(val wire: String) {
    GOLDEN_HOUR("GOLDEN_HOUR"),
    RED_LINE("RED_LINE"),
    SOFT_LANDING("SOFT_LANDING"),
    DEEP_FOG("DEEP_FOG"),
}

data class ArtistPlay(val artist: String, val plays: Int)

data class TrackPlay(val title: String, val artist: String, val plays: Int)

data class WrappedAura(val label: AuraLabel, val energy: Double, val valence: Double)

data class WrappedSummary(
    val rangeDays: Int,
    val streams: Int,
    val minutes: Int,
    val topArtist: ArtistPlay?,
    val topTrack: TrackPlay?,
    val midnight: TrackPlay?,
    val aura: WrappedAura?,
    val streakDays: Int,
    val streakEndTs: Long?,
    val topArtists: List<ArtistPlay>,
    val topTracks: List<TrackPlay>,
)

fun auraFor(energy: Double, valence: Double): AuraLabel {
    val s = WrappedConfig.AURA_SPLIT
    val e = if (energy.isFinite()) energy else s
    val v = if (valence.isFinite()) valence else s
    if (e >= s) return if (v >= s) AuraLabel.GOLDEN_HOUR else AuraLabel.RED_LINE
    return if (v >= s) AuraLabel.SOFT_LANDING else AuraLabel.DEEP_FOG
}

private fun localDayKey(ts: Long): Int {
    val cal = Calendar.getInstance().apply { timeInMillis = ts }
    return cal.get(Calendar.YEAR) * 10000 + (cal.get(Calendar.MONTH) + 1) * 100 + cal.get(Calendar.DAY_OF_MONTH)
}

private fun hourOf(ts: Long): Int {
    val cal = Calendar.getInstance().apply { timeInMillis = ts }
    return cal.get(Calendar.HOUR_OF_DAY)
}

private fun jsRound(x: Double): Int = kotlin.math.floor(x + 0.5).toInt()

/**
 * The local rewind for the last [rangeDays] days, or null below the honest
 * stream floor (10 streams past the 30-second rule).
 */
fun buildWrapped(listens: List<ListenRecord>, rangeDays: Int, now: Long): WrappedSummary? {
    val floorTs = now - rangeDays * DAY_MS
    val window = listens.filter { it.startedTs >= floorTs }

    var streams = 0
    var minutes = 0.0
    val artistAgg = LinkedHashMap<String, Pair<String, Int>>()
    val trackAgg = LinkedHashMap<String, TrackPlay>()
    val midnightAgg = LinkedHashMap<String, TrackPlay>()
    val daySet = HashSet<Int>()
    var energySum = 0.0
    var valenceSum = 0.0
    var featureRows = 0

    for (l in window) {
        if (l.listenedMs < STREAM_COUNT_SECONDS * 1000.0) continue
        streams += 1
        minutes += l.listenedMs / 60000.0
        daySet.add(localDayKey(l.startedTs))
        val existingArtist = artistAgg[l.artist]
        artistAgg[l.artist] = l.artist to ((existingArtist?.second ?: 0) + 1)
        // TS `if (l.title)`: only titled listens enter the track/midnight
        // aggregates. Capture into a local val so the null check smart-casts
        // it to the non-null String that `TrackPlay.title` requires.
        val title = l.title
        if (title != null && title.isNotEmpty()) {
            val t = trackAgg[l.trackId]
            trackAgg[l.trackId] = TrackPlay(
                title = t?.title ?: title,
                artist = t?.artist ?: l.artist,
                plays = (t?.plays ?: 0) + 1,
            )
            val hour = hourOf(l.startedTs)
            if (hour >= WrappedConfig.MIDNIGHT_FROM_HOUR && hour < WrappedConfig.MIDNIGHT_TO_HOUR) {
                val m = midnightAgg[l.trackId]
                midnightAgg[l.trackId] = TrackPlay(
                    title = m?.title ?: title,
                    artist = m?.artist ?: l.artist,
                    plays = (m?.plays ?: 0) + 1,
                )
            }
        }
        if (l.energy.isFinite() && l.valence.isFinite()) {
            energySum += l.energy
            valenceSum += l.valence
            featureRows += 1
        }
    }

    if (streams < WrappedConfig.MIN_STREAMS) return null

    val topArtists = artistAgg.values
        .map { ArtistPlay(it.first, it.second) }
        .sortedWith(compareByDescending<ArtistPlay> { it.plays }.thenBy { it.artist })
        .take(WrappedConfig.TOP_ARTIST_COUNT)
    val topTracks = trackAgg.values
        .sortedWith(compareByDescending<TrackPlay> { it.plays }.thenBy { it.title })
        .take(WrappedConfig.TOP_TRACK_COUNT)
    val midnight = midnightAgg.values
        .sortedWith(compareByDescending<TrackPlay> { it.plays }.thenBy { it.title })
        .firstOrNull()

    var streakDays = 0
    var streakEndTs: Long? = null
    if (daySet.isNotEmpty()) {
        val lastActive = daySet.max()
        val ky = lastActive / 10000
        val km = (lastActive % 10000) / 100
        val kd = lastActive % 100
        val cursor = Calendar.getInstance().apply {
            clear()
            set(ky, km - 1, kd, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        for (i in 0 until 365) {
            val key = cursor.get(Calendar.YEAR) * 10000 +
                (cursor.get(Calendar.MONTH) + 1) * 100 +
                cursor.get(Calendar.DAY_OF_MONTH)
            if (!daySet.contains(key)) break
            streakDays += 1
            if (streakDays == 1) streakEndTs = cursor.timeInMillis
            cursor.add(Calendar.DATE, -1)
        }
    }

    val energy = if (featureRows > 0) energySum / featureRows else 0.0
    val valence = if (featureRows > 0) valenceSum / featureRows else 0.0

    return WrappedSummary(
        rangeDays = rangeDays,
        streams = streams,
        minutes = jsRound(minutes),
        topArtist = topArtists.firstOrNull(),
        topTrack = topTracks.firstOrNull(),
        midnight = midnight,
        aura = WrappedAura(auraFor(energy, valence), energy, valence),
        streakDays = streakDays,
        streakEndTs = streakEndTs,
        topArtists = topArtists,
        topTracks = topTracks,
    )
}

/** One LOCAL REWIND card line (`src/share/cardSpec.ts` `WrappedCardSpec`). */
data class WrappedCardSpec(
    val kicker: String,
    val title: String,
    val sub: String,
)

private fun enInt(value: Int): String = NumberFormat.getIntegerInstance(Locale.US).format(value)

private fun shortLocalDate(ts: Long): String =
    SimpleDateFormat("MMM d", Locale.US).format(Date(ts))

private fun jsPercent(value: Double): Int =
    if (value.isFinite()) Math.round(value * 100.0).toInt() else 0

/**
 * The closed five-card rewind sequence. Optional aggregates stay honest:
 * a missing artist/track/aura/streak says so instead of fabricating data.
 */
fun wrappedCardLines(s: WrappedSummary): List<WrappedCardSpec> {
    val topArtist = s.topArtist
    val topTrack = s.topTrack
    val midnight = s.midnight
    val aura = s.aura
    val streak = if (s.streakDays > 0 && s.streakEndTs != null) {
        "${s.streakDays}-day streak thru ${shortLocalDate(s.streakEndTs)}"
    } else {
        "no active-day streak"
    }
    return listOf(
        WrappedCardSpec(
            kicker = "THE HEADLINER",
            title = topArtist?.artist ?: "—",
            sub = if (topArtist != null) "${enInt(topArtist.plays)} streams this month" else "nothing filed yet",
        ),
        WrappedCardSpec(
            kicker = "ON REPEAT",
            title = topTrack?.title ?: "—",
            sub = if (topTrack != null) "${topTrack.artist} · ${enInt(topTrack.plays)} streams" else "nothing filed yet",
        ),
        WrappedCardSpec(
            kicker = "MIDNIGHT OBSESSION",
            title = midnight?.title ?: "SLEEP IS SACRED",
            sub = if (midnight != null) "${midnight.artist} · played after midnight" else "no 12–4am listening on file",
        ),
        WrappedCardSpec(
            kicker = "YOUR AURA",
            title = aura?.label?.wire?.replace('_', ' ') ?: "—",
            sub = "energy ${jsPercent(aura?.energy ?: 0.0)}% · warmth ${jsPercent(aura?.valence ?: 0.0)}%",
        ),
        WrappedCardSpec(
            kicker = "THE LEDGER",
            title = "${enInt(s.streams)} STREAMS",
            sub = "${enInt(s.minutes)} minutes · $streak",
        ),
    )
}

/** The rewind's deterministic text-share fallback. */
fun wrappedShareText(s: WrappedSummary): String {
    val bits = ArrayList<String>()
    bits.add("MY MONTH IN MUSIC · TSF REWIND")
    val topArtist = s.topArtist
    if (topArtist != null) bits.add("Top artist: ${topArtist.artist} (${topArtist.plays} streams)")
    val topTrack = s.topTrack
    if (topTrack != null) bits.add("On repeat: ${topTrack.title}")
    val aura = s.aura
    if (aura != null) bits.add("Aura: ${aura.label.wire.replace('_', ' ')}")
    val streak = if (s.streakDays > 0 && s.streakEndTs != null) {
        "${s.streakDays}-day streak thru ${shortLocalDate(s.streakEndTs)}"
    } else {
        "no active-day streak"
    }
    bits.add("${s.streams} streams · ${s.minutes} min · $streak")
    return bits.joinToString("\n")
}
