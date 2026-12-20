package com.tsf.music.core.network

import com.tsf.music.core.model.Collection
import com.tsf.music.core.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * P1 #8 — EndlessFeedPager must propagate structured cancellation from the
 * generator seam and both fetchers while keeping the honest Failure fallback
 * for ordinary exceptions.
 */
class FeedCancellationTest {
    private val cancel = CancellationException("feed-cancel")

    private fun track(id: String): Track = Track(
        id = id,
        title = "Feed Song $id",
        artist = "Artist $id",
        artwork = "",
        duration = 200.0,
        source = com.tsf.music.core.model.TrackSource.SAAVN,
    )

    private suspend fun expectCancellation(block: suspend () -> Unit) {
        val thrown = try {
            block()
            null
        } catch (e: CancellationException) {
            e
        }
        assertNotNull(thrown, "expected CancellationException to propagate")
    }

    private val emptyFetchers = FeedFetchers(
        searchSongs = { _, _, _ -> emptyList() },
        searchAlbums = { _, _, _ -> emptyList() },
    )

    @Test
    @DisplayName("#8: pager rethrows CancellationException from songQueryGenerator")
    fun generatorRethrowsCancellation() = runBlocking {
        val pager = EndlessFeedPager(
            emptyFetchers,
            FeedOptions(
                songQueries = listOf("legacy query"),
                albumQueries = listOf("legacy album"),
                songQueryGenerator = { throw cancel },
            ),
        )
        expectCancellation { pager.next() }
    }

    @Test
    @DisplayName("#8: pager rethrows CancellationException from searchSongs and searchAlbums")
    fun fetchersRethrowCancellation() = runBlocking {
        val songCancel = EndlessFeedPager(
            FeedFetchers(
                searchSongs = { _, _, _ -> throw cancel },
                searchAlbums = { _, _, _ -> emptyList() },
            ),
            FeedOptions(songQueries = listOf("s1"), albumQueries = listOf("a1")),
        )
        expectCancellation { songCancel.next() }

        val albumCancel = EndlessFeedPager(
            FeedFetchers(
                searchSongs = { _, _, _ -> emptyList() },
                searchAlbums = { _, _, _ -> throw cancel },
            ),
            FeedOptions(songQueries = listOf("s1"), albumQueries = listOf("a1")),
        )
        expectCancellation { albumCancel.next() }
    }

    @Test
    @DisplayName("#8: generator ordinary failure still degrades to the legacy query ladder")
    fun generatorFailureFallsBackToLegacyLadder() = runBlocking {
        val pager = EndlessFeedPager(
            FeedFetchers(
                searchSongs = { _, _, _ -> (0 until 30).map { i -> track("legacy-$i") } },
                searchAlbums = { _, _, _ -> emptyList<Collection>() },
            ),
            FeedOptions(
                songQueries = listOf("legacy feed"),
                albumQueries = listOf("legacy albums"),
                songQueryGenerator = { throw IllegalStateException("generator offline") },
            ),
        )
        val batch = pager.next()
        assertTrue(batch is FeedBatch.Songs, "batch=$batch")
        assertEquals("Legacy Feed", (batch as FeedBatch.Songs).title)
        assertEquals(14, batch.songs.size)
    }
}
