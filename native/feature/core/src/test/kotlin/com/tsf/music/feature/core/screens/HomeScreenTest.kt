package com.tsf.music.feature.core.screens

import androidx.compose.ui.semantics.SemanticsActions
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
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextLayoutResult
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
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
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
                onGoAI = {},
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
                onGoAI = {},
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
    fun F17_home_rendersRealNowSoundTracksAndOnTheRiseShelf() {
        val ns1 = fixtureTrack("ns1", title = "Now One")
        val ns2 = fixtureTrack("ns2", title = "Now Two")
        val tr1 = fixtureTrack("tr1", title = "Trend One")
        val rise1 = fixtureTrack("rise1", title = "Rise One").copy(
            reason = "Because you play Arijit Singh",
            reasonCode = "neighbor",
        )
        val rise2 = fixtureTrack("rise2", title = "Rise Two").copy(
            reason = "Because you play Arijit Singh",
            reasonCode = "neighbor",
        )
        val source = FakeHomeSource(
            data = PulseHomeData(
                userName = "Ravi",
                nowSoundTitle = "Fresh Chai Warm",
                nowSoundSubtitle = "Afternoon · updates with your day",
                nowSoundTracks = listOf(ns1, ns2),
                trending = listOf(tr1),
                onTheRise = listOf(rise1, rise2),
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
                onGoAI = {},
            )
        }
        settle()
        settle()

        compose.onNodeWithText("Fresh Chai Warm").assertExists()
        compose.onNodeWithTag("now-sound-play").performClick()
        scrollHomeTo("home-on-the-rise")
        compose.onNodeWithTag("home-on-the-rise").assertExists()
        compose.onNodeWithText("ON THE RISE").assertExists()
        compose.onNodeWithText("ARTIST RISE1").assertExists()
        compose.onAllNodesWithTag("shelf-card")[1].performClick()
        settle()
        assertEquals(
            listOf(
                listOf(ns1, ns2) to 0,
                listOf(rise1, rise2) to 1,
            ),
            plays,
        )

        // The AI shelf hides under the music chip like the mixes shelf.
        scrollHomeTo("home-chip-music")
        compose.onNodeWithTag("home-chip-music").performClick()
        settle()
        compose.onNodeWithTag("home-on-the-rise").assertDoesNotExist()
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
                onGoAI = {},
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
                onGoAI = {},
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
                onGoAI = {},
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
                onGoAI = {},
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
                onGoAI = {},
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
                onGoAI = {},
                env = env,
            )
        }
        settle()
        settle()
        scrollHomeTo("track-row")
        compose.onNodeWithTag("track-eq-block", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithTag("track-eq-block", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun F17_home_emptyStateShowsEmptyHomeAndCtaNavigatesToAI() {
        val source = FakeHomeSource(
            data = PulseHomeData(),
            feedHook = { FeedPage(emptyList(), hasMore = false) },
        )
        var goAICalls = 0
        setPulseContent {
            HomeScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                onOpenArtist = {},
                onGoAI = { goAICalls += 1 },
            )
        }
        settle()
        settle()

        compose.onNodeWithTag("home-empty").assertExists()
        compose.onNodeWithText("YOUR FRONT PAGE, YOUR MUSIC").assertExists()
        compose.onNodeWithText(
            "SEARCH FOR SOMETHING YOU LOVE — TSF LEARNS YOUR TASTE AND BUILDS MIXES, RADIOS AND RECOMMENDATIONS JUST FOR YOU.",
        ).assertExists()
        compose.onNodeWithTag("home-empty-cta").assertExists()
        compose.onNodeWithText("FILE A VIBE WITH THE WIRE ▸").assertExists()

        val emptyBounds = compose.onNodeWithTag("home-empty").getUnclippedBoundsInRoot()
        assertEquals(18f, emptyBounds.left.value, 0.5f)
        assertEquals(393f, emptyBounds.right.value, 0.5f)

        // TS order: EmptyHome sits above the always-rendered colophon divider.
        compose.onNodeWithText("TSF MUSIC · PULSE EDITION · 320 KBPS ALWAYS").assertExists()
        val colophonBounds = compose.onNodeWithText("TSF MUSIC · PULSE EDITION · 320 KBPS ALWAYS").getUnclippedBoundsInRoot()
        assertTrue(colophonBounds.top.value >= emptyBounds.bottom.value)

        val iconLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("▤").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(iconLayouts)
        }
        val iconStyle = iconLayouts.single().layoutInput.style
        assertEquals(44f, iconStyle.fontSize.value, 0.01f)
        assertEquals(PulseColors.ink40, iconStyle.color)

        val titleLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("YOUR FRONT PAGE, YOUR MUSIC").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(titleLayouts)
        }
        val titleStyle = titleLayouts.single().layoutInput.style
        assertEquals(17f, titleStyle.fontSize.value, 0.01f)
        assertEquals(PulseFonts.display, titleStyle.fontFamily)
        assertEquals(PulseColors.ink, titleStyle.color)

        val bodyLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(
            "SEARCH FOR SOMETHING YOU LOVE — TSF LEARNS YOUR TASTE AND BUILDS MIXES, RADIOS AND RECOMMENDATIONS JUST FOR YOU.",
        ).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(bodyLayouts) }
        val bodyStyle = bodyLayouts.single().layoutInput.style
        assertEquals(10.5f, bodyStyle.fontSize.value, 0.01f)
        assertEquals(16f, bodyStyle.lineHeight.value, 0.01f)
        assertEquals(0.6f, bodyStyle.letterSpacing.value, 0.01f)
        assertEquals(PulseFonts.spaceMono, bodyStyle.fontFamily)
        assertEquals(PulseColors.ink60, bodyStyle.color)

        val ctaLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("FILE A VIBE WITH THE WIRE ▸").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(ctaLayouts)
        }
        val ctaStyle = ctaLayouts.single().layoutInput.style
        assertEquals(10.5f, ctaStyle.fontSize.value, 0.01f)
        assertEquals(androidx.compose.ui.text.font.FontWeight.Bold, ctaStyle.fontWeight)
        assertEquals(PulseColors.ink, ctaStyle.color)

        compose.onNodeWithTag("home-empty-cta").performClick()
        settle()
        assertEquals(1, goAICalls)
    }

    @Test
    fun F17_home_emptyStateLawAndHiddenWhenShelvesExist() {
        assertTrue(homeShowEmpty(PulseHomeData()))
        assertFalse(homeShowEmpty(PulseHomeData(mixes = listOf(DailyMix("m", "M", "", "", emptyList())))))
        assertFalse(homeShowEmpty(PulseHomeData(recents = listOf(fixtureTrack("r1")))))
        assertFalse(homeShowEmpty(PulseHomeData(trending = listOf(fixtureTrack("t1")))))

        val source = FakeHomeSource(
            data = PulseHomeData(trending = listOf(fixtureTrack("t1", title = "Trend One"))),
            feedHook = { FeedPage(emptyList(), hasMore = false) },
        )
        setPulseContent {
            HomeScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                onOpenArtist = {},
                onGoAI = {},
            )
        }
        settle()
        settle()
        compose.onNodeWithTag("home-empty").assertDoesNotExist()
        compose.onNodeWithText("FILE A VIBE WITH THE WIRE ▸").assertDoesNotExist()
    }

    @Test
    fun F17_home_pullToRefreshResetsFeedForcesLoadAndKeepsStaleUntilResolved() {
        val oldTrack = fixtureTrack("tr-old", title = "Old Shelf")
        val newTrack = fixtureTrack("tr-new", title = "New Shelf")
        val feedTrack = fixtureTrack("f1", title = "Feed One")
        val gate = CompletableDeferred<Unit>()
        val source = FakeHomeSource(
            data = PulseHomeData(trending = listOf(oldTrack)),
            refreshData = PulseHomeData(trending = listOf(newTrack)),
            refreshHomeGate = gate,
            feedHook = { FeedPage(listOf(feedTrack), hasMore = false) },
        )
        setPulseContent {
            HomeScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                onOpenArtist = {},
                onGoAI = {},
            )
        }
        settle()
        settle()
        assertEquals(1, source.loadHomeCalls)
        assertEquals(0, source.refreshHomeCalls)
        assertEquals(listOf(0), source.feedPages)
        compose.onNodeWithText("OLD SHELF").assertExists()
        compose.onAllNodesWithTag("endless-feed-song").assertCountEquals(1)

        compose.onNodeWithTag("home-screen").performTouchInput { swipeDown() }
        advance(600)
        settle()
        assertEquals(1, source.refreshHomeCalls)
        assertEquals(1, source.loadHomeCalls)
        // Stale edition stays on screen while the forced load is in flight;
        // resetFeed() already dropped the old feed rows.
        compose.onNodeWithText("OLD SHELF").assertExists()
        compose.onNodeWithText("NEW SHELF").assertDoesNotExist()
        compose.onAllNodesWithTag("endless-feed-song").assertCountEquals(0)

        // A second pull while refreshing must not stack a second forced load.
        compose.onNodeWithTag("home-screen").performTouchInput { swipeDown() }
        advance(600)
        settle()
        assertEquals(1, source.refreshHomeCalls)

        gate.complete(Unit)
        settle()
        settle()
        compose.onNodeWithText("NEW SHELF").assertExists()
        compose.onNodeWithText("OLD SHELF").assertDoesNotExist()
        assertEquals(listOf(0, 0), source.feedPages)
        compose.onAllNodesWithTag("endless-feed-song").assertCountEquals(1)
    }

    @Test
    fun F17_home_pullToRefreshFailureKeepsStaleEditionAndShowsHonestError() {
        val oldTrack = fixtureTrack("tr-old", title = "Old Shelf")
        val source = FakeHomeSource(
            data = PulseHomeData(trending = listOf(oldTrack)),
            feedHook = { FeedPage(emptyList(), hasMore = false) },
        )
        source.refreshHomeError = IllegalStateException("offline")
        setPulseContent {
            HomeScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                onOpenArtist = {},
                onGoAI = {},
            )
        }
        settle()
        settle()
        compose.onNodeWithTag("home-error").assertDoesNotExist()

        compose.onNodeWithTag("home-screen").performTouchInput { swipeDown() }
        advance(600)
        settle()
        settle()
        assertEquals(1, source.refreshHomeCalls)
        assertEquals(1, source.loadHomeCalls)
        compose.onNodeWithText("OLD SHELF").assertExists()
        compose.onNodeWithTag("home-error").assertExists()
        compose.onNodeWithTag("home-retry").assertExists()
    }

    @Test
    fun F17_home_pullToRefreshEpochGuardDropsStaleFeedBatch() {
        val staleFeed = fixtureTrack("stale", title = "Stale Feed")
        val freshFeed = fixtureTrack("fresh", title = "Fresh Feed")
        val firstGate = CompletableDeferred<Unit>()
        var feedCalls = 0
        val source = FakeHomeSource(
            data = PulseHomeData(trending = listOf(fixtureTrack("tr", title = "Trend One"))),
            feedHook = {
                val call = feedCalls
                feedCalls += 1
                if (call == 0) {
                    firstGate.await()
                    FeedPage(listOf(staleFeed), hasMore = false)
                } else {
                    FeedPage(listOf(freshFeed), hasMore = false)
                }
            },
        )
        setPulseContent {
            HomeScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                onOpenArtist = {},
                onGoAI = {},
            )
        }
        settle()
        settle()
        // Initial feed page is still in flight (gated).
        compose.onAllNodesWithTag("endless-feed-song").assertCountEquals(0)

        compose.onNodeWithTag("home-screen").performTouchInput { swipeDown() }
        advance(600)
        settle()
        settle()
        assertEquals(1, source.refreshHomeCalls)

        firstGate.complete(Unit)
        settle()
        settle()
        assertEquals(listOf(0, 0), source.feedPages)
        compose.onNodeWithText("FRESH FEED").assertExists()
        compose.onNodeWithText("STALE FEED").assertDoesNotExist()
        compose.onAllNodesWithTag("endless-feed-song").assertCountEquals(1)
    }

    @Test
    fun F17_home_mastheadAvatarDispatchesStatsShortcut() {
        val source = FakeHomeSource(
            data = PulseHomeData(userName = "Ravi", quickTracks = listOf(fixtureTrack("q1", title = "Quick One"))),
            feedHook = { FeedPage(emptyList(), hasMore = false) },
        )
        var statsOpened = 0
        setPulseContent {
            HomeScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                onOpenArtist = {},
                onGoAI = {},
                onOpenStats = { statsOpened += 1 },
            )
        }
        settle()
        settle()
        val avatar = compose.onNodeWithTag("home-avatar").getUnclippedBoundsInRoot()
        assertEquals("TS avatar width", 40f, (avatar.right - avatar.left).value, 0.01f)
        assertEquals("TS avatar height", 40f, (avatar.bottom - avatar.top).value, 0.01f)
        val letterLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("R").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(letterLayouts)
        }
        val letterStyle = letterLayouts.single().layoutInput.style
        assertEquals(15f, letterStyle.fontSize.value, 0.01f)
        assertEquals(PulseColors.acid, letterStyle.color)
        assertEquals(PulseFonts.display, letterStyle.fontFamily)
        compose.onNodeWithTag("home-avatar").performClick()
        settle()
        assertEquals(1, statsOpened)
    }
}
