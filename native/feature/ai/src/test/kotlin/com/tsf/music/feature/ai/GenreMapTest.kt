package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.GenreExplorer as GenreCfg
import com.tsf.music.core.mindbeat.GENRE_PRIORS
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.math.hypot

class GenreMapTest {

    @Test
    @DisplayName("F26 · same genres + seed produce an identical bubble map")
    fun deterministicMap() {
        val a = genreMapLayout(null, GenreCfg.MAP_SEED)
        val b = genreMapLayout(null, GenreCfg.MAP_SEED)
        assertEquals(GENRE_PRIORS.size, a.size)
        for ((genre, bubble) in a) {
            val twin = b.getValue(genre)
            assertEquals(bubble.x, twin.x, 0.0, "$genre x")
            assertEquals(bubble.y, twin.y, 0.0, "$genre y")
            assertEquals(bubble.radius, twin.radius, 0.0, "$genre radius")
        }
        val moved = genreMapLayout(null, 777)
        assertTrue(a.keys.any { g -> a.getValue(g).x != moved.getValue(g).x || a.getValue(g).y != moved.getValue(g).y })
    }

    @Test
    @DisplayName("F26 · radii follow the prior energy literals and unknown keys get neutral 0.5")
    fun radiiAndNeutralFallback() {
        val map = genreMapLayout(null, GenreCfg.MAP_SEED)
        fun radius(g: String) = map.getValue(g).radius
        assertEquals(94.8, radius("metal"), 1e-5)
        assertEquals(76.6, radius("bollywood"), 1e-5)
        assertEquals(54.24, radius("sleep"), 1e-5)
        assertTrue(radius("metal") > radius("bollywood") && radius("bollywood") > radius("sleep"))

        val subset = genreMapLayout(listOf("metal", "not-a-genre"), 5)
        assertEquals(2, subset.size)
        assertEquals(94.8, subset.getValue("metal").radius, 1e-5)
        assertEquals(48 + 52 * 0.5, subset.getValue("not-a-genre").radius, 1e-5)
        assertEquals(0.5, subset.getValue("not-a-genre").energy)
        assertEquals(0.5, subset.getValue("not-a-genre").valence)
    }

    @Test
    @DisplayName("F26 · relaxation leaves every bubble inside the map and pairs separated")
    fun sanePhysics() {
        val map = genreMapLayout(null, GenreCfg.MAP_SEED)
        val bubbles = map.values.toList()
        for (b in bubbles) {
            assertTrue(b.x >= b.radius && b.x <= GenreCfg.SPACE - b.radius, "${b.genre} x in bounds")
            assertTrue(b.y >= b.radius && b.y <= GenreCfg.SPACE - b.radius, "${b.genre} y in bounds")
        }
        var worst = Double.POSITIVE_INFINITY
        for (i in bubbles.indices) {
            for (j in i + 1 until bubbles.size) {
                val a = bubbles[i]
                val b = bubbles[j]
                worst = Math.min(worst, hypot(a.x - b.x, a.y - b.y) - (a.radius + b.radius))
            }
        }
        assertTrue(worst > 0.0, "measured worst clearance $worst is positive")
    }

    @Test
    @DisplayName("F26 · mapToScreen is the exact affine zoom/pan transform")
    fun mapTransform() {
        val b = genreMapLayout(listOf("metal"), 5).getValue("metal")
        val at = mapToScreen(b, 1.0, 0.0, 0.0, 340.0)
        val scale = 340.0 / GenreCfg.SPACE
        assertEquals((b.x - b.radius) * scale, at.left, 1e-9)
        assertEquals((b.y - b.radius) * scale, at.top, 1e-9)
        assertEquals(b.radius * 2 * scale, at.size, 1e-9)

        val zoomed = mapToScreen(b, 2.0, 10.0, -20.0, 340.0)
        assertEquals((b.x - b.radius) * 2 * scale + 10.0, zoomed.left, 1e-9)
        assertEquals((b.y - b.radius) * 2 * scale - 20.0, zoomed.top, 1e-9)
    }

    @Test
    @DisplayName("F26 · art-miss is cached for the run ('' is honest known-no-art)")
    fun artProbeCache() {
        val cache = LinkedHashMap<String, String>()
        assertTrue(cachedGenreArt(cache, "lofi").needsProbe)
        storeGenreArt(cache, "lofi", null)
        val miss = cachedGenreArt(cache, "lofi")
        assertFalse(miss.needsProbe)
        assertEquals("", miss.uri)
        storeGenreArt(cache, "edm", "https://example.invalid/a.jpg")
        assertEquals("https://example.invalid/a.jpg", cachedGenreArt(cache, "edm").uri)
    }
}
