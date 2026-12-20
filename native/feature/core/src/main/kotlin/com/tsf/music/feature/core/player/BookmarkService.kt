package com.tsf.music.feature.core.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Persistence contract for bookmarks (port of `BookmarksStore`). */
interface BookmarksStore {
    suspend fun forTrack(recordingKey: String): List<Bookmark>
    suspend fun all(): List<Bookmark>
    suspend fun put(b: Bookmark)
    suspend fun del(id: String)
}

/**
 * Serialized bookmark service — port of `createBookmarks` in
 * `src/player/bookmarks.ts`: deterministic per-second ids, stable note
 * sanitization, createdAt preserved on update, FIFO caps per track (50)
 * and globally (500) excluding the fresh row, list sorted by position.
 */
class BookmarkService(private val store: BookmarksStore) {
    private val mutex = Mutex()

    suspend fun add(recordingKey: String, positionMs: Double, note: String, now: Long): Bookmark? {
        if (recordingKey.isEmpty() || !(positionMs >= 0.0)) return null
        val id = bookmarkIdOf(recordingKey, positionMs)
        return mutex.withLock {
            val existing = store.all().firstOrNull { it.id == id }
            val bm = Bookmark(
                id = id,
                recordingKey = recordingKey,
                positionMs = snapBookmarkPosition(positionMs),
                note = sanitizeBookmarkNote(note),
                createdAt = existing?.createdAt ?: now,
            )
            store.put(bm)
            val mine = store.forTrack(recordingKey).sortedBy { it.createdAt }
            if (mine.size > BookmarkSpec.PER_TRACK_CAP) {
                var excess = mine.size - BookmarkSpec.PER_TRACK_CAP
                var i = 0
                while (excess > 0 && i < mine.size) {
                    if (mine[i].id != id) {
                        store.del(mine[i].id)
                        excess -= 1
                    }
                    i += 1
                }
            }
            val all = store.all().sortedBy { it.createdAt }
            if (all.size > BookmarkSpec.TOTAL_CAP) {
                var excess = all.size - BookmarkSpec.TOTAL_CAP
                var i = 0
                while (excess > 0 && i < all.size) {
                    if (all[i].id != id) {
                        store.del(all[i].id)
                        excess -= 1
                    }
                    i += 1
                }
            }
            bm
        }
    }

    suspend fun list(recordingKey: String): List<Bookmark> = try {
        store.forTrack(recordingKey).sortedBy { it.positionMs }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        emptyList()
    }

    suspend fun remove(id: String): Boolean {
        if (id.isEmpty()) return false
        return mutex.withLock {
            val had = store.all().any { it.id == id }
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
