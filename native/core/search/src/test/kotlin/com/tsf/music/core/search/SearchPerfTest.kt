package com.tsf.music.core.search

import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.network.NetworkRuntime
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.math.floor

/**
 * Wave 4 L6 lock tests — C49 search JVM latency budgets, ported from
 * `tests/ai/search_perf.test.ts`:
 *
 *   L1  S0 prepare           p50 <3 ms   p95 <8 ms
 *   L2  lexicon build        <50 ms; snapshot restore <40 ms (2x headroom)
 *   L3  cache-hit retrieve   <15 ms
 *   L4  S2 verify 60 cands   p50 <25 ms  p95 <80 ms
 *   L5  lyric V1 (60 cands)  p50 <10 ms  p95 <25 ms
 *   L6  S3 rank 60 cands     p50 <10 ms  p95 <40 ms
 *
 * Every test prints its measured p50/p95 so regressions are visible.
 */
class SearchPerfTest {
    private val artists = listOf(
        "arijit singh", "shreya ghoshal", "sonu nigam", "kishore kumar",
        "atif aslam", "pritam", "ar rahman", "jubin nautiyal", "badshah",
        "diljit dosanjh", "ap dhillon", "karan aujla",
    )
    private val vibes = listOf(
        "happy", "euphoric", "sad", "melancholic", "romantic", "chill", "party",
        "workout", "focus", "sleep", "angry", "devotional", "hopeful",
        "bollywood", "punjabi", "pop", "rap", "hip-hop", "lofi", "edm",
        "electronic", "rock", "metal", "sufi", "qawwali", "ghazal", "classical",
        "instrumental", "retro", "indie", "kpop", "bhajan",
    )
    private val queries = listOf(
        "tum hi ho",
        "apna bana le arijit singh",
        "hum tere bin ab reh nahi sakte",
        "kun fya kun",
        "sad songs",
        "punjabi gym bangers",
        "अपना बना ले",
        "kesariya brahmastra",
        "arijit singh",
        "90s hindi heartbreak",
        "zz qq xx",
        "meri aashiqui ab tum hi ho bandhu version",
    )

    /** 60 synthetic candidates across 4 pools (TS fixture). */
    private fun syntheticPool(n: Int, salt: String): List<Track> = (0 until n).map { i ->
        Track(
            id = "saavn-$salt$i",
            saavnId = "$salt$i",
            title = "Tum Hi Ho" + when {
                i % 7 == 0 -> " (From \"Aashiqui 2\")"
                i % 11 == 0 -> " Bandhu"
                else -> ""
            },
            artist = "Mithoon, Arijit Singh",
            artistsFull = listOf("Mithoon", "Arijit Singh"),
            artwork = "",
            duration = 257.0,
            source = TrackSource.SAAVN,
            previewOnly = false,
            playCount = 371_299_372L - i * 1000L,
            lyricsSnippet = if (i % 3 == 0) "Tere Bina Kya Wajood Mera" else null,
        )
    }

    private val pools: List<Pool> by lazy {
        listOf(
            Pool("p1", syntheticPool(20, "a")),
            Pool("p2", syntheticPool(20, "b")),
            Pool("p3", syntheticPool(10, "c")),
            Pool("p4", syntheticPool(10, "d")),
        )
    }

    /** All 60 candidate rows (un-deduped) for the 60-candidate S2/S3 budgets. */
    private val allRows: List<Candidate> by lazy {
        pools.flatMap { pool ->
            pool.tracks.mapIndexed { idx, t -> Candidate(track = t, poolRank = idx, pool = pool.pool) }
        }
    }

    @BeforeEach
    fun setUp() {
        NetworkRuntime.resetForTests()
        clearSearchCaches()
        registerArtistLexicon(artists)
        registerVibeVocab(vibes)
        buildLexicon(listOf(artists, vibes, queries), queries.take(8))
    }

    @AfterEach
    fun tearDown() {
        clearSearchCaches()
        NetworkRuntime.resetForTests()
    }

    private fun msOf(startNanos: Long): Double = (System.nanoTime() - startNanos) / 1_000_000.0

    private fun p50(xs: List<Double>): Double {
        val s = xs.sorted()
        return s[floor(s.size * 0.5).toInt()]
    }

    private fun p95(xs: List<Double>): Double {
        val s = xs.sorted()
        return s[minOf(s.size - 1, floor(s.size * 0.95).toInt())]
    }

    @Test
    @DisplayName("C49: S0 prepare p50 <3 ms and p95 <8 ms across 12 realistic queries")
    fun c49S0PrepareBudget() {
        // JVM class-load + JIT warmup (un-timed).
        for (q in queries) planSearch(q)
        val times = ArrayList<Double>()
        for (rep in 0 until 20) {
            for (q in queries) {
                val t0 = System.nanoTime()
                planSearch(q)
                times.add(msOf(t0))
            }
        }
        val median = p50(times)
        val tail = p95(times)
        println("[perf] C49 S0: p50=${"%.3f".format(median)} ms p95=${"%.3f".format(tail)} ms")
        assertTrue(median < 3.0, "S0 p50 took $median ms")
        assertTrue(tail < 8.0, "S0 p95 took $tail ms")
    }

    @Test
    @DisplayName("C49: lexicon scratch build <50 ms; snapshot restore <40 ms cold-start path")
    fun c49LexiconBuildAndRestoreBudget() {
        val t0 = System.nanoTime()
        buildLexicon(listOf(artists, queries), queries.take(8))
        val buildMs = msOf(t0)
        println("[perf] C49 L2 lexicon scratch build: ${"%.1f".format(buildMs)} ms")
        assertTrue(buildMs < 50.0, "lexicon build took $buildMs ms")

        // Rebuild the full fixture lexicon, snapshot it, then time restore.
        buildLexicon(listOf(artists, vibes, queries), queries.take(8))
        val snap = snapshotLexicon()
        val t1 = System.nanoTime()
        val restored = restoreLexicon(snap)
        val restoreMs = msOf(t1)
        println("[perf] C49 L2 lexicon snapshot restore: ${"%.1f".format(restoreMs)} ms")
        assertTrue(restored)
        assertTrue(restoreMs < 40.0, "lexicon restore took $restoreMs ms")
    }

    @Test
    @DisplayName("C49: cache-hit retrieve answers under 15 ms end-to-end")
    fun c49CacheHitRetrieveBudget() = runBlocking {
        val plan = planSearch("cache probe tum hi ho")
        rememberResults(plan, pools[0].tracks)
        // JVM suspend/cache-path warmup (un-timed).
        retrieve(plan)
        val t0 = System.nanoTime()
        val res = retrieve(plan)
        val ms = msOf(t0)
        println("[perf] C49 L3 cache-hit retrieve: ${"%.3f".format(ms)} ms")
        assertTrue(res.cacheHit)
        assertFalse(res.pools.isEmpty())
        assertEquals(pools[0].tracks.size, res.pools.first().tracks.size)
        assertTrue(ms < 15.0, "cache-hit retrieve took $ms ms")
    }

    @Test
    @DisplayName("C49: verify 60 candidates p50 <25 ms and p95 <80 ms")
    fun c49VerifyBudget() {
        val plan = planSearch("tum hi ho")
        // JVM class-load + JIT warmup (un-timed).
        repeat(2) { verifySet(plan, pools) }
        val times = ArrayList<Double>()
        repeat(30) {
            val t0 = System.nanoTime()
            val res = verifySet(plan, pools)
            times.add(msOf(t0))
            assertTrue(res.rows.isNotEmpty())
            assertTrue(res.rows.size <= 60)
        }
        val median = p50(times)
        val tail = p95(times)
        println("[perf] C49 L4 verify: p50=${"%.3f".format(median)} ms p95=${"%.3f".format(tail)} ms")
        assertTrue(median < 25.0, "verify p50 took $median ms")
        assertTrue(tail < 80.0, "verify p95 took $tail ms")
    }

    @Test
    @DisplayName("C49: lyric V1 snippetEcho over 60 candidates p50 <10 ms and p95 <25 ms")
    fun c49LyricV1Budget() {
        val plan = planSearch("hum tere bin ab reh nahi sakte")
        assertEquals("lyric_fragment", plan.kind)
        assertEquals(60, allRows.size)
        // JVM class-load + JIT warmup (un-timed).
        repeat(2) { for (r in allRows) snippetEcho(plan, r) }
        val times = ArrayList<Double>()
        var echoes = 0.0
        repeat(30) {
            val t0 = System.nanoTime()
            for (r in allRows) echoes += snippetEcho(plan, r)
            times.add(msOf(t0))
        }
        val median = p50(times)
        val tail = p95(times)
        println("[perf] C49 L5 lyric V1: p50=${"%.3f".format(median)} ms p95=${"%.3f".format(tail)} ms")
        assertTrue(echoes > 0.0, "snippetEcho produced no signal over the synthetic fixture")
        assertTrue(median < 10.0, "lyric V1 p50 took $median ms")
        assertTrue(tail < 25.0, "lyric V1 p95 took $tail ms")
    }

    @Test
    @DisplayName("C49: rank 60 candidates p50 <10 ms and p95 <40 ms")
    fun c49RankBudget() {
        val plan = planSearch("tum hi ho")
        assertEquals(60, allRows.size)
        val ctx = RankContext(engagement = mapOf("saavn-a3" to 0.8))
        // JVM class-load + JIT warmup (un-timed).
        repeat(2) { rankRows(plan, allRows, ctx) }
        val times = ArrayList<Double>()
        repeat(30) {
            val t0 = System.nanoTime()
            val ranked = rankRows(plan, allRows, ctx)
            times.add(msOf(t0))
            assertEquals(60, ranked.size)
        }
        val median = p50(times)
        val tail = p95(times)
        println("[perf] C49 L6 rank: p50=${"%.3f".format(median)} ms p95=${"%.3f".format(tail)} ms")
        assertTrue(median < 10.0, "rank p50 took $median ms")
        assertTrue(tail < 40.0, "rank p95 took $tail ms")
    }
}
