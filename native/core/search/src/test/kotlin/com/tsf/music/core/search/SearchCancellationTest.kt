package com.tsf.music.core.search

import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.FetchResponse
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.core.network.clearLrclibCachesForTests
import com.tsf.music.core.network.clearYtCaches
import com.tsf.music.core.network.resetYtKillSwitch
import com.tsf.music.core.network.resetYtSession
import com.tsf.music.core.network.setYtFetch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * P1 #8 — search-side suspend fallbacks must rethrow CancellationException
 * instead of degrading to empty; the locks inject real cancellation at every
 * public seam (LearnDeps, EngineDeps, prefetch engine, rescue fetch, lyrics clock).
 */
class SearchCancellationTest {
    private val visitorBody = """{"responseContext":{"visitorData":"visitor-test"}}"""

    @BeforeEach
    fun setUp() {
        NetworkRuntime.resetForTests()
        setYtFetch(null)
        resetYtKillSwitch()
        resetYtSession()
        clearYtCaches()
        clearLrclibCachesForTests()
        clearSearchCaches()
        setSearchEngineForTests(null)
        registerArtistLexicon(listOf("arijit singh", "atif aslam", "pritam"))
        registerVibeVocab(listOf("sad", "chill", "happy"))
        registerLyricMarkers(listOf("lyrics", "bol", "lyric", "lines", "line", "song with"))
        buildLexicon(emptyList())
        runBlocking { initSearchEngine() }
    }

    @AfterEach
    fun tearDown() {
        setSearchEngineForTests(null)
        cancelPrefetch()
        resetSearchEngineInitForTests()
        setYtFetch(null)
        resetYtSession()
        clearYtCaches()
        clearLrclibCachesForTests()
        clearSearchCaches()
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

    private class ThrowDeps(var throwOn: String? = null) : EngineDeps {
        override suspend fun <T> kvGet(key: String): T? {
            if (throwOn == "kvGet") throw CancellationException("kvGet-cancel")
            return null
        }

        override suspend fun kvSet(key: String, value: Any?) {
            if (throwOn == "kvSet") throw CancellationException("kvSet-cancel")
        }

        override suspend fun eventsSince(ts: Long): List<LearnEvent> {
            if (throwOn == "eventsSince") throw CancellationException("eventsSince-cancel")
            return emptyList()
        }

        override fun disabled(): Boolean = false

        override fun artistAffinity(artist: String): Double {
            if (throwOn == "affinity") throw CancellationException("affinity-cancel")
            return 0.0
        }

        override fun mutedArtists(): Set<String> {
            if (throwOn == "muted") throw CancellationException("muted-cancel")
            return emptySet()
        }
    }

    private fun track(id: String, title: String = "Song $id", artist: String = "Arijit Singh"): Track = Track(
        id = id,
        title = title,
        artist = artist,
        artwork = "",
        duration = 200.0,
        source = TrackSource.SAAVN,
        album = "$artist Album",
        language = "hindi",
        year = 2024,
    )

    private fun emptyFetch(): FetchFn = FetchFn { url, _, _ ->
        when {
            url.contains("search.getResults") -> FetchResponse(200, """{"results":[]}""")
            url.contains("itunes.apple.com") -> FetchResponse(200, """{"results":[]}""")
            url.contains("lrclib.net") -> FetchResponse(200, "[]")
            url.contains("/visitor_id") -> FetchResponse(200, visitorBody)
            else -> FetchResponse(200, "{}")
        }
    }

    @Test
    @DisplayName("#8: Learn helpers rethrow CancellationException from kvGet/kvSet/eventsSince")
    fun learnRethrowsCancellation() = runBlocking {
        val deps = ThrowDeps("kvGet")
        expectCancellation { rememberResolve(deps, "normalized query", track("a")) }
        expectCancellation { recallResolve(deps, "normalized query") }

        deps.throwOn = "kvSet"
        expectCancellation { rememberResolve(deps, "normalized query", track("a")) }

        deps.throwOn = "eventsSince"
        expectCancellation { engagementForQuery(deps, "normalized query", NetworkRuntime.nowMs()) }
    }

    @Test
    @DisplayName("#8: initSearchEngine rethrows CancellationException from snapshot kvGet")
    fun engineInitRethrowsCancellation() = runBlocking {
        resetSearchEngineInitForTests()
        try {
            expectCancellation { initSearchEngine(ThrowDeps("kvGet")) }
        } finally {
            resetSearchEngineInitForTests()
            initSearchEngine()
        }
    }

    @Test
    @DisplayName("#8: searchMusicV2 rethrows CancellationException from learning reads (engagement/muted/recall)")
    fun engineLearningRethrowsCancellation() = runBlocking {
        NetworkRuntime.fetchImpl = emptyFetch()
        for (mode in listOf("eventsSince", "muted", "kvGet")) {
            clearSearchCaches()
            expectCancellation {
                searchMusicV2("arijit singh", SearchV2Options(deps = ThrowDeps(mode)))
            }
        }
    }

    @Test
    @DisplayName("#8: searchMusicV2 rethrows CancellationException from artistAffinity")
    fun engineAffinityRethrowsCancellation() = runBlocking {
        val body = """{"results":[${saavnSongJson(
            "th1", "Tum Hi Ho", "Arijit Singh",
            playCount = 395_133_440L, has320 = true, year = "2013",
        )}]}"""
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            when {
                url.contains("search.getResults") -> FetchResponse(200, body)
                url.contains("itunes.apple.com") -> FetchResponse(200, """{"results":[]}""")
                url.contains("lrclib.net") -> FetchResponse(200, "[]")
                else -> FetchResponse(200, "{}")
            }
        }
        expectCancellation {
            searchMusicV2("arijit singh", SearchV2Options(deps = ThrowDeps("affinity")))
        }
    }

    @Test
    @DisplayName("#8: persistLexicon rethrows CancellationException (never reported as best-effort failure)")
    fun enginePersistLexiconRethrowsCancellation() = runBlocking {
        NetworkRuntime.fetchImpl = emptyFetch()
        val stages = Collections.synchronizedList(ArrayList<String>())
        NetworkRuntime.onBestEffortFailure = { stage, _ -> stages.add(stage) }
        val writes = AtomicInteger(0)
        val deps = object : EngineDeps {
            override suspend fun <T> kvGet(key: String): T? = null
            override suspend fun kvSet(key: String, value: Any?) {
                writes.incrementAndGet()
                throw CancellationException("persist-cancel")
            }
            override suspend fun eventsSince(ts: Long): List<LearnEvent> = emptyList()
            override fun disabled(): Boolean = false
        }
        assertNotNull(searchMusicV2("arijit singh", SearchV2Options(deps = deps)))
        val deadline = System.nanoTime() + 2_000_000_000L
        while (writes.get() == 0 && System.nanoTime() < deadline) Thread.sleep(5)
        assertTrue(writes.get() >= 1, "persistLexicon must have attempted kvSet")
        assertFalse(
            stages.contains("search.engine.persistLexicon"),
            "CancellationException must not be logged as best-effort failure: $stages",
        )
    }

    @Test
    @DisplayName("#8: prefetch rethrows CancellationException instead of reporting a best-effort failure")
    fun prefetchRethrowsCancellation() = runBlocking {
        val stages = Collections.synchronizedList(ArrayList<String>())
        NetworkRuntime.onBestEffortFailure = { stage, _ -> stages.add(stage) }
        val calls = AtomicInteger(0)
        setSearchEngineForTests { _, _ ->
            calls.incrementAndGet()
            throw CancellationException("prefetch-cancel")
        }
        try {
            prefetchSearch("cancelled prefetch query")
            val deadline = System.nanoTime() + 2_000_000_000L
            while ((calls.get() == 0 || prefetchInFlight()) && System.nanoTime() < deadline) Thread.sleep(5)
            assertTrue(calls.get() >= 1, "injected engine must have been invoked")
            assertFalse(prefetchInFlight())
            assertFalse(
                stages.contains("search.prefetch"),
                "CancellationException must not be recorded as best-effort failure: $stages",
            )
        } finally {
            cancelPrefetch()
            setSearchEngineForTests(null)
        }
    }

    @Test
    @DisplayName("#8: runRescueLadder rethrows CancellationException from YouTube, iTunes, variant and album rungs")
    fun rescueRethrowsCancellation() = runBlocking {
        val plan = planSearch("tu chaiye of atif aslam")
        assertEquals("artist_title", plan.kind)
        fun seenUrls(): MutableList<String> = Collections.synchronizedList(ArrayList())

        // Rung 0 — visitor succeeds, then YouTube search probe cancellation.
        val r0 = seenUrls()
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            r0.add(url)
            when {
                url.contains("/visitor_id") -> FetchResponse(200, visitorBody)
                url.contains("youtube") -> throw CancellationException("yt-cancel")
                else -> FetchResponse(200, "{}")
            }
        }
        expectCancellation { runRescueLadder(plan) }
        assertTrue(r0.any { it.contains("/visitor_id") }, "rung 0 did not acquire visitor: $r0")
        assertTrue(r0.any { it.contains("youtube") && !it.contains("/visitor_id") }, "rung 0 did not fire YouTube search: $r0")

        // Rung 1 — YouTube empty then iTunes cancellation.
        resetYtSession()
        clearYtCaches()
        val r1 = seenUrls()
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            r1.add(url)
            when {
                url.contains("/visitor_id") -> FetchResponse(200, visitorBody)
                url.contains("youtube") -> FetchResponse(200, """{"contents":{}}""")
                url.contains("itunes.apple.com") -> throw CancellationException("itunes-cancel")
                url.contains("lrclib.net") -> FetchResponse(200, "[]")
                else -> FetchResponse(200, "{}")
            }
        }
        expectCancellation { runRescueLadder(plan) }
        assertTrue(r1.any { it.contains("youtube") && !it.contains("/visitor_id") }, "rung 1 missed YouTube: $r1")
        assertTrue(r1.any { it.contains("itunes.apple.com") }, "rung 1 did not fire iTunes search: $r1")

        // Rung 2 — YouTube/iTunes empty then JioSaavn variant cancellation.
        resetYtSession()
        clearYtCaches()
        val r2 = seenUrls()
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            r2.add(url)
            when {
                url.contains("/visitor_id") -> FetchResponse(200, visitorBody)
                url.contains("youtube") -> FetchResponse(200, """{"contents":{}}""")
                url.contains("itunes.apple.com") -> FetchResponse(200, """{"results":[]}""")
                url.contains("search.getResults") -> throw CancellationException("variant-cancel")
                url.contains("search.getAlbumResults") -> FetchResponse(200, """{"results":[]}""")
                url.contains("lrclib.net") -> FetchResponse(200, "[]")
                else -> FetchResponse(200, "{}")
            }
        }
        expectCancellation { runRescueLadder(plan) }
        assertTrue(r2.any { it.contains("search.getResults") }, "rung 2 did not fire variant search: $r2")
        assertTrue(r2.none { it.contains("search.getAlbumResults") }, "rung 2 cancellation leaked to album rung: $r2")

        // Rung 3 — album search cancellation.
        resetYtSession()
        clearYtCaches()
        val r3 = seenUrls()
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            r3.add(url)
            when {
                url.contains("/visitor_id") -> FetchResponse(200, visitorBody)
                url.contains("youtube") -> FetchResponse(200, """{"contents":{}}""")
                url.contains("itunes.apple.com") -> FetchResponse(200, """{"results":[]}""")
                url.contains("search.getResults") -> FetchResponse(200, """{"results":[]}""")
                url.contains("search.getAlbumResults") -> throw CancellationException("album-cancel")
                url.contains("lrclib.net") -> FetchResponse(200, "[]")
                else -> FetchResponse(200, "{}")
            }
        }
        expectCancellation { runRescueLadder(plan) }
        assertTrue(r3.any { it.contains("search.getResults") }, "rung 3 missed variant search: $r3")
        assertTrue(r3.any { it.contains("search.getAlbumResults") }, "rung 3 did not fire album search: $r3")
    }

    @Test
    @DisplayName("#8: verifyLyrics rethrows CancellationException from fetchPlainLyrics")
    fun verifyLyricsRethrowsCancellation() = runBlocking {
        val plan = planSearch("hum tere bin ab reh nahi sakte")
        assertEquals("lyric_fragment", plan.kind)
        clearLrclibCachesForTests()
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ ->
            throw CancellationException("lyrics-fetch-cancel")
        }
        val row = Candidate(track("saavn-1", "Tum Hi Ho", "Arijit Singh"), 0, "p1")
        expectCancellation { verifyLyrics(plan, listOf(row)) }
    }
}
