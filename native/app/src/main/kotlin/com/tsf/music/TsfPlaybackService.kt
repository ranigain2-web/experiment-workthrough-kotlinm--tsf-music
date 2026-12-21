package com.tsf.music

import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.tsf.music.core.audio.AudioTuning
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The real foreground playback service (issue #24, D16–D19): Media3
 * [MediaSessionService] over the app's single TsfContainer audio graph.
 * The service owns the MediaSession built on the engine's session player,
 * forwards every remote event / progress tick / playback error / queue-end
 * to the real [com.tsf.music.core.audio.PlaybackServiceCore], and keeps a
 * 1s tick loop driving both the service core and the controller progress.
 */
@UnstableApi
class TsfPlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var runtime: TsfContainer.Runtime? = null
    private var tickJob: Job? = null
    private var lastPlaying: Boolean = false
    private var lastActiveId: String? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        val runtime = TsfContainer.init(applicationContext)
        this.runtime = runtime
        lastPlaying = false
        lastActiveId = null
        val audio = runtime.audio
        val serviceCore = audio.serviceCore

        mediaSession = MediaSession.Builder(this, audio.engine.sessionPlayer).build()

        audio.engine.onPlaybackError = {
            serviceScope.launch { serviceCore.onPlaybackError() }
        }
        audio.engine.onQueueEnded = {
            serviceScope.launch { serviceCore.onQueueEnded() }
        }

        serviceScope.launch {
            // Media3 keeps the session foregrounded while playback is active.
            serviceCore.initHeadless()
        }

        tickJob = serviceScope.launch {
            while (isActive) {
                delay(AudioTuning.PLAYBACK_TICK_MS)
                tickOnce()
            }
        }
    }

    /** One headless 1s tick; also the loop body used by the live service. */
    internal suspend fun tickOnce() {
        val audio = runtime?.audio ?: return
        val engine = audio.engine
        val serviceCore = audio.serviceCore
        val controller = audio.controller
        val position = engine.getPositionMs()
        val duration = engine.getDurationMs()
        serviceCore.onTick(positionMs = position, durationMs = duration)
        controller.updateProgress(positionMs = position, durationMs = duration, isPlaying = engine.isPlaying())
        val playing = engine.isPlaying()
        val activeId = controller.ui.value.active?.id
        // F32: [TSF-PERF] audio-playing marker (play/skip -> audio lab metric).
        if (playing && activeId != null && (!lastPlaying || activeId != lastActiveId)) {
            PerfMark.event("audio-playing")
        }
        lastPlaying = playing
        lastActiveId = activeId ?: lastActiveId
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        tickJob?.cancel()
        serviceScope.cancel()
        mediaSession?.release()
        mediaSession = null
        runtime = null
        super.onDestroy()
    }

    companion object {
        /** Placeholder guard: keeps notification-channel constants honest. */
        const val CHANNEL_ID: String = "tsf_playback"
        const val NOTIFICATION_ID: Int = 0x5453
    }
}
