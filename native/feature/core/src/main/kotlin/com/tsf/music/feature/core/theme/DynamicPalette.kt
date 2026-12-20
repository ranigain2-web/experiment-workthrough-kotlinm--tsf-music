package com.tsf.music.feature.core.theme

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Dynamic palette engine — exact Kotlin port of `src/theme/dynamic.ts`.
 *
 * 4 bits/channel → 4096 buckets, alpha<128 skipped, luminance fences for
 * dominant and vibrant, deterministic curated fallbacks by FNV-1a seed,
 * LRU-64 cache (recency refreshed on put), in-flight dedupe, and a
 * never-rejecting extractor.
 */
data class DynamicPalette(
    val key: String,
    val dominant: String,
    val vibrant: String,
    val deep: String,
    val glow: String,
    val wash: String,
)

/** Decoded RGBA pixels (one byte each: r,g,b,a). */
class PixelImage(
    val width: Int,
    val height: Int,
    val rgba: ByteArray,
) {
    val pixelCount: Int get() = width * height
}

/** Feature-local decode seam (Coil/BitmapFactory lives outside this module). */
fun interface PulseArtworkDecoder {
    suspend fun decode(tinyUrl: String): PixelImage?
}

data class Rgb(val r: Double, val g: Double, val b: Double)

data class Hsl(val h: Double, val s: Double, val l: Double)

object PaletteMath {
    const val CACHE_MAX = 64

    val FALLBACKS: List<Pair<String, String>> = listOf(
        "#5B4BC4" to "#8B7CF6",
        "#B3542D" to "#FF9A62",
        "#8F2D56" to "#FF6B8A",
        "#1F6E6B" to "#4DE0C6",
        "#A67C1B" to "#FFC94D",
        "#3D5A98" to "#6FA8FF",
        "#7A3FD1" to "#C86DD7",
        "#2E7D4F" to "#5CE08A",
    )

    fun clamp(v: Double, min: Double, max: Double): Double = when {
        v < min -> min
        v > max -> max
        else -> v
    }

    /** JS `Number.prototype.toString` for the finite clamped values we emit. */
    private fun jsNumber(v: Double): String {
        if (v.isNaN()) return "NaN"
        if (v.isInfinite()) return if (v > 0) "Infinity" else "-Infinity"
        if (v == floor(v) && abs(v) < 9.0e15) return v.toLong().toString()
        return v.toString()
    }

    /** JS Math.round semantics (ties toward +∞), unlike Kotlin round-half-even. */
    private fun jsRound(v: Double): Double = floor(v + 0.5)

    private fun hexChannel(n: Double): String {
        val c = clamp(jsRound(n), 0.0, 255.0).toInt()
        return c.toString(16).padStart(2, '0')
    }

    fun hex(r: Double, g: Double, b: Double): String = "#${hexChannel(r)}${hexChannel(g)}${hexChannel(b)}"

    fun rgbFromHex(color: String): Rgb {
        val c = color.replace("#", "")
        return Rgb(
            r = c.substring(0, 2).toInt(16).toDouble(),
            g = c.substring(2, 4).toInt(16).toDouble(),
            b = c.substring(4, 6).toInt(16).toDouble(),
        )
    }

    /** hex → `rgba(r,g,b,clamp(alpha,0,1))`. */
    fun withAlpha(color: String, alpha: Double): String {
        val (r, g, b) = rgbFromHex(color)
        return "rgba(${r.toInt()},${g.toInt()},${b.toInt()},${jsNumber(clamp(alpha, 0.0, 1.0))})"
    }

    fun luminance(r: Double, g: Double, b: Double): Double = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0

    fun mixHex(a: String, b: String, t: Double): String {
        val aRgb = rgbFromHex(a)
        val bRgb = rgbFromHex(b)
        return hex(
            aRgb.r + (bRgb.r - aRgb.r) * t,
            aRgb.g + (bRgb.g - aRgb.g) * t,
            aRgb.b + (bRgb.b - aRgb.b) * t,
        )
    }

    fun rgbToHsl(r: Double, g: Double, b: Double): Hsl {
        val rr = r / 255.0
        val gg = g / 255.0
        val bb = b / 255.0
        val mx = max(rr, max(gg, bb))
        val mn = min(rr, min(gg, bb))
        val l = (mx + mn) / 2.0
        if (mx == mn) return Hsl(0.0, 0.0, l)
        val d = mx - mn
        val s = if (l > 0.5) d / (2.0 - mx - mn) else d / (mx + mn)
        val h = when (mx) {
            rr -> ((gg - bb) / d + (if (gg < bb) 6.0 else 0.0)) * 60.0
            gg -> ((bb - rr) / d + 2.0) * 60.0
            else -> ((rr - gg) / d + 4.0) * 60.0
        }
        return Hsl(h, s, l)
    }

    fun hslToRgb(h: Double, s: Double, l: Double): Rgb {
        val hh = (((h % 360.0) + 360.0) % 360.0) / 360.0
        if (s == 0.0) {
            val v = jsRound(l * 255.0)
            return Rgb(v, v, v)
        }
        val q = if (l < 0.5) l * (1.0 + s) else l + s - l * s
        val p = 2.0 * l - q
        fun conv(t: Double): Double {
            var tt = t
            if (tt < 0.0) tt += 1.0
            if (tt > 1.0) tt -= 1.0
            if (tt < 1.0 / 6.0) return p + (q - p) * 6.0 * tt
            if (tt < 1.0 / 2.0) return q
            if (tt < 2.0 / 3.0) return p + (q - p) * (2.0 / 3.0 - tt) * 6.0
            return p
        }
        return Rgb(
            jsRound(conv(hh + 1.0 / 3.0) * 255.0),
            jsRound(conv(hh) * 255.0),
            jsRound(conv(hh - 1.0 / 3.0) * 255.0),
        )
    }

    /** Spotify-style player wash: hue preserved, sat floor 0.55, L in [0.42, 0.60]. */
    fun boostForPlayer(color: String): String {
        val (r, g, b) = rgbFromHex(color)
        val hsl = rgbToHsl(r, g, b)
        val s2 = max(hsl.s, 0.55)
        val l2 = clamp(hsl.l, 0.42, 0.6)
        val out = hslToRgb(hsl.h, s2, l2)
        return hex(out.r, out.g, out.b)
    }

    /** Art-direction from raw dominant/vibrant hex colors. */
    fun paletteFrom(dominant: String, vibrant: String, key: String): DynamicPalette {
        val d = rgbFromHex(dominant)
        val v = rgbFromHex(vibrant)
        val dHsl = rgbToHsl(d.r, d.g, d.b)
        val vHsl = rgbToHsl(v.r, v.g, v.b)

        val gray = vHsl.s < 0.08 && dHsl.s < 0.08
        val glowH = if (gray) 215.0 else vHsl.h
        val glowS = if (gray) 0.32 else max(vHsl.s, 0.48)
        val glowL = clamp(vHsl.l, 0.58, 0.72)
        val glowRgb = hslToRgb(glowH, glowS, glowL)

        val deepH = if (dHsl.s > 0.14) dHsl.h else glowH
        val deepS = if (gray) 0.26 else clamp(max(dHsl.s, 0.3), 0.24, 0.55)
        val deepRgb = hslToRgb(deepH, deepS, 0.085)

        val washH = deepH
        val washS = if (gray) 0.38 else clamp(max(dHsl.s, 0.5), 0.42, 0.68)
        val washL = clamp(dHsl.l, 0.42, 0.54)
        val washRgb = hslToRgb(washH, washS, washL)

        return DynamicPalette(
            key = key,
            dominant = dominant,
            vibrant = vibrant,
            deep = hex(deepRgb.r, deepRgb.g, deepRgb.b),
            glow = hex(glowRgb.r, glowRgb.g, glowRgb.b),
            wash = hex(washRgb.r, washRgb.g, washRgb.b),
        )
    }

    /** FNV-1a over UTF-16 code units, unsigned 32-bit result. */
    fun hashSeed(seed: String): Long {
        var h = 2166136261L
        for (ch in seed) {
            h = h xor ch.code.toLong()
            h = (h * 16777619L) and 0xFFFFFFFFL
        }
        return h and 0xFFFFFFFFL
    }

    fun fallbackPalette(seed: String): DynamicPalette {
        val pair = FALLBACKS[(hashSeed(seed) % FALLBACKS.size).toInt()]
        return paletteFrom(pair.first, pair.second, "fallback-$seed")
    }

    /** Downgrade the CDN artwork URL to the tiny 50x50 variant. */
    fun tinyArtworkUrl(url: String): String = url
        .replaceFirst("500x500", "50x50")
        .replaceFirst("150x150", "50x50")
        .replaceFirst("100x100bb.jpg", "60x60bb.jpg")
        .replaceFirst(Regex("^http:"), "https:")

    /**
     * Quantize RGBA pixels into 4096 buckets and score dominant/vibrant.
     * Returns null when no opaque pixel exists.
     */
    fun quantize(data: ByteArray, pixelCount: Int): DynamicPalette? {
        val counts = IntArray(4096)
        val sumR = LongArray(4096)
        val sumG = LongArray(4096)
        val sumB = LongArray(4096)
        val satSum = FloatArray(4096)

        val n = min(pixelCount, data.size / 4)
        for (i in 0 until n) {
            val p = i * 4
            val a = data[p + 3].toInt() and 0xFF
            if (a < 128) continue
            val r = data[p].toInt() and 0xFF
            val g = data[p + 1].toInt() and 0xFF
            val b = data[p + 2].toInt() and 0xFF
            val idx = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
            counts[idx] += 1
            sumR[idx] += r.toLong()
            sumG[idx] += g.toLong()
            sumB[idx] += b.toLong()
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            satSum[idx] += if (mx == 0) 0f else (mx - mn).toFloat() / mx.toFloat()
        }

        var domScore = -1.0
        var domIdx = -1
        var vibScore = -1.0
        var vibIdx = -1

        for (i in 0 until 4096) {
            val c = counts[i]
            if (c == 0) continue
            val r = sumR[i].toDouble() / c
            val g = sumG[i].toDouble() / c
            val b = sumB[i].toDouble() / c
            val l = luminance(r, g, b)
            if (l < 0.05 || l > 0.96) continue
            val avgSat = satSum[i].toDouble() / c
            val dScore = c * (0.45 + avgSat * 0.8) * (1.0 - abs(l - 0.45) * 0.8)
            if (dScore > domScore) {
                domScore = dScore
                domIdx = i
            }
            if (l < 0.14 || l > 0.9) continue
            val vScore = sqrt(c.toDouble()) * (0.15 + avgSat * 3.4)
            if (vScore > vibScore) {
                vibScore = vScore
                vibIdx = i
            }
        }

        if (domIdx < 0 || vibIdx < 0) {
            for (i in 0 until 4096) {
                val c = counts[i]
                if (c == 0) continue
                if (domIdx < 0) domIdx = i
                vibIdx = i
            }
        }
        if (domIdx < 0 || vibIdx < 0 || counts[domIdx] == 0 || counts[vibIdx] == 0) return null

        fun avg(idx: Int, sums: LongArray): Double = sums[idx].toDouble() / counts[idx]
        val dominant = hex(avg(domIdx, sumR), avg(domIdx, sumG), avg(domIdx, sumB))
        val vibrant = hex(avg(vibIdx, sumR), avg(vibIdx, sumG), avg(vibIdx, sumB))
        return paletteFrom(dominant, vibrant, "art-$domIdx-$vibIdx")
    }
}

/**
 * Palette extractor with LRU-64 cache and in-flight dedupe. Decode/quantize
 * failures resolve to the deterministic fallback palette and cache it under
 * the artwork URL; coroutine cancellation propagates to waiters without
 * caching a fallback or stranding the shared in-flight entry.
 */
class PaletteExtractor(
    private val decoder: PulseArtworkDecoder,
    private val fallbackSeed: (String) -> String = { it },
) {
    private val lock = Any()
    private val cache = LinkedHashMap<String, DynamicPalette>()
    private val inFlight = HashMap<String, CompletableDeferred<DynamicPalette>>()

    val cacheSize: Int get() = synchronized(lock) { cache.size }

    private fun cacheGet(key: String): DynamicPalette? = synchronized(lock) { cache[key] }

    private fun cachePut(key: String, palette: DynamicPalette) {
        synchronized(lock) {
            cache.remove(key)
            cache[key] = palette
            while (cache.size > PaletteMath.CACHE_MAX) {
                val oldest = cache.keys.iterator().next()
                cache.remove(oldest)
            }
        }
    }

    suspend fun extract(artworkUrl: String, seed: String = fallbackSeed(artworkUrl)): DynamicPalette {
        cacheGet(artworkUrl)?.let { return it }
        val existing = synchronized(lock) { inFlight[artworkUrl] }
        if (existing != null) return existing.await()

        val fresh = CompletableDeferred<DynamicPalette>()
        val claimed = synchronized(lock) {
            if (inFlight.containsKey(artworkUrl)) {
                null
            } else {
                inFlight[artworkUrl] = fresh
                fresh
            }
        }
        if (claimed == null) {
            val shared = synchronized(lock) { inFlight[artworkUrl] }
            if (shared != null) return shared.await()
            return extract(artworkUrl, seed)
        }
        val created = claimed

        return try {
            val result = try {
                val tiny = PaletteMath.tinyArtworkUrl(artworkUrl)
                val image = decoder.decode(tiny)
                    ?: throw IllegalStateException("artwork decode returned null")
                if (image.rgba.isEmpty()) throw IllegalStateException("no colors")
                val quantized = PaletteMath.quantize(image.rgba, image.pixelCount)
                    ?: throw IllegalStateException("no colors")
                val derived = PaletteMath.paletteFrom(quantized.dominant, quantized.vibrant, artworkUrl)
                cachePut(artworkUrl, derived)
                derived
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val fb = PaletteMath.fallbackPalette(seed)
                cachePut(artworkUrl, fb)
                fb
            }
            created.complete(result)
            result
        } catch (failure: Throwable) {
            // Cancellation/errors must release waiters and never poison the cache.
            created.completeExceptionally(failure)
            throw failure
        } finally {
            synchronized(lock) {
                if (inFlight[artworkUrl] === created) inFlight.remove(artworkUrl)
            }
        }
    }

    /** Drop cached palettes (session reset / test isolation). */
    fun clear() {
        synchronized(lock) {
            cache.clear()
            inFlight.clear()
        }
    }
}
