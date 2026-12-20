package com.tsf.music.core.audio

import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * D38 — Sing-along pure model, verbatim port of
 * `src/player/singalong.ts`.
 */
data class LrcLine(val tMs: Long, val text: String)

data class WordSpan(val word: String, val startMs: Long, val endMs: Long)

data class WordLine(val text: String, val tMs: Long, val endMs: Long, val words: List<WordSpan>)

data class KineticSpec(
    val fontSize: Double,
    val lineHeight: Double,
    val opacity: Double,
    val activeTint: String?,
)

object SingalongCore {
    private val STAMP = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,}))?]""")
    private val OFFSET = Regex("""^\[offset:\s*([+-]?\d+)\s*]$""", RegexOption.IGNORE_CASE)
    private val NEWLINE = Regex("""\r?\n""")
    private val WS_SPLIT = Regex("""\s+""")

    fun parseLrc(raw: String?): List<LrcLine> {
        if (raw.isNullOrEmpty()) return emptyList()
        val rawLines = raw.split(NEWLINE)
        var shiftMs = 0L
        for (rawLine in rawLines) {
            val m = OFFSET.find(rawLine.trim())
            if (m != null) shiftMs = m.groupValues[1].toLongOrNull() ?: 0L
        }
        val out = ArrayList<LrcLine>()
        for (rawLine in rawLines) {
            val line = rawLine.trim()
            if (line.isEmpty() || OFFSET.matches(line)) continue
            val stamps = ArrayList<Long>()
            for (m in STAMP.findAll(line)) {
                val min = m.groupValues[1].toIntOrNull() ?: continue
                val sec = m.groupValues[2].toIntOrNull() ?: continue
                val fracRaw = m.groupValues[3].take(3)
                val frac = if (fracRaw.isNotEmpty()) {
                    (fracRaw.toLongOrNull() ?: 0L).toDouble() / Math.pow(10.0, fracRaw.length.toDouble())
                } else {
                    0.0
                }
                stamps.add(Math.round((min * 60 + sec + frac) * 1000.0) + shiftMs)
            }
            if (stamps.isEmpty()) continue
            val text = STAMP.replace(line, "").trim()
            if (text.isEmpty()) continue
            for (t in stamps) out.add(LrcLine(tMs = t, text = text))
        }
        return out.sortedBy { it.tMs }
    }

    fun activeLrcIndex(lines: List<LrcLine>, positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        var lo = 0
        var hi = lines.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].tMs <= positionMs) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }

    fun withWordSpans(lines: List<LrcLine>, durationMs: Double? = null): List<WordLine> {
        return lines.mapIndexed { i, line ->
            val next = lines.getOrNull(i + 1)
            val tail = if (durationMs != null && durationMs.isFinite() && durationMs > 0.0) {
                Math.min(durationMs - line.tMs.toDouble(), KaraokeConfig.TAIL_MS)
            } else {
                KaraokeConfig.TAIL_MS
            }
            val endMs = if (next != null) {
                next.tMs
            } else {
                line.tMs + Math.max(0.0, tail).roundToLong()
            }
            WordLine(
                text = line.text,
                tMs = line.tMs,
                endMs = endMs,
                words = wordSpansOf(line.text, line.tMs, endMs),
            )
        }
    }

    private fun wordSpansOf(text: String, startMs: Long, endMs: Long): List<WordSpan> {
        val words = text.split(WS_SPLIT).filter { it.isNotEmpty() }
        val span = endMs - startMs
        if (words.size < 2 || !(span > 0L)) return emptyList()
        if (span < words.size) return emptyList()
        val totalChars = words.sumOf { it.length }
        val durs = IntArray(words.size) { i ->
            val len = words[i].length
            Math.max(1, floor((len.toDouble() / totalChars.toDouble()) * span.toDouble()).toInt())
        }
        var diff = span - durs.sum().toLong()
        val order = MutableList(words.size) { it }
        if (diff > 0L) {
            order.sortWith(compareByDescending<Int> { words[it].length.toDouble() / totalChars.toDouble() }
                .thenBy { it })
            var k = 0
            while (diff > 0L) {
                val idx = order[k % order.size]
                durs[idx] += 1
                k++
                diff--
            }
        } else if (diff < 0L) {
            order.sortWith(compareByDescending<Int> { durs[it] }.thenBy { it })
            var k = 0
            while (diff < 0L) {
                val idx = order[k % order.size]
                if (durs[idx] > 1) {
                    durs[idx] -= 1
                    diff += 1
                }
                k++
                if (k > order.size * (span + 1)) break
            }
        }
        val out = ArrayList<WordSpan>(words.size)
        var cursor = startMs
        for (i in words.indices) {
            out.add(WordSpan(word = words[i], startMs = cursor, endMs = cursor + durs[i]))
            cursor += durs[i]
        }
        return out
    }

    fun activeWord(line: WordLine, positionMs: Long): Int {
        if (line.words.isEmpty()) return -1
        if (positionMs < line.tMs || positionMs >= line.endMs) return -1
        var lo = 0
        var hi = line.words.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val w = line.words[mid]
            if (w.endMs <= positionMs) {
                lo = mid + 1
            } else if (w.startMs > positionMs) {
                hi = mid - 1
            } else {
                ans = mid
                break
            }
        }
        if (ans == -1) {
            var best = -1
            for (i in line.words.indices) {
                if (line.words[i].startMs <= positionMs) best = i else break
            }
            return best
        }
        return ans
    }

    fun kineticLineSpec(active: Boolean, tint: String?): KineticSpec = KineticSpec(
        fontSize = if (active) KineticConfig.ACTIVE_FONT_SIZE else KineticConfig.INACTIVE_FONT_SIZE,
        lineHeight = KineticConfig.LINE_HEIGHT,
        opacity = if (active) 1.0 else KineticConfig.INACTIVE_OPACITY,
        activeTint = if (active) tint else null,
    )

    fun kineticScrollTarget(activeIdx: Int, viewH: Double): Double =
        Math.max(0.0, activeIdx * KineticConfig.LINE_HEIGHT + KineticConfig.LINE_HEIGHT / 2.0 - viewH / 2.0)
}
