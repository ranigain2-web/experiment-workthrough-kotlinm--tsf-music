package com.tsf.music.feature.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.Kicker
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseTokens
import com.tsf.music.core.designsystem.PulseTypeStyles
import com.tsf.music.core.mindbeat.GenreExplorer as GenreCfg

/** F26 — the seeded bubble map. Placement is pure; tapping routes to the caller's clean search. */
@Composable
fun GenreExplorerScreen(
    bubbles: List<GenreBubble>,
    onGenreTap: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(PulseColors.paper)
            .padding(PulseTokens.SPACING_LG.dp),
    ) {
        Brutal(onClick = onBack, shadow = 0.dp, modifier = Modifier.size(38.dp).testTag("genre-back")) {
            Text("←", color = PulseColors.ink, style = PulseTypeStyles.headline)
        }
        Spacer(Modifier.size(PulseTokens.SPACING_MD.dp))
        Kicker("GENRE MAP")
        Spacer(Modifier.size(PulseTokens.SPACING_MD.dp))
        Box(
            modifier = Modifier
                .size(GenreCfg.VIEWPORT.dp)
                .background(PulseColors.paper2)
                .testTag("genre-map-viewport"),
        ) {
            bubbles.forEach { bubble ->
                val placed = mapToScreen(bubble, 1.0, 0.0, 0.0, GenreCfg.VIEWPORT.toDouble())
                val opacity = (GenreCfg.BUBBLE_OPACITY_BASE + GenreCfg.BUBBLE_OPACITY_SPAN * bubble.energy)
                    .coerceIn(0.0, 1.0).toFloat()
                Box(
                    modifier = Modifier
                        .offset(x = placed.left.dp, y = placed.top.dp)
                        .size(placed.size.dp)
                        .graphicsLayer { alpha = opacity }
                        .background(bubbleColor(bubble.energy))
                        .clickable { onGenreTap(bubble.genre) }
                        .testTag("genre-${bubble.genre}"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = bubble.genre,
                        color = PulseColors.ink,
                        style = PulseTypeStyles.caption,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private fun bubbleColor(energy: Double) = if (energy >= 0.5) PulseColors.acid else PulseColors.paperDeep
