package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.DecadeRadioResult
import com.tsf.music.core.mindbeat.QueryLadder
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

private fun statsTrack(id: String, year: Int? = null): Track = Track(
    id = id, title = id, artist = "A", artwork = "", duration = 0.0,
    source = TrackSource.SAAVN, year = year,
)

class StatsInteractionsTest {

    @Test
    @DisplayName("F21 · session resume reports RESOLVED count, never the candidate count")
    fun resumeResolvedCount() = runBlocking {
        val spine = listOf(statsTrack("s1"), statsTrack("s2"), statsTrack("s3"))
        assertEquals(
            "RESUMED · 2 SONGS · MOSTLY YOUR SESSION",
            resumeStatsSession({ spine }) { rows, at ->
                assertEquals(0, at)
                assertEquals(spine, rows)
                2 // only two rows actually entered the engine
            },
        )
    }

    @Test
    @DisplayName("F21 · session resume honest failures and cancellation rethrow")
    fun resumeHonestFailures(): Unit = runBlocking {
        assertEquals(STATS_SESSION_LOST, resumeStatsSession({ null }) { _, _ -> 0 })
        assertEquals(STATS_SESSION_RESOLVE_FAILED, resumeStatsSession({ listOf(statsTrack("s")) }) { _, _ -> 0 })
        assertEquals(
            STATS_RESUME_FAILED,
            resumeStatsSession({ throw IllegalStateException("store") }) { _, _ -> 0 },
        )
        assertThrows(CancellationException::class.java) {
            runBlocking {
                resumeStatsSession({ throw CancellationException("cancelled") }) { _, _ -> 0 }
            }
        }
    }

    @Test
    @DisplayName("F21 · decade radio: brain-off, thin, undated and resolved counts")
    fun decadeHonestCopy() = runBlocking {
        val ladder = QueryLadder("1994 hits", "90s hits", "90s bollywood", 1990)
        val tracks = listOf(statsTrack("a", 1994), statsTrack("b", 1999), statsTrack("c", null))
        val dial: suspend (Boolean, DecadeRadioResult, Int) -> String =
            { disabled: Boolean, result: DecadeRadioResult, queued: Int ->
            dialDecadeRadio(
                year = 1994,
                isDisabled = { disabled },
                radio = { year ->
                    assertEquals(1994, year)
                    result
                },
                playQueue = { rows, at ->
                    assertEquals(0, at)
                    assertEquals(tracks, rows)
                    queued
                },
            )
        }
        assertEquals(STATS_BRAIN_OFF, dial(true, DecadeRadioResult(tracks, false, ladder), 3))
        assertEquals(
            "NO RADIO SURVIVED FROM 1994 HITS — TOO THIN",
            dial(false, DecadeRadioResult(emptyList(), true, ladder), 0),
        )
        assertEquals(
            STATS_DECADE_RESOLVE_FAILED,
            dial(false, DecadeRadioResult(tracks, false, ladder), 0),
        )
        assertEquals(
            "THE SOUND OF 1990s · THIN CATALOG · 2 SONGS · 1 UNDATED",
            dial(false, DecadeRadioResult(tracks, true, ladder), 2),
        )
        assertEquals(
            "THE SOUND OF 1990s · 3 SONGS · 1 UNDATED",
            dial(false, DecadeRadioResult(tracks, false, ladder), 3),
        )
    }

    @Test
    @DisplayName("F21 · decade radio failure is honest; cancellation is rethrown")
    fun decadeFailures(): Unit = runBlocking {
        val ladder = QueryLadder("1994 hits", "90s hits", "90s bollywood", 1990)
        assertEquals(
            STATS_DECADE_ERROR,
            dialDecadeRadio(
                year = 1994,
                isDisabled = { false },
                radio = { throw IllegalStateException("api") },
                playQueue = { _, _ -> 0 },
            ),
        )
        assertThrows(CancellationException::class.java) {
            runBlocking {
                dialDecadeRadio(
                    year = 1994,
                    isDisabled = { throw CancellationException("cancelled") },
                    radio = { DecadeRadioResult(emptyList(), true, ladder) },
                    playQueue = { _, _ -> 0 },
                )
            }
        }
    }
}
