package com.tsf.music.feature.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.OutlineText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts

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

private val PremiumHeroTitleStyle = TextStyle(
    fontFamily = PulseFonts.display,
    fontWeight = FontWeight.W400,
    fontSize = 52.sp,
    lineHeight = 54.sp,
    letterSpacing = (-0.5).sp,
)

private val PremiumFeatureStyle = TextStyle(
    fontFamily = PulseFonts.archivo,
    fontWeight = FontWeight.SemiBold,
    fontSize = 14.sp,
)

private val PremiumFineStyle = TextStyle(
    fontFamily = PulseFonts.spaceMono,
    fontWeight = FontWeight.W400,
    fontSize = 9.sp,
    lineHeight = 15.sp,
    letterSpacing = 0.6.sp,
)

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
                .verticalScroll(rememberScrollState()),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Brutal(
                    onClick = onBack,
                    shadow = 0.dp,
                    pressOffset = 1.dp,
                    modifier = Modifier.size(38.dp).testTag("premium-back"),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(PulseColors.paper)
                            .border(2.dp, PulseColors.ink),
                        contentAlignment = Alignment.Center,
                    ) {
                        MonoText("←", color = PulseColors.ink, size = 16.sp)
                    }
                }
            }

            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                Column(modifier = Modifier.fillMaxWidth().testTag("premium-hero")) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(18.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(7.dp).background(PulseColors.orange))
                            Spacer(Modifier.size(10.dp))
                            MonoText(
                                "THE SUBSCRIPTION DESK",
                                color = PulseColors.ink60,
                                bold = true,
                                size = 9.5.sp,
                                letterSpacing = 1.8.sp,
                            )
                        }
                        Spacer(Modifier.size(10.dp))
                        OutlineText("PREMIUM", outline = 1.8.dp, style = PremiumHeroTitleStyle)
                        Spacer(Modifier.size(12.dp))
                        MonoText(
                            PREMIUM_HONEST_COPY,
                            modifier = Modifier
                                .widthIn(max = 320.dp)
                                .fillMaxWidth()
                                .testTag("premium-copy"),
                            color = PulseColors.ink60,
                            size = 11.sp,
                            letterSpacing = 0.4.sp,
                        )
                    }
                    Box(Modifier.fillMaxWidth().height(2.dp).background(PulseColors.ink))
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(top = 6.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MonoText(
                        "INCLUDED IN TSF MUSIC",
                        color = PulseColors.ink60,
                        bold = true,
                        size = 9.5.sp,
                        letterSpacing = 2.2.sp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Box(
                        modifier = Modifier
                            .testTag("premium-sec-rule")
                            .weight(1f)
                            .height(2.dp)
                            .background(PulseColors.ink),
                    )
                }

                PREMIUM_FEATURES.forEachIndexed { index, feature ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp)
                            .testTag("premium-feature-$index"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .testTag("premium-check-$index")
                                .size(20.dp)
                                .background(PulseColors.acid)
                                .border(1.5.dp, PulseColors.ink),
                            contentAlignment = Alignment.Center,
                        ) {
                            MonoText("✓", color = PulseColors.ink, bold = true, size = 14.sp)
                        }
                        Spacer(Modifier.size(12.dp))
                        androidx.compose.material3.Text(
                            feature,
                            style = PremiumFeatureStyle,
                            color = PulseColors.ink,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Box(modifier = Modifier.fillMaxWidth().padding(top = 14.dp)) {
                    Brutal(
                        onClick = onGetPremium,
                        onInk = true,
                        modifier = Modifier.fillMaxWidth().testTag("premium-cta"),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(PulseColors.ink)
                                .padding(vertical = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            MonoText(
                                PREMIUM_GET_COPY,
                                color = PulseColors.acid,
                                bold = true,
                                size = 11.5.sp,
                                letterSpacing = 2.sp,
                            )
                        }
                    }
                }

                Box(modifier = Modifier.padding(top = 2.dp)) {
                    androidx.compose.material3.Text(
                        "TERMS APPLY. TSF MUSIC STREAMS VIA PUBLIC CATALOGS AND PERSONALIZES ENTIRELY ON YOUR DEVICE.",
                        modifier = Modifier.testTag("premium-fine"),
                        style = PremiumFineStyle,
                        color = PulseColors.ink40,
                    )
                }

                Brutal(
                    onClick = onSeeYourSound,
                    shadow = 3.dp,
                    modifier = Modifier.testTag("premium-sound"),
                ) {
                    Row(
                        modifier = Modifier
                            .background(PulseColors.paper)
                            .border(1.5.dp, PulseColors.ink)
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MonoText("◉", color = PulseColors.ink, size = 16.sp)
                        MonoText(
                            PREMIUM_SEE_SOUND,
                            color = PulseColors.ink,
                            bold = true,
                            size = 10.sp,
                            letterSpacing = 1.sp,
                        )
                    }
                }
            }
            Spacer(Modifier.height(170.dp))
        }
    }
}
