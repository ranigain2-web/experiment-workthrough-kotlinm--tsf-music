package com.tsf.music.feature.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tsf.music.core.designsystem.BrutalSpec
import com.tsf.music.core.designsystem.Kicker
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseTokens
import com.tsf.music.core.designsystem.PulseTypeStyles
import com.tsf.music.core.designsystem.hardShadow

/** Square PULSE card: paper2 fill, 2px ink border, 4px hard ink78 shadow, zero radius. */
@Composable
fun AiCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .hardShadow(BrutalSpec.DEFAULT_SHADOW_DP.dp)
            .background(PulseColors.paper2)
            .border(PulseTokens.BORDER_HARD.dp, PulseColors.ink)
            .padding(PulseTokens.SPACING_LG.dp),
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

/** The acid-on 8px switch pill from the PULSE control rows. */
@Composable
fun AiSwitch(on: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(40.dp, 20.dp)
            .background(if (on) PulseColors.acid else PulseColors.paperDeep)
            .border(2.dp, PulseColors.ink),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .size(16.dp)
                .padding(2.dp)
                .background(if (on) PulseColors.ink else PulseColors.ink40),
        )
    }
}

/** Weight meter: orange bar over ink16 track, min 6% so evidence never vanishes. */
@Composable
fun AiWeightBar(fraction: Float, modifier: Modifier = Modifier) {
    val clipped = fraction.coerceIn(0.06f, 1f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(12.dp)
            .background(PulseColors.ink16)
            .border(1.dp, PulseColors.ink16),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(clipped)
                .height(12.dp)
                .background(PulseColors.orange),
        )
    }
}

/** Headline body line that keeps PULSE typography centralised. */
@Composable
fun AiBody(text: String, modifier: Modifier = Modifier) {
    Text(text = text, modifier = modifier, style = PulseTypeStyles.body, color = PulseColors.ink)
}
