package com.tsf.music.feature.core.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min

/** Pure parallax contract — port of `PARALLAX` in constants.ts. */
object ParallaxSpec {
    const val FACTOR = 0.15
    const val CAP_PX = 20.0
    const val ITEM_VISIBLE_PERCENT_THRESHOLD = 15
}

/** Drift = clamp(scrollY × 0.15, −20, +20). */
fun parallaxOffset(scrollY: Double): Double =
    max(-ParallaxSpec.CAP_PX, min(ParallaxSpec.CAP_PX, scrollY * ParallaxSpec.FACTOR))

/** Gate: visible ∧ ¬reduceMotion ∧ ¬dataSaver. */
fun parallaxMode(reduceMotion: Boolean, dataSaver: Boolean, visible: Boolean): Boolean =
    visible && !reduceMotion && !dataSaver

/**
 * Clipped oversized-art parallax (inner art = size + 2×cap at ±cap offset).
 * Closed gate renders the plain Artwork primitive bit-for-bit.
 */
@Composable
fun ParallaxArtwork(
    uri: String,
    seed: String,
    size: Dp,
    scrollY: Double,
    visible: Boolean,
    reduceMotion: Boolean,
    dataSaver: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!parallaxMode(reduceMotion, dataSaver, visible)) {
        Artwork(uri = uri, seed = seed, size = size, modifier = modifier)
        return
    }
    val drift = parallaxOffset(scrollY)
    Box(modifier = modifier.size(size).clipToBounds()) {
        Box(
            modifier = Modifier
                .requiredSize(size + (ParallaxSpec.CAP_PX * 2).dp)
                .offset(x = (-ParallaxSpec.CAP_PX).dp, y = (-ParallaxSpec.CAP_PX).dp)
                .graphicsLayer { translationY = drift.dp.toPx() },
        ) {
            Artwork(uri = uri, seed = seed, size = size + (ParallaxSpec.CAP_PX * 2).dp)
        }
    }
}
