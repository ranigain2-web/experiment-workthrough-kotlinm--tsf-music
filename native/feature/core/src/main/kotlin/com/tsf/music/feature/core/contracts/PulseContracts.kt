package com.tsf.music.feature.core.contracts

import com.tsf.music.core.model.AudioCommand
import com.tsf.music.core.model.Collection
import com.tsf.music.core.model.CollectionKind
import com.tsf.music.core.model.DailyMix
import com.tsf.music.core.model.PlaybackState
import com.tsf.music.core.model.Playlist
import com.tsf.music.core.model.PlayerController
import com.tsf.music.core.model.TopArtist
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.player.VisualizerFeatures
import com.tsf.music.feature.core.theme.DynamicPalette
import kotlinx.coroutines.flow.StateFlow

/** Feature-local image decode seam; production app wires PaletteExtractor. */
fun interface PulsePaletteSource {
    suspend fun paletteFor(track: Track): DynamicPalette
}

/**
 * Player repeat cycle, mirroring the TS provider: `off → queue → track → off`.
 * Owned by the playback facade so the screen renders provider state instead of
 * a local toggle that would lie about the engine's actual repeat mode.
 */
enum class PulseRepeatMode { OFF, QUEUE, TRACK }

/**
 * Queue-sheet haptic genre mode, mirroring TS `HapticGenreMode`.
 * Cycle: AUTO → UNIFORM → OFF → AUTO.
 */
enum class PulseHapticGenre(val wire: String) {
    AUTO("auto"),
    UNIFORM("uniform"),
    OFF("off");

    fun cycled(): PulseHapticGenre = when (this) {
        AUTO -> UNIFORM
        UNIFORM -> OFF
        OFF -> AUTO
    }
}

/**
 * Persisted queue-sheet preferences hydrated when the player attaches.
 * Defaults mirror the TS store: smart shuffle OFF, autoplay ON, smart
 * volume ON (`SMART_VOLUME.defaultOn`), full haptics, genre AUTO.
 */
data class PulsePlayerSettings(
    val smartShuffle: Boolean = false,
    val autoplay: Boolean = true,
    val smartVolume: Boolean = true,
    val reducedHaptics: Boolean = false,
    val hapticGenre: PulseHapticGenre = PulseHapticGenre.AUTO,
    val playbackRate: Double = 1.0,
    val crossfadeSeconds: Int = 0,
)

/**
 * Session-brain readout rendered by the Player VIBE strip, mirroring TS
 * `mindbeat.sessionReadout()`: current vibe state, session energy 0..1 and
 * the number of listens in the session window. Cold start is honest:
 * WARMUP / 0.0 / 0.
 */
data class PulseSessionReadout(
    val vibe: String = "WARMUP",
    val energy: Double = 0.0,
    val listens: Int = 0,
)

/* ── Playback environment (wraps :core:model PlayerController) ──────── */

data class LyricsPayload(
    val synced: String? = null,
    val plain: String? = null,
    val miss: Boolean = false,
)

fun interface PulseLyricsSource {
    suspend fun fetch(track: Track): LyricsPayload
}

/**
 * Playback facade consumed by Player/MiniPlayer components. The model's
 * [PlayerController] remains the single playback command sink; this env
 * adds only UI-adjacent state the model does not carry (queue, tuning
 * plant, favorites, loading) and writes through the model contract.
 */
private val EmptyMetaOverrides: StateFlow<Map<String, PulseMetaOverride>> =
    kotlinx.coroutines.flow.MutableStateFlow(emptyMap())

interface PulsePlaybackEnv {
    val controller: PlayerController
    val tuning: StateFlow<Boolean>
    val optimistic: StateFlow<Track?>
    val favorites: StateFlow<Set<String>>
    val loading: StateFlow<Boolean>
    val queue: StateFlow<List<Track>>
    val queueIndex: StateFlow<Int>
    val shuffle: StateFlow<Boolean>
    val repeatMode: StateFlow<PulseRepeatMode>
    val lyrics: PulseLyricsSource
    val features: Map<String, Double> get() = emptyMap()
    /**
     * F11 pseudo-visualizer baked/proxy features for the active track (TS
     * `mindbeat.featuresForTrack(active)`). Null means no baked row is
     * available: the visualizer falls to the calmest wash rather than
     * inventing energy/valence/tempo it cannot read.
     */
    fun visualizerFeatures(track: Track): VisualizerFeatures? = null
    val pinnedQueueIds: Set<String> get() = emptySet()
    /**
     * THE TEN F5 — render-lens override map keyed by recording key. The
     * production env publishes updates from the real `MetaOverrides` cache
     * after boot/write/remove; fakes default to an immutable empty map.
     */
    val metaOverrides: StateFlow<Map<String, PulseMetaOverride>>
        get() = EmptyMetaOverrides
    suspend fun toggleFavorite(track: Track)
    suspend fun replaceQueue(tracks: List<Track>)
    /** Toggle classic shuffle (upcoming-only reorder in the provider). */
    suspend fun setShuffle(on: Boolean)
    /** Advance repeat `off → queue → track → off` in provider + engine. */
    suspend fun cycleRepeat()
    suspend fun setPlaybackRate(rate: Double)
    suspend fun setCrossfadeSeconds(seconds: Int)
    suspend fun seekTo(positionMs: Long) {
        controller.seekPlayback(positionMs)
    }
    suspend fun surprisePick(): Track? = null
    /**
     * On-device intelligence kill switch, read when the queue sheet opens
     * (TS `mindbeat.isDisabled()`). When false the SURPRISE ME action is not
     * offered; enabled is the default so existing providers keep parity.
     */
    suspend fun intelligenceEnabled(): Boolean = true
    /**
     * Read persisted queue-sheet settings once when the player attaches
     * (TS PlayerProvider + storage reads). Defaults mirror the TS store so
     * an unconfigured provider starts in the documented state.
     */
    suspend fun loadPlayerSettings(): PulsePlayerSettings = PulsePlayerSettings()
    /**
     * Observe live engine setting changes (playback rate + crossfade
     * seconds), mirroring TS `subscribePlaybackRate`. Returns a disposer.
     * Providers that only hydrate once via [loadPlayerSettings] keep the
     * no-op default.
     */
    fun subscribePlaybackSettings(onChange: (rate: Double, crossfadeSeconds: Int) -> Unit): () -> Unit = {}
    suspend fun setSmartShuffle(on: Boolean) {}
    suspend fun setAutoplay(on: Boolean) {}
    suspend fun setSmartVolume(on: Boolean) {}
    suspend fun setReducedHaptics(on: Boolean) {}
    suspend fun setHapticGenreMode(mode: PulseHapticGenre) {}
    /**
     * Player VIBE readout (TS `mindbeat.sessionReadout()`). The screen reads
     * it on mount, on track change and every 20s while the player is open.
     * Default matches the TS cold-start brain: WARMUP / 0.0 / 0 listens.
     */
    suspend fun sessionReadout(): PulseSessionReadout = PulseSessionReadout()
    /**
     * VIBE SHIFT picks (TS `mindbeat.vibeShift(seed, excludeIds)`). Returns
     * recommended tracks to insert after the current one; empty means there
     * is not enough session evidence yet (or intelligence is disabled).
     */
    suspend fun vibeShift(seed: Track, excludeIds: Set<String>): List<Track> = emptyList()
    /**
     * FOCUS picks (TS `mindbeat.focusPicks(seed)`): the low-energy curated
     * queue a focus session runs on, seeded from the active track + profile
     * affinities. Empty is honest (pool dry, kill switch, or offline) —
     * focus then runs on whatever is already playing.
     */
    suspend fun focusQueue(seed: Track?): List<Track> = emptyList()
    /**
     * Batch-insert VIBE SHIFT picks after the active track and return the
     * number queued (TS `queueVibeShift`). The default mirrors the provider
     * insert order over this env's queue so a provider need only override
     * `vibeShift`; providers with a real engine forward to it instead.
     */
    suspend fun queueVibeShift(tracks: List<Track>): Int {
        if (tracks.isEmpty()) return 0
        val currentId = controller.state.value.currentTrack?.id
        val currentQueue = queue.value
        val activeIdx = currentQueue.indexOfFirst { it.id == currentId }
        val insertAt = (activeIdx + 1).coerceIn(0, currentQueue.size)
        val next = currentQueue.toMutableList().apply { addAll(insertAt, tracks) }
        replaceQueue(next)
        return tracks.size
    }
    suspend fun removeFromQueue(trackId: String) {
        replaceQueue(queue.value.filter { it.id != trackId })
    }

    /* ── TrackMenu (Player SAVE → TS TrackMenu) ──────────────────────── */

    /**
     * TS `playNext`: insert directly after the active track. The default is
     * real in-memory queue behavior over this env's queue; providers with a
     * native engine forward to it instead. `false` is an honest failure.
     */
    suspend fun playNext(track: Track): Boolean {
        val currentId = controller.state.value.currentTrack?.id
        val currentQueue = queue.value
        val activeIdx = currentQueue.indexOfFirst { it.id == currentId }
        val insertAt = if (activeIdx >= 0) activeIdx + 1 else currentQueue.size
        replaceQueue(currentQueue.toMutableList().apply { add(insertAt, track) })
        return true
    }

    /** TS `addToQueue`: append after every queued track. */
    suspend fun addToQueue(track: Track): Boolean {
        replaceQueue(queue.value + track)
        return true
    }

    /** Playlists offered by the "Add to playlist" picker (TS `getPlaylists`). */
    suspend fun trackMenuPlaylists(): List<Playlist> = emptyList()

    /** TS `addTrackToPlaylist`: false → "Already in {name}", never a fake add. */
    suspend fun addToPlaylist(playlistId: String, track: Track): PulsePlaylistAddResult =
        PulsePlaylistAddResult.FAILED

    /** TS `createPlaylist(name, [track])`; null is an honest failure. */
    suspend fun createPlaylistWithTrack(name: String, track: Track): Playlist? = null

    /** TS `isDownloaded(track.id)` — read when the menu opens. */
    suspend fun isDownloaded(trackId: String): Boolean {
        return false
    }

    /** TS `downloadTrack(track)` — true only when the bytes really landed. */
    suspend fun downloadTrack(track: Track): Boolean {
        return false
    }

    /** TS `mindbeat.notForMe(track, 'user_queue')`; false is an honest failure. */
    suspend fun notForMe(track: Track): Boolean {
        return false
    }

    /** TS `mindbeat.boostArtist(track.artist)` (provider-native credit string). */
    suspend fun boostArtist(artist: String): Boolean {
        return false
    }

    /** TS `mindbeat.muteArtist(track.artist)` (provider-native credit string). */
    suspend fun muteArtist(artist: String): Boolean {
        return false
    }

    /** TS `mindbeat.unmuteArtist(artist)` — removes the mute only, never touches boosts. */
    suspend fun unmuteArtist(artist: String): Boolean {
        return false
    }

    /** TS `stories.getStory(contentKeyOf(track))`; null when none exists. */
    suspend fun trackStory(track: Track): String? = null

    /** TS `stories.setStory(...)`; false never claims a memory was saved. */
    suspend fun saveTrackStory(track: Track, text: String): Boolean {
        return false
    }

    /** TS `stories.removeStory(...)`; false never claims a memory was removed. */
    suspend fun removeTrackStory(track: Track): Boolean {
        return false
    }

    /** TS `getMetaOverridesSync()[metaOverrideKeyFor(track)]`. */
    suspend fun metaOverride(track: Track): PulseMetaOverride? = null

    /** TS `saveMetaOverride(...)`; the screen only toasts after a true result. */
    suspend fun saveMetaOverride(track: Track, override: PulseMetaOverride): Boolean {
        return false
    }

    /** TS `removeMetaOverride(...)` ("Reset info" / blank restore). */
    suspend fun removeMetaOverride(track: Track): Boolean {
        return false
    }

    /**
     * TS `startRadio(active)`: 12-song radio from the active seed. The
     * default is honest "not enough songs" — a provider without a radio
     * must never claim a fake station.
     */
    suspend fun startRadio(track: Track): PulseRadioOutcome = PulseRadioOutcome.NoSongs
}

suspend fun PlayerController.playQueue(tracks: List<Track>, index: Int) {
    val safeIndex = index.coerceIn(0, (tracks.size - 1).coerceAtLeast(0))
    val track = tracks.getOrNull(safeIndex) ?: return
    dispatch(AudioCommand.Play(track = track, queue = tracks, startIndex = safeIndex))
}

suspend fun PlayerController.togglePlayback(isPlaying: Boolean) {
    dispatch(if (isPlaying) AudioCommand.Pause else AudioCommand.Resume)
}

suspend fun PlayerController.pausePlayback() {
    dispatch(AudioCommand.Pause)
}

suspend fun PlayerController.seekPlayback(positionMs: Long) {
    dispatch(AudioCommand.SeekTo(positionMs.coerceAtLeast(0L)))
}

suspend fun PlayerController.skipNext() {
    dispatch(AudioCommand.SkipNext)
}

suspend fun PlayerController.skipPrevious() {
    dispatch(AudioCommand.SkipPrevious)
}

/** Convenience projection over the model playback state. */
data class NowPlaying(
    val track: Track?,
    val isPlaying: Boolean,
    val positionMs: Long,
    val durationMs: Long,
)

fun PlaybackState.nowPlaying(): NowPlaying = NowPlaying(
    track = currentTrack,
    isPlaying = isPlaying,
    positionMs = positionMs,
    durationMs = durationMs,
)

/* ── Home ───────────────────────────────────────────────────────────── */

data class PulseHomeData(
    val userName: String = "",
    val nowSoundTitle: String = "Now Sound",
    val nowSoundSubtitle: String = "",
    /** Real Now Sound card tracks; empty when unavailable (hero falls back). */
    val nowSoundTracks: List<Track> = emptyList(),
    val ticker: List<String> = emptyList(),
    val quickTracks: List<Track> = emptyList(),
    val mixes: List<DailyMix> = emptyList(),
    val popularArtists: List<TopArtist> = emptyList(),
    val trending: List<Track> = emptyList(),
    val newReleases: List<Collection> = emptyList(),
    val charts: List<Collection> = emptyList(),
    val favorites: List<Track> = emptyList(),
    val recents: List<Track> = emptyList(),
    val onTheRise: List<Track> = emptyList(),
)

data class FeedPage(
    val tracks: List<Track>,
    val hasMore: Boolean,
)

/**
 * Home data seam. [refreshHome] is the TS `load(force = true)` path used by
 * pull-to-refresh: the default delegates to [loadHome] (honest, never fake
 * data); providers override it to bypass cached shelves / refetch fresh.
 */
interface PulseHomeSource {
    suspend fun loadHome(): PulseHomeData
    suspend fun refreshHome(): PulseHomeData = loadHome()
    suspend fun loadFeedPage(page: Int): FeedPage
}

/* ── Search ─────────────────────────────────────────────────────────── */

enum class SearchMode { KEYWORD, VIBE }

enum class SearchSourceFilter(val wire: String, val label: String) {
    ALL("all", "ALL"),
    SAAVN("saavn", "SAAVN"),
    ITUNES("itunes", "ITUNES"),
    YOUTUBE("youtube", "YOUTUBE"),
}

data class SearchSuggestion(
    val text: String,
    val topQuery: Boolean = false,
    val subtitle: String = "",
    val image: String = "",
    val isArtist: Boolean = false,
)

enum class SearchNoteSource { TAG, STORY }

data class SearchNoteHit(
    val snippet: String,
    val recordingKey: String = "",
    val source: SearchNoteSource = SearchNoteSource.TAG,
    val text: String = snippet,
)

data class SearchOutcome(
    val tracks: List<Track> = emptyList(),
    val verifiedCount: Int = tracks.size,
    val partialArtists: List<String> = emptyList(),
    val reason: String? = null,
    val rescued: Boolean = false,
    val degraded: Boolean = false,
    val hasMore: Boolean = false,
    val notes: List<String> = emptyList(),
    val noteHits: List<SearchNoteHit> = emptyList(),
    val vibeChips: List<String> = emptyList(),
    val partialTitle: String? = null,
    val corrected: String? = null,
    val relaxedQuery: String? = null,
)

interface PulseSearchSource {
    suspend fun suggestions(prefix: String): List<SearchSuggestion>
    suspend fun search(
        query: String,
        mode: SearchMode,
        source: SearchSourceFilter,
        page: Int = 0,
    ): SearchOutcome
    suspend fun charts(): List<Collection> = emptyList()
}

data class GenreCategory(val label: String, val query: String, val hint: String)

val SEARCH_GENRES: List<GenreCategory> = listOf(
    GenreCategory("Bollywood", "bollywood hits", "FILM ANTHEMS · MASALA · EVERGREEN"),
    GenreCategory("Punjabi", "punjabi hits", "BHANGRA · DESI HIP-HOP · FOLK POP"),
    GenreCategory("Hip-Hop", "rap hip hop", "RAP · DESI BARS · TRAP"),
    GenreCategory("Pop", "pop hits", "CHART POP · SING-ALONGS"),
    GenreCategory("Indie", "indie india songs", "INDIA INDIE · BEDROOM POP"),
    GenreCategory("Romance", "romantic love songs", "LOVE SONGS · SLOW BURNS"),
    GenreCategory("Rock", "rock hits", "ALT ROCK · STADIUM ANTHEMS"),
    GenreCategory("Lo-Fi", "lofi songs", "STUDY BEATS · CHILL MIXES"),
    GenreCategory("Party", "party dance hits", "DANCE FLOOR · BANGER PACKS"),
    GenreCategory("Workout", "workout gym", "GYM PUSH · HIGH BPM"),
    GenreCategory("Sufi", "sufi songs", "QAWWALI · DEVOTIONAL SOUL"),
    GenreCategory("Devotional", "devotional bhajan", "BHAJAN · MANTRA · AARTI"),
    GenreCategory("Ghazal", "ghazal", "MEHFIL · URDU POETRY"),
    GenreCategory("90s Hits", "90s hindi songs", "CASSETTE GOLD · MELLOWS"),
    GenreCategory("2000s Hits", "2000s hindi songs", "CD ERA · REMIX CULTURE"),
    GenreCategory("Dance", "dance edm songs", "EDM · CLUB · DROPS"),
    GenreCategory("Sad Songs", "sad songs hindi", "HEARTBREAK · RAINY NIGHTS"),
    GenreCategory("Instrumental", "instrumental", "FLUTE · PIANO · LOOPS"),
)

/* ── Library ────────────────────────────────────────────────────────── */

data class SmartCrates(
    val heavyRotation: List<Track> = emptyList(),
    val forgottenGems: List<Track> = emptyList(),
    val graveyard: List<Track> = emptyList(),
    /** TS `recentlyRescued` — the fourth live crate row. */
    val recentlyRescued: List<Track> = emptyList(),
)

data class LibraryData(
    val playlists: List<Playlist> = emptyList(),
    val favorites: List<Track> = emptyList(),
    val albums: List<Collection> = emptyList(),
    val artists: List<TopArtist> = emptyList(),
    val recents: List<Track> = emptyList(),
    val downloads: List<Track> = emptyList(),
)

interface PulseLibrarySource {
    suspend fun loadLibrary(): LibraryData
    suspend fun smartCrates(): SmartCrates = SmartCrates()
    suspend fun createPlaylist(name: String): Playlist?
    suspend fun renamePlaylist(id: String, name: String): Boolean
    suspend fun deletePlaylist(id: String): Boolean
    suspend fun setPlaylistPinned(id: String, pinned: Boolean): Boolean
}

/* ── Collection / Playlist crates ───────────────────────────────────── */

data class CrateCollection(
    val collection: Collection? = null,
    val tracks: List<Track> = emptyList(),
    val albums: List<Collection> = emptyList(),
    val artistName: String? = null,
)

interface PulseCrateSource {
    suspend fun getPlaylist(id: String): Playlist?
    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String): Boolean
    suspend fun setPlaylistPinned(id: String, pinned: Boolean): Boolean
    suspend fun loadCollection(kind: CollectionKind, id: String, title: String): CrateCollection
    /**
     * Resolve an artist's genuine photo by name (TS `lookupArtistPhoto`).
     * Returns "" when the provider has no photo; the UI then falls back to
     * the artist's initials stamp instead of an unrelated track cover.
     */
    suspend fun lookupArtistPhoto(name: String): String = ""
    suspend fun search(query: String, limit: Int): List<Track>
    suspend fun artistTracks(artist: String): List<Track>
    suspend fun favoriteIds(): Set<String>
    suspend fun toggleLike(track: Track): Boolean
    suspend fun isDownloaded(trackId: String): Boolean
    suspend fun downloadTrack(track: Track): Boolean
    suspend fun getPlaylists(): List<Playlist>
    suspend fun createPlaylist(name: String): Playlist?
    suspend fun addTrackToPlaylist(playlistId: String, track: Track): Boolean
}
