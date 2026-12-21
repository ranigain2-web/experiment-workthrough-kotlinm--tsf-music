package com.tsf.music.feature.core.screens

import androidx.compose.ui.semantics.SemanticsActions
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
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.model.Collection
import com.tsf.music.core.model.RescueRung
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.model.YtKind
import com.tsf.music.core.network.recordingKey
import com.tsf.music.feature.core.FakePlaybackEnv
import com.tsf.music.feature.core.FakeSearchSource
import com.tsf.music.feature.core.PulseComposeBase
import com.tsf.music.feature.core.RecordingController
import com.tsf.music.feature.core.SearchCall
import com.tsf.music.feature.core.contracts.PulseMetaOverride
import com.tsf.music.feature.core.contracts.SearchMode
import com.tsf.music.feature.core.contracts.SearchNoteHit
import com.tsf.music.feature.core.contracts.SearchNoteSource
import com.tsf.music.feature.core.contracts.SearchOutcome
import com.tsf.music.feature.core.contracts.SearchSourceFilter
import com.tsf.music.feature.core.contracts.SearchSuggestion
import com.tsf.music.feature.core.fixtureCollection
import com.tsf.music.feature.core.fixtureTrack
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
        compose.onNodeWithTag("search-suggest-topquery", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithTag("search-suggest-row").assertCountEquals(2)
        compose.onNodeWithText("BEST GUESS").assertExists()
        compose.onNodeWithText("RAVI SASTRY").assertExists()
        compose.onNodeWithText("RAVI SHANKAR").assertExists()
        assertTrue(source.calls.isEmpty())

        advance(450)
        assertTrue(source.calls.isEmpty())

        advance(200)
        settle()
        assertEquals(listOf(SearchCall("ravi", SearchMode.KEYWORD, SearchSourceFilter.ALL, 0)), source.calls)
        compose.onNodeWithTag("search-top-result").assertExists()
        compose.onNodeWithText("2 VERIFIED").assertExists()
        compose.onNodeWithText("FOR “RAVI”").assertExists()
        compose.onNodeWithTag("search-degraded").assertExists()
        compose.onNodeWithText("FULL STREAMS UNAVAILABLE — SOME RESULTS ARE 30S PREVIEWS").assertExists()
        compose.onNodeWithTag("top-result-reason", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("TOP REASON TEXT").assertExists()
        compose.onNodeWithTag("top-lyric-chip", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("LYRIC MATCH · “THE LINE THAT MATCHED”").assertExists()
        compose.onNodeWithTag("partial-artist").assertExists()
        compose.onNodeWithText("PARTIAL PAL").assertExists()
        compose.onNodeWithText("SONGS MATCHING “RAVI”").assertExists()
        compose.onAllNodesWithTag("reason-chip", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithTag("track-row").assertCountEquals(1)
        compose.onNodeWithTag("your-notes-section").assertExists()
        compose.onAllNodesWithTag("note-hit-row").assertCountEquals(2)
        compose.onNodeWithText("note alpha").assertExists()
        compose.onAllNodesWithText("TAG").assertCountEquals(2)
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
        compose.onAllNodesWithTag("source-toggle-all").assertCountEquals(0)
        compose.onAllNodesWithTag("source-toggle-youtube").assertCountEquals(0)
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
        compose.onNodeWithTag("search-suggest-topquery", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithTag("search-suggest-row").assertCountEquals(2)

        compose.onAllNodesWithTag("search-suggest-row")[1].performScrollTo().performClick()
        settle()
        compose.onNodeWithTag("search-input").assertTextContains("kishore kumar")
        assertTrue(source.calls.isEmpty())
        advance(800)
        settle()
        compose.onNodeWithTag("search-top-result").assertExists()
        assertTrue(compose.onAllNodesWithText("RESULT SONG").fetchSemanticsNodes().isNotEmpty())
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
        compose.onNodeWithText("TYPE A SONG, ARTIST, OR A LINE YOU REMEMBER").assertExists()
        compose.onNodeWithTag("search-suggest-rail").assertDoesNotExist()
    }

    @Test
    fun F18_search_errorRetry_zeroStateActions() {
        var failFirst = true
        var goAICalls = 0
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
                onGoAI = { goAICalls += 1 },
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
        compose.onNodeWithText("NOT IN THE STACKS").assertExists()
        compose.onNodeWithText("DID YOU MEAN").assertExists()
        compose.onNodeWithText("ZZZ TOP").assertExists()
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
        assertEquals(3, source.calls.size)
        assertEquals(1, goAICalls)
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
        listOf("search-mode-keyword", "search-mode-vibe").forEach { tag ->
            compose.onNodeWithTag(tag).assertExists()
        }
        listOf(
            "source-toggle-all", "source-toggle-saavn",
            "source-toggle-itunes", "source-toggle-youtube",
        ).forEach { tag -> compose.onAllNodesWithTag(tag).assertCountEquals(0) }
        compose.onNodeWithText("KEYWORD").assertExists()
        compose.onNodeWithText("VIBE").assertExists()

        compose.onNodeWithTag("recent-chip-0").performClick()
        settle()
        listOf(
            "search-mode-keyword", "search-mode-vibe",
            "source-toggle-all", "source-toggle-saavn",
            "source-toggle-itunes", "source-toggle-youtube",
        ).forEach { tag -> compose.onNodeWithTag(tag).assertExists() }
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
        assertTrue(compose.onAllNodesWithText("MODE SONG").fetchSemanticsNodes().isNotEmpty())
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
        compose.onAllNodesWithText("TOP SONG").assertCountEquals(1)
        compose.onNodeWithTag("top-result-reason", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("TOP REASON").assertExists()
        compose.onAllNodesWithTag("track-row").assertCountEquals(1)
        compose.onAllNodesWithTag("reason-chip", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithTag("track-row")[0].performClick()
        settle()
        assertEquals(listOf(listOf(top, second) to 1), plays)
    }

    @Test
    fun F5_searchScreen_metaOverrideLensRecomposesRowsLive() {
        val top = fixtureTrack(id = "t0", title = "Top Match", artist = "Top Artist")
        val second = fixtureTrack(
            id = "t2",
            title = "Raw Result",
            artist = "Raw Artist",
            album = "Raw Album",
            artwork = "https://art/raw.jpg",
        )
        val source = FakeSearchSource(
            searchHook = { SearchOutcome(tracks = listOf(top, second), verifiedCount = 2, hasMore = false) },
        )
        val env = FakePlaybackEnv()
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
        compose.onNodeWithText("TOP MATCH").assertExists()
        compose.onNodeWithText("RAW RESULT").assertExists()

        env.metaOverridesFlow.value = mapOf(
            recordingKey(second) to PulseMetaOverride(
                title = "Fixed Result",
                artist = "Fixed Artist",
                album = "Fixed Album",
                artwork = "https://art/fixed.jpg",
            ),
        )
        settle()
        compose.onNodeWithText("FIXED RESULT").assertExists()
        compose.onAllNodesWithText("RAW RESULT").assertCountEquals(0)
        compose.onNodeWithText("FIXED ARTIST \u00B7 FIXED ALBUM").assertExists()
        compose.onNodeWithText("TOP MATCH").assertExists()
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

    @Test
    fun F18_search_chromeBrowseWireAndColophonParity() {
        val source = FakeSearchSource(chartsHook = { listOf(fixtureCollection("c1", title = "Chart A")) })
        var goAICalls = 0
        setPulseContent {
            SearchScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                onGoAI = { goAICalls += 1 },
            )
        }
        settle()

        compose.onNodeWithText("THE INDEX").assertExists()
        compose.onNodeWithTag("search-masthead").assertExists()
        compose.onNodeWithText("TYPO-TOLERANT · LYRIC-VERIFIED · SIX-STAGE ENGINE").assertExists()
        val dotBounds = compose.onNodeWithTag("search-edition-dot").getUnclippedBoundsInRoot()
        assertEquals(7f, (dotBounds.right - dotBounds.left).value, 0.5f)
        assertEquals(7f, (dotBounds.bottom - dotBounds.top).value, 0.5f)
        compose.onNodeWithText("TYPE A SONG, ARTIST, OR A LINE YOU REMEMBER").assertExists()
        val inputBounds = compose.onNodeWithTag("search-input-row").getUnclippedBoundsInRoot()
        assertEquals(48f, (inputBounds.bottom - inputBounds.top).value, 0.5f)
        val modeBounds = compose.onNodeWithTag("search-mode-keyword").getUnclippedBoundsInRoot()
        assertTrue(modeBounds.bottom.value <= inputBounds.top.value)

        compose.onAllNodesWithTag("source-toggle-all").assertCountEquals(0)
        compose.onAllNodesWithTag("source-toggle-youtube").assertCountEquals(0)
        compose.onNodeWithTag("search-mode-keyword").assertExists()
        compose.onNodeWithTag("search-mode-vibe").assertExists()

        val cardBounds = compose.onAllNodesWithTag("stack-chip")[0].getUnclippedBoundsInRoot()
        assertEquals(1.45f, (cardBounds.right - cardBounds.left).value / (cardBounds.bottom - cardBounds.top).value, 0.05f)
        assertTrue(compose.onAllNodesWithText("BOLLYWOOD").fetchSemanticsNodes().isNotEmpty())
        assertTrue(
            compose.onAllNodesWithText("FILM ANTHEMS · MASALA · EVERGREEN").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(compose.onAllNodesWithText("01").fetchSemanticsNodes().isNotEmpty())

        compose.onNodeWithTag("search-screen").performScrollToNode(hasTestTag("wire-banner"))
        compose.onNodeWithText("MINDBEAT WIRE").assertExists()
        compose.onNodeWithText("TYPE A VIBE · GET 25 SONGS").assertExists()
        compose.onNodeWithTag("wire-banner").performClick()
        settle()
        assertEquals(1, goAICalls)
        compose.onNodeWithText("TSF MUSIC · THE INDEX · 320 KBPS ALWAYS").assertExists()
    }

    @Test
    fun F18_search_loadingCenterAndSuggestionRailDetailParity() {
        val gate = CompletableDeferred<Unit>()
        val source = FakeSearchSource(
            suggestionsHook = {
                listOf(
                    SearchSuggestion("ravi sastry", topQuery = true, subtitle = "artist", isArtist = true),
                    SearchSuggestion("ravi shankar", subtitle = "track"),
                )
            },
            searchHook = {
                SearchOutcome(
                    tracks = listOf(fixtureTrack("t1", title = "Top Song")),
                    verifiedCount = 1,
                    hasMore = false,
                )
            },
        ).apply { searchGate = gate }
        setPulseContent {
            SearchScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                initialQuery = "ravi",
                initialRecents = listOf("ravi sastry", "alpha"),
            )
        }
        advance(130)
        settle()

        compose.onNodeWithTag("search-suggest-rail").assertExists()
        compose.onAllNodesWithTag("search-suggest-row").assertCountEquals(2)
        compose.onNodeWithTag("search-suggest-topquery", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithText("RAVI SASTRY").assertCountEquals(2)
        compose.onNodeWithText("RAVI SHANKAR").assertExists()
        assertTrue(compose.onAllNodesWithText("ARTIST").fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText("TRACK").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("YOUR RECENT SEARCHES").assertExists()
        compose.onAllNodesWithTag("search-recent-rail-row").assertCountEquals(1)

        advance(650)
        settle()
        compose.onNodeWithTag("search-loading").assertExists()
        compose.onNodeWithText("SEARCHING THE STACKS…").assertExists()
        val loadingLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("SEARCHING THE STACKS…").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(loadingLayouts)
        }
        val loadingStyle = loadingLayouts.single().layoutInput.style
        assertEquals(10f, loadingStyle.fontSize.value, 0.01f)
        assertEquals(FontWeight.Bold, loadingStyle.fontWeight)
        assertEquals(PulseFonts.spaceMono, loadingStyle.fontFamily)
        assertEquals(PulseColors.ink60, loadingStyle.color)
        assertEquals(2f, loadingStyle.letterSpacing.value, 0.01f)

        gate.complete(Unit)
        settle()
        settle()
        compose.onAllNodesWithTag("search-loading").assertCountEquals(0)
        compose.onNodeWithTag("search-top-result").assertExists()
    }

    @Test
    fun F18_search_topResultHeroTypeChipArtworkFabAndSectionParity() {
        val top = fixtureTrack(
            "t1",
            title = "Top song",
            artist = "Artist one",
            artwork = "https://example.com/a.jpg",
            source = TrackSource.YOUTUBE,
        ).copy(ytKind = YtKind.VIDEO)
        val second = fixtureTrack("t2", title = "Second song", artist = "Artist two")
        val source = FakeSearchSource(
            searchHook = {
                SearchOutcome(
                    tracks = listOf(top, second),
                    verifiedCount = 2,
                    reason = "top reason",
                    hasMore = false,
                )
            },
        )
        setPulseContent {
            SearchScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                initialQuery = "q",
            )
        }
        advance(750)
        settle()

        compose.onNodeWithTag("search-res-tag").assertExists()
        compose.onNodeWithText("2 VERIFIED").assertExists()
        compose.onNodeWithText("FOR “Q”").assertExists()
        compose.onNodeWithTag("top-result-artwork", useUnmergedTree = true).assertExists()
        val artBounds = compose.onNodeWithTag("top-result-artwork", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(92f, (artBounds.right - artBounds.left).value, 0.5f)
        assertEquals(92f, (artBounds.bottom - artBounds.top).value, 0.5f)
        compose.onNodeWithText("TOP SONG").assertExists()
        compose.onNodeWithText("YT VIDEO").assertExists()
        compose.onNodeWithText("ARTIST ONE").assertExists()
        compose.onNodeWithTag("top-result-reason", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("TOP REASON").assertExists()
        val fabBounds = compose.onNodeWithTag("top-play-fab", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(44f, (fabBounds.right - fabBounds.left).value, 0.5f)
        assertEquals(44f, (fabBounds.bottom - fabBounds.top).value, 0.5f)
        compose.onNodeWithText("SONGS").assertExists()
    }

    @Test
    fun F18_search_rescueNotesPartialArtistFlowParity() {
        val top = fixtureTrack("t1", title = "Rescued", source = TrackSource.YOUTUBE)
            .copy(rescueRung = RescueRung.YOUTUBE)
        val source = FakeSearchSource(
            searchHook = { call ->
                if (call.query.equals("song name partial pal", ignoreCase = true)) {
                    SearchOutcome(
                        tracks = listOf(fixtureTrack("p1", title = "Partial match")),
                        verifiedCount = 1,
                        hasMore = false,
                    )
                } else {
                    SearchOutcome(
                        tracks = listOf(top),
                        verifiedCount = 1,
                        rescued = true,
                        degraded = true,
                        partialArtists = listOf("Partial Pal"),
                        partialTitle = "Song Name",
                        hasMore = false,
                    )
                }
            },
        )
        setPulseContent {
            SearchScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                initialQuery = "q",
            )
        }
        advance(750)
        settle()

        compose.onNodeWithTag("rescue-note").assertExists()
        compose.onNodeWithText("FOUND ON YOUTUBE · FULL SONG, AD-FREE").assertExists()
        compose.onNodeWithTag("search-degraded").assertExists()
        compose.onNodeWithText("FULL STREAMS UNAVAILABLE — SOME RESULTS ARE 30S PREVIEWS").assertExists()
        compose.onNodeWithText("SONGS MATCHING “Q”").assertExists()
        compose.onNodeWithText("THE ARTIST VERSION ISN'T AVAILABLE ON JIOSAAVN RIGHT NOW").assertExists()
        compose.onNodeWithTag("partial-artist").assertExists()
        compose.onNodeWithText("PARTIAL PAL").assertExists()
        compose.onNodeWithTag("partial-artist").performClick()
        settle()
        settle()
        assertEquals("Song Name Partial Pal", source.calls.last().query)
        compose.onNodeWithText("PARTIAL MATCH").assertExists()
    }

    @Test
    fun F18_search_vibeChipsAndNotesAndCorrectedNoteParity() {
        val source = FakeSearchSource(
            searchHook = { call ->
                if (call.mode == SearchMode.VIBE) {
                    SearchOutcome(
                        tracks = emptyList(),
                        verifiedCount = 0,
                        vibeChips = listOf("moody", "hindi"),
                        hasMore = false,
                    )
                } else {
                    SearchOutcome(
                        tracks = listOf(fixtureTrack("t1", title = "Top song")),
                        verifiedCount = 1,
                        notes = listOf("note alpha"),
                        corrected = "better",
                        hasMore = false,
                    )
                }
            },
        )
        setPulseContent {
            SearchScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                initialQuery = "q",
            )
        }
        compose.onNodeWithTag("search-mode-vibe").performClick()
        settle()
        compose.onAllNodesWithTag("vibe-chip").assertCountEquals(2)
        compose.onNodeWithText("MOODY").assertExists()
        compose.onNodeWithText("HINDI").assertExists()

        compose.onNodeWithTag("search-mode-keyword").performClick()
        settle()
        compose.onNodeWithTag("your-notes-section").assertExists()
        compose.onNodeWithText("📝 YOUR NOTES").assertExists()
        compose.onAllNodesWithTag("note-hit-row").assertCountEquals(1)
        compose.onNodeWithText("note alpha").assertExists()
        compose.onNodeWithTag("note-badge", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("TAG").assertExists()
        compose.onNodeWithText("TOP SONG").assertExists()
        compose.onNodeWithText("DID YOU MEAN “BETTER”? TAP TO SEARCH").assertExists()
        compose.onNodeWithTag("search-corrected").performClick()
        settle()
        advance(750)
        settle()
        assertEquals("better", source.calls.last().query)
    }

    @Test
    fun F18_search_zeroStateHonestCopyDashedCardAndAIActionParity() {
        var goAICalls = 0
        val source = FakeSearchSource(
            searchHook = { SearchOutcome(tracks = emptyList(), verifiedCount = 0, hasMore = false) },
        )
        setPulseContent {
            SearchScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                onGoAI = { goAICalls += 1 },
                initialQuery = "zzz",
            )
        }
        advance(900)
        settle()

        compose.onNodeWithTag("search-zero").assertExists()
        val zeroBounds = compose.onNodeWithTag("search-zero").getUnclippedBoundsInRoot()
        assertEquals(18f, zeroBounds.left.value, 0.5f)
        assertEquals(393f, zeroBounds.right.value, 0.5f)
        compose.onNodeWithText("NOT IN THE STACKS").assertExists()
        val titleLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("NOT IN THE STACKS").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(titleLayouts)
        }
        val titleStyle = titleLayouts.single().layoutInput.style
        assertEquals(17f, titleStyle.fontSize.value, 0.01f)
        assertEquals(PulseFonts.display, titleStyle.fontFamily)
        assertEquals(PulseColors.ink, titleStyle.color)

        val copy = "NOTHING VERIFIED MATCHES THAT QUERY. MINDBEAT FILED IT — RESULTS MAY LAND AS THE CATALOG UPDATES."
        compose.onNodeWithText(copy).assertExists()
        val copyLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(copy).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(copyLayouts) }
        val copyStyle = copyLayouts.single().layoutInput.style
        assertEquals(10.5f, copyStyle.fontSize.value, 0.01f)
        assertEquals(PulseColors.ink60, copyStyle.color)
        assertEquals(16f, copyStyle.lineHeight.value, 0.01f)
        assertEquals(0.3f, copyStyle.letterSpacing.value, 0.01f)

        compose.onNodeWithTag("zero-file-vibe").performClick()
        settle()
        assertEquals(1, goAICalls)
        assertEquals(1, source.calls.size)
    }

    @Test
    fun F18_search_notesStoryBadgeKeyClickAndRecentRailHeaderParity() {
        var clickedNote: SearchNoteHit? = null
        val source = FakeSearchSource(
            suggestionsHook = { listOf(SearchSuggestion("ravi sastry", topQuery = true)) },
            searchHook = { call ->
                if (call.query == "ravi") {
                    SearchOutcome(tracks = emptyList(), verifiedCount = 0, hasMore = false)
                } else {
                    SearchOutcome(
                        tracks = listOf(fixtureTrack("t1", title = "Top song")),
                        verifiedCount = 1,
                        noteHits = listOf(
                            SearchNoteHit(
                                snippet = "we played this on the terrace",
                                recordingKey = "top song|artist one",
                                source = SearchNoteSource.STORY,
                            ),
                            SearchNoteHit(
                                snippet = "note alpha",
                                source = SearchNoteSource.TAG,
                            ),
                        ),
                        hasMore = false,
                    )
                }
            },
        )
        setPulseContent {
            SearchScreen(
                source = source,
                onPlay = { _, _ -> },
                onOpenCollection = {},
                onNoteClick = { clickedNote = it },
                initialQuery = "q",
                initialRecents = listOf("alpha"),
            )
        }
        advance(750)
        settle()

        compose.onNodeWithTag("your-notes-section").assertExists()
        compose.onNodeWithText("we played this on the terrace").assertExists()
        compose.onNodeWithText("TOP SONG · ARTIST ONE").assertExists()
        compose.onNodeWithText("STORY").assertExists()
        compose.onNodeWithText("TAG").assertExists()
        compose.onNodeWithTag("partial-artist").assertDoesNotExist()
        compose.onAllNodesWithTag("note-hit-row")[0].performClick()
        settle()
        assertEquals("we played this on the terrace", clickedNote?.snippet)
        assertEquals(SearchNoteSource.STORY, clickedNote?.source)

        compose.onNodeWithTag("search-input").performTextReplacement("ravi")
        advance(130)
        settle()
        compose.onNodeWithTag("search-suggest-rail").assertExists()
        compose.onNodeWithText("YOUR RECENT SEARCHES").assertExists()
        compose.onAllNodesWithTag("search-recent-rail-row").assertCountEquals(0)
    }

    @Test
    fun F18_search_bottomProbeUses480pxThresholdLaw() {
        assertFalse(searchShouldProbeBottom(scrollOffsetPx = 0, viewportPx = 1000, maxScrollPx = 0))
        assertFalse(searchShouldProbeBottom(scrollOffsetPx = 0, viewportPx = 1000, maxScrollPx = 2000))
        assertFalse(searchShouldProbeBottom(scrollOffsetPx = 1519, viewportPx = 1000, maxScrollPx = 2000))
        assertTrue(searchShouldProbeBottom(scrollOffsetPx = 1520, viewportPx = 1000, maxScrollPx = 2000))
    }
}
