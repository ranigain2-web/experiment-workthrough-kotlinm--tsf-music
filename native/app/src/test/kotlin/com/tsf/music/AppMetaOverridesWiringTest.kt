package com.tsf.music

import android.content.Context
import com.tsf.music.core.database.KeyValueStore
import com.tsf.music.core.database.MetaOverrides
import com.tsf.music.core.database.StoreKeys
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.core.network.recordingKey
import com.tsf.music.feature.core.contracts.PulseMetaOverride
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Issue #86 — production metadata-override persistence must run through the
 * real `MetaOverrides` manager (E4/E10): whitelist + trim, blank rejection,
 * 500-entry LRU by updatedAt, serialized whole-map writes and boot reload
 * with writeSeq anti-clobber.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class AppMetaOverridesWiringTest {

    private lateinit var app: android.app.Application

    @Before
    fun setUp() {
        TsfContainer.resetForTests()
        MetaOverrides.resetForTests()
        app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("tsf.store.v1", Context.MODE_PRIVATE).edit().clear().commit()
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ -> throw IOException("meta-overrides offline lab") }
    }

    @After
    fun tearDown() {
        TsfContainer.resetForTests()
        MetaOverrides.resetForTests()
        NetworkRuntime.fetchImpl = null
    }

    private fun boot(): TsfContainer.Runtime = TsfContainer.init(app)

    private fun track(i: Int): Track = Track(
        id = "mo-$i",
        title = "Provider Title $i",
        artist = "Provider Artist $i",
        artwork = "https://art/provider-$i.jpg",
        duration = 200.0,
        source = TrackSource.SAAVN,
        saavnId = "mo-$i",
    )

    private fun unboundEnv(runtime: TsfContainer.Runtime, kv: KeyValueStore): AppPlaybackEnv =
        AppPlaybackEnv(
            appContext = runtime.appContext,
            store = runtime.store,
            kv = kv,
            content = runtime.content,
            downloads = runtime.downloads,
            brainFlag = runtime.brainFlag,
            killSwitch = runtime.killSwitch,
            audio = runtime.audio,
            profile = runtime.profile,
            session = runtime.session,
            catalog = runtime.catalog,
        )

    @Test
    fun saveSanitizesWhitespaceRejectsBlankAndPersistsOnlyWhitelistedFields() = runBlocking {
        val runtime = boot()
        val track = track(1)

        assertFalse(
            "all-blank override must be an honest no-op, never a saved entry",
            runtime.playback.saveMetaOverride(
                track,
                PulseMetaOverride(title = "   ", artist = "\t", album = "", artwork = " \n "),
            ),
        )
        assertNull(runtime.playback.metaOverride(track))
        assertTrue(
            "blank save must not write tsf.metaOverrides.v1",
            runtime.kv.get(StoreKeys.META_OVERRIDES).isNullOrEmpty(),
        )

        assertTrue(
            runtime.playback.saveMetaOverride(
                track,
                PulseMetaOverride(
                    title = "  Corrected Title  ",
                    artist = " Corrected Artist ",
                    album = "  ",
                    artwork = " https://art/fixed.jpg ",
                ),
            ),
        )
        val loaded = runtime.playback.metaOverride(track)!!
        assertEquals("Corrected Title", loaded.title)
        assertEquals("Corrected Artist", loaded.artist)
        assertNull("blank album must be dropped, not persisted", loaded.album)
        assertEquals("https://art/fixed.jpg", loaded.artwork)

        val raw = runtime.kv.get(StoreKeys.META_OVERRIDES)!!
        assertTrue("trimmed title expected in persisted map: $raw", raw.contains("\"title\":\"Corrected Title\""))
        assertTrue("trimmed artist expected in persisted map: $raw", raw.contains("\"artist\":\"Corrected Artist\""))
        assertTrue("trimmed artwork expected in persisted map: $raw", raw.contains("\"artwork\":\"https://art/fixed.jpg\""))
        assertFalse("blank album must not be written: $raw", raw.contains("\"album\""))
        assertFalse("untrimmed value leaked into persisted map: $raw", raw.contains("  Corrected"))
    }

    @Test
    fun saveEnforces500EntryCapEvictingOldestUpdatedAt() = runBlocking {
        val runtime = boot()
        for (i in 1..501) {
            assertTrue(
                runtime.playback.saveMetaOverride(track(i), PulseMetaOverride(title = "Fixed $i")),
            )
        }
        val persistedCount = MetaOverrides.getSync().size
        assertEquals("cap must keep exactly 500 overrides", 500, persistedCount)
        assertEquals("manager cache must reflect all writes", 500, runtime.playback.metaOverrides.value.size)
        assertNull("first/oldest entry must be evicted", runtime.playback.metaOverride(track(1)))
        assertNotNull("newest entry must survive", runtime.playback.metaOverride(track(501)))
        assertNotNull("second entry must survive", runtime.playback.metaOverride(track(2)))
        assertEquals(500, runtime.playback.metaOverrides.value.size)
    }

    @Test
    fun concurrentSavesFromColdEnvironmentDoNotLoseUpdates() = runBlocking {
        val runtime = boot()
        val barrierKv = BarrierKV(runtime.kv)
        val env = unboundEnv(runtime, barrierKv)
        val a = track(101)
        val b = track(102)

        coroutineScope {
            val first = launch(Dispatchers.Default) {
                assertTrue(env.saveMetaOverride(a, PulseMetaOverride(title = "Saved A")))
            }
            val second = launch(Dispatchers.Default) {
                assertTrue(env.saveMetaOverride(b, PulseMetaOverride(title = "Saved B")))
            }
            first.join()
            second.join()
        }

        assertEquals("Saved A", env.metaOverride(a)?.title)
        assertEquals("Saved B", env.metaOverride(b)?.title)
        assertNotNull(MetaOverrides.getSync()[recordingKey(a)])
        assertNotNull(MetaOverrides.getSync()[recordingKey(b)])
        assertEquals(2, env.metaOverrides.value.size)
    }

    @Test
    fun removeAbsentIsNoOpWithoutRewriteAndRemoveExistingPersists() = runBlocking {
        val runtime = boot()
        val countingKv = CountingKV(runtime.kv)
        val env = unboundEnv(runtime, countingKv)
        val present = track(201)
        val absent = track(202)

        assertTrue(env.saveMetaOverride(present, PulseMetaOverride(title = "Present")))
        val writesAfterSave = countingKv.sets.get()

        assertFalse(env.removeMetaOverride(absent))
        assertEquals(
            "remove of an absent key must not rewrite the persisted map",
            writesAfterSave,
            countingKv.sets.get(),
        )
        assertNotNull(env.metaOverride(present))

        assertTrue(env.removeMetaOverride(present))
        assertEquals(writesAfterSave + 1, countingKv.sets.get())
        assertNull(env.metaOverride(present))
        assertNull(env.metaOverrides.value[recordingKey(present)])

        assertFalse(env.removeMetaOverride(present))
        assertEquals(writesAfterSave + 1, countingKv.sets.get())
    }

    @Test
    fun bootReloadsPersistedOverridesAfterProcessReset() = runBlocking {
        val first = boot()
        val track = track(301)
        assertTrue(
            first.playback.saveMetaOverride(
                track,
                PulseMetaOverride(
                    title = "Persisted Title",
                    artist = "Persisted Artist",
                    album = "Persisted Album",
                    artwork = "https://art/persisted.jpg",
                ),
            ),
        )
        assertNotNull(first.kv.get(StoreKeys.META_OVERRIDES))

        // Simulate process restart: in-memory cache/listeners gone, KV stays.
        TsfContainer.resetForTests()
        assertTrue("reset must drop the in-memory cache", MetaOverrides.getSync().isEmpty())

        val second = boot()
        val loaded = second.playback.metaOverride(track)
        assertNotNull("boot must reload tsf.metaOverrides.v1", loaded)
        assertEquals("Persisted Title", loaded!!.title)
        assertEquals("Persisted Artist", loaded.artist)
        assertEquals("Persisted Album", loaded.album)
        assertEquals("https://art/persisted.jpg", loaded.artwork)
        assertEquals("Persisted Title", MetaOverrides.getSync()[recordingKey(track)]?.title)
        assertEquals("Persisted Title", second.playback.metaOverrides.value[recordingKey(track)]?.title)
    }

    private class CountingKV(private val delegate: KeyValueStore) : KeyValueStore {
        val sets = AtomicInteger(0)
        override fun get(key: String): String? = delegate.get(key)
        override fun set(key: String, value: String) {
            sets.incrementAndGet()
            delegate.set(key, value)
        }
        override fun remove(key: String) = delegate.remove(key)
    }

    /**
     * Deterministic lost-update trap for the old hand-rolled read-modify-write:
     * two cold saves both read before either writes, then each writes its own
     * whole map. The manager-backed path never reads storage on save.
     */
    private class BarrierKV(private val delegate: KeyValueStore) : KeyValueStore {
        private val barrier = CyclicBarrier(2)
        override fun get(key: String): String? {
            val value = delegate.get(key)
            barrier.await(5, TimeUnit.SECONDS)
            return value
        }
        override fun set(key: String, value: String) = delegate.set(key, value)
        override fun remove(key: String) = delegate.remove(key)
    }
}
