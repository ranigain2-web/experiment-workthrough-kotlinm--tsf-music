package com.tsf.music.feature.core.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Minimal persistence contract for memory tags (port of `MemoryTagsStore`). */
interface MemoryTagsStore {
    suspend fun get(id: String): MemoryTag?
    suspend fun all(): List<MemoryTag>
    suspend fun put(tag: MemoryTag)
    suspend fun del(id: String)
}

/**
 * Serialized memory-tags service — exact port of `createMemoryTags` in
 * `src/storage/memoryTags.ts`: same-second updates keep the original `at`,
 * LRU-500 eviction by `at` excluding the fresh row (counted deletions),
 * list newest-first, failures degrade to [] / 0.
 */
class MemoryTagsService(private val store: MemoryTagsStore) {
    private val mutex = Mutex()

    suspend fun attach(recordingKey: String, at: Long, note: String): MemoryTag? {
        val tag = attachMemory(recordingKey, at, note) ?: return null
        return mutex.withLock {
            val existing = store.get(tag.id)
            store.put(tag.copy(at = existing?.at ?: tag.at))
            val all = store.all().sortedBy { it.at }
            var excess = all.size - MEMORY_TAGS_CAP
            var i = 0
            while (excess > 0 && i < all.size) {
                if (all[i].id != tag.id) {
                    store.del(all[i].id)
                    excess -= 1
                }
                i += 1
            }
            store.get(tag.id) ?: tag
        }
    }

    suspend fun list(recordingKey: String? = null): List<MemoryTag> = try {
        val all = store.all()
        val mine = if (recordingKey != null) all.filter { it.recordingKey == recordingKey } else all
        mine.sortedByDescending { it.at }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        emptyList()
    }

    suspend fun remove(id: String): Boolean {
        if (id.isEmpty()) return false
        return mutex.withLock {
            val had = store.get(id) != null
            store.del(id)
            had
        }
    }

    suspend fun count(): Int = try {
        store.all().size
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        0
    }
}
