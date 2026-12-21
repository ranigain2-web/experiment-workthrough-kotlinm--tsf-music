package com.tsf.music.feature.core.screens

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpRect
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.FakeLibrarySource
import com.tsf.music.feature.core.PulseComposeBase
import com.tsf.music.feature.core.contracts.LibraryData
import com.tsf.music.feature.core.contracts.SmartCrates
import com.tsf.music.feature.core.fixturePlaylist
import com.tsf.music.feature.core.fixtureTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    private fun longPressTag(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performTouchInput { longClick() }
        settle()
    }

    private fun waitLoaded(times: Int = 2) {
        repeat(times) { settle() }
    }

    private fun styleOf(text: String) = layoutOf(text).layoutInput.style

    private fun layoutOf(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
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
        var statsOpened = 0
        setPulseContent {
            LibraryScreen(
                source = source,
                onOpenPlaylist = { openedPlaylists += it },
                onOpenLiked = { openedLiked += it },
                onOpenArtist = { openedArtists += it },
                onOpenAlbum = { name, tracks -> openedAlbums += name to tracks },
                onOpenGenreMap = { genreMapOpened += 1 },
                onOpenPremium = { premiumOpened += 1 },
                onOpenStats = { statsOpened += 1 },
            )
        }
        waitLoaded()
        assertEquals(1, source.loadCalls)
        compose.onNodeWithTag("library-title").assertExists()
        compose.onNodeWithText("THE CRATES").assertExists()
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
        compose.onNodeWithContentDescription("Switch to grid view").assertExists()
        compose.onNodeWithText("PINNED \u00B7 PLAYLIST \u00B7 1 SONGS").assertExists()
        compose.onNodeWithTag("library-playlist-p-new").assertExists()
        compose.onNodeWithTag("library-playlist-p-old").assertExists()
        compose.onNodeWithTag("library-playlist-p-ai").assertExists()
        compose.onNodeWithTag("library-playlist-menu-p-new").assertDoesNotExist()
        compose.onNodeWithText("ZETA CRATE").assertExists()
        compose.onNodeWithText("ALPHA CRATE").assertExists()
        compose.onNodeWithText("MINDBEAT \u00B7 1 SONGS").assertExists()
        // List kind tiles: liked heart, stats pulse, AI sparkles.
        compose.onNodeWithText("\u2665").assertExists()
        compose.onNodeWithText("\u223F").assertExists()
        compose.onNodeWithText("\u2726").assertExists()

        clickTag("liked-hero")
        assertEquals(listOf(listOf(fav)), openedLiked)
        clickTag("library-playlist-p-new")
        assertEquals(listOf("p-new"), openedPlaylists)
        compose.onNodeWithText("YOUR SOUND").performScrollTo().performClick()
        settle()
        assertEquals(1, statsOpened)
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
        compose.onNodeWithText("ASHA").performScrollTo().performClick()
        settle()
        compose.onNodeWithText("RAVI").performScrollTo().performClick()
        settle()
        assertEquals(listOf("Asha", "Ravi"), openedArtists)

        // albums chip groups by album
        clickTag("library-chip-albums")
        compose.onNodeWithText("ALBUM \u00B7 ASHA").assertExists()
        compose.onNodeWithText("ALBUM X").performScrollTo().performClick()
        settle()
        assertEquals(listOf("Album X" to listOf(fav)), openedAlbums)

        // downloads chip lists saved tracks and opens the local collection
        clickTag("library-chip-downloaded")
        compose.onNodeWithText("SAVED SONG").assertExists()
        compose.onNodeWithText("SONG \u00B7 ASHA").assertExists()
        compose.onNodeWithText("SAVED SONG").performScrollTo().performClick()
        settle()
        assertEquals(
            listOf("Album X" to listOf(fav), "Saved Song" to listOf(saved)),
            openedAlbums,
        )

        // grid toggle renders cover cells and opens a playlist
        clickTag("library-chip-playlists")
        clickTag("library-grid-toggle")
        compose.onNodeWithContentDescription("Switch to list view").assertExists()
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
        compose.onNodeWithContentDescription("Switch to grid view").assertExists()
        compose.onNodeWithTag("library-list").assertExists()
    }

    @Test
    fun F19_library_chromeMetricsMatchShippedEditorialLayout() {
        val fav = fixtureTrack("fav", title = "Fav Song", artist = "Asha", album = "Album X")
        val p1 = fixturePlaylist("p1", name = "Alpha Crate", createdAt = 100L)
        val pAi = fixturePlaylist("p-ai", name = "Mindbeat Crate", tracks = listOf(fav), aiGenerated = true)
        val source = FakeLibrarySource().apply {
            data = LibraryData(playlists = listOf(p1, pAi), favorites = listOf(fav))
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

        // Masthead: OutlineText 34/36/-0.2, uppercase, add button 38×38.
        val titleStyle = styleOf("THE CRATES")
        assertEquals(34f, titleStyle.fontSize.value, 0.01f)
        assertEquals(36f, titleStyle.lineHeight.value, 0.01f)
        assertEquals(-0.2f, titleStyle.letterSpacing.value, 0.01f)
        val addBounds = compose.onNodeWithTag("library-add-btn").getUnclippedBoundsInRoot()
        assertEquals(38f, (addBounds.right - addBounds.left).value, 0.01f)
        assertEquals(38f, (addBounds.bottom - addBounds.top).value, 0.01f)
        compose.onNodeWithTag("library-add-btn").assertTextContains("+")

        // Chips: 10.5 bold letterSpacing 0.8, active ink / idle ink60, 8dp gap, 18dp gutter.
        val activeChip = styleOf("PLAYLISTS")
        assertEquals(10.5f, activeChip.fontSize.value, 0.01f)
        assertEquals(0.8f, activeChip.letterSpacing.value, 0.01f)
        assertEquals(FontWeight.Bold, activeChip.fontWeight)
        assertEquals(PulseColors.ink, activeChip.color)
        assertEquals(PulseColors.ink60, styleOf("ARTISTS").color)
        val chip0 = compose.onNodeWithTag("library-chip-playlists").getUnclippedBoundsInRoot()
        val chip1 = compose.onNodeWithTag("library-chip-artists").getUnclippedBoundsInRoot()
        assertEquals(18f, chip0.left.value, 0.01f)
        assertEquals(8f, (chip1.left - chip0.right).value, 0.01f)
        compose.onNodeWithText("THE GENRE MAP").assertExists()

        // Sort row: 10 bold ink60 letterSpacing 1 + 17sp grid icon toggle.
        val sortStyle = styleOf("RECENT")
        assertEquals(10f, sortStyle.fontSize.value, 0.01f)
        assertEquals(1f, sortStyle.letterSpacing.value, 0.01f)
        assertEquals(FontWeight.Bold, sortStyle.fontWeight)
        assertEquals(PulseColors.ink60, sortStyle.color)
        compose.onNodeWithContentDescription("Switch to grid view").assertExists()

        // Liked hero: 18dp gutter, 118 min height, 30/29 display title.
        val heroBounds = compose.onNodeWithTag("liked-hero").getUnclippedBoundsInRoot()
        assertEquals(18f, heroBounds.left.value, 0.01f)
        assertEquals(375f, (heroBounds.right - heroBounds.left).value, 0.01f)
        val heroTitle = styleOf("LIKED\nSONGS")
        assertEquals(30f, heroTitle.fontSize.value, 0.01f)
        assertEquals(29f, heroTitle.lineHeight.value, 0.01f)

        // Index row: 70dp min height, mono index left, uppercase 13.5/0.2 bold title, 9.5 meta.
        val rowBounds = compose.onNodeWithTag("library-playlist-p1").getUnclippedBoundsInRoot()
        assertTrue((rowBounds.bottom - rowBounds.top).value >= 70f)
        val rowTitle = styleOf("ALPHA CRATE")
        assertEquals(13.5f, rowTitle.fontSize.value, 0.01f)
        assertEquals(0.2f, rowTitle.letterSpacing.value, 0.01f)
        assertEquals(FontWeight.Bold, rowTitle.fontWeight)
        val rowMeta = styleOf("PLAYLIST \u00B7 0 SONGS")
        assertEquals(9.5f, rowMeta.fontSize.value, 0.01f)
        assertEquals(PulseColors.ink40, rowMeta.color)
        compose.onNodeWithText("03").assertExists() // Liked(01), Sound(02), p1(03)
        compose.onAllNodesWithText("\u203A").assertCountEquals(4)

        // Premium banner: display 15 title, 10 bold acid button, centered 9/1.4 colophon.
        val premiumTitle = styleOf("TSF PREMIUM")
        assertEquals(15f, premiumTitle.fontSize.value, 0.01f)
        val premiumBtn = styleOf("TRY 1 MONTH FREE")
        assertEquals(10f, premiumBtn.fontSize.value, 0.01f)
        assertEquals(1f, premiumBtn.letterSpacing.value, 0.01f)
        assertEquals(FontWeight.Bold, premiumBtn.fontWeight)
        assertEquals(PulseColors.acid, premiumBtn.color)
        val version = styleOf("PULSE EDITION \u00B7 VERSION 6.0.0")
        assertEquals(9f, version.fontSize.value, 0.01f)
        assertEquals(1.4f, version.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.ink40, version.color)
        assertEquals(TextAlign.Center, layoutOf("PULSE EDITION \u00B7 VERSION 6.0.0").layoutInput.style.textAlign)

        // Create dialog: uppercase 17 display title, 44dp input, CANCEL then CREATE.
        clickTag("library-add-btn")
        compose.onNodeWithTag("create-crate-modal").assertExists()
        val dialogTitle = styleOf("NEW CRATE")
        assertEquals(17f, dialogTitle.fontSize.value, 0.01f)
        val inputBounds = compose.onNodeWithTag("create-crate-input").getUnclippedBoundsInRoot()
        assertEquals(44f, (inputBounds.bottom - inputBounds.top).value, 0.01f)
        val cancelBounds = compose.onNodeWithTag("create-crate-cancel").getUnclippedBoundsInRoot()
        val saveBounds = compose.onNodeWithTag("create-crate-save").getUnclippedBoundsInRoot()
        assertTrue(cancelBounds.left < saveBounds.left)
        assertEquals(
            (cancelBounds.right - cancelBounds.left).value,
            (saveBounds.right - saveBounds.left).value,
            1f,
        )
        compose.onNodeWithTag("create-crate-cancel").performClick()
        settle()
        compose.onNodeWithTag("create-crate-modal").assertDoesNotExist()

        // Long-press sheet: anchored bottom 24 / sides 16, ordered action copy.
        longPressTag("library-playlist-p1")
        val sheetBounds = compose.onNodeWithTag("playlist-menu-p1").getUnclippedBoundsInRoot()
        assertEquals(16f, sheetBounds.left.value, 0.01f)
        assertEquals(1576f, sheetBounds.bottom.value, 1f)
        compose.onNodeWithTag("playlist-menu-rename").assertExists()
        compose.onNodeWithTag("playlist-menu-delete").assertExists()
        compose.onNodeWithTag("playlist-menu-cancel").assertExists()
        val deleteStyle = styleOf("DELETE CRATE")
        assertEquals(10.5f, deleteStyle.fontSize.value, 0.01f)
        assertEquals(PulseColors.orangeDeep, deleteStyle.color)
        compose.onNodeWithTag("playlist-menu-cancel").performClick()
        settle()

        // Grid: full-bleed 182dp cover (no inner padding), 12.5/0.2 title, kind tiles.
        clickTag("library-grid-toggle")
        compose.onNodeWithTag("library-grid").performScrollTo().assertExists()
        val artBounds = compose.onNodeWithTag("library-grid-art-p1", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        assertEquals(182f, (artBounds.right - artBounds.left).value, 0.01f)
        assertEquals(182f, (artBounds.bottom - artBounds.top).value, 0.01f)
        val gridTitle = styleOf("ALPHA CRATE")
        assertEquals(12.5f, gridTitle.fontSize.value, 0.01f)
        assertEquals(0.2f, gridTitle.letterSpacing.value, 0.01f)
        assertEquals(FontWeight.Bold, gridTitle.fontWeight)
        compose.onNodeWithText("\u2665").assertExists()
        compose.onNodeWithText("\u223F").assertExists()
        compose.onNodeWithText("\u2726").assertExists()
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
        compose.onNodeWithText("NEW CRATE").assertExists()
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
        longPressTag("library-playlist-p1")
        compose.onNodeWithTag("playlist-menu-p1").assertExists()
        compose.onNodeWithTag("playlist-menu-rename").performClick()
        settle()
        compose.onNodeWithTag("rename-crate-modal").assertExists()
        compose.onNodeWithText("RENAME CRATE").assertExists()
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
        longPressTag("library-playlist-p1")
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

        longPressTag("library-playlist-p1")
        compose.onNodeWithTag("playlist-menu-rename").performClick()
        settle()
        compose.onNodeWithTag("rename-crate-input").performTextReplacement("Doomed Rename")
        compose.onNodeWithTag("rename-crate-save").performClick()
        waitLoaded()
        compose.onNodeWithText("COULD NOT RENAME THE CRATE").assertExists()
        assertEquals(listOf("p1" to "Doomed Rename"), source.renamed)

        longPressTag("library-playlist-p1")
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
        val rescue1 = fixtureTrack("r1", title = "Rescued One")
        val rescue2 = fixtureTrack("r2", title = "Rescued Two")
        val source = FakeLibrarySource().apply {
            data = LibraryData()
            smartCratesHook = {
                SmartCrates(
                    heavyRotation = listOf(heavy1),
                    forgottenGems = listOf(forgotten),
                    graveyard = emptyList(),
                    recentlyRescued = listOf(rescue1, rescue2),
                )
            }
        }
        val openedCollections = mutableListOf<Pair<String, List<Track>>>()
        setPulseContent {
            LibraryScreen(
                source = source,
                onOpenPlaylist = {},
                onOpenLiked = {},
                onOpenArtist = {},
                onOpenAlbum = { title, tracks -> openedCollections += title to tracks },
                onOpenGenreMap = {},
                onOpenPremium = {},
            )
        }
        waitLoaded()
        assertEquals(1, source.smartCratesCalls) // boot resolve (count badges)

        clickTag("library-chip-crates")
        waitLoaded()
        assertEquals(2, source.smartCratesCalls) // one chip visit resolves exactly once
        compose.onNodeWithText("HEAVY ROTATION").assertExists()
        compose.onNodeWithText("FORGOTTEN GEMS").assertExists()
        compose.onNodeWithText("THE GRAVEYARD").assertExists()
        compose.onNodeWithText("RECENTLY RESCUED").assertExists()
        compose.onAllNodesWithText("SMART CRATE \u00B7 1 SONGS").assertCountEquals(2)
        compose.onNodeWithText("SMART CRATE \u00B7 2 SONGS").assertExists()
        compose.onNodeWithText("SMART CRATE \u00B7 EMPTY RIGHT NOW").assertExists()
        compose.onNodeWithText("\u2668").assertExists()
        compose.onNodeWithText("\u25C7").assertExists()
        compose.onNodeWithText("\u2620").assertExists()
        compose.onNodeWithText("\u25CE").assertExists()

        // A populated crate opens its collected tracks (never a dead row).
        compose.onNodeWithText("HEAVY ROTATION").performScrollTo().performClick()
        settle()
        assertEquals(listOf("Heavy Rotation" to listOf(heavy1)), openedCollections)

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
        compose.onAllNodesWithText("SMART CRATE \u00B7 EMPTY RIGHT NOW").assertCountEquals(2)

        // tapping an empty smart crate tells the truth
        compose.onNodeWithText("THE GRAVEYARD").performScrollTo().performClick()
        settle()
        compose.onNodeWithText(
            "THE GRAVEYARD IS EMPTY \u2014 KEEP LISTENING AND IT FILLS ITSELF",
        ).assertExists()

        // provider failure shows unavailable row only while failed
        source.smartCratesHook = { throw IllegalStateException("ledger locked") }
        clickTag("library-chip-crates")
        waitLoaded()
        compose.onNodeWithText("CRATES UNAVAILABLE RIGHT NOW").assertExists()
        compose.onNodeWithText(
            "THE LEDGER DID NOT OPEN \u00B7 SELECT CRATES AGAIN TO RETRY",
        ).assertExists()
        compose.onNodeWithText("HEAVY ROTATION").assertDoesNotExist()
        // The unavailable row is itself an empty crate row in the shipped source.
        compose.onNodeWithText("CRATES UNAVAILABLE RIGHT NOW").performScrollTo().performClick()
        settle()
        compose.onNodeWithText(
            "CRATES UNAVAILABLE RIGHT NOW IS EMPTY \u2014 KEEP LISTENING AND IT FILLS ITSELF",
        ).assertExists()

        source.smartCratesHook = {
            SmartCrates(heavyRotation = listOf(heavy1), forgottenGems = listOf(forgotten))
        }
        clickTag("library-chip-crates")
        waitLoaded()
        compose.onNodeWithText("CRATES UNAVAILABLE RIGHT NOW").assertDoesNotExist()
        compose.onNodeWithText("HEAVY ROTATION").assertExists()
    }

    @Test
    fun F19_library_emptyStatesAndListRowKindsMatchShippedCopy() {
        val source = FakeLibrarySource().apply { data = LibraryData() }
        var statsOpened = 0
        setPulseContent {
            LibraryScreen(
                source = source,
                onOpenPlaylist = {},
                onOpenLiked = {},
                onOpenArtist = {},
                onOpenAlbum = { _, _ -> },
                onOpenGenreMap = {},
                onOpenPremium = {},
                onOpenStats = { statsOpened += 1 },
            )
        }
        waitLoaded()
        compose.onNodeWithTag("library-empty").assertExists()
        compose.onNodeWithText("OPEN YOUR FIRST CRATE").assertExists()
        compose.onNodeWithText("IT'S EASY \u2014 WE'LL HELP YOU").assertExists()
        compose.onNodeWithTag("library-empty-create").assertExists()
        val emptyTitle = styleOf("OPEN YOUR FIRST CRATE")
        assertEquals(17f, emptyTitle.fontSize.value, 0.01f)

        compose.onNodeWithText("YOUR SOUND").performScrollTo().performClick()
        settle()
        assertEquals(1, statsOpened)

        clickTag("library-chip-artists")
        compose.onNodeWithTag("library-empty-state").assertExists()
        compose.onNodeWithText("NO ARTISTS YET").assertExists()
        compose.onNodeWithText("SONGS YOU PLAY WILL SHOW ARTISTS HERE").assertExists()
        compose.onNodeWithText("\u25A4").assertExists()
        val emptyBody = styleOf("SONGS YOU PLAY WILL SHOW ARTISTS HERE")
        assertEquals(10f, emptyBody.fontSize.value, 0.01f)
        assertEquals(PulseColors.ink60, emptyBody.color)

        clickTag("library-chip-albums")
        compose.onNodeWithText("NO ALBUMS YET").assertExists()
        compose.onNodeWithText("MUSIC YOU PLAY WILL COLLECT HERE").assertExists()

        clickTag("library-chip-downloaded")
        compose.onNodeWithText("NO DOWNLOADS").assertExists()
        compose.onNodeWithText("SAVE FROM THE PLAYER FOR OFFLINE LISTENING").assertExists()
        compose.onNodeWithText("\u2913").assertExists()

        clickTag("library-chip-playlists")
        compose.onNodeWithTag("library-empty").assertExists()
    }

    @Test
    fun F19_library_albumProviderIdRoutesToAlbumCallback() {
        val albumTrack = fixtureTrack(
            "a1",
            title = "Song",
            artist = "Asha",
            album = "Album 9",
            albumId = "alb-9",
        )
        val localAlbum = fixtureTrack(
            "a2",
            title = "Local",
            artist = "Ravi",
            album = "Local Album",
        )
        val source = FakeLibrarySource().apply {
            data = LibraryData(favorites = listOf(albumTrack, localAlbum))
        }
        val byId = mutableListOf<Triple<String, String, List<Track>>>()
        val local = mutableListOf<Pair<String, List<Track>>>()
        setPulseContent {
            LibraryScreen(
                source = source,
                onOpenPlaylist = {},
                onOpenLiked = {},
                onOpenArtist = {},
                onOpenAlbum = { title, tracks -> local += title to tracks },
                onOpenGenreMap = {},
                onOpenPremium = {},
                onOpenAlbumById = { id, title, tracks -> byId += Triple(id, title, tracks) },
            )
        }
        waitLoaded()
        clickTag("library-chip-albums")
        compose.onNodeWithText("ALBUM 9").performScrollTo().performClick()
        settle()
        assertEquals(listOf(Triple("alb-9", "Album 9", listOf(albumTrack))), byId)
        assertTrue(local.isEmpty())
        compose.onNodeWithText("LOCAL ALBUM").performScrollTo().performClick()
        settle()
        assertEquals(listOf("Local Album" to listOf(localAlbum)), local)
        assertEquals(1, byId.size)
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

    /**
     * #94 — the zero-crate CTA is a normal-flow block below the list (TS
     * `emptyOverlay` is a sibling after the FlatList, `position` unset), never
     * an absolute overlay: on a 360x640dp phone it must not sit on top of the
     * Liked Songs / Your Sound rows nor intercept their taps.
     */
    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun F19_library_emptyCrateCtaStaysInFlowAndNeverStealsRowTaps() {
        val source = FakeLibrarySource().apply { data = LibraryData() }
        var likedOpened = 0
        var statsOpened = 0
        setPulseContent {
            LibraryScreen(
                source = source,
                onOpenPlaylist = {},
                onOpenLiked = { likedOpened += 1 },
                onOpenArtist = {},
                onOpenAlbum = { _, _ -> },
                onOpenGenreMap = {},
                onOpenPremium = {},
                onOpenStats = { statsOpened += 1 },
            )
        }
        waitLoaded()

        val rows = compose.onAllNodesWithTag("library-item")
        rows.assertCountEquals(2)
        val liked = rows[0].getUnclippedBoundsInRoot()
        val stats = rows[1].getUnclippedBoundsInRoot()
        val empty = compose.onNodeWithTag("library-empty").getUnclippedBoundsInRoot()
        val create = compose.onNodeWithTag("library-empty-create").getUnclippedBoundsInRoot()

        assertTrue(
            "empty CTA (${empty.top}) must start below the Liked Songs row (${liked.bottom})",
            empty.top >= liked.bottom,
        )
        assertTrue(
            "empty CTA (${empty.top}) must start below the Your Sound row (${stats.bottom})",
            empty.top >= stats.bottom,
        )
        fun DpRect.covers(x: Float, y: Float): Boolean =
            x >= left.value && x <= right.value && y >= top.value && y <= bottom.value
        listOf("Liked Songs" to liked, "Your Sound" to stats).forEach { (label, row) ->
            val centerX = (row.left.value + row.right.value) / 2f
            val centerY = (row.top.value + row.bottom.value) / 2f
            assertFalse("$label center ($centerX,$centerY) is covered by library-empty", empty.covers(centerX, centerY))
            assertFalse("$label center ($centerX,$centerY) is covered by library-empty-create", create.covers(centerX, centerY))
        }

        rows[0].performClick()
        settle()
        assertEquals("Liked Songs tap must reach the row", 1, likedOpened)
        assertEquals(0, statsOpened)
        compose.onNodeWithTag("create-crate-modal").assertDoesNotExist()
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

    /**
     * TS modals nest a Pressable dialog/sheet inside the backdrop Pressable
     * and call `e.stopPropagation()`, so taps inside the panel never dismiss
     * it while taps on the backdrop do. Compose must consume panel taps
     * before the backdrop's clickable sees them.
     */
    @Test
    fun F19_library_dialogAndSheetConsumeInsideTapsAndBackdropDismisses() {
        val p1 = fixturePlaylist("p1", name = "Contained Crate")
        val source = FakeLibrarySource().apply { data = LibraryData(playlists = listOf(p1)) }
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
        compose.onNodeWithTag("create-crate-modal").assertExists()
        compose.onNodeWithTag("create-crate-modal").performTouchInput { click(Offset(12f, 12f)) }
        settle()
        compose.onNodeWithTag("create-crate-modal").assertExists()
        compose.onNodeWithTag("create-crate-modal-overlay").performTouchInput { click(Offset(4f, 4f)) }
        settle()
        compose.onNodeWithTag("create-crate-modal").assertDoesNotExist()

        longPressTag("library-playlist-p1")
        compose.onNodeWithTag("playlist-menu-p1").assertExists()
        compose.onNodeWithTag("playlist-menu-p1").performTouchInput { click(Offset(12f, 12f)) }
        settle()
        compose.onNodeWithTag("playlist-menu-p1").assertExists()
        compose.onNodeWithTag("playlist-menu-p1-overlay").performTouchInput { click(Offset(4f, 4f)) }
        settle()
        compose.onNodeWithTag("playlist-menu-p1").assertDoesNotExist()
    }

    /**
     * TS `onRename` always closes the dialog and clears `menuFor` (and
     * reloads) even when the trimmed name is empty; only the write/toast is
     * skipped.
     */
    @Test
    fun F19_library_blankRenameClosesDialogAndSheetWithoutWriting() {
        val p1 = fixturePlaylist("p1", name = "Keep Name")
        val source = FakeLibrarySource().apply { data = LibraryData(playlists = listOf(p1)) }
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

        longPressTag("library-playlist-p1")
        compose.onNodeWithTag("playlist-menu-rename").performClick()
        settle()
        compose.onNodeWithTag("rename-crate-input").performTextReplacement("   ")
        compose.onNodeWithTag("rename-crate-save").performClick()
        waitLoaded()
        assertTrue(source.renamed.isEmpty())
        compose.onNodeWithTag("rename-crate-modal").assertDoesNotExist()
        compose.onNodeWithTag("playlist-menu-p1").assertDoesNotExist()
        assertEquals(2, source.loadCalls)
        compose.onNodeWithText("KEEP NAME").assertExists()
    }

    /** TS `TextInput` wires `onSubmitEditing` for both create and rename. */
    @Test
    fun F19_library_imeDoneSubmitsCreateAndRename() {
        val p1 = fixturePlaylist("p1", name = "Before Ime")
        val source = FakeLibrarySource().apply { data = LibraryData(playlists = listOf(p1)) }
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
        compose.onNodeWithTag("create-crate-input").performTextInput("Ime Crate")
        compose.onNodeWithTag("create-crate-input").performImeAction()
        waitLoaded()
        assertEquals(listOf("Ime Crate"), source.created)
        compose.onNodeWithTag("create-crate-modal").assertDoesNotExist()

        longPressTag("library-playlist-p1")
        compose.onNodeWithTag("playlist-menu-rename").performClick()
        settle()
        compose.onNodeWithTag("rename-crate-input").performTextReplacement("After Ime")
        compose.onNodeWithTag("rename-crate-input").performImeAction()
        waitLoaded()
        assertEquals(listOf("p1" to "After Ime"), source.renamed)
        compose.onNodeWithTag("rename-crate-modal").assertDoesNotExist()
        compose.onNodeWithTag("playlist-menu-p1").assertDoesNotExist()
    }

    @Test
    fun F19_library_colophonRendersInjectedAppVersion() {
        val source = FakeLibrarySource().apply { data = LibraryData() }
        setPulseContent {
            LibraryScreen(
                source = source,
                onOpenPlaylist = {},
                onOpenLiked = {},
                onOpenArtist = {},
                onOpenAlbum = { _, _ -> },
                onOpenGenreMap = {},
                onOpenPremium = {},
                appVersion = "9.9.9",
            )
        }
        waitLoaded()
        compose.onNodeWithText("PULSE EDITION \u00B7 VERSION 9.9.9").assertExists()
    }

    @Test
    fun F19_libraryGlyphsCoverShippedIconsDistinctly() {
        val icons = listOf(
            "map-outline",
            "swap-vertical",
            "grid",
            "list",
            "chevron-forward",
            "heart",
            "pulse",
            "sparkles",
            "flame",
            "diamond-outline",
            "skull-outline",
            "help-buoy-outline",
            "albums-outline",
            "arrow-down-circle-outline",
            "pencil-outline",
            "trash-outline",
            "close",
            "play",
            "add",
        )
        val glyphs = icons.map { libraryGlyph(it) }
        assertEquals(icons.size, glyphs.toSet().size)
        assertTrue(glyphs.none { it.isBlank() || it == "\u2022" })
    }
}
