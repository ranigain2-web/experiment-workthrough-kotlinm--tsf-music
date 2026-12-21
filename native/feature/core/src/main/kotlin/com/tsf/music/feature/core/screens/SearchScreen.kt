package com.tsf.music.feature.core.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.OutlineText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.designsystem.PulseTypeStyles
import com.tsf.music.core.designsystem.Windowing
import com.tsf.music.core.designsystem.hardShadow
import com.tsf.music.core.model.Collection
import com.tsf.music.core.model.RescueRung
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.model.YtKind
import com.tsf.music.feature.core.components.Artwork
import com.tsf.music.feature.core.contracts.PulsePlaybackEnv
import com.tsf.music.feature.core.contracts.PulseSearchSource
import com.tsf.music.feature.core.contracts.SEARCH_GENRES
import com.tsf.music.feature.core.contracts.SearchMode
import com.tsf.music.feature.core.contracts.SearchNoteHit
import com.tsf.music.feature.core.contracts.SearchNoteSource
import com.tsf.music.feature.core.contracts.SearchOutcome
import com.tsf.music.feature.core.contracts.SearchSourceFilter
import com.tsf.music.feature.core.contracts.SearchSuggestion
import com.tsf.music.feature.core.ui.PulseChip
import com.tsf.music.feature.core.ui.SongRow
import com.tsf.music.feature.core.ui.rememberMetaOverrides
import com.tsf.music.feature.core.ui.rememberSongRowPlaybackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.min

object SearchSpec {
    const val DEBOUNCE_MS = 700L
    const val SUGGEST_DEBOUNCE_MS = 120L
    const val BOTTOM_PROBE_PX = 480
    const val PREFETCH_MIN_CHARS = 3
    const val BROWSE_ASPECT_RATIO = 1.45f
    const val CATEGORY_COUNT = 18
    const val MAX_RECENTS = 6
    const val PLACEHOLDER = "TYPE A SONG, ARTIST, OR A LINE YOU REMEMBER"
    const val EDITION_COPY = "TYPO-TOLERANT · LYRIC-VERIFIED · SIX-STAGE ENGINE"
    const val WIRE_TITLE = "MINDBEAT WIRE"
    const val WIRE_SUB = "TYPE A VIBE · GET 25 SONGS"
    const val COLOPHON = "TSF MUSIC · THE INDEX · 320 KBPS ALWAYS"
    const val ZERO_TITLE = "NOT IN THE STACKS"
    const val ZERO_COPY =
        "Nothing verified matches that query. MINDBEAT filed it — results may land as the catalog updates."
    const val SEARCHING = "SEARCHING THE STACKS…"
    const val END_NOTE = "END OF RESULTS"

    fun browseColumns(widthDp: Double): Int = min(3, Windowing.browseColumnsFor(widthDp))

    fun shouldPrefetch(query: String): Boolean = query.trim().length >= PREFETCH_MIN_CHARS

    /** Bottom-of-results probe: offset within 480px of the maximum scroll. */
    fun shouldProbeBottom(
        scrollOffsetPx: Int,
        viewportPx: Int,
        maxScrollPx: Int,
        probePx: Int = BOTTOM_PROBE_PX,
    ): Boolean = viewportPx > 0 && maxScrollPx > 0 && scrollOffsetPx >= maxScrollPx - probePx
}

fun searchShouldProbeBottom(
    scrollOffsetPx: Int,
    viewportPx: Int,
    maxScrollPx: Int,
    probePx: Int = SearchSpec.BOTTOM_PROBE_PX,
): Boolean = SearchSpec.shouldProbeBottom(scrollOffsetPx, viewportPx, maxScrollPx, probePx)

private fun topResultTypeLabel(track: Track): String = when (track.source) {
    TrackSource.YOUTUBE -> if (track.ytKind == YtKind.VIDEO) "YT VIDEO" else "YT SONG"
    TrackSource.ITUNES -> "PREVIEW"
    TrackSource.SAAVN -> "SONG"
}

private fun topRescueCopy(rung: RescueRung?): String = when (rung) {
    RescueRung.YOUTUBE -> "FOUND ON YOUTUBE · FULL SONG, AD-FREE"
    RescueRung.ITUNES -> "FOUND VIA APPLE MUSIC · 30S PREVIEW"
    RescueRung.VARIANT -> "FOUND UNDER A DIFFERENT SPELLING"
    RescueRung.ALBUM -> "FOUND VIA ITS ALBUM · FULL SONG"
    null -> "RESCUED THROUGH THE FALLBACK RUNGS"
}

/**
 * PULSE Index (Search): uncontrolled stable field, 120ms suggestion rail,
 * 700ms search debounce, KEYWORD/VIBE chips, source toggle, 18-category
 * browse grid, recents, top-result + verified count + honest zero state,
 * partial/rescue notes and your-notes section.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    source: PulseSearchSource,
    onPlay: (List<Track>, Int) -> Unit,
    onOpenCollection: (Collection) -> Unit,
    modifier: Modifier = Modifier,
    initialQuery: String = "",
    initialRecents: List<String> = emptyList(),
    onRecentsChanged: (List<String>) -> Unit = {},
    env: PulsePlaybackEnv? = null,
    onGoAI: () -> Unit = {},
    onNoteClick: (SearchNoteHit) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val rowPlayback = rememberSongRowPlaybackState(env)
    val metaOverrides = rememberMetaOverrides(env)
    val scrollState = rememberScrollState()
    var fieldText by remember { mutableStateOf(initialQuery) }
    var query by remember { mutableStateOf(initialQuery) }
    var fieldFocused by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(SearchMode.KEYWORD) }
    var sourceFilter by remember { mutableStateOf(SearchSourceFilter.ALL) }
    var recents by remember { mutableStateOf(initialRecents) }
    var suggestions by remember { mutableStateOf<List<SearchSuggestion>>(emptyList()) }
    var didYouMean by remember { mutableStateOf<String?>(null) }
    var outcome by remember { mutableStateOf<SearchOutcome?>(null) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableIntStateOf(0) }
    var charts by remember { mutableStateOf<List<Collection>>(emptyList()) }
    var requestSeq by remember { mutableIntStateOf(0) }

    val modeRef = rememberUpdatedState(mode)
    val filterRef = rememberUpdatedState(sourceFilter)

    LaunchedEffect(Unit) {
        try {
            charts = source.charts()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            charts = emptyList()
        }
    }

    fun rememberQuery(q: String) {
        val clean = q.trim()
        if (clean.isEmpty()) return
        val next = (listOf(clean) + recents.filter { it != clean }).take(SearchSpec.MAX_RECENTS)
        recents = next
        onRecentsChanged(next)
    }

    fun performSearch(
        q: String,
        m: SearchMode,
        f: SearchSourceFilter,
        pageToLoad: Int,
        remember: Boolean,
    ) {
        val clean = q.trim()
        if (clean.isEmpty()) return
        requestSeq += 1
        val request = requestSeq
        if (pageToLoad == 0) {
            loading = true
            loadingMore = false
            searchError = null
            suggestions = emptyList()
        } else {
            loadingMore = true
        }
        scope.launch {
            try {
                val res = source.search(clean, m, f, pageToLoad)
                if (request != requestSeq) return@launch
                if (pageToLoad > 0) {
                    val prev = outcome
                    outcome = res.copy(tracks = (prev?.tracks ?: emptyList()) + res.tracks)
                } else {
                    outcome = res
                }
                page = pageToLoad
                if (remember) rememberQuery(clean)
                if (pageToLoad == 0) loading = false else loadingMore = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (request == requestSeq) {
                    loading = false
                    loadingMore = false
                    searchError = e.message ?: "SEARCH FAILED"
                    if (pageToLoad == 0) outcome = null
                }
            }
        }
    }

    LaunchedEffect(query, mode) {
        val clean = query.trim()
        if (clean.length < 2 || mode != SearchMode.KEYWORD) {
            suggestions = emptyList()
            didYouMean = null
            return@LaunchedEffect
        }
        val seq = requestSeq
        didYouMean = null
        delay(SearchSpec.SUGGEST_DEBOUNCE_MS)
        try {
            val next = source.suggestions(clean)
            if (seq == requestSeq && mode == SearchMode.KEYWORD) {
                suggestions = next
                didYouMean = next.firstOrNull()?.text
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            if (seq == requestSeq && mode == SearchMode.KEYWORD) {
                suggestions = emptyList()
                didYouMean = null
            }
        }
    }

    LaunchedEffect(query) {
        val clean = query.trim()
        if (clean.isEmpty()) {
            suggestions = emptyList()
            didYouMean = null
            outcome = null
            searchError = null
            loading = false
            loadingMore = false
            requestSeq += 1
            return@LaunchedEffect
        }
        delay(SearchSpec.DEBOUNCE_MS)
        performSearch(clean, modeRef.value, filterRef.value, 0, true)
    }

    fun submit(q: String) {
        val clean = q.trim()
        if (clean.isEmpty()) return
        performSearch(clean, mode, sourceFilter, 0, true)
    }

    val onBottomProbe by rememberUpdatedState {
        val clean = query.trim()
        val res = outcome
        if (clean.isNotEmpty() && res != null && res.hasMore && !loading && !loadingMore) {
            performSearch(clean, modeRef.value, filterRef.value, page + 1, false)
        }
    }
    LaunchedEffect(scrollState) {
        snapshotFlow {
            searchShouldProbeBottom(scrollState.value, scrollState.viewportSize, scrollState.maxValue)
        }
            .distinctUntilChanged()
            .collect { atBottom ->
                if (atBottom) onBottomProbe()
            }
    }

    val showBrowse = query.isBlank()
    val showSuggestRail =
        !showBrowse && mode == SearchMode.KEYWORD && !loading && query.trim().length >= 2 &&
            suggestions.isNotEmpty()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(PulseColors.paper)
            .verticalScroll(scrollState)
            .padding(bottom = 170.dp)
            .testTag("search-screen"),
    ) {
        // ── masthead + field ──
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 14.dp)) {
            OutlineText(
                text = "THE INDEX",
                modifier = Modifier.testTag("search-masthead"),
                outline = 1.5.dp,
                style = PulseTypeStyles.heroDisplay.copy(
                    fontSize = 34.sp,
                    lineHeight = 36.sp,
                    letterSpacing = (-0.2).sp,
                ),
                maxLines = 1,
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .background(PulseColors.orange)
                        .testTag("search-edition-dot"),
                )
                MonoText(
                    text = SearchSpec.EDITION_COPY,
                    size = 9.5.sp,
                    color = PulseColors.ink60,
                    bold = true,
                    letterSpacing = 1.6.sp,
                    maxLines = 1,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SearchModeChip(
                    label = "KEYWORD",
                    active = mode == SearchMode.KEYWORD,
                    testId = "search-mode-keyword",
                    onClick = {
                        if (mode != SearchMode.KEYWORD) {
                            mode = SearchMode.KEYWORD
                            if (query.isNotBlank()) {
                                performSearch(query, SearchMode.KEYWORD, sourceFilter, 0, false)
                            }
                        }
                    },
                )
                SearchModeChip(
                    label = "VIBE",
                    active = mode == SearchMode.VIBE,
                    testId = "search-mode-vibe",
                    onClick = {
                        if (mode != SearchMode.VIBE) {
                            mode = SearchMode.VIBE
                            if (query.isNotBlank()) {
                                performSearch(query, SearchMode.VIBE, sourceFilter, 0, false)
                            }
                        }
                    },
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .hardShadow(4.dp, if (fieldFocused) PulseColors.orange else PulseColors.ink)
                    .background(PulseColors.paper)
                    .border(2.dp, PulseColors.ink)
                    .padding(horizontal = 14.dp)
                    .testTag("search-input-row"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                Text("\u2315", color = PulseColors.ink60, fontSize = 18.sp)
                Box(modifier = Modifier.weight(1f)) {
                    if (fieldText.isEmpty()) {
                        MonoText(
                            text = SearchSpec.PLACEHOLDER,
                            size = 11.5.sp,
                            color = PulseColors.ink40,
                            bold = true,
                            letterSpacing = 0.6.sp,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = fieldText,
                        onValueChange = { value ->
                            fieldText = value
                            query = value
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { fieldFocused = it.isFocused }
                            .testTag("search-input")
                            .semantics { contentDescription = "Search" },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = PulseColors.ink,
                            fontFamily = PulseFonts.spaceMono,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp,
                        ),
                        cursorBrush = SolidColor(PulseColors.orange),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { submit(fieldText) }),
                    )
                }
                if (fieldText.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .clickable {
                                fieldText = ""
                                query = ""
                            }
                            .padding(4.dp)
                            .testTag("search-clear")
                            .semantics { contentDescription = "Clear search" },
                    ) {
                        Text("\u2715", color = PulseColors.ink60, fontSize = 16.sp)
                    }
                }
            }
        }

        // ── VIBE parsed-intent chips ──
        val chips = outcome?.vibeChips.orEmpty()
        if (!showBrowse && chips.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                chips.forEach { chip ->
                    Box(
                        modifier = Modifier
                            .testTag("vibe-chip")
                            .background(PulseColors.paper)
                            .border(1.5.dp, PulseColors.ink)
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    ) {
                        MonoText(chip, size = 9.5.sp, color = PulseColors.ink, bold = true, maxLines = 1)
                    }
                }
            }
        }

        // ── Source toggle: CATALOG | YouTube (hidden while browsing) ──
        if (!showBrowse) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SearchSourceFilter.entries.forEach { opt ->
                    val active = sourceFilter == opt
                    Brutal(
                        onClick = {
                            if (!active) {
                                sourceFilter = opt
                                if (query.isNotBlank()) {
                                    performSearch(query, mode, opt, 0, false)
                                }
                            }
                        },
                        shadow = 2.dp,
                        haptic = !active,
                        modifier = Modifier.testTag("source-toggle-${opt.wire}"),
                    ) {
                        Box(
                            modifier = Modifier
                                .background(if (active) PulseColors.acid else PulseColors.paper)
                                .border(1.5.dp, PulseColors.ink)
                                .padding(horizontal = 13.dp, vertical = 6.dp),
                        ) {
                            MonoText(
                                text = opt.label,
                                size = 10.sp,
                                color = if (active) PulseColors.ink else PulseColors.ink60,
                                bold = true,
                                letterSpacing = 1.sp,
                            )
                        }
                    }
                }
            }
        }

        if (showBrowse) {
            // ── Recents ──
            if (recents.isNotEmpty()) {
                Column(modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 14.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp)
                            .padding(bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        MonoText(
                            "RECENT SEARCHES",
                            size = 9.5.sp,
                            color = PulseColors.ink60,
                            bold = true,
                            letterSpacing = 2.sp,
                        )
                        Box(
                            modifier = Modifier
                                .clickable {
                                    recents = emptyList()
                                    onRecentsChanged(emptyList())
                                }
                                .testTag("recent-clear")
                                .semantics { contentDescription = "Clear recent searches" },
                        ) {
                            Text("\u232B", color = PulseColors.ink40, fontSize = 15.sp)
                        }
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        recents.take(SearchSpec.MAX_RECENTS).forEachIndexed { i, recent ->
                            Brutal(
                                onClick = {
                                    fieldText = recent
                                    query = recent
                                },
                                shadow = 2.dp,
                                modifier = Modifier.testTag("recent-chip-$i"),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .background(PulseColors.paper)
                                        .border(1.5.dp, PulseColors.ink)
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    MonoText(
                                        recent,
                                        size = 10.5.sp,
                                        color = PulseColors.ink60,
                                        bold = true,
                                        letterSpacing = 0.4.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            SearchSectionLabel("BROWSE THE STACKS")

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val cols = SearchSpec.browseColumns(maxWidth.value.toDouble())
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SEARCH_GENRES.chunked(cols).forEachIndexed { rowIdx, rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            rowItems.forEachIndexed { colIdx, genre ->
                                val number = rowIdx * cols + colIdx + 1
                                Brutal(
                                    onClick = {
                                        fieldText = genre.query
                                        query = genre.query
                                        performSearch(genre.query, mode, sourceFilter, 0, true)
                                    },
                                    shadow = 3.dp,
                                    modifier = Modifier
                                        .weight(1f)
                                        .aspectRatio(SearchSpec.BROWSE_ASPECT_RATIO)
                                        .testTag("stack-chip"),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(PulseColors.paper)
                                            .border(1.5.dp, PulseColors.ink)
                                            .padding(start = 11.dp, end = 11.dp, top = 10.dp, bottom = 8.dp),
                                    ) {
                                        Text(
                                            text = genre.label.uppercase(Locale.ROOT),
                                            color = PulseColors.ink,
                                            fontFamily = PulseFonts.display,
                                            fontSize = 13.sp,
                                            lineHeight = 15.sp,
                                            letterSpacing = 0.2.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            text = genre.hint.uppercase(Locale.ROOT),
                                            color = PulseColors.ink40,
                                            fontFamily = PulseFonts.spaceMono,
                                            fontWeight = FontWeight.W400,
                                            fontSize = 7.5.sp,
                                            lineHeight = 11.sp,
                                            letterSpacing = 0.6.sp,
                                            maxLines = 2,
                                        )
                                        Spacer(Modifier.weight(1f))
                                        MonoText(
                                            text = number.toString().padStart(2, '0'),
                                            size = 8.5.sp,
                                            color = PulseColors.ink40,
                                        )
                                    }
                                }
                            }
                            if (rowItems.size < cols) {
                                repeat(cols - rowItems.size) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            // ── THE COUNTING HOUSE ──
            if (charts.isNotEmpty()) {
                Column(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    SearchSectionLabel("THE COUNTING HOUSE")
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp)
                            .padding(bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        charts.take(6).forEachIndexed { i, c ->
                            Brutal(
                                onClick = { onOpenCollection(c) },
                                shadow = 2.dp,
                                modifier = Modifier.testTag("chart-chip"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .background(PulseColors.paper)
                                        .border(1.5.dp, PulseColors.ink)
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    MonoText(
                                        (i + 1).toString().padStart(2, '0'),
                                        size = 8.5.sp,
                                        color = PulseColors.orangeDeep,
                                        bold = true,
                                        letterSpacing = 1.sp,
                                    )
                                    MonoText(
                                        c.title,
                                        size = 10.5.sp,
                                        color = PulseColors.ink,
                                        bold = true,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ── MINDBEAT WIRE + colophon ──
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 10.dp)) {
                Brutal(
                    onClick = onGoAI,
                    shadow = 3.dp,
                    modifier = Modifier.fillMaxWidth().testTag("wire-banner"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(PulseColors.acid)
                            .border(1.5.dp, PulseColors.ink)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = SearchSpec.WIRE_TITLE,
                                color = PulseColors.ink,
                                fontFamily = PulseFonts.display,
                                fontSize = 14.sp,
                            )
                            MonoText(
                                SearchSpec.WIRE_SUB,
                                size = 9.sp,
                                color = PulseColors.ink60,
                                letterSpacing = 1.sp,
                            )
                        }
                        Text("\u2192", color = PulseColors.ink, fontSize = 18.sp)
                    }
                }
                Box(
                    modifier = Modifier.fillMaxWidth().padding(top = 24.dp).padding(bottom = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    MonoText(
                        SearchSpec.COLOPHON,
                        size = 9.sp,
                        color = PulseColors.ink40,
                        letterSpacing = 1.4.sp,
                    )
                }
            }
        } else if (showSuggestRail) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp)
                        .padding(top = 8.dp)
                        .testTag("search-suggest-rail"),
                ) {
                    suggestions.forEach { s ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("search-suggest-row")
                                .clickable {
                                    fieldText = s.text
                                    query = s.text
                                }
                                .drawBehind {
                                    val stroke = 1.dp.toPx()
                                    drawRect(
                                        color = PulseColors.ink16,
                                        topLeft = Offset(0f, size.height - stroke),
                                        size = Size(size.width, stroke),
                                    )
                                }
                                .padding(vertical = 9.dp, horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (s.image.isNotBlank()) {
                                Artwork(uri = s.image, seed = s.text, size = 34.dp)
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .background(PulseColors.paper2)
                                        .border(1.5.dp, PulseColors.ink),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = if (s.isArtist) "\u25C9" else "\u266A",
                                        color = PulseColors.ink60,
                                        fontSize = 16.sp,
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = s.text.uppercase(Locale.ROOT),
                                    color = PulseColors.ink,
                                    fontFamily = PulseFonts.archivo,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.5.sp,
                                    letterSpacing = 0.2.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (s.subtitle.isNotBlank()) {
                                    Spacer(Modifier.height(2.dp))
                                    MonoText(
                                        s.subtitle,
                                        size = 10.sp,
                                        color = PulseColors.ink40,
                                        letterSpacing = 0.4.sp,
                                        maxLines = 1,
                                    )
                                }
                            }
                            if (s.topQuery) {
                                Box(
                                    modifier = Modifier
                                        .testTag("search-suggest-topquery")
                                        .background(PulseColors.acid)
                                        .border(1.5.dp, PulseColors.ink)
                                        .padding(horizontal = 6.dp, vertical = 3.dp),
                                ) {
                                    MonoText("BEST GUESS", size = 8.5.sp, color = PulseColors.ink, bold = true)
                                }
                            } else {
                                Text("\u2191", color = PulseColors.ink40, fontSize = 15.sp)
                            }
                        }
                    }
                }
                if (recents.isNotEmpty()) {
                    val matching = recents
                        .filter { it.lowercase(Locale.ROOT).contains(query.trim().lowercase(Locale.ROOT)) }
                        .take(3)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp)
                            .padding(top = 8.dp)
                            .testTag("search-recent-rail"),
                    ) {
                        MonoText(
                            "YOUR RECENT SEARCHES",
                            modifier = Modifier.padding(vertical = 8.dp),
                            size = 9.5.sp,
                            color = PulseColors.ink60,
                            bold = true,
                            letterSpacing = 2.sp,
                        )
                        matching.forEach { recent ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("search-recent-rail-row")
                                    .clickable {
                                        fieldText = recent
                                        query = recent
                                    }
                                    .drawBehind {
                                        val stroke = 1.dp.toPx()
                                        drawRect(
                                            color = PulseColors.ink16,
                                            topLeft = Offset(0f, size.height - stroke),
                                            size = Size(size.width, stroke),
                                        )
                                    }
                                    .padding(vertical = 9.dp, horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text("\u25F7", color = PulseColors.ink40, fontSize = 16.sp)
                                Text(
                                    text = recent.uppercase(Locale.ROOT),
                                    color = PulseColors.ink,
                                    fontFamily = PulseFonts.archivo,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.5.sp,
                                    letterSpacing = 0.2.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        } else if (loading) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 40.dp, bottom = 40.dp)
                    .testTag("search-loading"),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(36.dp),
                        color = PulseColors.orange,
                        strokeWidth = 4.dp,
                    )
                    MonoText(
                        SearchSpec.SEARCHING,
                        modifier = Modifier.padding(top = 12.dp),
                        size = 10.sp,
                        color = PulseColors.ink60,
                        bold = true,
                        letterSpacing = 2.sp,
                    )
                }
            }
        } else {
            searchError?.let { err ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 10.dp)
                        .testTag("search-error"),
                ) {
                    MonoText("SEARCH FAILED · $err", size = 9.5.sp, color = PulseColors.ink60, bold = true)
                    Spacer(Modifier.height(6.dp))
                    PulseChip(
                        label = "RETRY",
                        active = false,
                        onClick = { submit(query) },
                        testId = "search-retry",
                    )
                }
            }
            val res = outcome
            if (res != null) {
                val noteHits = if (res.noteHits.isNotEmpty()) {
                    res.noteHits
                } else {
                    res.notes.map { SearchNoteHit(snippet = it) }
                }
                if (noteHits.isNotEmpty()) {
                    SearchNotesSection(noteHits, onNoteClick)
                }
                if (res.tracks.isEmpty()) {
                    SearchZeroState(
                        didYouMean = didYouMean,
                        query = query,
                        sourceFilter = sourceFilter,
                        onDymClick = { hint ->
                            fieldText = hint
                            query = hint
                        },
                        onTryYouTube = {
                            sourceFilter = SearchSourceFilter.YOUTUBE
                            performSearch(query, mode, SearchSourceFilter.YOUTUBE, 0, false)
                        },
                        onGoAI = onGoAI,
                    )
                } else {
                    if (res.partialArtists.isNotEmpty()) {
                        PartialArtistNote(
                            query = query,
                            title = res.partialTitle,
                            artists = res.partialArtists,
                            onArtistClick = { artist ->
                                val base = res.partialTitle?.trim()?.takeIf { it.isNotEmpty() } ?: query.trim()
                                val next = "$base $artist".trim()
                                fieldText = next
                                query = next
                                performSearch(next, mode, sourceFilter, 0, false)
                            },
                        )
                    }
                    if (res.rescued) {
                        val rung = res.tracks.first().rescueRung
                        SearchRescueNote(
                            text = topRescueCopy(rung),
                            acid = rung == RescueRung.YOUTUBE,
                            modifier = Modifier.testTag("rescue-note"),
                        )
                    }
                    if (res.degraded) {
                        SearchRescueNote(
                            text = "FULL STREAMS UNAVAILABLE — SOME RESULTS ARE 30S PREVIEWS",
                            modifier = Modifier.testTag("search-degraded"),
                        )
                    }
                    res.relaxedQuery?.takeIf { it.isNotBlank() }?.let { relaxed ->
                        SearchRescueNote(
                            text = "SHOWING RESULTS FOR “${relaxed.uppercase(Locale.ROOT)}”",
                            modifier = Modifier.testTag("search-relaxed"),
                        )
                    }
                    res.corrected?.takeIf {
                        it.isNotBlank() && !it.equals(query.trim(), ignoreCase = true)
                    }?.let { corrected ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp)
                                .padding(top = 12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .testTag("search-corrected")
                                    .border(1.5.dp, PulseColors.ink)
                                    .clickable {
                                        fieldText = corrected
                                        query = corrected
                                    }
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                            ) {
                                MonoText(
                                    text = "DID YOU MEAN “${corrected.uppercase(Locale.ROOT)}”? TAP TO SEARCH",
                                    size = 9.5.sp,
                                    color = PulseColors.orangeDeep,
                                    bold = true,
                                    letterSpacing = 1.sp,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    val top = res.tracks.first()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp)
                            .padding(top = 8.dp, bottom = 10.dp)
                            .testTag("search-res-tag"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .background(PulseColors.ink)
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        ) {
                            MonoText(
                                "${res.verifiedCount} VERIFIED",
                                size = 10.sp,
                                color = PulseColors.acid,
                                bold = true,
                            )
                        }
                        MonoText(
                            text = "FOR “${query.trim().uppercase(Locale.ROOT)}”",
                            modifier = Modifier.padding(start = 4.dp),
                            size = 10.sp,
                            color = PulseColors.ink60,
                            letterSpacing = 0.8.sp,
                            maxLines = 1,
                        )
                    }
                    Brutal(
                        onClick = { onPlay(res.tracks, 0) },
                        shadow = 4.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp)
                            .testTag("search-top-result"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(PulseColors.paper)
                                .border(2.dp, PulseColors.ink)
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Artwork(
                                uri = top.artwork,
                                seed = top.id,
                                size = 92.dp,
                                modifier = Modifier.testTag("top-result-artwork"),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = top.title.uppercase(Locale.ROOT),
                                    color = PulseColors.ink,
                                    fontFamily = PulseFonts.display,
                                    fontSize = 17.sp,
                                    lineHeight = 18.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .border(1.5.dp, PulseColors.ink)
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        MonoText(
                                            topResultTypeLabel(top),
                                            size = 8.5.sp,
                                            color = PulseColors.ink,
                                            bold = true,
                                            letterSpacing = 1.sp,
                                        )
                                    }
                                    MonoText(
                                        top.artist,
                                        modifier = Modifier.weight(1f),
                                        size = 9.5.sp,
                                        color = PulseColors.ink60,
                                        maxLines = 1,
                                    )
                                }
                                val lyricSnippet = top.matchedLine?.takeIf { it.isNotBlank() }
                                    ?: top.lyricsSnippet?.takeIf { it.isNotBlank() }
                                if (!lyricSnippet.isNullOrBlank()) {
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 6.dp)
                                            .testTag("top-lyric-chip")
                                            .background(PulseColors.acid)
                                            .border(1.5.dp, PulseColors.ink)
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        MonoText(
                                            "LYRIC MATCH · “${lyricSnippet.uppercase(Locale.ROOT)}”",
                                            size = 8.5.sp,
                                            color = PulseColors.ink,
                                            bold = true,
                                            letterSpacing = 0.6.sp,
                                            maxLines = 1,
                                        )
                                    }
                                }
                                val reason = res.reason?.takeIf { it.isNotBlank() }
                                    ?: top.reason?.takeIf { it.isNotBlank() && lyricSnippet.isNullOrBlank() }
                                if (reason != null) {
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 6.dp)
                                            .testTag("top-result-reason")
                                            .background(PulseColors.acid)
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        MonoText(
                                            reason,
                                            size = 8.5.sp,
                                            color = PulseColors.ink,
                                            bold = true,
                                            letterSpacing = 0.6.sp,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .testTag("top-play-fab")
                                    .background(PulseColors.ink),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("\u25B6", color = PulseColors.acid, fontSize = 20.sp)
                            }
                        }
                    }
                    SearchSectionLabel("SONGS")
                    res.tracks.drop(1).forEachIndexed { i, track ->
                        SongRow(
                            index = i + 1,
                            title = track.title,
                            artist = track.artist,
                            track = track,
                            metaOverrides = metaOverrides,
                            isActive = rowPlayback.activeTrackId == track.id,
                            isPlaying = rowPlayback.isPlaying,
                            reasonLabel = track.reason,
                            showHeart = false,
                            onPress = { onPlay(res.tracks, i + 1) },
                        )
                    }
                    if (loadingMore) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 18.dp)
                                .testTag("search-loading-more"),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                color = PulseColors.orange,
                                strokeWidth = 3.dp,
                            )
                        }
                    } else if (res.hasMore) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 8.dp),
                        ) {
                            PulseChip(
                                label = "LOAD MORE",
                                active = false,
                                onClick = { performSearch(query, mode, sourceFilter, page + 1, false) },
                                testId = "search-load-more",
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 18.dp)
                                .testTag("search-end-note"),
                            contentAlignment = Alignment.Center,
                        ) {
                            MonoText(
                                SearchSpec.END_NOTE,
                                size = 9.5.sp,
                                color = PulseColors.ink40,
                                bold = true,
                                letterSpacing = 1.6.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchModeChip(
    label: String,
    active: Boolean,
    testId: String,
    onClick: () -> Unit,
) {
    Brutal(
        onClick = onClick,
        shadow = 2.dp,
        haptic = !active,
        modifier = Modifier.testTag(testId),
    ) {
        Box(
            modifier = Modifier
                .background(if (active) PulseColors.acid else PulseColors.paper)
                .border(1.5.dp, PulseColors.ink)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            MonoText(
                text = label,
                size = 10.5.sp,
                color = if (active) PulseColors.ink else PulseColors.ink60,
                bold = true,
                letterSpacing = 0.8.sp,
            )
        }
    }
}

@Composable
private fun SearchSectionLabel(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .padding(top = 18.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MonoText(
            text = text,
            size = 9.5.sp,
            color = PulseColors.ink60,
            bold = true,
            letterSpacing = 2.2.sp,
        )
        Box(modifier = Modifier.weight(1f).height(2.dp).background(PulseColors.ink))
    }
}

@Composable
private fun SearchNotesSection(
    notes: List<SearchNoteHit>,
    onNoteClick: (SearchNoteHit) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .padding(top = 14.dp)
            .testTag("your-notes-section"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MonoText(
                "\uD83D\uDCDD YOUR NOTES",
                size = 9.5.sp,
                color = PulseColors.orange,
                bold = true,
                letterSpacing = 2.2.sp,
            )
            Box(modifier = Modifier.weight(1f).height(2.dp).background(PulseColors.ink))
        }
        notes.forEach { note ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("note-hit-row")
                    .clickable { onNoteClick(note) }
                    .drawBehind {
                        val stroke = 1.dp.toPx()
                        drawRect(
                            color = PulseColors.ink16,
                            topLeft = Offset(0f, size.height - stroke),
                            size = Size(size.width, stroke),
                        )
                    }
                    .padding(vertical = 10.dp)
                    .semantics { contentDescription = "Your note: ${note.snippet}" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .testTag("note-badge")
                        .background(PulseColors.orange)
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                ) {
                    MonoText(
                        if (note.source == SearchNoteSource.STORY) "STORY" else "TAG",
                        size = 7.5.sp,
                        color = PulseColors.ink,
                        bold = true,
                        letterSpacing = 1.sp,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = note.snippet,
                        color = PulseColors.ink,
                        fontFamily = PulseFonts.archivo,
                        fontWeight = FontWeight.W400,
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (note.recordingKey.isNotBlank()) {
                        MonoText(
                            note.recordingKey.replace("|", " \u00B7 "),
                            modifier = Modifier.padding(top = 2.dp),
                            size = 8.5.sp,
                            color = PulseColors.ink40,
                            letterSpacing = 0.4.sp,
                            maxLines = 1,
                        )
                    }
                }
                Text("\u25B8", color = PulseColors.ink60, fontSize = 13.sp)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PartialArtistNote(
    query: String,
    title: String?,
    artists: List<String>,
    onArtistClick: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .padding(top = 12.dp)
            .background(PulseColors.paper2)
            .border(1.5.dp, PulseColors.ink)
            .padding(12.dp)
            .testTag("partial-note"),
    ) {
        MonoText(
            text = "SONGS MATCHING “${query.trim().uppercase(Locale.ROOT)}”",
            size = 10.sp,
            color = PulseColors.ink,
            bold = true,
            letterSpacing = 0.8.sp,
            maxLines = 1,
        )
        Text(
            text = "THE ARTIST VERSION ISN'T AVAILABLE ON JIOSAAVN RIGHT NOW",
            modifier = Modifier.padding(top = 4.dp),
            color = PulseColors.ink60,
            fontFamily = PulseFonts.spaceMono,
            fontWeight = FontWeight.W400,
            fontSize = 9.5.sp,
            lineHeight = 15.sp,
            letterSpacing = 0.6.sp,
            maxLines = 2,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            artists.take(5).forEach { artist ->
                Brutal(
                    onClick = { onArtistClick(artist) },
                    shadow = 2.dp,
                    modifier = Modifier.testTag("partial-artist"),
                ) {
                    Box(
                        modifier = Modifier
                            .background(PulseColors.paper)
                            .border(1.5.dp, PulseColors.ink)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        MonoText(artist, size = 9.5.sp, color = PulseColors.ink, bold = true, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchRescueNote(
    text: String,
    modifier: Modifier = Modifier,
    acid: Boolean = false,
) {
    Box(
        modifier = modifier
            .padding(horizontal = 18.dp)
            .padding(top = 12.dp)
            .then(
                if (acid) {
                    Modifier.background(PulseColors.acid).border(1.5.dp, PulseColors.ink)
                } else {
                    Modifier.border(1.5.dp, PulseColors.ink)
                },
            )
            .padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        MonoText(
            text = text,
            size = 9.5.sp,
            color = PulseColors.ink,
            bold = true,
            letterSpacing = 1.sp,
            maxLines = 2,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchZeroState(
    didYouMean: String?,
    query: String,
    sourceFilter: SearchSourceFilter,
    onDymClick: (String) -> Unit,
    onTryYouTube: () -> Unit,
    onGoAI: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .padding(top = 22.dp)
            .testTag("search-zero")
            .searchDashedBorder(2.dp, PulseColors.ink40)
            .padding(30.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = SearchSpec.ZERO_TITLE,
            color = PulseColors.ink,
            textAlign = TextAlign.Center,
            style = TextStyle(
                fontFamily = PulseFonts.display,
                fontSize = 17.sp,
            ),
        )
        val hint = didYouMean?.trim()?.takeIf {
            query.trim().length >= 3 && it.isNotEmpty() &&
                !it.equals(query.trim(), ignoreCase = true)
        }
        if (hint != null) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MonoText(
                    "DID YOU MEAN",
                    size = 9.5.sp,
                    color = PulseColors.ink60,
                    bold = true,
                    letterSpacing = 2.sp,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Brutal(
                        onClick = { onDymClick(hint) },
                        shadow = 2.dp,
                        modifier = Modifier.testTag("search-dym-chip"),
                    ) {
                        Box(
                            modifier = Modifier
                                .background(PulseColors.paper)
                                .border(1.5.dp, PulseColors.ink)
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            MonoText(hint, size = 10.5.sp, color = PulseColors.ink, bold = true)
                        }
                    }
                }
            }
        } else {
            Text(
                text = SearchSpec.ZERO_COPY.uppercase(Locale.ROOT),
                modifier = Modifier.testTag("search-zero-sub"),
                color = PulseColors.ink60,
                textAlign = TextAlign.Center,
                style = TextStyle(
                    fontFamily = PulseFonts.spaceMono,
                    fontWeight = FontWeight.W400,
                    fontSize = 10.5.sp,
                    lineHeight = 16.sp,
                    letterSpacing = 0.3.sp,
                ),
            )
        }
        FlowRow(
            modifier = Modifier.padding(top = 18.dp).testTag("zero-actions"),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (sourceFilter != SearchSourceFilter.YOUTUBE) {
                Brutal(
                    onClick = onTryYouTube,
                    shadow = 2.dp,
                    modifier = Modifier.testTag("zero-try-youtube"),
                ) {
                    Row(
                        modifier = Modifier
                            .background(PulseColors.paper)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("\u25B6", color = PulseColors.ink, fontSize = 14.sp)
                        MonoText("TRY YOUTUBE", size = 10.sp, color = PulseColors.ink, bold = true)
                    }
                }
            }
            Brutal(
                onClick = onGoAI,
                shadow = 2.dp,
                modifier = Modifier.testTag("zero-file-vibe"),
            ) {
                Row(
                    modifier = Modifier
                        .background(PulseColors.paper)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("\u2726", color = PulseColors.ink, fontSize = 14.sp)
                    MonoText("FILE THE VIBE", size = 10.sp, color = PulseColors.ink, bold = true)
                }
            }
        }
    }
}

/** RN `borderStyle: 'dashed'` — inside stroke with dash on/off = width*3 / width*2. */
private fun Modifier.searchDashedBorder(width: Dp, color: Color): Modifier = drawWithContent {
    drawContent()
    val stroke = width.toPx()
    drawRect(
        color = color,
        topLeft = Offset(stroke / 2f, stroke / 2f),
        size = Size(size.width - stroke, size.height - stroke),
        style = Stroke(
            width = stroke,
            pathEffect = PathEffect.dashPathEffect(
                floatArrayOf(stroke * 3f, stroke * 2f),
            ),
        ),
    )
}
