package com.tsf.music.core.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * P1 #54 locks for the network module's copy of the S1 retrieve pipeline
 * (`Music.kt`): concurrent cold callers must share one probe fan-out and the
 * fan-out itself must be parallel (wall time = max probe, not sum).
 */
class MusicRetrieveConcurrencyTest {

    @BeforeEach
    fun setUp() {
        clearSearchCaches()
        NetworkRuntime.resetForTests()
        resetSaavnMemosForTests()
        registerArtistLexicon(ARTIST_SEEDS.map { it.name } + listOf("Arijit Singh"))
        registerVibeVocab(emptyList())
    }

    @AfterEach
    fun tearDown() {
        clearSearchCaches()
        NetworkRuntime.resetForTests()
        resetSaavnMemosForTests()
        registerArtistLexicon(ARTIST_SEEDS.map { it.name })
        registerVibeVocab(emptyList())
    }

    private fun bigSaavnBody(prefix: String, count: Int = 8): String {
        val rows = Array(count) { i ->
            saavnSongJson(
                "$prefix$i",
                "Tum Hi Ho $i",
                "Arijit Singh",
                playCount = 1_000_000L - i,
                has320 = true,
            )
        }
        return saavnResultsBody(*rows)
    }

    @Test
    @DisplayName("#54: probes run concurrently — wall-time = max probe, never the sum")
    fun p1_54ProbesRunInParallel() = runBlocking {
        val secondStarted = CompletableDeferred<Unit>()
        val firstReturned = AtomicBoolean(false)
        val secondSawFirstPending = AtomicBoolean(false)
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            when {
                url.contains("search.getResults") -> {
                    val q = queryParams(url)["q"] ?: ""
                    if (q == "arijit singh songs") {
                        // If probes are serialized, this wait times out before
                        // the second probe is ever launched.
                        withTimeoutOrNull(1_500) { secondStarted.await() }
                        firstReturned.set(true)
                        FetchResponse(200, bigSaavnBody("p1-"))
                    } else if (q == "arijit singh") {
                        secondSawFirstPending.set(!firstReturned.get())
                        secondStarted.complete(Unit)
                        FetchResponse(200, bigSaavnBody("p2-"))
                    } else {
                        FetchResponse(200, saavnResultsBody())
                    }
                }
                url.contains("autocomplete.get") -> FetchResponse(200, """{"data":{}}""")
                url.contains("itunes.apple.com") -> FetchResponse(200, """{"results":[]}""")
                else -> FetchResponse(200, "{}")
            }
        }
        val res = withTimeout(5_000) { searchMusicV2("arijit singh") }
        assertTrue(secondStarted.isCompleted, "second probe never started: ${res.probes}")
        assertTrue(
            secondSawFirstPending.get(),
            "second probe started only after the first probe returned (serial fan-out)",
        )
    }

    @Test
    @DisplayName("#54: concurrent cold searchMusicV2 calls share a single probe fan-out (no duplicated Saavn probes)")
    fun p1_54ConcurrentColdCallsShareSingleFlight() = runBlocking {
        repeat(12) { round ->
            clearSearchCaches()
            val searchCalls = AtomicInteger(0)
            val autocompleteCalls = AtomicInteger(0)
            val gate = CompletableDeferred<Unit>()
            NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
                when {
                    url.contains("search.getResults") -> {
                        searchCalls.incrementAndGet()
                        gate.await()
                        FetchResponse(200, bigSaavnBody("r$round-"))
                    }
                    url.contains("autocomplete.get") -> {
                        autocompleteCalls.incrementAndGet()
                        FetchResponse(200, """{"data":{}}""")
                    }
                    url.contains("itunes.apple.com") -> FetchResponse(200, """{"results":[]}""")
                    else -> FetchResponse(200, "{}")
                }
            }
            val start = CompletableDeferred<Unit>()
            val jobs = (0 until 16).map {
                async(Dispatchers.Default) {
                    start.await()
                    searchMusicV2("arijit singh")
                }
            }
            start.complete(Unit)
            withTimeout(5_000) {
                while (searchCalls.get() < 2) delay(5)
            }
            // Give any broken race a chance to launch duplicate probes before
            // releasing the gate.
            delay(25)
            gate.complete(Unit)
            val results = jobs.map { it.await() }
            assertEquals(
                2, searchCalls.get(),
                "round $round: concurrent cold searchMusicV2 duplicated the search fan-out",
            )
            assertEquals(
                1, autocompleteCalls.get(),
                "round $round: concurrent cold searchMusicV2 duplicated autocomplete",
            )
            assertTrue(results.all { it.tracks.size >= 8 }, "round $round: every caller must see the shared result")
        }
    }

    @Test
    @DisplayName("#54: in-flight slot clears after settle so a later call can fan out fresh")
    fun p1_54InFlightSlotClearsOnSettle() = runBlocking {
        val searchCalls = AtomicInteger(0)
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            when {
                url.contains("search.getResults") -> {
                    searchCalls.incrementAndGet()
                    FetchResponse(200, bigSaavnBody("s-"))
                }
                url.contains("autocomplete.get") -> FetchResponse(200, """{"data":{}}""")
                url.contains("itunes.apple.com") -> FetchResponse(200, """{"results":[]}""")
                else -> FetchResponse(200, "{}")
            }
        }
        val first = searchMusicV2("arijit singh")
        assertTrue(first.tracks.isNotEmpty())
        assertEquals(2, searchCalls.get())
        // A later call is served by the result cache (zero fetches).
        val second = searchMusicV2("arijit singh")
        assertEquals(2, searchCalls.get())
        assertEquals(first.tracks.map { it.id }, second.tracks.map { it.id })
        // Evict the result cache; the in-flight map must be empty so a new
        // fan-out starts instead of hanging or reusing an old deferred.
        clearSearchCaches()
        val third = withTimeout(5_000) { searchMusicV2("arijit singh") }
        assertTrue(third.tracks.isNotEmpty())
        assertTrue(searchCalls.get() > 2, "cleared cache must trigger a fresh fan-out")
        assertFalse(third.probes.isEmpty(), "fresh generation must carry probes")
    }
}
