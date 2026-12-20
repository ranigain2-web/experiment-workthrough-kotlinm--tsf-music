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

    /**
     * Share-card artwork render that reports whether the image actually
     * loaded. Production loaders should override this and call [onSettled]
     * with `true` on load or `false` on error; the default delegates to
     * [Render] and never reports, so capture times out to the honest text
     * share instead of shipping a placeholder card.
     */
    @Composable
    fun RenderSettled(
        uri: String,
        contentDescription: String?,
        modifier: Modifier,
        onSettled: (Boolean) -> Unit,
    ) {
        Render(uri, contentDescription, modifier)
    }
}

val LocalPulseImageLoader = staticCompositionLocalOf<PulseImageLoader?> { null }

enum class ArtworkShape { SQUARE, CIRCLE }

private val FALLBACK_BG = Color(0xFFE3E0D4)

/** Word initials, matching TS: strip non-ASCII-alphanumeric, first 2 words. */
fun artworkInitials(seed: String): String {
    val words = seed
        .replace(Regex("[^A-Za-z0-9 ]"), " ")
        .trim()
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
    if (words.isEmpty()) return ""
    return words.take(2).joinToString("") { it.substring(0, 1).uppercase(Locale.ROOT) }
}

/**
 * PULSE artwork primitive: hard border, zero radius, hatch fallback.
 * `initials` renders the artist word stamp; without it (and without a
 * renderable image) the honest music glyph shows — never a guessed image.
 * `liked` renders the orange Liked Songs block with the ink heart.
 */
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
    initials: String? = null,
    liked: Boolean = false,
) {
    val clipShape = if (shape == ArtworkShape.CIRCLE) CircleShape else RectangleShape
    val frame = modifier
        .size(size)
        .clip(clipShape)
        .then(
            if (bordered) Modifier.border(borderWidth, borderColor, clipShape) else Modifier,
        )
    if (liked) {
        Box(
            modifier = frame.background(PulseColors.orange),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "\u2665",
                color = PulseColors.ink,
                fontSize = (size.value * 0.42f).coerceAtLeast(14f).sp,
                textAlign = TextAlign.Center,
            )
        }
        return
    }
    val loader = LocalPulseImageLoader.current
    if (uri.isNotBlank() && loader != null) {
        loader.Render(uri, seed, frame.background(backgroundColor))
        return
    }
    val stamp = if (initials != null) artworkInitials(initials) else ""
    val glyphSize = (size.value * 0.3f).coerceAtLeast(12f).sp
    Box(
        modifier = frame
            .background(FALLBACK_BG)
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
            },
        contentAlignment = Alignment.Center,
    ) {
        if (stamp.isNotEmpty()) {
            Text(
                text = stamp,
                color = PulseColors.ink,
                fontFamily = PulseFonts.display,
                fontSize = glyphSize,
                fontWeight = FontWeight.Normal,
                letterSpacing = 0.5.sp,
                textAlign = TextAlign.Center,
            )
        } else {
            Text(
                text = "\u266A",
                color = PulseColors.ink60,
                fontSize = glyphSize,
            )
        }
    }
}

/** Compose helper to install an image loader for a subtree. */
@Composable
fun ProvidePulseImageLoader(loader: PulseImageLoader, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPulseImageLoader provides loader, content = content)
}
