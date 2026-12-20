package com.tsf.music.feature.core.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import java.util.Locale

/**
 * Feature-local image rendering seam. The app layer injects Coil (or any
 * bitmap loader) through [LocalPulseImageLoader]; without a loader the
 * Artwork primitive renders its honest hatch/initials fallback.
 */
interface PulseImageLoader {
    @Composable
    fun Render(uri: String, contentDescription: String?, modifier: Modifier)
}

val LocalPulseImageLoader = staticCompositionLocalOf<PulseImageLoader?> { null }

enum class ArtworkShape { SQUARE, CIRCLE }

private const val FALLBACK_BG = "#E3E0D4"

fun artworkInitials(seed: String): String {
    val words = seed.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return ""
    return words.take(2).joinToString("") { it.substring(0, 1).uppercase(Locale.ROOT) }
}

/** PULSE artwork primitive: hard border, zero radius, hatch/initials fallback. */
@Composable
fun Artwork(
    uri: String,
    seed: String,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    shape: ArtworkShape = ArtworkShape.SQUARE,
    bordered: Boolean = true,
    borderColor: Color = PulseColors.ink,
    borderWidth: Dp = 1.5.dp,
    backgroundColor: Color = PulseColors.paper2,
) {
    val clipShape = if (shape == ArtworkShape.CIRCLE) CircleShape else RectangleShape
    val loader = LocalPulseImageLoader.current
    val base = modifier
        .size(size)
        .clip(clipShape)
        .background(backgroundColor)
        .then(
            if (bordered) Modifier.border(borderWidth, borderColor, clipShape) else Modifier,
        )
    if (uri.isNotBlank() && loader != null) {
        loader.Render(uri, seed, base)
        return
    }
    val initials = artworkInitials(seed.ifBlank { uri })
    Box(
        modifier = base
            .drawBehind {
                val stroke = 2.dp.toPx()
                val step = 10.dp.toPx()
                val hatch = PulseColors.ink16
                var x = -size.toPx()
                while (x < this.size.width + size.toPx()) {
                    drawLine(
                        color = hatch,
                        start = Offset(x, 0f),
                        end = Offset(x + this.size.height, this.size.height),
                        strokeWidth = stroke,
                    )
                    x += step
                }
                if (bordered) {
                    drawRect(
                        color = borderColor,
                        style = Stroke(width = borderWidth.toPx()),
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (initials.isNotEmpty()) {
            Text(
                text = initials,
                color = PulseColors.ink60,
                fontFamily = PulseFonts.display,
                fontSize = (size.value * 0.34f).coerceAtLeast(10f).sp,
                fontWeight = FontWeight.Normal,
                textAlign = TextAlign.Center,
            )
        } else {
            Text(
                text = "\u266A",
                color = PulseColors.ink60,
                fontSize = (size.value * 0.34f).coerceAtLeast(10f).sp,
            )
        }
    }
}

/** Compose helper to install an image loader for a subtree. */
@Composable
fun ProvidePulseImageLoader(loader: PulseImageLoader, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPulseImageLoader provides loader, content = content)
}
