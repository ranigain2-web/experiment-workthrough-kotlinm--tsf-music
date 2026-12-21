package com.tsf.music.core.audio

import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.CancellationException

/**
 * D43 — the by-id SaaVN rescue, port of `src/player/saavnRescue.ts`.
 *
 * Smart crates / stats rows reconstructed from the ledger carry no stream
 * URL. A URL-less SaaVN row gets ONE provider fetch (`song.getDetails`)
 * before being dropped; failures are negative-cached for the session
 * (FIFO, cap 200). YouTube/iTunes rows are never rescued.
 */
object SaavnRescueCore {
    const val FAILED_CAP: Int = 200

    private val lock = Any()
    private val failedIds = LinkedHashSet<String>()

    fun saavnRescueId(t: Track): String? {
        if (t.source != TrackSource.SAAVN) return null
        val rawId = (t.saavnId ?: t.id.removePrefix("saavn-")).trim()
        return rawId.ifEmpty { null }
    }

    private fun isFailed(rawId: String): Boolean =
        synchronized(lock) { failedIds.contains(rawId) }

    private fun rememberFailure(rawId: String) {
        synchronized(lock) {
            failedIds.add(rawId)
            while (failedIds.size > FAILED_CAP) {
                val oldest = failedIds.firstOrNull() ?: break
                failedIds.remove(oldest)
            }
        }
    }

    suspend fun resolveSaavnRow(t: Track, fetchById: suspend (String) -> Track?): Track? {
        val rawId = saavnRescueId(t) ?: return null
        if (isFailed(rawId)) return null
        val fresh = try {
            fetchById(rawId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AudioLog.warn("saavn.rescue", e)
            null
        }
        if (fresh == null) {
            rememberFailure(rawId)
            return null
        }
        return fresh
    }

    fun failedCount(): Int = synchronized(lock) { failedIds.size }

    fun resetForTests() {
        synchronized(lock) { failedIds.clear() }
    }
}
