package com.tsf.music.feature.core.components

import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.feature.core.contracts.PulseMetaOverride
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** Pure TrackMenu copy/override contract (mirrors `src/components/TrackMenu.tsx`). */
class TrackMenuSpecTest {
    private fun track(
        title: String = "Song One",
        artist: String = "Artist One feat Guest",
        album: String? = "Album One",
        artwork: String = "https://img/one.jpg",
    ): Track = Track(
        id = "t1",
        title = title,
        artist = artist,
        artwork = artwork,
        duration = 200.0,
        source = TrackSource.SAAVN,
        album = album,
    )

    @DisplayName("F24: TrackMenu labels and toast copy are byte-identical to TS")
    @Test
    fun f24_trackMenuLabelsAndToasts() {
        assertEquals("Edit info", TrackMenuSpec.EDIT_INFO)
        assertEquals("Edit info \u00B7 this device only", TrackMenuSpec.EDIT_INFO_TITLE)
        assertEquals("Add a memory", TrackMenuSpec.ADD_MEMORY)
        assertEquals("Edit the memory", TrackMenuSpec.EDIT_MEMORY)
        assertEquals("Your bookmarks for this song", TrackMenuSpec.BOOKMARKS)
        assertEquals("Not for me", TrackMenuSpec.NOT_FOR_ME)
        assertEquals("Play next", TrackMenuSpec.PLAY_NEXT)
        assertEquals("Add to queue", TrackMenuSpec.ADD_TO_QUEUE)
        assertEquals("Add to playlist", TrackMenuSpec.ADD_TO_PLAYLIST)
        assertEquals("YouTube streams only", TrackMenuSpec.YOUTUBE_ONLY)
        assertEquals("Download", TrackMenuSpec.DOWNLOAD)
        assertEquals("Downloaded", TrackMenuSpec.DOWNLOADED)
        assertEquals("Your bookmarks for this song", TrackMenuSpec.BOOKMARKS)

        assertEquals("NO MEMORY YET \u2014 YOUR NOTE STAYS ON THIS DEVICE", TrackMenuSpec.STORY_HINT)
        assertEquals(
            "NO BOOKMARKS YET \u2014 HOLD THE PROGRESS BAR WHILE PLAYING TO PIN ONE",
            TrackMenuSpec.NO_BOOKMARKS_YET,
        )
        assertEquals("no note", TrackMenuSpec.NO_NOTE)
        assertEquals("No playlists yet \u2014 create one above", TrackMenuSpec.NO_PLAYLISTS)
        assertEquals("New Playlist", TrackMenuSpec.DEFAULT_PLAYLIST_NAME)
        assertEquals(500, TrackMenuSpec.STORY_MAX_CHARS)

        assertEquals("INFO UPDATED \u00B7 STORED ON THIS DEVICE ONLY", TrackMenuSpec.TOAST_INFO_SAVED)
        assertEquals("PROVIDER INFO RESTORED", TrackMenuSpec.TOAST_INFO_RESTORED)
        assertEquals("NOTHING TO CHANGE", TrackMenuSpec.TOAST_NOTHING_TO_CHANGE)
        assertEquals("MEMORY SAVED \u00B7 ON THIS DEVICE ONLY", TrackMenuSpec.TOAST_MEMORY_SAVED)
        assertEquals("MEMORY REMOVED", TrackMenuSpec.TOAST_MEMORY_REMOVED)
        assertEquals("NOTHING TO REMEMBER YET", TrackMenuSpec.TOAST_NOTHING_TO_REMEMBER)
        assertEquals("COULD NOT UPDATE YOUR TASTE \u2014 TRY AGAIN", TrackMenuSpec.TOAST_TASTE_FAILED)
    }

    @DisplayName("F24: TrackMenu actions split ' feat' and derive exact toast strings")
    @Test
    fun f24_trackMenuArtistSplitAndToastCopy() {
        val artist = "Artist One feat Guest"
        assertEquals("Artist One", TrackMenuSpec.featArtist(artist))
        assertEquals("Boost Artist One", TrackMenuSpec.boostLabel(artist))
        assertEquals("Mute Artist One", TrackMenuSpec.muteLabel(artist))
        assertEquals(
            "Got it \u2014 fewer songs like Song One",
            TrackMenuSpec.notForMeToast("Song One"),
        )
        assertEquals("Artist One will show up more", TrackMenuSpec.boostToast(artist))
        assertEquals("Artist One won't be recommended", TrackMenuSpec.muteToast(artist))
        assertEquals("Added to Road Trip", TrackMenuSpec.addedToast("Road Trip"))
        assertEquals("Already in Road Trip", TrackMenuSpec.alreadyToast("Road Trip"))
        assertEquals(
            "Created \u201CRoad Trip\u201D with Song One",
            TrackMenuSpec.createdToast("Road Trip", "Song One"),
        )
        assertEquals("Downloading Song One\u2026", TrackMenuSpec.downloadingToast("Song One"))
        assertEquals("Downloaded Song One", TrackMenuSpec.downloadedToast("Song One"))
        assertEquals("Couldn't download Song One", TrackMenuSpec.downloadFailedToast("Song One"))
        assertEquals("Playing next: Song One", TrackMenuSpec.playingNextToast("Song One"))
        assertEquals("Added to queue: Song One", TrackMenuSpec.addedToQueueToast("Song One"))
        assertEquals("Road Trip \u00B7 3", TrackMenuSpec.playlistRowLabel("Road Trip", 3))
        assertEquals("BUILDING YOUR RADIO\u2026", TrackMenuSpec.radioBuildingToast())
        assertEquals("RADIO STARTED \u00B7 7 SONGS", TrackMenuSpec.radioStartedToast(7))
        assertEquals("NOT ENOUGH SONGS FOR A RADIO", TrackMenuSpec.TOAST_RADIO_EMPTY)
        assertEquals(
            "COULD NOT START PLAYBACK \u2014 THE RADIO DID NOT RESOLVE",
            TrackMenuSpec.TOAST_RADIO_FAILED,
        )
    }

    @DisplayName("F24: PulseMetaOverride sanitizes, applies as a display lens, and is unrepresentable blank")
    @Test
    fun f24_metaOverrideSanitizeApplyAndBlankLaw() {
        val original = track()
        val blank = PulseMetaOverride("   ", "", null, "\t")
        assertTrue(blank.isBlank())
        assertEquals(original, blank.apply(original))

        val raw = PulseMetaOverride(
            title = "  Corrected Title  ",
            artist = "  ",
            album = "New Album",
            artwork = "",
        )
        val clean = raw.sanitized()
        assertEquals("Corrected Title", clean.title)
        assertNull(clean.artist)
        assertEquals("New Album", clean.album)
        assertNull(clean.artwork)
        assertFalse(raw.isBlank())

        val corrected = clean.apply(original)
        assertEquals("Corrected Title", corrected.title)
        assertEquals("Artist One feat Guest", corrected.artist)
        assertEquals("New Album", corrected.album)
        assertEquals("https://img/one.jpg", corrected.artwork)
        // The provider row is never mutated.
        assertEquals("Song One", original.title)

        assertEquals(
            "CORRECTED TITLE",
            TrackMenuSpec.shownTitle(original, clean),
        )
        assertEquals("ARTIST ONE FEAT GUEST", TrackMenuSpec.shownArtist(original, clean))
        assertEquals("SONG ONE", TrackMenuSpec.shownTitle(original, null))
        assertEquals("SONG ONE", TrackMenuSpec.shownTitle(original, blank))
    }
}
