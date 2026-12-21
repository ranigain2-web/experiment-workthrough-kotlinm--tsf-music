package com.tsf.music

import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.mindbeat.pickSurprise
import com.tsf.music.core.mindbeat.seededRandom
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.theme.PaletteMath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * G2 — Determinism: seeded PRNG only (mulberry32 via [seededRandom]);
 * `Random` is banned in the engine, shuffle, visualizer, queue and
 * palette-fallback main paths; same inputs always replay the same outputs.
 */
class G2DeterminismTest {

    @DisplayName("G2: mulberry32 seededRandom replays the exact same sequence for the same seed")
    @Test
    fun seededRandomReplaysIdenticalSequences() {
        val first = seededRandom(1994L)
        val second = seededRandom(1994L)
        val seqA = (1..256).map { first() }
        val seqB = (1..256).map { second() }
        assertEquals(seqA, seqB)
        // All draws live in the unit interval.
        assertTrue(seqA.all { it in 0.0..1.0 })
        // A different seed produces a different stream.
        val third = seededRandom(7L)
        val seqC = (1..256).map { third() }
        assertNotEquals(seqA, seqC)
    }

    @DisplayName("G2: surprise pick is a pure replay of the same inputs (seeded internal PRNG)")
    @Test
    fun surprisePickReplaysDeterministically() {
        val now = 1_700_000_000_000L
        val profile: TasteProfile = emptyProfile(now)
        val session = com.tsf.music.core.mindbeat.SessionBrain(now)
        val catalog = (1..40).map { i ->
            Track(id = "t-$i", title = "Track $i", artist = "Artist $i", artwork = "", duration = 200.0, source = com.tsf.music.core.model.TrackSource.SAAVN)
        }
        val opts = com.tsf.music.core.mindbeat.SurpriseOpts(now = now)
        val a = pickSurprise(profile, session.state, catalog, opts)
        val b = pickSurprise(profile, session.state, catalog, opts)
        assertEquals(a?.id, b?.id)
    }

    @DisplayName("G2: palette fallback is deterministic for the same seed (never random)")
    @Test
    fun paletteFallbackReplaysIdentically() {
        val a = PaletteMath.fallbackPalette("seeded-track-key")
        val b = PaletteMath.fallbackPalette("seeded-track-key")
        assertEquals(a, b)
        assertNotEquals(a, PaletteMath.fallbackPalette("another-key"))
    }

    @DisplayName("G2: engine/shuffle/visualizer/queue/palette main paths contain no Random/Math.random")
    @Test
    fun bannedRandomSourcesAreAbsentFromDeterministicPaths() {
        val banned = Regex("\\b(kotlin\\.random\\.Random|java\\.util\\.Random|ThreadLocalRandom|Math\\.random)\\b")
        val paths = listOf(
            "core/mindbeat/src/main/kotlin",
            "core/audio/src/main/kotlin",
            "core/search/src/main/kotlin",
            "feature/core/src/main/kotlin/com/tsf/music/feature/core/theme",
            "feature/core/src/main/kotlin/com/tsf/music/feature/core/components",
        )
        val native = Path.of(System.getProperty("tsf.app.dir") ?: ".").parent ?: Path.of(".")
        val offenders = mutableListOf<String>()
        for (path in paths) {
            val dir = native.resolve(path)
            if (!Files.exists(dir)) continue
            Files.walk(dir).use { stream ->
                stream.filter { it.toFile().isFile && it.toString().endsWith(".kt") }.forEach { file ->
                    val text = File(file.toFile().absolutePath).readText()
                    // Strip comments so commented-out mentions don't count.
                    val code = text.replace(Regex("//[^\\n]*"), "").replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
                    if (banned.containsMatchIn(code)) offenders += file.toString()
                }
            }
        }
        assertEquals(emptyList<String>(), offenders, "banned RNG in deterministic main paths: $offenders")
    }
}
