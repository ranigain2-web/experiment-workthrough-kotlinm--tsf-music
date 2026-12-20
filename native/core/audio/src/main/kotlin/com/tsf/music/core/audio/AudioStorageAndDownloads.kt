package com.tsf.music.core.audio

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import com.tsf.music.core.database.DownloadHttp
import com.tsf.music.core.database.DownloadManager
import com.tsf.music.core.database.KeyValueStore
import com.tsf.music.core.database.OkHttpDownloadHttp
import com.tsf.music.core.database.TsfStore
import com.tsf.music.core.model.Track
import com.tsf.music.core.network.resolveStreamUrl
import kotlinx.coroutines.CoroutineScope

/**
 * D18 — in-memory stale-URL rewrite cache used by Media3's
 * ResolvingDataSource. A stale stream URL that failed playback is
 * refreshed by the service; the resolver can then redirect the old URI
 * (still referenced by a prepared MediaSource) to the fresh one before
 * the next open. Invalidation drops both directions so a dead URL is
 * never served twice.
 */
class StaleUrlCache {
    private val refreshed = LinkedHashMap<String, String>()

    @Synchronized
    fun remember(staleUrl: String?, freshUrl: String?) {
        if (staleUrl.isNullOrEmpty() || freshUrl.isNullOrEmpty()) return
        if (staleUrl == freshUrl) return
        refreshed[staleUrl] = freshUrl
        while (refreshed.size > CAP) {
            val oldest = refreshed.keys.firstOrNull() ?: break
            refreshed.remove(oldest)
        }
    }

    @Synchronized
    fun resolve(url: String?): String? {
        if (url.isNullOrEmpty()) return null
        return refreshed[url] ?: url
    }

    @Synchronized
    fun invalidate(url: String?) {
        if (url.isNullOrEmpty()) return
        refreshed.remove(url)
        val dead = refreshed.filterValues { it == url }.keys.toList()
        for (k in dead) refreshed.remove(k)
    }

    @Synchronized
    fun clear() {
        refreshed.clear()
    }

    companion object {
        const val CAP: Int = 32
    }
}

/**
 * Real Media3 DataSource.Factory: OkHttp network transport wrapped in
 * ResolvingDataSource so a refreshed URL rewrites the DataSpec URI.
 * Local `file`/`content` URIs pass through untouched.
 */
@OptIn(UnstableApi::class)
class StaleUrlDataSourceFactory(
    baseFactory: DataSource.Factory,
    private val cache: StaleUrlCache = StaleUrlCache(),
) : DataSource.Factory {
    private val resolver = object : ResolvingDataSource.Resolver {
        override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
            val scheme = dataSpec.uri.scheme
            if (scheme != "http" && scheme != "https") return dataSpec
            val original = dataSpec.uri.toString()
            val fresh = cache.resolve(original)
            if (fresh.isNullOrEmpty() || fresh == original) return dataSpec
            return dataSpec.withUri(android.net.Uri.parse(fresh))
        }
    }
    private val delegate = ResolvingDataSource.Factory(baseFactory, resolver)

    override fun createDataSource(): DataSource = delegate.createDataSource()
}

/**
 * D29–D31 — production key/value store over SharedPreferences (the same
 * `tsf.store.v1` file the app's `AndroidKeyValueStore` uses) and the
 * queue-persistence adapter wired into the real debounced saver.
 */
class SharedPrefsKeyValueStore(
    context: Context,
    name: String = "tsf.store.v1",
) : KeyValueStore {
    private val prefs = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    @Synchronized
    override fun get(key: String): String? = prefs.getString(key, null)

    @Synchronized
    override fun set(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    @Synchronized
    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

class AndroidQueuePersistenceDeps(
    private val kv: KeyValueStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : QueuePersistenceDeps {
    override suspend fun getRaw(key: String): String? = kv.get(key)
    override suspend fun setRaw(key: String, value: String) = kv.set(key, value)
    override fun now(): Long = clock()
}

fun createAndroidQueueSaver(
    kv: KeyValueStore,
    scope: CoroutineScope,
    clock: () -> Long = { System.currentTimeMillis() },
): DebouncedQueueSaver = createQueueSaver(AndroidQueuePersistenceDeps(kv, clock), scope = scope)

suspend fun restorePersistedQueue(
    kv: KeyValueStore,
    now: Long = System.currentTimeMillis(),
): QueuePersistenceCore.LoadedQueue? =
    QueuePersistenceCore.load(AndroidQueuePersistenceDeps(kv) { now })

suspend fun persistQueueNow(
    kv: KeyValueStore,
    queue: List<Track>,
    activeId: String?,
    now: Long = System.currentTimeMillis(),
): Boolean = QueuePersistenceCore.save(AndroidQueuePersistenceDeps(kv) { now }, queue, activeId)

fun storeForContext(context: Context): TsfStore = TsfStore(SharedPrefsKeyValueStore(context))

/**
 * Offline downloads facade for the audio lane. Wraps the real
 * database DownloadManager (resumable HTTP Range + file verification) and
 * resolves stream URLs through the shared network ladder with row URL
 * fallback. Download index rows are the single source of truth for
 * `localUri` wins in the controller's buildPlayable ladder.
 */
class AudioDownloads(
    context: Context,
    private val store: TsfStore,
    http: DownloadHttp = OkHttpDownloadHttp(),
    resolveUrl: (Track) -> String? = { t ->
        resolveStreamUrl(t) ?: t.streamUrl ?: t.previewUrl
    },
) {
    private val manager = DownloadManager(
        appPrivateDir = context.applicationContext.filesDir.absolutePath,
        store = store,
        http = http,
        resolveStreamUrl = resolveUrl,
    )

    fun downloadTrack(track: Track, onProgress: (Float) -> Unit = {}): Boolean =
        manager.downloadTrack(track, onProgress)

    fun deleteDownload(track: Track) = manager.deleteDownload(track)

    fun verifyDownloads(): List<Track> = manager.verifyDownloads()

    fun index(): List<Track> = store.getDownloadIndex()

    fun localUriFor(trackId: String): String? =
        store.getDownloadIndex().firstOrNull { it.id == trackId }?.localUri

    fun isDownloaded(trackId: String): Boolean = !localUriFor(trackId).isNullOrEmpty()
}
