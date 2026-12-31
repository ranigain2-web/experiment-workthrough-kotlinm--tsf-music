package com.tsf.music

import android.content.Context
import com.tsf.music.core.database.ContentStore
import com.tsf.music.core.database.DownloadManager
import com.tsf.music.core.database.Downloads
import com.tsf.music.core.database.KeyValueStore
import com.tsf.music.core.database.MetaOverride
import com.tsf.music.core.database.MetaOverrides
import com.tsf.music.core.database.MetaOverridesCodec
import com.tsf.music.core.database.TsfStore
import com.tsf.music.core.database.StoreKeys
import com.tsf.music.core.mindbeat.CatalogApi
import com.tsf.music.core.mindbeat.Corrections
import com.tsf.music.core.mindbeat.MindbeatKillSwitch
import com.tsf.music.core.mindbeat.SURPRISE_TOP_GENRE_COUNT
import com.tsf.music.core.mindbeat.SessionBrain
import com.tsf.music.core.mindbeat.SurpriseOpts
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.TempoClass
import com.tsf.music.core.mindbeat.TrustKeys
import com.tsf.music.core.mindbeat.buildRadioV2
import com.tsf.music.core.mindbeat.estimateFeatures
import com.tsf.music.core.mindbeat.legacyRadio
import com.tsf.music.core.mindbeat.pickSurprise
import com.tsf.music.core.mindbeat.saveProfileSnapshot
import com.tsf.music.core.mindbeat.topGenres
import com.tsf.music.core.mindbeat.vibeShift
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.core.audio.RepeatMode
import com.tsf.music.core.audio.SmartVolume
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.network.fetchPlainLyrics
import com.tsf.music.core.network.fetchSyncedLyrics
import com.tsf.music.feature.core.contracts.LyricsPayload
import com.tsf.music.feature.core.contracts.PulseHapticGenre
import com.tsf.music.feature.core.contracts.PulseLyricsSource
import com.tsf.music.feature.core.contracts.PulseMetaOverride
import com.tsf.music.feature.core.contracts.PulsePlaybackEnv
import com.tsf.music.feature.core.contracts.PulsePlayerSettings
import com.tsf.music.feature.core.contracts.PulsePlaylistAddResult
import com.tsf.music.feature.core.contracts.PulseRadioOutcome
import com.tsf.music.feature.core.contracts.PulseRepeatMode
import com.tsf.music.feature.core.contracts.PulseSessionReadout
import com.tsf.music.feature.core.player.VisualizerFeatures
import com.tsf.music.feature.core.player.VisualizerTempoClass
import com.tsf.music.feature.core.player.clampCrossfadeSeconds
import com.tsf.music.feature.core.player.nearestAllowedRate
import com.tsf.music.core.model.Playlist
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * The app's ONE real PulsePlaybackEnv: the Media3 engine through
 * PlayerControllerCore, the ledger-backed favorites/likes, the real LRC
 * lyrics providers, real radio/vibe-shift from the live MINDBEAT profile and
 * the real store-backed settings — the same graph the service drives, so the
 * UI can never diverge from the engine (issue #24).
 */
class AppPlaybackEnv(
    private val appContext: Context,
    private val store: TsfStore,
    private val kv: KeyValueStore,
    private val content: ContentStore,
    private val downloads: DownloadManager,
    private val brainFlag: BrainFlag,
    private val killSwitch: MindbeatKillSwitch,
    val audio: AudioGraph,
    private val profile: MutableStateFlow<TasteProfile>,
    private val session: SessionBrain,
    private val catalog: CatalogApi,
) : PulsePlaybackEnv {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val core = audio.controller
    private val correctionsLock = Mutex()
    lateinit var playerController: AppPlayerController
    @Volatile private var runtimeRef: TsfContainer.Runtime? = null

    private val _metaOverrides = MutableStateFlow(readMetaOverrideLens())
    override val metaOverrides: StateFlow<Map<String, PulseMetaOverride>> = _metaOverrides
    private val playbackSettingsListeners = LinkedHashSet<(Double, Int) -> Unit>()

    init {
        MetaOverrides.subscribe {
            _metaOverrides.value = readMetaOverrideLens()
        }
    }

    private fun readMetaOverrideLens(): Map<String, PulseMetaOverride> =
        MetaOverrides.getSync().mapValues { (_, raw) ->
            PulseMetaOverride(
                title = raw.title,
                artist = raw.artist,
                album = raw.album,
                artwork = raw.artwork,
            )
        }

    fun bind(runtime: TsfContainer.Runtime) {
        runtimeRef = runtime
    }

    override val controller: com.tsf.music.core.model.PlayerController by lazy {
        AppPlayerController(core, scope).also { playerController = it }
    }

    override val tuning: StateFlow<Boolean> = core.ui.map { it.loading }.stateIn(scope, SharingStarted.Eagerly, false)
    override val optimistic: StateFlow<Track?> = core.ui.map { it.optimistic }.stateIn(scope, SharingStarted.Eagerly, null)
    override val favorites: StateFlow<Set<String>> = core.ui.map { it.favorites }.stateIn(scope, SharingStarted.Eagerly, emptySet())
    override val loading: StateFlow<Boolean> = core.ui.map { it.loading }.stateIn(scope, SharingStarted.Eagerly, false)
    override val queue: StateFlow<List<Track>> = core.ui.map { it.queue }.stateIn(scope, SharingStarted.Eagerly, emptyList())
    override val shuffle: StateFlow<Boolean> = core.ui.map { it.shuffle }.stateIn(scope, SharingStarted.Eagerly, false)
    override val repeatMode: StateFlow<PulseRepeatMode> = core.ui.map { ui ->
        when (ui.repeat) {
            RepeatMode.OFF -> PulseRepeatMode.OFF
            RepeatMode.QUEUE -> PulseRepeatMode.QUEUE
            RepeatMode.TRACK -> PulseRepeatMode.TRACK
        }
    }.stateIn(scope, SharingStarted.Eagerly, PulseRepeatMode.OFF)

    override val queueIndex: StateFlow<Int> = core.ui.map { ui ->
        val active = ui.active?.id ?: return@map -1
        ui.queue.indexOfFirst { it.id == active }
    }.stateIn(scope, SharingStarted.Eagerly, -1)

    override val lyrics: PulseLyricsSource = PulseLyricsSource { track ->
        val plain = withContext(Dispatchers.IO) {
            fetchPlainLyrics(track.title, track.artist)
        }
        val synced = withContext(Dispatchers.IO) {
            fetchSyncedLyrics(track.title, track.artist)
        }
        if (plain == null && synced == null) {
            LyricsPayload(miss = true)
        } else {
            LyricsPayload(synced = synced, plain = plain)
        }
    }

    override val features: Map<String, Double>
        get() = playerController.queueFeatures()

    override val pinnedQueueIds: Set<String>
        get() = core.pinnedIdsSnapshot

    // ── Core writes (all through PlayerControllerCore — one owner) ─────

    override suspend fun toggleFavorite(track: Track) {
        core.toggleLike(track)
    }

    override suspend fun replaceQueue(tracks: List<Track>) {
        val activeId = core.ui.value.active?.id
        val startIndex = if (activeId != null) tracks.indexOfFirst { it.id == activeId } else -1
        if (startIndex >= 0) {
            core.playQueue(tracks, startIndex)
        } else if (tracks.isNotEmpty()) {
            core.playQueue(tracks, 0)
        }
    }

    override suspend fun setShuffle(on: Boolean) = core.setShuffle(on)

    override suspend fun cycleRepeat() = core.cycleRepeat()

    override suspend fun setPlaybackRate(rate: Double) {
        val normalized = nearestAllowedRate(rate)
        store.setPlaybackRateSetting(normalized)
        try {
            audio.engine.setRate(normalized)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            NetworkRuntime.bestEffortFailure("env.setRate", t)
        }
        notifyPlaybackSettings()
    }

    override suspend fun setCrossfadeSeconds(seconds: Int) {
        store.setCrossfadeSeconds(clampCrossfadeSeconds(seconds))
        notifyPlaybackSettings()
    }

    override fun subscribePlaybackSettings(
        onChange: (rate: Double, crossfadeSeconds: Int) -> Unit,
    ): () -> Unit {
        synchronized(playbackSettingsListeners) { playbackSettingsListeners.add(onChange) }
        return { synchronized(playbackSettingsListeners) { playbackSettingsListeners.remove(onChange) } }
    }

    private fun notifyPlaybackSettings() {
        val rate = nearestAllowedRate(store.getPlaybackRateSetting())
        val crossfade = clampCrossfadeSeconds(store.getCrossfadeSeconds())
        val snapshot = synchronized(playbackSettingsListeners) { playbackSettingsListeners.toList() }
        snapshot.forEach { listener -> listener(rate, crossfade) }
    }

    override suspend fun removeFromQueue(trackId: String) {
        core.removeFromQueue(trackId)
    }

    override suspend fun playNext(track: Track): Boolean = core.playNext(track)

    override suspend fun addToQueue(track: Track): Boolean = core.addToQueue(track)

    override suspend fun queueVibeShift(tracks: List<Track>): Int = core.queueVibeShift(tracks)

    // ── Intelligence surfaces (real MINDBEAT calls) ────────────────────

    override suspend fun surprisePick(): Track? {
        if (brainFlag.disabled) return null
        // Probe away from the top-5 genre bubble + fixed discovery ladder
        // (TS `Mindbeat.surprisePick`), then let the pure picker enforce the
        // constraints and exclude the current queue ids.
        val top = topGenres(profile.value, SURPRISE_TOP_GENRE_COUNT).toSet()
        val away = profile.value.genres.keys
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() && it !in top }
            .take(3)
        val probes = away + listOf("indie india songs", "lofi songs", "regional hits")
        val pool = mutableListOf<Track>()
        val seen = HashSet<String>()
        for (query in probes) {
            val rows = try {
                catalog.search(query, 15)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                NetworkRuntime.bestEffortFailure("env.surprise.probe", t)
                emptyList()
            }
            for (track in rows) {
                if (seen.add(track.id)) pool.add(track)
            }
        }
        if (pool.isEmpty()) return null
        val excludeIds = core.ui.value.queue.map { it.id }
        return pickSurprise(
            profile = profile.value,
            session = session.state,
            catalog = pool,
            opts = SurpriseOpts(now = System.currentTimeMillis(), excludeIds = excludeIds),
            disabled = brainFlag.disabled,
        )
    }

    /**
     * F11 — pseudo-visualizer features (TS `Mindbeat.featuresForTrack`):
     * a SYNC passthrough to the pure proxy estimator (baked table → prior →
     * metadata rules; no ledger, no cold-start impact). Empty title/artist
     * is the one honest null — the visualizer then renders its calm wash.
     */
    override fun visualizerFeatures(track: Track): VisualizerFeatures? {
        if (track.title.isBlank() || track.artist.isBlank()) return null
        val est = estimateFeatures(
            artist = track.artist,
            title = track.title,
            album = track.album,
        )
        return VisualizerFeatures(
            energy = est.energy,
            valence = est.valence,
            tempoClass = when (est.tempoClass) {
                TempoClass.SLOW -> VisualizerTempoClass.SLOW
                TempoClass.MID -> VisualizerTempoClass.MID
                TempoClass.FAST -> VisualizerTempoClass.FAST
            },
        )
    }

    override suspend fun intelligenceEnabled(): Boolean = !brainFlag.disabled

    override suspend fun loadPlayerSettings(): PulsePlayerSettings = PulsePlayerSettings(
        smartShuffle = store.getSmartShuffle(),
        autoplay = store.getAutoplay(),
        smartVolume = store.getSmartVolumeSetting() ?: SmartVolume.DEFAULT_ON,
        reducedHaptics = store.getReducedHaptics(),
        hapticGenre = when (store.getHapticGenreMode()) {
            PulseHapticGenre.UNIFORM.wire -> PulseHapticGenre.UNIFORM
            PulseHapticGenre.OFF.wire -> PulseHapticGenre.OFF
            else -> PulseHapticGenre.AUTO
        },
        playbackRate = nearestAllowedRate(store.getPlaybackRateSetting()),
        crossfadeSeconds = clampCrossfadeSeconds(store.getCrossfadeSeconds()),
    )

    override suspend fun setSmartShuffle(on: Boolean) = core.setSmartShuffle(on)
    override suspend fun setAutoplay(on: Boolean) = core.setAutoplay(on)

    override suspend fun setSmartVolume(on: Boolean) {
        // Keep the headless engine's cached flag coherent for background
        // transitions, then re-apply the controller's current track curve
        // synchronously (D24: OFF => exactly 1.0 immediately).
        audio.serviceCore.setSmartVolume(on)
        core.setSmartVolume(on)
    }

    override suspend fun setReducedHaptics(on: Boolean) {
        store.setReducedHaptics(on)
    }

    override suspend fun setHapticGenreMode(mode: PulseHapticGenre) {
        store.setHapticGenreMode(mode.wire)
    }

    override suspend fun sessionReadout(): PulseSessionReadout {
        val state = session.state
        val energy = state.energyTrajectory.lastOrNull() ?: 0.0
        return PulseSessionReadout(
            vibe = state.vibe.wire,
            energy = energy,
            listens = state.window.size,
        )
    }

    override suspend fun focusQueue(seed: Track?): List<Track> {
        if (brainFlag.disabled) return emptyList()
        return com.tsf.music.core.mindbeat.focusPicks(
            api = catalog,
            profile = profile.value,
            seed = seed,
            now = System.currentTimeMillis(),
            disabled = brainFlag.disabled,
        )
    }

    override suspend fun vibeShift(seed: Track, excludeIds: Set<String>): List<Track> {
        if (brainFlag.disabled) return emptyList()
        return vibeShift(
            api = catalog,
            profile = profile.value,
            session = session.state,
            seed = seed,
            excludeIds = excludeIds,
            now = System.currentTimeMillis(),
            disabled = brainFlag.disabled,
        )
    }

    // ── Track menu / library seam (real store + content) ───────────────

    override suspend fun trackMenuPlaylists(): List<Playlist> = store.getPlaylists()

    override suspend fun addToPlaylist(playlistId: String, track: Track): PulsePlaylistAddResult {
        val playlists = store.getPlaylists()
        val target = playlists.firstOrNull { it.id == playlistId } ?: return PulsePlaylistAddResult.FAILED
        val alreadyThere = target.tracks.any { it.id == track.id }
        val ok = store.addTrackToPlaylist(playlistId, track)
        if (alreadyThere) return PulsePlaylistAddResult.ALREADY_PRESENT
        return if (ok) PulsePlaylistAddResult.ADDED else PulsePlaylistAddResult.FAILED
    }

    override suspend fun createPlaylistWithTrack(name: String, track: Track): Playlist? =
        store.createPlaylist(name, listOf(track))

    override suspend fun isDownloaded(trackId: String): Boolean =
        Downloads.isDownloaded(downloadsDir, trackId)

    override suspend fun downloadTrack(track: Track): Boolean =
        withContext(Dispatchers.IO) { downloads.downloadTrack(track) }

    private val META_OVERRIDES_KEY = StoreKeys.META_OVERRIDES

    private val downloadsDir: String
        get() = appContext.filesDir.absolutePath

    override suspend fun notForMe(track: Track): Boolean {
        val rt = runtimeRef ?: return false
        rt.ledger.notForMe(track.id, SourceSurface.USER_QUEUE)
        // Explicit negative blocks immediately (C15): persist the corrected
        // list, update the live profile at once, then rebuild so the ledger
        // signal folds into affinities as well.
        val updated = adjustCorrections { c ->
            if (!c.mutedTracks.contains(track.id)) c.mutedTracks.add(track.id)
        }
        if (!updated) return false
        rt.scheduleProfileRebuild()
        return true
    }

    private fun normalizedArtistKey(artist: String): String =
        artist.trim().lowercase(Locale.ROOT)

    override suspend fun boostArtist(artist: String): Boolean {
        val key = normalizedArtistKey(artist)
        if (key.isEmpty()) return false
        return adjustCorrections { c ->
            // TS `mindbeat.boostArtist`: ×2 boost only; mute state is distinct.
            c.boosts[key] = 2.0
        }
    }

    override suspend fun muteArtist(artist: String): Boolean {
        val key = normalizedArtistKey(artist)
        if (key.isEmpty()) return false
        return adjustCorrections { c ->
            // TS `mindbeat.muteArtist`: add mute only, never erases a boost.
            if (!c.mutedArtists.contains(key)) c.mutedArtists.add(key)
        }
    }

    override suspend fun unmuteArtist(artist: String): Boolean {
        val key = normalizedArtistKey(artist)
        if (key.isEmpty()) return false
        return adjustCorrections { c ->
            // TS `mindbeat.unmuteArtist`: remove mute only; boosts stay intact.
            c.mutedArtists.remove(key)
        }
    }

    private suspend fun adjustCorrections(mutate: (Corrections) -> Unit): Boolean {
        val rt = runtimeRef ?: return false
        rt.withProfileWrite {
            correctionsLock.withLock {
                val current: Corrections = rt.ledgerStore.getKV<Corrections>(TrustKeys.CORRECTIONS) ?: Corrections()
                mutate(current)
                rt.ledgerStore.setKV(TrustKeys.CORRECTIONS, current)
                val updatedProfile = profile.value.copy(corrections = current)
                profile.value = updatedProfile
                saveProfileSnapshot(rt.ledgerStore, updatedProfile)
            }
        }
        return true
    }

    // ── Stories / memories / meta overrides (real content facade) ───────

    override suspend fun trackStory(track: Track): String? {
        val story = content.getStory(com.tsf.music.core.network.recordingKey(track))
        return story?.text
    }

    override suspend fun saveTrackStory(track: Track, text: String): Boolean {
        val saved = content.setStory(com.tsf.music.core.network.recordingKey(track), text, System.currentTimeMillis())
        return saved != null
    }

    override suspend fun removeTrackStory(track: Track): Boolean {
        return content.removeStory(com.tsf.music.core.network.recordingKey(track))
    }

    override suspend fun metaOverride(track: Track): PulseMetaOverride? {
        val raw = MetaOverrides.getSync()[com.tsf.music.core.network.recordingKey(track)] ?: return null
        return PulseMetaOverride(
            title = raw.title,
            artist = raw.artist,
            album = raw.album,
            artwork = raw.artwork,
        )
    }

    override suspend fun saveMetaOverride(track: Track, override: PulseMetaOverride): Boolean {
        val clean = override.sanitized()
        // E10: an all-blank override is an honest no-op, never a saved entry.
        if (clean.isBlank()) return false
        val key = com.tsf.music.core.network.recordingKey(track)
        MetaOverrides.save(
            key,
            MetaOverride(
                title = clean.title,
                artist = clean.artist,
                album = clean.album,
                artwork = clean.artwork,
            ),
            System.currentTimeMillis(),
        ) { map -> persistMetaOverrides(map) }
        return true
    }

    override suspend fun removeMetaOverride(track: Track): Boolean {
        val key = com.tsf.music.core.network.recordingKey(track)
        return MetaOverrides.remove(key) { map -> persistMetaOverrides(map) }
    }

    private fun persistMetaOverrides(map: Map<String, MetaOverride>) {
        kv.set(META_OVERRIDES_KEY, MetaOverridesCodec.encode(map))
    }

    // ── Radio (real buildRadioV2 with legacy fallback) ──────────────────

    override suspend fun startRadio(track: Track): PulseRadioOutcome {
        val rt = runtimeRef ?: return PulseRadioOutcome.NoSongs
        if (brainFlag.disabled) return PulseRadioOutcome.NoSongs
        val primary = try {
            buildRadioV2(rt.surfaceCtx7d(), track, 12)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            NetworkRuntime.bestEffortFailure("env.radio.v2", t)
            emptyList()
        }
        val recs = primary.ifEmpty {
            try {
                legacyRadio(catalog, track, 12)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                NetworkRuntime.bestEffortFailure("env.radio.legacy", t)
                emptyList()
            }
        }
        if (recs.isEmpty()) return PulseRadioOutcome.NoSongs
        val currentQueue = core.ui.value.queue
        val activeId = core.ui.value.active?.id
        val activeIdx = currentQueue.indexOfFirst { it.id == activeId }
        return try {
            if (activeIdx >= 0) {
                // Keep the active track playing; only replace the upcoming tail.
                for (old in currentQueue.drop(activeIdx + 1)) core.removeFromQueue(old.id)
                var added = 0
                for (rec in recs) if (core.addToQueue(rec)) added++
                if (added > 0) PulseRadioOutcome.Queued(added) else PulseRadioOutcome.Failed
            } else {
                val queued = core.playQueue(recs, 0)
                if (queued > 0) PulseRadioOutcome.Queued(queued) else PulseRadioOutcome.Failed
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            NetworkRuntime.bestEffortFailure("env.radio.queue", t)
            PulseRadioOutcome.NoSongs
        }
    }
}
