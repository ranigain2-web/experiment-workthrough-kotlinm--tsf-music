package com.tsf.music.feature.core.theme

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import com.tsf.music.core.designsystem.CssColor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Exact constants from `AURA` in `src/ai/core/constants.ts`. */
object AuraSpec {
    const val SLOW_PULSE_MS = 5200
    const val FAST_PULSE_MS = 2100
    const val MIN_GLOW = 0.14
    const val MAX_GLOW = 0.34
    const val DATA_SAVER_CALMS = true
    const val LAYER_COUNT = 3

    val FROZEN_ALPHAS: List<Double> = listOf(0.5, 0.2, 0.8)
}

data class AuraMotion(
    val pulseMs: Int,
    val minGlow: Double,
    val maxGlow: Double,
)

enum class AuraMode(val wire: String) {
    FULL("full"),
    CALM("calm"),
    FROZEN("frozen"),
}

/** Higher energy ⇒ faster pulse + brighter glow; invalid/null ⇒ calmest wash. */
fun auraMotion(energy: Double?): AuraMotion {
    val e = if (energy != null && energy.isFinite()) max(0.0, min(1.0, energy)) else 0.0
    val span = AuraSpec.SLOW_PULSE_MS - AuraSpec.FAST_PULSE_MS
    return AuraMotion(
        pulseMs = (AuraSpec.SLOW_PULSE_MS - e * span).roundToInt(),
        minGlow = AuraSpec.MIN_GLOW,
        maxGlow = AuraSpec.MIN_GLOW + (AuraSpec.MAX_GLOW - AuraSpec.MIN_GLOW) * (0.4 + 0.6 * e),
    )
}

/** OS reduce-motion freezes; data saver calms to 2× period; else full. */
fun auraMode(reduceMotion: Boolean, dataSaver: Boolean): AuraMode = when {
    reduceMotion -> AuraMode.FROZEN
    dataSaver && AuraSpec.DATA_SAVER_CALMS -> AuraMode.CALM
    else -> AuraMode.FULL
}

/** One gradient layer: exact colors + normalized start/end coordinates. */
data class AuraLayerSpec(
    val colors: List<String>,
    val start: Pair<Double, Double>,
    val end: Pair<Double, Double>,
)

/** Exactly three gradient layers derived from the dynamic palette. */
fun auraLayers(palette: DynamicPalette): List<AuraLayerSpec> = listOf(
    AuraLayerSpec(
        colors = listOf(
            PaletteMath.withAlpha(palette.deep, 0.9),
            PaletteMath.withAlpha(palette.dominant, 0.25),
            "rgba(0,0,0,0)",
        ),
        start = 0.2 to 0.0,
        end = 0.8 to 1.0,
    ),
    AuraLayerSpec(
        colors = listOf(
            "rgba(0,0,0,0)",
            PaletteMath.withAlpha(palette.vibrant, 0.22),
            "rgba(0,0,0,0)",
        ),
        start = 1.0 to 0.1,
        end = 0.0 to 0.9,
    ),
    AuraLayerSpec(
        colors = listOf(
            "rgba(0,0,0,0)",
            PaletteMath.withAlpha(palette.glow, 0.16),
        ),
        start = 0.5 to 0.55,
        end = 0.5 to 1.0,
    ),
)

/** Full pulse period after mode scaling (calm = 2× period). */
fun auraCycleMs(motion: AuraMotion, mode: AuraMode): Int {
    val scale = if (mode == AuraMode.CALM) 2.0 else 1.0
    return (motion.pulseMs * scale).roundToInt()
}

/**
 * Phase offset between consecutive layers: `round(pulseMs * scale / 3)`
 * (same rounded delay the TypeScript native-driver loops use).
 */
fun auraPhaseMs(motion: AuraMotion, mode: AuraMode): Double {
    val scale = if (mode == AuraMode.CALM) 2.0 else 1.0
    return kotlin.math.floor((motion.pulseMs * scale) / 3.0 + 0.5)
}

/**
 * Layer opacities at `elapsedMs` for the live (full/calm) modes: each layer
 * loops 0→1→0 over half the scaled period with cosine ease, lagging behind
 * the previous layer by `phase * i` (TS starts each later loop after that
 * delay; the loop is periodic so elapsed time wraps). Frozen mode returns
 * the static opacities.
 */
fun auraLayerAlphas(elapsedMs: Double, motion: AuraMotion, mode: AuraMode): List<Double> {
    if (mode == AuraMode.FROZEN) return AuraSpec.FROZEN_ALPHAS
    val scale = if (mode == AuraMode.CALM) 2.0 else 1.0
    val cycle = motion.pulseMs * scale
    val half = (motion.pulseMs * scale / 2.0).roundToInt().toDouble().coerceAtLeast(1.0)
    val phase = auraPhaseMs(motion, mode)
    return (0 until AuraSpec.LAYER_COUNT).map { i ->
        val local = elapsedMs - phase * i
        val t = ((local % cycle) + cycle) % cycle
        val progress = if (t < half) t / half else (cycle - t) / half
        val clamped = max(0.0, min(1.0, progress))
        val eased = (1.0 - cos(PI * clamped)) / 2.0
        motion.minGlow + (motion.maxGlow - motion.minGlow) * eased
    }
}

/**
 * The Aura visualizer: three gradient layers whose opacity breathes with
 * energy. Frozen mode composes NO infinite transition (zero loops, static
 * opacities); calm doubles the period.
 */
@Composable
fun AuraVisualizer(
    palette: DynamicPalette,
    energy: Double?,
    reduceMotion: Boolean,
    dataSaver: Boolean,
    modifier: Modifier = Modifier,
) {
    val mode = auraMode(reduceMotion, dataSaver)
    val motion = auraMotion(energy)
    val layers = auraLayers(palette)
    Box(modifier = modifier.testTag("aura-visualizer")) {
        if (mode == AuraMode.FROZEN) {
            AuraLayerStack(layers = layers, alphas = AuraSpec.FROZEN_ALPHAS)
        } else {
            AnimatedAuraLayerStack(layers = layers, motion = motion, mode = mode)
        }
    }
}

@Composable
private fun AnimatedAuraLayerStack(
    layers: List<AuraLayerSpec>,
    motion: AuraMotion,
    mode: AuraMode,
) {
    val cycle = auraCycleMs(motion, mode).coerceAtLeast(1)
    val transition = rememberInfiniteTransition(label = "aura")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = cycle, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "auraPulse",
    )
    AuraLayerStack(
        layers = layers,
        alphas = auraLayerAlphas(progress.toDouble() * cycle, motion, mode),
    )
}

@Composable
private fun AuraLayerStack(
    layers: List<AuraLayerSpec>,
    alphas: List<Double>,
) {
    layers.forEachIndexed { index, layer ->
        val parsed = layer.colors.map { CssColor.parse(it) }
        val applyAlpha = alphas.getOrElse(index) { AuraSpec.MIN_GLOW }.toFloat()
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = applyAlpha }
                .drawBehind {
                    val brush = Brush.linearGradient(
                        colors = parsed,
                        start = Offset(size.width * layer.start.first.toFloat(), size.height * layer.start.second.toFloat()),
                        end = Offset(size.width * layer.end.first.toFloat(), size.height * layer.end.second.toFloat()),
                    )
                    drawRect(brush = brush)
                }
                .testTag("aura-layer-$index"),
        )
    }
}
