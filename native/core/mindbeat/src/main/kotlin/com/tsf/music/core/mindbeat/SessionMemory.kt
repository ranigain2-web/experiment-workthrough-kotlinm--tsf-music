package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.SafetyFilter
import com.tsf.music.core.model.Track
import kotlin.math.floor
import kotlin.math.min

/**
 * SESSION MEMORY (MAGNUM OPUS · F15) — snapshot gate, FIFO eviction, and
 * the resume mixer, ported verbatim from `src/ai/sessionMemory.ts` plus the
 * `mindbeat.resumeSession()` surface.
 *
 * The snapshot spine is the session's QUEUED queue, never claimed as proof
 * of listening; fresh catalog rows fill at most `SESSION_MEMORY.FRESH_SHARE`.
 */

data class SessionSnapshot(
    /** Epoch ms of the snapshot (unique per snapshot — the row id). */
    val id: String,
    val vibeLabel: String,
    val seedTrackIds: List<String>,
    val startedAt: Long,
    val endedAt: Long,
)

interface SessionSnapshotsStore {
    suspend fun put(snapshot: SessionSnapshot)
    suspend fun all(): List<SessionSnapshot>
    suspend fun del(id: String)
}

/** A session qualifies when it carried at least `MIN_TRACKS` queued tracks. */
fun shouldSnapshot(trackCount: Int): Boolean = trackCount >= SessionMemory.MIN_TRACKS

/** FIFO eviction: ids to delete so at most `max` snapshots remain. */
fun evictFIFO(
    all: List<SessionSnapshot>,
    max: Int = SessionMemory.MAX_SNAPSHOTS,
): List<String> {
    val ordered = all.sortedBy { it.endedAt }
    val excess = maxOf(0, ordered.size - max)
    return ordered.take(excess).map { it.id }
}

class SessionSnapshotsService(private val store: SessionSnapshotsStore) {
    /** Save one snapshot (id = endedAt); evicts FIFO beyond the cap. */
    suspend fun save(
        snapshot: SessionSnapshot,
        id: String? = null,
    ): SessionSnapshot {
        val stored = SessionSnapshot(
            id = id ?: snapshot.id.ifEmpty { snapshot.endedAt.toString() },
            vibeLabel = snapshot.vibeLabel,
            seedTrackIds = snapshot.seedTrackIds.take(SessionMemory.MAX_SEED_TRACKS),
            startedAt = snapshot.startedAt,
            endedAt = snapshot.endedAt,
        )
        store.put(stored)
        for (stale in evictFIFO(store.all())) store.del(stale)
        return stored
    }

    /** Newest-ended first. */
    suspend fun list(): List<SessionSnapshot> = store.all().sortedByDescending { it.endedAt }

    suspend fun get(id: String): SessionSnapshot? = store.all().firstOrNull { it.id == id }

    suspend fun remove(id: String): Boolean {
        val all = store.all()
        val had = all.any { it.id == id }
        store.del(id)
        return had
    }

    suspend fun count(): Int = store.all().size
}

data class ResumeMix<T>(
    val mix: List<T>,
    val freshUsed: Int,
)

/** PURE mixer over id-bearing rows; `idOf` extracts the stable id. */
fun <T> mixResumeSession(
    seeds: List<T>,
    freshCandidates: List<T>,
    targetCount: Int,
    idOf: (T) -> String,
): ResumeMix<T> {
    val seen = HashSet<String>()
    val uniqueSeeds = seeds.filter { seen.add(idOf(it)) }
    val maxFresh = minOf(
        floor(maxOf(0, targetCount) * SessionMemory.FRESH_SHARE).toInt(),
        maxOf(0, targetCount - uniqueSeeds.size),
        floor(uniqueSeeds.size * (SessionMemory.FRESH_SHARE / (1.0 - SessionMemory.FRESH_SHARE))).toInt(),
    )
    val fresh = mutableListOf<T>()
    for (t in freshCandidates) {
        if (fresh.size >= maxFresh) break
        if (!seen.add(idOf(t))) continue
        fresh.add(t)
    }
    return ResumeMix(
        mix = (uniqueSeeds + fresh).take(maxOf(0, targetCount)),
        freshUsed = fresh.size,
    )
}

fun mixResumeSession(
    seeds: List<Track>,
    freshCandidates: List<Track>,
    targetCount: Int = SessionMemory.RESUME_COUNT,
): ResumeMix<Track> = mixResumeSession(seeds, freshCandidates, targetCount) { it.id }

/**
 * Facade pipeline: the resolved seed spine (≥2 unique seeds) plus ≤30%
 * freshly added catalog rows, clean/reconciled at the merge point. Kill
 * switch or a snapshot whose spine is gone → honest null.
 */
suspend fun resumeSession(
    ctx: SurfaceCtx,
    seeds: List<Track>,
    freshCandidates: List<Track>,
    targetCount: Int = SessionMemory.RESUME_COUNT,
): List<Track>? {
    if (ctx.disabled) return null
    val uniqueSeeds = seeds.distinctBy { it.id }
    if (uniqueSeeds.size < 2) return null
    val seedIds = uniqueSeeds.map { it.id }.toSet()
    val cleanFresh = SafetyFilter.filterClean(reconcileSoundAlikeRecordings(freshCandidates))
        .filter { it.id !in seedIds }
    val mixed = mixResumeSession(uniqueSeeds, cleanFresh, targetCount)
    return mixed.mix.mapIndexed { i, track ->
        if (i >= uniqueSeeds.size) track.copy(isRecommended = true) else track
    }
}
