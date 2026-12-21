package com.tsf.music.core.audio

import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.core.network.imagePrefetchUris
import com.tsf.music.core.network.primeImagePrewarm
import com.tsf.music.core.network.queueFingerprintOf
import com.tsf.music.core.network.resetImagePrewarmForTests
import com.tsf.music.core.network.setImagePrefetcherForTests
import com.tsf.music.core.network.setNetworkKindForTests
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** D32/D33/D34/D43 — stream prewarm, range warm, image prewarm, SaaVN rescue. */
class AudioPrewarmTest {
    @BeforeEach
    fun reset() {
        PrewarmCore.resetForTests()
        SaavnRescueCore.resetForTests()
        resetImagePrewarmForTests()
        NetworkRuntime.dataSaverActive = false
        AudioLog.resetForTests()
    }

    private fun scope() = CoroutineScope(Dispatchers.Unconfined)

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun D32_strategy_gates_and_single_use_ttl_store() {
        val q = (0..5).map { audioTrack("t$it") }
        assertEquals(listOf("t2", "t3"), PrewarmCore.prewarmStrategy(q, 1, false, "wifi"))
        assertTrue(PrewarmCore.prewarmStrategy(q, 1, false, "none").isEmpty())
        assertTrue(PrewarmCore.prewarmStrategy(q, 1, true, "cellular").isEmpty())
        assertTrue(PrewarmCore.prewarmStrategy(q, 1, true, "unknown").isEmpty())

        assertTrue(PrewarmCore.needsPrewarm(audioTrack("yt", source = TrackSource.YOUTUBE)))
        assertFalse(PrewarmCore.needsPrewarm(audioTrack("dl", localUri = "file:///dl.m4a")))

        var resolverCalls = 0
        PrewarmCore.setPrewarmResolverForTests { t ->
            resolverCalls += 1
            PrewarmResult("https://warm/${t.id}")
        }
        PrewarmCore.setRangeFetcherForTests { _, _ -> }
        PrewarmCore.setPrewarmScopeForTests(scope())
        val now = 1_000_000L
        PrewarmCore.primePrewarm(q, 0, now = now, dataSaver = false, networkType = "wifi")
        assertEquals(2, resolverCalls) // ahead 2 rows both need a stream resolve
        assertEquals(2, PrewarmCore.prewarmSize())
        PrewarmCore.primePrewarm(q, 0, now = now, dataSaver = false, networkType = "wifi")
        assertEquals(2, resolverCalls) // same active id never re-resolves
        val deferred = PrewarmCore.takePrewarmed("t1", now)
        assertNotNull(deferred)
        assertEquals("https://warm/t1", deferred!!.getCompleted()?.url)
        assertNull(PrewarmCore.takePrewarmed("t1", now)) // single-use
        PrewarmCore.primePrewarm(q, 0, now = now, dataSaver = false, networkType = "wifi")
        // primedForId still t0; explicit reset makes a fresh prime possible
        PrewarmCore.resetPrewarm()
        PrewarmCore.primePrewarm(q, 0, now = now, dataSaver = false, networkType = "wifi")
        assertNull(PrewarmCore.takePrewarmed("t1", now + PrewarmConfig.TTL_MS + 1)) // TTL expiry
    }

    @Test
    fun D32_lru_cap_never_grows_past_five() {
        PrewarmCore.setPrewarmResolverForTests { PrewarmResult("https://warm/${it.id}") }
        PrewarmCore.setRangeFetcherForTests { _, _ -> }
        PrewarmCore.setPrewarmScopeForTests(scope())
        val now = 1_000_000L
        for (i in 0..7) {
            val q = listOf(audioTrack("a$i"), audioTrack("b$i"), audioTrack("c$i"))
            PrewarmCore.primePrewarm(q, 0, now = now, dataSaver = false, networkType = "wifi")
            assertTrue(PrewarmCore.prewarmSize() <= PrewarmConfig.CAP)
        }
    }

    @Test
    fun D33_range_warm_one_per_url_per_ttl_wifi_only_capped() {
        val fetched = ArrayList<Pair<String, Int>>()
        PrewarmCore.setRangeFetcherForTests { url, bytes -> fetched.add(url to bytes) }
        PrewarmCore.setPrewarmScopeForTests(scope())
        var now = 1_000L
        assertTrue(PrewarmCore.rangePrewarmUrl("https://cdn/a", false, "wifi", now))
        assertFalse(PrewarmCore.rangePrewarmUrl("https://cdn/a", false, "wifi", now)) // same window
        assertTrue(PrewarmCore.rangePrewarmUrl("https://cdn/a", false, "wifi", now + PrewarmConfig.RANGE_TTL_MS + 1))
        assertFalse(PrewarmCore.rangePrewarmUrl("https://cdn/a", true, "wifi", now + 100_000L))
        assertFalse(PrewarmCore.rangePrewarmUrl("https://cdn/a", false, "cellular", now + 100_000L))
        assertFalse(PrewarmCore.rangePrewarmUrl("https://cdn/a", false, "none", now + 100_000L))
        assertFalse(PrewarmCore.rangePrewarmUrl("", false, "wifi", now))
        assertEquals(2, fetched.size)
        assertTrue(fetched.all { it.second == PrewarmConfig.RANGE_BYTES })
        for (i in 0..10) PrewarmCore.rangePrewarmUrl("https://cdn/$i", false, "wifi", now + 200_000L)
        assertTrue(PrewarmCore.rangeWarmSize() <= PrewarmConfig.RANGE_CAP)
    }

    @Test
    fun D34_image_prewarm_next_five_and_fingerprint_invalidation() {
        val q = (0..7).map { audioTrack("i$it", artwork = "https://art/$it.png") }
        assertEquals(
            (1..5).map { "https://art/$it.png" },
            imagePrefetchUris(q, 0, false, "wifi"),
        )
        assertTrue(imagePrefetchUris(q, 0, false, "none").isEmpty())
        assertTrue(imagePrefetchUris(q, 0, true, "cellular").isEmpty())
        assertNotNull(queueFingerprintOf(q))

        val prefetched = java.util.Collections.synchronizedList(ArrayList<String>())
        setNetworkKindForTests("wifi")
        setImagePrefetcherForTests { uri -> prefetched.add(uri); true }
        primeImagePrewarm(q, 0, now = 1_000L)
        awaitPrefetchCount(prefetched, 5)
        assertEquals((1..5).map { "https://art/$it.png" }, prefetched)
        primeImagePrewarm(q, 0, now = 1_001L)
        Thread.sleep(50)
        assertEquals(5, prefetched.size) // inside TTL + same fingerprint: no re-issue

        // fingerprint is over queue IDs: a real queue change under the same
        // active id invalidates the warmed set.
        val changed = listOf(q[0]) + q.drop(1).map { it.copy(id = "${it.id}-new") }
        primeImagePrewarm(changed, 0, now = 1_002L)
        val deadline = System.nanoTime() + 5_000_000_000L
        while (prefetched.size <= 5 && System.nanoTime() < deadline) Thread.sleep(5)
        assertTrue(prefetched.size > 5) // queue change under same active id invalidates the set
    }

    private fun awaitPrefetchCount(list: MutableList<String>, expected: Int) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (list.size < expected && System.nanoTime() < deadline) Thread.sleep(5)
        assertEquals(expected, list.size)
    }

    @Test
    fun G7_image_prewarm_returns_while_prefetcher_is_blocked() {
        val q = (0..5).map { audioTrack("blk$it", artwork = "https://art/blk$it.png") }
        setNetworkKindForTests("wifi")
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val finished = java.util.concurrent.CountDownLatch(2)
        setImagePrefetcherForTests { _ ->
            entered.countDown()
            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            finished.countDown()
            true
        }
        val startNs = System.nanoTime()
        primeImagePrewarm(q, 0, now = 1_000L)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue(elapsedMs < 1_000L, "primeImagePrewarm blocked caller for ${elapsedMs}ms")
        assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS), "prefetch never started off-thread")
        assertEquals(2L, finished.count) // latch untouched: prefetcher still blocked while caller returned
        release.countDown()
        assertTrue(finished.await(5, java.util.concurrent.TimeUnit.SECONDS), "queued prefetches never drained")
    }

    @Test
    fun G7_prewarm_core_concurrent_range_warm_never_hangs_and_caps() {
        PrewarmCore.setRangeFetcherForTests { _, _ -> }
        PrewarmCore.setPrewarmScopeForTests(scope())
        val threads = 8
        val perThread = 200
        val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)
        val start = java.util.concurrent.CountDownLatch(1)
        val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val accepted = java.util.concurrent.atomic.AtomicInteger()
        val futures = (0 until threads).map { t ->
            pool.submit {
                start.await()
                try {
                    for (i in 0 until perThread) {
                        if (PrewarmCore.rangePrewarmUrl("https://cdn/$t/$i", false, "wifi", 1_000L + i)) {
                            accepted.incrementAndGet()
                        }
                    }
                } catch (th: Throwable) {
                    errors.add(th)
                }
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(20, java.util.concurrent.TimeUnit.SECONDS), "concurrent range prewarm hung")
        futures.forEach { it.get(5, java.util.concurrent.TimeUnit.SECONDS) }
        assertTrue(errors.isEmpty(), "concurrent range prewarm errors: ${errors.take(3)}")
        assertTrue(accepted.get() > 0)
        assertTrue(PrewarmCore.rangeWarmSize() <= PrewarmConfig.RANGE_CAP)

        // Concurrent prime/take stays bounded and race-free.
        PrewarmCore.resetForTests()
        PrewarmCore.setRangeFetcherForTests { _, _ -> }
        PrewarmCore.setPrewarmResolverForTests { PrewarmResult("https://warm/${it.id}") }
        PrewarmCore.setPrewarmScopeForTests(scope())
        val queue = (0..9).map { audioTrack("c$it") }
        val primePool = java.util.concurrent.Executors.newFixedThreadPool(8)
        val primeStart = java.util.concurrent.CountDownLatch(1)
        val primeFutures = (0 until 8).map { t ->
            primePool.submit {
                primeStart.await()
                try {
                    for (i in 0 until 100) {
                        PrewarmCore.primePrewarm(queue, (t + i) % queue.size, now = 2_000L + i, dataSaver = false, networkType = "wifi")
                        assertTrue(PrewarmCore.prewarmSize() <= PrewarmConfig.CAP)
                        PrewarmCore.takePrewarmed("c${(t + i) % 3}", 2_000L + i)
                    }
                } catch (th: Throwable) {
                    errors.add(th)
                }
            }
        }
        primeStart.countDown()
        primePool.shutdown()
        assertTrue(primePool.awaitTermination(20, java.util.concurrent.TimeUnit.SECONDS), "concurrent prime prewarm hung")
        primeFutures.forEach { it.get(5, java.util.concurrent.TimeUnit.SECONDS) }
        assertTrue(errors.isEmpty(), "concurrent prime prewarm errors: ${errors.take(3)}")
        assertTrue(PrewarmCore.prewarmSize() <= PrewarmConfig.CAP)
    }

    @Test
    fun D43_saavn_rescue_one_fetch_negative_cache_and_cap() = runBlocking {
        val yt = audioTrack("yt", source = TrackSource.YOUTUBE)
        assertNull(SaavnRescueCore.saavnRescueId(yt))
        val saavn = audioTrack("saavn-abc", source = TrackSource.SAAVN, saavnId = null)
        assertEquals("abc", SaavnRescueCore.saavnRescueId(saavn))

        var calls = 0
        val fresh = audioTrack("abc", source = TrackSource.SAAVN)
        assertEquals("abc", SaavnRescueCore.resolveSaavnRow(saavn) { calls += 1; fresh }?.id)
        assertEquals(1, calls)

        var failedCalls = 0
        assertNull(SaavnRescueCore.resolveSaavnRow(saavn) { failedCalls += 1; null })
        assertEquals(1, failedCalls)
        assertNull(SaavnRescueCore.resolveSaavnRow(saavn) { failedCalls += 1; fresh })
        assertEquals(1, failedCalls) // negative-cached: no second provider fetch

        SaavnRescueCore.resetForTests()
        for (i in 0 until SaavnRescueCore.FAILED_CAP + 5) {
            val row = audioTrack("saavn-f$i", source = TrackSource.SAAVN, saavnId = null)
            SaavnRescueCore.resolveSaavnRow(row) { null }
        }
        assertEquals(SaavnRescueCore.FAILED_CAP, SaavnRescueCore.failedCount())
    }

    @Test
    fun D43_saavn_rescue_parallel_resolvers_are_thread_safe_and_capped() = runBlocking {
        val workers = 8
        val perWorker = 80
        val failures = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val jobs = (0 until workers).map { w ->
            async(Dispatchers.Default) {
                try {
                    for (i in 0 until perWorker) {
                        val row = audioTrack("saavn-w$w-$i", source = TrackSource.SAAVN, saavnId = null)
                        val resolved = SaavnRescueCore.resolveSaavnRow(row) {
                            yield()
                            null
                        }
                        assertNull(resolved)
                    }
                } catch (t: Throwable) {
                    failures.add(t)
                }
            }
        }
        jobs.forEach { it.await() }
        assertTrue(failures.isEmpty(), "parallel rescue failures: ${failures.take(3)}")
        assertEquals(SaavnRescueCore.FAILED_CAP, SaavnRescueCore.failedCount())

        // Single-threaded FIFO eviction remains exact: only the newest cap
        // entries are negative-cached, the oldest five fall out.
        SaavnRescueCore.resetForTests()
        val overCap = SaavnRescueCore.FAILED_CAP + 5
        for (i in 0 until overCap) {
            val row = audioTrack("saavn-x$i", source = TrackSource.SAAVN, saavnId = null)
            assertNull(SaavnRescueCore.resolveSaavnRow(row) { null })
        }
        assertEquals(SaavnRescueCore.FAILED_CAP, SaavnRescueCore.failedCount())

        var evictedCalls = 0
        val evicted = audioTrack("saavn-x0", source = TrackSource.SAAVN, saavnId = null)
        assertNull(SaavnRescueCore.resolveSaavnRow(evicted) { evictedCalls += 1; null })
        assertEquals(1, evictedCalls)

        var cachedCalls = 0
        val newest = audioTrack("saavn-x${overCap - 1}", source = TrackSource.SAAVN, saavnId = null)
        assertNull(SaavnRescueCore.resolveSaavnRow(newest) { cachedCalls += 1; null })
        assertEquals(0, cachedCalls)
    }
}
