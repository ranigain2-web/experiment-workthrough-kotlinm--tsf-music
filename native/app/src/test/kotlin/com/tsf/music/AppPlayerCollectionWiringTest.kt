package com.tsf.music

import android.provider.Settings
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.model.CollectionKind
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.FetchResponse
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.core.network.clearArtistCachesForTests
import com.tsf.music.core.network.resetSaavnMemosForTests
import java.net.URLDecoder
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Issues #104 / #105 — production-graph wiring for the Player story /
 * Data Saver / reduced-motion props and for real artist collections
 * (catalog albums + expand + shelf-card navigation to the provider album).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33], qualifiers = "w411dp-h1400dp")
class AppPlayerCollectionWiringTest {

    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(ComposeHostRule()).around(compose)

    private val encryptedUrl = "ID2ieOjCrwdZ1xQ7dJUnHIRTnJ7wtrF84nWBwalU1hKD8xWi/2ivew=="

    @Before
    fun setUp() {
        TsfContainer.resetForTests()
        NetworkRuntime.resetForTests()
        clearArtistCachesForTests()
        resetSaavnMemosForTests()
    }

    @After
    fun tearDown() {
        Settings.Global.putFloat(
            RuntimeEnvironment.getApplication().contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
        TsfContainer.resetForTests()
        NetworkRuntime.resetForTests()
        clearArtistCachesForTests()
        resetSaavnMemosForTests()
        NetworkRuntime.fetchImpl = null
    }

    private fun queryParams(url: String): Map<String, String> {
        val idx = url.indexOf('?')
        if (idx < 0) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in url.substring(idx + 1).split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val k = if (eq < 0) pair else pair.substring(0, eq)
            val v = if (eq < 0) "" else pair.substring(eq + 1)
            out[URLDecoder.decode(k, "UTF-8")] = URLDecoder.decode(v, "UTF-8")
        }
        return out
    }

    private fun row(
        id: String,
        title: String,
        artist: String,
        artistId: String? = null,
        albumId: String? = null,
        album: String? = null,
        playCount: Int? = null,
    ): String = buildString {
        append("""{"id":"$id","title":"$title","image":"https://cdn/150x150.jpg",""")
        append(""""encrypted_media_url":"$encryptedUrl","duration":"200",""")
        append(""""more_info":{"artistMap":{"primary_artists":[{"name":"$artist"""")
        if (artistId != null) append(""","id":"$artistId"""")
        append("}]}")
        if (albumId != null) append(""","album_id":"$albumId"""")
        if (album != null) append(""","album":"$album"""")
        if (playCount != null) append(""","play_count":$playCount""")
        append("}}")
    }

    private fun albumJson(i: Int): String =
        """{"id":"a$i","title":"Album $i","image":"https://cdn/150x150.jpg","subtitle":"Pritam","more_info":{"song_count":10}}"""

    private fun bootGatelessRuntime(): TsfContainer.Runtime {
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        runtime.kv.set(ONBOARDING_DONE_KEY, "1")
        runBlocking { runtime.ledgerStore.setKV(ONBOARDING_DONE_LEDGER_KEY, "1") }
        runtime.store.markWhatsNewSeen()
        runtime.store.markWhatsNewDismissed()
        return runtime
    }

    private fun installCatalogFetch(urls: MutableList<String>? = null) {
        val seedRows = listOf(
            row("s1", "Hit One", "Pritam", artistId = "artist-1", playCount = 100),
            row("s2", "Hit Two", "Pritam", artistId = "artist-1", playCount = 50),
            row("s3", "Hit Three", "Pritam", artistId = "artist-1", playCount = 30),
            row("s4", "Other Hit", "Someone Else"),
        )
        val topSongs = listOf(
            row("t1", "Top Song", "Pritam", artistId = "artist-1", playCount = 900),
            row("t2", "This is a sample trailer - testing", "Pritam"),
        )
        val albums = (1..14).joinToString(",") { albumJson(it) }
        val pageBody = """{
            "topSongs":[${topSongs.joinToString(",")}],
            "topAlbums":[$albums],
            "dedicated_artist_playlist":[{"id":"p1"},{"id":"p2"},{"id":"p3"},{"id":"p4"}]
        }"""
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            urls?.add(url)
            if (!url.contains("saavn", ignoreCase = true)) {
                throw java.io.IOException("offline catalog lab: $url")
            }
            val p = queryParams(url)
            when (p["__call"]) {
                "search.getResults" -> {
                    val body = if (p["q"]?.equals("Pritam", ignoreCase = true) == true) {
                        """{"results":[${seedRows.joinToString(",")}]}"""
                    } else {
                        """{"results":[]}"""
                    }
                    FetchResponse(200, body)
                }
                "artist.getArtistPageDetails" -> FetchResponse(200, pageBody)
                "playlist.getDetails" -> {
                    val rows = when (p["listid"]) {
                        "p1" -> listOf(
                            row("d1", "Deep One", "Pritam", artistId = "artist-1"),
                            row("d2", "Deep Two", "Pritam", artistId = "artist-1"),
                        )
                        "p2" -> listOf(row("d3", "Deep Three", "Pritam", artistId = "artist-1"))
                        "p3" -> listOf(row("d4", "Deep Four", "Pritam", artistId = "artist-1"))
                        else -> emptyList()
                    }
                    FetchResponse(200, """{"list":[${rows.joinToString(",")}]}""")
                }
                "content.getAlbumDetails" -> {
                    val rows = if (p["albumid"] == "a1") {
                        listOf(row("at1", "Album One Track", "Pritam", albumId = "a1", album = "Album 1"))
                    } else {
                        emptyList()
                    }
                    FetchResponse(200, """{"list":[${rows.joinToString(",")}]}""")
                }
                "content.getCharts" -> FetchResponse(200, "[]")
                "content.getHomepageData" ->
                    FetchResponse(200, """{"new_albums":[],"featured_playlists":[]}""")
                else -> FetchResponse(200, "{}")
            }
        }
    }

    private fun playbackTrack(id: String, title: String, artist: String) = Track(
        id = id,
        title = title,
        artist = artist,
        artwork = "",
        duration = 200.0,
        source = TrackSource.SAAVN,
        artistId = "artist-$id",
        saavnId = id,
        streamUrl = "https://stream/$id/audio.mp4",
        album = "Brahmastra",
        genre = "Bollywood",
        year = 2024,
    )

    private fun awaitActive(runtime: TsfContainer.Runtime, id: String) = runBlocking {
        withTimeout(10_000) {
            while (runtime.audio.controller.ui.value.active?.id != id) delay(20L)
        }
    }

    /* ── #104: Player story / Data Saver / reduced motion ───────────── */

    @Test
    fun productionPlayerLoadsSavedSongStoryAndHidesItWhenAbsent() {
        installCatalogFetch()
        val runtime = bootGatelessRuntime()
        val track = playbackTrack("story-track", "Kesariya", "Arijit Singh")
        val story = "Recorded on the terrace at midnight"
        runBlocking {
            runtime.playback.saveTrackStory(track, story)
            runtime.audio.controller.playQueue(listOf(track), 0, SourceSurface.USER_QUEUE)
        }
        awaitActive(runtime, track.id)

        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        settle()
        awaitTag("mini-player")
        compose.onNodeWithTag("mini-player").performSemanticsAction(SemanticsActions.OnClick)
        awaitTag("player-screen")
        awaitTag("song-story-line")
        awaitCondition(10_000, "full story text rendered") {
            compose.onAllNodesWithText("\u201C$story\u201D").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun productionPlayerHasNoStoryLineForTrackWithoutStory() {
        installCatalogFetch()
        val runtime = bootGatelessRuntime()
        val track = playbackTrack("plain-track", "Plain Song", "Plain Artist")
        runBlocking { runtime.audio.controller.playQueue(listOf(track), 0, SourceSurface.USER_QUEUE) }
        awaitActive(runtime, track.id)

        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        settle()
        awaitTag("mini-player")
        compose.onNodeWithTag("mini-player").performSemanticsAction(SemanticsActions.OnClick)
        awaitTag("player-screen")
        awaitTag("player-artwork-stamp")
        compose.onAllNodesWithTag("song-story-line").assertCountEquals(0)
    }

    @Test
    fun productionPlayerHonorsDataSaverStoreAndLiveToggleAndReducedMotion() {
        installCatalogFetch()
        val runtime = bootGatelessRuntime()
        val app = RuntimeEnvironment.getApplication()
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        runtime.store.setDataSaver(true)
        val track = playbackTrack("saver-track", "Kesariya", "Arijit Singh")
        runBlocking { runtime.audio.controller.playQueue(listOf(track), 0, SourceSurface.USER_QUEUE) }
        awaitActive(runtime, track.id)

        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        settle()
        awaitTag("mini-player")
        compose.onNodeWithTag("mini-player").performSemanticsAction(SemanticsActions.OnClick)
        awaitTag("player-screen")
        awaitCondition(10_000, "seeded Data Saver renders TSF 96 SAVER stamp") {
            compose.onAllNodesWithText("TSF\n96\nSAVER", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Reduced-motion setting reaches PseudoVisualizer: frozen zero-height bars.
        // The pseudo-visualizer is intentionally hidden from accessibility.
        awaitCondition(10_000, "testTag=pseudo-visualizer") {
            compose.onAllNodesWithTag("pseudo-visualizer", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        val density = compose.density.density
        awaitCondition(10_000, "reduced-motion pseudo bars have zero height") {
            val bars = compose.onAllNodesWithTag("pseudo-visualizer-bar-0", useUnmergedTree = true)
                .fetchSemanticsNodes()
            bars.isNotEmpty() && bars.first().size.height / density == 0f
        }

        // Live toggle (what TasteScreen does) updates the open Player immediately.
        runtime.store.setDataSaver(false)
        NetworkRuntime.dataSaverActive = false
        awaitCondition(10_000, "live Data Saver OFF restores 320 KBPS stamp") {
            compose.onAllNodesWithText("TSF\n320\nKBPS", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    /* ── #105: real artist catalog / TOP ALBUMS shelf ───────────────── */

    @Test
    fun crateSourceArtistCollectionLoadsCatalogAlbumsAndExpandsTracks() = runBlocking {
        installCatalogFetch()
        val runtime = bootGatelessRuntime()
        val crate = runtime.crateSource.loadCollection(CollectionKind.ARTIST, "artist-collection", "Pritam")

        assertTrue("artist catalog must populate albums, got ${crate.albums}", crate.albums.isNotEmpty())
        assertTrue("albums must carry provider ids", crate.albums.any { it.id == "a1" })
        assertEquals("Album 1", crate.albums.first().title)
        assertEquals("Pritam", crate.artistName)
        assertTrue(
            "expanded playlist tracks must deepen the artist collection, tracks=${crate.tracks.map { it.title }}",
            crate.tracks.any { it.title == "Deep One" } &&
                crate.tracks.any { it.title == "Top Song" },
        )
    }

    @Test
    fun productionArtistPageRendersTopAlbumShelfAndOpensProviderAlbumCollection() {
        val urls = mutableListOf<String>()
        installCatalogFetch(urls)
        val runtime = bootGatelessRuntime()
        val now = runtime.now()
        runtime.profile.value = emptyProfile(now).apply {
            artists["pritam"] = AffinityEntry(5.0, now, 12)
        }

        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        settle()
        awaitTag("home-artist")
        compose.onAllNodesWithTag("home-artist")[0].performSemanticsAction(SemanticsActions.OnClick)
        awaitTag("collection-screen")
        awaitCondition(10_000, "artist collection loads catalog albums and expanded tracks") {
            compose.onAllNodesWithTag("shelf-card").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText("DEEP ONE").fetchSemanticsNodes().isNotEmpty() &&
                urls.any { it.contains("artist.getArtistPageDetails") } &&
                urls.any { it.contains("playlist.getDetails") && it.contains("listid=p1") }
        }

        urls.clear()
        compose.onAllNodesWithTag("shelf-card")[0].performSemanticsAction(SemanticsActions.OnClick)
        awaitCondition(10_000, "shelf album opens provider album collection") {
            urls.any {
                it.contains("content.getAlbumDetails") && it.contains("albumid=a1")
            } && compose.onAllNodesWithText("ALBUM ONE TRACK").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "shelf card must navigate with the provider album id, urls=$urls",
            urls.any { it.contains("__call=content.getAlbumDetails") && it.contains("albumid=a1") },
        )
    }

    /* ── #107: persisted queue-sheet rate/crossfade hydration ───────── */

    @Test
    fun productionPlayerQueueSheetHydratesPersistedRateAndCrossfadeAndSurvivesReopen() {
        installCatalogFetch()
        val runtime = bootGatelessRuntime()
        runtime.store.setPlaybackRateSetting(1.5)
        runtime.store.setCrossfadeSeconds(8)
        val track = playbackTrack("rate-track", "Kesariya", "Arijit Singh")
        runBlocking {
            runtime.audio.controller.playQueue(listOf(track), 0, SourceSurface.USER_QUEUE)
        }
        awaitActive(runtime, track.id)

        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        settle()
        awaitTag("mini-player")
        compose.onNodeWithTag("mini-player").performSemanticsAction(SemanticsActions.OnClick)
        awaitTag("player-screen")
        awaitTag("player-queue-btn")
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        awaitTag("queue-sheet")
        settle()
        compose.onNodeWithTag("speed-chip-1.5").assertIsSelected()
        compose.onNodeWithTag("speed-chip-1").assertIsNotSelected()
        compose.onNodeWithTag("crossfade-chip-8").assertIsSelected()
        compose.onNodeWithTag("crossfade-chip-0").assertIsNotSelected()

        // Picking new chips persists to the store.
        compose.onNodeWithTag("speed-chip-2").performClick()
        compose.onNodeWithTag("crossfade-chip-12").performClick()
        awaitCondition(10_000, "chip picks persist to store") {
            runtime.store.getPlaybackRateSetting() == 2.0 &&
                runtime.store.getCrossfadeSeconds() == 12
        }

        // Reopening the Player must hydrate the persisted choices again.
        compose.onNodeWithTag("queue-close").performClick()
        settle()
        compose.onNodeWithTag("player-dismiss").performClick()
        awaitCondition(10_000, "dismissing Player closes the screen") {
            compose.onAllNodesWithTag("player-screen").fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithTag("mini-player").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("mini-player").performSemanticsAction(SemanticsActions.OnClick)
        awaitTag("player-screen")
        awaitCondition(10_000, "reopened Player has a single screen node") {
            compose.onAllNodesWithTag("player-queue-btn").fetchSemanticsNodes().size == 1
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        awaitTag("queue-sheet")
        settle()
        compose.onNodeWithTag("speed-chip-2").assertIsSelected()
        compose.onNodeWithTag("speed-chip-1.5").assertIsNotSelected()
        compose.onNodeWithTag("crossfade-chip-12").assertIsSelected()
        compose.onNodeWithTag("crossfade-chip-8").assertIsNotSelected()
    }

    /* ── helpers ────────────────────────────────────────────────────── */

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun awaitTag(tag: String, timeoutMs: Long = 10_000) {
        awaitCondition(timeoutMs, "testTag=$tag") {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitCondition(
        timeoutMs: Long,
        description: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            compose.mainClock.advanceTimeBy(20L)
            compose.waitForIdle()
            if (condition()) return
            Thread.sleep(15L)
        }
        compose.mainClock.advanceTimeBy(20L)
        compose.waitForIdle()
        if (!condition()) throw AssertionError("Timed out waiting for $description")
    }
}
