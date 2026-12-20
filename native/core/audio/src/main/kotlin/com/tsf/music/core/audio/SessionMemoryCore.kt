package com.tsf.music.core.audio

import kotlin.math.floor

/**
 * D15 — Session memory, verbatim port of `src/ai/sessionMemory.ts`.
 */
data class SessionSnapshot(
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

class SessionSnapshotsService(private val store: SessionSnapshotsStore) {
    suspend fun save(
        vibeLabel: String,
        seedTrackIds: List<String>,
        startedAt: Long,
        endedAt: Long,
        id: String? = null,
    ): SessionSnapshot {
        val snapshot = SessionSnapshot(
            id = id ?: endedAt.toString(),
            vibeLabel = vibeLabel,
            seedTrackIds = seedTrackIds.take(SessionMemoryConfig.MAX_SEED_TRACKS),
            startedAt = startedAt,
            endedAt = endedAt,
        )
        store.put(snapshot)
        for (evictId in SessionMemoryCore.evictFIFO(store.all())) {
            store.del(evictId)
        }
        return snapshot
    }

    suspend fun list(): List<SessionSnapshot> =
        store.all().sortedByDescending { it.endedAt }

    suspend fun get(id: String): SessionSnapshot? =
        store.all().firstOrNull { it.id == id }

    suspend fun remove(id: String): Boolean {
        val had = store.all().any { it.id == id }
        store.del(id)
        return had
    }

    suspend fun count(): Int = store.all().size
}

object SessionMemoryCore {
    fun shouldSnapshot(trackCount: Int): Boolean =
        trackCount >= SessionMemoryConfig.MIN_TRACKS

    fun evictFIFO(all: List<SessionSnapshot>, max: Int = SessionMemoryConfig.MAX_SNAPSHOTS): List<String> {
        val ordered = all.sortedBy { it.endedAt }
        return ordered.take(Math.max(0, ordered.size - max)).map { it.id }
    }

    data class MixResult<T>(val mix: List<T>, val freshUsed: Int)

    fun <T> mixResumeSession(
        seeds: List<T>,
        freshCandidates: List<T>,
        targetCount: Int = SessionMemoryConfig.RESUME_COUNT,
        idOf: (T) -> String,
    ): MixResult<T> {
        val seen = HashSet<String>()
        val uniqueSeeds = ArrayList<T>()
        for (t in seeds) {
            val id = idOf(t)
            if (seen.add(id)) uniqueSeeds.add(t)
        }
        val freshShare = SessionMemoryConfig.FRESH_SHARE
        val maxFresh = minOf(
            floor(Math.max(0, targetCount) * freshShare).toInt(),
            Math.max(0, targetCount - uniqueSeeds.size),
            floor(uniqueSeeds.size * (freshShare / (1.0 - freshShare))).toInt(),
        )
        val fresh = ArrayList<T>()
        for (t in freshCandidates) {
            if (fresh.size >= maxFresh) break
            val id = idOf(t)
            if (!seen.add(id)) continue
            fresh.add(t)
        }
        return MixResult(
            mix = (uniqueSeeds + fresh).take(Math.max(0, targetCount)),
            freshUsed = fresh.size,
        )
    }
}
