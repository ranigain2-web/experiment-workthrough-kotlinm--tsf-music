package com.tsf.music.feature.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File

class Wave6bContentTest {

    @Test
    @DisplayName("F28 · Premium states the honest free copy and five verbatim rows")
    fun premiumCopyVerbatim() {
        assertEquals("EVERYTHING UNLOCKED. NOTHING TO PAY — TSF MUSIC IS FREE.", PREMIUM_HONEST_COPY)
        assertEquals(
            listOf(
                "Ad-free music, forever",
                "Unlimited skips and replays",
                "Offline downloads for any song",
                "AI playlists, radios and Daily Mixes",
                "Full 320 kbps audio on every track",
            ),
            PREMIUM_FEATURES,
        )
        assertEquals("GET PREMIUM ▸", PREMIUM_GET_COPY)
        assertEquals("PREMIUM — 1 MONTH FREE UNLOCKED", PREMIUM_UNLOCK_TOAST)
        assertEquals("SEE YOUR SOUND — THE AUDIT", PREMIUM_SEE_SOUND)
        assertFalse(PREMIUM_HONEST_COPY.contains("free trial", ignoreCase = true))
    }

    @Test
    @DisplayName("F9 · AI screen is a thin deep-link with no top-level Wire import")
    fun aiScreenHasNoWireImport() {
        val source = sourceOf("AIScreen.kt")
        assertFalse(source.contains("MindbeatWireScreen"), "no static Wire reference (FIX-D3)")
        assertFalse(source.contains("wire-vibe-input"), "the AI route composes no Wire content")
        assertTrue(source.contains("onOpenWire"), "the Wire is opened through the caller seam")
        assertTrue(source.contains("LaunchedEffect"), "deep-link opens on entry")
    }

    private fun sourceOf(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/com/tsf/music/feature/ai/$name"),
            File("feature/ai/src/main/kotlin/com/tsf/music/feature/ai/$name"),
            File("native/feature/ai/src/main/kotlin/com/tsf/music/feature/ai/$name"),
        )
        val found = candidates.firstOrNull { it.exists() }
            ?: throw AssertionError("cannot locate $name from ${File(".").absolutePath}")
        return found.readText()
    }
}
