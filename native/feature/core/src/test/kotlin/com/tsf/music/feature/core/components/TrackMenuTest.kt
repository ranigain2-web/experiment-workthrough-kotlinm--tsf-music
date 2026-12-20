package com.tsf.music.feature.core.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.feature.core.FakeBookmarkStore
import com.tsf.music.feature.core.FakePlaybackEnv
import com.tsf.music.feature.core.PulseComposeBase
import com.tsf.music.feature.core.contracts.PulseMetaOverride
import com.tsf.music.feature.core.contracts.PulsePlaylistAddResult
import com.tsf.music.feature.core.contracts.PulseRadioOutcome
import com.tsf.music.feature.core.contracts.PulseTrackMenuExtraAction
import com.tsf.music.feature.core.fixturePlaylist
import com.tsf.music.feature.core.fixtureTrack
import com.tsf.music.feature.core.player.BookmarkService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33], qualifiers = "w411dp-h1400dp")
class TrackMenuTest : PulseComposeBase() {

    private fun mount(
        track: Track,
        env: FakePlaybackEnv,
        toast: ToastController,
        visible: MutableState<Boolean>,
        bookmarks: BookmarkService? = null,
        extraActions: List<PulseTrackMenuExtraAction> = emptyList(),
    ) {
        setPulseContent {
            Box(modifier = Modifier.fillMaxSize()) {
                PulseTrackMenu(
                    track = track,
                    visible = visible.value,
                    env = env,
                    toast = toast,
                    onClose = { visible.value = false },
                    bookmarks = bookmarks,
                    extraActions = extraActions,
                )
                ToastHost(controller = toast)
            }
        }
    }

    private fun reopen(visible: MutableState<Boolean>) {
        visible.value = true
        settle()
        settle()
    }

    @Test
    fun F24_trackMenuRootHeaderActionsAndExactOrder() {
        val track = fixtureTrack(
            "t1",
            title = "Song One",
            artist = "Artist One feat Guest",
            artwork = "https://img/one.jpg",
            album = "Album One",
        )
        val env = FakePlaybackEnv(initialQueue = listOf(track))
        env.metaOverrideValue = PulseMetaOverride(title = "Corrected", artist = "Fixed Artist")
        val toast = ToastController()
        val visible = mutableStateOf(true)
        mount(track, env, toast, visible)
        settle()

        compose.onNodeWithTag("track-menu").assertExists()
        compose.onNodeWithTag("track-menu-title").assertTextEquals("CORRECTED")
        compose.onNodeWithTag("track-menu-artist").assertTextEquals("FIXED ARTIST")

        val orderedTags = listOf(
            "track-menu-edit-info",
            "track-menu-story",
            "track-menu-bookmarks",
            "track-menu-not-for-me",
            "track-menu-boost",
            "track-menu-mute",
            "track-menu-play-next",
            "track-menu-add-queue",
            "track-menu-add-playlist",
            "track-menu-download",
        )
        val tops = orderedTags.map {
            compose.onNodeWithTag(it).getUnclippedBoundsInRoot().top.value
        }
        assertEquals(tops.sorted(), tops)

        compose.onNodeWithText("EDIT INFO", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("ADD A MEMORY", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("YOUR BOOKMARKS FOR THIS SONG", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("NOT FOR ME", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("BOOST ARTIST ONE", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("MUTE ARTIST ONE", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("PLAY NEXT", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("ADD TO QUEUE", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("ADD TO PLAYLIST", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("DOWNLOAD", useUnmergedTree = true).assertExists()
    }

    @Test
    fun F24_trackMenuQueueAndTasteActionsToastAndClose() {
        val track = fixtureTrack("t1", title = "Song One", artist = "Artist One feat Guest")
        val env = FakePlaybackEnv(initialQueue = listOf(track))
        val toast = ToastController()
        val visible = mutableStateOf(true)
        mount(track, env, toast, visible)
        settle()

        compose.onNodeWithTag("track-menu-play-next").performClick()
        settle()
        assertEquals(listOf(track), env.playNextCalls)
        assertEquals("Playing next: Song One", toast.current?.message)
        assertFalse(visible.value)
        compose.onNodeWithTag("track-menu").assertDoesNotExist()

        reopen(visible)
        compose.onNodeWithTag("track-menu-add-queue").performClick()
        settle()
        assertEquals(listOf(track), env.addToQueueCalls)
        assertEquals("Added to queue: Song One", toast.current?.message)
        assertFalse(visible.value)

        reopen(visible)
        compose.onNodeWithTag("track-menu-not-for-me").performClick()
        settle()
        assertEquals(listOf(track), env.notForMeCalls)
        assertEquals("Got it \u2014 fewer songs like Song One", toast.current?.message)
        assertFalse(visible.value)

        reopen(visible)
        compose.onNodeWithTag("track-menu-boost").performClick()
        settle()
        assertEquals(listOf("Artist One feat Guest"), env.boostArtistCalls)
        assertEquals("Artist One will show up more", toast.current?.message)

        reopen(visible)
        compose.onNodeWithTag("track-menu-mute").performClick()
        settle()
        assertEquals(listOf("Artist One feat Guest"), env.muteArtistCalls)
        assertEquals("Artist One won't be recommended", toast.current?.message)

        // Honest failures: a false result never claims success.
        env.playNextResult = false
        reopen(visible)
        compose.onNodeWithTag("track-menu-play-next").performClick()
        settle()
        assertEquals("Could not queue that song", toast.current?.message)

        env.tasteResult = false
        reopen(visible)
        compose.onNodeWithTag("track-menu-boost").performClick()
        settle()
        assertEquals(TrackMenuSpec.TOAST_TASTE_FAILED, toast.current?.message)
    }

    @Test
    fun F24_trackMenuEditInfoPrefillsSavesAndSanitizes() {
        val track = fixtureTrack(
            "t1",
            title = "Song One",
            artist = "Artist One",
            artwork = "https://img/one.jpg",
            album = "Album One",
        )
        val env = FakePlaybackEnv()
        val toast = ToastController()
        val visible = mutableStateOf(true)
        mount(track, env, toast, visible)
        settle()

        compose.onNodeWithTag("track-menu-edit-info").performClick()
        settle()
        compose.onNodeWithText("EDIT INFO \u00B7 THIS DEVICE ONLY", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("track-menu-edit-info").assertDoesNotExist()
        compose.onNodeWithTag("track-menu-play-next").assertExists()

        compose.onNodeWithTag("track-menu-edit-title").performTextClearance()
        compose.onNodeWithTag("track-menu-edit-title").performTextInput("  Fixed Title  ")
        settle()
        compose.onNodeWithTag("track-menu-edit-save").performClick()
        settle()

        assertEquals(1, env.savedMetaOverrides.size)
        val (savedTrack, savedOverride) = env.savedMetaOverrides.last()
        assertEquals(track, savedTrack)
        assertEquals(
            PulseMetaOverride(
                title = "Fixed Title",
                artist = "Artist One",
                album = "Album One",
                artwork = "https://img/one.jpg",
            ),
            savedOverride,
        )
        assertEquals(TrackMenuSpec.TOAST_INFO_SAVED, toast.current?.message)
        assertFalse(visible.value)
        assertTrue(env.removedMetaOverrides.isEmpty())
    }

    @Test
    fun F24_trackMenuEditInfoBlankSaveRestoresOrIsHonestNoOp() {
        val track = fixtureTrack("t1", title = "Song One", artist = "Artist One")
        val env = FakePlaybackEnv()
        env.metaOverrideValue = PulseMetaOverride(title = "Corrected", artist = "Fixed")
        val toast = ToastController()
        val visible = mutableStateOf(true)
        mount(track, env, toast, visible)
        settle()

        compose.onNodeWithTag("track-menu-edit-info").performClick()
        settle()
        listOf(
            "track-menu-edit-title",
            "track-menu-edit-artist",
            "track-menu-edit-album",
            "track-menu-edit-artwork",
        ).forEach { tag ->
            compose.onNodeWithTag(tag).performTextClearance()
        }
        settle()
        compose.onNodeWithTag("track-menu-edit-save").performClick()
        settle()
        assertEquals(listOf(track), env.removedMetaOverrides)
        assertTrue(env.savedMetaOverrides.isEmpty())
        assertEquals(TrackMenuSpec.TOAST_INFO_RESTORED, toast.current?.message)

        // Reset from the editor also restores provider truth.
        env.metaOverrideValue = PulseMetaOverride(title = "Corrected")
        reopen(visible)
        compose.onNodeWithTag("track-menu-edit-info").performClick()
        settle()
        compose.onNodeWithText("RESET", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("track-menu-edit-secondary").performClick()
        settle()
        assertEquals(2, env.removedMetaOverrides.size)
        assertEquals(TrackMenuSpec.TOAST_INFO_RESTORED, toast.current?.message)

        // Blank save with no override is an honest no-op, never a fake save.
        env.metaOverrideValue = null
        val removedBefore = env.removedMetaOverrides.size
        reopen(visible)
        compose.onNodeWithTag("track-menu-edit-info").performClick()
        settle()
        listOf(
            "track-menu-edit-title",
            "track-menu-edit-artist",
            "track-menu-edit-album",
            "track-menu-edit-artwork",
        ).forEach { tag ->
            compose.onNodeWithTag(tag).performTextClearance()
        }
        settle()
        compose.onNodeWithTag("track-menu-edit-save").performClick()
        settle()
        assertEquals(TrackMenuSpec.TOAST_NOTHING_TO_CHANGE, toast.current?.message)
        assertEquals(removedBefore, env.removedMetaOverrides.size)
        assertTrue(env.savedMetaOverrides.isEmpty())
    }

    @Test
    fun F24_trackMenuStoryEditorLoadsSavesRemovesAndHonestBlank() {
        val track = fixtureTrack("t1", title = "Song One", artist = "Artist One")
        val env = FakePlaybackEnv()
        env.trackStoryValue = "A rainy night"
        val toast = ToastController()
        val visible = mutableStateOf(true)
        mount(track, env, toast, visible)
        settle()

        compose.onNodeWithText("EDIT THE MEMORY", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("track-menu-story").performClick()
        settle()
        compose.onNodeWithTag("track-menu-story").assertDoesNotExist()
        compose.onNodeWithTag("track-menu-not-for-me").assertExists()
        compose.onNodeWithTag("track-menu-story-input").assertTextContains("A rainy night")
        compose.onNodeWithTag("track-menu-story-save").performClick()
        settle()
        assertEquals(1, env.savedTrackStories.size)
        assertEquals(track, env.savedTrackStories.last().first)
        assertEquals("A rainy night", env.savedTrackStories.last().second)
        assertEquals(TrackMenuSpec.TOAST_MEMORY_SAVED, toast.current?.message)

        // Blank save on an existing memory removes it.
        reopen(visible)
        compose.onNodeWithTag("track-menu-story").performClick()
        settle()
        compose.onNodeWithTag("track-menu-story-input").performTextClearance()
        settle()
        compose.onNodeWithTag("track-menu-story-save").performClick()
        settle()
        assertEquals(listOf(track), env.removedTrackStories)
        assertEquals(TrackMenuSpec.TOAST_MEMORY_REMOVED, toast.current?.message)

        // Remove button also removes.
        reopen(visible)
        compose.onNodeWithTag("track-menu-story").performClick()
        settle()
        compose.onNodeWithTag("track-menu-story-remove").performClick()
        settle()
        assertEquals(2, env.removedTrackStories.size)
        assertEquals(TrackMenuSpec.TOAST_MEMORY_REMOVED, toast.current?.message)

        // No memory → honest hint and no-op blank save.
        env.trackStoryValue = null
        reopen(visible)
        compose.onNodeWithText("ADD A MEMORY", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("track-menu-story").performClick()
        settle()
        compose.onNodeWithText(TrackMenuSpec.STORY_HINT, useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("track-menu-story-save").performClick()
        settle()
        assertEquals(TrackMenuSpec.TOAST_NOTHING_TO_REMEMBER, toast.current?.message)
        assertEquals(2, env.removedTrackStories.size)
    }

    @Test
    fun F24_trackMenuBookmarksLoadLazilyAndDeleteHonestly() {
        val track = fixtureTrack("t1", title = "Song One", artist = "Artist One")
        val key = "songone|artistone"
        val store = FakeBookmarkStore()
        val service = BookmarkService(store)
        val first = runBlocking { service.add(key, 30_000.0, "intro", 10L) }!!
        val second = runBlocking { service.add(key, 60_000.0, "", 20L) }!!
        store.forTrackCalls = 0
        val env = FakePlaybackEnv()
        val toast = ToastController()
        val visible = mutableStateOf(true)
        mount(track, env, toast, visible, bookmarks = service)
        settle()

        // Lazy: never read until the listener opens the list.
        assertEquals(0, store.forTrackCalls)
        compose.onNodeWithTag("track-menu-bookmarks").performClick()
        settle()
        assertEquals(1, store.forTrackCalls)
        compose.onNodeWithTag("track-menu-bookmarks").assertDoesNotExist()
        compose.onNodeWithTag("track-menu-boost").assertExists()
        compose.onNodeWithTag("track-menu-bookmark-${first.id}").assertExists()
        compose.onNodeWithTag("track-menu-bookmark-${second.id}").assertExists()
        compose.onNodeWithText("intro", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("no note", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("0:30", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("1:00", useUnmergedTree = true).assertExists()

        // Failed delete keeps the row visible silently (TS best-effort parity).
        store.delFail = true
        compose.onNodeWithTag("track-menu-bookmark-del-${first.id}").performClick()
        settle()
        compose.onNodeWithTag("track-menu-bookmark-${first.id}").assertExists()
        assertNull(toast.current)

        store.delFail = false
        compose.onNodeWithTag("track-menu-bookmark-del-${first.id}").performClick()
        settle()
        compose.onNodeWithTag("track-menu-bookmark-${first.id}").assertDoesNotExist()
        assertNull(store.rows[first.id])
        compose.onNodeWithTag("track-menu-bookmarks-back").performClick()
        settle()

        // Honest empty state.
        runBlocking { service.remove(second.id) }
        compose.onNodeWithTag("track-menu-bookmarks").performClick()
        settle()
        compose.onNodeWithText(TrackMenuSpec.NO_BOOKMARKS_YET, useUnmergedTree = true).assertExists()
    }

    @Test
    fun F24_trackMenuPlaylistPickerAddAlreadyEmptyAndCreate() {
        val track = fixtureTrack("t1", title = "Song One", artist = "Artist One")
        val p1 = fixturePlaylist("p1", name = "Road Trip", tracks = listOf(track, fixtureTrack("t2")))
        val p2 = fixturePlaylist("p2", name = "Focus")
        val env = FakePlaybackEnv()
        env.trackMenuPlaylists = listOf(p1, p2)
        val toast = ToastController()
        val visible = mutableStateOf(true)
        mount(track, env, toast, visible)
        settle()

        compose.onNodeWithTag("track-menu-add-playlist").performClick()
        settle()
        compose.onNodeWithText("ADD TO PLAYLIST", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("ROAD TRIP \u00B7 2", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("FOCUS \u00B7 0", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("NEW PLAYLIST\u2026", useUnmergedTree = true).assertExists()

        compose.onNodeWithTag("track-menu-playlist-p1").performClick()
        settle()
        assertEquals(listOf("p1" to track), env.addedToPlaylist)
        assertEquals("Added to Road Trip", toast.current?.message)
        assertFalse(visible.value)

        env.addToPlaylistResult = PulsePlaylistAddResult.ALREADY_PRESENT
        reopen(visible)
        compose.onNodeWithTag("track-menu-add-playlist").performClick()
        settle()
        compose.onNodeWithTag("track-menu-playlist-p1").performClick()
        settle()
        assertEquals("Already in Road Trip", toast.current?.message)

        env.addToPlaylistResult = PulsePlaylistAddResult.FAILED
        reopen(visible)
        compose.onNodeWithTag("track-menu-add-playlist").performClick()
        settle()
        compose.onNodeWithTag("track-menu-playlist-p2").performClick()
        settle()
        assertEquals(TrackMenuSpec.TOAST_PLAYLIST_FAILED, toast.current?.message)

        // Empty picker says so honestly.
        env.trackMenuPlaylists = emptyList()
        reopen(visible)
        compose.onNodeWithTag("track-menu-add-playlist").performClick()
        settle()
        compose.onNodeWithText(TrackMenuSpec.NO_PLAYLISTS.uppercase(), useUnmergedTree = true).assertExists()

        // New playlist: blank name falls back to "New Playlist".
        compose.onNodeWithTag("track-menu-new-playlist").performClick()
        settle()
        compose.onNodeWithText("NEW PLAYLIST", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("track-menu-create-submit").performClick()
        settle()
        assertEquals(listOf("New Playlist" to track), env.createdWithTrack)
        assertNotNull(toast.current)
        assertEquals(
            "Created \u201CNew Playlist\u201D with Song One",
            toast.current?.message,
        )

        // Named create + honest failure path.
        reopen(visible)
        compose.onNodeWithTag("track-menu-add-playlist").performClick()
        settle()
        compose.onNodeWithTag("track-menu-new-playlist").performClick()
        settle()
        compose.onNodeWithTag("track-menu-create-name").performTextInput("Gym")
        settle()
        env.createPlaylistWithTrackResult = { fixturePlaylist("pl-gym", it) }
        compose.onNodeWithTag("track-menu-create-submit").performClick()
        settle()
        assertEquals("Gym" to track, env.createdWithTrack.last())
        assertEquals("Created \u201CGym\u201D with Song One", toast.current?.message)

        env.createPlaylistWithTrackResult = { null }
        reopen(visible)
        compose.onNodeWithTag("track-menu-add-playlist").performClick()
        settle()
        compose.onNodeWithTag("track-menu-new-playlist").performClick()
        settle()
        compose.onNodeWithTag("track-menu-create-submit").performClick()
        settle()
        assertEquals(TrackMenuSpec.TOAST_CREATE_FAILED, toast.current?.message)
    }

    @Test
    fun F24_trackMenuDownloadAndYouTubeParity() {
        val track = fixtureTrack("t1", title = "Song One", artist = "Artist One")
        val env = FakePlaybackEnv()
        val toast = ToastController()
        val visible = mutableStateOf(true)
        mount(track, env, toast, visible)
        settle()

        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("track-menu-download").performScrollTo().performClick()
        compose.mainClock.autoAdvance = false
        settle()
        assertEquals(listOf(track), env.downloadCalls)
        assertEquals("Downloaded Song One", toast.current?.message)
        assertTrue(env.downloaded)
        assertFalse(visible.value)

        // Now downloaded: label flips and tapping never re-downloads.
        reopen(visible)
        compose.onNodeWithText("DOWNLOADED", useUnmergedTree = true).assertExists()
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("track-menu-download").performScrollTo().performClick()
        compose.mainClock.autoAdvance = false
        settle()
        assertEquals(1, env.downloadCalls.size)
        assertFalse(visible.value)

        // Failure is honest.
        env.downloaded = false
        env.downloadResult = false
        reopen(visible)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("track-menu-download").performScrollTo().performClick()
        compose.mainClock.autoAdvance = false
        settle()
        assertEquals("Couldn't download Song One", toast.current?.message)
    }

    @Test
    fun F24_trackMenuYoutubeTrackStreamsOnly() {
        val yt = fixtureTrack(
            "yt1",
            title = "Video Song",
            artist = "Artist YT",
            source = TrackSource.YOUTUBE,
        )
        val env = FakePlaybackEnv()
        val toast = ToastController()
        val visible = mutableStateOf(true)
        mount(yt, env, toast, visible)
        settle()

        compose.onNodeWithText("YOUTUBE STREAMS ONLY", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("track-menu-download").assertDoesNotExist()
        assertTrue(env.downloadCalls.isEmpty())
        compose.onNodeWithTag("track-menu-youtube-only").performClick()
        settle()
        assertFalse(visible.value)
    }

    @Test
    fun F24_trackMenuExtraActionsInjectedAtTop() {
        val track = fixtureTrack("t1", title = "Song One", artist = "Artist One")
        val env = FakePlaybackEnv()
        val toast = ToastController()
        val visible = mutableStateOf(true)
        var radioClicks = 0
        var shareClicks = 0
        mount(
            track = track,
            env = env,
            toast = toast,
            visible = visible,
            extraActions = listOf(
                PulseTrackMenuExtraAction(
                    icon = "radio-outline",
                    label = "Go to song radio",
                    onPress = { radioClicks += 1 },
                ),
                PulseTrackMenuExtraAction(
                    icon = "share-outline",
                    label = "Share",
                    onPress = { shareClicks += 1 },
                ),
            ),
        )
        settle()

        val editTop = compose.onNodeWithTag("track-menu-edit-info").getUnclippedBoundsInRoot().top.value
        val radioTop = compose.onNodeWithTag("track-menu-extra-0").getUnclippedBoundsInRoot().top.value
        val shareTop = compose.onNodeWithTag("track-menu-extra-1").getUnclippedBoundsInRoot().top.value
        assertTrue(radioTop < shareTop && shareTop < editTop)
        compose.onNodeWithText("GO TO SONG RADIO", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("SHARE", useUnmergedTree = true).assertExists()

        compose.onNodeWithTag("track-menu-extra-0").performClick()
        settle()
        assertEquals(1, radioClicks)
        assertFalse(visible.value)

        reopen(visible)
        compose.onNodeWithTag("track-menu-extra-1").performClick()
        settle()
        assertEquals(1, shareClicks)
        assertFalse(visible.value)
    }

    @Test
    fun F24_trackMenuStaleTrackStoryResponseNeverLeaksIntoNextTrack() {
        val trackA = fixtureTrack("a", title = "Track A", artist = "Artist A")
        val trackB = fixtureTrack("b", title = "Track B", artist = "Artist B")
        val gate = CompletableDeferred<Unit>()
        val env = FakePlaybackEnv()
        env.trackStoryGate = gate
        env.trackStoryHook = { t -> "${t.title} story" }
        val toast = ToastController()
        var visible by mutableStateOf(true)
        var current by mutableStateOf(trackA)
        setPulseContent {
            Box(modifier = Modifier.fillMaxSize()) {
                PulseTrackMenu(
                    track = current,
                    visible = visible,
                    env = env,
                    toast = toast,
                    onClose = { visible = false },
                )
                ToastHost(controller = toast)
            }
        }
        settle()
        visible = false
        settle()
        current = trackB
        visible = true
        settle()
        gate.complete(Unit)
        settle()

        compose.onNodeWithTag("track-menu-story").performClick()
        settle()
        compose.onNodeWithTag("track-menu-story-input").assertTextContains("Track B story")
        compose.onNodeWithTag("track-menu-story-save").performClick()
        settle()
        assertEquals("Track B story", env.savedTrackStories.last().second)
    }

    @Test
    fun F24_trackMenuSheetScrollsWithTouch() {
        val track = fixtureTrack("t1", title = "Song One", artist = "Artist One")
        val env = FakePlaybackEnv()
        val toast = ToastController()
        val visible = mutableStateOf(true)
        mount(track, env, toast, visible)
        settle()

        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("track-menu-sheet").performTouchInput { swipeUp() }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        settle()
        compose.onNodeWithTag("track-menu-download").assertIsDisplayed()
    }

    @Test
    fun F24_trackMenuBackdropClosesSheetBodyTapsDoNot() {
        val track = fixtureTrack("t1", title = "Song One", artist = "Artist One")
        val env = FakePlaybackEnv()
        val toast = ToastController()
        val visible = mutableStateOf(true)
        mount(track, env, toast, visible)
        settle()

        compose.onNodeWithTag("track-menu-title").performClick()
        settle()
        assertTrue(visible.value)

        compose.onNodeWithTag("track-menu-backdrop").performClick()
        settle()
        assertFalse(visible.value)
        compose.onNodeWithTag("track-menu").assertDoesNotExist()
    }

    @Test
    fun F24_trackMenuLoadFailuresAreHonestAndMenuStillUsable() {
        val track = fixtureTrack("t1", title = "Song One", artist = "Artist One")
        val env = FakePlaybackEnv()
        env.trackMenuPlaylistsError = IllegalStateException("db down")
        env.isDownloadedError = IllegalStateException("fs down")
        env.metaOverrideError = IllegalStateException("cache down")
        env.trackStoryError = IllegalStateException("stories down")
        val toast = ToastController()
        val visible = mutableStateOf(true)
        mount(track, env, toast, visible)
        settle()

        // Falls back to provider truth + not-downloaded + no playlists, still usable.
        compose.onNodeWithTag("track-menu-title").assertTextEquals("SONG ONE")
        compose.onNodeWithTag("track-menu-add-playlist").performClick()
        settle()
        compose.onNodeWithTag("track-menu-new-playlist").performClick()
        settle()
        env.createPlaylistWithTrackResult = { fixturePlaylist("p", it) }
        compose.onNodeWithTag("track-menu-create-submit").performClick()
        settle()
        assertEquals("Created \u201CNew Playlist\u201D with Song One", toast.current?.message)
    }
}
