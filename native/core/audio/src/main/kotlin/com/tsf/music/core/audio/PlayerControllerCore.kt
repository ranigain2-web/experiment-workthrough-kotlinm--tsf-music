package com.tsf.music.core.audio

import com.tsf.music.core.database.TsfStore
import com.tsf.music.core.mindbeat.estimateFeatures
import com.tsf.music.core.mindbeat.seededRandom
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.network.getSongById
import com.tsf.music.core.network.primeImagePrewarm
import com.tsf.music.core.network.resolveStreamUrl
import com.tsf.music.core.network.ytStreamUrlForTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Immutable UI-facing player state (progress deliberately lives elsewhere). */
data class PlayerUiState(
    val active: Track? = null,
    val optimistic: Track? = null,
    val isPlaying: Boolean = false,
    val loading: Boolean = false,
    val queue: List<Track> = emptyList(),
    val shuffle: Boolean = false,
    val smartShuffle: Boolean = false,
    val autoplay: Boolean = true,
    val repeat: RepeatMode = RepeatMode.OFF,
    val favorites: Set<String> = emptySet(),
)

/** Progress is emitted on its own flow so the queue never recomposes per frame. */
data class PlayerProgressState(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isPlaying: Boolean = false,
)

data class VibeSortResult(val count: Int, val largestStep: Double, val honest: Boolean)

data class ControllerDeps(
    val store: TsfStore,
    val bridge: PlayerMindbeatBridge,
    val now: () -> Long = { System.currentTimeMillis() },
    val sdkInt: Int = 33,
    val requestNotificationPermission: suspend () -> Unit = {},
    val waitMs: suspend (Long) -> Unit = { delay(it) },
    val getDownloadIndex: suspend () -> List<Track> = { store.getDownloadIndex() },
    val getSongById: suspend (String) -> Track? = { id -> com.tsf.music.core.network.getSongById(id) },
    val ytStreamUrlForTrack: suspend (Track) -> String? = { t -> com.tsf.music.core.network.ytStreamUrlForTrack(t) },
    val resolveStreamUrl: (Track) -> String? = { t -> com.tsf.music.core.network.resolveStreamUrl(t) },
    val loadPersistedQueue: suspend () -> QueuePersistenceCore.LoadedQueue? = { null },
    val onQueueChanged: (List<Track>, String?) -> Unit = { _, _ -> },
    val recommendations: suspend (List<Track>, Int) -> List<Track> = { _, _ -> emptyList() },
    val toast: (String, String) -> Unit = { _, _ -> },
    val setTimer: (fn: () -> Unit, delayMs: Long) -> Any = { fn, ms ->
        DefaultControllerTimer.setTimer(fn, ms)
    },
    val clearTimer: (handle: Any) -> Unit = { h -> DefaultControllerTimer.clearTimer(h) },
    /** F32 — request-side lab marker hook (`play-request` / `skip-request`). */
    val perfMark: (String) -> Unit = {},
)

/**
 * D1–D14 — the player controller core, ported from `PlayerProvider.tsx`.
 * Owns the engine-facing queue/playback ladder; UI/Compose only mirrors
 * the StateFlows. Progress is separate from queue state (D2).
 */
class PlayerControllerCore(
    private val engine: AudioEngine,
    private val deps: ControllerDeps,
    private val scope: CoroutineScope? = null,
) {
    private val _ui = MutableStateFlow(
        PlayerUiState(
            smartShuffle = deps.store.getSmartShuffle(),
            autoplay = deps.store.getAutoplay(),
            favorites = safeFavorites(),
        ),
    )
    val ui: StateFlow<PlayerUiState> = _ui

    private val _progress = MutableStateFlow(PlayerProgressState())
    val progress: StateFlow<PlayerProgressState> = _progress

    val capabilities: List<String> = PlayerCapabilities.FULL
    val compactCapabilities: List<String> = PlayerCapabilities.COMPACT

    private val setupMutex = Mutex()
    private var setupDone: Boolean = false
    var setupAttempts: Int = 0
        private set
    var setupFailures: Int = 0
        private set

    private var notifAsked: Boolean = false
    private var surface: SourceSurface = SourceSurface.USER_PLAYLIST
    private val originalQueue = ArrayList<Track>()
    private val pinnedIds = LinkedHashSet<String>()
    private var recentPushed: String = ""
    private var prevTrackId: String = ""
    private var pendingSkip: Boolean = false
    private var restoredActiveId: String? = null
    private val optimisticLock = Any()
    private var optimisticTimer: Any? = null
    private var optimisticToken: Long = 0L
    @Volatile
    private var lastSmartVolumeSetting: Boolean? = null

    val pinnedIdsSnapshot: Set<String> get() = pinnedIds.toSet()
    val originalQueueSnapshot: List<Track> get() = originalQueue.toList()
    val restoredActiveIdSnapshot: String? get() = restoredActiveId

    private fun safeFavorites(): Set<String> =
        try {
            deps.store.getFavorites().map { it.id }.toSet()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.favorites.read", t)
            emptySet()
        }

    private fun toast(message: String, icon: String) {
        try {
            deps.toast(message, icon)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.toast", t)
        }
    }

    // ── Instant tap optimistic plant TTL (TS staleTimer 8000ms) ──────

    private fun cancelTimerSafely(handle: Any) {
        try {
            deps.clearTimer(handle)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.optimistic.clearTimer", t)
        }
    }

    private fun clearOptimisticTimer() {
        val handle: Any?
        synchronized(optimisticLock) {
            optimisticToken += 1
            handle = optimisticTimer
            optimisticTimer = null
        }
        if (handle != null) cancelTimerSafely(handle)
    }

    private fun clearOptimistic() {
        clearOptimisticTimer()
        _ui.update { it.copy(optimistic = null) }
    }

    private fun plantOptimistic(planted: Track) {
        // TS: `if (planted?.id)` — blank ids never plant or arm a timer.
        if (planted.id.isEmpty()) return
        clearOptimisticTimer()
        _ui.update { it.copy(optimistic = planted) }
        val token = synchronized(optimisticLock) {
            optimisticToken += 1
            optimisticToken
        }
        val fired = AtomicBoolean(false)
        val handle = try {
            deps.setTimer({
                fired.set(true)
                _ui.update { state ->
                    val current = synchronized(optimisticLock) {
                        if (optimisticToken == token) {
                            optimisticTimer = null
                            true
                        } else {
                            false
                        }
                    }
                    if (current && state.optimistic?.id == planted.id) {
                        state.copy(optimistic = null)
                    } else {
                        state
                    }
                }
            }, AudioTuning.OPTIMISTIC_PLANT_TTL_MS)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.optimistic.setTimer", t)
            null
        }
        if (handle != null) {
            var cancelNow = false
            synchronized(optimisticLock) {
                if (!fired.get() && optimisticToken == token) {
                    optimisticTimer = handle
                } else {
                    cancelNow = true
                }
            }
            if (cancelNow) cancelTimerSafely(handle)
        }
    }

    // ── D1 — setup failures are never cached ─────────────────────────

    suspend fun ensureSetup() {
        if (setupDone) return
        setupMutex.withLock {
            if (setupDone) return
            setupAttempts += 1
            try {
                engine.setup()
                setupDone = true
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                setupFailures += 1
                setupDone = false
                throw t
            }
        }
    }

    private suspend fun askNotificationPermission() {
        if (notifAsked) return
        notifAsked = true
        if (deps.sdkInt < 33) return
        try {
            deps.requestNotificationPermission()
        } catch (t: CancellationException) {
            notifAsked = false
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.notificationPermission", t)
        }
    }

    // ── D2 / D3 — state mirror + boot restore ────────────────────────

    suspend fun refreshQueue() {
        try {
            val q = engine.getQueue()
            val idx = engine.getActiveIndex()
            val active = if (idx != null && idx in q.indices) q[idx] else null
            val playing = engine.isPlaying()
            _ui.update { it.copy(queue = q, active = active, isPlaying = playing) }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.refreshQueue", t)
        }
    }

    private fun notifyQueueChanged(
        queue: List<Track> = _ui.value.queue,
        activeId: String? = _ui.value.active?.id,
    ) {
        try {
            deps.onQueueChanged(queue, activeId)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.queue.notify", t)
        }
    }

    /** Engine reports progress on this path; it never touches queue state. */
    fun updateProgress(positionMs: Long, durationMs: Long, isPlaying: Boolean) {
        // D24 — the UI toggle writes the persisted store; pick up an external
        // change on the 1s service tick so playback never keeps a stale
        // Smart Volume multiplier until the next track transition.
        syncSmartVolumeSetting()
        _progress.value = PlayerProgressState(
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            isPlaying = isPlaying,
        )
    }

    private fun applySmartVolumeMultiplier(active: Track?, enabled: Boolean) {
        val energy = active?.let { BakedAudioLookup.energy(it) }
        VolumeBus.setSmartVolumeMultiplier(
            SmartVolumeCore.effectiveSmartMultiplier(energy, enabled),
        )
    }

    private fun syncSmartVolumeSetting() {
        val persisted = try {
            deps.store.getSmartVolumeSetting() ?: SmartVolume.DEFAULT_ON
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.smartVolume.read", t)
            return
        }
        val previous = lastSmartVolumeSetting
        if (previous == null) {
            lastSmartVolumeSetting = persisted
            return
        }
        if (previous == persisted) return
        lastSmartVolumeSetting = persisted
        try {
            applySmartVolumeMultiplier(_ui.value.active, persisted)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.smartVolume.sync", t)
        }
    }

    /**
     * D24 — live toggle seam: apply the current track's Smart Volume curve
     * synchronously (OFF ⇒ exactly 1.0) and persist the setting. Never
     * touches device volume.
     */
    suspend fun setSmartVolume(on: Boolean) {
        lastSmartVolumeSetting = on
        val engineActive = try {
            val queue = engine.getQueue()
            val idx = engine.getActiveIndex()
            if (idx != null && idx in queue.indices) queue[idx] else null
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.smartVolume.currentTrack", t)
            null
        }
        try {
            applySmartVolumeMultiplier(_ui.value.active ?: _ui.value.optimistic ?: engineActive, on)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.smartVolume.apply", t)
        }
        try {
            deps.store.setSmartVolumeSetting(on)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.smartVolume.persist", t)
        }
    }

    suspend fun boot() {
        try {
            ensureSetup()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.boot.setup", t)
            return
        }
        refreshQueue()
        val engineQueue = try {
            engine.getQueue()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.boot.queue", t)
            return
        }
        if (engineQueue.isEmpty()) {
            val saved = try {
                deps.loadPersistedQueue()
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                AudioLog.warn("controller.boot.restore", t)
                null
            }
            if (saved != null) {
                restoredActiveId = saved.activeId
                _ui.update {
                    it.copy(
                        queue = saved.tracks,
                        active = null,
                        optimistic = null,
                        isPlaying = false,
                        loading = false,
                    )
                }
            }
        }
    }

    suspend fun togglePlay() {
        try {
            ensureSetup()
            val idx = engine.getActiveIndex()
            if (idx == null) {
                val q = _ui.value.queue
                if (q.isNotEmpty()) {
                    val handoff = restoredActiveId
                    val target = if (handoff != null) q.indexOfFirst { it.id == handoff } else -1
                    restoredActiveId = null
                    playQueue(q, if (target >= 0) target else 0, surface)
                }
                return
            }
            if (engine.isPlaying()) engine.pause() else engine.play()
            refreshQueue()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.togglePlay", t)
        }
    }

    // ── D4–D6 — playQueue + buildPlayable ladder ─────────────────────

    private suspend fun primeTransportYt(t: Track): String? {
        val pre = try {
            PrewarmCore.consumePrewarm(t)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AudioLog.warn("controller.prewarm.consume", e)
            null
        }
        if (!pre?.url.isNullOrEmpty()) return pre?.url
        if (!t.streamUrl.isNullOrEmpty()) return t.streamUrl
        return try {
            deps.ytStreamUrlForTrack(t)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AudioLog.warn("controller.yt.resolve", e)
            null
        }
    }

    private suspend fun buildPlayable(tracks: List<Track>): List<Track> {
        if (tracks.isEmpty()) return emptyList()
        val downloads = try {
            deps.getDownloadIndex()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.downloads.read", t)
            emptyList()
        }
        val byId = downloads.associateBy { it.id }

        // D5 — YT rows resolve through a worker pool of 4 over a shared cursor.
        val ytUrls = HashMap<String, String?>()
        val ytTracks = tracks.filter { it.source == TrackSource.YOUTUBE }
        if (ytTracks.isNotEmpty()) {
            val cursor = AtomicInteger(0)
            val workers = minOf(AudioTuning.YT_WORKER_CONCURRENCY, ytTracks.size)
            val lock = Any()
            coroutineScope {
                repeat(workers) {
                    launch {
                        while (true) {
                            val i = synchronized(lock) {
                                if (cursor.get() < ytTracks.size) cursor.getAndIncrement() else -1
                            }
                            if (i < 0) break
                            val t = ytTracks[i]
                            val url = primeTransportYt(t)
                            synchronized(lock) { ytUrls[t.id] = url }
                        }
                    }
                }
            }
        }

        val playable = ArrayList<Track>(tracks.size)
        for (t in tracks) {
            val local = byId[t.id]
            if (t.source == TrackSource.YOUTUBE) {
                val url = ytUrls[t.id]
                if (!url.isNullOrEmpty()) {
                    playable.add(
                        t.copy(
                            streamUrl = url,
                            localUri = local?.localUri ?: t.localUri,
                        ),
                    )
                }
                continue
            }
            // Ladder: download localUri wins → prewarmed URL → row streamUrl → fresh resolve
            val downloadUri = local?.localUri ?: t.localUri
            var row = t
            var url: String? = downloadUri
            if (url.isNullOrEmpty()) {
                val pre = try {
                    PrewarmCore.consumePrewarm(t)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    AudioLog.warn("controller.prewarm.consume", e)
                    null
                }
                val preUrl = pre?.url
                if (!preUrl.isNullOrEmpty()) {
                    url = preUrl
                    if (pre?.row != null) row = pre.row
                } else if (!t.streamUrl.isNullOrEmpty()) {
                    url = t.streamUrl
                } else {
                    url = try {
                        deps.resolveStreamUrl(t)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        AudioLog.warn("controller.stream.resolve", e)
                        null
                    }
                }
                if (url.isNullOrEmpty() && t.source == TrackSource.SAAVN) {
                    val fresh = pre?.row ?: SaavnRescueCore.resolveSaavnRow(t) { id ->
                        deps.getSongById(id)
                    }
                    val freshUrl = preUrl ?: fresh?.let {
                        try {
                            deps.resolveStreamUrl(it)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            AudioLog.warn("controller.saavn.rescue", e)
                            null
                        }
                    }
                    if (fresh != null && !freshUrl.isNullOrEmpty()) {
                        row = fresh
                        url = freshUrl
                    }
                }
            }
            if (!url.isNullOrEmpty()) {
                playable.add(
                    row.copy(
                        streamUrl = url,
                        localUri = downloadUri ?: row.localUri,
                    ),
                )
            }
        }
        return playable
    }

    private suspend fun startEngine(playable: List<Track>, wantedId: String, original: List<Track>) {
        val startAt = playable.indexOfFirst { it.id == wantedId }
        engine.reset()
        engine.add(playable)
        engine.skipTo(startAt.coerceAtLeast(0))
        engine.play()
        // D37 — a queue reset drops the engine rate to 1.0; re-apply the
        // persisted choice after play (TS reapplyPlaybackRate parity).
        try {
            val savedRate = PlaybackRateCore.nearestAllowedRate(deps.store.getPlaybackRateSetting())
            engine.setRate(savedRate)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.rate.reapply", t)
        }
        originalQueue.clear()
        originalQueue.addAll(original.filter { t -> playable.any { it.id == t.id } })
        restoredActiveId = null
        pinnedIds.clear()
        clearOptimisticTimer()
        _ui.update {
            it.copy(
                optimistic = null,
                queue = playable,
                active = playable.getOrNull(startAt.coerceAtLeast(0)),
                isPlaying = true,
            )
        }
        refreshQueue()
        notifyQueueChanged(playable, wantedId)
        if (_ui.value.smartShuffle) {
            injectRecommendations(startAt.coerceAtLeast(0))
        }
    }

    suspend fun playQueue(
        tracks: List<Track>,
        startIndex: Int = 0,
        surface: SourceSurface = SourceSurface.USER_PLAYLIST,
    ): Int {
        if (tracks.isEmpty() || startIndex !in tracks.indices) return 0
        deps.perfMark("play-request")
        this.surface = surface
        PrewarmCore.resetPrewarm()
        val planted = tracks[startIndex]
        return try {
            plantOptimistic(planted)
            ensureSetup()
            askNotificationPermission()
            val wantedId = planted.id
            var playable = buildPlayable(tracks)
            if (playable.isEmpty()) {
                if (planted.source == TrackSource.YOUTUBE) {
                    toast(
                        "YouTube stream unavailable right now — retrying via secure resolver in a moment",
                        "alert-outline",
                    )
                    deps.waitMs(AudioTuning.YT_RETRY_WAIT_MS)
                    val retry = buildPlayable(tracks)
                    if (retry.isNotEmpty() && retry.any { it.id == wantedId }) {
                        startEngine(retry, wantedId, tracks)
                        return retry.size
                    }
                    toast("That YouTube track is unavailable right now", "alert-outline")
                }
                _ui.update { it.copy(optimistic = null) }
                return 0
            }
            if (playable.none { it.id == wantedId }) {
                toast(
                    if (planted.source == TrackSource.YOUTUBE) {
                        "That YouTube track is unavailable right now"
                    } else {
                        "Could not queue that song"
                    },
                    "alert-outline",
                )
                _ui.update { it.copy(optimistic = null) }
                return 0
            }
            startEngine(playable, wantedId, tracks)
            playable.size
        } catch (t: CancellationException) {
            clearOptimistic()
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.playQueue", t)
            clearOptimistic()
            0
        }
    }

    // ── D7 — shuffle ─────────────────────────────────────────────────

    suspend fun setShuffle(on: Boolean) {
        _ui.update { it.copy(shuffle = on) }
        try {
            ensureSetup()
            val q = engine.getQueue()
            val currentIdx = engine.getActiveIndex() ?: return
            if (q.isEmpty() || currentIdx !in q.indices) return
            val currentId = q[currentIdx].id
            val upcoming = q.filterIndexed { i, _ -> i != currentIdx }
            val reordered: List<Track> = if (on) {
                val seed = SpreadShuffleCore.shuffleSeedFor(upcoming.map { it.id }, deps.now())
                SpreadShuffleCore.spreadShuffle(upcoming, { it.artist }, seededRandom(seed))
            } else {
                originalQueue.filter { it.id != currentId }
            }
            PrewarmCore.resetPrewarm()
            val removeIdx = q.indices.filter { it != currentIdx }.sortedDescending()
            for (i in removeIdx) engine.remove(listOf(i))
            if (reordered.isNotEmpty()) {
                val playable = buildPlayable(reordered)
                if (playable.isNotEmpty()) engine.add(playable)
            }
            refreshQueue()
            _ui.update { state ->
                state.copy(queue = listOf(q[currentIdx]) + _ui.value.queue.drop(1))
            }
            notifyQueueChanged()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.shuffle", t)
        }
    }

    // ── D8 — smart shuffle ───────────────────────────────────────────

    suspend fun injectRecommendations(currentIdx: Int, healFrom: Track? = null) {
        try {
            ensureSetup()
            val q = engine.getQueue()
            val base = q.filter { !it.isRecommended }
            if (base.size < 2 && healFrom == null) return
            val upcoming = q.drop(currentIdx + 1)
            var recs = try {
                deps.bridge.shuffleRecs(upcoming, healFrom)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                AudioLog.warn("controller.smartShuffle.recs", t)
                emptyList()
            }
            if (recs.isEmpty()) {
                recs = try {
                    deps.recommendations(base.drop(currentIdx).take(10), 6)
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    AudioLog.warn("controller.smartShuffle.fallback", t)
                    emptyList()
                }
            }
            if (recs.isEmpty()) return
            if (healFrom != null) {
                val removeIdx = q.mapIndexedNotNull { i, t ->
                    if (t.isRecommended && i > currentIdx) i else null
                }.sortedDescending()
                for (i in removeIdx) engine.remove(listOf(i))
            }
            var insertAt = currentIdx + 1
            for (rec in recs.take(6)) {
                val playable = buildPlayable(listOf(rec.copy(isRecommended = true)))
                if (playable.isNotEmpty()) {
                    engine.add(playable, insertAt)
                    insertAt += 2
                }
            }
            refreshQueue()
            notifyQueueChanged()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.smartShuffle", t)
        }
    }

    suspend fun setSmartShuffle(on: Boolean) {
        _ui.update { it.copy(smartShuffle = on) }
        try {
            deps.store.setSmartShuffle(on)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.smartShuffle.persist", t)
        }
        toast(
            if (on) "Smart Shuffle on — TSF AI is mixing in picks" else "Smart Shuffle off",
            if (on) "sparkles" else "sparkles",
        )
        try {
            ensureSetup()
            if (!on) {
                val q = engine.getQueue()
                val removeIdx = q.mapIndexedNotNull { i, t -> if (t.isRecommended) i else null }
                    .sortedDescending()
                for (i in removeIdx) engine.remove(listOf(i))
                refreshQueue()
                notifyQueueChanged()
                return
            }
            val currentIdx = engine.getActiveIndex() ?: 0
            injectRecommendations(currentIdx)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.smartShuffle.toggle", t)
        }
    }

    suspend fun setAutoplay(on: Boolean) {
        _ui.update { it.copy(autoplay = on) }
        try {
            deps.store.setAutoplay(on)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.autoplay.persist", t)
        }
        toast(
            if (on) "Autoplay on — radio keeps the music going" else "Autoplay off",
            if (on) "radio-outline" else "pause",
        )
    }

    // ── D9 — repeat, prev, next, seek ────────────────────────────────

    suspend fun cycleRepeat() {
        val next = _ui.value.repeat.next()
        _ui.update { it.copy(repeat = next) }
        try {
            engine.setRepeatMode(next)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.repeat", t)
        }
    }

    suspend fun prev() {
        deps.perfMark("skip-request")
        var skipped = false
        try {
            val pos = engine.getPositionMs()
            if (pos > (AudioTuning.PREV_SEEK_THRESHOLD_SEC * 1000.0).toLong()) {
                engine.seekTo(0L)
                return
            }
            engine.skipToPrevious()
            skipped = true
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.prev", t)
            try {
                engine.seekTo(0L)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AudioLog.warn("controller.prev.seek", e)
            }
        }
        if (!skipped) return
        refreshQueue()
        notifyQueueChanged()
    }

    suspend fun seek(positionMs: Long) {
        val target = positionMs.coerceAtLeast(0L)
        // TS parity: a failed position read defaults the evidence origin to 0
        // and still records mindbeat.seek(0, target) before seeking.
        val current = try {
            engine.getPositionMs()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.seek.read", t)
            0L
        }
        try {
            deps.bridge.seek(current, target)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.seek.evidence", t)
        }
        try {
            engine.seekTo(target)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.seek", t)
        }
    }

    suspend fun next() {
        deps.perfMark("skip-request")
        try {
            val idx = engine.getActiveIndex()
            if (idx != null) {
                val current = engine.getQueue().getOrNull(idx)
                // TS parity: pending-skip evidence is recorded for any
                // non-null active index, even when getTrack/queue row is null.
                deps.bridge.markPendingSkip()
                pendingSkip = true
                if (current != null && current.isRecommended && _ui.value.smartShuffle) {
                    try {
                        deps.bridge.trackFinished(true, "skip")
                    } catch (t: CancellationException) {
                        throw t
                    } catch (t: Throwable) {
                        AudioLog.warn("controller.next.skipEvidence", t)
                    }
                    injectRecommendations(idx, current)
                    // TS parity: the recommended branch swallows skip failure
                    // and returns without falling through to a second skip.
                    try {
                        engine.skipToNext()
                    } catch (t: CancellationException) {
                        throw t
                    } catch (t: Throwable) {
                        AudioLog.warn("controller.next.recommendedSkip", t)
                    }
                    refreshQueue()
                    notifyQueueChanged()
                    return
                }
            }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.next", t)
        }
        // TS parity: any failure before the recommended branch (index read,
        // queue read, markPendingSkip) falls through to a plain skip.
        try {
            engine.skipToNext()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.next.plainSkip", t)
        }
        refreshQueue()
        notifyQueueChanged()
    }

    // ── D10 — playNext / addToQueue / removeFromQueue / vibe shift ───

    suspend fun playNext(track: Track): Boolean {
        return try {
            ensureSetup()
            val playable = buildPlayable(listOf(track))
            if (playable.isEmpty()) {
                toast(
                    if (track.source == TrackSource.YOUTUBE) {
                        "That YouTube track is unavailable right now"
                    } else {
                        "Could not queue that song"
                    },
                    "alert-outline",
                )
                return false
            }
            val currentIdx = engine.getActiveIndex()
            engine.add(playable, (currentIdx ?: -1) + 1)
            pinnedIds.add(track.id)
            refreshQueue()
            deps.bridge.queueAdded(track, surface)
            toast("Playing next: ${track.title}", "play")
            notifyQueueChanged()
            true
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.playNext", t)
            toast("Could not queue that song", "alert-outline")
            false
        }
    }

    suspend fun addToQueue(track: Track): Boolean {
        return try {
            ensureSetup()
            val playable = buildPlayable(listOf(track))
            if (playable.isEmpty()) {
                toast(
                    if (track.source == TrackSource.YOUTUBE) {
                        "That YouTube track is unavailable right now"
                    } else {
                        "Could not queue that song"
                    },
                    "alert-outline",
                )
                return false
            }
            engine.add(playable)
            refreshQueue()
            toast("Added to queue: ${track.title}", "add")
            notifyQueueChanged()
            true
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.addToQueue", t)
            toast("Could not queue that song", "alert-outline")
            false
        }
    }

    suspend fun removeFromQueue(trackId: String): Boolean {
        return try {
            pinnedIds.remove(trackId)
            val q = engine.getQueue()
            val idx = q.indexOfFirst { it.id == trackId }
            if (idx < 0) return false
            val wasRec = q[idx].isRecommended
            engine.remove(listOf(idx))
            refreshQueue()
            try {
                deps.bridge.queueRemoved(trackId, wasRec)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                AudioLog.warn("controller.queueRemove.evidence", t)
            }
            toast("Removed from queue", "remove")
            notifyQueueChanged()
            true
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.removeFromQueue", t)
            false
        }
    }

    suspend fun queueVibeShift(tracks: List<Track>): Int {
        if (tracks.isEmpty()) return 0
        return try {
            ensureSetup()
            val playable = buildPlayable(tracks)
            if (playable.isEmpty()) return 0
            val currentIdx = engine.getActiveIndex()
            engine.add(playable, (currentIdx ?: -1) + 1)
            refreshQueue()
            for (t in playable) deps.bridge.queueAdded(t, surface)
            notifyQueueChanged()
            playable.size
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.queueVibeShift", t)
            0
        }
    }

    // ── D11 — shuffle by vibe ────────────────────────────────────────

    suspend fun optimizeQueueByVibe(): VibeSortResult {
        return try {
            ensureSetup()
            val q = engine.getQueue()
            val currentIdx = engine.getActiveIndex()
                ?: return VibeSortResult(0, 0.0, true)
            if (q.isEmpty() || currentIdx !in q.indices) return VibeSortResult(0, 0.0, true)
            val current = q[currentIdx]
            val upcoming = q.filterIndexed { i, _ -> i != currentIdx }
            if (upcoming.size < QueueVibeConfig.MIN_TRACKS) return VibeSortResult(0, 0.0, true)
            // TS mindbeat.featuresForTrack(t): baked row when present, else
            // the estimator (prior + title/album rules) — never omit a track
            // so the walk never falls back to a fabricated 0.5 energy.
            val features = HashMap<String, Double>()
            for (t in upcoming) {
                features[t.id] = estimateFeatures(
                    artist = t.artist,
                    title = t.title,
                    album = t.album,
                ).energy
            }
            val seedEnergy = estimateFeatures(
                artist = current.artist,
                title = current.title,
                album = current.album,
            ).energy
            val pinned = upcoming.filter { pinnedIds.contains(it.id) }.map { it.id }
            val result = QueueOptimizerCore.optimize(upcoming, features, pinned, seedEnergy) { it.id }
            pinnedIds.clear()
            PrewarmCore.resetPrewarm()
            val removeIdx = q.indices.filter { it != currentIdx }.sortedDescending()
            for (i in removeIdx) engine.remove(listOf(i))
            val playable = buildPlayable(result.order)
            if (playable.isNotEmpty()) engine.add(playable)
            refreshQueue()
            val mappedActive = _ui.value.active ?: current
            _ui.update { st -> st.copy(queue = listOf(mappedActive) + playable) }
            notifyQueueChanged(_ui.value.queue, mappedActive.id)
            VibeSortResult(
                count = playable.size,
                largestStep = result.largestStep,
                honest = QueueOptimizerCore.stepWithinBound(result.largestStep),
            )
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.optimizeVibe", t)
            VibeSortResult(0, 0.0, true)
        }
    }

    // ── D12 — likes ──────────────────────────────────────────────────

    suspend fun toggleLike(track: Track): Boolean {
        // House rule 14 — no URL/localUri/encryptedUrl in persisted favorites.
        val meta = track.copy(streamUrl = null, localUri = null, encryptedUrl = null)
        val nowFav = try {
            deps.store.toggleFavorite(meta)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.like.persist", t)
            return false
        }
        _ui.update { state ->
            val next = state.favorites.toMutableSet()
            if (nowFav) next.add(track.id) else next.remove(track.id)
            state.copy(favorites = next)
        }
        try {
            if (nowFav) deps.bridge.liked(track, surface) else deps.bridge.unliked(track)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.like.evidence", t)
        }
        toast(
            if (nowFav) "Added to Liked Songs" else "Removed from Liked Songs",
            if (nowFav) "heart" else "heart-dislike-outline",
        )
        return nowFav
    }

    // ── D13 / D14 — active-track effect: history + sole instrumentation ──

    /**
     * Invoked when the authoritative engine active track changes. Applies
     * baked SmartVolume + ReplayGain first (both ownership paths), then
     * applies the single-owner instrumentation gate. Returns true when the
     * provider instrumented the transition.
     */
    suspend fun handleActiveTrackChange(
        track: Track?,
        appState: String?,
        surfaceOverride: SourceSurface? = null,
    ): Boolean {
        if (track == null || track.id.isEmpty()) return false
        if (track.id == prevTrackId) return false

        applyTrackAudio(track)
        _ui.update {
            it.copy(
                active = track,
                optimistic = if (it.optimistic != null) null else it.optimistic,
            )
        }
        notifyQueueChanged(_ui.value.queue, track.id)

        if (!OwnershipCore.providerOwnsTransition(appState, track.id, prevTrackId)) {
            prevTrackId = track.id
            return false
        }
        val prevId = prevTrackId
        prevTrackId = track.id

        if (prevId.isNotEmpty()) {
            try {
                deps.bridge.trackFinished(
                    pendingSkip,
                    if (pendingSkip) "skip" else "jump",
                )
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                AudioLog.warn("controller.active.finish", t)
            }
            pendingSkip = false
        }

        if (track.id != recentPushed) {
            recentPushed = track.id
            val meta = track.copy(streamUrl = null, localUri = null, encryptedUrl = null)
            try {
                deps.store.pushRecent(meta)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                AudioLog.warn("controller.recent.push", t)
            }
            try {
                deps.store.incrementPlayCount(meta)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                AudioLog.warn("controller.playCount", t)
            }
        }
        try {
            deps.bridge.trackStarted(track, surfaceOverride ?: surface, track.isRecommended)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.active.start", t)
        }
        if (prevId.isNotEmpty()) primeWave1(track.id)
        return true
    }

    private fun applyTrackAudio(active: Track) {
        try {
            val smartOn = deps.store.getSmartVolumeSetting() ?: SmartVolume.DEFAULT_ON
            lastSmartVolumeSetting = smartOn
            applySmartVolumeMultiplier(active, smartOn)
            val queue = _ui.value.queue
            val loudness = BakedAudioLookup.loudness(active)
            if (ReplayGainCore.isSingleAlbumQueue(active, queue)) {
                ReplayGainCore.applyAlbumGainForTracks(queue.map { BakedAudioLookup.loudness(it) })
            } else {
                ReplayGainCore.applyReplayGainForTrack(loudness)
            }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.active.audio", t)
        }
    }

    private suspend fun primeWave1(activeId: String) {
        try {
            val q = engine.getQueue()
            val idx = q.indexOfFirst { it.id == activeId }
            if (idx >= 0) {
                PrewarmCore.primePrewarm(q, idx)
                primeImagePrewarm(q, idx)
            }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.primeWave1", t)
        }
    }

    /** Force a pending debounced queue save to hit storage immediately. */
    suspend fun flushQueuePersistence(queueSaver: DebouncedQueueSaver) {
        try {
            queueSaver.flush()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("controller.queue.flush", t)
        }
    }

    fun launchBackground(block: suspend () -> Unit) {
        val s = scope
        if (s != null) {
            s.launch {
                try {
                    block()
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    AudioLog.warn("controller.background", t)
                }
            }
        }
    }
}
