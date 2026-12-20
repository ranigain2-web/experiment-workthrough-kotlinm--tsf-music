package com.tsf.music.feature.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.Kicker
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseDot
import com.tsf.music.core.designsystem.PulseTokens

/**
 * F9 / FIX-D3 — the AI deep-link is a THIN wrapper. It deliberately does not
 * reference the Wire composable (no top-level import): the caller opens the
 * lazily-loaded Wire through [onOpenWire]. No Wire content is composed here.
 */
@Composable
fun AIScreen(
    onBack: () -> Unit,
    onOpenWire: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(Unit) { onOpenWire() }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(PulseColors.paper)
            .padding(PulseTokens.SPACING_LG.dp),
    ) {
        Brutal(
            onClick = onBack,
            shadow = 0.dp,
            modifier = Modifier.size(38.dp).testTag("ai-back"),
        ) { MonoText("←", color = PulseColors.ink) }
        Spacer(Modifier.size(PulseTokens.SPACING_XL.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            PulseDot()
            Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
            Kicker("OPENING MINDBEAT WIRE")
        }
        Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
        Box(Modifier.testTag("ai-deeplink-status")) {
            MonoText("ON DEVICE · NEVER UPLOADED", color = PulseColors.ink60)
        }
    }
}
