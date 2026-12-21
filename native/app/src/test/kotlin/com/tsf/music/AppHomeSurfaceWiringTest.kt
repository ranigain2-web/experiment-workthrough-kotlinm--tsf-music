package com.tsf.music

import com.tsf.music.core.database.KeyValueStore
import com.tsf.music.core.database.TsfStore
import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.ArtistCluster
import com.tsf.music.core.mindbeat.CatalogApi
import com.tsf.music.core.mindbeat.MoodCell
import com.tsf.music.core.mindbeat.SessionBrain
import com.tsf.music.core.mindbeat.SurfaceCtx
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.model.DailyMix
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.feature.core.screens.dayPartForHour
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.Calendar

/**
 * Issues #72 + #76 — the shipped Home source must build, persist and serve
 * the real Daily Mixes / Now Sound / On The Rise cards and the stored
 * listener name, instead of reading a cache no production code writes and
 * emitting hardcoded placeholder copy.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class AppHomeSurfaceWiringTest {

    private val now = 1_750_000_000_000L // Tue Jun 10 2025, local afternoon-ish

    private class MemoryKv : KeyValueStore {
        private val map = LinkedHashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun set(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }

    private class FakeCatalog(
        private val byArtist: Map<String, List<Track>>,
        private val searchResults: List<Track>,
        private val trendingList: List<Track>,
    ) : CatalogApi {
        override suspend fun search(query: String, limit: Int): List<Track> =
            searchResults.take(limit)

        override suspend fun artistTracks(artist: String, limit: Int): List<Track> =
            byArtist[artist].orEmpty().take(limit)

        override suspend fun trending(limit: Int): List<Track> = trendingList.take(limit)
    }

    private fun track(id: String, artist: String, title: String = "Song $id") = Track(
        id = id,
        title = title,
        artist = artist,
        artwork = "https://art/$id",
        duration = 210.0,
        source = TrackSource.SAAVN,
        album = "$artist Album",
        genre = "Bollywood",
        year = 2024,
    )

    private val arijitTracks = (1..8).map { track("a$it", "Arijit Singh", "Arijit Hit $it") }
    private val shreyaTracks = (1..8).map { track("s$it", "Shreya Ghoshal", "Shreya Gem $it") }
    private val nehaTracks = (1..8).map { track("n$it", "Neha Kakkar", "Neha Gem $it") }
    private val sonuTracks = (1..8).map { track("o$it", "Sonu Nigam", "Sonu Gem $it") }
    private val freshTracks = (1..6).map { track("f$it", "Fresh Voice", "Fresh Find $it") }
    private val trendingTracks = listOf(
        track("tr1", "Chart Star", "Top Chart Hit"),
        track("tr2", "Chart Star", "Second Chart Hit"),
    )
    private val fakeCatalog = FakeCatalog(
        byArtist = mapOf(
            "Arijit Singh" to arijitTracks,
            "Shreya Ghoshal" to shreyaTracks,
            "Neha Kakkar" to nehaTracks,
            "Sonu Nigam" to sonuTracks,
        ),
        searchResults = arijitTracks + freshTracks,
        trendingList = trendingTracks,
    )

    private fun seededProfile() = emptyProfile(now).also { p ->
        p.artists["Arijit Singh"] = AffinityEntry(5.0, now, 12)
        p.genres["Bollywood"] = AffinityEntry(4.0, now, 9)
        p.coplayArtists["Arijit Singh"] = mutableMapOf(
            "Shreya Ghoshal" to 1.0,
            "Neha Kakkar" to 0.9,
            "Sonu Nigam" to 0.8,
        )
        p.clusters.artistClusters.add(
            ArtistCluster(
                id = "cluster-1",
                label = "Arijit Singh",
                artistIds = listOf("Arijit Singh", "Shreya Ghoshal"),
            ),
        )
        p.clusters.moodCells.add(
            MoodCell(
                id = "mood-1",
                label = "Warm",
                energyCenter = 0.6,
                valenceCenter = 0.7,
                trackIds = emptyList(),
            ),
        )
    }

    private fun buildSource(
        store: TsfStore,
        kv: KeyValueStore,
        brainFlag: BrainFlag,
    ): AppHomeSource {
        val session = SessionBrain(now)
        return AppHomeSource(
            store = store,
            catalog = fakeCatalog,
            profile = MutableStateFlow(seededProfile()),
            session = session,
            brainFlag = brainFlag,
            kv = kv,
            surfaceCtx = { days ->
                SurfaceCtx(
                    api = fakeCatalog,
                    profile = seededProfile(),
                    session = session.state,
                    now = now,
                    listens = emptyList(),
                    banditArms = emptyMap(),
                    disabled = brainFlag.disabled,
                )
            },
        )
    }

    @Before
    fun setUp() {
        com.tsf.music.core.network.NetworkRuntime.fetchImpl =
            com.tsf.music.core.network.FetchFn { _, _, _ ->
                throw IOException("home wiring lab offline")
            }
        com.tsf.music.core.network.resetSaavnMemosForTests()
    }

    @After
    fun tearDown() {
        com.tsf.music.core.network.NetworkRuntime.fetchImpl = null
        com.tsf.music.core.network.resetSaavnMemosForTests()
    }

    @Test
    fun productionHomeBuildsDailyMixesNowSoundOnTheRiseAndReadsUserName() = runBlocking {
        val kv = MemoryKv()
        kv.set(USER_NAME_KEY, "  Ravi  ")
        val store = TsfStore(kv, now = { now })
        val favorite = track("fav1", "Lucky Ali", "O Sanam")
        store.toggleFavorite(favorite)
        val brainFlag = BrainFlag()
        val source = buildSource(store, kv, brainFlag)

        val data = source.loadHome()

        // #76: stored onboarding name is read into the masthead.
        assertEquals("Ravi", data.userName)

        // #72: Daily Mixes are built from the real profile/axes, mapped and persisted.
        assertTrue("Daily Mixes shelf must be non-empty for a seeded profile", data.mixes.isNotEmpty())
        val mix = data.mixes.first()
        assertTrue(mix.id.startsWith("mix-"))
        assertTrue(mix.title.endsWith(" Mix"))
        assertTrue(mix.subtitle.isNotBlank())
        assertTrue(mix.artwork.isNotBlank())
        assertTrue(mix.tracks.size >= 4)
        assertEquals("built mixes must be persisted via setDailyMixCache", data.mixes, store.getDailyMixCache())

        // #76: real Now Sound card drives the hero, not placeholder copy.
        assertTrue("Now Sound hero needs real tracks", data.nowSoundTracks.isNotEmpty())
        assertNotEquals("Now Sound", data.nowSoundTitle)
        assertTrue(data.nowSoundTitle.isNotBlank())
        assertTrue(data.nowSoundSubtitle.isNotBlank())

        // #76: On The Rise is built from the coplay second ring (multiple
        // artists each capped to 2 per window, so >=5 picks needs depth).
        assertTrue("On The Rise must be non-empty: ${data.onTheRise.size}", data.onTheRise.size >= 5)
        assertTrue(
            "On The Rise picks come from the coplay second ring",
            data.onTheRise.all { it.artist in setOf("Shreya Ghoshal", "Neha Kakkar", "Sonu Nigam") },
        )
        assertTrue("On The Rise picks carry their honest reason", data.onTheRise.all { it.reason != null })

        // #76: ticker is derived from live data, favorites crate and honest fallbacks.
        assertEquals("NOW CHARTING · TOP CHART HIT", data.ticker.first())
        assertTrue(data.ticker.contains("YOUR CRATES · 1 LIKED"))
        assertFalse(data.ticker.any { it.contains("TSF MUSIC · v6.0.0") })

        // Quick tracks fall back to recents when favorites are empty, favorites otherwise.
        assertEquals(listOf(favorite), data.quickTracks)
    }

    @Test
    fun homeUsesPersistedSameDayMixesButRefreshRebuildsThem() = runBlocking {
        val kv = MemoryKv()
        val store = TsfStore(kv, now = { now })
        val stale = DailyMix("stale-mix", "Stale Mix", "old edition", "", emptyList())
        store.setDailyMixCache(listOf(stale))
        val source = buildSource(store, kv, BrainFlag())

        val cached = source.loadHome()
        assertEquals("same-day cache is served as-is", listOf(stale), cached.mixes)

        val refreshed = source.refreshHome()
        assertTrue(refreshed.mixes.isNotEmpty())
        assertNotEquals("refresh must bypass the persisted cache", "stale-mix", refreshed.mixes.first().id)
        assertEquals(refreshed.mixes, store.getDailyMixCache())
    }

    @Test
    fun killSwitchDegradesHomeHonestlyWithoutWritingCaches() = runBlocking {
        val kv = MemoryKv()
        kv.set(USER_NAME_KEY, "Ravi")
        val store = TsfStore(kv, now = { now })
        val brainFlag = BrainFlag().also { it.disabled = true }
        val source = buildSource(store, kv, brainFlag)

        val data = source.loadHome()

        assertEquals("Ravi", data.userName)
        assertTrue(data.mixes.isEmpty())
        assertNull("disabled must never persist mixes", store.getDailyMixCache())
        assertTrue(data.nowSoundTracks.isEmpty())
        assertTrue(data.onTheRise.isEmpty())
        assertTrue(data.popularArtists.isEmpty())
        // Unavailable Now Sound falls back to the real local daypart copy.
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val (dpTitle, dpSub) = dayPartForHour(hour)
        assertEquals(dpTitle, data.nowSoundTitle)
        assertEquals(dpSub, data.nowSoundSubtitle)
        // Editorial ticker still loads from trending; it is never placeholder copy.
        assertEquals("NOW CHARTING · TOP CHART HIT", data.ticker.first())
    }
}
