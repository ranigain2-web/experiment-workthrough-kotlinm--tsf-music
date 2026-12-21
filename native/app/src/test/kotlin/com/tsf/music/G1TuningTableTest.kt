package com.tsf.music

import com.tsf.music.core.audio.HapticsConfig
import com.tsf.music.core.audio.PrewarmConfig
import com.tsf.music.core.mindbeat.Bandit
import com.tsf.music.core.mindbeat.Concert
import com.tsf.music.core.mindbeat.Retention
import com.tsf.music.core.network.CIPHER_CACHE_TTL_MS
import com.tsf.music.core.network.SessionMemoryLimits
import com.tsf.music.core.network.StoryLimits
import com.tsf.music.core.search.MAX_RESOLVES
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * G1 — Law ④ single tuning table: every pinned weight/threshold/budget is
 * asserted against its owning constants object, so no magic literal can
 * drift silently in the shipped Kotlin port.
 */
class G1TuningTableTest {

    @DisplayName("G1: freshShare literal is 0.3 in the owning SessionMemoryLimits table")
    @Test
    fun freshShareLiteralIsPinned() {
        assertEquals(0.3, SessionMemoryLimits.freshShare, 0.0)
    }

    @DisplayName("G1: cipher cache TTL is exactly 6h from the single constants table")
    @Test
    fun cipherTtlIsSixHours() {
        assertEquals(6L * 60L * 60L * 1000L, CIPHER_CACHE_TTL_MS)
    }

    @DisplayName("G1: haptic beat intervals are exactly 857/667/500ms")
    @Test
    fun beatIntervalsArePinned() {
        assertEquals(857.0, HapticsConfig.BEAT_INTERVAL_MS.getValue("slow"), 0.0)
        assertEquals(667.0, HapticsConfig.BEAT_INTERVAL_MS.getValue("mid"), 0.0)
        assertEquals(500.0, HapticsConfig.BEAT_INTERVAL_MS.getValue("fast"), 0.0)
        assertEquals(500.0, HapticsConfig.FLOOR_INTERVAL_MS, 0.0)
    }

    @DisplayName("G1: caps 8 (range) / 200 (id) / 500 (kv resolves) / 1000 (stories) / 2000 (arms) / 20000 (events) are pinned")
    @Test
    fun capsArePinned() {
        assertEquals(8, PrewarmConfig.RANGE_CAP)
        assertEquals(200, Concert.MAX_ID_CHARS)
        assertEquals(500, MAX_RESOLVES)
        assertEquals(1000, StoryLimits.cap)
        assertEquals(2000, Bandit.ARM_CAP)
        assertEquals(20000, Retention.MAX_RAW_EVENTS)
        assertEquals(2000, Retention.COMPACT_BATCH)
    }
}
