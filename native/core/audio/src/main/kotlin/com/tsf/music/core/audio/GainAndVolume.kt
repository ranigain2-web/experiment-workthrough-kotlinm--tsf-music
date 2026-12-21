package com.tsf.music.core.audio

import com.tsf.music.core.model.Track
import kotlin.math.pow

/**
 * D22/D23/D24/D25 — ReplayGain, Smart Volume and the single-writer Volume
 * Bus, verbatim port of `src/player/replayGain.ts`, `smartVolume.ts` and
 * `volumeBus.ts`.
 */

/** D22/D23 — gain math + album-mode gain aggregation. */
object ReplayGainCore {
    data class GainTrackInput(val loudness: Double? = null)

    fun computeGain(loudness: Double?): Double {
        if (loudness == null || !loudness.isFinite()) return 0.0
        val raw = ReplayGain.TARGET_LUFS - loudness
        return Math.max(-ReplayGain.MAX_CUT_DB, Math.min(ReplayGain.MAX_BOOST_DB, raw))
    }

    fun gainToLinear(db: Double): Double = 10.0.pow(db / 20.0)

    fun isSingleAlbumQueue(active: Track?, queue: List<Track>): Boolean {
        if (active == null || queue.size < 2) return false
        val album = active.album?.trim()?.lowercase().orEmpty()
        if (album.isEmpty()) return false
        return queue.all { it.album?.trim()?.lowercase() == album }
    }

    fun computeAlbumGain(loudnesses: List<Double?>): Double {
        val present = loudnesses.filterNotNull().filter { it.isFinite() }
        if (present.isEmpty()) return 0.0
        val albumLufs = present.sum() / present.size
        val raw = ReplayGain.TARGET_LUFS - albumLufs
        return Math.max(-ReplayGain.MAX_CUT_DB, Math.min(ReplayGain.MAX_BOOST_DB, raw))
    }

    fun replayGainFactor(loudness: Double?): Double = gainToLinear(computeGain(loudness))

    fun applyAlbumGainForTracks(loudnesses: List<Double?>): Double {
        val f = gainToLinear(computeAlbumGain(loudnesses))
        VolumeBus.setReplayGainFactor(f)
        return f
    }

    fun applyReplayGainForTrack(loudness: Double?): Double {
        val f = replayGainFactor(loudness)
        VolumeBus.setReplayGainFactor(f)
        return f
    }
}

/** D24 — Smart Volume pure curve + persisted toggle state. */
object SmartVolumeCore {
    fun smartVolumeMultiplier(energy: Double?): Double {
        if (energy == null || !energy.isFinite()) return 1.0
        var m = 1.0
        if (energy > SmartVolume.HIGH_ENERGY) {
            val span = Math.max(1e-6, 1.0 - SmartVolume.HIGH_ENERGY)
            m = 1.0 - ((energy - SmartVolume.HIGH_ENERGY) / span) * (1.0 - SmartVolume.HIGH_FLOOR)
        } else if (energy < SmartVolume.LOW_ENERGY) {
            val span = Math.max(1e-6, SmartVolume.LOW_ENERGY)
            m = 1.0 + ((SmartVolume.LOW_ENERGY - energy) / span) * (SmartVolume.LOW_LIFT - 1.0)
        }
        return Math.max(SmartVolume.MIN, Math.min(SmartVolume.MAX, m))
    }

    fun effectiveSmartMultiplier(energy: Double?, enabled: Boolean): Double =
        if (enabled) smartVolumeMultiplier(energy) else 1.0

    class Engine(
        private val readSetting: (() -> Boolean?)? = null,
        private val writeSetting: (Boolean) -> Unit = {},
    ) {
        private var active: Boolean = SmartVolume.DEFAULT_ON
        private var lastEnergy: Double? = null
        private val listeners = LinkedHashSet<(Boolean) -> Unit>()

        fun init() {
            // null = never persisted; the feature-owned default stays active.
            val v = readSetting?.invoke() ?: return
            active = v
            listeners.forEach { it(active) }
        }

        fun active(): Boolean = active
        fun setActive(on: Boolean) {
            applyActive(on, lastEnergy)
            writeSetting(on)
        }

        /**
         * Apply an already-persisted setting without rewriting the store,
         * using the caller's current-track energy (null when none).
         */
        fun syncActive(on: Boolean, energy: Double?) {
            applyActive(on, energy)
        }

        private fun applyActive(on: Boolean, energy: Double?) {
            active = on
            listeners.forEach { it(active) }
            applyForTrack(energy)
        }

        fun applyForTrack(energy: Double?): Double {
            lastEnergy = energy
            val m = effectiveSmartMultiplier(energy, active)
            VolumeBus.setSmartVolumeMultiplier(m)
            return m
        }

        fun subscribe(fn: (Boolean) -> Unit): () -> Unit {
            listeners.add(fn)
            return { listeners.remove(fn) }
        }

        fun resetForTests() {
            active = SmartVolume.DEFAULT_ON
            lastEnergy = null
            listeners.clear()
        }
    }
}

/**
 * D25 — the ONLY writer of the player volume.
 *
 * effective = clamp(multiplier, 0..SMART_VOLUME.max)
 *           × clamp(replayGainFactor, minFactor..maxFactor)
 *           × activeFadeFactor (single owner by precedence sleep > focus > crossfade)
 */
object VolumeBus {
    val COMPOSE_CEILING: Double = SmartVolume.MAX * ReplayGain.MAX_FACTOR

    private val factors = LinkedHashMap<String, Double>()
    @Volatile
    private var multiplier: Double = 1.0
    @Volatile
    private var rgFactor: Double = 1.0
    private var lastWritten: Double = 1.0
    private var lastStream: Double = 1.0
    private var lastDsp: Double = 1.0

    @Volatile
    private var streamGainFactor: Double = 1.0

    /**
     * D26 — the portion of the bus product that cannot be expressed as a
     * player stream volume (>1.0 Smart Volume lift and ReplayGain) is
     * applied in the DSP gain/limiter stage. `stream × dsp == effective`.
     */
    @Volatile
    private var dspGainFactor: Double = 1.0

    /** The single player volume sink — replaced by the Media3 facade in prod. */
    @Volatile
    var writer: (Double) -> Unit = {}

    /** Number of actual writes (dedup-observable). */
    @Volatile
    var writeCount: Long = 0L
        private set

    private fun sanitizeFactor(v: Double): Double = if (!v.isFinite()) 1.0 else v

    private fun clamp01(v: Double): Double {
        val f = sanitizeFactor(v)
        return Math.max(0.0, Math.min(1.0, f))
    }

    fun composeVolume(multiplier: Double, fadeFactor: Double, gainFactor: Double = 1.0): Double {
        val m = Math.max(0.0, Math.min(SmartVolume.MAX, sanitizeFactor(multiplier)))
        val g = if (!gainFactor.isFinite()) 1.0
        else Math.max(ReplayGain.MIN_FACTOR, Math.min(ReplayGain.MAX_FACTOR, gainFactor))
        val f = clamp01(fadeFactor)
        val v = m * g * f
        return Math.max(0.0, Math.min(COMPOSE_CEILING, v))
    }

    @Synchronized
    fun activeFadeFactor(): Double {
        for (owner in VOLUME_FADE_PRECEDENCE) {
            val f = factors[owner]
            if (f != null) return clamp01(f)
        }
        return 1.0
    }

    @Synchronized
    fun activeFadeOwner(): String? {
        for (owner in VOLUME_FADE_PRECEDENCE) {
            if (factors.containsKey(owner)) return owner
        }
        return null
    }

    @Synchronized
    fun ownsFade(owner: String): Boolean = activeFadeOwner() == owner

    @Synchronized
    private fun recompute() {
        val fade = activeFadeFactor()
        val m = multiplier
        val g = rgFactor
        val v = composeVolume(m, fade, g)
        val stream = clamp01(Math.min(m, 1.0) * fade)
        val dsp = sanitizeFactor(g * Math.max(m, 1.0))
        if (v == lastWritten && stream == lastStream && dsp == lastDsp) return
        lastWritten = v
        lastStream = stream
        lastDsp = dsp
        streamGainFactor = stream
        dspGainFactor = dsp
        writeCount += 1
        writer(v)
    }

    @Synchronized
    fun setSmartVolumeMultiplier(m: Double) {
        multiplier = Math.max(0.0, Math.min(SmartVolume.MAX, sanitizeFactor(m)))
        recompute()
    }

    @Synchronized
    fun currentSmartVolumeMultiplier(): Double = multiplier

    @Synchronized
    fun currentReplayGainFactor(): Double = rgFactor

    /** Stream-volume share of the bus product (bounded [0,1], includes active fade). */
    @Synchronized
    fun currentStreamGainFactor(): Double = streamGainFactor

    /** DSP-stage share of the bus product (ReplayGain × >1 Smart Volume lift). */
    @Synchronized
    fun currentDspGainFactor(): Double = dspGainFactor

    /**
     * Stream share excluding a bus-owned crossfade fade, so the dual-player
     * facade can run one fresh equal-power spatial ramp without double-fading
     * while retaining Smart Volume ≤1 and higher-precedence sleep/focus fades.
     */
    @Synchronized
    fun currentStreamGainExcludingCrossfade(): Double =
        if (activeFadeOwner() == "crossfade") {
            clamp01(Math.min(multiplier, 1.0))
        } else {
            streamGainFactor
        }

    /**
     * D21/D25 — equal-power outgoing/incoming stream gains for an engine
     * crossfade, scaled by the non-crossfade base and clamped to [0,1].
     * The >1 Smart Volume lift and ReplayGain live in the DSP stage, so
     * both sides compose with [currentDspGainFactor] to preserve the exact
     * bus product down to progress 1.0 (no division-by-cosine tail drop).
     */
    fun crossfadeStreamGains(baseStream: Double, progress: Double): Pair<Double, Double> {
        val base = clamp01(baseStream)
        val (outgoing, incoming) = CrossfadeCore.dualPlayerGains(progress)
        return clamp01(base * outgoing) to clamp01(base * incoming)
    }

    @Synchronized
    fun setReplayGainFactor(factor: Double) {
        rgFactor = if (factor.isFinite())
            Math.max(ReplayGain.MIN_FACTOR, Math.min(ReplayGain.MAX_FACTOR, factor))
        else 1.0
        recompute()
    }

    @Synchronized
    fun setFadeFactor(owner: String, factor: Double) {
        factors[owner] = clamp01(factor)
        recompute()
    }

    @Synchronized
    fun clearFadeFactor(owner: String) {
        factors.remove(owner)
        recompute()
    }

    @Synchronized
    fun currentWrittenVolume(): Double = lastWritten

    @Synchronized
    fun resetForTests() {
        factors.clear()
        multiplier = 1.0
        rgFactor = 1.0
        lastWritten = 1.0
        lastStream = 1.0
        lastDsp = 1.0
        streamGainFactor = 1.0
        dspGainFactor = 1.0
        writer = {}
        writeCount = 0L
    }
}
