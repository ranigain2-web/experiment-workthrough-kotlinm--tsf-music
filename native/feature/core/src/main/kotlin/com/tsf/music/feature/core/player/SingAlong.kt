package com.tsf.music.feature.core.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.CssColor
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

data class LrcLine(val tMs: Long, val text: String)

data class WordSpan(val word: String, val startMs: Long, val endMs: Long)

data class WordLine(
    val text: String,
    val tMs: Long,
    val endMs: Long,
    val words: List<WordSpan>,
)

object Kinetic {
    const val ACTIVE_FONT_SIZE = 24
    const val INACTIVE_FONT_SIZE = 14
    const val LINE_HEIGHT = 40
    const val INACTIVE_OPACITY = 0.38
    const val VIEW_HEIGHT_DP = 190
    const val TAIL_MS = 6000L
}

object Karaoke {
    const val ACTIVE_WORD_FONT_SIZE = 28
    const val SUNG_DIM = 0.75
    const val UPCOMING_LIFT = 0.12
    const val TAIL_MS = 6000L
}

data class KineticSpec(
    val fontSize: Int,
    val lineHeight: Int,
    val opacity: Double,
    val activeTint: String?,
)

private val OFFSET_REGEX = Regex("^\\[offset:\\s*([+-]?\\d+)\\s*\\]$", RegexOption.IGNORE_CASE)
private val STAMP_REGEX = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,}))?\\]")

private fun jsRound(v: Double): Long = Math.round(v)

/**
 * Parse LRC: `[offset:+N]` shifts the entire timeline (positive = later,
 * last tag wins), fractions truncate to 3 digits, multiple stamps expand,
 * metadata/stamp-only lines drop, stable sort by time.
 */
fun parseLrc(raw: String?): List<LrcLine> {
    if (raw.isNullOrEmpty()) return emptyList()
    val rawLines = raw.split(Regex("\\r?\\n"))
    var shiftMs = 0L
    for (rawLine in rawLines) {
        val off = OFFSET_REGEX.matchEntire(rawLine.trim())
        if (off != null) shiftMs = off.groupValues[1].toLong()
    }
    val out = ArrayList<LrcLine>()
    for (rawLine in rawLines) {
        val line = rawLine.trim()
        if (line.isEmpty() || OFFSET_REGEX.matches(line)) continue
        val stamps = ArrayList<Long>()
        for (m in STAMP_REGEX.findAll(line)) {
            val min = m.groupValues[1].toLong()
            val sec = m.groupValues[2].toLong()
            val fracRaw = m.groupValues[3].take(3)
            val frac = if (fracRaw.isNotEmpty()) fracRaw.toDouble() / 10.0.pow(fracRaw.length) else 0.0
            stamps += jsRound((min * 60 + sec + frac) * 1000.0) + shiftMs
        }
        if (stamps.isEmpty()) continue
        val text = STAMP_REGEX.replace(line, "").trim()
        if (text.isEmpty()) continue
        for (tMs in stamps) out += LrcLine(tMs, text)
    }
    return out.sortedBy { it.tMs }
}

/** Index of the line active at `positionMs` (-1 before the first stamp). */
fun activeLrcIndex(lines: List<LrcLine>, positionMs: Long): Int {
    if (lines.isEmpty()) return -1
    var lo = 0
    var hi = lines.lastIndex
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

/** Uniform-height kinetic typography spec for one lyric row. */
fun kineticLineSpec(active: Boolean, tint: String?): KineticSpec = KineticSpec(
    fontSize = if (active) Kinetic.ACTIVE_FONT_SIZE else Kinetic.INACTIVE_FONT_SIZE,
    lineHeight = Kinetic.LINE_HEIGHT,
    opacity = if (active) 1.0 else Kinetic.INACTIVE_OPACITY,
    activeTint = if (active) tint else null,
)

/** Auto-scroll target centering the active line. */
fun kineticScrollTarget(activeIdx: Int, viewH: Double): Double =
    max(0.0, activeIdx * Kinetic.LINE_HEIGHT + Kinetic.LINE_HEIGHT / 2.0 - viewH / 2.0)

/** Attach a line span (next stamp / tail) and word timeline to every line. */
fun withWordSpans(lines: List<LrcLine>, durationMs: Double? = null): List<WordLine> =
    lines.mapIndexed { i, line ->
        val next = lines.getOrNull(i + 1)
        val tail = if (durationMs != null && durationMs.isFinite() && durationMs > 0.0) {
            min(durationMs - line.tMs, Karaoke.TAIL_MS.toDouble())
        } else {
            Karaoke.TAIL_MS.toDouble()
        }
        val endMs = next?.tMs ?: (line.tMs + max(0.0, tail).toLong())
        WordLine(
            text = line.text,
            tMs = line.tMs,
            endMs = endMs,
            words = wordSpansOf(line.text, line.tMs, endMs),
        )
    }

private fun wordSpansOf(text: String, startMs: Long, endMs: Long): List<WordSpan> {
    val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
    val span = endMs - startMs
    if (words.size < 2 || span <= 0) return emptyList()
    if (span < words.size) return emptyList()
    val totalChars = words.sumOf { it.length }
    val durs = LongArray(words.size) { i ->
        max(1L, Math.floor((words[i].length.toDouble() / totalChars) * span).toLong())
    }
    var diff = span - durs.sum()
    val order = words.indices.toList()
    if (diff > 0) {
        val sorted = order.sortedWith(
            compareByDescending<Int> { words[it].length.toDouble() / totalChars }
                .thenBy { it },
        )
        var k = 0
        while (diff > 0) {
            durs[sorted[k % sorted.size]] += 1
            diff -= 1
            k += 1
        }
    } else if (diff < 0) {
        val sorted = order.sortedWith(
            compareByDescending<Int> { durs[it] }.thenBy { it },
        )
        var k = 0
        while (diff < 0) {
            val i = sorted[k % sorted.size]
            if (durs[i] > 1) {
                durs[i] -= 1
                diff += 1
            }
            k += 1
        }
    }
    val out = ArrayList<WordSpan>(words.size)
    var cursor = startMs
    for (i in words.indices) {
        out += WordSpan(words[i], cursor, cursor + durs[i])
        cursor += durs[i]
    }
    return out
}

/** Index of the word being sung at `positionMs`; -1 outside/degraded. */
fun activeWord(line: WordLine, positionMs: Long): Int {
    if (line.words.isEmpty()) return -1
    if (positionMs < line.tMs || positionMs >= line.endMs) return -1
    var lo = 0
    var hi = line.words.lastIndex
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
    if (ans != -1) return ans
    var best = -1
    for (i in line.words.indices) {
        if (line.words[i].startMs <= positionMs) best = i else break
    }
    return best
}

/**
 * SingAlong karaoke card: 190dp view, auto-scroll on active line change,
 * active line in palette tint, word-level highlight inside a full span.
 */
@Composable
fun SingAlong(
    lines: List<LrcLine>,
    positionMs: Long,
    onSeek: (Double) -> Unit,
    modifier: Modifier = Modifier,
    tint: String? = null,
) {
    val wordLines = remember(lines) { withWordSpans(lines) }
    val activeIdx = activeLrcIndex(lines, positionMs)
    val wordIdx = if (activeIdx >= 0) activeWord(wordLines[activeIdx], positionMs) else -1
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    LaunchedEffect(activeIdx) {
        val targetDp = kineticScrollTarget(activeIdx, Kinetic.VIEW_HEIGHT_DP.toDouble())
        scroll.scrollTo(with(density) { targetDp.dp.roundToPx() })
    }
    Box(modifier = modifier) {
        Column(
            modifier = Modifier
                .height(Kinetic.VIEW_HEIGHT_DP.dp)
                .verticalScroll(scroll)
                .testTag("singalong-scroll"),
        ) {
            wordLines.forEachIndexed { i, line ->
                val active = i == activeIdx
                val spec = kineticLineSpec(active, tint)
                val showWords = active && wordIdx >= 0 && line.words.isNotEmpty()
                val rowModifier = Modifier
                    .height(Kinetic.LINE_HEIGHT.dp)
                    .clickable { onSeek(line.tMs / 1000.0) }
                    .semantics { contentDescription = "Jump to ${line.text}" }
                    .then(if (active) Modifier.testTag("singalong-active") else Modifier)
                Box(rowModifier.padding(horizontal = 18.dp)) {
                    if (showWords) {
                        val tintColor = spec.activeTint?.let { CssColor.parse(it) } ?: PulseColors.ink
                        val annotated = buildAnnotatedString {
                            line.words.forEachIndexed { wi, w ->
                                if (wi > 0) append(" ")
                                val sung = wi < wordIdx
                                val current = wi == wordIdx
                                val color = if (current) {
                                    tintColor
                                } else {
                                    PulseColors.ink.copy(
                                        alpha = if (sung) Karaoke.SUNG_DIM.toFloat()
                                        else (Kinetic.INACTIVE_OPACITY + Karaoke.UPCOMING_LIFT).toFloat(),
                                    )
                                }
                                withStyle(
                                    SpanStyle(
                                        color = if (current) tintColor.copy(alpha = 1f) else color,
                                        fontSize = (if (current) Karaoke.ACTIVE_WORD_FONT_SIZE else spec.fontSize).sp,
                                    ),
                                ) { append(w.word) }
                            }
                        }
                        Text(
                            text = annotated,
                            modifier = Modifier.testTag("karaoke-active-line"),
                            fontFamily = PulseFonts.archivo,
                            lineHeight = Kinetic.LINE_HEIGHT.sp,
                            maxLines = 1,
                            color = PulseColors.ink,
                        )
                    } else {
                        val color = spec.activeTint?.let { CssColor.parse(it) }
                            ?: (if (active) PulseColors.ink else PulseColors.ink40)
                        Text(
                            text = line.text,
                            color = color.copy(alpha = spec.opacity.toFloat()),
                            fontFamily = PulseFonts.archivo,
                            fontWeight = FontWeight.Normal,
                            fontSize = spec.fontSize.sp,
                            lineHeight = spec.lineHeight.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
            Box(Modifier.height(Kinetic.VIEW_HEIGHT_DP.dp / 2))
        }
    }
}
