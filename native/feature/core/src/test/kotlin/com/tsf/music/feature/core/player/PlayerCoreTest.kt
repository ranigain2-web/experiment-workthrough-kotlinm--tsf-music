package com.tsf.music.feature.core.player

import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.feature.core.screens.ConcertSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.Base64

/**
 * F24 pure locks — sing-along parsing/word spans, smart queue walk,
 * concert codec, sleep/focus timers, playback rate and crossfade.
 */
class PlayerCoreTest {
    private fun track(id: String, year: Int? = null): Track = Track(
        id = id,
        title = "T-$id",
        artist = "Artist-$id",
        artwork = "",
        duration = 200.0,
        source = TrackSource.SAAVN,
        year = year,
    )

    @DisplayName("F24: parseLrc parses 2/3-digit fractions, no-fraction stamps and sorts")
    @Test
    fun f24_parseLrc_fractions() {
        val lines = parseLrc("[00:01.5]a\n[01:02.05]b\n[02:03]c")
        assertEquals(listOf(1500L, 62050L, 123000L), lines.map { it.tMs })
        assertEquals(listOf("a", "b", "c"), lines.map { it.text })
    }

    @DisplayName("F24: parseLrc multi-stamp chorus expands and sorts stable")
    @Test
    fun f24_parseLrc_multiStamp() {
        val lines = parseLrc("[00:10.00][00:40.00]chorus\n[00:20.00]verse")
        assertEquals(
            listOf(10000L to "chorus", 20000L to "verse", 40000L to "chorus"),
            lines.map { it.tMs to it.text },
        )
        val ties = parseLrc("[00:10.00][00:10.00]same\n[00:10.00]second")
        assertEquals(listOf("same", "same", "second"), ties.map { it.text })
    }

    @DisplayName("F24: parseLrc drops metadata/stamp-only lines, offset shifts whole timeline")
    @Test
    fun f24_parseLrc_metadataAndOffset() {
        val lines = parseLrc("[ti:Song]\n[ar:Artist]\n[offset:+500]\n[00:05.00]real\n[00:15.00]")
        assertEquals(listOf(LrcLine(5500L, "real")), lines)
        assertEquals(listOf(LrcLine(10500L, "a")), parseLrc("[offset:+500]\n[00:10.00]a"))
        assertEquals(listOf(LrcLine(8800L, "a")), parseLrc("[offset:-1200]\n[00:10.00]a"))
        // last offset wins; case-insensitive match with surrounding whitespace
        assertEquals(
            listOf(LrcLine(9300L, "a")),
            parseLrc("[OFFSET: +900]\n[offset: -700]\n[00:10.00]a"),
        )
        assertEquals(emptyList<LrcLine>(), parseLrc(""))
        assertEquals(emptyList<LrcLine>(), parseLrc(null))
        assertEquals(emptyList<LrcLine>(), parseLrc("no stamps here"))
    }

    @DisplayName("F24: parseLrc truncates over-precise fractions to 3 digits")
    @Test
    fun f24_parseLrc_fractionTruncation() {
        assertEquals(listOf(LrcLine(1999L, "a")), parseLrc("[00:01.999999]a"))
        assertEquals(listOf(LrcLine(1005L, "b")), parseLrc("[00:01.0059]b"))
        assertEquals(listOf(LrcLine(1230L, "c")), parseLrc("[00:01:23]c"))
    }

    @DisplayName("F24: activeLrcIndex binary search -1 before first, exact, mid, past-end clamp")
    @Test
    fun f24_activeLrcIndex() {
        val lines = parseLrc("[00:10.00]a\n[00:20.00]b\n[00:30.00]c")
        assertEquals(-1, activeLrcIndex(lines, 0L))
        assertEquals(-1, activeLrcIndex(lines, 9999L))
        assertEquals(0, activeLrcIndex(lines, 10000L))
        assertEquals(0, activeLrcIndex(lines, 10001L))
        assertEquals(1, activeLrcIndex(lines, 29999L))
        assertEquals(2, activeLrcIndex(lines, 999999L))
        assertEquals(-1, activeLrcIndex(emptyList(), 5000L))
    }

    @DisplayName("F24: kinetic/karaoke literals and kineticLineSpec/kineticScrollTarget")
    @Test
    fun f24_kineticSpecs() {
        assertEquals(24, Kinetic.ACTIVE_FONT_SIZE)
        assertEquals(14, Kinetic.INACTIVE_FONT_SIZE)
        assertEquals(40, Kinetic.LINE_HEIGHT)
        assertEquals(0.38, Kinetic.INACTIVE_OPACITY)
        assertEquals(190, Kinetic.VIEW_HEIGHT_DP)
        assertEquals(6000L, Kinetic.TAIL_MS)
        assertEquals(28, Karaoke.ACTIVE_WORD_FONT_SIZE)
        assertEquals(0.75, Karaoke.SUNG_DIM)
        assertEquals(0.12, Karaoke.UPCOMING_LIFT)
        assertEquals(6000L, Karaoke.TAIL_MS)
        assertEquals(
            KineticSpec(24, 40, 1.0, "#5B4BC4"),
            kineticLineSpec(true, "#5B4BC4"),
        )
        assertEquals(
            KineticSpec(14, 40, 0.38, null),
            kineticLineSpec(false, "#5B4BC4"),
        )
        assertEquals(KineticSpec(24, 40, 1.0, null), kineticLineSpec(true, null))
        assertEquals(5.0, kineticScrollTarget(2, 190.0))
        assertEquals(0.0, kineticScrollTarget(0, 190.0))
        assertEquals(285.0, kineticScrollTarget(9, 190.0))
    }

    @DisplayName("F24: withWordSpans integer char-weighted allocation with 1ms floor and exact sum")
    @Test
    fun f24_withWordSpans_allocation() {
        val narrow = withWordSpans(
            listOf(LrcLine(5000L, "ab cde fghi"), LrcLine(5005L, "next")),
        )[0]
        assertEquals(listOf("ab", "cde", "fghi"), narrow.words.map { it.word })
        assertEquals(listOf(1L, 1L, 3L), narrow.words.map { it.endMs - it.startMs })
        assertEquals(5000L, narrow.words[0].startMs)
        assertEquals(5005L, narrow.words.last().endMs)
        assertTrue(narrow.words.all { it.endMs > it.startMs })

        val degenerate = withWordSpans(
            listOf(LrcLine(10000L, "a".repeat(100) + " b"), LrcLine(10002L, "next line words")),
        )[0]
        assertEquals(listOf("a".repeat(100), "b"), degenerate.words.map { it.word })
        assertEquals(listOf(1L, 1L), degenerate.words.map { it.endMs - it.startMs })
        assertEquals(10000L, degenerate.words[0].startMs)
        assertEquals(10002L, degenerate.words[1].endMs)

        val trimFloor = withWordSpans(
            listOf(LrcLine(7000L, "a".repeat(10) + " b c d e"), LrcLine(7005L, "next")),
        )[0]
        assertEquals(listOf(1L, 1L, 1L, 1L, 1L), trimFloor.words.map { it.endMs - it.startMs })
        assertEquals(7005L, trimFloor.words.last().endMs)
        assertTrue(trimFloor.words.all { it.endMs > it.startMs })

        val normal = withWordSpans(
            listOf(LrcLine(10000L, "Tum hi ho ab tum hi ho"), LrcLine(14000L, "next")),
        )[0]
        assertEquals(WordSpan("Tum", 10000L, 10750L), normal.words[0])
        assertEquals(
            listOf(750L, 500L, 500L, 500L, 750L, 500L, 500L),
            normal.words.map { it.endMs - it.startMs },
        )
        assertEquals(14000L, normal.endMs)
    }

    @DisplayName("F24: withWordSpans next-stamp spans, duration tail cap and structural degradation")
    @Test
    fun f24_withWordSpans_tailsAndDegradation() {
        val capped = withWordSpans(
            listOf(LrcLine(10000L, "one two")),
            durationMs = 30000.0,
        )[0]
        assertEquals(16000L, capped.endMs) // min(30000 - 10000, 6000) => tail 6000
        assertEquals(listOf(3000L, 3000L), capped.words.map { it.endMs - it.startMs })

        val shortTail = withWordSpans(
            listOf(LrcLine(10000L, "one two")),
            durationMs = 13000.0,
        )[0]
        assertEquals(13000L, shortTail.endMs)
        assertEquals(listOf(1500L, 1500L), shortTail.words.map { it.endMs - it.startMs })

        val noDuration = withWordSpans(listOf(LrcLine(5000L, "one two")))[0]
        assertEquals(11000L, noDuration.endMs)

        assertEquals(emptyList<WordSpan>(), withWordSpans(listOf(LrcLine(5000L, "one")))[0].words)
        assertEquals(
            emptyList<WordSpan>(),
            withWordSpans(listOf(LrcLine(5000L, "a b"), LrcLine(5000L, "c d")))[0].words,
        )
        assertEquals(
            emptyList<WordSpan>(),
            withWordSpans(listOf(LrcLine(5000L, "a b c d"), LrcLine(5003L, "x")))[0].words,
        )
    }

    @DisplayName("F24: activeWord bounds and word ownership on normal and degenerate lines")
    @Test
    fun f24_activeWord() {
        val line = withWordSpans(
            listOf(LrcLine(10000L, "Tum hi ho ab tum hi ho"), LrcLine(14000L, "next")),
        )[0]
        assertEquals(-1, activeWord(line, 9999L))
        assertEquals(0, activeWord(line, 10000L))
        assertEquals(0, activeWord(line, 10749L))
        assertEquals(1, activeWord(line, 10750L))
        assertEquals(6, activeWord(line, 13999L))
        assertEquals(-1, activeWord(line, 14000L))

        val degenerate = withWordSpans(
            listOf(LrcLine(10000L, "a".repeat(100) + " b"), LrcLine(10002L, "next line words")),
        )[0]
        assertEquals(-1, activeWord(degenerate, 9999L))
        assertEquals(0, activeWord(degenerate, 10000L))
        assertEquals(1, activeWord(degenerate, 10001L))
        assertEquals(-1, activeWord(degenerate, 10002L))
    }

    private val features = mapOf("a" to 0.9, "b" to 0.5, "c" to 0.1, "d" to 0.3, "e" to 0.7)

    @DisplayName("F24: optimizeQueueByVibe nearest-neighbor fixture and tie by original index")
    @Test
    fun f24_optimizeQueue_nearestNeighbor() {
        assertEquals(0.5, QueueVibe.MISSING_ENERGY)
        assertEquals(4, QueueVibe.MIN_TRACKS)
        assertEquals(0.25, QueueVibe.MAX_ENERGY_STEP)

        val input = listOf(track("b"), track("a"), track("c"), track("d"), track("e"))
        val res = optimizeQueueByVibe(input, features, emptyList(), 0.9)
        assertEquals(listOf("a", "e", "b", "d", "c"), res.order.map { it.id })
        assertEquals(0, res.pinnedKept)
        assertEquals(0.2, res.largestStep, 0.0)
        assertTrue(stepWithinBound(res.largestStep))
        assertEquals(input.map { it.id }.sorted(), res.order.map { it.id }.sorted())
        assertEquals(input.size, res.order.size)

        val tie = optimizeQueueByVibe(
            listOf(track("x"), track("f"), track("b")),
            mapOf("b" to 0.5, "f" to 0.5, "x" to 0.9),
            emptyList(),
            0.9,
        )
        assertEquals(listOf("x", "f", "b"), tie.order.map { it.id })
    }

    @DisplayName("F24: optimizeQueueByVibe pins keep exact slots and pinnedKept counts")
    @Test
    fun f24_optimizeQueue_pinned() {
        val input = listOf(track("b"), track("a"), track("c"), track("d"), track("e"))
        val res = optimizeQueueByVibe(input, features, listOf("a"), 0.9)
        assertEquals(listOf("e", "a", "b", "d", "c"), res.order.map { it.id })
        assertEquals(1, res.pinnedKept)
        assertEquals(input.map { it.id }.sorted(), res.order.map { it.id }.sorted())
        // the largest step includes transitions into/out of the pinned slot
        assertEquals(0.4, res.largestStep, 0.0)
        assertFalse(stepWithinBound(res.largestStep))
    }

    @DisplayName("F24: energyOf clamps/fallback, mean seed and seed step math")
    @Test
    fun f24_queue_energyAndStep() {
        assertEquals(0.5, energyOf("missing", features))
        assertEquals(0.5, energyOf("nan", mapOf("nan" to Double.NaN)))
        assertEquals(0.5, energyOf("inf", mapOf("inf" to Double.POSITIVE_INFINITY)))
        assertEquals(1.0, energyOf("high", mapOf("high" to 9.0)))
        assertEquals(0.0, energyOf("low", mapOf("low" to -3.0)))
        assertEquals(0.7, energyOf("e", features))

        // no seed: mean of free energies = (0.9+0.5+0.1)/3 = 0.5
        val meanSeed = optimizeQueueByVibe(
            listOf(track("a"), track("b"), track("c")),
            mapOf("a" to 0.9, "b" to 0.5, "c" to 0.1),
            emptyList(),
        )
        assertEquals(listOf("b", "a", "c"), meanSeed.order.map { it.id })
        assertEquals(0.8, meanSeed.largestStep, 0.0)

        assertEquals(0.2, largestEnergyStep(listOf(track("a"), track("e"), track("b"), track("d"), track("c")), features), 0.0)
        assertTrue(stepWithinBound(0.25))
        assertFalse(stepWithinBound(0.26))

        val seedStep = optimizeQueueByVibe(listOf(track("a")), mapOf("a" to 0.9), emptyList(), 0.0)
        assertEquals(listOf("a"), seedStep.order.map { it.id })
        assertEquals(0.9, seedStep.largestStep, 0.0)
        val clampedSeed = optimizeQueueByVibe(listOf(track("a")), mapOf("a" to 0.9), emptyList(), 5.0)
        assertEquals(0.1, clampedSeed.largestStep, 0.0)
    }

    @DisplayName("F24: ConcertSpec.encode deterministic base64url v1, max 50, empty -> null")
    @Test
    fun f24_concertEncode() {
        assertEquals(50, ConcertSpec.MAX_TRACKS)
        assertEquals(500, ConcertSpec.CLOCK_DRIFT_MS)
        assertEquals(30_000, ConcertSpec.SHARE_LEAD_IN_MS)

        val code = ConcertSpec.encode(listOf(track("a1"), track("b2")), 1_756_400_030_000L)!!
        assertEquals(code, ConcertSpec.encode(listOf(track("a1"), track("b2")), 1_756_400_030_000L))
        assertFalse(code.contains("="))
        val raw = String(Base64.getUrlDecoder().decode(code), Charsets.UTF_8)
        assertEquals("v1|1756400030000|a1,b2", raw)

        assertNull(ConcertSpec.encode(emptyList(), 1L))
        val fifty = (0 until 50).map { track("t$it") }
        assertNotNull(ConcertSpec.encode(fifty, 1L))
        assertNull(ConcertSpec.encode((0 until 51).map { track("t$it") }, 1L))
    }

    @DisplayName("F24: sleep timer fade literals and arm/cancel/tick fire")
    @Test
    fun f24_sleepTimer() {
        assertEquals(8000.0, SleepTimerSpec.FADE_MS)
        assertEquals(listOf(15, 30, 45, 60), SleepTimerSpec.CHOICES_MINUTES)
        assertEquals(1.0, sleepFadeFactor(9000.0))
        assertEquals(1.0, sleepFadeFactor(8000.0))
        assertEquals(0.5, sleepFadeFactor(4000.0))
        assertEquals(0.0, sleepFadeFactor(0.0))
        assertEquals(0.0, sleepFadeFactor(-1.0))

        var clock = 1000L
        var fired = 0
        val engine = SleepTimerEngine(now = { clock }, onFire = { fired += 1 })
        assertEquals(SleepTimerState(), engine.state)
        engine.arm(15)
        assertEquals(1000L + 15 * 60_000L, engine.state.endAt)
        assertEquals(15, engine.state.minutes)
        assertEquals(1.0, engine.fadeFactor())
        clock = engine.state.endAt!! - 4000L
        assertEquals(0.5, engine.fadeFactor(), 1e-12)
        assertFalse(runBlocking { engine.tick() })
        clock = engine.state.endAt!!
        assertTrue(runBlocking { engine.tick() })
        assertEquals(1, fired)
        assertEquals(SleepTimerState(), engine.state)
        assertFalse(runBlocking { engine.tick() })
        engine.arm(30)
        engine.cancel()
        assertEquals(SleepTimerState(), engine.state)
        assertEquals(1.0, engine.fadeFactor())
    }

    @DisplayName("F24: focus constants, end/fade math and engine fade→break→done→cancel")
    @Test
    fun f24_focusTimer() {
        assertEquals(listOf(15, 25, 45), FocusModeSpec.CHOICES_MINUTES)
        assertEquals(25, FocusModeSpec.DEFAULT_MINUTES)
        assertEquals(8000.0, FocusModeSpec.FADE_MS)
        assertEquals(5, FocusModeSpec.BREAK_MINUTES)
        assertEquals(0.45, FocusModeSpec.MAX_ENERGY)
        assertEquals(12, FocusModeSpec.PICKS_COUNT)
        assertEquals(1_000_000L + 25 * 60_000L, focusEndAt(25, 1_000_000L))
        assertEquals(15 * 60_000L, focusEndAt(15, 0L))
        assertEquals(60_005L, focusEndAt(0, 5L))
        assertEquals(1.0, focusFadeFactor(9_999.0))
        assertEquals(1.0, focusFadeFactor(8_000.0))
        assertEquals(0.5, focusFadeFactor(4_000.0))
        assertEquals(0.0, focusFadeFactor(0.0))
        assertEquals(0.0, focusFadeFactor(-1.0))

        var clock = 100_000L
        val fades = ArrayList<Double>()
        var pauses = 0
        var clears = 0
        val engine = FocusEngine(
            now = { clock },
            onPause = { pauses += 1 },
            onFade = { fades += it },
            onFadeCleared = { clears += 1 },
        )
        engine.arm(25)
        assertEquals(FocusPhase.FOCUS, engine.state.phase)
        assertEquals(100_000L + 25 * 60_000L, engine.state.endAt)
        assertEquals(25, engine.state.minutes)
        assertFalse(engine.state.fading)
        assertEquals(1, clears)

        clock = engine.state.endAt!! - 4000L
        runBlocking { engine.tick() }
        assertTrue(engine.state.fading)
        assertEquals(listOf(0.5), fades)
        assertEquals(0.5, engine.fadeFactor(), 1e-12)
        assertEquals(0, pauses)

        clock = engine.state.endAt!!
        runBlocking { engine.tick() }
        assertEquals(1, pauses)
        assertEquals(FocusPhase.BREAK, engine.state.phase)
        assertEquals(FocusModeSpec.BREAK_MINUTES, engine.state.minutes)
        assertEquals(clock + 5 * 60_000L, engine.state.endAt)
        assertFalse(engine.state.fading)
        assertEquals(1.0, engine.fadeFactor())
        assertEquals(2, clears)

        runBlocking { engine.skipPhase() }
        assertNull(engine.state.phase)
        assertNull(engine.state.endAt)
        assertEquals(3, clears)

        engine.arm(15)
        engine.cancel()
        assertNull(engine.state.phase)
        assertEquals(5, clears)
    }

    @DisplayName("F24: a tick racing skipPhase must fire the focus phase end only once")
    @Test
    fun f24_focusFinishIsSingleFireUnderRace() = runBlocking {
        var clock = 100_000L
        val enteredPause = CompletableDeferred<Unit>()
        val releasePause = CompletableDeferred<Unit>()
        var pauses = 0
        val engine = FocusEngine(
            now = { clock },
            onPause = {
                pauses += 1
                enteredPause.complete(Unit)
                releasePause.await()
            },
        )
        engine.arm(25)
        clock = engine.state.endAt!! // expired: tick will enter finishPhase

        val tickJob = async { engine.tick() }
        enteredPause.await() // first finishPhase is suspended inside onPause
        val skipJob = async { engine.skipPhase() } // must be rejected by the guard
        releasePause.complete(Unit)
        tickJob.await()
        skipJob.await()

        assertEquals(1, pauses)
        assertEquals(FocusPhase.BREAK, engine.state.phase)
    }

    @DisplayName("F24: playback rate nearest allowed (ties earlier, invalid -> 1.0)")
    @Test
    fun f24_nearestAllowedRate() {
        assertEquals(listOf(0.75, 1.0, 1.25, 1.5, 2.0), PlaybackRateSpec.ALLOWED)
        assertEquals(1.0, PlaybackRateSpec.DEFAULT_RATE)
        assertEquals(1.0, nearestAllowedRate(null))
        assertEquals(1.0, nearestAllowedRate(Double.NaN))
        assertEquals(1.0, nearestAllowedRate(Double.POSITIVE_INFINITY))
        assertEquals(0.75, nearestAllowedRate(0.1))
        assertEquals(0.75, nearestAllowedRate(0.87))
        assertEquals(0.75, nearestAllowedRate(0.875)) // exact tie -> earlier allowed
        assertEquals(1.0, nearestAllowedRate(1.12))
        assertEquals(1.25, nearestAllowedRate(1.13))
        assertEquals(1.5, nearestAllowedRate(1.6))
        assertEquals(2.0, nearestAllowedRate(5.0))
        assertEquals(0.75, nearestAllowedRate(-5.0))
    }

    @DisplayName("F24: crossfade choices/clamp and fade curve + factor literals")
    @Test
    fun f24_crossfade() {
        assertEquals(12, CrossfadeSpec.MAX_SECONDS)
        assertEquals(listOf(0, 2, 4, 6, 8, 12), CrossfadeSpec.CHOICES_SECONDS)
        assertEquals(0, CrossfadeSpec.DEFAULT_SECONDS)
        assertEquals(0.25, CrossfadeSpec.BACK_JUMP_TOLERANCE_SEC)
        assertEquals("cosine", CrossfadeSpec.CURVE)

        assertEquals(0, clampCrossfadeSeconds(null))
        assertEquals(0, clampCrossfadeSeconds("nope"))
        assertEquals(4, clampCrossfadeSeconds("4"))
        assertEquals(4, clampCrossfadeSeconds(3.6))
        assertEquals(3, clampCrossfadeSeconds(3.4))
        assertEquals(0, clampCrossfadeSeconds(-1))
        assertEquals(12, clampCrossfadeSeconds(20))
        assertEquals(12, clampCrossfadeSeconds(12.0))
        assertEquals(0, clampCrossfadeSeconds(Double.NaN))

        assertEquals(1.0, fadeCurveFactor(0.0), 1e-12)
        assertEquals(0.7071067811865476, fadeCurveFactor(0.5), 1e-12)
        assertEquals(0.0, fadeCurveFactor(1.0), 1e-12)
        assertEquals(0.0, fadeCurveFactor(1.5), 1e-12)
        assertEquals(1.0, fadeCurveFactor(-1.0), 1e-12)
        assertEquals(0.5, fadeCurveFactor(0.5, "linear"), 1e-12)
        assertEquals(0.75, fadeCurveFactor(0.25, "linear"), 1e-12)

        assertEquals(1.0, fadeFactorFor(0.0, 10.0, 0.0), 1e-12)
        assertEquals(1.0, fadeFactorFor(0.0, 0.0, 4.0), 1e-12)
        assertEquals(1.0, fadeFactorFor(0.0, 10.0, 4.0), 1e-12)
        assertEquals(1.0, fadeFactorFor(6.0, 10.0, 4.0), 1e-12)
        assertEquals(0.7071067811865476, fadeFactorFor(8.0, 10.0, 4.0), 1e-12)
        assertEquals(0.0, fadeFactorFor(10.0, 10.0, 4.0), 1e-12)
        assertEquals(0.0, fadeFactorFor(12.0, 10.0, 4.0), 1e-12)
    }
}
