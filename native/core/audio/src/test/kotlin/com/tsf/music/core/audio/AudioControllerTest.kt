package com.tsf.music.core.audio

import com.tsf.music.core.database.TsfStore
import com.tsf.music.core.mindbeat.BakedFeatures
import com.tsf.music.core.mindbeat.MapFeatureTable
import com.tsf.music.core.mindbeat.estimateFeatures
import com.tsf.music.core.mindbeat.recordingKeyOf
import com.tsf.music.core.mindbeat.resetFeatureTableForTests
import com.tsf.music.core.mindbeat.setFeatureTableForTests
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** D1–D14 — controller behavior against the stable engine/bridge seams. */
class AudioControllerTest {
    private class ManualTimers {
        class Entry(val delayMs: Long, val fn: () -> Unit) {
            var canceled: Boolean = false
        }
        val scheduled = ArrayList<Entry>()
        fun setTimer(fn: () -> Unit, delayMs: Long): Any =
            Entry(delayMs, fn).also { scheduled.add(it) }
        fun clearTimer(handle: Any) {
            (handle as Entry).canceled = true
        }
    }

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
        setTimer: (fn: () -> Unit, delayMs: Long) -> Any = { _, _ -> Any() },
        clearTimer: (Any) -> Unit = {},
        perfMark: (String) -> Unit = {},
        onQueueChanged: (List<Track>, String?) -> Unit = { _, _ -> },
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
        onQueueChanged = onQueueChanged,
        recommendations = { _, _ -> emptyList() },
        toast = { message, _ -> toasts.add(message) },
        setTimer = setTimer,
        clearTimer = clearTimer,
        perfMark = perfMark,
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
        val store = testStore().apply { setPlaybackRateSetting(1.37) } // snaps to 1.25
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

    // ── Instant tap TTL timer parity (TS staleTimer 8000ms) ──────────

    @Test
    fun optimistic_plant_arms_ttl_and_clears_after_ttl_inflight() = runBlocking {
        val timers = ManualTimers()
        val gate = CompletableDeferred<Unit>()
        val engine = FakeAudioEngine()
        val c = PlayerControllerCore(
            engine,
            deps(
                setTimer = timers::setTimer,
                clearTimer = timers::clearTimer,
                getDownloadIndex = { gate.await(); emptyList() },
            ),
        )
        var result: Int? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            result = c.playQueue(listOf(audioTrack("planted")), 0)
        }
        assertEquals("planted", c.ui.value.optimistic?.id)
        assertEquals(1, timers.scheduled.size)
        assertEquals(AudioTuning.OPTIMISTIC_PLANT_TTL_MS, timers.scheduled[0].delayMs)
        assertFalse(timers.scheduled[0].canceled)

        timers.scheduled[0].fn()
        assertNull(c.ui.value.optimistic)

        gate.complete(Unit)
        job.join()
        assertEquals(1, result)
        assertEquals(listOf("planted"), engine.q.map { it.id })
        assertNull(c.ui.value.optimistic)
    }

    @Test
    fun optimistic_replant_cancels_prior_timer_and_guards_stale_callback() = runBlocking {
        val timers = ManualTimers()
        val gate = CompletableDeferred<Unit>()
        val engine = FakeAudioEngine()
        var downloadCalls = 0
        val c = PlayerControllerCore(
            engine,
            deps(
                setTimer = timers::setTimer,
                clearTimer = timers::clearTimer,
                resolve = { t -> if (t.id == "first") null else t.streamUrl },
                getDownloadIndex = {
                    downloadCalls += 1
                    if (downloadCalls == 2) gate.await()
                    emptyList()
                },
            ),
        )
        // Honest early failure clears the plant but leaves the timer armed
        // (TS staleTimer nuance), so the next plant must cancel it.
        assertEquals(0, c.playQueue(listOf(audioTrack("first", streamUrl = null)), 0))
        assertNull(c.ui.value.optimistic)
        assertEquals(1, timers.scheduled.size)
        assertFalse(timers.scheduled[0].canceled)

        var result: Int? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            result = c.playQueue(listOf(audioTrack("second")), 0)
        }
        assertEquals("second", c.ui.value.optimistic?.id)
        assertEquals(2, timers.scheduled.size)
        assertEquals(AudioTuning.OPTIMISTIC_PLANT_TTL_MS, timers.scheduled[1].delayMs)
        assertTrue(timers.scheduled[0].canceled)
        assertFalse(timers.scheduled[1].canceled)

        // Stale callback from the superseded plant must not clear the newer plant.
        timers.scheduled[0].fn()
        assertEquals("second", c.ui.value.optimistic?.id)
        timers.scheduled[1].fn()
        assertNull(c.ui.value.optimistic)

        gate.complete(Unit)
        job.join()
        assertEquals(1, result)
        assertEquals(listOf("second"), engine.q.map { it.id })
    }

    @Test
    fun optimistic_timer_canceled_on_success() = runBlocking {
        val timers = ManualTimers()
        val gate = CompletableDeferred<Unit>()
        val engine = FakeAudioEngine()
        val c = PlayerControllerCore(
            engine,
            deps(
                setTimer = timers::setTimer,
                clearTimer = timers::clearTimer,
                getDownloadIndex = { gate.await(); emptyList() },
            ),
        )
        var result: Int? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            result = c.playQueue(listOf(audioTrack("ok")), 0)
        }
        assertEquals(1, timers.scheduled.size)
        gate.complete(Unit)
        job.join()
        assertEquals(1, result)
        assertTrue(timers.scheduled[0].canceled)
        assertNull(c.ui.value.optimistic)
        assertEquals(listOf("ok"), engine.q.map { it.id })
    }

    @Test
    fun optimistic_timer_canceled_on_setup_failure() = runBlocking {
        val timers = ManualTimers()
        val engine = FakeAudioEngine().apply { setupFailure = IllegalStateException("setup boom") }
        val c = PlayerControllerCore(
            engine,
            deps(setTimer = timers::setTimer, clearTimer = timers::clearTimer),
        )
        assertEquals(0, c.playQueue(listOf(audioTrack("bad")), 0))
        assertEquals(1, timers.scheduled.size)
        assertTrue(timers.scheduled[0].canceled)
        assertNull(c.ui.value.optimistic)
        assertTrue(engine.q.isEmpty())
    }

    @Test
    fun optimistic_plant_requires_nonempty_track_id_like_ts() = runBlocking {
        val timers = ManualTimers()
        val gate = CompletableDeferred<Unit>()
        val engine = FakeAudioEngine()
        val c = PlayerControllerCore(
            engine,
            deps(
                setTimer = timers::setTimer,
                clearTimer = timers::clearTimer,
                getDownloadIndex = { gate.await(); emptyList() },
            ),
        )
        var result: Int? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            result = c.playQueue(listOf(audioTrack("", streamUrl = null)), 0)
        }
        assertNull(c.ui.value.optimistic)
        assertTrue(timers.scheduled.isEmpty())
        gate.complete(Unit)
        job.join()
        assertEquals(0, result)
        assertTrue(engine.q.isEmpty())
    }

    @Test
    fun next_falls_back_to_plain_skip_when_active_index_read_fails() = runBlocking {
        val engine = FakeAudioEngine().apply {
            q.add(audioTrack("a"))
            idx = 0
            getActiveIndexFailure = IllegalStateException("index dead")
        }
        val bridge = FakeBridge()
        val c = PlayerControllerCore(engine, deps(bridge = bridge))
        c.next()
        assertTrue(engine.log.contains("next"))
        assertFalse(bridge.events.contains("pendingSkip"))
    }

    @Test
    fun next_falls_back_to_plain_skip_when_queue_read_fails() = runBlocking {
        val engine = FakeAudioEngine().apply {
            q.add(audioTrack("a"))
            idx = 0
            getQueueFailure = IllegalStateException("queue dead")
        }
        val bridge = FakeBridge()
        val c = PlayerControllerCore(engine, deps(bridge = bridge))
        c.next()
        assertTrue(engine.log.contains("next"))
        assertFalse(bridge.events.contains("pendingSkip"))
    }

    @Test
    fun next_falls_back_to_plain_skip_when_mark_pending_skip_fails() = runBlocking {
        val engine = FakeAudioEngine().apply {
            q.add(audioTrack("a"))
            idx = 0
        }
        val bridge = FakeBridge().apply {
            markPendingSkipFailure = IllegalStateException("ledger dead")
        }
        val c = PlayerControllerCore(engine, deps(bridge = bridge))
        c.handleActiveTrackChange(audioTrack("a"), "active")
        c.next()
        c.handleActiveTrackChange(audioTrack("b"), "active")
        assertTrue(engine.log.contains("next"))
        assertFalse(bridge.events.contains("pendingSkip"))
        assertTrue(bridge.events.contains("finished:false:jump"))
        assertFalse(bridge.events.contains("finished:true:skip"))
    }

    @Test
    fun next_marks_pending_skip_even_when_active_row_is_missing() = runBlocking {
        val engine = FakeAudioEngine().apply { idx = 3 } // non-null index, empty queue
        val bridge = FakeBridge()
        val c = PlayerControllerCore(engine, deps(bridge = bridge))
        c.handleActiveTrackChange(audioTrack("a"), "active")
        c.next()
        c.handleActiveTrackChange(audioTrack("b"), "active")
        assertTrue(engine.log.contains("next"))
        assertTrue(bridge.events.contains("pendingSkip"))
        assertTrue(bridge.events.contains("finished:true:skip"))
    }

    @Test
    fun next_recommended_skip_failure_attempts_only_one_skip_and_returns() = runBlocking {
        val store = testStore().apply { setSmartShuffle(true) }
        val engine = FakeAudioEngine().apply {
            q.addAll(listOf(audioTrack("rec", recommended = true), audioTrack("b")))
            idx = 0
            skipToNextFailure = IllegalStateException("skip dead")
        }
        val bridge = FakeBridge()
        val c = PlayerControllerCore(engine, deps(store = store, bridge = bridge))
        c.next()
        assertEquals(1, engine.skipToNextCalls)
        assertFalse(engine.log.contains("next"))
        assertTrue(bridge.events.contains("pendingSkip"))
        assertTrue(bridge.events.contains("finished:true:skip"))
        assertTrue(bridge.events.any { it.startsWith("shuffleRecs:") })
    }

    @Test
    fun seek_records_zero_origin_evidence_when_position_read_fails() = runBlocking {
        val engine = FakeAudioEngine().apply {
            pos = 9_000L
            getPositionFailure = IllegalStateException("position dead")
        }
        val bridge = FakeBridge()
        val c = PlayerControllerCore(engine, deps(bridge = bridge))
        c.seek(4_321L)
        assertEquals("seek:4321", engine.log.last())
        assertTrue(bridge.events.contains("seek:0:4321"))
    }

    @Test
    fun D11_optimize_vibe_uses_estimator_features_for_unbaked_tracks() = runBlocking {
        resetFeatureTableForTests()
        try {
            // No baked table ⇒ TS mindbeat.featuresForTrack falls back to the
            // estimator (prior + title rules), NOT the 0.5 missing-energy default.
            val current = audioTrack("cur").copy(title = "Sleep Instrumental") // 0.50 - 0.15 = 0.35
            val p1 = audioTrack("p1").copy(title = "Club Remix") // 0.50 + 0.18 = 0.68
            val p2 = audioTrack("p2").copy(title = "Sad Lullaby") // 0.50 - 0.05 - 0.15 = 0.30
            val p3 = audioTrack("p3").copy(title = "Party Anthem") // 0.50 + 0.15 + 0.12 = 0.77
            val p4 = audioTrack("p4").copy(title = "Acoustic Slowed") // 0.50 - 0.18 = 0.32
            val engine = FakeAudioEngine().apply {
                q.addAll(listOf(current, p1, p2, p3, p4))
                idx = 0
            }
            val c = PlayerControllerCore(engine, deps())
            val result = c.optimizeQueueByVibe()

            // Greedy nearest-neighbor from seed 0.35: p4 (0.32), p2 (0.30),
            // p1 (0.68, forced miss), p3 (0.77). largestStep = 0.38.
            assertEquals(listOf("cur", "p4", "p2", "p1", "p3"), engine.q.map { it.id })
            assertEquals(4, result.count)
            assertEquals(0.38, result.largestStep, 1e-9)
            assertFalse(result.honest)
            assertEquals(listOf("cur", "p4", "p2", "p1", "p3"), c.ui.value.queue.map { it.id })
        } finally {
            resetFeatureTableForTests()
        }
    }

    @Test
    fun D11_optimize_vibe_prefers_baked_energy_over_title_rules() = runBlocking {
        resetFeatureTableForTests()
        try {
            // Baked rows win over title heuristics through the same estimator
            // surface TS uses (mindbeat.featuresForTrack → lookupBakedFeatures).
            val current = audioTrack("cur").copy(title = "Party Anthem") // baked 0.70 (title rule 0.77)
            val p1 = audioTrack("p1").copy(title = "Club Remix") // baked 0.20 (title rule 0.68)
            val p2 = audioTrack("p2").copy(title = "Sad Lullaby") // baked 0.80 (title rule 0.30)
            val p3 = audioTrack("p3").copy(title = "Acoustic Slowed") // unbaked estimator 0.32
            val p4 = audioTrack("p4").copy(title = "Sleep Instrumental") // unbaked estimator 0.35
            val rows = mapOf(
                recordingKeyOf(current.title, current.artist) to BakedFeatures(e = 0.70, v = 0.5, d = 0.5),
                recordingKeyOf(p1.title, p1.artist) to BakedFeatures(e = 0.20, v = 0.5, d = 0.5),
                recordingKeyOf(p2.title, p2.artist) to BakedFeatures(e = 0.80, v = 0.5, d = 0.5),
            )
            setFeatureTableForTests(MapFeatureTable("test", "2026-12-20", rows))
            assertEquals(0.70, estimateFeatures(artist = current.artist, title = current.title).energy, 1e-9)
            assertEquals(0.20, estimateFeatures(artist = p1.artist, title = p1.title).energy, 1e-9)
            assertEquals(0.80, estimateFeatures(artist = p2.artist, title = p2.title).energy, 1e-9)
            assertEquals(0.32, estimateFeatures(artist = p3.artist, title = p3.title).energy, 1e-9)
            assertEquals(0.35, estimateFeatures(artist = p4.artist, title = p4.title).energy, 1e-9)
            val engine = FakeAudioEngine().apply {
                q.addAll(listOf(current, p1, p2, p3, p4))
                idx = 0
            }
            val c = PlayerControllerCore(engine, deps())
            val result = c.optimizeQueueByVibe()

            // Seed 0.70 → p2 (0.80, step .10), then no candidate within 0.25
            // → p4 (0.35, step .45), p3 (0.32, step .03), p1 (0.20, step .12).
            assertEquals(4, result.count)
            assertEquals(listOf("cur", "p2", "p4", "p3", "p1"), engine.q.map { it.id })
            assertEquals(0.45, result.largestStep, 1e-9)
            assertFalse(result.honest)
            assertEquals(listOf("cur", "p2", "p4", "p3", "p1"), c.ui.value.queue.map { it.id })
        } finally {
            resetFeatureTableForTests()
        }
    }

    @Test
    fun D24_smart_volume_toggle_reapplies_live_multiplier_and_writer() = runBlocking {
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
            val c = PlayerControllerCore(engine, deps(store = store))
            assertTrue(c.handleActiveTrackChange(track, "active"))
            assertEquals(0.82, VolumeBus.currentSmartVolumeMultiplier(), 1e-12)
            assertEquals(0.82, writes.last(), 1e-12)

            // Production UI path (store-only write) must be picked up by the
            // service/controller progress tick without waiting for a track change.
            store.setSmartVolumeSetting(false)
            c.updateProgress(1_000L, 200_000L, true)
            assertEquals(1.0, VolumeBus.currentSmartVolumeMultiplier(), 1e-12)
            assertEquals(1.0, writes.last(), 1e-12)
            c.updateProgress(2_000L, 200_000L, true)
            assertEquals(1.0, VolumeBus.currentSmartVolumeMultiplier(), 1e-12)

            // Direct controller seam applies immediately in both directions.
            c.setSmartVolume(true)
            assertEquals(0.82, VolumeBus.currentSmartVolumeMultiplier(), 1e-12)
            assertEquals(0.82, writes.last(), 1e-12)
            assertEquals(true, store.getSmartVolumeSetting())
            c.setSmartVolume(false)
            assertEquals(1.0, VolumeBus.currentSmartVolumeMultiplier(), 1e-12)
            assertEquals(1.0, writes.last(), 1e-12)
            assertEquals(false, store.getSmartVolumeSetting())
        } finally {
            resetFeatureTableForTests()
        }
    }

    @Test
    fun P2_setShuffle_notifies_new_queue_order_and_active() = runBlocking {
        val engine = FakeAudioEngine()
        val seen = ArrayList<Pair<List<String>, String?>>()
        val c = PlayerControllerCore(
            engine,
            deps(onQueueChanged = { q, id -> seen.add(q.map { it.id } to id) }),
        )
        val tracks = (0 until 8).map { audioTrack("t$it", artist = "artist-$it") }
        c.playQueue(tracks, 0)
        val before = c.ui.value.queue.map { it.id }
        seen.clear()

        c.setShuffle(true)

        val after = c.ui.value.queue.map { it.id }
        assertEquals(before.toSet(), after.toSet())
        assertTrue(seen.isNotEmpty())
        assertEquals(after, seen.last().first)
        assertEquals("t0", seen.last().second)
        assertTrue(after != before, "fixture should reorder under spread shuffle")
    }

    @Test
    fun P2_next_notifies_on_plain_and_recommended_skip_branches() = runBlocking {
        val seen = ArrayList<Pair<List<String>, String?>>()
        val engine = FakeAudioEngine().apply {
            q.addAll(listOf(audioTrack("a"), audioTrack("b")))
            idx = 0
        }
        val c = PlayerControllerCore(
            engine,
            deps(onQueueChanged = { q, id -> seen.add(q.map { it.id } to id) }),
        )
        seen.clear()
        c.next()
        assertEquals("b", c.ui.value.active?.id)
        assertEquals(listOf("a", "b") to "b", seen.last())

        val recSeen = ArrayList<Pair<List<String>, String?>>()
        val recStore = testStore().apply { setSmartShuffle(true) }
        val recEngine = FakeAudioEngine().apply {
            q.addAll(listOf(audioTrack("r", recommended = true), audioTrack("t")))
            idx = 0
        }
        val rec = PlayerControllerCore(
            recEngine,
            deps(store = recStore, onQueueChanged = { q, id -> recSeen.add(q.map { it.id } to id) }),
        )
        recSeen.clear()
        rec.next()
        assertEquals("t", rec.ui.value.active?.id)
        assertEquals(listOf("r", "t") to "t", recSeen.last())
    }

    @Test
    fun P2_prev_refreshes_ui_and_notifies_previous_active() = runBlocking {
        val seen = ArrayList<Pair<List<String>, String?>>()
        val engine = FakeAudioEngine().apply {
            q.addAll(listOf(audioTrack("a"), audioTrack("b")))
            idx = 1
            pos = 0L
        }
        val c = PlayerControllerCore(
            engine,
            deps(onQueueChanged = { q, id -> seen.add(q.map { it.id } to id) }),
        )
        c.handleActiveTrackChange(audioTrack("b"), "active")
        seen.clear()

        c.prev()

        assertEquals(0, engine.idx)
        assertEquals("a", c.ui.value.active?.id)
        assertEquals(listOf("a", "b") to "a", seen.last())
    }

    @Test
    fun P2_handleActiveTrackChange_notifies_only_when_active_id_changes() = runBlocking {
        val seen = ArrayList<Pair<List<String>, String?>>()
        val engine = FakeAudioEngine().apply {
            q.addAll(listOf(audioTrack("a"), audioTrack("b")))
            idx = 1
        }
        val c = PlayerControllerCore(
            engine,
            deps(onQueueChanged = { q, id -> seen.add(q.map { it.id } to id) }),
        )
        c.refreshQueue()
        seen.clear()

        assertTrue(c.handleActiveTrackChange(audioTrack("b"), "active"))
        assertEquals(listOf("a", "b") to "b", seen.last())
        val count = seen.size
        assertFalse(c.handleActiveTrackChange(audioTrack("b"), "active"))
        assertEquals(count, seen.size)
    }

    @Test
    fun perfMark_firesPlayRequestAndSkipRequestOnRealPlayerPaths() = runBlocking {
        val marks = ArrayList<String>()
        val engine = FakeAudioEngine()
        val c = PlayerControllerCore(engine, deps(perfMark = { marks.add(it) }))

        // Invalid/empty plays are rejected before any request reaches audio.
        assertEquals(0, c.playQueue(emptyList(), 0))
        assertEquals(0, c.playQueue(listOf(audioTrack("only")), 5))
        assertTrue(marks.isEmpty())

        assertEquals(1, c.playQueue(listOf(audioTrack("p1")), 0))
        assertEquals(listOf("play-request"), marks)

        c.next()
        c.prev()
        assertEquals(listOf("play-request", "skip-request", "skip-request"), marks)
    }

    @Test
    fun D24_smart_volume_toggle_reapplies_current_track_immediately() = runBlocking {
        resetFeatureTableForTests()
        try {
            val banger = audioTrack("banger").copy(title = "Club Banger", artist = "High Energy Artist")
            setFeatureTableForTests(
                MapFeatureTable(
                    "test",
                    "2026-12-20",
                    mapOf(
                        recordingKeyOf("Club Banger", "High Energy Artist") to
                            BakedFeatures(e = 1.0, v = 0.5, d = 0.5),
                    ),
                ),
            )
            val store = testStore().apply { setSmartVolumeSetting(true) }
            val writes = ArrayList<Double>()
            VolumeBus.writer = { writes.add(it) }
            val c = PlayerControllerCore(FakeAudioEngine(), deps(store = store))
            c.handleActiveTrackChange(banger, "active")
            assertEquals(0.82, VolumeBus.currentSmartVolumeMultiplier(), 1e-9)
            assertEquals(0.82, writes.last(), 1e-9)

            // OFF must re-apply exactly 1.0 while preserving an active fade.
            VolumeBus.setFadeFactor("sleep", 0.5)
            c.setSmartVolume(false)
            assertEquals(false, store.getSmartVolumeSetting())
            assertEquals(1.0, VolumeBus.currentSmartVolumeMultiplier(), 1e-9)
            assertEquals(0.5, writes.last(), 1e-9)
            VolumeBus.clearFadeFactor("sleep")

            // ON must lift the same track back to its curve immediately.
            c.setSmartVolume(true)
            assertEquals(true, store.getSmartVolumeSetting())
            assertEquals(0.82, VolumeBus.currentSmartVolumeMultiplier(), 1e-9)
            assertEquals(0.82, writes.last(), 1e-9)
        } finally {
            resetFeatureTableForTests()
        }
    }
}
