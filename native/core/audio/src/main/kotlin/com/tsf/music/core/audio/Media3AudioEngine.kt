package com.tsf.music.core.audio

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.tsf.music.core.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.PI
import kotlin.math.sin

/**
 * D18/D20/D21/D26/D28/D37 — real Media3 audio engine: dual ExoPlayer
 * crossfade (equal-power outgoing + incoming with gapless handoff),
 * Media3 AudioProcessors for ReplayGain/limiter (D26) and the 2048-point
 * FFT visualizer tap (D28), ResolvingDataSource stale-URL rewrite (D18),
 * OkHttp network transport and a MediaSession-projectable player facade.
 */
@UnstableApi
class Media3AudioEngine(
    context: Context,
    private val crossfadeSecondsProvider: () -> Int = { Crossfade.DEFAULT_SECONDS },
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : AudioEngine {
    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    val staleUrlCache: StaleUrlCache = StaleUrlCache()

    val gainProcessor: GainLimiterAudioProcessor = GainLimiterAudioProcessor()
    val fftProcessor: FftVisualizerAudioProcessor = FftVisualizerAudioProcessor(nowMs)

    private val httpClient: OkHttpClient by lazy { OkHttpClient.Builder().build() }
    private val dataSourceFactory: StaleUrlDataSourceFactory by lazy {
        StaleUrlDataSourceFactory(OkHttpDataSource.Factory(httpClient), staleUrlCache)
    }
    private val mediaSourceFactory: DefaultMediaSourceFactory by lazy {
        DefaultMediaSourceFactory(appContext).setDataSourceFactory(dataSourceFactory)
    }

    private val playerA: ExoPlayer = buildPlayer()
    private val playerB: ExoPlayer = buildPlayer()

    /** MediaSession-facing facade; routes every command to the active engine. */
    val sessionPlayer: Player = EngineSessionPlayer()

    private val queue = ArrayList<Track>()
    private var activeIndex: Int? = null
    private var activeSlot: Int = 0
    private var wantPlaying: Boolean = false
    private var repeatMode: RepeatMode = RepeatMode.OFF
    private var shuffleEnabled: Boolean = false
    private var released: Boolean = false

    @Volatile
    private var baseOutputGain: Double = 1.0
    private var crossfadeActive: Boolean = false
    private var crossfadeTargetIndex: Int = -1
    private var crossfadeProgress: Double = 0.0
    private var watchScheduled: Boolean = false

    private val sessionListeners = LinkedHashSet<Player.Listener>()

    var onPlaybackError: (() -> Unit)? = null
    var onQueueEnded: (() -> Unit)? = null

    private val watchRunnable = object : Runnable {
        override fun run() {
            watchScheduled = false
            if (!wantPlaying || released) return
            updateCrossfade()
            if (wantPlaying && !released && !watchScheduled) {
                watchScheduled = true
                mainHandler.postDelayed(this, CROSSFADE_POLL_MS)
            }
        }
    }

    private val playerAListener = playerListener(0)
    private val playerBListener = playerListener(1)

    init {
        playerA.addListener(playerAListener)
        playerB.addListener(playerBListener)
        playerA.volume = 1f
        playerB.volume = 0f
        val current = VolumeBus.currentWrittenVolume()
        val rg = safeGain(VolumeBus.currentReplayGainFactor())
        baseOutputGain = clamp01(current / rg)
        VolumeBus.writer = { effective -> onBusVolume(effective) }
    }

    private fun safeGain(v: Double): Double = if (v.isFinite() && v > 0.0) v else 1.0

    private fun buildPlayer(): ExoPlayer {
        val processors = arrayOf<AudioProcessor>(gainProcessor, fftProcessor)
        val renderers = DspRenderersFactory(appContext, processors)
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        return ExoPlayer.Builder(appContext)
            .setLooper(Looper.getMainLooper())
            .setRenderersFactory(renderers)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(attrs, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
    }

    private fun playerListener(slot: Int): Player.Listener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            if (activeSlot == slot && !released) {
                onPlaybackError?.invoke()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (activeSlot != slot || released) return
            if (playbackState == Player.STATE_ENDED && !crossfadeActive) {
                onQueueEnded?.invoke()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (activeSlot != slot || released || crossfadeActive) return
            val id = mediaItem?.mediaId ?: return
            val idx = queue.indexOfFirst { it.id == id }
            if (idx >= 0 && idx != activeIndex) {
                activeIndex = idx
                VolumeBus.clearFadeFactor("crossfade")
            }
        }
    }

    private fun activePlayer(): ExoPlayer = if (activeSlot == 0) playerA else playerB
    private fun standbyPlayer(): ExoPlayer = if (activeSlot == 0) playerB else playerA

    private fun itemUri(track: Track): String? =
        track.localUri?.takeIf { it.isNotEmpty() }
            ?: track.streamUrl?.takeIf { it.isNotEmpty() }
            ?: track.previewUrl?.takeIf { it.isNotEmpty() }
            ?: track.encryptedUrl?.takeIf { it.isNotEmpty() }

    private fun mediaItem(track: Track): MediaItem? {
        val uri = itemUri(track) ?: return null
        val metadataBuilder = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
        if (track.artwork.isNotEmpty()) {
            metadataBuilder.setArtworkUri(Uri.parse(track.artwork))
        }
        return MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(uri)
            .setMediaMetadata(metadataBuilder.build())
            .build()
    }

    private fun mediaItemsOf(list: List<Track>): List<MediaItem> =
        list.mapNotNull { mediaItem(it) }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
            return
        }
        mainHandler.post {
            try {
                block()
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                AudioLog.warn("audio.engine.main", t)
            }
        }
    }

    private suspend fun <T> onMainSuspend(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        return suspendCancellableCoroutine { cont: CancellableContinuation<T> ->
            mainHandler.post {
                try {
                    cont.resume(block())
                } catch (t: Throwable) {
                    cont.resumeWithException(t)
                }
            }
        }
    }

    override suspend fun setup(): Unit = onMainSuspend {
        if (!released) {
            activePlayer().setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true,
            )
        }
    }

    override suspend fun getQueue(): List<Track> = onMainSuspend { queue.toList() }

    override suspend fun getActiveIndex(): Int? = onMainSuspend { activeIndex }

    override suspend fun isPlaying(): Boolean = onMainSuspend { wantPlaying && activePlayer().isPlaying }

    override suspend fun getPositionMs(): Long = onMainSuspend {
        if (activeIndex == null) 0L else activePlayer().currentPosition.coerceAtLeast(0L)
    }

    override suspend fun getDurationMs(): Long = onMainSuspend { durationMain() }

    private fun durationMain(): Long {
        val d = activePlayer().duration
        if (d != C.TIME_UNSET && d > 0L) return d
        val idx = activeIndex ?: return 0L
        val sec = queue.getOrNull(idx)?.duration ?: 0.0
        return if (sec.isFinite() && sec > 0.0) (sec * 1000.0).toLong() else 0L
    }

    override suspend fun reset() = onMainSuspend {
        stopWatch()
        crossfadeActive = false
        crossfadeTargetIndex = -1
        crossfadeProgress = 0.0
        wantPlaying = false
        queue.clear()
        activeIndex = null
        playerA.stop()
        playerB.stop()
        playerA.clearMediaItems()
        playerB.clearMediaItems()
        VolumeBus.clearFadeFactor("crossfade")
    }

    override suspend fun add(tracks: List<Track>, at: Int?) = onMainSuspend {
        if (tracks.isEmpty()) return@onMainSuspend
        val oldSize = queue.size
        val index = (at ?: oldSize).coerceIn(0, oldSize)
        queue.addAll(index, tracks)
        val player = activePlayer()
        if (player.mediaItemCount == oldSize && oldSize > 0) {
            val items = mediaItemsOf(tracks)
            if (items.isNotEmpty()) player.addMediaItems(index, items)
        }
        val idx = activeIndex
        if (idx != null && index <= idx) {
            activeIndex = idx + tracks.size
        }
    }

    override suspend fun remove(indices: List<Int>) = onMainSuspend {
        val valid = indices.distinct().filter { it in queue.indices }.sortedDescending()
        if (valid.isEmpty()) return@onMainSuspend
        val player = activePlayer()
        val mirrored = player.mediaItemCount == queue.size
        val oldActive = activeIndex
        var activeRemoved = false
        var removedBefore = 0
        for (i in indices.distinct().filter { it in queue.indices }) {
            if (oldActive != null && i < oldActive) removedBefore += 1
            if (oldActive != null && i == oldActive) activeRemoved = true
        }
        for (i in valid) {
            queue.removeAt(i)
            if (mirrored && i < player.mediaItemCount) player.removeMediaItems(i, i + 1)
        }
        activeIndex = when {
            oldActive == null -> null
            activeRemoved -> if (queue.isEmpty()) null else oldActive.coerceIn(0, queue.size - 1)
            else -> (oldActive - removedBefore).coerceIn(0, maxOf(0, queue.size - 1))
        }
        if (activeRemoved) {
            crossfadeActive = false
            stopWatch()
            wantPlaying = false
            player.stop()
        }
    }

    override suspend fun skipTo(index: Int, positionMs: Long) = onMainSuspend {
        skipToMain(index, positionMs)
    }

    private fun skipToMain(index: Int, positionMs: Long) {
        if (index !in queue.indices) return
        val items = mediaItemsOf(queue)
        if (items.isEmpty()) {
            activeIndex = index
            return
        }
        val target = queue.getOrNull(index)?.id?.let { id -> items.indexOfFirst { it.mediaId == id } }
            ?.takeIf { it >= 0 } ?: 0
        cancelCrossfade()
        activeIndex = index
        val player = activePlayer()
        player.setMediaItems(items, target, positionMs.coerceAtLeast(0L))
        player.setRepeatMode(repeatModeForExo())
        player.prepare()
        player.playWhenReady = wantPlaying
        standbyPlayer().stop()
        standbyPlayer().clearMediaItems()
        standbyPlayer().volume = 0f
        VolumeBus.clearFadeFactor("crossfade")
        applyCurrentVolumes()
        if (wantPlaying) startWatch()
    }

    override suspend fun skipToNext() = onMainSuspend { skipToNextMain() }

    private fun skipToNextMain() {
        val idx = activeIndex ?: 0
        val next = when {
            idx + 1 < queue.size -> idx + 1
            repeatMode == RepeatMode.QUEUE && queue.isNotEmpty() -> 0
            else -> return
        }
        skipToMain(next, 0L)
    }

    override suspend fun skipToPrevious() = onMainSuspend { skipToPreviousMain() }

    private fun skipToPreviousMain() {
        val idx = activeIndex ?: 0
        val prev = if (idx - 1 >= 0) idx - 1 else 0
        skipToMain(prev, 0L)
    }

    override suspend fun loadAndPlay(trackId: String, url: String) = onMainSuspend {
        val idx = queue.indexOfFirst { it.id == trackId }
        if (idx < 0) {
            // Track absent from the queue: append when a URL is available is
            // not allowed to silently invent rows; report and stop.
            AudioLog.warn("audio.engine.loadMissing", IllegalStateException("missing $trackId"))
            return@onMainSuspend
        }
        val row = queue[idx]
        val oldUrl = itemUri(row)
        staleUrlCache.remember(oldUrl, url)
        queue[idx] = row.copy(streamUrl = url, localUri = null)
        wantPlaying = true
        skipToMain(idx, 0L)
        activePlayer().playWhenReady = true
        startWatch()
    }

    override suspend fun play() = onMainSuspend { playMain() }

    private fun playMain() {
        if (released) return
        wantPlaying = true
        val idx = activeIndex
        if (idx == null && queue.isNotEmpty()) {
            activeIndex = 0
        }
        val player = activePlayer()
        if (player.mediaItemCount == 0 && queue.isNotEmpty()) {
            val items = mediaItemsOf(queue)
            if (items.isNotEmpty()) {
                val start = (activeIndex ?: 0).coerceIn(0, queue.size - 1)
                val target = queue[start].id.let { id -> items.indexOfFirst { it.mediaId == id }.coerceAtLeast(0) }
                player.setMediaItems(items, target, 0L)
                player.setRepeatMode(repeatModeForExo())
                player.prepare()
            }
        } else if (player.playbackState == Player.STATE_IDLE) {
            player.prepare()
        }
        player.playWhenReady = true
        applyCurrentVolumes()
        startWatch()
    }

    override suspend fun pause() = onMainSuspend { pauseMain() }

    private fun pauseMain() {
        wantPlaying = false
        activePlayer().playWhenReady = false
        standbyPlayer().playWhenReady = false
        stopWatch()
    }

    override suspend fun seekTo(positionMs: Long) = onMainSuspend {
        activePlayer().seekTo(positionMs.coerceAtLeast(0L))
    }

    override suspend fun setRepeatMode(mode: RepeatMode) = onMainSuspend {
        repeatMode = mode
        val exo = repeatModeForExo()
        playerA.repeatMode = exo
        playerB.repeatMode = exo
    }

    private fun repeatModeForExo(): Int = when (repeatMode) {
        RepeatMode.OFF -> Player.REPEAT_MODE_OFF
        RepeatMode.QUEUE -> Player.REPEAT_MODE_ALL
        RepeatMode.TRACK -> Player.REPEAT_MODE_ONE
    }

    override suspend fun setRate(rate: Double) = onMainSuspend {
        val params = PlaybackParameters(rate.toFloat())
        playerA.playbackParameters = params
        playerB.playbackParameters = params
    }

    // ── D25/D26 — bus actuation (ReplayGain in DSP, smart×fade in stream volume) ──

    private fun onBusVolume(effective: Double) {
        val rg = safeGain(VolumeBus.currentReplayGainFactor())
        val base = if (effective.isFinite()) clamp01(effective / rg) else 0.0
        onMain {
            baseOutputGain = base
            applyCurrentVolumes()
        }
    }

    private fun clamp01(v: Double): Double = if (!v.isFinite()) 1.0 else Math.max(0.0, Math.min(1.0, v))

    private fun applyCurrentVolumes() {
        val base = baseOutputGain
        val active = activePlayer()
        val standby = standbyPlayer()
        if (!crossfadeActive) {
            active.volume = base.toFloat()
            standby.volume = 0f
            return
        }
        val p = crossfadeProgress.coerceIn(0.0, 1.0)
        val cos = CrossfadeCore.fadeCurveFactor(p)
        val sin = sin(p * PI / 2.0)
        val crossfadeOwnsBus = VolumeBus.activeFadeOwner() == "crossfade"
        if (crossfadeOwnsBus) {
            val nonFadeBase = if (cos > 1e-4) base / cos else base
            active.volume = base.toFloat()
            standby.volume = clamp01(nonFadeBase * sin).toFloat()
        } else {
            active.volume = clamp01(base * cos).toFloat()
            standby.volume = clamp01(base * sin).toFloat()
        }
    }

    // ── D20/D21 — dual-ExoPlayer crossfade and gapless handoff ────────

    private fun startWatch() {
        if (!watchScheduled && !released) {
            watchScheduled = true
            mainHandler.postDelayed(watchRunnable, CROSSFADE_POLL_MS)
        }
    }

    private fun stopWatch() {
        watchScheduled = false
        mainHandler.removeCallbacks(watchRunnable)
    }

    private fun updateCrossfade() {
        val idx = activeIndex ?: return
        val fade = CrossfadeCore.clampCrossfadeSeconds(crossfadeSecondsProvider()).toDouble()
        val durationMs = durationMain()
        if (fade <= 0.0 || durationMs <= 0L) {
            if (crossfadeActive) cancelCrossfade()
            return
        }
        val positionSec = activePlayer().currentPosition / 1000.0
        val durationSec = durationMs / 1000.0
        val remaining = durationSec - positionSec
        if (remaining > fade) {
            if (crossfadeActive) cancelCrossfade()
            return
        }
        val nextIdx = when {
            idx + 1 < queue.size -> idx + 1
            repeatMode == RepeatMode.QUEUE && queue.isNotEmpty() -> 0
            else -> return
        }
        val progress = (1.0 - remaining / fade).coerceIn(CADENCE_PROGRESS_MIN, 1.0)
        if (crossfadeTargetIndex != nextIdx) {
            if (crossfadeActive) cancelCrossfade()
            beginCrossfade(nextIdx)
        }
        crossfadeProgress = progress
        applyCurrentVolumes()
        if (progress >= 1.0) performHandoff()
    }

    private fun beginCrossfade(nextIdx: Int) {
        val standby = standbyPlayer()
        val items = mediaItemsOf(queue)
        if (items.isEmpty()) return
        val target = queue[nextIdx].id.let { id -> items.indexOfFirst { it.mediaId == id } }
        if (target < 0) return
        standby.setMediaItems(items, target, 0L)
        standby.setRepeatMode(repeatModeForExo())
        standby.playbackParameters = activePlayer().playbackParameters
        standby.volume = 0f
        standby.prepare()
        standby.playWhenReady = true
        crossfadeActive = true
        crossfadeTargetIndex = nextIdx
        crossfadeProgress = 0.0
    }

    private fun cancelCrossfade() {
        if (!crossfadeActive) {
            crossfadeTargetIndex = -1
            crossfadeProgress = 0.0
            return
        }
        val standby = standbyPlayer()
        standby.playWhenReady = false
        standby.stop()
        standby.clearMediaItems()
        standby.volume = 0f
        crossfadeActive = false
        crossfadeTargetIndex = -1
        crossfadeProgress = 0.0
    }

    private fun performHandoff() {
        val target = crossfadeTargetIndex
        if (target !in queue.indices) {
            cancelCrossfade()
            return
        }
        val old = activePlayer()
        val fresh = standbyPlayer()
        val oldListeners = sessionListeners.toList()
        for (l in oldListeners) old.removeListener(l)
        activeSlot = if (activeSlot == 0) 1 else 0
        activeIndex = target
        old.playWhenReady = false
        old.stop()
        old.clearMediaItems()
        old.volume = 0f
        VolumeBus.clearFadeFactor("crossfade")
        crossfadeActive = false
        crossfadeTargetIndex = -1
        crossfadeProgress = 0.0
        for (l in oldListeners) {
            fresh.addListener(l)
        }
        applyCurrentVolumes()
        val timeline: Timeline = fresh.currentTimeline
        for (l in oldListeners) {
            l.onTimelineChanged(timeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
            l.onMediaItemTransition(fresh.currentMediaItem, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
            l.onPlaybackStateChanged(fresh.playbackState)
            l.onIsPlayingChanged(fresh.isPlaying)
        }
    }

    fun release() {
        onMain {
            if (released) return@onMain
            released = true
            stopWatch()
            sessionListeners.clear()
            playerA.removeListener(playerAListener)
            playerB.removeListener(playerBListener)
            playerA.release()
            playerB.release()
            VolumeBus.writer = {}
        }
    }

    // ── MediaSession projection facade ────────────────────────────────

    private inner class EngineSessionPlayer : ForwardingPlayer(activePlayer()) {
        override fun getApplicationLooper(): Looper = Looper.getMainLooper()

        override fun addListener(listener: Player.Listener) {
            onMain {
                sessionListeners.add(listener)
                activePlayer().addListener(listener)
            }
        }

        override fun removeListener(listener: Player.Listener) {
            onMain {
                sessionListeners.remove(listener)
                playerA.removeListener(listener)
                playerB.removeListener(listener)
            }
        }

        override fun setMediaItems(mediaItems: List<MediaItem>) = setMediaItems(mediaItems, true)
        override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) =
            activePlayer().setMediaItems(mediaItems, resetPosition)
        override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) =
            activePlayer().setMediaItems(mediaItems, startIndex, startPositionMs)
        override fun addMediaItems(mediaItems: List<MediaItem>) = activePlayer().addMediaItems(mediaItems)
        override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) =
            activePlayer().addMediaItems(index, mediaItems)
        override fun removeMediaItems(fromIndex: Int, toIndex: Int) =
            activePlayer().removeMediaItems(fromIndex, toIndex)
        override fun clearMediaItems() = activePlayer().clearMediaItems()
        override fun moveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) =
            activePlayer().moveMediaItems(fromIndex, toIndex, newIndex)

        override fun prepare() = activePlayer().prepare()
        override fun getPlaybackState(): Int = activePlayer().playbackState
        override fun isPlaying(): Boolean = wantPlaying && activePlayer().isPlaying
        override fun getPlayerError(): PlaybackException? = activePlayer().playerError
        override fun play() = playMain()
        override fun pause() = pauseMain()
        override fun setPlayWhenReady(playWhenReady: Boolean) {
            if (playWhenReady) playMain() else pauseMain()
        }
        override fun getPlayWhenReady(): Boolean = wantPlaying
        override fun getRepeatMode(): Int = repeatModeForExo()
        override fun setRepeatMode(repeatMode: Int) {
            engineRepeatMode(repeatMode)?.let { setRepeatModeMain(it) }
        }
        override fun getShuffleModeEnabled(): Boolean = shuffleEnabled
        override fun setShuffleModeEnabled(enabled: Boolean) {
            shuffleEnabled = enabled
        }
        override fun isLoading(): Boolean = activePlayer().isLoading
        override fun seekToDefaultPosition() = seekTo(0L)
        override fun seekToDefaultPosition(mediaItemIndex: Int) = skipToMain(mediaItemIndex, 0L)
        override fun seekTo(positionMs: Long) = activePlayer().seekTo(positionMs.coerceAtLeast(0L))
        override fun seekTo(mediaItemIndex: Int, positionMs: Long) = skipToMain(mediaItemIndex, positionMs)
        override fun seekBack() = activePlayer().seekBack()
        override fun seekForward() = activePlayer().seekForward()
        override fun hasPreviousMediaItem(): Boolean = activeIndex != null && (activeIndex ?: 0) > 0
        override fun seekToPreviousMediaItem() = skipToPreviousMain()
        override fun seekToPrevious() = skipToPreviousMain()
        override fun hasNextMediaItem(): Boolean {
            val idx = activeIndex ?: return false
            return idx + 1 < queue.size || (this@Media3AudioEngine.repeatMode == RepeatMode.QUEUE && queue.isNotEmpty())
        }
        override fun seekToNextMediaItem() = skipToNextMain()
        override fun seekToNext() = skipToNextMain()
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
            playerA.playbackParameters = playbackParameters
            playerB.playbackParameters = playbackParameters
        }
        override fun setPlaybackSpeed(speed: Float) {
            setPlaybackParameters(PlaybackParameters(speed))
        }
        override fun getPlaybackParameters(): PlaybackParameters = activePlayer().playbackParameters
        override fun stop() {
            pauseMain()
            activePlayer().stop()
        }
        override fun release() = this@Media3AudioEngine.release()
        override fun getCurrentTracks(): Tracks = activePlayer().currentTracks
        override fun getTrackSelectionParameters(): TrackSelectionParameters =
            activePlayer().trackSelectionParameters
        override fun setTrackSelectionParameters(parameters: TrackSelectionParameters) {
            activePlayer().trackSelectionParameters = parameters
        }
        override fun getMediaMetadata(): MediaMetadata = activePlayer().mediaMetadata
        override fun getPlaylistMetadata(): MediaMetadata = activePlayer().playlistMetadata
        override fun getCurrentTimeline(): Timeline = activePlayer().currentTimeline
        override fun getCurrentMediaItemIndex(): Int = activeIndex ?: 0
        override fun getCurrentMediaItem(): MediaItem? = activePlayer().currentMediaItem
        override fun getMediaItemCount(): Int = queue.size
        override fun getMediaItemAt(index: Int): MediaItem {
            if (index in queue.indices) {
                val mirrored = activePlayer()
                if (index < mirrored.mediaItemCount && mirrored.getMediaItemAt(index).mediaId == queue[index].id) {
                    return mirrored.getMediaItemAt(index)
                }
                return mediaItem(queue[index])
                    ?: MediaItem.Builder().setMediaId(queue[index].id).build()
            }
            return MediaItem.fromUri("")
        }
        override fun getDuration(): Long = durationMain()
        override fun getCurrentPosition(): Long = activePlayer().currentPosition
        override fun getBufferedPosition(): Long = activePlayer().bufferedPosition
        override fun getBufferedPercentage(): Int = activePlayer().bufferedPercentage
        override fun getAudioAttributes(): AudioAttributes = activePlayer().audioAttributes
        override fun setVolume(volume: Float) = activePlayer().setVolume(volume)
        override fun getVolume(): Float = activePlayer().volume
        override fun getCurrentManifest(): Any? = activePlayer().currentManifest
        override fun getDeviceInfo() = activePlayer().deviceInfo
        override fun getDeviceVolume(): Int = activePlayer().deviceVolume
        override fun isDeviceMuted(): Boolean = activePlayer().isDeviceMuted
        override fun getAvailableCommands(): Player.Commands = activePlayer().availableCommands
        override fun isCommandAvailable(command: Int): Boolean = activePlayer().isCommandAvailable(command)
        override fun getSeekBackIncrement(): Long = activePlayer().seekBackIncrement
        override fun getSeekForwardIncrement(): Long = activePlayer().seekForwardIncrement
        override fun getMaxSeekToPreviousPosition(): Long = activePlayer().maxSeekToPreviousPosition
        override fun getCurrentAdGroupIndex(): Int = activePlayer().currentAdGroupIndex
        override fun getCurrentAdIndexInAdGroup(): Int = activePlayer().currentAdIndexInAdGroup
    }

    private fun setRepeatModeMain(mode: RepeatMode) {
        repeatMode = mode
        val exo = repeatModeForExo()
        playerA.repeatMode = exo
        playerB.repeatMode = exo
    }

    private fun engineRepeatMode(exo: Int): RepeatMode? = when (exo) {
        Player.REPEAT_MODE_OFF -> RepeatMode.OFF
        Player.REPEAT_MODE_ALL -> RepeatMode.QUEUE
        Player.REPEAT_MODE_ONE -> RepeatMode.TRACK
        else -> null
    }

    @UnstableApi
    private class DspRenderersFactory(
        context: Context,
        private val processors: Array<AudioProcessor>,
    ) : DefaultRenderersFactory(context) {
        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean,
        ): AudioSink {
            return DefaultAudioSink.Builder(context)
                .setAudioProcessors(processors)
                // PCM float keeps the DSP gain/limiter + FFT tap lossless on
                // devices that accept float output; integer fallback works too.
                .setEnableFloatOutput(true)
                .build()
        }
    }

    companion object {
        private const val CROSSFADE_POLL_MS: Long = 100L
        private const val CADENCE_PROGRESS_MIN: Double = 0.0
    }
}
