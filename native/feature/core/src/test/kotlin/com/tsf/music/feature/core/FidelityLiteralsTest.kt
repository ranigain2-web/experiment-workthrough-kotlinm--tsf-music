package com.tsf.music.feature.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File

/**
 * #41 — PULSE component fidelity literal locks. The TS source of truth uses
 * radius 0 for Toast / the Liked hero play square, the Liked hero metrics
 * 18/118/30-29, `PulseColors.overlay` (0.55 ink) for modal backdrops and
 * `rgba(22,21,19,0.45)` for the Player queue/sleep/focus backdrops.
 */
class FidelityLiteralsTest {
    private fun source(relative: String): String {
        val file = File("src/main/kotlin/com/tsf/music/feature/core/$relative")
        assertTrue(file.isFile, "missing source $relative")
        return file.readText()
    }

    @Test
    @DisplayName("#41 F3: Toast pill has radius 0 (no full:999 pill clip)")
    fun toastRadiusZero() {
        val toast = source("components/Toast.kt")
        assertFalse(toast.contains("RoundedCornerShape(999.dp)"), "Toast pill must not use full:999 radius")
        assertFalse(toast.contains("999.dp"), "no full:999 literal in Toast")
        assertFalse(toast.contains(".clip("), "Toast pill keeps square radius 0 (no clip)")
    }

    @Test
    @DisplayName("#41 F3/F1: Liked hero play is a 48dp square (radius 0) with 18/118/30-29 metrics")
    fun likedHeroFidelity() {
        val library = source("screens/LibraryScreen.kt")
        assertFalse(library.contains("999.dp"), "Liked hero must not use full:999 radius")
        val heroStart = library.indexOf(".testTag(\"liked-hero\")")
        assertTrue(heroStart >= 0)
        val heroEnd = library.indexOf("when {", heroStart)
        assertTrue(heroEnd > heroStart)
        val hero = library.substring(heroStart, heroEnd)
        assertTrue(hero.contains(".heightIn(min = 118.dp)"), "likedHero minHeight 118")
        assertTrue(hero.contains(".padding(18.dp)"), "likedHero padding 18")
        assertTrue(hero.contains(".size(48.dp)"), "likedPlay 48x48")
        assertTrue(hero.contains("fontSize = 30.sp"), "likedTitle 30sp")
        assertTrue(hero.contains("lineHeight = 29.sp"), "likedTitle lineHeight 29sp")
        assertTrue(hero.contains("fontSize = 17.sp"), "likedPlay icon 17sp")
        assertTrue(hero.contains("Alignment.Bottom"), "likedHero alignItems flex-end")
    }

    @Test
    @DisplayName("#41 F1: modal and player backdrops use exact ink alphas (0.55 / 0.45)")
    fun overlayAlphaFidelity() {
        val library = source("screens/LibraryScreen.kt")
        assertFalse(library.contains("0x99161513"), "modal backdrop must not hardcode 60% ink")
        assertTrue(library.contains(".background(PulseColors.overlay)"), "modal backdrop uses PulseColors.overlay (0.55)")

        val player = source("screens/PlayerScreen.kt")
        assertFalse(player.contains("0x80161513"), "player backdrops must not hardcode 50% ink")
        assertEquals(
            2,
            Regex(Regex.escape(".background(PulseColors.ink.copy(alpha = 0.45f))")).findAll(player).count(),
            "queue/sleep/focus backdrops use rgba(22,21,19,0.45)",
        )
    }

    @Test
    @DisplayName("#41 F24: player progress barHit and queue action pressed opacity are wired from specs")
    fun playerProgressHitAndQueueActionPressWiring() {
        val player = source("screens/PlayerScreen.kt")
        assertTrue(
            player.contains("graphicsLayer { alpha = QueueActionSpec.alpha(enabled, pressed) }"),
            "QueueAction must drive alpha through QueueActionSpec (0.6 pressed / 0.4 busy)",
        )
        assertTrue(
            player.contains("collectIsPressedAsState()"),
            "QueueAction must observe real press interaction state",
        )
        assertTrue(
            player.contains("placeable.placeRelative(0, -marginPx)"),
            "progress hit surface must apply negative marginVertical -4 around barHit",
        )
        assertTrue(
            Regex(Regex.escape(".padding(vertical = PlayerProgressSpec.HIT_PADDING_VERTICAL_DP.dp)"))
                .containsMatchIn(player),
            "progress hit surface padding must wrap the pointer input, not sit inside it",
        )
    }
}
