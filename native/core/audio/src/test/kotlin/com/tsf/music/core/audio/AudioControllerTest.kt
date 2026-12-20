package com.tsf.music.core.audio

import com.tsf.music.core.database.TsfStore
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** D1–D14 — controller behavior against the stable engine/bridge seams. */
class AudioControllerTest {
    private lateinit var toasts: ArrayList<String>
    private lateinit var waits: ArrayList<Long>

    @BeforeEach
    fun reset() {
        VolumeBus.resetForTests()
        PrewarmCore.resetForTests()
        SaavnRescueCore.resetForTests()
        toasts = ArrayList()
        waits = ArrayList()
    }

    private fun deps(
        store: TsfStore = testStore(),
        bridge: FakeBridge = FakeBridge(),
        loadPersisted: suspend () -> QueuePersistenceCore.LoadedQueue? = { null },
        resolve: (Track) -> String? = { it.streamUrl },
        ytResolve: suspend (Track) -> String? = { null },
        getDownloadIndex: suspend () -> List<Track> = { emptyList() },
    ) = ControllerDeps(
        store = store,
        bridge = bridge,
        now = { 1_000L },
        sdkInt = 33,
        requestNotificationPermission = {},
        waitMs = { waits.add(it) },
        getDownloadIndex = getDownloadIndex,
        getSongById = { null },
        ytStreamUrlForTrack = ytResolve,
        resolveStreamUrl = resolve,
        loadPersistedQueue = loadPersisted,
        onQueueChanged = { _, _ -> },
        recommendations = { _, _ -> emptyList() },
        toast = { message, _ -> toasts.add(message) },
    )

    @Test
    fun D1_setup_failure_never_cached_and_capabilities() {
        val engine = FakeAudioEngine().apply { failSetupOnce = true }
        val c = PlayerControllerCore(engine, deps())
        assertEquals(PlayerCapabilities.FULL, c.capabilities)
        assertEquals(PlayerCapabilities.COMPACT, c.compactCapabilities)
        var threw = false
        try {
            runBlocking { c.ensureSetup() }
        } catch (t: Throwable) {
            threw = true
        }
        assertTrue(threw)
        assertEquals(1, c.setupAttempts)
        assertEquals(1, c.setupFailures)
        runBlocking { c.ensureSetup() }
        assertEquals(2, c.setupAttempts)
        assertEquals(1, c.setupFailures)
    }

    @Test
    fun D2_progress_lives_outside_queue_recomposition() {
        val c = PlayerControllerCore(FakeAudioEngine(), deps())
        c.updateProgress(1_234L, 200_000L, true)
        assertEquals(1_234L, c.progress.value.positionMs)
        assertEquals(200_000L, c.progress.value.durationMs)
        assertTrue(c.progress.value.isPlaying)
        assertEquals(0, c.ui.value.queue.size)
        c.updateProgress(-5L, 0L, false)
        assertEquals(0L, c.progress.value.positionMs)
        assertEquals(0L, c.progress.value.durationMs)
    }

    @Test
    fun D3_boot_engine_first_then_persisted_with_one_shot_active_handoff() = runBlocking {
        val engine = FakeAudioEngine()
        val saved = QueuePersistenceCore.LoadedQueue(
            listOf(audioTrack("a1"), audioTrack("a2")),
            "a2",
            1_000L,
        )
        val c = PlayerControllerCore(engine, deps(loadPersisted = { saved }))
        c.boot()
        assertEquals(listOf("a1", "a2"), c.ui.value.queue.map { it.id })
        assertNull(c.ui.value.active)
        assertFalse(c.ui.value.isPlaying)
        assertEquals("a2", c.restoredActiveIdSnapshot)
        c.togglePlay()
        assertNull(c.restoredActiveIdSnapshot)
        assertEquals("a2", engine.q.getOrNull(engine.idx ?: -1)?.id)

        // a surviving engine queue wins: persisted restore is not consulted
        val engine2 = FakeAudioEngine().apply {
            q.addAll(listOf(audioTrack("live")))
            idx = 0
        }
        var loads = 0
        val c2 = PlayerControllerCore(engine2, deps(loadPersisted = { loads += 1; null }))
        c2.boot()
        assertEquals(0, loads)
        assertEquals(listOf("live"), c2.ui.value.queue.map { it.id })
    }

    @Test
    fun D4_play_queue_returns_zero_on_honest_failures_and_never_plays_wrong_row() = runBlocking {
        val engine = FakeAudioEngine()
        val noUrl = audioTrack("no", streamUrl = null)
        val yes = audioTrack("yes")
        val c = PlayerControllerCore(engine, deps())
        assertEquals(1, c.playQueue(listOf(noUrl, yes), 1))
        assertEquals(listOf("yes"), engine.q.map { it.id })
        // wanted row itself was dropped: NEVER play a different song
        assertEquals(0, c.playQueue(listOf(noUrl, yes), 0))
        assertEquals(listOf("yes"), engine.q.map { it.id })
        assertEquals(0, c.playQueue(emptyList(), 0))
    }

    @Test
    fun D5_build_playable_ladder_download_uri_wins() = runBlocking {
        val engine = FakeAudioEngine()
        val row = audioTrack("local", localUri = "file:///row.m4a", streamUrl = "https://row")
        val downloaded = audioTrack("local", localUri = "file:///download.m4a")
        val c = PlayerControllerCore(engine, deps(getDownloadIndex = { listOf(downloaded) }))
        assertEquals(1, c.playQueue(listOf(row), 0))
        assertEquals("file:///download.m4a", engine.q[0].localUri)
        assertEquals("file:///download.m4a", engine.q[0].streamUrl)
    }

    @Test
    fun D6_youtube_second_chance_single_retry_then_honest_toast() = runBlocking {
        val engine = FakeAudioEngine()
        val yt = audioTrack("yt", source = TrackSource.YOUTUBE, streamUrl = null)
        var calls = 0
        val c = PlayerControllerCore(
            engine,
            deps(ytResolve = {
                calls += 1
                if (calls == 1) null else "https://yt/fresh"
            }),
        )
        assertEquals(1, c.playQueue(listOf(yt), 0))
        assertEquals(listOf(1_200L), waits)
        assertTrue(engine.q[0].streamUrl!!.contains("fresh"))

        val engine2 = FakeAudioEngine()
        val c2 = PlayerControllerCore(engine2, deps(ytResolve = { null }))
        assertEquals(0, c2.playQueue(listOf(yt), 0))
        assertTrue(toasts.any { it.contains("unavailable") })
    }

    @Test
    fun D7_shuffle_only_reorders_upcoming_and_off_restores_original() = runBlocking {
        val engine = FakeAudioEngine()
        val tracks = listOf(audioTrack("t0"), audioTrack("t1"), audioTrack("t2"), audioTrack("t3"))
        val c = PlayerControllerCore(engine, deps())
        c.playQueue(tracks, 0)
        c.setShuffle(true)
        assertEquals("t0", engine.q[0].id)
        assertEquals(tracks.map { it.id }.toSet(), engine.q.map { it.id }.toSet())
        c.setShuffle(false)
        assertEquals(tracks.map { it.id }, engine.q.map { it.id })
    }

    @Test
    fun D8_smart_shuffle_interleaves_recs_and_off_removes_them() = runBlocking {
        val engine = FakeAudioEngine().apply {
            q.addAll(listOf(audioTrack("t0"), audioTrack("t1"), audioTrack("t2")))
            idx = 0
        }
        val bridge = FakeBridge().apply {
            shuffleResult = listOf(audioTrack("r1"), audioTrack("r2"))
        }
        val c = PlayerControllerCore(engine, deps(bridge = bridge))
        c.setSmartShuffle(true)
        assertEquals(listOf("t0", "r1", "t1", "r2", "t2"), engine.q.map { it.id })
        assertTrue(engine.q[1].isRecommended)
        assertTrue(engine.q[3].isRecommended)
        c.setSmartShuffle(false)
        assertEquals(listOf("t0", "t1", "t2"), engine.q.map { it.id })
    }

    @Test
    fun D9_repeat_cycle_prev_threshold_and_evidence_seek() = runBlocking {
        val engine = FakeAudioEngine()
        val bridge = FakeBridge()
        val c = PlayerControllerCore(engine, deps(bridge = bridge))
        c.cycleRepeat()
        assertEquals(RepeatMode.QUEUE, c.ui.value.repeat)
        c.cycleRepeat()
        assertEquals(RepeatMode.TRACK, c.ui.value.repeat)
        c.cycleRepeat()
        assertEquals(RepeatMode.OFF, c.ui.value.repeat)

        engine.pos = 5_000L
        c.prev()
        assertEquals("seek:0", engine.log.last())
        engine.pos = 1_000L
        c.prev()
        assertEquals("prev", engine.log.last())
        c.seek(1_234L)
        assertEquals("seek:1234", engine.log.last())
        assertTrue(bridge.events.any { it.startsWith("seek:1000:1234") })
    }

    @Test
    fun D10_play_next_pins_and_remove_unpins() = runBlocking {
        val engine = FakeAudioEngine()
        val c = PlayerControllerCore(engine, deps())
        c.playQueue(listOf(audioTrack("t0"), audioTrack("t1")), 0)
        val extra = audioTrack("extra")
        assertTrue(c.playNext(extra))
        assertTrue(c.pinnedIdsSnapshot.contains("extra"))
        assertEquals("extra", engine.q[(engine.idx ?: 0) + 1].id)
        assertTrue(c.removeFromQueue("extra"))
        assertFalse(c.pinnedIdsSnapshot.contains("extra"))
    }

    @Test
    fun D13_recents_and_playcounts_single_push_per_track() = runBlocking {
        val store = testStore()
        val c = PlayerControllerCore(FakeAudioEngine(), deps(store = store))
        c.handleActiveTrackChange(audioTrack("a"), "active")
        c.handleActiveTrackChange(audioTrack("a"), "active") // same id: no second push
        c.handleActiveTrackChange(audioTrack("b"), "active")
        assertEquals(1, store.getRecents().count { it.id == "a" })
        assertEquals(2, store.getRecents().size)
        assertTrue(store.getPlayCounts().containsKey("a"))
        assertTrue(store.getFavorites().none { it.id == "a" })
    }

    @Test
    fun D37_playback_rate_reapplied_after_queue_reset() = runBlocking {
        val store = testStore().apply { setPlaybackRate(1.37) } // snaps to 1.25
        val engine = FakeAudioEngine()
        val c = PlayerControllerCore(engine, deps(store = store))
        assertEquals(1, c.playQueue(listOf(audioTrack("a")), 0))
        assertEquals(1.25, engine.rate, 0.0)
        // reset/add/skip/play happen first, then the persisted rate is restored
        assertEquals("rate:1.25", engine.log.last())

        // A queue reset that resets the engine rate still ends at the persisted rate.
        engine.rate = 1.0
        assertEquals(1, c.playQueue(listOf(audioTrack("b")), 0))
        assertEquals(1.25, engine.rate, 0.0)
    }

    @Test
    fun D14_foreground_only_instruments_transitions() = runBlocking {
        val bridge = FakeBridge()
        val c = PlayerControllerCore(FakeAudioEngine(), deps(bridge = bridge))
        assertFalse(c.handleActiveTrackChange(audioTrack("a"), "background"))
        assertEquals(0, bridge.events.count { it.startsWith("started") })
        assertTrue(c.handleActiveTrackChange(audioTrack("b"), "active"))
        assertTrue(bridge.events.any { it.startsWith("started:b:") })
        assertFalse(c.handleActiveTrackChange(audioTrack("b"), "active")) // phantom skip guard
        assertEquals(1, bridge.events.count { it.startsWith("started") })
        assertTrue(bridge.events.any { it.startsWith("finished:") })
    }
}
