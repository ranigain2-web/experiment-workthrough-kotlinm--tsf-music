package com.tsf.music.feature.core.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import com.tsf.music.core.model.Collection
import com.tsf.music.core.model.CollectionKind
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.FakeCrateSource
import com.tsf.music.feature.core.FakePaletteSource
import com.tsf.music.feature.core.FakePlaybackEnv
import com.tsf.music.feature.core.PulseComposeBase
import com.tsf.music.feature.core.components.ToastController
import com.tsf.music.feature.core.components.ProvidePulseImageLoader
import com.tsf.music.feature.core.components.PulseImageLoader
import com.tsf.music.feature.core.contracts.CrateCollection
import com.tsf.music.feature.core.fixtureCollection
import com.tsf.music.feature.core.fixtureTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33], qualifiers = "w411dp-h1600dp")
class CollectionScreenTest : PulseComposeBase() {

    private fun waitLoaded(times: Int = 2) {
        repeat(times) { settle() }
    }

    private fun layoutOf(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    private fun styleOf(text: String) = layoutOf(text).layoutInput.style

    @Test
    fun F20_collection_loadsRendersPlaysShufflesAlbumsAndBack() {
        val t1 = fixtureTrack("t1", title = "Track One")
        val t2 = fixtureTrack("t2", title = "Track Two")
        val t3 = fixtureTrack("t3", title = "Track Three")
        val extra = fixtureCollection("extra", title = "Extra Album")
        val source = FakeCrateSource().apply {
            collectionHook = { kind, id, title ->
                CrateCollection(
                    collection = fixtureCollection(id, title = title, kind = kind),
                    tracks = listOf(t1, t2, t3),
                    albums = listOf(extra),
                )
            }
        }
        val backs = mutableListOf<Unit>()
        val plays = mutableListOf<Pair<List<Track>, Int>>()
        val opened = mutableListOf<Collection>()
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "alb1",
                title = "Night Drive",
                onBack = { backs += Unit },
                onPlay = { list, i -> plays += list to i },
                onOpenCollection = { opened += it },
                shuffleSeed = { 1 },
            )
        }
        waitLoaded()
        assertEquals(
            listOf(Triple(CollectionKind.ALBUM, "alb1", "Night Drive")),
            source.collectionCalls,
        )
        compose.onNodeWithTag("collection-screen").assertExists()
        compose.onNodeWithTag("collection-wash-palette").assertExists()
        compose.onNodeWithTag("collection-hero-art").assertExists()
        compose.onNodeWithText("NIGHT DRIVE").assertExists()
        compose.onNodeWithText("3 SONGS \u00B7 320 KBPS").assertExists()
        compose.onAllNodesWithTag("track-row").assertCountEquals(3)
        compose.onNodeWithTag("shelf-card").performScrollTo().performClick()
        settle()
        assertEquals(listOf(extra), opened)

        compose.onAllNodesWithTag("track-row")[1].performScrollTo().performClick()
        settle()
        compose.onNodeWithTag("collection-play").performClick()
        settle()
        compose.onNodeWithTag("collection-shuffle").performClick()
        settle()
        assertEquals(3, plays.size)
        assertEquals(listOf(t1, t2, t3) to 1, plays[0])
        assertEquals(listOf(t1, t2, t3) to 0, plays[1])
        assertEquals(0, plays[2].second)
        val shuffled = plays[2].first
        assertEquals(3, shuffled.size)
        assertEquals(
            listOf(t1, t2, t3).map { it.id }.toSet(),
            shuffled.map { it.id }.toSet(),
        )
        assertNotEquals(listOf(t1, t2, t3), shuffled)
        assertNotEquals(listOf(t3, t2, t1), shuffled)

        compose.onNodeWithTag("collection-back").performClick()
        settle()
        assertEquals(1, backs.size)
    }

    @Test
    fun F20_collection_shuffleQueuesSeededPermutationAcrossTaps() {
        val tracks = (1..6).map { fixtureTrack("sh$it", title = "Shuffle Track $it") }
        val source = FakeCrateSource().apply {
            collectionHook = { kind, id, title ->
                CrateCollection(fixtureCollection(id, title = title, kind = kind), tracks)
            }
        }
        val plays = mutableListOf<Pair<List<Track>, Int>>()
        var nextSeed = 1
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "shuffle-permutation",
                title = "Shuffle Crate",
                onBack = {},
                onPlay = { list, i -> plays += list to i },
                shuffleSeed = { nextSeed++ },
            )
        }
        waitLoaded()
        compose.onNodeWithTag("collection-shuffle").performClick()
        settle()
        compose.onNodeWithTag("collection-shuffle").performClick()
        settle()
        assertEquals(2, plays.size)
        val originalIds = tracks.map { it.id }
        for ((queued, startIndex) in plays) {
            assertEquals(0, startIndex)
            assertEquals(originalIds.size, queued.size)
            assertEquals(originalIds.toSet(), queued.map { it.id }.toSet())
            assertNotEquals(originalIds, queued.map { it.id })
            assertNotEquals(originalIds.reversed(), queued.map { it.id })
        }
        assertNotEquals(
            plays[0].first.map { it.id },
            plays[1].first.map { it.id },
        )
    }

    @Test
    fun F20_collection_likeAllOnlyUnfavoritedAndTruthfulToasts() {
        val t1 = fixtureTrack("t1", title = "Track One")
        val t2 = fixtureTrack("t2", title = "Track Two")
        val t3 = fixtureTrack("t3", title = "Track Three")
        val source = FakeCrateSource().apply {
            favoriteIdsResult = setOf("t1")
            collectionHook = { kind, id, title ->
                CrateCollection(
                    collection = fixtureCollection(id, title = title, kind = kind),
                    tracks = listOf(t1, t2, t3),
                )
            }
        }
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "liked-crate",
                title = "Liked Songs",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        compose.onNodeWithTag("collection-wash-liked").assertExists()
        compose.onNodeWithTag("collection-wash-palette").assertDoesNotExist()
        compose.onNodeWithTag("collection-like-all").performClick()
        waitLoaded()
        assertEquals(listOf("t2", "t3"), source.toggleLikeCalls)
        compose.onNodeWithText("ADDED 2 TO YOUR CRATES").assertExists()

        compose.onNodeWithTag("collection-like-all").performClick()
        waitLoaded()
        assertEquals(listOf("t2", "t3"), source.toggleLikeCalls)
        compose.onNodeWithText("ALREADY IN YOUR CRATES").assertExists()
    }

    @Test
    fun F20_collection_likeAllFailureAndPartialRowErrorsTellTheTruth() {
        val tracks = listOf(
            fixtureTrack("t1", title = "Track One"),
            fixtureTrack("t2", title = "Track Two"),
            fixtureTrack("t3", title = "Track Three"),
        )
        val source = FakeCrateSource().apply {
            collectionHook = { kind, id, title ->
                CrateCollection(fixtureCollection(id, title = title, kind = kind), tracks)
            }
            toggleLikeHook = { t ->
                if (t.id == "t2") throw IllegalStateException("provider refused")
                true
            }
        }
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "partial-like",
                title = "Partial Like",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        compose.onNodeWithTag("collection-like-all").performClick()
        waitLoaded()
        assertEquals(listOf("t1", "t2", "t3"), source.toggleLikeCalls)
        compose.onNodeWithText("ADDED 2 TO YOUR CRATES").assertExists()
    }

    @Test
    fun F20_collection_likeAllAllRefusedReportsCouldNotAdd() {
        val tracks = listOf(fixtureTrack("t1"), fixtureTrack("t2"))
        val source = FakeCrateSource().apply {
            collectionHook = { kind, id, title ->
                CrateCollection(fixtureCollection(id, title = title, kind = kind), tracks)
            }
            toggleLikeHook = { false }
        }
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "refused-like",
                title = "Refused",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        compose.onNodeWithTag("collection-like-all").performClick()
        waitLoaded()
        assertEquals(listOf("t1", "t2"), source.toggleLikeCalls)
        compose.onNodeWithText("COULD NOT ADD THIS CRATE").assertExists()
    }

    @Test
    fun F20_collection_rowsReflectIsDownloadedAndLocalUriFallback() {
        val local = fixtureTrack("t1", title = "Local Track").copy(localUri = "file://cache/t1")
        val saved = fixtureTrack("t2", title = "Saved Track")
        val remote = fixtureTrack("t3", title = "Remote Track")
        val tracks = listOf(local, saved, remote)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val source = FakeCrateSource().apply {
            downloadedIds = mutableSetOf("t2")
            isDownloadedGate = gate
            collectionHook = { kind, id, title ->
                CrateCollection(fixtureCollection(id, title = title, kind = kind), tracks)
            }
        }
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "downloaded-rows",
                title = "Downloaded Rows",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded(3)
        // Before the async probe resolves, SongRow's localUri fallback shows the arrow.
        compose.onAllNodesWithTag("track-downloaded", useUnmergedTree = true).assertCountEquals(1)
        compose.runOnIdle { gate.complete(Unit) }
        waitLoaded(3)
        assertEquals(listOf("t1", "t2", "t3"), source.isDownloadedCalls.sorted())
        // The settled probe is authoritative: t1's stale localUri resolves false, t2 true.
        compose.onAllNodesWithTag("track-downloaded", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithTag("track-downloaded", useUnmergedTree = true).assertExists()
    }

    @Test
    fun F20_collection_isDownloadedErrorOnlyHidesThatArrow() {
        val tracks = listOf(
            fixtureTrack("t1", title = "Failing Track"),
            fixtureTrack("t2", title = "Saved Track"),
            fixtureTrack("t3", title = "Remote Track"),
        )
        val downloaded = mutableSetOf("t1", "t2")
        val source = FakeCrateSource().apply {
            downloadedIds = downloaded
            isDownloadedHook = { id ->
                if (id == "t1") throw IllegalStateException("provider refused")
                downloaded.contains(id)
            }
            collectionHook = { kind, id, title ->
                CrateCollection(fixtureCollection(id, title = title, kind = kind), tracks)
            }
        }
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "downloaded-partial-error",
                title = "Downloaded Partial",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded(3)
        assertEquals(listOf("t1", "t2", "t3"), source.isDownloadedCalls.sorted())
        compose.onAllNodesWithTag("track-downloaded", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun F20_collection_isDownloadedCancellationPropagates() {
        val tracks = listOf(
            fixtureTrack("t1", title = "Track One"),
            fixtureTrack("t2", title = "Track Two"),
        )
        val source = FakeCrateSource().apply {
            isDownloadedHook = { throw kotlinx.coroutines.CancellationException("cancelled") }
            collectionHook = { kind, id, title ->
                CrateCollection(fixtureCollection(id, title = title, kind = kind), tracks)
            }
        }
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "downloaded-cancel",
                title = "Downloaded Cancel",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded(3)
        assertEquals(listOf("t1"), source.isDownloadedCalls)
        compose.onAllNodesWithTag("track-downloaded", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun F20_collection_downloadCrateCountsAlreadyDownloadedAndPartialTruth() {
        val tracks = listOf(
            fixtureTrack("t1", title = "Track One"),
            fixtureTrack("t2", title = "Track Two"),
            fixtureTrack("t3", title = "Track Three"),
        )
        val source = FakeCrateSource().apply {
            downloadedIds = mutableSetOf("t1")
            downloadHook = { it.id != "t3" }
            collectionHook = { kind, id, title ->
                CrateCollection(fixtureCollection(id, title = title, kind = kind), tracks)
            }
        }
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "download-crate",
                title = "Download Crate",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        compose.onNodeWithTag("collection-download-crate").performClick()
        waitLoaded()
        assertEquals(listOf("t2", "t3"), source.downloadCalls)
        compose.onNodeWithText("CRATE PARTIAL \u00B7 2/3 SAVED").assertExists()

        source.downloadHook = { true }
        compose.onNodeWithTag("collection-download-crate").performClick()
        waitLoaded()
        assertEquals(listOf("t2", "t3", "t3"), source.downloadCalls)
        compose.onNodeWithText("CRATE DOWNLOADED \u00B7 3 SONGS").assertExists()

        source.downloadedIds = mutableSetOf("t1", "t2", "t3")
        compose.onNodeWithTag("collection-download-crate").performClick()
        waitLoaded()
        assertEquals(listOf("t2", "t3", "t3"), source.downloadCalls)
        compose.onNodeWithText("CRATE DOWNLOADED \u00B7 3 SONGS").assertExists()
    }

    @Test
    fun F20_collection_loadFailureRetriesAndRecovers() {
        val recovered = fixtureTrack("rec", title = "Recovered Track")
        val source = FakeCrateSource().apply {
            collectionError = IllegalStateException("offline")
        }
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "retry-crate",
                title = "Retry Crate",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        assertEquals(1, source.collectionCalls.size)
        compose.onNodeWithTag("collection-failed").assertExists()
        compose.onNodeWithTag("collection-retry").assertExists()
        compose.onNodeWithText("COULDNT LOAD THIS \u2014 CHECK YOUR CONNECTION").assertExists()
        compose.onNodeWithTag("collection-like-all").assertDoesNotExist()
        compose.onNodeWithTag("collection-download-crate").assertDoesNotExist()

        compose.runOnIdle {
            source.collectionError = null
            source.collectionHook = { kind, id, title ->
                CrateCollection(
                    fixtureCollection(id, title = title, kind = kind),
                    listOf(recovered),
                )
            }
        }
        compose.onNodeWithTag("collection-retry").performClick()
        waitLoaded()
        assertEquals(2, source.collectionCalls.size)
        compose.onNodeWithTag("collection-failed").assertDoesNotExist()
        compose.onNodeWithTag("collection-like-all").assertExists()
        compose.onNodeWithText("RECOVERED TRACK").assertExists()
    }

    @Test
    fun F20_collection_emptyCrateIsHonestFailure() {
        val source = FakeCrateSource().apply {
            collectionHook = { kind, id, title ->
                CrateCollection(fixtureCollection(id, title = title, kind = kind), emptyList())
            }
        }
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "empty-crate",
                title = "Empty Crate",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        compose.onNodeWithTag("collection-failed").assertExists()
        compose.onNodeWithTag("collection-retry").assertExists()
        compose.onNodeWithTag("collection-like-all").assertDoesNotExist()
        compose.onAllNodesWithTag("track-row").assertCountEquals(0)
    }

    @Test
    fun F20_collection_initialTracksBypassLoadAndRenderImmediately() {
        val tracks = listOf(fixtureTrack("i1", title = "Instant One"), fixtureTrack("i2"))
        val source = FakeCrateSource().apply {
            collectionError = IllegalStateException("must not be called")
        }
        val initial = Collection(
            id = "instant",
            title = "Instant Crate",
            artwork = "",
            subtitle = "Album",
            kind = CollectionKind.ALBUM,
        )
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "instant",
                title = "Instant Crate",
                onBack = {},
                onPlay = { _, _ -> },
                initialCollection = initial,
                initialTracks = tracks,
            )
        }
        waitLoaded()
        assertEquals(0, source.collectionCalls.size)
        compose.onNodeWithText("INSTANT CRATE").assertExists()
        compose.onNodeWithText("2 SONGS \u00B7 320 KBPS").assertExists()
        compose.onAllNodesWithTag("track-row").assertCountEquals(2)
        compose.onNodeWithTag("collection-like-all").assertExists()
        compose.onNodeWithTag("collection-download-crate").assertExists()
    }

    @Test
    fun F20_collection_artistTimelineDecadesThinEraAndPlaysRows() {
        val n1 = fixtureTrack("n1", title = "Ninety Five", year = 1995)
        val n2 = fixtureTrack("n2", title = "Ninety Eight", year = 1998)
        val y1 = fixtureTrack("y1", title = "Oh One", year = 2001)
        val y2 = fixtureTrack("y2", title = "Oh Three", year = 2003)
        val y3 = fixtureTrack("y3", title = "Oh Five", year = 2005)
        val undated = fixtureTrack("u1", title = "No Year", year = null)
        val tracks = listOf(n1, n2, y1, y2, y3, undated)
        val source = FakeCrateSource().apply {
            collectionHook = { kind, id, title ->
                CrateCollection(
                    collection = fixtureCollection(
                        id,
                        title = title,
                        subtitle = "Artist",
                        kind = kind,
                    ),
                    tracks = tracks,
                )
            }
        }
        val plays = mutableListOf<Pair<List<Track>, Int>>()
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ARTIST,
                id = "artist-1",
                title = "Asha",
                onBack = {},
                onPlay = { list, i -> plays += list to i },
            )
        }
        waitLoaded()
        compose.onNodeWithTag("artist-timeline").performScrollTo().assertExists()
        compose.onNodeWithTag("timeline-1990").assertExists()
        compose.onNodeWithTag("timeline-2000").assertExists()
        compose.onNodeWithText("2 \u2014 THIN ERA").assertExists()
        compose.onNodeWithText("3 SONGS").assertExists()
        compose.onNodeWithText(
            "1 TRACKS CARRY NO YEAR \u2014 THEY SIT OFF THE AXIS (HONESTLY)",
        ).assertExists()
        compose.onNodeWithTag("timeline-2000").performScrollTo().performClick()
        settle()
        compose.onNodeWithTag("timeline-1990").performScrollTo().performClick()
        settle()
        assertEquals(
            listOf(
                listOf(y1, y2, y3) to 0,
                listOf(n1, n2) to 0,
            ),
            plays,
        )
        compose.onAllNodesWithText("TIMELINE").assertCountEquals(1)
    }

    @Test
    fun F20_collection_promoWashOnlyForPromoAndPaletteSourceUsed() {
        val track = fixtureTrack("p1", title = "Palette Track")
        val source = FakeCrateSource().apply {
            collectionHook = { kind, id, title ->
                CrateCollection(fixtureCollection(id, title = title, kind = kind), listOf(track))
            }
        }
        val paletteSource = FakePaletteSource()
        val promo = mutableStateOf(false)
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "washed",
                title = "Washed",
                onBack = {},
                onPlay = { _, _ -> },
                promo = promo.value,
                paletteSource = paletteSource,
            )
        }
        waitLoaded(3)
        compose.onNodeWithTag("collection-wash-palette").assertExists()
        compose.onNodeWithTag("collection-wash-ai").assertDoesNotExist()
        val callsBeforePromo = paletteSource.calls.size
        assert(callsBeforePromo >= 1) { "expected palette source fetch, got $callsBeforePromo" }
        assert(paletteSource.calls.all { it == track })

        compose.runOnIdle { promo.value = true }
        settle()
        settle()
        compose.onNodeWithTag("collection-wash-ai").assertExists()
        compose.onNodeWithTag("collection-wash-palette").assertDoesNotExist()
        assertEquals(callsBeforePromo, paletteSource.calls.size)

        compose.runOnIdle { promo.value = false }
        settle()
        compose.onNodeWithTag("collection-wash-palette").assertExists()
        compose.onNodeWithTag("collection-wash-ai").assertDoesNotExist()
        assert(paletteSource.calls.size > callsBeforePromo)
        assert(paletteSource.calls.all { it == track })
    }

    @Test
    fun F20_collection_artistHeroUsesArtistArtworkNeverTrackCover() {
        val track = fixtureTrack("a1", title = "Song", artwork = "https://cdn.example/track-cover.jpg")
        val artistArt = "https://c.saavncdn.com/artists/Asha_Bhosle.jpg"
        val initial = Collection(
            id = "artist-1",
            title = "Asha Bhosle",
            artwork = artistArt,
            subtitle = "Artist",
            kind = CollectionKind.ARTIST,
        )
        val seen = mutableListOf<String>()
        val loader = object : PulseImageLoader {
            @androidx.compose.runtime.Composable
            override fun Render(uri: String, contentDescription: String?, modifier: Modifier) {
                seen += uri
                Box(modifier)
            }
        }
        setPulseContent {
            ProvidePulseImageLoader(loader) {
                CollectionScreen(
                    source = FakeCrateSource(),
                    kind = CollectionKind.ARTIST,
                    id = "artist-1",
                    title = "Asha Bhosle",
                    onBack = {},
                    onPlay = { _, _ -> },
                    initialCollection = initial,
                    initialTracks = listOf(track),
                )
            }
        }
        waitLoaded(3)
        // Hero uses the artist photo; the single track row legitimately uses its own cover.
        assertEquals(listOf(artistArt, track.artwork).sorted(), seen.sorted())
        compose.onNodeWithTag("collection-hero-art").assertExists()
    }

    @Test
    fun F20_collection_artistWithoutPhotoUsesInitialsNotTrackCover() {
        val track = fixtureTrack("a1", title = "Song", artwork = "https://cdn.example/track-cover.jpg")
        val source = FakeCrateSource().apply { lookupArtistPhotoResult = "" }
        val initial = Collection(
            id = "artist-1",
            title = "Asha Bhosle",
            artwork = "",
            subtitle = "Artist",
            kind = CollectionKind.ARTIST,
        )
        val seen = mutableListOf<String>()
        val loader = object : PulseImageLoader {
            @androidx.compose.runtime.Composable
            override fun Render(uri: String, contentDescription: String?, modifier: Modifier) {
                seen += uri
                Box(modifier)
            }
        }
        setPulseContent {
            ProvidePulseImageLoader(loader) {
                CollectionScreen(
                    source = source,
                    kind = CollectionKind.ARTIST,
                    id = "artist-1",
                    title = "Asha Bhosle",
                    onBack = {},
                    onPlay = { _, _ -> },
                    initialCollection = initial,
                    initialTracks = listOf(track),
                )
            }
        }
        waitLoaded(3)
        assertEquals(listOf("Asha Bhosle"), source.lookupArtistPhotoCalls)
        // Only the track row renders its cover; the hero falls back to initials.
        assertEquals(listOf(track.artwork), seen)
        compose.onNodeWithText("AB", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("track-cover", substring = true).assertDoesNotExist()
    }

    @Test
    fun F20_collection_artistPhotoLookupErrorFallsBackToInitials() {
        val track = fixtureTrack("a1", title = "Song", artwork = "https://cdn.example/track-cover.jpg")
        val source = FakeCrateSource().apply {
            lookupArtistPhotoError = IllegalStateException("offline")
        }
        val initial = Collection(
            id = "artist-err",
            title = "Asha Bhosle",
            artwork = "",
            subtitle = "Artist",
            kind = CollectionKind.ARTIST,
        )
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ARTIST,
                id = "artist-err",
                title = "Asha Bhosle",
                onBack = {},
                onPlay = { _, _ -> },
                initialCollection = initial,
                initialTracks = listOf(track),
            )
        }
        waitLoaded(3)
        assertEquals(listOf("Asha Bhosle"), source.lookupArtistPhotoCalls)
        compose.onNodeWithText("AB", useUnmergedTree = true).assertExists()
    }

    @Test
    fun F20_collection_artistPhotoResolvedBySourceWhenArtworkMissing() {
        val photo = "https://c.saavncdn.com/artists/Asha_resolved.jpg"
        val track = fixtureTrack("a1", title = "Song", artwork = "https://cdn.example/track-cover.jpg")
        val source = FakeCrateSource().apply { lookupArtistPhotoResult = photo }
        val initial = Collection(
            id = "artist-2",
            title = "Asha Bhosle",
            artwork = "",
            subtitle = "Artist",
            kind = CollectionKind.ARTIST,
        )
        val seen = mutableListOf<String>()
        val loader = object : PulseImageLoader {
            @androidx.compose.runtime.Composable
            override fun Render(uri: String, contentDescription: String?, modifier: Modifier) {
                seen += uri
                Box(modifier)
            }
        }
        setPulseContent {
            ProvidePulseImageLoader(loader) {
                CollectionScreen(
                    source = source,
                    kind = CollectionKind.ARTIST,
                    id = "artist-2",
                    title = "Asha Bhosle",
                    onBack = {},
                    onPlay = { _, _ -> },
                    initialCollection = initial,
                    initialTracks = listOf(track),
                )
            }
        }
        waitLoaded(3)
        assertEquals(listOf("Asha Bhosle"), source.lookupArtistPhotoCalls)
        assertEquals(listOf(photo, track.artwork).sorted(), seen.sorted())
    }

    @Test
    fun F20_collection_artistPhotoSkippedWhenArtworkPresent() {
        val track = fixtureTrack("a1", title = "Song", artwork = "https://cdn.example/track-cover.jpg")
        val source = FakeCrateSource().apply { lookupArtistPhotoResult = "https://cdn.example/should-not-use.jpg" }
        val initial = Collection(
            id = "artist-3",
            title = "Asha Bhosle",
            artwork = "https://c.saavncdn.com/artists/route-art.jpg",
            subtitle = "Artist",
            kind = CollectionKind.ARTIST,
        )
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ARTIST,
                id = "artist-3",
                title = "Asha Bhosle",
                onBack = {},
                onPlay = { _, _ -> },
                initialCollection = initial,
                initialTracks = listOf(track),
            )
        }
        waitLoaded(3)
        assertEquals(emptyList<String>(), source.lookupArtistPhotoCalls)
    }

    @Test
    fun F20_collection_likedHeroRendersOrangeHeartBlock() {
        val track = fixtureTrack("l1", title = "Liked Song")
        val source = FakeCrateSource().apply {
            collectionHook = { kind, id, title ->
                CrateCollection(fixtureCollection(id, title = title, kind = kind), listOf(track))
            }
        }
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "liked-crate",
                title = "Liked Songs",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        compose.onNodeWithTag("collection-hero-art").assertExists()
        compose.onNodeWithText("\u2665", useUnmergedTree = true).assertExists()
    }

    @Test
    fun F20_collection_headerActionSizesMatchInvariant() {
        val track = fixtureTrack("h1", title = "Header Song")
        val source = FakeCrateSource().apply {
            collectionHook = { kind, id, title ->
                CrateCollection(fixtureCollection(id, title = title, kind = kind), listOf(track))
            }
        }
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "header-crate",
                title = "Header Crate",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        fun size(tag: String): Pair<Float, Float> {
            val b = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            return (b.right - b.left).value to (b.bottom - b.top).value
        }
        assertEquals(180f to 180f, size("collection-hero-art"))
        assertEquals(42f to 42f, size("collection-like-all"))
        assertEquals(42f to 42f, size("collection-download-crate"))
        assertEquals(48f to 48f, size("collection-shuffle"))
        assertEquals(56f to 56f, size("collection-play"))
    }

    @Test
    fun F24_collection_activeRowSwapsArtworkForEqualizerBlockFromPlaybackState() {
        val t1 = fixtureTrack("t1", title = "Track One")
        val t2 = fixtureTrack("t2", title = "Track Two")
        val source = FakeCrateSource().apply {
            collectionHook = { kind, id, title ->
                CrateCollection(
                    collection = fixtureCollection(id, title = title, kind = kind),
                    tracks = listOf(t1, t2),
                )
            }
        }
        val controller = com.tsf.music.feature.core.RecordingController(
            com.tsf.music.core.model.PlaybackSnapshot(currentTrack = t2, isPlaying = true),
        )
        val env = FakePlaybackEnv(controller = controller, initialQueue = listOf(t1, t2))
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "active-crate",
                title = "Active Crate",
                onBack = {},
                onPlay = { _, _ -> },
                env = env,
            )
        }
        waitLoaded()
        compose.onNodeWithTag("track-eq-block", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithTag("track-eq-block", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithTag("track-artwork", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun F20_collection_topBarHeaderMetaAndListSpacingMatchShippedLayout() {
        val t1 = fixtureTrack("t1", title = "Track One")
        val t2 = fixtureTrack("t2", title = "Track Two")
        val source = FakeCrateSource().apply {
            collectionHook = { kind, id, title ->
                CrateCollection(
                    collection = fixtureCollection(id, title = title, subtitle = "Album", kind = kind),
                    tracks = listOf(t1, t2),
                )
            }
        }
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "layout-crate",
                title = "Layout Crate",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()

        // TS topBar MonoText: size 9.5, bold, letterSpacing 2, flex 1, textAlign center.
        val topBar = styleOf("ALBUM")
        assertEquals(TextAlign.Center, topBar.textAlign)
        assertEquals(9.5f, topBar.fontSize.value, 0.01f)
        assertEquals(2f, topBar.letterSpacing.value, 0.01f)

        // TS header meta: size 10, letterSpacing 1.
        val meta = styleOf("2 SONGS \u00B7 320 KBPS")
        assertEquals(10f, meta.fontSize.value, 0.01f)
        assertEquals(1f, meta.letterSpacing.value, 0.01f)

        // TS FlatList puts rows straight after headerCard's 8dp bottom padding.
        val fab = compose.onNodeWithTag("collection-play").getUnclippedBoundsInRoot()
        val firstRow = compose.onAllNodesWithTag("track-row")[0].getUnclippedBoundsInRoot()
        assertEquals(8f, (firstRow.top - fab.bottom).value, 0.5f)
    }

    @Test
    fun F20_collection_loadingStateMatchesShippedChrome() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val source = FakeCrateSource().apply {
            collectionGate = gate
            collectionHook = { kind, id, title ->
                CrateCollection(
                    collection = fixtureCollection(id, title = title, kind = kind),
                    tracks = listOf(fixtureTrack("t1", title = "Track One")),
                )
            }
        }
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "loading-crate",
                title = "Loading Crate",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        // TS loadingWrap: centered spinner + mono label, gap 12, paddingVertical 32.
        compose.onNodeWithTag("collection-loading").assertExists()
        val spinner = compose.onNodeWithTag("collection-loading-spinner").getUnclippedBoundsInRoot()
        assertEquals(36f, (spinner.right - spinner.left).value, 0.5f)
        assertEquals(36f, (spinner.bottom - spinner.top).value, 0.5f)
        val labelCopy = "PULLING THE RECORDS\u2026"
        compose.onNodeWithText(labelCopy).assertExists()
        val label = compose.onNodeWithText(labelCopy).getUnclippedBoundsInRoot()
        assertEquals(12f, (label.top - spinner.bottom).value, 0.5f)
        val labelStyle = styleOf(labelCopy)
        assertEquals(9.5f, labelStyle.fontSize.value, 0.01f)
        assertEquals(2f, labelStyle.letterSpacing.value, 0.01f)

        gate.complete(Unit)
        waitLoaded()
        compose.onNodeWithTag("collection-loading").assertDoesNotExist()
        compose.onNodeWithText("TRACK ONE").assertExists()
    }

    @Test
    fun F20_collection_failedStateMatchesShippedChrome() {
        val source = FakeCrateSource().apply {
            collectionError = IllegalStateException("offline")
        }
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "failed-crate",
                title = "Failed Crate",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        compose.onNodeWithTag("collection-failed").assertExists()
        val copy = "COULDNT LOAD THIS \u2014 CHECK YOUR CONNECTION"
        val cloud = compose.onNodeWithText("\u2601").getUnclippedBoundsInRoot()
        val message = compose.onNodeWithText(copy).getUnclippedBoundsInRoot()
        assertEquals(12f, (message.top - cloud.bottom).value, 0.5f)
        assertEquals(34f, styleOf("\u2601").fontSize.value, 0.01f)
        val messageStyle = styleOf(copy)
        assertEquals(TextAlign.Center, messageStyle.textAlign)
        assertEquals(10f, messageStyle.fontSize.value, 0.01f)
        assertEquals(1f, messageStyle.letterSpacing.value, 0.01f)
        // The in-lane retry affordance stays available after a failed load.
        compose.onNodeWithTag("collection-retry").assertExists()
    }

    @Test
    fun F20_collection_topAlbumsAndTimelineSectionSpacingMatchShippedLayout() {
        val track = fixtureTrack("a1", title = "Song", year = 1999)
        val album = fixtureCollection("alb-x", title = "Extra Album", subtitle = "Album")
        val source = FakeCrateSource().apply {
            collectionHook = { kind, id, title ->
                CrateCollection(
                    collection = fixtureCollection(id, title = title, subtitle = "Artist", kind = kind),
                    tracks = listOf(track),
                    albums = listOf(album),
                )
            }
        }
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ARTIST,
                id = "artist-layout",
                title = "Asha",
                onBack = {},
                onPlay = { _, _ -> },
            )
        }
        waitLoaded()
        // TS artistAlbumsWrap: marginTop 10, gap 8 between header and rail.
        val albumsHeader = compose.onNodeWithText("TOP ALBUMS").getUnclippedBoundsInRoot()
        val shelf = compose.onNodeWithTag("shelf-card").getUnclippedBoundsInRoot()
        assertEquals(8f, (shelf.top - albumsHeader.bottom).value, 0.5f)
        // TS timeline wrap starts 10dp below the albums wrap (no double gap).
        val timelineHeader = compose.onNodeWithText("TIMELINE").getUnclippedBoundsInRoot()
        assertEquals(10f, (timelineHeader.top - shelf.bottom).value, 0.5f)
    }

    @Test
    fun F24_collection_longPressOpensTrackMenuForPressedRowAndQueuesIt() {
        val t1 = fixtureTrack("t1", title = "Track One")
        val t2 = fixtureTrack("t2", title = "Track Two", artist = "Artist Two")
        val source = FakeCrateSource().apply {
            collectionHook = { kind, id, title ->
                CrateCollection(
                    collection = fixtureCollection(id, title = title, kind = kind),
                    tracks = listOf(t1, t2),
                )
            }
        }
        val env = FakePlaybackEnv(initialQueue = listOf(t1, t2))
        val toast = ToastController()
        setPulseContent {
            CollectionScreen(
                source = source,
                kind = CollectionKind.ALBUM,
                id = "menu-crate",
                title = "Menu Crate",
                onBack = {},
                onPlay = { _, _ -> },
                toast = toast,
                env = env,
            )
        }
        waitLoaded()
        compose.onNodeWithTag("track-menu").assertDoesNotExist()

        compose.onAllNodesWithTag("track-row")[1].performScrollTo().performTouchInput { longClick() }
        waitLoaded()

        compose.onNodeWithTag("track-menu").assertExists()
        compose.onNodeWithTag("track-menu-title").assertTextEquals("TRACK TWO")
        compose.onNodeWithTag("track-menu-artist").assertTextEquals("ARTIST TWO")

        compose.onNodeWithTag("track-menu-play-next").performScrollTo().performClick()
        waitLoaded()

        assertEquals(listOf(t2), env.playNextCalls)
        compose.onNodeWithTag("track-menu").assertDoesNotExist()
        assertEquals("Playing next: Track Two", toast.current?.message)
    }
}
