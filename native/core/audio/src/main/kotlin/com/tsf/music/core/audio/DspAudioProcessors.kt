package com.tsf.music.core.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * D26 — pure PCM gain + limiter math shared by the Media3 audio processor
 * and the lock tests. ReplayGain is applied HERE (DSP gain stage) instead
 * of through the player stream volume; the limiter keeps every sample
 * inside full-scale after the gain.
 */
object PcmGainCore {
    fun limit(sample: Double): Double = max(-1.0, min(1.0, sample))

    fun apply16(samples: ShortArray, gain: Double): ShortArray {
        val g = if (gain.isFinite()) gain else 1.0
        return ShortArray(samples.size) { i ->
            val v = limit(samples[i].toDouble() / 32768.0 * g) * 32768.0
            Math.round(v).coerceIn(-32768L, 32767L).toShort()
        }
    }

    fun applyFloat(samples: FloatArray, gain: Double): FloatArray {
        val g = if (gain.isFinite()) gain else 1.0
        return FloatArray(samples.size) { i ->
            limit(samples[i].toDouble() * g).toFloat()
        }
    }

    /** Apply gain to raw little-endian PCM; unsupported encodings pass through. */
    fun applyRaw(input: ByteArray, encoding: Int, gain: Double): ByteArray {
        val g = if (gain.isFinite()) gain else 1.0
        return when (encoding) {
            C.ENCODING_PCM_16BIT -> apply16Bytes(input, g)
            C.ENCODING_PCM_FLOAT -> applyFloatBytes(input, g)
            C.ENCODING_PCM_32BIT -> apply32Bytes(input, g)
            C.ENCODING_PCM_24BIT -> apply24Bytes(input, g)
            C.ENCODING_PCM_8BIT -> apply8Bytes(input, g)
            else -> input.copyOf()
        }
    }

    private fun apply16Bytes(input: ByteArray, gain: Double): ByteArray {
        val out = ByteArray(input.size)
        var i = 0
        while (i + 1 < input.size) {
            val lo = input[i].toInt() and 0xff
            val hi = input[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val scaled = limit(sample.toDouble() / 32768.0 * gain) * 32768.0
            val clamped = Math.round(scaled).coerceIn(-32768L, 32767L).toInt()
            out[i] = (clamped and 0xff).toByte()
            out[i + 1] = ((clamped shr 8) and 0xff).toByte()
            i += 2
        }
        while (i < input.size) {
            out[i] = input[i]
            i += 1
        }
        return out
    }

    private fun applyFloatBytes(input: ByteArray, gain: Double): ByteArray {
        val out = ByteArray(input.size)
        val src = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN)
        val dst = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        while (src.remaining() >= 4) {
            dst.putFloat(limit(src.float.toDouble() * gain).toFloat())
        }
        while (src.hasRemaining()) dst.put(src.get())
        return out
    }

    private fun apply32Bytes(input: ByteArray, gain: Double): ByteArray {
        val out = ByteArray(input.size)
        val src = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN)
        val dst = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        while (src.remaining() >= 4) {
            val sample = src.int.toDouble() / 2147483648.0
            val scaled = limit(sample * gain) * 2147483648.0
            dst.putInt(Math.round(scaled).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt())
        }
        while (src.hasRemaining()) dst.put(src.get())
        return out
    }

    private fun apply24Bytes(input: ByteArray, gain: Double): ByteArray {
        val out = ByteArray(input.size)
        var i = 0
        while (i + 2 < input.size) {
            var raw = (input[i].toInt() and 0xff) or
                ((input[i + 1].toInt() and 0xff) shl 8) or
                ((input[i + 2].toInt() and 0xff) shl 16)
            if ((raw and 0x800000) != 0) raw = raw or 0xff000000.toInt()
            val sample = raw.toDouble() / 8388608.0
            val scaled = limit(sample * gain) * 8388608.0
            val clamped = Math.round(scaled).coerceIn(-8388608L, 8388607L).toInt()
            out[i] = (clamped and 0xff).toByte()
            out[i + 1] = ((clamped shr 8) and 0xff).toByte()
            out[i + 2] = ((clamped shr 16) and 0xff).toByte()
            i += 3
        }
        while (i < input.size) {
            out[i] = input[i]
            i += 1
        }
        return out
    }

    private fun apply8Bytes(input: ByteArray, gain: Double): ByteArray {
        val out = ByteArray(input.size)
        for (i in input.indices) {
            val sample = ((input[i].toInt() and 0xff) - 128) / 128.0
            val scaled = limit(sample * gain) * 128.0 + 128.0
            out[i] = Math.round(scaled).coerceIn(0L, 255L).toByte()
        }
        return out
    }
}

/**
 * D26 — real Media3 AudioProcessor inserted into the audio sink pipeline.
 * Applies the DSP share of the Volume Bus product (ReplayGain × >1 Smart
 * Volume lift) with a hard full-scale limiter. The stream volume handled
 * by [VolumeBus] carries Smart Volume ≤1 × fade; `stream × dsp` equals
 * the exact bus product.
 */
@OptIn(UnstableApi::class)
class GainLimiterAudioProcessor(
    private val gainProvider: () -> Double = { VolumeBus.currentDspGainFactor() },
) : BaseAudioProcessor() {
    private var encoding: Int = C.ENCODING_INVALID
    var lastAppliedGain: Double = 1.0
        private set

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.channelCount <= 0) return AudioProcessor.AudioFormat.NOT_SET
        return when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_32BIT,
            C.ENCODING_PCM_FLOAT,
            C.ENCODING_PCM_8BIT,
            -> {
                encoding = inputAudioFormat.encoding
                inputAudioFormat
            }
            else -> AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val source = ByteArray(remaining)
        inputBuffer.get(source)
        inputBuffer.position(inputBuffer.limit())
        val gain = gainProvider().let { if (it.isFinite()) it else 1.0 }
        lastAppliedGain = gain
        val processed = PcmGainCore.applyRaw(source, encoding, gain)
        val output = replaceOutputBuffer(processed.size)
        output.order(ByteOrder.LITTLE_ENDIAN)
        output.put(processed)
        output.flip()
    }

    override fun onFlush() {
        // Stateless gain/limiter: no per-stream history to clear.
    }

    override fun onReset() {
        encoding = C.ENCODING_INVALID
        lastAppliedGain = 1.0
    }
}

data class VisualizerSpectrum(
    val bands: List<Double> = List(VisualizerConfig.BAR_COUNT) { 0.0 },
    val sampleRate: Int = 0,
    val frameAtMs: Long = 0L,
)

/**
 * D28 — real PCM → 2048-point radix-2 FFT → 24 log-spaced bands. The
 * rendering contracts (D27) stay untouched; this class only replaces the
 * data source with measured bins. Pure math keeps it JVM-lockable.
 */
object PcmFft {
    const val FFT_SIZE: Int = 2048
    const val MIN_HZ: Double = 20.0
    const val MAX_HZ: Double = 12_000.0
    const val REFERENCE_DB: Double = 90.0
    const val FLOOR_DB: Double = -60.0

    fun analyze(samples: DoubleArray, sampleRate: Int, barCount: Int = VisualizerConfig.BAR_COUNT): List<Double> {
        val n = FFT_SIZE
        val real = DoubleArray(n)
        val imag = DoubleArray(n)
        val count = min(samples.size, n)
        // Hann window over the most recent 2048 samples (zero-padded if short).
        val offset = samples.size - count
        for (i in 0 until count) {
            val w = 0.5 - 0.5 * cos(2.0 * PI * i / (n - 1))
            real[i] = samples[offset + i] * w
        }
        fftInPlace(real, imag)
        val bins = n / 2
        val maxHz = min(MAX_HZ, max(MIN_HZ + 1.0, sampleRate / 2.0))
        val edges = bandEdges(barCount, MIN_HZ, maxHz, sampleRate)
        val out = ArrayList<Double>(barCount)
        for (b in 0 until barCount) {
            val lo = edges[b].coerceIn(1, bins - 1)
            val hi = edges[b + 1].coerceIn(lo + 1, bins)
            var sum = 0.0
            var peak = 0.0
            for (k in lo until hi) {
                val mag = hypot(real[k], imag[k]) / (n / 2.0)
                sum += mag * mag
                if (mag > peak) peak = mag
            }
            val rms = kotlin.math.sqrt(sum / max(1, hi - lo))
            val level = max(peak, rms)
            val db = if (level <= 1e-12) FLOOR_DB else 20.0 * log10(level)
            val norm = ((db - FLOOR_DB) / (0.0 - FLOOR_DB)).coerceIn(0.0, 1.0)
            out.add(norm)
        }
        return out
    }

    /** Frequency bin edges (FFT-bin indices) for each band boundary. */
    fun bandEdges(barCount: Int, minHz: Double, maxHz: Double, sampleRate: Int): List<Int> {
        val n = FFT_SIZE
        val edges = ArrayList<Int>(barCount + 1)
        val ratio = maxHz / minHz
        for (i in 0..barCount) {
            val hz = minHz * ratio.pow(i.toDouble() / barCount)
            val bin = (hz * n / max(1, sampleRate)).toInt().coerceIn(1, n / 2)
            edges.add(bin)
        }
        return edges
    }

    fun fftInPlace(real: DoubleArray, imag: DoubleArray) {
        val n = real.size
        require(imag.size == n && n > 0 && (n and (n - 1)) == 0) { "FFT size must be a power of two" }
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wLenR = cos(ang)
            val wLenI = sin(ang)
            var i = 0
            while (i < n) {
                var wR = 1.0
                var wI = 0.0
                for (k in 0 until len / 2) {
                    val uR = real[i + k]
                    val uI = imag[i + k]
                    val vR = real[i + k + len / 2] * wR - imag[i + k + len / 2] * wI
                    val vI = real[i + k + len / 2] * wI + imag[i + k + len / 2] * wR
                    real[i + k] = uR + vR
                    imag[i + k] = uI + vI
                    real[i + k + len / 2] = uR - vR
                    imag[i + k + len / 2] = uI - vI
                    val nextR = wR * wLenR - wI * wLenI
                    val nextI = wR * wLenI + wI * wLenR
                    wR = nextR
                    wI = nextI
                }
                i += len
            }
            len = len shl 1
        }
    }
}

/**
 * D28 — Media3 AudioProcessor tap: consumes real decoded PCM frames,
 * accumulates stereo/multi-channel mono mix, computes a 2048-point FFT
 * and publishes 24 band energies on a StateFlow at ~30 fps. Audio passes
 * through bit-exact. When no tap is available the visualizer falls back
 * to the calmest wash through [VisualizerCore].
 */
@OptIn(UnstableApi::class)
class FftVisualizerAudioProcessor(
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val frameIntervalMs: Long = FRAME_INTERVAL_MS,
) : BaseAudioProcessor() {
    private val _spectrum = MutableStateFlow(VisualizerSpectrum())
    val spectrum: StateFlow<VisualizerSpectrum> = _spectrum

    private var inputEncoding: Int = C.ENCODING_INVALID
    private var sampleRate: Int = 0
    private var channelCount: Int = 1
    private var lastFrameAt = Long.MIN_VALUE
    private val ring = DoubleArray(PcmFft.FFT_SIZE)
    private var ringPos = 0
    private var ringCount = 0
    private var hasWindow = false

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.channelCount <= 0 || inputAudioFormat.sampleRate <= 0) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        return when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_32BIT -> {
                inputEncoding = inputAudioFormat.encoding
                sampleRate = inputAudioFormat.sampleRate
                channelCount = inputAudioFormat.channelCount
                inputAudioFormat
            }
            else -> AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val copy = ByteBuffer.allocate(remaining)
        copy.put(inputBuffer)
        inputBuffer.position(inputBuffer.limit())
        copy.flip()

        // Bit-exact passthrough of the decoded PCM.
        val out = replaceOutputBuffer(remaining)
        out.put(copy.duplicate())
        out.flip()

        // Real PCM tap for the FFT (never mutates the pass-through bytes).
        val samples = decodeMono(copy)
        if (samples.isNotEmpty()) {
            feed(samples)
        }
    }

    private fun decodeMono(buffer: ByteBuffer): DoubleArray {
        val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val out = ArrayList<Double>()
        var channel = 0
        var sum = 0.0
        while (true) {
            val v = when (inputEncoding) {
                C.ENCODING_PCM_16BIT -> {
                    if (dup.remaining() < 2) break
                    dup.short.toDouble() / 32768.0
                }
                C.ENCODING_PCM_32BIT -> {
                    if (dup.remaining() < 4) break
                    dup.int.toDouble() / 2147483648.0
                }
                C.ENCODING_PCM_FLOAT -> {
                    if (dup.remaining() < 4) break
                    dup.float.toDouble()
                }
                else -> {
                    dup.position(dup.limit())
                    break
                }
            }
            sum += v
            channel += 1
            if (channel >= channelCount) {
                out.add(sum / channelCount)
                sum = 0.0
                channel = 0
            }
        }
        return out.toDoubleArray()
    }

    private fun feed(samples: DoubleArray) {
        if (samples.isEmpty()) return
        for (sample in samples) {
            ring[ringPos] = sample
            ringPos += 1
            if (ringPos == ring.size) ringPos = 0
            if (ringCount < ring.size) ringCount += 1
        }
        if (ringCount == ring.size) {
            hasWindow = true
            maybePublish()
        }
    }

    private fun orderedWindow(): DoubleArray {
        val out = DoubleArray(ring.size)
        if (ringPos == 0) {
            System.arraycopy(ring, 0, out, 0, ring.size)
        } else {
            System.arraycopy(ring, ringPos, out, 0, ring.size - ringPos)
            System.arraycopy(ring, 0, out, ring.size - ringPos, ringPos)
        }
        return out
    }

    private fun maybePublish() {
        if (!hasWindow) return
        val now = nowMs()
        if (lastFrameAt != Long.MIN_VALUE && now - lastFrameAt < frameIntervalMs) return
        // A frame produced inside the publish interval stays pending in the
        // sliding window and is analyzed on the next allowed call.
        lastFrameAt = now
        hasWindow = false
        val bands = PcmFft.analyze(orderedWindow(), sampleRate)
        _spectrum.value = VisualizerSpectrum(bands = bands, sampleRate = sampleRate, frameAtMs = now)
    }

    override fun onFlush() {
        ringPos = 0
        ringCount = 0
        hasWindow = false
        lastFrameAt = Long.MIN_VALUE
    }

    override fun onReset() {
        inputEncoding = C.ENCODING_INVALID
        sampleRate = 0
        channelCount = 1
        ringPos = 0
        ringCount = 0
        hasWindow = false
        lastFrameAt = Long.MIN_VALUE
        _spectrum.value = VisualizerSpectrum()
    }

    companion object {
        const val FRAME_INTERVAL_MS: Long = 33L
        const val FFT_SIZE: Int = PcmFft.FFT_SIZE
    }
}

/** D28 fallback selection: live FFT bands when a tap exists, calmest wash otherwise. */
object VisualizerFallback {
    fun state(
        spectrum: VisualizerSpectrum?,
        features: VisualizerFeatures?,
        elapsedMs: Double,
        settings: VisualizerSettings,
        hasTap: Boolean,
    ): VisualizerState {
        val base = VisualizerCore.visualizerState(features, elapsedMs, settings)
        if (!hasTap || spectrum == null || spectrum.sampleRate <= 0 || settings.reducedMotion) return base
        val energy = spectrum.bands.takeIf { it.isNotEmpty() }?.average()?.coerceIn(0.0, 1.0) ?: 0.0
        val f = VisualizerFeatures(
            energy = energy,
            valence = features?.valence ?: 0.5,
            tempoClass = features?.tempoClass ?: AudioTempoClass.MID,
        )
        return VisualizerCore.visualizerState(f, elapsedMs, settings)
    }
}
