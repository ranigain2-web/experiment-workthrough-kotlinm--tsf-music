package com.tsf.music.core.mindbeat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * THE STATEFUL THOMPSON-SAMPLING BANDIT — ported from the `Bandit` class in
 * `src/ai/core/bandit.ts` (the pure arm math lives in `bandit.ts` parity in
 * `Bandit.kt`; the config constants stay in the `Bandit` object there).
 *
 * Lazy hydration (never on the cold-start path), bounded pre-hydration
 * queues, onboarding seeds (`α=3, β=1`), two-level arms (`t:` + `a:`),
 * hard arm cap with lowest-evidence-first eviction, exponential decay on
 * hydrate/flush, and debounced persistence under `banditArms`.
 */
interface BanditKV {
    suspend fun get(key: String): Map<String, Arm>?
    suspend fun set(key: String, value: Map<String, Arm>)
}

/** In-memory BanditKV mirroring the TS MemKV test/store harness. */
class MemoryBanditKV : BanditKV {
    private val lock = Mutex()
    private val values = LinkedHashMap<String, Map<String, Arm>>()

    override suspend fun get(key: String): Map<String, Arm>? = lock.withLock {
        values[key]?.mapValues { (_, a) -> Arm(a.alpha, a.beta, a.ts) }
    }

    override suspend fun set(key: String, value: Map<String, Arm>) = lock.withLock {
        values[key] = value.mapValues { (_, a) -> Arm(a.alpha, a.beta, a.ts) }
    }
}

private const val BANDIT_KV_KEY = "banditArms"

class BanditStore(
    private val kv: BanditKV,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val flushDebounceMs: Int = Bandit.FLUSH_DEBOUNCE_MS,
) {
    // P1 #53: every field below is guarded by `stateLock`. Synchronous
    // mutators (observe/seed/bump) and the suspend flush path share this one
    // lock, so snapshots, eviction and decay always see a consistent map.
    // The lock is NEVER held across a suspending KV call.
    private val stateLock = Any()
    private val arms = LinkedHashMap<String, Arm>()
    private val pending = mutableListOf<ListenRecord>()
    private val seedQueue = mutableListOf<String>()
    private var dirty = false
    // True only after hydration has finished (or fallen back). `hydrated`
    // is taken up-front as the single-flight latch (cancellation resets it)
    // while observations keep queuing in `pending` until `ready`.
    private var ready = false

    private val hydrateMutex = Mutex()
    private val flushMutex = Mutex()
    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val flushLock = Any()
    private var flushJob: Job? = null

    @Volatile
    var hydrated: Boolean = false
        private set

    /** True when hydrate() could not read the store and started fresh. */
    @Volatile
    var hydrationFellBack: Boolean = false
        private set

    /** Lazy hydration — called AFTER first frame (never on cold start). */
    suspend fun hydrate() {
        hydrateMutex.withLock {
            if (!hydrated) hydrateLocked()
        }
    }

    private suspend fun hydrateLocked() {
        val now = clock()
        synchronized(stateLock) { hydrated = true }
        var stored: Map<String, Arm>? = null
        var fellBack = false
        try {
            stored = kv.get(BANDIT_KV_KEY)
        } catch (e: CancellationException) {
            // Structured cancellation must propagate, but the latch resets and
            // pre-hydration queues stay intact so a later hydrate() retries
            // and drains the stranded observations/seeds (P1 #51).
            synchronized(stateLock) {
                hydrated = false
                ready = false
            }
            throw e
        } catch (_: Exception) {
            fellBack = true
        }
        synchronized(stateLock) {
            if (stored != null) {
                for ((key, arm) in stored) {
                    if (arm.alpha.isFinite() && arm.beta.isFinite()) {
                        // Pre-v5.3.0 arms without ts stamp NOW — decay starts
                        // at v5.3.0 and never fabricates a past date.
                        arms[key] = Arm(arm.alpha, arm.beta, arm.ts ?: now)
                    }
                }
            }
            decayArmsLocked(now)
            if (fellBack) {
                // Cold/corrupt kv — keep fresh arms, drop stranded seeds.
                hydrationFellBack = true
                seedQueue.clear()
            } else {
                // Onboarding seeds queued before hydration land now.
                for (artist in seedQueue) seedArtistLocked(artist)
                seedQueue.clear()
            }
            // Drain updates that arrived pre-hydration (bounded queue).
            val queued = pending.toList()
            pending.clear()
            for (record in queued) observeNowLocked(record)
            ready = true
            hydrated = true
        }
        // Parity with src/ai/core/bandit.ts:202 — pre-hydration seeds or
        // observations leave the store dirty, so start the debounced flush.
        if (isDirty()) scheduleFlushAsync()
    }

    private fun isDirty(): Boolean = synchronized(stateLock) { dirty }

    /**
     * Decay EVERY arm toward the prior by elapsed time (the stale-evidence
     * fix). Idempotent per timestamp; called on hydrate and inside flush.
     */
    fun decayArms(nowMs: Long? = null) {
        val now = nowMs ?: clock()
        synchronized(stateLock) { decayArmsLocked(now) }
    }

    private fun decayArmsLocked(now: Long) {
        val it = arms.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            entry.setValue(decayArm(entry.value, now))
        }
    }

    /** Pre-seed an onboarding artist's arm: α=3, β=1. */
    fun seedArtist(artist: String?) {
        if (artist.isNullOrBlank()) return
        synchronized(stateLock) {
            if (!ready) {
                if (seedQueue.size < Bandit.SEED_QUEUE_CAP) seedQueue.add(artist)
                return
            }
            seedArtistLocked(artist)
        }
    }

    private fun seedArtistLocked(artist: String) {
        val key = artistArmKey(artist)
        val cur = arms[key] ?: freshArm()
        // Seeds ADD trust; re-seeding never stacks a farm of alpha.
        if (armEvidence(cur) <= 0.0) {
            arms[key] = Arm(Bandit.SEED_ALPHA, Bandit.SEED_BETA)
            dirty = true
        }
    }

    /** Feed one finalized listen (called from ledger finalization). */
    fun observe(record: ListenRecord) {
        synchronized(stateLock) {
            if (!ready) {
                if (pending.size < Bandit.PENDING_CAP) pending.add(record)
                return
            }
            observeNowLocked(record)
        }
    }

    private fun observeNowLocked(record: ListenRecord) {
        val ev = gradeEvidence(record.grade)
        if (ev.w == 0.0 || record.trackId.isEmpty() || record.artist.isEmpty()) return
        // Positive evidence feeds α; negative evidence feeds β (same weight
        // magnitude, derived from GRADE_WEIGHTS).
        val alpha = if (ev.positive) ev.w else 0.0
        val beta = if (ev.positive) 0.0 else ev.w
        bumpLocked(trackArmKey(record.trackId), alpha, beta)
        bumpLocked(artistArmKey(record.artist), alpha, beta)
        dirty = true
    }

    /** Direct arm bump for non-listen signals (e.g. shelf rewards). */
    fun bumpExternal(key: String, dAlpha: Double, dBeta: Double) {
        if (dAlpha == 0.0 && dBeta == 0.0) return
        synchronized(stateLock) {
            bumpLocked(key, dAlpha, dBeta)
            dirty = true
        }
    }

    private fun bumpLocked(key: String, dAlpha: Double, dBeta: Double) {
        val cur = arms.getOrPut(key) { freshArm() }
        cur.alpha += dAlpha
        cur.beta += dBeta
        cur.ts = clock()
    }

    fun arm(key: String): Arm? = synchronized(stateLock) {
        arms[key]?.let { Arm(it.alpha, it.beta, it.ts) }
    }

    fun artistArm(artist: String): Arm? = arm(artistArmKey(artist))

    fun trackArm(trackId: String): Arm? = arm(trackArmKey(trackId))

    /** BAR 2.1 — veto check for a candidate track. */
    fun isTrackVetoed(trackId: String): Boolean {
        val arm = synchronized(stateLock) {
            arms[trackArmKey(trackId)]?.let { Arm(it.alpha, it.beta, it.ts) }
        } ?: return false
        return isArmVetoed(arm)
    }

    /** The read-only arm map the decision engine scores with (defensive copy). */
    fun snapshot(): Map<String, Arm> = synchronized(stateLock) {
        val out = LinkedHashMap<String, Arm>(arms.size)
        for ((key, arm) in arms) out[key] = Arm(arm.alpha, arm.beta, arm.ts)
        out
    }

    val size: Int get() = synchronized(stateLock) { arms.size }

    /** Pending pre-hydration observe count / queued seed count (tests/lab). */
    val pendingSize: Int get() = synchronized(stateLock) { pending.size }
    val seedQueueSize: Int get() = synchronized(stateLock) { seedQueue.size }

    /**
     * Schedule a debounced flush in the store's own scope. A newer schedule
     * cancels the pending timer and restarts the window (coalescing, parity
     * with TS `scheduleFlush`), so at most one write lands per quiet window.
     */
    fun scheduleFlushAsync() {
        scheduleFlushInternal()
    }

    /**
     * Debounced flush: waits one debounce window then persists. Callers in
     * coroutine scopes can await this; the immediate [flushNow] hook is used
     * by lifecycle boundaries and tests.
     */
    suspend fun scheduleFlush() {
        scheduleFlushInternal().await()
    }

    private fun scheduleFlushInternal(): CompletableDeferred<Unit> {
        val done = CompletableDeferred<Unit>()
        val job = storeScope.launch(start = CoroutineStart.LAZY) {
            try {
                delay(flushDebounceMs.toLong())
                synchronized(flushLock) {
                    if (flushJob === coroutineContext[Job]) flushJob = null
                }
                flushNow()
            } catch (e: CancellationException) {
                throw e
            }
        }
        job.invokeOnCompletion { cause ->
            // P1 #53: never report a failed flush job as success to awaiters.
            if (cause == null) done.complete(Unit) else done.completeExceptionally(cause)
        }
        synchronized(flushLock) {
            flushJob?.cancel()
            flushJob = job
            job.start()
        }
        return done
    }

    /** Immediate flush (idempotent when clean). */
    suspend fun flushNow() {
        flushMutex.withLock {
            val out: LinkedHashMap<String, Arm>
            synchronized(stateLock) {
                if (!dirty) return@withLock
                dirty = false
                evictIfNeededLocked()
                // Persisted arms decay to the moment of the write.
                val now = clock()
                decayArmsLocked(now)
                out = LinkedHashMap(arms.size)
                for ((key, arm) in arms) {
                    out[key] = Arm(
                        alpha = Math.round(arm.alpha * 100.0) / 100.0,
                        beta = Math.round(arm.beta * 100.0) / 100.0,
                        ts = arm.ts,
                    )
                }
            }
            try {
                kv.set(BANDIT_KV_KEY, out)
            } catch (e: CancellationException) {
                synchronized(stateLock) { dirty = true }
                throw e
            } catch (_: Exception) {
                synchronized(stateLock) { dirty = true } // retry on the next flush
            }
        }
    }

    /** Hard cap with lowest-evidence-first eviction. Caller holds stateLock. */
    private fun evictIfNeededLocked() {
        if (arms.size <= Bandit.ARM_CAP) return
        val entries = arms.entries.sortedBy { it.value.alpha + it.value.beta }
        val excess = arms.size - Bandit.ARM_CAP
        for (i in 0 until excess) arms.remove(entries[i].key)
    }

    /** Kill switch: drop pending pre-hydration work + unsaved dirtiness. */
    fun cancelPendingWrites() {
        synchronized(flushLock) {
            flushJob?.cancel()
            flushJob = null
        }
        synchronized(stateLock) {
            pending.clear()
            seedQueue.clear()
            dirty = false
        }
    }

    /** Test/lab hook — drop all state. */
    fun resetForTests() {
        synchronized(flushLock) {
            flushJob?.cancel()
            flushJob = null
        }
        synchronized(stateLock) {
            arms.clear()
            pending.clear()
            seedQueue.clear()
            ready = false
            hydrated = false
            dirty = false
            hydrationFellBack = false
        }
    }
}
