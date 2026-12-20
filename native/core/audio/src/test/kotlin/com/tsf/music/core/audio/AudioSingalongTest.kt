package com.tsf.music.core.audio

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** D38 — LRC parse, binary search, char-weighted word allocation. */
class AudioSingalongTest {
    @Test
    fun D38_lrc_parse_offset_multi_stamp_truncation_and_sort() {
        val raw = "[ar:Artist]\n[offset: +500]\n[00:10.00]First line\n" +
            "[00:12.3456]Second [00:13.00]stamp\n[00:14.00]"
        val lines = SingalongCore.parseLrc(raw)
        assertEquals(3, lines.size)
        assertEquals(10_500L, lines[0].tMs)
        assertEquals("First line", lines[0].text)
        assertEquals(12_845L, lines[1].tMs) // .345 (3-digit truncated) + 500 offset
        assertEquals(13_500L, lines[2].tMs)
        assertEquals("Second stamp", lines[1].text)
        assertTrue(lines.all { it.tMs >= 0L })
        assertTrue(SingalongCore.parseLrc(null).isEmpty())
        assertTrue(SingalongCore.parseLrc("no stamps here").isEmpty())
    }

    @Test
    fun D38_active_line_binary_search_and_word_spans() {
        val lines = SingalongCore.parseLrc("[00:01.00]a bb\n[00:05.00]cc")
        assertEquals(-1, SingalongCore.activeLrcIndex(lines, 999L))
        assertEquals(0, SingalongCore.activeLrcIndex(lines, 1_000L))
        assertEquals(0, SingalongCore.activeLrcIndex(lines, 4_999L))
        assertEquals(1, SingalongCore.activeLrcIndex(lines, 5_000L))
        assertEquals(1, SingalongCore.activeLrcIndex(lines, 200_000L))

        val spanned = SingalongCore.withWordSpans(lines, 8_000.0)
        val first = spanned[0]
        assertEquals(1_000L, first.tMs)
        assertEquals(5_000L, first.endMs)
        assertEquals(2, first.words.size)
        assertEquals("a", first.words[0].word)
        assertEquals(1_000L, first.words[0].startMs)
        assertEquals(5_000L, first.words[1].endMs)
        assertEquals(4_000L, first.words[1].endMs - first.words[0].startMs)
        // last line tails at min(duration - start, 6000) = 3000
        assertEquals(8_000L, spanned[1].endMs)
        assertEquals(-1, SingalongCore.activeWord(first, 999L))
        assertEquals(0, SingalongCore.activeWord(first, 1_000L))
        assertEquals(1, SingalongCore.activeWord(first, 3_000L))
        assertEquals(-1, SingalongCore.activeWord(first, 5_000L))
    }

    @Test
    fun D38_short_span_degrades_to_line_level_and_kinetic_spec() {
        val line = LrcLine(1_000L, "a b c d e")
        val spanned = SingalongCore.withWordSpans(listOf(line))
        assertEquals(1, spanned.size)
        assertTrue(spanned[0].words.isNotEmpty()) // 6000ms span >= 5 words: allocates
        // force a short span by chaining a next line 3ms later
        val short = SingalongCore.withWordSpans(listOf(line, LrcLine(1_003L, "next")))
        assertTrue(short[0].words.isEmpty())
        assertEquals(-1, SingalongCore.activeWord(short[0], 1_001L))

        val active = SingalongCore.kineticLineSpec(true, "#D9FF3D")
        assertEquals(KineticConfig.ACTIVE_FONT_SIZE, active.fontSize)
        assertEquals(1.0, active.opacity)
        assertEquals("#D9FF3D", active.activeTint)
        val inactive = SingalongCore.kineticLineSpec(false, "#D9FF3D")
        assertEquals(KineticConfig.INACTIVE_FONT_SIZE, inactive.fontSize)
        assertEquals(KineticConfig.INACTIVE_OPACITY, inactive.opacity)
        assertEquals(null, inactive.activeTint)
        assertEquals(0.0, SingalongCore.kineticScrollTarget(0, 200.0))
    }
}
