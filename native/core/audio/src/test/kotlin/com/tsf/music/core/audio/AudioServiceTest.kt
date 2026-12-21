package com.tsf.music.core.audio

import com.tsf.music.core.database.TsfStore
import com.tsf.music.core.mindbeat.BakedFeatures
import com.tsf.music.core.mindbeat.MapFeatureTable
import com.tsf.music.core.mindbeat.recordingKeyOf
import com.tsf.music.core.mindbeat.resetFeatureTableForTests
import com.tsf.music.core.mindbeat.setFeatureTableForTests
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** D16–D19 — headless service: remotes, 1s tick, stale URLs, queue end. */
class AudioServiceTest {
    @BeforeEach
    fun reset() {
        VolumeBus.resetForTests()
        PrewarmCore.resetForTests()
        AudioLog.resetForTests()
        resetFeatureTableForTests()
    }

    @AfterEach
    fun resetAfter() {
        resetFeatureTableForTests()
    }

    private fun deps(
        store: TsfStore = testStore(),
        bridge: FakeBridge = FakeBridge(),
        appState: String = "background",
        autoplay: () -> Boolean = { true },
        refreshSaavn: suspend (Track) -> String? = { null },
        refreshYt: suspend (Track) -> String? = { null },
        resolve: (Track) -> String? = { it.streamUrl },
    ) = ServiceDeps(
        store = store,
        bridge = bridge,
        appState = { appState },
        getAutoplay = autoplay,
        refreshSaavnUrl = refreshSaavn,
        refreshYtUrl = refreshYt,
        resolveStreamUrl = resolve,
        waitMs = {},
    )

    @Test
    fun D16_remote_handlers_duck_and_lazy_idempotent_headless_init() = runBlocking {
        val kv = MemoryKv()
        val store = testStore(kv)
        store.setPlaybackRateSetting(1.5)
        store.setCrossfadeSeconds(6)
        store.setSmartVolumeSetting(true)
        val engine = FakeAudioEngine()
        val bridge = FakeBridge()
        val svc = PlaybackServiceCore(engine, deps(store = store, bridge = bridge))

        svc.initHeadless()
        assertTrue(svc.headlessInitialized)
        assertEquals(1.5, engine.rate)
        svc.initHeadless()
        assertEquals(1, engine.log.count { it.startsWith("rate:") })

        svc.remotePlay()
        assertTrue(engine.playing)
        svc.remotePause()
        assertFalse(engine.playing)
        svc.remoteNext()
        assertTrue(bridge.events.contains("pendingSkip"))
        assertTrue(engine.log.contains("next"))
        svc.remotePrevious()
        assertTrue(engine.log.contains("prev"))
        svc.remoteSeek(-100L)
        assertTrue(engine.log.contains("seek:0"))
        val beforeDuck = engine.log.size
        svc.remoteDuck(true)
        assertTrue(engine.log.contains("pause"))
        svc.remoteDuck(false)
        assertEquals(beforeDuck + 1, engine.log.size)
    }

    @Test
    fun D17_one_second_tick_instruments_headless_and_caps_ratios() = runBlocking {
        val engine = FakeAudioEngine().apply {
            q.add(audioTrack("a"))
            idx = 0
            dur = 200_000L
        }
        val bridge = FakeBridge()
        val svc = PlaybackServiceCore(engine, deps(bridge = bridge, appState = "background"))
        svc.onTick(100_000L, 200_000L)
        assertEquals(1, svc.radioListenRatioCount)
        assertTrue(bridge.events.contains("finished:false:jump"))
        assertTrue(bridge.events.any { it.startsWith("started:a:") })
        assertEquals(0, svc.radioServedSnapshot) // the active row is not recommended
        // Every 1s tick feeds the ledger heartbeat with the position in ms;
        // the ledger batches them at its own 10s cadence (TS parity).
        assertTrue(bridge.events.contains("heartbeat:100000.0"))

        repeat(410) { svc.onTick(100_000L, 200_000L) }
        assertEquals(400, svc.radioListenRatioCount)
        assertEquals(411, bridge.events.count { it.startsWith("heartbeat:") })

        svc.onPlaybackError() // no-op on a fresh saavn row with a null refresh (skips, but safe)
        assertFalse(svc.refreshing)
    }

    @Test
    fun D16_remote_next_records_current_track_before_skip() = runBlocking {
        val engine = FakeAudioEngine().apply {
            q.addAll(listOf(audioTrack("a"), audioTrack("b")))
            idx = 0
        }
        val bridge = FakeBridge()
        val svc = PlaybackServiceCore(engine, deps(bridge = bridge, appState = "background"))
        svc.remoteNext()
        assertEquals("a", svc.lastTrackId)
        assertEquals(1, engine.idx)
        // The next tick instruments b's jump from a (lastTrackId was seeded
        // with the pre-skip track, not the post-skip one).
        svc.onTick(1_000L, 200_000L)
        assertTrue(bridge.events.any { it == "finished:false:jump" })
        assertTrue(bridge.events.any { it.startsWith("started:b:") })
    }

    @Test
    fun D18_stale_url_single_flight_itunes_skip_yt_refresh_dead_skip() = runBlocking {
        // iTunes is never refreshed
        val engine = FakeAudioEngine().apply {
            q.add(audioTrack("it", source = TrackSource.ITUNES))
            idx = 0
        }
        var refreshes = 0
        val svc = PlaybackServiceCore(
            engine,
            deps(refreshSaavn = { refreshes += 1; "https://fresh" }, refreshYt = { refreshes += 1; "https://fresh" }),
        )
        svc.onPlaybackError()
        assertEquals(0, refreshes)
        assertFalse(engine.log.any { it == "next" || it.startsWith("loadAndPlay") })

        // YT refresh resolves the SAME track
        val ytEngine = FakeAudioEngine().apply {
            q.add(audioTrack("yt", source = TrackSource.YOUTUBE))
            idx = 0
        }
        val ytSvc = PlaybackServiceCore(
            ytEngine,
            deps(refreshYt = { "https://yt/fresh" }),
        )
        ytSvc.onPlaybackError()
        assertTrue(ytEngine.log.contains("loadAndPlay:yt:https://yt/fresh"))

        // dead URL → skipToNext, and the single-flight latch is released
        val deadEngine = FakeAudioEngine().apply {
            q.add(audioTrack("dead"))
            idx = 0
        }
        val deadSvc = PlaybackServiceCore(deadEngine, deps(refreshSaavn = { null }))
        deadSvc.onPlaybackError()
        assertTrue(deadEngine.log.contains("next"))
        assertFalse(deadSvc.refreshing)
    }

    @Test
    fun D17_headless_transition_uses_per_track_replay_gain_like_service_ts() = runBlocking {
        val rows = mapOf(
            recordingKeyOf("Song a", "Artist-a") to BakedFeatures(e = 0.5, v = 0.5, d = 0.5, l = -10.0),
            recordingKeyOf("Song b", "Artist-b") to BakedFeatures(e = 0.5, v = 0.5, d = 0.5, l = -20.0),
        )
        setFeatureTableForTests(MapFeatureTable("test", "2026-12-20", rows))
        val engine = FakeAudioEngine().apply {
            q.addAll(listOf(audioTrack("a", album = "Record"), audioTrack("b", album = "Record")))
            idx = 0
            dur = 200_000L
        }
        assertTrue(ReplayGainCore.isSingleAlbumQueue(engine.q[0], engine.q))
        val svc = PlaybackServiceCore(engine, deps(appState = "background"))
        svc.onTick(1_000L, 200_000L)
        assertEquals(
            ReplayGainCore.replayGainFactor(-10.0),
            VolumeBus.currentReplayGainFactor(),
            1e-12,
        )
        val albumFactor = ReplayGainCore.gainToLinear(
            ReplayGainCore.computeAlbumGain(listOf(-10.0, -20.0)),
        )
        assertTrue(kotlin.math.abs(albumFactor - VolumeBus.currentReplayGainFactor()) > 0.1)
    }

    @Test
    fun D24_headless_service_picks_up_smart_volume_toggle_on_tick() = runBlocking {
        val rows = mapOf(
            recordingKeyOf("Song banger", "Artist-banger") to BakedFeatures(e = 1.0, v = 0.5, d = 0.5),
        )
        setFeatureTableForTests(MapFeatureTable("test", "2026-12-21", rows))
        try {
            val store = testStore()
            store.setSmartVolumeSetting(true)
            val writes = ArrayList<Double>()
            VolumeBus.writer = { writes.add(it) }
            val track = audioTrack("banger", artist = "Artist-banger")
            val engine = FakeAudioEngine().apply {
                q.add(track)
                idx = 0
                dur = 200_000L
            }
            val svc = PlaybackServiceCore(engine, deps(store = store, appState = "background"))
            svc.initHeadless()
            svc.onTick(1_000L, 200_000L)
            assertEquals(0.82, VolumeBus.currentSmartVolumeMultiplier(), 1e-12)
            assertEquals(0.82, writes.last(), 1e-12)

            // Production store-only toggle is observed on the next tick.
            store.setSmartVolumeSetting(false)
            svc.onTick(2_000L, 200_000L)
            assertEquals(1.0, VolumeBus.currentSmartVolumeMultiplier(), 1e-12)
            assertEquals(1.0, writes.last(), 1e-12)

            // Direct service seam applies immediately (ON curve, OFF 1.0).
            svc.setSmartVolume(true)
            assertEquals(0.82, VolumeBus.currentSmartVolumeMultiplier(), 1e-12)
            assertEquals(0.82, writes.last(), 1e-12)
            svc.setSmartVolume(false)
            assertEquals(1.0, VolumeBus.currentSmartVolumeMultiplier(), 1e-12)
            assertEquals(1.0, writes.last(), 1e-12)
            assertEquals(false, store.getSmartVolumeSetting())
        } finally {
            resetFeatureTableForTests()
        }
    }

    @Test
    fun D24_foreground_service_tick_preserves_provider_smart_volume_curve() = runBlocking {
        val rows = mapOf(
            recordingKeyOf("Song banger", "Artist-banger") to BakedFeatures(e = 1.0, v = 0.5, d = 0.5),
        )
        setFeatureTableForTests(MapFeatureTable("test", "2026-12-21", rows))
        try {
            val store = testStore()
            store.setSmartVolumeSetting(true)
            val track = audioTrack("banger", artist = "Artist-banger")
            val engine = FakeAudioEngine().apply {
                q.add(track)
                idx = 0
                dur = 200_000L
            }
            val controller = PlayerControllerCore(
                engine,
                ControllerDeps(
                    store = store,
                    bridge = FakeBridge(),
                    now = { 1_000L },
                    sdkInt = 33,
                    requestNotificationPermission = {},
                    waitMs = {},
                    getDownloadIndex = { emptyList() },
                    getSongById = { null },
                    ytStreamUrlForTrack = { null },
                    resolveStreamUrl = { it.streamUrl },
                    loadPersistedQueue = { null },
                    onQueueChanged = { _, _ -> },
                    recommendations = { _, _ -> emptyList() },
                    toast = { _, _ -> },
                    setTimer = { _, _ -> Any() },
                    clearTimer = {},
                ),
            )
            assertTrue(controller.handleActiveTrackChange(track, "active"))
            assertEquals(0.82, VolumeBus.currentSmartVolumeMultiplier(), 1e-12)

            val service = PlaybackServiceCore(engine, deps(store = store, appState = "foreground"))
            service.onTick(1_000L, 200_000L)
            assertEquals(0.82, VolumeBus.currentSmartVolumeMultiplier(), 1e-12)

            store.setSmartVolumeSetting(false)
            service.onTick(2_000L, 200_000L)
            controller.updateProgress(2_000L, 200_000L, true)
            assertEquals(1.0, VolumeBus.currentSmartVolumeMultiplier(), 1e-12)
        } finally {
            resetFeatureTableForTests()
        }
    }

    @Test
    fun D19_autoplay_seed_station_ended_and_legacy_fallback() = runBlocking {
        val offEngine = FakeAudioEngine().apply { q.add(audioTrack("t")) }
        val off = PlaybackServiceCore(offEngine, deps(autoplay = { false }))
        off.onQueueEnded()
        assertFalse(offEngine.log.any { it.startsWith("add@") })

        val bridge = FakeBridge().apply {
            radioResult = listOf(audioTrack("t"), audioTrack("r1"))
        }
        val engine = FakeAudioEngine().apply { q.add(audioTrack("t")) }
        val svc = PlaybackServiceCore(
            engine,
            deps(
                bridge = bridge,
                resolve = { if (it.id == "r1") "https://r1" else null },
            ),
        )
        svc.onQueueEnded()
        assertTrue(engine.log.any { it.startsWith("add@") && it.contains("r1") })
        assertTrue(engine.log.contains("play"))
        assertTrue(bridge.events.any { it.startsWith("radio:t:10") })
        assertFalse(svc.extending)

        // a closed radio session reports STATION_ENDED with the mean ratio
        val recEngine = FakeAudioEngine().apply {
            q.add(audioTrack("rec", recommended = true))
            idx = 0
            dur = 200_000L
        }
        val recBridge = FakeBridge()
        val recSvc = PlaybackServiceCore(recEngine, deps(bridge = recBridge, appState = "background"))
        recSvc.onTick(100_000L, 200_000L)
        assertEquals(1, recSvc.radioServedSnapshot)
        recSvc.onQueueEnded()
        assertTrue(recBridge.events.any { it.startsWith("stationEnded:1:0.5") })

        // v2.1 fallback when the primary radio generator is empty
        val legacyBridge = FakeBridge().apply {
            legacyRadioResult = listOf(audioTrack("legacy"))
        }
        val legacyEngine = FakeAudioEngine().apply { q.add(audioTrack("t")) }
        val legacySvc = PlaybackServiceCore(
            legacyEngine,
            deps(bridge = legacyBridge, resolve = { "https://legacy" }),
        )
        legacySvc.onQueueEnded()
        assertTrue(legacyBridge.events.any { it.startsWith("legacyRadio:t:10") })
        assertTrue(legacyEngine.log.any { it.contains("legacy") })
    }
}
