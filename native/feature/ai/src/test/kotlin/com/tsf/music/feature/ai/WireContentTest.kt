package com.tsf.music.feature.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class WireContentTest {

    @Test
    @DisplayName("F23 · five exact pipeline stages and the first five idea chips")
    fun wireVocabulary() {
        assertEquals(
            listOf(
                "Understanding your vibe",
                "Hunting the catalog",
                "Scoring against your taste",
                "Polishing the sequence",
                "Naming the mix",
            ),
            WIRE_STAGES,
        )
        assertEquals(5, WIRE_IDEAS.size)
        assertEquals("Arijit Singh heartbreak hits", WIRE_IDEAS.first())
        assertTrue(WIRE_IDEAS.contains("Punjabi gym bangers"))
    }

    @Test
    @DisplayName("F23 · phase mapping drives the exact 0..5 pipeline index")
    fun phaseToStage() {
        assertEquals(0, stageForPhase(WirePhase.UNDERSTANDING))
        assertEquals(1, stageForPhase(WirePhase.HUNTING))
        assertEquals(1, stageForPhase(WirePhase.SEARCHING))
        assertEquals(2, stageForPhase(WirePhase.CURATING))
        assertEquals(2, stageForPhase(WirePhase.SCORING))
        assertEquals(3, stageForPhase(WirePhase.POLISHING))
        assertEquals(4, stageForPhase(WirePhase.NARRATING))
        assertEquals(5, stageForPhase(WirePhase.DONE))
    }
}
