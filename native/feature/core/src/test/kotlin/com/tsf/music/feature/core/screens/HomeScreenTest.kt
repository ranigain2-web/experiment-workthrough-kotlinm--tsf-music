package com.tsf.music.feature.core.screens

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.tsf.music.core.model.Collection
import com.tsf.music.core.model.DailyMix
import com.tsf.music.core.model.TopArtist
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.FakeHomeSource
import com.tsf.music.feature.core.FakePlaybackEnv
import com.tsf.music.feature.core.PulseComposeBase
import com.tsf.music.feature.core.RecordingController
import com.tsf.music.feature.core.fixtureCollection
import com.tsf.music.feature.core.fixtureTrack
import com.tsf.music.feature.core.contracts.FeedPage
import com.tsf.music.feature.core.contracts.PulseHomeData
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33], qualifiers = "w411dp-h1200dp")
class HomeScreenTest : PulseComposeBase() {

    private fun scrollHomeTo(tag: String) {
        compose.onNodeWithTag("home-screen").performScrollToNode(hasTestTag(tag))
    }

    @Test
    fun F17_home_loadsEditorialMastheadHeroTickerAndCallbacks() {
        val q1 = fixtureTrack("q1", title = "Quick One")
        val q2 = fixtureTrack("q2", title = "Quick Two")
        val q3 = fixtureTrack("q3", title = "Quick Three")
        val tr1 = fixtureTrack("tr1", title = "Trend One")
        val tr2 = fixtureTrack("tr2", title = "Trend Two")
        val fav = fixtureTrack("fav", title = "Fav One")
        val rec = fixtureTrack("rec", title = "Recent One")
        val mixTrack = fixtureTrack("mix1", title = "Mix Song")
        val mix = DailyMix("m1", "Mix One", "Made for you", "", listOf(mixTrack))
        val source = FakeHomeSource(
            data = PulseHomeData(
                userName = "Ravi",
                nowSoundTitle = "Morning Tape",
                nowSoundSubtitle = "Fresh mix",
                ticker = listOf("Ticker one"),
                quickTracks = listOf(q1, q2, q3),
                mixes = listOf(mix),
                popularArtists = listOf(TopArtist("Asha", 12, "")),
                trending = listOf(tr1, tr2),
                favorites = listOf(fav),
                recents = listOf(rec),
            ),
            feedHook = { FeedPage(emptyList(), hasMore = false) },
        )
        val plays = mutableListOf<Pair<List<Track>, Int>>()
        val openedArtists = mutableListOf<String>()
        setPulseContent {
            HomeScreen(
                source = source,
                onPlay = { list, i -> plays += list to i },
                onOpenCollection = {},
                onOpenArtist = { openedArtists += it },
            )
        }
        settle()
        settle()

        assertEquals(1, source.loadHomeCalls)
        compose.onNodeWithTag("home-screen").assertExists()
        compose.onNodeWithTag("home-avatar").assertExists()
        compose.onNodeWithText("GOOD DAY, RAVI").assertExists()
        compose.onNodeWithText("VOL. 34").assertExists()
        compose.onNodeWithText("Morning Tape").assertExists()
        compose.onNodeWithText("FRESH MIX").assertExists()
        compose.onNodeWithTag("now-sound-hero").assertExists()
        compose.onNodeWithTag("now-sound-play").assertExists()
        listOf("home-chip-all", "home-chip-music", "home-chip-ai").forEach { tag ->
            compose.onNodeWithTag(tag).assertExists()
        }

        compose.onNodeWithTag("now-sound-play").performClick()
        compose.onNodeWithTag("now-sound-hero").performClick()
        settle()
        assertEquals(
            listOf(listOf(tr1, tr2) to 0, listOf(tr1, tr2) to 0),
            plays,
        )

        scrollHomeTo("home-ticker")
        compose.onNodeWithTag("home-ticker").assertExists()
        scrollHomeTo("quick-tile")
        compose.onAllNodesWithTag("quick-tile").assertCountEquals(3)
        val tileBounds = compose.onAllNodesWithTag("quick-tile")[0].getUnclippedBoundsInRoot()
        val tileWidth = (tileBounds.right - tileBounds.left).value
        assertEquals(183f, tileWidth, 0.01f) // floor((411 - 36 - 9) / 2)
        // fixture has exactly one mix and zero collections
        compose.onAllNodesWithTag("shelf-card").assertCountEquals(1)
        scrollHomeTo("home-artist")
        compose.onNodeWithTag("home-artist").performClick()
        settle()
        assertEquals(listOf("Asha"), openedArtists)
    }

    @Test
    fun F17_home_heroFallsBackToQuickTracks_chipsToggleMixShelf() {
        val q1 = fixtureTrack("q1", title = "Quick One")
        val q2 = fixtureTrack("q2", title = "Quick Two")
        val mixTrack = fixtureTrack("mix-track", title = "Mix Song")
        val mix = DailyMix("m1", "Mix Shelf", "For you", "", listOf(mixTrack))
        val source = FakeHomeSource(
            data = PulseHomeData(
                quickTracks = listOf(q1, q2),
                mixes = listOf(mix),
            ),
            feedHook = { FeedPage(emptyList(), hasMore = false) },
        )
        val plays = mutableListOf<Pair<List<Track>, Int>>()
        setPulseContent {
            HomeScreen(
                source = source,
                onPlay = { list, i -> plays += list to i },
                onOpenCollection = {},
                onOpenArtist = {},
            )
        }
        settle()
        settle()
        compose.onNodeWithTag("home-avatar").assertExists()
        compose.onNodeWithText("GOOD DAY, LISTENER").assertExists()
        compose.onAllNodesWithTag("shelf-card").assertCountEquals(1)
        compose.onAllNodesWithTag("quick-tile").assertCountEquals(2)

        compose.onNodeWithTag("home-chip-music").performClick()
        settle()
        compose.onAllNodesWithTag("shelf-card").assertCountEquals(0)
        compose.onAllNodesWithTag("quick-tile").assertCountEquals(2)

        compose.onNodeWithTag("home-chip-ai").performClick()
        settle()
        compose.onAllNodesWithTag("shelf-card").assertCountEquals(1)
        compose.onNodeWithTag("home-chip-all").performClick()
        settle()
        compose.onAllNodesWithTag("shelf-card").assertCountEquals(1)

        compose.onNodeWithTag("now-sound-play").performClick()
        compose.onNodeWithTag("shelf-card").performClick()
        compose.onAllNodesWithTag("quick-tile")[1].performClick()
        settle()
        assertEquals(
            listOf(
                listOf(q1, q2) to 0,
                listOf(mixTrack) to 0,
                listOf(q1, q2) to 1,
            ),
            plays,
        )
    }

    @Test
    fun F17_home_collectionShelfOpensCollection() {
        val c1 = fixtureCollection("c1", title = "New One")
        val c2 = fixtureCollection("c2", title = "Chart One")
        val opened = mutableListOf<Collection>()
        val source = FakeHomeSource(
            data = PulseHomeData(newReleases = listOf(c1), charts = listOf(c2)),
            feedHook = { FeedPage(emptyList(), hasMore = false) },
        )
        setPulseContent {
            HomeScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = { opened += it },
                onOpenArtist = {},
            )
        }
        settle()
        settle()
        scrollHomeTo("shelf-card")
        compose.onNodeWithText("NEW ONE").performClick()
        settle()
        scrollHomeTo("shelf-card")
        compose.onNodeWithText("CHART ONE").performClick()
        settle()
        assertEquals(listOf(c1, c2), opened)
    }

    @Test
    fun F17_home_endlessFeedLoadsNextPageThenExhausts() {
        val f1 = fixtureTrack("f1", title = "Feed One")
        val f2 = fixtureTrack("f2", title = "Feed Two")
        val source = FakeHomeSource(
            data = PulseHomeData(),
            feedHook = { page ->
                if (page == 0) FeedPage(listOf(f1), hasMore = true)
                else FeedPage(listOf(f2), hasMore = false)
            },
        )
        val plays = mutableListOf<Pair<List<Track>, Int>>()
        setPulseContent {
            HomeScreen(
                source = source,
                onPlay = { list, i -> plays += list to i },
                onOpenCollection = {},
                onOpenArtist = {},
            )
        }
        settle()
        settle()
        assertEquals(listOf(0), source.feedPages)
        compose.onAllNodesWithTag("endless-feed-song").assertCountEquals(1)
        compose.onNodeWithTag("endless-feed-more").assertExists()
        compose.onNodeWithText("FEED ONE").assertExists()

        compose.onNodeWithTag("endless-feed-more").performClick()
        settle()
        assertEquals(listOf(0, 1), source.feedPages)
        compose.onAllNodesWithTag("endless-feed-song").assertCountEquals(2)
        compose.onNodeWithText("FEED TWO").performClick()
        settle()
        assertEquals(listOf(listOf(f1, f2) to 1), plays)
        compose.onAllNodesWithTag("endless-feed-more").assertCountEquals(0)
        compose.onNodeWithText("— END OF THE EDITION —").assertExists()
        compose.onNodeWithText("TSF MUSIC · PULSE EDITION · 320 KBPS ALWAYS").assertExists()
    }

    @Test
    fun F17_home_endlessFeedFailureShowsHonestRetry() {
        val recovered = fixtureTrack("fr", title = "Recovered Song")
        var calls = 0
        val source = FakeHomeSource(
            data = PulseHomeData(),
            feedHook = {
                calls += 1
                if (calls == 1) throw IllegalStateException("feed offline")
                FeedPage(listOf(recovered), hasMore = false)
            },
        )
        setPulseContent {
            HomeScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                onOpenArtist = {},
            )
        }
        settle()
        settle()
        compose.onNodeWithText("THE FEED STALLED").assertExists()
        compose.onNodeWithTag("endless-feed-retry").assertExists()
        compose.onNodeWithTag("endless-feed-retry").performClick()
        settle()
        assertEquals(listOf(0, 0), source.feedPages)
        compose.onNodeWithText("RECOVERED SONG").assertExists()
        compose.onAllNodesWithTag("endless-feed-retry").assertCountEquals(0)
        compose.onNodeWithText("— END OF THE EDITION —").assertExists()
    }

    @Test
    fun F17_home_loadFailureRetriesAndRecovers() {
        val source = FakeHomeSource(
            data = PulseHomeData(nowSoundTitle = "Recovered Edition"),
            feedHook = { FeedPage(emptyList(), hasMore = false) },
        )
        source.loadHomeError = IllegalStateException("offline")
        setPulseContent {
            HomeScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                onOpenArtist = {},
            )
        }
        settle()
        compose.onNodeWithText("COULD NOT LOAD THE EDITION").assertExists()
        compose.onNodeWithTag("home-retry").assertExists()
        assertEquals(1, source.loadHomeCalls)

        compose.runOnIdle { source.loadHomeError = null }
        compose.onNodeWithTag("home-retry").performClick()
        settle()
        settle()
        assertEquals(2, source.loadHomeCalls)
        compose.onAllNodesWithTag("home-retry").assertCountEquals(0)
        compose.onNodeWithText("Recovered Edition").assertExists()
    }

    @Test
    fun F29_home_showsShelfSkeletonWhileLoadingThenRealShelves() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val track = fixtureTrack("tr1", title = "Trend One")
        val source = FakeHomeSource(
            data = PulseHomeData(trending = listOf(track)),
            feedHook = { FeedPage(emptyList(), hasMore = false) },
        )
        source.loadHomeGate = gate
        setPulseContent {
            HomeScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                onOpenArtist = {},
            )
        }
        // Pending edition load: TS renders <ShelfSkeleton /> (2×3 blocks), never
        // invented loading copy and never the endless-feed chrome.
        compose.onNodeWithTag("shelf-skeleton").assertExists()
        compose.onAllNodesWithTag("shelf-skeleton-block-0-0").assertCountEquals(1)
        compose.onAllNodesWithTag("shelf-skeleton-block-0-1").assertCountEquals(1)
        compose.onAllNodesWithTag("shelf-skeleton-block-0-2").assertCountEquals(1)
        compose.onAllNodesWithTag("shelf-skeleton-block-1-0").assertCountEquals(1)
        compose.onAllNodesWithTag("shelf-skeleton-block-1-1").assertCountEquals(1)
        compose.onAllNodesWithTag("shelf-skeleton-block-1-2").assertCountEquals(1)
        compose.onNodeWithText("LOADING THE EDITION…").assertDoesNotExist()
        compose.onNodeWithTag("endless-feed-songs").assertDoesNotExist()

        gate.complete(Unit)
        settle()
        settle()
        compose.onNodeWithTag("shelf-skeleton").assertDoesNotExist()
        compose.onNodeWithText("TREND ONE").assertExists()
        compose.onNodeWithTag("endless-feed-songs").assertExists()
    }

    @Test
    fun F24_home_trendingRowShowsActiveEqBlockFromPlaybackEnv() {
        val track = fixtureTrack("tr1", title = "Trend One")
        val source = FakeHomeSource(
            data = PulseHomeData(trending = listOf(track)),
            feedHook = { FeedPage(emptyList(), hasMore = false) },
        )
        val env = FakePlaybackEnv(
            controller = RecordingController(
                com.tsf.music.core.model.PlaybackSnapshot(currentTrack = track, isPlaying = true),
            ),
        )
        setPulseContent {
            HomeScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                onOpenArtist = {},
                env = env,
            )
        }
        settle()
        settle()
        scrollHomeTo("track-row")
        compose.onNodeWithTag("track-eq-block", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithTag("track-eq-block", useUnmergedTree = true).assertCountEquals(1)
    }
}
