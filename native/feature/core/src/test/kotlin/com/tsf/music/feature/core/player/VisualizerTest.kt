package com.tsf.music.feature.core.player

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File

/**
 * F11 — PSEUDO-VISUALIZER LOCKS ported from `src/player/visualizer.ts` and
 * `tests/wave3_visualizer_locks.test.ts`: baked energy/valence/tempo map to
 * amplitude/speed/valenceBias deterministically; no baked row falls to the
 * calmest wash; reduce-motion freezes; the bottom-anchor transform and
 * JS-Math.round durations are exact; no audio DSP and no random anywhere.
 */
class VisualizerTest {

    private val hot = VisualizerFeatures(0.9, 0.7, VisualizerTempoClass.FAST)
    private val cold = VisualizerFeatures(0.1, 0.3, VisualizerTempoClass.SLOW)
    private val live = VisualizerSettings(reducedMotion = false, hasBakedFeatures = true)

    @DisplayName("F11: visualizerState energy → amplitude and speed with exact literals")
    @Test
    fun f11_visualizerState_energyMappingAnchors() {
        val h = visualizerState(hot, 0.0, live)
        val c = visualizerState(cold, 0.0, live)
        assertTrue(h.amplitude > c.amplitude)
        assertTrue(h.speed > c.speed)
        // low edge at elapsedMs=0 (wave 0.5) = 14 + 32*0.2*0.5 = 17.2;
        // amplitude = lerp(17.2, 46, 0.9) = 43.12
        assertEquals(17.2 + (46.0 - 17.2) * 0.9, h.amplitude, 1e-10)
        // speed = 0.8 + (1.6-0.8)*0.9 + tempoFastBonus 0.15 = 1.67
        assertEquals(1.67, h.speed, 1e-10)
        // cold (energy 0.1, slow): speed 0.88, amplitude lerp(17.2, 46, 0.1)
        assertEquals(0.88, c.speed, 1e-10)
        assertEquals(17.2 + (46.0 - 17.2) * 0.1, c.amplitude, 1e-10)

        // The breathing wave is Math.sin(elapsedMs / wavePeriodMs) in
        // RADIANS (not 2π cycles): at 1000ms sin(0.25) = 0.24740395925452294.
        val at1000 = visualizerState(hot, 1000.0, live)
        assertEquals(43.19916926696145, at1000.amplitude, 1e-9)

        // Deterministic even phases (24 bars, i/24), no randomness.
        assertEquals(24, h.phases.size)
        for (i in 0 until 24) {
            assertEquals(i / 24.0, h.phases[i], 0.0)
        }
        // Same inputs → byte-identical state.
        assertEquals(visualizerState(hot, 12345.0, live), visualizerState(hot, 12345.0, live))
    }

    @DisplayName("F11: no baked features → calmest wash; reduce-motion → frozen frame")
    @Test
    fun f11_visualizerState_calmWashAndFrozen() {
        val wash = visualizerState(null, 0.0, VisualizerSettings(reducedMotion = false, hasBakedFeatures = false))
        assertEquals(6.0, wash.amplitude, 0.0)
        assertEquals(0.6, wash.speed, 0.0)
        assertFalse(wash.frozen)
        assertEquals(0.5, wash.valenceBias, 0.0)

        // A features object with hasBakedFeatures=false ALSO washes — the
        // caller's honesty flag wins.
        val washWithFeatures = visualizerState(hot, 0.0, VisualizerSettings(reducedMotion = false, hasBakedFeatures = false))
        assertEquals(6.0, washWithFeatures.amplitude, 0.0)
        assertEquals(0.6, washWithFeatures.speed, 0.0)
        assertEquals(0.5, washWithFeatures.valenceBias, 0.0)

        val frozen = visualizerState(hot, 0.0, VisualizerSettings(reducedMotion = true, hasBakedFeatures = true))
        assertTrue(frozen.frozen)
        assertEquals(0.0, frozen.amplitude, 0.0)
        assertEquals(0.0, frozen.speed, 0.0)
        assertEquals(0.7, frozen.valenceBias, 1e-10)

        val frozenNull = visualizerState(null, 0.0, VisualizerSettings(reducedMotion = true, hasBakedFeatures = false))
        assertTrue(frozenNull.frozen)
        assertEquals(0.0, frozenNull.amplitude, 0.0)
        assertEquals(0.0, frozenNull.speed, 0.0)
        assertEquals(0.5, frozenNull.valenceBias, 0.0)
    }

    @DisplayName("F11: valence bias clamps to 0..1; non-finite energy/valence map safely")
    @Test
    fun f11_visualizerState_valenceAndNonFiniteClamps() {
        assertEquals(0.7, visualizerState(hot, 0.0, live).valenceBias, 1e-10)
        assertEquals(
            1.0,
            visualizerState(VisualizerFeatures(0.5, 9.0, VisualizerTempoClass.MID), 0.0, live).valenceBias,
            0.0,
        )
        assertEquals(
            0.0,
            visualizerState(VisualizerFeatures(0.5, Double.NaN, VisualizerTempoClass.MID), 0.0, live).valenceBias,
            0.0,
        )
        assertEquals(
            0.0,
            visualizerState(VisualizerFeatures(0.5, -2.0, VisualizerTempoClass.MID), 0.0, live).valenceBias,
            0.0,
        )
        val nanEnergy = visualizerState(
            VisualizerFeatures(Double.NaN, 0.4, VisualizerTempoClass.FAST),
            0.0,
            live,
        )
        // clamp01(NaN) = 0 → low edge at wave 0.5, fast bonus still applies.
        assertEquals(17.2, nanEnergy.amplitude, 1e-10)
        assertEquals(0.95, nanEnergy.speed, 1e-10)
    }

    @DisplayName("F11: barTransform bottom-anchor math is exact and clamped to the floor")
    @Test
    fun f11_barTransform_bottomAnchoredExact() {
        assertEquals(BarTransform(1.0, 0.0), barTransform(1.0, 40.0))
        val mid = barTransform(0.35, 40.0)
        assertEquals(0.35, mid.scaleY, 0.0)
        assertEquals(13.0, mid.translateY, 1e-12)
        val floor = barTransform(0.0, 40.0)
        assertEquals(0.35, floor.scaleY, 0.0)
        assertEquals(13.0, floor.translateY, 1e-12)
        assertEquals(BarTransform(1.0, 0.0), barTransform(2.0, 40.0))
        // translateY = (1 - scale) * amplitude / 2 for arbitrary amplitude
        val custom = barTransform(0.6, 46.0)
        assertEquals(0.6, custom.scaleY, 0.0)
        assertEquals((1.0 - 0.6) * 46.0 / 2.0, custom.translateY, 1e-12)
    }

    @DisplayName("F11: barDurations divide by speed with JS Math.round and a 0.1 floor")
    @Test
    fun f11_barDurations_speedRoundingAndFloor() {
        // cold speed 0.88 → base 1250ms → 525 / 725
        val coldState = visualizerState(cold, 0.0, live)
        val coldDurations = barDurations(coldState)
        assertEquals(525, coldDurations.upMs)
        assertEquals(725, coldDurations.downMs)
        assertEquals(jsRound(1100.0 / coldState.speed * 0.42), coldDurations.upMs)
        assertEquals(jsRound(1100.0 / coldState.speed * 0.58), coldDurations.downMs)

        // speed 1 → 462 / 638 (the lock-test literals)
        val unit = VisualizerState(
            amplitude = 20.0,
            speed = 1.0,
            frozen = false,
            phases = List(24) { it / 24.0 },
            valenceBias = 0.5,
        )
        assertEquals(462, barDurations(unit).upMs)
        assertEquals(638, barDurations(unit).downMs)

        // JS Math.round rounds half toward +∞: 10.5 → 11 (Kotlin
        // round-half-even would give 10). speed 44 → base 25ms; *0.42 = 10.5.
        val tie = unit.copy(speed = 44.0)
        assertEquals(11, barDurations(tie).upMs)
        assertEquals(15, barDurations(tie).downMs)

        // speed floor 0.1: base 11000 → 4620 / 6380
        val zero = unit.copy(speed = 0.0)
        assertEquals(4620, barDurations(zero).upMs)
        assertEquals(6380, barDurations(zero).downMs)

        // constants match VISUALIZER in src/ai/core/constants.ts
        assertEquals(24, VisualizerSpec.BAR_COUNT)
        assertEquals(14.0, VisualizerSpec.MIN_AMPLITUDE, 0.0)
        assertEquals(46.0, VisualizerSpec.MAX_AMPLITUDE, 0.0)
        assertEquals(0.8, VisualizerSpec.MIN_SPEED, 0.0)
        assertEquals(1.6, VisualizerSpec.MAX_SPEED, 0.0)
        assertEquals(0.15, VisualizerSpec.TEMPO_FAST_BONUS, 0.0)
        assertEquals(6.0, VisualizerSpec.WASH_AMPLITUDE, 0.0)
        assertEquals(0.6, VisualizerSpec.WASH_SPEED, 0.0)
        assertEquals(0.35, VisualizerSpec.MIN_BAR_SCALE, 0.0)
        assertEquals(4000.0, VisualizerSpec.WAVE_PERIOD_MS, 0.0)
        assertEquals(0.2, VisualizerSpec.BREATH_DEPTH, 0.0)
        assertEquals(1100.0, VisualizerSpec.LOOP_BASE_MS, 0.0)
        assertEquals(0.1, VisualizerSpec.SPEED_FLOOR, 0.0)
        assertEquals(0.42, VisualizerSpec.UP_STROKE_SHARE, 0.0)
    }

    @DisplayName("F11: source laws — transform-only native-safe loops, no DSP/random, player-only mount")
    @Test
    fun f11_visualizerSourceLaws() {
        val root = File("src/main/kotlin/com/tsf/music/feature/core")
        val core = File(root, "player/Visualizer.kt")
        val component = File(root, "components/PseudoVisualizer.kt")
        assertTrue(core.isFile, "missing ${core.path}")
        assertTrue(component.isFile, "missing ${component.path}")

        for (file in listOf(core, component)) {
            val src = file.readText()
            for (forbidden in listOf(
                "AudioBuffer",
                "decodeAudio",
                "getFloatFrequency",
                "AnalyserNode",
                "expo-av",
                "java.util.Timer",
                "TimerTask",
                "Thread.sleep",
                "kotlin.random.Random",
                "java.util.Random",
                "Math.random",
            )) {
                assertFalse(src.contains(forbidden), "${file.name} must not contain $forbidden")
            }
        }
        val componentSrc = component.readText()
        assertTrue(componentSrc.contains("graphicsLayer"), "bars use transform-only graphicsLayer")
        assertTrue(componentSrc.contains("scaleY"), "bars use scaleY transform")
        assertTrue(componentSrc.contains("translationY"), "bars use bottom-anchoring translationY")
        assertTrue(componentSrc.contains("Animatable"), "bars animate via per-bar Animatable loops")
        assertTrue(componentSrc.contains("pseudo-visualizer"), "F11 pseudo-visualizer testID survives")

        // Mount isolation (TS lock): PseudoVisualizer may be referenced by
        // exactly one screen — PlayerScreen — never by Home/Search/Library/App.
        // (TS excludes PseudoVisualizer.tsx and visualizer.ts; mirror that
        // by excluding the component and its pure core.)
        val referencing = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it != component }
            .filter { it != core }
            .filter { it.readText().contains("PseudoVisualizer") }
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .toList()
        assertEquals(listOf("screens/PlayerScreen.kt"), referencing)
    }

    private fun jsRound(x: Double): Int = kotlin.math.floor(x + 0.5).toInt()
}
