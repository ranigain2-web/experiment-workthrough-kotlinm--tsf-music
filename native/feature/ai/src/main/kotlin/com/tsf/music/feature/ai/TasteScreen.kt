package com.tsf.music.feature.ai

import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseTokens
import com.tsf.music.core.designsystem.PulseTypeStyles
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.topArtists
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Callbacks only — the app owns effects/navigation; no hidden DI or test doubles. */
data class TasteActions(
    val onBack: () -> Unit,
    val onShareDna: () -> Unit,
    /** Awaited inside the blend button's busy guard so duplicate taps are ignored. */
    val onCreateBlend: suspend (String) -> Unit,
    val onExport: () -> Unit,
    val onToggleRecommendations: () -> Unit,
    val onToggleDataSaver: () -> Unit,
    val onBoostArtist: (String) -> Unit,
    val onMuteArtist: (String, Boolean) -> Unit,
    val onReset: () -> Unit,
    /** Awaited boost/mute seams; sync callers keep using the callbacks above. */
    val onBoostArtistAsync: suspend (String) -> Unit = { onBoostArtist(it) },
    val onMuteArtistAsync: suspend (String, Boolean) -> Unit = { name, muted ->
        onMuteArtist(name, muted)
    },
    /** Awaited control/export seams; sync callers keep using the callbacks above. */
    val onExportAsync: suspend () -> Unit = { onExport() },
    val onToggleRecommendationsAsync: suspend () -> Unit = { onToggleRecommendations() },
    val onToggleDataSaverAsync: suspend () -> Unit = { onToggleDataSaver() },
    val onResetAsync: suspend () -> Unit = { onReset() },
)

/** JS `Math.round(epsilon * 100)` — finite or honest 0 on corrupt input. */
internal fun explorationPercent(epsilon: Double): Int =
    if (epsilon.isFinite()) (epsilon * 100.0).roundToInt() else 0

private val DAYPART_LABELS = listOf(
    "morning" to "Morning",
    "afternoon" to "Afternoon",
    "evening" to "Evening",
    "night" to "Night",
    "lateNight" to "Late night",
)

/**
 * F22 — the transparency surface. Every visible line comes from the profile
 * or a closed reason vocabulary; no social proof, no fabricated counts.
 */
@Composable
fun TasteScreen(
    profile: TasteProfile,
    actions: TasteActions,
    recommendationsOff: Boolean = false,
    dataSaver: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var pastedCode by remember { mutableStateOf("") }
    var blending by remember { mutableStateOf(false) }
    var actionBusy by remember { mutableStateOf(false) }
    var resetPrompt by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val startAction: (suspend () -> Unit) -> Unit = { action ->
        actionBusy = true
        scope.launch {
            try {
                tasteActionSafely(action)
            } finally {
                actionBusy = false
            }
        }
    }
    val createBlend: () -> Unit = {
        if (!blending && pastedCode.isNotBlank()) {
            val submitted = pastedCode
            blending = true
            scope.launch {
                try {
                    actions.onCreateBlend(submitted)
                } finally {
                    blending = false
                }
            }
        }
    }
    AiResponsive { windowClass, columns ->
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(PulseColors.paper)
                .verticalScroll(rememberScrollState())
                .padding(PulseTokens.SPACING_LG.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Brutal(
                    onClick = actions.onBack,
                    shadow = 0.dp,
                    modifier = Modifier.testTag("taste-back").size(38.dp),
                ) {
                    Text("←", color = PulseColors.ink, style = PulseTypeStyles.headline)
                }
                Spacer(Modifier.size(PulseTokens.SPACING_MD.dp))
                Text("Taste DNA", style = PulseTypeStyles.headline, color = PulseColors.ink)
            }

            if (windowClass == AiWindowSizeClass.EXPANDED) {
                Row(horizontalArrangement = Arrangement.spacedBy(PulseTokens.SPACING_LG.dp)) {
                    Box(Modifier.weight(1f)) {
                        BlendCard(pastedCode, { pastedCode = it }, blending, actions.onShareDna, createBlend)
                    }
                    Box(Modifier.weight(1f)) { GlanceCard(profile) }
                }
            } else {
                BlendCard(pastedCode, { pastedCode = it }, blending, actions.onShareDna, createBlend)
                GlanceCard(profile)
            }

            AiSection("Artists")
            val artists = topArtists(profile, System.currentTimeMillis(), 8)
            if (artists.isEmpty()) {
                AiBody("Play a few songs — the model builds itself from your listens.")
            } else {
                val peak = artists.maxOf { it.w }.coerceAtLeast(0.001)
                artists.forEach { artist ->
                    val muted = artist.artist in profile.corrections.mutedArtists
                    ArtistRow(
                        name = artist.artist,
                        fraction = (artist.w / peak).toFloat(),
                        muted = muted,
                        enabled = !actionBusy,
                        onBoost = {
                            if (!actionBusy) {
                                startAction { actions.onBoostArtistAsync(artist.artist) }
                            }
                        },
                        onMute = {
                            if (!actionBusy) {
                                startAction { actions.onMuteArtistAsync(artist.artist, !muted) }
                            }
                        },
                    )
                }
            }

            val genres = profile.genres.entries
                .filter { !it.key.startsWith("__") }
                .sortedByDescending { it.value.w }
                .take(5)
                .map { it.key to it.value.w }
            val languages = profile.languages.entries
                .sortedByDescending { it.value.w }
                .take(4)
                .map { it.key to it.value.w }
            if (genres.isNotEmpty() || languages.isNotEmpty()) {
                if (genres.isNotEmpty()) {
                    AiSection("Moods & genres")
                    ChunkedGrid(genres, columns) { (name, weight) -> Pill(name, weight) }
                }
                if (languages.isNotEmpty()) {
                    AiSection("Languages")
                    ChunkedGrid(languages, columns) { (name, weight) -> Pill(name, weight) }
                }
            }

            AiSection("Your day, by sound")
            ChunkedGrid(DAYPART_LABELS, columns) { (block, label) ->
                val cell = profile.daypart["$block|weekday"]
                val top = cell?.artistWeights?.entries
                    ?.sortedByDescending { it.value }
                    ?.take(2)
                    ?.map { titleCaseDisplay(it.key) }
                    .orEmpty()
                DaypartCard(label, top, cell?.energyMean, cell?.sessionCount, block)
            }

            AiSection("How TSF AI explains picks")
            reasonLinesForTaste().forEachIndexed { index, line ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .testTag("taste-reason-$index"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(8.dp).background(PulseColors.acid))
                    Spacer(Modifier.size(8.dp))
                    Text("\"$line\"", style = PulseTypeStyles.caption, color = PulseColors.ink)
                }
            }
            AiMeta(
                "Every line is backed by evidence the app actually has. No \"fans also like\" — there are no other fans, and fake social proof is banned.",
            )

            AiSection("Controls")
            ControlRow(
                tag = "taste-disable-recs",
                title = "Disable all recommendations",
                sub = "Classic shuffle + your own music only. Nothing changes until you turn it back on.",
                on = recommendationsOff,
                onClick = { startAction { actions.onToggleRecommendationsAsync() } },
            )
            ControlRow(
                tag = "taste-export",
                title = "Export my data",
                sub = "Full taste profile + listening ledger as JSON — your data, literally.",
                on = null,
                onClick = {
                    scope.launch { tasteActionSafely { actions.onExportAsync() } }
                },
            )
            ControlRow(
                tag = "taste-data-saver",
                title = "Data saver",
                sub = if (dataSaver) {
                    "Streaming at the catalog's native 96/160 kbps. Your mobile data says thanks."
                } else {
                    "Streaming at full 320 kbps. Turn on to use about a third of the data."
                },
                on = dataSaver,
                onClick = { startAction { actions.onToggleDataSaverAsync() } },
            )
            ControlRow(
                tag = "taste-reset",
                title = "Reset taste model",
                sub = "Forgets everything learned. Playlists, likes and downloads stay.",
                on = null,
                onClick = { resetPrompt = true },
            )
            Spacer(Modifier.height(80.dp))
        }
    }
    if (resetPrompt) {
        AlertDialog(
            onDismissRequest = { resetPrompt = false },
            title = {
                Text("Reset taste model?", style = PulseTypeStyles.title, color = PulseColors.ink)
            },
            text = {
                Text(
                    "TSF AI forgets every artist, mood and daypart it learned. Your downloads, playlists and liked songs stay. Onboarding runs again on next launch.",
                    style = PulseTypeStyles.body,
                    color = PulseColors.ink60,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        resetPrompt = false
                        startAction { actions.onResetAsync() }
                    },
                    modifier = Modifier.testTag("taste-reset-confirm"),
                ) {
                    Text("Reset", style = PulseTypeStyles.subhead, color = PulseColors.orange)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { resetPrompt = false },
                    modifier = Modifier.testTag("taste-reset-cancel"),
                ) {
                    Text("Cancel", style = PulseTypeStyles.subhead, color = PulseColors.ink60)
                }
            },
            modifier = Modifier.testTag("taste-reset-dialog"),
            shape = RectangleShape,
            containerColor = PulseColors.paper,
        )
    }
}

@Composable
private fun BlendCard(
    code: String,
    onCodeChange: (String) -> Unit,
    blending: Boolean,
    onShareDna: () -> Unit,
    onCreateBlend: () -> Unit,
) {
    AiCard(Modifier.fillMaxWidth().testTag("taste-blend-card")) {
        Text("Taste DNA Blend", style = PulseTypeStyles.title, color = PulseColors.ink)
        AiBody("Share your DNA code with a friend — the blend is computed on both phones, never on a server")
        Spacer(Modifier.height(PulseTokens.SPACING_MD.dp))
        Brutal(
            onClick = onShareDna,
            modifier = Modifier.fillMaxWidth().testTag("taste-share-dna"),
        ) { Text("SHARE MY DNA CODE", color = PulseColors.ink, style = PulseTypeStyles.monoMeta) }
        Spacer(Modifier.height(PulseTokens.SPACING_MD.dp))
        OutlinedTextField(
            value = code,
            onValueChange = onCodeChange,
            placeholder = { Text("Paste a friend's DNA code") },
            singleLine = false,
            modifier = Modifier.fillMaxWidth().testTag("taste-blend-input"),
        )
        Spacer(Modifier.height(PulseTokens.SPACING_MD.dp))
        Brutal(
            onClick = onCreateBlend,
            modifier = Modifier.fillMaxWidth().testTag("taste-create-blend"),
        ) {
            Text(
                if (blending) "BLENDING…" else "CREATE BLEND PLAYLIST",
                color = PulseColors.ink,
                style = PulseTypeStyles.monoMeta,
            )
        }
    }
}

@Composable
private fun GlanceCard(profile: TasteProfile) {
    AiCard(Modifier.fillMaxWidth().testTag("taste-glance")) {
        Text("What TSF AI believes about you", style = PulseTypeStyles.title, color = PulseColors.ink)
        val epsilon = profile.exploration.epsilon
        val percent = explorationPercent(epsilon)
        AiMeta("${profile.sessionCount} sessions learned · ${profile.artists.size} artists · $percent% exploration")
        Spacer(Modifier.height(PulseTokens.SPACING_SM.dp))
        Row(Modifier.fillMaxWidth().height(14.dp)) {
            Box(Modifier.weight(epsilon.coerceAtLeast(0.08).toFloat()).background(PulseColors.acid))
            Box(Modifier.weight((1 - epsilon).coerceAtLeast(0.08).toFloat()).background(PulseColors.ink16))
        }
        AiMeta("Exploration $percent% — how often the engine risks a fresh find for you")
    }
}

@Composable
private fun ArtistRow(
    name: String,
    fraction: Float,
    muted: Boolean,
    enabled: Boolean,
    onBoost: () -> Unit,
    onMute: () -> Unit,
) {
    AiCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .testTag("taste-artist-$name"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = titleCaseDisplay(name),
                    style = PulseTypeStyles.subhead,
                    color = if (muted) PulseColors.ink40 else PulseColors.ink,
                    maxLines = 1,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (muted) {
                    Spacer(Modifier.size(6.dp))
                    Text(
                        text = "MUTED",
                        style = PulseTypeStyles.monoMeta,
                        color = PulseColors.orange,
                        modifier = Modifier.testTag("taste-muted-$name"),
                    )
                }
            }
            Brutal(
                onClick = onBoost,
                enabled = enabled,
                shadow = 0.dp,
                modifier = Modifier.size(34.dp).testTag("taste-boost-$name"),
            ) {
                Text("+", color = PulseColors.orange, style = PulseTypeStyles.subhead)
            }
            Spacer(Modifier.size(6.dp))
            Brutal(
                onClick = onMute,
                enabled = enabled,
                shadow = 0.dp,
                modifier = Modifier.size(34.dp).testTag("taste-mute-$name"),
            ) {
                Text(if (muted) "◉" else "○", color = if (muted) PulseColors.orange else PulseColors.ink40)
            }
        }
        Spacer(Modifier.height(6.dp))
        AiWeightBar(fraction)
    }
}

@Composable
private fun Pill(name: String, weight: Double) {
    AiCard(Modifier.padding(end = 6.dp, bottom = 6.dp)) {
        Row {
            Text(titleCaseDisplay(name), style = PulseTypeStyles.caption, color = PulseColors.ink)
            Spacer(Modifier.size(6.dp))
            Text(String.format(java.util.Locale.ROOT, "%.1f", weight), style = PulseTypeStyles.monoMeta, color = PulseColors.ink60)
        }
    }
}

@Composable
private fun DaypartCard(
    label: String,
    top: List<String>,
    energy: Double?,
    sessions: Int?,
    block: String,
) {
    AiCard(Modifier.testTag("taste-daypart-$block")) {
        Text(label, style = PulseTypeStyles.subhead, color = PulseColors.ink)
        if (top.isEmpty()) {
            AiMeta("Not learned yet")
        } else {
            AiBody(top.joinToString(" · "))
            AiMeta("energy ${String.format(java.util.Locale.ROOT, "%.2f", energy ?: 0.0)} · ${sessions ?: 0} sessions")
        }
    }
}

@Composable
private fun ControlRow(tag: String, title: String, sub: String, on: Boolean?, onClick: () -> Unit) {
    Brutal(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag(tag)) {
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = PulseTypeStyles.subhead, color = PulseColors.ink, modifier = Modifier.weight(1f))
                if (on != null) AiSwitch(on)
            }
            AiMeta(sub)
        }
    }
}

@Composable
private fun <T> ChunkedGrid(items: List<T>, columns: Int, content: @Composable (T) -> Unit) {
    val perRow = columns.coerceAtLeast(1)
    items.chunked(perRow).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { item -> Box(Modifier.weight(1f)) { content(item) } }
        }
        Spacer(Modifier.height(8.dp))
    }
}
