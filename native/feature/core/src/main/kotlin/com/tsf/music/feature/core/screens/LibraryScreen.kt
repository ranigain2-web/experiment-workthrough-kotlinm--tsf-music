package com.tsf.music.feature.core.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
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
import com.tsf.music.core.model.Collection
import com.tsf.music.core.model.Playlist
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.components.Artwork
import com.tsf.music.feature.core.components.ArtworkShape
import com.tsf.music.feature.core.components.ToastController
import com.tsf.music.feature.core.components.ToastHost
import com.tsf.music.feature.core.contracts.LibraryData
import com.tsf.music.feature.core.contracts.PulseLibrarySource
import com.tsf.music.feature.core.contracts.SmartCrates
import com.tsf.music.feature.core.library.sortPlaylistsPinnedFirst
import com.tsf.music.feature.core.ui.PulseChip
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

    /** floor((frame − 18×2 − 10) / 2) — exact TS grid cell width. */
    fun gridCellWidth(frameWidth: Int): Int =
        floor((frameWidth - HORIZONTAL_PADDING_DP * 2 - GRID_GAP_DP) / 2.0).toInt()
}

private data class LibraryItem(
    val key: String,
    val title: String,
    val subtitle: String,
    val artwork: String = "",
    val kind: String,
    val tracks: List<Track> = emptyList(),
    val playlistId: String? = null,
    val albumId: String? = null,
    val circle: Boolean = false,
)

/**
 * PULSE Crates: playlists/artists/albums/smart-crates/downloads chips,
 * REAL playlist CRUD, smart-crate re-resolve on re-tap, pinned-first
 * ordering with truthful PINNED marker, sort + list/grid toggle with
 * parallax cover cells (grid width `floor((frame-36-10)/2)`).
 */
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
    var cratesFailed by remember { mutableStateOf(false) }
    var createOpen by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var menuFor by remember { mutableStateOf<Playlist?>(null) }
    var renameOpen by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }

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
        scope.launch {
            try {
                crates = source.smartCrates()
                cratesFailed = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                crates = null
                cratesFailed = true
            }
        }
    }

    LaunchedEffect(chip) {
        if (chip == LibraryChip.CRATES) reloadCrates()
    }

    fun createCrate() {
        val name = newName.trim()
        if (name.isEmpty()) return
        scope.launch {
            try {
                source.createPlaylist(name)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                toastController.show("COULD NOT CREATE THE CRATE", "alert-outline")
            }
            newName = ""
            createOpen = false
            reloadKey += 1
        }
    }

    fun renameCrate(playlist: Playlist) {
        val name = renameText.trim()
        if (name.isEmpty()) return
        scope.launch {
            try {
                source.renamePlaylist(playlist.id, name)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                toastController.show("COULD NOT RENAME THE CRATE", "alert-outline")
            }
            renameOpen = false
            menuFor = null
            renameText = ""
            reloadKey += 1
        }
    }

    fun deleteCrate(playlist: Playlist) {
        scope.launch {
            try {
                source.deletePlaylist(playlist.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                toastController.show("COULD NOT DELETE THE CRATE", "alert-outline")
            }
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
                if (cratesFailed) {
                    items += LibraryItem(
                        key = "crates-unavailable",
                        title = "Crates unavailable right now",
                        subtitle = "The ledger did not open \u00B7 select Crates again to retry",
                        kind = "crate",
                    )
                }
            } else {
                listOf(
                    "heavy" to ("Heavy Rotation" to c.heavyRotation),
                    "forgotten" to ("Forgotten Gems" to c.forgottenGems),
                    "graveyard" to ("The Graveyard" to c.graveyard),
                ).forEach { (key, pair) ->
                    val (title, tracks) = pair
                    items += LibraryItem(
                        key = key,
                        title = title,
                        subtitle = if (tracks.isNotEmpty()) "Smart crate \u00B7 ${tracks.size} songs"
                        else "Smart crate \u00B7 empty right now",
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
                kind = "liked",
                tracks = favorites,
            )
            items += LibraryItem(
                key = "stats",
                title = "Your Sound",
                subtitle = "Your listening stats",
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
                    artwork = p.tracks.firstOrNull()?.artwork.orEmpty(),
                    kind = if (p.aiGenerated) "ai" else "playlist",
                    tracks = p.tracks,
                    playlistId = p.id,
                )
            }
        }
        LibraryChip.ARTISTS -> {
            val seen = HashSet<String>()
            (favorites + (current?.recents ?: emptyList())).forEach { t ->
                if (seen.add(t.artist)) {
                    items += LibraryItem(
                        key = "artist-${t.artist}",
                        title = t.artist,
                        subtitle = "Artist",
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
            val byAlbum = LinkedHashMap<String, MutableList<Track>>()
            (favorites + (current?.recents ?: emptyList())).forEach { t ->
                val alb = t.album ?: ""
                if (alb.isNotEmpty()) {
                    val entry = byAlbum.getOrPut(alb) { mutableListOf() }
                    if (entry.none { it.id == t.id }) entry.add(t)
                }
            }
            byAlbum.entries
                .sortedWith { a, b ->
                    a.key.lowercase(Locale.ROOT).compareTo(b.key.lowercase(Locale.ROOT))
                }
                .forEach { (alb, tracks) ->
                    items += LibraryItem(
                        key = "album-${alb}",
                        title = alb,
                        subtitle = "Album \u00B7 ${tracks.first().artist}",
                        artwork = tracks.first().artwork,
                        kind = "album",
                        tracks = tracks,
                        albumId = alb,
                    )
                }
        }
        LibraryChip.DOWNLOADED -> {
            (current?.downloads ?: emptyList()).forEach { t ->
                items += LibraryItem(
                    key = t.id,
                    title = t.title,
                    subtitle = "Song \u00B7 ${t.artist}",
                    artwork = t.artwork,
                    kind = "track",
                    tracks = listOf(t),
                )
            }
        }
    }

    fun openItem(item: LibraryItem) {
        if (item.kind == "stats") return
        if (item.kind == "crate" && item.tracks.isEmpty()) {
            if (item.key != "crates-unavailable") {
                toastController.show(
                    "${item.title.uppercase(Locale.ROOT)} IS EMPTY \u2014 KEEP LISTENING AND IT FILLS ITSELF",
                    "folder-open-outline",
                )
            }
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
            onOpenAlbum(item.title, item.tracks)
            return
        }
        if (item.kind == "track") {
            onOpenAlbum(item.title, item.tracks)
            return
        }
    }

    Box(modifier = modifier.fillMaxSize().background(PulseColors.paper).testTag("library-screen")) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 190.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                OutlineText(
                    text = "The Crates",
                    style = PulseTypeStyles.heroDisplay.copy(fontSize = 30.sp),
                    maxLines = 1,
                    modifier = Modifier.testTag("library-title"),
                )
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(PulseColors.paper2)
                        .border(2.dp, PulseColors.ink)
                        .clickable { createOpen = true }
                        .testTag("library-add-btn")
                        .semantics { contentDescription = "New crate" },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("+", color = PulseColors.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (loadError) {
                Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp).testTag("library-error")) {
                    MonoText("COULD NOT LOAD YOUR CRATES", size = 10.sp, color = PulseColors.ink60, bold = true)
                    Spacer(Modifier.height(6.dp))
                    PulseChip(
                        label = "RETRY",
                        active = false,
                        onClick = { reloadKey += 1 },
                        testId = "library-retry",
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LibraryChip.entries.forEach { c ->
                    PulseChip(
                        label = c.label,
                        active = chip == c,
                        onClick = {
                            val wasCrates = chip == LibraryChip.CRATES
                            chip = c
                            // LaunchedEffect(chip) resolves on first entry; an already-selected
                            // CRATES tap has no key change, so re-resolve explicitly (once).
                            if (c == LibraryChip.CRATES && wasCrates) reloadCrates()
                        },
                        testId = "library-chip-${c.wire}",
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Brutal(
                    onClick = onOpenGenreMap,
                    shadow = 2.dp,
                    modifier = Modifier.testTag("genre-map-btn"),
                ) {
                    MonoText(
                        "THE GENRE MAP",
                        modifier = Modifier.background(PulseColors.paper2).padding(horizontal = 10.dp, vertical = 7.dp),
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
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier
                        .clickable { sortRecent = !sortRecent }
                        .padding(4.dp)
                        .testTag("library-sort-toggle")
                        .semantics { contentDescription = "Sort order" },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MonoText("\u2195", size = 11.sp, color = PulseColors.ink60)
                    MonoText(if (sortRecent) "RECENT" else "A-Z", size = 10.sp, color = PulseColors.ink60, bold = true, letterSpacing = 1.sp)
                }
                Box(
                    modifier = Modifier
                        .clickable { grid = !grid }
                        .padding(4.dp)
                        .testTag("library-grid-toggle")
                        .semantics { contentDescription = if (grid) "Switch to list view" else "Switch to grid view" },
                ) {
                    MonoText(if (grid) "LIST" else "GRID", size = 10.sp, color = PulseColors.ink60, bold = true)
                }
            }
            if (chip == LibraryChip.PLAYLISTS) {
                Brutal(
                    onClick = { onOpenLiked(favorites) },
                    shadow = 4.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 6.dp)
                        .testTag("liked-hero"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(PulseColors.orange)
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Liked\nSongs",
                                color = PulseColors.ink,
                                fontFamily = PulseFonts.display,
                                fontSize = 24.sp,
                                lineHeight = 25.sp,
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
                                .size(34.dp)
                                .background(PulseColors.ink)
                                .clip(RoundedCornerShape(999.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("\u25B6", color = PulseColors.acid, fontSize = 15.sp)
                        }
                    }
                }
            }

            when {
                grid -> {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                            .testTag("library-grid"),
                    ) {
                        val cell = LibrarySpec.gridCellWidth(maxWidth.value.toInt()).coerceAtLeast(80).dp
                        Column(
                            modifier = Modifier.padding(horizontal = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            items.chunked(2).forEach { pair ->
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    pair.forEach { item ->
                                        LibraryGridCell(item = item, cell = cell, seed = item.key) { openItem(item) }
                                    }
                                    if (pair.size == 1) Spacer(Modifier.width(cell))
                                }
                            }
                        }
                    }
                }
                else -> {
                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("library-list")) {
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

            Brutal(
                onClick = onOpenPremium,
                shadow = 4.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp)
                    .testTag("premium-banner"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(PulseColors.paper2)
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("TSF Premium", color = PulseColors.ink, fontFamily = PulseFonts.display, fontSize = 18.sp)
                        MonoText(
                            "320 kbps stays free forever. Premium adds lossless AAC+ transport, waveform seek and offline artwork caching.",
                            modifier = Modifier.padding(top = 6.dp),
                            size = 10.sp,
                            color = PulseColors.ink60,
                            maxLines = 3,
                        )
                    }
                    Box(modifier = Modifier.background(PulseColors.ink).padding(horizontal = 8.dp, vertical = 6.dp)) {
                        MonoText("TRY 1 MONTH FREE", size = 9.sp, color = PulseColors.acid, bold = true)
                    }
                }
            }
            MonoText(
                "PULSE EDITION \u00B7 VERSION 4.0.0",
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
                size = 9.sp,
                color = PulseColors.ink40,
            )
        }

        if (chip == LibraryChip.PLAYLISTS && (current?.playlists?.size ?: 0) == 0) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 190.dp)
                    .testTag("library-empty"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "OPEN YOUR FIRST CRATE",
                    color = PulseColors.ink,
                    fontFamily = PulseFonts.display,
                    fontSize = 18.sp,
                )
                MonoText("IT'S EASY \u2014 WE'LL HELP YOU", size = 10.sp, color = PulseColors.ink60)
                Spacer(Modifier.height(10.dp))
                PulseChip(
                    label = "CREATE",
                    active = true,
                    onClick = { createOpen = true },
                    testId = "library-empty-create",
                )
            }
        }

        if (createOpen) {
            OverlayDialog(
                testId = "create-crate-modal",
                title = "New crate",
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
            OverlayDialog(
                testId = "playlist-menu-${menuPlaylist.id}",
                title = menuPlaylist.name.uppercase(Locale.ROOT),
                value = null,
                inputTag = null,
                confirmLabel = null,
                onConfirm = {},
                onCancel = { menuFor = null },
                cancelTag = "playlist-menu-cancel",
                extraActions = listOf(
                    Triple("RENAME", "playlist-menu-rename", { renameOpen = true; renameText = menuPlaylist.name }),
                    Triple("DELETE CRATE", "playlist-menu-delete", { deleteCrate(menuPlaylist) }),
                ),
            )
        }

        if (renameOpen && menuPlaylist != null) {
            OverlayDialog(
                testId = "rename-crate-modal",
                title = "Rename crate",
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
private fun LibraryGridCell(
    item: LibraryItem,
    cell: Dp,
    seed: String,
    onOpen: () -> Unit,
) {
    Box(modifier = Modifier.width(cell).testTag("library-item")) {
        Brutal(
            onClick = onOpen,
            shadow = 3.dp,
            modifier = Modifier.width(cell).testTag("library-grid-cell-${item.key}"),
        ) {
            Column(modifier = Modifier.width(cell).background(PulseColors.paper2).padding(8.dp)) {
            if (item.kind == "liked") {
                Box(
                    modifier = Modifier
                        .size(cell - 16.dp)
                        .background(PulseColors.orange),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("\u2665", color = PulseColors.ink, fontSize = 32.sp)
                }
            } else {
                Artwork(
                    uri = item.artwork,
                    seed = seed,
                    size = cell - 16.dp,
                    shape = if (item.circle) ArtworkShape.CIRCLE else ArtworkShape.SQUARE,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = item.title.uppercase(Locale.ROOT),
                color = PulseColors.ink,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            MonoText(item.subtitle, size = 8.5.sp, color = PulseColors.ink60, maxLines = 1)
            }
        }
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
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 4.dp)
            .testTag("library-item"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(PulseColors.paper2)
                .border(1.5.dp, PulseColors.ink)
                .combinedClickable(
                    onClick = onOpen,
                    onLongClick = if (playlist != null) ({ onMenu(playlist) }) else null,
                )
                .padding(10.dp)
                .then(if (item.playlistId != null) Modifier.testTag("library-playlist-${item.playlistId}") else Modifier),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (item.kind == "liked") {
                Box(
                    modifier = Modifier.size(44.dp).background(PulseColors.orange),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("\u2665", color = PulseColors.ink, fontSize = 19.sp)
                }
            } else {
                Artwork(
                    uri = item.artwork,
                    seed = item.key,
                    size = 44.dp,
                    shape = if (item.circle) ArtworkShape.CIRCLE else ArtworkShape.SQUARE,
                    bordered = false,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    color = PulseColors.ink,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                MonoText(item.subtitle.uppercase(Locale.ROOT), size = 8.5.sp, color = PulseColors.ink60, maxLines = 1)
            }
            if (playlist != null) {
                Box(
                    modifier = Modifier
                        .clickable { onMenu(playlist) }
                        .padding(6.dp)
                        .testTag("library-playlist-menu-${playlist.id}")
                        .semantics { contentDescription = "Crate menu" },
                ) {
                    MonoText("\u22EF", size = 15.sp, color = PulseColors.ink60, bold = true)
                }
            } else {
                MonoText((index + 1).toString().padStart(2, '0'), size = 8.5.sp, color = PulseColors.ink40)
            }
        }
    }
}

@Composable
private fun OverlayDialog(
    testId: String,
    title: String,
    value: String?,
    onValueChange: (String) -> Unit = {},
    inputTag: String?,
    confirmLabel: String?,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    confirmTag: String? = null,
    cancelTag: String? = null,
    extraActions: List<Triple<String, String, () -> Unit>> = emptyList(),
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99161513))
            .clickable(onClick = onCancel)
            .testTag("$testId-overlay"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 36.dp)
                .fillMaxWidth()
                .hardShadow(4.dp, PulseColors.ink)
                .background(PulseColors.paper)
                .border(2.dp, PulseColors.ink)
                .clickable(enabled = false) {}
                .padding(18.dp)
                .testTag(testId),
        ) {
            Text(title, color = PulseColors.ink, fontFamily = PulseFonts.display, fontSize = 20.sp)
            if (value != null && inputTag != null) {
                Spacer(Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(PulseColors.paper2)
                        .border(1.5.dp, PulseColors.ink)
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                ) {
                    if (value.isEmpty()) {
                        MonoText("CRATE NAME", size = 10.sp, color = PulseColors.ink40)
                    }
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        modifier = Modifier.fillMaxWidth().testTag(inputTag),
                        singleLine = true,
                        textStyle = TextStyle(
                            color = PulseColors.ink,
                            fontFamily = PulseFonts.archivo,
                            fontSize = 12.5.sp,
                        ),
                        cursorBrush = SolidColor(PulseColors.orange),
                    )
                }
            }
            extraActions.forEach { (label, tag, action) ->
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = action)
                        .padding(vertical = 8.dp)
                        .testTag(tag),
                ) {
                    MonoText(label, size = 10.5.sp, color = PulseColors.ink, bold = true, letterSpacing = 0.8.sp)
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (confirmLabel != null) {
                    Box(
                        modifier = Modifier
                            .clickable(onClick = onConfirm)
                            .background(PulseColors.acid)
                            .border(1.5.dp, PulseColors.ink)
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                            .testTag(confirmTag ?: "dialog-confirm"),
                    ) {
                        MonoText(confirmLabel, size = 10.5.sp, color = PulseColors.ink, bold = true)
                    }
                }
                Box(
                    modifier = Modifier
                        .clickable(onClick = onCancel)
                        .border(1.5.dp, PulseColors.ink)
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                        .testTag(cancelTag ?: "dialog-cancel"),
                ) {
                    MonoText("CANCEL", size = 10.5.sp, color = PulseColors.ink, bold = true)
                }
            }
        }
    }
}
