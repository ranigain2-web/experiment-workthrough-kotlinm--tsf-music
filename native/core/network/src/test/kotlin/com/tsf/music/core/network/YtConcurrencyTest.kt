package com.tsf.music.core.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * P1 #36 — YouTube stream resolution is called from a 4-worker audio pool and
 * concurrent prewarm jobs. The shared stream cache / client health maps must
 * tolerate interleaving without losing resolutions or tripping the kill switch.
 */
class YtConcurrencyTest {
    private val visitorBody = """{"responseContext":{"visitorData":"visitor-test"}}"""

    @BeforeEach
    fun setUp() {
        NetworkRuntime.resetForTests()
        resetYtKillSwitch()
        resetYtSession()
        clearYtCaches()
        setPoTokenProvider(null)
    }

    @AfterEach
    fun tearDown() {
        resetYtKillSwitch()
        resetYtSession()
        clearYtCaches()
        setPoTokenProvider(null)
        setYtFetch(null)
        NetworkRuntime.resetForTests()
    }

    @Test
    @DisplayName("#47: cold concurrent calls send exactly one /visitor_id POST")
    fun coldConcurrentCallsShareOneVisitorSession() = runBlocking {
        NetworkRuntime.now = { 1_700_000_000_000L }
        repeat(30) { round ->
            resetYtSession()
            resetYtKillSwitch()
            clearYtCaches()
            val visitorCalls = AtomicInteger()
            NetworkRuntime.fetchImpl = FetchFn { url, init, _ ->
                when {
                    url.contains("/visitor_id") -> {
                        visitorCalls.incrementAndGet()
                        Thread.yield()
                        FetchResponse(200, visitorBody)
                    }
                    url.contains("/player") -> {
                        val id = videoIdOf(init)
                        FetchResponse(200, ytPlayerBody("OK", audioUrl = "https://media.example/$id.m4a"))
                    }
                    else -> FetchResponse(200, "{}")
                }
            }
            val start = CompletableDeferred<Unit>()
            val outcomes = coroutineScope {
                (0 until 16).map { worker ->
                    async(Dispatchers.Default) {
                        start.await()
                        ytResolveStream("cold-$round-$worker")
                    }
                }.also { start.complete(Unit) }.awaitAll()
            }
            assertEquals(
                1, visitorCalls.get(),
                "round $round: cold concurrent callers duplicated /visitor_id POSTs",
            )
            assertTrue(outcomes.all { it.ok && it.audio != null }, "round $round: resolve failed")
        }
    }

    @Test
    @DisplayName("#36: 16 concurrent workers × 30 ids resolve without loss or kill-switch trip")
    fun concurrentResolveIsThreadSafe() = runBlocking {
        NetworkRuntime.now = { 1_700_000_000_000L }
        NetworkRuntime.fetchImpl = FetchFn { url, init, _ ->
            when {
                url.contains("/visitor_id") -> FetchResponse(200, visitorBody)
                url.contains("/player") -> {
                    val id = videoIdOf(init)
                    FetchResponse(200, ytPlayerBody("OK", audioUrl = "https://media.example/$id.m4a"))
                }
                else -> FetchResponse(200, "{}")
            }
        }

        val failures = Collections.synchronizedList(ArrayList<String>())
        coroutineScope {
            (0 until 16).map { worker ->
                async(Dispatchers.Default) {
                    for (i in 0 until 30) {
                        val id = "conc-$worker-$i"
                        val out = ytResolveStream(id)
                        if (!out.ok || out.audio == null) {
                            failures.add("$id reason=${out.reason}")
                        }
                    }
                }
            }.awaitAll()
        }

        assertTrue(
            failures.isEmpty(),
            "concurrent ytResolveStream lost ${failures.size} resolutions: ${failures.take(5)}",
        )
        assertTrue(ytAvailable(), "concurrent resolutions must not trip the YouTube kill switch")
    }
}
