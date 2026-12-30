package com.tsf.music.core.audio

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** D29/D30/D31 — queue persistence: house rule 14, TTL, debounce, window cap. */
class AudioQueuePersistenceTest {
    private fun deps(kv: MemoryKv, now: () -> Long) = object : QueuePersistenceDeps {
        override suspend fun getRaw(key: String): String? = kv.get(key)
        override suspend fun setRaw(key: String, value: String) = kv.set(key, value)
        override fun now(): Long = now()
    }

    @Test
    fun D29_round_trip_strips_stream_fields_on_write_and_again_on_load() = runBlocking {
        val kv = MemoryKv()
        var now = 1_700_000_000_000L
        val d = deps(kv) { now }
        val dirty = audioTrack(
            "dirty",
            streamUrl = "https://stream/d/ip-bound",
            localUri = "file:///docs/d.mp3",
            encryptedUrl = "enc://d",
        )
        val q = listOf(audioTrack("a1"), dirty)
        assertTrue(QueuePersistenceCore.save(d, q, "a1"))

        val raw = kv.raw(QueuePersistConfig.KEY)!!
        val parsed = Json.parseToJsonElement(raw) as JsonObject
        val rows = parsed["tracks"] as JsonArray
        for (row in rows) {
            val obj = row as JsonObject
            assertFalse(obj.containsKey("streamUrl"))
            assertFalse(obj.containsKey("localUri"))
            assertFalse(obj.containsKey("encryptedUrl"))
            assertFalse(obj.containsKey("url"))
        }

        val loaded = QueuePersistenceCore.load(d)!!
        assertEquals(listOf("a1", "dirty"), loaded.tracks.map { it.id })
        assertEquals("a1", loaded.activeId)
        assertEquals(now, loaded.savedAt)
        assertNull(loaded.tracks[1].streamUrl)
        assertNull(loaded.tracks[1].localUri)
        assertNull(loaded.tracks[1].encryptedUrl)

        // a buggy writer that smuggles a stream field is STILL scrubbed on load
        val smuggled = JsonObject((rows[0] as JsonObject).toMap() + mapOf(
            "streamUrl" to JsonPrimitive("https://smuggled"),
        ))
        val rewritten = JsonObject(parsed.toMap().toMutableMap().apply {
            set("tracks", JsonArray(listOf(smuggled)))
        })
        kv.set(QueuePersistConfig.KEY, rewritten.toString())
        val reloaded = QueuePersistenceCore.load(d)!!
        assertNull(reloaded.tracks[0].streamUrl)
    }

    @Test
    fun D29_ttl_corrupt_payloads_and_absent_active_id() = runBlocking {
        val kv = MemoryKv()
        var now = 1_700_000_000_000L
        val d = deps(kv) { now }
        assertTrue(QueuePersistenceCore.save(d, listOf(audioTrack("old")), "old"))
        now += QueuePersistConfig.TTL_MS + 1
        assertNull(QueuePersistenceCore.load(d))

        now = 1_700_000_000_000L
        kv.set(QueuePersistConfig.KEY, "{not json")
        assertNull(QueuePersistenceCore.load(d))
        kv.set(QueuePersistConfig.KEY, "{\"savedAt\":$now,\"activeId\":null,\"tracks\":\"not-an-array\"}")
        assertNull(QueuePersistenceCore.load(d))
        kv.set(QueuePersistConfig.KEY, "{\"savedAt\":$now,\"activeId\":null,\"tracks\":[]}")
        assertNull(QueuePersistenceCore.load(d))

        assertTrue(QueuePersistenceCore.save(d, listOf(audioTrack("x")), "unknown-id"))
        assertNull(QueuePersistenceCore.load(d)!!.activeId)
    }

    @Test
    fun D29_empty_queue_is_never_persisted() = runBlocking {
        val kv = MemoryKv()
        val d = deps(kv) { 1_700_000_000_000L }
        assertFalse(QueuePersistenceCore.save(d, emptyList(), "x"))
        assertNull(kv.raw(QueuePersistConfig.KEY))
        assertEquals("s", QueuePersistenceCore.stripForPersistence(audioTrack("s")).id)
    }

    @Test
    fun D31_window_cap_keeps_active_with_rewind_context_and_all_upcoming() {
        val q = (0 until 120).map { audioTrack("t$it") }
        val tail = QueuePersistenceCore.sanitizeQueue(q, "t100").map { it.id }
        assertEquals((90 until 120).map { "t$it" }, tail)
        assertTrue(tail.contains("t100"))

        val mid = QueuePersistenceCore.sanitizeQueue(q, "t70").map { it.id }
        assertEquals((60 until 110).map { "t$it" }, mid)
        assertTrue(mid.contains("t70"))
    }

    @Test
    fun D30_debounce_coalesces_burst_and_flush_writes_pending_immediately() = runBlocking {
        val kv = MemoryKv()
        val d = deps(kv) { 1_700_000_000_000L }
        var ticks = 0
        var clears = 0
        var pendingFn: (() -> Unit)? = null
        val saver = DebouncedQueueSaver(
            deps = d,
            setTimer = { fn, _ -> ticks += 1; pendingFn = fn; Any() },
            clearTimer = { clears += 1 },
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        saver.save(listOf(audioTrack("first")), "first")
        saver.save(listOf(audioTrack("first"), audioTrack("second")), "second")
        assertEquals(1, ticks) // one fuse, not two
        pendingFn!!()
        val rows = (Json.parseToJsonElement(kv.raw(QueuePersistConfig.KEY)!!) as JsonObject)["tracks"] as JsonArray
        assertEquals(listOf("first", "second"), rows.map { (it as JsonObject)["id"]!!.toString().trim('"') })

        saver.save(listOf(audioTrack("third")), "third")
        assertEquals(2, ticks)
        saver.flush()
        assertEquals(1, clears) // fuse was cleared, not burned
        val flushed = (Json.parseToJsonElement(kv.raw(QueuePersistConfig.KEY)!!) as JsonObject)["tracks"] as JsonArray
        assertEquals("third", (flushed[0] as JsonObject)["id"]!!.toString().trim('"'))
    }

    @Test
    fun D30_flush_awaits_already_fired_debounced_write() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val writeStarted = CompletableDeferred<Unit>()
        var writes = 0
        var savedRaw: String? = null
        val d = object : QueuePersistenceDeps {
            override suspend fun getRaw(key: String): String? = null
            override suspend fun setRaw(key: String, value: String) {
                writes += 1
                writeStarted.complete(Unit)
                gate.await()
                savedRaw = value
            }
            override fun now(): Long = 1_700_000_000_000L
        }
        var timerFn: (() -> Unit)? = null
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val saver = DebouncedQueueSaver(
                deps = d,
                debounceMs = 500L,
                setTimer = { fn, _ -> timerFn = fn; Any() },
                clearTimer = {},
                scope = scope,
            )
            saver.save(listOf(audioTrack("a")), "a")
            timerFn!!() // fuse fired; the write is launched and latched
            withTimeout(5_000) { writeStarted.await() }

            val flushReturned = CompletableDeferred<Unit>()
            // Unconfined starts immediately and only suspends when flush()
            // actually waits for the latched in-flight write; the old
            // implementation completed synchronously here.
            val flusher = launch(Dispatchers.Unconfined) {
                saver.flush()
                flushReturned.complete(Unit)
            }
            assertFalse(
                flushReturned.isCompleted,
                "flush() returned while an already-fired debounced write was still in flight",
            )
            gate.complete(Unit)
            withTimeout(5_000) { flushReturned.await() }
            flusher.join()
            assertEquals(1, writes)
            val loaded = QueuePersistenceCore.decodePayload(savedRaw, 1_700_000_000_000L)!!
            assertEquals(listOf("a"), loaded.tracks.map { it.id })
        } finally {
            gate.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun D30_save_during_in_flight_debounced_write_is_not_dropped() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val firstStarted = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        var writes = 0
        var lastRaw: String? = null
        val d = object : QueuePersistenceDeps {
            override suspend fun getRaw(key: String): String? = null
            override suspend fun setRaw(key: String, value: String) {
                writes += 1
                if (writes == 1) {
                    firstStarted.complete(Unit)
                    gate.await()
                } else {
                    secondEntered.complete(Unit)
                }
                lastRaw = value
            }
            override fun now(): Long = 1_700_000_000_000L
        }
        val timers = ArrayList<() -> Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val saver = DebouncedQueueSaver(
                deps = d,
                debounceMs = 500L,
                setTimer = { fn, _ -> timers.add(fn); Any() },
                clearTimer = {},
                scope = scope,
            )
            saver.save(listOf(audioTrack("first")), "first")
            timers[0]() // first write fired and latched
            withTimeout(5_000) { firstStarted.await() }

            // A boundary save while the fired write is in flight must arm a
            // fresh fuse and persist the newest snapshot after the first.
            saver.save(listOf(audioTrack("first"), audioTrack("second")), "second")
            assertEquals(2, timers.size, "concurrent save must arm a new debounce fuse")
            timers[1]()
            assertNull(
                withTimeoutOrNull(200) { secondEntered.await() },
                "second write must serialize behind the first in-flight write",
            )
            gate.complete(Unit)
            withTimeout(5_000) { saver.flush() }
            assertEquals(2, writes)
            val loaded = QueuePersistenceCore.decodePayload(lastRaw, 1_700_000_000_000L)!!
            assertEquals(listOf("first", "second"), loaded.tracks.map { it.id })
            assertEquals("second", loaded.activeId)
        } finally {
            gate.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun D30_concurrent_flush_awaits_in_flight_flush_write() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        var writes = 0
        var savedRaw: String? = null
        val d = object : QueuePersistenceDeps {
            override suspend fun getRaw(key: String): String? = null
            override suspend fun setRaw(key: String, value: String) {
                writes += 1
                started.complete(Unit)
                gate.await()
                savedRaw = value
            }
            override fun now(): Long = 1_700_000_000_000L
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val saver = DebouncedQueueSaver(
                deps = d,
                debounceMs = 500L,
                setTimer = { _, _ -> Any() },
                clearTimer = {},
                scope = scope,
            )
            saver.save(listOf(audioTrack("a")), "a")
            val firstReturned = CompletableDeferred<Unit>()
            val first = launch(Dispatchers.Default) {
                saver.flush()
                firstReturned.complete(Unit)
            }
            withTimeout(5_000) { started.await() }

            val secondReturned = CompletableDeferred<Unit>()
            val second = launch(Dispatchers.Unconfined) {
                saver.flush()
                secondReturned.complete(Unit)
            }
            assertFalse(
                secondReturned.isCompleted,
                "second flush() returned while the first flush write was still in flight",
            )
            gate.complete(Unit)
            withTimeout(5_000) {
                firstReturned.await()
                secondReturned.await()
            }
            first.join()
            second.join()
            assertEquals(1, writes)
            val loaded = QueuePersistenceCore.decodePayload(savedRaw, 1_700_000_000_000L)!!
            assertEquals(listOf("a"), loaded.tracks.map { it.id })
        } finally {
            gate.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun D30_cancel_drops_in_flight_debounced_write_without_requeue() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        var completed = 0
        var savedRaw: String? = null
        val d = object : QueuePersistenceDeps {
            override suspend fun getRaw(key: String): String? = null
            override suspend fun setRaw(key: String, value: String) {
                started.complete(Unit)
                gate.await()
                // D30 cancel() is cooperative. Gate completion can race with
                // cancellation delivery on another dispatcher; re-observe the
                // cancellation point before committing the simulated write so
                // the assertion is deterministic without weakening it.
                val job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
                if (job != null && !job.isActive) throw kotlinx.coroutines.CancellationException("cancelled")
                completed += 1
                savedRaw = value
            }
            override fun now(): Long = 1_700_000_000_000L
        }
        var timerFn: (() -> Unit)? = null
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val saver = DebouncedQueueSaver(
                deps = d,
                debounceMs = 500L,
                setTimer = { fn, _ -> timerFn = fn; Any() },
                clearTimer = {},
                scope = scope,
            )
            saver.save(listOf(audioTrack("dropped")), "dropped")
            timerFn!!()
            withTimeout(5_000) { started.await() }

            saver.cancel()
            gate.complete(Unit)
            val wrote = withTimeoutOrNull(300) {
                while (completed == 0) delay(10)
                true
            } ?: false
            assertFalse(wrote, "cancelled in-flight write must not land")
            withTimeout(5_000) { saver.flush() }
            assertNull(savedRaw, "cancel must not requeue the dropped snapshot")

            // The saver remains usable for later saves after cancel.
            saver.save(listOf(audioTrack("kept")), "kept")
            timerFn!!()
            withTimeout(5_000) { saver.flush() }
            assertEquals(1, completed)
            val loaded = QueuePersistenceCore.decodePayload(savedRaw, 1_700_000_000_000L)!!
            assertEquals("kept", loaded.activeId)
        } finally {
            gate.complete(Unit)
            scope.cancel()
        }
    }


    @Test
    fun D30_concurrent_flush_waits_for_pending_snapshot_claimed_by_another_flush() = runBlocking {
        repeat(25) { round ->
            val gateA = CompletableDeferred<Unit>()
            val aStarted = CompletableDeferred<Unit>()
            val bStarted = CompletableDeferred<Unit>()
            val gateB = CompletableDeferred<Unit>()
            var writes = 0
            val d = object : QueuePersistenceDeps {
                override suspend fun getRaw(key: String): String? = null
                override suspend fun setRaw(key: String, value: String) {
                    val n = ++writes
                    if (n == 1) {
                        aStarted.complete(Unit)
                        gateA.await()
                    } else {
                        bStarted.complete(Unit)
                        gateB.await()
                    }
                }
                override fun now(): Long = 1_700_000_000_000L
            }
            val timers = ArrayList<() -> Unit>()
            val clears = java.util.concurrent.CountDownLatch(1)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val saver = DebouncedQueueSaver(
                    deps = d,
                    debounceMs = 500L,
                    setTimer = { fn, _ -> timers.add(fn); Any() },
                    clearTimer = { clears.countDown() },
                    scope = scope,
                )
                saver.save(listOf(audioTrack("snapshot-a")), "snapshot-a")
                timers[0]()
                withTimeout(5_000) { aStarted.await() }

                // A newer snapshot B waits on an armed fuse while write A is in flight.
                saver.save(listOf(audioTrack("snapshot-b")), "snapshot-b")
                val firstReturned = CompletableDeferred<Unit>()
                val first = launch(Dispatchers.Default) {
                    saver.flush()
                    firstReturned.complete(Unit)
                }
                withTimeout(5_000) {
                    while (!clears.await(10, java.util.concurrent.TimeUnit.MILLISECONDS)) { /* spin */ }
                }
                val concurrentReturned = (0 until 12).map { i ->
                    val done = CompletableDeferred<Unit>()
                    val job = launch(Dispatchers.Default) {
                        saver.flush()
                        done.complete(Unit)
                    }
                    done to job
                }
                // Let concurrent flushers enter and block on the in-flight write A.
                delay(40)
                assertFalse(
                    concurrentReturned.any { it.first.isCompleted },
                    "round $round: concurrent flush returned while write A was still in flight",
                )
                gateA.complete(Unit)
                withTimeout(5_000) { bStarted.await() }
                // Give flushers waking from A a scheduling window to (incorrectly) return.
                delay(60)
                val early = concurrentReturned.count { it.first.isCompleted }
                assertEquals(
                    0, early,
                    "round $round: concurrent flush returned before pending snapshot B was persisted",
                )
                gateB.complete(Unit)
                withTimeout(5_000) {
                    firstReturned.await()
                    concurrentReturned.forEach { it.first.await() }
                }
                first.join()
                concurrentReturned.forEach { it.second.join() }
                assertEquals(2, writes, "round $round: snapshot B must be written exactly once")
            } finally {
                gateA.complete(Unit)
                gateB.complete(Unit)
                scope.cancel()
            }
        }
    }

    @Test
    fun D30_flush_awaits_a_write_whose_timer_already_fired() = runBlocking {
        val kv = MemoryKv()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val d = object : QueuePersistenceDeps {
            override suspend fun getRaw(key: String): String? = kv.get(key)
            override suspend fun setRaw(key: String, value: String) {
                started.complete(Unit)
                release.await()
                kv.set(key, value)
            }
            override fun now(): Long = 1_700_000_000_000L
        }
        var fire: (() -> Unit)? = null
        val saver = DebouncedQueueSaver(
            deps = d,
            debounceMs = 1,
            setTimer = { fn, _ -> fire = fn; Any() },
            clearTimer = {},
            scope = CoroutineScope(Dispatchers.IO),
        )
        saver.save(listOf(audioTrack("latest")), "latest")
        fire!!() // the fuse has burned; the write is now in flight
        withTimeout(2_000) { started.await() }

        val flushDone = CompletableDeferred<Unit>()
        val flushJob = launch(Dispatchers.Default) {
            saver.flush()
            flushDone.complete(Unit)
        }
        delay(100)
        assertFalse(
            flushDone.isCompleted,
            "flush() returned while an already-fired queue write was still in flight",
        )
        release.complete(Unit)
        withTimeout(2_000) { flushDone.await() }
        flushJob.join()
        assertTrue(kv.raw(QueuePersistConfig.KEY)!!.contains("latest"))
    }
}
