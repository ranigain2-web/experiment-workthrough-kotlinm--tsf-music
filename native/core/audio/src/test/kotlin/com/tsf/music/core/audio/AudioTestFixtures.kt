package com.tsf.music.core.audio

import com.tsf.music.core.database.KeyValueStore
import com.tsf.music.core.database.TsfStore
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource

/** A realistic dirty queue/favorites row: stream fields are present and must be stripped. */
fun audioTrack(
    id: String,
    source: TrackSource = TrackSource.SAAVN,
    album: String? = null,
    streamUrl: String? = "https://stream/$id/ip-bound",
    localUri: String? = null,
    encryptedUrl: String? = null,
    saavnId: String? = id,
    artist: String = "Artist-$id",
    duration: Double = 200.0,
    recommended: Boolean = false,
    artwork: String = "https://art/$id.jpg",
): Track = Track(
    id = id,
    title = "Song $id",
    artist = artist,
    artwork = artwork,
    duration = duration,
    source = source,
    album = album,
    artistId = "artist-$id",
    saavnId = saavnId,
    streamUrl = streamUrl,
    localUri = localUri,
    encryptedUrl = encryptedUrl,
    isRecommended = recommended,
)

class MemoryKv : KeyValueStore {
    private val map = LinkedHashMap<String, String>()
    override fun get(key: String): String? = map[key]
    override fun set(key: String, value: String) {
        map[key] = value
    }
    override fun remove(key: String) {
        map.remove(key)
    }
    fun clear() = map.clear()
    fun raw(key: String): String? = map[key]
}

/** Deterministic in-memory engine: the stable seam the controller/service mirror. */
class FakeAudioEngine : AudioEngine {
    val q = ArrayList<Track>()
    var idx: Int? = null
    var playing: Boolean = false
    var pos: Long = 0L
    var dur: Long = 200_000L
    var repeat: RepeatMode = RepeatMode.OFF
    var rate: Double = 1.0
    var setupCalls: Int = 0
    var failSetupOnce: Boolean = false
    /** Optional next-call failure (used to prove cancellation is not latched as a setup failure). */
    var setupFailure: Throwable? = null
    /** Optional next-call failure for setRate (proves headless init stays retryable). */
    var setRateFailure: Throwable? = null
    /** One-shot failure hooks proving best-effort fallthroughs stay retryable. */
    var getQueueFailure: Throwable? = null
    var getActiveIndexFailure: Throwable? = null
    var getPositionFailure: Throwable? = null
    var skipToNextFailure: Throwable? = null
    var skipToNextCalls: Int = 0
    val log = ArrayList<String>()

    override suspend fun setup() {
        setupCalls += 1
        if (failSetupOnce) {
            failSetupOnce = false
            throw IllegalStateException("setup boom")
        }
        setupFailure?.let {
            setupFailure = null
            throw it
        }
    }
    override suspend fun getQueue(): List<Track> {
        getQueueFailure?.let {
            getQueueFailure = null
            throw it
        }
        return q.toList()
    }
    override suspend fun getActiveIndex(): Int? {
        getActiveIndexFailure?.let {
            getActiveIndexFailure = null
            throw it
        }
        return idx
    }
    override suspend fun isPlaying(): Boolean = playing
    override suspend fun getPositionMs(): Long {
        getPositionFailure?.let {
            getPositionFailure = null
            throw it
        }
        return pos
    }
    override suspend fun getDurationMs(): Long = dur
    override suspend fun reset() {
        log.add("reset")
        q.clear()
        idx = null
    }
    override suspend fun add(tracks: List<Track>, at: Int?) {
        log.add("add@${at ?: q.size}:${tracks.map { it.id }}")
        if (at == null) q.addAll(tracks) else q.addAll(at.coerceIn(0, q.size), tracks)
    }
    override suspend fun remove(indices: List<Int>) {
        log.add("remove:$indices")
        for (i in indices.sortedDescending()) if (i in q.indices) q.removeAt(i)
        if (idx != null && idx !in q.indices) idx = null
    }
    override suspend fun skipTo(index: Int, positionMs: Long) {
        log.add("skipTo:$index@$positionMs")
        idx = index
    }
    override suspend fun skipToNext() {
        skipToNextCalls += 1
        skipToNextFailure?.let {
            skipToNextFailure = null
            throw it
        }
        log.add("next")
        if (idx != null) idx = minOf(q.size - 1, idx!! + 1)
    }
    override suspend fun skipToPrevious() {
        log.add("prev")
        if (idx != null) idx = maxOf(0, idx!! - 1)
    }
    override suspend fun loadAndPlay(trackId: String, url: String) {
        log.add("loadAndPlay:$trackId:$url")
    }
    override suspend fun play() {
        log.add("play")
        playing = true
    }
    override suspend fun pause() {
        log.add("pause")
        playing = false
    }
    override suspend fun seekTo(positionMs: Long) {
        log.add("seek:$positionMs")
        pos = positionMs
    }
    override suspend fun setRepeatMode(mode: RepeatMode) {
        log.add("repeat:${mode.wire}")
        repeat = mode
    }
    override suspend fun setRate(rate: Double) {
        setRateFailure?.let {
            setRateFailure = null
            throw it
        }
        log.add("rate:$rate")
        this.rate = rate
    }
}

/** Recording bridge: every instrumentation call is observable by id. */
class FakeBridge : PlayerMindbeatBridge {
    val events = ArrayList<String>()
    var shuffleResult: List<Track> = emptyList()
    var radioResult: List<Track> = emptyList()
    var legacyRadioResult: List<Track> = emptyList()
    /** One-shot suspend failures proving cancellation propagates through bridge calls. */
    var shuffleFailure: Throwable? = null
    var radioFailure: Throwable? = null
    var markPendingSkipFailure: Throwable? = null

    override fun markPendingSkip() {
        markPendingSkipFailure?.let {
            markPendingSkipFailure = null
            throw it
        }
        events.add("pendingSkip")
    }
    override suspend fun trackStarted(track: Track, surface: SourceSurface, wasRecommended: Boolean) {
        events.add("started:${track.id}:${surface.wire}:$wasRecommended")
    }
    override suspend fun trackFinished(userInitiated: Boolean, cause: String) {
        events.add("finished:$userInitiated:$cause")
    }
    override suspend fun liked(track: Track, surface: SourceSurface) {
        events.add("liked:${track.id}")
    }
    override suspend fun unliked(track: Track) {
        events.add("unliked:${track.id}")
    }
    override suspend fun seek(fromMs: Long, toMs: Long) {
        events.add("seek:$fromMs:$toMs")
    }
    override suspend fun queueAdded(track: Track, surface: SourceSurface) {
        events.add("queueAdded:${track.id}")
    }
    override suspend fun queueRemoved(trackId: String, wasRecommended: Boolean) {
        events.add("queueRemoved:$trackId:$wasRecommended")
    }
    override suspend fun stationEnded(tracksServed: Int, avgListenRatio: Double) {
        events.add("stationEnded:$tracksServed:$avgListenRatio")
    }
    override suspend fun heartbeat(elapsedMs: Double) {
        events.add("heartbeat:$elapsedMs")
    }
    override suspend fun shuffleRecs(upcoming: List<Track>, healFrom: Track?): List<Track> {
        events.add("shuffleRecs:${upcoming.map { it.id }}:${healFrom?.id}")
        shuffleFailure?.let {
            shuffleFailure = null
            throw it
        }
        return shuffleResult
    }
    override suspend fun radio(seed: Track, count: Int): List<Track> {
        events.add("radio:${seed.id}:$count")
        radioFailure?.let {
            radioFailure = null
            throw it
        }
        return radioResult
    }
    override suspend fun legacyRadio(seed: Track, count: Int): List<Track> {
        events.add("legacyRadio:${seed.id}:$count")
        return legacyRadioResult
    }
}

fun testStore(kv: MemoryKv = MemoryKv(), now: Long = 1_700_000_000_000L): TsfStore =
    TsfStore(kv, { now })

class FakePlayerPort : PlayerPort {
    var volume: Float = 0f
    override fun setStreamVolume(volume: Float) {
        this.volume = volume
    }
    override fun currentStreamVolume(): Float = volume
}
