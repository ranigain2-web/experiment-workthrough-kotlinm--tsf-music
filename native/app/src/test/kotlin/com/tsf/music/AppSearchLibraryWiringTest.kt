package com.tsf.music

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.FetchResponse
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.core.network.clearArtistCachesForTests
import com.tsf.music.core.network.recordingKey
import com.tsf.music.core.network.resetSaavnMemosForTests
import java.io.IOException
import java.net.URLDecoder
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Issues #102 / #103 — production-graph wiring for Search and Library:
 * persisted recents/clear/newest-first persistence, Wire navigation, note
 * hit open flow, provider album ids and local-only carried tracks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33], qualifiers = "w411dp-h1400dp")
class AppSearchLibraryWiringTest {

    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(ComposeHostRule()).around(compose)

    // DES-ECB("38346591") of https://cdn.example.com/song_96.mp4
    private val encryptedUrl = "ID2ieOjCrwdZ1xQ7dJUnHIRTnJ7wtrF84nWBwalU1hKD8xWi/2ivew=="
    private val seedTs = 1_780_000_000_000L

    private fun queryParams(url: String): Map<String, String> {
        val idx = url.indexOf('?')
        if (idx < 0) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in url.substring(idx + 1).split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val k = if (eq < 0) pair else pair.substring(0, eq)
            val v = if (eq < 0) "" else pair.substring(eq + 1)
            out[URLDecoder.decode(k, "UTF-8")] = URLDecoder.decode(v, "UTF-8")
        }
        return out
    }

    private fun row(
        id: String,
        title: String,
        artist: String,
        albumId: String? = null,
        album: String? = null,
    ): String {
        val extra = buildString {
            if (albumId != null) append(",\"album_id\":\"$albumId\"")
            if (album != null) append(",\"album\":\"$album\"")
        }
        return """{"id":"$id","title":"$title","image":"https://cdn/150x150.jpg",""" +
            """"encrypted_media_url":"$encryptedUrl","duration":"200",""" +
            """"more_info":{"artistMap":{"primary_artists":[{"name":"$artist","id":"artist-$id"}]}$extra}}"""
    }

    @Before
    fun setUp() {
        TsfContainer.resetForTests()
        NetworkRuntime.resetForTests()
        clearArtistCachesForTests()
        resetSaavnMemosForTests()
        com.tsf.music.core.search.clearSearchCaches()
    }

    @After
    fun tearDown() {
        TsfContainer.resetForTests()
        NetworkRuntime.resetForTests()
        clearArtistCachesForTests()
        resetSaavnMemosForTests()
        com.tsf.music.core.search.clearSearchCaches()
        NetworkRuntime.fetchImpl = null
    }

    private fun bootGatelessRuntime(): TsfContainer.Runtime {
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        runtime.kv.set(ONBOARDING_DONE_KEY, "1")
        runBlocking { runtime.ledgerStore.setKV(ONBOARDING_DONE_LEDGER_KEY, "1") }
        runtime.store.markWhatsNewSeen()
        runtime.store.markWhatsNewDismissed()
        return runtime
    }

    private fun installSaavnFetch(
        urls: MutableList<String>? = null,
        searchRows: () -> List<String> = { emptyList() },
        albums: Map<String, List<String>> = emptyMap(),
    ) {
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            urls?.add(url)
            if (!url.contains("saavn", ignoreCase = true)) {
                throw IOException("offline lab: $url")
            }
            val p = queryParams(url)
            when (p["__call"]) {
                "search.getResults" -> FetchResponse(
                    200,
                    """{"results":[${searchRows().joinToString(",")}]}""",
                )
                "content.getCharts" -> FetchResponse(200, "[]")
                "content.getAlbumDetails" -> {
                    val id = p["albumid"].orEmpty()
                    val rows = albums[id] ?: emptyList()
                    FetchResponse(200, """{"list":[${rows.joinToString(",")}]}""")
                }
                else -> FetchResponse(200, "{}")
            }
        }
    }

    /* ── #102: Search recents / clear / wire / notes ─────────────────── */

    @Test
    fun searchPersistsRecentsNewestFirstAndClearEmptiesStore() {
        installSaavnFetch(searchRows = { listOf(row("s1", "Kesariya", "Arijit Singh")) })
        val runtime = bootGatelessRuntime()
        runtime.store.pushRecentSearch("old query")
        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        settle()

        awaitTag("tab-search")
        compose.onNodeWithTag("tab-search").performClick()
        awaitTag("search-screen")
        awaitTag("recent-chip-0")
        compose.onNodeWithText("OLD QUERY").assertExists()

        compose.onNodeWithTag("search-input").performTextReplacement("kesariya")
        settle()
        compose.onNodeWithTag("search-input").performImeAction()
        awaitCondition(10_000, "first search persisted") {
            runtime.store.getRecentSearches().firstOrNull() == "kesariya"
        }

        compose.onNodeWithTag("search-input").performTextReplacement("tum hi ho")
        settle()
        compose.onNodeWithTag("search-input").performImeAction()
        awaitCondition(10_000, "second search persisted at front") {
            runtime.store.getRecentSearches().firstOrNull() == "tum hi ho"
        }
        assertEquals(
            "newest submitted search must lead and the oldest must survive behind it",
            listOf("tum hi ho", "kesariya", "old query"),
            runtime.store.getRecentSearches(),
        )

        compose.onNodeWithTag("search-clear").performClick()
        settle()
        awaitTag("recent-clear")
        compose.onNodeWithTag("recent-clear").performScrollTo().performClick()
        awaitCondition(10_000, "store cleared and chips gone") {
            runtime.store.getRecentSearches().isEmpty() &&
                compose.onAllNodesWithTag("recent-chip-0").fetchSemanticsNodes().isEmpty()
        }

        compose.onNodeWithTag("tab-library").performClick()
        awaitTag("library-screen")
        compose.onNodeWithTag("tab-search").performClick()
        awaitTag("search-screen")
        settle()
        assertTrue(runtime.store.getRecentSearches().isEmpty())
        compose.onAllNodesWithTag("recent-chip-0").assertCountEquals(0)
    }

    @Test
    fun searchWireBannerAndZeroStateVibeOpenWireRoute() {
        installSaavnFetch()
        val runtime = bootGatelessRuntime()
        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        settle()

        awaitTag("tab-search")
        compose.onNodeWithTag("tab-search").performClick()
        awaitTag("search-screen")
        awaitTag("wire-banner")
        compose.onNodeWithTag("wire-banner").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        awaitTag("wire-vibe-input")
        awaitCondition(10_000, "Search route left for Wire") {
            compose.onAllNodesWithTag("search-screen").fetchSemanticsNodes().isEmpty()
        }
        assertTrue(
            "wire banner must open the MINDBEAT_WIRE screen",
            compose.onAllNodesWithTag("wire-vibe-input").fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun searchZeroStateVibeOpensWireRoute() {
        installSaavnFetch(searchRows = { emptyList() })
        val runtime = bootGatelessRuntime()
        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        settle()

        awaitTag("tab-search")
        compose.onNodeWithTag("tab-search").performClick()
        awaitTag("search-screen")
        compose.onNodeWithTag("search-input").performTextInput("zzzz")
        settle()
        compose.onNodeWithTag("search-input").performImeAction()
        awaitTag("zero-file-vibe")
        compose.onNodeWithTag("zero-file-vibe").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        awaitTag("wire-vibe-input")
        awaitCondition(10_000, "zero-state vibe opens Wire") {
            compose.onAllNodesWithTag("search-screen").fetchSemanticsNodes().isEmpty()
        }
    }

    private fun catalogTrack(id: String = "ks1", title: String = "Kesariya", artist: String = "Arijit Singh") = Track(
        id = id,
        title = title,
        artist = artist,
        artwork = "",
        duration = 200.0,
        source = TrackSource.SAAVN,
        saavnId = id,
        streamUrl = "https://cdn.example.com/song_96.mp4",
    )

    @Test
    fun searchNoteHitOpensCatalogTrackPlaysAndToastsFullNote() {
        val note = "We played this on the kesariya terrace at midnight"
        installSaavnFetch(searchRows = { listOf(row("ks1", "Kesariya", "Arijit Singh")) })
        val runtime = bootGatelessRuntime()
        val track = catalogTrack()
        runBlocking { runtime.playback.saveTrackStory(track, note) }
        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        settle()

        awaitTag("tab-search")
        compose.onNodeWithTag("tab-search").performClick()
        awaitTag("search-screen")
        compose.onNodeWithTag("search-input").performTextInput("kesariya")
        settle()
        compose.onNodeWithTag("search-input").performImeAction()
        awaitTag("note-hit-row")
        compose.onAllNodesWithTag("note-hit-row")[0].performScrollTo().performClick()
        awaitTag("player-screen")
        awaitCondition(10_000, "note hit plays mapped catalog track and shows full note") {
            runtime.audio.controller.ui.value.active?.id == "saavn-ks1" &&
                compose.onAllNodesWithText(note.uppercase()).fetchSemanticsNodes().isNotEmpty()
        }
        awaitCondition(10_000, "note hit leaves Search for Player") {
            compose.onAllNodesWithTag("search-screen").fetchSemanticsNodes().isEmpty()
        }
        assertEquals("saavn-ks1", runtime.audio.controller.ui.value.active?.id)
    }

    @Test
    fun searchNoteHitToastsHonestFailureWhenTrackLeavesCatalog() {
        val note = "Kesariya old memory we should keep"
        installSaavnFetch(searchRows = { emptyList() })
        val runtime = bootGatelessRuntime()
        runBlocking { runtime.playback.saveTrackStory(catalogTrack(), note) }
        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        settle()

        awaitTag("tab-search")
        compose.onNodeWithTag("tab-search").performClick()
        awaitTag("search-screen")
        compose.onNodeWithTag("search-input").performTextInput("kesariya")
        settle()
        compose.onNodeWithTag("search-input").performImeAction()
        awaitTag("note-hit-row")
        compose.onAllNodesWithTag("note-hit-row")[0].performScrollTo().performClick()
        awaitCondition(10_000, "missing catalog track toast") {
            compose.onAllNodesWithText("THAT RECORDING IS NOT IN THE CATALOG ANYMORE")
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithTag("player-screen").assertCountEquals(0)
    }

    @Test
    fun searchNoteHitReportsUnresolvedWhenPlaybackResolvesZeroRows() {
        val note = "Kesariya memory that will not resolve into playback"
        // encrypted_media_url is present (so search mapping keeps the row) but
        // its ciphertext decrypts to a non-http value → mapped streamUrl is null.
        // buildPlayable cannot resolve it (no song.getDetails / no usable URL),
        // so PlayerControllerCore.playQueue returns 0 (D4 honest-failure path).
        val undecipherable = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        val unresolvedRow =
            """{"id":"ks1","title":"Kesariya","image":"https://cdn/150x150.jpg","encrypted_media_url":"$undecipherable","duration":"200","more_info":{"artistMap":{"primary_artists":[{"name":"Arijit Singh","id":"artist-ks1"}]}}}"""
        installSaavnFetch(searchRows = { listOf(unresolvedRow) })
        val runtime = bootGatelessRuntime()
        runBlocking { runtime.playback.saveTrackStory(catalogTrack(), note) }
        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        settle()

        awaitTag("tab-search")
        compose.onNodeWithTag("tab-search").performClick()
        awaitTag("search-screen")
        compose.onNodeWithTag("search-input").performTextInput("kesariya")
        settle()
        compose.onNodeWithTag("search-input").performImeAction()
        awaitTag("note-hit-row")
        compose.onAllNodesWithTag("note-hit-row")[0].performScrollTo().performClick()

        awaitCondition(10_000, "unresolved note-hit toast shown") {
            compose.onAllNodesWithText("COULD NOT START PLAYBACK \u2014 NOTHING RESOLVED")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // D4: nothing resolved, so the note-hit must not open Player or claim success.
        compose.onAllNodesWithTag("player-screen").assertCountEquals(0)
        assertTrue(
            "note hit must not toast the full note text on zero-resolve: ${runtime.audio.controller.ui.value.queue.map { it.id }}",
            compose.onAllNodesWithText(note.uppercase()).fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            "engine queue must remain empty when nothing resolved",
            runtime.audio.controller.ui.value.queue.isEmpty(),
        )
    }

    /* ── #103: Library provider + local-only albums ──────────────────── */

    @Test
    fun libraryProviderAlbumOpensCollectionWithProviderAlbumId() {
        val urls = mutableListOf<String>()
        installSaavnFetch(
            urls = urls,
            albums = mapOf("alb-123" to listOf(row("at1", "Album Track", "Some Artist"))),
        )
        val runtime = bootGatelessRuntime()
        runtime.store.toggleFavorite(
            catalogTrack(id = "fav-alb", title = "Some Album Track", artist = "Some Artist").copy(
                album = "Some Album",
                albumId = "alb-123",
            ),
        )
        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        settle()

        awaitTag("tab-library")
        compose.onNodeWithTag("tab-library").performClick()
        awaitTag("library-screen")
        awaitTag("library-chip-albums")
        compose.onNodeWithTag("library-chip-albums").performScrollTo().performClick()
        awaitTag("library-item")
        compose.onNodeWithTag("library-item").performScrollTo().performClick()
        awaitTag("collection-screen")
        awaitCondition(10_000, "provider album fetch by provider id") {
            urls.any { it.contains("content.getAlbumDetails") && it.contains("albumid=alb-123") } &&
                compose.onAllNodesWithText("ALBUM TRACK").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "provider album tap must request albumid=alb-123, urls=${urls.filter { it.contains("AlbumDetails") }}",
            urls.any { it.contains("content.getAlbumDetails") && it.contains("albumid=alb-123") },
        )
        assertFalse(
            "provider album tap must never substitute the title as albumid",
            urls.any { it.contains("content.getAlbumDetails") && it.contains("albumid=Some+Album") },
        )
        assertTrue(
            "collection page must show the opened album title",
            compose.onAllNodesWithText("SOME ALBUM").fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun libraryLocalOnlyAlbumCarriesTracksWithoutProviderFetch() {
        val urls = mutableListOf<String>()
        installSaavnFetch(urls = urls)
        val runtime = bootGatelessRuntime()
        runtime.store.toggleFavorite(
            catalogTrack(id = "fav-local", title = "Local Track", artist = "Local Artist").copy(
                album = "Local Album",
                albumId = null,
            ),
        )
        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        settle()

        awaitTag("tab-library")
        compose.onNodeWithTag("tab-library").performClick()
        awaitTag("library-screen")
        awaitTag("library-chip-albums")
        compose.onNodeWithTag("library-chip-albums").performScrollTo().performClick()
        awaitTag("library-item")

        urls.clear()
        compose.onNodeWithTag("library-item").performScrollTo().performClick()
        awaitTag("collection-screen")
        awaitCondition(10_000, "carried local album tracks render") {
            compose.onAllNodesWithTag("library-screen").fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithText("LOCAL TRACK").fetchSemanticsNodes().isNotEmpty()
        }
        compose.mainClock.advanceTimeBy(350)
        val providerCalls = urls.filter {
            it.contains("content.getAlbumDetails") || it.contains("search.getResults")
        }
        assertTrue("local-only album must not fetch, calls=$providerCalls", providerCalls.isEmpty())
        assertTrue(
            "collection page must show the opened local album title",
            compose.onAllNodesWithText("LOCAL ALBUM").fetchSemanticsNodes().isNotEmpty(),
        )
        compose.onAllNodesWithTag("track-row").assertCountEquals(1)
    }

    @Test
    fun likedRouteWithNoFavoritesNeverSearchesAndShowsLikedEmptyState() {
        val urls = mutableListOf<String>()
        installSaavnFetch(
            urls = urls,
            searchRows = { listOf(row("fake-liked", "Fake Liked Hit", "Fake Artist")) },
        )
        val runtime = bootGatelessRuntime()
        assertTrue(runtime.store.getFavorites().isEmpty())
        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        settle()

        awaitTag("tab-library")
        compose.onNodeWithTag("tab-library").performClick()
        awaitTag("library-screen")
        awaitTag("liked-hero")
        settle()
        urls.clear()
        compose.onNodeWithTag("liked-hero").performScrollTo().performClick()
        awaitTag("collection-screen")
        awaitCondition(10_000, "empty likes render a settled local empty state") {
            compose.onAllNodesWithTag("collection-wash-liked").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag("collection-failed").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag("collection-loading").fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithTag("library-screen").fetchSemanticsNodes().isEmpty()
        }
        compose.mainClock.advanceTimeBy(350)
        settle()
        assertFalse(
            "empty liked route must never query search.getResults, urls=$urls",
            urls.any { it.contains("search.getResults") },
        )
        assertTrue(
            "empty liked route must not fabricate catalog search rows",
            compose.onAllNodesWithText("FAKE LIKED HIT").fetchSemanticsNodes().isEmpty(),
        )
        compose.onAllNodesWithTag("track-row").assertCountEquals(0)
        compose.onAllNodesWithTag("collection-play").assertCountEquals(0)
        assertEquals(
            "empty liked route must show the honest zero count",
            1,
            compose.onAllNodesWithText("0 SONGS \u00B7 320 KBPS").fetchSemanticsNodes().size,
        )
        compose.onNodeWithTag("collection-wash-liked").assertExists()
        compose.onNodeWithText("\u2665", useUnmergedTree = true).assertExists()
    }

    @Test
    fun likedRouteRendersPersistedFavoritesWithLikedStyling() {
        val urls = mutableListOf<String>()
        installSaavnFetch(
            urls = urls,
            searchRows = { listOf(row("fake-liked", "Fake Liked Hit", "Fake Artist")) },
        )
        val runtime = bootGatelessRuntime()
        runtime.store.toggleFavorite(
            catalogTrack(id = "fav-liked", title = "Saved Favorite", artist = "Saved Artist"),
        )
        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        settle()

        awaitTag("tab-library")
        compose.onNodeWithTag("tab-library").performClick()
        awaitTag("library-screen")
        awaitTag("liked-hero")
        settle()
        urls.clear()
        compose.onNodeWithTag("liked-hero").performScrollTo().performClick()
        awaitTag("collection-screen")
        awaitCondition(10_000, "persisted favorite renders with liked styling") {
            compose.onAllNodesWithTag("collection-wash-liked").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText("SAVED FAVORITE").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag("library-screen").fetchSemanticsNodes().isEmpty()
        }
        compose.mainClock.advanceTimeBy(350)
        settle()
        assertFalse(
            "persisted liked tracks must render from the store, not search.getResults, urls=$urls",
            urls.any { it.contains("search.getResults") },
        )
        assertTrue(
            "persisted likes must not show fabricated search rows",
            compose.onAllNodesWithText("FAKE LIKED HIT").fetchSemanticsNodes().isEmpty(),
        )
        compose.onAllNodesWithTag("track-row").assertCountEquals(1)
        compose.onAllNodesWithTag("collection-failed").assertCountEquals(0)
        compose.onNodeWithTag("collection-play").assertExists()
        compose.onNodeWithTag("collection-wash-liked").assertExists()
        compose.onNodeWithText("\u2665", useUnmergedTree = true).assertExists()
    }

    @Test
    fun likedTrackTapReportsUnresolvedAndDoesNotOpenPlayer() {
        installSaavnFetch() // no song.getDetails rescue
        val runtime = bootGatelessRuntime()
        runtime.store.toggleFavorite(
            Track(
                id = "saavn-bad1",
                title = "Broken Song",
                artist = "Broken Artist",
                artwork = "",
                duration = 200.0,
                source = TrackSource.SAAVN,
                saavnId = "bad1",
                streamUrl = "",
            ),
        )
        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        settle()

        awaitTag("tab-library")
        compose.onNodeWithTag("tab-library").performClick()
        awaitTag("library-screen")
        awaitTag("liked-hero")
        settle()
        compose.onNodeWithTag("liked-hero").performScrollTo().performClick()
        awaitTag("collection-screen")
        awaitTag("collection-play")
        compose.onNodeWithTag("collection-play").performScrollTo().performClick()

        awaitCondition(10_000, "unresolved play toast shown") {
            compose.onAllNodesWithText("COULD NOT START PLAYBACK \u2014 NOTHING RESOLVED")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // D4: no honest playback started, so the app must not open the Player.
        compose.onAllNodesWithTag("player-screen").assertCountEquals(0)
        assertTrue(
            "engine queue must remain empty when nothing resolved",
            runtime.audio.controller.ui.value.queue.isEmpty(),
        )
    }

    /* ── helpers ─────────────────────────────────────────────────────── */

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun awaitTag(tag: String, timeoutMs: Long = 10_000) {
        awaitCondition(timeoutMs, "testTag=$tag") {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitCondition(
        timeoutMs: Long,
        description: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            compose.mainClock.advanceTimeBy(20L)
            compose.waitForIdle()
            if (condition()) return
            Thread.sleep(15L)
        }
        compose.mainClock.advanceTimeBy(20L)
        compose.waitForIdle()
        if (!condition()) throw AssertionError("Timed out waiting for $description")
    }
}
