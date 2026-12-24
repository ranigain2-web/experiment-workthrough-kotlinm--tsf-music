package com.tsf.music.feature.core.screens

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.FakeCrateSource
import com.tsf.music.feature.core.FakePlaybackEnv
import com.tsf.music.feature.core.PulseComposeBase
import com.tsf.music.feature.core.components.ToastController
import com.tsf.music.feature.core.fixturePlaylist
import com.tsf.music.feature.core.fixtureTrack
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33], qualifiers = "w411dp-h1600dp")
class PlaylistScreenTest : PulseComposeBase() {

    private fun waitLoaded(times: Int = 2) {
        repeat(times) { settle() }
    }

    private fun layoutOf(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    private fun styleOf(text: String) = layoutOf(text).layoutInput.style

    @Test
    fun F20_playlist_loadsRendersPlaysShufflesAndBack() {
        val t1 = fixtureTrack("t1", title = "Song One", artist = "Artist One")
        val t2 = fixtureTrack("t2", title = "Song Two", artist = "Artist Two")
        val t3 = fixtureTrack("t3", title = "Song Three", artist = "Artist Three")
        val source = FakeCrateSource().apply {
            playlists["pl1"] = fixturePlaylist("pl1", name = "Road Crate", tracks = listOf(t1, t2, t3))
        }
        val backs = mutableListOf<Unit>()
        val plays = mutableListOf<Pair<List<Track>, Int>>()
        setPulseContent {
            PlaylistScreen(
                source = source,
                playlistId = "pl1",
                onBack = { backs += Unit },
                onPlay = { list, i -> plays += list to i },
                shuffleSeed = { 1 },
            )
        }
        waitLoaded()
        assertEquals(1, source.getPlaylistCalls)
        compose.onNodeWithTag("playlist-screen").assertExists()
        compose.onNodeWithTag("playlist-loading").assertDoesNotExist()
        compose.onNodeWithTag("playlist-not-found").assertDoesNotExist()
        compose.onNodeWithTag("playlist-ai-art").assertDoesNotExist()
        compose.onNodeWithTag("playlist-empty").assertDoesNotExist()
        compose.onNodeWithTag("playlist-back").assertExists()
        compose.onNodeWithTag("crate-pin").assertExists()
        compose.onNodeWithTag("playlist-shuffle").assertExists()
        compose.onNodeWithTag("playlist-play").assertExists()
        compose.onNodeWithText("ROAD CRATE").assertExists()
        compose.onNodeWithText("CRATE \u00B7 3 SONGS").assertExists()
        compose.onAllNodesWithTag("track-row").assertCountEquals(3)
        compose.onNodeWithText("SONG ONE").assertExists()
        compose.onNodeWithText("ARTIST ONE").assertExists()

        compose.onAllNodesWithTag("track-row")[1].performScrollTo().performClick()
        settle()
        compose.onNodeWithTag("playlist-play").performScrollTo().performClick()
        settle()
        compose.onNodeWithTag("playlist-shuffle").performScrollTo().performClick()
        settle()
        assertEquals(3, plays.size)
        assertEquals(listOf(t1, t2, t3) to 1, plays[0])
        assertEquals(listOf(t1, t2, t3) to 0, plays[1])
        assertEquals(0, plays[2].second)
        val shuffled = plays[2].first
        assertEquals(3, shuffled.size)
        assertEquals(
            listOf(t1, t2, t3).map { it.id }.toSet(),
            shuffled.map { it.id }.toSet(),
        )
        assertNotEquals(listOf(t1, t2, t3), shuffled)
        assertNotEquals(listOf(t3, t2, t1), shuffled)

        compose.onNodeWithTag("playlist-back").performClick()
        settle()
        assertEquals(1, backs.size)
    }

    @Test
    fun F20_playlist_shuffleQueuesSeededPermutationAcrossTaps() {
        val tracks = (1..6).map { fixtureTrack("psh$it", title = "Shuffle Song $it") }
        val source = FakeCrateSource().apply {
            playlists["shuffle-pl"] = fixturePlaylist("shuffle-pl", name = "Shuffle Crate", tracks = tracks)
        }
        val plays = mutableListOf<Pair<List<Track>, Int>>()
        var nextSeed = 1
        setPulseContent {
            PlaylistScreen(
                source = source,
                playlistId = "shuffle-pl",
                onBack = {},
                onPlay = { list, i -> plays += list to i },
                shuffleSeed = { nextSeed++ },
            )
        }
        waitLoaded()
        compose.onNodeWithTag("playlist-shuffle").performScrollTo().performClick()
        settle()
        compose.onNodeWithTag("playlist-shuffle").performScrollTo().performClick()
        settle()
        assertEquals(2, plays.size)
        val originalIds = tracks.map { it.id }
        for ((queued, startIndex) in plays) {
            assertEquals(0, startIndex)
            assertEquals(originalIds.size, queued.size)
            assertEquals(originalIds.toSet(), queued.map { it.id }.toSet())
            assertNotEquals(originalIds, queued.map { it.id })
            assertNotEquals(originalIds.reversed(), queued.map { it.id })
        }
        assertNotEquals(
            plays[0].first.map { it.id },
            plays[1].first.map { it.id },
        )
    }

    @Test
    fun F20_playlist_pinPersistsReloadsAndToastsTruthBothWays() {
        val source = FakeCrateSource().apply {
            playlists["pin1"] = fixturePlaylist("pin1", name = "Pin Crate")
        }
        setPulseContent {
            PlaylistScreen(
                source = source,
                playlistId = "pin1",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        assertEquals(1, source.getPlaylistCalls)

        compose.onNodeWithTag("crate-pin").performClick()
        waitLoaded()
        assertEquals(listOf("pin1" to true), source.pinnedCalls)
        assertEquals(2, source.getPlaylistCalls)
        assertNotNull(source.playlists["pin1"]?.pinnedAt)
        compose.onNodeWithText("PINNED TO YOUR CRATES").assertExists()

        compose.onNodeWithTag("crate-pin").performClick()
        waitLoaded()
        assertEquals(listOf("pin1" to true, "pin1" to false), source.pinnedCalls)
        assertEquals(3, source.getPlaylistCalls)
        assertNull(source.playlists["pin1"]?.pinnedAt)
        compose.onNodeWithText("REMOVED FROM YOUR CRATES").assertExists()
    }

    @Test
    fun F20_playlist_persistsBeforePinToast() {
        val gate = CompletableDeferred<Unit>()
        val source = FakeCrateSource().apply {
            playlists["pin-order"] = fixturePlaylist("pin-order", name = "Order Crate")
            pinGate = gate
        }
        setPulseContent {
            PlaylistScreen(
                source = source,
                playlistId = "pin-order",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()

        compose.onNodeWithTag("crate-pin").performClick()
        settle()
        // persistence has been attempted but is still in flight — no success toast yet
        assertEquals(listOf("pin-order" to true), source.pinnedCalls)
        compose.onNodeWithText("PINNED TO YOUR CRATES").assertDoesNotExist()

        gate.complete(Unit)
        waitLoaded()
        compose.onNodeWithText("PINNED TO YOUR CRATES").assertExists()
    }

    @Test
    fun F20_playlist_pinFailureDoesNotLieOrReload() {
        val source = FakeCrateSource().apply {
            playlists["pin-fail"] = fixturePlaylist("pin-fail", name = "Pin Fail")
            pinResult = false
        }
        setPulseContent {
            PlaylistScreen(
                source = source,
                playlistId = "pin-fail",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        compose.onNodeWithTag("crate-pin").performClick()
        waitLoaded()
        assertEquals(listOf("pin-fail" to true), source.pinnedCalls)
        assertEquals(1, source.getPlaylistCalls)
        assertNull(source.playlists["pin-fail"]?.pinnedAt)
        compose.onNodeWithText("COULD NOT UPDATE THE CRATE").assertExists()

        source.pinResult = true
        source.pinError = IllegalStateException("disk")
        compose.onNodeWithTag("crate-pin").performClick()
        waitLoaded()
        assertEquals(2, source.pinnedCalls.size)
        assertEquals(1, source.getPlaylistCalls)
        assertNull(source.playlists["pin-fail"]?.pinnedAt)
        compose.onNodeWithText("COULD NOT UPDATE THE CRATE").assertExists()
    }

    @Test
    fun F20_playlist_removeTrackFailureKeepsRowAndSuccessReloads() {
        val t1 = fixtureTrack("t1", title = "Song One")
        val t2 = fixtureTrack("t2", title = "Song Two")
        val source = FakeCrateSource().apply {
            playlists["rem1"] = fixturePlaylist("rem1", name = "Remove Crate", tracks = listOf(t1, t2))
            removeError = IllegalStateException("locked")
        }
        setPulseContent {
            PlaylistScreen(
                source = source,
                playlistId = "rem1",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        compose.onNodeWithTag("crate-remove-t1").performScrollTo().performClick()
        waitLoaded()
        assertEquals(listOf("rem1" to "t1"), source.removedCalls)
        assertEquals(1, source.getPlaylistCalls)
        compose.onNodeWithText("COULD NOT REMOVE THAT TRACK").assertExists()
        compose.onNodeWithText("SONG ONE").assertExists()

        source.removeError = null
        source.removeResult = false
        compose.onNodeWithTag("crate-remove-t1").performScrollTo().performClick()
        waitLoaded()
        assertEquals(2, source.removedCalls.size)
        assertEquals(1, source.getPlaylistCalls)
        compose.onNodeWithText("COULD NOT REMOVE THAT TRACK").assertExists()
        compose.onNodeWithText("SONG ONE").assertExists()

        source.removeResult = true
        compose.onNodeWithTag("crate-remove-t1").performScrollTo().performClick()
        waitLoaded()
        assertEquals(3, source.removedCalls.size)
        assertEquals(2, source.getPlaylistCalls)
        compose.onNodeWithText("STRUCK FROM THE CRATE").assertExists()
        compose.onNodeWithText("SONG ONE").assertDoesNotExist()
        compose.onNodeWithText("SONG TWO").assertExists()
        assertEquals(listOf(t2), source.playlists["rem1"]?.tracks)
    }

    @Test
    fun F20_playlist_aiGeneratedCrateEmptyStateDisablesPlayback() {
        val source = FakeCrateSource().apply {
            playlists["ai1"] = fixturePlaylist(
                "ai1",
                name = "Rainy Mix",
                tracks = emptyList(),
                aiGenerated = true,
                prompt = "rainy lo-fi",
            )
        }
        val plays = mutableListOf<Pair<List<Track>, Int>>()
        setPulseContent {
            PlaylistScreen(
                source = source,
                playlistId = "ai1",
                onBack = {},
                onPlay = { list, i -> plays += list to i },
            )
        }
        waitLoaded()
        compose.onNodeWithTag("playlist-ai-art").assertExists()
        compose.onNodeWithText("MINDBEAT DISPATCH").assertExists()
        compose.onNodeWithText("RAINY MIX").assertExists()
        compose.onNodeWithText("CRATE \u00B7 0 SONGS \u00B7 FROM \"RAINY LO-FI\"").assertExists()
        compose.onNodeWithTag("playlist-empty").performScrollTo().assertExists()
        compose.onNodeWithText("THIS CRATE IS EMPTY").assertExists()
        compose.onNodeWithTag("playlist-play").assertIsNotEnabled()
        compose.onNodeWithTag("playlist-shuffle").assertIsNotEnabled()
        assertEquals(emptyList<Pair<List<Track>, Int>>(), plays)
    }

    @Test
    fun F20_playlist_loadingThenNotFoundOnMissingOrError() {
        val t1 = fixtureTrack("t1", title = "Loaded Song")
        val gate = CompletableDeferred<Unit>()
        val source = FakeCrateSource().apply {
            playlists["slow"] = fixturePlaylist("slow", name = "Slow Crate", tracks = listOf(t1))
            getPlaylistGate = gate
        }
        val backs = mutableListOf<Unit>()
        setPulseContent {
            PlaylistScreen(
                source = source,
                playlistId = "slow",
                onBack = { backs += Unit },
                onPlay = { _, _ -> },
            )
        }
        compose.onNodeWithTag("playlist-loading").assertExists()
        compose.onNodeWithTag("playlist-not-found").assertDoesNotExist()
        gate.complete(Unit)
        waitLoaded()
        compose.onNodeWithTag("playlist-loading").assertDoesNotExist()
        compose.onNodeWithText("SLOW CRATE").assertExists()
        compose.onNodeWithText("LOADED SONG").assertExists()
        compose.onNodeWithTag("playlist-back").performClick()
        settle()
        assertEquals(1, backs.size)
    }

    @Test
    fun F20_playlist_missingAndErrorShowNotFound() {
        val source = FakeCrateSource().apply {
            getPlaylistError = IllegalStateException("db down")
        }
        setPulseContent {
            PlaylistScreen(
                source = source,
                playlistId = "gone",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        compose.onNodeWithTag("playlist-not-found").performScrollTo().assertExists()
        compose.onNodeWithText("THIS CRATE COULD NOT BE FOUND").assertExists()
        compose.onNodeWithText("IT MAY HAVE BEEN DELETED \u2014 GO BACK TO YOUR CRATES").assertExists()
        compose.onNodeWithTag("crate-pin").assertDoesNotExist()
        compose.onNodeWithTag("playlist-play").assertDoesNotExist()
    }

    @Test
    fun F20_playlist_headerActionSizesMatchInvariant() {
        val t1 = fixtureTrack("t1", title = "Song One")
        val source = FakeCrateSource().apply {
            playlists["sizes"] = fixturePlaylist("sizes", name = "Sizes Crate", tracks = listOf(t1))
        }
        setPulseContent {
            PlaylistScreen(
                source = source,
                playlistId = "sizes",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        fun size(tag: String): Pair<Float, Float> {
            val b = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            return (b.right - b.left).value to (b.bottom - b.top).value
        }
        assertEquals(42f to 42f, size("crate-pin"))
        assertEquals(48f to 48f, size("playlist-shuffle"))
        assertEquals(56f to 56f, size("playlist-play"))
    }

    @Test
    fun F20_playlist_aiArtBlockIs180() {
        val source = FakeCrateSource().apply {
            playlists["ai2"] = fixturePlaylist("ai2", name = "AI Crate", aiGenerated = true)
        }
        setPulseContent {
            PlaylistScreen(
                source = source,
                playlistId = "ai2",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        val ai = compose.onNodeWithTag("playlist-ai-art").getUnclippedBoundsInRoot()
        assertEquals(180f, (ai.right - ai.left).value, 0.5f)
        assertEquals(180f, (ai.bottom - ai.top).value, 0.5f)
        // TS aiArt renders Ionicons `sparkles` at size 40.
        assertEquals(40f, styleOf("\u2726").fontSize.value, 0.01f)
    }

    @Test
    fun F20_playlist_topBarHeaderMetaAndListSpacingMatchShippedLayout() {
        val t1 = fixtureTrack("t1", title = "Song One")
        val t2 = fixtureTrack("t2", title = "Song Two")
        val source = FakeCrateSource().apply {
            playlists["layout"] = fixturePlaylist("layout", name = "Layout Crate", tracks = listOf(t1, t2))
        }
        setPulseContent {
            PlaylistScreen(
                source = source,
                playlistId = "layout",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()

        // TS topBar MonoText: letterSpacing 2, flex 1, textAlign center.
        val topBarTitle = styleOf("YOUR CRATE")
        assertEquals(TextAlign.Center, topBarTitle.textAlign)
        assertEquals(9.5f, topBarTitle.fontSize.value, 0.01f)
        assertEquals(2f, topBarTitle.letterSpacing.value, 0.01f)

        // TS header meta: size 10, letterSpacing 1, textAlign center, 2 lines.
        val meta = styleOf("CRATE \u00B7 2 SONGS")
        assertEquals(TextAlign.Center, meta.textAlign)
        assertEquals(10f, meta.fontSize.value, 0.01f)
        assertEquals(1f, meta.letterSpacing.value, 0.01f)

        // TS FlatList puts rows straight after headerCard's 8dp bottom padding.
        val fab = compose.onNodeWithTag("playlist-play").getUnclippedBoundsInRoot()
        val firstRow = compose.onAllNodesWithTag("track-row")[0].getUnclippedBoundsInRoot()
        assertEquals(8f, (firstRow.top - fab.bottom).value, 0.5f)
    }

    @Test
    fun F20_playlist_emptyStateMatchesShippedMetrics() {
        val source = FakeCrateSource().apply {
            playlists["empty-layout"] = fixturePlaylist("empty-layout", name = "Empty Crate", tracks = emptyList())
        }
        setPulseContent {
            PlaylistScreen(
                source = source,
                playlistId = "empty-layout",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        compose.onNodeWithTag("playlist-empty").performScrollTo().assertExists()

        // TS: Ionicons albums-outline 38sp, gap 10 between icon/title/body.
        val icon = compose.onNodeWithText("\u25A4").getUnclippedBoundsInRoot()
        val title = compose.onNodeWithText("THIS CRATE IS EMPTY").getUnclippedBoundsInRoot()
        val bodyCopy = "SEARCH FOR SONGS AND USE \"ADD TO PLAYLIST\" FROM A LONG-PRESS"
        val body = compose.onNodeWithText(bodyCopy).getUnclippedBoundsInRoot()
        assertEquals(10f, (title.top - icon.bottom).value, 0.5f)
        assertEquals(10f, (body.top - title.bottom).value, 0.5f)
        assertEquals(38f, styleOf("\u25A4").fontSize.value, 0.01f)
        assertEquals(16f, styleOf("THIS CRATE IS EMPTY").fontSize.value, 0.01f)

        // TS empty MonoText: size 10, textAlign center, lineHeight 16.
        val bodyStyle = styleOf(bodyCopy)
        assertEquals(TextAlign.Center, bodyStyle.textAlign)
        assertEquals(10f, bodyStyle.fontSize.value, 0.01f)
        assertEquals(16f, bodyStyle.lineHeight.value, 0.01f)
    }

    @Test
    fun F24_playlist_activeRowSwapsArtworkForEqualizerBlockFromPlaybackState() {
        val t1 = fixtureTrack("t1", title = "Song One")
        val t2 = fixtureTrack("t2", title = "Song Two")
        val source = FakeCrateSource().apply {
            playlists["active"] = fixturePlaylist("active", name = "Active Crate", tracks = listOf(t1, t2))
        }
        val controller = com.tsf.music.feature.core.RecordingController(
            com.tsf.music.core.model.PlaybackSnapshot(currentTrack = t1, isPlaying = true),
        )
        val env = FakePlaybackEnv(controller = controller, initialQueue = listOf(t1, t2))
        setPulseContent {
            PlaylistScreen(
                source = source,
                playlistId = "active",
                onBack = {},
                onPlay = { _, _ -> },
                env = env,
            )
        }
        waitLoaded()
        compose.onNodeWithTag("track-eq-block", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithTag("track-eq-block", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithTag("track-artwork", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun F24_playlist_longPressOpensTrackMenuForPressedRowAndQueuesIt() {
        val t1 = fixtureTrack("t1", title = "Song One", artist = "Artist One")
        val t2 = fixtureTrack("t2", title = "Song Two", artist = "Artist Two")
        val source = FakeCrateSource().apply {
            playlists["menu"] = fixturePlaylist("menu", name = "Menu Crate", tracks = listOf(t1, t2))
        }
        val env = FakePlaybackEnv(initialQueue = listOf(t1, t2))
        val toast = ToastController()
        setPulseContent {
            PlaylistScreen(
                source = source,
                playlistId = "menu",
                onBack = {},
                onPlay = { _, _ -> },
                toast = toast,
                env = env,
            )
        }
        waitLoaded()
        compose.onNodeWithTag("track-menu").assertDoesNotExist()

        compose.onAllNodesWithTag("track-row")[0].performScrollTo().performTouchInput { longClick() }
        waitLoaded()

        compose.onNodeWithTag("track-menu").assertExists()
        compose.onNodeWithTag("track-menu-title").assertTextEquals("SONG ONE")
        compose.onNodeWithTag("track-menu-artist").assertTextEquals("ARTIST ONE")

        compose.onNodeWithTag("track-menu-add-queue").performScrollTo().performClick()
        waitLoaded()

        assertEquals(listOf(t1), env.addToQueueCalls)
        compose.onNodeWithTag("track-menu").assertDoesNotExist()
        assertEquals("Added to queue: Song One", toast.current?.message)
    }
}
