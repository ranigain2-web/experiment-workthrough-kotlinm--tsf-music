package com.tsf.music.feature.core.player

import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.network.recordingKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** P1 #58 — UI content keys delegate to the canonical recordingKey. */
class ContentKeyTest {
    private fun track(
        id: String,
        title: String,
        artist: String,
        artistsFull: List<String>? = null,
    ) = Track(
        id = id,
        title = title,
        artist = artist,
        artwork = "",
        duration = 0.0,
        source = TrackSource.SAAVN,
        artistsFull = artistsFull,
    )

    @Test
    fun contentKeyMatchesCanonicalRecordingKeyAcrossProviderRows() {
        val saavn = track("saavn-1", "Song One", "Artist One")
        val yt = track("yt-9", "Song One", "Artist One")
        assertEquals("songone|artistone", contentKeyOf(saavn))
        assertEquals(contentKeyOf(saavn), contentKeyOf(yt))

        val noisy = track(
            id = "saavn-2",
            title = "Caf\u00e9 Song (From \"Film\")",
            artist = "Artist One, Guest",
        )
        assertEquals("cafesong|artistone", contentKeyOf(noisy))
        assertEquals(recordingKey(noisy), contentKeyOf(noisy))

        val credited = track(
            id = "yt-10",
            title = "Track X",
            artist = "ignored",
            artistsFull = listOf("Primary Artist", "Second"),
        )
        assertEquals("trackx|primaryartist", contentKeyOf(credited))
        assertEquals(recordingKey(credited), contentKeyOf(credited))

        val titleless = track("t-missing", "", "Only Artist")
        assertEquals("anon|onlyartist", contentKeyOf(titleless))
    }
}
