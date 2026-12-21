package com.tsf.music.feature.core.components

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tsf.music.core.designsystem.PulseColors

/**
 * Literal constants from `src/components/ScreenSkeleton.tsx` and
 * `src/components/ShelfSkeleton.tsx`.
 *
 * Both skeletons are honest "the app is arriving" placeholders: a
 * deterministic opacity shimmer (no random, no fake text/rows/content).
 * RN `Animated.timing` defaults to `Easing.inOut(Easing.ease)` =
 * `cubic-bezier(0.42, 0, 0.58, 1)`, and `Animated.loop(sequence(a→b, b→a))`
 * is Compose `infiniteRepeatable(..., RepeatMode.Reverse)`.
 */
object SkeletonSpec {
    // ScreenSkeleton
    const val SCREEN_HEAD_HEIGHT_DP = 44
    const val SCREEN_ROW_HEIGHT_DP = 18
    const val SCREEN_HEAD_WIDTH_FRACTION = 0.72f
    const val SCREEN_ROW_COUNT = 4
    const val SCREEN_PADDING_H_DP = 20
    const val SCREEN_PADDING_TOP_DP = 24
    const val SCREEN_GAP_DP = 14
    const val SCREEN_BLOCK_RADIUS_DP = 2
    const val SCREEN_MIN_OPACITY = 0.3f
    const val SCREEN_MAX_OPACITY = 0.75f
    const val SCREEN_LEG_MS = 850

    // ShelfSkeleton
    const val SHELF_ROW_COUNT = 2
    const val SHELF_COLUMN_COUNT = 3
    const val SHELF_BLOCK_DP = 150
    const val SHELF_BORDER_DP = 1.5f
    const val SHELF_PADDING_H_DP = 18
    const val SHELF_GAP_DP = 13
    const val SHELF_MARGIN_BOTTOM_DP = 16
    const val SHELF_MIN_OPACITY = 0.35f
    const val SHELF_MAX_OPACITY = 0.7f
    const val SHELF_LEG_MS = 700

    /** RN `Easing.inOut(Easing.ease)`. */
    val EASING = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

    /** Opacity for a normalized 0..1 pulse leg (TS interpolates min→max). */
    fun opacityAt(progress: Float, min: Float, max: Float): Float =
        min + (max - min) * progress.coerceIn(0f, 1f)
}

@Composable
private fun skeletonPulse(min: Float, max: Float, legMs: Int, label: String): Float {
    val transition = rememberInfiniteTransition(label = label)
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = legMs, easing = SkeletonSpec.EASING),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "$label-progress",
    )
    return SkeletonSpec.opacityAt(progress, min, max)
}

/**
 * WAVE A · A3 lazy-screen fallback: paper-toned 44dp head + four 18dp rows,
 * opacity 0.3↔0.75 over 850ms per leg, radius 2, ink16 fill. No text.
 */
@Composable
fun PulseScreenSkeleton(modifier: Modifier = Modifier) {
    val pulse = skeletonPulse(
        min = SkeletonSpec.SCREEN_MIN_OPACITY,
        max = SkeletonSpec.SCREEN_MAX_OPACITY,
        legMs = SkeletonSpec.SCREEN_LEG_MS,
        label = "screen-skeleton",
    )
    val shape = RoundedCornerShape(SkeletonSpec.SCREEN_BLOCK_RADIUS_DP.dp)
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(PulseColors.paper)
            .padding(
                start = SkeletonSpec.SCREEN_PADDING_H_DP.dp,
                end = SkeletonSpec.SCREEN_PADDING_H_DP.dp,
                top = SkeletonSpec.SCREEN_PADDING_TOP_DP.dp,
            )
            .testTag("lazy-screen-skeleton"),
        verticalArrangement = Arrangement.spacedBy(SkeletonSpec.SCREEN_GAP_DP.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(SkeletonSpec.SCREEN_HEAD_WIDTH_FRACTION)
                .height(SkeletonSpec.SCREEN_HEAD_HEIGHT_DP.dp)
                .graphicsLayer { alpha = pulse }
                .background(PulseColors.ink16, shape)
                .testTag("lazy-screen-skeleton-head"),
        )
        repeat(SkeletonSpec.SCREEN_ROW_COUNT) { index ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(SkeletonSpec.SCREEN_ROW_HEIGHT_DP.dp)
                    .graphicsLayer { alpha = pulse }
                    .background(PulseColors.ink16, shape)
                    .testTag("lazy-screen-skeleton-row-$index"),
            )
        }
    }
}

/**
 * Exact size ignoring incoming parent constraints (RN fixed-width children
 * never shrink; `requiredSize` would center the overflow, so lay out at 0,0).
 */
private fun Modifier.unboundedSquare(size: Dp): Modifier = layout { measurable, _ ->
    val px = size.roundToPx()
    val placeable = measurable.measure(Constraints.fixed(px, px))
    layout(px, px) { placeable.place(0, 0) }
}

/**
 * Home shelf placeholder: 2 rows × 3 bordered 150×150 paper2 blocks,
 * opacity 0.35↔0.7 over 700ms per leg. Blocks keep their exact 150dp width
 * and overflow the row horizontally, matching RN (which never shrinks
 * fixed-width children).
 */
@Composable
fun PulseShelfSkeleton(modifier: Modifier = Modifier) {
    val pulse = skeletonPulse(
        min = SkeletonSpec.SHELF_MIN_OPACITY,
        max = SkeletonSpec.SHELF_MAX_OPACITY,
        legMs = SkeletonSpec.SHELF_LEG_MS,
        label = "shelf-skeleton",
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = SkeletonSpec.SHELF_PADDING_H_DP.dp,
                end = SkeletonSpec.SHELF_PADDING_H_DP.dp,
                bottom = SkeletonSpec.SHELF_MARGIN_BOTTOM_DP.dp,
            )
            .testTag("shelf-skeleton"),
        verticalArrangement = Arrangement.spacedBy(SkeletonSpec.SHELF_GAP_DP.dp),
    ) {
        repeat(SkeletonSpec.SHELF_ROW_COUNT) { rowIndex ->
            Row(
                // RN rows never shrink fixed-width children: let the row
                // measure at its natural 476dp width and overflow the column.
                modifier = Modifier.wrapContentWidth(align = Alignment.Start, unbounded = true),
                horizontalArrangement = Arrangement.spacedBy(SkeletonSpec.SHELF_GAP_DP.dp),
            ) {
                repeat(SkeletonSpec.SHELF_COLUMN_COUNT) { colIndex ->
                    Box(
                        modifier = Modifier
                            .unboundedSquare(SkeletonSpec.SHELF_BLOCK_DP.dp)
                            .graphicsLayer { alpha = pulse }
                            .background(PulseColors.paper2)
                            .border(SkeletonSpec.SHELF_BORDER_DP.dp, PulseColors.ink)
                            .testTag("shelf-skeleton-block-$rowIndex-$colIndex"),
                    )
                }
            }
        }
    }
}
