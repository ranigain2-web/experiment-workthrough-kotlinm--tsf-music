package com.tsf.music.feature.core.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.model.Playlist
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.feature.core.contracts.PulseMetaOverride
import com.tsf.music.feature.core.contracts.PulsePlaybackEnv
import com.tsf.music.feature.core.contracts.PulsePlaylistAddResult
import com.tsf.music.feature.core.contracts.PulseTrackMenuExtraAction
import com.tsf.music.feature.core.player.Bookmark
import com.tsf.music.feature.core.player.BookmarkService
import com.tsf.music.feature.core.player.bookmarkTimeLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private suspend fun <T> honest(fallback: T, block: suspend () -> T): T = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (e: Exception) {
    fallback
}

/**
 * The long-press/SAVE context sheet for any track — exact port of
 * `src/components/TrackMenu.tsx`: header (override-applied), screen extras,
 * Edit info, song memory, bookmark list, taste corrections, Play next /
 * Add to queue, playlist picker + create, and Download/YouTube.
 *
 * Edit info, memory and bookmarks expand inline between the extras and the
 * taste/queue actions, exactly like the TS tree; the playlist picker and
 * create step replace the root list as a separate branch.
 *
 * All persistence goes through defaulted [PulsePlaybackEnv] seams; every
 * ordinary failure is an honest toast, and cancellation always propagates.
 */
@Composable
fun PulseTrackMenu(
    track: Track?,
    visible: Boolean,
    env: PulsePlaybackEnv,
    toast: ToastController,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    bookmarks: BookmarkService? = null,
    extraActions: List<PulseTrackMenuExtraAction> = emptyList(),
) {
    val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var storyOpen by remember { mutableStateOf(false) }
    var bmOpen by remember { mutableStateOf(false) }
    var playlists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var downloaded by remember { mutableStateOf(false) }
    var override by remember { mutableStateOf<PulseMetaOverride?>(null) }
    var storyText by remember { mutableStateOf("") }
    var storyExists by remember { mutableStateOf(false) }
    var bmRows by remember { mutableStateOf<List<Bookmark>>(emptyList()) }
    var newName by remember { mutableStateOf("") }
    var eTitle by remember { mutableStateOf("") }
    var eArtist by remember { mutableStateOf("") }
    var eAlbum by remember { mutableStateOf("") }
    var eArtwork by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var openSeq by remember { mutableIntStateOf(0) }
    var bmReq by remember { mutableIntStateOf(0) }

    LaunchedEffect(visible, track?.id) {
        if (!visible) {
            openSeq += 1
            bmReq += 1
            return@LaunchedEffect
        }
        val menuTrack = track ?: return@LaunchedEffect
        val seq = ++openSeq
        picking = false
        creating = false
        editing = false
        storyOpen = false
        bmOpen = false
        playlists = emptyList()
        downloaded = false
        override = null
        storyText = ""
        storyExists = false
        bmRows = emptyList()
        newName = ""
        busy = false
        val loadedPlaylists = honest(emptyList<Playlist>()) { env.trackMenuPlaylists() }
        if (seq != openSeq) return@LaunchedEffect
        playlists = loadedPlaylists
        val loadedDownloaded = honest(false) { env.isDownloaded(menuTrack.id) }
        if (seq != openSeq) return@LaunchedEffect
        downloaded = loadedDownloaded
        val loadedOverride = honest<PulseMetaOverride?>(null) { env.metaOverride(menuTrack) }
        if (seq != openSeq) return@LaunchedEffect
        override = loadedOverride
        val loadedStory = honest<String?>(null) { env.trackStory(menuTrack) }
        if (seq != openSeq) return@LaunchedEffect
        if (!loadedStory.isNullOrEmpty()) {
            storyExists = true
            storyText = loadedStory
        }
    }

    if (!visible || track == null) return

    fun close() {
        onClose()
    }

    fun openEditor() {
        val current = override?.sanitized()
        eTitle = current?.title ?: track.title
        eArtist = current?.artist ?: track.artist
        eAlbum = current?.album ?: track.album.orEmpty()
        eArtwork = current?.artwork ?: track.artwork
        editing = true
    }

    fun saveEdits() {
        if (busy) return
        val draft = PulseMetaOverride(eTitle, eArtist, eAlbum, eArtwork).sanitized()
        busy = true
        scope.launch {
            try {
                if (draft.isBlank()) {
                    if (override != null) {
                        val ok = honest(false) { env.removeMetaOverride(track) }
                        if (ok) {
                            override = null
                            toast.show(TrackMenuSpec.TOAST_INFO_RESTORED, "refresh-outline")
                        } else {
                            toast.show(TrackMenuSpec.TOAST_RESTORE_FAILED, "alert-outline")
                        }
                    } else {
                        toast.show(TrackMenuSpec.TOAST_NOTHING_TO_CHANGE, "information-circle-outline")
                    }
                } else {
                    val ok = honest(false) { env.saveMetaOverride(track, draft) }
                    if (ok) {
                        override = draft
                        toast.show(TrackMenuSpec.TOAST_INFO_SAVED, "create-outline")
                    } else {
                        toast.show(TrackMenuSpec.TOAST_INFO_FAILED, "alert-outline")
                    }
                }
                close()
            } finally {
                busy = false
            }
        }
    }

    fun resetEdits() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val ok = honest(false) { env.removeMetaOverride(track) }
                if (ok) {
                    override = null
                    toast.show(TrackMenuSpec.TOAST_INFO_RESTORED, "refresh-outline")
                } else {
                    toast.show(TrackMenuSpec.TOAST_RESTORE_FAILED, "alert-outline")
                }
                close()
            } finally {
                busy = false
            }
        }
    }

    fun saveStory() {
        if (busy) return
        val text = storyText
        busy = true
        scope.launch {
            try {
                if (text.isBlank()) {
                    if (storyExists) {
                        val ok = honest(false) { env.removeTrackStory(track) }
                        if (ok) {
                            storyExists = false
                            storyText = ""
                            toast.show(TrackMenuSpec.TOAST_MEMORY_REMOVED, "trash-outline")
                        } else {
                            toast.show(TrackMenuSpec.TOAST_MEMORY_REMOVE_FAILED, "alert-outline")
                        }
                    } else {
                        toast.show(TrackMenuSpec.TOAST_NOTHING_TO_REMEMBER, "information-circle-outline")
                    }
                } else {
                    val ok = honest(false) { env.saveTrackStory(track, text) }
                    if (ok) {
                        storyExists = true
                        toast.show(TrackMenuSpec.TOAST_MEMORY_SAVED, "heart-outline")
                    } else {
                        toast.show(TrackMenuSpec.TOAST_MEMORY_FAILED, "alert-outline")
                    }
                }
                close()
            } finally {
                busy = false
            }
        }
    }

    fun removeStory() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val ok = honest(false) { env.removeTrackStory(track) }
                if (ok) {
                    storyExists = false
                    storyText = ""
                    toast.show(TrackMenuSpec.TOAST_MEMORY_REMOVED, "trash-outline")
                } else {
                    toast.show(TrackMenuSpec.TOAST_MEMORY_REMOVE_FAILED, "alert-outline")
                }
                close()
            } finally {
                busy = false
            }
        }
    }

    fun openBookmarks() {
        val req = ++bmReq
        bmOpen = true
        bmRows = emptyList()
        scope.launch {
            val rows = honest(emptyList<Bookmark>()) {
                bookmarks?.list(track.id) ?: emptyList()
            }
            if (req == bmReq) bmRows = rows
        }
    }

    fun removeBookmark(id: String) {
        val service = bookmarks ?: return
        scope.launch {
            val ok = honest(false) { service.remove(id) }
            if (ok) {
                bmRows = bmRows.filter { it.id != id }
            } else {
                toast.show("COULD NOT REMOVE THE BOOKMARK", "alert-outline")
            }
        }
    }

    fun add(playlist: Playlist) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val result = honest(PulsePlaylistAddResult.FAILED) {
                    env.addToPlaylist(playlist.id, track)
                }
                when (result) {
                    PulsePlaylistAddResult.ADDED ->
                        toast.show(TrackMenuSpec.addedToast(playlist.name), "checkmark-circle")
                    PulsePlaylistAddResult.ALREADY_PRESENT ->
                        toast.show(TrackMenuSpec.alreadyToast(playlist.name), "checkmark-circle")
                    PulsePlaylistAddResult.FAILED ->
                        toast.show(TrackMenuSpec.TOAST_PLAYLIST_FAILED, "alert-outline")
                }
                close()
            } finally {
                busy = false
            }
        }
    }

    fun createAndAdd() {
        if (busy) return
        val name = newName.trim().ifEmpty { TrackMenuSpec.DEFAULT_PLAYLIST_NAME }
        busy = true
        scope.launch {
            try {
                val created = honest<Playlist?>(null) { env.createPlaylistWithTrack(name, track) }
                if (created != null) {
                    toast.show(
                        TrackMenuSpec.createdToast(created.name, track.title),
                        "add-circle",
                    )
                } else {
                    toast.show(TrackMenuSpec.TOAST_CREATE_FAILED, "alert-outline")
                }
                close()
            } finally {
                busy = false
            }
        }
    }

    fun playNext() {
        close()
        scope.launch {
            val ok = honest(false) { env.playNext(track) }
            if (ok) {
                toast.show(TrackMenuSpec.playingNextToast(track.title), "play")
            } else {
                toast.show(TrackMenuSpec.TOAST_QUEUE_FAILED, "alert-outline")
            }
        }
    }

    fun addToQueue() {
        close()
        scope.launch {
            val ok = honest(false) { env.addToQueue(track) }
            if (ok) {
                toast.show(TrackMenuSpec.addedToQueueToast(track.title), "add")
            } else {
                toast.show(TrackMenuSpec.TOAST_QUEUE_FAILED, "alert-outline")
            }
        }
    }

    fun taste(action: suspend () -> Boolean, success: String, icon: String) {
        close()
        scope.launch {
            val ok = honest(false) { action() }
            toast.show(
                if (ok) success else TrackMenuSpec.TOAST_TASTE_FAILED,
                if (ok) icon else "alert-outline",
            )
        }
    }

    fun download() {
        close()
        toast.show(TrackMenuSpec.downloadingToast(track.title), "arrow-down-circle-outline")
        scope.launch {
            val ok = honest(false) { env.downloadTrack(track) }
            if (ok) {
                downloaded = true
                toast.show(TrackMenuSpec.downloadedToast(track.title), "checkmark-circle")
            } else {
                toast.show(TrackMenuSpec.downloadFailedToast(track.title), "alert-circle-outline")
            }
        }
    }

    Box(modifier = modifier.fillMaxSize().testTag(TrackMenuSpec.TRACK_MENU_TAG)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(PulseColors.ink.copy(alpha = 0.45f))
                .testTag("track-menu-backdrop")
                .clickable { close() },
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .background(PulseColors.paper)
                .testTag("track-menu-sheet")
                .pointerInput(Unit) { detectTapGestures { } }
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(PulseColors.ink),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        val stroke = 2.dp.toPx()
                        drawRect(
                            color = PulseColors.ink,
                            topLeft = androidx.compose.ui.geometry.Offset(0f, size.height - stroke),
                            size = androidx.compose.ui.geometry.Size(size.width, stroke),
                        )
                    }
                    .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = TrackMenuSpec.shownTitle(track, override),
                    modifier = Modifier.testTag("track-menu-title"),
                    color = PulseColors.ink,
                    fontFamily = PulseFonts.display,
                    fontSize = 17.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                MonoText(
                    text = TrackMenuSpec.shownArtist(track, override),
                    modifier = Modifier.testTag("track-menu-artist"),
                    size = 10.sp,
                    color = PulseColors.ink60,
                    letterSpacing = 0.8.sp,
                    maxLines = 1,
                )
            }

            Column(modifier = Modifier.fillMaxWidth().testTag(TrackMenuSpec.ACTIONS_TAG)) {
                if (!picking) {
                    extraActions.forEachIndexed { index, action ->
                        MenuAction(
                            icon = action.icon,
                            label = action.label,
                            tag = "track-menu-extra-$index",
                            onClick = {
                                action.onPress()
                                close()
                            },
                        )
                    }

                    if (editing) {
                        EditInfoSection(
                            title = eTitle,
                            artist = eArtist,
                            album = eAlbum,
                            artwork = eArtwork,
                            hasOverride = override != null,
                            onTitle = { eTitle = it },
                            onArtist = { eArtist = it },
                            onAlbum = { eAlbum = it },
                            onArtwork = { eArtwork = it },
                            onSecondary = { if (override != null) resetEdits() else editing = false },
                            onSave = { saveEdits() },
                        )
                    } else {
                        MenuAction(
                            icon = TrackMenuSpec.ICON_EDIT,
                            label = TrackMenuSpec.EDIT_INFO,
                            tag = "track-menu-edit-info",
                            onClick = { openEditor() },
                        )
                    }

                    if (storyOpen) {
                        StorySection(
                            storyExists = storyExists,
                            text = storyText,
                            onText = {
                                if (it.length <= TrackMenuSpec.STORY_MAX_CHARS) storyText = it
                            },
                            onBack = { storyOpen = false },
                            onRemove = { removeStory() },
                            onSave = { saveStory() },
                        )
                    } else {
                        MenuAction(
                            icon = TrackMenuSpec.ICON_MEMORY,
                            label = if (storyExists) TrackMenuSpec.EDIT_MEMORY else TrackMenuSpec.ADD_MEMORY,
                            tag = "track-menu-story",
                            onClick = { storyOpen = true },
                        )
                    }

                    if (bmOpen) {
                        BookmarksSection(
                            rows = bmRows,
                            onDelete = { removeBookmark(it) },
                            onBack = { bmOpen = false },
                        )
                    } else {
                        MenuAction(
                            icon = TrackMenuSpec.ICON_BOOKMARKS,
                            label = TrackMenuSpec.BOOKMARKS,
                            tag = "track-menu-bookmarks",
                            onClick = { openBookmarks() },
                        )
                    }

                    MenuAction(
                        icon = TrackMenuSpec.ICON_NOT_FOR_ME,
                        label = TrackMenuSpec.NOT_FOR_ME,
                        tag = "track-menu-not-for-me",
                        dim = true,
                        onClick = {
                            taste(
                                action = { env.notForMe(track) },
                                success = TrackMenuSpec.notForMeToast(track.title),
                                icon = "remove-circle-outline",
                            )
                        },
                    )
                    MenuAction(
                        icon = TrackMenuSpec.ICON_BOOST,
                        label = TrackMenuSpec.boostLabel(track.artist),
                        tag = "track-menu-boost",
                        onClick = {
                            taste(
                                action = { env.boostArtist(track.artist) },
                                success = TrackMenuSpec.boostToast(track.artist),
                                icon = "trending-up",
                            )
                        },
                    )
                    MenuAction(
                        icon = TrackMenuSpec.ICON_MUTE,
                        label = TrackMenuSpec.muteLabel(track.artist),
                        tag = "track-menu-mute",
                        dim = true,
                        onClick = {
                            taste(
                                action = { env.muteArtist(track.artist) },
                                success = TrackMenuSpec.muteToast(track.artist),
                                icon = "volume-mute",
                            )
                        },
                    )
                    MenuAction(
                        icon = TrackMenuSpec.ICON_PLAY_NEXT,
                        label = TrackMenuSpec.PLAY_NEXT,
                        tag = "track-menu-play-next",
                        onClick = { playNext() },
                    )
                    MenuAction(
                        icon = TrackMenuSpec.ICON_ADD,
                        label = TrackMenuSpec.ADD_TO_QUEUE,
                        tag = "track-menu-add-queue",
                        onClick = { addToQueue() },
                    )
                    MenuAction(
                        icon = TrackMenuSpec.ICON_PLAYLIST,
                        label = TrackMenuSpec.ADD_TO_PLAYLIST,
                        tag = "track-menu-add-playlist",
                        onClick = { picking = true },
                    )
                    if (track.source == TrackSource.YOUTUBE) {
                        MenuAction(
                            icon = "cloud-offline-outline",
                            label = TrackMenuSpec.YOUTUBE_ONLY,
                            tag = "track-menu-youtube-only",
                            dim = true,
                            onClick = { close() },
                        )
                    } else {
                        MenuAction(
                            icon = if (downloaded) TrackMenuSpec.ICON_DOWNLOADED else TrackMenuSpec.ICON_DOWNLOAD,
                            label = if (downloaded) TrackMenuSpec.DOWNLOADED else TrackMenuSpec.DOWNLOAD,
                            tag = "track-menu-download",
                            dim = downloaded,
                            onClick = {
                                if (downloaded) close() else download()
                            },
                        )
                    }
                } else if (creating) {
                    PickerTitle(TrackMenuSpec.NEW_PLAYLIST_TITLE)
                    MenuInput(
                        value = newName,
                        onValueChange = { newName = it },
                        placeholder = TrackMenuSpec.PLAYLIST_NAME_PLACEHOLDER,
                        tag = "track-menu-create-name",
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MenuButton(
                            label = TrackMenuSpec.BACK,
                            tag = "track-menu-create-back",
                            primary = false,
                            onClick = { creating = false },
                        )
                        MenuButton(
                            label = TrackMenuSpec.CREATE,
                            tag = "track-menu-create-submit",
                            primary = true,
                            onClick = { createAndAdd() },
                        )
                    }
                } else {
                    PickerTitle(TrackMenuSpec.PICKER_TITLE)
                    MenuAction(
                        icon = TrackMenuSpec.ICON_PLAYLIST,
                        label = TrackMenuSpec.NEW_PLAYLIST,
                        tag = "track-menu-new-playlist",
                        onClick = {
                            newName = ""
                            creating = true
                        },
                    )
                    playlists.forEach { playlist ->
                        MenuAction(
                            icon = "musical-notes-outline",
                            label = TrackMenuSpec.playlistRowLabel(playlist.name, playlist.tracks.size),
                            tag = "track-menu-playlist-${playlist.id}",
                            onClick = { add(playlist) },
                        )
                    }
                    if (playlists.isEmpty()) {
                        MonoText(
                            text = TrackMenuSpec.NO_PLAYLISTS,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                            size = 10.sp,
                            color = PulseColors.ink40,
                            letterSpacing = 0.6.sp,
                        )
                    }
                    MenuAction(
                        icon = TrackMenuSpec.ICON_BACK,
                        label = TrackMenuSpec.BACK,
                        tag = "track-menu-picker-back",
                        dim = true,
                        onClick = { picking = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun EditInfoSection(
    title: String,
    artist: String,
    album: String,
    artwork: String,
    hasOverride: Boolean,
    onTitle: (String) -> Unit,
    onArtist: (String) -> Unit,
    onAlbum: (String) -> Unit,
    onArtwork: (String) -> Unit,
    onSecondary: () -> Unit,
    onSave: () -> Unit,
) {
    PickerTitle(TrackMenuSpec.EDIT_INFO_TITLE)
    MenuInput(
        value = title,
        onValueChange = onTitle,
        placeholder = "Title",
        tag = "track-menu-edit-title",
    )
    MenuInput(
        value = artist,
        onValueChange = onArtist,
        placeholder = "Artist",
        tag = "track-menu-edit-artist",
    )
    MenuInput(
        value = album,
        onValueChange = onAlbum,
        placeholder = "Album",
        tag = "track-menu-edit-album",
    )
    MenuInput(
        value = artwork,
        onValueChange = onArtwork,
        placeholder = "Artwork URL",
        tag = "track-menu-edit-artwork",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MenuButton(
            label = if (hasOverride) TrackMenuSpec.RESET else TrackMenuSpec.BACK,
            tag = "track-menu-edit-secondary",
            primary = false,
            onClick = onSecondary,
        )
        MenuButton(
            label = TrackMenuSpec.SAVE,
            tag = "track-menu-edit-save",
            primary = true,
            onClick = onSave,
        )
    }
}

@Composable
private fun StorySection(
    storyExists: Boolean,
    text: String,
    onText: (String) -> Unit,
    onBack: () -> Unit,
    onRemove: () -> Unit,
    onSave: () -> Unit,
) {
    PickerTitle(
        if (storyExists) TrackMenuSpec.MEMORY_TITLE_EDIT else TrackMenuSpec.MEMORY_TITLE_ADD,
    )
    MenuInput(
        value = text,
        onValueChange = onText,
        placeholder = TrackMenuSpec.STORY_PLACEHOLDER,
        tag = "track-menu-story-input",
        multiline = true,
    )
    if (!storyExists) {
        MonoText(
            text = TrackMenuSpec.STORY_HINT,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            size = 9.sp,
            color = PulseColors.ink40,
            letterSpacing = 0.8.sp,
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MenuButton(
            label = TrackMenuSpec.BACK,
            tag = "track-menu-story-back",
            primary = false,
            onClick = onBack,
        )
        if (storyExists) {
            MenuButton(
                label = TrackMenuSpec.REMOVE,
                tag = "track-menu-story-remove",
                primary = false,
                onClick = onRemove,
            )
        }
        MenuButton(
            label = TrackMenuSpec.SAVE,
            tag = "track-menu-story-save",
            primary = true,
            onClick = onSave,
        )
    }
}

@Composable
private fun BookmarksSection(
    rows: List<Bookmark>,
    onDelete: (String) -> Unit,
    onBack: () -> Unit,
) {
    PickerTitle(TrackMenuSpec.BOOKMARKS)
    if (rows.isEmpty()) {
        MonoText(
            text = TrackMenuSpec.NO_BOOKMARKS_YET,
            modifier = Modifier
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag("track-menu-bookmarks-empty"),
            size = 10.sp,
            color = PulseColors.ink40,
            letterSpacing = 0.6.sp,
        )
    } else {
        rows.forEach { bookmark ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("track-menu-bookmark-${bookmark.id}")
                    .drawBehind {
                        val stroke = 1.dp.toPx()
                        drawRect(
                            color = PulseColors.ink16,
                            topLeft = androidx.compose.ui.geometry.Offset(0f, size.height - stroke),
                            size = androidx.compose.ui.geometry.Size(size.width, stroke),
                        )
                    }
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "\uD83D\uDD16",
                    color = PulseColors.ink,
                    fontSize = 14.sp,
                )
                MonoText(
                    text = bookmarkTimeLabel(bookmark.positionMs),
                    size = 11.sp,
                    color = PulseColors.ink,
                    bold = true,
                    letterSpacing = 0.5.sp,
                )
                Text(
                    text = bookmark.note.ifBlank { TrackMenuSpec.NO_NOTE },
                    modifier = Modifier.weight(1f),
                    color = PulseColors.ink60,
                    fontFamily = PulseFonts.spaceMono,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(
                    modifier = Modifier
                        .clickable { onDelete(bookmark.id) }
                        .padding(6.dp)
                        .testTag("track-menu-bookmark-del-${bookmark.id}"),
                ) {
                    Text("\u2296", color = PulseColors.ink40, fontSize = 14.sp)
                }
            }
        }
    }
    MenuAction(
        icon = TrackMenuSpec.ICON_BACK,
        label = TrackMenuSpec.BACK,
        tag = "track-menu-bookmarks-back",
        dim = true,
        onClick = onBack,
    )
}

@Composable
private fun PickerTitle(text: String) {
    MonoText(
        text = text,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 6.dp),
        size = 9.5.sp,
        color = PulseColors.ink60,
        bold = true,
        letterSpacing = 2.sp,
    )
}

@Composable
private fun MenuAction(
    icon: String,
    label: String,
    tag: String,
    onClick: () -> Unit,
    dim: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
            .drawBehind {
                val stroke = 1.dp.toPx()
                drawRect(
                    color = PulseColors.ink16,
                    topLeft = androidx.compose.ui.geometry.Offset(0f, size.height - stroke),
                    size = androidx.compose.ui.geometry.Size(size.width, stroke),
                )
            }
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = menuGlyph(icon),
            color = if (dim) PulseColors.ink40 else PulseColors.ink,
            fontSize = 17.sp,
        )
        MonoText(
            text = label,
            size = 12.sp,
            color = if (dim) PulseColors.ink40 else PulseColors.ink,
            bold = true,
            letterSpacing = 1.sp,
            maxLines = 1,
        )
    }
}

@Composable
private fun MenuInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    tag: String,
    multiline: Boolean = false,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 8.dp)
            .heightIn(min = if (multiline) 88.dp else 44.dp)
            .background(PulseColors.paper)
            .border(1.5.dp, PulseColors.ink)
            .testTag("$tag-box")
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().testTag(tag),
            textStyle = TextStyle(
                color = PulseColors.ink,
                fontFamily = PulseFonts.spaceMono,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
            ),
            cursorBrush = SolidColor(PulseColors.orange),
            singleLine = !multiline,
            decorationBox = { inner ->
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        color = PulseColors.ink40,
                        fontFamily = PulseFonts.spaceMono,
                        fontSize = 12.sp,
                    )
                }
                inner()
            },
        )
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.MenuButton(
    label: String,
    tag: String,
    primary: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .weight(1f)
            .background(if (primary) PulseColors.acid else PulseColors.paper)
            .border(1.5.dp, PulseColors.ink)
            .clickable { onClick() }
            .testTag(tag)
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        MonoText(
            text = label,
            size = 11.sp,
            color = PulseColors.ink,
            bold = true,
            letterSpacing = 1.sp,
        )
    }
}

/** Compact glyph stand-ins for the Ionicons used by the TS sheet. */
private fun menuGlyph(icon: String): String = when {
    icon.contains("radio") -> "\u25C9"
    icon.contains("share") -> "\u2197"
    icon.contains("create") -> "\u270E"
    icon.contains("sparkles") -> "\u2726"
    icon.contains("time") -> "\u25F7"
    icon.contains("close-circle") -> "\u2298"
    icon.contains("trending-up") -> "\u2191"
    icon.contains("volume-mute") -> "\u229D"
    icon.contains("play-forward") -> "\u25B8\u2502"
    icon.contains("add-circle") -> "\u2295"
    icon.contains("add") -> "+"
    icon.contains("checkmark") -> "\u2713"
    icon.contains("arrow-down") -> "\u2193"
    icon.contains("cloud") -> "\u2601"
    icon.contains("chevron-back") -> "\u2039"
    icon.contains("musical-notes") -> "\u266B"
    icon.contains("trash") -> "\u2715"
    icon.contains("refresh") -> "\u21BB"
    icon.contains("heart") -> "\u2661"
    icon.contains("information") -> "i"
    icon.contains("alert") -> "!"
    icon.contains("play") -> "\u25B8"
    else -> "\u2022"
}
