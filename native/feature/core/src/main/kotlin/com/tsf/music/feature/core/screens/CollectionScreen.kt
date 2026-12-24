package com.tsf.music.feature.core.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.CssColor
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.designsystem.hardShadow
import com.tsf.music.core.model.Collection
import com.tsf.music.core.model.CollectionKind
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.components.Artwork
import com.tsf.music.feature.core.components.PulseTrackMenu
import com.tsf.music.feature.core.components.ToastController
import com.tsf.music.feature.core.components.ToastHost
import com.tsf.music.feature.core.contracts.CrateCollection
import com.tsf.music.feature.core.contracts.PulseCrateSource
import com.tsf.music.feature.core.contracts.PulsePaletteSource
import com.tsf.music.feature.core.contracts.PulsePlaybackEnv
import com.tsf.music.feature.core.library.ArtistTimelineSpec
import com.tsf.music.feature.core.library.groupTracksByDecade
import com.tsf.music.feature.core.player.BookmarkService
import com.tsf.music.feature.core.player.defaultShuffleSeed
import com.tsf.music.feature.core.player.pickUnfavorited
import com.tsf.music.feature.core.player.shuffledTracks
import com.tsf.music.feature.core.theme.DynamicPalette
import com.tsf.music.feature.core.theme.PaletteMath
import com.tsf.music.feature.core.ui.SongRow
import com.tsf.music.feature.core.ui.rememberMetaOverrides
import com.tsf.music.feature.core.ui.rememberSongRowPlaybackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Honest crate actions (F20): like-all only touches rows not already in
 * crates; download-crate counts real per-row successes and reports the
 * partial truth when the provider refuses any row.
 */
@Composable
fun CollectionScreen(
    source: PulseCrateSource,
    kind: CollectionKind?,
    id: String,
    title: String,
    onBack: () -> Unit,
    onPlay: (List<Track>, Int) -> Unit,
    modifier: Modifier = Modifier,
    initialCollection: Collection? = null,
    initialTracks: List<Track> = emptyList(),
    subtitle: String? = null,
    promo: Boolean = false,
    paletteSource: PulsePaletteSource? = null,
    onOpenCollection: (Collection) -> Unit = {},
    toast: ToastController? = null,
    env: PulsePlaybackEnv? = null,
    bookmarks: BookmarkService? = null,
    shuffleSeed: (List<Track>) -> Int = { defaultShuffleSeed(it) },
) {
    val scope = rememberCoroutineScope()
    val toastController = toast ?: remember { ToastController() }
    var menuTrack by remember { mutableStateOf<Track?>(null) }
    val rowPlayback = rememberSongRowPlaybackState(env)
    val metaOverrides = rememberMetaOverrides(env)
    val seedCollection = remember(initialCollection, kind, id, title) {
        initialCollection ?: Collection(
            id = id,
            title = title,
            artwork = "",
            subtitle = subtitle,
            kind = kind,
        )
    }
    val isLocal = kind == null
    var collection by remember(seedCollection) { mutableStateOf(seedCollection) }
    val carried = if (isLocal || initialTracks.isNotEmpty()) initialTracks else null
    var tracks by remember(carried, id) { mutableStateOf<List<Track>?>(carried) }
    var extraAlbums by remember(seedCollection) { mutableStateOf<List<Collection>>(emptyList()) }
    var loading by remember(carried, id, isLocal) { mutableStateOf(!isLocal && carried == null) }
    var failed by remember(carried, id, isLocal) { mutableStateOf(isLocal && initialTracks.isEmpty()) }
    var favorites by remember(seedCollection) { mutableStateOf<Set<String>>(emptySet()) }
    var downloadedStates by remember(seedCollection.id) { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var palette by remember(seedCollection.id, promo) {
        mutableStateOf(PaletteMath.fallbackPalette("collection-${seedCollection.id}"))
    }
    var reloadKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(seedCollection.id, kind, reloadKey) {
        val loaderKind = kind ?: return@LaunchedEffect
        if (carried != null) return@LaunchedEffect
        loading = true
        failed = false
        try {
            val crate: CrateCollection = source.loadCollection(loaderKind, seedCollection.id, seedCollection.title)
            crate.collection?.let { collection = it }
            tracks = crate.tracks
            extraAlbums = crate.albums
            failed = crate.tracks.isEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            tracks = emptyList()
            failed = true
        } finally {
            loading = false
        }
    }

    LaunchedEffect(seedCollection.id) {
        try {
            favorites = source.favoriteIds()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            favorites = emptySet()
        }
    }

    // TS TrackRow probes real download existence per row; before that async
    // result lands each row falls back to its own localUri, then the probe
    // overrides it. A failed row probe hides only that row's arrow.
    val probeTracks = tracks.orEmpty()
    LaunchedEffect(probeTracks, source) {
        val probes = mutableMapOf<String, Boolean>()
        for (track in probeTracks) {
            val downloaded = try {
                source.isDownloaded(track.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                false
            }
            probes[track.id] = downloaded
        }
        downloadedStates = probes
    }

    val isArtist = collection.kind == CollectionKind.ARTIST ||
        collection.subtitle?.lowercase(Locale.ROOT)?.startsWith("artist") == true
    val isLiked = collection.title == "Liked Songs"
    var artistPhoto by remember(collection.id) { mutableStateOf("") }
    LaunchedEffect(isArtist, collection.artwork, collection.title, loading) {
        if (!isArtist) {
            artistPhoto = ""
            return@LaunchedEffect
        }
        if (loading) return@LaunchedEffect
        if (collection.artwork.isNotBlank()) {
            artistPhoto = collection.artwork
            return@LaunchedEffect
        }
        artistPhoto = ""
        try {
            val photo = source.lookupArtistPhoto(collection.title)
            if (photo.isNotBlank()) artistPhoto = photo
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            artistPhoto = ""
        }
    }
    val heroArt = if (isArtist) {
        collection.artwork.ifBlank { artistPhoto }
    } else {
        tracks?.firstOrNull()?.artwork?.takeIf { it.isNotBlank() } ?: collection.artwork
    }

    LaunchedEffect(heroArt, isLiked, promo, paletteSource, tracks?.firstOrNull()?.id) {
        val first = tracks?.firstOrNull()
        if (!isLiked && !promo && paletteSource != null && first != null) {
            try {
                palette = paletteSource.paletteFor(first)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                palette = PaletteMath.fallbackPalette(first.artwork.ifBlank { first.id })
            }
        } else {
            palette = PaletteMath.fallbackPalette("collection-${collection.id}")
        }
    }

    fun likeAll() {
        val list = tracks ?: return
        if (list.isEmpty()) return
        val fresh = pickUnfavorited(list, favorites)
        if (fresh.isEmpty()) {
            toastController.show("ALREADY IN YOUR CRATES", "heart-outline")
            return
        }
        scope.launch {
            val added = HashSet(favorites)
            var wrote = 0
            for (t in fresh) {
                val liked = try {
                    source.toggleLike(t)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    false
                }
                if (liked) {
                    added += t.id
                    wrote += 1
                }
            }
            favorites = added
            if (wrote > 0) {
                toastController.show("ADDED $wrote TO YOUR CRATES", "heart")
            } else {
                toastController.show("COULD NOT ADD THIS CRATE", "alert-outline")
            }
        }
    }

    fun downloadCrate() {
        val list = tracks ?: return
        if (list.isEmpty()) return
        scope.launch {
            var ok = 0
            for (t in list) {
                val saved = try {
                    source.isDownloaded(t.id) || source.downloadTrack(t)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    false
                }
                if (saved) ok += 1
            }
            if (ok == list.size) {
                toastController.show("CRATE DOWNLOADED \u00B7 $ok SONGS", "checkmark-circle-outline")
            } else {
                toastController.show("CRATE PARTIAL \u00B7 $ok/${list.size} SAVED", "alert-outline")
            }
        }
    }

    val washStart: Color = when {
        isLiked -> CssColor.parse(PaletteMath.withAlpha(PulseColors.ORANGE, 0.22))
        promo -> CssColor.parse(PaletteMath.withAlpha(PulseColors.ACID, 0.35))
        else -> CssColor.parse(PaletteMath.withAlpha(palette.wash, 0.5))
    }

    Box(modifier = modifier.fillMaxSize().background(PulseColors.paper).testTag("collection-screen")) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.45f)
                .background(
                    Brush.verticalGradient(
                        0f to washStart,
                        0.8f to PulseColors.paper,
                    ),
                )
                .testTag(if (isLiked) "collection-wash-liked" else if (promo) "collection-wash-ai" else "collection-wash-palette"),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 170.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Brutal(
                    onClick = onBack,
                    shadow = 0.dp,
                    pressOffset = 1.dp,
                    modifier = Modifier
                        .testTag("collection-back")
                        .semantics { contentDescription = "Back" },
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .background(PulseColors.paper)
                            .border(2.dp, PulseColors.ink),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("\u2039", color = PulseColors.ink, fontSize = 22.sp)
                    }
                }
                Text(
                    text = (collection.subtitle ?: "COLLECTION").uppercase(Locale.ROOT),
                    modifier = Modifier.weight(1f),
                    color = PulseColors.ink60,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                    style = TextStyle(
                        fontFamily = PulseFonts.spaceMono,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.5.sp,
                        letterSpacing = 2.sp,
                        textAlign = TextAlign.Center,
                    ),
                )
                Spacer(Modifier.size(38.dp))
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(180.dp)
                        .hardShadow(6.dp, PulseColors.ink)
                        .testTag("collection-hero-art"),
                ) {
                    if (isLiked) {
                        Artwork(
                            uri = "",
                            seed = "liked",
                            size = 180.dp,
                            liked = true,
                            borderWidth = 2.dp,
                        )
                    } else {
                        Artwork(
                            uri = heroArt,
                            seed = collection.id,
                            size = 180.dp,
                            borderWidth = 2.dp,
                            initials = if (isArtist) collection.title else null,
                        )
                    }
                }
                Text(
                    text = collection.title.uppercase(Locale.ROOT),
                    modifier = Modifier.padding(top = 4.dp),
                    color = PulseColors.ink,
                    fontFamily = PulseFonts.display,
                    fontSize = 26.sp,
                    lineHeight = 27.sp,
                    letterSpacing = (-0.2).sp,
                    textAlign = TextAlign.Center,
                )
                MonoText(
                    if (tracks != null) "${tracks!!.size} SONGS \u00B7 320 KBPS" else "LOADING\u2026",
                    size = 10.sp,
                    color = PulseColors.ink60,
                    letterSpacing = 1.sp,
                )

                val list = tracks
                if (list != null && list.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Brutal(
                                onClick = { likeAll() },
                                shadow = 2.dp,
                                modifier = Modifier
                                    .testTag("collection-like-all")
                                    .semantics { contentDescription = "Like all songs" },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(42.dp)
                                        .background(PulseColors.paper)
                                        .border(1.5.dp, PulseColors.ink),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("\u2661", color = PulseColors.ink, fontSize = 18.sp)
                                }
                            }
                            Brutal(
                                onClick = { downloadCrate() },
                                shadow = 2.dp,
                                modifier = Modifier
                                    .testTag("collection-download-crate")
                                    .semantics { contentDescription = "Download crate" },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(42.dp)
                                        .background(PulseColors.paper)
                                        .border(1.5.dp, PulseColors.ink),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("\u2193", color = PulseColors.ink, fontSize = 18.sp)
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Brutal(
                                onClick = { onPlay(shuffledTracks(list, shuffleSeed(list)), 0) },
                                shadow = 0.dp,
                                pressOffset = 1.dp,
                                modifier = Modifier
                                    .testTag("collection-shuffle")
                                    .semantics { contentDescription = "Shuffle" },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .background(PulseColors.acid)
                                        .border(2.dp, PulseColors.ink),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("\u21C4", color = PulseColors.ink, fontSize = 20.sp)
                                }
                            }
                            Brutal(
                                onClick = { onPlay(list, 0) },
                                shadow = 4.dp,
                                onInk = true,
                                modifier = Modifier.testTag("collection-play"),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .background(PulseColors.ink),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("\u25B6", color = PulseColors.acid, fontSize = 22.sp)
                                }
                            }
                        }
                    }
                }
                if (loading) {
                    Column(
                        modifier = Modifier.padding(vertical = 32.dp).testTag("collection-loading"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("collection-loading-spinner"),
                            color = PulseColors.orange,
                            strokeWidth = 4.dp,
                        )
                        MonoText(
                            "PULLING THE RECORDS\u2026",
                            size = 9.5.sp,
                            color = PulseColors.ink60,
                            bold = true,
                            letterSpacing = 2.sp,
                        )
                    }
                }
                if (failed && !loading) {
                    Column(
                        modifier = Modifier.padding(vertical = 32.dp).testTag("collection-failed"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "\u2601",
                            color = PulseColors.ink40,
                            fontFamily = PulseFonts.archivo,
                            fontSize = 34.sp,
                        )
                        Text(
                            text = "COULDNT LOAD THIS \u2014 CHECK YOUR CONNECTION",
                            color = PulseColors.ink60,
                            textAlign = TextAlign.Center,
                            style = TextStyle(
                                fontFamily = PulseFonts.spaceMono,
                                fontSize = 10.sp,
                                letterSpacing = 1.sp,
                                textAlign = TextAlign.Center,
                            ),
                        )
                        Box(
                            modifier = Modifier
                                .clickable { reloadKey += 1 }
                                .border(1.5.dp, PulseColors.ink)
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                .testTag("collection-retry"),
                        ) {
                            MonoText("RETRY", size = 9.5.sp, color = PulseColors.ink, bold = true)
                        }
                    }
                }
            }

            if (extraAlbums.isNotEmpty() && !loading) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MonoText("TOP ALBUMS", size = 9.5.sp, color = PulseColors.ink60, bold = true, letterSpacing = 2.sp)
                        Box(Modifier.weight(1f).height(1.5.dp).background(PulseColors.ink16))
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        extraAlbums.forEach { c ->
                            Brutal(
                                onClick = { onOpenCollection(c) },
                                shadow = 0.dp,
                                modifier = Modifier.width(140.dp).testTag("shelf-card"),
                            ) {
                                Column(modifier = Modifier.width(140.dp).background(PulseColors.paper)) {
                                    Box(
                                        modifier = Modifier
                                            .size(140.dp)
                                            .hardShadow(4.dp, PulseColors.ink)
                                            .background(PulseColors.paper2)
                                            .border(1.5.dp, PulseColors.ink),
                                    ) {
                                        Artwork(
                                            uri = c.artwork,
                                            seed = "artist-album-${c.id}",
                                            size = 140.dp,
                                            bordered = false,
                                        )
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .offset(x = 2.dp, y = 2.dp)
                                                .size(36.dp)
                                                .background(PulseColors.ink),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text("\u25B6", color = PulseColors.acid, fontSize = 13.sp)
                                        }
                                    }
                                    Text(
                                        c.title.uppercase(Locale.ROOT),
                                        modifier = Modifier.padding(top = 8.dp),
                                        color = PulseColors.ink,
                                        fontFamily = PulseFonts.archivo,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.5.sp,
                                        letterSpacing = 0.3.sp,
                                        maxLines = 1,
                                    )
                                    if (!c.subtitle.isNullOrBlank()) {
                                        MonoText(
                                            c.subtitle.orEmpty(),
                                            modifier = Modifier.padding(top = 2.dp),
                                            size = 9.5.sp,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val listForTimeline = tracks.orEmpty()
            if (isArtist && !loading) {
                val decades = groupTracksByDecade(listForTimeline.take(ArtistTimelineSpec.MAX_TRACKS))
                val undated = listForTimeline.count { t -> val y = t.year; y == null || y <= 1900 }
                if (decades.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .testTag("artist-timeline"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            MonoText("TIMELINE", size = 9.5.sp, color = PulseColors.ink60, bold = true, letterSpacing = 2.sp)
                            Box(Modifier.weight(1f).height(1.5.dp).background(PulseColors.ink16))
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 18.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            decades.forEach { (decade, rows) ->
                                Column(
                                    modifier = Modifier
                                        .background(PulseColors.paper2)
                                        .border(2.dp, PulseColors.ink)
                                        .clickable { onPlay(rows, 0) }
                                        .padding(horizontal = 14.dp, vertical = 8.dp)
                                        .testTag("timeline-$decade")
                                        .semantics { contentDescription = "Play the ${decade}s tracks" },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    MonoText("${decade}s", size = 10.sp, color = PulseColors.ink, bold = true, letterSpacing = 1.4.sp)
                                    MonoText(
                                        if (rows.size >= ArtistTimelineSpec.THIN_DECADE) "${rows.size} SONGS"
                                        else "${rows.size} \u2014 THIN ERA",
                                        size = 8.sp,
                                        color = PulseColors.ink40,
                                        letterSpacing = 0.8.sp,
                                    )
                                }
                            }
                        }
                        if (undated > 0) {
                            MonoText(
                                "$undated TRACKS CARRY NO YEAR \u2014 THEY SIT OFF THE AXIS (HONESTLY)",
                                modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 6.dp),
                                size = 8.sp,
                                color = PulseColors.ink40,
                                letterSpacing = 0.6.sp,
                            )
                        }
                    }
                }
            }

            val trackList = tracks.orEmpty()
            Column(modifier = Modifier.fillMaxWidth()) {
                trackList.forEachIndexed { i, track ->
                    SongRow(
                        index = i,
                        title = track.title,
                        artist = track.artist,
                        track = track,
                        metaOverrides = metaOverrides,
                        downloaded = downloadedStates[track.id]
                            ?: (track.localUri?.isNotEmpty() == true),
                        isActive = rowPlayback.activeTrackId == track.id,
                        isPlaying = rowPlayback.isPlaying,
                        onPress = { onPlay(trackList, i) },
                        onLongPress = if (env != null) {
                            { menuTrack = track }
                        } else {
                            null
                        },
                    )
                }
            }
        }
        if (env != null) {
            PulseTrackMenu(
                track = menuTrack,
                visible = menuTrack != null,
                env = env,
                toast = toastController,
                bookmarks = bookmarks,
                onClose = { menuTrack = null },
            )
        }
        ToastHost(controller = toastController)
    }
}
