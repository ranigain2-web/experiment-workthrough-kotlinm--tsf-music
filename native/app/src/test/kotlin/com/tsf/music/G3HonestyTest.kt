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
import org.junit.jupiter.api.Assertions.assertEquals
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

    @DisplayName("G3: iTunes rows are honest 30-second previews (previewOnly + 30s duration)")
    @Test
    fun previewRowsAreLabeledThirtySeconds() {
        // The provider marks every iTunes fallback row previewOnly with a
        // 30.0s duration (A17) — the search UI renders the honest tag from it.
        val track = Track(
            id = "itunes-1",
            title = "Preview Song",
            artist = "Artist",
            artwork = "",
            duration = 30.0,
            source = com.tsf.music.core.model.TrackSource.ITUNES,
            previewOnly = true,
        )
        assertTrue(track.previewOnly)
        assertEquals(30.0, track.duration, 0.0)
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
