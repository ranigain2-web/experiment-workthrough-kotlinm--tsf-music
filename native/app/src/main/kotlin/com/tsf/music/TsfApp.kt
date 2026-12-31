package com.tsf.music

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.model.Collection
import com.tsf.music.core.model.CollectionKind
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.core.network.recordingKey
import com.tsf.music.core.search.SearchV2Options
import com.tsf.music.core.search.searchMusicV2
import com.tsf.music.feature.ai.AIScreen
import com.tsf.music.feature.ai.ProvideAiImageLoader
import com.tsf.music.feature.core.components.PulseMiniPlayer
import com.tsf.music.feature.core.components.ProvidePulseImageLoader
import com.tsf.music.feature.core.components.ToastController
import com.tsf.music.feature.core.components.ToastHost
import com.tsf.music.feature.core.screens.CollectionScreen
import com.tsf.music.feature.core.screens.HomeScreen
import com.tsf.music.feature.core.screens.LibraryScreen
import com.tsf.music.feature.core.screens.PlaylistScreen
import com.tsf.music.feature.core.screens.PlayerScreen
import com.tsf.music.feature.core.screens.SearchScreen
import com.tsf.music.feature.core.share.PulseShareHost
import com.tsf.music.feature.core.ui.PulseScaffold
import com.tsf.music.feature.core.ui.PulseTab
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * The real TSF v6 PULSE shell (issue #24): the 12-screen production navigation
 * over the real [TsfContainer] graph — real screens from `:feature:core` and
 * `:feature:ai`, real playback env, real data sources, the shared toast host
 * and the onboarding/whats-new gate (F10).
 */
enum class TsfTab(val route: String, val label: String, val testTag: String) {
    HOME("home", "Front", "tab-home"),
    SEARCH("search", "Index", "tab-search"),
    LIBRARY("library", "Crates", "tab-library"),
    WIRE("wire", "Wire", "tab-wire"),
}

private fun pulseTabOf(route: String): PulseTab = when (route) {
    TsfTab.SEARCH.route -> PulseTab.SEARCH
    TsfTab.LIBRARY.route -> PulseTab.LIBRARY
    TsfTab.WIRE.route -> PulseTab.WIRE
    else -> PulseTab.HOME
}

object TsfRoutes {
    const val HOME = "home"
    const val SEARCH = "search"
    const val LIBRARY = "library"
    const val WIRE = "wire"
    const val AI = "ai"
    const val MINDBEAT_WIRE = "mindbeat-wire"
    const val STATS = "stats"
    const val TASTE = "taste"
    const val GENRE = "genre"
    const val PREMIUM = "premium"
    const val PLAYER = "player"
    const val LIKED = "liked"
    const val PLAYLIST = "playlist/{id}"
    const val COLLECTION = "collection/{kind}/{id}/{title}"

    fun playlist(id: String) = "playlist/${Uri.encode(id)}"
    fun collection(kind: CollectionKind, id: String, title: String) =
        "collection/${kind.wire}/${Uri.encode(id)}/${Uri.encode(title)}"
}

@Composable
fun TsfApp(
    runtime: TsfContainer.Runtime = TsfContainer.get(),
    shareHost: PulseShareHost? = null,
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: TsfTab.HOME.route
    val toast = remember { ToastController() }
    val scope = rememberCoroutineScope()
    val env = runtime.playback
    // Local-only albums carry their tracks by id across the Collection route
    // (TS LibraryScreen.tsx:370-380 local-* handoff).
    val localAlbumTracks = remember { mutableStateMapOf<String, List<Track>>() }
    val host = remember(runtime, shareHost) {
        shareHost ?: AndroidPulseShareHost(
            context = runtime.appContext,
            statusSink = { message -> toast.show(message) },
        )
    }

    fun navigate(route: String) {
        if (route == currentRoute) return
        // Nested collection navigation (artist page → TOP ALBUMS shelf) uses
        // the same destination pattern with new arguments. saveState +
        // restoreState would restore the prior collection entry and drop the
        // album args, so push a fresh entry instead.
        if (currentRoute == TsfRoutes.COLLECTION && route.startsWith("collection/")) {
            navController.navigate(route)
            return
        }
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
    fun play(tracks: List<Track>, index: Int) {
        if (tracks.isEmpty()) return
        scope.launch {
            val queued = runtime.audio.controller.playQueue(
                tracks,
                index.coerceIn(0, (tracks.size - 1).coerceAtLeast(0)),
            )
            // D4/F9: open Player only when playback actually started.
            if (queued > 0) {
                navigate(TsfRoutes.PLAYER)
            } else {
                toast.show("COULD NOT START PLAYBACK — NOTHING RESOLVED", "alert-outline")
            }
        }
    }
    suspend fun playQueueResolved(tracks: List<Track>, index: Int): Int {
        if (tracks.isEmpty()) return 0
        val queued = runtime.audio.controller.playQueue(
            tracks,
            index.coerceIn(0, (tracks.size - 1).coerceAtLeast(0)),
        )
        // Navigate only when playback actually started (D4/F9 honest count).
        if (queued > 0) navigate(TsfRoutes.PLAYER)
        return queued
    }
    fun openLocalAlbum(title: String, tracks: List<Track>) {
        val localId = "local-" + title.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
        localAlbumTracks[localId] = tracks
        navigate(TsfRoutes.collection(CollectionKind.ALBUM, localId, title))
    }


    ProvidePulseImageLoader(runtime.imageLoader) {
        ProvideAiImageLoader(runtime.aiImageLoader) {
            androidx.compose.runtime.CompositionLocalProvider(
                com.tsf.music.feature.ai.LocalGenreImageLoader provides runtime.genreImageLoader,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        // F11/F32: surface every Modifier.testTag to the
                        // accessibility tree as a resource-id so Maestro (the
                        // E2E lab) and uiautomator can drive the real app —
                        // Compose test tags are invisible to them otherwise.
                        .semantics { testTagsAsResourceId = true }
                        .background(PulseColors.paper),
                ) {
                    Column(modifier = Modifier.statusBarsPadding()) {
                        PulseScaffold(
                            activeTab = pulseTabOf(currentRoute),
                            // The player is a full-screen overlay route: hide
                            // the mini-player/tab-bar chrome so the Player's
                            // own foot (CAST/SHARE/SAVE/FOCUS) and queue sheet
                            // are reachable instead of sitting behind the bar.
                            showChrome = currentRoute != TsfRoutes.PLAYER,
                            onSelectTab = { tab ->
                                navigate(
                                    when (tab) {
                                        PulseTab.HOME -> TsfTab.HOME.route
                                        PulseTab.SEARCH -> TsfTab.SEARCH.route
                                        PulseTab.LIBRARY -> TsfTab.LIBRARY.route
                                        PulseTab.WIRE -> TsfTab.WIRE.route
                                    },
                                )
                            },
                            miniPlayer = {
                                PulseMiniPlayer(env = env, onOpen = { navigate(TsfRoutes.PLAYER) })
                            },
                        ) {
                            NavHost(
                                navController = navController,
                                startDestination = TsfTab.HOME.route,
                            ) {
                                composable(TsfRoutes.HOME) {
                                    HomeScreen(
                                        source = runtime.homeSource,
                                        onPlay = ::play,
                                        onGoAI = { navigate(TsfRoutes.MINDBEAT_WIRE) },
                                        onOpenCollection = { collection: Collection ->
                                            navigate(
                                                TsfRoutes.collection(
                                                    collection.kind ?: CollectionKind.CHART,
                                                    collection.id,
                                                    collection.title,
                                                ),
                                            )
                                        },
                                        onOpenArtist = { artist ->
                                            navigate(TsfRoutes.collection(CollectionKind.ARTIST, artist, artist))
                                        },
                                        onOpenStats = { navigate(TsfRoutes.STATS) },
                                        env = env,
                                    )
                                }
                                composable(TsfRoutes.SEARCH) {
                                    val initialRecents = remember { runtime.store.getRecentSearches() }
                                    SearchScreen(
                                        source = runtime.searchSource,
                                        onPlay = ::play,
                                        onOpenCollection = { collection: Collection ->
                                            navigate(
                                                TsfRoutes.collection(
                                                    collection.kind ?: CollectionKind.CHART,
                                                    collection.id,
                                                    collection.title,
                                                ),
                                            )
                                        },
                                        initialRecents = initialRecents,
                                        onRecentsChanged = { recents ->
                                            // SearchScreen emits newest-first; push the submitted
                                            // front entry, and honor clear with a real store clear.
                                            if (recents.isEmpty()) {
                                                runtime.store.clearRecentSearches()
                                            } else {
                                                recents.firstOrNull()?.let { runtime.store.pushRecentSearch(it) }
                                            }
                                        },
                                        onGoAI = { navigate(TsfRoutes.MINDBEAT_WIRE) },
                                        onNoteClick = { note ->
                                            scope.launch {
                                                try {
                                                    val sep = note.recordingKey.lastIndexOf('|')
                                                    val title = if (sep >= 0) {
                                                        note.recordingKey.substring(0, sep)
                                                    } else {
                                                        note.recordingKey
                                                    }
                                                    val artist = if (sep >= 0) {
                                                        note.recordingKey.substring(sep + 1)
                                                    } else {
                                                        ""
                                                    }
                                                    val result = searchMusicV2(
                                                        query = "$title $artist".trim(),
                                                        opts = SearchV2Options(deps = runtime.searchDeps),
                                                    )
                                                    val track = result.tracks.firstOrNull()
                                                    if (track == null) {
                                                        toast.show("THAT RECORDING IS NOT IN THE CATALOG ANYMORE", "alert-outline")
                                                    } else {
                                                        val queued = runtime.audio.controller.playQueue(
                                                            listOf(track),
                                                            0,
                                                            SourceSurface.SEARCH,
                                                        )
                                                        if (queued > 0) {
                                                            navigate(TsfRoutes.PLAYER)
                                                            toast.show(note.text, "book-outline")
                                                        } else {
                                                            toast.show(
                                                                "COULD NOT START PLAYBACK — NOTHING RESOLVED",
                                                                "alert-outline",
                                                            )
                                                        }
                                                    }
                                                } catch (cancelled: CancellationException) {
                                                    throw cancelled
                                                } catch (t: Throwable) {
                                                    NetworkRuntime.bestEffortFailure("search.openNote", t)
                                                    toast.show(
                                                        "COULD NOT OPEN THAT NOTE",
                                                        "alert-outline",
                                                    )
                                                }
                                            }
                                        },
                                        env = env,
                                    )
                                }
                                composable(TsfRoutes.LIBRARY) {
                                    LibraryScreen(
                                        source = runtime.librarySource,
                                        onOpenPlaylist = { id ->
                                            navigate(TsfRoutes.playlist(id))
                                        },
                                        onOpenLiked = { _ ->
                                            navigate(TsfRoutes.LIKED)
                                        },
                                        onOpenArtist = { artist ->
                                            navigate(TsfRoutes.collection(CollectionKind.ARTIST, artist, artist))
                                        },
                                        onOpenAlbum = { title, tracks ->
                                            openLocalAlbum(title, tracks)
                                        },
                                        onOpenAlbumById = { albumId, title, _ ->
                                            navigate(TsfRoutes.collection(CollectionKind.ALBUM, albumId, title))
                                        },
                                        onOpenCollection = { title, tracks ->
                                            openLocalAlbum(title, tracks)
                                        },
                                        onOpenGenreMap = { navigate(TsfRoutes.GENRE) },
                                        onOpenPremium = { navigate(TsfRoutes.PREMIUM) },
                                        onOpenStats = { navigate(TsfRoutes.STATS) },
                                        toast = toast,
                                    )
                                }
                                composable(TsfRoutes.WIRE) {
                                    AIScreen(
                                        onBack = { navController.navigateUp() },
                                        onOpenWire = { navigate(TsfRoutes.MINDBEAT_WIRE) },
                                    )
                                }
                                composable(TsfRoutes.MINDBEAT_WIRE) {
                                    TsfWireScreen(
                                        runtime = runtime,
                                        toast = toast,
                                        onOpenStats = { navigate(TsfRoutes.STATS) },
                                        onOpenPlayer = { navigate(TsfRoutes.PLAYER) },
                                        onPlay = ::play,
                                        playQueue = { tracks, index -> playQueueResolved(tracks, index) },
                                    )
                                }
                                composable(TsfRoutes.STATS) {
                                    TsfStatsScreen(
                                        runtime = runtime,
                                        toast = toast,
                                        onOpenTaste = { navigate(TsfRoutes.TASTE) },
                                        onPlay = ::play,
                                        onBack = { navController.navigateUp() },
                                        shareHost = host,
                                        playQueue = { tracks, index -> playQueueResolved(tracks, index) },
                                    )
                                }
                                composable(TsfRoutes.TASTE) {
                                    TsfTasteScreen(
                                        runtime = runtime,
                                        toast = toast,
                                        onBack = { navController.navigateUp() },
                                        shareHost = host,
                                    )
                                }
                                composable(TsfRoutes.GENRE) {
                                    TsfGenreExplorerScreen(
                                        runtime = runtime,
                                        toast = toast,
                                        onBack = { navController.navigateUp() },
                                    )
                                }
                                composable(TsfRoutes.PREMIUM) {
                                    com.tsf.music.feature.ai.PremiumScreen(
                                        onBack = { navController.navigateUp() },
                                        onGetPremium = {
                                            toast.show("TSF MUSIC IS FREE · NOTHING TO PAY")
                                        },
                                        onSeeYourSound = { navigate(TsfRoutes.STATS) },
                                    )
                                }
                                composable(TsfRoutes.PLAYLIST) { entry ->
                                    val id = entry.arguments?.getString("id") ?: ""
                                    val decoded = remember(id) { Uri.decode(id) }
                                    PlaylistScreen(
                                        source = runtime.crateSource,
                                        playlistId = decoded,
                                        onBack = { navController.navigateUp() },
                                        onPlay = ::play,
                                        toast = toast,
                                        env = env,
                                        bookmarks = runtime.bookmarks,
                                    )
                                }
                                composable(TsfRoutes.COLLECTION) { entry ->
                                    val kindWire = entry.arguments?.getString("kind") ?: "chart"
                                    val id = entry.arguments?.getString("id") ?: ""
                                    val title = entry.arguments?.getString("title") ?: ""
                                    val kind = remember(kindWire) {
                                        CollectionKind.entries.firstOrNull { it.wire == kindWire }
                                            ?: CollectionKind.CHART
                                    }
                                    val decodedId = remember(id) { Uri.decode(id) }
                                    val decodedTitle = remember(title) { Uri.decode(title) }
                                    CollectionScreen(
                                        source = runtime.crateSource,
                                        kind = kind,
                                        id = decodedId,
                                        title = decodedTitle,
                                        onBack = { navController.navigateUp() },
                                        onPlay = ::play,
                                        toast = toast,
                                        env = env,
                                        bookmarks = runtime.bookmarks,
                                        paletteSource = runtime.paletteSource,
                                        initialTracks = localAlbumTracks[decodedId].orEmpty(),
                                        onOpenCollection = { c ->
                                            navigate(
                                                TsfRoutes.collection(
                                                    c.kind ?: CollectionKind.ALBUM,
                                                    c.id,
                                                    c.title,
                                                ),
                                            )
                                        },
                                    )
                                }
                                composable(TsfRoutes.LIKED) {
                                    val favorites = remember { runtime.store.getFavorites() }
                                    CollectionScreen(
                                        source = runtime.crateSource,
                                        kind = null,
                                        id = "liked",
                                        title = "Liked Songs",
                                        onBack = { navController.navigateUp() },
                                        onPlay = ::play,
                                        toast = toast,
                                        env = env,
                                        bookmarks = runtime.bookmarks,
                                        paletteSource = runtime.paletteSource,
                                        initialCollection = Collection(
                                            id = "liked",
                                            title = "Liked Songs",
                                            artwork = "",
                                            subtitle = "YOUR FAVORITES",
                                            kind = null,
                                        ),
                                        initialTracks = favorites,
                                    )
                                }
                                composable(TsfRoutes.PLAYER) {
                                    val playbackState by env.controller.state.collectAsState()
                                    val active = playbackState.currentTrack
                                    val activeKey = active?.let { recordingKey(it) } ?: ""
                                    var story by remember { mutableStateOf<String?>(null) }
                                    LaunchedEffect(activeKey) {
                                        story = null
                                        val track = active ?: return@LaunchedEffect
                                        if (track.title.isBlank() || track.artist.isBlank()) {
                                            return@LaunchedEffect
                                        }
                                        story = try {
                                            env.trackStory(track)
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (t: Throwable) {
                                            NetworkRuntime.bestEffortFailure("player.story", t)
                                            null
                                        }
                                    }
                                    val dataSaver by runtime.store.dataSaver.collectAsState()
                                    val reduceMotion = rememberReduceMotion()
                                    PlayerScreen(
                                        env = env,
                                        memoryService = runtime.memoryService,
                                        onDismiss = { navController.navigateUp() },
                                        paletteSource = runtime.paletteSource,
                                        bookmarks = runtime.bookmarks,
                                        toast = toast,
                                        reduceMotion = reduceMotion,
                                        dataSaver = dataSaver,
                                        story = story,
                                        shareHost = host,
                                        onShare = { text ->
                                            scope.launch {
                                                val shared = try {
                                                    host.shareText(text)
                                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                                    throw cancelled
                                                } catch (t: Throwable) {
                                                    NetworkRuntime.bestEffortFailure("player.shareText", t)
                                                    false
                                                }
                                                if (!shared) toast.show("COULD NOT SHARE \u2014 TRY AGAIN")
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                    // F7 provider order: toast above every screen + player.
                    ToastHost(controller = toast, modifier = Modifier.testTag("app-toast-host"))
                    AppWhatsNewOnboardingGate(runtime = runtime, toast = toast)
                }
            }
        }
    }
}
