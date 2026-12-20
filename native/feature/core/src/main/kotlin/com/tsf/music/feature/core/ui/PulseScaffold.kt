package com.tsf.music.feature.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.PulseColors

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
    miniPlayer: @Composable () -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier = modifier.fillMaxSize().background(PulseColors.paper)) {
        Box(modifier = Modifier.fillMaxSize(), content = content)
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongRow(
    index: Int?,
    title: String,
    artist: String,
    modifier: Modifier = Modifier,
    onPress: () -> Unit = {},
    onLongPress: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onPress, onLongClick = onLongPress)
            .padding(horizontal = 18.dp, vertical = 10.dp)
            .testTag("track-row"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (index != null) {
            Text(
                text = (index + 1).toString().padStart(2, '0'),
                color = PulseColors.ink40,
                fontSize = 10.sp,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = PulseColors.ink,
                fontSize = 13.5.sp,
                maxLines = 1,
            )
            MonoText(
                text = artist,
                size = 9.5.sp,
                color = PulseColors.ink60,
                maxLines = 1,
            )
        }
        trailing()
    }
}
