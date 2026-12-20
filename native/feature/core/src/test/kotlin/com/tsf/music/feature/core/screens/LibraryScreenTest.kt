package com.tsf.music.feature.core.screens

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import com.tsf.music.core.model.Collection
import com.tsf.music.core.model.Playlist
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.FakeLibrarySource
import com.tsf.music.feature.core.PulseComposeBase
import com.tsf.music.feature.core.contracts.LibraryData
import com.tsf.music.feature.core.contracts.SmartCrates
import com.tsf.music.feature.core.fixturePlaylist
import com.tsf.music.feature.core.fixtureTrack
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33], qualifiers = "w411dp-h1600dp")
class LibraryScreenTest : PulseComposeBase() {

    private fun clickTag(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        settle()
    }

    private fun waitLoaded(times: Int = 2) {
        repeat(times) { settle() }
    }

    @Test
    fun F19_library_chipsListGridSortPinnedHeroAndCallbacks() {
        val fav = fixtureTrack("fav", title = "Fav Song", artist = "Asha", album = "Album X")
        val rec = fixtureTrack("rec", title = "Recent Song", artist = "Ravi", album = "Album Y")
        val saved = fixtureTrack("saved", title = "Saved Song", artist = "Asha", album = "Album X")
        val pNew = fixturePlaylist(
            "p-new",
            name = "Zeta Crate",
            tracks = listOf(fav),
            createdAt = 300L,
            pinnedAt = 500L,
        )
        val pOld = fixturePlaylist("p-old", name = "Alpha Crate", createdAt = 100L)
        val pAi = fixturePlaylist(
            "p-ai",
            name = "Mindbeat Crate",
            tracks = listOf(fav),
            createdAt = 200L,
            aiGenerated = true,
        )
        val source = FakeLibrarySource().apply {
            data = LibraryData(
                playlists = listOf(pOld, pNew, pAi),
                favorites = listOf(fav),
                recents = listOf(rec),
                downloads = listOf(saved),
            )
        }
        val openedPlaylists = mutableListOf<String>()
        val openedLiked = mutableListOf<List<Track>>()
        val openedArtists = mutableListOf<String>()
        val openedAlbums = mutableListOf<Pair<String, List<Track>>>()
        var genreMapOpened = 0
        var premiumOpened = 0
        setPulseContent {
            LibraryScreen(
                source = source,
                onOpenPlaylist = { openedPlaylists += it },
                onOpenLiked = { openedLiked += it },
                onOpenArtist = { openedArtists += it },
                onOpenAlbum = { name, tracks -> openedAlbums += name to tracks },
                onOpenGenreMap = { genreMapOpened += 1 },
                onOpenPremium = { premiumOpened += 1 },
            )
        }
        waitLoaded()
        assertEquals(1, source.loadCalls)
        compose.onNodeWithTag("library-title").assertExists()
        listOf(
            "library-chip-playlists",
            "library-chip-artists",
            "library-chip-albums",
            "library-chip-crates",
            "library-chip-downloaded",
            "library-sort-toggle",
            "library-grid-toggle",
            "liked-hero",
            "library-list",
            "premium-banner",
            "genre-map-btn",
        ).forEach { tag -> compose.onNodeWithTag(tag).performScrollTo().assertExists() }
        compose.onNodeWithTag("library-grid").assertDoesNotExist()
        compose.onNodeWithText("RECENT").assertExists()
        compose.onNodeWithText("GRID").assertExists()
        compose.onNodeWithText("PINNED \u00B7 PLAYLIST \u00B7 1 SONGS").assertExists()
        compose.onNodeWithTag("library-playlist-p-new").assertExists()
        compose.onNodeWithTag("library-playlist-p-old").assertExists()
        compose.onNodeWithTag("library-playlist-p-ai").assertExists()
        compose.onNodeWithTag("library-playlist-menu-p-new").assertExists()

        clickTag("liked-hero")
        assertEquals(listOf(listOf(fav)), openedLiked)
        clickTag("library-playlist-p-new")
        assertEquals(listOf("p-new"), openedPlaylists)
        clickTag("genre-map-btn")
        assertEquals(1, genreMapOpened)
        clickTag("premium-banner")
        assertEquals(1, premiumOpened)

        // sort toggles RECENT <-> A-Z
        clickTag("library-sort-toggle")
        compose.onNodeWithText("A-Z").assertExists()
        clickTag("library-sort-toggle")
        compose.onNodeWithText("RECENT").assertExists()

        // artists chip lists unique artists from favorites+recents
        clickTag("library-chip-artists")
        compose.onNodeWithTag("liked-hero").assertDoesNotExist()
        compose.onNodeWithText("Asha").performScrollTo().performClick()
        settle()
        compose.onNodeWithText("Ravi").performScrollTo().performClick()
        settle()
        assertEquals(listOf("Asha", "Ravi"), openedArtists)

        // albums chip groups by album
        clickTag("library-chip-albums")
        compose.onNodeWithText("ALBUM \u00B7 ASHA").assertExists()
        compose.onNodeWithText("Album X").performScrollTo().performClick()
        settle()
        assertEquals(listOf("Album X" to listOf(fav)), openedAlbums)

        // downloads chip lists saved tracks and opens the local collection
        clickTag("library-chip-downloaded")
        compose.onNodeWithText("Saved Song").assertExists()
        compose.onNodeWithText("SONG \u00B7 ASHA").assertExists()
        compose.onNodeWithText("Saved Song").performScrollTo().performClick()
        settle()
        assertEquals(
            listOf("Album X" to listOf(fav), "Saved Song" to listOf(saved)),
            openedAlbums,
        )

        // grid toggle renders cover cells and opens a playlist
        clickTag("library-chip-playlists")
        clickTag("library-grid-toggle")
        compose.onNodeWithText("LIST").assertExists()
        compose.onNodeWithTag("library-list").assertDoesNotExist()
        compose.onNodeWithTag("library-grid").performScrollTo().assertExists()
        compose.onNodeWithTag("library-grid-cell-liked").performScrollTo().assertExists()
        val gridCellBounds = compose.onNodeWithTag("library-grid-cell-liked").getUnclippedBoundsInRoot()
        val gridCellWidth = (gridCellBounds.right - gridCellBounds.left).value
        assertEquals(182f, gridCellWidth, 0.01f) // floor((411 - 36 - 10) / 2)
        compose.onNodeWithTag("library-grid-cell-p-new").performScrollTo().performClick()
        settle()
        assertEquals(listOf("p-new", "p-new"), openedPlaylists)
        clickTag("library-grid-toggle")
        compose.onNodeWithText("GRID").assertExists()
        compose.onNodeWithTag("library-list").assertExists()
    }

    @Test
    fun F19_library_createRenameDeleteDialogsPersistAndReload() {
        val p1 = fixturePlaylist("p1", name = "Original Crate", tracks = listOf(fixtureTrack("t1")))
        val p2 = fixturePlaylist("p2", name = "Second Crate")
        val source = FakeLibrarySource().apply {
            data = LibraryData(playlists = listOf(p1, p2), favorites = emptyList())
        }
        setPulseContent {
            LibraryScreen(
                source = source,
                onOpenPlaylist = {},
                onOpenLiked = {},
                onOpenArtist = {},
                onOpenAlbum = { _, _ -> },
                onOpenGenreMap = {},
                onOpenPremium = {},
            )
        }
        waitLoaded()
        assertEquals(1, source.loadCalls)

        // create dialog save + cancel
        clickTag("library-add-btn")
        compose.onNodeWithTag("create-crate-modal").assertExists()
        compose.onNodeWithTag("create-crate-input").performTextInput("Road Trip")
        compose.onNodeWithTag("create-crate-save").performClick()
        waitLoaded()
        assertEquals(listOf("Road Trip"), source.created)
        assertEquals(2, source.loadCalls)
        compose.onNodeWithTag("create-crate-modal").assertDoesNotExist()

        clickTag("library-add-btn")
        compose.onNodeWithTag("create-crate-input").performTextInput("Discarded")
        compose.onNodeWithTag("create-crate-cancel").performClick()
        settle()
        compose.onNodeWithTag("create-crate-modal").assertDoesNotExist()
        assertEquals(listOf("Road Trip"), source.created)
        assertEquals(2, source.loadCalls)

        // rename dialog cancel keeps menu open, save writes + reloads
        clickTag("library-playlist-menu-p1")
        compose.onNodeWithTag("playlist-menu-p1").assertExists()
        compose.onNodeWithTag("playlist-menu-rename").performClick()
        settle()
        compose.onNodeWithTag("rename-crate-modal").assertExists()
        compose.onNodeWithTag("rename-crate-input").assertTextContains("Original Crate")
        compose.onNodeWithTag("rename-crate-cancel").performClick()
        settle()
        compose.onNodeWithTag("rename-crate-modal").assertDoesNotExist()
        compose.onNodeWithTag("playlist-menu-p1").assertExists()
        compose.onNodeWithTag("playlist-menu-rename").performClick()
        settle()
        compose.onNodeWithTag("rename-crate-input").performTextReplacement("Renamed Crate")
        compose.onNodeWithTag("rename-crate-save").performClick()
        waitLoaded()
        assertEquals(listOf("p1" to "Renamed Crate"), source.renamed)
        assertEquals(3, source.loadCalls)
        compose.onNodeWithTag("rename-crate-modal").assertDoesNotExist()
        compose.onNodeWithTag("playlist-menu-p1").assertDoesNotExist()

        // delete menu action writes + reloads
        clickTag("library-playlist-menu-p1")
        compose.onNodeWithTag("playlist-menu-p1").assertExists()
        compose.onNodeWithTag("playlist-menu-delete").performClick()
        waitLoaded()
        assertEquals(listOf("p1"), source.deleted)
        assertEquals(4, source.loadCalls)
        compose.onNodeWithTag("playlist-menu-p1").assertDoesNotExist()

        // long-press row opens the same crate menu, cancel closes it
        compose.onNodeWithTag("library-playlist-p2").performScrollTo().performTouchInput { longClick() }
        settle()
        compose.onNodeWithTag("playlist-menu-p2").assertExists()
        compose.onNodeWithTag("playlist-menu-cancel").performClick()
        settle()
        compose.onNodeWithTag("playlist-menu-p2").assertDoesNotExist()
    }

    @Test
    fun F19_library_crudFailuresToastHonestMessages() {
        val p1 = fixturePlaylist("p1", name = "Fragile Crate")
        val source = FakeLibrarySource().apply {
            data = LibraryData(playlists = listOf(p1))
            createError = IllegalStateException("disk full")
            renameError = IllegalStateException("disk full")
            deleteError = IllegalStateException("disk full")
        }
        setPulseContent {
            LibraryScreen(
                source = source,
                onOpenPlaylist = {},
                onOpenLiked = {},
                onOpenArtist = {},
                onOpenAlbum = { _, _ -> },
                onOpenGenreMap = {},
                onOpenPremium = {},
            )
        }
        waitLoaded()

        clickTag("library-add-btn")
        compose.onNodeWithTag("create-crate-input").performTextInput("Doomed Crate")
        compose.onNodeWithTag("create-crate-save").performClick()
        waitLoaded()
        compose.onNodeWithText("COULD NOT CREATE THE CRATE").assertExists()
        assertEquals(listOf("Doomed Crate"), source.created)

        clickTag("library-playlist-menu-p1")
        compose.onNodeWithTag("playlist-menu-rename").performClick()
        settle()
        compose.onNodeWithTag("rename-crate-input").performTextReplacement("Doomed Rename")
        compose.onNodeWithTag("rename-crate-save").performClick()
        waitLoaded()
        compose.onNodeWithText("COULD NOT RENAME THE CRATE").assertExists()
        assertEquals(listOf("p1" to "Doomed Rename"), source.renamed)

        clickTag("library-playlist-menu-p1")
        compose.onNodeWithTag("playlist-menu-delete").performClick()
        waitLoaded()
        compose.onNodeWithText("COULD NOT DELETE THE CRATE").assertExists()
        assertEquals(listOf("p1"), source.deleted)
    }

    @Test
    fun F19_library_smartCratesReloadOnChipTapAndHonestUnavailableState() {
        val heavy1 = fixtureTrack("h1", title = "Heavy One")
        val heavy2 = fixtureTrack("h2", title = "Heavy Two")
        val forgotten = fixtureTrack("f1", title = "Forgotten One")
        val source = FakeLibrarySource().apply {
            data = LibraryData()
            smartCratesHook = {
                SmartCrates(
                    heavyRotation = listOf(heavy1),
                    forgottenGems = listOf(forgotten),
                    graveyard = emptyList(),
                )
            }
        }
        setPulseContent {
            LibraryScreen(
                source = source,
                onOpenPlaylist = {},
                onOpenLiked = {},
                onOpenArtist = {},
                onOpenAlbum = { _, _ -> },
                onOpenGenreMap = {},
                onOpenPremium = {},
            )
        }
        waitLoaded()
        assertEquals(0, source.smartCratesCalls)

        clickTag("library-chip-crates")
        waitLoaded()
        assertEquals(1, source.smartCratesCalls) // one chip tap resolves exactly once
        compose.onNodeWithText("Heavy Rotation").assertExists()
        compose.onNodeWithText("Forgotten Gems").assertExists()
        compose.onNodeWithText("The Graveyard").assertExists()
        compose.onAllNodesWithText("SMART CRATE \u00B7 1 SONGS").assertCountEquals(2)
        compose.onNodeWithText("SMART CRATE \u00B7 EMPTY RIGHT NOW").assertExists()

        // re-tap re-resolves through the source and reflects fresh rows
        val before = source.smartCratesCalls
        source.smartCratesHook = {
            SmartCrates(
                heavyRotation = listOf(heavy2, heavy1),
                forgottenGems = listOf(forgotten),
                graveyard = emptyList(),
            )
        }
        clickTag("library-chip-crates")
        waitLoaded()
        assertEquals(before + 1, source.smartCratesCalls)
        compose.onNodeWithText("SMART CRATE \u00B7 2 SONGS").assertExists()

        // tapping an empty smart crate tells the truth
        compose.onNodeWithText("The Graveyard").performScrollTo().performClick()
        settle()
        compose.onNodeWithText(
            "THE GRAVEYARD IS EMPTY \u2014 KEEP LISTENING AND IT FILLS ITSELF",
        ).assertExists()

        // provider failure shows unavailable row only while failed
        source.smartCratesHook = { throw IllegalStateException("ledger locked") }
        clickTag("library-chip-crates")
        waitLoaded()
        compose.onNodeWithText("Crates unavailable right now").assertExists()
        compose.onNodeWithText(
            "THE LEDGER DID NOT OPEN \u00B7 SELECT CRATES AGAIN TO RETRY",
        ).assertExists()
        compose.onNodeWithText("Heavy Rotation").assertDoesNotExist()

        source.smartCratesHook = {
            SmartCrates(heavyRotation = listOf(heavy1), forgottenGems = listOf(forgotten))
        }
        clickTag("library-chip-crates")
        waitLoaded()
        compose.onNodeWithText("Crates unavailable right now").assertDoesNotExist()
        compose.onNodeWithText("Heavy Rotation").assertExists()
    }

    @Test
    fun F19_library_emptyPromptOnlyWhenNoPlaylistsExist() {
        val source = FakeLibrarySource().apply {
            data = LibraryData(
                playlists = listOf(fixturePlaylist("only", name = "Only Crate")),
                favorites = emptyList(),
            )
        }
        setPulseContent {
            LibraryScreen(
                source = source,
                onOpenPlaylist = {},
                onOpenLiked = {},
                onOpenArtist = {},
                onOpenAlbum = { _, _ -> },
                onOpenGenreMap = {},
                onOpenPremium = {},
            )
        }
        waitLoaded()
        compose.onNodeWithTag("library-playlist-only").assertExists()
        compose.onNodeWithTag("library-empty").assertDoesNotExist()
        compose.onNodeWithText("OPEN YOUR FIRST CRATE").assertDoesNotExist()
    }

    @Test
    fun F19_library_loadErrorRetryAndEmptyStateCreate() {
        val source = FakeLibrarySource().apply {
            loadError = IllegalStateException("offline")
        }
        setPulseContent {
            LibraryScreen(
                source = source,
                onOpenPlaylist = {},
                onOpenLiked = {},
                onOpenArtist = {},
                onOpenAlbum = { _, _ -> },
                onOpenGenreMap = {},
                onOpenPremium = {},
            )
        }
        waitLoaded()
        compose.onNodeWithTag("library-error").assertExists()
        compose.onNodeWithText("COULD NOT LOAD YOUR CRATES").assertExists()
        compose.onNodeWithTag("library-retry").assertExists()
        assertEquals(1, source.loadCalls)

        compose.runOnIdle { source.loadError = null }
        compose.onNodeWithTag("library-retry").performClick()
        waitLoaded()
        assertEquals(2, source.loadCalls)
        compose.onNodeWithTag("library-error").assertDoesNotExist()
        compose.onNodeWithTag("liked-hero").assertExists()
        compose.onNodeWithTag("library-empty").assertExists()
        compose.onNodeWithText("OPEN YOUR FIRST CRATE").assertExists()

        compose.onNodeWithTag("library-empty-create").performClick()
        settle()
        compose.onNodeWithTag("create-crate-modal").assertExists()
        compose.onNodeWithTag("create-crate-input").performTextInput("First Crate")
        compose.onNodeWithTag("create-crate-save").performClick()
        waitLoaded()
        assertEquals(listOf("First Crate"), source.created)
        assertEquals(3, source.loadCalls) // initial load + retry + reload after create
    }
}
