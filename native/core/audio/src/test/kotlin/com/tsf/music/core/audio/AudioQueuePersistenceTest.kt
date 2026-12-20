package com.tsf.music.core.audio

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
