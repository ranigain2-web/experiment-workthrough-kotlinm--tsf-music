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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.Kicker
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.OutlineText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseDot
import com.tsf.music.core.designsystem.PulseTokens
import com.tsf.music.core.designsystem.PulseTypeStyles

/** Exact 5-stage pipeline from `src/screens/MindbeatWireScreen.tsx` (F23). */
val WIRE_STAGES: List<String> = listOf(
    "Understanding your vibe",
    "Hunting the catalog",
    "Scoring against your taste",
    "Polishing the sequence",
    "Naming the mix",
)

/** First five suggestions from `src/ai/generator.ts` — the Wire chips. */
val WIRE_IDEAS: List<String> = listOf(
    "Arijit Singh heartbreak hits",
    "Punjabi gym bangers",
    "Lo-fi beats for late night study",
    "90s Bollywood romantic classics",
    "Eminem angry motivation",
)

const val WIRE_HERO_KICKER = "MINDBEAT WIRE SERVICE · ON DEVICE · NEVER UPLOADED"
const val WIRE_DISPATCH_KICKER = "MINDBEAT DISPATCH · GENERATED ON DEVICE"
const val WIRE_EMPTY_PROMPT = "FILE A VIBE FIRST"

enum class WirePhase {
    UNDERSTANDING, HUNTING, SEARCHING, CURATING, SCORING, POLISHING, NARRATING, DONE,
}

/** PHASE_TO_STAGE — pure port; 5 means done. */
fun stageForPhase(phase: WirePhase): Int = when (phase) {
    WirePhase.UNDERSTANDING -> 0
    WirePhase.HUNTING, WirePhase.SEARCHING -> 1
    WirePhase.CURATING, WirePhase.SCORING -> 2
    WirePhase.POLISHING -> 3
    WirePhase.NARRATING -> 4
    WirePhase.DONE -> 5
}

/** What the caller's generator produced — the screen never fabricates a result. */
data class WireResult(
    val name: String,
    val description: String,
    val trackCount: Int,
    val artworkSeed: String,
)

data class WireSound(
    val streams: Int,
    val minutes: Int,
    val streakDays: Int,
    val skipRate: Double,
    val topArtist: String?,
    val topArtistPlays: Int,
)

/** F23 — the dispatch desk. All actions are caller-owned callbacks. */
@Composable
fun WireScreen(
    prompt: String,
    onPromptChange: (String) -> Unit,
    busy: Boolean,
    stage: Int,
    result: WireResult?,
    sound: WireSound?,
    onRun: (String) -> Unit,
    onShuffle: () -> Unit,
    onSave: () -> Unit,
    onPlay: () -> Unit,
    onOpenStats: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(PulseColors.paper)
            .verticalScroll(rememberScrollState())
            .padding(PulseTokens.SPACING_LG.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PulseDot()
            Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
            MonoText(WIRE_HERO_KICKER, color = PulseColors.orangeDeep, bold = true)
        }
        Spacer(Modifier.size(PulseTokens.SPACING_MD.dp))
        Text("File a vibe.", style = PulseTypeStyles.headline, color = PulseColors.ink)
        OutlineText("Get the mix.", style = PulseTypeStyles.heroDisplay)
        Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
        MonoText(
            "The wire desk reads your ledger — every play, skip and save — then files a narrated 25-track dispatch. Computed locally in under 35 ms.",
            color = PulseColors.ink60,
        )

        Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = prompt,
                onValueChange = onPromptChange,
                placeholder = { Text("E.G. PUNJABI GYM BANGERS") },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.weight(1f).testTag("wire-vibe-input"),
            )
            Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
            Brutal(
                onClick = { onRun(prompt) },
                onInk = true,
                enabled = !busy,
                modifier = Modifier.size(46.dp).testTag("wire-send"),
            ) { MonoText("→", color = PulseColors.acid, bold = true) }
        }
        Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
        WIRE_IDEAS.forEachIndexed { index, idea ->
            Brutal(
                onClick = { onRun(idea) },
                shadow = 2.dp,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).testTag("wire-idea-$index"),
            ) { MonoText(idea, color = PulseColors.ink, bold = true) }
        }

        if (busy) {
            Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
            Column(Modifier.fillMaxWidth().background(PulseColors.ink).padding(PulseTokens.SPACING_MD.dp)) {
                WIRE_STAGES.forEachIndexed { index, label ->
                    val done = stage > index
                    val active = stage == index
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("wire-stage-$index"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MonoText(
                            label,
                            color = if (active) PulseColors.acid else if (done) PulseColors.onInk else PulseColors.onInk40,
                            bold = true,
                            modifier = Modifier.weight(1f),
                        )
                        MonoText(
                            (if (done) "✓ " else "") + String.format(java.util.Locale.ROOT, "%02d", index + 1),
                            color = if (active) PulseColors.orange else PulseColors.onInk40,
                            bold = true,
                        )
                    }
                }
            }
        }

        if (result != null && !busy) {
            Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
            AiCard(Modifier.fillMaxWidth().testTag("wire-dispatch")) {
                Row {
                    Box(
                        modifier = Modifier
                            .size(76.dp)
                            .background(if (result.artworkSeed.hashCode() % 2 == 0) PulseColors.acid else PulseColors.paperDeep)
                            .testTag("wire-artwork"),
                    )
                    Spacer(Modifier.size(PulseTokens.SPACING_MD.dp))
                    MonoText(WIRE_DISPATCH_KICKER, color = PulseColors.orange, bold = true)
                }
                Text(result.name, style = PulseTypeStyles.title, color = PulseColors.ink)
                MonoText("${result.trackCount} of 25 tracks", color = PulseColors.ink40)
                Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
                MonoText(result.description, color = PulseColors.ink60)
                Spacer(Modifier.size(PulseTokens.SPACING_MD.dp))
                Row {
                    Brutal(onClick = onPlay, shadow = 2.dp, modifier = Modifier.weight(1f).testTag("wire-play")) {
                        MonoText("▶", color = PulseColors.acid, bold = true)
                    }
                    Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
                    Brutal(onClick = onShuffle, shadow = 2.dp, modifier = Modifier.weight(1f).testTag("wire-shuffle")) {
                        MonoText("SHUFFLE ▸", color = PulseColors.ink, bold = true)
                    }
                    Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
                    Brutal(onClick = onSave, shadow = 2.dp, modifier = Modifier.weight(1f).testTag("wire-save")) {
                        MonoText("SAVE TO CRATES", color = PulseColors.ink, bold = true)
                    }
                }
            }
        }

        Spacer(Modifier.size(PulseTokens.SPACING_XL.dp))
        Brutal(onClick = onOpenStats, modifier = Modifier.fillMaxWidth().testTag("wire-sound")) {
            Column(Modifier.fillMaxWidth().padding(8.dp)) {
                Row {
                    MonoText("YOUR SOUND", color = PulseColors.ink, bold = true, modifier = Modifier.weight(1f))
                    MonoText(
                        if (sound != null && sound.streams > 0) "${sound.streams} STREAMS" else "LEDGER WARMING UP",
                        color = PulseColors.ink,
                        bold = true,
                    )
                }
                Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
                Row {
                    MonoText("${sound?.minutes ?: 0} MINUTES", color = PulseColors.ink60, modifier = Modifier.weight(1f))
                    MonoText("${sound?.streakDays ?: 0}D STREAK", color = PulseColors.ink60, modifier = Modifier.weight(1f))
                    MonoText("${sound?.skipRate?.toInt() ?: 0}% SKIP", color = PulseColors.ink60)
                }
                MonoText(sound?.topArtist ?: "The ledger is listening", color = PulseColors.ink)
            }
        }
        Spacer(Modifier.height(80.dp))
    }
}
