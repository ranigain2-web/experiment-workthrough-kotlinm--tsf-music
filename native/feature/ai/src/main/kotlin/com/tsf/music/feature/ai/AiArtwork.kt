package com.tsf.music.feature.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import java.util.Locale

/**
 * Feature-local bitmap seam for the Wave 6b artwork primitive (mirrors
 * `PulseImageLoader` in `:feature:core` without a cross-feature dependency).
 * The app injects Coil/any bitmap decoder; without a loader the primitive
 * renders its honest diagonal-hatch fallback, never a wrong image.
 */
interface AiImageLoader {
    @Composable
    fun Render(uri: String, seed: String, size: Dp, modifier: Modifier)
}

val LocalAiImageLoader = staticCompositionLocalOf<AiImageLoader?> { null }

/** Install an [AiImageLoader] for this subtree. */
@Composable
fun ProvideAiImageLoader(loader: AiImageLoader, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalAiImageLoader provides loader, content = content)
}

private val AiHatchBackground = Color(0xFFE3E0D4)

/** TS Artwork initials: first letters of the first two alphanumeric words. */
fun aiArtworkInitials(initials: String): String {
    val words = initials
        .replace(Regex("[^A-Za-z0-9 ]"), " ")
        .trim()
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
    if (words.isEmpty()) return ""
    return words.take(2).joinToString("") { it.substring(0, 1).uppercase(Locale.ROOT) }
}

/**
 * PULSE artwork parity (`src/components/Artwork.tsx`): square, zero radius,
 * 1.5dp ink border, paper2 fill. A photo URI renders through [LocalAiImageLoader]
 * when present; otherwise the diagonal-hatch fallback shows the stamp (when
 * supplied) or the music-note glyph.
 */
@Composable
fun AiArtwork(
    uri: String?,
    seed: String,
    size: Dp,
    modifier: Modifier = Modifier,
    initials: String? = null,
    bordered: Boolean = true,
) {
    val loader = LocalAiImageLoader.current
    val stamp = initials?.let(::aiArtworkInitials).orEmpty()
    Box(
        modifier = modifier
            .size(size)
            .background(PulseColors.paper2)
            .then(if (bordered) Modifier.border(1.5.dp, PulseColors.ink) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (!uri.isNullOrBlank() && loader != null) {
            loader.Render(uri, seed, size, Modifier.fillMaxSize())
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(AiHatchBackground)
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
                        fontWeight = FontWeight.Normal,
                        fontSize = (size.value * 0.3f).coerceAtLeast(12f).sp,
                        letterSpacing = 0.5.sp,
                        textAlign = TextAlign.Center,
                    )
                } else {
                    Text(
                        text = "\u266A",
                        color = PulseColors.ink60,
                        fontSize = (size.value * 0.3f).coerceAtLeast(12f).sp,
                    )
                }
            }
        }
    }
}
