package com.tsf.music.feature.core.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.CssColor
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.designsystem.Windowing
import com.tsf.music.core.designsystem.hardShadow
import com.tsf.music.core.model.AudioCommand
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.components.Artwork
import com.tsf.music.feature.core.components.LocalPulseImageLoader
import com.tsf.music.feature.core.components.EqualizerBars
import com.tsf.music.feature.core.components.PseudoVisualizer
import com.tsf.music.feature.core.components.PulseTrackMenu
import com.tsf.music.feature.core.components.ToastController
import com.tsf.music.feature.core.components.ToastHost
import com.tsf.music.feature.core.components.TrackMenuSpec
import com.tsf.music.feature.core.contracts.LyricsPayload
import com.tsf.music.feature.core.contracts.PulseHapticGenre
import com.tsf.music.feature.core.contracts.PulsePaletteSource
import com.tsf.music.feature.core.contracts.PulsePlaybackEnv
import com.tsf.music.feature.core.contracts.PulsePlayerSettings
import com.tsf.music.feature.core.contracts.PulseRepeatMode
import com.tsf.music.feature.core.contracts.PulseSessionReadout
import com.tsf.music.feature.core.contracts.PulseTrackMenuExtraAction
import com.tsf.music.feature.core.contracts.applyMetaOverride
import com.tsf.music.feature.core.contracts.PulseRadioOutcome
import com.tsf.music.feature.core.contracts.skipNext
import com.tsf.music.feature.core.contracts.skipPrevious
import com.tsf.music.feature.core.contracts.togglePlayback
import com.tsf.music.feature.core.library.MEMORY_TAGS_MAX_NOTE_CHARS
import com.tsf.music.feature.core.library.MemoryTagsService
import com.tsf.music.feature.core.library.attachmentPreviewCount
import com.tsf.music.feature.core.library.memoryDateLabel
import com.tsf.music.feature.core.player.Bookmark
import com.tsf.music.feature.core.player.BookmarkService
import com.tsf.music.feature.core.player.BookmarkSpec
import com.tsf.music.feature.core.player.CrossfadeSpec
import com.tsf.music.feature.core.player.FocusEngine
import com.tsf.music.feature.core.player.FocusModeSpec
import com.tsf.music.feature.core.player.FocusPhase
import com.tsf.music.feature.core.player.FocusState
import com.tsf.music.feature.core.player.LrcLine
import com.tsf.music.feature.core.player.PlaybackRateSpec
import com.tsf.music.feature.core.player.PressVerdict
import com.tsf.music.feature.core.player.QueueVibe
import com.tsf.music.feature.core.player.SingAlong
import com.tsf.music.feature.core.player.SleepTimerEngine
import com.tsf.music.feature.core.player.SleepTimerSpec
import com.tsf.music.feature.core.player.SleepTimerState
import com.tsf.music.feature.core.player.activeLrcIndex
import com.tsf.music.feature.core.player.bookmarkTimeLabel
import com.tsf.music.feature.core.player.clampCrossfadeSeconds
import com.tsf.music.feature.core.player.classifyPress
import com.tsf.music.feature.core.player.contentKeyOf
import com.tsf.music.feature.core.player.isDoubleTap
import com.tsf.music.feature.core.player.nearestAllowedRate
import com.tsf.music.feature.core.player.optimizeQueueByVibe
import com.tsf.music.feature.core.player.parseLrc
import com.tsf.music.feature.core.player.stepWithinBound
import com.tsf.music.feature.core.share.PulseImageShareRequest
import com.tsf.music.feature.core.share.PulseImageShareResult
import com.tsf.music.feature.core.share.PulseShareCardData
import com.tsf.music.feature.core.share.PulseShareHost
import com.tsf.music.feature.core.share.PulseSharePlatform
import com.tsf.music.feature.core.share.ShareCard
import com.tsf.music.feature.core.share.ShareCardSpec
import com.tsf.music.feature.core.share.shareNowPlaying
import com.tsf.music.feature.core.theme.AuraVisualizer
import com.tsf.music.feature.core.theme.DynamicPalette
import com.tsf.music.feature.core.theme.PaletteMath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import java.util.Base64
import java.util.Date
import java.util.Locale

object ConcertSpec {
    const val MAX_TRACKS = 50
    const val CLOCK_DRIFT_MS = 500
    const val SHARE_LEAD_IN_MS = 30_000

    /** Deterministic base64url transport of the queue (version 1). */
    fun encode(tracks: List<Track>, startAt: Long): String? {
        if (tracks.isEmpty() || tracks.size > MAX_TRACKS) return null
        val raw = "v1|$startAt|" + tracks.joinToString(",") { it.id }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray(Charsets.UTF_8))
    }
}

private fun formatTime(ms: Long): String {
    val sec = (ms.coerceAtLeast(0L)) / 1000L
    return "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
}

/** F7 — nearest bookmark dot to a touch x (px) within [hitPx], mirroring
 *  `nearestBookmark` in `src/screens/PlayerScreen.tsx`. Ties pick the last
 *  matching row, matching the TS `d <= bestDist` walk. */
private fun nearestBookmarkAt(
    bookmarks: List<Bookmark>,
    xPx: Float,
    hitPx: Float,
    widthPx: Float,
    durationMs: Long,
): Bookmark? {
    val w = widthPx.coerceAtLeast(1f)
    val dur = durationMs.coerceAtLeast(1L).toDouble()
    var best: Bookmark? = null
    var bestDist = hitPx.toDouble()
    for (bm in bookmarks) {
        val dotX = (bm.positionMs / dur).coerceIn(0.0, 1.0).toFloat() * w
        val d = abs(dotX - xPx).toDouble()
        if (d <= bestDist) {
            bestDist = d
            best = bm
        }
    }
    return best
}

/** F24/F7 Player backdrop contract from `src/screens/PlayerScreen.tsx`
 *  lines 874-893: 14% full-screen artwork wash under a full-height
 *  `[paper, wash@0.55, paper]` gradient at 0 / 0.45 / 1, with one
 *  screen-level AuraVisualizer above it. */
internal object PlayerBackdropSpec {
    const val ART_WASH_ALPHA = 0.14f
    const val GRADIENT_WASH_ALPHA = 0.55
    val GRADIENT_LOCATIONS = listOf(0f, 0.45f, 1f)

    fun gradientColors(wash: String): List<Color> = listOf(
        PulseColors.paper,
        CssColor.parse(PaletteMath.withAlpha(wash, GRADIENT_WASH_ALPHA)),
        PulseColors.paper,
    )

    fun gradientBrush(wash: String): Brush {
        val colors = gradientColors(wash)
        return Brush.verticalGradient(
            *GRADIENT_LOCATIONS.zip(colors) { at, color -> at to color }.toTypedArray(),
        )
    }
}

/** Full-screen artwork wash at 14% through the feature image seam; without
 *  a loader it falls back to the same diagonal hatch as [Artwork]. */
@Composable
private fun PlayerArtWash(uri: String) {
    val loader = LocalPulseImageLoader.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = PlayerBackdropSpec.ART_WASH_ALPHA }
            .testTag("player-wash"),
    ) {
        when {
            uri.isNotBlank() && loader != null -> loader.Render(uri, null, Modifier.fillMaxSize())
            uri.isNotBlank() -> Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val stroke = 2.dp.toPx()
                        val step = 10.dp.toPx()
                        var x = -size.height
                        while (x < size.width) {
                            drawLine(
                                color = PulseColors.ink16,
                                start = Offset(x, 0f),
                                end = Offset(x + size.height, size.height),
                                strokeWidth = stroke,
                            )
                            x += step
                        }
                    },
            )
            else -> Unit
        }
    }
}

/** F24 artwork contract from `src/screens/PlayerScreen.tsx` lines 967-1043:
 *  rotated 58dp acid `TSF/320/KBPS` (or `TSF/96/SAVER`) stamp hanging -14dp
 *  off the top-right of the art card, 28sp/28 display title over a 2dp ink
 *  divider, 40dp like button, and the 640ms double-tap heart burst. */
internal object PlayerArtworkSpec {
    const val STAMP_SIZE_DP = 58
    const val STAMP_OFFSET_DP = 14
    const val STAMP_ROTATION_DEG = 8f
    const val BURST_DURATION_MS = 640
    const val BURST_HEART_SP = 74
    const val TITLE_SIZE_SP = 28
    const val TITLE_LINE_HEIGHT_SP = 28
    const val TITLE_LETTER_SPACING_SP = -0.2f
    const val TITLE_SECTION_MARGIN_TOP_DP = 22
    const val TITLE_SECTION_PADDING_BOTTOM_DP = 14
    const val LIKE_BUTTON_SIZE_DP = 40
    const val BURST_RISE_DP = 46f
}

/** F24 VIBE strip contract from `src/screens/PlayerScreen.tsx` Task 28:
 *  listener-facing labels for the session brain, `VIBE · <label> · E <pct>%`
 *  readout, 20s refresh, and the 8dp dot that turns acid once listens land. */
internal object PlayerVibeSpec {
    const val REFRESH_MS = 20_000L
    const val MARGIN_TOP_DP = 14
    const val PAD_H_DP = 12
    const val PAD_V_DP = 8
    const val GAP_DP = 10
    const val DOT_SIZE_DP = 8
    const val DOT_GAP_DP = 8
    const val BUTTON_PAD_H_DP = 10
    const val BUTTON_PAD_V_DP = 6
    const val LABEL_SIZE_SP = 9f
    const val LABEL_LETTER_SPACING_SP = 1.2f

    val LABELS: Map<String, String> = mapOf(
        "WARMUP" to "WARMING UP",
        "FLOW" to "IN FLOW",
        "PEAK" to "PEAK",
        "WIND_DOWN" to "WINDING DOWN",
        "SKIP_STORM" to "NOT FEELING IT",
        "EXPLORING" to "EXPLORING",
    )

    fun label(vibe: String): String = LABELS[vibe] ?: vibe

    fun energyPercent(energy: Double): Int = (energy * 100.0).roundToInt()

    fun line(readout: PulseSessionReadout): String =
        "VIBE \u00B7 ${label(readout.vibe)} \u00B7 E ${energyPercent(readout.energy)}%"

    fun dotColor(readout: PulseSessionReadout): Color =
        if (readout.listens > 0) PulseColors.acid else PulseColors.ink16
}

/** F24 live-clock cadence from `src/screens/PlayerScreen.tsx`: the focus
 *  countdown ticks every second while armed (`forceFocusTick` 1000ms) and
 *  the sleep label/subtitle every 5s (`forceSleepTick` 5000ms). */
internal object PlayerLiveClockSpec {
    const val FOCUS_REFRESH_MS = 1_000L
    const val SLEEP_REFRESH_MS = 5_000L
}

/** F7/F24 progress gesture surface from `src/screens/PlayerScreen.tsx`
 *  `ProgressBar` + style `barHit` (`:1788`): the 14dp track is wrapped in
 *  `paddingVertical 8` / `marginVertical -4`, so the hit surface is 30dp
 *  tall and overlaps 4dp into its neighbours while consuming only 22dp of
 *  flow height. */
internal object PlayerProgressSpec {
    const val TRACK_HEIGHT_DP = 14
    const val HIT_PADDING_VERTICAL_DP = 8
    const val HIT_MARGIN_VERTICAL_DP = 4
    const val TIMES_MARGIN_TOP_DP = 7
}

/** F24 queue action press feedback: TS Pressable style lowers opacity to
 *  0.6 while pressed (`PlayerScreen.tsx:1353,1380,1427`) and to 0.4 while
 *  SURPRISE ME is busy. */
internal object QueueActionSpec {
    const val PRESSED_ALPHA = 0.6f
    const val BUSY_ALPHA = 0.4f

    fun alpha(enabled: Boolean, pressed: Boolean): Float = when {
        !enabled -> BUSY_ALPHA
        pressed -> PRESSED_ALPHA
        else -> 1f
    }
}

/**
 * PULSE Now Playing: artwork + aura + double-tap like, striped progress
 * with long-press bookmark dots, 66dp ink play control, SingAlong lyrics
 * (synced / 3-line excerpt / honest miss+retry), song story, memory tag
 * editor/list, queue sheet (vibe sort / surprise / concert share / speed /
 * crossfade / sleep / NOW-NEXT), focus mode, and CAST/SHARE/SAVE/FOCUS foot.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(
    env: PulsePlaybackEnv,
    memoryService: MemoryTagsService,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    paletteSource: PulsePaletteSource? = null,
    bookmarks: BookmarkService? = null,
    now: () -> Long = { System.currentTimeMillis() },
    reduceMotion: Boolean = false,
    dataSaver: Boolean = false,
    story: String? = null,
    toast: ToastController? = null,
    onShare: (String) -> Unit = {},
    shareHost: PulseShareHost? = null,
) {
    val scope = rememberCoroutineScope()
    val toastController = toast ?: remember { ToastController() }
    val state by env.controller.state.collectAsState()
    val favorites by env.favorites.collectAsState()
    val loading by env.loading.collectAsState()
    val queue by env.queue.collectAsState()
    val shuffleOn by env.shuffle.collectAsState()
    val repeatMode by env.repeatMode.collectAsState()
    val active = state.currentTrack
    // F5 — the playing card/header/artwork/share show the corrected metadata
    // (display lens only; playback/ledger identity stays provider-native).
    val metaOverrides by env.metaOverrides.collectAsState()
    val shown = remember(active, metaOverrides) {
        active?.let { applyMetaOverride(it, metaOverrides) }
    }

    // F11 — the track's baked/proxy features feed the pseudo-visualizer
    // behind the art. TS effect guard: empty title/artist → null (calm wash).
    val visualizerFeatures = remember(active?.id, env) {
        val track = active
        if (track == null || track.title.isEmpty() || track.artist.isEmpty()) {
            null
        } else {
            try {
                env.visualizerFeatures(track)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                null
            }
        }
    }

    var palette by remember { mutableStateOf(PaletteMath.fallbackPalette("player-none")) }
    var showQueue by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }
    var showFocus by remember { mutableStateOf(false) }
    var smartShuffle by remember { mutableStateOf(false) }
    var autoplay by remember { mutableStateOf(true) }
    var smartVolume by remember { mutableStateOf(true) }
    var reducedHaptics by remember { mutableStateOf(false) }
    var hapticGenre by remember { mutableStateOf(PulseHapticGenre.AUTO) }
    var vibe by remember { mutableStateOf(PulseSessionReadout()) }
    var shifting by remember { mutableStateOf(false) }
    var rate by remember { mutableStateOf(PlaybackRateSpec.DEFAULT_RATE) }
    var xfade by remember { mutableStateOf(CrossfadeSpec.DEFAULT_SECONDS) }
    var lyricPayload by remember { mutableStateOf<LyricsPayload?>(null) }
    var lyricAttempt by remember { mutableIntStateOf(0) }
    var songBookmarks by remember { mutableStateOf<List<Bookmark>>(emptyList()) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubMs by remember { mutableLongStateOf(0L) }
    val latestBookmarks by rememberUpdatedState(songBookmarks)
    var memories by remember { mutableStateOf<List<com.tsf.music.feature.core.library.MemoryTag>>(emptyList()) }
    var memoryOpen by remember { mutableStateOf(false) }
    var tagEditorOpen by remember { mutableStateOf(false) }
    var tagNote by remember { mutableStateOf("") }
    var memoryReload by remember { mutableIntStateOf(0) }
    var lastArtTap by remember { mutableLongStateOf(0L) }
    var burstOn by remember { mutableStateOf(false) }
    var burstFav by remember { mutableStateOf(false) }
    var burstSeq by remember { mutableIntStateOf(0) }
    val burstProgress = remember { Animatable(0f) }
    var surpriseBusy by remember { mutableStateOf(false) }
    var intelOff by remember { mutableStateOf(false) }
    var shareBusy by remember { mutableStateOf(false) }
    var artSettled by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    var radioLoading by remember { mutableStateOf(false) }

    // Default share host: text-only through the legacy onShare callback so
    // the button never regresses below the v4.0.5 text contract. The app
    // layer injects a native capture/share host to ship the card PNG.
    val effectiveShareHost = remember(shareHost, onShare) {
        shareHost ?: object : PulseShareHost {
            override val platform: PulseSharePlatform = PulseSharePlatform.WEB
            override suspend fun captureCard(card: PulseShareCardData): String? = null
            override suspend fun shareImage(request: PulseImageShareRequest): PulseImageShareResult =
                PulseImageShareResult.UNAVAILABLE
            override suspend fun shareText(text: String): Boolean {
                onShare(text)
                return true
            }
        }
    }

    val currentNow by rememberUpdatedState(now)
    val sleepEngine = remember {
        SleepTimerEngine(
            now = { currentNow() },
            onFire = { env.controller.dispatch(AudioCommand.Pause) },
        )
    }
    var sleepState by remember { mutableStateOf(SleepTimerState()) }
    var sleepNow by remember { mutableLongStateOf(currentNow()) }
    val focusEngine = remember {
        FocusEngine(
            now = { currentNow() },
            onPause = { env.controller.dispatch(AudioCommand.Pause) },
        )
    }
    var focusState by remember { mutableStateOf(FocusState()) }
    var focusNow by remember { mutableLongStateOf(currentNow()) }
    var armingFocus by remember { mutableStateOf(false) }

    LaunchedEffect(active?.id, paletteSource) {
        val track = active
        palette = if (track != null && paletteSource != null) {
            try {
                paletteSource.paletteFor(track)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                PaletteMath.fallbackPalette(track.artwork.ifBlank { track.id })
            }
        } else {
            PaletteMath.fallbackPalette(track?.artwork?.ifBlank { track.id } ?: "player-none")
        }
    }

    LaunchedEffect(active?.id, lyricAttempt) {
        val track = active
        if (track == null) {
            lyricPayload = null
            return@LaunchedEffect
        }
        lyricPayload = try {
            env.lyrics.fetch(track)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            LyricsPayload(miss = true)
        }
    }

    LaunchedEffect(active?.id) {
        scrubbing = false
        val track = active
        if (track != null && bookmarks != null) {
            songBookmarks = bookmarks.list(contentKeyOf(track))
        } else {
            songBookmarks = emptyList()
        }
    }

    // Persisted queue-sheet settings hydrate once per player attachment.
    // A failed read falls back to the TS store defaults; cancellation wins.
    LaunchedEffect(env) {
        val loaded = try {
            env.loadPlayerSettings()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            PulsePlayerSettings()
        }
        smartShuffle = loaded.smartShuffle
        autoplay = loaded.autoplay
        smartVolume = loaded.smartVolume
        reducedHaptics = loaded.reducedHaptics
        hapticGenre = loaded.hapticGenre
        rate = nearestAllowedRate(loaded.playbackRate)
        xfade = clampCrossfadeSeconds(loaded.crossfadeSeconds)
    }

    // Engine settings updates (same subscription parity as TS
    // `subscribePlaybackRate`) keep the queue-sheet chips live.
    DisposableEffect(env) {
        val dispose = env.subscribePlaybackSettings { nextRate, nextCrossfade ->
            rate = nearestAllowedRate(nextRate)
            xfade = clampCrossfadeSeconds(nextCrossfade)
        }
        onDispose { dispose() }
    }

    // VIBE readout (Task 28): refreshed on mount, on track change and every
    // 20s so a SKIP_STORM shows up while the screen is open. A failed read
    // keeps the last honest readout; cancellation propagates.
    LaunchedEffect(active?.id, env) {
        suspend fun readVibe(): PulseSessionReadout? = try {
            env.sessionReadout()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            null
        }
        val initial = readVibe()
        if (initial != null) vibe = initial
        while (true) {
            delay(PlayerVibeSpec.REFRESH_MS)
            val next = readVibe()
            if (next != null) vibe = next
        }
    }

    // Wave C · C3 — the kill switch is read whenever the queue sheet opens;
    // SURPRISE ME exists only while intelligence is on.
    LaunchedEffect(showQueue) {
        if (!showQueue) return@LaunchedEffect
        intelOff = try {
            !env.intelligenceEnabled()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            false
        }
    }

    LaunchedEffect(burstSeq) {
        if (burstSeq == 0) return@LaunchedEffect
        burstProgress.snapTo(0f)
        burstProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = PlayerArtworkSpec.BURST_DURATION_MS,
                easing = FastOutSlowInEasing,
            ),
        )
        burstOn = false
    }

    LaunchedEffect(active?.id, memoryReload) {
        val track = active
        if (track != null) {
            memories = memoryService.list(contentKeyOf(track))
        } else {
            memories = emptyList()
        }
    }

    LaunchedEffect(sleepState.endAt) {
        if (sleepState.endAt == null) return@LaunchedEffect
        while (sleepState.endAt != null) {
            delay(250)
            val fired = sleepEngine.tick()
            sleepState = sleepEngine.state
            if (fired) break
        }
    }

    LaunchedEffect(sleepState.endAt) {
        if (sleepState.endAt == null) return@LaunchedEffect
        sleepNow = currentNow()
        while (true) {
            delay(PlayerLiveClockSpec.SLEEP_REFRESH_MS)
            sleepNow = currentNow()
        }
    }

    LaunchedEffect(focusState.phase, focusState.endAt) {
        if (focusState.phase == null) return@LaunchedEffect
        focusNow = currentNow()
        while (true) {
            delay(PlayerLiveClockSpec.FOCUS_REFRESH_MS)
            focusNow = currentNow()
        }
    }

    LaunchedEffect(focusState.phase, focusState.endAt) {
        if (focusState.phase == null) return@LaunchedEffect
        while (focusState.phase != null) {
            delay(500)
            val beforeEnd = focusState.endAt
            focusEngine.tick()
            val next = focusEngine.state
            if (next.endAt != beforeEnd) focusNow = currentNow()
            focusState = next
        }
    }

    val syncedLines: List<LrcLine> = remember(lyricPayload?.synced) {
        parseLrc(lyricPayload?.synced)
    }
    val singalongOn = syncedLines.size >= 4
    // WAVE 6a — the exact synced line playing right now (TS gates on
    // `syncedLines` being a real timeline, i.e. >=4 timed lines).
    val activeLyricLine: String? = if (singalongOn && syncedLines.isNotEmpty()) {
        val idx = activeLrcIndex(syncedLines, state.positionMs)
        if (idx in syncedLines.indices) syncedLines[idx].text else null
    } else null
    // Track change → the settle state belongs to the newest displayed image, not the old one.
    LaunchedEffect(shown?.artwork) {
        artSettled = false
    }
    val excerpt: String? = remember(lyricPayload?.plain, syncedLines) {
        if (singalongOn) null else {
            val raw = lyricPayload?.plain?.trim().orEmpty()
            if (raw.isEmpty()) null else raw.split("\n")
                .map { line -> line.replace(Regex("^(?:\\s*\\[[^\\]]*\\])+\\s*"), "").trim() }
                .filter { it.isNotEmpty() && !it.startsWith("[") }
                .take(3)
                .joinToString("\n")
                .ifEmpty { null }
        }
    }
    val lyricMiss = lyricPayload?.miss == true && !singalongOn && excerpt == null

    fun saveBookmarkAt(positionMs: Double) {
        val track = active ?: return
        val service = bookmarks ?: return
        val key = contentKeyOf(track)
        scope.launch {
            val saved = try {
                service.add(key, positionMs, "", now())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                null
            }
            if (saved != null) {
                songBookmarks = service.list(key)
                toastController.show("BOOKMARK \u00B7 ${bookmarkTimeLabel(positionMs)}", "bookmarks-outline")
            } else {
                toastController.show("COULD NOT SAVE THE BOOKMARK", "alert-outline")
            }
        }
    }

    fun deleteBookmark(bookmark: Bookmark) {
        val service = bookmarks ?: return
        scope.launch {
            try {
                service.remove(bookmark.id)
                songBookmarks = service.list(bookmark.recordingKey)
                toastController.show("BOOKMARK REMOVED", "remove-outline")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                toastController.show("COULD NOT REMOVE THE BOOKMARK", "alert-outline")
            }
        }
    }

    fun saveMemoryTag() {
        val track = active ?: return
        val key = contentKeyOf(track)
        val note = tagNote
        scope.launch {
            val saved = try {
                memoryService.attach(key, now(), note)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                null
            }
            if (saved == null) {
                if (note.isNotBlank()) {
                    toastController.show("COULD NOT TAG THE MOMENT \u2014 TRY AGAIN", "alert-outline")
                }
                return@launch
            }
            memories = memoryService.list(key)
            tagNote = ""
            tagEditorOpen = false
            memoryOpen = true
            toastController.show("MOMENT TAGGED \u00B7 LIVES ON THIS DEVICE ONLY", "time-outline")
        }
    }

    fun removeMemoryTag(id: String) {
        val track = active ?: return
        val key = contentKeyOf(track)
        scope.launch {
            val rest = try {
                memoryService.remove(id)
                memoryService.list(key)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                null
            }
            if (rest != null) {
                memories = rest
                if (rest.isEmpty()) memoryOpen = false
            }
        }
    }

    fun toggleLikeOnArt() {
        val track = active ?: return
        val t = now()
        if (isDoubleTap(t, lastArtTap)) {
            lastArtTap = 0L
            burstFav = favorites.contains(track.id)
            burstOn = true
            burstSeq += 1
            scope.launch { env.toggleFavorite(track) }
        } else {
            lastArtTap = t
        }
    }

    fun armFocus(mins: Int) {
        if (armingFocus) return
        armingFocus = true
        showFocus = false // close optimistically — the sheet is not a progress bar
        scope.launch {
            try {
                // FOCUS runs on the mindbeat focus-picks queue (low-energy,
                // affinity-curated, seed-aware); an empty pool is honest — the
                // session then times whatever is already playing.
                val picks = try {
                    env.focusQueue(active)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    emptyList()
                }
                if (picks.isNotEmpty()) {
                    try {
                        env.replaceQueue(picks)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        // the timer still arms even if the playlist fails
                    }
                }
                focusEngine.arm(mins)
                focusNow = currentNow()
                focusState = focusEngine.state
                toastController.show("FOCUS \u00B7 $mins MIN \u2014 FIND YOUR RHYTHM", "timer-outline")
            } finally {
                armingFocus = false
            }
        }
    }

    fun persistSetting(failureMessage: String, save: suspend () -> Unit) {
        scope.launch {
            try {
                save()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                toastController.show(failureMessage, "alert-outline")
            }
        }
    }

    val upNext = queue.filter { it.id != active?.id }

    // Task 28 VIBE SHIFT: seed with the active track, exclude it + everything
    // already queued, batch-insert the picks after the current track, and
    // toast once with the direction derived from the clicked readout's energy.
    fun shiftVibe() {
        val seed = active ?: return
        if (shifting) return
        val excludeIds = buildSet {
            add(seed.id)
            upNext.forEach { add(it.id) }
        }
        val direction = if (vibe.energy < 0.5) "ENERGY UP" else "WINDING DOWN"
        shifting = true
        scope.launch {
            try {
                val picks = env.vibeShift(seed, excludeIds)
                if (picks.isEmpty()) {
                    toastController.show(
                        "NOT ENOUGH SESSION YET \u2014 PLAY OR LIKE A FEW SONGS FIRST",
                        "sparkles-outline",
                    )
                    return@launch
                }
                val queued = env.queueVibeShift(picks)
                if (queued > 0) {
                    toastController.show("VIBE SHIFTED \u00B7 $queued SONGS \u00B7 $direction", "sparkles")
                } else {
                    toastController.show("COULD NOT QUEUE THE SHIFT", "alert-outline")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                toastController.show("COULD NOT QUEUE THE SHIFT", "alert-outline")
            } finally {
                shifting = false
            }
        }
    }

    // WAVE 6a SHARE — capture the PULSE card (artwork + the synced line we
    // are standing in) through the platform seam. Artwork must be real
    // (wait ≤2s); any capture-layer failure falls back to the exact text
    // share. A busy lock prevents stacked share sheets.
    fun startShare() {
        val track = shown ?: return
        if (shareBusy) return
        shareBusy = true
        val host = effectiveShareHost
        val line = activeLyricLine
        scope.launch {
            try {
                shareNowPlaying(track, line, host) {
                    if (track.artwork.isBlank()) {
                        false
                    } else {
                        var waited = 0L
                        while (!artSettled && waited < ShareCardSpec.ARTWORK_WAIT_TIMEOUT_MS) {
                            delay(ShareCardSpec.ARTWORK_POLL_MS)
                            waited += ShareCardSpec.ARTWORK_POLL_MS
                        }
                        artSettled
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                toastController.show("COULD NOT SHARE", "alert-outline")
            } finally {
                shareBusy = false
            }
        }
    }

    // TS startRadio: build a 12-song station from the active seed. The
    // resolved count is reported honestly; a provider without a radio says
    // "not enough songs" instead of pretending a station exists.
    fun startRadio() {
        val track = active ?: return
        if (radioLoading) return
        radioLoading = true
        toastController.show(TrackMenuSpec.radioBuildingToast(), "radio-outline")
        scope.launch {
            try {
                val outcome = try {
                    env.startRadio(track)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    PulseRadioOutcome.Failed
                }
                when (outcome) {
                    is PulseRadioOutcome.Queued ->
                        toastController.show(TrackMenuSpec.radioStartedToast(outcome.count), "radio")
                    PulseRadioOutcome.NoSongs ->
                        toastController.show(TrackMenuSpec.TOAST_RADIO_EMPTY, "alert-circle-outline")
                    PulseRadioOutcome.Failed ->
                        toastController.show(TrackMenuSpec.TOAST_RADIO_FAILED, "alert-outline")
                }
            } finally {
                radioLoading = false
            }
        }
    }

    val sleepArmed = sleepState.endAt != null && sleepState.endAt!! > sleepNow
    val focusArmed = focusState.phase != null && focusState.endAt != null
    val focusClock = run {
        val remaining = if (focusArmed) ((focusState.endAt!! - focusNow) / 1000.0) else 0.0
        val sec = maxOf(0L, ceil(remaining).toLong())
        "${(sec / 60).toString().padStart(2, '0')}:${(sec % 60).toString().padStart(2, '0')}"
    }
    val sleepLabel = if (sleepArmed) {
        "SLEEP \u00B7 ${maxOf(1L, ceil((sleepState.endAt!! - sleepNow) / 60000.0).toLong())}M"
    } else "SLEEP"

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(PulseColors.paper)
            .testTag("player-screen"),
    ) {
        val artSize = Windowing.playerArtSize(maxWidth.value, maxHeight.value).dp
        // WAVE 6a — the share card lives off-screen; SHARE captures it into
        // a real 1080px image. Never visible, never focusable, never hittable.
        ShareCard(
            active = shown,
            lyricLine = activeLyricLine,
            modifier = Modifier.offset(x = (-9999).dp),
            onArtworkSettled = { ok -> artSettled = ok },
        )
        // F24 backdrop — 14% artwork wash, full-height paper/wash gradient,
        // and ONE screen-level Aura layer behind all content.
        PlayerArtWash(shown?.artwork.orEmpty())
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(PlayerBackdropSpec.gradientBrush(palette.wash))
                .testTag("player-gradient"),
        )
        AuraVisualizer(
            palette = palette,
            energy = active?.let { env.features[it.id] },
            reduceMotion = reduceMotion,
            dataSaver = dataSaver,
            modifier = Modifier.fillMaxSize(),
        )

        if (focusArmed) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp)
                    .padding(top = 24.dp)
                    .testTag("focus-mode"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    MonoText(
                        if (focusState.phase == FocusPhase.BREAK) "BREAK \u2014 BREATHE" else "FOCUS \u2014 FIND YOUR RHYTHM",
                        size = 9.5.sp,
                        color = PulseColors.orange,
                        bold = true,
                        letterSpacing = 3.sp,
                    )
                }
                Text(
                    text = focusClock,
                    modifier = Modifier.padding(top = 8.dp).testTag("focus-clock"),
                    color = PulseColors.ink,
                    fontFamily = PulseFonts.display,
                    fontSize = 64.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 72.sp,
                    letterSpacing = 1.sp,
                )
                Spacer(Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .size(artSize * 0.72f)
                        .hardShadow(8.dp, PulseColors.ink)
                        .border(2.5.dp, PulseColors.ink)
                        .testTag("focus-artwork"),
                ) {
                    Artwork(
                        uri = shown?.artwork.orEmpty(),
                        seed = active?.id ?: "none",
                        size = artSize * 0.72f,
                        bordered = false,
                    )
                }
                Spacer(Modifier.height(16.dp))
                MonoText(
                    shown?.let { "${it.title.uppercase(Locale.ROOT)} \u00B7 ${it.artist.uppercase(Locale.ROOT)}" } ?: "\u2014",
                    size = 10.sp,
                    color = PulseColors.ink60,
                    letterSpacing = 1.2.sp,
                    maxLines = 1,
                )
                Spacer(Modifier.height(24.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Brutal(
                        onClick = { scope.launch { env.controller.togglePlayback(state.isPlaying) } },
                        onInk = true,
                        shadow = 4.dp,
                        modifier = Modifier.testTag("focus-toggle"),
                    ) {
                        Box(
                            modifier = Modifier.size(66.dp).background(PulseColors.ink),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (loading) {
                                Text("\u25CC", color = PulseColors.acid, fontSize = 22.sp)
                            } else {
                                Text(
                                    if (state.isPlaying) "\u275A\u275A" else "\u25B6",
                                    modifier = Modifier.padding(start = if (state.isPlaying) 0.dp else 3.dp),
                                    color = PulseColors.acid,
                                    fontSize = 26.sp,
                                )
                            }
                        }
                    }
                    if (focusState.phase == FocusPhase.BREAK) {
                        FocusActionButton(
                            label = "SKIP BREAK",
                            testId = "focus-skip-break",
                            onClick = {
                                scope.launch {
                                    focusEngine.skipPhase()
                                    focusNow = currentNow()
                                    focusState = focusEngine.state
                                }
                            },
                        )
                    }
                    FocusActionButton(
                        label = "CANCEL",
                        testId = "focus-cancel",
                        onClick = {
                            focusEngine.cancel()
                            focusState = focusEngine.state
                            toastController.show("FOCUS CANCELLED \u2014 VOLUME AND UI RESTORED", "refresh-outline")
                        },
                    )
                }
                if (focusState.phase == FocusPhase.FOCUS && focusState.fading) {
                    Spacer(Modifier.height(12.dp))
                    MonoText("WINDING THE VOLUME DOWN\u2026", size = 8.5.sp, color = PulseColors.ink40, bold = true, letterSpacing = 2.sp)
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(top = 10.dp, bottom = 150.dp),
            ) {
                // F24 top bar: full-bleed (scroll gutters are 24 with -24
                // margins in TS), 2dp ink bottom rule, 38dp paper buttons,
                // ink60 kicker with nested orange TSF MUSIC.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("player-top-row")
                        .drawBehind {
                            val stroke = 2.dp.toPx()
                            val y = size.height - stroke / 2f
                            drawLine(
                                color = PulseColors.ink,
                                start = Offset(0f, y),
                                end = Offset(size.width, y),
                                strokeWidth = stroke,
                            )
                        }
                        .padding(start = 18.dp, end = 18.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .background(PulseColors.paper)
                            .border(2.dp, PulseColors.ink)
                            .clickable(onClick = onDismiss)
                            .testTag("player-dismiss")
                            .semantics { contentDescription = "Dismiss player" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("\u2304", color = PulseColors.ink, fontSize = 16.sp)
                    }
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(color = PulseColors.ink60)) { append("NOW PLAYING \u00B7 ") }
                            withStyle(SpanStyle(color = PulseColors.orange)) { append("TSF MUSIC") }
                        },
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        color = PulseColors.ink60,
                        fontFamily = PulseFonts.spaceMono,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        letterSpacing = 2.2.sp,
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .background(PulseColors.paper)
                            .border(2.dp, PulseColors.ink)
                            .clickable { showQueue = true }
                            .testTag("player-queue-btn")
                            .semantics { contentDescription = "Queue" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("\u2261", color = PulseColors.ink, fontSize = 16.sp)
                    }
                }
                Spacer(Modifier.height(18.dp))

                Box(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Box(modifier = Modifier.size(artSize)) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .hardShadow(8.dp, PulseColors.ink)
                                .border(2.5.dp, PulseColors.ink)
                                .clickable { toggleLikeOnArt() }
                                .testTag("player-artwork")
                                .semantics { contentDescription = "Now playing artwork. Double-tap to like or unlike this song." },
                        ) {
                            // F11 — the pseudo-visualizer lives BEHIND the
                            // art (drawn first, non-interactive, mounts with
                            // the Player only; no baked features → calm wash).
                            PseudoVisualizer(
                                features = visualizerFeatures,
                                tint = CssColor.parse(palette.glow),
                                height = artSize,
                                reduceMotion = reduceMotion,
                            )
                            if (active != null && shown != null) {
                                Artwork(
                                    uri = shown.artwork,
                                    seed = active.id,
                                    size = artSize,
                                    bordered = false,
                                )
                            } else {
                                Artwork(uri = "", seed = "none", size = artSize, bordered = false)
                            }
                            if (burstOn && active != null) {
                                val p = burstProgress.value
                                val alpha = if (p <= 0.25f) p / 0.25f else (1f - p) / 0.75f
                                val scale = if (p <= 0.25f) {
                                    0.5f + (1.15f - 0.5f) * (p / 0.25f)
                                } else {
                                    1.15f + (1.6f - 1.15f) * ((p - 0.25f) / 0.75f)
                                }
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .graphicsLayer {
                                            this.alpha = alpha
                                            scaleX = scale
                                            scaleY = scale
                                            translationY = -PlayerArtworkSpec.BURST_RISE_DP.dp.toPx() * p
                                        }
                                        .testTag("player-art-burst"),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = if (burstFav) "\uD83D\uDC94" else "\u2665",
                                        color = PulseColors.orange,
                                        fontSize = PlayerArtworkSpec.BURST_HEART_SP.sp,
                                    )
                                }
                            }
                        }
                        // Rotated acid stamp hangs 14dp off the top-right of
                        // the card (58dp square, 2dp ink border, 8 degrees).
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .offset(
                                    x = PlayerArtworkSpec.STAMP_OFFSET_DP.dp,
                                    y = (-PlayerArtworkSpec.STAMP_OFFSET_DP).dp,
                                )
                                .size(PlayerArtworkSpec.STAMP_SIZE_DP.dp)
                                .testTag("player-artwork-stamp"),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { rotationZ = PlayerArtworkSpec.STAMP_ROTATION_DEG }
                                    .background(PulseColors.acid)
                                    .border(2.dp, PulseColors.ink),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (dataSaver) "TSF\n96\nSAVER" else "TSF\n320\nKBPS",
                                    color = PulseColors.ink,
                                    fontFamily = PulseFonts.spaceMono,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 8.sp,
                                    lineHeight = 11.sp,
                                    letterSpacing = 0.8.sp,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }

                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = PlayerArtworkSpec.TITLE_SECTION_MARGIN_TOP_DP.dp)
                        .drawBehind {
                            val stroke = 2.dp.toPx()
                            val y = size.height - stroke / 2f
                            drawLine(
                                color = PulseColors.ink,
                                start = Offset(0f, y),
                                end = Offset(size.width, y),
                                strokeWidth = stroke,
                            )
                        }
                        .padding(bottom = PlayerArtworkSpec.TITLE_SECTION_PADDING_BOTTOM_DP.dp)
                        .testTag("player-title-section"),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = (shown?.title ?: "NOTHING PLAYING").uppercase(Locale.ROOT),
                            color = PulseColors.ink,
                            fontFamily = PulseFonts.display,
                            fontSize = PlayerArtworkSpec.TITLE_SIZE_SP.sp,
                            lineHeight = PlayerArtworkSpec.TITLE_LINE_HEIGHT_SP.sp,
                            letterSpacing = PlayerArtworkSpec.TITLE_LETTER_SPACING_SP.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        MonoText(
                            text = shown?.let { "${it.artist.uppercase(Locale.ROOT)} \u00B7 ${it.album.orEmpty().uppercase(Locale.ROOT)}" } ?: "\u2014",
                            modifier = Modifier.padding(top = 8.dp),
                            size = 11.sp,
                            color = PulseColors.ink60,
                            letterSpacing = 0.8.sp,
                            maxLines = 1,
                        )
                    }
                    val isFav = active != null && favorites.contains(active.id)
                    Box(
                        modifier = Modifier
                            .size(PlayerArtworkSpec.LIKE_BUTTON_SIZE_DP.dp)
                            .background(if (isFav) PulseColors.orange else PulseColors.paper)
                            .border(2.dp, PulseColors.ink)
                            .clickable(enabled = active != null) {
                                active?.let { t -> scope.launch { env.toggleFavorite(t) } }
                            }
                            .testTag("player-like-btn")
                            .semantics { contentDescription = "Like" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(if (isFav) "\u2665" else "\u2661", color = PulseColors.ink, fontSize = 17.sp)
                    }
                }

                // F7/F24 — striped progress track (14dp, 2dp ink border, 90
                // 6dp ink stripes over orange) with bookmark dots ON the bar.
                // One gesture surface: quick tap = seek (or jump near a dot),
                // drag = scrub, still hold >= 550ms = save (or delete on dot).
                val duration = maxOf(1L, state.durationMs)
                val shownMs = if (scrubbing) scrubMs else state.positionMs
                val progress = (shownMs.toDouble() / duration.toDouble()).coerceIn(0.0, 1.0)
                Column(modifier = Modifier.fillMaxWidth().padding(top = 18.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .layout { measurable, constraints ->
                                // barHit: paddingVertical 8 around the track with
                                // marginVertical -4 -> 30dp hit surface placed 4dp
                                // outside flow, consuming 22dp of layout height.
                                val placeable = measurable.measure(constraints.copy(minHeight = 0))
                                val marginPx = PlayerProgressSpec.HIT_MARGIN_VERTICAL_DP.dp.roundToPx()
                                layout(
                                    placeable.width,
                                    (placeable.height - 2 * marginPx).coerceAtLeast(0),
                                ) {
                                    placeable.placeRelative(0, -marginPx)
                                }
                            }
                            .pointerInput(duration, active?.id) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val width = size.width.toFloat().coerceAtLeast(1f)
                                    val startX = down.position.x
                                    val startTime = down.uptimeMillis
                                    var lastUptime = startTime
                                    var travel = 0f
                                    fun msAt(x: Float): Long =
                                        ((x.coerceIn(0f, width) / width) * duration.toDouble()).roundToLong()
                                    scrubbing = true
                                    scrubMs = msAt(startX)
                                    var released: PointerInputChange? = null
                                    var cancelled = false
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id }
                                        if (change == null) {
                                            cancelled = true
                                            break
                                        }
                                        lastUptime = change.uptimeMillis
                                        if (!change.pressed) {
                                            released = change
                                            break
                                        }
                                        if (change.isConsumed) {
                                            cancelled = true
                                            break
                                        }
                                        val dx = abs(change.position.x - startX)
                                        if (dx > travel) travel = dx
                                        scrubMs = msAt(change.position.x)
                                        change.consume()
                                    }
                                    if (cancelled) {
                                        val heldMs = (lastUptime - startTime).toDouble()
                                        if (classifyPress(heldMs, travel.toDouble()) == PressVerdict.BOOKMARK) {
                                            scrubbing = false
                                        } else {
                                            val target = msAt(scrubMs.toFloat())
                                            scrubbing = false
                                            scope.launch { env.seekTo(target) }
                                        }
                                    } else if (released != null) {
                                        val xPx = released.position.x.coerceIn(0f, width)
                                        val heldMs = (released.uptimeMillis - startTime).toDouble()
                                        val verdict = classifyPress(heldMs, travel.toDouble())
                                        if (verdict == PressVerdict.BOOKMARK) {
                                            val hit = nearestBookmarkAt(
                                                latestBookmarks,
                                                xPx,
                                                BookmarkSpec.DOT_HOLD_PX.toFloat(),
                                                width,
                                                duration,
                                            )
                                            if (hit != null) {
                                                deleteBookmark(hit)
                                            } else {
                                                saveBookmarkAt(msAt(xPx).toDouble())
                                            }
                                            scrubbing = false
                                        } else {
                                            val tapHit = if (travel <= BookmarkSpec.MOVE_TOLERANCE_PX) {
                                                nearestBookmarkAt(
                                                    latestBookmarks,
                                                    xPx,
                                                    BookmarkSpec.DOT_HIT_PX.toFloat(),
                                                    width,
                                                    duration,
                                                )
                                            } else {
                                                null
                                            }
                                            val target = tapHit?.positionMs?.toLong() ?: msAt(xPx)
                                            scrubMs = target
                                            scrubbing = false
                                            scope.launch { env.seekTo(target) }
                                        }
                                    } else {
                                        scrubbing = false
                                    }
                                }
                            }
                            .padding(vertical = PlayerProgressSpec.HIT_PADDING_VERTICAL_DP.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(PlayerProgressSpec.TRACK_HEIGHT_DP.dp)
                                .background(PulseColors.paper2)
                                .border(2.dp, PulseColors.ink, RoundedCornerShape(0.dp))
                                .clip(RoundedCornerShape(0.dp))
                                .testTag("progress-bar")
                                .padding(2.dp),
                        ) {
                            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                                val trackWidth = maxWidth
                                val trackHeight = maxHeight
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(progress.toFloat())
                                        .fillMaxHeight()
                                        .background(PulseColors.orange)
                                        .clip(RoundedCornerShape(0.dp))
                                        .testTag("progress-fill"),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .wrapContentWidth(unbounded = true),
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        repeat(90) {
                                            Box(
                                                modifier = Modifier
                                                    .width(6.dp)
                                                    .fillMaxHeight()
                                                    .background(PulseColors.ink)
                                                    .testTag("progress-stripe"),
                                            )
                                        }
                                    }
                                }
                                latestBookmarks.forEach { bm ->
                                    val dotRatio = (bm.positionMs / duration.toDouble()).coerceIn(0.0, 1.0)
                                    Box(
                                        modifier = Modifier
                                            .offset(x = trackWidth * dotRatio.toFloat() - 3.dp, y = 1.dp)
                                            .width(6.dp)
                                            .height((trackHeight - 2.dp).coerceAtLeast(0.dp))
                                            .background(PulseColors.orange)
                                            .border(1.dp, PulseColors.ink)
                                            .testTag("bookmark-dot-${bm.id}")
                                            .semantics {
                                                contentDescription =
                                                    "Jump to bookmark ${bookmarkTimeLabel(bm.positionMs)}"
                                                onClick(label = "Jump to bookmark") {
                                                    scope.launch { env.seekTo(bm.positionMs.toLong()) }
                                                    true
                                                }
                                            },
                                    )
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = PlayerProgressSpec.TIMES_MARGIN_TOP_DP.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        MonoText(formatTime(shownMs), size = 10.sp, color = PulseColors.ink60)
                        MonoText("-${formatTime(duration - shownMs)}", size = 10.sp, color = PulseColors.ink60)
                    }
                }

                // F24 controls row: 14dp gap above, 42dp square side keys
                // (transparent border until active -> acid fill + ink border),
                // 66dp ink play button with 4dp shadow.
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    PlayerControlButton(
                        label = "\u21C4",
                        testId = "player-shuffle",
                        active = shuffleOn,
                        iconSize = 19.sp,
                        onClick = { scope.launch { env.setShuffle(!shuffleOn) } },
                    )
                    PlayerControlButton(
                        label = "\u23EE",
                        testId = "player-prev",
                        iconSize = 22.sp,
                        onClick = { scope.launch { env.controller.skipPrevious() } },
                    )
                    Brutal(
                        onClick = { scope.launch { env.controller.togglePlayback(state.isPlaying) } },
                        onInk = true,
                        shadow = 4.dp,
                        modifier = Modifier.testTag("player-toggle"),
                    ) {
                        Box(
                            modifier = Modifier.size(66.dp).background(PulseColors.ink),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (loading) {
                                Text("\u25CC", color = PulseColors.acid, fontSize = 22.sp)
                            } else {
                                Text(
                                    if (state.isPlaying) "\u275A\u275A" else "\u25B6",
                                    modifier = Modifier.padding(start = if (state.isPlaying) 0.dp else 3.dp),
                                    color = PulseColors.acid,
                                    fontSize = 26.sp,
                                )
                            }
                        }
                    }
                    PlayerControlButton(
                        label = "\u23ED",
                        testId = "player-next",
                        iconSize = 22.sp,
                        onClick = { scope.launch { env.controller.skipNext() } },
                    )
                    PlayerControlButton(
                        label = "\u21BB",
                        testId = "player-repeat",
                        active = repeatMode != PulseRepeatMode.OFF,
                        repeatOne = repeatMode == PulseRepeatMode.TRACK,
                        iconSize = 19.sp,
                        onClick = { scope.launch { env.cycleRepeat() } },
                    )
                }

                // Task 28 vibe strip — the session brain, made visible.
                Spacer(Modifier.height(PlayerVibeSpec.MARGIN_TOP_DP.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(PulseColors.paper2)
                        .border(2.dp, PulseColors.ink)
                        .testTag("player-vibe-strip")
                        .padding(
                            horizontal = PlayerVibeSpec.PAD_H_DP.dp,
                            vertical = PlayerVibeSpec.PAD_V_DP.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(PlayerVibeSpec.GAP_DP.dp),
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(PlayerVibeSpec.DOT_SIZE_DP.dp)
                                .clip(CircleShape)
                                .background(PlayerVibeSpec.dotColor(vibe))
                                .testTag("player-vibe-dot"),
                        )
                        MonoText(
                            text = PlayerVibeSpec.line(vibe),
                            modifier = Modifier.padding(start = PlayerVibeSpec.DOT_GAP_DP.dp),
                            size = PlayerVibeSpec.LABEL_SIZE_SP.sp,
                            color = PulseColors.ink,
                            bold = true,
                            letterSpacing = PlayerVibeSpec.LABEL_LETTER_SPACING_SP.sp,
                            maxLines = 1,
                        )
                    }
                    Brutal(
                        onClick = { shiftVibe() },
                        shadow = 0.dp,
                        pressOffset = 1.dp,
                        modifier = Modifier.testTag("player-vibe-shift-btn"),
                    ) {
                        Box(
                            modifier = Modifier
                                .background(PulseColors.acid)
                                .border(2.dp, PulseColors.ink)
                                .padding(
                                    horizontal = PlayerVibeSpec.BUTTON_PAD_H_DP.dp,
                                    vertical = PlayerVibeSpec.BUTTON_PAD_V_DP.dp,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            MonoText(
                                text = if (shifting) "SHIFTING\u2026" else "SHIFT \u25B8",
                                size = PlayerVibeSpec.LABEL_SIZE_SP.sp,
                                color = PulseColors.ink,
                                bold = true,
                            )
                        }
                    }
                }

                // lyrics card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp, bottom = 8.dp)
                        .background(PulseColors.paper2)
                        .border(2.dp, PulseColors.ink)
                        .testTag("lyrics-card")
                        .padding(13.dp),
                ) {
                    MonoText(
                        if (singalongOn) "SING ALONG" else "LYRICS \u00B7 VIA LRCLIB",
                        size = 8.5.sp,
                        color = PulseColors.orange,
                        bold = true,
                        letterSpacing = 2.sp,
                    )
                    if (singalongOn) {
                        SingAlong(
                            lines = syncedLines,
                            positionMs = state.positionMs,
                            onSeek = { sec -> scope.launch { env.seekTo((sec * 1000.0).roundToLong()) } },
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                            tint = palette.glow,
                        )
                    } else if (excerpt != null) {
                        Text(
                            text = excerpt,
                            modifier = Modifier.padding(top = 6.dp).testTag("lyrics-excerpt"),
                            color = PulseColors.ink,
                            fontFamily = PulseFonts.archivo,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.5.sp,
                            lineHeight = 21.sp,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Text(
                            text = if (lyricMiss) {
                                "The desk checked the catalog \u2014 nothing filed for this one (instrumental, obscure, or not yet indexed). Tap to retry."
                            } else if (active != null) {
                                "${active.title} \u2014 ${active.artist}"
                            } else {
                                "The words land here once the catalog resolves this track"
                            },
                            modifier = Modifier
                                .padding(top = 6.dp)
                                .clickable(enabled = lyricMiss) { lyricAttempt += 1 }
                                .testTag(if (lyricMiss) "lyrics-miss-retry" else "lyrics-placeholder"),
                            color = PulseColors.ink40,
                            fontFamily = PulseFonts.archivo,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.5.sp,
                            lineHeight = 21.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    MonoText(
                        text = when {
                            singalongOn -> "SYNCED \u00B7 TAP ANY LINE TO JUMP THERE"
                            excerpt != null -> "PLAIN LYRICS \u00B7 ON DEVICE LOOKUP"
                            lyricMiss -> "NO LYRICS FILED \u00B7 INSTRUMENTAL OR OFF-DESK \u2014 TAP TO RETRY"
                            else -> "FETCHING FROM THE LYRICS DESK\u2026"
                        },
                        modifier = Modifier.padding(top = 5.dp),
                        size = 9.5.sp,
                        color = PulseColors.ink40,
                        letterSpacing = 0.8.sp,
                    )

                    if (!story.isNullOrBlank()) {
                        Column(
                            modifier = Modifier
                                .padding(top = 10.dp)
                                .fillMaxWidth()
                                .drawBehind {
                                    drawRect(
                                        color = PulseColors.orange,
                                        size = Size(3.dp.toPx(), size.height),
                                    )
                                }
                                .testTag("song-story-line")
                                .padding(start = 10.dp),
                        ) {
                            Text(
                                text = "\u201C$story\u201D",
                                color = PulseColors.ink78,
                                fontFamily = PulseFonts.archivo,
                                fontStyle = FontStyle.Italic,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (memories.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .padding(top = 10.dp)
                                .background(PulseColors.paper)
                                .border(2.dp, PulseColors.ink)
                                .clickable { memoryOpen = !memoryOpen }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .testTag("memory-chip")
                                .semantics { contentDescription = "${memories.size} tagged memories for this song" },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            MonoText("\u25F7", size = 11.sp, color = PulseColors.ink)
                            MonoText("MEMORIES \u00B7 ${memories.size}", size = 8.5.sp, color = PulseColors.ink, bold = true, letterSpacing = 1.2.sp)
                            MonoText(if (memoryOpen) "\u2303" else "\u2304", size = 11.sp, color = PulseColors.ink40)
                        }
                    }

                    if (memoryOpen && memories.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .padding(top = 8.dp)
                                .fillMaxWidth()
                                .drawBehind {
                                    drawRect(
                                        color = PulseColors.ink,
                                        size = Size(3.dp.toPx(), size.height),
                                    )
                                }
                                .testTag("memory-list")
                                .padding(start = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            memories.take(attachmentPreviewCount()).forEach { m ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("memory-row-${m.id}"),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    MonoText(
                                        memoryDateLabel(m.at),
                                        modifier = Modifier.padding(top = 2.dp).widthIn(min = 62.dp),
                                        size = 8.sp,
                                        color = PulseColors.ink40,
                                        letterSpacing = 0.6.sp,
                                    )
                                    Text(
                                        text = m.note,
                                        modifier = Modifier.weight(1f),
                                        color = PulseColors.ink78,
                                        fontFamily = PulseFonts.archivo,
                                        fontSize = 11.5.sp,
                                        lineHeight = 16.sp,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 1.dp)
                                            .clickable { removeMemoryTag(m.id) }
                                            .padding(4.dp)
                                            .testTag("memory-del-${m.id}")
                                            .semantics { contentDescription = "Remove this memory" },
                                    ) {
                                        Text("\u2296", color = PulseColors.ink40, fontSize = 13.sp)
                                    }
                                }
                            }
                            if (memories.size > attachmentPreviewCount()) {
                                MonoText(
                                    "+${memories.size - attachmentPreviewCount()} MORE ON THIS DEVICE",
                                    size = 8.sp,
                                    color = PulseColors.ink40,
                                    letterSpacing = 0.8.sp,
                                )
                            }
                        }
                    }

                    if (tagEditorOpen) {
                        Column(
                            modifier = Modifier
                                .padding(top = 10.dp)
                                .fillMaxWidth()
                                .background(PulseColors.paper)
                                .border(2.dp, PulseColors.ink)
                                .testTag("memory-tag-editor")
                                .padding(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 44.dp)
                                    .border(1.dp, PulseColors.ink40)
                                    .testTag("memory-tag-input-box")
                                    .padding(8.dp),
                            ) {
                                BasicTextField(
                                    value = tagNote,
                                    onValueChange = { if (it.length <= MEMORY_TAGS_MAX_NOTE_CHARS) tagNote = it },
                                    modifier = Modifier.fillMaxWidth().testTag("memory-tag-input"),
                                    textStyle = TextStyle(
                                        color = PulseColors.ink,
                                        fontFamily = PulseFonts.archivo,
                                        fontSize = 12.sp,
                                    ),
                                    cursorBrush = SolidColor(PulseColors.orange),
                                    decorationBox = { inner ->
                                        if (tagNote.isEmpty()) {
                                            Text(
                                                "This moment, in a few words\u2026",
                                                color = PulseColors.textFaint,
                                                fontFamily = PulseFonts.archivo,
                                                fontSize = 12.sp,
                                            )
                                        }
                                        inner()
                                    },
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clickable {
                                            tagEditorOpen = false
                                            tagNote = ""
                                        }
                                        .testTag("memory-tag-cancel"),
                                ) {
                                    MonoText("CANCEL", size = 8.5.sp, color = PulseColors.ink40, bold = true, letterSpacing = 1.2.sp)
                                }
                                Box(
                                    modifier = Modifier
                                        .graphicsLayer { alpha = if (tagNote.isNotBlank()) 1f else 0.4f }
                                        .clickable(enabled = tagNote.isNotBlank()) { saveMemoryTag() }
                                        .testTag("memory-tag-save"),
                                ) {
                                    MonoText("TAG IT", size = 8.5.sp, color = PulseColors.orange, bold = true, letterSpacing = 1.2.sp)
                                }
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .padding(top = 8.dp)
                                .clickable(enabled = active != null) { tagEditorOpen = true }
                                .testTag("memory-tag-btn")
                                .semantics { contentDescription = "Tag this moment" },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            MonoText("\u25F7", size = 10.sp, color = PulseColors.ink40)
                            MonoText("TAG THIS MOMENT", size = 8.sp, color = PulseColors.ink40, letterSpacing = 1.4.sp)
                        }
                    }
                }
                }
            }
        }

        // CAST / SHARE / SAVE / FOCUS foot
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(PulseColors.paper)
                .drawBehind {
                    val stroke = 2.dp.toPx()
                    drawRect(color = PulseColors.ink, size = Size(size.width, stroke))
                }
                .testTag("player-foot")
                .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            FootButton("CAST", "player-cast-btn", "\u25A3") {
                toastController.show("NO CAST DEVICES NEARBY", "desktop-outline")
            }
            FootButton("SHARE", "player-share-btn", "\u2197") {
                startShare()
            }
            FootButton("SAVE", "player-save-btn", "\u2193") {
                if (active != null) showMore = true
            }
            FootButton(if (focusArmed) focusClock else "FOCUS", "player-focus-btn", "\u25F7") {
                if (!focusArmed) showFocus = true
            }
        }

        if (showQueue) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(PulseColors.ink.copy(alpha = 0.45f))
                    .clickable { showQueue = false },
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(0.78f)
                    .background(PulseColors.paper)
                    .testTag("queue-sheet"),
            ) {
                // queueSheet: height 78%, paper, borderTop 3 ink, padding
                // 16/20/12. The top ink rule stays full-bleed.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(PulseColors.ink)
                        .testTag("queue-top-rule"),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp),
                ) {
                    // queueHeaderRow: 2dp ink bottom rule, 10dp paddingBottom.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .drawBehind {
                                val stroke = 2.dp.toPx()
                                drawRect(
                                    color = PulseColors.ink,
                                    topLeft = Offset(0f, size.height - stroke),
                                    size = Size(size.width, stroke),
                                )
                            }
                            .testTag("queue-header")
                            .padding(bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "THE QUEUE",
                                color = PulseColors.ink,
                                fontFamily = PulseFonts.display,
                                fontSize = 18.sp,
                            )
                            MonoText(
                                "${upNext.size + 1} TRACKS \u00B7 SMART SHUFFLE ${if (smartShuffle) "ON" else "OFF"}",
                                modifier = Modifier.padding(top = 3.dp),
                                size = 9.5.sp,
                                color = PulseColors.ink60,
                                letterSpacing = 0.8.sp,
                                maxLines = 1,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .background(PulseColors.paper)
                                .border(2.dp, PulseColors.ink)
                                .clickable { showQueue = false }
                                .testTag("queue-close"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("\u2715", color = PulseColors.ink, fontSize = 16.sp)
                        }
                    }
                    // queueToggles: wrapping row, gap 8, paddingVertical 12,
                    // 2dp ink bottom rule.
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .drawBehind {
                                val stroke = 2.dp.toPx()
                                drawRect(
                                    color = PulseColors.ink,
                                    topLeft = Offset(0f, size.height - stroke),
                                    size = Size(size.width, stroke),
                                )
                            }
                            .testTag("queue-pills")
                            .padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        QueuePill("SMART SHUFFLE", smartShuffle, "queue-pill-smart-shuffle") {
                            val next = !smartShuffle
                            smartShuffle = next
                            toastController.show(
                                if (next) "SMART SHUFFLE ON \u2014 TSF AI IS MIXING IN PICKS" else "SMART SHUFFLE OFF",
                                "sparkles-outline",
                            )
                            persistSetting("COULD NOT SAVE SMART SHUFFLE") { env.setSmartShuffle(next) }
                        }
                        QueuePill("AUTOPLAY", autoplay, "queue-pill-autoplay") {
                            val next = !autoplay
                            autoplay = next
                            toastController.show(
                                if (next) "AUTOPLAY ON \u2014 RADIO KEEPS THE MUSIC GOING" else "AUTOPLAY OFF",
                                if (next) "radio-outline" else "pause",
                            )
                            persistSetting("COULD NOT SAVE AUTOPLAY") { env.setAutoplay(next) }
                        }
                        QueuePill(sleepLabel, sleepArmed, "sleep-pill-btn") { showSleep = true }
                        QueuePill("SMART VOL", smartVolume, "queue-pill-smart-volume") {
                            val next = !smartVolume
                            smartVolume = next
                            persistSetting("COULD NOT SAVE SMART VOLUME") { env.setSmartVolume(next) }
                        }
                        QueuePill("HAPTICS", !reducedHaptics, "queue-pill-haptics") {
                            val next = !reducedHaptics
                            reducedHaptics = next
                            persistSetting("COULD NOT SAVE HAPTICS") { env.setReducedHaptics(next) }
                        }
                        QueuePill(
                            "GENRE ${hapticGenre.name}",
                            hapticGenre != PulseHapticGenre.OFF,
                            "queue-pill-haptic-genre",
                        ) {
                            val next = hapticGenre.cycled()
                            hapticGenre = next
                            toastController.show("GENRE HAPTICS \u00B7 ${next.name}", "pulse")
                            persistSetting("COULD NOT SAVE GENRE HAPTICS") { env.setHapticGenreMode(next) }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    if (upNext.size >= QueueVibe.MIN_TRACKS) {
                        QueueAction(
                            label = "SHUFFLE BY VIBE",
                            testId = "vibe-sort-btn",
                            icon = "\u2248",
                        ) {
                            val features = env.features
                            val pinned = env.pinnedQueueIds.toList()
                            val current = active
                            val res = optimizeQueueByVibe(
                                tracks = queue,
                                features = features,
                                pinned = pinned,
                                seedEnergy = current?.let { features[it.id] },
                            )
                            if (res.order.isEmpty()) {
                                toastController.show("NOTHING TO REORDER YET", "information-circle-outline")
                            } else {
                                scope.launch {
                                    env.replaceQueue(res.order)
                                    if (stepWithinBound(res.largestStep)) {
                                        toastController.show("SHUFFLED BY VIBE \u00B7 ${res.order.size} TRACKS", "pulse")
                                    } else {
                                        val pct = round(res.largestStep * 100).toInt()
                                        toastController.show(
                                            "SHUFFLED BY VIBE \u00B7 CLOSEST MIX \u00B7 MAX JUMP $pct%",
                                            "pulse",
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        MonoText(
                            "QUEUE ${upNext.size}/4 \u2014 SHUFFLE BY VIBE NEEDS 4 UPCOMING TRACKS",
                            modifier = Modifier.padding(vertical = 6.dp),
                            size = 8.sp,
                            color = PulseColors.ink40,
                            letterSpacing = 0.8.sp,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    if (!intelOff) {
                        QueueAction(
                            label = if (surpriseBusy) "PICKING\u2026" else "\u2728 SURPRISE ME",
                            testId = "surprise-me-btn",
                            icon = "\u2726",
                            accent = true,
                            enabled = !surpriseBusy,
                        ) {
                            if (surpriseBusy) return@QueueAction
                            surpriseBusy = true
                            scope.launch {
                                try {
                                    val pick = env.surprisePick()
                                    if (pick == null) {
                                        toastController.show("NO SURPRISE FOUND \u2014 PLAY MORE MUSIC FIRST", "information-circle-outline")
                                    } else {
                                        val rest = queue.filter { it.id != pick.id && it.id != active?.id }
                                        val nextQueue = listOfNotNull(active) + pick + rest
                                        env.replaceQueue(nextQueue)
                                        toastController.show("Playing a surprise pick \u2014 see if it sticks", "sparkles-outline")
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (e: Exception) {
                                    toastController.show("THE SURPRISE GOT AWAY \u2014 TRY AGAIN", "alert-outline")
                                } finally {
                                    surpriseBusy = false
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    QueueAction(
                        label = "SHARE AS CONCERT",
                        testId = "concert-share-btn",
                        icon = "\u25C9",
                    ) {
                        if (queue.isEmpty()) {
                            toastController.show("NOTHING TO SHARE YET \u2014 QUEUE SOME SONGS", "information-circle-outline")
                        } else if (queue.size > ConcertSpec.MAX_TRACKS) {
                            toastController.show("THE ROOM IS FULL \u2014 CONCERT CODES CARRY 50 SONGS", "information-circle-outline")
                        } else {
                            val code = ConcertSpec.encode(queue, now() + ConcertSpec.SHARE_LEAD_IN_MS)
                            if (code == null) {
                                toastController.show("THE CODE WOULD BE TOO BIG \u2014 SHARE A SMALLER QUEUE", "information-circle-outline")
                            } else {
                                val message =
                                    "CONCERT CODE \u2014 start this queue together (\u00B1500ms clock drift is real):\n\n$code"
                                val host = effectiveShareHost
                                scope.launch {
                                    val shared = try {
                                        host.shareText(message)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (e: Exception) {
                                        false
                                    }
                                    if (!shared) {
                                        toastController.show("COULD NOT SHARE THE CONCERT CODE", "alert-outline")
                                    }
                                }
                            }
                        }
                    }
                    // engineRow (speed / transition): 16dp inset, 10dp top,
                    // gap 6; labels 8.5 ink60 ls2, chips 1.5 ink 10x6,
                    // limitation notes 7.5 ink40 ls0.6.
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MonoText("SPEED", size = 8.5.sp, color = PulseColors.ink60, bold = true, letterSpacing = 2.sp)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            PlaybackRateSpec.ALLOWED.forEach { r ->
                                EngineChip(
                                    label = "${r.toString().removeSuffix(".0")}\u00D7",
                                    testId = "speed-chip-${r.toString().removeSuffix(".0")}",
                                    active = rate == r,
                                ) {
                                    rate = r
                                    scope.launch { env.setPlaybackRate(r) }
                                }
                            }
                        }
                        MonoText(
                            "PITCH STAYS NATURAL \u00B7 ENGINE TIME-STRETCH",
                            size = 7.5.sp,
                            color = PulseColors.ink40,
                            letterSpacing = 0.6.sp,
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MonoText("TRANSITION", size = 8.5.sp, color = PulseColors.ink60, bold = true, letterSpacing = 2.sp)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            CrossfadeSpec.CHOICES_SECONDS.forEach { s ->
                                EngineChip(
                                    label = if (s == 0) "OFF" else "${s}S",
                                    testId = "crossfade-chip-$s",
                                    active = xfade == s,
                                ) {
                                    xfade = s
                                    scope.launch { env.setCrossfadeSeconds(s) }
                                }
                            }
                        }
                        MonoText(
                            "VOLUME FADE AT TRACK END \u00B7 NO AUDIO OVERLAP",
                            size = 7.5.sp,
                            color = PulseColors.ink40,
                            letterSpacing = 0.6.sp,
                        )
                    }
                    if (active != null) {
                        // queueCurrentRow: 12dp gap, paddingVertical 10,
                        // 40dp ink EQ block with 10dp inner inset.
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 10.dp)
                                .testTag("queue-now-row"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .background(PulseColors.ink)
                                    .testTag("queue-eq-block")
                                    .padding(end = 10.dp, bottom = 10.dp),
                                contentAlignment = Alignment.BottomEnd,
                            ) {
                                EqualizerBars(size = 16, playing = state.isPlaying)
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                MonoText(
                                    active.title,
                                    size = 10.sp,
                                    color = PulseColors.ink,
                                    bold = true,
                                    letterSpacing = 0.8.sp,
                                    maxLines = 1,
                                )
                                MonoText(
                                    active.artist,
                                    modifier = Modifier.padding(top = 2.dp),
                                    size = 9.5.sp,
                                    color = PulseColors.ink40,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = 20.dp),
                    ) {
                        // secLabel: 12dp top, 4dp bottom, 2dp ink rule.
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            MonoText("NEXT UP", size = 9.5.sp, color = PulseColors.ink60, bold = true, letterSpacing = 2.2.sp)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(2.dp)
                                    .background(PulseColors.ink)
                                    .testTag("queue-next-rule"),
                            )
                        }
                        if (upNext.isEmpty()) {
                            Text(
                                text = "NOTHING QUEUED \u2014 SONGS YOU ADD WILL APPEAR HERE",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 20.dp),
                                color = PulseColors.ink60,
                                fontFamily = PulseFonts.spaceMono,
                                fontSize = 10.sp,
                                letterSpacing = 0.6.sp,
                                textAlign = TextAlign.Center,
                            )
                        } else {
                            upNext.forEachIndexed { i, track ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("queue-row-${track.id}")
                                        .drawBehind {
                                            val stroke = 1.dp.toPx()
                                            drawRect(
                                                color = PulseColors.ink16,
                                                topLeft = Offset(0f, size.height - stroke),
                                                size = Size(size.width, stroke),
                                            )
                                        }
                                        .padding(vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    MonoText(
                                        (i + 1).toString().padStart(2, '0'),
                                        modifier = Modifier.width(22.dp),
                                        size = 10.sp,
                                        color = PulseColors.ink40,
                                        bold = true,
                                    )
                                    Artwork(uri = track.artwork, seed = track.id, size = 40.dp)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = (if (track.isRecommended) "\u2726 " else "") +
                                                track.title.uppercase(Locale.ROOT),
                                            color = PulseColors.ink,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.5.sp,
                                            letterSpacing = 0.2.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        MonoText(
                                            track.artist.uppercase(Locale.ROOT),
                                            modifier = Modifier.padding(top = 2.dp),
                                            size = 9.5.sp,
                                            color = PulseColors.ink40,
                                            maxLines = 1,
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clickable { scope.launch { env.removeFromQueue(track.id) } }
                                            .padding(6.dp)
                                            .testTag("queue-remove-${track.id}"),
                                    ) {
                                        Text("\u2715", color = PulseColors.ink40, fontSize = 17.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showSleep) {
            PlayerSheetCard(
                testId = "sleep-sheet",
                title = "Sleep Timer",
                subtitle = if (sleepArmed) {
                    "MUSIC STOPS IN ${maxOf(1L, ceil((sleepState.endAt!! - sleepNow) / 60000.0).toLong())} MIN \u00B7 FADES THE LAST 8S"
                } else {
                    "THE QUEUE WAVES GOODNIGHT \u2014 NO SUDDEN SILENCE"
                },
                onClose = { showSleep = false },
            ) {
                SleepTimerSpec.CHOICES_MINUTES.forEach { m ->
                    SleepOptButton(
                        label = "$m MIN",
                        testId = "sleep-option-$m",
                        active = sleepArmed && sleepState.minutes == m,
                        onClick = {
                            sleepEngine.arm(m)
                            sleepNow = currentNow()
                            sleepState = sleepEngine.state
                        },
                    )
                }
                SleepOptButton(
                    label = "TURN OFF",
                    testId = "sleep-off",
                    active = false,
                    color = PulseColors.ink40,
                    onClick = {
                        sleepEngine.cancel()
                        sleepNow = currentNow()
                        sleepState = sleepEngine.state
                    },
                )
            }
        }

        if (showFocus) {
            PlayerSheetCard(
                testId = "focus-sheet",
                title = "Focus",
                subtitle = "QUEUES CALM MUSIC (WHEN THE CATALOG HAS SOME) AND STRIPS THE SCREEN \u2014 AT ZERO THE VOLUME FADES TO SILENCE",
                onClose = { showFocus = false },
            ) {
                FocusModeSpec.CHOICES_MINUTES.forEach { m ->
                    SleepOptButton(
                        label = "$m MIN",
                        testId = "focus-option-$m",
                        active = m == FocusModeSpec.DEFAULT_MINUTES,
                        onClick = { armFocus(m) },
                    )
                }
            }
        }

        // TS PlayerScreen "more menu" (SAVE): TrackMenu with song radio and
        // Share injected above the shared actions.
        PulseTrackMenu(
            track = active,
            visible = showMore,
            env = env,
            toast = toastController,
            bookmarks = bookmarks,
            onClose = { showMore = false },
            extraActions = if (active != null) {
                listOf(
                    PulseTrackMenuExtraAction(
                        icon = if (radioLoading) "sync" else TrackMenuSpec.ICON_RADIO,
                        label = if (radioLoading) "Building radio\u2026" else "Go to song radio",
                        onPress = {
                            showMore = false
                            startRadio()
                        },
                    ),
                    PulseTrackMenuExtraAction(
                        icon = "share-outline",
                        label = "Share",
                        onPress = {
                            showMore = false
                            startShare()
                        },
                    ),
                )
            } else {
                emptyList()
            },
        )

        ToastHost(controller = toastController)
    }
}

@Composable
private fun PlayerControlButton(
    label: String,
    testId: String,
    onClick: () -> Unit,
    active: Boolean = false,
    repeatOne: Boolean = false,
    iconSize: TextUnit = 19.sp,
) {
    Box(
        modifier = Modifier
            .size(42.dp)
            .background(if (active) PulseColors.acid else Color.Transparent)
            .border(2.dp, if (active) PulseColors.ink else Color.Transparent)
            .clickable(onClick = onClick)
            .testTag(testId)
            .semantics {
                contentDescription = label
                selected = active
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = PulseColors.ink, fontSize = iconSize)
        if (repeatOne) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 5.dp, y = 3.dp)
                    .size(7.dp)
                    .background(PulseColors.orange)
                    .testTag("player-repeat-one"),
            )
        }
    }
}

@Composable
private fun SleepOptButton(
    label: String,
    testId: String,
    active: Boolean,
    color: Color = PulseColors.ink,
    onClick: () -> Unit,
) {
    // sleepOpt: 2dp ink border, 14x10 padding, 11sp bold label, acid if on.
    Box(
        modifier = Modifier
            .background(if (active) PulseColors.acid else PulseColors.paper)
            .border(2.dp, PulseColors.ink)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag(testId)
            .semantics {
                contentDescription = label
                selected = active
            },
    ) {
        MonoText(label, size = 11.sp, color = color, bold = true)
    }
}

@Composable
private fun FocusActionButton(label: String, testId: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .background(PulseColors.paper)
            .border(2.dp, PulseColors.ink)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp)
            .testTag(testId)
            .semantics { contentDescription = label },
    ) {
        MonoText(label, size = 10.sp, color = PulseColors.ink, bold = true)
    }
}

@Composable
private fun FootButton(label: String, testId: String, icon: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clickable(onClick = onClick)
            .testTag(testId),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(icon, color = PulseColors.ink60, fontSize = 17.sp)
        MonoText(
            label,
            modifier = Modifier.padding(top = 3.dp),
            size = 8.5.sp,
            color = PulseColors.ink60,
            bold = true,
            letterSpacing = 1.4.sp,
        )
    }
}

@Composable
private fun QueuePill(label: String, active: Boolean, testId: String, onClick: () -> Unit) {
    // qPill: 1.5 ink border, 13x7 padding, 6 gap, 8dp square switch, 10sp label.
    Row(
        modifier = Modifier
            .background(if (active) PulseColors.acid else PulseColors.paper)
            .border(1.5.dp, PulseColors.ink)
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 7.dp)
            .testTag(testId)
            .semantics { selected = active },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(if (active) PulseColors.orange else PulseColors.ink40)
                .testTag("$testId-switch"),
        )
        MonoText(label, size = 10.sp, color = PulseColors.ink, bold = true, letterSpacing = 0.8.sp)
    }
}

@Composable
private fun QueueAction(
    label: String,
    testId: String,
    icon: String,
    accent: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    // vibeSortBtn: 2dp ink (orange + paper for SURPRISE ME), 12x7 padding,
    // 7dp icon gap, 9sp bold ls 1.6 label; hugs its content width. Pressed
    // feedback lowers opacity to 0.6 (TS Pressable) and busy state to 0.4
    // while disabling presses.
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Row(
        modifier = Modifier
            .graphicsLayer { alpha = QueueActionSpec.alpha(enabled, pressed) }
            .background(if (accent) PulseColors.paper else PulseColors.paper2)
            .border(2.dp, if (accent) PulseColors.orange else PulseColors.ink)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 7.dp)
            .testTag(testId),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Text(icon, color = PulseColors.ink, fontSize = 14.sp)
        MonoText(label, size = 9.sp, color = PulseColors.ink, bold = true, letterSpacing = 1.6.sp)
    }
}

@Composable
private fun EngineChip(label: String, testId: String, active: Boolean, onClick: () -> Unit) {
    // chip: 1.5 ink border, 10x6 padding, 9.5 bold label, acid when active.
    Box(
        modifier = Modifier
            .background(if (active) PulseColors.acid else Color.Transparent)
            .border(1.5.dp, PulseColors.ink)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag(testId)
            .semantics {
                contentDescription = label
                selected = active
            },
    ) {
        MonoText(label, size = 9.5.sp, color = PulseColors.ink, bold = true)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BoxScope.PlayerSheetCard(
    testId: String,
    title: String,
    subtitle: String,
    onClose: () -> Unit,
    options: @Composable () -> Unit,
) {
    // sleepSheet: bottom sheet, 3dp ink top rule, 16/20/24 padding;
    // queueHeaderRow: 2dp ink bottom rule + 10dp paddingBottom; chevBtn 38dp;
    // sleepOpts: FlowRow paddingTop 14, gap 8.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PulseColors.ink.copy(alpha = 0.45f))
            .clickable(onClick = onClose),
    )
    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .background(PulseColors.paper)
            .testTag(testId),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(PulseColors.ink)
                    .testTag("$testId-top-rule"),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            val stroke = 2.dp.toPx()
                            drawRect(
                                color = PulseColors.ink,
                                topLeft = Offset(0f, size.height - stroke),
                                size = Size(size.width, stroke),
                            )
                        }
                        .testTag("$testId-header")
                        .padding(bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            title.uppercase(Locale.ROOT),
                            modifier = Modifier.testTag("$testId-title"),
                            color = PulseColors.ink,
                            fontFamily = PulseFonts.display,
                            fontSize = 18.sp,
                        )
                        MonoText(
                            subtitle,
                            modifier = Modifier
                                .padding(top = 3.dp)
                                .testTag("$testId-subtitle"),
                            size = 9.5.sp,
                            color = PulseColors.ink60,
                            letterSpacing = 0.8.sp,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .background(PulseColors.paper)
                            .border(2.dp, PulseColors.ink)
                            .clickable(onClick = onClose)
                            .testTag("$testId-close"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("\u2715", color = PulseColors.ink, fontSize = 16.sp)
                    }
                }
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    options()
                }
            }
        }
    }
}
