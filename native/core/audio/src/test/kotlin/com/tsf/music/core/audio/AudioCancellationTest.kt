package com.tsf.music.core.audio

import com.tsf.music.core.database.TsfStore
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Best-effort catches must never swallow [CancellationException]: cancellation
 * is control flow and has to propagate with the caller's structured
 * concurrency, while recoverable latches either reset (on cancellation) or
 * stay untouched so the next non-cancelled call retries cleanly.
 */
class AudioCancellationTest {
    @BeforeEach
    fun reset() {
        VolumeBus.resetForTests()
        PrewarmCore.resetForTests()
        SaavnRescueCore.resetForTests()
        AudioLog.resetForTests()
    }

    private fun controllerDeps(
        store: TsfStore = testStore(),
        bridge: PlayerMindbeatBridge = FakeBridge(),
        loadPersisted: suspend () -> QueuePersistenceCore.LoadedQueue? = { null },
        resolve: (Track) -> String? = { it.streamUrl },
        ytResolve: suspend (Track) -> String? = { null },
        waitMs: suspend (Long) -> Unit = {},
        requestPermission: suspend () -> Unit = {},
        recommendations: suspend (List<Track>, Int) -> List<Track> = { _, _ -> emptyList() },
        setTimer: (fn: () -> Unit, delayMs: Long) -> Any = { _, _ -> Any() },
        clearTimer: (Any) -> Unit = {},
    ) = ControllerDeps(
        store = store,
        bridge = bridge,
        now = { 1_000L },
        sdkInt = 33,
        requestNotificationPermission = requestPermission,
        waitMs = waitMs,
        getDownloadIndex = { emptyList() },
        getSongById = { null },
        ytStreamUrlForTrack = ytResolve,
        resolveStreamUrl = resolve,
        loadPersistedQueue = loadPersisted,
        onQueueChanged = { _, _ -> },
        recommendations = recommendations,
        toast = { _, _ -> },
        setTimer = setTimer,
        clearTimer = clearTimer,
    )

    private fun serviceDeps(
        store: TsfStore = testStore(),
        bridge: PlayerMindbeatBridge = FakeBridge(),
        autoplay: () -> Boolean = { true },
        refreshSaavn: suspend (Track) -> String? = { null },
        refreshYt: suspend (Track) -> String? = { null },
        resolve: (Track) -> String? = { it.streamUrl },
    ) = ServiceDeps(
        store = store,
        bridge = bridge,
        appState = { "background" },
        getAutoplay = autoplay,
        refreshSaavnUrl = refreshSaavn,
        refreshYtUrl = refreshYt,
        resolveStreamUrl = resolve,
        waitMs = {},
    )

    private fun noopScheduler() = object : IntervalScheduler {
        override fun schedule(intervalMs: Long, fn: () -> Unit): Any = Any()
        override fun cancel(handle: Any) {}
    }

    @Test
    fun cancel_controller_playQueue_propagates_and_clears_optimistic() {
        val engine = FakeAudioEngine()
        val yt = audioTrack("yt", source = TrackSource.YOUTUBE, streamUrl = null)
        val c = PlayerControllerCore(
            engine,
            controllerDeps(waitMs = { throw CancellationException("caller cancelled") }),
        )
        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking { c.playQueue(listOf(yt), 0) }
        }
        assertEquals("caller cancelled", thrown.message)
        assertNull(c.ui.value.optimistic)
        assertFalse(engine.log.contains("play"))
        assertTrue(engine.q.isEmpty())
    }

    @Test
    fun cancel_controller_playQueue_cancels_optimistic_ttl_timer() {
        val scheduled = ArrayList<Pair<Long, () -> Unit>>()
        val canceled = ArrayList<Any>()
        val engine = FakeAudioEngine()
        val c = PlayerControllerCore(
            engine,
            controllerDeps(
                waitMs = { throw CancellationException("caller cancelled") },
                setTimer = { fn, ms ->
                    val handle = Any()
                    scheduled.add(ms to fn)
                    handle
                },
                clearTimer = { h -> canceled.add(h) },
            ),
        )
        val yt = audioTrack("yt", source = TrackSource.YOUTUBE, streamUrl = null)
        assertThrows(CancellationException::class.java) {
            runBlocking { c.playQueue(listOf(yt), 0) }
        }
        assertEquals(1, scheduled.size)
        assertEquals(AudioTuning.OPTIMISTIC_PLANT_TTL_MS, scheduled[0].first)
        assertEquals(1, canceled.size)
        assertNull(c.ui.value.optimistic)
    }

    @Test
    fun cancel_controller_ensureSetup_rethrows_without_latching_setup_failure() {
        val engine = FakeAudioEngine().apply {
            setupFailure = CancellationException("setup cancelled")
        }
        val c = PlayerControllerCore(engine, controllerDeps())
        assertThrows(CancellationException::class.java) {
            runBlocking { c.ensureSetup() }
        }
        assertEquals(1, c.setupAttempts)
        assertEquals(0, c.setupFailures)

        runBlocking { c.ensureSetup() }
        assertEquals(2, engine.setupCalls)
        assertEquals(2, c.setupAttempts)
        assertEquals(0, c.setupFailures)
    }

    @Test
    fun cancel_controller_notification_request_retryable_after_cancellation() {
        val engine = FakeAudioEngine()
        var calls = 0
        val c = PlayerControllerCore(
            engine,
            controllerDeps(requestPermission = {
                calls += 1
                if (calls == 1) throw CancellationException("activity gone")
            }),
        )
        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking { c.playQueue(listOf(audioTrack("a")), 0) }
        }
        assertEquals("activity gone", thrown.message)
        assertTrue(engine.q.isEmpty())
        assertNull(c.ui.value.optimistic)

        runBlocking { c.playQueue(listOf(audioTrack("b")), 0) }
        assertEquals(2, calls)
        assertTrue(engine.q.any { it.id == "b" })

        // A non-cancellation failure still honors the ask-once contract.
        val engine2 = FakeAudioEngine()
        var calls2 = 0
        val c2 = PlayerControllerCore(
            engine2,
            controllerDeps(requestPermission = {
                calls2 += 1
                throw IllegalStateException("denied")
            }),
        )
        runBlocking { c2.playQueue(listOf(audioTrack("x")), 0) }
        runBlocking { c2.playQueue(listOf(audioTrack("y")), 0) }
        assertEquals(1, calls2)
        assertTrue(engine2.q.any { it.id == "y" })
    }

    @Test
    fun cancel_controller_boot_rethrows_restore_cancellation() {
        val c = PlayerControllerCore(
            FakeAudioEngine(),
            controllerDeps(loadPersisted = { throw CancellationException("restore cancelled") }),
        )
        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking { c.boot() }
        }
        assertEquals("restore cancelled", thrown.message)
    }

    @Test
    fun cancel_controller_smart_shuffle_rethrows_bridge_cancellation_without_fallback() {
        val engine = FakeAudioEngine().apply {
            q.addAll(listOf(audioTrack("t0"), audioTrack("t1"), audioTrack("t2")))
            idx = 0
        }
        val bridge = FakeBridge().apply {
            shuffleFailure = CancellationException("shuffle cancelled")
        }
        var fallbackCalls = 0
        val c = PlayerControllerCore(
            engine,
            controllerDeps(
                bridge = bridge,
                recommendations = { _, _ ->
                    fallbackCalls += 1
                    listOf(audioTrack("rec"))
                },
            ),
        )
        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking { c.injectRecommendations(0) }
        }
        assertEquals("shuffle cancelled", thrown.message)
        assertEquals(0, fallbackCalls)
        assertEquals(listOf("t0", "t1", "t2"), engine.q.map { it.id })
    }

    @Test
    fun cancel_controller_launchBackground_child_job_is_cancelled() {
        val gate = CompletableDeferred<Unit>()
        val parent = Job()
        val scope = CoroutineScope(parent + Dispatchers.Unconfined)
        val c = PlayerControllerCore(FakeAudioEngine(), controllerDeps(), scope)
        c.launchBackground {
            gate.await()
            throw CancellationException("bg cancelled")
        }
        val child = parent.children.single()
        assertFalse(child.isCancelled)
        gate.complete(Unit)
        assertTrue(child.isCompleted)
        assertTrue(child.isCancelled)
    }

    @Test
    fun cancel_service_onPlaybackError_propagates_without_skipping_and_unlatches() {
        val engine = FakeAudioEngine().apply {
            q.add(audioTrack("dead"))
            idx = 0
        }
        val svc = PlaybackServiceCore(
            engine,
            serviceDeps(refreshSaavn = { throw CancellationException("refresh cancelled") }),
        )
        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking { svc.onPlaybackError() }
        }
        assertEquals("refresh cancelled", thrown.message)
        assertFalse(svc.refreshing)
        assertFalse(engine.log.contains("next"))
        assertFalse(engine.log.any { it.startsWith("loadAndPlay") })
    }

    @Test
    fun cancel_service_onQueueEnded_propagates_without_legacy_fallback_and_unlatches() {
        val engine = FakeAudioEngine().apply { q.add(audioTrack("t")) }
        val bridge = FakeBridge().apply {
            radioFailure = CancellationException("radio cancelled")
            radioResult = listOf(audioTrack("r1"))
        }
        val svc = PlaybackServiceCore(engine, serviceDeps(bridge = bridge))
        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking { svc.onQueueEnded() }
        }
        assertEquals("radio cancelled", thrown.message)
        assertFalse(svc.extending)
        assertFalse(bridge.events.any { it.startsWith("legacyRadio") })
        assertFalse(engine.log.contains("play"))

        // latch released: the next non-cancelled call can extend the queue
        runBlocking { svc.onQueueEnded() }
        assertTrue(engine.log.any { it.startsWith("add@") && it.contains("r1") })
    }

    @Test
    fun cancel_service_initHeadless_stays_retryable() {
        val store = testStore()
        store.setPlaybackRateSetting(1.5)
        store.setCrossfadeSeconds(6)
        store.setSmartVolumeSetting(true)
        val engine = FakeAudioEngine().apply {
            setRateFailure = CancellationException("rate cancelled")
        }
        val svc = PlaybackServiceCore(engine, serviceDeps(store = store))
        assertThrows(CancellationException::class.java) {
            runBlocking { svc.initHeadless() }
        }
        assertFalse(svc.headlessInitialized)
        assertEquals(1.0, engine.rate, 0.0)

        runBlocking { svc.initHeadless() }
        assertTrue(svc.headlessInitialized)
        assertEquals(1.5, engine.rate, 0.0)
    }

    @Test
    fun cancel_service_onTick_heartbeat_cancellation_propagates() {
        val engine = FakeAudioEngine().apply {
            q.add(audioTrack("a"))
            idx = 0
            dur = 200_000L
        }
        val base = FakeBridge()
        val bridge = object : PlayerMindbeatBridge by base {
            override suspend fun heartbeat(elapsedMs: Double) {
                throw CancellationException("heartbeat cancelled")
            }
        }
        val svc = PlaybackServiceCore(engine, serviceDeps(bridge = bridge))
        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking { svc.onTick(100_000L, 200_000L) }
        }
        assertEquals("heartbeat cancelled", thrown.message)
    }

    @Test
    fun cancel_sleep_timer_fire_clears_state_and_propagates() {
        var now = 0L
        var pauses = 0
        val timer = SleepTimerCore(
            now = { now },
            onPause = {
                pauses += 1
                throw CancellationException("sleep cancelled")
            },
            scheduler = noopScheduler(),
        )
        timer.arm(1)
        now = 60_000L - 4_000L
        timer.tick()
        assertEquals("sleep", VolumeBus.activeFadeOwner())
        now = 60_001L
        val thrown = assertThrows(CancellationException::class.java) { timer.tick() }
        assertEquals("sleep cancelled", thrown.message)
        assertEquals(1, pauses)
        assertNull(timer.state().endAt)
        assertNull(timer.state().minutes)
        assertNull(VolumeBus.activeFadeOwner())
    }

    @Test
    fun cancel_prewarm_resolver_cancellation_cancels_deferred() {
        PrewarmCore.setPrewarmResolverForTests {
            throw CancellationException("prewarm cancelled")
        }
        PrewarmCore.setRangeFetcherForTests { _, _ -> }
        PrewarmCore.setPrewarmScopeForTests(CoroutineScope(Dispatchers.Unconfined))
        val q = listOf(audioTrack("t0"), audioTrack("t1"))
        PrewarmCore.primePrewarm(q, 0, now = 1_000L, dataSaver = false, networkType = "wifi")
        val deferred = PrewarmCore.takePrewarmed("t1", 1_000L)
        assertNotNull(deferred)
        assertThrows(CancellationException::class.java) {
            runBlocking { deferred!!.await() }
        }
    }

    @Test
    fun cancel_saavn_rescue_propagates_and_never_negative_caches() {
        val row = audioTrack("saavn-abc", source = TrackSource.SAAVN, saavnId = "abc")
        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking {
                SaavnRescueCore.resolveSaavnRow(row) {
                    throw CancellationException("rescue cancelled")
                }
            }
        }
        assertEquals("rescue cancelled", thrown.message)
        assertEquals(0, SaavnRescueCore.failedCount())

        var calls = 0
        val fresh = audioTrack("abc", source = TrackSource.SAAVN)
        val resolved = runBlocking {
            SaavnRescueCore.resolveSaavnRow(row) {
                calls += 1
                fresh
            }
        }
        assertEquals("abc", resolved?.id)
        assertEquals(1, calls)
    }

    @Test
    fun cancel_queue_persistence_save_load_propagate_cancellation() {
        val saved = ArrayList<String>()
        var failWrite = true
        val deps = object : QueuePersistenceDeps {
            override suspend fun getRaw(key: String): String? {
                throw CancellationException("read cancelled")
            }
            override suspend fun setRaw(key: String, value: String) {
                if (failWrite) {
                    failWrite = false
                    throw CancellationException("write cancelled")
                }
                saved.add(value)
            }
            override fun now(): Long = 1_000L
        }
        val writeThrown = assertThrows(CancellationException::class.java) {
            runBlocking { QueuePersistenceCore.save(deps, listOf(audioTrack("a")), "a") }
        }
        assertEquals("write cancelled", writeThrown.message)
        assertTrue(saved.isEmpty())

        val readThrown = assertThrows(CancellationException::class.java) {
            runBlocking { QueuePersistenceCore.load(deps) }
        }
        assertEquals("read cancelled", readThrown.message)

        assertTrue(runBlocking { QueuePersistenceCore.save(deps, listOf(audioTrack("a")), "a") })
        assertEquals(1, saved.size)
        val loaded = QueuePersistenceCore.decodePayload(saved[0], 1_000L)
        assertNotNull(loaded)
        assertEquals(listOf("a"), loaded!!.tracks.map { it.id })
        assertEquals("a", loaded.activeId)
    }

    @Test
    fun cancel_debounced_saver_flush_propagates_and_preserves_pending_burst() {
        var writes = 0
        var failFlush = true
        val deps = object : QueuePersistenceDeps {
            override suspend fun getRaw(key: String): String? = null
            override suspend fun setRaw(key: String, value: String) {
                if (failFlush) {
                    failFlush = false
                    throw CancellationException("flush cancelled")
                }
                writes += 1
            }
            override fun now(): Long = 1_000L
        }
        val saver = DebouncedQueueSaver(
            deps = deps,
            debounceMs = 500L,
            setTimer = { _, _ -> Any() },
            clearTimer = {},
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        saver.save(listOf(audioTrack("a")), "a")
        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking { saver.flush() }
        }
        assertEquals("flush cancelled", thrown.message)
        assertEquals(0, writes)

        runBlocking { saver.flush() }
        assertEquals(1, writes)
    }

    @Test
    fun cancel_focus_phase_cancellation_propagates_and_stays_retryable() {
        var now = 0L
        var pauses = 0
        var failPause: Throwable? = null
        val focus = FocusCore(
            now = { now },
            onPause = {
                failPause?.let {
                    failPause = null
                    throw it
                }
                pauses += 1
            },
            onPlay = {},
            onHapticSuccess = {},
            scheduler = noopScheduler(),
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        focus.arm(1)
        now = 60_001L
        failPause = CancellationException("pause cancelled")
        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking { focus.focusTick(now) }
        }
        assertEquals("pause cancelled", thrown.message)
        assertEquals(FocusPhase.FOCUS, focus.state().phase)
        assertEquals(0, pauses)

        runBlocking { focus.focusTick(now) }
        assertEquals(FocusPhase.BREAK, focus.state().phase)
        assertEquals(1, pauses)
    }

    @Test
    fun cancel_focus_haptic_cancellation_blocks_phase_advance() {
        var now = 0L
        var pauses = 0
        var failHaptic = true
        val focus = FocusCore(
            now = { now },
            onPause = { pauses += 1 },
            onPlay = {},
            onHapticSuccess = {
                if (failHaptic) {
                    failHaptic = false
                    throw CancellationException("haptic cancelled")
                }
            },
            scheduler = noopScheduler(),
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        focus.arm(1)
        now = 60_001L
        assertThrows(CancellationException::class.java) {
            runBlocking { focus.focusTick(now) }
        }
        assertEquals(FocusPhase.FOCUS, focus.state().phase)
        assertEquals(0, pauses)

        runBlocking { focus.focusTick(now) }
        assertEquals(FocusPhase.BREAK, focus.state().phase)
        assertEquals(1, pauses)
    }

    @Test
    fun cancel_playback_rate_read_cancellation_does_not_latch_booted() {
        var reads = 0
        val core = PlaybackRateCore(
            readSetting = {
                reads += 1
                if (reads == 1) throw CancellationException("rate read cancelled")
                2.0
            },
            writeSetting = {},
            applyToPlayer = {},
        )
        assertThrows(CancellationException::class.java) { core.initPlaybackRate() }
        core.initPlaybackRate()
        assertEquals(2.0, core.currentRate(), 0.0)
        assertEquals(2, reads)
    }

    @Test
    fun cancel_controller_next_index_read_cancellation_does_not_fall_back_to_skip() {
        val engine = FakeAudioEngine().apply {
            q.add(audioTrack("a"))
            idx = 0
            getActiveIndexFailure = CancellationException("index cancelled")
        }
        val bridge = FakeBridge()
        val c = PlayerControllerCore(engine, controllerDeps(bridge = bridge))
        assertThrows(CancellationException::class.java) {
            runBlocking { c.next() }
        }
        assertEquals(0, engine.skipToNextCalls)
        assertTrue(engine.log.isEmpty())
        assertTrue(bridge.events.isEmpty())
    }

    @Test
    fun cancel_controller_seek_position_read_cancellation_blocks_evidence_and_seek() {
        val engine = FakeAudioEngine().apply {
            getPositionFailure = CancellationException("position cancelled")
        }
        val bridge = FakeBridge()
        val c = PlayerControllerCore(engine, controllerDeps(bridge = bridge))
        assertThrows(CancellationException::class.java) {
            runBlocking { c.seek(1_234L) }
        }
        assertTrue(engine.log.isEmpty())
        assertTrue(bridge.events.isEmpty())
    }

    @Test
    fun cancel_controller_next_recommended_skip_cancellation_does_not_fall_through() {
        val store = testStore().apply { setSmartShuffle(true) }
        val engine = FakeAudioEngine().apply {
            q.addAll(listOf(audioTrack("rec", recommended = true), audioTrack("b")))
            idx = 0
            skipToNextFailure = CancellationException("skip cancelled")
        }
        val bridge = FakeBridge()
        val c = PlayerControllerCore(engine, controllerDeps(store = store, bridge = bridge))
        assertThrows(CancellationException::class.java) {
            runBlocking { c.next() }
        }
        assertEquals(1, engine.skipToNextCalls)
        assertTrue(engine.log.none { it == "next" })
        assertTrue(bridge.events.contains("pendingSkip"))
    }
}
