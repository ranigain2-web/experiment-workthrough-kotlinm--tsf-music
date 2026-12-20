package com.tsf.music.core.network

import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Wave 4 L5c lock tests — C45 pager wiring + empty-yield fallback.
 *
 * Mirrors `tests/ai/feed_query_locks.test.ts` BAR 3.7: the pager uses the
 * generator's ladder when it yields, keeps the generated ladder stable
 * within one cursor position, and an empty yield (cold start / kill
 * switch) falls back byte-identically to the legacy ladder ("top songs").
 */
class EndlessFeedPagerC45Test {
    private fun song(id: String, title: String = "Title $id", artist: String = "Artist $id"): Track =
        Track(
            id = id,
            title = title,
            artist = artist,
            artwork = "",
            duration = 30.0,
            source = TrackSource.SAAVN,
            previewOnly = false,
        )

    private fun rowsFor(query: String, page: Int): List<Track> =
        (0 until 14).map { i -> song("$query-p$page-$i", "T $query $page $i", "Art $query $i") }

    @Test
    @DisplayName("C45: generator ladder reaches the fetcher and legacy top songs is not used")
    fun c45GeneratorLadderReachesFetcher() = runBlocking {
        val observed = mutableListOf<String>()
        val pager = EndlessFeedPager(
            FeedFetchers(
                searchSongs = { q, page, _ ->
                    observed.add(q)
                    rowsFor(q, page)
                },
                searchAlbums = { _, _, _ -> emptyList() },
            ),
            FeedOptions(
                songQueryGenerator = { listOf("mindbeats indie acoustic", "second") },
                albumQueries = listOf("albums"),
            ),
        )
        val batch = pager.next() as FeedBatch.Songs
        assertEquals(14, batch.songs.size)
        assertEquals("mindbeats indie acoustic", observed.first())
        assertTrue(observed.none { it == "top songs" }, observed.toString())
    }

    @Test
    @DisplayName("C45: empty generator yield falls back to legacy ladder byte-identically (first query top songs)")
    fun c45EmptyYieldLegacyFallback() = runBlocking {
        var observed = ""
        val pager = EndlessFeedPager(
            FeedFetchers(
                searchSongs = { q, page, _ ->
                    observed = q
                    rowsFor(q, page)
                },
                searchAlbums = { _, _, _ -> emptyList() },
            ),
            FeedOptions(songQueryGenerator = { emptyList() }),
        )
        val batch = pager.next() as FeedBatch.Songs
        assertEquals("top songs", observed)
        assertEquals("Top Songs", batch.title)
        assertEquals((0 until 14).map { "top songs-p1-$it" }, batch.songs.map { it.id })
    }

    @Test
    @DisplayName("C45: no generator = pure legacy behavior; kill-switched feed queries also fall back to top songs")
    fun c45NoGeneratorAndKillSwitch() = runBlocking {
        var legacy = ""
        val legacyPager = EndlessFeedPager(
            FeedFetchers(
                searchSongs = { q, page, _ ->
                    legacy = q
                    rowsFor(q, page)
                },
                searchAlbums = { _, _, _ -> emptyList() },
            ),
        )
        assertTrue(legacyPager.next() is FeedBatch.Songs)
        assertEquals("top songs", legacy)

        // The production generator receives disabled=true and yields [] —
        // the pager must fall back to the exact legacy ladder.
        var disabledObserved = ""
        val disabledPager = EndlessFeedPager(
            FeedFetchers(
                searchSongs = { q, page, _ ->
                    disabledObserved = q
                    rowsFor(q, page)
                },
                searchAlbums = { _, _, _ -> emptyList() },
            ),
            FeedOptions(songQueryGenerator = { emptyList() }),
        )
        assertTrue(disabledPager.next() is FeedBatch.Songs)
        assertEquals("top songs", disabledObserved)
    }

    @Test
    @DisplayName("C45: generated ladder is stable within one cursor position across pages")
    fun c45GeneratorStableWithinPosition() = runBlocking {
        val queriesSeen = LinkedHashSet<String>()
        var genCalls = 0
        var maxSongPage = 0
        val pager = EndlessFeedPager(
            FeedFetchers(
                searchSongs = { q, page, _ ->
                    maxSongPage = maxOf(maxSongPage, page)
                    queriesSeen.add(q)
                    rowsFor(q, page)
                },
                searchAlbums = { _, _, _ -> emptyList() },
            ),
            FeedOptions(
                albumQueries = listOf("a1"),
                songQueryGenerator = {
                    genCalls += 1
                    listOf("q$genCalls")
                },
            ),
        )
        assertTrue(pager.next() is FeedBatch.Songs) // song page 1 from q1
        assertTrue(pager.next() is FeedBatch.Songs) // albums dry → song page 2, SAME ladder
        assertEquals(2, maxSongPage)
        assertEquals(setOf("q1"), queriesSeen, "mid-position generator change must be ignored")
        assertEquals(1, genCalls)
    }
}
