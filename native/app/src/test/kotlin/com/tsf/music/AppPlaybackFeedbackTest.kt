package com.tsf.music

import com.tsf.music.core.database.MindbeatDb
import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.BlockName
import com.tsf.music.core.mindbeat.Candidate
import com.tsf.music.core.mindbeat.CandidatePool
import com.tsf.music.core.mindbeat.Corrections
import com.tsf.music.core.mindbeat.DayKind
import com.tsf.music.core.mindbeat.DecisionContext
import com.tsf.music.core.mindbeat.EngineDeps
import com.tsf.music.core.mindbeat.FeatureSource
import com.tsf.music.core.mindbeat.SessionBrain
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.TempoClass
import com.tsf.music.core.mindbeat.TrackFeatures
import com.tsf.music.core.mindbeat.TrustKeys
import com.tsf.music.core.mindbeat.artistAffinity
import com.tsf.music.core.mindbeat.decide
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.mindbeat.loadProfileSnapshot
import com.tsf.music.core.mindbeat.topArtists
import com.tsf.music.core.model.EventType
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.NetworkRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/**
 * App-level production playback feedback gates:
 * - #70: corrections normalize keys like TS, boost ×2, atomic writes, honest failure.
 * - #74: real playback transitions finalize listens into session/bandit/profile.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class AppPlaybackFeedbackTest {

    @Before
    fun setUp() {
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ -> throw IOException("feedback offline lab") }
    }

    @After
    fun tearDown() {
        TsfContainer.resetForTests()
        NetworkRuntime.fetchImpl = null
    }

    private fun boot(): TsfContainer.Runtime =
        TsfContainer.init(RuntimeEnvironment.getApplication())

    private suspend fun corrections(runtime: TsfContainer.Runtime): Corrections? =
        runtime.ledgerStore.getKV<Corrections>(TrustKeys.CORRECTIONS)

    private fun feedbackTrack(id: String, artist: String): Track = Track(
        id = id,
        title = "Song $id",
        artist = artist,
        artwork = "https://art/$id.jpg",
        duration = 200.0,
        source = TrackSource.SAAVN,
        artistId = "artist-$id",
        saavnId = id,
        streamUrl = "https://stream/$id/audio.mp4",
        language = "hindi",
        genre = "pop",
        year = 2024,
    )

    private suspend fun awaitUntil(
        timeoutMs: Long = 5_000L,
        condition: suspend () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(20L)
        }
    }

    @Test
    fun boostArtistNormalizesKeyWritesFactorTwoAndArtistAffinitySeesIt() = runBlocking {
        val runtime = boot()
        val now = System.currentTimeMillis()
        val profile = emptyProfile(now)
        profile.artists["arijit singh"] = AffinityEntry(
            w = 100.0,
            lastEventTs = now,
            evidenceCount = 5,
        )
        runtime.profile.value = profile

        assertTrue(runtime.playback.boostArtist("  Arijit Singh  "))
        val saved = corrections(runtime)!!
        assertEquals(2.0, saved.boosts["arijit singh"] ?: Double.NaN, 0.0)
        assertFalse(saved.boosts.containsKey("  Arijit Singh  "))
        assertEquals(
            kotlin.math.sqrt(100.0) * 2.0,
            artistAffinity(runtime.profile.value, "arijit singh", now),
            1e-9,
        )
    }

    @Test
    fun muteAndBoostUseNormalizedKeysAndMutedArtistIsFiltered() = runBlocking {
        val runtime = boot()
        val now = System.currentTimeMillis()
        val profile = emptyProfile(now)
        profile.artists["arijit singh"] = AffinityEntry(
            w = 100.0,
            lastEventTs = now,
            evidenceCount = 5,
        )
        runtime.profile.value = profile

        // TS muteArtist/boostArtist are independent: mute never erases a boost.
        assertTrue(runtime.playback.boostArtist("Arijit Singh"))
        val boosted = corrections(runtime)!!
        assertEquals(2.0, boosted.boosts["arijit singh"] ?: Double.NaN, 0.0)
        assertTrue(boosted.mutedArtists.isEmpty())

        assertTrue(runtime.playback.muteArtist(" ARIJIT SINGH "))
        val muted = corrections(runtime)!!
        assertTrue("arijit singh" in muted.mutedArtists)
        assertFalse(" ARIJIT SINGH " in muted.mutedArtists)
        assertEquals("mute preserves the existing boost", 2.0, muted.boosts["arijit singh"] ?: Double.NaN, 0.0)
        assertTrue(topArtists(runtime.profile.value, now).none { it.artist == "arijit singh" })

        // Boosting again stores the factor but never unmutes.
        assertTrue(runtime.playback.boostArtist("Arijit Singh"))
        val boostedWhileMuted = corrections(runtime)!!
        assertTrue("arijit singh" in boostedWhileMuted.mutedArtists)
        assertEquals(2.0, boostedWhileMuted.boosts["arijit singh"] ?: Double.NaN, 0.0)
        assertTrue(topArtists(runtime.profile.value, now).none { it.artist == "arijit singh" })

        // TS unmuteArtist removes only the normalized mute; boosts stay intact.
        assertTrue(runtime.playback.unmuteArtist(" ARIJIT SINGH "))
        val unmuted = corrections(runtime)!!
        assertFalse("arijit singh" in unmuted.mutedArtists)
        assertEquals(2.0, unmuted.boosts["arijit singh"] ?: Double.NaN, 0.0)
        assertTrue(topArtists(runtime.profile.value, now).any { it.artist == "arijit singh" })
    }

    @Test
    fun correctionsWithoutRuntimeFailHonestly() = runBlocking {
        val runtime = boot()
        val unbound = AppPlaybackEnv(
            appContext = runtime.appContext,
            store = runtime.store,
            kv = runtime.kv,
            content = runtime.content,
            downloads = runtime.downloads,
            brainFlag = runtime.brainFlag,
            killSwitch = runtime.killSwitch,
            audio = runtime.audio,
            profile = runtime.profile,
            session = runtime.session,
            catalog = runtime.catalog,
        )
        assertFalse(unbound.boostArtist("Nobody"))
        assertFalse(unbound.muteArtist("Nobody"))
        assertFalse(unbound.unmuteArtist("Nobody"))
        assertNull(corrections(runtime))
    }

    @Test
    fun concurrentCorrectionsDoNotLoseUpdates() = runBlocking {
        val runtime = boot()
        val names = (0 until 12).map { "Artist $it" }
        coroutineScope {
            for (name in names) {
                launch(Dispatchers.Default) { runtime.playback.muteArtist(name) }
            }
        }
        val saved = corrections(runtime)!!
        for (name in names) {
            assertTrue("missing ${name.lowercase()}: ${saved.mutedArtists}", name.lowercase() in saved.mutedArtists)
        }
        assertEquals(names.size, saved.mutedArtists.size)
    }

    @Test
    fun notForMeBlocksTrackImmediatelyPersistsAndSchedulesRebuild() = runBlocking {
        val runtime = boot()
        runtime.warmUp()
        awaitUntil {
            runtime.ledgerStore.getKV<TasteProfile>(TrustKeys.PROFILE_SNAPSHOT) != null
        }
        val staleBuiltAt = System.currentTimeMillis() - 60_000L
        runtime.profile.value = emptyProfile(staleBuiltAt)

        val blocked = feedbackTrack("nfb-1", "Blocked Artist")
        val allowed = feedbackTrack("nfb-2", "Allowed Artist")
        assertTrue(runtime.playback.notForMe(blocked))

        // C15: the live profile blocks immediately — no rebuild round-trip.
        assertTrue(
            "notForMe must add the id to profile.corrections.mutedTracks immediately",
            blocked.id in runtime.profile.value.corrections.mutedTracks,
        )
        // Persisted corrections + the ledger signal both landed.
        val saved = corrections(runtime)!!
        assertTrue(blocked.id in saved.mutedTracks)
        assertTrue(
            runtime.ledgerStore.getEvents().any {
                it.type == EventType.NOT_FOR_ME && it.trackId == blocked.id
            },
        )

        // Decide excludes the muted track immediately while a non-muted track
        // still passes through the same candidate pool.
        val features = TrackFeatures(
            energy = 0.5,
            valence = 0.5,
            tempoClass = TempoClass.MID,
            confidence = 0.8,
            source = FeatureSource.METADATA,
        )
        fun candidate(track: Track) = Candidate(
            trackId = track.id,
            artist = track.artist,
            genre = "pop",
            features = features,
            pool = CandidatePool.AFFINITY,
        )
        val now = System.currentTimeMillis()
        val deps = EngineDeps(
            profile = runtime.profile.value,
            session = SessionBrain(now).state,
            now = now,
        )
        val ctx = DecisionContext(
            surface = SourceSurface.USER_QUEUE,
            block = BlockName.EVENING,
            dayKind = DayKind.WEEKDAY,
            seedTrackIds = emptyList(),
            seedArtists = emptyList(),
            requested = 2,
        )
        val picked = decide(listOf(candidate(blocked), candidate(allowed)), ctx, deps)
        assertTrue("muted track must be excluded by decide", picked.none { it.trackId == blocked.id })
        assertTrue("other tracks must still be served", picked.any { it.trackId == allowed.id })
        assertTrue(
            "a pool containing only the muted track must serve nothing",
            decide(listOf(candidate(blocked)), ctx.copy(requested = 1), deps).isEmpty(),
        )

        // Repeated calls are idempotent on mutedTracks.
        assertTrue(runtime.playback.notForMe(blocked))
        assertEquals(1, corrections(runtime)!!.mutedTracks.count { it == blocked.id })

        // The deferred rebuild runs and persists a new snapshot carrying the block.
        awaitUntil(timeoutMs = 10_000L) {
            val snap = runtime.ledgerStore.getKV<TasteProfile>(TrustKeys.PROFILE_SNAPSHOT)
            snap != null &&
                snap.builtAt > staleBuiltAt &&
                snap.corrections.mutedTracks.contains(blocked.id)
        }
        awaitUntil(timeoutMs = 10_000L) {
            runtime.profile.value.builtAt > staleBuiltAt &&
                runtime.profile.value.corrections.mutedTracks.contains(blocked.id)
        }
        val reloaded = loadProfileSnapshot(runtime.ledgerStore, System.currentTimeMillis())
        assertTrue(blocked.id in reloaded.corrections.mutedTracks)

        // Survives a real process-style reload over the same persisted stores.
        TsfContainer.resetForTests()
        val rebooted = boot()
        rebooted.warmUp()
        assertTrue(
            "corrections must survive reload/rebuild",
            blocked.id in rebooted.profile.value.corrections.mutedTracks,
        )
    }

    @Test
    fun realQueuePlaybackRecordsListenRecentsPlayCountSessionBanditAndProfile() = runBlocking {
        val runtime = boot()
        runtime.warmUp()
        awaitUntil {
            runtime.ledgerStore.getKV<TasteProfile>(TrustKeys.PROFILE_SNAPSHOT) != null
        }
        // The activity lifecycle sets the shared ownership state to active;
        // with the app in the foreground the provider owns transitions.
        runtime.setAppState("active")
        assertEquals("active", runtime.appState)

        val first = feedbackTrack("fb-1", "Artist One")
        val second = feedbackTrack("fb-2", "Artist Two")
        val played = runtime.audio.controller.playQueue(
            listOf(first, second),
            0,
            SourceSurface.USER_PLAYLIST,
        )
        assertEquals(2, played)
        awaitUntil {
            runtime.audio.controller.ui.value.active?.id == "fb-1" &&
                runtime.store.getPlayCounts()["fb-1"]?.count == 1 &&
                runtime.store.getRecents().any { it.id == "fb-1" }
        }
        assertTrue(runtime.session.state.window.isEmpty())

        // next() moves the real engine; the active-track callback finalizes
        // track 1 (one graded listen row) and instruments track 2 once.
        runtime.audio.controller.next()
        awaitUntil {
            runtime.audio.controller.ui.value.active?.id == "fb-2" &&
                runtime.ledgerStore.getListens().any { it.trackId == "fb-1" } &&
                runtime.profile.value.skipProfiles.containsKey("fb-1")
        }

        val listens = runtime.ledgerStore.getListens()
        val finished = listens.single { it.trackId == "fb-1" }
        assertEquals(ListenGrade.INSTANT_REJECT, finished.grade)
        assertEquals("fb-1", finished.trackId)
        assertEquals(listOf("fb-2", "fb-1"), runtime.store.getRecents().take(2).map { it.id })
        assertEquals(1, runtime.store.getPlayCounts()["fb-1"]?.count)
        assertEquals(1, runtime.store.getPlayCounts()["fb-2"]?.count)

        // Session brain received the finalized listen; the readout reflects it.
        assertEquals(1, runtime.session.state.window.size)
        assertEquals("fb-1", runtime.session.state.window.single().trackId)
        val readout = runtime.playback.sessionReadout()
        assertEquals(1, readout.listens)
        assertEquals("WARMUP", readout.vibe)

        // Bandit observed the finalized record (negative evidence -> beta bump)
        // and the serialized profile rebuild persisted the learned skip profile.
        val trackArm = runtime.bandit.trackArm("fb-1")
        assertTrue(trackArm != null && trackArm.beta > 1.0)
        val artistArm = runtime.bandit.artistArm("Artist One")
        assertTrue(artistArm != null && artistArm.beta > 1.0)
        // scheduleFlushAsync persists the observed arms after the debounce;
        // a reopened production database reads them back through its codec.
        val verifyDb = MindbeatDb(File(runtime.appContext.filesDir, "mindbeat.db").absolutePath)
        try {
            val persistedKv = SqliteBanditKV(verifyDb)
            awaitUntil(timeoutMs = 7_000L) {
                val persisted = persistedKv.get("banditArms")
                (persisted?.get("t:fb-1")?.beta ?: 0.0) > 1.0 &&
                    (persisted?.get("a:artist one")?.beta ?: 0.0) > 1.0
            }
        } finally {
            verifyDb.close()
        }
        val snapshot = runtime.ledgerStore.getKV<TasteProfile>(TrustKeys.PROFILE_SNAPSHOT)
        assertTrue(snapshot != null && snapshot.skipProfiles.containsKey("fb-1"))
        // Still one open listen (track 2) and exactly one finalized backing row.
        assertEquals(1, runtime.ledgerStore.getListens().size)
    }
}
