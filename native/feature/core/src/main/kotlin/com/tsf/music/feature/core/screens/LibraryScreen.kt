package com.tsf.music.feature.core.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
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
import com.tsf.music.core.designsystem.hardShadow
import com.tsf.music.core.model.Playlist
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.components.Artwork
import com.tsf.music.feature.core.components.ArtworkShape
import com.tsf.music.feature.core.components.ParallaxArtwork
import com.tsf.music.feature.core.components.ToastController
import com.tsf.music.feature.core.components.ToastHost
import com.tsf.music.feature.core.contracts.LibraryData
import com.tsf.music.feature.core.contracts.PulseLibrarySource
import com.tsf.music.feature.core.contracts.SmartCrates
import com.tsf.music.feature.core.library.sortPlaylistsPinnedFirst
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.floor

enum class LibraryChip(val wire: String, val label: String) {
    PLAYLISTS("playlists", "Playlists"),
    ARTISTS("artists", "Artists"),
    ALBUMS("albums", "Albums"),
    CRATES("crates", "Crates"),
    DOWNLOADED("downloaded", "Saved"),
}

object LibrarySpec {
    const val GRID_GAP_DP = 10
    const val HORIZONTAL_PADDING_DP = 18
    const val GRID_VERTICAL_GAP_DP = 14
    const val CHIP_GAP_DP = 8
    const val LIST_ROW_MIN_HEIGHT_DP = 70
    const val LIST_ROW_ART_DP = 48
    const val ADD_BUTTON_DP = 38

    /** floor((frame − 18×2 − 10) / 2) — exact TS grid cell width. */
    fun gridCellWidth(frameWidth: Int): Int =
        floor((frameWidth - HORIZONTAL_PADDING_DP * 2 - GRID_GAP_DP) / 2.0).toInt()
}

/**
 * Text glyph stand-in for the Ionicons used by the shipped Library screen.
 * Every name resolves to a distinct representative glyph (no bullet fallback).
 */
internal fun libraryGlyph(icon: String): String = when (icon) {
    "map-outline" -> "\u2316"
    "swap-vertical" -> "\u2195"
    "grid" -> "\u25A6"
    "list" -> "\u2630"
    "chevron-forward" -> "\u203A"
    "heart" -> "\u2665"
    "pulse" -> "\u223F"
    "sparkles" -> "\u2726"
    "flame" -> "\u2668"
    "diamond-outline" -> "\u25C7"
    "skull-outline" -> "\u2620"
    "help-buoy-outline" -> "\u25CE"
    "albums-outline" -> "\u25A4"
    "arrow-down-circle-outline" -> "\u2913"
    "pencil-outline" -> "\u270E"
    "trash-outline" -> "\uD83D\uDDD1"
    "close" -> "\u2715"
    "play" -> "\u25B6"
    "add" -> "+"
    else -> "\u2022"
}

private fun crateGlyph(key: String): String = when {
    key == "heavy" -> libraryGlyph("flame")
    key == "forgotten" -> libraryGlyph("diamond-outline")
    key == "graveyard" -> libraryGlyph("skull-outline")
    else -> libraryGlyph("help-buoy-outline")
}

private data class LibraryItem(
    val key: String,
    val title: String,
    val subtitle: String,
    val seed: String,
    val artwork: String = "",
    val kind: String,
    val tracks: List<Track> = emptyList(),
    val playlistId: String? = null,
    val albumId: String? = null,
    val circle: Boolean = false,
)

private data class AlbumEntry(
    val tracks: MutableList<Track>,
    var albumId: String?,
    val artwork: String,
    val artist: String,
)

private fun Modifier.bottomRule(height: Dp, color: Color): Modifier = drawBehind {
    val stroke = height.toPx()
    drawRect(
        color = color,
        topLeft = Offset(0f, size.height - stroke),
        size = Size(size.width, stroke),
    )
}

/**
 * PULSE Crates: playlists/artists/albums/smart-crates/downloads chips,
 * REAL playlist CRUD, smart-crate re-resolve on re-tap, pinned-first
 * ordering with truthful PINNED marker, sort + list/grid toggle with
 * parallax cover cells (grid width `floor((frame-36-10)/2)`).
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(
    source: PulseLibrarySource,
    onOpenPlaylist: (String) -> Unit,
    onOpenLiked: (List<Track>) -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenAlbum: (String, List<Track>) -> Unit,
    onOpenGenreMap: () -> Unit,
    onOpenPremium: () -> Unit,
    modifier: Modifier = Modifier,
    toast: ToastController? = null,
    appVersion: String = "6.0.0",
    onOpenStats: () -> Unit = {},
    onOpenCollection: (String, List<Track>) -> Unit = onOpenAlbum,
    onOpenAlbumById: (String, String, List<Track>) -> Unit = { _, title, tracks -> onOpenAlbum(title, tracks) },
) {
    val scope = rememberCoroutineScope()
    val toastController = toast ?: remember { ToastController() }
    var chip by remember { mutableStateOf(LibraryChip.PLAYLISTS) }
    var sortRecent by remember { mutableStateOf(true) }
    var grid by remember { mutableStateOf(false) }
    var data by remember { mutableStateOf<LibraryData?>(null) }
    var loadError by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var crates by remember { mutableStateOf<SmartCrates?>(null) }
    var cratesRequest by remember { mutableIntStateOf(0) }
    var createOpen by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var menuFor by remember { mutableStateOf<Playlist?>(null) }
    var renameOpen by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }
    val scrollState = rememberScrollState()

    LaunchedEffect(reloadKey) {
        loadError = false
        try {
            data = source.loadLibrary()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            loadError = true
        }
    }

    fun reloadCrates() {
        cratesRequest += 1
        val request = cratesRequest
        scope.launch {
            try {
                val next = source.smartCrates()
                if (request == cratesRequest) crates = next
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (request == cratesRequest) crates = null
            }
        }
    }

    // TS resolves crates once at boot for count badges, then on every visit.
    LaunchedEffect(Unit) { reloadCrates() }
    LaunchedEffect(chip) {
        if (chip == LibraryChip.CRATES) reloadCrates()
    }

    fun createCrate() {
        val name = newName.trim()
        if (name.isEmpty()) return
        scope.launch {
            val created = try {
                source.createPlaylist(name)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                null
            }
            newName = ""
            createOpen = false
            reloadKey += 1
            if (created != null) {
                toastController.show("FILED \u2014 ${created.name.uppercase(Locale.ROOT)}", "add-circle")
                onOpenPlaylist(created.id)
            } else {
                toastController.show("COULD NOT CREATE THE CRATE", "alert-outline")
            }
        }
    }

    fun renameCrate(playlist: Playlist) {
        val name = renameText.trim()
        if (name.isEmpty()) {
            // TS onRename closes the dialog and clears menuFor even on a blank
            // name (only the write/toast is skipped), then reloads.
            renameOpen = false
            menuFor = null
            renameText = ""
            reloadKey += 1
            return
        }
        scope.launch {
            val ok = try {
                source.renamePlaylist(playlist.id, name)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                false
            }
            if (ok) toastController.show("RELABELED", "pencil")
            else toastController.show("COULD NOT RENAME THE CRATE", "alert-outline")
            renameOpen = false
            menuFor = null
            renameText = ""
            reloadKey += 1
        }
    }

    fun deleteCrate(playlist: Playlist) {
        scope.launch {
            val ok = try {
                source.deletePlaylist(playlist.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                false
            }
            if (ok) toastController.show("STRUCK \u2014 ${playlist.name.uppercase(Locale.ROOT)}", "trash-outline")
            else toastController.show("COULD NOT DELETE THE CRATE", "alert-outline")
            menuFor = null
            reloadKey += 1
        }
    }

    val current = data
    val favorites = current?.favorites ?: emptyList()

    val items = ArrayList<LibraryItem>()
    when (chip) {
        LibraryChip.CRATES -> {
            val c = crates
            if (c == null) {
                items += LibraryItem(
                    key = "crates-unavailable",
                    title = "Crates unavailable right now",
                    subtitle = "The ledger did not open \u00B7 select Crates again to retry",
                    seed = "crates",
                    kind = "crate",
                )
            } else {
                listOf(
                    "heavy" to ("Heavy Rotation" to c.heavyRotation),
                    "forgotten" to ("Forgotten Gems" to c.forgottenGems),
                    "graveyard" to ("The Graveyard" to c.graveyard),
                    "rescued" to ("Recently Rescued" to c.recentlyRescued),
                ).forEach { (key, pair) ->
                    val (title, tracks) = pair
                    items += LibraryItem(
                        key = key,
                        title = title,
                        subtitle = if (tracks.isNotEmpty()) "Smart crate \u00B7 ${tracks.size} songs"
                        else "Smart crate \u00B7 empty right now",
                        seed = key,
                        artwork = tracks.firstOrNull()?.artwork.orEmpty(),
                        kind = "crate",
                        tracks = tracks,
                    )
                }
            }
        }
        LibraryChip.PLAYLISTS -> {
            items += LibraryItem(
                key = "liked",
                title = "Liked Songs",
                subtitle = "Playlist \u00B7 ${favorites.size} songs",
                seed = "liked",
                kind = "liked",
                tracks = favorites,
            )
            items += LibraryItem(
                key = "stats",
                title = "Your Sound",
                subtitle = "Your listening stats",
                seed = "stats",
                kind = "stats",
            )
            val sorted = sortPlaylistsPinnedFirst(
                (current?.playlists ?: emptyList()).sortedWith { a, b ->
                    if (sortRecent) b.createdAt.compareTo(a.createdAt)
                    else a.name.lowercase(Locale.ROOT).compareTo(b.name.lowercase(Locale.ROOT))
                },
            )
            sorted.forEach { p ->
                items += LibraryItem(
                    key = p.id,
                    title = p.name,
                    subtitle = "${if (p.pinnedAt != null) "PINNED \u00B7 " else ""}" +
                        "${if (p.aiGenerated) "MINDBEAT \u00B7 " else "Playlist \u00B7 "}${p.tracks.size} songs",
                    seed = p.id,
                    artwork = p.tracks.firstOrNull()?.artwork.orEmpty(),
                    kind = if (p.aiGenerated) "ai" else "playlist",
                    tracks = p.tracks,
                    playlistId = p.id,
                )
            }
        }
        LibraryChip.ARTISTS -> {
            val seen = HashSet<String>()
            ((current?.recents ?: emptyList()) + favorites).forEach { t ->
                if (seen.add(t.artist)) {
                    items += LibraryItem(
                        key = "artist-${t.artist}",
                        title = t.artist,
                        subtitle = "Artist",
                        seed = t.artist,
                        artwork = t.artwork,
                        kind = "artist",
                        circle = true,
                    )
                }
            }
            val sorted = items.sortedWith { a, b ->
                a.title.lowercase(Locale.ROOT).compareTo(b.title.lowercase(Locale.ROOT))
            }
            items.clear()
            items.addAll(sorted)
        }
        LibraryChip.ALBUMS -> {
            val byAlbum = LinkedHashMap<String, AlbumEntry>()
            ((current?.recents ?: emptyList()) + favorites).forEach { t ->
                val alb = t.album ?: ""
                if (alb.isNotEmpty()) {
                    val entry = byAlbum[alb]
                    if (entry != null) {
                        if (entry.tracks.none { it.id == t.id }) entry.tracks.add(t)
                        if (entry.albumId == null && t.albumId != null) entry.albumId = t.albumId
                    } else {
                        byAlbum[alb] = AlbumEntry(
                            tracks = mutableListOf(t),
                            albumId = t.albumId,
                            artwork = t.artwork,
                            artist = t.artist,
                        )
                    }
                }
            }
            byAlbum.entries
                .sortedWith { a, b ->
                    a.key.lowercase(Locale.ROOT).compareTo(b.key.lowercase(Locale.ROOT))
                }
                .forEach { (alb, entry) ->
                    items += LibraryItem(
                        key = "album-${alb}",
                        title = alb,
                        subtitle = "Album \u00B7 ${entry.artist}",
                        seed = alb,
                        artwork = entry.artwork,
                        kind = "album",
                        tracks = entry.tracks,
                        albumId = entry.albumId,
                    )
                }
        }
        LibraryChip.DOWNLOADED -> {
            (current?.downloads ?: emptyList()).forEach { t ->
                items += LibraryItem(
                    key = t.id,
                    title = t.title,
                    subtitle = "Song \u00B7 ${t.artist}",
                    seed = t.id,
                    artwork = t.artwork,
                    kind = "track",
                    tracks = listOf(t),
                )
            }
        }
    }

    fun openItem(item: LibraryItem) {
        if (item.kind == "stats") {
            onOpenStats()
            return
        }
        if (item.kind == "crate" && item.tracks.isEmpty()) {
            toastController.show(
                "${item.title.uppercase(Locale.ROOT)} IS EMPTY \u2014 KEEP LISTENING AND IT FILLS ITSELF",
                "folder-open-outline",
            )
            return
        }
        if (item.kind == "liked") {
            onOpenLiked(favorites)
            return
        }
        if (item.playlistId != null) {
            onOpenPlaylist(item.playlistId)
            return
        }
        if (item.kind == "artist") {
            onOpenArtist(item.title)
            return
        }
        if (item.kind == "album") {
            val albumId = item.albumId
            if (albumId != null) {
                onOpenAlbumById(albumId, item.title, item.tracks)
            } else {
                onOpenCollection(item.title, item.tracks)
            }
            return
        }
        if (item.kind == "track" || item.kind == "crate") {
            onOpenCollection(item.title, item.tracks)
        }
    }

    Box(modifier = modifier.fillMaxSize().background(PulseColors.paper).testTag("library-screen")) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(bottom = 190.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                OutlineText(
                    text = "THE CRATES",
                    outline = 1.5.dp,
                    style = PulseTypeStyles.heroDisplay.copy(
                        fontSize = 34.sp,
                        lineHeight = 36.sp,
                        letterSpacing = (-0.2).sp,
                    ),
                    maxLines = 1,
                    modifier = Modifier.testTag("library-title"),
                )
                Brutal(
                    onClick = { createOpen = true },
                    shadow = 2.dp,
                    modifier = Modifier
                        .size(LibrarySpec.ADD_BUTTON_DP.dp)
                        .testTag("library-add-btn")
                        .semantics { contentDescription = "New crate" },
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(PulseColors.paper)
                            .border(1.5.dp, PulseColors.ink),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            libraryGlyph("add"),
                            color = PulseColors.ink,
                            fontSize = 18.sp,
                            fontFamily = PulseFonts.archivo,
                        )
                    }
                }
            }
            if (loadError) {
                Column(
                    modifier = Modifier
                        .padding(horizontal = 18.dp, vertical = 8.dp)
                        .testTag("library-error"),
                ) {
                    MonoText("COULD NOT LOAD YOUR CRATES", size = 10.sp, color = PulseColors.ink60, bold = true)
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .clickable { reloadKey += 1 }
                            .background(PulseColors.acid)
                            .border(1.5.dp, PulseColors.ink)
                            .padding(horizontal = 13.dp, vertical = 7.dp)
                            .testTag("library-retry"),
                    ) {
                        MonoText("RETRY", size = 10.5.sp, color = PulseColors.ink, bold = true, letterSpacing = 0.8.sp)
                    }
                }
            }
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(LibrarySpec.CHIP_GAP_DP.dp),
                verticalArrangement = Arrangement.spacedBy(LibrarySpec.CHIP_GAP_DP.dp),
            ) {
                LibraryChip.entries.forEach { c ->
                    Brutal(
                        onClick = {
                            val wasCrates = chip == LibraryChip.CRATES
                            chip = c
                            // LaunchedEffect(chip) resolves on first entry; an already-selected
                            // CRATES tap has no key change, so re-resolve explicitly (once).
                            if (c == LibraryChip.CRATES && wasCrates) reloadCrates()
                        },
                        shadow = 2.dp,
                        haptic = chip != c,
                        modifier = Modifier.testTag("library-chip-${c.wire}"),
                    ) {
                        Box(
                            modifier = Modifier
                                .background(if (chip == c) PulseColors.acid else PulseColors.paper)
                                .border(1.5.dp, PulseColors.ink)
                                .padding(horizontal = 13.dp, vertical = 7.dp),
                        ) {
                            MonoText(
                                c.label,
                                size = 10.5.sp,
                                color = if (chip == c) PulseColors.ink else PulseColors.ink60,
                                bold = true,
                                letterSpacing = 0.8.sp,
                            )
                        }
                    }
                }
            }
            Brutal(
                onClick = onOpenGenreMap,
                shadow = 2.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .testTag("genre-map-btn"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 9.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        libraryGlyph("map-outline"),
                        color = PulseColors.ink,
                        fontSize = 13.sp,
                        fontFamily = PulseFonts.archivo,
                    )
                    Spacer(Modifier.width(8.dp))
                    MonoText(
                        "THE GENRE MAP",
                        size = 10.sp,
                        color = PulseColors.ink,
                        bold = true,
                        letterSpacing = 1.4.sp,
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier
                        .clickable { sortRecent = !sortRecent }
                        .testTag("library-sort-toggle")
                        .semantics { contentDescription = "Sort order" },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        libraryGlyph("swap-vertical"),
                        color = PulseColors.ink60,
                        fontSize = 13.sp,
                        fontFamily = PulseFonts.archivo,
                    )
                    MonoText(
                        if (sortRecent) "RECENT" else "A-Z",
                        size = 10.sp,
                        color = PulseColors.ink60,
                        bold = true,
                        letterSpacing = 1.sp,
                    )
                }
                Box(
                    modifier = Modifier
                        .clickable { grid = !grid }
                        .testTag("library-grid-toggle")
                        .semantics {
                            contentDescription = if (grid) "Switch to list view" else "Switch to grid view"
                        },
                ) {
                    Text(
                        libraryGlyph(if (grid) "list" else "grid"),
                        color = PulseColors.ink60,
                        fontSize = 17.sp,
                        fontFamily = PulseFonts.archivo,
                    )
                }
            }
            if (chip == LibraryChip.PLAYLISTS) {
                Brutal(
                    onClick = { onOpenLiked(favorites) },
                    shadow = 4.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp)
                        .padding(top = 4.dp, bottom = 14.dp)
                        .testTag("liked-hero"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(PulseColors.orange)
                            .border(1.5.dp, PulseColors.ink)
                            .heightIn(min = 118.dp)
                            .padding(18.dp),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "LIKED\nSONGS",
                                color = PulseColors.ink,
                                fontFamily = PulseFonts.display,
                                fontSize = 30.sp,
                                lineHeight = 29.sp,
                            )
                            MonoText(
                                "${favorites.size} SONGS \u00B7 ON DEVICE",
                                modifier = Modifier.padding(top = 6.dp),
                                size = 10.sp,
                                color = PulseColors.ink,
                                bold = true,
                                letterSpacing = 0.8.sp,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .background(PulseColors.ink),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                libraryGlyph("play"),
                                color = PulseColors.acid,
                                fontSize = 17.sp,
                                fontFamily = PulseFonts.archivo,
                            )
                        }
                    }
                }
            }

            when {
                grid -> {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("library-grid"),
                    ) {
                        val cell = LibrarySpec.gridCellWidth(maxWidth.value.toInt()).coerceAtLeast(80).dp
                        val scrollY = scrollState.value.toDouble()
                        Column(
                            modifier = Modifier.padding(horizontal = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(LibrarySpec.GRID_VERTICAL_GAP_DP.dp),
                        ) {
                            items.chunked(2).forEach { pair ->
                                Row(horizontalArrangement = Arrangement.spacedBy(LibrarySpec.GRID_GAP_DP.dp)) {
                                    pair.forEach { item ->
                                        LibraryGridCell(
                                            item = item,
                                            cell = cell,
                                            scrollY = scrollY,
                                            onOpen = { openItem(item) },
                                        )
                                    }
                                    if (pair.size == 1) Spacer(Modifier.width(cell))
                                }
                            }
                        }
                    }
                }
                else -> {
                    Column(modifier = Modifier.fillMaxWidth().testTag("library-list")) {
                        items.forEachIndexed { index, item ->
                            LibraryListRow(
                                item = item,
                                index = index,
                                playlist = (current?.playlists ?: emptyList()).firstOrNull { it.id == item.playlistId },
                                onOpen = { openItem(item) },
                                onMenu = { menuFor = it },
                            )
                        }
                    }
                }
            }

            if (chip != LibraryChip.PLAYLISTS && items.isEmpty()) {
                LibraryEmptyState(chip)
            }

            Brutal(
                onClick = onOpenPremium,
                shadow = 4.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 18.dp, top = 22.dp)
                    .testTag("premium-banner"),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(PulseColors.paper2)
                        .border(1.5.dp, PulseColors.ink)
                        .padding(16.dp),
                ) {
                    Text(
                        "TSF PREMIUM",
                        color = PulseColors.ink,
                        fontFamily = PulseFonts.display,
                        fontSize = 15.sp,
                    )
                    Text(
                        "320 kbps stays free forever. Premium adds lossless AAC+ transport, waveform seek and offline artwork caching."
                            .uppercase(Locale.ROOT),
                        modifier = Modifier.padding(top = 6.dp),
                        color = PulseColors.ink60,
                        style = TextStyle(
                            fontFamily = PulseFonts.spaceMono,
                            fontSize = 10.sp,
                            lineHeight = 16.sp,
                            letterSpacing = 0.6.sp,
                        ),
                    )
                    Box(
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .background(PulseColors.ink)
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                    ) {
                        MonoText(
                            "TRY 1 MONTH FREE",
                            size = 10.sp,
                            color = PulseColors.acid,
                            bold = true,
                            letterSpacing = 1.sp,
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 18.dp)
                    .padding(horizontal = 18.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "PULSE EDITION \u00B7 VERSION ${appVersion.uppercase(Locale.ROOT)}",
                    color = PulseColors.ink40,
                    textAlign = TextAlign.Center,
                    style = TextStyle(
                        fontFamily = PulseFonts.spaceMono,
                        fontSize = 9.sp,
                        letterSpacing = 1.4.sp,
                        textAlign = TextAlign.Center,
                    ),
                )
            }
            // TS `emptyOverlay` is a sibling AFTER the FlatList with no
            // absolute positioning (src/screens/LibraryScreen.tsx:656-668,
            // style :908). Render it in the scroll flow below the list footer
            // so it can never cover a row or steal its tap (#94).
            if (chip == LibraryChip.PLAYLISTS && (current?.playlists?.size ?: 0) == 0) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 32.dp, end = 32.dp, top = 52.dp, bottom = 32.dp)
                        .testTag("library-empty"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "OPEN YOUR FIRST CRATE",
                        color = PulseColors.ink,
                        fontFamily = PulseFonts.display,
                        fontSize = 17.sp,
                        textAlign = TextAlign.Center,
                    )
                    MonoText("IT'S EASY \u2014 WE'LL HELP YOU", size = 10.sp, color = PulseColors.ink60)
                    Brutal(
                        onClick = { createOpen = true },
                        shadow = 3.dp,
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .testTag("library-empty-create"),
                    ) {
                        Box(
                            modifier = Modifier
                                .background(PulseColors.acid)
                                .border(1.5.dp, PulseColors.ink)
                                .padding(horizontal = 24.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            MonoText("CREATE", size = 10.5.sp, color = PulseColors.ink, bold = true)
                        }
                    }
                }
            }
        }

        if (createOpen) {
            OverlayDialog(
                testId = "create-crate-modal",
                title = "NEW CRATE",
                value = newName,
                onValueChange = { newName = it },
                inputTag = "create-crate-input",
                confirmLabel = "CREATE",
                onConfirm = { createCrate() },
                onCancel = {
                    createOpen = false
                    newName = ""
                },
                confirmTag = "create-crate-save",
                cancelTag = "create-crate-cancel",
            )
        }

        val menuPlaylist = menuFor
        if (menuPlaylist != null && !renameOpen) {
            PlaylistMenuSheet(
                playlist = menuPlaylist,
                testId = "playlist-menu-${menuPlaylist.id}",
                onRename = {
                    renameOpen = true
                    renameText = menuPlaylist.name
                },
                onDelete = { deleteCrate(menuPlaylist) },
                onCancel = { menuFor = null },
            )
        }

        if (renameOpen && menuPlaylist != null) {
            OverlayDialog(
                testId = "rename-crate-modal",
                title = "RENAME CRATE",
                value = renameText,
                onValueChange = { renameText = it },
                inputTag = "rename-crate-input",
                confirmLabel = "SAVE",
                onConfirm = { renameCrate(menuPlaylist) },
                onCancel = {
                    renameOpen = false
                    renameText = ""
                },
                confirmTag = "rename-crate-save",
                cancelTag = "rename-crate-cancel",
            )
        }

        ToastHost(controller = toastController)
    }
}

@Composable
private fun LibraryEmptyState(chip: LibraryChip) {
    val copy = when (chip) {
        LibraryChip.ARTISTS -> "No artists yet" to "Songs you play will show artists here"
        LibraryChip.ALBUMS -> "No albums yet" to "Music you play will collect here"
        LibraryChip.CRATES -> "No crates yet" to "Your smart crates fill themselves as you listen"
        LibraryChip.DOWNLOADED -> "No downloads" to "Save from the player for offline listening"
        LibraryChip.PLAYLISTS -> return
    }
    val icon = if (chip == LibraryChip.DOWNLOADED) {
        libraryGlyph("arrow-down-circle-outline")
    } else {
        libraryGlyph("albums-outline")
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(32.dp)
            .testTag("library-empty-state"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            icon,
            color = PulseColors.ink40,
            fontSize = 40.sp,
            fontFamily = PulseFonts.archivo,
        )
        Text(
            copy.first.uppercase(Locale.ROOT),
            color = PulseColors.ink,
            fontFamily = PulseFonts.display,
            fontSize = 17.sp,
            textAlign = TextAlign.Center,
        )
        Text(
            copy.second.uppercase(Locale.ROOT),
            color = PulseColors.ink60,
            textAlign = TextAlign.Center,
            style = TextStyle(
                fontFamily = PulseFonts.spaceMono,
                fontSize = 10.sp,
                letterSpacing = 0.6.sp,
                textAlign = TextAlign.Center,
            ),
        )
    }
}

@Composable
private fun LibraryGridCell(
    item: LibraryItem,
    cell: Dp,
    scrollY: Double,
    onOpen: () -> Unit,
) {
    Brutal(
        onClick = onOpen,
        shadow = 3.dp,
        modifier = Modifier.width(cell).testTag("library-grid-cell-${item.key}"),
    ) {
        Column(modifier = Modifier.width(cell)) {
            when (item.kind) {
                "liked" -> LibraryKindTile(
                    glyph = libraryGlyph("heart"),
                    background = PulseColors.orange,
                    foreground = PulseColors.ink,
                    size = cell,
                    glyphSize = 38,
                    tag = "library-grid-kind-${item.key}",
                )
                "stats" -> LibraryKindTile(
                    glyph = libraryGlyph("pulse"),
                    background = PulseColors.ink,
                    foreground = PulseColors.acid,
                    size = cell,
                    glyphSize = 38,
                    tag = "library-grid-kind-${item.key}",
                )
                "ai" -> LibraryKindTile(
                    glyph = libraryGlyph("sparkles"),
                    background = PulseColors.acid,
                    foreground = PulseColors.ink,
                    size = cell,
                    glyphSize = 38,
                    tag = "library-grid-kind-${item.key}",
                )
                else -> ParallaxArtwork(
                    uri = item.artwork,
                    seed = item.seed,
                    size = cell,
                    scrollY = scrollY,
                    visible = true,
                    reduceMotion = false,
                    dataSaver = false,
                    shape = if (item.circle) ArtworkShape.CIRCLE else ArtworkShape.SQUARE,
                    modifier = Modifier.testTag("library-grid-art-${item.key}"),
                )
            }
            Text(
                text = item.title.uppercase(Locale.ROOT),
                modifier = Modifier.padding(top = 8.dp),
                color = PulseColors.ink,
                fontFamily = PulseFonts.archivo,
                fontWeight = FontWeight.Bold,
                fontSize = 12.5.sp,
                letterSpacing = 0.2.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            MonoText(
                item.subtitle,
                modifier = Modifier.padding(top = 2.dp),
                size = 9.sp,
                color = PulseColors.ink40,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun LibraryKindTile(
    glyph: String,
    background: Color,
    foreground: Color,
    size: Dp,
    glyphSize: Int,
    tag: String,
    borderWidth: Dp = 1.5.dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .testTag(tag)
            .background(background)
            .border(borderWidth, PulseColors.ink),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            glyph,
            color = foreground,
            fontSize = glyphSize.sp,
            fontFamily = PulseFonts.archivo,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryListRow(
    item: LibraryItem,
    index: Int,
    playlist: Playlist?,
    onOpen: () -> Unit,
    onMenu: (Playlist) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val tagModifier = if (item.playlistId != null) {
        Modifier.testTag("library-playlist-${item.playlistId}")
    } else {
        Modifier.testTag("library-item")
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = LibrarySpec.LIST_ROW_MIN_HEIGHT_DP.dp)
            .background(if (pressed) PulseColors.paper2 else PulseColors.paper)
            .bottomRule(1.dp, PulseColors.ink16)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onOpen,
                onLongClick = if (playlist != null) ({ onMenu(playlist) }) else null,
            )
            .then(tagModifier)
            .padding(horizontal = 18.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        MonoText(
            (index + 1).toString().padStart(2, '0'),
            modifier = Modifier.width(22.dp),
            size = 10.sp,
            color = PulseColors.ink40,
            bold = true,
        )
        when (item.kind) {
            "liked" -> LibraryKindTile(
                glyph = libraryGlyph("heart"),
                background = PulseColors.orange,
                foreground = PulseColors.ink,
                size = LibrarySpec.LIST_ROW_ART_DP.dp,
                glyphSize = 22,
                tag = "library-list-kind-${item.key}",
            )
            "stats" -> LibraryKindTile(
                glyph = libraryGlyph("pulse"),
                background = PulseColors.ink,
                foreground = PulseColors.acid,
                size = LibrarySpec.LIST_ROW_ART_DP.dp,
                glyphSize = 22,
                tag = "library-list-kind-${item.key}",
            )
            "ai" -> LibraryKindTile(
                glyph = libraryGlyph("sparkles"),
                background = PulseColors.acid,
                foreground = PulseColors.ink,
                size = LibrarySpec.LIST_ROW_ART_DP.dp,
                glyphSize = 22,
                tag = "library-list-kind-${item.key}",
            )
            "crate" -> LibraryKindTile(
                glyph = crateGlyph(item.key),
                background = PulseColors.paper2,
                foreground = PulseColors.ink,
                size = LibrarySpec.LIST_ROW_ART_DP.dp,
                glyphSize = 22,
                tag = "library-list-kind-${item.key}",
                borderWidth = 2.dp,
            )
            else -> Artwork(
                uri = item.artwork,
                seed = item.seed,
                size = LibrarySpec.LIST_ROW_ART_DP.dp,
                shape = if (item.circle) ArtworkShape.CIRCLE else ArtworkShape.SQUARE,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title.uppercase(Locale.ROOT),
                color = PulseColors.ink,
                fontFamily = PulseFonts.archivo,
                fontWeight = FontWeight.Bold,
                fontSize = 13.5.sp,
                letterSpacing = 0.2.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            MonoText(
                item.subtitle,
                modifier = Modifier.padding(top = 2.dp),
                size = 9.5.sp,
                color = PulseColors.ink40,
                maxLines = 1,
            )
        }
        Text(
            libraryGlyph("chevron-forward"),
            color = PulseColors.ink40,
            fontSize = 15.sp,
            fontFamily = PulseFonts.archivo,
        )
    }
}

@Composable
private fun PlaylistMenuSheet(
    playlist: Playlist,
    testId: String,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PulseColors.overlay)
            .clickable(onClick = onCancel)
            .testTag("$testId-overlay")
            .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .hardShadow(6.dp, PulseColors.ink)
                .background(PulseColors.paper)
                .border(2.dp, PulseColors.ink)
                .clickable(enabled = false) {}
                .testTag(testId),
        ) {
            Text(
                playlist.name.uppercase(Locale.ROOT),
                modifier = Modifier
                    .fillMaxWidth()
                    .bottomRule(2.dp, PulseColors.ink)
                    .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 10.dp),
                color = PulseColors.ink,
                fontFamily = PulseFonts.display,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            SheetAction(
                glyph = libraryGlyph("pencil-outline"),
                label = "RENAME",
                color = PulseColors.ink,
                tag = "playlist-menu-rename",
                onClick = onRename,
            )
            SheetAction(
                glyph = libraryGlyph("trash-outline"),
                label = "DELETE CRATE",
                color = PulseColors.orangeDeep,
                tag = "playlist-menu-delete",
                onClick = onDelete,
            )
            SheetAction(
                glyph = libraryGlyph("close"),
                label = "CANCEL",
                color = PulseColors.ink60,
                tag = "playlist-menu-cancel",
                onClick = onCancel,
            )
        }
    }
}

@Composable
private fun SheetAction(
    glyph: String,
    label: String,
    color: Color,
    tag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .bottomRule(1.dp, PulseColors.ink16)
            .testTag(tag)
            .padding(horizontal = 16.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            glyph,
            color = color,
            fontSize = 18.sp,
            fontFamily = PulseFonts.archivo,
        )
        MonoText(label, size = 10.5.sp, color = color, bold = true, letterSpacing = 0.8.sp)
    }
}

@Composable
private fun OverlayDialog(
    testId: String,
    title: String,
    value: String?,
    onValueChange: (String) -> Unit = {},
    inputTag: String?,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    confirmTag: String? = null,
    cancelTag: String? = null,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PulseColors.overlay)
            .clickable(onClick = onCancel)
            .testTag("$testId-overlay")
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .hardShadow(6.dp, PulseColors.ink)
                .background(PulseColors.paper)
                .border(2.dp, PulseColors.ink)
                .clickable(enabled = false) {}
                .padding(24.dp)
                .testTag(testId),
        ) {
            Text(
                title,
                color = PulseColors.ink,
                fontFamily = PulseFonts.display,
                fontSize = 17.sp,
            )
            if (value != null && inputTag != null) {
                Spacer(Modifier.height(16.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .background(PulseColors.paper)
                        .border(1.5.dp, PulseColors.ink)
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty()) {
                        MonoText(
                            "CRATE NAME",
                            size = 12.sp,
                            color = PulseColors.ink40,
                            bold = true,
                            letterSpacing = 0.6.sp,
                        )
                    }
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        modifier = Modifier.fillMaxSize().testTag(inputTag),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { onConfirm() }),
                        textStyle = TextStyle(
                            color = PulseColors.ink,
                            fontFamily = PulseFonts.spaceMono,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            letterSpacing = 0.6.sp,
                        ),
                        cursorBrush = SolidColor(PulseColors.orange),
                        decorationBox = { innerTextField ->
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                innerTextField()
                            }
                        },
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Brutal(
                    onClick = onCancel,
                    shadow = 0.dp,
                    pressOffset = 1.dp,
                    modifier = Modifier.weight(1f).testTag(cancelTag ?: "dialog-cancel"),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(PulseColors.paper)
                            .border(1.5.dp, PulseColors.ink)
                            .padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        MonoText("CANCEL", size = 10.5.sp, color = PulseColors.ink, bold = true)
                    }
                }
                Brutal(
                    onClick = onConfirm,
                    shadow = 0.dp,
                    pressOffset = 1.dp,
                    modifier = Modifier.weight(1f).testTag(confirmTag ?: "dialog-confirm"),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(PulseColors.acid)
                            .border(1.5.dp, PulseColors.ink)
                            .padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        MonoText(confirmLabel, size = 10.5.sp, color = PulseColors.ink, bold = true)
                    }
                }
            }
        }
    }
}
