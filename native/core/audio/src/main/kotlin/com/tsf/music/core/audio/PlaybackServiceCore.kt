package com.tsf.music.core.audio

import com.tsf.music.core.database.TsfStore
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.network.refreshStreamUrl
import com.tsf.music.core.network.resolveStreamUrl
import com.tsf.music.core.network.ytRefreshStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

data class ServiceDeps(
    val store: TsfStore,
    val bridge: PlayerMindbeatBridge,
    val appState: () -> String = { "background" },
    val getAutoplay: () -> Boolean = { store.getAutoplay() },
    val refreshSaavnUrl: suspend (Track) -> String? = { refreshStreamUrl(it) },
    val refreshYtUrl: suspend (Track) -> String? = { ytRefreshStream(it) },
    val resolveStreamUrl: (Track) -> String? = { t -> com.tsf.music.core.network.resolveStreamUrl(t) },
    val waitMs: suspend (Long) -> Unit = { delay(it) },
)

/**
 * D16–D19 — headless playback-service core, verbatim port of
 * `src/player/service.ts`. The Media3 `MediaSessionService` delegates every
 * remote event, progress tick, playback error and queue-end to this class.
 */
class PlaybackServiceCore(
    private val engine: AudioEngine,
    private val deps: ServiceDeps,
) {
    private val smartVolume = SmartVolumeCore.Engine(
        readSetting = { deps.store.getSmartVolumeSetting() },
        writeSetting = { deps.store.setSmartVolumeSetting(it) },
    )
    private val crossfade = CrossfadeCore.Engine(
        storeValue = { deps.store.getCrossfadeSeconds() },
        persist = { deps.store.setCrossfadeSeconds(it) },
    )
    private val playbackRate = PlaybackRateCore(
        readSetting = { deps.store.getPlaybackRateSetting() },
        writeSetting = { deps.store.setPlaybackRateSetting(it) },
        applyToPlayer = { /* applied to the engine in initHeadless (suspend) */ },
    )

    var headlessInitialized: Boolean = false
        private set

    @Volatile
    private var lastSmartVolumeSetting: Boolean? = null

    var lastTrackId: String = ""
        private set
    var refreshing: Boolean = false
        private set
    var extending: Boolean = false
        private set

    private var radioServedCount: Int = 0
    private val radioListenRatios = ArrayList<Double>()
    private var pendingSkip: Boolean = false

    val radioListenRatioCount: Int get() = radioListenRatios.size
    val radioServedSnapshot: Int get() = radioServedCount

    /**
     * D16 — headless context honors persisted smart-volume / crossfade /
     * playback-rate settings. Lazy + idempotent: the UI provider may never
     * run when the app is killed, and re-invocation never double-applies.
     */
    suspend fun initHeadless() {
        if (headlessInitialized) return
        try {
            smartVolume.init()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.initSmartVolume", t)
        }
        try {
            crossfade.init()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.initCrossfade", t)
        }
        try {
            playbackRate.initPlaybackRate()
            engine.setRate(playbackRate.currentRate())
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.initPlaybackRate", t)
        }
        headlessInitialized = true
    }

    // ── D16 — remote handlers ─────────────────────────────────────────

    suspend fun remotePlay() {
        try {
            engine.play()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.remotePlay", t)
        }
    }

    suspend fun remotePause() {
        try {
            engine.pause()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.remotePause", t)
        }
    }

    suspend fun remoteNext() {
        try {
            deps.bridge.markPendingSkip()
            pendingSkip = true
            // Seed lastTrackId with the pre-skip active row so the next tick
            // detects the jump to the new row (TS RemoteNext parity).
            val idx = try {
                engine.getActiveIndex()
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                AudioLog.warn("service.remoteNext.index", t)
                null
            }
            if (idx != null) {
                val current = try {
                    engine.getQueue().getOrNull(idx)
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    AudioLog.warn("service.remoteNext.track", t)
                    null
                }
                if (current != null && current.id.isNotEmpty() && current.id != lastTrackId) {
                    lastTrackId = current.id
                }
            }
            engine.skipToNext()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.remoteNext", t)
        }
    }

    suspend fun remotePrevious() {
        try {
            engine.skipToPrevious()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.remotePrevious", t)
        }
    }

    suspend fun remoteSeek(positionMs: Long) {
        try {
            engine.seekTo(positionMs.coerceAtLeast(0L))
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.remoteSeek", t)
        }
    }

    suspend fun remoteDuck(paused: Boolean) {
        if (!paused) return
        try {
            engine.pause()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.remoteDuck", t)
        }
    }

    // ── D17 — 1s progress tick ────────────────────────────────────────

    private suspend fun applyHeadlessTrack(track: Track, queue: List<Track>, index: Int) {
        try {
            smartVolume.applyForTrack(BakedAudioLookup.energy(track))
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.tick.smartVolume", t)
        }
        try {
            // TS service.ts applies per-track ReplayGain on headless transitions;
            // album mode lives only in the foreground PlayerProvider effect.
            ReplayGainCore.applyReplayGainForTrack(BakedAudioLookup.loudness(track))
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.tick.replayGain", t)
        }
        try {
            playbackRate.initPlaybackRate()
            engine.setRate(playbackRate.currentRate())
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.tick.rate", t)
        }
        try {
            PrewarmCore.primePrewarm(queue, index)
            com.tsf.music.core.network.primeImagePrewarm(queue, index)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.tick.prime", t)
        }
    }

    suspend fun onTick(positionMs: Long, durationMs: Long) {
        try {
            val queue = engine.getQueue()
            val idx = engine.getActiveIndex()
            val active = if (idx != null && idx in queue.indices) queue[idx] else null
            syncSmartVolumeSetting(active)
            if (active != null && active.id.isNotEmpty()) {
                if (active.id != lastTrackId) {
                    lastTrackId = active.id
                    crossfade.resetRamp()
                    if (OwnershipCore.serviceOwnsTransition(deps.appState())) {
                        try {
                            deps.bridge.trackFinished(false, "jump")
                        } catch (t: CancellationException) {
                            throw t
                        } catch (t: Throwable) {
                            AudioLog.warn("service.tick.finish", t)
                        }
                        try {
                            deps.bridge.trackStarted(
                                active,
                                if (active.isRecommended) SourceSurface.RADIO else SourceSurface.USER_QUEUE,
                                active.isRecommended,
                            )
                        } catch (t: CancellationException) {
                            throw t
                        } catch (t: Throwable) {
                            AudioLog.warn("service.tick.start", t)
                        }
                        applyHeadlessTrack(active, queue, idx ?: 0)
                    }
                    if (active.isRecommended) radioServedCount += 1
                    pendingSkip = false
                }
                if (durationMs > 0L) {
                    val ratio = positionMs.toDouble() / maxOf(1L, durationMs).toDouble()
                    if (ratio < 1.05) {
                        radioListenRatios.add(Math.min(1.0, ratio))
                        while (radioListenRatios.size > AudioTuning.HISTORY_LISTEN_RATIO_CAP) {
                            radioListenRatios.removeAt(0)
                        }
                    }
                }
                // Crossfade tick is fed from the headless loop so the ramp
                // survives the UI process being killed.
                crossfade.tick(positionMs / 1000.0, durationMs / 1000.0)
                // TS parity: every 1s tick feeds the ledger heartbeat with the
                // current position in ms; the ledger batches at 10s cadence.
                deps.bridge.heartbeat(positionMs.toDouble())
            }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.tick", t)
        }
    }

    /**
     * D24 — live Smart Volume toggle seam. Applies the persisted setting to
     * the shared VolumeBus immediately for the active track (OFF ⇒ exactly
     * 1.0, ON ⇒ current energy curve) and persists it. Never touches device
     * volume.
     */
    suspend fun setSmartVolume(on: Boolean) {
        lastSmartVolumeSetting = on
        try {
            smartVolume.setActive(on)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.smartVolume.setActive", t)
        }
        try {
            val queue = engine.getQueue()
            val idx = engine.getActiveIndex()
            val active = if (idx != null && idx in queue.indices) queue[idx] else null
            if (active != null) smartVolume.applyForTrack(BakedAudioLookup.energy(active))
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.smartVolume.apply", t)
        }
    }

    /**
     * D24 — the UI toggle writes only the persisted store; pick up an
     * external change on the 1s tick and re-apply the current energy curve
     * (or exactly 1.0 when OFF) without waiting for a track transition.
     */
    private fun syncSmartVolumeSetting(active: Track?) {
        val persisted = try {
            deps.store.getSmartVolumeSetting() ?: SmartVolume.DEFAULT_ON
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.smartVolume.read", t)
            return
        }
        if (lastSmartVolumeSetting == persisted) return
        lastSmartVolumeSetting = persisted
        try {
            smartVolume.syncActive(persisted, active?.let { BakedAudioLookup.energy(it) })
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.smartVolume.sync", t)
        }
    }

    // ── D18 — stale-URL recovery (single-flight) ──────────────────────

    suspend fun onPlaybackError() {
        if (refreshing) return
        refreshing = true
        try {
            val queue = engine.getQueue()
            val idx = engine.getActiveIndex() ?: return
            val current = queue.getOrNull(idx) ?: return
            if (current.source == TrackSource.ITUNES) return
            val fresh = if (current.source == TrackSource.YOUTUBE) {
                deps.refreshYtUrl(current)
            } else {
                deps.refreshSaavnUrl(current)
            }
            if (!fresh.isNullOrEmpty()) {
                engine.loadAndPlay(current.id, fresh)
            } else {
                engine.skipToNext()
            }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("service.playbackError", t)
            try {
                engine.skipToNext()
            } catch (skip: CancellationException) {
                throw skip
            } catch (skip: Throwable) {
                AudioLog.warn("service.playbackError.skip", skip)
            }
        } finally {
            refreshing = false
        }
    }

    // ── D19 — queue end + endless radio autoplay ──────────────────────

    suspend fun onQueueEnded() {
        crossfade.resetRamp()
        if (extending) return
        extending = true
        try {
            if (!deps.getAutoplay()) return
            val queue = engine.getQueue()
            val seed = queue.reversed().firstOrNull {
                !it.isRecommended && it.source == TrackSource.SAAVN
            } ?: queue.lastOrNull() ?: return

            if (radioServedCount > 0 && radioListenRatios.isNotEmpty()) {
                val avg = radioListenRatios.average()
                deps.bridge.stationEnded(radioServedCount, avg)
                radioServedCount = 0
                radioListenRatios.clear()
            }

            var radioTracks: List<Track> = try {
                deps.bridge.radio(seed, AudioTuning.RADIO_COUNT)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                AudioLog.warn("service.queueEnded.radio", t)
                emptyList()
            }
            if (radioTracks.isEmpty()) {
                radioTracks = try {
                    deps.bridge.legacyRadio(seed, AudioTuning.RADIO_COUNT)
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    AudioLog.warn("service.queueEnded.legacyRadio", t)
                    emptyList()
                }
            }
            val existing = queue.map { it.id }.toSet()
            val fresh = radioTracks
                .filter { !existing.contains(it.id) }
                .map { it.copy(isRecommended = true) }
            if (fresh.isEmpty()) return
            val playable = fresh.mapNotNull { t ->
                val url = try {
                    deps.resolveStreamUrl(t)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    AudioLog.warn("service.queueEnded.resolve", e)
                    null
                }
                if (url.isNullOrEmpty()) null else t.copy(streamUrl = url)
            }
            if (playable.isNotEmpty()) {
                engine.add(playable)
                engine.play()
            }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            // Offline / API hiccup: stop silently, the user can retry.
            AudioLog.warn("service.queueEnded", t)
        } finally {
            extending = false
        }
    }
}
