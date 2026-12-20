package com.tsf.music.feature.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.Kicker
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.OutlineText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseTokens
import com.tsf.music.core.designsystem.PulseTypeStyles

/** Verbatim bundle from `src/screens/PremiumScreen.tsx` (F28). */
val PREMIUM_FEATURES: List<String> = listOf(
    "Ad-free music, forever",
    "Unlimited skips and replays",
    "Offline downloads for any song",
    "AI playlists, radios and Daily Mixes",
    "Full 320 kbps audio on every track",
)

const val PREMIUM_HONEST_COPY = "EVERYTHING UNLOCKED. NOTHING TO PAY — TSF MUSIC IS FREE."
const val PREMIUM_GET_COPY = "GET PREMIUM ▸"
const val PREMIUM_UNLOCK_TOAST = "PREMIUM — 1 MONTH FREE UNLOCKED"
const val PREMIUM_SEE_SOUND = "SEE YOUR SOUND — THE AUDIT"

/** F28 — the honest subscription desk: nothing to pay, no fabricated paywall. */
@Composable
fun PremiumScreen(
    onBack: () -> Unit,
    onGetPremium: () -> Unit,
    onSeeYourSound: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AiResponsive { _, _ ->
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(PulseColors.paper)
                .verticalScroll(rememberScrollState())
                .padding(PulseTokens.SPACING_LG.dp),
        ) {
            Brutal(
                onClick = onBack,
                shadow = 0.dp,
                modifier = Modifier.size(38.dp).testTag("premium-back"),
            ) { MonoText("←", color = PulseColors.ink) }

            Spacer(Modifier.height(PulseTokens.SPACING_XL.dp))
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).background(PulseColors.orange))
                Spacer(Modifier.size(8.dp))
                MonoText("THE SUBSCRIPTION DESK", color = PulseColors.ink60, bold = true)
            }
            OutlineText("Premium", outline = 1.8.dp, style = PulseTypeStyles.heroDisplay)
            MonoText(
                PREMIUM_HONEST_COPY,
                modifier = Modifier.fillMaxWidth().testTag("premium-copy"),
                color = PulseColors.ink60,
            )

            Spacer(Modifier.height(PulseTokens.SPACING_XL.dp))
            Kicker("INCLUDED IN TSF MUSIC")
            Spacer(Modifier.height(PulseTokens.SPACING_SM.dp))
            PREMIUM_FEATURES.forEachIndexed { index, feature ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
                        .testTag("premium-feature-$index"),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(20.dp).background(PulseColors.acid)) {
                        MonoText("✓", color = PulseColors.ink, bold = true)
                    }
                    Spacer(Modifier.size(PulseTokens.SPACING_MD.dp))
                    MonoText(feature, color = PulseColors.ink, size = PulseTokens.TYPE_BODY.sp)
                }
            }

            Spacer(Modifier.height(PulseTokens.SPACING_XL.dp))
            Brutal(
                onClick = onGetPremium,
                onInk = true,
                modifier = Modifier.fillMaxWidth().testTag("premium-cta"),
            ) {
                MonoText(PREMIUM_GET_COPY, color = PulseColors.acid, bold = true)
            }
            Spacer(Modifier.height(PulseTokens.SPACING_SM.dp))
            MonoText(
                "TERMS APPLY. TSF MUSIC STREAMS VIA PUBLIC CATALOGS AND PERSONALIZES ENTIRELY ON YOUR DEVICE.",
                color = PulseColors.ink40,
            )

            Spacer(Modifier.height(PulseTokens.SPACING_LG.dp))
            Brutal(
                onClick = onSeeYourSound,
                modifier = Modifier.fillMaxWidth().testTag("premium-sound"),
            ) {
                MonoText(PREMIUM_SEE_SOUND, color = PulseColors.ink, bold = true)
            }
            Spacer(Modifier.height(80.dp))
        }
    }
}
