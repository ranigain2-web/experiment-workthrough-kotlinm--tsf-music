package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.HistoricalDay
import com.tsf.music.core.mindbeat.HistoricalTrack
import java.util.Calendar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

private fun localTs(year: Int, monthZeroBased: Int, day: Int): Long =
    Calendar.getInstance().apply {
        clear()
        set(year, monthZeroBased, day, 12, 0, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

private fun fullSummary(streakEndTs: Long? = localTs(2026, Calendar.JUNE, 15)) = WrappedSummary(
    rangeDays = 30,
    streams = 1234,
    minutes = 90,
    topArtist = ArtistPlay("Arijit Singh", 12),
    topTrack = TrackPlay("Kesariya", "Arijit Singh", 8),
    midnight = TrackPlay("Channa Mereya", "Arijit Singh", 3),
    aura = WrappedAura(AuraLabel.GOLDEN_HOUR, 0.62, 0.48),
    streakDays = 4,
    streakEndTs = streakEndTs,
    topArtists = listOf(ArtistPlay("Arijit Singh", 12)),
    topTracks = listOf(TrackPlay("Kesariya", "Arijit Singh", 8)),
)

class StatsFidelityTest {

    @Test
    @DisplayName("F21 · wrapped cards are a closed five-card truth-conditioned sequence")
    fun wrappedCardsExact() {
        val cards = wrappedCardLines(fullSummary())
        assertEquals(5, cards.size)
        assertEquals(
            listOf("THE HEADLINER", "ON REPEAT", "MIDNIGHT OBSESSION", "YOUR AURA", "THE LEDGER"),
            cards.map { it.kicker },
        )
        assertEquals(
            WrappedCardSpec("THE HEADLINER", "Arijit Singh", "12 streams this month"),
            cards[0],
        )
        assertEquals(
            WrappedCardSpec("ON REPEAT", "Kesariya", "Arijit Singh · 8 streams"),
            cards[1],
        )
        assertEquals(
            WrappedCardSpec("MIDNIGHT OBSESSION", "Channa Mereya", "Arijit Singh · played after midnight"),
            cards[2],
        )
        assertEquals(
            WrappedCardSpec("YOUR AURA", "GOLDEN HOUR", "energy 62% · warmth 48%"),
            cards[3],
        )
        val ledger = cards[4]
        assertEquals("1,234 STREAMS", ledger.title)
        assertTrue(ledger.sub.startsWith("90 minutes · 4-day streak thru "), ledger.sub)
        assertTrue(ledger.sub.endsWith("Jun 15"), ledger.sub)
    }

    @Test
    @DisplayName("F21 · wrapped cards stay honest when every optional aggregate is absent")
    fun wrappedCardsFallbacks() {
        val bare = fullSummary(streakEndTs = null).copy(
            streams = 10,
            minutes = 10,
            topArtist = null,
            topTrack = null,
            midnight = null,
            aura = null,
            streakDays = 0,
        )
        val cards = wrappedCardLines(bare)
        assertEquals(WrappedCardSpec("THE HEADLINER", "—", "nothing filed yet"), cards[0])
        assertEquals(WrappedCardSpec("ON REPEAT", "—", "nothing filed yet"), cards[1])
        assertEquals(
            WrappedCardSpec("MIDNIGHT OBSESSION", "SLEEP IS SACRED", "no 12–4am listening on file"),
            cards[2],
        )
        assertEquals(WrappedCardSpec("YOUR AURA", "—", "energy 0% · warmth 0%"), cards[3])
        assertEquals("10 STREAMS", cards[4].title)
        assertEquals("10 minutes · no active-day streak", cards[4].sub)
        // Even when streakDays is positive, a missing anchor never invents a date.
        val unanchored = fullSummary(streakEndTs = null)
        assertEquals("90 minutes · no active-day streak", wrappedCardLines(unanchored)[4].sub)
    }

    @Test
    @DisplayName("F21 · wrapped share text is deterministic with honest optional lines")
    fun wrappedShareExact() {
        val full = wrappedShareText(fullSummary())
        assertEquals(
            listOf(
                "MY MONTH IN MUSIC · TSF REWIND",
                "Top artist: Arijit Singh (12 streams)",
                "On repeat: Kesariya",
                "Aura: GOLDEN HOUR",
                "1234 streams · 90 min · 4-day streak thru Jun 15",
            ),
            full.lines(),
        )
        val bare = fullSummary(streakEndTs = null).copy(
            streams = 10,
            minutes = 10,
            topArtist = null,
            topTrack = null,
            aura = null,
            streakDays = 0,
        )
        assertEquals(
            listOf(
                "MY MONTH IN MUSIC · TSF REWIND",
                "10 streams · 10 min · no active-day streak",
            ),
            wrappedShareText(bare).lines(),
        )
        assertEquals(full, wrappedShareText(fullSummary()), "pure — same summary, same text")
    }

    @Test
    @DisplayName("F21 · audit formats minutes, rounds skip rate and pluralizes streams")
    fun auditPresentationHelpers() {
        assertEquals("10 min", formatStatsMinutes(10))
        assertEquals("59 min", formatStatsMinutes(59))
        assertEquals("1h", formatStatsMinutes(60))
        assertEquals("1h 30m", formatStatsMinutes(90))
        assertEquals("2h 5m", formatStatsMinutes(125))
        assertEquals(20, statsSkipPercent(0.195))
        assertEquals(18, statsSkipPercent(0.184))
        assertEquals(0, statsSkipPercent(Double.NaN))
        assertEquals(0, statsSkipPercent(Double.POSITIVE_INFINITY))
        assertEquals("1 STREAM", statsStreamsLabel(1))
        assertEquals("2 STREAMS", statsStreamsLabel(2))
        assertEquals("0 STREAMS", statsStreamsLabel(0))
    }

    @Test
    @DisplayName("F21 · artwork initials use the first two word starts and ASCII-only input")
    fun initialsParity() {
        assertEquals("AS", statsInitials("Arijit Singh"))
        assertEquals("AS", statsInitials("Arijit Singh & Pritam"))
        assertEquals("AR", statsInitials("A,R Rahman"))
        assertEquals("D", statsInitials("Dua"))
        assertEquals("", statsInitials("ए आर रहमान"), "non-ASCII names fall back to the music glyph")
        assertEquals("", statsInitials("—"))
    }

    @Test
    @DisplayName("F21 · time machine formats year/date, rounded minutes, streams and rows")
    fun timeMachinePresentationHelpers() {
        val ts = localTs(2025, Calendar.JUNE, 15)
        assertEquals(2025, statsTimeMachineYear(ts))
        assertEquals("2025 · June 15", statsTimeMachineTitle(ts))
        assertEquals("31 min · 1 STREAM", statsTimeMachineSub(30.6, 1))
        assertEquals("1h 30m · 3 STREAMS", statsTimeMachineSub(90.4, 3))
        assertEquals(
            "▸ Channa Mereya — Arijit Singh",
            statsTimeMachineTrackLine(HistoricalTrack("t1", "Channa Mereya", "Arijit Singh", 5)),
        )
        assertEquals("DIALING THE DECADE…", statsDecadeButtonLabel(busy = true, year = 2025))
        assertEquals("PLAY THE SOUND OF 2025", statsDecadeButtonLabel(busy = false, year = 2025))
        assertEquals("PLAY THE SOUND OF A DECADE", statsDecadeButtonLabel(busy = false, year = null))
    }

    @Test
    @DisplayName("F21 · radar share swallows sheet failure but rethrows cancellation")
    fun radarShareFailureHandling() = runBlocking {
        val shared = mutableListOf<String>()
        assertTrue(shareRadarSafely({ text -> shared += text }, "radar-code"))
        assertEquals(listOf("radar-code"), shared)
        assertFalse(
            shareRadarSafely({ throw IllegalStateException("share sheet closed") }, "radar-code"),
            "share failure resolves false like TS .catch(() => undefined)",
        )
        var rethrown = false
        try {
            shareRadarSafely({ throw CancellationException("cancelled") }, "radar-code")
        } catch (e: CancellationException) {
            rethrown = e.message == "cancelled"
        }
        assertTrue(rethrown, "cancellation must never be disguised as a share failure")
    }

    @Test
    @DisplayName("F21 · rewind share never throws on a closed sheet but rethrows cancellation")
    fun rewindShareFailureHandling() = runBlocking {
        val shared = mutableListOf<String>()
        assertTrue(shareRewindSafely({ text -> shared += text }, "rewind-code"))
        assertEquals(listOf("rewind-code"), shared)
        assertFalse(
            shareRewindSafely({ throw IllegalStateException("share sheet closed") }, "rewind-code"),
            "shareWrappedNow catches the sheet failure and resolves an outcome, never rejects",
        )
        var rethrown = false
        try {
            shareRewindSafely({ throw CancellationException("cancelled") }, "rewind-code")
        } catch (e: CancellationException) {
            rethrown = e.message == "cancelled"
        }
        assertTrue(rethrown, "cancellation must never be disguised as a share failure")
    }

    @Test
    @DisplayName("F21 · radar chart renders six labelled axes through the locked geometry")
    fun radarChartLabelsAndGeometry() {
        assertEquals(
            listOf("ENERGY", "VIBE", "RANGE", "FINDS", "LOYALTY", "ERAS"),
            RADAR_AXIS_LABELS,
        )
        val axes = RadarAxes(1.0, 0.5, 0.08, 0.0, 1.0, 2.0 / 6.0)
        assertEquals(listOf(1.0, 0.5, 0.08, 0.0, 1.0, 2.0 / 6.0), radarAxisValues(axes))
        val geo = radarChartGeometry(axes)
        assertEquals(6, geo.frame.size)
        assertEquals(6, geo.data.size)
        assertEquals(6, geo.frameEdges.size)
        assertEquals(6, geo.dataEdges.size)
        assertEquals(6, geo.spokes.size)
        assertEquals(120.0, geo.center.x, 1e-9)
        assertEquals(120.0, geo.center.y, 1e-9)
        val topLeft = radarLabelPlacement(RadarPoint(100.0, 50.0), 240.0)
        assertEquals(66.0, topLeft.left, 1e-9)
        assertEquals(34.0, topLeft.top, 1e-9)
        val topCenter = radarLabelPlacement(RadarPoint(120.0, 50.0), 240.0)
        assertEquals(106.0, topCenter.left, 1e-9)
        val right = radarLabelPlacement(RadarPoint(140.0, 100.0), 240.0)
        assertEquals(150.0, right.left, 1e-9)
        assertEquals(84.0, right.top, 1e-9)
        val bottom = radarLabelPlacement(RadarPoint(120.0, 200.0), 240.0)
        assertEquals(106.0, bottom.left, 1e-9)
        assertEquals(204.0, bottom.top, 1e-9)
        assertFalse(radarIsEmpty(axes))
        assertTrue(radarIsEmpty(RadarAxes(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)))
    }
}
