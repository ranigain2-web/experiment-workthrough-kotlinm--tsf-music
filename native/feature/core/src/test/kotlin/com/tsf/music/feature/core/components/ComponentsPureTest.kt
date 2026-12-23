package com.tsf.music.feature.core.components

import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.feature.core.player.DOUBLE_TAP_MS
import com.tsf.music.feature.core.player.PulseMotionSpec
import com.tsf.music.feature.core.player.isDoubleTap
import com.tsf.music.feature.core.player.miniDisplay
import com.tsf.music.feature.core.player.pickUnfavorited
import com.tsf.music.feature.core.screens.SearchSpec
import com.tsf.music.feature.core.contracts.PulseHapticGenre
import com.tsf.music.feature.core.contracts.PulsePlayerSettings
import com.tsf.music.feature.core.contracts.SearchSourceFilter
import com.tsf.music.feature.core.contracts.SEARCH_GENRES
import com.tsf.music.feature.core.screens.dayPartForHour
import com.tsf.music.feature.core.screens.homeMastheadDayWord
import com.tsf.music.feature.core.screens.homeMastheadGreeting
import com.tsf.music.feature.core.screens.homeQuickTileWidth
import com.tsf.music.feature.core.ui.PulseTab
import com.tsf.music.feature.core.ui.PulseTabSpec
import com.tsf.music.feature.core.screens.LibraryChip
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** F4 / F8 / F17 / F18 / F25 pure contract literals. */
class ComponentsPureTest {
    private fun track(id: String): Track = Track(
        id = id,
        title = "T-$id",
        artist = "A-$id",
        artwork = "",
        duration = 200.0,
        source = TrackSource.SAAVN,
    )

    @DisplayName("F4: PULSE motion literals, sheet durations, press scale and no blur")
    @Test
    fun f4_motionSpecLiterals() {
        assertEquals(0.965f, PulseMotionSpec.PRESS_SCALE)
        assertEquals(110, PulseMotionSpec.PRESS_SCALE_MS)
        assertEquals(22f, PulseMotionSpec.PRESS_SPRING_SPEED)
        assertEquals(6f, PulseMotionSpec.PRESS_SPRING_BOUNCINESS)
        assertEquals(2, PulseMotionSpec.BRUTAL_PRESS_OFFSET_DP)
        assertEquals(100, PulseMotionSpec.BRUTAL_PRESS_IN_MS)
        assertEquals(120, PulseMotionSpec.BRUTAL_PRESS_OUT_MS)
        assertEquals(400, PulseMotionSpec.SHEET_MIN_MS)
        assertEquals(500, PulseMotionSpec.SHEET_MAX_MS)
        assertEquals("cubic-bezier(.3,.9,.3,1)", PulseMotionSpec.SHEET_EASING)
        assertEquals(26_000, PulseMotionSpec.TICKER_DURATION_MS)
        assertEquals("linear", PulseMotionSpec.TICKER_EASING)
        assertEquals(900, PulseMotionSpec.EQ_BAR_MS)
        assertEquals(3, PulseMotionSpec.EQ_BARS)
        assertEquals(5, PulseMotionSpec.MINDBEAT_STAGES)
        assertEquals(540, PulseMotionSpec.MINDBEAT_STAGE_MS)
        assertEquals(2700, PulseMotionSpec.MINDBEAT_TOTAL_MS)
        assertEquals(500, PulseMotionSpec.sheetDurationMs(true))
        assertEquals(400, PulseMotionSpec.sheetDurationMs(false))
        assertFalse(PulseMotionSpec.ALLOWS_BLUR)

        assertEquals(0.965f, PressableScaleSpec.PRESSED_SCALE)
        assertEquals(110, PressableScaleSpec.ANIMATION_MS)
        assertEquals(22f, PressableScaleSpec.SPRING_SPEED)
        assertEquals(6f, PressableScaleSpec.SPRING_BOUNCINESS)

        assertEquals(38, MiniPlayerSpec.ART_SIZE_DP)
        assertEquals(900, MiniPlayerSpec.EQ_BAR_DURATION_MS)
        assertEquals(3, MiniPlayerSpec.EQ_BAR_COUNT)
        assertEquals(12.5f, MiniPlayerSpec.TITLE_FONT_SIZE_SP)
        assertEquals(0.3f, MiniPlayerSpec.TITLE_LETTER_SPACING_SP)
        assertEquals(9.5f, MiniPlayerSpec.META_FONT_SIZE_SP)
        assertEquals(4, MiniPlayerSpec.PROGRESS_HEIGHT_DP)
        assertEquals("rgba(244,241,234,0.18)", MiniPlayerSpec.PROGRESS_TRACK)
        assertEquals("rgba(22,21,19,0.55)", MiniPlayerSpec.EQ_OVERLAY)
        assertEquals("rgba(244,241,234,0.4)", MiniPlayerSpec.ART_BORDER)
        assertEquals(12, MiniPlayerSpec.HORIZONTAL_MARGIN_DP)
        assertEquals(10, MiniPlayerSpec.HIT_SLOP_VERTICAL_DP)

        assertEquals(3, EqualizerBarsSpec.BAR_COUNT)
        assertEquals(listOf(0.3f, 0.65f, 0.45f), EqualizerBarsSpec.RESTING_SCALES)
        assertEquals(0.25f, EqualizerBarsSpec.MIN_SCALE)
        assertEquals(2.5f, EqualizerBarsSpec.GAP_DP)
        assertEquals(2.5f, EqualizerBarsSpec.barWidthDp(10))
        assertEquals(18f / 5.5f, EqualizerBarsSpec.barWidthDp(18), 0.0001f)
        assertEquals(listOf(320, 430, 540), (0 until 3).map { EqualizerBarsSpec.riseMs(it) })
        assertEquals(listOf(290, 380, 470), (0 until 3).map { EqualizerBarsSpec.fallMs(it) })

        assertEquals(2200L, ToastSpec.DEFAULT_DURATION_MS)
        assertEquals(220L, ToastSpec.HIDE_MS)
        assertEquals(148, ToastSpec.BOTTOM_OFFSET_DP)
        assertEquals(18, ToastSpec.HORIZONTAL_MARGIN_DP)
        assertEquals(340, ToastSpec.MAX_WIDTH_DP)
        assertEquals(17, ToastSpec.PADDING_H_DP)
        assertEquals(11, ToastSpec.PADDING_V_DP)
        assertEquals(10, ToastSpec.GAP_DP)
        assertEquals(11f, ToastSpec.TEXT_SIZE_SP)
        assertEquals(0.4f, ToastSpec.LETTER_SPACING_SP)
        assertEquals(2, ToastSpec.MAX_LINES)
    }

    @DisplayName("F8: tab labels FRONT/INDEX/CRATES/WIRE, testIDs, offset 66+insets+6")
    @Test
    fun f8_tabSpecLiterals() {
        assertEquals(listOf("FRONT", "INDEX", "CRATES", "WIRE"), PulseTab.entries.map { it.label })
        assertEquals(
            listOf("tab-home", "tab-search", "tab-library", "tab-wire"),
            PulseTab.entries.map { it.testId },
        )
        assertEquals(listOf("FRONT", "INDEX", "CRATES", "WIRE"), PulseTabSpec.LABELS)
        assertEquals(
            listOf("tab-home", "tab-search", "tab-library", "tab-wire"),
            PulseTabSpec.TEST_IDS,
        )
        assertEquals(66, PulseTabSpec.BAR_HEIGHT_DP)
        assertEquals(2, PulseTabSpec.BORDER_TOP_DP)
        assertEquals(9.5f, PulseTabSpec.LABEL_SIZE_SP)
        assertEquals(1.2f, PulseTabSpec.LABEL_LETTER_SPACING_SP)
        assertEquals(5, PulseTabSpec.NAVDOT_SIZE_DP)
        assertEquals(6, PulseTabSpec.MINI_GAP_DP)
        assertEquals(72, PulseTabSpec.miniPlayerBottomOffsetDp(0))
        assertEquals(96, PulseTabSpec.miniPlayerBottomOffsetDp(24))
    }

    @DisplayName("F24: queue-sheet settings defaults mirror TS store; haptic genre cycles auto→uniform→off")
    @Test
    fun f24_playerSettingsDefaultsAndHapticGenreCycle() {
        val defaults = PulsePlayerSettings()
        assertFalse(defaults.smartShuffle)
        assertTrue(defaults.autoplay)
        assertTrue(defaults.smartVolume)
        assertFalse(defaults.reducedHaptics)
        assertEquals(PulseHapticGenre.AUTO, defaults.hapticGenre)
        assertEquals(1.0, defaults.playbackRate, 0.0)
        assertEquals(0, defaults.crossfadeSeconds)
        assertEquals("auto", PulseHapticGenre.AUTO.wire)
        assertEquals("uniform", PulseHapticGenre.UNIFORM.wire)
        assertEquals("off", PulseHapticGenre.OFF.wire)
        assertEquals(PulseHapticGenre.UNIFORM, PulseHapticGenre.AUTO.cycled())
        assertEquals(PulseHapticGenre.OFF, PulseHapticGenre.UNIFORM.cycled())
        assertEquals(PulseHapticGenre.AUTO, PulseHapticGenre.OFF.cycled())
    }

    @DisplayName("F20: artworkInitials strips punctuation and takes first two ASCII words")
    @Test
    fun f20_artworkInitials() {
        assertEquals("AB", artworkInitials("Asha Bhosle"))
        assertEquals("JL", artworkInitials("Jean-Luc Picard"))
        assertEquals("AR", artworkInitials("A.R. Rahman"))
        assertEquals("", artworkInitials("   "))
        assertEquals("", artworkInitials("---"))
        assertEquals("S", artworkInitials("S"))
    }

    @DisplayName("F25: miniDisplay live/optimistic/hidden and isDoubleTap 320ms window")
    @Test
    fun f25_miniModel() {
        val real = track("real")
        val planted = track("planted")
        val live = miniDisplay(real, planted)
        assertEquals(real, live.shown)
        assertFalse(live.tuning)
        val optimistic = miniDisplay(null, planted)
        assertEquals(planted, optimistic.shown)
        assertTrue(optimistic.tuning)
        val hidden = miniDisplay(null, null)
        assertNull(hidden.shown)
        assertFalse(hidden.tuning)
        val activeOnly = miniDisplay(real, null)
        assertEquals(real, activeOnly.shown)
        assertFalse(activeOnly.tuning)

        assertEquals(320L, DOUBLE_TAP_MS)
        assertTrue(isDoubleTap(1000L, 800L))
        assertTrue(isDoubleTap(1000L, 680L)) // exactly 320ms
        assertFalse(isDoubleTap(1000L, 679L)) // 321ms
        assertFalse(isDoubleTap(1000L, 100L))
        assertFalse(isDoubleTap(1000L, 0L))
        assertFalse(isDoubleTap(500L, 800L))
        assertTrue(isDoubleTap(1000L, 900L, 100L))
        assertFalse(isDoubleTap(1000L, 899L, 100L))
    }

    @DisplayName("F25: mini progress pct clamps to 1 and handles zero/negative duration")
    @Test
    fun f25_miniProgress() {
        assertEquals(0.0, miniProgressPct(500L, 0L))
        assertEquals(0.0, miniProgressPct(0L, 1000L))
        assertEquals(0.25, miniProgressPct(250L, 1000L))
        assertEquals(0.5, miniProgressPct(500L, 1000L))
        assertEquals(1.0, miniProgressPct(2000L, 1000L))
        assertEquals(-0.1, miniProgressPct(-100L, 1000L), 1e-12)
        assertEquals(0.0, miniProgressPct(100L, -1000L))
    }

    @DisplayName("F25/F20: pickUnfavorited skips favorites, blank ids, duplicates and preserves order")
    @Test
    fun f25_pickUnfavorited() {
        val tracks = listOf(
            track("a"),
            track("b"),
            track("c"),
            track("b"),
            track(""),
            track("d"),
            track("a"),
        )
        val picked = pickUnfavorited(tracks, setOf("b"))
        assertEquals(listOf("a", "c", "d"), picked.map { it.id })
        assertEquals(listOf("a", "b", "c", "d"), pickUnfavorited(tracks, emptySet()).map { it.id })
        assertTrue(pickUnfavorited(tracks, setOf("a", "b", "c", "d")).isEmpty())
        assertTrue(pickUnfavorited(emptyList(), emptySet()).isEmpty())
    }

    @DisplayName("F17: daypart boundaries and quick tile width floor((w-36-9)/2)")
    @Test
    fun f17_homePure() {
        assertEquals("Late Night Frequencies" to "Quiet-hours dispatch — lo-fi, medleys, long drives.", dayPartForHour(23))
        assertEquals("Late Night Frequencies" to "Quiet-hours dispatch — lo-fi, medleys, long drives.", dayPartForHour(0))
        assertEquals("Late Night Frequencies" to "Quiet-hours dispatch — lo-fi, medleys, long drives.", dayPartForHour(4))
        assertEquals("Morning Momentum" to "Front-loaded openers — devotional calm into easy anthems.", dayPartForHour(5))
        assertEquals("Morning Momentum" to "Front-loaded openers — devotional calm into easy anthems.", dayPartForHour(11))
        assertEquals("Afternoon Drift" to "Mid-tempo flow to carry the day. No skips filed.", dayPartForHour(12))
        assertEquals("Afternoon Drift" to "Mid-tempo flow to carry the day. No skips filed.", dayPartForHour(16))
        assertEquals("Evening Glow" to "Golden-hour energy, rebuilt from the mixes you outgrew.", dayPartForHour(17))
        assertEquals("Evening Glow" to "Golden-hour energy, rebuilt from the mixes you outgrew.", dayPartForHour(22))

        assertEquals(183, homeQuickTileWidth(411))
        assertEquals(157, homeQuickTileWidth(360))
        assertEquals(137, homeQuickTileWidth(320))
        assertEquals(0, homeQuickTileWidth(45))

        // TS masthead dayWord/greeting split at 12 and 17 only (23-4 is still
        // Morning here, unlike daypart()'s Late Night Frequencies).
        assertEquals("Morning" to "Good morning,", homeMastheadDayWord(0) to homeMastheadGreeting(0))
        assertEquals("Morning" to "Good morning,", homeMastheadDayWord(11) to homeMastheadGreeting(11))
        assertEquals("Afternoon" to "Good afternoon,", homeMastheadDayWord(12) to homeMastheadGreeting(12))
        assertEquals("Afternoon" to "Good afternoon,", homeMastheadDayWord(16) to homeMastheadGreeting(16))
        assertEquals("Evening" to "Good evening,", homeMastheadDayWord(17) to homeMastheadGreeting(17))
        assertEquals("Evening" to "Good evening,", homeMastheadDayWord(23) to homeMastheadGreeting(23))
    }

    @DisplayName("F18: SearchSpec literals, prefetch threshold, browse columns, 18 categories")
    @Test
    fun f18_searchPure() {
        assertEquals(700L, SearchSpec.DEBOUNCE_MS)
        assertEquals(120L, SearchSpec.SUGGEST_DEBOUNCE_MS)
        assertEquals(480, SearchSpec.BOTTOM_PROBE_PX)
        assertEquals(3, SearchSpec.PREFETCH_MIN_CHARS)
        assertEquals(1.45f, SearchSpec.BROWSE_ASPECT_RATIO)
        assertEquals(18, SearchSpec.CATEGORY_COUNT)
        assertEquals(6, SearchSpec.MAX_RECENTS)
        assertTrue(SearchSpec.shouldPrefetch("  abc "))
        assertFalse(SearchSpec.shouldPrefetch("ab"))
        assertFalse(SearchSpec.shouldPrefetch("   "))
        assertEquals(2, SearchSpec.browseColumns(411.0))
        assertEquals(2, SearchSpec.browseColumns(719.0))
        assertEquals(3, SearchSpec.browseColumns(720.0))
        assertEquals(3, SearchSpec.browseColumns(1200.0))

        assertEquals(18, SEARCH_GENRES.size)
        assertEquals(18, SEARCH_GENRES.map { it.label }.toSet().size)
        assertEquals(18, SEARCH_GENRES.map { it.query }.toSet().size)
        assertEquals("Bollywood", SEARCH_GENRES.first().label)
        assertEquals("Instrumental", SEARCH_GENRES.last().label)

        assertEquals(listOf("ALL", "SAAVN", "ITUNES", "YOUTUBE"), SearchSourceFilter.entries.map { it.label })
        assertEquals(listOf("all", "saavn", "itunes", "youtube"), SearchSourceFilter.entries.map { it.wire })
    }

    @DisplayName("F19: LibraryChip wires/labels are exact")
    @Test
    fun f19_libraryChips() {
        assertEquals(
            listOf("playlists", "artists", "albums", "crates", "downloaded"),
            LibraryChip.entries.map { it.wire },
        )
        assertEquals(
            listOf("Playlists", "Artists", "Albums", "Crates", "Saved"),
            LibraryChip.entries.map { it.label },
        )
    }
}
