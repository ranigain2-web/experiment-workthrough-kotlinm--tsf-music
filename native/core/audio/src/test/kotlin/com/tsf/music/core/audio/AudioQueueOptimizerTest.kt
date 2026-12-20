package com.tsf.music.core.audio

import com.tsf.music.core.mindbeat.seededRandom
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** D11/D12/D15/D44 — vibe sort, like batch, session memory, artist-spread shuffle. */
class AudioQueueOptimizerTest {
    private data class E(val id: String)

    @Test
    fun D11_greedy_vibe_sort_bound_pins_and_honest_flag() {
        assertEquals(0.5, QueueOptimizerCore.energyOf("missing", emptyMap()), 1e-12)
        val features = mapOf("a" to 0.0, "b" to 0.4, "c" to 0.8, "d" to 1.0)
        val tracks = features.keys.map { E(it) }
        val result = QueueOptimizerCore.optimize(tracks, features, emptyList(), 0.0) { it.id }
        assertEquals(setOf("a", "b", "c", "d"), result.order.map { it.id }.toSet())
        assertEquals(0.4, result.largestStep, 1e-9)
        assertFalse(QueueOptimizerCore.stepWithinBound(result.largestStep)) // honest: bound impossible

        val smooth = mapOf("a" to 0.0, "b" to 0.1, "c" to 0.2, "d" to 0.3)
        val smoothResult = QueueOptimizerCore.optimize(tracks, smooth, emptyList(), 0.0) { it.id }
        assertEquals(0.1, smoothResult.largestStep, 1e-9)
        assertTrue(QueueOptimizerCore.stepWithinBound(smoothResult.largestStep))

        val pinned = QueueOptimizerCore.optimize(tracks, smooth, listOf("b"), 0.0) { it.id }
        assertEquals("b", pinned.order[1].id) // pinned keeps its exact slot
        assertEquals(1, pinned.pinnedKept)
        // seed step is included in the honest largestStep
        val seedGap = QueueOptimizerCore.optimize(tracks, smooth, emptyList(), 1.0) { it.id }
        // nearest smooth row is 0.3 ⇒ seed step 0.7, larger than the 0.1 walk
        assertTrue(seedGap.largestStep >= 0.7 - 1e-9)
    }

    @Test
    fun D12_pick_unfavorited_dedupes_in_order() {
        val tracks = listOf(E("a"), E("b"), E("a"), E("c"), E(""))
        assertEquals(
            listOf(E("b"), E("c")),
            LikeBatchCore.pickUnfavorited(tracks, setOf("a")) { it.id },
        )
        assertEquals(
            tracks.filter { it.id.isNotEmpty() }.distinctBy { it.id },
            LikeBatchCore.pickUnfavorited(tracks, emptySet()) { it.id },
        )
    }

    @Test
    fun D15_session_snapshots_fifo_and_resume_mix() = runBlocking {
        assertFalse(SessionMemoryCore.shouldSnapshot(2))
        assertTrue(SessionMemoryCore.shouldSnapshot(3))

        val store = object : SessionSnapshotsStore {
            private val map = LinkedHashMap<String, SessionSnapshot>()
            override suspend fun put(snapshot: SessionSnapshot) { map[snapshot.id] = snapshot }
            override suspend fun all(): List<SessionSnapshot> = map.values.toList()
            override suspend fun del(id: String) { map.remove(id) }
        }
        val service = SessionSnapshotsService(store)
        for (i in 0 until 5) service.save("FLOW", listOf("s$i"), 1_000L + i, 2_000L + i, "id$i")
        assertEquals(3, service.count())
        assertEquals("id4", service.list().first().id)
        // four snapshots, max three ⇒ the oldest (id0) is the FIFO eviction
        val four = (0 until 4).map { SessionSnapshot("x$it", "FLOW", emptyList(), 1_000L + it, 2_000L + it) }
        assertEquals(listOf("x0"), SessionMemoryCore.evictFIFO(four))
        // the service already evicted id0/id1, so the oldest remaining is id2
        assertEquals("id2", service.list().last().id)
        assertTrue(service.remove("id4"))
        assertFalse(service.remove("id4"))

        val seeds = (0 until 10).map { E("s$it") }
        val fresh = (0 until 20).map { E("f$it") }
        val mix = SessionMemoryCore.mixResumeSession(seeds, fresh, 12) { it.id }
        assertEquals(12, mix.mix.size)
        assertEquals(2, mix.freshUsed) // short-spine cap floor(seeds*3/7) = 4, headroom = 2
        assertTrue(mix.freshUsed.toDouble() / mix.mix.size < 0.3)
        val short = SessionMemoryCore.mixResumeSession(seeds.take(3), fresh, 12) { it.id }
        assertEquals(1, short.freshUsed)
    }

    @Test
    fun D44_spread_shuffle_permutation_no_adjacency_and_determinism() {
        assertEquals("arjit singh", SpreadShuffleCore.artistGroupKey("Arjit Singh, feat X"))
        assertEquals("", SpreadShuffleCore.artistGroupKey(null))

        val tracks = (0 until 3).flatMap { a ->
            (0 until 4).map { i -> SpreadTrack("${a}_$i", listOf("A", "B", "C")[a]) }
        }
        for (seed in 0 until 300) {
            val shuffled = SpreadShuffleCore.spreadShuffleTrackInputs(tracks, seededRandom(seed))
            assertEquals(tracks.map { it.id }.toSet(), shuffled.map { it.id }.toSet())
            assertEquals(tracks.size, shuffled.size)
            for (i in 1 until shuffled.size) {
                assertFalse(
                    shuffled[i].artist == shuffled[i - 1].artist,
                    "adjacent same artist at seed $seed index $i",
                )
            }
        }
        val a = SpreadShuffleCore.spreadShuffleTrackInputs(tracks, seededRandom(42))
        val b = SpreadShuffleCore.spreadShuffleTrackInputs(tracks, seededRandom(42))
        assertEquals(a, b) // same seed byte-identical
        assertFalse(a == SpreadShuffleCore.spreadShuffleTrackInputs(tracks, seededRandom(43)))

        val ids = tracks.map { it.id }
        assertEquals(
            SpreadShuffleCore.shuffleSeedFor(ids, 100L),
            SpreadShuffleCore.shuffleSeedFor(ids, 1_000L), // both in the 0..1023ms bucket
        )
        assertFalse(
            SpreadShuffleCore.shuffleSeedFor(ids, 1_000L) ==
                SpreadShuffleCore.shuffleSeedFor(ids, 2_000L),
        )

        var totalGap = 0
        var pairs = 0
        val order = SpreadShuffleCore.spreadShuffleTrackInputs(tracks, seededRandom(7))
        for (artist in listOf("A", "B", "C")) {
            val positions = order.mapIndexed { i, t -> if (t.artist == artist) i else null }.filterNotNull()
            for (i in 1 until positions.size) {
                totalGap += positions[i] - positions[i - 1]
                pairs += 1
            }
        }
        assertTrue(totalGap.toDouble() / pairs >= 2.25, "mean artist gap below 75% of ideal")
    }
}
