package com.tsf.music.core.audio

import com.tsf.music.core.mindbeat.EventLedger
import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.TrackBrief
import com.tsf.music.core.mindbeat.TrackStartMeta
import com.tsf.music.core.mindbeat.lookupBakedFeatures
import com.tsf.music.core.model.ReasonCode
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track

/** Playback mode shared by controller + real Media3 engine adapter. */
enum class RepeatMode(val wire: String) {
    OFF("off"),
    QUEUE("queue"),
    TRACK("track");

    fun next(): RepeatMode = when (this) {
        OFF -> QUEUE
        QUEUE -> TRACK
        TRACK -> OFF
    }
}

/**
 * Engine seam. The production implementation is the Media3 dual-ExoPlayer
 * facade; JVM lock tests inject a deterministic in-memory engine.
 */
interface AudioEngine {
    suspend fun setup()
    suspend fun getQueue(): List<Track>
    suspend fun getActiveIndex(): Int?
    suspend fun isPlaying(): Boolean
    suspend fun getPositionMs(): Long
    suspend fun getDurationMs(): Long
    suspend fun reset()
    suspend fun add(tracks: List<Track>, at: Int? = null)
    suspend fun remove(indices: List<Int>)
    suspend fun skipTo(index: Int, positionMs: Long = 0L)
    suspend fun skipToNext()
    suspend fun skipToPrevious()
    suspend fun loadAndPlay(trackId: String, url: String)
    suspend fun play()
    suspend fun pause()
    suspend fun seekTo(positionMs: Long)
    suspend fun setRepeatMode(mode: RepeatMode)
    suspend fun setRate(rate: Double)
}

/** Instrumentation seam satisfied by the real MINDBEAT ledger adapter. */
interface PlayerMindbeatBridge {
    fun markPendingSkip()
    suspend fun trackStarted(track: Track, surface: SourceSurface, wasRecommended: Boolean)
    suspend fun trackFinished(userInitiated: Boolean, cause: String)
    suspend fun liked(track: Track, surface: SourceSurface)
    suspend fun unliked(track: Track)
    suspend fun seek(fromMs: Long, toMs: Long)
    suspend fun queueAdded(track: Track, surface: SourceSurface)
    suspend fun queueRemoved(trackId: String, wasRecommended: Boolean)
    suspend fun stationEnded(tracksServed: Int, avgListenRatio: Double)
    suspend fun heartbeat(elapsedMs: Double)
    suspend fun shuffleRecs(upcoming: List<Track>, healFrom: Track?): List<Track>
    suspend fun radio(seed: Track, count: Int): List<Track>
    suspend fun legacyRadio(seed: Track, count: Int): List<Track>
}

/** Baked energy + loudness lookup shared by foreground and service paths. */
object BakedAudioLookup {
    fun energy(track: Track): Double? = lookupBakedFeatures(track.title, track.artist)?.e
    fun loudness(track: Track): Double? = lookupBakedFeatures(track.title, track.artist)?.l
}

/**
 * Production MINDBEAT adapter over the real EventLedger. Radio / shuffle
 * generators are injected because the surface layer needs the current
 * profile + session context; when absent the honest ladder returns empty
 * (the caller falls back to the v2.1 radio path or stops silently).
 */
class EventLedgerPlayerBridge(
    private val ledger: EventLedger,
    private val radioProvider: suspend (Track, Int) -> List<Track> = { _, _ -> emptyList() },
    private val legacyRadioProvider: suspend (Track, Int) -> List<Track> = { _, _ -> emptyList() },
    private val shuffleProvider: suspend (List<Track>, Track?) -> List<Track> = { _, _ -> emptyList() },
    private val onListenFinalized: suspend (ListenRecord) -> Unit = {},
) : PlayerMindbeatBridge {
    override fun markPendingSkip() {
        ledger.markPendingSkip()
    }

    override suspend fun trackStarted(track: Track, surface: SourceSurface, wasRecommended: Boolean) {
        val baked = lookupBakedFeatures(track.title, track.artist)
        val meta = TrackStartMeta(
            trackId = track.id,
            artist = track.artist,
            artistId = track.artistId,
            title = track.title,
            language = track.language,
            genre = track.genre,
            year = track.year,
            durationMs = if (track.duration > 0.0) track.duration * 1000.0 else 0.0,
            energy = baked?.e ?: 0.5,
            valence = baked?.v ?: 0.5,
            wasRecommended = wasRecommended || track.isRecommended,
            reasonCode = track.reasonCode?.let { wire ->
                ReasonCode.entries.firstOrNull { it.wire == wire }
            },
            explorationSlot = track.exploration,
        )
        ledger.trackStarted(meta, if (track.isRecommended) SourceSurface.RADIO else surface)
    }

    override suspend fun trackFinished(userInitiated: Boolean, cause: String) {
        val record = ledger.finalizeTrack(userInitiated, cause) ?: return
        onListenFinalized(record)
    }

    override suspend fun liked(track: Track, surface: SourceSurface) {
        ledger.liked(TrackBrief(track.id, track.artist, track.artistId), surface)
    }

    override suspend fun unliked(track: Track) {
        ledger.unliked(TrackBrief(track.id, track.artist, track.artistId))
    }

    override suspend fun seek(fromMs: Long, toMs: Long) {
        ledger.seek(fromMs.toDouble(), toMs.toDouble())
    }

    override suspend fun queueAdded(track: Track, surface: SourceSurface) {
        ledger.queueAdded(TrackBrief(track.id, track.artist, track.artistId), surface)
    }

    override suspend fun queueRemoved(trackId: String, wasRecommended: Boolean) {
        ledger.queueRemoved(trackId, wasRecommended)
    }

    override suspend fun stationEnded(tracksServed: Int, avgListenRatio: Double) {
        ledger.stationEnded(tracksServed, avgListenRatio)
    }

    override suspend fun heartbeat(elapsedMs: Double) {
        ledger.heartbeat(elapsedMs)
    }

    override suspend fun shuffleRecs(upcoming: List<Track>, healFrom: Track?): List<Track> =
        shuffleProvider(upcoming, healFrom)

    override suspend fun radio(seed: Track, count: Int): List<Track> =
        radioProvider(seed, count)

    override suspend fun legacyRadio(seed: Track, count: Int): List<Track> =
        legacyRadioProvider(seed, count)
}
