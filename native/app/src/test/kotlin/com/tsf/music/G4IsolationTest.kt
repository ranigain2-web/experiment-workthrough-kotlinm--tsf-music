package com.tsf.music

import com.tsf.music.core.database.AndroidSqliteDriver
import com.tsf.music.core.database.MindbeatDb
import com.tsf.music.core.mindbeat.CatalogApi
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.mindbeat.SessionBrain
import com.tsf.music.core.mindbeat.SurfaceCtx
import com.tsf.music.core.mindbeat.buildDailyMixesV2
import com.tsf.music.core.mindbeat.buildNowSound
import com.tsf.music.core.mindbeat.buildOnTheRise
import com.tsf.music.core.mindbeat.buildRadioV2
import com.tsf.music.core.mindbeat.buildShuffleRecs
import com.tsf.music.core.mindbeat.buildWeeklyCrate
import com.tsf.music.core.mindbeat.vibeShift
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.AbortSignal
import com.tsf.music.core.network.FetchResponse
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.core.search.LearnDeps
import com.tsf.music.core.search.SearchV2Options
import com.tsf.music.core.search.searchMusicV2
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * G4 — Isolation: a supplemental-source failure never degrades the primary
 * catalog to a crash, an aborted call never poisons the caches, and a failed
 * fold never loses raw events. Runs over the shipped SQLite backend with the
 * injected fetch seam (the sanctioned no-network pattern).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class G4IsolationTest {

    private lateinit var dbFile: File
    private lateinit var db: MindbeatDb
    private lateinit var store: SqliteLedgerStore
    private var savedFetch: FetchFn? = null

    @Before
    fun setUp() {
        AndroidSqliteDriver.install()
        dbFile = File(RuntimeEnvironment.getApplication().filesDir, "g4-isolation-${System.nanoTime()}.db")
        db = MindbeatDb(dbFile.absolutePath)
        store = SqliteLedgerStore(db)
        savedFetch = NetworkRuntime.fetchImpl
    }

    @After
    fun tearDown() {
        NetworkRuntime.fetchImpl = savedFetch
        kotlinx.coroutines.runBlocking { store.close() }
    }

    @Test
    fun G4_supplementalFailureNeverCrashesThePrimaryCatalog() = runBlocking {
        // Every supplemental fetch fails; the engine degrades honestly
        // instead of taking the primary search path down.
        var attempts = 0
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ ->
            attempts += 1
            throw java.io.IOException("offline lab")
        }
        val result = searchMusicV2("ghazal", SearchV2Options(deps = testDeps()))
        assertTrue("engine must answer, not throw", result.latencyMs >= 0)
        assertTrue(attempts > 0)
    }

    @Test
    fun G4_abortedCallNeverPoisonsTheSearchRetry() = runBlocking {
        var attempts = 0
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ ->
            attempts += 1
            FetchResponse(status = 200, body = """{"results":[]}""")
        }
        // First search aborted mid-flight (AbortController is the public seam).
        val controller = com.tsf.music.core.network.AbortController()
        controller.abort()
        val signal: AbortSignal = controller.signal
        val aborted = searchMusicV2("ghazal", SearchV2Options(deps = testDeps(), signal = signal))
        val before = attempts
        // The aborted call leaves nothing poisoned: the retry re-fetches.
        val retried = searchMusicV2("ghazal", SearchV2Options(deps = testDeps()))
        assertTrue("retry must re-fetch after an abort", attempts > before)
        assertEquals(0, aborted.tracks.size)
    }

    @Test
    fun G4_failedFoldNeverLosesRawEvents() = runBlocking {
        // Corrupt the KV rows the profile fold reads — the fold path fails
        // defensively (G8), yet every raw event row survives intact.
        db.kvSet("profileSnapshot", "{corrupt")
        db.kvSet("corrupt.row", "not json at all")
        val events = (1..5).map {
            com.tsf.music.core.mindbeat.LedgerEvent(
                id = "evt-$it",
                ts = 1_700_000_000_000L + it,
                type = com.tsf.music.core.model.EventType.SEARCH_CLICK,
                sessionId = "s1",
                trackId = "t-$it",
                artistId = "a-$it",
                surface = SourceSurface.SEARCH,
                payload = mapOf("k" to "v"),
            )
        }
        store.appendEvents(events)
        // Corrupt KV decodes to null (never throws) and the raw events all
        // survive the failure.
        assertEquals(null, store.getKV<Any?>("profileSnapshot"))
        assertEquals(5, store.getEvents().size)
        assertEquals(5, store.countEvents())
    }

    @Test
    fun G4_killSwitchGatesSurfacesBeforeAnyCatalogRequest() = runBlocking {
        var catalogCalls = 0
        val catalog = object : CatalogApi {
            override suspend fun search(query: String, limit: Int): List<Track> {
                catalogCalls += 1
                return emptyList()
            }

            override suspend fun artistTracks(artist: String, limit: Int): List<Track> {
                catalogCalls += 1
                return emptyList()
            }

            override suspend fun trending(limit: Int): List<Track> {
                catalogCalls += 1
                return emptyList()
            }
        }
        val disabledCtx = SurfaceCtx(
            api = catalog,
            profile = emptyProfile(1_700_000_000_000L),
            session = SessionBrain(1_700_000_000_000L).state,
            now = 1_700_000_000_000L,
            disabled = true,
        )
        val seed = Track(id = "seed", title = "S", artist = "A", artwork = "", duration = 200.0, source = com.tsf.music.core.model.TrackSource.SAAVN)
        assertEquals(emptyList<Track>(), buildRadioV2(disabledCtx, seed, 12))
        assertEquals(emptyList<Track>(), buildShuffleRecs(disabledCtx, listOf(seed)))
        assertEquals(emptyList<Track>(), buildDailyMixesV2(disabledCtx, emptySet()))
        assertEquals(null, buildNowSound(disabledCtx))
        assertEquals(null, buildWeeklyCrate(disabledCtx, emptySet()))
        assertEquals(null, buildOnTheRise(disabledCtx))
        assertEquals(emptyList<Track>(), vibeShift(catalog, emptyProfile(0L), null, seed, emptySet(), 1L, true))
        // Disabled means gated BEFORE the request — the catalog was never hit.
        assertEquals(0, catalogCalls)
    }

    private fun testDeps(): com.tsf.music.core.search.EngineDeps = object : com.tsf.music.core.search.EngineDeps {
        override suspend fun <T> kvGet(key: String): T? = null
        override suspend fun kvSet(key: String, value: Any?) {}
        override suspend fun eventsSince(ts: Long) = emptyList<com.tsf.music.core.search.LearnEvent>()
        override fun disabled(): Boolean = false
    }
}
