package com.tsf.music.feature.core.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.BrutalSpec
import com.tsf.music.core.designsystem.Kicker
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.OutlineText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.designsystem.PulseTypeStyles
import com.tsf.music.core.designsystem.Ticker
import com.tsf.music.core.model.Collection
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.components.Artwork
import com.tsf.music.feature.core.components.PulseShelfSkeleton
import com.tsf.music.feature.core.contracts.FeedPage
import com.tsf.music.feature.core.contracts.PulseHomeData
import com.tsf.music.feature.core.contracts.PulseHomeSource
import com.tsf.music.feature.core.contracts.PulsePlaybackEnv
import com.tsf.music.feature.core.ui.PulseChip
import com.tsf.music.feature.core.ui.SectionLabel
import com.tsf.music.feature.core.ui.SongRow
import com.tsf.music.feature.core.ui.rememberMetaOverrides
import com.tsf.music.feature.core.ui.rememberSongRowPlaybackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.floor

/** Daypart masthead copy — exact port of `daypart()` in HomeScreen.tsx. */
fun dayPartForHour(hour: Int): Pair<String, String> = when {
    hour >= 23 || hour < 5 -> "Late Night Frequencies" to "Quiet-hours dispatch — lo-fi, medleys, long drives."
    hour < 12 -> "Morning Momentum" to "Front-loaded openers — devotional calm into easy anthems."
    hour < 17 -> "Afternoon Drift" to "Mid-tempo flow to carry the day. No skips filed."
    else -> "Evening Glow" to "Golden-hour energy, rebuilt from the mixes you outgrew."
}

/** TS masthead day word (`HomeScreen.tsx:836`) — three-way split, distinct from `daypart()`. */
fun homeMastheadDayWord(hour: Int): String = when {
    hour < 12 -> "Morning"
    hour < 17 -> "Afternoon"
    else -> "Evening"
}

/** TS masthead greeting (`HomeScreen.tsx:837`). */
fun homeMastheadGreeting(hour: Int): String = when {
    hour < 12 -> "Good morning,"
    hour < 17 -> "Good afternoon,"
    else -> "Good evening,"
}

/** F17 quick tile width: floor((w − 36 − 9) / 2). */
fun homeQuickTileWidth(width: Int): Int = floor((width - 36 - 9) / 2.0).toInt()

/**
 * F17 empty-home predicate — exact port of TS `HomeScreen.tsx:599`
 * `showEmpty={!hasMixes && recents.length === 0 && (!trending || trending.length === 0)}`.
 */
fun homeShowEmpty(data: PulseHomeData): Boolean =
    data.mixes.isEmpty() && data.recents.isEmpty() && data.trending.isEmpty()

/**
 * F17 EmptyHome literals — exact port of `EmptyHome` + `styles.empty/emptyTitle/
 * emptyBtn` in `src/screens/HomeScreen.tsx:1318-1337, 1459-1482`. The icon is
 * the codebase's mono glyph stand-in for Ionicons `albums-outline`.
 */
object HomeEmptySpec {
    const val ICON = "\u25A4"
    const val ICON_SIZE_SP = 44f
    const val TITLE = "Your front page, your music"
    const val TITLE_SIZE_SP = 17f
    const val BODY =
        "Search for something you love — TSF learns your taste and builds mixes, radios and recommendations just for you."
    const val BODY_SIZE_SP = 10.5f
    const val BODY_LINE_HEIGHT_SP = 16f
    const val CTA = "FILE A VIBE WITH THE WIRE ▸"
    const val CTA_SIZE_SP = 10.5f
    const val PADDING_DP = 28
    const val GAP_DP = 12
    const val BORDER_DP = 2f
    // RN Android dashed borders use borderWidth*3 on / borderWidth*2 off.
    const val DASH_ON_FACTOR = 3f
    const val DASH_OFF_FACTOR = 2f
    const val BUTTON_BORDER_DP = 1.5f
    const val BUTTON_PAD_H_DP = 16
    const val BUTTON_PAD_V_DP = 11
    const val BUTTON_TOP_DP = 4
    const val BUTTON_SHADOW_DP = 3
}

/**
 * PULSE Front Page. Loads the household editorial data from [source] and
 * primes an epoch-guarded endless feed with honest retry/exhausted rows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    source: PulseHomeSource,
    onPlay: (List<Track>, Int) -> Unit,
    onOpenCollection: (Collection) -> Unit,
    onOpenArtist: (String) -> Unit,
    onGoAI: () -> Unit,
    modifier: Modifier = Modifier,
    env: PulsePlaybackEnv? = null,
    /** F11 avatar shortcut into Stats (TS `home-avatar` opens the audit). */
    onOpenStats: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val rowPlayback = rememberSongRowPlaybackState(env)
    val metaOverrides = rememberMetaOverrides(env)
    var loadSeq by remember { mutableIntStateOf(0) }
    var refreshRequested by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var data by remember { mutableStateOf<PulseHomeData?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var chip by remember { mutableStateOf("all") }

    var feedEpoch by remember { mutableIntStateOf(0) }
    var feedBatches by remember { mutableStateOf<List<Track>>(emptyList()) }
    var feedPage by remember { mutableIntStateOf(0) }
    var feedState by remember { mutableStateOf("idle") }
    var feedExhausted by remember { mutableStateOf(false) }
    var feedPrimed by remember { mutableStateOf(false) }

    LaunchedEffect(loadSeq) {
        val force = refreshRequested
        loading = data == null
        loadError = null
        try {
            data = if (force) source.refreshHome() else source.loadHome()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            loadError = e.message ?: "edition unavailable"
        } finally {
            loading = false
            if (force) {
                refreshRequested = false
                refreshing = false
            }
        }
    }

    fun launchFeedFetch(reset: Boolean) {
        val epoch: Int
        if (reset) {
            feedEpoch += 1
            epoch = feedEpoch
            feedBatches = emptyList()
            feedPage = 0
            feedExhausted = false
        } else {
            epoch = feedEpoch
        }
        val pageToLoad = if (reset) 0 else feedPage
        feedState = "loading"
        scope.launch {
            try {
                val page: FeedPage = source.loadFeedPage(pageToLoad)
                if (epoch != feedEpoch) return@launch
                feedBatches = feedBatches + page.tracks
                feedPage = pageToLoad + 1
                feedExhausted = !page.hasMore
                feedState = if (page.hasMore) "idle" else "exhausted"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (epoch == feedEpoch) feedState = "retry"
            }
        }
    }

    LaunchedEffect(data, feedPrimed, refreshing) {
        if (data != null && !feedPrimed && !refreshing) {
            feedPrimed = true
            launchFeedFetch(reset = true)
        }
    }

    // TS pull-to-refresh: setRefreshing(true) → resetFeed() (epoch-guarded,
    // clears the pager/batches/primed flag) → load(force = true) → finally
    // setRefreshing(false). A second pull while active is a no-op.
    fun startRefresh() {
        if (refreshing) return
        refreshing = true
        refreshRequested = true
        feedEpoch += 1
        feedBatches = emptyList()
        feedPage = 0
        feedExhausted = false
        feedState = "idle"
        feedPrimed = false
        loadSeq += 1
    }

    val shown = data
    val pullState = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { startRefresh() },
        state = pullState,
        indicator = {
            // TS RefreshControl tintColor/colors = colors.orange.
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = refreshing,
                modifier = Modifier.align(Alignment.TopCenter),
                containerColor = PulseColors.paper,
                color = PulseColors.orange,
            )
        },
        modifier = modifier
            .fillMaxSize()
            .background(PulseColors.paper),
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag("home-screen"),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 170.dp),
        ) {
            if (loadError != null) {
                item {
                    Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                        Column(modifier = Modifier.testTag("home-error")) {
                            MonoText(
                                "COULD NOT LOAD THE EDITION",
                                size = 10.sp,
                                color = PulseColors.ink60,
                                bold = true,
                            )
                            PulseChip(
                                label = "RETRY",
                                active = false,
                                onClick = { loadSeq += 1 },
                                modifier = Modifier.padding(top = 8.dp),
                                testId = "home-retry",
                            )
                        }
                    }
                }
            }
            // TS `HomeScreen` renders `<ShelfSkeleton />` in place of the shelves
            // while the first edition load is pending (never fake rows or text).
            if (loading && shown == null) {
                item { PulseShelfSkeleton() }
            }
            if (shown != null) {
                item { HomeMasthead(shown, onOpenStats = onOpenStats) }
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf("all" to "ALL", "music" to "MUSIC", "ai" to "AI").forEach { (key, label) ->
                            PulseChip(
                                label = label,
                                active = chip == key,
                                onClick = { chip = key },
                                testId = "home-chip-$key",
                            )
                        }
                    }
                }
                item { NowSoundHero(shown, onPlay) }
                if (shown.ticker.isNotEmpty()) {
                    item {
                        Box(modifier = Modifier.padding(vertical = 8.dp).testTag("home-ticker")) {
                            Ticker(items = shown.ticker)
                        }
                    }
                }
                if (chip != "music" && shown.mixes.isNotEmpty()) {
                    item {
                        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                            SectionLabel("MADE FOR YOU")
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScrollable(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                shown.mixes.forEach { mix ->
                                    MixCard(mixTitle = mix.title, subtitle = mix.subtitle, artwork = mix.artwork, onClick = {
                                        onPlay(mix.tracks, 0)
                                    })
                                }
                            }
                        }
                    }
                }
                if (chip != "music" && shown.onTheRise.isNotEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .padding(horizontal = 18.dp, vertical = 10.dp)
                                .testTag("home-on-the-rise"),
                        ) {
                            SectionLabel("ON THE RISE")
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScrollable(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                shown.onTheRise.take(10).forEachIndexed { i, track ->
                                    MixCard(
                                        mixTitle = track.artist,
                                        subtitle = track.reason ?: "",
                                        artwork = track.artwork,
                                        onClick = { onPlay(shown.onTheRise, i) },
                                    )
                                }
                            }
                        }
                    }
                }
                if (shown.quickTracks.isNotEmpty()) {
                    item {
                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 10.dp),
                        ) {
                            val tileWidth = homeQuickTileWidth(maxWidth.value.toInt()).coerceAtLeast(80).dp
                            Column(modifier = Modifier.padding(horizontal = 18.dp)) {
                                SectionLabel("THE QUICK STACK")
                                Spacer(Modifier.height(8.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                    shown.quickTracks.chunked(2).forEachIndexed { rowIdx, row ->
                                        Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                            row.forEachIndexed { colIdx, track ->
                                                val number = rowIdx * 2 + colIdx + 1
                                                QuickTile(
                                                    number = number,
                                                    title = track.title,
                                                    width = tileWidth,
                                                    onClick = { onPlay(shown.quickTracks, rowIdx * 2 + colIdx) },
                                                )
                                            }
                                            if (row.size == 1) Spacer(Modifier.width(tileWidth))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (shown.popularArtists.isNotEmpty()) {
                    item {
                        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                            SectionLabel("POPULAR ARTISTS")
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScrollable(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                shown.popularArtists.take(10).forEach { artist ->
                                    Column(
                                        modifier = Modifier
                                            .width(84.dp)
                                            .clickable { onOpenArtist(artist.artist) }
                                            .testTag("home-artist"),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Artwork(
                                            uri = artist.artwork ?: "",
                                            seed = artist.artist,
                                            size = 76.dp,
                                            shape = com.tsf.music.feature.core.components.ArtworkShape.CIRCLE,
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        MonoText(
                                            text = artist.artist,
                                            size = 8.5.sp,
                                            color = PulseColors.ink60,
                                            bold = true,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (shown.trending.isNotEmpty()) {
                    item {
                        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                            SectionLabel("TRENDING NOW")
                        }
                    }
                    itemsIndexed(shown.trending, key = { i, t -> "trend-${t.id}-$i" }) { i, track ->
                        SongRow(
                            index = i,
                            title = track.title,
                            artist = track.artist,
                            track = track,
                            metaOverrides = metaOverrides,
                            isActive = rowPlayback.activeTrackId == track.id,
                            isPlaying = rowPlayback.isPlaying,
                            onPress = { onPlay(shown.trending, i) },
                        )
                    }
                }
                if (shown.recents.isNotEmpty()) {
                    item {
                        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                            SectionLabel("JUMP BACK IN")
                        }
                    }
                    itemsIndexed(shown.recents, key = { i, t -> "recent-${t.id}-$i" }) { i, track ->
                        SongRow(
                            index = null,
                            title = track.title,
                            artist = track.artist,
                            track = track,
                            metaOverrides = metaOverrides,
                            isActive = rowPlayback.activeTrackId == track.id,
                            isPlaying = rowPlayback.isPlaying,
                            onPress = { onPlay(shown.recents, i) },
                        )
                    }
                }
                if (shown.newReleases.isNotEmpty()) {
                    item {
                        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                            SectionLabel("NEW RELEASES")
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScrollable(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                shown.newReleases.forEach { c ->
                                    CollectionCard(c, onClick = { onOpenCollection(c) })
                                }
                            }
                        }
                    }
                }
                if (shown.charts.isNotEmpty()) {
                    item {
                        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                            SectionLabel("THE CHARTS")
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScrollable(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                shown.charts.forEach { c ->
                                    CollectionCard(c, onClick = { onOpenCollection(c) })
                                }
                            }
                        }
                    }
                }
                if (shown.favorites.isNotEmpty()) {
                    item {
                        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                            SectionLabel("YOUR CRATES · ${shown.favorites.size} LIKED")
                        }
                    }
                    itemsIndexed(shown.favorites, key = { i, t -> "fav-${t.id}-$i" }) { i, track ->
                        SongRow(
                            index = null,
                            title = track.title,
                            artist = track.artist,
                            track = track,
                            metaOverrides = metaOverrides,
                            isActive = rowPlayback.activeTrackId == track.id,
                            isPlaying = rowPlayback.isPlaying,
                            onPress = { onPlay(shown.favorites, i) },
                        )
                    }
                }
            }
            // TS `FeedFooter` returns null while the first load is pending, so
            // the endless-feed header/rows/footer stay hidden until the edition
            // arrives (and while it is absent due to a load error).
            if (!loading && shown != null) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 10.dp)
                            .testTag("endless-feed-songs"),
                    ) {
                        SectionLabel("THE ENDLESS FEED")
                    }
                }
                itemsIndexed(feedBatches, key = { i, t -> "feed-${t.id}-$i" }) { i, track ->
                    Box(modifier = Modifier.testTag("endless-feed-song")) {
                        SongRow(
                            index = null,
                            title = track.title,
                            artist = track.artist,
                            track = track,
                            metaOverrides = metaOverrides,
                            isActive = rowPlayback.activeTrackId == track.id,
                            isPlaying = rowPlayback.isPlaying,
                            onPress = { onPlay(feedBatches, i) },
                        )
                    }
                }
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            when (feedState) {
                                "loading" -> MonoText("TUNING THE FEED…", size = 9.5.sp, color = PulseColors.ink60)
                                "retry" -> {
                                    MonoText("THE FEED STALLED", size = 9.5.sp, color = PulseColors.ink60, bold = true)
                                    Spacer(Modifier.height(6.dp))
                                    PulseChip(
                                        label = "RETRY FEED",
                                        active = false,
                                        onClick = { launchFeedFetch(reset = false) },
                                        testId = "endless-feed-retry",
                                    )
                                }
                                "exhausted" -> {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().testTag("endless-feed-end"),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        MonoText(
                                            "— END OF THE EDITION —",
                                            size = 9.5.sp,
                                            color = PulseColors.ink60,
                                            bold = true,
                                        )
                                    }
                                }
                                else -> {
                                    if (!feedExhausted) {
                                        PulseChip(
                                            label = "MORE FROM THE STACK",
                                            active = false,
                                            onClick = { launchFeedFetch(reset = false) },
                                            testId = "endless-feed-more",
                                        )
                                    }
                                }
                            }
                        }
                        if (homeShowEmpty(shown)) {
                            EmptyHome(onGoAI = onGoAI)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.24f)
                                    .height(2.dp)
                                    .background(PulseColors.ink),
                            )
                            Spacer(Modifier.height(10.dp))
                            MonoText(
                                "TSF MUSIC · PULSE EDITION · 320 KBPS ALWAYS",
                                size = 9.sp,
                                color = PulseColors.ink40,
                                letterSpacing = 1.4.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Modifier.horizontalScrollable(): Modifier =
    this.then(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()))

@Composable
private fun HomeMasthead(data: PulseHomeData, onOpenStats: () -> Unit = {}) {
    val hour = remember { java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) }
    val dayWord = homeMastheadDayWord(hour)
    val greeting = homeMastheadGreeting(hour)
    val rawName = data.userName
    val displayName = rawName.ifEmpty { "Reader" }
    val avatarInitial = rawName.ifEmpty { "T" }.take(1).uppercase(Locale.ROOT)
    // TS styles.masthead: paddingHorizontal 18, paddingTop 14 (no bottom pad).
    Column(modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp)) {
        // TS styles.mastRow: row, alignItems flex-end, gap 12.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                // TS styles.editionRow: row center, gap 10, marginBottom 8.
                Row(
                    modifier = Modifier.padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(PulseColors.orange)
                            .testTag("home-edition-dot"),
                    )
                    MonoText(
                        text = "${dayWord.uppercase(Locale.ROOT)} EDITION",
                        size = 9.5.sp,
                        color = PulseColors.ink60,
                        bold = true,
                        letterSpacing = 1.8.sp,
                    )
                    MonoText(
                        text = "VOL. 34",
                        size = 9.5.sp,
                        color = PulseColors.ink40,
                        letterSpacing = 1.8.sp,
                    )
                }
                // TS styles.huge: solid 34sp display greeting, lineHeight 33.
                Text(
                    text = greeting.uppercase(Locale.ROOT),
                    color = PulseColors.ink,
                    style = PulseTypeStyles.heroDisplay,
                    maxLines = 1,
                )
                // TS styles.hugeOutline: outlined 34sp display name, lineHeight 36, outline 1.6.
                OutlineText(
                    text = displayName.uppercase(Locale.ROOT),
                    outline = 1.6.dp,
                    style = PulseTypeStyles.heroDisplay.copy(lineHeight = 36.sp),
                    maxLines = 1,
                )
            }
            // TS `Brutal haptic shadow={3} onInk onPress={...} style={styles.avatar}
            // testID="home-avatar"`: 40dp ink block, acid display initial, 3dp
            // orange hard shadow on the shared pressable control.
            Brutal(
                onClick = onOpenStats,
                shadow = 3.dp,
                onInk = true,
                modifier = Modifier
                    .size(40.dp)
                    .testTag("home-avatar"),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(PulseColors.ink),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = avatarInitial,
                        color = PulseColors.acid,
                        fontFamily = PulseFonts.display,
                        fontSize = 15.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun NowSoundHero(data: PulseHomeData, onPlay: (List<Track>, Int) -> Unit) {
    Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Now Sound", style = PulseTypeStyles.title, color = PulseColors.ink)
            val heroTracks = data.nowSoundTracks.ifEmpty {
                data.trending.ifEmpty { data.quickTracks }
            }
            if (heroTracks.isNotEmpty()) {
                Brutal(
                    onClick = { onPlay(heroTracks, 0) },
                    shadow = 0.dp,
                    pressOffset = 1.dp,
                    modifier = Modifier.testTag("now-sound-play"),
                ) {
                    MonoText("RUN IT", size = 9.sp, color = PulseColors.ink, bold = true, modifier = Modifier.padding(8.dp))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Brutal(
            onClick = {
                val tracks = data.nowSoundTracks.ifEmpty {
                    data.trending.ifEmpty { data.quickTracks }
                }
                if (tracks.isNotEmpty()) onPlay(tracks, 0)
            },
            shadow = 5.dp,
            onInk = true,
            modifier = Modifier.fillMaxWidth().testTag("now-sound-hero"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PulseColors.ink)
                    .padding(16.dp),
            ) {
                Kicker(dayPartForHour(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)).first.uppercase(), color = PulseColors.acid)
                Spacer(Modifier.height(8.dp))
                Text(
                    text = data.nowSoundTitle,
                    color = PulseColors.onInk,
                    fontFamily = PulseFonts.display,
                    fontSize = 26.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                MonoText(
                    text = data.nowSoundSubtitle.ifBlank { "BUILT FROM YOUR LAST SESSION" },
                    size = 9.5.sp,
                    color = PulseColors.onInk60,
                    maxLines = 2,
                )
            }
        }
    }
}

@Composable
private fun MixCard(mixTitle: String, subtitle: String, artwork: String, onClick: () -> Unit) {
    Brutal(
        onClick = onClick,
        shadow = 3.dp,
        modifier = Modifier.width(148.dp).testTag("shelf-card"),
    ) {
        Column(modifier = Modifier.fillMaxWidth().background(PulseColors.paper2).padding(8.dp)) {
            Artwork(uri = artwork, seed = mixTitle, size = 132.dp)
            Spacer(Modifier.height(6.dp))
            Text(
                text = mixTitle.uppercase(),
                color = PulseColors.ink,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                maxLines = 1,
            )
            MonoText(subtitle, size = 8.5.sp, color = PulseColors.ink60, maxLines = 1)
        }
    }
}

@Composable
private fun CollectionCard(collection: Collection, onClick: () -> Unit) {
    Brutal(
        onClick = onClick,
        shadow = 3.dp,
        modifier = Modifier.width(140.dp).testTag("shelf-card"),
    ) {
        Column(modifier = Modifier.fillMaxWidth().background(PulseColors.paper2).padding(8.dp)) {
            Artwork(uri = collection.artwork, seed = collection.title, size = 124.dp)
            Spacer(Modifier.height(6.dp))
            Text(
                text = collection.title.uppercase(),
                color = PulseColors.ink,
                fontWeight = FontWeight.Bold,
                fontSize = 10.5.sp,
                maxLines = 1,
            )
            collection.subtitle?.let {
                MonoText(it, size = 8.sp, color = PulseColors.ink60, maxLines = 1)
            }
        }
    }
}

@Composable
private fun QuickTile(number: Int, title: String, width: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    Brutal(
        onClick = onClick,
        shadow = 3.dp,
        modifier = Modifier.width(width).testTag("quick-tile"),
    ) {
        Row(
            modifier = Modifier
                .width(width)
                .background(PulseColors.paper2)
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MonoText(
                text = number.toString().padStart(2, '0'),
                size = 14.sp,
                color = PulseColors.orangeDeep,
                bold = true,
            )
            Text(
                text = title,
                color = PulseColors.ink,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** TS `EmptyHome` (`src/screens/HomeScreen.tsx:1318`). */
@Composable
private fun EmptyHome(onGoAI: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .testTag("home-empty")
            .dashedBorder(HomeEmptySpec.BORDER_DP.dp, PulseColors.ink40)
            .padding(HomeEmptySpec.PADDING_DP.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(HomeEmptySpec.GAP_DP.dp),
    ) {
        Text(
            text = HomeEmptySpec.ICON,
            color = PulseColors.ink40,
            fontFamily = PulseFonts.spaceMono,
            fontSize = HomeEmptySpec.ICON_SIZE_SP.sp,
            lineHeight = HomeEmptySpec.ICON_SIZE_SP.sp,
        )
        Text(
            text = HomeEmptySpec.TITLE.uppercase(),
            color = PulseColors.ink,
            textAlign = TextAlign.Center,
            style = TextStyle(
                fontFamily = PulseFonts.display,
                fontSize = HomeEmptySpec.TITLE_SIZE_SP.sp,
            ),
        )
        Text(
            text = HomeEmptySpec.BODY.uppercase(),
            color = PulseColors.ink60,
            textAlign = TextAlign.Center,
            style = TextStyle(
                fontFamily = PulseFonts.spaceMono,
                fontSize = HomeEmptySpec.BODY_SIZE_SP.sp,
                lineHeight = HomeEmptySpec.BODY_LINE_HEIGHT_SP.sp,
                letterSpacing = BrutalSpec.MONO_LETTER_SPACING.sp,
            ),
        )
        Brutal(
            onClick = onGoAI,
            shadow = HomeEmptySpec.BUTTON_SHADOW_DP.dp,
            modifier = Modifier
                .padding(top = HomeEmptySpec.BUTTON_TOP_DP.dp)
                .testTag("home-empty-cta"),
        ) {
            Box(
                modifier = Modifier
                    .background(PulseColors.acid)
                    .border(HomeEmptySpec.BUTTON_BORDER_DP.dp, PulseColors.ink)
                    .padding(
                        horizontal = HomeEmptySpec.BUTTON_PAD_H_DP.dp,
                        vertical = HomeEmptySpec.BUTTON_PAD_V_DP.dp,
                    ),
            ) {
                MonoText(
                    text = HomeEmptySpec.CTA,
                    size = HomeEmptySpec.CTA_SIZE_SP.sp,
                    color = PulseColors.ink,
                    bold = true,
                )
            }
        }
    }
}

/** RN `borderStyle: 'dashed'` — inside stroke with dash on/off = width*3 / width*2. */
private fun Modifier.dashedBorder(width: Dp, color: Color): Modifier = drawWithContent {
    drawContent()
    val stroke = width.toPx()
    drawRect(
        color = color,
        topLeft = Offset(stroke / 2f, stroke / 2f),
        size = Size(size.width - stroke, size.height - stroke),
        style = Stroke(
            width = stroke,
            pathEffect = PathEffect.dashPathEffect(
                floatArrayOf(
                    stroke * HomeEmptySpec.DASH_ON_FACTOR,
                    stroke * HomeEmptySpec.DASH_OFF_FACTOR,
                ),
            ),
        ),
    )
}
