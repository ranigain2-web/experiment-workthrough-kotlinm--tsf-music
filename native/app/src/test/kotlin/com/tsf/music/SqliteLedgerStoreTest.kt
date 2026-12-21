package com.tsf.music

import android.content.Context
import com.tsf.music.core.database.AndroidSqliteDriver
import com.tsf.music.core.database.DatabaseRuntime
import com.tsf.music.core.database.MindbeatDb
import com.tsf.music.core.database.exec
import com.tsf.music.core.database.queryOne
import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.AffinitySource
import com.tsf.music.core.mindbeat.ArtistCluster
import com.tsf.music.core.mindbeat.BlockCell
import com.tsf.music.core.mindbeat.BlockName
import com.tsf.music.core.mindbeat.Boundaries
import com.tsf.music.core.mindbeat.Clusters
import com.tsf.music.core.mindbeat.Corrections
import com.tsf.music.core.mindbeat.DayKind
import com.tsf.music.core.mindbeat.ExplorationState
import com.tsf.music.core.mindbeat.HistoricalArtist
import com.tsf.music.core.mindbeat.HistoricalDay
import com.tsf.music.core.mindbeat.HistoricalTrack
import com.tsf.music.core.mindbeat.LedgerEvent
import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.MoodCell
import com.tsf.music.core.mindbeat.PreferenceMoment
import com.tsf.music.core.mindbeat.ProxyStats
import com.tsf.music.core.mindbeat.SessionRecord
import com.tsf.music.core.mindbeat.SkipProfileEntry
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.TempoDist
import com.tsf.music.core.mindbeat.TrustKeys
import com.tsf.music.core.mindbeat.deferProfileRebuild
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.mindbeat.loadProfileSnapshot
import com.tsf.music.core.mindbeat.resetProfile
import com.tsf.music.core.mindbeat.saveProfileSnapshot
import com.tsf.music.core.model.EventType
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.ReasonCode
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.search.ResolvedFragment
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SqliteLedgerStoreTest {
    private lateinit var path: String
    private lateinit var db: MindbeatDb
    private lateinit var store: SqliteLedgerStore
    private val degradedStages = mutableListOf<String>()

    @Before
    fun setUp() {
        AndroidSqliteDriver.install()
        DatabaseRuntime.resetForTests()
        degradedStages.clear()
        DatabaseRuntime.onDegraded = { stage, _ -> degradedStages += stage }
        val context: Context = RuntimeEnvironment.getApplication()
        path = File(context.cacheDir, "mindbeat-${UUID.randomUUID()}.db").absolutePath
        openStore()
    }

    private fun openStore() {
        db = MindbeatDb(path)
        store = SqliteLedgerStore(db)
    }

    @After
    fun tearDown() {
        runBlocking { store.close() }
        DatabaseRuntime.resetForTests()
        File(path).delete()
        File("$path-wal").delete()
        File("$path-shm").delete()
    }

    private fun sampleProfile(now: Long): TasteProfile = emptyProfile(now).copy(
        sessionCount = 7,
        artists = linkedMapOf(
            "arijit singh" to AffinityEntry(2.75, now - 1_000, 5, AffinitySource.HEART),
            "badshah" to AffinityEntry(0.5, now - 2_000, 2, AffinitySource.ONBOARDING),
        ),
        genres = linkedMapOf("pop" to AffinityEntry(1.1, now - 3_000, 3)),
        languages = linkedMapOf("hindi" to AffinityEntry(1.4, now - 4_000, 4)),
        eras = linkedMapOf("2020s" to AffinityEntry(0.9, now - 5_000, 2)),
        proxy = ProxyStats(
            energyPref = PreferenceMoment(0.64, 0.12),
            valencePref = PreferenceMoment(0.55, 0.09),
            tempoDist = TempoDist(0.2, 0.5, 0.3),
        ),
        daypart = linkedMapOf(
            "morning" to BlockCell(
                artistWeights = linkedMapOf("arijit singh" to 1.5),
                genreWeights = linkedMapOf("pop" to 0.4),
                energyMean = 0.62,
                energyStd = 0.11,
                valenceMean = 0.51,
                valenceStd = 0.07,
                sessionCount = 3,
            ),
        ),
        activities = linkedMapOf(
            "work" to mapOf<String, Any?>(
                "count" to 3,
                "longCount" to 3_000_000_000L,
                "flag" to true,
                "ratio" to 0.75,
                "nested" to listOf("a", 2),
            ),
        ),
        skipProfiles = linkedMapOf("t-1" to SkipProfileEntry(mutableListOf(1, 0, 2), 4)),
        coplayTracks = linkedMapOf("a" to linkedMapOf("b" to 0.5)),
        coplayArtists = linkedMapOf("x" to linkedMapOf("y" to 0.25)),
        flowTracks = linkedMapOf("a" to linkedMapOf("c" to 0.75)),
        clusters = Clusters(
            artistClusters = mutableListOf(ArtistCluster("c1", "Kings", listOf("a", "b"))),
            moodCells = mutableListOf(MoodCell("m1", "Bright", 0.8, 0.7, listOf("t1", "t2"))),
        ),
        exploration = ExplorationState(0.45, 2, 1, now - 100, 0),
        corrections = Corrections(
            mutedArtists = mutableListOf("muted-a"),
            mutedTracks = mutableListOf("muted-t"),
            boosts = linkedMapOf("boost-a" to 1.25),
            wrongLabels = mutableListOf("wrong-one"),
        ),
        boundaries = Boundaries(
            weekday = linkedMapOf(BlockName.MORNING to 15, BlockName.EVENING to -30),
            weekend = linkedMapOf(BlockName.AFTERNOON to 45),
        ),
    )

    @Test
    fun primitiveKvRoundTripsPreserveExactKotlinTypes() = runBlocking {
        store.setKV("s", "hello")
        store.setKV("b", true)
        store.setKV("i", 3)
        store.setKV("l", 3_000_000_000L)
        store.setKV("d", 1.25)
        store.setKV("null", null)

        assertEquals("hello", store.getKV<String>("s"))
        assertEquals(true, store.getKV<Boolean>("b"))
        val intValue = store.getKV<Int>("i")
        assertNotNull(intValue)
        assertTrue("Int must not widen to Long", intValue is Int)
        assertEquals(3, intValue)
        val longValue = store.getKV<Long>("l")
        assertNotNull(longValue)
        assertEquals(3_000_000_000L, longValue)
        assertEquals(1.25, store.getKV<Double>("d")!!, 0.0)
        assertNull(store.getKV<String>("null"))
    }

    @Test
    fun containersKeepMapAndListShapesAndElementTypes() = runBlocking {
        val nested: Map<String, Any?> = linkedMapOf(
            "ints" to 7,
            "longs" to 7L,
            "list" to listOf("a", 1, true, null),
            "inner" to linkedMapOf("ratio" to 2.5, "count" to 9),
        )
        store.setKV("nested", nested)
        store.setKV("strings", listOf("alpha", "beta"))
        store.setKV("resolved", mapOf(
            "tum hi ho" to ResolvedFragment(
                trackId = "t-1",
                saavnId = "s-1",
                title = "Tum Hi Ho",
                artist = "Arijit Singh",
                at = 1_700_000_000_000L,
            ),
        ))

        val back = store.getKV<Map<String, Any?>>("nested")!!
        assertTrue("ints must stay Int", back["ints"] is Int)
        assertTrue("longs must stay Long", back["longs"] is Long)
        val list = back["list"] as List<*>
        assertEquals("a", list[0])
        assertTrue(list[1] is Int)
        assertEquals(true, list[2])
        assertNull(list[3])
        val inner = back["inner"] as Map<*, *>
        assertTrue(inner["ratio"] is Double)
        assertTrue(inner["count"] is Int)

        assertEquals(listOf("alpha", "beta"), store.getKV<List<String>>("strings"))
        val resolved = store.getKV<Map<String, ResolvedFragment>>("resolved")!!
        assertEquals(
            ResolvedFragment("t-1", "s-1", "Tum Hi Ho", "Arijit Singh", 1_700_000_000_000L),
            resolved["tum hi ho"],
        )
    }

    @Test
    fun tasteProfileSnapshotRoundTripsThroughTrustAndAcrossRestart() = runBlocking {
        val now = 1_700_000_000_000L
        val profile = sampleProfile(now)
        saveProfileSnapshot(store, profile)

        val loaded = loadProfileSnapshot(store, now + 5_000)
        assertEquals(profile, loaded)
        assertTrue((loaded.activities["work"] as Map<*, *>)["count"] is Int)

        // Restart: close the SQLite file, open a fresh MindbeatDb/store on the same path.
        store.close()
        openStore()
        assertEquals(profile, loadProfileSnapshot(store, now + 10_000))
    }

    @Test
    fun correctionsAndResetRoundTripThroughTrust() = runBlocking {
        val now = 1_700_000_000_000L
        val corrections = Corrections(
            mutedArtists = mutableListOf("artist-a"),
            mutedTracks = mutableListOf("track-a"),
            boosts = linkedMapOf("artist-b" to 1.25),
            wrongLabels = mutableListOf("label-a"),
        )
        store.setKV(TrustKeys.CORRECTIONS, corrections)
        store.setKV(TrustKeys.ONBOARDING_SEEDS, listOf("Arijit Singh", "Badshah", "Shreya Ghoshal"))
        store.setKV(TrustKeys.ONBOARDING_GENRES, listOf("pop", "sufi"))
        store.setKV(TrustKeys.ONBOARDING_SEED_TS, now - 500)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var rebuilt: TasteProfile? = null
        deferProfileRebuild(store, scope, now) { rebuilt = it }.join()
        val profile = rebuilt
        assertNotNull(profile)
        assertEquals(now, profile!!.builtAt)
        assertEquals(corrections, profile.corrections)

        val fresh = resetProfile(store, now + 1)
        assertEquals(now + 1, fresh.builtAt)
        assertEquals(Corrections(), store.getKV<Corrections>(TrustKeys.CORRECTIONS))
        assertEquals(emptyList<String>(), store.getKV<List<String>>(TrustKeys.ONBOARDING_SEEDS))
        assertNull(store.getKV<TasteProfile>(TrustKeys.PROFILE_SNAPSHOT))
        scope.cancel()
    }

    @Test
    fun corruptOrLegacyKvPayloadsReturnNullInsteadOfThrowing() = runBlocking {
        db.kvSet("bad-json", "{not json")
        db.kvSet("legacy-object", "{\"builtAt\":1,\"sessionCount\":0}")
        db.kvSet("legacy-int", "3")
        db.kvSet("bad-int", "{\"\$tsf\":\"kv1\",\"k\":\"int\",\"v\":\"not-a-number\"}")
        db.kvSet(
            "truncated-profile",
            "{\"\$tsf\":\"kv1\",\"k\":\"class\",\"c\":\"TasteProfile\",\"f\":{\"builtAt\":139}}",
        )

        assertNull(store.getKV<TasteProfile>("bad-json"))
        assertNull(store.getKV<TasteProfile>("legacy-object"))
        assertNull(store.getKV<Int>("legacy-int"))
        assertNull(store.getKV<Int>("bad-int"))
        assertNull(store.getKV<TasteProfile>("truncated-profile"))
        assertNull(store.getKV<String>("missing-key"))
        assertTrue(
            "corrupt payloads must be reported through the degraded seam",
            degradedStages.any { it.startsWith("mindbeat.kv.decode") },
        )
    }

    @Test
    fun eventsListensSessionsAndHistoricalDaysRoundTrip() = runBlocking {
        val started = 1_700_000_000_000L
        store.appendEvents(
            listOf(
                LedgerEvent(
                    id = "e-1",
                    ts = started,
                    type = EventType.TRACK_START,
                    sessionId = "sess-1",
                    trackId = "t-1",
                    artistId = "a-1",
                    surface = SourceSurface.USER_QUEUE,
                    payload = mapOf("normalizedQuery" to "tum hi ho", "rank" to 2L),
                ),
            ),
        )
        store.appendListen(
            ListenRecord(
                trackId = "t-1",
                artistId = "a-1",
                artist = "Arijit Singh",
                title = "Tum Hi Ho",
                language = "hindi",
                genre = "pop",
                year = 2013,
                energy = 0.6,
                valence = 0.5,
                sessionId = "sess-1",
                surface = SourceSurface.USER_QUEUE,
                startedTs = started,
                listenedMs = 31_000.0,
                durationMs = 240_000.0,
                completionRatio = 0.13,
                grade = ListenGrade.COMPLETED,
                skipBucket = null,
                wasRecommended = false,
                reasonCode = ReasonCode.BECAUSE_PLAYED,
                explorationSlot = false,
            ),
        )
        store.upsertSession(
            SessionRecord(
                id = "sess-1",
                startTs = started,
                endTs = started + 31_000,
                daypart = BlockName.MORNING,
                dayKind = DayKind.WEEKDAY,
                trackCount = 1,
                totalListenMs = 31_000.0,
            ),
        )
        store.upsertHistoricalDay(
            HistoricalDay(
                dayKey = "2023-11-14",
                dayStartTs = started,
                minutes = 0.52,
                streams = 1,
                topTracks = listOf(HistoricalTrack("t-1", "Tum Hi Ho", "Arijit Singh", 1)),
                topArtists = listOf(HistoricalArtist("Arijit Singh", 1)),
            ),
        )
        store.close()
        openStore()

        val event = store.getEvents().single()
        assertEquals("tum hi ho", event.payload["normalizedQuery"])
        assertEquals(2L, event.payload["rank"])
        val listen = store.getListens().single()
        assertEquals(2013, listen.year)
        assertEquals(ReasonCode.BECAUSE_PLAYED, listen.reasonCode)
        assertEquals(BlockName.MORNING, store.getSessions().single().daypart)
        val day = store.getHistoricalDays().single()
        assertEquals("2023-11-14", day.dayKey)
        assertEquals(1, day.topTracks.single().plays)
        assertEquals("Arijit Singh", day.topArtists.single().name)
    }

    @Test
    fun historicalDaysUseCompactTupleEncodingAndReadTsRows() = runBlocking {
        val started = 1_700_000_000_000L
        store.upsertHistoricalDay(
            HistoricalDay(
                dayKey = "2026-12-19",
                dayStartTs = started,
                minutes = 12.3456,
                streams = 2,
                topTracks = listOf(HistoricalTrack("t1", "Song", "Artist", 3)),
                topArtists = listOf(HistoricalArtist("Artist", 3)),
            ),
        )
        val raw = db.connection.queryOne(
            "SELECT minutes, topTracks, topArtists FROM historical_summary WHERE dayKey = ?",
            "2026-12-19",
        ) { row ->
            Triple(
                (row.column("minutes") as Number).toDouble(),
                row.column("topTracks") as String,
                row.column("topArtists") as String,
            )
        }!!
        assertEquals(12.35, raw.first, 0.0)
        assertEquals("[[\"t1\",\"Song\",\"Artist\",3]]", raw.second)
        assertEquals("[[\"Artist\",3]]", raw.third)

        // A row written by the TS storeSqlite adapter (compact tuple arrays) must read back intact.
        db.connection.exec(
            "INSERT OR REPLACE INTO historical_summary (dayKey, dayStartTs, minutes, streams, topTracks, topArtists) VALUES (?,?,?,?,?,?)",
            "2026-12-20",
            started + 86_400_000L,
            4.5,
            2L,
            "[[\"t2\",\"Song Two\",\"Artist Two\",5]]",
            "[[\"Artist Two\",5]]",
        )
        val byKey = store.getHistoricalDays().associateBy { it.dayKey }
        val tsRow = byKey.getValue("2026-12-20")
        assertEquals(listOf(HistoricalTrack("t2", "Song Two", "Artist Two", 5)), tsRow.topTracks)
        assertEquals(listOf(HistoricalArtist("Artist Two", 5)), tsRow.topArtists)
        assertEquals(listOf(HistoricalTrack("t1", "Song", "Artist", 3)), byKey.getValue("2026-12-19").topTracks)
    }
}
