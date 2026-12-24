package com.tsf.music.feature.core.player

import com.tsf.music.feature.core.fixtureTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ShuffleTracksTest {

    @Test
    fun shuffledTracks_returnsSeededPermutationAndNeverMutatesSource() {
        val tracks = (1..6).map { fixtureTrack("t$it", title = "Track $it") }
        val originalIds = tracks.map { it.id }
        val first = shuffledTracks(tracks, 1)
        val replay = shuffledTracks(tracks, 1)
        val other = shuffledTracks(tracks, 2)

        assertEquals(originalIds.size, first.size)
        assertEquals(originalIds.toSet(), first.map { it.id }.toSet())
        assertEquals(first, replay)
        assertNotEquals(originalIds, first.map { it.id })
        assertNotEquals(originalIds.reversed(), first.map { it.id })
        assertNotEquals(first.map { it.id }, other.map { it.id })
        assertEquals(originalIds, tracks.map { it.id })
    }

    @Test
    fun shuffledTracks_shortListsKeepSourceOrder() {
        val empty = shuffledTracks(emptyList<String>(), 42)
        val single = shuffledTracks(listOf("only"), 42)
        assertEquals(emptyList<String>(), empty)
        assertEquals(listOf("only"), single)
    }

    @Test
    fun shuffleSeedFor_dependsOnTrackIdsAndClock() {
        val tracks = listOf(fixtureTrack("t1"), fixtureTrack("t2"))
        val atTime = shuffleSeedFor(tracks, 1_750_000_000_000L)
        assertEquals(atTime, shuffleSeedFor(tracks, 1_750_000_000_000L))
        assertNotEquals(atTime, shuffleSeedFor(tracks, 1_750_000_000_001L))
        assertNotEquals(
            atTime,
            shuffleSeedFor(listOf(fixtureTrack("t1"), fixtureTrack("t3")), 1_750_000_000_000L),
        )
    }
}
