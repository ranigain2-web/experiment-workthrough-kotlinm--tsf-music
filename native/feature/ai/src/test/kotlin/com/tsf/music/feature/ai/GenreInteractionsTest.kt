package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.GenreExplorer as GenreCfg
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

private fun genreTrack(id: String): Track =
    Track(id = id, title = "Song $id", artist = "Artist", artwork = "", duration = 180.0, source = TrackSource.SAAVN)

class GenreInteractionsTest {

    @Test
    @DisplayName("F26 · genre play copy matches TS literals and asks the clean ladder for ≤16 rows")
    fun copyLiterals() {
        assertEquals("metal songs", genrePlayQuery("metal"))
        assertEquals("hip-hop songs", genrePlayQuery("hip-hop"))
        assertEquals("NO LOFI ROWS IN THE CATALOG YET", genreNoRowsToast("lofi"))
        assertEquals("COULD NOT START ROCK — NOTHING RESOLVED", genreCouldNotStartToast("rock"))
        assertEquals("R&B · 3 SONGS", genreQueuedToast("R&B", 3))
        assertEquals("THE MAP IS QUIET RIGHT NOW — TRY AGAIN", GENRE_PLAY_ERROR_TOAST)
    }

    @Test
    @DisplayName("F26 · a tap plays through the clean search ladder and reports the RESOLVED count")
    fun resolvedCountNeverCandidateCount() = runBlocking {
        val rows = listOf(genreTrack("1"), genreTrack("2"), genreTrack("3"))
        val queries = mutableListOf<Pair<String, Int>>()
        var played: List<Track>? = null
        var seenIndex = -1
        val source = object : GenrePlaySource {
            override suspend fun search(query: String, limit: Int): List<Track> {
                queries += query to limit
                return rows
            }

            override suspend fun playQueue(rows: List<Track>, startIndex: Int): Int {
                played = rows
                seenIndex = startIndex
                return 2 // only two of three candidates actually entered the engine
            }
        }
        assertEquals("METAL · 2 SONGS", playGenreSelection("metal", source))
        assertEquals(listOf("metal songs" to GenreCfg.ROWS_PER_GENRE), queries)
        assertEquals(rows, played)
        assertEquals(0, seenIndex)
    }

    @Test
    @DisplayName("F26 · empty rows and zero resolved rows are honest toasts, never fake queues")
    fun emptyAndUnresolved() = runBlocking {
        var playCalls = 0
        val emptySource = object : GenrePlaySource {
            override suspend fun search(query: String, limit: Int): List<Track> = emptyList()
            override suspend fun playQueue(rows: List<Track>, startIndex: Int): Int {
                playCalls += 1
                return rows.size
            }
        }
        assertEquals("NO LOFI ROWS IN THE CATALOG YET", playGenreSelection("lofi", emptySource))
        assertEquals(0, playCalls, "empty search must never reach the queue")

        val unresolvedSource = object : GenrePlaySource {
            override suspend fun search(query: String, limit: Int): List<Track> = listOf(genreTrack("1"))
            override suspend fun playQueue(rows: List<Track>, startIndex: Int): Int = 0
        }
        assertEquals("COULD NOT START ROCK — NOTHING RESOLVED", playGenreSelection("rock", unresolvedSource))
    }

    @Test
    @DisplayName("F26 · search/queue failures become the quiet-map toast; cancellation is rethrown")
    fun failuresAndCancellation() = runBlocking {
        var playCalls = 0
        val searchFails = object : GenrePlaySource {
            override suspend fun search(query: String, limit: Int): List<Track> {
                throw IllegalStateException("offline")
            }

            override suspend fun playQueue(rows: List<Track>, startIndex: Int): Int {
                playCalls += 1
                return rows.size
            }
        }
        assertEquals(GENRE_PLAY_ERROR_TOAST, playGenreSelection("metal", searchFails))
        assertEquals(0, playCalls)

        val queueFails = object : GenrePlaySource {
            override suspend fun search(query: String, limit: Int): List<Track> = listOf(genreTrack("1"))
            override suspend fun playQueue(rows: List<Track>, startIndex: Int): Int {
                throw IllegalStateException("engine down")
            }
        }
        assertEquals(GENRE_PLAY_ERROR_TOAST, playGenreSelection("metal", queueFails))

        val searchCancelled = object : GenrePlaySource {
            override suspend fun search(query: String, limit: Int): List<Track> {
                throw CancellationException("scope ended")
            }

            override suspend fun playQueue(rows: List<Track>, startIndex: Int): Int = rows.size
        }
        val searchThrown = assertThrows(CancellationException::class.java) {
            runBlocking { playGenreSelection("metal", searchCancelled) }
        }
        assertTrue(searchThrown.message?.contains("scope ended") == true)

        val queueCancelled = object : GenrePlaySource {
            override suspend fun search(query: String, limit: Int): List<Track> = listOf(genreTrack("1"))
            override suspend fun playQueue(rows: List<Track>, startIndex: Int): Int {
                throw CancellationException("scope ended")
            }
        }
        val queueThrown = assertThrows(CancellationException::class.java) {
            runBlocking { playGenreSelection("metal", queueCancelled) }
        }
        assertTrue(queueThrown.message?.contains("scope ended") == true)
    }
}
