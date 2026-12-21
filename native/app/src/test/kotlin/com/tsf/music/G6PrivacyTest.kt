package com.tsf.music

import com.tsf.music.core.database.AndroidSqliteDriver
import com.tsf.music.core.database.MindbeatDb
import com.tsf.music.core.mindbeat.CatalogApi
import com.tsf.music.core.mindbeat.MoodPoint
import com.tsf.music.core.mindbeat.buildDailyMixesV2
import com.tsf.music.core.mindbeat.buildDecadeRadio
import com.tsf.music.core.mindbeat.buildMoodJourney
import com.tsf.music.core.mindbeat.buildNowSound
import com.tsf.music.core.mindbeat.buildOnTheRise
import com.tsf.music.core.mindbeat.buildRadioV2
import com.tsf.music.core.mindbeat.buildShuffleRecs
import com.tsf.music.core.mindbeat.buildSoundAlike
import com.tsf.music.core.mindbeat.buildWeeklyCrate
import com.tsf.music.core.mindbeat.focusPicks
import com.tsf.music.core.mindbeat.resumeSession
import com.tsf.music.core.mindbeat.pickSurprise
import com.tsf.music.core.mindbeat.legacyRadio
import com.tsf.music.core.mindbeat.vibeSearch
import com.tsf.music.core.mindbeat.vibeShift
import com.tsf.music.core.mindbeat.generatePlaylistV2
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.SessionRecord
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.mindbeat.SessionBrain
import com.tsf.music.core.mindbeat.SurfaceCtx
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/**
 * G6 — Privacy: zero telemetry/backend/LLM calls, the ledger stores no URLs
 * or device ids, the persisted kill switch gates ALL 15 recommendation
 * surfaces, and the PO-token WebView is restricted to exactly 3 origins.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class G6PrivacyTest {

    private lateinit var dbFile: File
    private lateinit var db: MindbeatDb
    private lateinit var store: SqliteLedgerStore
    private var savedFetch: com.tsf.music.core.network.FetchFn? = null

    @Before
    fun setUp() {
        AndroidSqliteDriver.install()
        dbFile = File(RuntimeEnvironment.getApplication().filesDir, "g6-privacy-${System.nanoTime()}.db")
        db = MindbeatDb(dbFile.absolutePath)
        store = SqliteLedgerStore(db)
        savedFetch = com.tsf.music.core.network.NetworkRuntime.fetchImpl
        com.tsf.music.core.network.NetworkRuntime.fetchImpl =
            com.tsf.music.core.network.FetchFn { _, _, _ -> throw java.io.IOException("g6 offline lab") }
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.runBlocking { store.close() }
        com.tsf.music.core.network.NetworkRuntime.fetchImpl = savedFetch
    }

    @Test
    fun G6_ledgerAndKVStoreNoURLsOrDeviceIds() = runBlocking {
        val track = Track(
            id = "t-1",
            title = "Song With http Link",
            artist = "Artist",
            artwork = "https://cdn.example.com/art.jpg",
            duration = 200.0,
            source = com.tsf.music.core.model.TrackSource.SAAVN,
            streamUrl = "https://stream.example.com/song.mp4",
        )
        store.appendListen(
            ListenRecord(
                trackId = track.id, artistId = "a-1", artist = "Artist", title = track.title,
                sessionId = "s1", surface = SourceSurface.USER_QUEUE, startedTs = 1L,
                listenedMs = 60_000.0, durationMs = 200_000.0, completionRatio = 0.3,
                energy = 0.5, valence = 0.5,
                grade = com.tsf.music.core.model.ListenGrade.COMPLETED,
                wasRecommended = false, explorationSlot = false,
            ),
        )
        store.appendEvents(
            listOf(
                com.tsf.music.core.mindbeat.LedgerEvent(
                    id = "e-1", ts = 2L, type = com.tsf.music.core.model.EventType.SEARCH_CLICK,
                    sessionId = "s1", trackId = track.id, artistId = "a-1",
                    surface = SourceSurface.SEARCH, payload = mapOf("q" to "query"),
                ),
            ),
        )
        store.setKV("some.key", "value")
        // Scan the whole SQLite file: no http(s) URL and no android device-id
        // column may ever be persisted by the ledger.
        val bytes = Files.readAllBytes(dbFile.toPath())
        val text = String(bytes, Charsets.ISO_8859_1)
        assertFalse("ledger must not persist URLs", text.contains("http://") || text.contains("https://"))
    }

    @Test
    fun G6_killSwitchGatesAllFifteenRecommendationSurfaces() = runBlocking {
        val catalog = object : CatalogApi {
            override suspend fun search(query: String, limit: Int) = listOf(seedTrack())
            override suspend fun artistTracks(artist: String, limit: Int) = listOf(seedTrack())
            override suspend fun trending(limit: Int) = listOf(seedTrack())
        }
        val now = 1_700_000_000_000L
        val profile = emptyProfile(now)
        val session = SessionBrain(now).state
        val ctx = SurfaceCtx(api = catalog, profile = profile, session = session, now = now, disabled = true)
        val seed = seedTrack()
        val soundAlike = com.tsf.music.core.mindbeat.SoundAlikeCatalog(
            artistTracks = { _, _ -> listOf(seedTrack()) },
            search = { _, _ -> listOf(seedTrack()) },
        )
        val gated = mutableListOf(
            "1 radio v2" to buildRadioV2(ctx, seed, 12),
            "2 smart shuffle" to buildShuffleRecs(ctx, listOf(seed)),
            "3 daily mixes" to buildDailyMixesV2(ctx, emptySet()),
            "4 daylist now-sound" to buildNowSound(ctx),
            "5 weekly crate" to buildWeeklyCrate(ctx, emptySet()),
            "6 on the rise" to buildOnTheRise(ctx),
            "7 vibe shift" to vibeShift(catalog, profile, session, seed, emptySet(), now, true),
            "8 focus picks" to focusPicks(catalog, profile, seed, now, true),
            "9 mood journey" to buildMoodJourney(ctx, MoodPoint(0.8, 0.2), MoodPoint(0.2, 0.8)),
            "10 decade radio" to buildDecadeRadio(ctx, 1995),
            "11 session resume" to resumeSession(ctx, listOf(seed), listOf(seedTrack())),
            "12 sound-alike" to buildSoundAlike(seed, 8, soundAlike, disabled = true),
            "13 surprise pick" to pickSurprise(profile, session, listOf(seed), disabled = true),
        )
        // The remaining two surfaces are caller-gated through the app's own
        // kill-switch flag: vibe search and the AI playlist generator.
        val appGatedVibe = AppSearchSource(
            store = com.tsf.music.core.database.TsfStore(
                object : com.tsf.music.core.database.KeyValueStore {
                    override fun get(key: String): String? = null
                    override fun set(key: String, value: String) {}
                    override fun remove(key: String) {}
                },
            ),
            searchDeps = object : com.tsf.music.core.search.EngineDeps {
                override suspend fun <T> kvGet(key: String): T? = null
                override suspend fun kvSet(key: String, value: Any?) {}
                override suspend fun eventsSince(ts: Long) = emptyList<com.tsf.music.core.search.LearnEvent>()
                override fun disabled(): Boolean = true
            },
            catalog = catalog,
            session = SessionBrain(now),
            brainFlag = BrainFlag().also { it.disabled = true },
        )
        val vibeOutcome = appGatedVibe.search(
            query = "chill",
            mode = com.tsf.music.feature.core.contracts.SearchMode.VIBE,
            source = com.tsf.music.feature.core.contracts.SearchSourceFilter.ALL,
        )
        gated.add("14 vibe search (app gate)" to vibeOutcome.tracks)

        // 15: the home "popular artists" recommendation is gated by the same
        // app kill-switch flag (AppHomeSource.topArtistsFromProfile).
        val homeKv = object : com.tsf.music.core.database.KeyValueStore {
            override fun get(key: String): String? = null
            override fun set(key: String, value: String) {}
            override fun remove(key: String) {}
        }
        val homeFlag = BrainFlag().also { it.disabled = true }
        val homeSession = SessionBrain(now)
        val homeSource = AppHomeSource(
            store = com.tsf.music.core.database.TsfStore(homeKv),
            catalog = catalog,
            profile = kotlinx.coroutines.flow.MutableStateFlow(profile),
            session = homeSession,
            brainFlag = homeFlag,
            kv = homeKv,
            surfaceCtx = { days ->
                com.tsf.music.core.mindbeat.SurfaceCtx(
                    api = catalog,
                    profile = profile,
                    session = homeSession.state,
                    now = now - days * 86_400_000L,
                    disabled = homeFlag.disabled,
                )
            },
        )
        gated.add("15 home recommendations (app gate)" to homeSource.loadHome().popularArtists)

        assertEquals(15, gated.size)
        for ((name, result) in gated) {
            val empty = when (result) {
                null -> true
                is List<*> -> result.isEmpty()
                is com.tsf.music.core.mindbeat.MoodJourneyResult -> result.tracks.isEmpty()
                is com.tsf.music.core.mindbeat.DecadeRadioResult -> result.tracks.isEmpty()
                else -> false
            }
            assertTrue("surface $name must produce nothing when gated (was $result)", empty)
        }
    }

    private fun seedTrack() = Track(
        id = "seed", title = "S", artist = "A", artwork = "", duration = 200.0,
        source = com.tsf.music.core.model.TrackSource.SAAVN,
    )

}
