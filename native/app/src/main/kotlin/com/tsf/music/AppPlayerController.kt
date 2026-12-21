package com.tsf.music

import com.tsf.music.core.audio.PlayerControllerCore
import com.tsf.music.core.audio.BakedAudioLookup
import com.tsf.music.core.model.AudioCommand
import com.tsf.music.core.model.PlaybackSnapshot
import com.tsf.music.core.model.PlaybackState
import com.tsf.music.core.model.PlayerController
import com.tsf.music.core.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine

/**
 * The production `PlayerController` adapter (issue #24): every AudioCommand
 * is routed into the real [PlayerControllerCore] — the same controller the
 * MediaSessionService and the whole queue ladder drive — and the model's
 * playback state is derived from the controller's real UI + progress flows.
 * No branch here bypasses the engine.
 */
class AppPlayerController(
    private val core: PlayerControllerCore,
    scope: CoroutineScope,
) : PlayerController {

    private val stateFlow: MutableStateFlow<PlaybackState> = MutableStateFlow(PlaybackSnapshot())

    init {
        scope.launch {
            combine(core.ui, core.progress) { ui, progress ->
                PlaybackSnapshot(
                    currentTrack = ui.active,
                    isPlaying = ui.isPlaying,
                    positionMs = progress.positionMs,
                    durationMs = progress.durationMs,
                )
            }.collect { stateFlow.value = it }
        }
    }

    override val state: StateFlow<PlaybackState> = stateFlow

    override suspend fun dispatch(command: AudioCommand) {
        when (command) {
            is AudioCommand.Play -> core.playQueue(command.queue, command.startIndex)
            is AudioCommand.Pause -> if (core.ui.value.isPlaying) core.togglePlay()
            is AudioCommand.Resume -> if (!core.ui.value.isPlaying) core.togglePlay()
            is AudioCommand.Stop -> if (core.ui.value.isPlaying) core.togglePlay()
            is AudioCommand.SeekTo -> core.seek(command.positionMs)
            is AudioCommand.SkipNext -> core.next()
            is AudioCommand.SkipPrevious -> core.prev()
        }
    }

    /** Live energy features for the queue vibe math (BakedAudioLookup, G1 table). */
    fun queueFeatures(): Map<String, Double> {
        val queue = core.ui.value.queue
        val out = LinkedHashMap<String, Double>(queue.size)
        for (track in queue) {
            out[track.id] = BakedAudioLookup.energy(track) ?: 0.5
        }
        return out
    }
}
