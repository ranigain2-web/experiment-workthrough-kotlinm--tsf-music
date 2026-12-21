package com.tsf.music

import com.tsf.music.core.database.DownloadManager
import com.tsf.music.core.database.TsfStore
import com.tsf.music.core.mindbeat.CatalogApi
import com.tsf.music.core.mindbeat.EventLedger
import com.tsf.music.core.model.ListenGrade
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
import com.tsf.music.feature.core.contracts.SearchOutcome
import com.tsf.music.feature.core.contracts.SearchSuggestion
import com.tsf.music.feature.core.contracts.SmartCrates
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
) : PulseHomeSource {

    @Volatile private var runtime: TsfContainer.Runtime? = null
    fun bind(runtime: TsfContainer.Runtime) { this.runtime = runtime }

    private val feedLock = Mutex()
    private var pager: EndlessFeedPager? = null

    override suspend fun loadHome(): PulseHomeData = withContext(Dispatchers.IO) {
        val favorites = store.getFavorites()
        val recents = store.getRecents()
        val charts = runCatching { getCharts() }.getOrDefault(emptyList())
        val trending = runCatching { catalog.trending(12) }.getOrDefault(emptyList())
        val feed = runCatching { getHomepageFeed() }.getOrNull()
        val mixes = store.getDailyMixCache() ?: emptyList()
        val daypart = session.state.daypart
        PulseHomeData(
            userName = "",
            nowSoundTitle = "Now Sound",
            nowSoundSubtitle = daypart.wire,
            ticker = listOf(
                "TSF MUSIC · v6.0.0",
                "ON-DEVICE INTELLIGENCE",
                "NEVER UPLOADED",
            ),
            quickTracks = favorites.take(6),
            mixes = mixes,
            popularArtists = topArtistsFromProfile(),
            trending = trending,
            newReleases = feed?.let { it.newAlbums + it.featured } ?: emptyList(),
            charts = charts,
            favorites = favorites,
            recents = recents,
        )
    }

    private fun topArtistsFromProfile(): List<TopArtist> {
        if (brainFlag.disabled) return emptyList()
        val ranked = com.tsf.music.core.mindbeat.topArtists(
            profile.value,
            System.currentTimeMillis(),
            10,
        )
        return ranked.map { TopArtist(artist = it.artist, plays = (it.w * 100).toInt(), artwork = null) }
    }

    override suspend fun loadFeedPage(page: Int): FeedPage {
        val pager = feedLock.withLock {
            this@AppHomeSource.pager ?: EndlessFeedPager(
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
            ).also { this@AppHomeSource.pager = it }
        }
        val batch = pager.next() ?: return FeedPage(tracks = emptyList(), hasMore = false)
        return when (batch) {
            is FeedBatch.Songs -> FeedPage(tracks = batch.songs, hasMore = true)
            is FeedBatch.Albums -> {
                // The PULSE home feed walks songs; album batches surface their
                // first tracks so the feed never renders a placeholder row.
                val tracks = batch.albums.mapNotNull { album ->
                    runCatching { getCollectionTracks(album.id) }.getOrNull()?.firstOrNull()
                }
                FeedPage(tracks = tracks, hasMore = true)
            }
            else -> FeedPage(tracks = emptyList(), hasMore = true)
        }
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
        val bundle = runCatching { getAutocomplete(prefix) }.getOrNull() ?: return emptyList()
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
        )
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
        )
    }

    override suspend fun charts(): List<Collection> =
        runCatching { getCharts() }.getOrDefault(emptyList())
}

class AppLibrarySource(
    private val store: TsfStore,
    private val ledger: EventLedger,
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

    /** Real smart crates over the 90-day ledger: heavy rotation, forgotten gems, graveyard. */
    override suspend fun smartCrates(): SmartCrates {
        val listens = ledger.getListens(90)
        if (listens.isEmpty()) return SmartCrates()
        val byCount = listens.groupBy { it.trackId }.mapValues { (_, rows) -> rows.size }
        val heavy = byCount.entries
            .filter { it.value >= 3 }
            .sortedByDescending { it.value }
            .mapNotNull { entry -> listens.firstOrNull { it.trackId == entry.key }?.toTrack() }
        val graveyard = listens
            .groupBy { it.trackId }
            .map { (trackId, rows) ->
                trackId to rows.count {
                    it.grade == ListenGrade.INSTANT_REJECT || it.grade == ListenGrade.EARLY_SKIP ||
                        it.grade == ListenGrade.MID_SKIP || it.grade == ListenGrade.LATE_SKIP
                }
            }
            .filter { it.second >= 3 }
            .sortedByDescending { it.second }
            .mapNotNull { (trackId, _) -> listens.firstOrNull { it.trackId == trackId }?.toTrack() }
        val favorites = store.getFavorites()
        val playedRecently = listens.map { it.trackId }.toSet()
        val forgotten = favorites.filter { it.id !in playedRecently }
        return SmartCrates(
            heavyRotation = heavy.take(20),
            forgottenGems = forgotten.take(20),
            graveyard = graveyard.take(20),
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

private fun com.tsf.music.core.mindbeat.ListenRecord.toTrack(): Track = Track(
    id = trackId,
    title = title ?: "Unknown",
    artist = artist,
    artwork = "",
    duration = durationMs.takeIf { it > 0.0 } ?: 0.0,
    source = com.tsf.music.core.model.TrackSource.SAAVN,
    artistId = artistId,
    album = null,
)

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
            val tracks = when (kind) {
                CollectionKind.CHART -> runCatching { getCollectionTracks(id) }.getOrDefault(emptyList())
                CollectionKind.ALBUM -> runCatching { getAlbumTracks(id, title) }.getOrDefault(emptyList())
                CollectionKind.ARTIST -> runCatching { getArtistTracks(title, 24) }.getOrDefault(emptyList())
                CollectionKind.SEARCH -> runCatching { searchSaavn(title, 30) }.getOrDefault(emptyList())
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
                albums = emptyList(),
                artistName = if (kind == CollectionKind.ARTIST) title else null,
            )
        }

    override suspend fun search(query: String, limit: Int): List<Track> =
        runCatching { searchSaavn(query, limit) }.getOrDefault(emptyList())

    override suspend fun artistTracks(artist: String): List<Track> =
        runCatching { getArtistTracks(artist, 24) }.getOrDefault(emptyList())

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
