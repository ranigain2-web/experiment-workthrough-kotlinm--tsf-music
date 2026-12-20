package com.tsf.music.feature.ai

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.tsf.music.core.designsystem.Windowing

/**
 * WindowSizeClass adaptation for the Wave 6b screens (F12).
 *
 * The authoritative grid math stays in `:core:designsystem.Windowing`
 * (2 columns on phones, 4 at >=720dp); this enum only drives the
 * one-pane/two-pane *arrangement* of a screen. BoxWithConstraints
 * re-measures live on resize — no fixed aspect cap, no letterboxing.
 */
enum class AiWindowSizeClass {
    COMPACT,
    MEDIUM,
    EXPANDED,
}

/** Material-style width breakpoints; invalid/negative widths fall back to COMPACT (G8). */
fun windowSizeClassFor(widthDp: Float): AiWindowSizeClass = when {
    !widthDp.isFinite() || widthDp <= 0f -> AiWindowSizeClass.COMPACT
    widthDp < 600f -> AiWindowSizeClass.COMPACT
    widthDp < 840f -> AiWindowSizeClass.MEDIUM
    else -> AiWindowSizeClass.EXPANDED
}

/**
 * Re-measuring adaptive host. Content receives the current class plus the
 * locked browse-column count; both change when the window is resized.
 */
@Composable
fun AiResponsive(content: @Composable (AiWindowSizeClass, Int) -> Unit) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val width = maxWidth.value
        content(windowSizeClassFor(width), Windowing.browseColumnsFor(width))
    }
}
