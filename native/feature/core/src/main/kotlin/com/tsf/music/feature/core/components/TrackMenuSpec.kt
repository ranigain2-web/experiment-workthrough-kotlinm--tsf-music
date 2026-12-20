package com.tsf.music.feature.core.components

import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.contracts.PulseMetaOverride

/**
 * Pure literals + copy for the TrackMenu (port of `src/components/TrackMenu.tsx`).
 * Every string here is asserted by a lock test so the sheet can never drift
 * from the shipped TypeScript.
 */
object TrackMenuSpec {
    const val TRACK_MENU_TAG = "track-menu"
    const val ACTIONS_TAG = "track-menu-actions"

    /* Root actions — TS order after the two header lines. */
    const val EDIT_INFO = "Edit info"
    const val EDIT_INFO_TITLE = "Edit info \u00B7 this device only"
    const val ADD_MEMORY = "Add a memory"
    const val EDIT_MEMORY = "Edit the memory"
    const val MEMORY_TITLE_ADD = "Add a memory \u00B7 this device only"
    const val MEMORY_TITLE_EDIT = "Edit the memory \u00B7 this device only"
    const val BOOKMARKS = "Your bookmarks for this song"
    const val NOT_FOR_ME = "Not for me"
    const val PLAY_NEXT = "Play next"
    const val ADD_TO_QUEUE = "Add to queue"
    const val ADD_TO_PLAYLIST = "Add to playlist"
    const val YOUTUBE_ONLY = "YouTube streams only"
    const val DOWNLOAD = "Download"
    const val DOWNLOADED = "Downloaded"
    const val BACK = "Back"
    const val RESET = "Reset"
    const val SAVE = "Save"
    const val REMOVE = "Remove"
    const val CREATE = "Create"
    const val NEW_PLAYLIST = "New playlist\u2026"
    const val NEW_PLAYLIST_TITLE = "New playlist"
    const val PICKER_TITLE = "Add to playlist"
    const val PLAYLIST_NAME_PLACEHOLDER = "Playlist name"
    const val STORY_PLACEHOLDER = "This was playing when\u2026"
    const val STORY_HINT = "NO MEMORY YET \u2014 YOUR NOTE STAYS ON THIS DEVICE"
    const val NO_BOOKMARKS_YET =
        "NO BOOKMARKS YET \u2014 HOLD THE PROGRESS BAR WHILE PLAYING TO PIN ONE"
    const val NO_NOTE = "no note"
    const val NO_PLAYLISTS = "No playlists yet \u2014 create one above"
    const val DEFAULT_PLAYLIST_NAME = "New Playlist"
    const val STORY_MAX_CHARS = 500

    /* Toasts — byte-identical TS copy. */
    const val TOAST_INFO_SAVED = "INFO UPDATED \u00B7 STORED ON THIS DEVICE ONLY"
    const val TOAST_INFO_RESTORED = "PROVIDER INFO RESTORED"
    const val TOAST_NOTHING_TO_CHANGE = "NOTHING TO CHANGE"
    const val TOAST_MEMORY_SAVED = "MEMORY SAVED \u00B7 ON THIS DEVICE ONLY"
    const val TOAST_MEMORY_REMOVED = "MEMORY REMOVED"
    const val TOAST_NOTHING_TO_REMEMBER = "NOTHING TO REMEMBER YET"
    const val TOAST_TASTE_FAILED = "COULD NOT UPDATE YOUR TASTE \u2014 TRY AGAIN"
    const val TOAST_INFO_FAILED = "COULD NOT SAVE THE INFO \u2014 TRY AGAIN"
    const val TOAST_RESTORE_FAILED = "COULD NOT RESTORE THE INFO \u2014 TRY AGAIN"
    const val TOAST_MEMORY_FAILED = "COULD NOT SAVE THE MEMORY \u2014 TRY AGAIN"
    const val TOAST_MEMORY_REMOVE_FAILED = "COULD NOT REMOVE THE MEMORY \u2014 TRY AGAIN"
    const val TOAST_QUEUE_FAILED = "Could not queue that song"
    const val TOAST_PLAYLIST_FAILED = "COULD NOT ADD TO THE PLAYLIST \u2014 TRY AGAIN"
    const val TOAST_CREATE_FAILED = "COULD NOT CREATE THE PLAYLIST \u2014 TRY AGAIN"

    /* Icons (decorative; the label carries the meaning). */
    const val ICON_RADIO = "radio-outline"
    const val ICON_SHARE = "share-outline"
    const val ICON_EDIT = "create-outline"
    const val ICON_MEMORY = "sparkles-outline"
    const val ICON_BOOKMARKS = "time-outline"
    const val ICON_NOT_FOR_ME = "close-circle-outline"
    const val ICON_BOOST = "trending-up-outline"
    const val ICON_MUTE = "volume-mute-outline"
    const val ICON_PLAY_NEXT = "play-forward-outline"
    const val ICON_ADD = "add-outline"
    const val ICON_PLAYLIST = "add-circle-outline"
    const val ICON_DOWNLOAD = "arrow-down-circle-outline"
    const val ICON_DOWNLOADED = "checkmark-circle"
    const val ICON_BACK = "chevron-back"

    /** TS `track.artist.split(' feat')[0]` — provider-native credit prefix. */
    fun featArtist(artist: String): String = artist.split(" feat")[0]

    fun boostLabel(artist: String): String = "Boost ${featArtist(artist)}"

    fun muteLabel(artist: String): String = "Mute ${featArtist(artist)}"

    fun playlistRowLabel(name: String, trackCount: Int): String = "$name \u00B7 $trackCount"

    fun notForMeToast(title: String): String = "Got it \u2014 fewer songs like $title"

    fun boostToast(artist: String): String = "${featArtist(artist)} will show up more"

    fun muteToast(artist: String): String = "${featArtist(artist)} won't be recommended"

    fun addedToast(playlistName: String): String = "Added to $playlistName"

    fun alreadyToast(playlistName: String): String = "Already in $playlistName"

    fun createdToast(playlistName: String, trackTitle: String): String =
        "Created \u201C$playlistName\u201D with $trackTitle"

    fun downloadingToast(title: String): String = "Downloading $title\u2026"

    fun downloadedToast(title: String): String = "Downloaded $title"

    fun downloadFailedToast(title: String): String = "Couldn't download $title"

    fun playingNextToast(title: String): String = "Playing next: $title"

    fun addedToQueueToast(title: String): String = "Added to queue: $title"

    fun radioBuildingToast(): String = "BUILDING YOUR RADIO\u2026"

    fun radioStartedToast(count: Int): String = "RADIO STARTED \u00B7 $count SONGS"

    const val TOAST_RADIO_EMPTY = "NOT ENOUGH SONGS FOR A RADIO"
    const val TOAST_RADIO_FAILED = "COULD NOT START PLAYBACK \u2014 THE RADIO DID NOT RESOLVE"

    /** TS header: override-applied title/artist, rendered uppercase by style. */
    fun shownTitle(track: Track, override: PulseMetaOverride?): String =
        (override?.sanitized()?.title ?: track.title).uppercase()

    fun shownArtist(track: Track, override: PulseMetaOverride?): String =
        (override?.sanitized()?.artist ?: track.artist).uppercase()
}
