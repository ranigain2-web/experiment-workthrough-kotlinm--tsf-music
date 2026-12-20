package com.tsf.music.core.mindbeat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Wave 4 L5c lock tests — C45 Feed song queries.
 *
 * Vibe × genre × language ladder capped at 12, `__mood` internal buckets
 * excluded, deduped; kill switch returns empty (pager falls back to the
 * legacy ladder in EndlessFeedPagerC45Test); searchVibeContext is gated
 * too.
 */
class MindbeatFeedQueriesTest {
    private val now = localTime(2025, 5, 16, 20, 0)

    private fun profile(): TasteProfile {
        val p = emptyProfile(now)
        p.genres["__high_energy"] = AffinityEntry(w = 9.0, lastEventTs = now, evidenceCount = 5)
        p.genres["__mood_sad"] = AffinityEntry(w = 8.0, lastEventTs = now, evidenceCount = 5)
        p.genres["punjabi"] = AffinityEntry(w = 4.0, lastEventTs = now, evidenceCount = 5)
        p.genres["indie"] = AffinityEntry(w = 2.0, lastEventTs = now, evidenceCount = 3)
        p.genres["weak"] = AffinityEntry(w = 0.5, lastEventTs = now, evidenceCount = 1)
        p.languages["hindi"] = AffinityEntry(w = 5.0, lastEventTs = now, evidenceCount = 5)
        p.languages["english"] = AffinityEntry(w = 3.0, lastEventTs = now, evidenceCount = 3)
        return p
    }

    private fun session(vibe: VibeState): SessionState =
        SessionBrain(now, "feed-session").state.apply { this.vibe = vibe }

    @Test
    @DisplayName("C45: vibe×genre×language ladder cap 12, __mood buckets excluded, deduped")
    fun c45LadderShapeAndExclusions() {
        val queries = feedSongQueries(profile(), session(VibeState.WIND_DOWN), disabled = false)
        assertTrue(queries.isNotEmpty())
        assertTrue(queries.size <= 12, "cap 12: ${queries.size}")
        assertEquals(queries.size, queries.map { it.lowercase().trim() }.distinct().size, "deduped: $queries")
        assertTrue(queries.none { it.contains("__") }, "__mood buckets must be excluded: $queries")
        assertTrue(queries.none { it.contains("weak") }, "weight ≤0.5 genres excluded: $queries")

        // WIND_DOWN mood words: lofi, soft.
        assertTrue(queries.contains("lofi punjabi"), queries.toString())
        assertTrue(queries.contains("lofi indie"), queries.toString())
        assertTrue(queries.contains("punjabi songs"), queries.toString())
        assertTrue(queries.contains("indie songs"), queries.toString())
        assertTrue(queries.contains("soft hindi songs"), queries.toString())
        assertTrue(queries.contains("soft english songs"), queries.toString())
        assertTrue(queries.contains("hindi hits"), queries.toString())
        assertTrue(queries.contains("english hits"), queries.toString())
    }

    @Test
    @DisplayName("C45: PEAK uses party words; missing session falls back to WARMUP")
    fun c45VibeWords() {
        val peak = feedSongQueries(profile(), session(VibeState.PEAK), disabled = false)
        assertTrue(peak.contains("party punjabi"), peak.toString())
        assertTrue(peak.contains("workout hindi songs"), peak.toString())
        assertTrue(peak.contains("hindi party"), peak.toString())
        assertTrue(peak.contains("english party"), peak.toString())

        val cold = feedSongQueries(profile(), null, disabled = false)
        assertTrue(cold.contains("punjabi songs"), cold.toString())
        assertTrue(cold.contains("hindi hits"), cold.toString())
    }

    @Test
    @DisplayName("C45: kill switch silences queries and searchVibeContext honestly")
    fun c45KillSwitch() {
        assertEquals(emptyList<String>(), feedSongQueries(profile(), session(VibeState.PEAK), disabled = true))
        assertNull(searchVibeContext(session(VibeState.PEAK), disabled = true))
        assertNull(searchVibeContext(null, disabled = false))

        val ctx = searchVibeContext(session(VibeState.PEAK), disabled = false)
        assertNotNull(ctx)
        assertEquals(SearchVibe.TARGET_ENERGY[VibeState.PEAK.wire], ctx!!.targetEnergy)
        assertEquals(SearchVibe.MAX_BONUS, ctx.maxBonus)
        assertFalse(ctx.targetEnergy.isNaN())
    }
}
