package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.BlockName
import com.tsf.music.core.mindbeat.DayKind
import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.SessionRecord
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.SourceSurface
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
            statsListen("t$it", if (it < 2) 0 else 1, grade = if (it == 0) ListenGrade.EARLY_SKIP else ListenGrade.COMPLETED)
        }
        val short = statsListen("short", 1, listenedMs = 29_000.0)
        val old = statsListen("old", 31)
        val sessions = listOf(
            SessionRecord("s1", now - 60_000L, now, BlockName.MORNING, DayKind.WEEKDAY, 2, 120_000.0),
        )
        val audit = statsAudit(streams + short + old, sessions, now)
        assertEquals(10, audit.streams, "29s and 31-day-old listens excluded")
        assertEquals(10, audit.minutes)
        assertEquals(10, audit.songs)
        assertEquals(2, audit.streakDays, "today + yesterday are consecutive")
        assertEquals(0.1, audit.skipRate, 1e-9, "instant/early skips only, divided by all window listens")
        assertEquals(1, audit.sessions)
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
}
