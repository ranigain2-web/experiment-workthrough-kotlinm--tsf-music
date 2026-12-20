package com.tsf.music.feature.core.theme

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * F13/F14/F15 locks — literal expectations generated from the shipped
 * TypeScript (`src/theme/dynamic.ts`) so a Kotlin drift turns red.
 */
class PaletteTest {

    private fun rgba(vararg px: IntArray): ByteArray {
        val out = ByteArray(px.size * 4)
        px.forEachIndexed { i, p ->
            out[i * 4] = p[0].toByte()
            out[i * 4 + 1] = p[1].toByte()
            out[i * 4 + 2] = p[2].toByte()
            out[i * 4 + 3] = p[3].toByte()
        }
        return out
    }

    @DisplayName("F13: tinyArtworkUrl downgrades 500/150 to 50, 100bb to 60bb, http to https (first only)")
    @Test
    fun f13_tinyArtworkUrl_downgrades() {
        assertEquals(
            "https://a.b/50x50/foo.jpg",
            PaletteMath.tinyArtworkUrl("http://a.b/500x500/foo.jpg"),
        )
        assertEquals(
            "https://a.b/50x50/foo.jpg",
            PaletteMath.tinyArtworkUrl("https://a.b/150x150/foo.jpg"),
        )
        assertEquals(
            "https://a.b/60x60bb.jpg?x=1&y=100x100bb.jpg",
            PaletteMath.tinyArtworkUrl("https://a.b/100x100bb.jpg?x=1&y=100x100bb.jpg"),
        )
        assertEquals(
            "https://a.b/50x50/a500x500b.jpg",
            PaletteMath.tinyArtworkUrl("https://a.b/500x500/a500x500b.jpg"),
        )
        assertEquals(
            "https://x/170x170bb.jpg",
            PaletteMath.tinyArtworkUrl("http://x/170x170bb.jpg"),
        )
        assertEquals(
            "https://a.b/art.jpg",
            PaletteMath.tinyArtworkUrl("https://a.b/art.jpg"),
        )
    }

    @DisplayName("F13: FNV-1a hashSeed precomputed 32-bit literals (UTF-16 code units)")
    @Test
    fun f13_hashSeed_fnv1a_literals() {
        assertEquals(2166136261L, PaletteMath.hashSeed(""))
        assertEquals(3826002220L, PaletteMath.hashSeed("a"))
        assertEquals(440920331L, PaletteMath.hashSeed("abc"))
        assertEquals(3597787782L, PaletteMath.hashSeed("seed-1"))
        assertEquals(3409036472L, PaletteMath.hashSeed("\uD83D\uDE00"))
        assertEquals(2412414209L, PaletteMath.hashSeed("a\uD83D\uDE00b"))
    }

    @DisplayName("F13: fallbackPalette matches TS literals for curated FNV-1a seeds")
    @Test
    fun f13_fallbackPalette_literals() {
        assertEquals(
            DynamicPalette(
                key = "fallback-",
                dominant = "#3D5A98",
                vibrant = "#6FA8FF",
                deep = "#0c121f",
                glow = "#6fa8ff",
                wash = "#3658a1",
            ),
            PaletteMath.fallbackPalette(""),
        )
        assertEquals(
            DynamicPalette(
                key = "fallback-a",
                dominant = "#A67C1B",
                vibrant = "#FFC94D",
                deep = "#221a0a",
                glow = "#ffc94d",
                wash = "#b48822",
            ),
            PaletteMath.fallbackPalette("a"),
        )
        assertEquals(
            DynamicPalette(
                key = "fallback-tum-hi-ho",
                dominant = "#1F6E6B",
                vibrant = "#4DE0C6",
                deep = "#0a2221",
                glow = "#4de0c6",
                wash = "#2fa7a3",
            ),
            PaletteMath.fallbackPalette("tum-hi-ho"),
        )
        assertEquals(
            DynamicPalette(
                key = "fallback-test",
                dominant = "#3D5A98",
                vibrant = "#6FA8FF",
                deep = "#0c121f",
                glow = "#6fa8ff",
                wash = "#3658a1",
            ),
            PaletteMath.fallbackPalette("test"),
        )
        assertEquals(
            DynamicPalette(
                key = "fallback-foo",
                dominant = "#2E7D4F",
                vibrant = "#5CE08A",
                deep = "#0c2014",
                glow = "#5ce08a",
                wash = "#36a162",
            ),
            PaletteMath.fallbackPalette("foo"),
        )
        assertEquals(
            DynamicPalette(
                key = "fallback-seed-1",
                dominant = "#7A3FD1",
                vibrant = "#C86DD7",
                deep = "#130a22",
                glow = "#c86dd7",
                wash = "#7a3fd1",
            ),
            PaletteMath.fallbackPalette("seed-1"),
        )
        // all eight curated pairs participate by hash mod 8
        val hits = (0 until 64).map { PaletteMath.fallbackPalette("seed-$it").dominant }.toSet()
        assertEquals(8, hits.size)
    }

    @DisplayName("F13: quantize 4096 buckets alpha<128 skip + dominant/vibrant scores (literal)")
    @Test
    fun f13_quantize_literals() {
        val reds = rgba(
            intArrayOf(200, 40, 40, 255),
            intArrayOf(200, 40, 40, 255),
            intArrayOf(200, 40, 40, 255),
            intArrayOf(200, 40, 40, 255),
        )
        assertEquals(
            DynamicPalette(
                key = "art-3106-3106",
                dominant = "#c82828",
                vibrant = "#c82828",
                deep = "#220a0a",
                glow = "#db4c4c",
                wash = "#c82828",
            ),
            PaletteMath.quantize(reds, 4),
        )

        val mixed = rgba(
            intArrayOf(220, 40, 40, 255),
            intArrayOf(220, 40, 40, 255),
            intArrayOf(220, 40, 40, 255),
            intArrayOf(40, 200, 60, 255),
            intArrayOf(40, 200, 60, 255),
            intArrayOf(30, 60, 210, 255),
        )
        assertEquals(
            DynamicPalette(
                key = "art-3362-3362",
                dominant = "#dc2828",
                vibrant = "#dc2828",
                deep = "#220a0a",
                glow = "#e14747",
                wash = "#d72d2d",
            ),
            PaletteMath.quantize(mixed, 6),
        )

        val lowLumVib = rgba(
            intArrayOf(180, 220, 240, 255),
            intArrayOf(180, 220, 240, 255),
            intArrayOf(240, 100, 100, 255),
        )
        assertEquals(
            DynamicPalette(
                key = "art-3039-3942",
                dominant = "#b4dcf0",
                vibrant = "#f06464",
                deep = "#0a1a22",
                glow = "#f06464",
                wash = "#3ca4d8",
            ),
            PaletteMath.quantize(lowLumVib, 3),
        )
    }

    @DisplayName("F13: quantize skips alpha<128 (127 excluded, 128 included) and returns null when all transparent")
    @Test
    fun f13_quantize_alphaSkip() {
        val transparent = rgba(
            intArrayOf(255, 0, 0, 0),
            intArrayOf(0, 255, 0, 10),
            intArrayOf(0, 0, 255, 127),
        )
        assertNull(PaletteMath.quantize(transparent, 3))

        val alpha127 = rgba(
            intArrayOf(255, 0, 0, 255),
            intArrayOf(0, 0, 255, 127),
            intArrayOf(0, 0, 255, 127),
        )
        assertEquals(
            DynamicPalette(
                key = "art-3840-3840",
                dominant = "#ff0000",
                vibrant = "#ff0000",
                deep = "#220a0a",
                glow = "#ff2929",
                wash = "#d62929",
            ),
            PaletteMath.quantize(alpha127, 3),
        )

        val alpha128 = rgba(
            intArrayOf(255, 0, 0, 255),
            intArrayOf(0, 0, 255, 128),
            intArrayOf(0, 0, 255, 128),
        )
        assertEquals(
            DynamicPalette(
                key = "art-15-3840",
                dominant = "#0000ff",
                vibrant = "#ff0000",
                deep = "#0a0a22",
                glow = "#ff2929",
                wash = "#2929d6",
            ),
            PaletteMath.quantize(alpha128, 3),
        )
    }

    @DisplayName("F13: luminance fences and frequency fallback (first for dominant, last nonzero for vibrant)")
    @Test
    fun f13_quantize_fencesAndFrequencyFallback() {
        // all black: l < 0.05, fallback loop picks bucket 0 for both
        val black = rgba(intArrayOf(0, 0, 0, 255), intArrayOf(0, 0, 0, 255))
        assertEquals(
            DynamicPalette(
                key = "art-0-0",
                dominant = "#000000",
                vibrant = "#000000",
                deep = "#10151b",
                glow = "#728eb6",
                wash = "#426494",
            ),
            PaletteMath.quantize(black, 2),
        )

        // blown-out white: l > 0.96, fallback picks bucket 4095
        val white = rgba(intArrayOf(255, 255, 255, 255))
        assertEquals(
            DynamicPalette(
                key = "art-4095-4095",
                dominant = "#ffffff",
                vibrant = "#ffffff",
                deep = "#10151b",
                glow = "#a1b4ce",
                wash = "#5d82b6",
            ),
            PaletteMath.quantize(white, 1),
        )

        // dominant survives (all l in .05–.14) but vibrant is fenced out:
        // dominant stays bucket 0; vibrant falls back to the LAST nonzero (546)
        val darkBuckets = rgba(
            intArrayOf(14, 14, 14, 255),
            intArrayOf(14, 14, 14, 255),
            intArrayOf(14, 14, 14, 255),
            intArrayOf(14, 14, 14, 255),
            intArrayOf(14, 14, 14, 255),
            intArrayOf(14, 14, 14, 255),
            intArrayOf(14, 14, 14, 255),
            intArrayOf(14, 14, 14, 255),
            intArrayOf(14, 14, 14, 255),
            intArrayOf(14, 14, 14, 255),
            intArrayOf(35, 35, 35, 255),
        )
        assertEquals(
            DynamicPalette(
                key = "art-0-546",
                dominant = "#0e0e0e",
                vibrant = "#232323",
                deep = "#10151b",
                glow = "#728eb6",
                wash = "#426494",
            ),
            PaletteMath.quantize(darkBuckets, 11),
        )
    }

    @DisplayName("F14: withAlpha/mixHex/boostForPlayer literal results")
    @Test
    fun f14_math_literals() {
        assertEquals("rgba(91,75,196,0.5)", PaletteMath.withAlpha("#5B4BC4", 0.5))
        assertEquals("rgba(255,154,98,1)", PaletteMath.withAlpha("#FF9A62", 2.0))
        assertEquals("rgba(143,45,86,0)", PaletteMath.withAlpha("#8F2D56", -1.0))

        assertEquals("#5e6f80", PaletteMath.mixHex("#112233", "#AABBCC", 0.5))
        assertEquals("#404040", PaletteMath.mixHex("#000000", "#FFFFFF", 0.25))

        assertEquals("#b3542d", PaletteMath.boostForPlayer("#B3542D"))
        assertEquals("#47c9c9", PaletteMath.boostForPlayer("#809090"))
        assertEquals("#5746c9", PaletteMath.boostForPlayer("#5B4BC4"))
    }

    @DisplayName("F14: rgbToHsl/hslToRgb and paletteFrom gray/chromatic literals")
    @Test
    fun f14_hslAndPaletteFrom_literals() {
        val red = PaletteMath.rgbToHsl(200.0, 40.0, 40.0)
        assertEquals(Hsl(0.0, 2.0 / 3.0, 0.47058823529411764), red)
        assertEquals(Rgb(166.0, 48.0, 48.0), PaletteMath.hslToRgb(0.0, 0.55, 0.42))
        assertEquals(Hsl(0.0, 0.0, 0.5019607843137255), PaletteMath.rgbToHsl(128.0, 128.0, 128.0))

        assertEquals(
            DynamicPalette(
                key = "gray",
                dominant = "#808080",
                vibrant = "#808080",
                deep = "#10151b",
                glow = "#728eb6",
                wash = "#5078b0",
            ),
            PaletteMath.paletteFrom("#808080", "#808080", "gray"),
        )
        assertEquals(
            DynamicPalette(
                key = "one-gray",
                dominant = "#808080",
                vibrant = "#6FA8FF",
                deep = "#0f141c",
                glow = "#6fa8ff",
                wash = "#4173c0",
            ),
            PaletteMath.paletteFrom("#808080", "#6FA8FF", "one-gray"),
        )
        assertEquals(
            DynamicPalette(
                key = "chroma",
                dominant = "#c82828",
                vibrant = "#28c83c",
                deep = "#220a0a",
                glow = "#4cdb5e",
                wash = "#c82828",
            ),
            PaletteMath.paletteFrom("#c82828", "#28c83c", "chroma"),
        )

        val pairExpectations = listOf(
            Triple("#5B4BC4", "#8B7CF6", DynamicPalette("k", "#5B4BC4", "#8B7CF6", "#0e0b21", "#8979f6", "#5b4bc4")),
            Triple("#B3542D", "#FF9A62", DynamicPalette("k", "#B3542D", "#FF9A62", "#22110a", "#ff9a62", "#b3542d")),
            Triple("#8F2D56", "#FF6B8A", DynamicPalette("k", "#8F2D56", "#FF6B8A", "#210a14", "#ff6b8a", "#a33362")),
            Triple("#1F6E6B", "#4DE0C6", DynamicPalette("k", "#1F6E6B", "#4DE0C6", "#0a2221", "#4de0c6", "#2fa7a3")),
            Triple("#A67C1B", "#FFC94D", DynamicPalette("k", "#A67C1B", "#FFC94D", "#221a0a", "#ffc94d", "#b48822")),
            Triple("#3D5A98", "#6FA8FF", DynamicPalette("k", "#3D5A98", "#6FA8FF", "#0c121f", "#6fa8ff", "#3658a1")),
            Triple("#7A3FD1", "#C86DD7", DynamicPalette("k", "#7A3FD1", "#C86DD7", "#130a22", "#c86dd7", "#7a3fd1")),
            Triple("#2E7D4F", "#5CE08A", DynamicPalette("k", "#2E7D4F", "#5CE08A", "#0c2014", "#5ce08a", "#36a162")),
        )
        for ((d, v, expected) in pairExpectations) {
            assertEquals(expected, PaletteMath.paletteFrom(d, v, "k"))
        }
    }

    private val redPixel = PixelImage(1, 1, byteArrayOf(200.toByte(), 40, 40, 255.toByte()))
    private val expectedExtracted = DynamicPalette(
        key = "https://cdn.test/500x500/one.jpg",
        dominant = "#c82828",
        vibrant = "#c82828",
        deep = "#220a0a",
        glow = "#db4c4c",
        wash = "#c82828",
    )

    @DisplayName("F15: extract decodes the tiny URL, rekeys to artworkUrl, and caches the result")
    @Test
    fun f15_extract_decodesAndCaches() = runBlocking {
        val decoded = ArrayList<String>()
        val extractor = PaletteExtractor(decoder = { url ->
            decoded += url
            redPixel
        })
        val url = "https://cdn.test/500x500/one.jpg"
        val first = extractor.extract(url)
        assertEquals(expectedExtracted, first)
        assertEquals(listOf("https://cdn.test/50x50/one.jpg"), decoded)
        assertEquals(1, extractor.cacheSize)

        val second = extractor.extract(url)
        assertEquals(first, second)
        assertEquals(1, decoded.size)
    }

    @DisplayName("F15: extract never rejects — decode failure/null/transparent resolve to fallback cached under artworkUrl")
    @Test
    fun f15_extract_neverRejects() = runBlocking {
        var calls = 0
        val throwing = PaletteExtractor(decoder = { calls += 1; throw IllegalStateException("network down") })
        val failing = throwing.extract("https://cdn.test/broken.jpg")
        assertEquals(PaletteMath.fallbackPalette("https://cdn.test/broken.jpg"), failing)
        assertEquals("fallback-https://cdn.test/broken.jpg", failing.key)
        assertEquals(failing, throwing.extract("https://cdn.test/broken.jpg"))
        assertEquals(1, calls)

        var nullCalls = 0
        val nullDecoder = PaletteExtractor(decoder = { url -> nullCalls += 1; null }, fallbackSeed = { "s-$it" })
        val nullResult = nullDecoder.extract("u")
        assertEquals(PaletteMath.fallbackPalette("s-u"), nullResult)
        assertEquals(nullResult, nullDecoder.extract("u"))
        assertEquals(1, nullCalls)

        var transparentCalls = 0
        val transparent = PaletteExtractor(decoder = { url ->
            transparentCalls += 1
            PixelImage(1, 1, byteArrayOf(255.toByte(), 0, 0, 0))
        })
        val transparentResult = transparent.extract("u2", "seed-u2")
        assertEquals(PaletteMath.fallbackPalette("seed-u2"), transparentResult)
        assertEquals(transparentResult, transparent.extract("u2", "seed-u2"))
        assertEquals(1, transparentCalls)
    }

    @DisplayName("F15: concurrent extract calls share ONE decode (in-flight dedupe) and clear after")
    @Test
    fun f15_extract_inFlightDedupe() = runBlocking {
        val gate = CompletableDeferred<PixelImage>()
        var calls = 0
        val extractor = PaletteExtractor(decoder = { _ ->
            calls += 1
            gate.await()
        })
        val a = async { extractor.extract("in-flight-url") }
        yield()
        val b = async { extractor.extract("in-flight-url") }
        yield()
        assertEquals(1, calls)
        gate.complete(redPixel)
        val (ra, rb) = awaitAllResults(a, b)
        assertEquals(ra, rb)
        assertEquals("in-flight-url", ra.key)
        assertEquals(1, calls)
        // in-flight entry cleaned up: a forced miss (new extractor is separate;
        // verify cache hit repeats without calling decoder)
        assertEquals(ra, extractor.extract("in-flight-url"))
        assertEquals(1, calls)
    }

    private suspend fun awaitAllResults(
        a: kotlinx.coroutines.Deferred<DynamicPalette>,
        b: kotlinx.coroutines.Deferred<DynamicPalette>,
    ): Pair<DynamicPalette, DynamicPalette> = a.await() to b.await()

    @DisplayName("F15: cancelling the in-flight extract cancels waiters, clears in-flight, and never caches fallback")
    @Test
    fun f15_extract_cancellationPropagates() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<PixelImage>()
        var calls = 0
        val extractor = PaletteExtractor(decoder = { _ ->
            calls += 1
            started.complete(Unit)
            release.await()
        })
        val url = "https://cdn.test/500x500/one.jpg"
        val leader = async { extractor.extract(url) }
        started.await()
        val waiter = async { extractor.extract(url) }
        yield()
        assertEquals(1, calls)

        leader.cancelAndJoin()
        val leaderError = runCatching { leader.await() }.exceptionOrNull()
        assertTrue(leaderError is CancellationException, "leader must be cancelled, got $leaderError")
        val waiterError = withTimeout(1_000) {
            runCatching { waiter.await() }.exceptionOrNull()
        }
        assertTrue(waiterError is CancellationException, "waiter must be cancelled, got $waiterError")
        assertEquals(0, extractor.cacheSize)

        // In-flight entry was released and no fallback was cached: a retry decodes again.
        release.complete(redPixel)
        assertEquals(expectedExtracted, extractor.extract(url))
        assertEquals(2, calls)
        assertEquals(1, extractor.cacheSize)
        assertFalse(extractor.extract(url) === PaletteMath.fallbackPalette(url))
    }

    @DisplayName("F15: LRU-64 cache evicts oldest put key and hit does not call decoder")
    @Test
    fun f15_lru64_eviction() = runBlocking {
        val seen = ArrayList<String>()
        val extractor = PaletteExtractor(decoder = { url ->
            seen += url
            redPixel
        })
        for (i in 0 until 64) {
            extractor.extract("u$i")
            assertEquals(minOf(i + 1, 64), extractor.cacheSize)
        }
        assertEquals(64, extractor.cacheSize)
        // all 64 hits -> no new decode
        for (i in 0 until 64) extractor.extract("u$i")
        assertEquals(64, seen.size)

        // 65th distinct key evicts u0 (oldest)
        extractor.extract("u64")
        assertEquals(64, extractor.cacheSize)
        assertEquals(1, seen.count { it == "u0" })
        // u0 was evicted, so re-requesting it decodes again and evicts u1
        extractor.extract("u0")
        assertEquals(2, seen.count { it == "u0" })
        assertEquals(64, extractor.cacheSize)

        // u1 was the oldest after u0's re-put, so it decodes once more
        val beforeU1 = seen.count { it == "u1" }
        extractor.extract("u1")
        assertEquals(beforeU1 + 1, seen.count { it == "u1" })
        assertEquals(64, extractor.cacheSize)
        // u2 is now evicted as well
        val beforeU2 = seen.count { it == "u2" }
        extractor.extract("u2")
        assertEquals(beforeU2 + 1, seen.count { it == "u2" })
    }
}
