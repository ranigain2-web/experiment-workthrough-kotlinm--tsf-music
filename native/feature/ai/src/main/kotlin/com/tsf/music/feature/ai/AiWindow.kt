package com.tsf.music.feature.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
    BoxWithConstraints(modifier = Modifier.fillMaxSize().testTag("ai-responsive")) {
        val width = maxWidth.value
        content(windowSizeClassFor(width), Windowing.browseColumnsFor(width))
    }
}

/**
 * Root [Column] hosted inside [AiResponsive] for screens whose TS layout is a
 * single responsive list (no width-dependent arrangement): live re-measure
 * and fill the window, never letterbox or cap aspect.
 */
@Composable
fun AiResponsiveColumn(
    modifier: Modifier = Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    AiResponsive { _, _ ->
        Column(
            modifier = modifier,
            verticalArrangement = verticalArrangement,
            horizontalAlignment = horizontalAlignment,
            content = content,
        )
    }
}
