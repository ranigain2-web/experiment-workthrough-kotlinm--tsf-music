package com.tsf.music.core.network

import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * P1 #8 — remaining network suspend fallbacks must propagate
 * CancellationException instead of degrading to empty/null or poisoning
 * caches. Covers Artists, Saavn catalog/trending/song details, YouTube
 * token/search/resolve/cipher paths, legacy Music aggregator and the
 * cipher-cache loader.
 */
class NetworkCancellationTest {
    private val cancel = CancellationException("network-cancel")

    @BeforeEach
    fun setUp() {
        NetworkRuntime.resetForTests()
        resetYtKillSwitch()
        resetYtSession()
        clearYtCaches()
        setPoTokenProvider(null)
        setYtFetch(null)
        clearLrclibCachesForTests()
        clearSearchCaches()
        clearArtistCachesForTests()
        resetSaavnMemosForTests()
    }

    @AfterEach
    fun tearDown() {
        setPoTokenProvider(null)
        setYtFetch(null)
        resetYtKillSwitch()
        resetYtSession()
        clearYtCaches()
        clearLrclibCachesForTests()
        clearSearchCaches()
        clearArtistCachesForTests()
        resetSaavnMemosForTests()
        NetworkRuntime.resetForTests()
    }

    private suspend fun expectCancellation(block: suspend () -> Unit) {
        val thrown = try {
            block()
            null
        } catch (e: CancellationException) {
            e
        }
        assertNotNull(thrown, "expected CancellationException to propagate")
    }

    private fun throwingFetch(): FetchFn = FetchFn { _, _, _ -> throw cancel }

    private fun visitorBody(): FetchResponse =
        FetchResponse(200, """{"responseContext":{"visitorData":"visitor-test"}}""")

    private fun saavnTrack(saavnId: String = "9"): Track = Track(
        id = "saavn-$saavnId",
        title = "T",
        artist = "A",
        artwork = "",
        duration = 0.0,
        source = TrackSource.SAAVN,
        saavnId = saavnId,
    )

    // ── Artists ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("#8: artist search/photo/deep-scan/autocomplete rethrow cancellation and never poison caches")
    fun artistsRethrowCancellation() = runBlocking {
        NetworkRuntime.fetchImpl = throwingFetch()
        expectCancellation { searchSaavnArtists("anything") }
        expectCancellation { getArtistPhoto("cancel-artist-id") }
        expectCancellation { lookupArtistPhoto("Zz Cancel Deep Artist") }

        // Cancellation must not have cached an empty photo for the artist id.
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ ->
            FetchResponse(
                200,
                """{"image":"https://c.saavncdn.com/artists/Test_150x150.jpg"}""",
            )
        }
        val photo = getArtistPhoto("cancel-artist-id")
        assertEquals("https://c.saavncdn.com/artists/Test_500x500.jpg", photo)

        // deepScan succeeds (empty), then autocomplete cancels; nothing cached.
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            when (queryParams(url)["__call"]) {
                "autocomplete.get" -> throw cancel
                else -> FetchResponse(200, """{"results":[]}""")
            }
        }
        expectCancellation { lookupArtistPhoto("Zz Cancel Auto Artist") }

        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            when (queryParams(url)["__call"]) {
                "autocomplete.get" -> FetchResponse(
                    200,
                    """{"artists":{"data":[{"title":"Zz Cancel Auto Artist",
                        "image":"https://c.saavncdn.com/artists/Auto_150x150.jpg"}]}}""",
                )
                else -> FetchResponse(200, """{"results":[]}""")
            }
        }
        assertEquals(
            "https://c.saavncdn.com/artists/Auto_500x500.jpg",
            lookupArtistPhoto("Zz Cancel Auto Artist"),
        )
    }

    // ── Saavn ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("#8: Saavn refreshStreamUrl/getArtistCatalog/getTrending/getSongById rethrow cancellation")
    fun saavnCatalogRethrowsCancellation() = runBlocking {
        NetworkRuntime.fetchImpl = throwingFetch()
        expectCancellation { refreshStreamUrl(saavnTrack()) }
        expectCancellation { getArtistCatalog("Cancel Artist") }
        expectCancellation { getTrending() }
        expectCancellation { getSongById("song-1") }
    }

    @Test
    @DisplayName("#8: Saavn artist catalog expand rethrows cancellation and retries unlatched")
    fun saavnArtistExpandRethrowsAndStaysRetryable() = runBlocking {
        var playlistCancel = true
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            val call = queryParams(url)["__call"] ?: ""
            when (call) {
                "search.getResults" -> FetchResponse(
                    200,
                    saavnResultsBody(
                        saavnSongJson("1", "One", "Cancel Artist", artistId = "aid-cancel"),
                        saavnSongJson("2", "Two", "Cancel Artist", artistId = "aid-cancel"),
                    ),
                )
                "artist.getArtistPageDetails" -> FetchResponse(
                    200,
                    """{"topSongs":[${saavnSongJson("3", "Three", "Cancel Artist")}],
                        "topAlbums":[],
                        "dedicated_artist_playlist":[{"id":"ded-1"}]}""",
                )
                "playlist.getDetails" -> {
                    if (playlistCancel) throw cancel
                    FetchResponse(
                        200,
                        """{"list":[
                            ${saavnSongJson("10", "Ten", "Cancel Artist")},
                            ${saavnSongJson("11", "Eleven", "Cancel Artist")},
                            ${saavnSongJson("12", "Twelve", "Cancel Artist")},
                            ${saavnSongJson("13", "Thirteen", "Cancel Artist")}
                        ]}""",
                    )
                }
                else -> FetchResponse(200, "{}")
            }
        }

        val catalog = getArtistCatalog("Cancel Artist")
        expectCancellation {
            val expanded = catalog.expand()
            assertEquals(0, expanded.size, "cancelled expand must not return partial rows")
        }
        playlistCancel = false
        val expanded = catalog.expand()
        assertTrue(expanded.any { it.id == "saavn-10" }, "retry should expand after cancellation: $expanded")
    }

    @Test
    @DisplayName("#8: Saavn getTrending rethrows cancellation on charts and chart-track fetch")
    fun saavnTrendingRethrowsCancellation() = runBlocking {
        NetworkRuntime.fetchImpl = throwingFetch()
        expectCancellation { getTrending() }

        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            when (queryParams(url)["__call"]) {
                "content.getCharts" -> FetchResponse(
                    200,
                    """[{"id":"c1","title":"Chart","image":"","more_info":{"firstname":"Editorial"}}]""",
                )
                "playlist.getDetails" -> throw cancel
                else -> FetchResponse(200, "{}")
            }
        }
        expectCancellation { getTrending() }
    }

    // ── YouTube ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("#8: YouTube po-token player mint cancellation propagates out of innertube")
    fun youtubePoTokenMintRethrowsCancellation() = runBlocking {
        setPoTokenProvider {
            YtPoTokenPair(
                visitorData = "visitor-po",
                webPot = "0123456789abcdef",
                mintPlayerPot = { throw CancellationException("mint-cancel") },
            )
        }
        NetworkRuntime.fetchImpl = FetchFn { url, init, _ ->
            when {
                url.contains("/visitor_id") -> visitorBody()
                init.body?.contains("\"clientName\":\"WEB_REMIX\"") == true ->
                    FetchResponse(200, """{"playabilityStatus":{"status":"OK"}}""")
                else -> FetchResponse(
                    200,
                    """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in"}}""",
                )
            }
        }
        expectCancellation { ytResolveStream("vid12345678") }
    }

    @Test
    @DisplayName("#8: YouTube ytSearchMusic rethrows cancellation from chip refetch")
    fun youtubeSearchChipRefetchRethrowsCancellation() = runBlocking {
        val generalBody = ytShelfBody(
            listOf(ytRowJson("vid00000001", "Tum Hi Ho", "Song • Arijit Singh • 3:45")),
        ).dropLast(1) + ""","chipCloudRenderer":{"chips":[{
            "chipCloudChipRenderer":{
                "text":{"runs":[{"text":"Songs"}]},
                "navigationEndpoint":{"searchEndpoint":{"params":"CHIP_PARAMS_X"}}
            }
        }]}}"""
        NetworkRuntime.fetchImpl = FetchFn { url, init, _ ->
            when {
                url.contains("/visitor_id") -> visitorBody()
                init.body?.contains("CHIP_PARAMS_X") == true -> throw cancel
                init.body?.contains(SONGS_FILTER_PARAMS) == true -> FetchResponse(500, "nope")
                url.contains("/search") -> FetchResponse(200, generalBody)
                else -> FetchResponse(200, "{}")
            }
        }
        expectCancellation { ytSearchMusic("tum hi ho") }
    }

    @Test
    @DisplayName("#8: YouTube ytResolveStream refresh/probe paths rethrow cancellation")
    fun youtubeResolveRethrowsCancellation() = runBlocking {
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            when {
                url.contains("/visitor_id") -> visitorBody()
                url.contains("/player") -> throw cancel
                else -> throw cancel
            }
        }
        expectCancellation { ytResolveStream("vid12345678") }
        expectCancellation { ytRefreshStream(Track(id = "yt-vid12345678", title = "T", artist = "A", artwork = "", duration = 0.0, source = TrackSource.YOUTUBE, youtubeId = "vid12345678")) }
        expectCancellation { ytStreamUrlForTrack(Track(id = "yt-vid12345678", title = "T", artist = "A", artwork = "", duration = 0.0, source = TrackSource.YOUTUBE, youtubeId = "vid12345678")) }
    }

    private fun cipherPlayerBody(): String =
        """{"playabilityStatus":{"status":"OK"},
            "streamingData":{"adaptiveFormats":[{
                "mimeType":"audio/mp4;codecs=mp4a.40.2","itag":140,"bitrate":128000,
                "signatureCipher":"s=abc&sp=sig&url=https%3A%2F%2Fexample.com%2Fa"}]},
            "assets":{"js":"/s/player.js"}}"""

    @Test
    @DisplayName("#8: YouTube cipher cache load and decipher fetch rethrow cancellation")
    fun youtubeCipherPathsRethrowCancellation() = runBlocking {
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            when {
                url.contains("/visitor_id") -> visitorBody()
                url.contains("/player") -> FetchResponse(200, cipherPlayerBody())
                else -> FetchResponse(200, "{}")
            }
        }
        NetworkRuntime.cipherCacheDeps = object : CipherCacheDeps {
            override suspend fun getRaw(key: String): String? = throw cancel
            override suspend fun setRaw(key: String, value: String) = Unit
            override fun now(): Long = 1_000L
        }
        expectCancellation { ytResolveStream("cipherVid01") }

        // Without a cache hit, the JS fetch cancellation must propagate rather
        // than fall back to the undeciphered formats list.
        NetworkRuntime.cipherCacheDeps = null
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            when {
                url.contains("/visitor_id") -> visitorBody()
                url.contains("/s/player.js") -> throw cancel
                url.contains("/player") -> FetchResponse(200, cipherPlayerBody())
                else -> FetchResponse(200, "{}")
            }
        }
        expectCancellation { ytResolveStream("cipherVid02") }
    }

    @Test
    @DisplayName("#8: loadCipherCache rethrows cancellation from deps.getRaw")
    fun cipherCacheLoadRethrowsCancellation() = runBlocking {
        val deps = object : CipherCacheDeps {
            override suspend fun getRaw(key: String): String? = throw cancel
            override suspend fun setRaw(key: String, value: String) = Unit
            override fun now(): Long = 1_000L
        }
        expectCancellation { loadCipherCache(deps, "/s/player.js") }
    }

    // ── Music legacy aggregator ─────────────────────────────────────────

    private class CancelLearnDeps(var mode: String = "kvGet") : EngineDeps {
        override suspend fun kvGet(key: String): JsonElement? {
            if (mode == "kvGet") throw CancellationException("kvGet-cancel")
            return null
        }

        override suspend fun kvSet(key: String, value: JsonElement) {
            if (mode == "kvSet") throw CancellationException("kvSet-cancel")
        }

        override suspend fun eventsSince(ts: Long): List<SearchEvent> {
            if (mode == "eventsSince") throw CancellationException("eventsSince-cancel")
            return emptyList()
        }

        override fun disabled(): Boolean = false

        override fun artistAffinity(artist: String): Double {
            if (mode == "affinity") throw CancellationException("affinity-cancel")
            return 0.0
        }

        override fun mutedArtists(): Set<String> {
            if (mode == "muted") throw CancellationException("muted-cancel")
            return emptySet()
        }
    }

    private fun emptyRouterFetch(): FetchFn = FetchFn { url, _, _ ->
        when {
            url.contains("search.getResults") -> FetchResponse(200, saavnResultsBody())
            url.contains("itunes.apple.com") -> FetchResponse(200, """{"results":[]}""")
            url.contains("lrclib.net") -> FetchResponse(200, "[]")
            url.contains("autocomplete") -> FetchResponse(200, """{"songs":{"data":[]}}""")
            else -> FetchResponse(200, "{}")
        }
    }

    @Test
    @DisplayName("#8: Music recall/engagement/learning reads rethrow cancellation")
    fun musicLearningRethrowsCancellation() = runBlocking {
        val deps = CancelLearnDeps("kvGet")
        expectCancellation { recallResolve(deps, "query") }
        deps.mode = "eventsSince"
        expectCancellation { engagementForQuery(deps, "query", 1000L) }
        deps.mode = "kvSet"
        expectCancellation {
            rememberResolve(
                deps,
                "query",
                Track(id = "t1", title = "T", artist = "A", artwork = "", duration = 0.0, source = TrackSource.SAAVN),
            )
        }
    }

    @Test
    @DisplayName("#8: searchMusicV2 rethrows cancellation from deps and retrieval awaits")
    fun musicSearchV2RethrowsCancellation() = runBlocking {
        NetworkRuntime.fetchImpl = emptyRouterFetch()
        for (mode in listOf("eventsSince", "muted")) {
            clearSearchCaches()
            expectCancellation {
                searchMusicV2("hello world", SearchV2Options(deps = CancelLearnDeps(mode)))
            }
        }
        clearSearchCaches()
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            when {
                url.contains("search.getResults") -> FetchResponse(
                    200,
                    saavnResultsBody(saavnSongJson("1", "Hello World", "Artist", playCount = 100_000L)),
                )
                url.contains("itunes.apple.com") -> FetchResponse(200, """{"results":[]}""")
                else -> FetchResponse(200, "{}")
            }
        }
        expectCancellation {
            searchMusicV2("hello world", SearchV2Options(deps = CancelLearnDeps("affinity")))
        }

        clearSearchCaches()
        NetworkRuntime.fetchImpl = throwingFetch()
        expectCancellation { searchMusicV2("hello world") }
        expectCancellation { searchMusic("hello world") }
    }

    @Test
    @DisplayName("#8: searchMusicV2 in-flight waiter rethrows cancellation")
    fun musicSearchV2InFlightRethrowsCancellation() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger(0)
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ ->
            calls.incrementAndGet()
            started.complete(Unit)
            release.await()
            throw cancel
        }
        val first = async { expectCancellation { searchMusicV2("same in flight query") } }
        withTimeout(5_000L) { started.await() }
        delay(100L)
        val beforeSecond = calls.get()
        val second = async { expectCancellation { searchMusicV2("same in flight query") } }
        delay(100L)
        assertEquals(beforeSecond, calls.get(), "second caller should await the in-flight retrieval")
        release.complete(Unit)
        withTimeout(5_000L) {
            first.await()
            second.await()
        }
    }

    @Test
    @DisplayName("#8: runRescueLadder rungs rethrow cancellation instead of climbing")
    fun rescueLadderRethrowsCancellation() = runBlocking {
        val fixed = 1_000_000L
        NetworkRuntime.now = { fixed }
        registerArtistLexicon(listOf("atif aslam"))
        val plan = planSearch("tu chaiye of atif aslam")

        // rungYoutube: session succeeds, search fetch cancels.
        resetYtKillSwitch()
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            when {
                url.contains("/visitor_id") -> visitorBody()
                url.contains("/search") -> throw cancel
                else -> throw cancel
            }
        }
        expectCancellation { runRescueLadder(plan, deadlineOverride = fixed + 60_000L) }

        // rungItunes: YouTube soft-disabled, iTunes fetch cancels.
        resetYtKillSwitch()
        noteYtFailure(fixed)
        noteYtFailure(fixed)
        noteYtFailure(fixed)
        assertFalse(ytAvailable(fixed))
        NetworkRuntime.fetchImpl = throwingFetch()
        expectCancellation { runRescueLadder(plan, deadlineOverride = fixed + 60_000L) }

        // rungVariant: iTunes empty, Saavn variant fetch cancels.
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            when {
                url.contains("itunes.apple.com") -> FetchResponse(200, """{"results":[]}""")
                else -> throw cancel
            }
        }
        expectCancellation { runRescueLadder(plan, deadlineOverride = fixed + 60_000L) }

        // rungAlbum: no variants in title, iTunes/variant empty, album details cancel.
        val albumPlan = planSearch("tum hi ho")
        assertTrue(albumPlan.variants.isEmpty(), "expected no title variants")
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            when {
                url.contains("itunes.apple.com") -> FetchResponse(200, """{"results":[]}""")
                url.contains("search.getAlbumResults") -> FetchResponse(
                    200,
                    """{"results":[{"id":"alb-1","title":"Album","music":""}]}""",
                )
                else -> throw cancel
            }
        }
        expectCancellation { runRescueLadder(albumPlan, deadlineOverride = fixed + 60_000L) }
    }
}
