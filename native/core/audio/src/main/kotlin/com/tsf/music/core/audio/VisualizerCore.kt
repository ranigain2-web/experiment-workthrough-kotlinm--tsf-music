package com.tsf.music.core.audio

import kotlin.math.sin

/**
 * D27 — pseudo-visualizer pure mapping, verbatim port of
 * `src/player/visualizer.ts`. Deterministic — the only trig input is the
 * elapsed clock (no RNG anywhere).
 */
enum class AudioTempoClass(val wire: String) {
    SLOW("slow"),
    MID("mid"),
    FAST("fast");

    companion object {
        fun fromWire(wire: String?): AudioTempoClass? =
            entries.firstOrNull { it.wire == wire }
    }
}

data class VisualizerFeatures(
    val energy: Double,
    val valence: Double,
    val tempoClass: AudioTempoClass,
)

data class VisualizerSettings(
    val reducedMotion: Boolean,
    val hasBakedFeatures: Boolean,
)

data class VisualizerState(
    val amplitude: Double,
    val speed: Double,
    val frozen: Boolean,
    val phases: List<Double>,
    val valenceBias: Double,
)

object VisualizerCore {
    private fun clamp01(v: Double): Double =
        if (v.isFinite()) Math.max(0.0, Math.min(1.0, v)) else 0.0

    private fun lerp(a: Double, b: Double, t: Double): Double = a + (b - a) * t

    fun visualizerState(
        features: VisualizerFeatures?,
        elapsedMs: Double,
        settings: VisualizerSettings,
    ): VisualizerState {
        val phases = List(VisualizerConfig.BAR_COUNT) { i -> i.toDouble() / VisualizerConfig.BAR_COUNT }
        val wave = 0.5 + 0.5 * sin(elapsedMs / VisualizerConfig.WAVE_PERIOD_MS)

        if (settings.reducedMotion) {
            return VisualizerState(
                amplitude = 0.0,
                speed = 0.0,
                frozen = true,
                phases = phases,
                valenceBias = if (features != null) clamp01(features.valence) else 0.5,
            )
        }
        if (!settings.hasBakedFeatures || features == null) {
            return VisualizerState(
                amplitude = VisualizerConfig.WASH_AMPLITUDE,
                speed = VisualizerConfig.WASH_SPEED,
                frozen = false,
                phases = phases,
                valenceBias = 0.5,
            )
        }
        val energy = clamp01(features.energy)
        val amplitude = lerp(
            VisualizerConfig.MIN_AMPLITUDE +
                (VisualizerConfig.MAX_AMPLITUDE - VisualizerConfig.MIN_AMPLITUDE) *
                VisualizerConfig.BREATH_DEPTH * wave,
            VisualizerConfig.MAX_AMPLITUDE,
            energy,
        )
        var speed = lerp(VisualizerConfig.MIN_SPEED, VisualizerConfig.MAX_SPEED, energy)
        if (features.tempoClass == AudioTempoClass.FAST) speed += VisualizerConfig.TEMPO_FAST_BONUS
        return VisualizerState(
            amplitude = amplitude,
            speed = speed,
            frozen = false,
            phases = phases,
            valenceBias = clamp01(features.valence),
        )
    }

    data class BarTransform(val scaleY: Double, val translateY: Double)

    fun barTransform(value: Double, amplitude: Double): BarTransform {
        val scale = Math.max(VisualizerConfig.MIN_BAR_SCALE, Math.min(1.0, value))
        return BarTransform(
            scaleY = scale,
            translateY = ((1.0 - scale) * amplitude) / 2.0,
        )
    }

    data class BarDurations(val upMs: Long, val downMs: Long)

    fun barDurations(state: VisualizerState): BarDurations {
        val base = VisualizerConfig.LOOP_BASE_MS / Math.max(VisualizerConfig.SPEED_FLOOR, state.speed)
        return BarDurations(
            upMs = Math.round(base * VisualizerConfig.UP_STROKE_SHARE),
            downMs = Math.round(base * (1.0 - VisualizerConfig.UP_STROKE_SHARE)),
        )
    }
}
