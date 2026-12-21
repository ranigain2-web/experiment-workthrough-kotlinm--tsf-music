package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.GenreExplorer as GenreCfg
import com.tsf.music.core.mindbeat.GENRE_PRIORS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.math.hypot
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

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
    @DisplayName("F26 · empty genre list falls back to the full prior taxonomy while blank-only stays empty")
    fun emptyGenreListFallback() {
        val fallback = genreMapLayout(emptyList(), GenreCfg.MAP_SEED)
        assertEquals(genreMapLayout(null, GenreCfg.MAP_SEED), fallback)
        assertEquals(GENRE_PRIORS.keys, fallback.keys)
        assertTrue(genreMapLayout(listOf(""), GenreCfg.MAP_SEED).isEmpty())
        assertTrue(genreMapLayout(listOf("", "   ".trim()), GenreCfg.MAP_SEED).isEmpty())
        val mixed = genreMapLayout(listOf("", "metal", ""), 5)
        assertEquals(setOf("metal"), mixed.keys)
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

    @Test
    @DisplayName("F26 · pan clamps ±260dp and cumulative drag uses 0.15 damping")
    fun panAndZoomClamp() {
        val p = clampPan(999.0, -999.0)
        assertEquals(GenreCfg.PAN_CLAMP_PX.toDouble(), p.x)
        assertEquals(-GenreCfg.PAN_CLAMP_PX.toDouble(), p.y)
        assertEquals(PanOffset(0.0, 0.0), clampPan(Double.NaN, Double.POSITIVE_INFINITY))

        val dragged = panForDrag(PanOffset(10.0, -20.0), 200.0, -400.0)
        assertEquals(40.0, dragged.x, 1e-9)
        assertEquals(-80.0, dragged.y, 1e-9)
        // base + cumulative·damping is clamped on both axes
        val clamped = panForDrag(PanOffset(0.0, 0.0), 10_000.0, -10_000.0)
        assertEquals(260.0, clamped.x, 1e-9)
        assertEquals(-260.0, clamped.y, 1e-9)

        assertEquals(GenreCfg.MIN_ZOOM, clampZoom(0.1), 0.0)
        assertEquals(GenreCfg.MAX_ZOOM, clampZoom(9.0), 0.0)
        assertEquals(1.0, clampZoom(Double.NaN), 0.0)
        assertEquals(GenreCfg.MIN_ZOOM, clampZoom(GenreCfg.MIN_ZOOM), 0.0)
        assertEquals(GenreCfg.MAX_ZOOM, clampZoom(GenreCfg.MAX_ZOOM), 0.0)
    }

    @Test
    @DisplayName("F26 · pinch arms on the first two-finger move, scales on later moves, never divides by zero")
    fun pinchZoomMath() {
        val armed = pinchZoom(1.0, null, 100.0)!!
        assertEquals(1.0, armed.zoom, 0.0)
        assertEquals(100.0, armed.distance, 0.0)
        val zoomed = pinchZoom(1.0, 100.0, 200.0)!!
        assertEquals(2.0, zoomed.zoom, 0.0)
        assertEquals(200.0, zoomed.distance, 0.0)
        val capped = pinchZoom(2.5, 100.0, 200.0)!!
        assertEquals(GenreCfg.MAX_ZOOM, capped.zoom, 0.0)
        val floored = pinchZoom(1.0, 100.0, 10.0)!!
        assertEquals(GenreCfg.MIN_ZOOM, floored.zoom, 0.0)
        // degenerate distances re-arm instead of dividing by zero / producing NaN
        val zeroPrev = pinchZoom(1.5, 0.0, 50.0)!!
        assertEquals(1.5, zeroPrev.zoom, 0.0)
        assertEquals(50.0, zeroPrev.distance, 0.0)
        assertNull(pinchZoom(1.0, 100.0, Double.NaN))
    }

    @Test
    @DisplayName("F26 · tap gate is exactly travel ≤6dp AND elapsed ≤500ms")
    fun tapClassificationBoundaries() {
        assertTrue(isTapRelease(0.0, 0))
        assertTrue(isTapRelease(6.0, 500))
        assertFalse(isTapRelease(6.0001, 500))
        assertFalse(isTapRelease(6.0, 501))
        assertFalse(isTapRelease(0.0, -1))
        assertFalse(isTapRelease(Double.NaN, 100))
        assertFalse(isTapRelease(0.0, Long.MAX_VALUE))
    }

    @Test
    @DisplayName("F26 · hit test uses the shared mapToScreen transform and nearest center wins")
    fun hitTestUsesTransformAndNearestCenter() {
        val rock = GenreBubble("rock", 500.0, 500.0, 100.0, 0.5, 0.5)
        val pop = GenreBubble("pop", 520.0, 500.0, 100.0, 0.5, 0.5)
        val single = listOf(rock)
        // scale 340/1000: left=136 top=136 size=68 center=170,170 radius=34
        assertEquals(rock, hitTestGenre(single, 1.0, 0.0, 0.0, 170.0, 170.0))
        assertEquals(rock, hitTestGenre(single, 1.0, 0.0, 0.0, 204.0, 170.0))
        assertNull(hitTestGenre(single, 1.0, 0.0, 0.0, 204.01, 170.0))
        assertNull(hitTestGenre(single, 1.0, 0.0, 0.0, Double.NaN, 170.0))

        // zoom 2, pan (10,-20): scale 0.68, left=282 top=252 size=136 center=350,320
        assertEquals(rock, hitTestGenre(single, 2.0, 10.0, -20.0, 418.0, 320.0))
        assertNull(hitTestGenre(single, 2.0, 10.0, -20.0, 418.01, 320.0))

        val pair = listOf(rock, pop) // pop center = 170 + 20*0.34 = 176.8
        assertEquals(rock, hitTestGenre(pair, 1.0, 0.0, 0.0, 168.0, 170.0))
        assertEquals(pop, hitTestGenre(pair, 1.0, 0.0, 0.0, 176.0, 170.0))
    }

    @Test
    @DisplayName("F26 · gesture tracks cumulative pan, pinch zoom, and only taps within slop/time")
    fun gestureStateMachine() {
        val bubble = GenreBubble("rock", 500.0, 500.0, 100.0, 0.5, 0.5)
        val panGesture = GenreMapGesture(listOf(bubble))
        panGesture.down(1L, MapPoint(100.0, 100.0), 0L)
        panGesture.move(linkedMapOf(1L to MapPoint(300.0, 100.0)))
        assertEquals(30.0, panGesture.pan.x, 1e-9) // 200 * 0.15
        assertEquals(0.0, panGesture.pan.y, 1e-9)
        panGesture.move(linkedMapOf(1L to MapPoint(500.0, 100.0)))
        assertEquals(60.0, panGesture.pan.x, 1e-9) // cumulative 400 * 0.15, not accumulated twice
        assertNull(panGesture.lift(1L, MapPoint(500.0, 100.0), 100L))

        val tapGesture = GenreMapGesture(listOf(bubble))
        tapGesture.down(1L, MapPoint(170.0, 170.0), 1_000L)
        assertEquals(bubble, tapGesture.lift(1L, MapPoint(175.0, 170.0), 1_200L))

        val lateGesture = GenreMapGesture(listOf(bubble))
        lateGesture.down(1L, MapPoint(170.0, 170.0), 1_000L)
        assertNull(lateGesture.lift(1L, MapPoint(170.0, 170.0), 1_501L))

        val pinch = GenreMapGesture(listOf(bubble))
        pinch.down(1L, MapPoint(100.0, 100.0), 0L)
        pinch.down(2L, MapPoint(200.0, 100.0), 0L)
        pinch.move(linkedMapOf(1L to MapPoint(100.0, 100.0), 2L to MapPoint(200.0, 100.0)))
        assertEquals(1.0, pinch.zoom, 0.0) // first two-finger move only arms
        pinch.move(linkedMapOf(1L to MapPoint(50.0, 100.0), 2L to MapPoint(250.0, 100.0)))
        assertEquals(2.0, pinch.zoom, 1e-9) // 200/100
        pinch.move(linkedMapOf(1L to MapPoint(0.0, 100.0), 2L to MapPoint(300.0, 100.0)))
        assertEquals(GenreCfg.MAX_ZOOM, pinch.zoom, 1e-9) // 300/200 * 2 = 3
        assertNull(pinch.lift(1L, MapPoint(0.0, 100.0), 400L))
        pinch.move(linkedMapOf(2L to MapPoint(300.0, 100.0)))
        assertEquals(15.0, pinch.pan.x, 1e-9) // 100dp from its down point * 0.15
        assertNull(pinch.lift(2L, MapPoint(300.0, 100.0), 500L))
    }

    @Test
    @DisplayName("F26 · deterministic art probe seed and row count match TS vectors")
    fun artProbeSeedAndRows() {
        assertEquals(39595, genreArtProbeSeed("metal"))
        assertEquals(31676, genreArtProbeSeed("lofi"))
        assertEquals(3, genreArtProbeRows("metal"))
        assertEquals(3, genreArtProbeRows("lofi"))
        assertEquals(4, genreArtProbeRows("bollywood"))
        assertEquals(3, genreArtProbeRows("sleep"))
        assertEquals(3, genreArtProbeRows("not-a-genre"))
    }

    @Test
    @DisplayName("F26 · art probe resolves search → artist fallback, caches hits and misses, rethrows cancellation")
    fun artProbeOrchestration() = runBlocking {
        class RecordingSource(
            var searchResult: String? = null,
            var artistResult: String? = null,
            var searchFailure: Throwable? = null,
            var artistFailure: Throwable? = null,
        ) : GenreArtSource {
            val calls = mutableListOf<String>()
            override suspend fun searchArt(query: String, limit: Int): String? {
                calls += "search:$query:$limit"
                searchFailure?.let { throw it }
                return searchResult
            }
            override suspend fun artistArt(genre: String, limit: Int): String? {
                calls += "artist:$genre:$limit"
                artistFailure?.let { throw it }
                return artistResult
            }
        }

        val cache = LinkedHashMap<String, String>()
        val direct = RecordingSource(searchResult = "https://art/metal.jpg")
        assertEquals("https://art/metal.jpg", probeGenreArt(cache, "metal", direct))
        assertEquals(listOf("search:metal songs:3"), direct.calls)
        assertEquals("https://art/metal.jpg", cachedGenreArt(cache, "metal").uri)
        assertEquals("https://art/metal.jpg", probeGenreArt(cache, "metal", direct))
        assertEquals(1, direct.calls.size, "cached hit never re-probes")

        val fallback = RecordingSource(artistResult = "https://art/lofi.jpg")
        assertEquals("https://art/lofi.jpg", probeGenreArt(cache, "lofi", fallback))
        assertEquals(listOf("search:lofi songs:3", "artist:lofi:1"), fallback.calls)

        val searchFails = RecordingSource(searchFailure = IllegalStateException("offline"))
        assertEquals("", probeGenreArt(cache, "rock", searchFails))
        assertEquals(listOf("search:rock songs:3"), searchFails.calls, "search throw skips artist fallback")
        assertTrue(cache.containsKey("rock"))
        assertEquals("", cachedGenreArt(cache, "rock").uri)
        assertFalse(cachedGenreArt(cache, "rock").needsProbe)

        val artistFails = RecordingSource(artistFailure = IllegalStateException("catalog down"))
        assertEquals("", probeGenreArt(cache, "sleep", artistFails))
        assertTrue(cache.containsKey("sleep"))
        assertFalse(cachedGenreArt(cache, "sleep").needsProbe)

        val cancelled = RecordingSource(searchFailure = CancellationException("scope ended"))
        assertThrows(CancellationException::class.java) {
            runBlocking { probeGenreArt(cache, "edm", cancelled) }
        }
        assertFalse(cache.containsKey("edm"), "cancellation is never cached as an honest miss")

        val artistCancelled = RecordingSource(artistFailure = CancellationException("scope ended"))
        assertThrows(CancellationException::class.java) {
            runBlocking { probeGenreArt(cache, "jazz", artistCancelled) }
        }
        assertFalse(cache.containsKey("jazz"), "artist cancellation is never cached")

        cache["known-miss"] = ""
        val skipped = RecordingSource(searchResult = "should-not-run")
        assertEquals("", probeGenreArt(cache, "known-miss", skipped))
        assertTrue(skipped.calls.isEmpty(), "known miss is never re-probed")
    }

    @Test
    @DisplayName("F26 · art probe search/artist failures are reported at FINE with their causes")
    fun artProbeFailuresAreReported() = runBlocking {
        class FailingSource(
            val searchFailure: Throwable? = null,
            val artistFailure: Throwable? = null,
        ) : GenreArtSource {
            override suspend fun searchArt(query: String, limit: Int): String? {
                searchFailure?.let { throw it }
                return ""
            }

            override suspend fun artistArt(genre: String, limit: Int): String? {
                artistFailure?.let { throw it }
                return null
            }
        }

        val logger = Logger.getLogger("com.tsf.music.feature.ai.best-effort")
        val records = ArrayList<LogRecord>()
        val handler = object : Handler() {
            override fun publish(record: LogRecord) { records.add(record) }
            override fun flush() {}
            override fun close() {}
        }
        val oldLevel = logger.level
        logger.level = Level.FINE
        logger.addHandler(handler)
        try {
            val searchBoom = IllegalStateException("search down")
            val searchCache = LinkedHashMap<String, String>()
            assertEquals("", probeGenreArt(searchCache, "rock", FailingSource(searchFailure = searchBoom)))
            assertEquals(1, records.size)
            assertEquals(Level.FINE, records[0].level)
            assertTrue(records[0].message.contains("genre.art.search"))
            assertTrue(records[0].thrown === searchBoom)
            assertTrue(searchCache.containsKey("rock"))

            val artistBoom = IllegalStateException("artist down")
            val artistCache = LinkedHashMap<String, String>()
            assertEquals("", probeGenreArt(artistCache, "sleep", FailingSource(artistFailure = artistBoom)))
            assertEquals(2, records.size)
            assertEquals(Level.FINE, records[1].level)
            assertTrue(records[1].message.contains("genre.art.artistFallback"))
            assertTrue(records[1].thrown === artistBoom)
            assertTrue(artistCache.containsKey("sleep"))
        } finally {
            logger.removeHandler(handler)
            logger.level = oldLevel
        }
    }
}
