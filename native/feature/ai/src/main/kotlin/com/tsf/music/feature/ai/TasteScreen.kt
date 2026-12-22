package com.tsf.music.feature.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.designsystem.PulseTokens
import com.tsf.music.core.designsystem.PulseTypeStyles
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.topArtists
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/** Callbacks only — the app owns effects/navigation; no hidden DI or test doubles. */
data class TasteActions(
    val onBack: () -> Unit,
    val onShareDna: () -> Unit,
    /** Awaited inside the blend button's busy guard so duplicate taps are ignored. */
    val onCreateBlend: suspend (String) -> Unit,
    /**
     * Awaited blend seam carrying an explicit success signal. TS clears the pasted
     * code only on the `ok` branch; `true` means a blend was actually created,
     * `false` means an honest failure (the code stays for retry), and `null` means
     * the caller has no signal (legacy seam) so the code is never cleared on a guess.
     * When non-null, this seam replaces [onCreateBlend].
     */
    val onCreateBlendResult: (suspend (String) -> Boolean)? = null,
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
                    // TS `createBlend` catches seam failures and always clears
                    // `blending` in `finally`; cancellation still propagates.
                    val resultSeam = actions.onCreateBlendResult
                    if (resultSeam != null) {
                        // TS clears the pasted code only on the `ok` branch;
                        // honest failure keeps it for retry, and a legacy seam
                        // with no success signal never clears on a guess.
                        if (tasteActionResult { resultSeam(submitted) }) {
                            pastedCode = ""
                        }
                    } else {
                        tasteActionSafely { actions.onCreateBlend(submitted) }
                    }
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
                .background(PulseColors.paper),
        ) {
            Column(modifier = Modifier.fillMaxWidth().testTag("taste-top-bar")) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Brutal(
                        onClick = actions.onBack,
                        shadow = 0.dp,
                        pressOffset = 1.dp,
                        modifier = Modifier.testTag("taste-back").size(26.dp),
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                "←",
                                color = PulseColors.ink,
                                style = PulseTypeStyles.headline.copy(fontSize = 18.sp),
                            )
                        }
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Text(
                            "TASTE DNA",
                            style = TextStyle(
                                fontFamily = PulseFonts.display,
                                fontWeight = FontWeight.W400,
                                fontSize = 16.sp,
                                letterSpacing = 0.2.sp,
                            ),
                            color = PulseColors.ink,
                            modifier = Modifier.testTag("taste-top-label"),
                        )
                    }
                    Spacer(Modifier.size(26.dp))
                }
                Box(Modifier.fillMaxWidth().height(2.dp).background(PulseColors.ink))
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp),
            ) {
                Spacer(Modifier.height(18.dp))

                if (windowClass == AiWindowSizeClass.EXPANDED) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(PulseTokens.SPACING_LG.dp),
                    ) {
                        Box(Modifier.weight(1f)) {
                            BlendCard(pastedCode, { pastedCode = it }, blending, actions.onShareDna, createBlend)
                        }
                        Box(Modifier.weight(1f)) { GlanceCard(profile) }
                    }
                } else {
                    BlendCard(pastedCode, { pastedCode = it }, blending, actions.onShareDna, createBlend)
                    GlanceCard(profile)
                }

                TasteSection("Artists")
                val now = System.currentTimeMillis()
                val mutedKeys = profile.corrections.mutedArtists
                // Ranked top artists stay recommendation-eligible; muted
                // artists remain listed with their MUTED tag so the toggle
                // can un-mute them (#99) instead of disappearing forever.
                val mutedRows = if (mutedKeys.isEmpty()) {
                    emptyList()
                } else {
                    topArtists(
                        profile.copy(
                            corrections = profile.corrections.copy(mutedArtists = mutableListOf()),
                        ),
                        now,
                        profile.artists.size,
                    ).filter { it.artist in mutedKeys }.take(8)
                }
                val artists = topArtists(profile, now, 8) + mutedRows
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
                        TasteSection("Moods & genres")
                        ChunkedGrid(genres, columns) { (name, weight) -> Pill(name, weight) }
                    }
                    if (languages.isNotEmpty()) {
                        TasteSection("Languages")
                        ChunkedGrid(languages, columns) { (name, weight) -> Pill(name, weight) }
                    }
                }

                TasteSection("Your day, by sound")
                ChunkedGrid(DAYPART_LABELS, columns) { (block, label) ->
                    val cell = profile.daypart["$block|weekday"]
                    val top = cell?.artistWeights?.entries
                        ?.sortedByDescending { it.value }
                        ?.take(2)
                        ?.map { titleCaseDisplay(it.key) }
                        .orEmpty()
                    DaypartCard(label, top, cell?.energyMean, cell?.sessionCount, block)
                }

                TasteSection("How TSF AI explains picks")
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

                TasteSection("Controls")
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
                    titleColor = PulseColors.orangeDeep,
                    onClick = { resetPrompt = true },
                )
                Spacer(Modifier.height(170.dp))
            }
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
    AiCard(Modifier.fillMaxWidth().testTag("taste-blend-card"), background = PulseColors.paper) {
        TasteCardTitle("Taste DNA Blend")
        Spacer(Modifier.height(8.dp))
        MonoText(
            "Share your DNA code with a friend — the blend is computed on both phones, never on a server",
            color = PulseColors.ink60,
            size = 10.sp,
            letterSpacing = 0.5.sp,
        )
        Spacer(Modifier.height(10.dp))
        Brutal(
            onClick = onShareDna,
            shadow = 0.dp,
            modifier = Modifier.fillMaxWidth().testTag("taste-share-dna"),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PulseColors.orangeDeep)
                    .border(1.5.dp, PulseColors.ink)
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("SHARE MY DNA CODE", color = PulseColors.ink, style = BlendButtonTextStyle)
            }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = code,
            onValueChange = onCodeChange,
            placeholder = { Text("Paste a friend's DNA code") },
            singleLine = false,
            modifier = Modifier.fillMaxWidth().testTag("taste-blend-input"),
        )
        Spacer(Modifier.height(10.dp))
        Brutal(
            onClick = onCreateBlend,
            shadow = 0.dp,
            modifier = Modifier.fillMaxWidth().testTag("taste-create-blend"),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PulseColors.acid)
                    .border(1.5.dp, PulseColors.ink)
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (blending) "BLENDING…" else "CREATE BLEND PLAYLIST",
                    color = PulseColors.ink,
                    style = BlendButtonTextStyle,
                )
            }
        }
    }
}

@Composable
private fun GlanceCard(profile: TasteProfile) {
    AiCard(Modifier.fillMaxWidth().testTag("taste-glance"), background = PulseColors.paper) {
        TasteCardTitle("What TSF AI believes about you")
        Spacer(Modifier.height(8.dp))
        val epsilon = profile.exploration.epsilon
        val percent = explorationPercent(epsilon)
        val safeEpsilon = if (epsilon.isFinite()) epsilon.coerceIn(0.0, 1.0) else 0.0
        MonoText(
            "${profile.sessionCount} sessions learned · ${profile.artists.size} artists · $percent% exploration",
            color = PulseColors.ink60,
            size = 10.sp,
            letterSpacing = 0.5.sp,
        )
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .testTag("taste-exploration-bar")
                .fillMaxWidth()
                .height(10.dp)
                .background(PulseColors.paper2)
                .border(1.5.dp, PulseColors.ink)
                .padding(1.5.dp),
        ) {
            Row(Modifier.fillMaxWidth().fillMaxHeight()) {
                Box(
                    Modifier
                        .weight(safeEpsilon.coerceAtLeast(0.08).toFloat())
                        .fillMaxHeight()
                        .background(PulseColors.orange),
                )
                Box(
                    Modifier
                        .weight((1 - safeEpsilon).coerceAtLeast(0.08).toFloat())
                        .fillMaxHeight()
                        .background(PulseColors.paper2),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        MonoText(
            "Exploration $percent% — how often the engine risks a fresh find for you",
            color = PulseColors.ink40,
            size = 9.5.sp,
            letterSpacing = 0.6.sp,
        )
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
            .padding(bottom = 8.dp)
            .testTag("taste-artist-$name"),
        background = PulseColors.paper,
        shadow = 0.dp,
        borderWidth = 1.5.dp,
        padding = 0.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = titleCaseDisplay(name),
                        style = PulseTypeStyles.subhead.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.2.sp,
                        ),
                        color = if (muted) PulseColors.ink40 else PulseColors.ink,
                        maxLines = 1,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (muted) {
                        Spacer(Modifier.size(8.dp))
                        Box(
                            modifier = Modifier
                                .testTag("taste-muted-$name")
                                .background(PulseColors.ink)
                                .padding(horizontal = 5.dp, vertical = 2.dp),
                        ) {
                            MonoText(
                                "MUTED",
                                color = PulseColors.paper,
                                size = 8.sp,
                                bold = true,
                                letterSpacing = 1.sp,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                AiWeightBar(fraction, Modifier.testTag("taste-weight-$name"))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Brutal(
                    onClick = onBoost,
                    enabled = enabled,
                    shadow = 0.dp,
                    modifier = Modifier.size(34.dp).testTag("taste-boost-$name"),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(PulseColors.paper)
                            .border(1.5.dp, PulseColors.ink),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("+", color = PulseColors.orange, style = PulseTypeStyles.subhead)
                    }
                }
                Brutal(
                    onClick = onMute,
                    enabled = enabled,
                    shadow = 0.dp,
                    modifier = Modifier.size(34.dp).testTag("taste-mute-$name"),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(PulseColors.paper)
                            .border(1.5.dp, PulseColors.ink),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (muted) "◉" else "○",
                            color = if (muted) PulseColors.orange else PulseColors.ink40,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Pill(name: String, weight: Double) {
    AiCard(
        modifier = Modifier.padding(end = 6.dp, bottom = 6.dp),
        background = PulseColors.paper,
        shadow = 0.dp,
        borderWidth = 1.5.dp,
        padding = 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                titleCaseDisplay(name),
                style = PulseTypeStyles.caption.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.4.sp),
                color = PulseColors.ink,
            )
            Spacer(Modifier.size(6.dp))
            MonoText(
                String.format(Locale.ROOT, "%.1f", weight),
                color = PulseColors.ink40,
                size = 10.sp,
                bold = true,
            )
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
    AiCard(
        modifier = Modifier.testTag("taste-daypart-$block"),
        background = PulseColors.paper2,
        shadow = 0.dp,
        borderWidth = 1.5.dp,
        padding = 12.dp,
    ) {
        MonoText(
            label,
            color = PulseColors.orangeDeep,
            bold = true,
            size = 9.5.sp,
            letterSpacing = 1.4.sp,
        )
        if (top.isEmpty()) {
            Spacer(Modifier.height(4.dp))
            MonoText("Not learned yet", color = PulseColors.ink40, size = 10.5.sp)
        } else {
            Spacer(Modifier.height(4.dp))
            Text(
                top.joinToString(" · "),
                style = PulseTypeStyles.body.copy(fontWeight = FontWeight.Bold),
                color = PulseColors.ink,
            )
            Spacer(Modifier.height(4.dp))
            MonoText(
                "energy ${String.format(Locale.ROOT, "%.2f", energy ?: 0.0)} · ${sessions ?: 0} sessions",
                color = PulseColors.ink40,
                size = 9.5.sp,
                letterSpacing = 0.4.sp,
            )
        }
    }
}

@Composable
private fun ControlRow(
    tag: String,
    title: String,
    sub: String,
    on: Boolean?,
    onClick: () -> Unit,
    titleColor: Color = PulseColors.ink,
) {
    Brutal(
        onClick = onClick,
        shadow = 0.dp,
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag(tag),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(PulseColors.paper)
                .border(1.5.dp, PulseColors.ink)
                .padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title.uppercase(Locale.US),
                    style = PulseTypeStyles.subhead.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.3.sp,
                    ),
                    color = titleColor,
                    modifier = Modifier.weight(1f),
                )
                if (on != null) AiSwitch(on, Modifier.testTag("$tag-switch"))
            }
            Spacer(Modifier.height(3.dp))
            MonoText(sub, color = PulseColors.ink60, size = 10.5.sp, letterSpacing = 0.3.sp)
        }
    }
}

private val BlendButtonTextStyle = TextStyle(
    fontFamily = PulseFonts.spaceMono,
    fontWeight = FontWeight.Bold,
    fontSize = 11.sp,
    letterSpacing = 1.sp,
)

@Composable
private fun TasteSection(text: String) {
    Text(
        text = text.uppercase(Locale.US),
        style = TextStyle(
            fontFamily = PulseFonts.display,
            fontWeight = FontWeight.W400,
            fontSize = 14.sp,
            lineHeight = 17.sp,
        ),
        color = PulseColors.ink,
        modifier = Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun TasteCardTitle(text: String) {
    Text(
        text = text.uppercase(Locale.US),
        style = TextStyle(
            fontFamily = PulseFonts.display,
            fontWeight = FontWeight.W400,
            fontSize = 15.sp,
            lineHeight = 18.sp,
        ),
        color = PulseColors.ink,
    )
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
