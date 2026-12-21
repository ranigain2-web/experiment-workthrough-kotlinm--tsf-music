package com.tsf.music.feature.core.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.CssColor
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.designsystem.orangeShadow
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.contracts.PulsePlaybackEnv
import com.tsf.music.feature.core.contracts.skipNext
import com.tsf.music.feature.core.contracts.togglePlayback
import com.tsf.music.feature.core.player.miniDisplay
import kotlinx.coroutines.launch
import kotlin.math.min

/** PULSE mini-bar geometry / timing literals (F25). */
object MiniPlayerSpec {
    const val ART_SIZE_DP = 38
    const val EQ_BAR_DURATION_MS = 900
    const val EQ_BAR_COUNT = 3
    const val TITLE_FONT_SIZE_SP = 12.5f
    const val TITLE_LETTER_SPACING_SP = 0.3f
    const val META_FONT_SIZE_SP = 9.5f
    const val PROGRESS_HEIGHT_DP = 4
    const val PROGRESS_TRACK = "rgba(244,241,234,0.18)"
    const val EQ_OVERLAY = "rgba(22,21,19,0.55)"
    const val ART_BORDER = "rgba(244,241,234,0.4)"
    const val SPINNER_TRACK = "rgba(244,241,234,0.3)"
    const val HORIZONTAL_MARGIN_DP = 12

    /** TS MiniPlayer.tsx `hitSlop={10}` vertical expansion on icon controls. */
    const val HIT_SLOP_VERTICAL_DP = 10
}

fun miniProgressPct(positionMs: Long, durationMs: Long): Double =
    if (durationMs > 0L) min(1.0, positionMs.toDouble() / durationMs.toDouble()) else 0.0

/** TS TrackRow `EqualizerBars` literals: staggered rise/fall loops, static at rest. */
object EqualizerBarsSpec {
    const val BAR_COUNT = 3
    const val GAP_DP = 2.5f
    const val MIN_BAR_WIDTH_DP = 2.5f
    const val WIDTH_DIVISOR = 5.5f
    const val MIN_SCALE = 0.25f
    const val RISE_BASE_MS = 320
    const val RISE_STEP_MS = 110
    const val FALL_BASE_MS = 290
    const val FALL_STEP_MS = 90
    val RESTING_SCALES = listOf(0.3f, 0.65f, 0.45f)

    fun riseMs(index: Int): Int = RISE_BASE_MS + index * RISE_STEP_MS
    fun fallMs(index: Int): Int = FALL_BASE_MS + index * FALL_STEP_MS
    fun barWidthDp(size: Int): Float = maxOf(MIN_BAR_WIDTH_DP, size / WIDTH_DIVISOR)
}

/** 3-bar acid equalizer — TS TrackRow `EqualizerBars`: staggered loops, static at rest. */
@Composable
fun EqualizerBars(
    modifier: Modifier = Modifier,
    size: Int = 14,
    color: Color = PulseColors.acid,
    playing: Boolean = true,
) {
    val bars = remember { EqualizerBarsSpec.RESTING_SCALES.map { Animatable(it) } }
    LaunchedEffect(playing) {
        if (!playing) return@LaunchedEffect
        bars.forEachIndexed { i, bar ->
            launch {
                while (true) {
                    bar.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = EqualizerBarsSpec.riseMs(i),
                            easing = LinearEasing,
                        ),
                    )
                    bar.animateTo(
                        targetValue = EqualizerBarsSpec.MIN_SCALE,
                        animationSpec = tween(
                            durationMillis = EqualizerBarsSpec.fallMs(i),
                            easing = LinearEasing,
                        ),
                    )
                }
            }
        }
    }
    val scales = if (playing) bars.map { it.value } else EqualizerBarsSpec.RESTING_SCALES
    Row(
        modifier = modifier
            .height(size.dp)
            .testTag("equalizer-bars"),
        horizontalArrangement = Arrangement.spacedBy(EqualizerBarsSpec.GAP_DP.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        scales.forEachIndexed { i, scale ->
            Box(
                modifier = Modifier
                    .width(EqualizerBarsSpec.barWidthDp(size).dp)
                    .height((size * scale).dp)
                    .background(color)
                    .testTag("equalizer-bar-$i"),
            )
        }
    }
}

/**
 * Stateless PULSE MiniPlayer: ink bar, orange shadow 4, 38dp art with EQ
 * scrim while playing, TUNING IN optimistic plant, heart/toggle/next,
 * 4px acid progress.
 */
@Composable
fun MiniPlayer(
    active: Track?,
    optimistic: Track?,
    isPlaying: Boolean,
    loading: Boolean,
    favorites: Set<String>,
    positionMs: Long,
    durationMs: Long,
    onOpen: () -> Unit,
    onToggleLike: (Track) -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val display = miniDisplay(active, optimistic)
    val shown = display.shown ?: return
    val tuning = display.tuning
    val isFav = favorites.contains(shown.id)
    val pct = miniProgressPct(positionMs, durationMs)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MiniPlayerSpec.HORIZONTAL_MARGIN_DP.dp)
            .orangeShadow(4.dp)
            .clip(RoundedCornerShape(0.dp))
            .background(PulseColors.ink),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    if (pressed) Color(0x0FF4F1EA) else Color.Transparent,
                )
                .clickable(interactionSource = interaction, indication = null, onClick = onOpen)
                .padding(vertical = 9.dp, horizontal = 12.dp)
                .testTag("mini-player"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            Box {
                Artwork(
                    uri = shown.artwork,
                    seed = shown.id,
                    size = MiniPlayerSpec.ART_SIZE_DP.dp,
                    bordered = true,
                    borderColor = CssColor.parse(MiniPlayerSpec.ART_BORDER),
                    borderWidth = 1.5.dp,
                    backgroundColor = PulseColors.paper2,
                )
                if (isPlaying) {
                    Box(
                        modifier = Modifier
                            .size(MiniPlayerSpec.ART_SIZE_DP.dp)
                            .background(CssColor.parse(MiniPlayerSpec.EQ_OVERLAY))
                            .padding(6.dp)
                            .testTag("mini-eq-overlay"),
                        contentAlignment = Alignment.BottomEnd,
                    ) {
                        EqualizerBars(size = 12)
                    }
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = shown.title.uppercase(),
                    color = PulseColors.onInk,
                    style = TextStyle(
                        fontFamily = PulseFonts.archivo,
                        fontWeight = FontWeight.Bold,
                        fontSize = MiniPlayerSpec.TITLE_FONT_SIZE_SP.sp,
                        letterSpacing = MiniPlayerSpec.TITLE_LETTER_SPACING_SP.sp,
                    ),
                    maxLines = 1,
                )
                if (tuning) {
                    Row(
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .testTag("mini-tuning"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(RoundedCornerShape(1.dp))
                                .background(PulseColors.acid),
                        )
                        MonoText(
                            text = "TUNING IN\u2026",
                            size = 9.5.sp,
                            color = PulseColors.acid,
                            bold = true,
                            letterSpacing = 1.4.sp,
                        )
                    }
                } else {
                    MonoText(
                        text = shown.artist,
                        modifier = Modifier.padding(top = 1.dp),
                        size = 9.5.sp,
                        color = PulseColors.onInk60,
                        maxLines = 1,
                    )
                }
            }
            MiniIconButton(
                testId = "mini-like",
                label = "Like",
                onClick = { onToggleLike(shown) },
                modifier = Modifier.semantics { contentDescription = "Like" },
            ) {
                Text(
                    text = if (isFav) "\u2665" else "\u2661",
                    color = if (isFav) PulseColors.orange else PulseColors.onInk,
                    fontSize = 19.sp,
                )
            }
            MiniIconButton(
                testId = "mini-toggle",
                label = "Play",
                onClick = onTogglePlay,
                modifier = Modifier.semantics { contentDescription = "Play" },
            ) {
                if (loading || tuning) {
                    Spinner16()
                } else {
                    Text(
                        text = if (isPlaying) "\u275A\u275A" else "\u25B6",
                        color = PulseColors.onInk,
                        fontSize = 21.sp,
                    )
                }
            }
            MiniIconButton(
                testId = "mini-next",
                label = "Next",
                onClick = onNext,
                modifier = Modifier.semantics { contentDescription = "Next" },
            ) {
                Text(
                    text = "\u23ED",
                    color = PulseColors.onInk,
                    fontSize = 18.sp,
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(MiniPlayerSpec.PROGRESS_HEIGHT_DP.dp)
                .background(CssColor.parse(MiniPlayerSpec.PROGRESS_TRACK)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(pct.toFloat())
                    .height(MiniPlayerSpec.PROGRESS_HEIGHT_DP.dp)
                    .background(PulseColors.acid)
                    .testTag("mini-progress-fill"),
            )
        }
    }
}

/**
 * Overrides only the touch target height so hitSlop stays virtual: layout
 * bounds, visual bounds and the 48dp horizontal minimum are preserved.
 */
private class MiniHitSlopViewConfiguration(
    private val delegate: ViewConfiguration,
    override val minimumTouchTargetSize: DpSize,
) : ViewConfiguration by delegate

@Composable
private fun MiniIconButton(
    testId: String,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val baseConfig = LocalViewConfiguration.current
    val density = LocalDensity.current
    var layoutHeightPx by remember { mutableIntStateOf(0) }
    val hitConfig = remember(baseConfig, density, layoutHeightPx) {
        val base = baseConfig.minimumTouchTargetSize
        val expandedHeight = if (layoutHeightPx > 0) {
            with(density) { layoutHeightPx.toDp() } + MiniPlayerSpec.HIT_SLOP_VERTICAL_DP.dp * 2
        } else {
            base.height
        }
        MiniHitSlopViewConfiguration(baseConfig, DpSize(base.width, expandedHeight))
    }
    CompositionLocalProvider(LocalViewConfiguration provides hitConfig) {
        Box(
            modifier = Modifier.onSizeChanged {
                if (layoutHeightPx != it.height) layoutHeightPx = it.height
            },
        ) {
            Box(
                modifier = modifier
                    .clickable(onClick = onClick)
                    .testTag(testId)
                    .semantics { contentDescription = label }
                    .padding(7.dp),
                contentAlignment = Alignment.Center,
            ) {
                content()
            }
        }
    }
}

@Composable
private fun Spinner16() {
    Canvas(
        modifier = Modifier
            .size(16.dp)
            .testTag("mini-spinner"),
    ) {
        val stroke = 2.dp.toPx()
        drawArc(
            color = CssColor.parse(MiniPlayerSpec.SPINNER_TRACK),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(stroke / 2f, stroke / 2f),
            size = Size(size.width - stroke, size.height - stroke),
            style = Stroke(width = stroke),
        )
        drawArc(
            color = PulseColors.acid,
            startAngle = -90f,
            sweepAngle = 270f,
            useCenter = false,
            topLeft = Offset(stroke / 2f, stroke / 2f),
            size = Size(size.width - stroke, size.height - stroke),
            style = Stroke(width = stroke, cap = StrokeCap.Butt),
        )
    }
}

/** Stateful wrapper reading the playback env, wired to the model controller. */
@Composable
fun PulseMiniPlayer(
    env: PulsePlaybackEnv,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by env.controller.state.collectAsState()
    val tuning by env.tuning.collectAsState()
    val optimistic by env.optimistic.collectAsState()
    val favorites by env.favorites.collectAsState()
    val loading by env.loading.collectAsState()
    val scope = rememberCoroutineScope()
    val active = state.currentTrack
    MiniPlayer(
        active = active,
        optimistic = optimistic,
        isPlaying = state.isPlaying,
        loading = loading,
        favorites = favorites,
        positionMs = state.positionMs,
        durationMs = state.durationMs,
        onOpen = onOpen,
        onToggleLike = { track -> scope.launch { env.toggleFavorite(track) } },
        onTogglePlay = { scope.launch { env.controller.togglePlayback(state.isPlaying) } },
        onNext = { scope.launch { env.controller.skipNext() } },
        modifier = modifier,
    )
}
