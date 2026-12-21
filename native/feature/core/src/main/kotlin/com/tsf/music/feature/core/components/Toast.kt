package com.tsf.music.feature.core.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.designsystem.hardShadow
import kotlinx.coroutines.delay

object ToastSpec {
    const val DEFAULT_DURATION_MS = 2200L
    const val HIDE_MS = 220L
    const val BOTTOM_OFFSET_DP = 148
    const val HORIZONTAL_MARGIN_DP = 18
    const val MAX_WIDTH_DP = 340
    const val PADDING_H_DP = 17
    const val PADDING_V_DP = 11
    const val GAP_DP = 10
    const val TEXT_SIZE_SP = 11f
    const val LETTER_SPACING_SP = 0.4f
    const val MAX_LINES = 2
}

data class ToastMessage(
    val id: Long,
    val message: String,
    val icon: String?,
    val durationMs: Long,
)

/** Imperative toast controller (context-style `.show(message, icon?, duration?)`). */
class ToastController {
    var current by mutableStateOf<ToastMessage?>(null)
        private set
    private var nextId = 0L

    fun show(message: String, icon: String? = null, durationMs: Long = ToastSpec.DEFAULT_DURATION_MS) {
        nextId += 1
        current = ToastMessage(nextId, message, icon, durationMs)
    }

    fun hide() {
        current = null
    }
}

private fun iconGlyph(icon: String): String = when {
    icon.contains("heart-outline") -> "\u2661"
    icon.contains("heart") -> "\u2665"
    icon.contains("checkmark") -> "\u2713"
    icon.contains("alert") -> "!"
    icon.contains("remove") -> "\u2296"
    icon.contains("refresh") -> "\u21BB"
    icon.contains("information") -> "i"
    else -> "\u2022"
}

/** Ink pill above the mini-bar, orange hard shadow, auto-dismissing. */
@Composable
fun ToastHost(controller: ToastController, modifier: Modifier = Modifier) {
    val message = controller.current
    LaunchedEffect(message?.id) {
        val shown = controller.current ?: return@LaunchedEffect
        delay(shown.durationMs)
        if (controller.current?.id == shown.id) controller.hide()
    }
    Box(modifier = modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = message != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(
                    start = ToastSpec.HORIZONTAL_MARGIN_DP.dp,
                    end = ToastSpec.HORIZONTAL_MARGIN_DP.dp,
                    bottom = ToastSpec.BOTTOM_OFFSET_DP.dp +
                        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
                ),
        ) {
            val shown = controller.current
            if (shown != null) {
                Row(
                    modifier = Modifier
                        .widthIn(max = ToastSpec.MAX_WIDTH_DP.dp)
                        .hardShadow(offset = 3.dp, color = PulseColors.orange)
                        .background(PulseColors.ink)
                        .padding(horizontal = ToastSpec.PADDING_H_DP.dp, vertical = ToastSpec.PADDING_V_DP.dp)
                        .testTag("pulse-toast"),
                    horizontalArrangement = Arrangement.spacedBy(ToastSpec.GAP_DP.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // TS renders the icon only when `toast.icon` is truthy.
                    if (!shown.icon.isNullOrEmpty()) {
                        Text(
                            text = iconGlyph(shown.icon),
                            modifier = Modifier.testTag("toast-icon"),
                            color = PulseColors.orangeDeep,
                            fontSize = 17.sp,
                            fontFamily = PulseFonts.archivo,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    MonoText(
                        text = shown.message,
                        size = ToastSpec.TEXT_SIZE_SP.sp,
                        color = PulseColors.onInk,
                        bold = true,
                        letterSpacing = ToastSpec.LETTER_SPACING_SP.sp,
                        maxLines = ToastSpec.MAX_LINES,
                    )
                }
            }
        }
    }
}

/** Helper for non-composable call sites that need the default accent icon color. */
val ToastIconColor: Color get() = PulseColors.orangeDeep
