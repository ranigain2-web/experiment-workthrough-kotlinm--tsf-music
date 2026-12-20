package com.tsf.music.core.audio

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.sin

/** D27/D28 — visualizer rendering contract + real 2048-point FFT tap. */
class AudioVisualizerFftTest {
    private val noFeatures = VisualizerSettings(reducedMotion = false, hasBakedFeatures = false)

    @Test
    fun D27_rendering_anchors_and_honest_wash() {
        val wash = VisualizerCore.visualizerState(null, 0.0, noFeatures)
        assertEquals(6.0, wash.amplitude, 1e-12)
        assertEquals(0.6, wash.speed, 1e-12)
        assertEquals(false, wash.frozen)
        assertEquals(0.5, wash.valenceBias, 1e-12)
        assertEquals(VisualizerConfig.BAR_COUNT, wash.phases.size)
        assertEquals(0.0, wash.phases[0], 1e-12)
        assertEquals(23.0 / 24.0, wash.phases[23], 1e-12)

        val frozen = VisualizerCore.visualizerState(
            VisualizerFeatures(0.9, 0.7, AudioTempoClass.FAST),
            0.0,
            VisualizerSettings(reducedMotion = true, hasBakedFeatures = true),
        )
        assertEquals(true, frozen.frozen)
        assertEquals(0.0, frozen.amplitude, 1e-12)
        assertEquals(0.0, frozen.speed, 1e-12)

        // energy 0.9, wave=0.5 (elapsed 0), FAST ⇒ amplitude 43.12 & speed 1.67
        val live = VisualizerCore.visualizerState(
            VisualizerFeatures(0.9, 0.7, AudioTempoClass.FAST),
            0.0,
            VisualizerSettings(reducedMotion = false, hasBakedFeatures = true),
        )
        assertEquals(43.12, live.amplitude, 1e-9)
        assertEquals(1.67, live.speed, 1e-12)
        assertEquals(0.7, live.valenceBias, 1e-12)
        val clamped = VisualizerCore.visualizerState(
            VisualizerFeatures(0.5, 3.0, AudioTempoClass.MID),
            0.0,
            VisualizerSettings(false, true),
        )
        assertEquals(1.0, clamped.valenceBias, 1e-12)

        val t = VisualizerCore.barTransform(0.5, 46.0)
        assertEquals(0.5, t.scaleY, 1e-12)
        assertEquals(11.5, t.translateY, 1e-12)
        val floor = VisualizerCore.barTransform(0.1, 46.0)
        assertEquals(0.35, floor.scaleY, 1e-12)
        assertEquals(14.95, floor.translateY, 1e-12)
        val durations = VisualizerCore.barDurations(live.copy(speed = 1.0))
        assertEquals(462L, durations.upMs)
        assertEquals(638L, durations.downMs)
    }

    @Test
    fun D28_real_fft_finds_tone_and_honest_silence() {
        val sampleRate = 48_000
        val samples = DoubleArray(PcmFft.FFT_SIZE) { i ->
            sin(2.0 * PI * 440.0 * i / sampleRate)
        }
        val bands = PcmFft.analyze(samples, sampleRate)
        assertEquals(VisualizerConfig.BAR_COUNT, bands.size)
        assertTrue(bands.all { it >= 0.0 && it <= 1.0 })
        val peak = bands.withIndex().maxByOrNull { it.value }!!
        // 440 Hz lands in the log-spaced band near index ~11–12 at 48 kHz.
        assertTrue(peak.index in 9..14, "440 Hz peak band was ${peak.index}")
        assertTrue(peak.value > 0.1, "tone must produce a real bin, got ${peak.value}")

        val silence = PcmFft.analyze(DoubleArray(PcmFft.FFT_SIZE), sampleRate)
        assertTrue(silence.all { it == 0.0 })

        val edges = PcmFft.bandEdges(VisualizerConfig.BAR_COUNT, PcmFft.MIN_HZ, PcmFft.MAX_HZ, sampleRate)
        assertEquals(VisualizerConfig.BAR_COUNT + 1, edges.size)
        for (i in 1 until edges.size) assertTrue(edges[i] >= edges[i - 1])
        assertTrue(edges.last() <= PcmFft.FFT_SIZE / 2)
    }

    @Test
    fun D28_fft_processor_slides_window_and_defers_sub_interval_frames() {
        val inputFormat = androidx.media3.common.audio.AudioProcessor.AudioFormat(
            48_000,
            1,
            androidx.media3.common.C.ENCODING_PCM_16BIT,
        )
        var now = 1_000L
        val proc = FftVisualizerAudioProcessor(nowMs = { now }, frameIntervalMs = 33L)
        assertEquals(inputFormat, proc.configure(inputFormat))

        fun pcm(freq: Double, count: Int = PcmFft.FFT_SIZE): java.nio.ByteBuffer {
            val bytes = java.nio.ByteBuffer.allocate(count * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) {
                val sample = (sin(2.0 * PI * freq * i / 48_000.0) * 12_000.0).toInt().toShort()
                bytes.putShort(sample)
            }
            bytes.flip()
            return bytes
        }

        val firstRaw = pcm(440.0)
        val firstBytes = ByteArray(firstRaw.remaining())
        firstRaw.duplicate().get(firstBytes)
        proc.queueInput(firstRaw)
        // Bit-exact PCM passthrough.
        val out = proc.output
        val outBytes = ByteArray(out.remaining())
        out.get(outBytes)
        assertTrue(firstBytes.contentEquals(outBytes))
        val first = proc.spectrum.value
        assertEquals(1_000L, first.frameAtMs)
        assertEquals(48_000, first.sampleRate)
        assertTrue(first.bands.any { it > 0.0 })

        // A frame arriving inside the publish interval must not be dropped.
        now = 1_010L
        proc.queueInput(pcm(1_000.0))
        proc.output
        assertEquals(1_000L, proc.spectrum.value.frameAtMs)

        // After the interval, even a partial chunk publishes the retained window.
        now = 1_050L
        proc.queueInput(pcm(1_000.0, 1024))
        proc.output
        assertEquals(1_050L, proc.spectrum.value.frameAtMs)
        assertTrue(proc.spectrum.value.bands.any { it > 0.0 })
    }

    @Test
    fun D28_fft_is_power_of_two_only_and_fallback_is_honest() {
        var threw = false
        try {
            PcmFft.fftInPlace(DoubleArray(100), DoubleArray(100))
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)

        val features = VisualizerFeatures(0.8, 0.4, AudioTempoClass.FAST)
        val settings = VisualizerSettings(false, true)
        val base = VisualizerFallback.state(null, features, 0.0, settings, hasTap = false)
        assertEquals(
            VisualizerCore.visualizerState(features, 0.0, settings).amplitude,
            base.amplitude,
            1e-12,
        )
        val spectrum = VisualizerSpectrum(
            bands = List(VisualizerConfig.BAR_COUNT) { 0.75 },
            sampleRate = 48_000,
            frameAtMs = 1L,
        )
        val measured = VisualizerFallback.state(spectrum, features, 0.0, settings, hasTap = true)
        assertNotEquals(base.amplitude, measured.amplitude)
        // energy 0.75 with wave=0.5 ⇒ lerp(17.2, 46, 0.75) = 38.8
        assertEquals(38.8, measured.amplitude, 1e-9)
    }
}
