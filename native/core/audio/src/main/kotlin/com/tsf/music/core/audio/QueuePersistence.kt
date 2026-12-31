package com.tsf.music.core.audio

import com.tsf.music.core.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

/**
 * D29/D30 — debounced queue persistence saver (Kotlin port of
 * `createQueueSaver` in `src/player/queuePersistence.ts`).
 *
 * `save` coalesces bursts behind one fuse; `flush` cancels the fuse and
 * writes the latest snapshot immediately. On the JVM, writes and state
 * transitions are additionally serialized so that:
 * - `flush()` waits for any already-fired debounced write (and any
 *   concurrent `flush()` write) to finish before returning;
 * - a `save()` racing with timer fire always arms a fresh fuse and
 *   persists the newest snapshot after the in-flight write;
 * - `cancel()` bumps the generation, cancels the fuse and cooperatively
 *   cancels in-flight writes, drops pending state and never requeues the
 *   cancelled snapshot. The saver stays usable for later saves.
 */
class DebouncedQueueSaver(
    private val deps: QueuePersistenceDeps,
    private val debounceMs: Long = QueuePersistConfig.DEBOUNCE_MS,
    private val setTimer: (fn: () -> Unit, ms: Long) -> Any,
    private val clearTimer: (handle: Any) -> Unit,
    private val scope: CoroutineScope,
) {
    private data class Snapshot(
        val queue: List<Track>,
        val activeId: String?,
        val seq: Long,
        val generation: Long,
    )

    private class ArmedTimer(val token: Any) {
        var handle: Any? = null
    }

    private val lock = Any()
    private val writeMutex = Mutex()
    // Serializes flush() callers so no caller can observe an empty in-flight
    // set while another flusher still owns a claimed pending snapshot (#45).
    private val flushMutex = Mutex()
    private var handle: ArmedTimer? = null
    private var pending: Snapshot? = null
    private val inFlight = LinkedHashSet<Job>()
    private var seq: Long = 0L
    private var generation: Long = 0L
    private var lastWrittenSeq: Long = 0L

    fun save(queue: List<Track>, activeId: String?) {
        synchronized(lock) {
            pending = Snapshot(queue, activeId, ++seq, generation)
            if (handle != null) return
            val armed = ArmedTimer(Any())
            handle = armed
            val realHandle = try {
                setTimer({ onTimerFired(armed.token) }, debounceMs)
            } catch (t: Throwable) {
                if (handle === armed) handle = null
                throw t
            }
            if (handle === armed) {
                armed.handle = realHandle
            } else {
                clearTimer(realHandle)
            }
        }
    }

    private fun onTimerFired(token: Any) {
        synchronized(lock) {
            val armed = handle
            if (armed == null || armed.token !== token) return
            handle = null
            val snap = pending ?: return
            pending = null
            launchWriteLocked(snap)
        }
    }

    private fun registerWriteLocked(snap: Snapshot, job: Job) {
        inFlight.add(job)
        job.invokeOnCompletion { cause ->
            synchronized(lock) {
                inFlight.remove(job)
                if (cause is CancellationException &&
                    snap.generation == generation &&
                    pending == null
                ) {
                    pending = snap
                }
            }
        }
    }

    private fun launchWriteLocked(snap: Snapshot): Job {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                writeSnapshot(snap)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                AudioLog.warn("queue.persist.debounced", t)
            }
        }
        registerWriteLocked(snap, job)
        job.start()
        return job
    }

    private suspend fun writeSnapshot(snap: Snapshot) {
        writeMutex.withLock {
            if (snap.seq <= lastWrittenSeq) return@withLock
            // D30: cancel() bumps generation and drops pending state; a snapshot
            // from a cancelled generation must never land even if it was already
            // in flight when cancellation won the race before the mutex.
            val cancelledByGeneration = synchronized(lock) { snap.generation != generation }
            if (cancelledByGeneration) return@withLock
            QueuePersistenceCore.save(deps, snap.queue, snap.activeId)
            if (snap.seq > lastWrittenSeq) lastWrittenSeq = snap.seq
        }
    }

    private suspend fun awaitInFlight(except: Job? = null) {
        while (true) {
            val jobs = synchronized(lock) {
                inFlight.filterTo(ArrayList()) { it !== except }
            }
            if (jobs.isEmpty()) return
            for (job in jobs) job.join()
        }
    }

    suspend fun flush() {
        flushMutex.withLock {
            var timer: Any? = null
            var snap: Snapshot? = null
            synchronized(lock) {
                val armed = handle
                if (armed != null) {
                    handle = null
                    timer = armed.handle
                }
                snap = pending
                pending = null
            }
            val s = snap
            var completedAttempt = false
            var ownJob: Job? = null
            try {
                timer?.let { clearTimer(it) }
                awaitInFlight()
                if (s != null) {
                    val stillCurrent = synchronized(lock) { s.generation == generation }
                    if (stillCurrent) {
                        coroutineScope {
                            val job = async(start = CoroutineStart.LAZY) { writeSnapshot(s) }
                            ownJob = job
                            synchronized(lock) { registerWriteLocked(s, job) }
                            job.start()
                            job.await()
                            completedAttempt = true
                        }
                    }
                }
                awaitInFlight(except = ownJob)
            } catch (t: CancellationException) {
                if (s != null && !completedAttempt) {
                    synchronized(lock) {
                        if (s.generation == generation && pending == null) pending = s
                    }
                }
                throw t
            } catch (t: Throwable) {
                AudioLog.warn("queue.persist.flush", t)
            }
        }
    }

    fun cancel() {
        var timer: Any? = null
        var jobs: List<Job>
        synchronized(lock) {
            generation += 1
            val armed = handle
            if (armed != null) {
                handle = null
                timer = armed.handle
            }
            pending = null
            jobs = inFlight.toList()
        }
        timer?.let { clearTimer(it) }
        // Already-launched writes are cancelled cooperatively; cancellation
        // is not requeued because the generation was bumped above.
        for (job in jobs) job.cancel()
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
