package com.tsf.music

import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.model.ReasonCode
import com.tsf.music.core.model.SearchReasonCode
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.mindbeat.SessionRecord
import com.tsf.music.core.mindbeat.SessionBrain
import com.tsf.music.core.mindbeat.STREAM_COUNT_SECONDS
import com.tsf.music.feature.ai.GenrePlaySource
import com.tsf.music.feature.ai.genreQueuedToast
import com.tsf.music.feature.ai.playGenreSelection
import com.tsf.music.feature.ai.statsAudit
import com.tsf.music.core.model.Track
import kotlinx.coroutines.runBlocking
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.FetchResponse
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.core.network.searchItunes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * G3 — Honesty: reason lines come from closed vocabularies, preview rows are
 * labeled as 30s previews, zero-states are honest (never fabricated), toasts
 * report RESOLVED counts (not candidate counts) and stats obey the
 * 30-second rule.
 */
class G3HonestyTest {

    @DisplayName("G3: recommendation reason vocabulary is the closed 9-code set (no free-form reasons)")
    @Test
    fun reasonVocabularyIsClosed() {
        assertEquals(9, ReasonCode.entries.size)
        assertEquals(
            setOf(
                "BECAUSE_PLAYED", "BECAUSE_HEARTED", "NEIGHBOR", "FLOW_NEXT", "SOUND_ALIKE",
                "FITS_BLOCK", "SESSION_CONTINUITY", "FRESH_FIND", "BACK_FOR_MORE",
            ),
            ReasonCode.entries.map { it.wire }.toSet(),
        )
        assertEquals(5, SearchReasonCode.entries.size)
    }

    @DisplayName("G3: iTunes fallback rows are honest 30-second previews (real provider mapping)")
    @Test
    fun previewRowsAreLabeledThirtySeconds() {
        val saved = NetworkRuntime.fetchImpl
        try {
            NetworkRuntime.fetchImpl = FetchFn { _, _, _ ->
                FetchResponse(
                    status = 200,
                    body = """{"results":[
                        {"trackId":77,"trackName":"Preview Song","artistName":"Artist",
                         "collectionName":"Album","artworkUrl100":"http://art/100x100bb.jpg",
                         "previewUrl":"https://preview/77.m4a","primaryGenreName":"Ghazal"},
                        {"trackId":78,"trackName":"No Preview","artistName":"Artist"}
                    ]}""",
                )
            }
            val rows = runBlocking { searchItunes("ghazal", 5) }
            assertEquals(1, rows.size, "rows without previewUrl must be dropped")
            val track = rows.single()
            assertTrue(track.previewOnly, "iTunes rows must be marked preview-only")
            assertEquals(30.0, track.duration, 0.0)
            assertEquals("http://art/600x600bb.jpg", track.artwork)
            assertEquals("Ghazal", track.genre)
            assertEquals("https://preview/77.m4a", track.previewUrl)
        } finally {
            NetworkRuntime.fetchImpl = saved
        }
    }

    @DisplayName("G3: genre toast reports the RESOLVED queue count, never the candidate count")
    @Test
    fun genreToastReportsResolvedCount() {
        runBlocking {
            var searched = 0
            val source = object : GenrePlaySource {
                override suspend fun search(query: String, limit: Int): List<Track> {
                    searched += 1
                    return (1..8).map { i ->
                        Track(id = "g-$i", title = "Song $i", artist = "A", artwork = "", duration = 200.0, source = com.tsf.music.core.model.TrackSource.SAAVN)
                    }
                }

                override suspend fun playQueue(rows: List<Track>, startIndex: Int): Int {
                    // The engine only queued 6 of the 8 candidates — the toast
                    // must report 6 (resolved), not 8 (candidates).
                    return 6
                }
            }
            val message = playGenreSelection("ghazal", source)
            assertEquals("GHAZAL · 6 SONGS", message)
            assertEquals("GHAZAL · 6 SONGS", genreQueuedToast("ghazal", 6))
            assertEquals(1, searched)
        }
    }

    @DisplayName("G3: stats audit counts only listens past the 30-second rule")
    @Test
    fun statsAuditUsesTheThirtySecondRule() {
        assertEquals(30, STREAM_COUNT_SECONDS)
        val now = 1_700_000_000_000L
        val listens = listOf(
            listen("t-1", now - 1000, listenedMs = 44_000.0),
            listen("t-2", now - 2000, listenedMs = 29_999.0),
            listen("t-3", now - 3000, listenedMs = 30_000.0),
        )
        val audit = statsAudit(listens, emptyList(), now)
        // Only the 44s listen and the exactly-30s listen count (30s rule is
        // inclusive); the 29.999s listen never inflates the audit.
        assertEquals(2, audit.streams)
    }

    @DisplayName("G3: honest zero-state — a silent ledger audits to zero, never fabricated rows")
    @Test
    fun statsAuditOfSilentLedgerIsHonestZero() {
        val audit = statsAudit(emptyList(), emptyList(), 1_700_000_000_000L)
        assertEquals(0, audit.streams)
        assertEquals(0, audit.sessions)
        assertEquals(0.0, audit.skipRate, 1e-9)
    }

    private fun listen(trackId: String, startedTs: Long, listenedMs: Double) = ListenRecord(
        trackId = trackId,
        artistId = "a-1",
        artist = "Artist",
        title = "Title",
        sessionId = "s1",
        surface = SourceSurface.USER_QUEUE,
        startedTs = startedTs,
        listenedMs = listenedMs,
        durationMs = 200_000.0,
        completionRatio = listenedMs / 200_000.0,
        energy = 0.5,
        valence = 0.5,
        grade = com.tsf.music.core.model.ListenGrade.COMPLETED,
        wasRecommended = false,
        explorationSlot = false,
    )
}
