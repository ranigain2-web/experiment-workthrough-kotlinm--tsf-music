package com.tsf.music.feature.core.player

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * F11 — PSEUDO-VISUALIZER CORE, ported from `src/player/visualizer.ts`.
 *
 * The pure mapping from baked features to motion values. The Compose
 * component (`components/PseudoVisualizer.kt`) starts one transform-only
 * animation loop per bar; this module computes every number those loops
 * are built from deterministically. There is NO audio-buffer DSP: the
 * "energy" is the baked/proxy feature row, or the honest calmest wash
 * when the row is missing — the app never pretends to hear audio it is
 * not decoding. No randomness anywhere (law X4).
 */
object VisualizerSpec {
    /** Bar count — 24 bars × 3px ≈ potato-safe. */
    const val BAR_COUNT = 24

    /** Amplitude band (px of travel) mapped from baked energy 0→1. */
    const val MIN_AMPLITUDE = 14.0
    const val MAX_AMPLITUDE = 46.0

    /** Speed scale band mapped from energy (durations divide by it). */
    const val MIN_SPEED = 0.8
    const val MAX_SPEED = 1.6

    /** tempoClass fast adds this much speed. */
    const val TEMPO_FAST_BONUS = 0.15

    /** No baked features → the CALMEST wash (honest fallback). */
    const val WASH_AMPLITUDE = 6.0
    const val WASH_SPEED = 0.6

    /** Minimum bar scale the interpolation dips to. */
    const val MIN_BAR_SCALE = 0.35

    /** Deterministic breathing wave period (ms) — radians in `sin`. */
    const val WAVE_PERIOD_MS = 4000.0

    /** How deep the breathing wave digs into the amplitude band. */
    const val BREATH_DEPTH = 0.2

    /** Base bar-loop period at speed 1 (ms) — one up/down stroke. */
    const val LOOP_BASE_MS = 1100.0

    /** Speed never divides by less than this. */
    const val SPEED_FLOOR = 0.1

    /** Up-stroke share of the loop (down = 1 − share). */
    const val UP_STROKE_SHARE = 0.42

    /* ── PseudoVisualizer.tsx layout literals ─────────────────────────── */

    const val BAR_WIDTH_DP = 3
    const val BAR_GAP_DP = 4
    const val BAR_RADIUS_DP = 1.5
    const val WRAP_OPACITY = 0.5
    const val PEEK_BELOW_ART_DP = 12
    const val TOTAL_WIDTH_DP = BAR_COUNT * (BAR_WIDTH_DP + BAR_GAP_DP) - BAR_GAP_DP
}

/** TS `TempoClass` from `src/player/haptics.ts`. */
enum class VisualizerTempoClass(val wire: String) {
    SLOW("slow"),
    MID("mid"),
    FAST("fast"),
}

/** TS `VisualizerFeatures`: baked/proxy row for the active track. */
data class VisualizerFeatures(
    val energy: Double,
    val valence: Double,
    val tempoClass: VisualizerTempoClass,
)

data class VisualizerSettings(
    /** OS reduce-motion intent — freezes the frame entirely. */
    val reducedMotion: Boolean,
    /** false = no baked row for this track → the calmest wash. */
    val hasBakedFeatures: Boolean,
)

data class VisualizerState(
    /** px/dp of vertical travel for every bar. */
    val amplitude: Double,
    /** Durations divide by this (>1 = faster). */
    val speed: Double,
    /** Reduced-motion → the component renders ONE frozen frame. */
    val frozen: Boolean,
    /** Per-bar phase offsets (deterministic even stagger, i/barCount). */
    val phases: List<Double>,
    /** Valence bias the palette glow leans toward (0..1). */
    val valenceBias: Double,
)

data class BarTransform(
    val scaleY: Double,
    val translateY: Double,
)

data class BarDurations(
    val upMs: Int,
    val downMs: Int,
)

private fun clamp01(v: Double): Double = if (v.isFinite()) max(0.0, min(1.0, v)) else 0.0

private fun lerp(a: Double, b: Double, t: Double): Double = a + (b - a) * t

/** JS `Math.round` for non-negative values (ties round toward +∞). */
internal fun jsRoundNonNegative(v: Double): Int = floor(v + 0.5).toInt()

/**
 * THE MAPPING (pure): features + elapsedMs + settings → motion values.
 *  energy  0 → minAmplitude/minSpeed … 1 → maxAmplitude/maxSpeed
 *  tempo   fast adds VISUALIZER.tempoFastBonus to the speed
 *  valence → the palette bias (the component tints the glow with it)
 *  no features → washAmplitude/washSpeed (calmest honest fallback)
 *  reduced motion → frozen (amplitude 0, one static frame)
 */
fun visualizerState(
    features: VisualizerFeatures?,
    elapsedMs: Double,
    settings: VisualizerSettings,
): VisualizerState {
    val phases = List(VisualizerSpec.BAR_COUNT) { i -> i.toDouble() / VisualizerSpec.BAR_COUNT }
    // Deterministic breathing wave — Math.sin(elapsedMs / wavePeriodMs).
    val wave = 0.5 + 0.5 * sin(elapsedMs / VisualizerSpec.WAVE_PERIOD_MS)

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
            amplitude = VisualizerSpec.WASH_AMPLITUDE,
            speed = VisualizerSpec.WASH_SPEED,
            frozen = false,
            phases = phases,
            valenceBias = 0.5,
        )
    }
    val energy = clamp01(features.energy)
    val amplitude = lerp(
        VisualizerSpec.MIN_AMPLITUDE +
            (VisualizerSpec.MAX_AMPLITUDE - VisualizerSpec.MIN_AMPLITUDE) * VisualizerSpec.BREATH_DEPTH * wave,
        VisualizerSpec.MAX_AMPLITUDE,
        energy,
    )
    var speed = lerp(VisualizerSpec.MIN_SPEED, VisualizerSpec.MAX_SPEED, energy)
    if (features.tempoClass == VisualizerTempoClass.FAST) speed += VisualizerSpec.TEMPO_FAST_BONUS
    return VisualizerState(
        amplitude = amplitude,
        speed = speed,
        frozen = false,
        phases = phases,
        valenceBias = clamp01(features.valence),
    )
}

/**
 * THE BAR TRANSFORM (pure): an animated value 0..1 → the scaleY +
 * bottom-compensating translateY pair. The bar height is `amplitude`,
 * anchored to the bottom of its slot; scaleY shrinks around the center,
 * lifting the bottom edge by (1 - scale) × amplitude / 2 — translateY
 * pushes it back down exactly that much so the base never leaves the floor.
 */
fun barTransform(value: Double, amplitude: Double): BarTransform {
    val scale = max(VisualizerSpec.MIN_BAR_SCALE, min(1.0, value))
    return BarTransform(
        scaleY = scale,
        translateY = ((1.0 - scale) * amplitude) / 2.0,
    )
}

/**
 * The transform actually rendered by the shipped TS component
 * (`src/player/PseudoVisualizer.tsx:118-125`), which uses
 * `Animated.Value.interpolate` to map 0→1 linearly onto scaleY
 * `[MIN_BAR_SCALE, 1]` (with the matching bottom-anchored translateY).
 *
 * Kept separate from [barTransform], which mirrors the pure helper export in
 * `src/player/visualizer.ts:97-103` (locked by the wave-3 lock test); the two
 * agree at value 0 and 1 but diverge on intermediate values, where the shipped
 * component is linear rather than clamped at the floor.
 */
fun barAnimatedTransform(value: Double, amplitude: Double): BarTransform {
    val t = max(0.0, min(1.0, value))
    val scale = lerp(VisualizerSpec.MIN_BAR_SCALE, 1.0, t)
    return BarTransform(
        scaleY = scale,
        translateY = ((1.0 - scale) * amplitude) / 2.0,
    )
}

/** The per-bar loop durations (ms) — up/down strokes of one beat. */
fun barDurations(state: VisualizerState): BarDurations {
    val base = VisualizerSpec.LOOP_BASE_MS / max(VisualizerSpec.SPEED_FLOOR, state.speed)
    return BarDurations(
        upMs = jsRoundNonNegative(base * VisualizerSpec.UP_STROKE_SHARE),
        downMs = jsRoundNonNegative(base * (1.0 - VisualizerSpec.UP_STROKE_SHARE)),
    )
}
