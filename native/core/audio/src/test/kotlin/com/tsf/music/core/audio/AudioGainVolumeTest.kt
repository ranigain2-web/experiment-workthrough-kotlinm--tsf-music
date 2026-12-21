package com.tsf.music.core.audio

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.cos
import kotlin.math.sin

/** D20–D26 — crossfade, ReplayGain, Smart Volume, single-writer bus, DSP gain. */
class AudioGainVolumeTest {
    @BeforeEach
    fun reset() {
        VolumeBus.resetForTests()
    }

    @Test
    fun D20_crossfade_clamp_and_equal_power_curve() {
        assertEquals(12, CrossfadeCore.clampCrossfadeSeconds(13))
        assertEquals(0, CrossfadeCore.clampCrossfadeSeconds(-3))
        assertEquals(5, CrossfadeCore.clampCrossfadeSeconds(5.4))
        assertEquals(7, CrossfadeCore.clampCrossfadeSeconds("7"))
        assertEquals(0, CrossfadeCore.clampCrossfadeSeconds(Double.NaN))
        assertEquals(0, CrossfadeCore.clampCrossfadeSeconds(null))
        assertEquals(0, CrossfadeCore.clampCrossfadeSeconds(mapOf< String, String >()))

        assertEquals(1.0, CrossfadeCore.fadeCurveFactor(0.0), 1e-12)
        assertEquals(0.7071067811865476, CrossfadeCore.fadeCurveFactor(0.5), 1e-12)
        assertEquals(0.0, CrossfadeCore.fadeCurveFactor(1.0), 1e-12)
        assertEquals(0.75, CrossfadeCore.fadeCurveFactor(0.25, "linear"), 1e-12)

        assertEquals(1.0, CrossfadeCore.fadeFactorFor(0.0, 200.0, 10.0), 1e-12)
        assertEquals(1.0, CrossfadeCore.fadeFactorFor(90.0, 100.0, 10.0), 1e-12)
        assertEquals(0.7071067811865476, CrossfadeCore.fadeFactorFor(95.0, 100.0, 10.0), 1e-12)
        assertEquals(0.0, CrossfadeCore.fadeFactorFor(100.0, 100.0, 10.0), 1e-12)
        assertEquals(1.0, CrossfadeCore.fadeFactorFor(100.0, 100.0, 0.0), 1e-12)
        assertEquals(1.0, CrossfadeCore.fadeFactorFor(95.0, 0.0, 5.0), 1e-12)

        val (a, b) = CrossfadeCore.dualPlayerGains(0.5)
        assertEquals(0.7071067811865476, a, 1e-12)
        assertEquals(0.7071067811865476, b, 1e-12)
        for (p in listOf(0.0, 0.25, 0.5, 0.75, 1.0)) {
            val pair = CrossfadeCore.dualPlayerGains(p)
            assertEquals(1.0, pair.first * pair.first + pair.second * pair.second, 1e-9)
        }
    }

    @Test
    fun D20_crossfade_engine_ramp_and_backjump_reset() {
        val writes = ArrayList<Double>()
        VolumeBus.writer = { writes.add(it) }
        val engine = CrossfadeCore.Engine(storeValue = { 10 })
        engine.init()
        assertEquals(10, engine.currentSeconds())
        engine.tick(95.0, 100.0)
        assertEquals("crossfade", VolumeBus.activeFadeOwner())
        assertEquals(0.7071067811865476, VolumeBus.activeFadeFactor(), 1e-12)
        // a back-jump past the 0.25s tolerance releases the ramp before re-deriving
        engine.tick(1.0, 5.0)
        assertEquals(1.0, writes[writes.size - 2], 1e-12)
        engine.resetRamp()
        assertEquals(null, VolumeBus.activeFadeOwner())
        engine.setSeconds(0)
        assertEquals(0, engine.currentSeconds())
    }

    @Test
    fun D21_dual_player_equal_power_handoff() {
        val a = FakePlayerPort()
        val b = FakePlayerPort()
        val dp = DualPlayerCrossfade(a, b)
        dp.applyRamp(0.5)
        assertEquals(0.7071067811865476f, a.volume, 1e-6f)
        assertEquals(0.7071067811865476f, b.volume, 1e-6f)
        dp.applyRamp(1.0)
        assertEquals(0f, a.volume)
        assertEquals(1f, b.volume)
        dp.handoff()
        assertEquals("B", dp.activeSlot())
        dp.reset()
        assertEquals("A", dp.activeSlot())
        assertEquals(1f, a.currentStreamVolume())
        assertEquals(0f, b.currentStreamVolume())
        assertEquals(cos(Math.PI / 4.0), sin(Math.PI / 4.0), 1e-12)
    }

    @Test
    fun D22_replaygain_literals_and_honest_noop() {
        assertEquals(-4.0, ReplayGainCore.computeGain(-10.0), 1e-12)
        assertEquals(4.0, ReplayGainCore.computeGain(-18.0), 1e-12)
        assertEquals(0.0, ReplayGainCore.computeGain(null), 1e-12)
        assertEquals(0.0, ReplayGainCore.computeGain(Double.NaN), 1e-12)
        assertEquals(0.0, ReplayGainCore.computeGain(Double.POSITIVE_INFINITY), 1e-12)
        assertEquals(-6.0, ReplayGainCore.computeGain(-5.0), 1e-12)
        assertEquals(6.0, ReplayGainCore.computeGain(-40.0), 1e-12)
        assertEquals(0.0, ReplayGainCore.computeGain(-14.0), 1e-12)
        assertEquals(1.0, ReplayGainCore.gainToLinear(0.0), 1e-12)
        assertEquals(0.6309573444801932, ReplayGainCore.gainToLinear(-4.0), 1e-12)
        assertEquals(1.5848931924611136, ReplayGainCore.gainToLinear(4.0), 1e-12)
        assertEquals(1.0, ReplayGainCore.replayGainFactor(null), 1e-12)
    }

    @Test
    fun D23_album_mode_gain_preserves_intra_dynamics() {
        val a = audioTrack("a", album = "Album X")
        val b = audioTrack("b", album = "  Album X  ") // trim + case-insensitive
        val other = audioTrack("c", album = "Album Y")
        assertTrue(ReplayGainCore.isSingleAlbumQueue(a, listOf(a, b)))
        assertTrue(!ReplayGainCore.isSingleAlbumQueue(a, listOf(a, other)))
        assertTrue(!ReplayGainCore.isSingleAlbumQueue(a, listOf(a)))
        assertEquals(0.0, ReplayGainCore.computeAlbumGain(emptyList()), 1e-12)
        assertEquals(4.0, ReplayGainCore.computeAlbumGain(listOf(-18.0, -18.0)), 1e-12)
        // no evidence contributes nothing; the mean is taken over present rows
        assertEquals(4.0, ReplayGainCore.computeAlbumGain(listOf(-18.0, null, Double.NaN)), 1e-12)
        // single-row album == per-track gain
        assertEquals(ReplayGainCore.computeGain(-18.0), ReplayGainCore.computeAlbumGain(listOf(-18.0)), 1e-12)
    }

    @Test
    fun D24_smart_volume_curve_and_instant_toggle_off() {
        assertEquals(1.0, SmartVolumeCore.smartVolumeMultiplier(null), 1e-12)
        assertEquals(0.82, SmartVolumeCore.smartVolumeMultiplier(1.0), 1e-12)
        assertEquals(1.05, SmartVolumeCore.smartVolumeMultiplier(0.0), 1e-12)
        assertEquals(1.0, SmartVolumeCore.smartVolumeMultiplier(0.5), 1e-12)
        assertEquals(1.0, SmartVolumeCore.smartVolumeMultiplier(0.85), 1e-12)
        assertEquals(1.0, SmartVolumeCore.smartVolumeMultiplier(0.3), 1e-12)
        assertEquals(0.91, SmartVolumeCore.smartVolumeMultiplier(0.925), 1e-12)
        assertEquals(1.025, SmartVolumeCore.smartVolumeMultiplier(0.15), 1e-12)
        assertEquals(0.8, SmartVolumeCore.smartVolumeMultiplier(5.0), 1e-12)
        assertEquals(1.05, SmartVolumeCore.smartVolumeMultiplier(-5.0), 1e-12)
        assertEquals(1.0, SmartVolumeCore.effectiveSmartMultiplier(1.0, false), 1e-12)

        val engine = SmartVolumeCore.Engine()
        engine.applyForTrack(1.0)
        assertEquals(0.82, VolumeBus.currentWrittenVolume(), 1e-12)
        engine.setActive(false)
        assertEquals(1.0, VolumeBus.currentWrittenVolume(), 1e-12)
        engine.setActive(true)
        assertEquals(0.82, VolumeBus.currentWrittenVolume(), 1e-12)
    }

    @Test
    fun D25_single_writer_bus_precedence_dedup_and_ceiling() {
        val writes = ArrayList<Double>()
        VolumeBus.writer = { writes.add(it) }
        assertEquals(0.425, VolumeBus.composeVolume(0.85, 0.5), 1e-12)
        assertEquals(1.05, VolumeBus.composeVolume(9.0, 1.0), 1e-12)
        assertEquals(0.0, VolumeBus.composeVolume(-3.0, 1.0), 1e-12)
        assertEquals(1.05 * ReplayGain.MAX_FACTOR, VolumeBus.composeVolume(9.0, 1.0, 9.0), 1e-9)

        VolumeBus.setFadeFactor("crossfade", 0.3)
        VolumeBus.setFadeFactor("focus", 0.2)
        VolumeBus.setFadeFactor("sleep", 0.5)
        assertEquals("sleep", VolumeBus.activeFadeOwner())
        assertEquals(0.5, VolumeBus.currentWrittenVolume(), 1e-12)
        VolumeBus.clearFadeFactor("sleep")
        assertEquals("focus", VolumeBus.activeFadeOwner())
        assertEquals(0.2, VolumeBus.currentWrittenVolume(), 1e-12)
        VolumeBus.clearFadeFactor("focus")
        assertEquals("crossfade", VolumeBus.activeFadeOwner())
        VolumeBus.clearFadeFactor("crossfade")

        val before = VolumeBus.writeCount
        VolumeBus.setSmartVolumeMultiplier(1.0)
        assertEquals(before, VolumeBus.writeCount) // dedup: unchanged product writes nothing
        VolumeBus.setReplayGainFactor(Double.NaN)
        assertEquals(1.0, VolumeBus.currentReplayGainFactor(), 1e-12)
        VolumeBus.setSmartVolumeMultiplier(0.5)
        assertEquals(0.5, writes[writes.size - 1], 1e-12) // next real write is not NaN-poisoned
    }

    @Test
    fun D25_bus_split_preserves_smart_lift_and_redistribution_writes() {
        val writes = ArrayList<Double>()
        VolumeBus.writer = { writes.add(it) }
        VolumeBus.setSmartVolumeMultiplier(1.05)
        assertEquals(1.05, VolumeBus.currentWrittenVolume(), 1e-12)
        // Stream volume cannot exceed 1.0, so the >1 Smart Volume lift lives in DSP.
        assertEquals(1.0, VolumeBus.currentStreamGainFactor(), 1e-12)
        assertEquals(1.05, VolumeBus.currentDspGainFactor(), 1e-12)

        VolumeBus.setReplayGainFactor(ReplayGain.MAX_FACTOR)
        val effective = VolumeBus.currentWrittenVolume()
        val stream = VolumeBus.currentStreamGainFactor()
        val dsp = VolumeBus.currentDspGainFactor()
        assertEquals(1.05 * ReplayGain.MAX_FACTOR, effective, 1e-9)
        assertEquals(effective, stream * dsp, 1e-12)
        assertTrue(stream <= 1.0 + 1e-12)
        assertEquals(1.05 * ReplayGain.MAX_FACTOR, dsp, 1e-9)
        assertEquals(effective, writes.last(), 1e-12)

        VolumeBus.setFadeFactor("sleep", 0.5)
        assertEquals(
            VolumeBus.currentWrittenVolume(),
            VolumeBus.currentStreamGainFactor() * VolumeBus.currentDspGainFactor(),
            1e-12,
        )
        assertEquals(0.5, VolumeBus.currentStreamGainFactor(), 1e-12)
        VolumeBus.clearFadeFactor("sleep")

        VolumeBus.setSmartVolumeMultiplier(0.82)
        VolumeBus.setFadeFactor("crossfade", 0.5)
        assertEquals(0.41, VolumeBus.currentStreamGainFactor(), 1e-12)
        assertEquals(0.82, VolumeBus.currentStreamGainExcludingCrossfade(), 1e-12)
        VolumeBus.setFadeFactor("sleep", 0.25)
        assertEquals(0.205, VolumeBus.currentStreamGainFactor(), 1e-12)
        // Higher-precedence fade remains part of the base stream factor.
        assertEquals(0.205, VolumeBus.currentStreamGainExcludingCrossfade(), 1e-12)
        VolumeBus.clearFadeFactor("sleep")
        VolumeBus.clearFadeFactor("crossfade")

        VolumeBus.setSmartVolumeMultiplier(0.82)
        VolumeBus.setReplayGainFactor(0.6309573444801932)
        assertEquals(0.82, VolumeBus.currentStreamGainFactor(), 1e-12)
        assertEquals(0.6309573444801932, VolumeBus.currentDspGainFactor(), 1e-12)
        assertEquals(
            VolumeBus.currentWrittenVolume(),
            VolumeBus.currentStreamGainFactor() * VolumeBus.currentDspGainFactor(),
            1e-12,
        )

        // A split-only change (product stays 0) must still reach the DSP stage.
        VolumeBus.setSmartVolumeMultiplier(0.0)
        val before = VolumeBus.writeCount
        VolumeBus.setReplayGainFactor(1.5)
        assertEquals(before + 1, VolumeBus.writeCount)
        assertEquals(1.5, VolumeBus.currentDspGainFactor(), 1e-12)
        assertEquals(0.0, VolumeBus.currentStreamGainFactor(), 1e-12)
    }

    @Test
    fun D25_crossfade_stream_ramp_keeps_lift_and_tail_from_base() {
        VolumeBus.setSmartVolumeMultiplier(1.05)
        VolumeBus.setReplayGainFactor(1.25)
        val base = VolumeBus.currentStreamGainExcludingCrossfade()
        assertEquals(1.0, base, 1e-12) // the 1.05 lift stays in DSP
        val mid = VolumeBus.crossfadeStreamGains(base, 0.5)
        assertEquals(0.7071067811865476, mid.first, 1e-12)
        assertEquals(0.7071067811865476, mid.second, 1e-12)
        val end = VolumeBus.crossfadeStreamGains(base, 1.0)
        assertEquals(0.0, end.first, 1e-12)
        assertEquals(1.0, end.second, 1e-12) // incoming never dropped at the tail
        assertEquals(
            1.05 * 1.25,
            VolumeBus.currentDspGainFactor() * end.second,
            1e-12,
        )

        // Smart cut applies to both players; a bus-owned crossfade fade is not doubled.
        VolumeBus.setSmartVolumeMultiplier(0.82)
        VolumeBus.setFadeFactor("crossfade", 0.25)
        assertEquals(0.82, VolumeBus.currentStreamGainExcludingCrossfade(), 1e-12)
        val p = VolumeBus.crossfadeStreamGains(
            VolumeBus.currentStreamGainExcludingCrossfade(),
            0.5,
        )
        assertEquals(0.82 * 0.7071067811865476, p.first, 1e-12)
        assertEquals(0.82 * 0.7071067811865476, p.second, 1e-12)

        // Sleep outranks crossfade and attenuates both sides of the ramp.
        VolumeBus.setFadeFactor("sleep", 0.5)
        val sleepBase = VolumeBus.currentStreamGainExcludingCrossfade()
        assertEquals(0.41, sleepBase, 1e-12)
        val s = VolumeBus.crossfadeStreamGains(sleepBase, 0.5)
        assertEquals(0.41 * 0.7071067811865476, s.first, 1e-12)
        assertEquals(0.41 * 0.7071067811865476, s.second, 1e-12)
    }

    @Test
    fun D25_dsp_processor_uses_split_dsp_gain_including_smart_lift() {
        VolumeBus.setSmartVolumeMultiplier(1.05)
        VolumeBus.setReplayGainFactor(1.25)
        val proc = GainLimiterAudioProcessor()
        proc.configure(
            androidx.media3.common.audio.AudioProcessor.AudioFormat(
                48_000,
                2,
                androidx.media3.common.C.ENCODING_PCM_16BIT,
            ),
        )
        val input = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putShort(16384).putShort(0)
        input.flip()
        proc.queueInput(input)
        assertEquals(1.05 * 1.25, proc.lastAppliedGain, 1e-12)
        val output = proc.output
        assertTrue(output.remaining() == 4)
        val out = output.order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(21504.toShort(), out.short) // 16384 × 1.05 × 1.25
    }

    @Test
    fun D25_volume_bus_serializes_concurrent_timer_engine_controller_writers() {
        val failure = AtomicReference<Throwable?>()
        val snapshots = java.util.Collections.synchronizedList(ArrayList<Triple<Double, Double, Double>>())
        VolumeBus.writer = { v ->
            snapshots.add(Triple(v, VolumeBus.currentStreamGainFactor(), VolumeBus.currentDspGainFactor()))
        }
        val threads = 6
        val iterations = 400
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(threads + 1)
        try {
            val futures = (0 until threads).map { t ->
                pool.submit {
                    try {
                        start.await()
                        for (i in 0 until iterations) {
                            when (t % 4) {
                                0 -> {
                                    VolumeBus.setFadeFactor("sleep", 1.0 - (i % 10) / 10.0)
                                    VolumeBus.clearFadeFactor("sleep")
                                }
                                1 -> {
                                    VolumeBus.setFadeFactor("crossfade", 0.5)
                                    VolumeBus.clearFadeFactor("crossfade")
                                }
                                2 -> VolumeBus.setSmartVolumeMultiplier(0.82 + (i % 5) * 0.05)
                                else -> VolumeBus.setReplayGainFactor(1.0 + (i % 4) * 0.25)
                            }
                        }
                    } catch (t: Throwable) {
                        failure.compareAndSet(null, t)
                    }
                }
            }
            pool.submit {
                try {
                    start.await()
                    repeat(iterations * 2) {
                        VolumeBus.activeFadeFactor()
                        VolumeBus.activeFadeOwner()
                        VolumeBus.currentStreamGainExcludingCrossfade()
                        VolumeBus.currentWrittenVolume()
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
            start.countDown()
            futures.forEach { it.get(15, TimeUnit.SECONDS) }
            pool.shutdown()
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertEquals(null, failure.get(), "concurrent VolumeBus access must not throw")

        // Final deterministic inputs: published pair and writer snapshot agree.
        VolumeBus.setFadeFactor("sleep", 0.5)
        VolumeBus.setFadeFactor("crossfade", 0.25)
        VolumeBus.setSmartVolumeMultiplier(1.05)
        VolumeBus.setReplayGainFactor(1.25)
        val expected = VolumeBus.composeVolume(1.05, 0.5, 1.25)
        assertEquals(expected, VolumeBus.currentWrittenVolume(), 1e-12)
        assertEquals(0.5, VolumeBus.currentStreamGainFactor(), 1e-12)
        assertEquals(1.05 * 1.25, VolumeBus.currentDspGainFactor(), 1e-12)
        assertEquals(
            expected,
            VolumeBus.currentStreamGainFactor() * VolumeBus.currentDspGainFactor(),
            1e-12,
        )
        assertEquals(expected, snapshots.last().first, 1e-12)
        for ((v, stream, dsp) in snapshots) {
            assertEquals(v, stream * dsp, 1e-9, "each writer call must see a coherent stream/dsp pair")
        }
    }

    @Test
    fun D26_dsp_gain_and_hard_limiter() {
        assertEquals(1.0, PcmGainCore.limit(2.0), 1e-12)
        assertEquals(-1.0, PcmGainCore.limit(-2.0), 1e-12)
        val boosted = PcmGainCore.apply16(shortArrayOf(16384, -16384), 2.0)
        assertEquals(32767.toShort(), boosted[0])
        assertEquals((-32768).toShort(), boosted[1])
        val floats = PcmGainCore.applyFloat(floatArrayOf(0.5f, -0.5f), 2.0)
        assertEquals(1.0f, floats[0], 1e-6f)
        assertEquals(-1.0f, floats[1], 1e-6f)
        val nan = PcmGainCore.applyFloat(floatArrayOf(0.5f), Double.NaN)
        assertEquals(0.5f, nan[0], 1e-6f) // rogue gain is an honest no-op
        val raw = byteArrayOf(0x00, 0x40)
        val unsupported = PcmGainCore.applyRaw(raw, -1, 2.0)
        assertTrue(raw.contentEquals(unsupported))
    }
}
