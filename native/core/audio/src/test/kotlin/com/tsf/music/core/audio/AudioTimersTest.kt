package com.tsf.music.core.audio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** D35/D36/D37 — sleep timer, focus phases, playback rate snapping/persistence. */
class AudioTimersTest {
    private class ManualScheduler : IntervalScheduler {
        var scheduled: Long = 0L
        var cancels: Int = 0
        var fire: (() -> Unit)? = null
        override fun schedule(intervalMs: Long, fn: () -> Unit): Any {
            scheduled = intervalMs
            fire = fn
            return 1
        }
        override fun cancel(handle: Any) {
            cancels += 1
            fire = null
        }
    }

    @BeforeEach
    fun reset() {
        VolumeBus.resetForTests()
    }

    @Test
    fun D35_sleep_timer_session_scoped_fade_fire_and_cancel() {
        val scheduler = ManualScheduler()
        var now = 1_000L
        var pauses = 0
        val timer = SleepTimerCore({ now }, { pauses += 1 }, scheduler)

        timer.arm(15)
        assertEquals(15, timer.state().minutes)
        assertEquals(1_000L + 15 * 60_000L, timer.state().endAt)
        assertEquals(500L, scheduler.scheduled) // 500ms ticks

        now += 15 * 60_000L - 8_000L
        timer.tick()
        assertEquals("sleep", VolumeBus.activeFadeOwner())
        assertEquals(1.0, VolumeBus.activeFadeFactor(), 1e-12)
        now += 5_000L
        timer.tick()
        assertEquals(0.375, VolumeBus.activeFadeFactor(), 1e-12)

        now += 3_000L
        timer.tick()
        assertEquals(1, pauses)
        assertNull(VolumeBus.activeFadeOwner())
        assertNull(timer.state().endAt)

        // re-arm resets any mid-fade ramp; cancel keeps playback
        timer.arm(5)
        now += 5 * 60_000L - 4_000L
        timer.tick()
        assertEquals(0.5, VolumeBus.activeFadeFactor(), 1e-12)
        timer.arm(5)
        assertNull(VolumeBus.activeFadeOwner())
        val beforePauses = pauses
        timer.cancel()
        assertEquals(beforePauses, pauses)
        assertNull(timer.state().minutes)
    }

    @Test
    fun D36_focus_choices_fade_break_and_guarded_skip() = runBlocking {
        assertEquals(listOf(15, 25, 45), FocusConfig.CHOICES_MINUTES)
        assertEquals(25, FocusConfig.DEFAULT_MINUTES)
        assertEquals(1_000L + 25 * 60_000L, FocusCore.focusEndAt(25, 1_000L))
        assertEquals(1.0, FocusCore.focusFadeFactor(8_000L), 1e-12)
        assertEquals(0.5, FocusCore.focusFadeFactor(4_000L), 1e-12)
        assertEquals(0.0, FocusCore.focusFadeFactor(0L), 1e-12)
        assertEquals(1.0, FocusCore.focusFadeFactor(9_000L), 1e-12)

        val scheduler = ManualScheduler()
        var now = 1_000L
        var pauses = 0
        var plays = 0
        var haptics = 0
        val focus = FocusCore(
            now = { now },
            onPause = { pauses += 1 },
            onPlay = { plays += 1 },
            onHapticSuccess = { haptics += 1 },
            scheduler = scheduler,
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        focus.arm(25, wasPlaying = true)
        assertEquals(FocusPhase.FOCUS, focus.state().phase)
        assertEquals(25, focus.state().minutes)

        now += 25 * 60_000L - 4_000L
        focus.focusTick(now)
        assertTrue(focus.state().fading)
        assertEquals(0.5, VolumeBus.activeFadeFactor(), 1e-12)
        assertTrue(focus.ownsFade())

        now += 4_000L
        focus.focusTick(now)
        assertEquals(1, haptics)
        assertEquals(1, pauses)
        assertEquals(FocusPhase.BREAK, focus.state().phase)
        assertEquals(FocusConfig.BREAK_MINUTES, focus.state().minutes)
        assertNull(VolumeBus.activeFadeOwner())

        focus.skipPhase() // guarded: ends the break
        assertNull(focus.state().phase)
        val beforePlays = plays
        focus.cancel(resumePlayback = false)
        assertEquals(beforePlays, plays)
        focus.cancel(resumePlayback = true)
        assertEquals(beforePlays + 1, plays)
    }

    @Test
    fun D37_playback_rate_snap_persist_boot_and_reapply() {
        assertEquals(PlaybackRateCore.KEY, "tsf.playbackRate.v1")
        for ((input, expected) in listOf(
            0.75 to 0.75, 1.0 to 1.0, 1.25 to 1.25, 1.5 to 1.5, 2.0 to 2.0,
            1.3 to 1.25, 1.4 to 1.5, 0.1 to 0.75, 3.0 to 2.0,
        )) assertEquals(expected, PlaybackRateCore.nearestAllowedRate(input), 1e-12)
        assertEquals(1.0, PlaybackRateCore.nearestAllowedRate(Double.NaN), 1e-12)
        assertEquals(1.0, PlaybackRateCore.nearestAllowedRate("junk"), 1e-12)

        var saved: Any? = null
        val applied = ArrayList<Double>()
        val core = PlaybackRateCore(
            readSetting = { saved as? Double },
            writeSetting = { saved = it },
            applyToPlayer = { applied.add(it) },
        )
        core.setPlaybackRate(1.5)
        assertEquals(1.5, core.currentRate(), 1e-12)
        assertEquals(1.5, saved)
        assertEquals(listOf(1.5), applied)
        core.setPlaybackRate(1.33)
        assertEquals(1.25, core.currentRate(), 1e-12)

        saved = 2.0
        val booted = PlaybackRateCore(
            readSetting = { saved as? Double },
            writeSetting = {},
            applyToPlayer = { applied.add(it) },
        )
        booted.initPlaybackRate()
        booted.initPlaybackRate() // idempotent boot
        assertEquals(2.0, booted.currentRate(), 1e-12)
        assertEquals(1, applied.count { it == 2.0 }) // idempotent boot applies once
        booted.reapplyPlaybackRate()
        assertEquals(2, applied.count { it == 2.0 })

        val corrupt = PlaybackRateCore({ null }, {}, {})
        corrupt.initPlaybackRate()
        assertEquals(1.0, corrupt.currentRate(), 1e-12)
        assertFalse(corrupt.currentRate() != 1.0)
    }
}
