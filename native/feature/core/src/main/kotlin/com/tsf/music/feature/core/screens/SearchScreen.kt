package com.tsf.music.feature.core.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.designsystem.Windowing
import com.tsf.music.core.model.Collection
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.contracts.PulseSearchSource
import com.tsf.music.feature.core.contracts.SEARCH_GENRES
import com.tsf.music.feature.core.contracts.SearchMode
import com.tsf.music.feature.core.contracts.SearchOutcome
import com.tsf.music.feature.core.contracts.SearchSourceFilter
import com.tsf.music.feature.core.contracts.SearchSuggestion
import com.tsf.music.feature.core.ui.PulseChip
import com.tsf.music.feature.core.ui.SectionLabel
import com.tsf.music.feature.core.ui.SongRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min

object SearchSpec {
    const val DEBOUNCE_MS = 700L
    const val SUGGEST_DEBOUNCE_MS = 120L
    const val BOTTOM_PROBE_PX = 480
    const val PREFETCH_MIN_CHARS = 3
    const val BROWSE_ASPECT_RATIO = 1.45f
    const val CATEGORY_COUNT = 18
    const val MAX_RECENTS = 6

    fun browseColumns(widthDp: Double): Int = min(3, Windowing.browseColumnsFor(widthDp))
    fun shouldPrefetch(query: String): Boolean = query.trim().length >= PREFETCH_MIN_CHARS
}

/**
 * PULSE Index (Search): uncontrolled stable field, 120ms suggestion rail,
 * 700ms search debounce, KEYWORD/VIBE chips, source toggle, 18-category
 * browse grid, recents, top-result + verified count + honest zero state,
 * partial/rescue notes and your-notes section.
 */
@Composable
fun SearchScreen(
    source: PulseSearchSource,
    onPlay: (List<Track>, Int) -> Unit,
    onOpenCollection: (Collection) -> Unit,
    modifier: Modifier = Modifier,
    initialQuery: String = "",
    initialRecents: List<String> = emptyList(),
    onRecentsChanged: (List<String>) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var fieldText by remember { mutableStateOf(initialQuery) }
    var query by remember { mutableStateOf(initialQuery) }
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

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(PulseColors.paper)
            .verticalScroll(rememberScrollState())
            .padding(bottom = 170.dp)
            .testTag("search-screen"),
    ) {
        MonoText(
            text = "THE INDEX",
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
            size = 9.5.sp,
            color = PulseColors.orangeDeep,
            bold = true,
            letterSpacing = 2.2.sp,
        )
        // Search field
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .border(2.dp, PulseColors.ink)
                .background(PulseColors.paper2)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("\u2315", color = PulseColors.ink60, fontSize = 18.sp)
            Box(modifier = Modifier.weight(1f)) {
                if (fieldText.isEmpty()) {
                    MonoText("SONGS, ARTISTS, MOODS…", size = 10.5.sp, color = PulseColors.ink40)
                }
                BasicTextField(
                    value = fieldText,
                    onValueChange = { value ->
                        fieldText = value
                        query = value
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("search-input")
                        .semantics { contentDescription = "Search" },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = PulseColors.ink,
                        fontFamily = PulseFonts.archivo,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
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
        // Mode + source toggles
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 8.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PulseChip(
                label = "KEYWORD",
                active = mode == SearchMode.KEYWORD,
                onClick = {
                    if (mode != SearchMode.KEYWORD) {
                        mode = SearchMode.KEYWORD
                        if (query.isNotBlank()) performSearch(query, SearchMode.KEYWORD, sourceFilter, 0, false)
                    }
                },
                testId = "search-mode-keyword",
            )
            PulseChip(
                label = "VIBE",
                active = mode == SearchMode.VIBE,
                onClick = {
                    if (mode != SearchMode.VIBE) {
                        mode = SearchMode.VIBE
                        if (query.isNotBlank()) performSearch(query, SearchMode.VIBE, sourceFilter, 0, false)
                    }
                },
                testId = "search-mode-vibe",
            )
            SearchSourceFilter.entries.forEach { opt ->
                PulseChip(
                    label = opt.label,
                    active = sourceFilter == opt,
                    onClick = {
                        if (sourceFilter != opt) {
                            sourceFilter = opt
                            if (query.isNotBlank()) performSearch(query, mode, opt, 0, false)
                        }
                    },
                    testId = "source-toggle-${opt.wire}",
                )
            }
        }

        if (query.isBlank()) {
            // Recents
            if (recents.isNotEmpty()) {
                Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        MonoText("RECENT SEARCHES", size = 9.5.sp, color = PulseColors.ink60, bold = true, letterSpacing = 2.sp)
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
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        recents.forEachIndexed { i, recent ->
                            PulseChip(
                                label = recent,
                                active = false,
                                onClick = {
                                    fieldText = recent
                                    query = recent
                                },
                                testId = "recent-chip-$i",
                            )
                        }
                    }
                }
            }
            Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                SectionLabel("BROWSE THE STACKS")
            }
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val cols = SearchSpec.browseColumns(maxWidth.value.toDouble())
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SEARCH_GENRES.chunked(cols).forEachIndexed { rowIdx, rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowItems.forEachIndexed { colIdx, genre ->
                                val number = rowIdx * cols + colIdx + 1
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .aspectRatio(SearchSpec.BROWSE_ASPECT_RATIO)
                                        .background(PulseColors.ink)
                                        .clickable {
                                            fieldText = genre.query
                                            query = genre.query
                                            performSearch(genre.query, mode, sourceFilter, 0, true)
                                        }
                                        .testTag("stack-chip"),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .padding(8.dp)
                                            .align(Alignment.TopStart),
                                    ) {
                                        Text(
                                            text = genre.label.uppercase(),
                                            color = PulseColors.onInk,
                                            fontFamily = PulseFonts.archivo,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 11.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        MonoText(
                                            text = genre.hint,
                                            size = 7.5.sp,
                                            color = PulseColors.onInk40,
                                            maxLines = 2,
                                        )
                                    }
                                    MonoText(
                                        text = number.toString().padStart(2, '0'),
                                        modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
                                        size = 8.5.sp,
                                        color = PulseColors.onInk40,
                                    )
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
            if (charts.isNotEmpty()) {
                Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                    SectionLabel("THE COUNTING HOUSE")
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        charts.take(6).forEachIndexed { i, c ->
                            Brutal(
                                onClick = { onOpenCollection(c) },
                                shadow = 2.dp,
                                modifier = Modifier.testTag("chart-chip"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .background(PulseColors.paper2)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    MonoText(
                                        (i + 1).toString().padStart(2, '0'),
                                        size = 8.5.sp,
                                        color = PulseColors.orangeDeep,
                                        bold = true,
                                    )
                                    MonoText(c.title, size = 10.sp, color = PulseColors.ink, bold = true, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
            MonoText(
                "TSF MUSIC · THE INDEX · 320 KBPS ALWAYS",
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                size = 8.5.sp,
                color = PulseColors.ink40,
            )
        } else {
            // Suggestion rail
            if (mode == SearchMode.KEYWORD && !loading && query.trim().length >= 2 && suggestions.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 4.dp)
                        .testTag("search-suggest-rail"),
                ) {
                    suggestions.forEach { s ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    fieldText = s.text
                                    query = s.text
                                }
                                .padding(vertical = 7.dp)
                                .then(
                                    if (s.topQuery) Modifier.testTag("search-suggest-topquery")
                                    else Modifier.testTag("search-suggest-row"),
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (s.topQuery) {
                                MonoText("BEST GUESS", size = 8.sp, color = PulseColors.orangeDeep, bold = true)
                            }
                            Text(s.text, color = PulseColors.ink, fontSize = 12.5.sp)
                        }
                    }
                }
            }
            if (loading) {
                MonoText(
                    "SEARCHING THE STACKS…",
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                    size = 9.5.sp,
                    color = PulseColors.ink60,
                    bold = true,
                )
            }
            searchError?.let { err ->
                Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp).testTag("search-error")) {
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
            if (res != null && !loading) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MonoText(
                        text = "${res.verifiedCount} VERIFIED",
                        size = 9.sp,
                        color = PulseColors.orangeDeep,
                        bold = true,
                        letterSpacing = 1.2.sp,
                    )
                    if (res.degraded) {
                        MonoText(
                            "DEGRADED RESULT",
                            modifier = Modifier.testTag("search-degraded"),
                            size = 8.5.sp,
                            color = PulseColors.ink60,
                            bold = true,
                        )
                    }
                    res.reason?.let { reason ->
                        MonoText(
                            reason,
                            modifier = Modifier.testTag("top-result-reason"),
                            size = 8.5.sp,
                            color = PulseColors.ink60,
                        )
                    }
                }
                if (res.partialArtists.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 4.dp)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        res.partialArtists.forEach { artist ->
                            Box(
                                modifier = Modifier
                                    .border(1.dp, PulseColors.ink60)
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .testTag("partial-artist"),
                            ) {
                                MonoText(artist, size = 8.5.sp, color = PulseColors.ink60, bold = true)
                            }
                        }
                    }
                }
                if (res.tracks.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 14.dp)
                            .testTag("search-zero"),
                    ) {
                        MonoText("NO MATCHES ON THE STACKS", size = 11.sp, color = PulseColors.ink, bold = true)
                        Spacer(Modifier.height(6.dp))
                        MonoText(
                            "TRY A BROADER MOOD OR REACH THE RESCUE RUNGS.",
                            size = 9.5.sp,
                            color = PulseColors.ink60,
                        )
                        if (mode == SearchMode.KEYWORD) {
                            didYouMean?.let { hint ->
                                Spacer(Modifier.height(6.dp))
                                MonoText(
                                    "DID YOU MEAN ${hint.uppercase()}?",
                                    modifier = Modifier.clickable {
                                        fieldText = hint
                                        query = hint
                                    },
                                    size = 9.5.sp,
                                    color = PulseColors.orangeDeep,
                                    bold = true,
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.testTag("zero-actions"),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (sourceFilter != SearchSourceFilter.YOUTUBE) {
                                PulseChip(
                                    label = "TRY YOUTUBE",
                                    active = false,
                                    onClick = {
                                        sourceFilter = SearchSourceFilter.YOUTUBE
                                        performSearch(query, mode, SearchSourceFilter.YOUTUBE, 0, false)
                                    },
                                    testId = "zero-try-youtube",
                                )
                            }
                            PulseChip(
                                label = "FILE THE VIBE",
                                active = false,
                                onClick = {
                                    mode = SearchMode.VIBE
                                    performSearch(query, SearchMode.VIBE, sourceFilter, 0, false)
                                },
                                testId = "zero-file-vibe",
                            )
                        }
                    }
                } else {
                    val top = res.tracks.first()
                    Brutal(
                        onClick = { onPlay(res.tracks, 0) },
                        shadow = 4.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 8.dp)
                            .testTag("search-top-result"),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().background(PulseColors.paper2).padding(12.dp)) {
                            MonoText("TOP RESULT", size = 8.5.sp, color = PulseColors.orangeDeep, bold = true)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                top.title,
                                color = PulseColors.ink,
                                fontFamily = PulseFonts.display,
                                fontSize = 20.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            MonoText(top.artist, size = 9.5.sp, color = PulseColors.ink60, maxLines = 1)
                            val snippet = top.lyricsSnippet ?: top.matchedLine
                            if (!snippet.isNullOrBlank()) {
                                Spacer(Modifier.height(6.dp))
                                Box(
                                    modifier = Modifier
                                        .border(1.dp, PulseColors.ink60)
                                        .padding(horizontal = 6.dp, vertical = 4.dp)
                                        .testTag("top-lyric-chip"),
                                ) {
                                    MonoText(snippet, size = 8.5.sp, color = PulseColors.ink60, maxLines = 2)
                                }
                            }
                        }
                    }
                    res.tracks.drop(1).forEachIndexed { i, track ->
                        SongRow(
                            index = i + 1,
                            title = track.title,
                            artist = track.artist,
                            onPress = { onPlay(res.tracks, i + 1) },
                            trailing = {
                                track.reason?.let { reason ->
                                    MonoText(
                                        text = reason,
                                        modifier = Modifier.testTag("reason-chip"),
                                        size = 8.sp,
                                        color = PulseColors.orangeDeep,
                                        bold = true,
                                        maxLines = 1,
                                    )
                                }
                            },
                        )
                    }
                }
                if (res.notes.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 8.dp)
                            .testTag("your-notes-section"),
                    ) {
                        SectionLabel("YOUR NOTES")
                        res.notes.forEach { note ->
                            MonoText(
                                text = note,
                                modifier = Modifier.padding(top = 6.dp).testTag("note-hit-row"),
                                size = 9.5.sp,
                                color = PulseColors.ink60,
                            )
                        }
                    }
                }
                if (res.rescued) {
                    MonoText(
                        "RESCUED THROUGH THE FALLBACK RUNGS",
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp).testTag("rescue-note"),
                        size = 9.sp,
                        color = PulseColors.orangeDeep,
                        bold = true,
                    )
                }
                if (loadingMore) {
                    MonoText(
                        "LOADING MORE…",
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp).testTag("search-loading-more"),
                        size = 9.sp,
                        color = PulseColors.ink60,
                        bold = true,
                    )
                } else if (res.tracks.isNotEmpty()) {
                    if (res.hasMore) {
                        Box(modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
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
                            MonoText("END OF RESULTS", size = 9.sp, color = PulseColors.ink60, bold = true)
                        }
                    }
                }
            }
        }
    }
}

