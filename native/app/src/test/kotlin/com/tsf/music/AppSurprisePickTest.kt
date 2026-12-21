package com.tsf.music

import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.CatalogApi
import com.tsf.music.core.mindbeat.SessionBrain
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.NetworkRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * #77 — production Surprise Me probes the catalog away from the profile's
 * top-5 genre bubble plus the TS discovery ladder, dedupes the pool, skips
 * failing probes honestly, and excludes the current queue ids.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class AppSurprisePickTest {

    private class FakeCatalog(
        private val responder: suspend (String, Int) -> List<Track>,
    ) : CatalogApi {
        val queries = mutableListOf<Pair<String, Int>>()
        override suspend fun search(query: String, limit: Int): List<Track> {
            queries.add(query to limit)
            return responder(query, limit)
        }
        override suspend fun artistTracks(artist: String, limit: Int): List<Track> = emptyList()
        override suspend fun trending(limit: Int): List<Track> = emptyList()
    }

    @Before
    fun setUp() {
        TsfContainer.resetForTests()
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ -> throw IOException("surprise offline lab") }
    }

    @After
    fun tearDown() {
        TsfContainer.resetForTests()
        NetworkRuntime.fetchImpl = null
        NetworkRuntime.onBestEffortFailure = null
    }

    private fun track(
        id: String,
        title: String,
        artist: String,
        genre: String? = "ghazal",
    ): Track = Track(
        id = id,
        title = title,
        artist = artist,
        artwork = "",
        duration = 200.0,
        source = TrackSource.SAAVN,
        genre = genre,
    )

    private fun profileWithAwayGenres(now: Long): TasteProfile = emptyProfile(now).also { p ->
        // Insertion order is meaningful (TS Object.keys order): top-5 by
        // weight are Bollywood/Rock/Pop/Jazz/Classical; away must be
        // ghazal/sufi/qawwali (first 3 insertion-order non-top genres).
        p.genres["Bollywood"] = AffinityEntry(100.0, now, 10)
        p.genres["ghazal "] = AffinityEntry(1.0, now, 1)
        p.genres["Sufi"] = AffinityEntry(1.0, now, 1)
        p.genres["Rock"] = AffinityEntry(90.0, now, 9)
        p.genres["Pop"] = AffinityEntry(80.0, now, 8)
        p.genres["Jazz"] = AffinityEntry(70.0, now, 7)
        p.genres["Classical"] = AffinityEntry(60.0, now, 6)
        p.genres["Qawwali"] = AffinityEntry(0.5, now, 1)
        p.genres["Folk"] = AffinityEntry(0.5, now, 1)
    }

    private fun buildEnv(
        runtime: TsfContainer.Runtime,
        catalog: CatalogApi,
        profile: TasteProfile,
        now: Long,
        brainFlag: BrainFlag = BrainFlag(),
    ): AppPlaybackEnv = AppPlaybackEnv(
        appContext = runtime.appContext,
        store = runtime.store,
        kv = runtime.kv,
        content = runtime.content,
        downloads = runtime.downloads,
        brainFlag = brainFlag,
        killSwitch = runtime.killSwitch,
        audio = runtime.audio,
        profile = MutableStateFlow(profile),
        session = SessionBrain(now),
        catalog = catalog,
    )

    @Test
    fun surprisePickProbesAwayFromTopGenresPlusDiscoveryLadderWithLimit15() = runBlocking {
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        val now = 1_750_000_000_000L
        val gem = track("gem-1", "Hidden Gem", "Discovery Artist")
        val catalog = FakeCatalog { _, _ -> listOf(gem) }
        val env = buildEnv(runtime, catalog, profileWithAwayGenres(now), now)

        val picked = env.surprisePick()

        assertEquals("gem-1", picked?.id)
        assertEquals(
            listOf("ghazal", "sufi", "qawwali", "indie india songs", "lofi songs", "regional hits"),
            catalog.queries.map { it.first },
        )
        assertTrue("every probe must request 15 rows: ${catalog.queries}", catalog.queries.all { it.second == 15 })
    }

    @Test
    fun surprisePickExcludesCurrentQueueIdsAndDedupesProbePool() = runBlocking {
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        val now = 1_750_000_000_000L
        val queued = track("queued-1", "Queued Bubble Hit", "Queued Artist")
        val gem = track("gem-1", "Hidden Gem", "Discovery Artist")

        // Current playback queue contains the only qualifying track a probe
        // yields. TS must exclude queue ids, so the honest answer is null.
        runtime.audio.engine.add(listOf(queued))
        runtime.audio.controller.refreshQueue()
        assertEquals(listOf("queued-1"), runtime.audio.controller.ui.value.queue.map { it.id })

        val queueOnly = FakeCatalog { _, _ -> listOf(queued) }
        val envQueueOnly = buildEnv(runtime, queueOnly, profileWithAwayGenres(now), now)
        assertNull("already-queued track must be excluded", envQueueOnly.surprisePick())
        assertEquals(6, queueOnly.queries.size)

        // Same repeated queued row plus a fresh discovery track: the queued id
        // stays out and the non-queued candidate is returned.
        val mixed = FakeCatalog { _, _ -> listOf(queued, gem, gem) }
        val envMixed = buildEnv(runtime, mixed, profileWithAwayGenres(now), now)
        assertEquals("gem-1", envMixed.surprisePick()?.id)
    }

    @Test
    fun failingProbeIsSkippedReportedAndCancellationPropagates() = runBlocking {
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        val now = 1_750_000_000_000L
        val gem = track("gem-1", "Hidden Gem", "Discovery Artist")
        val reported = mutableListOf<String>()
        NetworkRuntime.onBestEffortFailure = { stage, _ -> reported.add(stage) }

        val partial = FakeCatalog { query, _ ->
            if (query == "ghazal") throw IOException("probe offline")
            listOf(gem)
        }
        val envPartial = buildEnv(runtime, partial, profileWithAwayGenres(now), now)
        assertEquals("gem-1", envPartial.surprisePick()?.id)
        assertEquals(6, partial.queries.size)
        assertTrue("probe failure must be reported: $reported", reported.isNotEmpty())
        assertTrue(reported.all { it == "env.surprise.probe" })

        reported.clear()
        val cancelled = FakeCatalog { _, _ -> throw CancellationException("surprise cancelled") }
        val envCancelled = buildEnv(runtime, cancelled, profileWithAwayGenres(now), now)
        try {
            envCancelled.surprisePick()
            fail("CancellationException must propagate out of surprisePick")
        } catch (c: CancellationException) {
            assertEquals("surprise cancelled", c.message)
        }
        assertTrue("cancellation must not be reported as a best-effort failure", reported.isEmpty())
    }

    @Test
    fun intelligenceKillSwitchSkipsAllProbes() = runBlocking {
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        val now = 1_750_000_000_000L
        val catalog = FakeCatalog { _, _ -> listOf(track("gem-1", "Hidden Gem", "Discovery Artist")) }
        val disabled = BrainFlag().also { it.disabled = true }
        val env = buildEnv(runtime, catalog, profileWithAwayGenres(now), now, disabled)

        assertNull(env.surprisePick())
        assertTrue("kill switch must prevent catalog probes", catalog.queries.isEmpty())
    }
}
