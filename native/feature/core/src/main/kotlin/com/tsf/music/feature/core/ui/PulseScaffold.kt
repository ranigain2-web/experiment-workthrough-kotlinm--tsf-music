package com.tsf.music.feature.core.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.tsf.music.core.designsystem.CssColor
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.components.Artwork
import com.tsf.music.feature.core.components.EqualizerBars
import com.tsf.music.feature.core.contracts.PulseMetaOverride
import com.tsf.music.feature.core.contracts.PulsePlaybackEnv
import com.tsf.music.feature.core.contracts.applyMetaOverride
import java.util.Locale

enum class PulseTab(val label: String, val testId: String) {
    HOME("FRONT", "tab-home"),
    SEARCH("INDEX", "tab-search"),
    LIBRARY("CRATES", "tab-library"),
    WIRE("WIRE", "tab-wire"),
}

object PulseTabSpec {
    const val BAR_HEIGHT_DP = 66
    const val BORDER_TOP_DP = 2
    const val LABEL_SIZE_SP = 9.5f
    const val LABEL_LETTER_SPACING_SP = 1.2f
    const val NAVDOT_SIZE_DP = 5
    const val MINI_GAP_DP = 6

    val LABELS: List<String> = PulseTab.entries.map { it.label }
    val TEST_IDS: List<String> = PulseTab.entries.map { it.testId }

    fun miniPlayerBottomOffsetDp(insetsBottomDp: Int): Int =
        BAR_HEIGHT_DP + insetsBottomDp + MINI_GAP_DP
}

@Composable
fun PulseTabBar(
    active: PulseTab,
    onSelect: (PulseTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(PulseTabSpec.BAR_HEIGHT_DP.dp + bottomInset)
            .background(PulseColors.paper)
            .drawBehind {
                val stroke = PulseTabSpec.BORDER_TOP_DP.dp.toPx()
                drawRect(
                    color = PulseColors.ink,
                    topLeft = Offset.Zero,
                    size = Size(size.width, stroke),
                )
            }
            .padding(bottom = bottomInset)
            .testTag("pulse-tab-bar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PulseTab.entries.forEach { tab ->
            val selected = tab == active
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable { onSelect(tab) }
                    .semantics { contentDescription = tab.label }
                    .testTag(tab.testId),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                MonoText(
                    text = tab.label,
                    size = PulseTabSpec.LABEL_SIZE_SP.sp,
                    color = if (selected) PulseColors.ink else PulseColors.ink40,
                    bold = selected,
                    letterSpacing = PulseTabSpec.LABEL_LETTER_SPACING_SP.sp,
                )
                if (selected) {
                    Box(
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .size(PulseTabSpec.NAVDOT_SIZE_DP.dp)
                            .clip(RectangleShape)
                            .background(PulseColors.orange)
                            .testTag("tab-navdot"),
                    )
                }
            }
        }
    }
}

/**
 * Paper shell with bottom tab bar and the mini-player floating 6dp above
 * it (bottom = 66 + insets + 6).
 */
@Composable
fun PulseScaffold(
    activeTab: PulseTab,
    onSelectTab: (PulseTab) -> Unit,
    modifier: Modifier = Modifier,
    showChrome: Boolean = true,
    miniPlayer: @Composable () -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier = modifier.fillMaxSize().background(PulseColors.paper)) {
        Box(modifier = Modifier.fillMaxSize(), content = content)
        if (showChrome) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = PulseTabSpec.MINI_GAP_DP.dp),
                ) {
                    miniPlayer()
                }
                PulseTabBar(active = activeTab, onSelect = onSelectTab)
            }
        }
    }
}

/** Shared PULSE section label (mono bold letter-spaced + rule). */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        MonoText(
            text = text,
            size = 9.5.sp,
            color = PulseColors.ink60,
            bold = true,
            letterSpacing = 2.2.sp,
        )
        Box(
            modifier = Modifier
                .padding(top = 4.dp)
                .fillMaxWidth()
                .height(2.dp)
                .background(PulseColors.ink),
        )
    }
}

/** Small reusable chip used across screens (inverse = acid fill + ink border). */
@Composable
fun PulseChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    testId: String? = null,
    accent: Boolean = false,
) {
    val bg = when {
        active -> PulseColors.acid
        accent -> PulseColors.orange
        else -> PulseColors.paper
    }
    Box(
        modifier = modifier
            .clip(RectangleShape)
            .background(bg)
            .drawBehind {
                val stroke = 2.dp.toPx()
                drawRect(
                    color = PulseColors.ink,
                    topLeft = Offset.Zero,
                    size = Size(size.width, size.height),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke),
                )
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .then(if (testId != null) Modifier.testTag(testId) else Modifier)
            .semantics { contentDescription = label },
    ) {
        MonoText(
            text = label,
            size = 9.5.sp,
            color = PulseColors.ink,
            bold = true,
            letterSpacing = 0.8.sp,
        )
    }
}

/** Row with a single bordered mono metadata line. */
@Composable
fun MonoMeta(text: String, modifier: Modifier = Modifier, color: androidx.compose.ui.graphics.Color = PulseColors.ink60) {
    MonoText(
        text = text,
        modifier = modifier,
        size = 9.5.sp,
        color = color,
        letterSpacing = 0.6.sp,
    )
}

@Composable
fun RowScope.SpacerWeight() {
    Box(modifier = Modifier.weight(1f))
}

/** Playback highlight fed into [SongRow] from a screen's injected env. */
data class SongRowPlaybackState(
    val activeTrackId: String? = null,
    val isPlaying: Boolean = false,
)

/**
 * TS `TrackRow` reads `usePlayer()` directly, so any row inside a provider
 * shows the active EQ block. Native screens take the env optionally; without
 * one the row stays inactive rather than inventing playback state.
 */
@Composable
fun rememberSongRowPlaybackState(env: PulsePlaybackEnv?): SongRowPlaybackState {
    if (env == null) return SongRowPlaybackState()
    val state by env.controller.state.collectAsState()
    return SongRowPlaybackState(
        activeTrackId = state.currentTrack?.id,
        isPlaying = state.isPlaying,
    )
}

private val EmptyMetaOverridesFlow: StateFlow<Map<String, PulseMetaOverride>> =
    MutableStateFlow(emptyMap())

/**
 * Subscribe to the live metadata display lens. Production env publishes
 * updates from the real `MetaOverrides` cache so rows/player recompose
 * immediately after save/remove.
 */
@Composable
fun rememberMetaOverrides(env: PulsePlaybackEnv?): Map<String, PulseMetaOverride> {
    val overrides by (env?.metaOverrides ?: EmptyMetaOverridesFlow).collectAsState()
    return overrides
}

/** PULSE track-row literals — verbatim from `src/components/TrackRow.tsx`. */
object SongRowSpec {
    const val PADDING_HORIZONTAL_DP = 18
    const val PADDING_VERTICAL_DP = 11
    const val GAP_DP = 12
    const val MIN_HEIGHT_DP = 66
    const val DIVIDER_HEIGHT_DP = 1
    const val ART_SIZE_DP = 44
    const val EQ_SIZE_DP = 18
    const val EQ_PADDING_DP = 11
    const val INDEX_WIDTH_DP = 24
    const val INDEX_FONT_SIZE_SP = 10f
    const val INDEX_LINE_HEIGHT_SP = 12f
    const val TITLE_FONT_SIZE_SP = 13.5f
    const val TITLE_LINE_HEIGHT_SP = 16f
    const val TITLE_LETTER_SPACING_SP = 0.2f
    const val TITLE_ROW_GAP_DP = 6
    const val REASON_MARGIN_TOP_DP = 3
    const val REASON_PADDING_HORIZONTAL_DP = 6
    const val REASON_PADDING_VERTICAL_DP = 1
    const val REASON_FONT_SIZE_SP = 8.5f
    const val REASON_LINE_HEIGHT_SP = 10.5f
    const val REASON_LETTER_SPACING_SP = 0.8f
    const val SUB_ROW_MARGIN_TOP_DP = 2
    const val SUBTITLE_FONT_SIZE_SP = 10f
    const val SUBTITLE_LINE_HEIGHT_SP = 12f
    const val SUBTITLE_LETTER_SPACING_SP = 0.4f
    const val PREVIEW_FONT_SIZE_SP = 8.5f
    const val PREVIEW_LINE_HEIGHT_SP = 10.5f
    const val PREVIEW_LETTER_SPACING_SP = 1f
    const val PREVIEW_PADDING_HORIZONTAL_DP = 4
    const val PREVIEW_PADDING_VERTICAL_DP = 1
    const val PREVIEW_MARGIN_RIGHT_DP = 5
    const val DOWNLOAD_ICON_SIZE_SP = 11f
    const val DOWNLOAD_LINE_HEIGHT_SP = 13f
    const val DOWNLOAD_MARGIN_RIGHT_DP = 4
    const val BADGE_SIZE_DP = 14
    const val BADGE_FONT_SIZE_SP = 9f
    const val BADGE_LINE_HEIGHT_SP = 11f
    const val SIDE_GAP_DP = 8
    const val LIKE_PADDING_DP = 6
    const val LIKE_ICON_FONT_SIZE_SP = 19f
    const val LIKE_LINE_HEIGHT_SP = 20f
    const val LONG_PRESS_TIMEOUT_MS = 280L
    const val RIPPLE_COLOR = "rgba(22,21,19,0.06)"
}

@Composable
private fun SongRowReasonChip(text: String) {
    Box(
        modifier = Modifier
            .padding(top = SongRowSpec.REASON_MARGIN_TOP_DP.dp)
            .testTag("reason-chip")
            .background(PulseColors.acid)
            .padding(
                horizontal = SongRowSpec.REASON_PADDING_HORIZONTAL_DP.dp,
                vertical = SongRowSpec.REASON_PADDING_VERTICAL_DP.dp,
            ),
    ) {
        Text(
            text = text.uppercase(Locale.ROOT),
            modifier = Modifier.testTag("reason-chip-text"),
            color = PulseColors.ink,
            style = TextStyle(
                fontFamily = PulseFonts.spaceMono,
                fontWeight = FontWeight.Bold,
                fontSize = SongRowSpec.REASON_FONT_SIZE_SP.sp,
                lineHeight = SongRowSpec.REASON_LINE_HEIGHT_SP.sp,
                letterSpacing = SongRowSpec.REASON_LETTER_SPACING_SP.sp,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongRow(
    index: Int?,
    title: String,
    artist: String,
    modifier: Modifier = Modifier,
    onPress: () -> Unit = {},
    onLongPress: (() -> Unit)? = null,
    track: Track? = null,
    /** E4/E10 — metadata override display lens keyed by provider recording key. */
    metaOverrides: Map<String, PulseMetaOverride> = emptyMap(),
    subtitle: String? = null,
    reasonLabel: String? = null,
    showArtwork: Boolean = true,
    showHeart: Boolean = false,
    isActive: Boolean = false,
    isPlaying: Boolean = false,
    isFavorite: Boolean = false,
    downloaded: Boolean = track?.localUri?.isNotEmpty() == true,
    onToggleLike: (Track) -> Unit = {},
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val shownTrack = remember(track, metaOverrides) {
        track?.let { applyMetaOverride(it, metaOverrides) }
    }
    val displayTitle = shownTrack?.title ?: title
    val displayArtist = shownTrack?.artist ?: artist
    val seed = track?.id ?: displayTitle
    val sub = (
        subtitle ?: listOfNotNull(
            displayArtist.takeIf { it.isNotEmpty() },
            shownTrack?.album?.takeIf { it.isNotEmpty() },
        ).joinToString(" \u00B7 ")
        ).uppercase(Locale.ROOT)
    val customReason = reasonLabel?.takeIf { it.isNotEmpty() }
    val recommendedReason = track
        ?.takeIf { it.isRecommended }
        ?.reason
        ?.takeIf { it.isNotEmpty() }
    val isDownloaded = downloaded
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val indication = ripple(color = CssColor.parse(SongRowSpec.RIPPLE_COLOR))
    val baseViewConfiguration = LocalViewConfiguration.current
    val rowViewConfiguration = remember(baseViewConfiguration) {
        object : ViewConfiguration by baseViewConfiguration {
            override val longPressTimeoutMillis: Long = SongRowSpec.LONG_PRESS_TIMEOUT_MS
        }
    }
    val trailingSlot = trailing

    CompositionLocalProvider(LocalViewConfiguration provides rowViewConfiguration) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = SongRowSpec.MIN_HEIGHT_DP.dp)
                .testTag("track-row")
                .background(if (pressed) PulseColors.paper2 else PulseColors.paper)
                .drawBehind {
                    val stroke = SongRowSpec.DIVIDER_HEIGHT_DP.dp.toPx()
                    drawRect(
                        color = PulseColors.ink16,
                        topLeft = Offset(0f, size.height - stroke),
                        size = Size(size.width, stroke),
                    )
                }
                .combinedClickable(
                    interactionSource = interaction,
                    indication = indication,
                    onClick = onPress,
                    onLongClick = onLongPress,
                )
                .padding(
                    horizontal = SongRowSpec.PADDING_HORIZONTAL_DP.dp,
                    vertical = SongRowSpec.PADDING_VERTICAL_DP.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SongRowSpec.GAP_DP.dp),
        ) {
            when {
                index != null && !showArtwork -> {
                    Text(
                        text = (index + 1).toString().padStart(2, '0'),
                        modifier = Modifier
                            .width(SongRowSpec.INDEX_WIDTH_DP.dp)
                            .testTag("track-index"),
                        color = if (isActive) PulseColors.orange else PulseColors.ink40,
                        style = TextStyle(
                            fontFamily = PulseFonts.spaceMono,
                            fontWeight = FontWeight.Bold,
                            fontSize = SongRowSpec.INDEX_FONT_SIZE_SP.sp,
                            lineHeight = SongRowSpec.INDEX_LINE_HEIGHT_SP.sp,
                        ),
                        maxLines = 1,
                    )
                }
                showArtwork -> {
                    if (isActive) {
                        Box(
                            modifier = Modifier
                                .size(SongRowSpec.ART_SIZE_DP.dp)
                                .testTag("track-eq-block")
                                .background(PulseColors.ink)
                                .padding(
                                    end = SongRowSpec.EQ_PADDING_DP.dp,
                                    bottom = SongRowSpec.EQ_PADDING_DP.dp,
                                ),
                            contentAlignment = Alignment.BottomEnd,
                        ) {
                            EqualizerBars(size = SongRowSpec.EQ_SIZE_DP, playing = isPlaying)
                        }
                    } else {
                        Artwork(
                            uri = shownTrack?.artwork.orEmpty(),
                            seed = seed,
                            modifier = Modifier.testTag("track-artwork"),
                            size = SongRowSpec.ART_SIZE_DP.dp,
                        )
                    }
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SongRowSpec.TITLE_ROW_GAP_DP.dp),
                ) {
                    if (track?.explicit == true) {
                        Box(
                            modifier = Modifier
                                .size(SongRowSpec.BADGE_SIZE_DP.dp)
                                .testTag("track-explicit")
                                .background(PulseColors.ink),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "E",
                                modifier = Modifier.testTag("track-explicit-text"),
                                color = PulseColors.paper,
                                style = TextStyle(
                                    fontFamily = PulseFonts.spaceMono,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = SongRowSpec.BADGE_FONT_SIZE_SP.sp,
                                    lineHeight = SongRowSpec.BADGE_LINE_HEIGHT_SP.sp,
                                ),
                                maxLines = 1,
                            )
                        }
                    }
                    Text(
                        text = displayTitle.uppercase(Locale.ROOT),
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .testTag("track-title"),
                        color = if (isActive) PulseColors.orange else PulseColors.ink,
                        style = TextStyle(
                            fontFamily = PulseFonts.archivo,
                            fontWeight = FontWeight.Bold,
                            fontSize = SongRowSpec.TITLE_FONT_SIZE_SP.sp,
                            lineHeight = SongRowSpec.TITLE_LINE_HEIGHT_SP.sp,
                            letterSpacing = SongRowSpec.TITLE_LETTER_SPACING_SP.sp,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (customReason != null) {
                    SongRowReasonChip(customReason)
                }
                Row(
                    modifier = Modifier.padding(top = SongRowSpec.SUB_ROW_MARGIN_TOP_DP.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isDownloaded) {
                        Text(
                            text = "\u2193",
                            modifier = Modifier
                                .padding(end = SongRowSpec.DOWNLOAD_MARGIN_RIGHT_DP.dp)
                                .testTag("track-downloaded"),
                            color = PulseColors.orange,
                            style = TextStyle(
                                fontFamily = PulseFonts.spaceMono,
                                fontWeight = FontWeight.Bold,
                                fontSize = SongRowSpec.DOWNLOAD_ICON_SIZE_SP.sp,
                                lineHeight = SongRowSpec.DOWNLOAD_LINE_HEIGHT_SP.sp,
                            ),
                            maxLines = 1,
                        )
                    }
                    if (track?.previewOnly == true) {
                        Box(
                            modifier = Modifier
                                .padding(end = SongRowSpec.PREVIEW_MARGIN_RIGHT_DP.dp)
                                .testTag("track-preview")
                                .border(1.dp, PulseColors.ink40)
                                .padding(
                                    horizontal = SongRowSpec.PREVIEW_PADDING_HORIZONTAL_DP.dp,
                                    vertical = SongRowSpec.PREVIEW_PADDING_VERTICAL_DP.dp,
                                ),
                        ) {
                            Text(
                                text = "PREVIEW",
                                modifier = Modifier.testTag("track-preview-text"),
                                color = PulseColors.ink40,
                                style = TextStyle(
                                    fontFamily = PulseFonts.spaceMono,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = SongRowSpec.PREVIEW_FONT_SIZE_SP.sp,
                                    lineHeight = SongRowSpec.PREVIEW_LINE_HEIGHT_SP.sp,
                                    letterSpacing = SongRowSpec.PREVIEW_LETTER_SPACING_SP.sp,
                                ),
                                maxLines = 1,
                            )
                        }
                    }
                    Text(
                        text = sub,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .testTag("track-subtitle"),
                        color = PulseColors.ink40,
                        style = TextStyle(
                            fontFamily = PulseFonts.spaceMono,
                            fontWeight = FontWeight.W400,
                            fontSize = SongRowSpec.SUBTITLE_FONT_SIZE_SP.sp,
                            lineHeight = SongRowSpec.SUBTITLE_LINE_HEIGHT_SP.sp,
                            letterSpacing = SongRowSpec.SUBTITLE_LETTER_SPACING_SP.sp,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (customReason == null && recommendedReason != null) {
                    SongRowReasonChip(recommendedReason)
                }
            }
            Row(
                modifier = Modifier.testTag("track-side"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SongRowSpec.SIDE_GAP_DP.dp),
            ) {
                if (trailingSlot != null) {
                    trailingSlot()
                } else if (showHeart && track != null) {
                    Box(
                        modifier = Modifier
                            .testTag("track-like")
                            .clickable { onToggleLike(track) }
                            .padding(SongRowSpec.LIKE_PADDING_DP.dp)
                            .semantics { contentDescription = "Like" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (isFavorite) "\u2665" else "\u2661",
                            modifier = Modifier.testTag("track-like-glyph"),
                            color = if (isFavorite) PulseColors.orange else PulseColors.ink40,
                            fontSize = SongRowSpec.LIKE_ICON_FONT_SIZE_SP.sp,
                            lineHeight = SongRowSpec.LIKE_LINE_HEIGHT_SP.sp,
                        )
                    }
                }
            }
        }
    }
}
