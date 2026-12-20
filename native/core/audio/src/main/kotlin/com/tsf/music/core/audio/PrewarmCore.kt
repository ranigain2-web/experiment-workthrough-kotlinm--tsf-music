package com.tsf.music.core.audio

import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.core.network.getSongById
import com.tsf.music.core.network.resolveStreamUrl
import com.tsf.music.core.network.ytStreamUrlForTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * D32/D33 — predictive stream prewarm + 64 kB Range edge warm, port of
 * `src/player/prewarm.ts`.
 */
data class PrewarmResult(
    val url: String,
    val row: Track? = null,
)

typealias PrewarmResolver = suspend (Track) -> PrewarmResult?

object PrewarmCore {
    private data class Entry(val at: Long, val promise: Deferred<PrewarmResult?>)

    private val store = LinkedHashMap<String, Entry>()
    private var primedForId: String = ""
    private var injectedResolver: PrewarmResolver? = null
    private var injectedRangeFetcher: (suspend (String, Int) -> Unit)? = null
    private val rangeWarmed = LinkedHashMap<String, Long>()

    @Volatile
    private var scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val http: OkHttpClient by lazy { OkHttpClient.Builder().build() }

    // ── Pure contract ──────────────────────────────────────────────────

    fun prewarmStrategy(
        queue: List<Track>,
        currentIndex: Int,
        dataSaver: Boolean,
        networkType: String,
    ): List<String> {
        if (networkType == "none") return emptyList()
        if (dataSaver && networkType != "wifi") return emptyList()
        if (currentIndex < 0 || currentIndex >= queue.size) return emptyList()
        val out = ArrayList<String>(PrewarmConfig.AHEAD)
        var i = currentIndex + 1
        while (i < queue.size && out.size < PrewarmConfig.AHEAD) {
            val id = queue[i].id
            if (!out.contains(id)) out.add(id)
            i += 1
        }
        return out
    }

    fun needsPrewarm(t: Track): Boolean {
        if (!t.localUri.isNullOrEmpty()) return false
        if (t.source == TrackSource.YOUTUBE) return true
        if (t.source == TrackSource.SAAVN) return resolveStreamUrl(t) == null
        return false
    }

    // ── Runtime store ──────────────────────────────────────────────────

    private fun evictIfNeeded() {
        while (store.size >= PrewarmConfig.CAP) {
            val oldest = store.keys.firstOrNull() ?: break
            store.remove(oldest)
        }
    }

    private suspend fun defaultResolver(t: Track): PrewarmResult? {
        return try {
            if (t.source == TrackSource.YOUTUBE) {
                val url = ytStreamUrlForTrack(t)
                if (url.isNullOrEmpty()) null else PrewarmResult(url)
            } else {
                val fresh = SaavnRescueCore.resolveSaavnRow(t) { id -> getSongById(id) }
                val url = fresh?.let { resolveStreamUrl(it) }
                if (fresh != null && !url.isNullOrEmpty()) PrewarmResult(url, fresh) else null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AudioLog.warn("prewarm.resolve", e)
            null
        }
    }

    fun primePrewarm(
        queue: List<Track>,
        activeIndex: Int,
        now: Long = NetworkRuntime.nowMs(),
        dataSaver: Boolean = NetworkRuntime.dataSaverActive,
        networkType: String = "unknown",
    ) {
        val active = queue.getOrNull(activeIndex) ?: return
        if (active.id == primedForId) return
        primedForId = active.id
        val resolver = injectedResolver ?: ::defaultResolver
        val ids = prewarmStrategy(queue, activeIndex, dataSaver, networkType)
        for (id in ids) {
            if (store.containsKey(id)) continue
            val t = queue.firstOrNull { it.id == id } ?: continue
            if (!needsPrewarm(t)) continue
            evictIfNeeded()
            val job = scope.async {
                val res = try {
                    resolver(t)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    AudioLog.warn("prewarm.resolver", e)
                    null
                }
                if (!res?.url.isNullOrEmpty()) {
                    rangePrewarmUrl(res!!.url, networkType = networkType, dataSaver = dataSaver, now = now)
                }
                res
            }
            store[id] = Entry(now, job)
        }
    }

    fun takePrewarmed(id: String, now: Long = NetworkRuntime.nowMs()): Deferred<PrewarmResult?>? {
        val entry = store.remove(id) ?: return null
        if (now - entry.at > PrewarmConfig.TTL_MS) return null
        return entry.promise
    }

    suspend fun consumePrewarm(t: Track, now: Long = NetworkRuntime.nowMs()): PrewarmResult? {
        return takePrewarmed(t.id, now)?.await()
    }

    fun resetPrewarm() {
        store.clear()
        primedForId = ""
    }

    fun prewarmSize(): Int = store.size

    // ── D33 — Range prewarm ────────────────────────────────────────────

    private suspend fun defaultRangeFetcher(url: String, bytes: Int) {
        try {
            val request = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-${bytes - 1}")
                .get()
                .build()
            http.newCall(request).execute().use { response ->
                // Response body intentionally discarded — the point is
                // DNS/TLS + the CDN edge holding the first 64 kB.
                response.body?.close()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AudioLog.warn("prewarm.range.fetch", e)
        }
    }

    fun rangePrewarmUrl(
        url: String?,
        dataSaver: Boolean = NetworkRuntime.dataSaverActive,
        networkType: String = "unknown",
        now: Long = NetworkRuntime.nowMs(),
    ): Boolean {
        if (url.isNullOrEmpty()) return false
        if (networkType == "none") return false
        if (dataSaver) return false
        if (networkType != "wifi") return false
        val prev = rangeWarmed[url]
        if (prev != null && now - prev < PrewarmConfig.RANGE_TTL_MS) return false
        while (rangeWarmed.size >= PrewarmConfig.RANGE_CAP) {
            val oldest = rangeWarmed.keys.firstOrNull() ?: break
            rangeWarmed.remove(oldest)
        }
        rangeWarmed[url] = now
        val fetcher = injectedRangeFetcher ?: ::defaultRangeFetcher
        scope.launch {
            try {
                fetcher(url, PrewarmConfig.RANGE_BYTES)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AudioLog.warn("prewarm.range", e)
            }
        }
        return true
    }

    fun rangeWarmSize(): Int = rangeWarmed.size

    // ── Test hooks ─────────────────────────────────────────────────────

    fun setPrewarmResolverForTests(fn: PrewarmResolver?) {
        injectedResolver = fn
    }

    fun setRangeFetcherForTests(fn: (suspend (String, Int) -> Unit)?) {
        injectedRangeFetcher = fn
    }

    fun setPrewarmScopeForTests(testScope: CoroutineScope) {
        scope = testScope
    }

    fun resetForTests() {
        resetPrewarm()
        injectedResolver = null
        injectedRangeFetcher = null
        rangeWarmed.clear()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
