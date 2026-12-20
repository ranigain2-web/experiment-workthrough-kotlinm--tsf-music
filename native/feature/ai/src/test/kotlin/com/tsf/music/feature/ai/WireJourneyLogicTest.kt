package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.MoodJourney
import com.tsf.music.core.mindbeat.MoodJourneyResult
import com.tsf.music.core.mindbeat.MoodPoint
import com.tsf.music.core.mindbeat.planMoodPath
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.math.abs

private const val JOIN_NOW = 1_756_400_000_000L

private fun journeyTrack(id: String): Track =
    Track(id = id, title = "Title $id", artist = "Artist", artwork = "", duration = 180.0, source = TrackSource.SAAVN)

class WireJourneyLogicTest {

    @Test
    @DisplayName("F23 wire · concert card copy and drift disclosure carry the pinned literals")
    fun concertCopyLiterals() {
        assertEquals("JOIN A CONCERT", WIRE_CONCERT_TITLE)
        assertEquals("PASTE THE CONCERT CODE…", WIRE_CONCERT_PLACEHOLDER)
        assertEquals("JOIN THE ROOM", WIRE_CONCERT_IDLE)
        assertEquals("READING THE ROOM…", WIRE_CONCERT_BUSY)
        assertEquals("THAT CODE DID NOT PARSE — ASK FOR A FRESH ONE", WIRE_CONCERT_BAD_CODE)
        assertEquals("THE ROOM DID NOT RESOLVE — ASK FOR A FRESH CODE", WIRE_CONCERT_UNRESOLVED)
        assertEquals(
            "NO SERVER — THE CODE IS THE ROOM · EACH PHONE STARTS ON ITS OWN CLOCK (±500MS IS REAL)",
            WIRE_CONCERT_FOOTER,
        )
        assertEquals("THE ROOM STARTS IN 5S — KEEP THE APP OPEN", concertScheduledToast(5_000L))
        assertEquals("THE ROOM STARTS IN 2S — KEEP THE APP OPEN", concertScheduledToast(1_501L))
        assertEquals("JOINED IN PROGRESS · 3 SONGS — THEY ARE AHEAD OF YOU", concertLateToast(3))
        assertEquals("CONCERT QUEUED · 2 SONGS · CLOCKS MAY DRIFT ±500MS", concertQueuedToast(2))
    }

    @Test
    @DisplayName("F23 wire · mood journey copy, canned rows and test tags match the shipped constants")
    fun journeyCopyAndCannedRows() {
        assertEquals("MOOD JOURNEY", WIRE_JOURNEY_TITLE)
        assertEquals("A BOUNDED DRIFT · ±15% A SONG", WIRE_JOURNEY_SUB)
        assertEquals("PLOTTING THE DRIFT…", WIRE_JOURNEY_BUSY)
        assertEquals("THE BRAIN IS SWITCHED OFF — JOURNEYS NEED IT ON", WIRE_JOURNEY_OFF)
        assertEquals("THE CATALOG CANNOT FILL THIS JOURNEY YET", WIRE_JOURNEY_UNFILLED)
        assertEquals("COULD NOT START PLAYBACK — THE JOURNEY DID NOT RESOLVE", WIRE_JOURNEY_UNRESOLVED)
        assertEquals("THE JOURNEY FELL THROUGH — TRY AGAIN", WIRE_JOURNEY_FELL_THROUGH)
        assertEquals("A SLOT THE CATALOG CANNOT FILL IS SKIPPED — NEVER FAKE-FILLED", WIRE_JOURNEY_FOOTER)
        assertEquals("JOURNEY · 2 SONGS · ALL SLOTS FILLED", wireJourneyDoneToast(2, 0))
        assertEquals("JOURNEY · 2 SONGS · 1 SLOTS SKIPPED HONESTLY", wireJourneyDoneToast(2, 1))

        assertEquals(2, MoodJourney.CANNED.size)
        assertEquals("ANXIOUS → CALM", MoodJourney.CANNED[0].label)
        assertEquals("journey-anxious", wireJourneyTag(MoodJourney.CANNED[0].label))
        assertEquals(0.85, MoodJourney.CANNED[0].from.energy)
        assertEquals(0.25, MoodJourney.CANNED[0].from.valence)
        assertEquals(0.2, MoodJourney.CANNED[0].to.energy)
        assertEquals(0.75, MoodJourney.CANNED[0].to.valence)
        assertEquals("FLAT → LIFTED", MoodJourney.CANNED[1].label)
        assertEquals("journey-flat", wireJourneyTag(MoodJourney.CANNED[1].label))
        assertEquals(0.4, MoodJourney.CANNED[1].from.energy)
        assertEquals(0.35, MoodJourney.CANNED[1].from.valence)
        assertEquals(0.85, MoodJourney.CANNED[1].to.energy)
        assertEquals(0.85, MoodJourney.CANNED[1].to.valence)
    }

    @Test
    @DisplayName("F23 wire · prepareConcertJoin decodes, maps rows and computes the start plan honestly")
    fun prepareConcertJoin() {
        val code = encodeConcert(
            listOf(
                ConcertTrackInput(id = "a1", title = "Tum Hi Ho", artist = "Arijit Singh"),
                ConcertTrackInput(id = "b2", title = "Apna Bana Le", artist = "Sachin-Jigar", artwork = "http://art"),
            ),
            startAt = JOIN_NOW + 8_000L,
            now = JOIN_NOW,
        )!!
        val decision = prepareConcertJoin("  $code\n", JOIN_NOW)
        val ready = assertInstanceOf(ConcertJoinDecision.Ready::class.java, decision)
        assertEquals(listOf("a1", "b2"), ready.rows.map { it.id })
        assertEquals("http://art", ready.rows[1].artwork)
        assertEquals(8_000L, ready.plan.delayMs)
        assertFalse(ready.plan.late)
        assertTrue(concertNeedsSchedule(ready.plan))

        val immediate = assertInstanceOf(
            ConcertJoinDecision.Ready::class.java,
            prepareConcertJoin(
                encodeConcert(
                    listOf(ConcertTrackInput(id = "a1", title = "T", artist = "A")),
                    startAt = JOIN_NOW + 1_500L,
                    now = JOIN_NOW,
                )!!,
                JOIN_NOW,
            ),
        )
        assertFalse(concertNeedsSchedule(immediate.plan), "exactly on the threshold is an immediate join")

        assertEquals(ConcertJoinDecision.Invalid, prepareConcertJoin("not a code", JOIN_NOW))
    }

    @Test
    @DisplayName("F23 wire · startConcertRoom reports the real queued count, late wording and honest failures")
    fun startConcertRoom() = runBlocking {
        val rows = listOf(journeyTrack("a"), journeyTrack("b"), journeyTrack("c"))
        var seenIndex = -1
        val onTime = startConcertRoom(rows, false) { queued, startIndex ->
            seenIndex = startIndex
            queued.size
        }
        assertEquals("CONCERT QUEUED · 3 SONGS · CLOCKS MAY DRIFT ±500MS", onTime)
        assertEquals(0, seenIndex)

        assertEquals("JOINED IN PROGRESS · 3 SONGS — THEY ARE AHEAD OF YOU", startConcertRoom(rows, true) { q, _ -> q.size })
        assertEquals("THE ROOM DID NOT RESOLVE — ASK FOR A FRESH CODE", startConcertRoom(rows, false) { _, _ -> 0 })
        assertEquals(
            "THE ROOM DID NOT RESOLVE — ASK FOR A FRESH CODE",
            startConcertRoom(rows, false) { _, _ -> throw IllegalStateException("engine down") },
        )

        val cancelled = runCatching {
            startConcertRoom(rows, false) { _, _ -> throw CancellationException("cancelled") }
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException, "cancellation must propagate, not become a toast")
    }

    @Test
    @DisplayName("F23 wire · runMoodJourney checks the kill switch fresh at press time and reports resolved counts")
    fun moodJourneyFlow() = runBlocking {
        val tracks = listOf(journeyTrack("a"), journeyTrack("b"))
        var disabled = true
        var disableChecks = 0
        var loads = 0
        var plays = 0
        val isDisabled: suspend () -> Boolean = {
            disableChecks += 1
            disabled
        }
        val load: suspend (MoodPoint, MoodPoint) -> MoodJourneyResult = { from, to ->
            loads += 1
            assertEquals(MoodPoint(0.85, 0.25), from)
            assertEquals(MoodPoint(0.2, 0.75), to)
            MoodJourneyResult(tracks = tracks, plan = emptyList(), skippedSlots = emptyList())
        }
        val play: suspend (List<Track>, Int) -> Int = { queued, _ ->
            plays += 1
            queued.size
        }

        assertEquals(WIRE_JOURNEY_OFF, runMoodJourney(MoodPoint(0.85, 0.25), MoodPoint(0.2, 0.75), isDisabled, load, play))
        assertEquals(1, disableChecks)
        assertEquals(0, loads, "brain off must not touch the catalog")
        assertEquals(0, plays)

        disabled = false // the switch flips AFTER composition/first call — pressed fresh
        assertEquals(
            "JOURNEY · 2 SONGS · ALL SLOTS FILLED",
            runMoodJourney(MoodPoint(0.85, 0.25), MoodPoint(0.2, 0.75), isDisabled, load, play),
        )
        assertEquals(2, disableChecks)
        assertEquals(1, loads)
        assertEquals(1, plays)
    }

    @Test
    @DisplayName("F23 wire · mood journey honest states: unfilled, unresolved, skipped slots, fell through, cancellation")
    fun moodJourneyHonestStates() = runBlocking {
        val enabled: suspend () -> Boolean = { false }
        val tracks = listOf(journeyTrack("a"), journeyTrack("b"))
        val playOk: suspend (List<Track>, Int) -> Int = { q, _ -> q.size }

        assertEquals(
            WIRE_JOURNEY_UNFILLED,
            runMoodJourney(
                MoodPoint(0.85, 0.25), MoodPoint(0.2, 0.75), enabled,
                loadJourney = { _, _ -> MoodJourneyResult(emptyList(), emptyList(), emptyList()) },
                playQueue = playOk,
            ),
        )
        assertEquals(
            WIRE_JOURNEY_UNRESOLVED,
            runMoodJourney(
                MoodPoint(0.85, 0.25), MoodPoint(0.2, 0.75), enabled,
                loadJourney = { _, _ -> MoodJourneyResult(tracks, emptyList(), emptyList()) },
                playQueue = { _, _ -> 0 },
            ),
        )
        assertEquals(
            "JOURNEY · 2 SONGS · 1 SLOTS SKIPPED HONESTLY",
            runMoodJourney(
                MoodPoint(0.85, 0.25), MoodPoint(0.2, 0.75), enabled,
                loadJourney = { _, _ -> MoodJourneyResult(tracks, emptyList(), listOf(2)) },
                playQueue = playOk,
            ),
        )
        assertEquals(
            WIRE_JOURNEY_FELL_THROUGH,
            runMoodJourney(
                MoodPoint(0.85, 0.25), MoodPoint(0.2, 0.75), enabled,
                loadJourney = { _, _ -> throw IllegalStateException("catalog offline") },
                playQueue = playOk,
            ),
        )

        val cancelled = runCatching {
            runMoodJourney(
                MoodPoint(0.85, 0.25), MoodPoint(0.2, 0.75), enabled,
                loadJourney = { _, _ -> throw CancellationException("unmounted") },
                playQueue = playOk,
            )
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException, "cancellation must propagate")
    }

    @Test
    @DisplayName("F23 wire · scheduled toast math and raw journey plan stay deterministic")
    fun schedulingBoundaries() {
        assertFalse(concertNeedsSchedule(ConcertStartPlan(delayMs = 1_500L, late = false)))
        assertTrue(concertNeedsSchedule(ConcertStartPlan(delayMs = 1_501L, late = false)))
        assertEquals("THE ROOM STARTS IN 1S — KEEP THE APP OPEN", concertScheduledToast(1_000L))
        assertEquals("THE ROOM STARTS IN 2S — KEEP THE APP OPEN", concertScheduledToast(1_001L))
        val plan = planMoodPath(MoodPoint(0.85, 0.25), MoodPoint(0.2, 0.75), 12)
        assertEquals(12, plan.size)
        for (i in 1 until plan.size) {
            assertTrue(abs(plan[i].energy - plan[i - 1].energy) <= MoodJourney.MAX_STEP + 1e-9)
            assertTrue(abs(plan[i].valence - plan[i - 1].valence) <= MoodJourney.MAX_STEP + 1e-9)
        }
    }
}
