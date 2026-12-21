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
    private var tickJob: Job? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var serviceStartMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        serviceStartMs = android.os.SystemClock.elapsedRealtime()
        val runtime = TsfContainer.init(applicationContext)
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
            val engine = audio.engine
            val controller = audio.controller
            var lastPlaying = false
            var lastActiveId: String? = null
            while (isActive) {
                delay(AudioTuning.PLAYBACK_TICK_MS)
                val position = engine.getPositionMs()
                val duration = engine.getDurationMs()
                serviceCore.onTick(positionMs = position, durationMs = duration)
                controller.updateProgress(positionMs = position, durationMs = duration, isPlaying = engine.isPlaying())
                // F32: [TSF-PERF] play→audio / skip→audio lab markers.
                val playing = engine.isPlaying()
                val activeId = controller.ui.value.active?.id
                if (playing && !lastPlaying) {
                    android.util.Log.i("TSF-PERF", "play_to_audio ${android.os.SystemClock.elapsedRealtime() - serviceStartMs}ms")
                }
                if (playing && activeId != null && lastActiveId != null && activeId != lastActiveId) {
                    android.util.Log.i("TSF-PERF", "skip_to_audio ${android.os.SystemClock.elapsedRealtime() - serviceStartMs}ms")
                }
                lastPlaying = playing
                lastActiveId = activeId ?: lastActiveId
            }
        }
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
        super.onDestroy()
    }

    companion object {
        /** Placeholder guard: keeps notification-channel constants honest. */
        const val CHANNEL_ID: String = "tsf_playback"
        const val NOTIFICATION_ID: Int = 0x5453
    }
}
