package com.tsf.music.feature.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tsf.music.core.designsystem.BrutalSpec
import com.tsf.music.core.designsystem.Kicker
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseTokens
import com.tsf.music.core.designsystem.PulseTypeStyles
import com.tsf.music.core.designsystem.hardShadow

/**
 * Square PULSE card: default paper2 fill, 2px ink border, 4px hard ink78
 * shadow, zero radius. Screen-specific variants (paper fill, thinner border,
 * no shadow) can override the surface tokens without forking the primitive.
 */
@Composable
fun AiCard(
    modifier: Modifier = Modifier,
    background: Color = PulseColors.paper2,
    shadow: Dp = BrutalSpec.DEFAULT_SHADOW_DP.dp,
    borderWidth: Dp = PulseTokens.BORDER_HARD.dp,
    padding: Dp = PulseTokens.SPACING_LG.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .then(if (shadow.value > 0f) Modifier.hardShadow(shadow) else Modifier)
            .background(background)
            .border(borderWidth, PulseColors.ink)
            .padding(padding),
        content = content,
    )
}

/** Orange-deep mono section eyebrow used across the Wave 6b screens. */
@Composable
fun AiSection(text: String, modifier: Modifier = Modifier) {
    Kicker(text = text, modifier = modifier.padding(top = PulseTokens.SPACING_XL.dp, bottom = PulseTokens.SPACING_SM.dp))
}

/** Deterministic mono meta line. */
@Composable
fun AiMeta(text: String, modifier: Modifier = Modifier) {
    MonoText(text = text, modifier = modifier, color = PulseColors.ink60)
}

/**
 * The 40×22 bordered switch from the PULSE control rows (`TasteScreen.tsx`
 * `switchTrack` / `switchOn` / `switchThumb`): the thumb is always pinned to
 * the right (`alignSelf: 'flex-end'`) and only changes color — ink when off,
 * `accentBright` when on — while the track flips paper2 → acid.
 */
@Composable
fun AiSwitch(on: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .semantics { toggleableState = ToggleableState(on) }
            .size(40.dp, 22.dp)
            .background(if (on) PulseColors.acid else PulseColors.paper2)
            .border(1.5.dp, PulseColors.ink)
            .padding(2.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Box(
            modifier = Modifier
                .size(15.dp)
                .background(if (on) PulseColors.accentBright else PulseColors.ink),
        )
    }
}

/**
 * Weight meter from `TasteScreen.tsx`: acid bar over a bordered paper2 track,
 * min 6% so evidence never vanishes. Non-finite input falls back to the floor.
 */
@Composable
fun AiWeightBar(fraction: Float, modifier: Modifier = Modifier) {
    val clipped = if (fraction.isFinite()) fraction.coerceIn(0.06f, 1f) else 0.06f
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(8.dp)
            .background(PulseColors.paper2)
            .border(1.dp, PulseColors.ink)
            .padding(1.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(clipped)
                .fillMaxHeight()
                .background(PulseColors.acid),
        )
    }
}

/** Headline body line that keeps PULSE typography centralised. */
@Composable
fun AiBody(text: String, modifier: Modifier = Modifier) {
    Text(text = text, modifier = modifier, style = PulseTypeStyles.body, color = PulseColors.ink)
}
