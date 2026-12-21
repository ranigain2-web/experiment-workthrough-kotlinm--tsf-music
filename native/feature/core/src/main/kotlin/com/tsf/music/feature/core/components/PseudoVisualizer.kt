package com.tsf.music.feature.core.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.feature.core.player.VisualizerFeatures
import com.tsf.music.feature.core.player.VisualizerSettings
import com.tsf.music.feature.core.player.VisualizerSpec
import com.tsf.music.feature.core.player.barAnimatedTransform
import com.tsf.music.feature.core.player.barDurations
import com.tsf.music.feature.core.player.jsRoundNonNegative
import com.tsf.music.feature.core.player.visualizerState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** RN `Easing.inOut(Easing.quad)`: quadratic ease-in-out. */
private val QuadInOutEasing = Easing { t ->
    if (t < 0.5f) 2f * t * t else 1f - ((-2f * t + 2f) * (-2f * t + 2f)) / 2f
}

/**
 * F11 — PSEUDO-VISUALIZER (the equalizer behind the player art), ported
 * from `src/player/PseudoVisualizer.tsx`.
 *
 * HONESTY: not an audio spectrum analyzer. There is no audio-buffer DSP:
 * the bars breathe to the track's baked energy/valence/tempo row, and
 * with no baked row they fall to the calmest wash. Reduce-motion freezes
 * the frame entirely (no running loops).
 *
 * Motion is transform-only (scaleY + bottom-compensating translateY) on
 * one Animatable per bar with an even stagger that never drifts.
 *
 * Mount isolation (TS lock): this component belongs behind the Player
 * screen artwork only — zero cold-start cost elsewhere.
 */
@Composable
fun PseudoVisualizer(
    features: VisualizerFeatures?,
    modifier: Modifier = Modifier,
    tint: Color? = null,
    height: Dp = 320.dp,
    reduceMotion: Boolean = false,
) {
    val hasBaked = features != null
    val state = remember(features, reduceMotion, hasBaked) {
        visualizerState(
            features,
            0.0,
            VisualizerSettings(reducedMotion = reduceMotion, hasBakedFeatures = hasBaked),
        )
    }
    val values = remember { List(VisualizerSpec.BAR_COUNT) { Animatable(0f) } }

    LaunchedEffect(state) {
        if (state.frozen) {
            values.forEach { it.snapTo(0f) }
            return@LaunchedEffect
        }
        val durations = barDurations(state)
        values.forEachIndexed { index, anim ->
            launch {
                anim.snapTo(0f)
                // Even stagger before the loop so every bar keeps the same
                // period (up+down) and the stagger never drifts.
                val offset = jsRoundNonNegative(state.phases[index] * durations.upMs)
                if (offset > 0) delay(offset.toLong())
                while (true) {
                    anim.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMillis = durations.upMs, easing = QuadInOutEasing),
                    )
                    anim.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(durationMillis = durations.downMs, easing = QuadInOutEasing),
                    )
                }
            }
        }
    }

    val barColor = tint ?: PulseColors.ink
    val amplitudeDp = state.amplitude.coerceAtLeast(0.0).dp

    Box(
        modifier = modifier
            .offset(y = VisualizerSpec.PEEK_BELOW_ART_DP.dp)
            .width(VisualizerSpec.TOTAL_WIDTH_DP.dp)
            .height(height)
            .graphicsLayer { alpha = VisualizerSpec.WRAP_OPACITY.toFloat() }
            .testTag("pseudo-visualizer")
            .semantics { hideFromAccessibility() },
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(VisualizerSpec.BAR_GAP_DP.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            values.forEachIndexed { index, anim ->
                Box(
                    modifier = Modifier
                        .width(VisualizerSpec.BAR_WIDTH_DP.dp)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(
                        modifier = Modifier
                            .width(VisualizerSpec.BAR_WIDTH_DP.dp)
                            .height(amplitudeDp)
                            .clip(RoundedCornerShape(VisualizerSpec.BAR_RADIUS_DP.dp))
                            .background(barColor)
                            .graphicsLayer {
                                val transform = barAnimatedTransform(anim.value.toDouble(), state.amplitude)
                                scaleY = transform.scaleY.toFloat()
                                translationY = transform.translateY.dp.toPx()
                            }
                            .testTag("pseudo-visualizer-bar-$index"),
                    )
                }
            }
        }
    }
}
