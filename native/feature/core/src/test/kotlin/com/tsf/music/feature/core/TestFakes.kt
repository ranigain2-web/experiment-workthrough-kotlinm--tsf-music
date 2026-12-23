package com.tsf.music.feature.core

import com.tsf.music.core.model.AudioCommand
import com.tsf.music.core.model.Collection
import com.tsf.music.core.model.CollectionKind
import com.tsf.music.core.model.PlaybackSnapshot
import com.tsf.music.core.model.PlaybackState
import com.tsf.music.core.model.Playlist
import com.tsf.music.core.model.PlayerController
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.feature.core.contracts.CrateCollection
import com.tsf.music.feature.core.contracts.FeedPage
import com.tsf.music.feature.core.contracts.LibraryData
import com.tsf.music.feature.core.contracts.LyricsPayload
import com.tsf.music.feature.core.contracts.PulseCrateSource
import com.tsf.music.feature.core.contracts.PulseHapticGenre
import com.tsf.music.feature.core.contracts.PulseHomeData
import com.tsf.music.feature.core.contracts.PulseHomeSource
import com.tsf.music.feature.core.contracts.PulseLibrarySource
import com.tsf.music.feature.core.contracts.PulseLyricsSource
import com.tsf.music.feature.core.contracts.PulseMetaOverride
import com.tsf.music.feature.core.contracts.PulsePaletteSource
import com.tsf.music.feature.core.contracts.PulsePlaybackEnv
import com.tsf.music.feature.core.contracts.PulsePlayerSettings
import com.tsf.music.feature.core.contracts.PulsePlaylistAddResult
import com.tsf.music.feature.core.contracts.PulseRadioOutcome
import com.tsf.music.feature.core.contracts.PulseRepeatMode
import com.tsf.music.feature.core.contracts.PulseSearchSource
import com.tsf.music.feature.core.contracts.PulseSessionReadout
import com.tsf.music.feature.core.contracts.SearchMode
import com.tsf.music.feature.core.contracts.SearchOutcome
import com.tsf.music.feature.core.contracts.SearchSourceFilter
import com.tsf.music.feature.core.contracts.SearchSuggestion
import com.tsf.music.feature.core.contracts.SmartCrates
import com.tsf.music.feature.core.player.Bookmark
import com.tsf.music.feature.core.player.BookmarksStore
import com.tsf.music.feature.core.player.VisualizerFeatures
import com.tsf.music.feature.core.library.MemoryTag
import com.tsf.music.feature.core.library.MemoryTagsStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Small deterministic track factory for UI tests. */
fun fixtureTrack(
    id: String,
    title: String = "Track $id",
    artist: String = "Artist $id",
    artwork: String = "",
    year: Int? = null,
    album: String? = null,
    albumId: String? = null,
    duration: Double = 200.0,
    source: TrackSource = TrackSource.SAAVN,
    isRecommended: Boolean = false,
): Track = Track(
    id = id,
    title = title,
    artist = artist,
    artwork = artwork,
    duration = duration,
    source = source,
    year = year,
    album = album,
    albumId = albumId,
    isRecommended = isRecommended,
)

fun fixturePlaylist(
    id: String,
    name: String = "Crate $id",
    tracks: List<Track> = emptyList(),
    pinnedAt: Long? = null,
    createdAt: Long = 100L,
    aiGenerated: Boolean = false,
    prompt: String? = null,
): Playlist = Playlist(
    id = id,
    name = name,
    createdAt = createdAt,
    tracks = tracks,
    aiGenerated = aiGenerated,
    prompt = prompt,
    pinnedAt = pinnedAt,
)

fun fixtureCollection(
    id: String,
    title: String = "Collection $id",
    subtitle: String? = "Featured",
    kind: CollectionKind = CollectionKind.CHART,
): Collection = Collection(id = id, title = title, artwork = "", subtitle = subtitle, kind = kind)

class RecordingController(initial: PlaybackState = PlaybackSnapshot()) : PlayerController {
    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<PlaybackState> = _state
    val commands = mutableListOf<AudioCommand>()

    override suspend fun dispatch(command: AudioCommand) {
        commands += command
    }

    fun setState(next: PlaybackState) {
        _state.value = next
    }
}

class FakePlaybackEnv(
    override val controller: RecordingController = RecordingController(),
    initialFavorites: Set<String> = emptySet(),
    initialQueue: List<Track> = emptyList(),
    override val features: Map<String, Double> = emptyMap(),
    override val pinnedQueueIds: Set<String> = emptySet(),
    var lyricsPayload: LyricsPayload = LyricsPayload(miss = true),
    initialSettings: PulsePlayerSettings = PulsePlayerSettings(),
) : PulsePlaybackEnv {
    override val tuning = MutableStateFlow(false)
    override val optimistic = MutableStateFlow<Track?>(null)
    private val favoritesFlow = MutableStateFlow(initialFavorites)
    override val favorites: StateFlow<Set<String>> = favoritesFlow
    override val loading = MutableStateFlow(false)
    private val queueFlow = MutableStateFlow(initialQueue)
    override val queue: StateFlow<List<Track>> = queueFlow
    override val queueIndex = MutableStateFlow(0)
    private val shuffleFlow = MutableStateFlow(false)
    override val shuffle: StateFlow<Boolean> = shuffleFlow
    private val repeatFlow = MutableStateFlow(PulseRepeatMode.OFF)
    override val repeatMode: StateFlow<PulseRepeatMode> = repeatFlow
    val metaOverridesFlow = MutableStateFlow<Map<String, PulseMetaOverride>>(emptyMap())
    override val metaOverrides: StateFlow<Map<String, PulseMetaOverride>> = metaOverridesFlow
    var lyricsFetches = 0
    override val lyrics: PulseLyricsSource = PulseLyricsSource {
        lyricsFetches += 1
        lyricsPayload
    }

    val toggledFavorites = mutableListOf<Track>()
    val replacedQueues = mutableListOf<List<Track>>()
    val shuffleCalls = mutableListOf<Boolean>()
    val repeatCalls = mutableListOf<PulseRepeatMode>()
    val rates = mutableListOf<Double>()
    val crossfades = mutableListOf<Int>()
    val seeks = mutableListOf<Long>()
    val playbackSettingsListeners = LinkedHashSet<(Double, Int) -> Unit>()
    val removed = mutableListOf<String>()
    var surprise: Track? = null
    var surpriseCalls = 0
    var surpriseGate: CompletableDeferred<Unit>? = null
    var failSurprise = false
    var focusCalls = 0
    var focusGate: CompletableDeferred<Unit>? = null
    var failFocus = false
    var focusQueuePicks: List<Track> = emptyList()
    var intelDisabled: Boolean = false
    var intelligenceChecks = 0
    var failIntelligenceCheck = false

    var settings: PulsePlayerSettings = initialSettings
    var loadSettingsCalls = 0
    var loadSettingsError: Exception? = null
    var settingWriteError: Exception? = null
    val smartShuffleWrites = mutableListOf<Boolean>()
    val autoplayWrites = mutableListOf<Boolean>()
    val smartVolumeWrites = mutableListOf<Boolean>()
    val reducedHapticsWrites = mutableListOf<Boolean>()
    val hapticGenreWrites = mutableListOf<PulseHapticGenre>()

    override suspend fun toggleFavorite(track: Track) {
        toggledFavorites += track
        val next = favoritesFlow.value.toMutableSet()
        if (!next.add(track.id)) next.remove(track.id)
        favoritesFlow.value = next
    }

    override suspend fun replaceQueue(tracks: List<Track>) {
        replacedQueues += tracks
        queueFlow.value = tracks
    }

    override suspend fun setShuffle(on: Boolean) {
        shuffleCalls += on
        shuffleFlow.value = on
    }

    override suspend fun cycleRepeat() {
        val next = when (repeatFlow.value) {
            PulseRepeatMode.OFF -> PulseRepeatMode.QUEUE
            PulseRepeatMode.QUEUE -> PulseRepeatMode.TRACK
            PulseRepeatMode.TRACK -> PulseRepeatMode.OFF
        }
        repeatFlow.value = next
        repeatCalls += next
    }

    override suspend fun setPlaybackRate(rate: Double) {
        rates += rate
        settings = settings.copy(playbackRate = rate)
        playbackSettingsListeners.toList().forEach { it(settings.playbackRate, settings.crossfadeSeconds) }
    }

    override suspend fun setCrossfadeSeconds(seconds: Int) {
        crossfades += seconds
        settings = settings.copy(crossfadeSeconds = seconds)
        playbackSettingsListeners.toList().forEach { it(settings.playbackRate, settings.crossfadeSeconds) }
    }

    override fun subscribePlaybackSettings(
        onChange: (rate: Double, crossfadeSeconds: Int) -> Unit,
    ): () -> Unit {
        playbackSettingsListeners.add(onChange)
        return { playbackSettingsListeners.remove(onChange) }
    }

    override suspend fun seekTo(positionMs: Long) {
        seeks += positionMs
        controller.dispatch(AudioCommand.SeekTo(positionMs.coerceAtLeast(0L)))
    }

    override suspend fun surprisePick(): Track? {
        surpriseCalls += 1
        surpriseGate?.await()
        if (failSurprise) throw IllegalStateException("catalog offline")
        return surprise
    }

    override suspend fun focusQueue(seed: Track?): List<Track> {
        focusCalls += 1
        focusGate?.await()
        if (failFocus) throw IllegalStateException("catalog offline")
        return focusQueuePicks
    }

    override suspend fun intelligenceEnabled(): Boolean {
        intelligenceChecks += 1
        if (failIntelligenceCheck) throw IllegalStateException("kill switch unreadable")
        return !intelDisabled
    }

    override suspend fun loadPlayerSettings(): PulsePlayerSettings {
        loadSettingsCalls += 1
        loadSettingsError?.let { throw it }
        return settings
    }

    override suspend fun setSmartShuffle(on: Boolean) {
        smartShuffleWrites += on
        settingWriteError?.let { throw it }
        settings = settings.copy(smartShuffle = on)
    }

    override suspend fun setAutoplay(on: Boolean) {
        autoplayWrites += on
        settingWriteError?.let { throw it }
        settings = settings.copy(autoplay = on)
    }

    override suspend fun setSmartVolume(on: Boolean) {
        smartVolumeWrites += on
        settingWriteError?.let { throw it }
        settings = settings.copy(smartVolume = on)
    }

    override suspend fun setReducedHaptics(on: Boolean) {
        reducedHapticsWrites += on
        settingWriteError?.let { throw it }
        settings = settings.copy(reducedHaptics = on)
    }

    override suspend fun setHapticGenreMode(mode: PulseHapticGenre) {
        hapticGenreWrites += mode
        settingWriteError?.let { throw it }
        settings = settings.copy(hapticGenre = mode)
    }

    var sessionReadoutValue: PulseSessionReadout = PulseSessionReadout()
    var sessionReadoutCalls = 0
    var sessionReadoutError: Exception? = null

    override suspend fun sessionReadout(): PulseSessionReadout {
        sessionReadoutCalls += 1
        sessionReadoutError?.let { throw it }
        return sessionReadoutValue
    }

    var vibeShiftResult: List<Track> = emptyList()
    var vibeShiftCalls = 0
    var vibeShiftError: Exception? = null
    var vibeShiftGate: CompletableDeferred<Unit>? = null
    val vibeShiftSeeds = mutableListOf<Track>()
    val vibeShiftExcludes = mutableListOf<Set<String>>()

    override suspend fun vibeShift(seed: Track, excludeIds: Set<String>): List<Track> {
        vibeShiftCalls += 1
        vibeShiftSeeds += seed
        vibeShiftExcludes += excludeIds.toSet()
        vibeShiftGate?.await()
        vibeShiftError?.let { throw it }
        return vibeShiftResult
    }

    var queueVibeShiftResult: Int? = null
    var queueVibeShiftError: Exception? = null
    var queueVibeShiftGate: CompletableDeferred<Unit>? = null
    val queuedVibeTracks = mutableListOf<List<Track>>()

    override suspend fun queueVibeShift(tracks: List<Track>): Int {
        queuedVibeTracks += tracks
        queueVibeShiftGate?.await()
        queueVibeShiftError?.let { throw it }
        return queueVibeShiftResult ?: tracks.size
    }

    override suspend fun removeFromQueue(trackId: String) {
        removed += trackId
        queueFlow.value = queueFlow.value.filter { it.id != trackId }
    }

    /* ── F11 pseudo-visualizer seam ──────────────────────────────────── */

    var visualizerFeaturesValue: VisualizerFeatures? = null
    var visualizerFeaturesError: Exception? = null
    val visualizerFeaturesCalls = mutableListOf<Track>()

    override fun visualizerFeatures(track: Track): VisualizerFeatures? {
        visualizerFeaturesCalls += track
        visualizerFeaturesError?.let { throw it }
        return visualizerFeaturesValue
    }

    /* ── TrackMenu seams ─────────────────────────────────────────────── */

    val playNextCalls = mutableListOf<Track>()
    var playNextResult = true
    val addToQueueCalls = mutableListOf<Track>()
    var addToQueueResult = true

    var trackMenuPlaylists: List<Playlist> = emptyList()
    var trackMenuPlaylistsError: Exception? = null
    var trackMenuPlaylistsCalls = 0
    var addToPlaylistResult: PulsePlaylistAddResult = PulsePlaylistAddResult.ADDED
    var addToPlaylistError: Exception? = null
    val addedToPlaylist = mutableListOf<Pair<String, Track>>()
    var createPlaylistWithTrackResult: (String) -> Playlist? = { name ->
        fixturePlaylist("pl-new", name)
    }
    var createPlaylistWithTrackError: Exception? = null
    val createdWithTrack = mutableListOf<Pair<String, Track>>()

    var downloaded: Boolean = false
    var isDownloadedCalls = 0
    var isDownloadedError: Exception? = null
    var downloadResult = true
    var downloadError: Exception? = null
    val downloadCalls = mutableListOf<Track>()

    var tasteResult = true
    var tasteError: Exception? = null
    val notForMeCalls = mutableListOf<Track>()
    val boostArtistCalls = mutableListOf<String>()
    val muteArtistCalls = mutableListOf<String>()

    var trackStoryValue: String? = null
    var trackStoryHook: ((Track) -> String?)? = null
    var trackStoryError: Exception? = null
    var trackStoryGate: CompletableDeferred<Unit>? = null
    val trackStoryCalls = mutableListOf<Track>()
    var saveTrackStoryResult = true
    var saveTrackStoryError: Exception? = null
    val savedTrackStories = mutableListOf<Pair<Track, String>>()
    var removeTrackStoryResult = true
    var removeTrackStoryError: Exception? = null
    val removedTrackStories = mutableListOf<Track>()

    var metaOverrideValue: PulseMetaOverride? = null
    var metaOverrideError: Exception? = null
    val metaOverrideCalls = mutableListOf<Track>()
    var saveMetaOverrideResult = true
    var saveMetaOverrideError: Exception? = null
    val savedMetaOverrides = mutableListOf<Pair<Track, PulseMetaOverride>>()
    var removeMetaOverrideResult = true
    var removeMetaOverrideError: Exception? = null
    val removedMetaOverrides = mutableListOf<Track>()

    var radioOutcome: PulseRadioOutcome = PulseRadioOutcome.NoSongs
    var radioError: Exception? = null
    var radioGate: CompletableDeferred<Unit>? = null
    val radioCalls = mutableListOf<Track>()

    override suspend fun playNext(track: Track): Boolean {
        playNextCalls += track
        return playNextResult
    }

    override suspend fun addToQueue(track: Track): Boolean {
        addToQueueCalls += track
        return addToQueueResult
    }

    override suspend fun trackMenuPlaylists(): List<Playlist> {
        trackMenuPlaylistsCalls += 1
        trackMenuPlaylistsError?.let { throw it }
        return trackMenuPlaylists
    }

    override suspend fun addToPlaylist(playlistId: String, track: Track): PulsePlaylistAddResult {
        addedToPlaylist += playlistId to track
        addToPlaylistError?.let { throw it }
        return addToPlaylistResult
    }

    override suspend fun createPlaylistWithTrack(name: String, track: Track): Playlist? {
        createdWithTrack += name to track
        createPlaylistWithTrackError?.let { throw it }
        return createPlaylistWithTrackResult(name)
    }

    override suspend fun isDownloaded(trackId: String): Boolean {
        isDownloadedCalls += 1
        isDownloadedError?.let { throw it }
        return downloaded
    }

    override suspend fun downloadTrack(track: Track): Boolean {
        downloadCalls += track
        downloadError?.let { throw it }
        return downloadResult.also { if (it) downloaded = true }
    }

    override suspend fun notForMe(track: Track): Boolean {
        notForMeCalls += track
        tasteError?.let { throw it }
        return tasteResult
    }

    override suspend fun boostArtist(artist: String): Boolean {
        boostArtistCalls += artist
        tasteError?.let { throw it }
        return tasteResult
    }

    override suspend fun muteArtist(artist: String): Boolean {
        muteArtistCalls += artist
        tasteError?.let { throw it }
        return tasteResult
    }

    override suspend fun trackStory(track: Track): String? {
        trackStoryCalls += track
        trackStoryGate?.await()
        trackStoryError?.let { throw it }
        return trackStoryHook?.invoke(track) ?: trackStoryValue
    }

    override suspend fun saveTrackStory(track: Track, text: String): Boolean {
        savedTrackStories += track to text
        saveTrackStoryError?.let { throw it }
        return saveTrackStoryResult
    }

    override suspend fun removeTrackStory(track: Track): Boolean {
        removedTrackStories += track
        removeTrackStoryError?.let { throw it }
        return removeTrackStoryResult
    }

    override suspend fun metaOverride(track: Track): PulseMetaOverride? {
        metaOverrideCalls += track
        metaOverrideError?.let { throw it }
        return metaOverrideValue
    }

    override suspend fun saveMetaOverride(track: Track, override: PulseMetaOverride): Boolean {
        savedMetaOverrides += track to override
        saveMetaOverrideError?.let { throw it }
        return saveMetaOverrideResult
    }

    override suspend fun removeMetaOverride(track: Track): Boolean {
        removedMetaOverrides += track
        removeMetaOverrideError?.let { throw it }
        return removeMetaOverrideResult
    }

    override suspend fun startRadio(track: Track): PulseRadioOutcome {
        radioCalls += track
        radioGate?.await()
        radioError?.let { throw it }
        return radioOutcome
    }
}

class FakeHomeSource(
    var data: PulseHomeData = PulseHomeData(),
    var loadHomeError: Exception? = null,
    var loadHomeGate: CompletableDeferred<Unit>? = null,
    var feedHook: suspend (Int) -> FeedPage = { FeedPage(emptyList(), hasMore = false) },
    var refreshData: PulseHomeData? = null,
    var refreshHomeError: Exception? = null,
    var refreshHomeGate: CompletableDeferred<Unit>? = null,
) : PulseHomeSource {
    var loadHomeCalls = 0
    var refreshHomeCalls = 0
    val feedPages = mutableListOf<Int>()

    override suspend fun loadHome(): PulseHomeData {
        loadHomeCalls += 1
        loadHomeGate?.await()
        loadHomeError?.let { throw it }
        return data
    }

    override suspend fun refreshHome(): PulseHomeData {
        refreshHomeCalls += 1
        refreshHomeGate?.await()
        refreshHomeError?.let { throw it }
        return refreshData ?: data
    }

    override suspend fun loadFeedPage(page: Int): FeedPage {
        feedPages += page
        return feedHook(page)
    }
}

data class SearchCall(
    val query: String,
    val mode: SearchMode,
    val source: SearchSourceFilter,
    val page: Int,
)

class FakeSearchSource(
    var suggestionsHook: (String) -> List<SearchSuggestion> = { emptyList() },
    var searchHook: (SearchCall) -> SearchOutcome = { SearchOutcome() },
    var chartsHook: () -> List<Collection> = { emptyList() },
) : PulseSearchSource {
    val suggestionQueries = mutableListOf<String>()
    val calls = mutableListOf<SearchCall>()
    var chartsCalls = 0
    var searchGate: CompletableDeferred<Unit>? = null

    override suspend fun suggestions(prefix: String): List<SearchSuggestion> {
        suggestionQueries += prefix
        return suggestionsHook(prefix)
    }

    override suspend fun search(
        query: String,
        mode: SearchMode,
        source: SearchSourceFilter,
        page: Int,
    ): SearchOutcome {
        val call = SearchCall(query, mode, source, page)
        calls += call
        searchGate?.await()
        return searchHook(call)
    }

    override suspend fun charts(): List<Collection> {
        chartsCalls += 1
        return chartsHook()
    }
}

class FakeLibrarySource : PulseLibrarySource {
    var data = LibraryData()
    var loadError: Exception? = null
    var loadCalls = 0
    var smartCratesHook: () -> SmartCrates = { SmartCrates() }
    var smartCratesCalls = 0

    var createError: Exception? = null
    var createResult: (String) -> Playlist? = { name -> fixturePlaylist("pl-new", name) }
    var renameError: Exception? = null
    var renameResult: (String, String) -> Boolean = { _, _ -> true }
    var deleteError: Exception? = null
    var deleteResult: (String) -> Boolean = { true }
    var pinError: Exception? = null
    var pinResult: (String, Boolean) -> Boolean = { _, _ -> true }

    val created = mutableListOf<String>()
    val renamed = mutableListOf<Pair<String, String>>()
    val deleted = mutableListOf<String>()
    val pinned = mutableListOf<Pair<String, Boolean>>()

    override suspend fun loadLibrary(): LibraryData {
        loadCalls += 1
        loadError?.let { throw it }
        return data
    }

    override suspend fun smartCrates(): SmartCrates {
        smartCratesCalls += 1
        return smartCratesHook()
    }

    override suspend fun createPlaylist(name: String): Playlist? {
        created += name
        createError?.let { throw it }
        return createResult(name)
    }

    override suspend fun renamePlaylist(id: String, name: String): Boolean {
        renamed += id to name
        renameError?.let { throw it }
        return renameResult(id, name)
    }

    override suspend fun deletePlaylist(id: String): Boolean {
        deleted += id
        deleteError?.let { throw it }
        return deleteResult(id)
    }

    override suspend fun setPlaylistPinned(id: String, pinned: Boolean): Boolean {
        this.pinned += id to pinned
        pinError?.let { throw it }
        return pinResult(id, pinned)
    }
}

class FakeCrateSource : PulseCrateSource {
    val playlists = LinkedHashMap<String, Playlist>()
    var collectionHook: (CollectionKind, String, String) -> CrateCollection =
        { kind, id, title ->
            CrateCollection(collection = fixtureCollection(id, title, kind = kind), tracks = emptyList())
        }
    var collectionError: Exception? = null
    var collectionGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    val collectionCalls = mutableListOf<Triple<CollectionKind, String, String>>()
    var lookupArtistPhotoResult: String = ""
    var lookupArtistPhotoError: Exception? = null
    val lookupArtistPhotoCalls = mutableListOf<String>()

    var favoriteIdsResult: Set<String> = emptySet()
    var favoriteIdsError: Exception? = null
    var toggleLikeHook: (Track) -> Boolean = { true }
    val toggleLikeCalls = mutableListOf<String>()
    val toggleLikeSeen = mutableListOf<Track>()

    val favoriteIds = mutableSetOf<String>()
    var downloadedIds = mutableSetOf<String>()
    var isDownloadedHook: (String) -> Boolean = { downloadedIds.contains(it) }
    var isDownloadedGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    val isDownloadedCalls = mutableListOf<String>()
    var downloadHook: (Track) -> Boolean = { true }
    var downloadError: Exception? = null
    var isDownloadedError: Exception? = null
    val downloadCalls = mutableListOf<String>()

    var getPlaylistsError: Exception? = null
    var createPlaylistResult: (String) -> Playlist? = { name ->
        fixturePlaylist("pl-created", name).also { playlists[it.id] = it }
    }
    val createdPlaylists = mutableListOf<String>()
    var addedTracks = mutableListOf<Pair<String, String>>()
    var addTrackResult = true

    var removeError: Exception? = null
    var removeResult = true
    val removedCalls = mutableListOf<Pair<String, String>>()
    var pinError: Exception? = null
    var pinResult = true
    val pinnedCalls = mutableListOf<Pair<String, Boolean>>()
    var getPlaylistError: Exception? = null
    var getPlaylistCalls = 0
    var getPlaylistGate:kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var pinGate:kotlinx.coroutines.CompletableDeferred<Unit>? = null

    var artistTracksHook: (String) -> List<Track> = { emptyList() }
    var searchHook: (String, Int) -> List<Track> = { _, _ -> emptyList() }

    override suspend fun getPlaylist(id: String): Playlist? {
        getPlaylistCalls += 1
        getPlaylistGate?.await()
        getPlaylistError?.let { throw it }
        return playlists[id]
    }

    override suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String): Boolean {
        removedCalls += playlistId to trackId
        removeError?.let { throw it }
        if (!removeResult) return false
        val current = playlists[playlistId] ?: return false
        playlists[playlistId] = current.copy(tracks = current.tracks.filter { it.id != trackId })
        return true
    }

    override suspend fun setPlaylistPinned(id: String, pinned: Boolean): Boolean {
        pinnedCalls += id to pinned
        pinGate?.await()
        pinError?.let { throw it }
        if (!pinResult) return false
        val current = playlists[id] ?: return false
        playlists[id] = current.copy(pinnedAt = if (pinned) 9_000L else null)
        return true
    }

    override suspend fun loadCollection(kind: CollectionKind, id: String, title: String): CrateCollection {
        collectionCalls += Triple(kind, id, title)
        collectionGate?.await()
        collectionError?.let { throw it }
        return collectionHook(kind, id, title)
    }

    override suspend fun lookupArtistPhoto(name: String): String {
        lookupArtistPhotoCalls += name
        lookupArtistPhotoError?.let { throw it }
        return lookupArtistPhotoResult
    }

    override suspend fun search(query: String, limit: Int): List<Track> = searchHook(query, limit)

    override suspend fun artistTracks(artist: String): List<Track> = artistTracksHook(artist)

    override suspend fun favoriteIds(): Set<String> {
        favoriteIdsError?.let { throw it }
        return favoriteIdsResult
    }

    override suspend fun toggleLike(track: Track): Boolean {
        toggleLikeCalls += track.id
        toggleLikeSeen += track
        return toggleLikeHook(track)
    }

    override suspend fun isDownloaded(trackId: String): Boolean {
        isDownloadedCalls += trackId
        isDownloadedGate?.await()
        isDownloadedError?.let { throw it }
        return isDownloadedHook(trackId)
    }

    override suspend fun downloadTrack(track: Track): Boolean {
        downloadCalls += track.id
        downloadError?.let { throw it }
        return downloadHook(track).also { ok -> if (ok) downloadedIds += track.id }
    }

    override suspend fun getPlaylists(): List<Playlist> {
        getPlaylistsError?.let { throw it }
        return playlists.values.toList()
    }

    override suspend fun createPlaylist(name: String): Playlist? {
        createdPlaylists += name
        return createPlaylistResult(name)
    }

    override suspend fun addTrackToPlaylist(playlistId: String, track: Track): Boolean {
        addedTracks += playlistId to track.id
        return addTrackResult
    }
}

class FakePaletteSource : PulsePaletteSource {
    val calls = mutableListOf<Track>()
    var fail = false
    var palette: ((Track) -> com.tsf.music.feature.core.theme.DynamicPalette)? = null

    override suspend fun paletteFor(track: Track): com.tsf.music.feature.core.theme.DynamicPalette {
        calls += track
        if (fail) throw IllegalStateException("decode failed")
        return palette?.invoke(track)
            ?: com.tsf.music.feature.core.theme.PaletteMath.fallbackPalette("pal-${track.id}")
    }
}

class FakeMemoryStore : MemoryTagsStore {
    val rows = LinkedHashMap<String, MemoryTag>()
    var fail = false

    override suspend fun get(id: String): MemoryTag? {
        if (fail) throw IllegalStateException("memory store down")
        return rows[id]?.copy()
    }

    override suspend fun all(): List<MemoryTag> {
        if (fail) throw IllegalStateException("memory store down")
        return rows.values.map { it.copy() }
    }

    override suspend fun put(tag: MemoryTag) {
        rows[tag.id] = tag.copy()
    }

    override suspend fun del(id: String) {
        rows.remove(id)
    }
}

class FakeBookmarkStore : BookmarksStore {
    val rows = LinkedHashMap<String, Bookmark>()
    var fail = false
    var delFail = false
    var forTrackCalls = 0

    override suspend fun forTrack(recordingKey: String): List<Bookmark> {
        forTrackCalls += 1
        if (fail) throw IllegalStateException("bookmark store down")
        return rows.values.filter { it.recordingKey == recordingKey }.map { it.copy() }
    }

    override suspend fun all(): List<Bookmark> {
        if (fail) throw IllegalStateException("bookmark store down")
        return rows.values.map { it.copy() }
    }

    override suspend fun put(b: Bookmark) {
        rows[b.id] = b.copy()
    }

    override suspend fun del(id: String) {
        if (delFail) throw IllegalStateException("bookmark delete failed")
        rows.remove(id)
    }
}
