package com.tsf.music

import com.tsf.music.core.database.AndroidSqliteDriver
import com.tsf.music.core.database.MindbeatDb
import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.AffinitySource
import com.tsf.music.core.mindbeat.Arm
import com.tsf.music.core.mindbeat.ArtistCluster
import com.tsf.music.core.mindbeat.BlockCell
import com.tsf.music.core.mindbeat.Boundaries
import com.tsf.music.core.mindbeat.Clusters
import com.tsf.music.core.mindbeat.Corrections
import com.tsf.music.core.mindbeat.MoodCell
import com.tsf.music.core.mindbeat.PreferenceMoment
import com.tsf.music.core.mindbeat.ProxyStats
import com.tsf.music.core.mindbeat.SkipProfileEntry
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.TempoDist
import com.tsf.music.core.mindbeat.loadProfileSnapshot
import com.tsf.music.core.mindbeat.deferProfileRebuild
import com.tsf.music.core.mindbeat.resetProfile
import com.tsf.music.core.mindbeat.saveProfileSnapshot
import com.tsf.music.core.mindbeat.TrustKeys
import com.tsf.music.core.search.ResolvedFragment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Issue #64 lock — the real shipped `MindbeatDb` + `SqliteLedgerStore` KV
 * codec must round-trip the actual production shapes with their exact runtime
 * types (this is the store Trust, search-learn and the bandit all persist
 * through). Every case below crashed with `ClassCastException` under the old
 * `toString()`-fallback codec.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class SqliteLedgerStoreKvRoundTripTest {

    private lateinit var dbFile: File
    private lateinit var db: MindbeatDb
    private lateinit var store: SqliteLedgerStore

    @Before
    fun setUp() {
        AndroidSqliteDriver.install()
        val dir = RuntimeEnvironment.getApplication().filesDir
        dbFile = File(dir, "kv-roundtrip-${System.nanoTime()}.db")
        db = MindbeatDb(dbFile.absolutePath)
        store = SqliteLedgerStore(db)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.runBlocking { store.close() }
    }

    private fun richProfile(): TasteProfile {
        val affinity = AffinityEntry(1.25, 1_700_000_000_000L, 7, AffinitySource.CORRECTION)
        return TasteProfile(
            builtAt = 1_700_000_123_456L,
            sessionCount = 12,
            artists = linkedMapOf("Asha Bhosle" to affinity, "Burial" to AffinityEntry(0.4, 5L, 2, AffinitySource.HEART)),
            genres = linkedMapOf("ghazal" to AffinityEntry(0.9, 9L, 3)),
            languages = linkedMapOf("hi" to AffinityEntry(0.6, 8L, 4)),
            eras = linkedMapOf("1990s" to AffinityEntry(0.2, 7L, 5)),
            proxy = ProxyStats(
                energyPref = PreferenceMoment(0.62, 0.13),
                valencePref = PreferenceMoment(0.48, 0.21),
                tempoDist = TempoDist(0.31, 0.35, 0.34),
            ),
            daypart = linkedMapOf(
                "morning" to BlockCell(
                    artistWeights = linkedMapOf("Asha Bhosle" to 1.1),
                    genreWeights = linkedMapOf("ghazal" to 0.7),
                    energyMean = 0.44, energyStd = 0.12, valenceMean = 0.52, valenceStd = 0.09,
                    sessionCount = 3,
                ),
            ),
            activities = linkedMapOf("commute" to mapOf("city" to "Pune" as Any?, "rain" to true as Any?)),
            skipProfiles = linkedMapOf("t-9" to SkipProfileEntry(mutableListOf(1, 0, 2, 0, 0, 0, 0, 0, 0, 0), 3)),
            coplayTracks = linkedMapOf("t-1" to linkedMapOf("t-2" to 2.5)),
            coplayArtists = linkedMapOf("a-1" to linkedMapOf("a-2" to 1.5)),
            flowTracks = linkedMapOf("t-3" to linkedMapOf("t-4" to 0.75)),
            clusters = Clusters(
                artistClusters = mutableListOf(ArtistCluster("c1", "night drive", listOf("Burial", "a-2"))),
                moodCells = mutableListOf(MoodCell("m1", "focus", 0.55, 0.3, listOf("t-1", "t-2"))),
            ),
            exploration = com.tsf.music.core.mindbeat.ExplorationState(0.18, 40, 12, 1_700_000_000_000L, 2),
            corrections = Corrections(
                mutedArtists = mutableListOf("artist-a"),
                mutedTracks = mutableListOf("t-77"),
                boosts = mutableMapOf("artist-b" to 1.25),
                wrongLabels = mutableListOf("t-88"),
            ),
            boundaries = Boundaries(
                weekday = linkedMapOf(com.tsf.music.core.mindbeat.BlockName.AFTERNOON to 35),
                weekend = linkedMapOf(com.tsf.music.core.mindbeat.BlockName.NIGHT to 70),
            ),
        )
    }

    @Test
    fun tasteProfileRoundTripKeepsExactRuntimeTypeAndFields() = kotlinx.coroutines.runBlocking {
        val profile = richProfile()
        store.setKV(TrustKeys.PROFILE_SNAPSHOT, profile)
        val back: TasteProfile? = store.getKV<TasteProfile>(TrustKeys.PROFILE_SNAPSHOT)
        assertTrue("decoded value must be a TasteProfile, was ${back?.javaClass}", back != null)
        assertEquals(profile, back)
        assertEquals(1_700_000_123_456L, back!!.builtAt)
        assertEquals(7, back.artists["Asha Bhosle"]!!.evidenceCount)
        assertEquals(AffinitySource.CORRECTION, back.artists["Asha Bhosle"]!!.source)
        assertEquals(35, back.boundaries.weekday[com.tsf.music.core.mindbeat.BlockName.AFTERNOON])
        assertEquals(listOf(1, 0, 2, 0, 0, 0, 0, 0, 0, 0), back.skipProfiles["t-9"]!!.buckets)
    }

    @Test
    fun correctionsRoundTripKeepsExactRuntimeTypeAndFields() = kotlinx.coroutines.runBlocking {
        val corrections = Corrections(
            mutedArtists = mutableListOf("artist-a", "artist-z"),
            mutedTracks = mutableListOf("t-1"),
            boosts = mutableMapOf("artist-b" to 1.25, "artist-c" to 0.5),
            wrongLabels = mutableListOf("t-88"),
        )
        store.setKV(TrustKeys.CORRECTIONS, corrections)
        val back: Corrections? = store.getKV<Corrections>(TrustKeys.CORRECTIONS)
        assertTrue("decoded value must be Corrections, was ${back?.javaClass}", back != null)
        assertEquals(corrections, back)
    }

    @Test
    fun integerWidthRoundTripKeepsIntNotLong() = kotlinx.coroutines.runBlocking {
        store.setKV("int.key", 3)
        val back = store.getKV<Any?>("int.key")
        assertEquals("Int must survive as java.lang.Integer, was ${back?.javaClass}", java.lang.Integer::class.java, back?.javaClass)
        assertEquals(3, back)

        store.setKV("long.key", 5L)
        val longBack = store.getKV<Any?>("long.key")
        assertEquals(java.lang.Long::class.java, longBack?.javaClass)
        assertEquals(5L, longBack)

        store.setKV("double.key", 1.5)
        assertEquals(1.5, store.getKV<Any?>("double.key"))

        store.setKV("bool.key", true)
        assertEquals(true, store.getKV<Any?>("bool.key"))

        store.setKV("str.key", "Pune")
        assertEquals("Pune", store.getKV<Any?>("str.key"))

        store.setKV<Any?>("null.key", null)
        assertNull(store.getKV<Any?>("null.key"))
    }

    @Test
    fun listAndFragmentMapRoundTrip() = kotlinx.coroutines.runBlocking {
        store.setKV("seeds", listOf("Asha Bhosle", "Burial"))
        assertEquals(listOf("Asha Bhosle", "Burial"), store.getKV<List<String>>("seeds"))

        val fragments = linkedMapOf(
            "dil diyan" to ResolvedFragment("t-1", "s-1", "Dil Diyan Gallan", "Atif", 1_700_000_000_000L),
            "tunak tunak" to ResolvedFragment("t-2", null, "Tunak Tunak Tun", "Daler", 1_700_000_500_000L),
        )
        store.setKV(com.tsf.music.core.search.FRAGMENT_KEY, fragments)
        val back: Map<String, ResolvedFragment>? =
            store.getKV<Map<String, ResolvedFragment>>(com.tsf.music.core.search.FRAGMENT_KEY)
        assertEquals(2, back?.size)
        val frag = back!!["dil diyan"]
        assertTrue("fragment must decode as ResolvedFragment, was ${frag?.javaClass}", frag != null)
        assertEquals("t-1", frag!!.trackId)
        assertEquals("s-1", frag.saavnId)
        assertEquals("Dil Diyan Gallan", frag.title)
        assertEquals("Atif", frag.artist)
        assertEquals(1_700_000_000_000L, frag.at)
    }

    @Test
    fun corruptJsonDecodesAsNullNeverThrows() = kotlinx.coroutines.runBlocking {
        db.kvSet("corrupt.1", "{not json at all")
        db.kvSet("corrupt.2", "\u0000\u0001garbage")
        assertNull(store.getKV<Any?>("corrupt.1"))
        assertNull(store.getKV<Any?>("corrupt.2"))
        // And the store keeps working afterwards.
        store.setKV("after.key", 9)
        assertEquals(9, store.getKV<Any?>("after.key"))
    }

    @Test
    fun valuesSurviveAppRestartOnSameSqliteFile() = kotlinx.coroutines.runBlocking {
        store.setKV(TrustKeys.PROFILE_SNAPSHOT, richProfile())
        store.setKV(TrustKeys.ONBOARDING_SEED_TS, 1234567890L)
        store.setKV("int.key", 3)
        store.setKV(TrustKeys.CORRECTIONS, Corrections(mutedArtists = mutableListOf("x")))
        store.close()

        val db2 = MindbeatDb(dbFile.absolutePath)
        val store2 = SqliteLedgerStore(db2)
        try {
            assertEquals(richProfile(), store2.getKV<TasteProfile>(TrustKeys.PROFILE_SNAPSHOT))
            assertEquals(1234567890L, store2.getKV<Long>(TrustKeys.ONBOARDING_SEED_TS))
            assertEquals(3, store2.getKV<Any?>("int.key"))
            assertEquals(Corrections(mutedArtists = mutableListOf("x")), store2.getKV<Corrections>(TrustKeys.CORRECTIONS))
        } finally {
            store2.close()
        }
    }

    @Test
    fun trustSnapshotAndRebuildRoundTripsOverRealStore() = kotlinx.coroutines.runBlocking {
        val now = 1_700_000_999_000L
        val profile = richProfile()
        saveProfileSnapshot(store, profile)
        val loaded = loadProfileSnapshot(store, now)
        assertEquals(profile, loaded)
        assertEquals(profile.builtAt, loaded.builtAt)

        // resetProfile writes the whole Trust KV family through the codec.
        val fresh = resetProfile(store, now + 5)
        assertEquals(now + 5, store.getKV<Long>(TrustKeys.ONBOARDING_SEED_TS))
        assertEquals(emptyList<String>(), store.getKV<List<String>>(TrustKeys.ONBOARDING_SEEDS))
        assertEquals(Corrections(), store.getKV<Corrections>(TrustKeys.CORRECTIONS))
        assertEquals(null, store.getKV<Any?>(TrustKeys.PROFILE_SNAPSHOT))
        assertEquals(0, fresh.artists.size)

        // deferProfileRebuild reads every typed key over the real store,
        // folds the seeded listens and persists the rebuilt snapshot — the
        // exact Trust.kt:166-169 crash site of the old codec.
        store.setKV(TrustKeys.ONBOARDING_SEEDS, listOf("Asha Bhosle"))
        store.appendListen(
            com.tsf.music.core.mindbeat.ListenRecord(
                trackId = "t-9", artistId = "a-1", artist = "Asha Bhosle", title = "Song",
                sessionId = "s1", surface = com.tsf.music.core.model.SourceSurface.USER_QUEUE,
                startedTs = now - 1000, listenedMs = 240_000.0, durationMs = 240_000.0,
                completionRatio = 1.0, energy = 0.6, valence = 0.5,
                grade = com.tsf.music.core.model.ListenGrade.COMPLETED,
                wasRecommended = false, explorationSlot = false,
            ),
        )
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        var reported: TasteProfile? = null
        val job = deferProfileRebuild(store, scope, now + 10) { reported = it }
        joinAll(job)
        assertTrue("deferred rebuild must report a profile", reported != null)
        assertEquals("the onboarding seed artist must be in the rebuilt profile", 1, reported!!.artists.size)
        assertEquals(reported, store.getKV<TasteProfile>(TrustKeys.PROFILE_SNAPSHOT))
    }

    @Test
    fun killSwitchFlagRoundTripsAsBoolean() = kotlinx.coroutines.runBlocking {
        val switch = com.tsf.music.core.mindbeat.MindbeatKillSwitch(store)
        switch.setDisabled(true)
        assertTrue(store.getKV<Any?>(TrustKeys.INTELLIGENCE_DISABLED) == true)
        // A fresh instance over the same store models an app restart.
        assertTrue(com.tsf.music.core.mindbeat.MindbeatKillSwitch(store).hydrate())
        switch.setDisabled(false)
        assertTrue(store.getKV<Any?>(TrustKeys.INTELLIGENCE_DISABLED) == false)
    }

    @Test
    fun banditArmsRoundTripAndRestart() = kotlinx.coroutines.runBlocking {
        val kv = SqliteBanditKV(db)
        val arms = linkedMapOf(
            "t:artist-b" to Arm(3.0, 1.0, 1_700_000_000_000L),
            "a:artist-c" to Arm(1.5, 2.5, null),
        )
        kv.set("banditArms", arms)
        val back = kv.get("banditArms")
        assertEquals(2, back?.size)
        assertEquals(3.0, back!!["t:artist-b"]!!.alpha, 1e-9)
        assertEquals(1_700_000_000_000L, back["t:artist-b"]!!.ts)
        assertNull(back["a:artist-c"]!!.ts)

        // Restart persistence on the same SQLite file.
        val db2 = MindbeatDb(dbFile.absolutePath)
        val back2 = SqliteBanditKV(db2).get("banditArms")
        assertEquals(arms, back2)
        db2.close()
    }

    @Test
    fun concurrentWritesStaySerializedAndConsistent() = kotlinx.coroutines.runBlocking {
        val counter = AtomicInteger(0)
        val scope = CoroutineScope(Dispatchers.IO + Job())
        val jobs = (1..40).map { i ->
            scope.launch {
                store.setKV("conc.$i", i)
                if (store.getKV<Any?>("conc.$i") == i) counter.incrementAndGet()
            }
        }
        jobs.joinAll()
        assertEquals(40, counter.get())
        for (i in 1..40) assertEquals(i, store.getKV<Any?>("conc.$i"))
    }
}
