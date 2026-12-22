package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.BlockName
import com.tsf.music.core.mindbeat.DayKind
import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.SessionRecord
import com.tsf.music.core.mindbeat.decadeQuery
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.Calendar

private fun statsNow(): Long = Calendar.getInstance().apply {
    clear(); set(2026, 5, 15, 12, 0, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

private fun statsListen(
    id: String,
    daysAgo: Int,
    listenedMs: Double = 60_000.0,
    grade: ListenGrade = ListenGrade.COMPLETED,
): ListenRecord {
    val now = statsNow()
    val cal = Calendar.getInstance().apply {
        timeInMillis = now - daysAgo * 86_400_000L
        set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    return ListenRecord(
        trackId = id, artist = "X", title = "T-$id", energy = 0.7, valence = 0.6,
        sessionId = "s1", surface = SourceSurface.USER_QUEUE, startedTs = cal.timeInMillis,
        listenedMs = listenedMs, durationMs = 210_000.0, completionRatio = 0.9,
        grade = grade, wasRecommended = false, explorationSlot = false,
    )
}

class StatsLogicTest {

    @Test
    @DisplayName("F21 · rewind tri-state distinguishes unavailable from empty")
    fun rewindTriState() {
        val ten = (0 until 10).map { statsListen("t$it", 1) }
        assertEquals(RewindState.UNAVAILABLE, rewindView(false, ten, statsNow()).state)
        assertEquals(RewindState.EMPTY, rewindView(true, emptyList(), statsNow()).state)
        val view = rewindView(true, ten, statsNow())
        assertEquals(RewindState.SUMMARY, view.state)
        assertEquals(10, view.summary!!.streams)
    }

    @Test
    @DisplayName("F21 · 30-day window, 30-second rule and skip rate are exact")
    fun auditExact() {
        val now = statsNow()
        val streams = (0 until 10).map {
            statsListen(
                "t$it",
                if (it < 2) 0 else 1,
                grade = when (it) {
                    0 -> ListenGrade.EARLY_SKIP
                    1 -> ListenGrade.INSTANT_REJECT
                    else -> ListenGrade.COMPLETED
                },
            )
        }
        // Sub-30s listens contribute 0 minutes but still count in the skipRate denominator;
        // their skip grade also enters the numerator (TS counts grade over every window listen).
        val shorts = (0 until 10).map {
            statsListen(
                "short$it",
                1,
                listenedMs = 29_000.0,
                grade = if (it == 0) ListenGrade.EARLY_SKIP else ListenGrade.COMPLETED,
            )
        }
        // 31-day-old listen: excluded from the window, minutes and skipRate numerator/denominator.
        val old = statsListen("old", 31, grade = ListenGrade.INSTANT_REJECT)
        val sessions = listOf(
            SessionRecord("s1", now - 60_000L, now, BlockName.MORNING, DayKind.WEEKDAY, 2, 120_000.0),
        )
        val audit = statsAudit(streams + shorts + old, sessions, now)
        assertEquals(10, audit.streams, "29s and 31-day-old listens excluded")
        assertEquals(10, audit.minutes, "only counted 30s+ listens add minutes (600s / 60, not 15)")
        assertEquals(10, audit.songs)
        assertEquals(2, audit.streakDays, "today + yesterday are consecutive")
        assertEquals(3.0 / 20.0, audit.skipRate, 1e-9, "instant/early skips ÷ all window listens (counted + short)")
        assertEquals(1, audit.sessions)
    }

    @Test
    @DisplayName("F21 · stats audit 30s boundary, zero-guard and explicit 180-day window")
    fun auditBoundaries() {
        val now = statsNow()
        val atFloor = statsListen("edge", 0, listenedMs = 30_000.0)
        val underFloor = statsListen("under", 0, listenedMs = 29_999.999, grade = ListenGrade.EARLY_SKIP)
        val audit = statsAudit(listOf(atFloor, underFloor), emptyList(), now)
        assertEquals(1, audit.streams, "exactly 30s counts; 29.999999s does not")
        assertEquals(1, audit.minutes, "Math.round(30000 / 60000) = 1 minute")
        assertEquals(1, audit.songs)
        assertEquals(1, audit.streakDays)
        assertEquals(0.5, audit.skipRate, 1e-9, "one early skip over two window listens")

        val empty = statsAudit(emptyList(), emptyList(), now)
        assertEquals(0, empty.minutes)
        assertEquals(0, empty.streams)
        assertEquals(0, empty.songs)
        assertEquals(0, empty.streakDays)
        assertEquals(0.0, empty.skipRate, 0.0, "empty window is zero-guarded")
        assertEquals(0, empty.sessions)

        val old = statsListen("old", 120, listenedMs = 60_000.0)
        assertEquals(0, statsAudit(listOf(old), emptyList(), now).streams, "default 30-day audit window")
        val wide = statsAudit(listOf(old), emptyList(), now, rangeDays = 180)
        assertEquals(1, wide.streams, "caller can request raw stats() 180-day fetch window")
        assertEquals(1, wide.minutes)
    }

    @Test
    @DisplayName("F21 · streak survives an empty today and breaks only on a missed prior day")
    fun auditStreakHoldsThroughToday() {
        val now = statsNow()
        // TS stats() does not break at i=0: an empty today still counts ending-yesterday streaks.
        val morning = listOf(statsListen("y1", 1), statsListen("y2", 2))
        assertEquals(2, statsAudit(morning, emptyList(), now).streakDays, "today empty, yesterday + day -2 consecutive")
        // A miss at i=1 breaks even when day -2 has a counted listen.
        val gapYesterday = listOf(statsListen("today", 0), statsListen("d2", 2))
        assertEquals(1, statsAudit(gapYesterday, emptyList(), now).streakDays, "today only — yesterday gap ends it")
        // Two empty days (today and yesterday) -> 0 even with day -2 present.
        assertEquals(0, statsAudit(listOf(statsListen("d2", 2)), emptyList(), now).streakDays)
        // Sub-30s listens do not extend the streak.
        val shortToday = listOf(
            statsListen("short", 0, listenedMs = 29_000.0),
            statsListen("y1", 1),
        )
        assertEquals(1, statsAudit(shortToday, emptyList(), now).streakDays, "29s listen today is not counted")
    }

    @Test
    @DisplayName("F21 · audit songs mirrors displayed topTracks (10 cap) and requires a title")
    fun auditSongsCapped() {
        val now = statsNow()
        val twelve = (0 until 12).map { statsListen("song$it", 0) }
        val audit = statsAudit(twelve, emptyList(), now)
        assertEquals(12, audit.streams)
        assertEquals(10, audit.songs, "TS StatsScreen shows ledger.topTracks.length capped at 10")

        val elevenTitledPlusUntitled = (0 until 11).map { statsListen("titled$it", 0) } +
            statsListen("untitled", 0).copy(title = "")
        val capped = statsAudit(elevenTitledPlusUntitled, emptyList(), now)
        assertEquals(12, capped.streams)
        assertEquals(10, capped.songs, "untitled ids never enter trackAgg; distinct titled still capped at 10")

        val repeats = (0 until 11).map { statsListen("same", 0) }
        assertEquals(1, statsAudit(repeats, emptyList(), now).songs, "repeated plays of one id are one song")
    }

    @Test
    @DisplayName("F21/P2 #33 · streak survives a today-without-listens morning (TS i=0 no-break)")
    fun auditStreakEndsYesterdayWhenTodayMissing() {
        val now = statsNow()
        val yesterdayAndBefore = listOf(
            statsListen("y1", 1),
            statsListen("y2", 2),
            statsListen("y3", 3),
        )
        val audit = statsAudit(yesterdayAndBefore, emptyList(), now)
        assertEquals(
            3,
            audit.streakDays,
            "consecutive counted days ending yesterday keep the streak while today is still empty",
        )

        // A gap before yesterday still breaks the streak (yesterday alone = 1).
        val onlyYesterday = statsAudit(listOf(statsListen("y1", 1)), emptyList(), now)
        assertEquals(1, onlyYesterday.streakDays)

        // No counted stream today or yesterday => 0 (a miss at yesterday breaks).
        val twoDaysAgoOnly = statsAudit(listOf(statsListen("d2", 2)), emptyList(), now)
        assertEquals(0, twoDaysAgoOnly.streakDays)
    }

    @Test
    @DisplayName("F21/P2 #33 · songs is the top-10 capped distinct counted tracks shown by StatsScreen")
    fun auditSongsCappedAtTen() {
        val now = statsNow()
        val twelve = (0 until 12).map { statsListen("t$it", 0) }
        val audit = statsAudit(twelve, emptyList(), now)
        assertEquals(12, audit.streams)
        assertEquals(10, audit.songs, "TS screen shows ledger.topTracks.length, capped at 10")
    }

    @Test
    @DisplayName("F21 · radar cold caption and deterministic share text")
    fun radarColdAndShare() {
        val empty = computeRadarAxes(emptyProfile(statsNow()), emptyList(), statsNow())
        assertTrue(radarIsEmpty(empty))
        assertFalse(radarIsEmpty(computeRadarAxes(emptyProfile(statsNow()), listOf(statsListen("t", 1)), statsNow())))
        val text = radarShareText(empty)
        assertEquals(text, radarShareText(empty))
        assertTrue(text.startsWith("MY TASTE RADAR — TSF MUSIC"))
        assertTrue(STATS_RADAR_FOOT.format(10).contains("10 COUNTED STREAMS"))
    }

    @Test
    @DisplayName("F21 · listening clock buckets only 30s+ streams into local hours")
    fun listeningClock() {
        fun at(hour: Int, id: String, ms: Double): ListenRecord {
            val cal = Calendar.getInstance().apply {
                timeInMillis = statsNow()
                set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            return statsListen(id, 0).copy(startedTs = cal.timeInMillis, listenedMs = ms)
        }
        val buckets = listeningClockByHour(
            listOf(
                at(23, "n1", 60_000.0), at(23, "n2", 31_000.0),
                at(2, "late", 90_000.0), at(12, "noon", 60_000.0),
                at(12, "short", 29_000.0), at(12, "zero", 0.0),
            ),
        )
        assertEquals(24, buckets.size)
        assertEquals(2, buckets[23], "exactly 30s counts; two night streams")
        assertEquals(1, buckets[2])
        assertEquals(1, buckets[12])
        assertEquals(4, buckets.sum(), "29s and 0s listens are excluded")
        assertTrue(statsClockNight(22)); assertTrue(statsClockNight(23))
        assertTrue(statsClockNight(0)); assertTrue(statsClockNight(4))
        assertFalse(statsClockNight(5)); assertFalse(statsClockNight(21))
        assertEquals(3f, statsClockHeight(0, 10), "empty bar keeps a 3px floor")
        assertEquals(64f, statsClockHeight(10, 10), "peak fills the 64px band")
        assertEquals(32f, statsClockHeight(5, 10))
    }

    @Test
    @DisplayName("F21 · legacy fallback never empties a young ledger (never emptier than before)")
    fun legacyFallback() {
        val legacy = LegacyStats(90, 42, 12, listOf(ArtistPlay("Legacy", 7)))
        val young = LedgerStats(0, 0, 0, emptyList(), IntArray(24).toList(), 0, 0.0, 0)
        val mergedYoung = mergeStats(young, legacy)
        assertEquals(90, mergedYoung.minutes, "a resolved-but-empty ledger must not zero legacy minutes")
        assertEquals(42, mergedYoung.streams)
        assertEquals(12, mergedYoung.songs)
        assertEquals(listOf(ArtistPlay("Legacy", 7)), mergedYoung.topArtists)
        assertEquals(null, mergedYoung.byHour, "ledger-only fields stay honestly null while young")
        assertEquals(null, mergedYoung.streakDays)
        assertEquals(null, mergedYoung.skipRate)
        assertEquals(null, mergedYoung.sessions)

        val clock = IntArray(24).also { it[12] = 3 }.toList()
        val mature = LedgerStats(120, 30, 15, listOf(ArtistPlay("Now", 9)), clock, 4, 0.2, 3)
        val mergedMature = mergeStats(mature, legacy)
        assertEquals(120, mergedMature.minutes)
        assertEquals(30, mergedMature.streams)
        assertEquals(15, mergedMature.songs)
        assertEquals(clock, mergedMature.byHour)
        assertEquals(4, mergedMature.streakDays)
        assertEquals(0.2, mergedMature.skipRate!!, 1e-9)
        assertEquals(3, mergedMature.sessions)
        assertEquals(listOf(ArtistPlay("Now", 9)), mergedMature.topArtists)

        assertEquals(42, mergeStats(null, legacy).streams, "a null ledger falls back to legacy")
        val none = mergeStats(null, null)
        assertEquals(0, none.streams); assertEquals(0, none.minutes); assertEquals(0, none.songs)
        assertTrue(none.topArtists.isEmpty())
    }

    @Test
    @DisplayName("Stats · top songs apply the 30s rule, aggregate by id, preserve ties and cap at 10")
    fun topTracksFromLedgerListens() {
        val base = statsListen("a", 0).copy(
            artist = "Arijit Singh",
            title = "Tum Hi Ho",
            durationMs = 200_400.0,
        )
        val listens = listOf(
            base,
            base.copy(startedTs = base.startedTs + 1_000),
            base.copy(startedTs = base.startedTs + 2_000),
            statsListen("b", 0).copy(title = "Kesariya", artist = "Arijit Singh"),
            statsListen("b", 0).copy(title = "Kesariya", artist = "Arijit Singh", startedTs = base.startedTs + 3_000),
            statsListen("short", 0, listenedMs = 29_999.0).copy(title = "Short"),
            statsListen("untitled", 0).copy(title = ""),
            statsListen("c", 0).copy(title = "Shape of You", artist = "Ed Sheeran"),
            statsListen("d", 0).copy(title = "Believer", artist = "Imagine Dragons"),
        )

        val got = statsTopTracks(listens)
        assertEquals(listOf("a", "b", "c", "d"), got.map { it.track.id })
        assertEquals(listOf(3, 2, 1, 1), got.map { it.plays })
        assertEquals("Tum Hi Ho", got[0].track.title)
        assertEquals("Arijit Singh", got[0].track.artist)
        assertEquals("", got[0].track.artwork)
        assertEquals(200.0, got[0].track.duration, 0.0)
        assertEquals(TrackSource.SAAVN, got[0].track.source)
        assertFalse(got[0].track.previewOnly)
        assertEquals(listOf("c", "d"), got.filter { it.plays == 1 }.map { it.track.id }, "ties keep insertion order")
        assertTrue(got.none { it.track.id == "short" }, "sub-30s listens never enter Top Songs")
        assertTrue(got.none { it.track.id == "untitled" }, "titleless listens have no playable Top Song row")

        // Existing aggregates still bump even when a later row lacks a title.
        val titledThenUntitled = listOf(
            base,
            base.copy(title = ""),
        )
        assertEquals(2, statsTopTracks(titledThenUntitled).single().plays)

        val many = (0 until 12).map { statsListen("m$it", 0) }
        assertEquals(10, statsTopTracks(many).size)
        assertEquals(3, statsTopTracks(many, limit = 3).size)
    }

    @Test
    @DisplayName("F21 · honest Stats toasts: resolved counts, thin/undated, brain-off")
    fun statsToasts() {
        assertEquals("RESUMED · 7 SONGS · MOSTLY YOUR SESSION", statsResumeToast(7))
        assertEquals("NO RADIO SURVIVED FROM 1994 HITS — TOO THIN", statsDecadeThinToast("1994 hits"))
        val ladder = decadeQuery(1994) // shipped :core:mindbeat ladder, not reimplemented
        assertEquals(1990, ladder.decadeStart)
        assertEquals(
            "THE SOUND OF 1990s · THIN CATALOG · 3 SONGS · 2 UNDATED",
            statsDecadeToast(ladder, 3, 2, true),
        )
        assertEquals("THE SOUND OF 1990s · 8 SONGS", statsDecadeToast(ladder, 8, 0, false))
        assertEquals("THE BRAIN IS SWITCHED OFF — DECADE RADIO NEEDS IT ON", STATS_BRAIN_OFF)
        assertEquals("THAT SESSION LOST ITS SPINE — CANNOT RESUME HONESTLY", STATS_SESSION_LOST)
        assertEquals("RESUMING…", STATS_BUSY_RESUMING)
        assertEquals("DIALING THE DECADE…", STATS_BUSY_DIALING)
        fun track(year: Int?) = Track(
            id = "t$year", title = "T", artist = "A", artwork = "",
            duration = 0.0, source = TrackSource.SAAVN, year = year,
        )
        assertEquals(2, statsUndatedCount(listOf(track(null), track(0), track(1994))))
    }
}
