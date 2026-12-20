package com.tsf.music.feature.core.screens

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.tsf.music.core.model.Collection
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.FakePlaybackEnv
import com.tsf.music.feature.core.FakeSearchSource
import com.tsf.music.feature.core.PulseComposeBase
import com.tsf.music.feature.core.RecordingController
import com.tsf.music.feature.core.SearchCall
import com.tsf.music.feature.core.contracts.SearchMode
import com.tsf.music.feature.core.contracts.SearchOutcome
import com.tsf.music.feature.core.contracts.SearchSourceFilter
import com.tsf.music.feature.core.contracts.SearchSuggestion
import com.tsf.music.feature.core.fixtureCollection
import com.tsf.music.feature.core.fixtureTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33], qualifiers = "w411dp-h2400dp")
class SearchScreenTest : PulseComposeBase() {

    @Test
    fun F18_search_initialsuggestions120_debounce700_rendersHonestOutcomeAndLoadMore() {
        val top = fixtureTrack("t1", title = "Top Song", artist = "Artist One").copy(
            matchedLine = "the line that matched",
            reason = "fresh reason",
        )
        val second = fixtureTrack("t2", title = "Second Song", artist = "Artist Two").copy(
            reason = "second reason",
        )
        val third = fixtureTrack("t3", title = "Third Song", artist = "Artist Three")
        val page0 = SearchOutcome(
            tracks = listOf(top, second),
            verifiedCount = 2,
            partialArtists = listOf("Partial Pal"),
            reason = "top reason text",
            rescued = true,
            degraded = true,
            hasMore = true,
            notes = listOf("note alpha", "note beta"),
        )
        val source = FakeSearchSource(
            suggestionsHook = {
                listOf(
                    SearchSuggestion("ravi sastry", topQuery = true),
                    SearchSuggestion("ravi shankar"),
                )
            },
            searchHook = { call ->
                if (call.page == 0) page0
                else SearchOutcome(tracks = listOf(third), verifiedCount = 1, hasMore = false)
            },
        )
        val recentsChanges = mutableListOf<List<String>>()
        val plays = mutableListOf<Pair<List<Track>, Int>>()
        setPulseContent {
            SearchScreen(
                source = source,
                onPlay = { list, i -> plays += list to i },
                onOpenCollection = {},
                initialQuery = "ravi",
                initialRecents = listOf("old"),
                onRecentsChanged = { recentsChanges += it },
            )
        }
        assertTrue(source.calls.isEmpty())
        assertTrue(source.suggestionQueries.isEmpty())

        advance(50)
        assertTrue(source.suggestionQueries.isEmpty())
        compose.onAllNodesWithTag("search-suggest-rail").assertCountEquals(0)

        advance(80)
        assertEquals(listOf("ravi"), source.suggestionQueries)
        compose.onNodeWithTag("search-suggest-rail").assertExists()
        compose.onNodeWithTag("search-suggest-topquery").assertExists()
        compose.onNodeWithTag("search-suggest-row").assertExists()
        compose.onNodeWithText("BEST GUESS").assertExists()
        compose.onNodeWithText("ravi sastry").assertExists()
        compose.onNodeWithText("ravi shankar").assertExists()
        assertTrue(source.calls.isEmpty())

        advance(450)
        assertTrue(source.calls.isEmpty())

        advance(200)
        settle()
        assertEquals(listOf(SearchCall("ravi", SearchMode.KEYWORD, SearchSourceFilter.ALL, 0)), source.calls)
        compose.onNodeWithTag("search-top-result").assertExists()
        compose.onNodeWithText("2 VERIFIED").assertExists()
        compose.onNodeWithTag("search-degraded").assertExists()
        compose.onNodeWithTag("top-result-reason").assertExists()
        compose.onNodeWithText("TOP REASON TEXT").assertExists()
        compose.onNodeWithTag("top-lyric-chip", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("THE LINE THAT MATCHED").assertExists()
        compose.onNodeWithTag("partial-artist").assertExists()
        compose.onNodeWithText("PARTIAL PAL").assertExists()
        compose.onAllNodesWithTag("reason-chip", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithTag("track-row").assertCountEquals(1)
        compose.onNodeWithTag("your-notes-section").assertExists()
        compose.onAllNodesWithTag("note-hit-row").assertCountEquals(2)
        compose.onNodeWithText("NOTE ALPHA").assertExists()
        compose.onNodeWithTag("rescue-note").assertExists()
        compose.onNodeWithText("RESCUED THROUGH THE FALLBACK RUNGS").assertExists()
        compose.onNodeWithTag("search-top-result").performClick()
        settle()
        assertEquals(listOf(listOf(top, second) to 0), plays)
        assertEquals(listOf(listOf("ravi", "old")), recentsChanges)

        compose.onNodeWithTag("search-load-more").performScrollTo().performClick()
        settle()
        settle()
        assertEquals(2, source.calls.size)
        assertEquals(1, source.calls[1].page)
        assertEquals("ravi", source.calls[1].query)
        compose.onNodeWithTag("search-load-more").assertDoesNotExist()
        compose.onNodeWithTag("search-end-note").assertExists()
        compose.onNodeWithText("THIRD SONG").assertExists()
        assertEquals(listOf(listOf("ravi", "old")), recentsChanges)
    }

    @Test
    fun F18_search_recentsClear_typingSuggestionsClick_recentUpdated() {
        val c1 = fixtureCollection("c1", title = "Chart A")
        val c2 = fixtureCollection("c2", title = "Chart B")
        val track = fixtureTrack("r1", title = "Result Song")
        val source = FakeSearchSource(
            suggestionsHook = {
                listOf(
                    SearchSuggestion("kishore", topQuery = true),
                    SearchSuggestion("kishore kumar"),
                )
            },
            searchHook = { SearchOutcome(tracks = listOf(track), verifiedCount = 1, hasMore = false) },
            chartsHook = { listOf(c1, c2) },
        )
        val opened = mutableListOf<Collection>()
        val recentsChanges = mutableListOf<List<String>>()
        setPulseContent {
            SearchScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = { opened += it },
                initialRecents = listOf("first", "second"),
                onRecentsChanged = { recentsChanges += it },
            )
        }
        settle()
        assertEquals(1, source.chartsCalls)
        compose.onAllNodesWithTag("stack-chip").assertCountEquals(18)
        compose.onAllNodesWithTag("chart-chip").assertCountEquals(2)
        compose.onNodeWithTag("recent-chip-0").assertExists()
        compose.onNodeWithTag("recent-chip-1").assertExists()
        compose.onNodeWithText("FIRST").assertExists()
        compose.onNodeWithTag("search-clear").assertDoesNotExist()
        compose.onNodeWithTag("recent-clear").performScrollTo().performClick()
        settle()
        assertEquals(listOf(emptyList<String>()), recentsChanges)
        compose.onAllNodesWithTag("recent-chip-0").assertCountEquals(0)
        assertEquals(18, compose.onAllNodesWithTag("stack-chip").fetchSemanticsNodes().size)
        compose.onNodeWithTag("search-screen").performScrollToNode(hasTestTag("chart-chip"))
        compose.onAllNodesWithTag("chart-chip")[0].performClick()
        settle()
        assertEquals(listOf(c1), opened)

        compose.onNodeWithTag("search-input").performTextInput("kishore")
        settle()
        compose.onNodeWithTag("search-clear").assertExists()
        compose.onNodeWithTag("search-input").assertTextContains("kishore")
        advance(60)
        compose.onAllNodesWithTag("search-suggest-rail").assertCountEquals(0)
        advance(70)
        compose.onNodeWithTag("search-suggest-rail").assertExists()
        compose.onNodeWithTag("search-suggest-topquery").assertExists()
        compose.onNodeWithTag("search-suggest-row").assertExists()

        compose.onNodeWithTag("search-suggest-row").performScrollTo().performClick()
        settle()
        compose.onNodeWithTag("search-input").assertTextContains("kishore kumar")
        assertTrue(source.calls.isEmpty())
        advance(800)
        settle()
        compose.onNodeWithTag("search-top-result").assertExists()
        assertTrue(compose.onAllNodesWithText("Result Song").fetchSemanticsNodes().isNotEmpty())
        assertEquals(1, source.calls.size)
        assertEquals("kishore kumar", source.calls[0].query)
        assertEquals(SearchMode.KEYWORD, source.calls[0].mode)
        assertEquals(SearchSourceFilter.ALL, source.calls[0].source)
        assertEquals(0, source.calls[0].page)
        assertEquals(
            listOf(emptyList<String>(), listOf("kishore kumar")),
            recentsChanges,
        )
        // clearing the field returns to the browse grid and drops the result
        compose.onNodeWithTag("search-clear").performScrollTo().performClick()
        settle()
        compose.onAllNodesWithTag("stack-chip").assertCountEquals(18)
        compose.onNodeWithTag("search-top-result").assertDoesNotExist()
        compose.onNodeWithText("SONGS, ARTISTS, MOODS…").assertExists()
        compose.onNodeWithTag("search-suggest-rail").assertDoesNotExist()
    }

    @Test
    fun F18_search_errorRetry_zeroStateActions() {
        var failFirst = true
        val source = FakeSearchSource(
            suggestionsHook = { listOf(SearchSuggestion("zzz top")) },
            searchHook = { _ ->
                if (failFirst) {
                    failFirst = false
                    throw IllegalStateException("index down")
                }
                SearchOutcome(tracks = emptyList(), verifiedCount = 0, hasMore = false)
            },
        )
        setPulseContent {
            SearchScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                initialQuery = "zzz",
            )
        }
        advance(900)
        settle()
        assertEquals(1, source.calls.size)
        compose.onNodeWithTag("search-error").assertExists()
        compose.onNodeWithText("SEARCH FAILED · INDEX DOWN").assertExists()
        compose.onNodeWithTag("search-retry").assertExists()
        compose.onAllNodesWithTag("search-zero").assertCountEquals(0)

        compose.onNodeWithTag("search-retry").performClick()
        settle()
        settle()
        assertEquals(2, source.calls.size)
        compose.onNodeWithTag("search-error").assertDoesNotExist()
        compose.onNodeWithTag("search-zero").assertExists()
        compose.onNodeWithText("NO MATCHES ON THE STACKS").assertExists()
        compose.onNodeWithText("DID YOU MEAN ZZZ TOP?").assertExists()
        compose.onNodeWithTag("zero-try-youtube").assertExists()
        compose.onNodeWithTag("zero-file-vibe").assertExists()

        compose.onAllNodesWithTag("zero-try-youtube")[0].performClick()
        settle()
        assertEquals(3, source.calls.size)
        assertEquals(SearchSourceFilter.YOUTUBE, source.calls[2].source)
        assertEquals(SearchMode.KEYWORD, source.calls[2].mode)
        compose.onNodeWithTag("search-zero").assertExists()
        compose.onNodeWithTag("zero-try-youtube").assertDoesNotExist()

        compose.onNodeWithTag("zero-file-vibe").performClick()
        settle()
        assertEquals(4, source.calls.size)
        assertEquals(SearchMode.VIBE, source.calls[3].mode)
        assertEquals(SearchSourceFilter.YOUTUBE, source.calls[3].source)
    }

    @Test
    fun F18_search_modeSourceChipsDispatchSearches_andGenreChipFillsQuery() {
        val track = fixtureTrack("m1", title = "Mode Song")
        val source = FakeSearchSource(
            searchHook = { SearchOutcome(tracks = listOf(track), verifiedCount = 1, hasMore = false) },
        )
        val recentsChanges = mutableListOf<List<String>>()
        setPulseContent {
            SearchScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                initialRecents = listOf("alpha"),
                onRecentsChanged = { recentsChanges += it },
            )
        }
        settle()
        listOf(
            "search-mode-keyword", "search-mode-vibe",
            "source-toggle-all", "source-toggle-saavn",
            "source-toggle-itunes", "source-toggle-youtube",
        ).forEach { tag -> compose.onNodeWithTag(tag).assertExists() }
        compose.onNodeWithText("KEYWORD").assertExists()
        compose.onNodeWithText("VIBE").assertExists()

        compose.onNodeWithTag("recent-chip-0").performClick()
        settle()
        advance(900)
        settle()
        assertEquals(1, source.calls.size)
        assertEquals(SearchCall("alpha", SearchMode.KEYWORD, SearchSourceFilter.ALL, 0), source.calls[0])

        compose.onNodeWithTag("search-mode-vibe").performClick()
        settle()
        assertEquals(2, source.calls.size)
        assertEquals(SearchMode.VIBE, source.calls[1].mode)
        assertEquals("alpha", source.calls[1].query)
        compose.onNodeWithTag("source-toggle-saavn").performClick()
        settle()
        assertEquals(3, source.calls.size)
        assertEquals(SearchSourceFilter.SAAVN, source.calls[2].source)
        assertEquals(SearchMode.VIBE, source.calls[2].mode)
        compose.onNodeWithTag("search-mode-keyword").performClick()
        settle()
        assertEquals(4, source.calls.size)
        assertEquals(SearchMode.KEYWORD, source.calls[3].mode)
        assertEquals(SearchSourceFilter.SAAVN, source.calls[3].source)
        compose.onNodeWithTag("source-toggle-all").performClick()
        settle()
        assertEquals(5, source.calls.size)
        assertEquals(SearchSourceFilter.ALL, source.calls[4].source)
        assertEquals(SearchMode.KEYWORD, source.calls[4].mode)

        compose.onNodeWithTag("search-clear").performClick()
        settle()
        assertTrue(compose.onAllNodesWithTag("stack-chip").fetchSemanticsNodes().size == 18)
        val before = source.calls.size
        compose.onAllNodesWithTag("stack-chip")[0].performScrollTo().performClick()
        settle()
        settle()
        assertEquals(SearchCall("bollywood hits", SearchMode.KEYWORD, SearchSourceFilter.ALL, 0), source.calls.last())
        assertEquals(source.calls.toString(), before + 1, source.calls.size)
        compose.onNodeWithTag("search-input").assertTextContains("bollywood hits")
        
        assertEquals(listOf("bollywood hits", "alpha"), recentsChanges.last())
        compose.onNodeWithTag("search-top-result").assertExists()
        assertTrue(compose.onAllNodesWithText("Mode Song").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    @Config(qualifiers = "w720dp-h1600dp")
    fun F18_search_browseGridUsesWindowWidthColumnsAt720dp() {
        val source = FakeSearchSource()
        setPulseContent {
            SearchScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
            )
        }
        settle()
        compose.onAllNodesWithTag("stack-chip").assertCountEquals(18)
        val first = compose.onAllNodesWithTag("stack-chip")[0].getUnclippedBoundsInRoot()
        val third = compose.onAllNodesWithTag("stack-chip")[2].getUnclippedBoundsInRoot()
        val fourth = compose.onAllNodesWithTag("stack-chip")[3].getUnclippedBoundsInRoot()
        // window 720dp => browseColumnsFor=4 capped at 3 => first row has 3 tiles
        assertEquals(first.top.value, third.top.value, 0.01f)
        assertTrue(fourth.top.value > first.top.value)
    }

    @Test
    fun F18_search_suggestionsRequireTwoCharsHideInVibeAndClearOnSearch() {
        val source = FakeSearchSource(
            suggestionsHook = { q -> listOf(SearchSuggestion("$q suggestion", topQuery = true)) },
            searchHook = { SearchOutcome(tracks = listOf(fixtureTrack("s1", title = "One")), verifiedCount = 1, hasMore = false) },
        )
        setPulseContent {
            SearchScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                initialQuery = "a",
            )
        }
        advance(200)
        assertTrue(source.suggestionQueries.isEmpty())
        compose.onAllNodesWithTag("search-suggest-rail").assertCountEquals(0)

        compose.onNodeWithTag("search-input").performTextReplacement("ab")
        advance(130)
        settle()
        assertEquals(listOf("ab"), source.suggestionQueries)
        compose.onNodeWithTag("search-suggest-rail").assertExists()

        compose.onNodeWithTag("search-mode-vibe").performClick()
        settle()
        compose.onAllNodesWithTag("search-suggest-rail").assertCountEquals(0)
        advance(200)
        assertEquals(listOf("ab"), source.suggestionQueries)

        compose.onNodeWithTag("search-mode-keyword").performClick()
        settle()
        compose.onNodeWithTag("search-input").performTextReplacement("abc")
        advance(130)
        settle()
        assertEquals(listOf("ab", "abc"), source.suggestionQueries)
        compose.onNodeWithTag("search-suggest-rail").assertExists()
        advance(700)
        assertTrue(source.calls.any { it.query == "abc" })
        compose.onAllNodesWithTag("search-suggest-rail").assertCountEquals(0)
    }

    @Test
    fun F18_search_topResultIsNotDuplicatedInRowsAndRowsKeepOriginalIndex() {
        val top = fixtureTrack("t1", title = "Top Song", artist = "Artist One").copy(reason = "top reason")
        val second = fixtureTrack("t2", title = "Second Song", artist = "Artist Two").copy(reason = "second reason")
        val source = FakeSearchSource(
            searchHook = { SearchOutcome(tracks = listOf(top, second), verifiedCount = 2, hasMore = false) },
        )
        val plays = mutableListOf<Pair<List<Track>, Int>>()
        setPulseContent {
            SearchScreen(
                source = source,
                onPlay = { list, i -> plays += list to i },
                onOpenCollection = {},
                initialQuery = "q",
            )
        }
        advance(750)
        settle()
        compose.onNodeWithTag("search-top-result").assertExists()
        compose.onAllNodesWithText("Top Song").assertCountEquals(1)
        compose.onAllNodesWithTag("track-row").assertCountEquals(1)
        compose.onAllNodesWithTag("reason-chip", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithTag("track-row")[0].performClick()
        settle()
        assertEquals(listOf(listOf(top, second) to 1), plays)
    }

    @Test
    fun F24_search_resultRowShowsActiveEqBlockFromPlaybackEnv() {
        val top = fixtureTrack("t1", title = "Top Song")
        val second = fixtureTrack("t2", title = "Second Song")
        val source = FakeSearchSource(
            searchHook = { SearchOutcome(tracks = listOf(top, second), verifiedCount = 2, hasMore = false) },
        )
        val env = FakePlaybackEnv(
            controller = RecordingController(
                com.tsf.music.core.model.PlaybackSnapshot(currentTrack = second, isPlaying = true),
            ),
        )
        setPulseContent {
            SearchScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                initialQuery = "q",
                env = env,
            )
        }
        advance(750)
        settle()
        compose.onNodeWithTag("track-eq-block", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithTag("track-eq-block", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithTag("track-artwork", useUnmergedTree = true).assertCountEquals(0)
    }
}
