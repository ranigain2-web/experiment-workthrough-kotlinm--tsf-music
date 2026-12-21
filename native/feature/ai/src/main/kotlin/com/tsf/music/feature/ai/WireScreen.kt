package com.tsf.music.feature.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.Kicker
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.OutlineText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseDot
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.designsystem.PulseTokens
import com.tsf.music.core.designsystem.PulseTypeStyles
import com.tsf.music.core.mindbeat.CannedJourney
import com.tsf.music.core.mindbeat.MoodJourney
import com.tsf.music.core.mindbeat.MoodJourneyResult
import com.tsf.music.core.mindbeat.MoodPoint
import com.tsf.music.core.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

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
    /** Real generated rows; empty preserves callers that only summarize the dispatch. */
    val tracks: List<Track> = emptyList(),
)

data class WireSound(
    val streams: Int,
    val minutes: Int,
    val streakDays: Int,
    val skipRate: Double,
    val topArtist: String?,
    val topArtistPlays: Int,
)

/** TS `fmtMinutes`: `0` → `0`, under an hour raw minutes, else `1H 30M`. */
internal fun wireMinutesLabel(minutes: Int): String {
    if (minutes == 0) return "0"
    if (minutes < 60) return minutes.toString()
    val remainder = minutes % 60
    return "${minutes / 60}H" + if (remainder != 0) " ${remainder}M" else ""
}

/** TS `${Math.round(sound.skipRate)}%` — the ledger skipRate is already a share. */
internal fun wireSkipPercent(skipRate: Double): Int =
    if (skipRate.isFinite()) Math.round(skipRate).toInt() else 0

private class ConcertJoinHandle {
    var job: Job? = null
}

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
    onOpenPlayer: () -> Unit = {},
    onToast: (String) -> Unit = {},
    now: () -> Long = { System.currentTimeMillis() },
    playQueue: suspend (List<Track>, Int) -> Int = { _, _ -> 0 },
    isBrainDisabled: suspend () -> Boolean = { false },
    // No catalog is wired into this library surface by default ⇒ honest
    // empty result (the screen toasts "cannot fill this journey yet").
    onMoodJourney: suspend (MoodPoint, MoodPoint) -> MoodJourneyResult = { _, _ ->
        MoodJourneyResult(tracks = emptyList(), plan = emptyList(), skippedSlots = emptyList())
    },
    concertDelay: suspend (Long) -> Unit = { millis -> delay(millis) },
    /** Variant-aware run seam; legacy callers keep using [onRun] unchanged. */
    onRunVariant: (String, Int) -> Unit = { text, _ -> onRun(text) },
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val joinHandle = remember { ConcertJoinHandle() }
    var concertCode by remember { mutableStateOf("") }
    var concertBusy by remember { mutableStateOf(false) }
    var journeyBusy by remember { mutableStateOf<String?>(null) }
    var variant by remember { mutableStateOf(0) }
    // TS `run()` calls `setVariant(v)` only after a non-empty result lands; a
    // failed run (or one still in flight) must not advance the regeneration
    // counter. Hold the requested variant until the caller delivers a result.
    var pendingVariant by remember { mutableStateOf<Int?>(null) }
    DisposableEffect(Unit) {
        onDispose { joinHandle.job?.cancel() }
    }

    LaunchedEffect(busy, result) {
        val pending = pendingVariant
        if (!busy && result != null && pending != null) {
            variant = pending
            pendingVariant = null
        }
    }

    val runPrompt: (String, Int) -> Unit = { text, nextVariant ->
        val trimmed = text.trim()
        if (trimmed.isNotEmpty() && !busy) {
            pendingVariant = nextVariant
            onRunVariant(trimmed, nextVariant)
        }
    }
    val sendPrompt: () -> Unit = {
        if (prompt.trim().isEmpty()) {
            onToast(WIRE_EMPTY_PROMPT)
        } else {
            // TS: run(promptField.getValue(), variant + (result ? 1 : 0))
            runPrompt(prompt, variant + if (result != null) 1 else 0)
        }
    }

    val submitConcertJoin: () -> Unit = {
        if (!concertBusy && concertCode.isNotBlank()) {
            val pasted = concertCode
            concertBusy = true
            scope.launch {
                try {
                    when (val decision = prepareConcertJoin(pasted, now())) {
                        ConcertJoinDecision.Invalid -> onToast(WIRE_CONCERT_BAD_CODE)
                        is ConcertJoinDecision.Ready -> {
                            // A second join while one is armed cancels the
                            // first timer before anything new can start
                            // (FIX-B2 — two armed timers would play twice).
                            joinHandle.job?.cancel()
                            joinHandle.job = null
                            concertCode = ""
                            if (concertNeedsSchedule(decision.plan)) {
                                onToast(concertScheduledToast(decision.plan.delayMs))
                                joinHandle.job = scope.launch {
                                    concertDelay(decision.plan.delayMs)
                                    onToast(startConcertRoom(decision.rows, decision.plan.late, playQueue))
                                }
                            } else {
                                // TS calls start() fire-and-forget then clears
                                // concertBusy in finally, so the resolved-count
                                // toast lands asynchronously after the card is idle.
                                scope.launch {
                                    onToast(startConcertRoom(decision.rows, decision.plan.late, playQueue))
                                }
                            }
                        }
                    }
                } finally {
                    concertBusy = false
                }
            }
        }
    }

    AiResponsiveColumn(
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
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { runPrompt(prompt, 0) }),
                modifier = Modifier.weight(1f).testTag("wire-vibe-input"),
            )
            Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
            Brutal(
                onClick = sendPrompt,
                onInk = true,
                enabled = !busy,
                modifier = Modifier.size(46.dp).testTag("wire-send"),
            ) { MonoText("→", color = PulseColors.acid, bold = true) }
        }
        Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
        WIRE_IDEAS.forEachIndexed { index, idea ->
            Brutal(
                onClick = {
                    // TS writes the field then runs the idea (default variant 0).
                    onPromptChange(idea)
                    runPrompt(idea, 0)
                },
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
            val leadTrack = result.tracks.firstOrNull()
            AiCard(Modifier.fillMaxWidth().testTag("wire-dispatch")) {
                Row(
                    modifier = Modifier.fillMaxWidth().testTag("wire-dispatch-header"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(PulseTokens.SPACING_MD.dp),
                ) {
                    AiArtwork(
                        uri = leadTrack?.artwork,
                        seed = leadTrack?.id ?: result.artworkSeed.ifBlank { "ai" },
                        size = 76.dp,
                        modifier = Modifier.testTag("wire-artwork"),
                    )
                    Column(Modifier.weight(1f)) {
                        MonoText(
                            WIRE_DISPATCH_KICKER,
                            color = PulseColors.orange,
                            bold = true,
                            size = 8.5.sp,
                            letterSpacing = 1.6.sp,
                        )
                        Spacer(Modifier.size(4.dp))
                        Text(
                            result.name.uppercase(Locale.US),
                            style = PulseTypeStyles.title,
                            color = PulseColors.ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val shownCount = if (result.tracks.isNotEmpty()) result.tracks.size else result.trackCount
                        MonoText("$shownCount of 25 tracks", color = PulseColors.ink40, size = 9.5.sp)
                    }
                    Brutal(
                        onClick = onPlay,
                        onInk = true,
                        modifier = Modifier.size(46.dp).background(PulseColors.ink).testTag("wire-play"),
                    ) {
                        MonoText("▶", color = PulseColors.acid, bold = true)
                    }
                }
                Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
                MonoText(result.description, color = PulseColors.ink60)
                Spacer(Modifier.size(PulseTokens.SPACING_MD.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().testTag("wire-dispatch-actions"),
                    horizontalArrangement = Arrangement.spacedBy(PulseTokens.SPACING_SM.dp),
                ) {
                    Brutal(onClick = onShuffle, shadow = 2.dp, modifier = Modifier.weight(1f).testTag("wire-shuffle")) {
                        MonoText("SHUFFLE ▸", color = PulseColors.ink, bold = true)
                    }
                    Brutal(onClick = onSave, shadow = 2.dp, modifier = Modifier.weight(1f).testTag("wire-save")) {
                        MonoText("SAVE TO CRATES", color = PulseColors.ink, bold = true)
                    }
                }
            }
            result.tracks.forEachIndexed { index, track ->
                WireTrackRow(
                    track = track,
                    index = index,
                    onPress = {
                        // TS invokes playQueue without awaiting and navigates
                        // immediately, so the row tap never waits on playback.
                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            enqueueDispatch(playQueue, result.tracks, index)
                        }
                        onOpenPlayer()
                    },
                )
            }
        }

        Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
        ConcertImportCard(
            code = concertCode,
            onCodeChange = { concertCode = it },
            busy = concertBusy,
            onJoin = submitConcertJoin,
        )

        Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
        MoodJourneyCard(
            busyLabel = journeyBusy,
            onPress = { journey ->
                if (journeyBusy == null) {
                    journeyBusy = journey.label
                    scope.launch {
                        try {
                            // The kill switch is awaited FRESH on every press
                            // (never a mount-time snapshot) inside runMoodJourney.
                            onToast(
                                runMoodJourney(
                                    from = journey.from,
                                    to = journey.to,
                                    isDisabled = isBrainDisabled,
                                    loadJourney = onMoodJourney,
                                    playQueue = playQueue,
                                ),
                            )
                        } finally {
                            journeyBusy = null
                        }
                    }
                }
            },
        )

        Spacer(Modifier.size(PulseTokens.SPACING_XL.dp))
        Brutal(onClick = onOpenStats, modifier = Modifier.fillMaxWidth().testTag("wire-sound")) {
            Column(Modifier.fillMaxWidth().padding(8.dp)) {
                Row {
                    MonoText("YOUR SOUND", color = PulseColors.ink, bold = true, modifier = Modifier.weight(1f))
                    MonoText(
                        if (sound?.streams?.let { it != 0 } == true) "${sound.streams} STREAMS" else "LEDGER WARMING UP",
                        color = PulseColors.ink,
                        bold = true,
                    )
                }
                Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
                Row(Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        MonoText(
                            wireMinutesLabel(sound?.minutes ?: 0),
                            color = PulseColors.ink,
                            bold = true,
                            modifier = Modifier.testTag("wire-sound-minutes"),
                        )
                        MonoText("MINUTES", color = PulseColors.ink40, bold = true, size = 8.5.sp)
                    }
                    Column(Modifier.weight(1f)) {
                        MonoText(
                            sound?.streakDays?.let { "${it}D" } ?: "0D",
                            color = PulseColors.ink,
                            bold = true,
                            modifier = Modifier.testTag("wire-sound-streak"),
                        )
                        MonoText("STREAK", color = PulseColors.ink40, bold = true, size = 8.5.sp)
                    }
                    Column(Modifier.weight(1f)) {
                        MonoText(
                            sound?.skipRate?.let { "${wireSkipPercent(it)}%" } ?: "0%",
                            color = PulseColors.ink,
                            bold = true,
                            modifier = Modifier.testTag("wire-sound-skip"),
                        )
                        MonoText("SKIP RATE", color = PulseColors.ink40, bold = true, size = 8.5.sp)
                    }
                }
                Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        MonoText(sound?.topArtist ?: "The ledger is listening", color = PulseColors.ink)
                        val plays = sound?.topArtistPlays
                        MonoText(
                            if (plays != null && plays != 0) "$plays plays · full audit inside"
                            else "LEDGER WARMING UP — PLAY SOMETHING TO FILE DATA",
                            color = PulseColors.ink40,
                            size = 9.5.sp,
                            modifier = Modifier.testTag("wire-sound-artist-plays"),
                        )
                    }
                    MonoText("›", color = PulseColors.ink40, bold = true)
                }
            }
        }
        Spacer(Modifier.height(80.dp))
    }
}

/**
 * Pressing a dispatch row calls the caller's `playQueue(rows, startIndex)`
 * seam exactly like TS `onPress={() => playQueue(result.tracks, i, 'ai_playlist')}`.
 * The queued count belongs to the caller's playback state; the dispatch stays
 * visible either way.
 */
private suspend fun enqueueDispatch(
    playQueue: suspend (List<Track>, Int) -> Int,
    rows: List<Track>,
    index: Int,
): Boolean = try {
    // Playback state is caller-owned; the returned queued count is not shown here.
    playQueue(rows, index)
    true
} catch (e: CancellationException) {
    throw e
} catch (_: Throwable) {
    // Navigation already happened; a queue seam failure must not crash the screen.
    false
}

@Composable
private fun WireTrackRow(track: Track, index: Int, onPress: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(PulseColors.paper)
            .clickable(onClick = onPress)
            .testTag("track-row"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 66.dp)
                .padding(horizontal = 18.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AiArtwork(
                uri = track.artwork,
                seed = track.id,
                size = 44.dp,
                modifier = Modifier.testTag("wire-track-art-$index"),
            )
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (track.explicit) {
                        Box(
                            modifier = Modifier.size(14.dp).background(PulseColors.ink),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "E",
                                color = PulseColors.paper,
                                fontFamily = PulseFonts.spaceMono,
                                fontWeight = FontWeight.Bold,
                                fontSize = 9.sp,
                            )
                        }
                    }
                    Text(
                        text = track.title.uppercase(Locale.US),
                        color = PulseColors.ink,
                        fontFamily = PulseFonts.archivo,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.5.sp,
                        letterSpacing = 0.2.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (track.previewOnly) {
                        Box(
                            modifier = Modifier
                                .padding(end = 5.dp)
                                .border(1.dp, PulseColors.ink40)
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                        ) {
                            MonoText(
                                "PREVIEW",
                                color = PulseColors.ink40,
                                size = 8.5.sp,
                                bold = true,
                                letterSpacing = 1.sp,
                            )
                        }
                    }
                    val sub = listOfNotNull(
                        track.artist.takeIf { it.isNotBlank() },
                        track.album?.takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                    MonoText(
                        sub.uppercase(Locale.US),
                        color = PulseColors.ink40,
                        size = 10.sp,
                        letterSpacing = 0.4.sp,
                        maxLines = 1,
                    )
                }
                val reason = track.reason
                if (track.isRecommended && !reason.isNullOrBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Box(
                        modifier = Modifier
                            .background(PulseColors.acid)
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    ) {
                        MonoText(
                            reason.uppercase(Locale.US),
                            color = PulseColors.ink,
                            size = 8.5.sp,
                            bold = true,
                            letterSpacing = 0.8.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(PulseColors.ink16))
    }
}

@Composable
private fun ConcertImportCard(
    code: String,
    onCodeChange: (String) -> Unit,
    busy: Boolean,
    onJoin: () -> Unit,
) {
    AiCard(Modifier.fillMaxWidth().testTag("concert-import-card")) {
        MonoText(WIRE_CONCERT_TITLE, color = PulseColors.ink, bold = true)
        Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
        OutlinedTextField(
            value = code,
            onValueChange = onCodeChange,
            placeholder = { Text(WIRE_CONCERT_PLACEHOLDER) },
            minLines = 2,
            modifier = Modifier.fillMaxWidth().testTag("concert-import-input"),
        )
        Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
        Brutal(
            onClick = onJoin,
            shadow = 2.dp,
            enabled = code.isNotBlank() && !busy,
            modifier = Modifier.fillMaxWidth().testTag("concert-import-btn"),
        ) {
            MonoText(
                if (busy) WIRE_CONCERT_BUSY else WIRE_CONCERT_IDLE,
                color = PulseColors.ink,
                bold = true,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
        Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
        MonoText(WIRE_CONCERT_FOOTER, color = PulseColors.ink40)
    }
}

@Composable
private fun MoodJourneyCard(
    busyLabel: String?,
    onPress: (CannedJourney) -> Unit,
) {
    AiCard(Modifier.fillMaxWidth().testTag("mood-journey-card")) {
        MonoText(WIRE_JOURNEY_TITLE, color = PulseColors.ink, bold = true)
        Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
        MonoText(WIRE_JOURNEY_SUB, color = PulseColors.ink40)
        Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
        MoodJourney.CANNED.forEach { journey ->
            val active = busyLabel == journey.label
            Brutal(
                onClick = { onPress(journey) },
                enabled = busyLabel == null,
                shadow = 2.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
                    .testTag(wireJourneyTag(journey.label)),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MonoText(
                        if (active) WIRE_JOURNEY_BUSY else journey.label,
                        color = PulseColors.ink,
                        bold = true,
                        modifier = Modifier.weight(1f),
                    )
                    MonoText("▸", color = PulseColors.ink40, bold = true)
                }
            }
        }
        Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
        MonoText(WIRE_JOURNEY_FOOTER, color = PulseColors.ink40)
    }
}
