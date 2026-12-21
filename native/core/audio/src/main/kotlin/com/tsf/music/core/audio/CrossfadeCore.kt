package com.tsf.music.core.audio

import com.tsf.music.core.network.NetworkRuntime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.cos

/**
 * D20/D21 — crossfade pure core, port of `src/player/crossfade.ts` plus the
 * dual-ExoPlayer ramp math.
 *
 * The fade curve is equal-power cosine `cos(p·π/2)`; `'linear'` keeps the
 * v5.2.1 curve `1 - p`. Progress is clamped to [0,1]; p >= 1 is EXACT 0
 * (cos(π/2) is ~6e-17 in IEEE — the TS source clamps it explicitly).
 */
object CrossfadeCore {
    fun clampCrossfadeSeconds(v: Any?): Int {
        val n: Double? = when (v) {
            is Number -> v.toDouble()
            is String -> v.toDoubleOrNull()
            else -> null
        }
        if (n == null || !n.isFinite()) return 0
        val rounded = Math.round(n).toDouble()
        return Math.max(0.0, Math.min(Crossfade.MAX_SECONDS.toDouble(), rounded)).toInt()
    }

    fun fadeCurveFactor(progress: Double, curve: String = Crossfade.CURVE): Double {
        val p = Math.max(0.0, Math.min(1.0, progress))
        if (curve == "linear") return 1.0 - p
        if (p >= 1.0) return 0.0
        return cos(p * Math.PI / 2.0)
    }

    fun fadeFactorFor(positionSec: Double, durationSec: Double, fadeSeconds: Double): Double {
        if (!(fadeSeconds > 0.0) || !(durationSec > 0.0)) return 1.0
        val remaining = durationSec - positionSec
        if (remaining >= fadeSeconds) return 1.0
        if (remaining <= 0.0) return 0.0
        val progress = 1.0 - remaining / fadeSeconds
        return fadeCurveFactor(progress)
    }

    /**
     * Equal-power dual-player pair at progress p: outgoing A fades along
     * the cosine out-gain and incoming B rises along sin(p·π/2). The squared
     * amplitudes sum to 1 for every p.
     */
    fun dualPlayerGains(progress: Double): Pair<Double, Double> {
        val p = Math.max(0.0, Math.min(1.0, progress))
        if (p >= 1.0) return 0.0 to 1.0
        return fadeCurveFactor(p) to kotlin.math.sin(p * Math.PI / 2.0)
    }

    class Engine(
        private val storeValue: (() -> Int?)? = null,
        private val persist: (Int) -> Unit = {},
    ) {
        private var seconds: Int = Crossfade.DEFAULT_SECONDS
        private var lastPositionSec: Double = -1.0
        private var lastApplied: Double = 1.0

        fun currentSeconds(): Int = seconds

        /** One-shot boot read; null = never persisted, feature default stays. */
        fun init() {
            val v = storeValue?.invoke() ?: return
            seconds = clampCrossfadeSeconds(v)
        }

        fun setSeconds(v: Int) {
            seconds = clampCrossfadeSeconds(v)
            if (seconds == 0) resetRamp()
            persist(seconds)
        }

        fun tick(positionSec: Double, durationSec: Double) {
            if (positionSec < lastPositionSec - Crossfade.BACK_JUMP_TOLERANCE_SEC) resetRamp()
            lastPositionSec = positionSec
            if (seconds <= 0) return
            val f = fadeFactorFor(positionSec, durationSec, seconds.toDouble())
            if (f == lastApplied) return
            lastApplied = f
            if (f >= 1.0) VolumeBus.clearFadeFactor("crossfade")
            else VolumeBus.setFadeFactor("crossfade", f)
        }

        fun resetRamp() {
            lastPositionSec = -1.0
            lastApplied = 1.0
            VolumeBus.clearFadeFactor("crossfade")
        }

        fun resetForTests() {
            seconds = Crossfade.DEFAULT_SECONDS
            resetRamp()
        }
    }
}

/** D21 — sample equal-power ramp for the real dual-ExoPlayer facade. */
class DualPlayerCrossfade(
    private val playerA: com.tsf.music.core.audio.PlayerPort,
    private val playerB: com.tsf.music.core.audio.PlayerPort,
) {
    private var activeLabel: String = "A"

    fun activePlayer(): PlayerPort = if (activeLabel == "A") playerA else playerB
    fun inactivePlayer(): PlayerPort = if (activeLabel == "A") playerB else playerA
    fun activeSlot(): String = activeLabel

    fun applyRamp(progress: Double) {
        val (aGain, bGain) = CrossfadeCore.dualPlayerGains(progress)
        playerA.setStreamVolume(aGain.toFloat())
        playerB.setStreamVolume(bGain.toFloat())
    }

    fun handoff() {
        activeLabel = if (activeLabel == "A") "B" else "A"
        activePlayer().setStreamVolume(1f)
        inactivePlayer().setStreamVolume(0f)
    }

    fun reset() {
        activeLabel = "A"
        playerA.setStreamVolume(1f)
        playerB.setStreamVolume(0f)
    }
}

/** Minimal player volume surface used by the facade + pure lock tests. */
interface PlayerPort {
    fun setStreamVolume(volume: Float)
    fun currentStreamVolume(): Float
}
