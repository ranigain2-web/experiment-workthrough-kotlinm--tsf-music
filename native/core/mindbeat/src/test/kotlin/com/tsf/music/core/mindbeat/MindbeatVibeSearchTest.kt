package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Wave 4 L5c lock tests — C43 Vibe Search.
 *
 * Clauses: intent parser reuse; fuzzy mood ≤1 edit at ≥3 chars
 * (`sahd→sad`); `songs like X` shortcut; ≤4 queries; `no bollywood`
 * blocks hindi via synonym; ≤4 moods; `sad but hopeful` = 2 moods.
 */
class MindbeatVibeSearchTest {
    private data class Request(val query: String, val limit: Int)

    private class FakeCatalog(
        private val rows: List<Track>,
    ) : CatalogApi {
        val requests = mutableListOf<Request>()

        override suspend fun search(query: String, limit: Int): List<Track> {
            requests.add(Request(query, limit))
            return rows.take(limit)
        }

        override suspend fun artistTracks(artist: String, limit: Int): List<Track> = emptyList()
        override suspend fun trending(limit: Int): List<Track> = emptyList()
    }

    private fun track(id: String, artist: String, title: String): Track = Track(
        id = id,
        title = title,
        artist = artist,
        artwork = "",
        duration = 200.0,
        source = TrackSource.SAAVN,
        album = "$artist Album",
        language = "hindi",
        year = 2024,
    )

    private val rows = listOf(
        track("v1", "Arijit Singh", "Tum Hi Ho"),
        track("v2", "Pritam", "Kesariya"),
        track("v3", "Diljit Dosanjh", "Lover"),
        track("v4", "Unknown", "Calm Nights"),
    )

    @Test
    @DisplayName("C43: fuzzy mood typo ≤1 edit at ≥3 chars resolves sahds→sad; short words do not")
    fun c43FuzzyMoodTypo() = runBlocking {
        val catalog = FakeCatalog(rows)
        val r = vibeSearch(catalog, "sahd songs")
        assertTrue(r.intent.moods.contains("sad"), "sahd songs must resolve to sad: ${r.intent}")
        assertTrue(catalog.requests.isNotEmpty())

        // A 2-char token is below the ≥3 fuzzy gate — no lie.
        val shortCatalog = FakeCatalog(rows)
        val short = vibeSearch(shortCatalog, "sd songs")
        assertFalse(short.intent.moods.contains("sad"))

        // Two edits are outside Levenshtein ≤1 — no fuzzy rescue.
        val farCatalog = FakeCatalog(rows)
        val far = vibeSearch(farCatalog, "sxxd songs")
        assertTrue(far.intent.moods.isEmpty(), "2-edit token must not fuzzy-match: ${far.intent.moods}")
    }

    @Test
    @DisplayName("C43: songs like X shortcut queries X first and carries the More like label")
    fun c43SongsLikeShortcut() = runBlocking {
        val catalog = FakeCatalog(rows)
        val r = vibeSearch(catalog, "songs like kun faya kun")
        assertEquals("kun faya kun", r.shortcut?.query)
        assertEquals("More like kun faya kun", r.shortcut?.label)
        assertTrue(catalog.requests.isNotEmpty())
        assertEquals("kun faya kun", catalog.requests.first().query, "shortcut query runs first")
        assertTrue(r.tracks.isNotEmpty())
    }

    @Test
    @DisplayName("C43: vibeSearch reuses parseIntent and honors no bollywood ⇒ no hindi")
    fun c43IntentReuseAndNegation() = runBlocking {
        val catalog = FakeCatalog(rows)
        val r = vibeSearch(catalog, "party songs no bollywood")
        assertTrue(r.intent.moods.contains("party"))
        assertFalse(r.intent.languages.contains("hindi"))
        assertFalse(catalog.requests.any { it.query.contains("hindi", ignoreCase = true) })

        val direct = parseIntent("party songs no bollywood")
        assertEquals(direct.moods, r.intent.moods)
        assertEquals(direct.languages, r.intent.languages)
        assertEquals(direct.negations, r.intent.negations)
    }

    @Test
    @DisplayName("C43: at most 4 catalog queries and each asks ceil(limit*0.8)")
    fun c43QueryCapAndLimit() = runBlocking {
        val catalog = FakeCatalog(rows)
        val r = vibeSearch(
            catalog,
            "sad Arijit Singh Pritam Diljit Dosanjh songs like Tum Hi Ho",
            limit = 20,
        )
        assertTrue(catalog.requests.size in 1..4, "must issue at most 4 queries: ${catalog.requests}")
        assertEquals(4, catalog.requests.size, "shortcut + 2 artists + mood query = 4")
        assertTrue(catalog.requests.all { it.limit == 16 }, "ceil(20*0.8)=16: ${catalog.requests}")
        assertTrue(catalog.requests.first().query.contains("tum hi ho"))
        assertTrue(r.tracks.map { it.id }.distinct().size == r.tracks.size, "tracks deduped by id")
    }

    @Test
    @DisplayName("C43: moods capped ≤4; sad but hopeful is exactly two moods")
    fun c43MoodCapAndCompoundMood() {
        val compound = parseIntent("sad but hopeful songs")
        assertEquals(2, compound.moods.size)
        assertTrue(compound.moods.contains("sad"))
        assertTrue(compound.moods.contains("hopeful"))

        val many = parseIntent("happy sad chill romantic party workout songs")
        assertTrue(many.moods.isNotEmpty())
        assertTrue(many.moods.size <= 4, "moods must stay ≤4: ${many.moods}")
    }
}
