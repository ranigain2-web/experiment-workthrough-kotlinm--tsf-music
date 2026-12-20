package com.tsf.music.core.audio

import com.tsf.music.core.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * D29/D30/D31 — queue persistence, verbatim port of
 * `src/player/queuePersistence.ts`.
 *
 * - key `tsf.queue.v1`; payload {savedAt, activeId, tracks}
 * - house rule 14: stream fields stripped on WRITE and AGAIN on LOAD
 * - 50-row window around the active row (10 rewind rows + active + upcoming)
 * - 24h TTL, corrupt/malformed payloads ⇒ null, empty queue never written
 * - 500ms debounced saver: bursts coalesce to one write carrying the latest
 *   queue; flush writes the pending burst immediately; cancel drops it.
 */
object QueuePersistenceCore {
    val QUEUE_KEY: String = QueuePersistConfig.KEY
    val STREAM_FIELDS: List<String> = listOf("streamUrl", "url", "localUri", "encryptedUrl")

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = false
    }

    @Serializable
    data class PersistedQueue(
        val savedAt: Long,
        val activeId: String? = null,
        val tracks: List<Track> = emptyList(),
    )

    data class LoadedQueue(
        val tracks: List<Track>,
        val activeId: String?,
        val savedAt: Long,
    )

    fun stripForPersistence(t: Track): Track =
        t.copy(streamUrl = null, localUri = null, encryptedUrl = null)

    fun sanitizeQueue(queue: List<Track>, activeId: String?): List<Track> {
        if (queue.size <= QueuePersistConfig.MAX_TRACKS) {
            return queue.map(::stripForPersistence)
        }
        val activeIdx = if (!activeId.isNullOrEmpty()) {
            queue.indexOfFirst { it.id == activeId }
        } else {
            -1
        }
        val start = maxOf(0, activeIdx - QueuePersistConfig.ACTIVE_BACKFILL)
        val end = minOf(queue.size, start + QueuePersistConfig.MAX_TRACKS)
        return queue.subList(start, end).map(::stripForPersistence)
    }

    fun encodePayload(queue: List<Track>, activeId: String?, now: Long): String {
        val payload = PersistedQueue(
            savedAt = now,
            activeId = activeId,
            tracks = sanitizeQueue(queue, activeId),
        )
        return json.encodeToString(payload)
    }

    /** Decode raw JSON with strict shape validation; null on any malformation. */
    fun decodePayload(raw: String?, now: Long): LoadedQueue? {
        if (raw.isNullOrEmpty()) return null
        val root: JsonElement = try {
            json.parseToJsonElement(raw)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("queue.persist.parse", t)
            return null
        }
        val obj = root as? JsonObject ?: return null
        val tracksEl = obj["tracks"] as? JsonArray ?: return null
        val savedAtPrim = obj["savedAt"] as? JsonPrimitive ?: return null
        if (savedAtPrim.isString) return null
        val savedAt = savedAtPrim.content.toLongOrNull() ?: return null
        if (now - savedAt > QueuePersistConfig.TTL_MS) return null
        val tracks = ArrayList<Track>()
        for (el in tracksEl) {
            val row = el as? JsonObject ?: continue
            val id = (row["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val title = (row["title"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val artist = (row["artist"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (id == null || title == null || artist == null) continue
            val parsed = try {
                json.decodeFromJsonElement<Track>(row)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                AudioLog.warn("queue.persist.row", t)
                null
            }
            if (parsed != null) tracks.add(stripForPersistence(parsed))
        }
        if (tracks.isEmpty()) return null
        val rawActiveId = (obj["activeId"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val activeId = if (!rawActiveId.isNullOrEmpty() && tracks.any { it.id == rawActiveId }) {
            rawActiveId
        } else {
            null
        }
        return LoadedQueue(tracks = tracks, activeId = activeId, savedAt = savedAt)
    }

    suspend fun save(
        deps: QueuePersistenceDeps,
        queue: List<Track>,
        activeId: String?,
    ): Boolean {
        if (queue.isEmpty()) return false
        val raw = encodePayload(queue, activeId, deps.now())
        try {
            deps.setRaw(QUEUE_KEY, raw)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("queue.persist.write", t)
            return false
        }
        return true
    }

    suspend fun load(deps: QueuePersistenceDeps): LoadedQueue? {
        val raw = try {
            deps.getRaw(QUEUE_KEY)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("queue.persist.read", t)
            return null
        }
        return decodePayload(raw, deps.now())
    }
}

interface QueuePersistenceDeps {
    suspend fun getRaw(key: String): String?
    suspend fun setRaw(key: String, value: String)
    fun now(): Long
}

class DebouncedQueueSaver(
    private val deps: QueuePersistenceDeps,
    private val debounceMs: Long = QueuePersistConfig.DEBOUNCE_MS,
    private val setTimer: (fn: () -> Unit, ms: Long) -> Any,
    private val clearTimer: (handle: Any) -> Unit,
    private val scope: CoroutineScope,
) {
    private val lock = Any()
    private var handle: Any? = null
    private var pending: Pair<List<Track>, String?>? = null
    private var inFlight: Deferred<Unit>? = null
    private var generation = 0L

    fun save(queue: List<Track>, activeId: String?) {
        synchronized(lock) {
            generation += 1
            pending = queue to activeId
            if (handle != null) return
            handle = setTimer({
                var toStart: Deferred<Unit>? = null
                synchronized(lock) {
                    handle = null
                    val p = pending
                    pending = null
                    if (p != null) {
                        val gen = generation
                        val job: Deferred<Unit> = scope.async(start = CoroutineStart.LAZY) {
                            try {
                                QueuePersistenceCore.save(deps, p.first, p.second)
                            } catch (e: CancellationException) {
                                synchronized(lock) {
                                    if (pending == null && generation == gen) pending = p
                                }
                                throw e
                            } catch (t: Throwable) {
                                AudioLog.warn("queue.persist.debounced", t)
                            }
                        }
                        inFlight = job
                        job.invokeOnCompletion {
                            synchronized(lock) {
                                if (inFlight === job) inFlight = null
                            }
                        }
                        toStart = job
                    }
                }
                toStart?.start()
            }, debounceMs)
        }
    }

    suspend fun flush() {
        val h: Any?
        val p: Pair<List<Track>, String?>?
        val flight: Deferred<Unit>?
        val gen: Long
        synchronized(lock) {
            h = handle
            handle = null
            p = pending
            pending = null
            flight = inFlight
            gen = generation
        }
        if (h != null) clearTimer(h)
        try {
            if (flight != null) flight.await()
            if (p != null) {
                try {
                    QueuePersistenceCore.save(deps, p.first, p.second)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    AudioLog.warn("queue.persist.flush", t)
                }
            }
        } catch (e: CancellationException) {
            if (p != null) {
                synchronized(lock) {
                    if (pending == null && generation == gen) pending = p
                }
            }
            throw e
        }
    }

    fun cancel() {
        val h: Any?
        val flight: Deferred<Unit>?
        synchronized(lock) {
            h = handle
            handle = null
            pending = null
            generation += 1
            flight = inFlight
            inFlight = null
        }
        if (h != null) clearTimer(h)
        flight?.cancel()
    }
}

private val defaultSaverExecutor = Executors.newSingleThreadScheduledExecutor { r ->
    Thread(r, "tsf-queue-persist").apply { isDaemon = true }
}
private val defaultSaverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

fun createQueueSaver(
    deps: QueuePersistenceDeps,
    debounceMs: Long = QueuePersistConfig.DEBOUNCE_MS,
    scope: CoroutineScope = defaultSaverScope,
): DebouncedQueueSaver {
    val futures = java.util.Collections.synchronizedMap(HashMap<Any, ScheduledFuture<*>>())
    return DebouncedQueueSaver(
        deps = deps,
        debounceMs = debounceMs,
        setTimer = { fn, ms ->
            val id = Any()
            synchronized(futures) {
                val future = defaultSaverExecutor.schedule({
                    futures.remove(id)
                    fn()
                }, ms, TimeUnit.MILLISECONDS)
                futures[id] = future
            }
            id
        },
        clearTimer = { handle ->
            futures.remove(handle)?.cancel(false)
        },
        scope = scope,
    )
}
