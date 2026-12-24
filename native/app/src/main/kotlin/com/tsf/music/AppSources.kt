package com.tsf.music

import com.tsf.music.core.database.DownloadManager
import com.tsf.music.core.database.KeyValueStore
import com.tsf.music.core.database.MIN_NOTE_QUERY_CHARS
import com.tsf.music.core.database.NoteHit
import com.tsf.music.core.database.NoteSource
import com.tsf.music.core.database.TsfStore
import com.tsf.music.core.mindbeat.CatalogApi
import com.tsf.music.core.mindbeat.DailyMixesCache
import com.tsf.music.core.mindbeat.EventLedger
import com.tsf.music.core.mindbeat.NowSoundCache
import com.tsf.music.core.mindbeat.NowSoundCard
import com.tsf.music.core.mindbeat.OnTheRiseCache
import com.tsf.music.core.mindbeat.OnTheRiseCard
import com.tsf.music.core.mindbeat.SurfaceCtx
import com.tsf.music.core.mindbeat.buildDailyMixesV2
import com.tsf.music.core.mindbeat.buildNowSound
import com.tsf.music.core.mindbeat.buildOnTheRise
import com.tsf.music.core.mindbeat.buildSmartFolders
import com.tsf.music.core.mindbeat.localHourOf
import com.tsf.music.core.mindbeat.SessionBrain
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.model.Collection
import com.tsf.music.core.model.CollectionKind
import com.tsf.music.core.model.DailyMix
import com.tsf.music.core.model.Playlist
import com.tsf.music.core.model.TopArtist
import com.tsf.music.core.model.Track
import com.tsf.music.core.network.EndlessFeedPager
import com.tsf.music.core.network.FeedBatch
import com.tsf.music.core.network.FeedFetchers
import com.tsf.music.core.network.FeedOptions
import com.tsf.music.core.network.getArtistCatalog
import com.tsf.music.core.network.getAlbumTracks
import com.tsf.music.core.network.getArtistTracks
import com.tsf.music.core.network.getAutocomplete
import com.tsf.music.core.network.getCharts
import com.tsf.music.core.network.getCollectionTracks
import com.tsf.music.core.network.getHomepageFeed
import com.tsf.music.core.network.getTrending
import com.tsf.music.core.network.searchAlbumCollections
import com.tsf.music.core.network.searchSaavn
import com.tsf.music.core.search.SearchV2Options
import com.tsf.music.core.search.searchMusicV2
import com.tsf.music.core.search.EngineDeps
import com.tsf.music.feature.core.contracts.CrateCollection
import com.tsf.music.feature.core.contracts.FeedPage
import com.tsf.music.feature.core.contracts.LibraryData
import com.tsf.music.feature.core.contracts.PulseCrateSource
import com.tsf.music.feature.core.contracts.PulseHomeData
import com.tsf.music.feature.core.contracts.PulseHomeSource
import com.tsf.music.feature.core.contracts.PulseLibrarySource
import com.tsf.music.feature.core.contracts.PulseSearchSource
import com.tsf.music.feature.core.contracts.SearchNoteHit
import com.tsf.music.feature.core.contracts.SearchNoteSource
import com.tsf.music.feature.core.contracts.SearchOutcome
import com.tsf.music.feature.core.contracts.SearchSuggestion
import com.tsf.music.feature.core.contracts.SmartCrates
import com.tsf.music.feature.core.screens.dayPartForHour
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * The four real data sources behind the PULSE screens (issue #24): home feed
 * from the live SAAVN homepage + charts + trending + store crates, search
 * through the real searchMusicV2 engine (with the app's EngineDeps), library
 * from the real persisted store + ledger smart-crates, and the crate loader
 * through the real collection/album/artist ladders. Every call degrades
 * honestly — an empty result stays empty.
 */
class AppHomeSource(
    private val store: TsfStore,
    private val catalog: CatalogApi,
    private val profile: MutableStateFlow<TasteProfile>,
    private val session: SessionBrain,
    private val brainFlag: BrainFlag,
    private val kv: KeyValueStore,
    /** Surface context over the last [days] of ledger listens (runtime-owned). */
    private val surfaceCtx: suspend (days: Int) -> SurfaceCtx,
) : PulseHomeSource {

    private val mixesCache = DailyMixesCache()
    private val nowSoundCache = NowSoundCache()
    private val riseCache = OnTheRiseCache()

    private data class HomeEdition(
        val trending: List<Track> = emptyList(),
        val newReleases: List<Collection> = emptyList(),
        val charts: List<Collection> = emptyList(),
    )

    private val feedLock = Mutex()
    @Volatile private var pager: EndlessFeedPager? = null
    @Volatile private var latestEdition: HomeEdition = HomeEdition()

    /** Trust reset: drop in-memory surface caches and the endless feed pager. */
    fun clearCaches() {
        mixesCache.clear()
        nowSoundCache.clear()
        riseCache.clear()
        pager = null
        latestEdition = HomeEdition()
    }

    override suspend fun loadHome(): PulseHomeData = loadHome(force = false)

    /** TS `load(force = true)`: pull-to-refresh bypasses same-day caches. */
    override suspend fun refreshHome(): PulseHomeData = loadHome(force = true)

    private suspend fun loadHome(force: Boolean): PulseHomeData = withContext(Dispatchers.IO) {
        val favorites = store.getFavorites()
        val recents = store.getRecents()
        val charts = bestEffortSuspend("home.charts", emptyList<Collection>()) { getCharts() }
        val trending = bestEffortSuspend("home.trending", emptyList<Track>()) { catalog.trending(12) }
        val feed = bestEffortSuspend<com.tsf.music.core.network.HomepageFeed?>("home.feed", null) {
            getHomepageFeed()
        }
        val userName = kv.get(USER_NAME_KEY)?.trim().orEmpty()
        val nowSound = loadNowSound(force)
        val onTheRise = loadOnTheRise(force)
        val mixes = loadDailyMixes(force)
        val (daypartTitle, daypartSubtitle) =
            dayPartForHour(localHourOf(System.currentTimeMillis()))
        val newReleases = feed?.let { it.newAlbums + it.featured } ?: emptyList()
        val data = PulseHomeData(
            userName = userName,
            // TS `HomeScreen`: a real card owns the hero; otherwise the
            // local daypart copy is the honest fallback (never "Now Sound").
            nowSoundTitle = nowSound?.title ?: daypartTitle,
            nowSoundSubtitle = nowSound?.subtitle ?: daypartSubtitle,
            nowSoundTracks = nowSound?.tracks ?: emptyList(),
            ticker = buildTicker(
                trending = trending,
                newAlbums = feed?.newAlbums.orEmpty(),
                favoritesCount = favorites.size,
            ),
            quickTracks = favorites.ifEmpty { recents }.take(6),
            mixes = mixes,
            popularArtists = topArtistsFromProfile(),
            trending = trending,
            newReleases = newReleases,
            charts = charts,
            favorites = favorites,
            recents = recents,
            onTheRise = onTheRise?.tracks?.map { it.track } ?: emptyList(),
        )
        // F17 / TS ensurePager: the next pager primes from the edition on
        // screen. A forced load (pull-to-refresh) drops the old pager so its
        // cursor/seen ledger cannot leak into the refreshed feed.
        feedLock.withLock {
            latestEdition = HomeEdition(
                trending = trending,
                newReleases = newReleases,
                charts = charts,
            )
            if (force) pager = null
        }
        data
    }

    /**
     * #72 — TS `Mindbeat.dailyMixes`: same-day persisted cache first, else
     * build the clusters × moods axes over the live surface context (7d
     * listens), map to the UI `DailyMix`, and persist for restart stability.
     */
    private suspend fun loadDailyMixes(force: Boolean): List<DailyMix> {
        if (brainFlag.disabled) return emptyList()
        if (!force) store.getDailyMixCache()?.let { return it }
        val built = mixesCache.getOrBuild(sessionsSinceBuild = 0, force = force) { yesterdayIds ->
            buildDailyMixesV2(surfaceCtx(7), yesterdayIds)
        }
        if (built.isEmpty()) return store.getDailyMixCache() ?: emptyList()
        val mapped = built.map { mix ->
            DailyMix(
                id = mix.id,
                title = mix.title,
                subtitle = mix.subtitle,
                artwork = mix.artwork,
                tracks = mix.tracks,
            )
        }
        store.setDailyMixCache(mapped)
        return mapped
    }

    private suspend fun loadNowSound(force: Boolean): NowSoundCard? {
        if (brainFlag.disabled) return null
        return nowSoundCache.getOrBuild(force) { buildNowSound(surfaceCtx(7)) }
    }

    private suspend fun loadOnTheRise(force: Boolean): OnTheRiseCard? {
        if (brainFlag.disabled) return null
        return riseCache.getOrBuild(force) { buildOnTheRise(surfaceCtx(30)) }
    }

    /** TS `HomeScreen` ticker items — derived from the loaded edition. */
    private fun buildTicker(
        trending: List<Track>,
        newAlbums: List<Collection>,
        favoritesCount: Int,
    ): List<String> = listOf(
        trending.firstOrNull()?.let { "NOW CHARTING · ${it.title.uppercase(Locale.ROOT)}" }
            ?: "320 KBPS · ALWAYS",
        "MINDBEAT · RECOMMENDATIONS EXPLAIN THEMSELVES",
        newAlbums.firstOrNull()?.let { "NEW DROP · ${it.title.uppercase(Locale.ROOT)}" }
            ?: "JIOSAAVN · FULL CATALOG",
        "SEARCH · TYPO-TOLERANT · LYRIC-VERIFIED",
        if (favoritesCount > 0) "YOUR CRATES · $favoritesCount LIKED"
        else "PULL TO REFRESH THE EDITION",
    )

    private fun topArtistsFromProfile(): List<TopArtist> {
        if (brainFlag.disabled) return emptyList()
        val ranked = com.tsf.music.core.mindbeat.topArtists(
            profile.value,
            System.currentTimeMillis(),
            10,
        )
        return ranked.map { TopArtist(artist = it.artist, plays = (it.w * 100).toInt(), artwork = null) }
    }

    override suspend fun loadFeedPage(page: Int): FeedPage = feedLock.withLock {
        val pager = this@AppHomeSource.pager ?: buildPager().also { this@AppHomeSource.pager = it }
        when (val batch = pager.next()) {
            null -> FeedPage(tracks = emptyList(), hasMore = false)
            is FeedBatch.Songs -> FeedPage(tracks = batch.songs, hasMore = true)
            is FeedBatch.Albums -> {
                // The PULSE home feed walks songs; album batches surface their
                // first tracks so the feed never renders a placeholder row.
                val tracks = batch.albums.mapNotNull { album ->
                    bestEffortSuspend("home.feed.album", emptyList<Track>()) {
                        getCollectionTracks(album.id)
                    }.firstOrNull()
                }
                FeedPage(tracks = tracks, hasMore = true)
            }
            else -> FeedPage(tracks = emptyList(), hasMore = true)
        }
    }

    private fun buildPager(): EndlessFeedPager {
        val created = EndlessFeedPager(
            fetchers = FeedFetchers(
                searchSongs = { q, p, _ -> searchSaavn(q, 30, null, p) },
                searchAlbums = { q, p, _ -> searchAlbumCollections(q, p, 12) },
            ),
            // C45: the home feed's song ladder is the mindbeat
            // feedSongQueries output over the live profile + session
            // (empty/disabled falls back to the shipped default ladder).
            opts = FeedOptions(
                songQueries = com.tsf.music.core.mindbeat.feedSongQueries(
                    profile.value,
                    session.state,
                    brainFlag.disabled,
                ).ifEmpty { null },
                albumQueries = null,
            ),
        )
        val edition = latestEdition
        created.prime(
            songs = edition.trending,
            albums = edition.newReleases + edition.charts,
        )
        return created
    }
}

class AppSearchSource(
    private val store: TsfStore,
    private val searchDeps: EngineDeps,
    private val catalog: CatalogApi,
    private val session: SessionBrain,
    private val brainFlag: BrainFlag,
) : PulseSearchSource {

    @Volatile private var runtime: TsfContainer.Runtime? = null
    fun bind(runtime: TsfContainer.Runtime) { this.runtime = runtime }

    override suspend fun suggestions(prefix: String): List<SearchSuggestion> {
        val bundle = bestEffortSuspend<com.tsf.music.core.network.AutocompleteBundle?>(
            "search.suggestions",
            null,
        ) { getAutocomplete(prefix) } ?: return emptyList()
        val rows = (bundle.artists + bundle.songs).distinctBy { it.id }
        return rows.take(8).map { row ->
            SearchSuggestion(text = row.title, topQuery = bundle.topQuery?.id == row.id)
        }
    }

    override suspend fun search(
        query: String,
        mode: com.tsf.music.feature.core.contracts.SearchMode,
        source: com.tsf.music.feature.core.contracts.SearchSourceFilter,
        page: Int,
    ): SearchOutcome {
        if (mode == com.tsf.music.feature.core.contracts.SearchMode.VIBE) {
            return vibeSearchOutcome(query)
        }
        PerfMark.event("search-run")
        val result = searchMusicV2(
            query = query,
            opts = SearchV2Options(deps = searchDeps),
        )
        // F32: [TSF-PERF] search latency marker (lab metric).
        PerfMark.event("search-results", result.tracks.size.toString())
        val tracks = when (source) {
            com.tsf.music.feature.core.contracts.SearchSourceFilter.SAAVN ->
                result.tracks.filter { it.source == com.tsf.music.core.model.TrackSource.SAAVN }
            com.tsf.music.feature.core.contracts.SearchSourceFilter.ITUNES ->
                result.tracks.filter { it.source == com.tsf.music.core.model.TrackSource.ITUNES }
            com.tsf.music.feature.core.contracts.SearchSourceFilter.YOUTUBE ->
                result.tracks.filter { it.source == com.tsf.music.core.model.TrackSource.YOUTUBE }
            else -> result.tracks
        }
        return SearchOutcome(
            tracks = tracks,
            verifiedCount = tracks.size,
            partialArtists = result.partialArtists ?: emptyList(),
            reason = result.topReason,
            rescued = result.relaxedFrom != null,
            degraded = result.degraded,
            hasMore = false,
            notes = buildList {
                result.corrected?.let { add("DID YOU MEAN: $it") }
                result.relaxedQuery?.let { add("RELAXED: $it") }
            },
            noteHits = noteHitsFor(query),
        )
    }

    /** TS `SearchScreen` note hits: real content-DB search when the query is long enough. */
    private suspend fun noteHitsFor(query: String): List<SearchNoteHit> {
        val trimmed = query.trim()
        if (trimmed.length < MIN_NOTE_QUERY_CHARS) return emptyList()
        val hits = bestEffortSuspend("search.notes", emptyList<NoteHit>()) {
            runtime?.content?.noteSearch(trimmed, 8) ?: emptyList()
        }
        return hits.map { hit ->
            SearchNoteHit(
                snippet = hit.snippet,
                recordingKey = hit.recordingKey,
                source = if (hit.source == NoteSource.STORY) SearchNoteSource.STORY else SearchNoteSource.TAG,
                text = hit.text,
            )
        }
    }

    private suspend fun vibeSearchOutcome(query: String): SearchOutcome {
        if (brainFlag.disabled) {
            return SearchOutcome(tracks = emptyList(), reason = "INTELLIGENCE OFF", degraded = true)
        }
        val vibe = com.tsf.music.core.mindbeat.vibeSearch(catalog, query, 24)
        return SearchOutcome(
            tracks = vibe.tracks,
            verifiedCount = vibe.tracks.size,
            reason = null,
            degraded = false,
            noteHits = noteHitsFor(query),
        )
    }

    override suspend fun charts(): List<Collection> =
        bestEffortSuspend("search.charts", emptyList<Collection>()) { getCharts() }
}

class AppLibrarySource(
    private val store: TsfStore,
    private val ledger: EventLedger,
    private val now: () -> Long = { System.currentTimeMillis() },
) : PulseLibrarySource {

    override suspend fun loadLibrary(): LibraryData =
        LibraryData(
            playlists = store.getPlaylists(),
            favorites = store.getFavorites(),
            albums = emptyList(),
            artists = emptyList(),
            recents = store.getRecents(),
            downloads = store.getDownloadIndex(),
        )

    /**
     * Real smart crates over the device's own evidence (exact
     * `smartFolders.ts` parity): Heavy Rotation, Forgotten Gems, Graveyard
     * and Recently Rescued, built in `:core:mindbeat`.
     */
    override suspend fun smartCrates(): SmartCrates {
        val listens = ledger.getListens(90)
        val favorites = store.getFavorites()
        val playCounts = store.getPlayCounts()
        val recents = store.getRecents()
        val folders = buildSmartFolders(
            listens = listens,
            favorites = favorites,
            playCounts = playCounts,
            recents = recents,
            now = now(),
        )
        return SmartCrates(
            heavyRotation = folders.heavyRotation.take(20),
            forgottenGems = folders.forgottenGems.take(20),
            graveyard = folders.graveyard.take(20),
            recentlyRescued = folders.recentlyRescued.take(20),
        )
    }

    override suspend fun createPlaylist(name: String): Playlist? = store.createPlaylist(name)

    override suspend fun renamePlaylist(id: String, name: String): Boolean {
        store.renamePlaylist(id, name)
        return true
    }

    override suspend fun deletePlaylist(id: String): Boolean {
        store.deletePlaylist(id)
        return true
    }

    override suspend fun setPlaylistPinned(id: String, pinned: Boolean): Boolean {
        store.setPlaylistPinned(id, pinned)
        return true
    }
}

class AppCrateSource(
    private val store: TsfStore,
    private val downloads: DownloadManager,
    private val ledger: EventLedger,
) : PulseCrateSource {

    @Volatile private var runtime: TsfContainer.Runtime? = null
    fun bind(runtime: TsfContainer.Runtime) { this.runtime = runtime }

    override suspend fun getPlaylist(id: String): Playlist? =
        store.getPlaylists().firstOrNull { it.id == id }

    override suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String): Boolean {
        store.removeTrackFromPlaylist(playlistId, trackId)
        return true
    }

    override suspend fun setPlaylistPinned(id: String, pinned: Boolean): Boolean {
        store.setPlaylistPinned(id, pinned)
        return true
    }

    override suspend fun loadCollection(kind: CollectionKind, id: String, title: String): CrateCollection =
        withContext(Dispatchers.IO) {
            var albums: List<Collection> = emptyList()
            val tracks = when (kind) {
                CollectionKind.CHART -> bestEffortSuspend("crate.chart", emptyList<Track>()) {
                    getCollectionTracks(id)
                }
                CollectionKind.ALBUM -> bestEffortSuspend("crate.album", emptyList<Track>()) {
                    getAlbumTracks(id, title)
                }
                CollectionKind.ARTIST -> {
                    // TS CollectionScreen artist branch: real artist catalog
                    // (top songs + TOP ALBUMS shelf) paints first, then
                    // dedicated playlists deepen the list; empty catalog falls
                    // back to the search ladder.
                    val catalog = bestEffortSuspend("crate.artist.catalog", null) {
                        getArtistCatalog(title, 60)
                    }
                    if (catalog != null && catalog.tracks.isNotEmpty()) {
                        albums = catalog.albums
                        val deep = bestEffortSuspend("crate.artist.expand", emptyList<Track>()) {
                            catalog.expand()
                        }
                        if (deep.isNotEmpty()) deep else catalog.tracks
                    } else {
                        bestEffortSuspend("crate.artist", emptyList<Track>()) {
                            getArtistTracks(title, 24)
                        }
                    }
                }
                CollectionKind.SEARCH -> bestEffortSuspend("crate.search", emptyList<Track>()) {
                    searchSaavn(title, 30)
                }
            }
            CrateCollection(
                collection = Collection(
                    id = id,
                    title = title,
                    artwork = "",
                    subtitle = null,
                    kind = kind,
                ),
                tracks = tracks,
                albums = albums,
                artistName = if (kind == CollectionKind.ARTIST) title else null,
            )
        }

    override suspend fun search(query: String, limit: Int): List<Track> =
        bestEffortSuspend("crate.search.query", emptyList<Track>()) { searchSaavn(query, limit) }

    override suspend fun artistTracks(artist: String): List<Track> =
        bestEffortSuspend("crate.artist.tracks", emptyList<Track>()) { getArtistTracks(artist, 24) }

    override suspend fun favoriteIds(): Set<String> =
        store.getFavorites().map { it.id }.toSet()

    override suspend fun toggleLike(track: Track): Boolean {
        val favorited = store.toggleFavorite(track)
        if (favorited) {
            store.getFavorites().firstOrNull { it.id == track.id }?.let { stored ->
                ledger.liked(
                    com.tsf.music.core.mindbeat.TrackBrief(id = stored.id, artist = stored.artist ?: "", artistId = stored.artistId),
                    com.tsf.music.core.model.SourceSurface.LIKED,
                )
            }
        }
        return favorited
    }

    override suspend fun isDownloaded(trackId: String): Boolean =
        com.tsf.music.core.database.Downloads.isDownloaded(downloadsDir, trackId)

    override suspend fun downloadTrack(track: Track): Boolean =
        withContext(Dispatchers.IO) { downloads.downloadTrack(track) }

    override suspend fun getPlaylists(): List<Playlist> = store.getPlaylists()

    override suspend fun createPlaylist(name: String): Playlist? = store.createPlaylist(name)

    override suspend fun addTrackToPlaylist(playlistId: String, track: Track): Boolean =
        store.addTrackToPlaylist(playlistId, track)

    private val downloadsDir: String
        get() = runtime?.appContext?.filesDir?.absolutePath ?: ""
}
