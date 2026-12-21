package com.tsf.music

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.tsf.music.core.audio.AudioLog
import kotlinx.coroutines.CancellationException

/**
 * #75 — production Media3 seam that connects the app to the real
 * [TsfPlaybackService] (`MediaSessionService`) through a `SessionToken` and a
 * retained `MediaController`. The controller keeps the service process bound
 * for the app lifetime so foreground playback survives backgrounding, and its
 * connection callback releases the controller when the graph is torn down.
 */
@OptIn(UnstableApi::class)
class PlaybackServiceConnection(private val context: Context) {

    private val lock = Any()
    private var pending: ListenableFuture<MediaController>? = null
    private var released = false

    @Volatile
    var controller: MediaController? = null
        private set

    @Volatile
    var lastError: Throwable? = null
        private set

    fun connect() {
        val token = try {
            SessionToken(
                context,
                ComponentName(context, TsfPlaybackService::class.java),
            )
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            lastError = t
            AudioLog.warn("container.playbackService.token", t)
            return
        }
        val future = try {
            MediaController.Builder(context, token)
                .setApplicationLooper(Looper.getMainLooper())
                .buildAsync()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            lastError = t
            AudioLog.warn("container.playbackService.connect", t)
            return
        }
        val accepted = synchronized(lock) {
            if (released || pending != null || controller != null) {
                false
            } else {
                pending = future
                true
            }
        }
        if (!accepted) {
            future.cancel(false)
            return
        }
        future.addListener({
            val connected = try {
                future.get()
            } catch (t: Throwable) {
                synchronized(lock) {
                    if (pending === future) pending = null
                }
                lastError = t
                AudioLog.warn("container.playbackService.connected", t)
                return@addListener
            }
            val keep = synchronized(lock) {
                if (released || pending !== future) {
                    false
                } else {
                    pending = null
                    controller = connected
                    lastError = null
                    true
                }
            }
            if (!keep) releaseController(connected)
        }, ContextCompat.getMainExecutor(context))
    }

    fun release() {
        val toRelease: MediaController?
        val toCancel: ListenableFuture<MediaController>?
        synchronized(lock) {
            released = true
            toRelease = controller
            controller = null
            toCancel = pending
            pending = null
        }
        toCancel?.cancel(false)
        if (toRelease != null) releaseController(toRelease)
    }

    private fun releaseController(controller: MediaController) {
        val main = Looper.getMainLooper()
        if (Looper.myLooper() == main) {
            try {
                controller.release()
            } catch (t: Throwable) {
                AudioLog.warn("container.playbackService.release", t)
            }
        } else {
            Handler(main).post {
                try {
                    controller.release()
                } catch (t: Throwable) {
                    AudioLog.warn("container.playbackService.release", t)
                }
            }
        }
    }
}
