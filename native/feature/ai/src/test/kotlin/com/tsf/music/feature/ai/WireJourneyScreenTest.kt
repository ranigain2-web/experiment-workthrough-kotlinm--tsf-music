package com.tsf.music.feature.ai

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.core.mindbeat.MoodJourneyResult
import com.tsf.music.core.mindbeat.MoodPoint
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val JOIN_NOW = 1_756_400_000_000L

private fun journeyTrack(id: String): Track =
    Track(id = id, title = "Song $id", artist = "Artist", artwork = "", duration = 180.0, source = TrackSource.SAAVN)

private fun wireTestCode(
    rows: List<ConcertTrackInput>,
    startAt: Long,
    now: Long = JOIN_NOW,
): String = encodeConcert(rows, startAt, now)
    ?: throw AssertionError("test concert fixture must encode")

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1600dp")
class WireJourneyScreenTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun waitForToastCount(toasts: List<String>, count: Int) {
        compose.waitUntil(timeoutMillis = 3_000) { toasts.size >= count }
        settle()
    }

    @Test
    fun F23_wireScreen_rendersConcertImportAndMoodJourneyCardsWithPinnedCopy() {
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "", onPromptChange = {}, busy = false, stage = 5,
                    result = null, sound = null, onRun = {}, onShuffle = {}, onSave = {},
                    onPlay = {}, onOpenStats = {},
                )
            }
        }

        compose.onNodeWithTag("concert-import-card").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(WIRE_CONCERT_TITLE).assertExists()
        compose.onNodeWithText(WIRE_CONCERT_PLACEHOLDER).assertExists()
        compose.onNodeWithTag("concert-import-input").assertExists()
        compose.onNodeWithTag("concert-import-btn").assertIsNotEnabled()
        compose.onNodeWithText(WIRE_CONCERT_IDLE).assertExists()
        compose.onNodeWithText(WIRE_CONCERT_FOOTER).assertExists()

        compose.onNodeWithTag("mood-journey-card").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(WIRE_JOURNEY_TITLE).assertExists()
        compose.onNodeWithText(WIRE_JOURNEY_SUB).assertExists()
        compose.onNodeWithTag("journey-anxious").assertExists()
        compose.onNodeWithTag("journey-flat").assertExists()
        compose.onNodeWithText("ANXIOUS → CALM").assertExists()
        compose.onNodeWithText("FLAT → LIFTED").assertExists()
        compose.onNodeWithText(WIRE_JOURNEY_FOOTER).assertExists()
    }

    @Test
    fun F23_wireScreen_joinsImmediateConcertWithExplicitRowMappingAndResolvedCount() {
        val toasts = mutableListOf<String>()
        val played = mutableListOf<List<Track>>()
        var playedIndex = -1
        val code = wireTestCode(
            rows = listOf(
                ConcertTrackInput(
                    id = "saavn-abc",
                    title = "Tum Hi Ho",
                    artist = "Arijit Singh",
                    artwork = "http://art/a",
                    duration = 261.2,
                    source = "saavn",
                    saavnId = "abc",
                    streamUrl = "http://leak-should-not-ship",
                ),
                ConcertTrackInput(id = "b2", title = "Apna Bana Le", artist = "Sachin-Jigar"),
            ),
            startAt = JOIN_NOW + 1_500L, // exactly on the schedule bound ⇒ joins now
        )
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "", onPromptChange = {}, busy = false, stage = 5,
                    result = null, sound = null, onRun = {}, onShuffle = {}, onSave = {},
                    onPlay = {}, onOpenStats = {},
                    now = { JOIN_NOW },
                    onToast = { toasts += it },
                    playQueue = { rows, index ->
                        played += rows
                        playedIndex = index
                        rows.size
                    },
                )
            }
        }

        compose.onNodeWithTag("concert-import-input").performScrollTo().performTextInput(code)
        compose.onNodeWithTag("concert-import-btn").assertIsEnabled().performScrollTo().performClick()
        waitForToastCount(toasts, 1)

        assertEquals(listOf("CONCERT QUEUED · 2 SONGS · CLOCKS MAY DRIFT ±500MS"), toasts)
        assertEquals(0, playedIndex)
        assertEquals(1, played.size)
        val first = played.single()[0]
        assertEquals("saavn-abc", first.id)
        assertEquals("Tum Hi Ho", first.title)
        assertEquals("Arijit Singh", first.artist)
        assertEquals("http://art/a", first.artwork)
        assertEquals(261.0, first.duration, 0.0)
        assertEquals(TrackSource.SAAVN, first.source)
        assertEquals("abc", first.saavnId)
        assertFalse(first.previewOnly)
        assertNull(first.streamUrl)
        assertNull(first.encryptedUrl)
        assertNull(first.previewUrl)
        val second = played.single()[1]
        assertEquals("b2", second.id)
        assertEquals("", second.artwork)
        assertEquals(0.0, second.duration, 0.0)
        assertEquals(TrackSource.SAAVN, second.source)
        assertNull(second.saavnId)
        // The code is consumed after a valid join.
        compose.onNodeWithTag("concert-import-btn").assertIsNotEnabled()
    }

    @Test
    fun F23_wireScreen_reportsBadCodeUnresolvedRoomAndLateJoinHonestly() {
        val toasts = mutableListOf<String>()
        var queued = 0
        val played = mutableListOf<List<Track>>()
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "", onPromptChange = {}, busy = false, stage = 5,
                    result = null, sound = null, onRun = {}, onShuffle = {}, onSave = {},
                    onPlay = {}, onOpenStats = {},
                    now = { JOIN_NOW },
                    onToast = { toasts += it },
                    playQueue = { rows, _ ->
                        played += rows
                        queued
                    },
                )
            }
        }

        compose.onNodeWithTag("concert-import-input").performScrollTo().performTextInput("not-a-concert-code")
        compose.onNodeWithTag("concert-import-btn").performScrollTo().performClick()
        waitForToastCount(toasts, 1)
        assertEquals(WIRE_CONCERT_BAD_CODE, toasts.last())
        assertTrue(played.isEmpty())

        val immediate = wireTestCode(
            rows = listOf(ConcertTrackInput(id = "r1", title = "One", artist = "A")),
            startAt = JOIN_NOW + 500L,
        )
        compose.onNodeWithTag("concert-import-input").performScrollTo().performTextReplacement(immediate)
        compose.onNodeWithTag("concert-import-btn").performScrollTo().performClick()
        waitForToastCount(toasts, 2)
        assertEquals(WIRE_CONCERT_UNRESOLVED, toasts.last())
        assertEquals(1, played.size)

        queued = 2
        played.clear()
        val late = wireTestCode(
            rows = listOf(
                ConcertTrackInput(id = "r1", title = "One", artist = "A"),
                ConcertTrackInput(id = "r2", title = "Two", artist = "B"),
            ),
            startAt = JOIN_NOW - 501L,
        )
        compose.onNodeWithTag("concert-import-input").performScrollTo().performTextReplacement(late)
        compose.onNodeWithTag("concert-import-btn").performScrollTo().performClick()
        waitForToastCount(toasts, 3)
        assertEquals("JOINED IN PROGRESS · 2 SONGS — THEY ARE AHEAD OF YOU", toasts.last())
        assertEquals(listOf("r1", "r2"), played.single().map { it.id })
    }

    @Test
    fun F23_wireScreen_immediateJoinResolvesQueueInBackgroundWithoutBusy() {
        val toasts = mutableListOf<String>()
        val gate = CompletableDeferred<Int>()
        var playCalls = 0
        val code = wireTestCode(
            rows = listOf(ConcertTrackInput(id = "r1", title = "One", artist = "A")),
            startAt = JOIN_NOW,
        )
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "", onPromptChange = {}, busy = false, stage = 5,
                    result = null, sound = null, onRun = {}, onShuffle = {}, onSave = {},
                    onPlay = {}, onOpenStats = {},
                    now = { JOIN_NOW },
                    onToast = { toasts += it },
                    playQueue = { _, _ ->
                        playCalls += 1
                        gate.await()
                    },
                )
            }
        }

        compose.onNodeWithTag("concert-import-input").performScrollTo().performTextInput(code)
        compose.onNodeWithTag("concert-import-btn").performScrollTo().performClick()
        compose.waitForIdle()
        // TS starts() fire-and-forget then clears concertBusy in finally: the
        // card leaves READING THE ROOM… while playQueue is still pending.
        compose.onNodeWithText(WIRE_CONCERT_BUSY).assertDoesNotExist()
        compose.onNodeWithText(WIRE_CONCERT_IDLE).assertExists()
        compose.onNodeWithTag("concert-import-btn").assertIsNotEnabled()
        assertEquals(1, playCalls)
        assertTrue(toasts.isEmpty())

        compose.runOnIdle { gate.complete(1) }
        waitForToastCount(toasts, 1)
        assertEquals("CONCERT QUEUED · 1 SONGS · CLOCKS MAY DRIFT ±500MS", toasts.single())
        assertEquals(1, playCalls)
        compose.onNodeWithText(WIRE_CONCERT_BUSY).assertDoesNotExist()
        compose.onNodeWithText(WIRE_CONCERT_IDLE).assertExists()
        compose.onNodeWithTag("concert-import-btn").assertIsNotEnabled()
    }

    @Test
    fun F23_wireScreen_schedulesConcertStartAndReplacesAPreviousTimer() {
        val toasts = mutableListOf<String>()
        val delays = mutableListOf<Long>()
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        val playedIds = mutableListOf<List<String>>()
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "", onPromptChange = {}, busy = false, stage = 5,
                    result = null, sound = null, onRun = {}, onShuffle = {}, onSave = {},
                    onPlay = {}, onOpenStats = {},
                    now = { JOIN_NOW },
                    onToast = { toasts += it },
                    playQueue = { rows, _ ->
                        playedIds += rows.map { it.id }
                        rows.size
                    },
                    concertDelay = { ms ->
                        delays += ms
                        val gate = CompletableDeferred<Unit>()
                        gates += gate
                        gate.await()
                    },
                )
            }
        }

        val first = wireTestCode(
            rows = listOf(
                ConcertTrackInput(id = "first-1", title = "One", artist = "A"),
                ConcertTrackInput(id = "first-2", title = "Two", artist = "B"),
            ),
            startAt = JOIN_NOW + 3_000L,
        )
        compose.onNodeWithTag("concert-import-input").performScrollTo().performTextInput(first)
        compose.onNodeWithTag("concert-import-btn").performScrollTo().performClick()
        waitForToastCount(toasts, 1)
        assertEquals("THE ROOM STARTS IN 3S — KEEP THE APP OPEN", toasts.single())
        assertEquals(listOf(3_000L), delays)
        compose.onNodeWithTag("concert-import-btn").assertIsNotEnabled()
        assertTrue(playedIds.isEmpty())

        val second = wireTestCode(
            rows = listOf(ConcertTrackInput(id = "second-1", title = "Three", artist = "C")),
            startAt = JOIN_NOW + 5_001L,
        )
        compose.onNodeWithTag("concert-import-input").performTextInput(second)
        compose.onNodeWithTag("concert-import-btn").performScrollTo().performClick()
        waitForToastCount(toasts, 2)
        assertEquals("THE ROOM STARTS IN 6S — KEEP THE APP OPEN", toasts.last())
        assertEquals(listOf(3_000L, 5_001L), delays)
        assertTrue("second join must not start before its delay", playedIds.isEmpty())

        // Completing the cancelled first timer must never start the first room.
        compose.runOnIdle { gates[0].complete(Unit) }
        settle()
        assertTrue(playedIds.isEmpty())
        assertEquals(2, toasts.size)

        compose.runOnIdle { gates[1].complete(Unit) }
        waitForToastCount(toasts, 3)
        assertEquals(listOf(listOf("second-1")), playedIds)
        assertEquals("CONCERT QUEUED · 1 SONGS · CLOCKS MAY DRIFT ±500MS", toasts.last())
    }

    @Test
    fun F23_wireScreen_cancelsPendingConcertTimerWhenRemoved() {
        val toasts = mutableListOf<String>()
        val playedIds = mutableListOf<String>()
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        var show by mutableStateOf(true)
        compose.setContent {
            PulseTheme {
                if (show) {
                    WireScreen(
                        prompt = "", onPromptChange = {}, busy = false, stage = 5,
                        result = null, sound = null, onRun = {}, onShuffle = {}, onSave = {},
                        onPlay = {}, onOpenStats = {},
                        now = { JOIN_NOW },
                        onToast = { toasts += it },
                        playQueue = { rows, _ ->
                            playedIds += rows.map { it.id }
                            rows.size
                        },
                        concertDelay = { ms ->
                            val gate = CompletableDeferred<Unit>()
                            gates += gate
                            gate.await()
                        },
                    )
                }
            }
        }

        val code = wireTestCode(
            rows = listOf(ConcertTrackInput(id = "armed-1", title = "One", artist = "A")),
            startAt = JOIN_NOW + 4_000L,
        )
        compose.onNodeWithTag("concert-import-input").performScrollTo().performTextInput(code)
        compose.onNodeWithTag("concert-import-btn").performScrollTo().performClick()
        waitForToastCount(toasts, 1)
        assertEquals(1, gates.size)
        assertEquals("THE ROOM STARTS IN 4S — KEEP THE APP OPEN", toasts.single())

        compose.runOnIdle { show = false }
        compose.waitForIdle()
        compose.onNodeWithTag("concert-import-card").assertDoesNotExist()
        compose.runOnIdle { gates[0].complete(Unit) }
        settle()
        assertTrue("unmounted screen must not start a queued room", playedIds.isEmpty())
        assertEquals(1, toasts.size)
    }

    @Test
    fun F23_wireScreen_moodJourneyChecksKillSwitchFreshAtPressAndToastsResolvedCount() {
        val toasts = mutableListOf<String>()
        var disabled = true
        var disableChecks = 0
        val loads = mutableListOf<Pair<MoodPoint, MoodPoint>>()
        val played = mutableListOf<List<Track>>()
        var queued = 2
        var result = MoodJourneyResult(
            tracks = listOf(journeyTrack("a"), journeyTrack("b")),
            plan = emptyList(),
            skippedSlots = listOf(2),
        )
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "", onPromptChange = {}, busy = false, stage = 5,
                    result = null, sound = null, onRun = {}, onShuffle = {}, onSave = {},
                    onPlay = {}, onOpenStats = {},
                    onToast = { toasts += it },
                    isBrainDisabled = {
                        disableChecks += 1
                        disabled
                    },
                    onMoodJourney = { from, to ->
                        loads += from to to
                        result
                    },
                    playQueue = { rows, _ ->
                        played += rows
                        queued
                    },
                )
            }
        }

        compose.onNodeWithTag("journey-anxious").performScrollTo().performClick()
        waitForToastCount(toasts, 1)
        assertEquals(WIRE_JOURNEY_OFF, toasts.single())
        assertEquals(1, disableChecks)
        assertTrue("brain off must not load a journey", loads.isEmpty())
        assertTrue(played.isEmpty())

        // Flipping the switch AFTER composition/first press must be observed fresh.
        disabled = false
        compose.onNodeWithTag("journey-anxious").performScrollTo().performClick()
        waitForToastCount(toasts, 2)
        assertEquals("JOURNEY · 2 SONGS · 1 SLOTS SKIPPED HONESTLY", toasts.last())
        assertEquals(2, disableChecks)
        assertEquals(
            listOf(MoodPoint(0.85, 0.25) to MoodPoint(0.2, 0.75)),
            loads,
        )
        assertEquals(listOf("a", "b"), played.single().map { it.id })

        // The toast reports the RESOLVED count (1), never the candidate count (2).
        queued = 1
        result = MoodJourneyResult(
            tracks = listOf(journeyTrack("a"), journeyTrack("b")),
            plan = emptyList(),
            skippedSlots = emptyList(),
        )
        compose.onNodeWithTag("journey-flat").performScrollTo().performClick()
        waitForToastCount(toasts, 3)
        assertEquals("JOURNEY · 1 SONGS · ALL SLOTS FILLED", toasts.last())
        assertEquals(3, disableChecks)
        assertEquals(MoodPoint(0.4, 0.35) to MoodPoint(0.85, 0.85), loads.last())
    }

    @Test
    fun F23_wireScreen_moodJourneyReportsHonestFailuresAndResetsBusy() {
        val toasts = mutableListOf<String>()
        var mode = "empty"
        val played = mutableListOf<List<Track>>()
        val tracks = listOf(journeyTrack("a"), journeyTrack("b"))
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "", onPromptChange = {}, busy = false, stage = 5,
                    result = null, sound = null, onRun = {}, onShuffle = {}, onSave = {},
                    onPlay = {}, onOpenStats = {},
                    onToast = { toasts += it },
                    isBrainDisabled = { false },
                    onMoodJourney = { _, _ ->
                        when (mode) {
                            "empty" -> MoodJourneyResult(emptyList(), emptyList(), emptyList())
                            "throw" -> throw IllegalStateException("catalog offline")
                            else -> MoodJourneyResult(tracks, emptyList(), emptyList())
                        }
                    },
                    playQueue = { rows, _ ->
                        played += rows
                        if (mode == "zero") 0 else rows.size
                    },
                )
            }
        }

        compose.onNodeWithTag("journey-anxious").performScrollTo().performClick()
        waitForToastCount(toasts, 1)
        assertEquals(WIRE_JOURNEY_UNFILLED, toasts.last())
        assertTrue(played.isEmpty())

        mode = "zero"
        compose.onNodeWithTag("journey-anxious").performScrollTo().performClick()
        waitForToastCount(toasts, 2)
        assertEquals(WIRE_JOURNEY_UNRESOLVED, toasts.last())

        mode = "throw"
        compose.onNodeWithTag("journey-anxious").performScrollTo().performClick()
        waitForToastCount(toasts, 3)
        assertEquals(WIRE_JOURNEY_FELL_THROUGH, toasts.last())
        // Failure still clears busy, so the next press is accepted.
        compose.onNodeWithTag("journey-anxious").performScrollTo().assertIsEnabled()

        mode = "ok"
        compose.onNodeWithTag("journey-anxious").performScrollTo().performClick()
        waitForToastCount(toasts, 4)
        assertEquals("JOURNEY · 2 SONGS · ALL SLOTS FILLED", toasts.last())
    }

    @Test
    fun F23_wireScreen_moodJourneyShowsPlottingDriftAndDisablesOtherRowsWhileBusy() {
        val toasts = mutableListOf<String>()
        val gate = CompletableDeferred<MoodJourneyResult>()
        var loadCalls = 0
        val tracks = listOf(journeyTrack("a"), journeyTrack("b"))
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "", onPromptChange = {}, busy = false, stage = 5,
                    result = null, sound = null, onRun = {}, onShuffle = {}, onSave = {},
                    onPlay = {}, onOpenStats = {},
                    onToast = { toasts += it },
                    isBrainDisabled = { false },
                    onMoodJourney = { _, _ ->
                        loadCalls += 1
                        gate.await()
                    },
                    playQueue = { rows, _ -> rows.size },
                )
            }
        }

        compose.onNodeWithTag("journey-anxious").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(WIRE_JOURNEY_BUSY).assertExists()
        compose.onNodeWithTag("journey-anxious").assertIsNotEnabled()
        compose.onNodeWithTag("journey-flat").assertIsNotEnabled()
        compose.onNodeWithTag("journey-flat").performClick()
        compose.waitForIdle()
        assertEquals("only one journey can run at a time", 1, loadCalls)
        assertTrue(toasts.isEmpty())

        compose.runOnIdle {
            gate.complete(MoodJourneyResult(tracks, emptyList(), emptyList()))
        }
        waitForToastCount(toasts, 1)
        assertEquals("JOURNEY · 2 SONGS · ALL SLOTS FILLED", toasts.single())
        compose.onNodeWithText(WIRE_JOURNEY_BUSY).assertDoesNotExist()
        compose.onNodeWithTag("journey-anxious").assertIsEnabled()
        compose.onNodeWithTag("journey-flat").assertIsEnabled()
    }
}
