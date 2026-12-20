package com.tsf.music.feature.core.theme

import com.tsf.music.feature.core.components.ParallaxSpec
import com.tsf.music.feature.core.components.parallaxMode
import com.tsf.music.feature.core.components.parallaxOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class AuraParallaxTest {

    private val palette = PaletteMath.paletteFrom("#5B4BC4", "#8B7CF6", "k")

    @DisplayName("F16: auraMotion maps energy to pulse 5200→2100 and glow 0.14→0.34 (0.4+0.6e)")
    @Test
    fun f16_auraMotion_literals() {
        val zero = auraMotion(0.0)
        assertEquals(5200, zero.pulseMs)
        assertEquals(0.14, zero.minGlow, 0.0)
        assertEquals(0.22, zero.maxGlow, 1e-12)

        val full = auraMotion(1.0)
        assertEquals(2100, full.pulseMs)
        assertEquals(0.14, full.minGlow, 0.0)
        assertEquals(0.34, full.maxGlow, 1e-12)

        val half = auraMotion(0.5)
        assertEquals(3650, half.pulseMs)
        assertEquals(0.28, half.maxGlow, 1e-12)

        // invalid / null / clamped energies
        for (bad in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -3.0)) {
            val m = auraMotion(bad)
            assertEquals(5200, m.pulseMs)
            assertEquals(0.22, m.maxGlow, 1e-12)
        }
        val over = auraMotion(9.0)
        assertEquals(2100, over.pulseMs)
        assertEquals(0.34, over.maxGlow, 1e-12)
    }

    @DisplayName("F16: auraMode reduce-motion frozen > data-saver calm > full")
    @Test
    fun f16_auraMode_wires() {
        assertEquals(AuraMode.FROZEN, auraMode(reduceMotion = true, dataSaver = false))
        assertEquals(AuraMode.FROZEN, auraMode(reduceMotion = true, dataSaver = true))
        assertEquals(AuraMode.CALM, auraMode(reduceMotion = false, dataSaver = true))
        assertEquals(AuraMode.FULL, auraMode(reduceMotion = false, dataSaver = false))
        assertEquals("frozen", auraMode(true, false).wire)
        assertEquals("calm", auraMode(false, true).wire)
        assertEquals("full", auraMode(false, false).wire)
    }

    @DisplayName("F16: auraLayers has exactly 3 gradient layers with exact colors and normalized coords")
    @Test
    fun f16_auraLayers_exact() {
        val layers = auraLayers(palette)
        assertEquals(3, layers.size)
        assertEquals(
            AuraLayerSpec(
                colors = listOf("rgba(14,11,33,0.9)", "rgba(91,75,196,0.25)", "rgba(0,0,0,0)"),
                start = 0.2 to 0.0,
                end = 0.8 to 1.0,
            ),
            layers[0],
        )
        assertEquals(
            AuraLayerSpec(
                colors = listOf("rgba(0,0,0,0)", "rgba(139,124,246,0.22)", "rgba(0,0,0,0)"),
                start = 1.0 to 0.1,
                end = 0.0 to 0.9,
            ),
            layers[1],
        )
        assertEquals(
            AuraLayerSpec(
                colors = listOf("rgba(0,0,0,0)", "rgba(137,121,246,0.16)"),
                start = 0.5 to 0.55,
                end = 0.5 to 1.0,
            ),
            layers[2],
        )
    }

    @DisplayName("F16: aura cycle/phase/calm scale and frozen static opacities")
    @Test
    fun f16_auraTiming_andAlphas() {
        val fast = auraMotion(1.0)
        val slow = auraMotion(0.0)
        assertEquals(2100, auraCycleMs(fast, AuraMode.FULL))
        assertEquals(4200, auraCycleMs(fast, AuraMode.CALM))
        assertEquals(2100, auraCycleMs(fast, AuraMode.FROZEN))
        assertEquals(5200, auraCycleMs(slow, AuraMode.FULL))
        assertEquals(700.0, auraPhaseMs(fast, AuraMode.FULL), 1e-12)
        assertEquals(1400.0, auraPhaseMs(fast, AuraMode.CALM), 1e-12)
        // TS Math.round((pulseMs * scale) / 3): 5200 / 3 → 1733, not 1733.33…
        assertEquals(1733.0, auraPhaseMs(slow, AuraMode.FULL), 1e-12)
        assertEquals(1217.0, auraPhaseMs(auraMotion(0.5), AuraMode.FULL), 1e-12)

        assertEquals(listOf(0.5, 0.2, 0.8), auraLayerAlphas(12345.0, fast, AuraMode.FROZEN))
        // At t=0 energy 1: layers 1 and 2 are at 2/3 progress (cosine ease 0.75)
        val atZero = auraLayerAlphas(0.0, fast, AuraMode.FULL)
        assertEquals(0.14, atZero[0], 1e-9)
        assertEquals(0.29, atZero[1], 1e-9)
        assertEquals(0.29, atZero[2], 1e-9)
        // Calm mode at t=0 has the same phase fraction but double the cycle
        val calm = auraLayerAlphas(0.0, fast, AuraMode.CALM)
        assertEquals(0.14, calm[0], 1e-9)
        assertEquals(0.29, calm[1], 1e-9)
        assertEquals(0.29, calm[2], 1e-9)
        // Peak at half-cycle reaches maxGlow for layer 0
        assertEquals(0.34, auraLayerAlphas(1050.0, fast, AuraMode.FULL)[0], 1e-9)
        // Slow energy max glow 0.22
        assertEquals(0.22, auraLayerAlphas(2600.0, slow, AuraMode.FULL)[0], 1e-9)
        // Layers LAG by phase * i (TS delayed loops): at t=350 layer 2 is the
        // delayed previous-cycle peak while layers 0/1 are at cosine ease 0.25.
        val delayed = auraLayerAlphas(350.0, fast, AuraMode.FULL)
        assertEquals(0.19, delayed[0], 1e-9)
        assertEquals(0.19, delayed[1], 1e-9)
        assertEquals(0.34, delayed[2], 1e-9)
    }

    @DisplayName("F27: parallax drift clamp(scrollY*0.15, ±20) and gate truth table")
    @Test
    fun f27_parallaxMath_andGate() {
        assertEquals(0.15, ParallaxSpec.FACTOR, 0.0)
        assertEquals(20.0, ParallaxSpec.CAP_PX, 0.0)
        assertEquals(15, ParallaxSpec.ITEM_VISIBLE_PERCENT_THRESHOLD)
        assertEquals(0.0, parallaxOffset(0.0), 0.0)
        assertEquals(15.0, parallaxOffset(100.0), 1e-12)
        assertEquals(-15.0, parallaxOffset(-100.0), 1e-12)
        assertEquals(20.0, parallaxOffset(1000.0), 1e-12)
        assertEquals(-20.0, parallaxOffset(-1000.0), 1e-12)
        assertEquals(19.5, parallaxOffset(130.0), 1e-12)
        assertEquals(-19.5, parallaxOffset(-130.0), 1e-12)

        for (visible in listOf(false, true)) {
            for (reduceMotion in listOf(false, true)) {
                for (dataSaver in listOf(false, true)) {
                    val expected = visible && !reduceMotion && !dataSaver
                    assertEquals(expected, parallaxMode(reduceMotion, dataSaver, visible))
                }
            }
        }
        assertTrue(parallaxMode(false, false, true))
        assertFalse(parallaxMode(true, false, true))
        assertFalse(parallaxMode(false, true, true))
        assertFalse(parallaxMode(false, false, false))
    }
}
