package com.tsf.music.feature.core.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.model.AudioCommand
import com.tsf.music.core.model.PlaybackSnapshot
import com.tsf.music.core.model.Track
import com.tsf.music.core.network.recordingKey
import com.tsf.music.feature.core.FakePlaybackEnv
import com.tsf.music.feature.core.PulseComposeBase
import com.tsf.music.feature.core.RecordingController
import com.tsf.music.feature.core.contracts.PulseMetaOverride
import com.tsf.music.feature.core.fixtureTrack
import com.tsf.music.feature.core.player.LrcLine
import com.tsf.music.feature.core.player.SingAlong
import com.tsf.music.feature.core.theme.AuraVisualizer
import com.tsf.music.feature.core.theme.PaletteMath
import com.tsf.music.feature.core.ui.PulseScaffold
import com.tsf.music.feature.core.ui.PulseTab
import com.tsf.music.feature.core.ui.SongRow
import com.tsf.music.feature.core.ui.SongRowSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class ComponentComposeTest : PulseComposeBase() {

    @Test
    fun F4_pressableScale_clicksOnlyWhenEnabled() {
        var clicks = 0
        setPulseContent {
            Column {
                PressableScale(
                    onClick = { clicks += 1 },
                    modifier = Modifier.testTag("pressable-on"),
                ) { Text("PRESS ON") }
                PressableScale(
                    onClick = { clicks += 100 },
                    modifier = Modifier.testTag("pressable-off"),
                    enabled = false,
                ) { Text("PRESS OFF") }
            }
        }
        compose.onNodeWithTag("pressable-on").performClick()
        settle()
        assertEquals(1, clicks)
        compose.onNodeWithTag("pressable-off").performClick()
        settle()
        assertEquals(1, clicks)
        assertEquals(0.965f, PressableScaleSpec.PRESSED_SCALE)
        assertEquals(110, PressableScaleSpec.ANIMATION_MS)
    }

    @Test
    fun F8_pulseTabBar_labelsTagsSelection_andScaffoldSlots() {
        var active by mutableStateOf(PulseTab.HOME)
        var selectedCall: PulseTab? = null
        setPulseContent {
            PulseScaffold(
                activeTab = active,
                onSelectTab = {
                    active = it
                    selectedCall = it
                },
                miniPlayer = { Text("MINI SLOT") },
            ) {
                Text("SCAFFOLD CONTENT")
            }
        }
        listOf("FRONT", "INDEX", "CRATES", "WIRE").forEach { label ->
            compose.onNodeWithText(label).assertExists()
        }
        listOf("pulse-tab-bar", "tab-home", "tab-search", "tab-library", "tab-wire").forEach { tag ->
            compose.onNodeWithTag(tag, useUnmergedTree = true).assertExists()
        }
        compose.onNodeWithText("MINI SLOT").assertExists()
        compose.onNodeWithText("SCAFFOLD CONTENT").assertExists()
        compose.onAllNodesWithTag("tab-navdot", useUnmergedTree = true).assertCountEquals(1)

        compose.onNodeWithTag("tab-search").performClick()
        settle()
        assertEquals(PulseTab.SEARCH, selectedCall)
        assertEquals(PulseTab.SEARCH, active)
        compose.onAllNodesWithTag("tab-navdot", useUnmergedTree = true).assertCountEquals(1)
        // the single orange navdot must sit under the SELECTED tab, not a fixed one
        val tabBounds = compose.onNodeWithTag("tab-search", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val dotBounds = compose.onNodeWithTag("tab-navdot", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        assertTrue(
            "the single navdot must sit under the selected tab",
            dotBounds.left >= tabBounds.left && dotBounds.right <= tabBounds.right,
        )
    }

    @Test
    fun F25_F11_miniPlayer_activeTagsAndInteractions() {
        val track = fixtureTrack("a", title = "Track a", artist = "Artist a")
        var opened = 0
        var toggled: com.tsf.music.core.model.Track? = null
        var plays = 0
        var nexts = 0
        setPulseContent {
            MiniPlayer(
                active = track,
                optimistic = null,
                isPlaying = true,
                loading = false,
                favorites = setOf("a"),
                positionMs = 250L,
                durationMs = 1000L,
                onOpen = { opened += 1 },
                onToggleLike = { toggled = it },
                onTogglePlay = { plays += 1 },
                onNext = { nexts += 1 },
            )
        }
        compose.onNodeWithTag("mini-player", useUnmergedTree = true).assertExists()
        listOf("mini-like", "mini-toggle", "mini-next").forEach { tag ->
            compose.onNodeWithTag(tag, useUnmergedTree = true).assertExists()
        }
        compose.onNodeWithTag("mini-progress-fill", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("mini-eq-overlay", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("equalizer-bars", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("TRACK A", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("ARTIST A", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("\u2665", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("\u275A\u275A", useUnmergedTree = true).assertExists()

        compose.onNodeWithTag("mini-like", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("mini-toggle", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("mini-next", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("mini-player", useUnmergedTree = true).performClick()
        settle()
        assertEquals(track, toggled)
        assertEquals(1, plays)
        assertEquals(1, nexts)
        assertEquals(1, opened)
    }

    @Test
    fun F25_miniPlayer_optimisticPlantTuningAndSpinner() {
        val planted = fixtureTrack("opt", title = "Planted Song", artist = "Hidden Artist")
        var plays = 0
        setPulseContent {
            MiniPlayer(
                active = null,
                optimistic = planted,
                isPlaying = false,
                loading = false,
                favorites = emptySet(),
                positionMs = 0L,
                durationMs = 0L,
                onOpen = {},
                onToggleLike = {},
                onTogglePlay = { plays += 1 },
                onNext = {},
            )
        }
        compose.onNodeWithText("PLANTED SONG", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("mini-tuning", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("TUNING IN\u2026", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("mini-spinner", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Hidden Artist", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("\u2661", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("mini-eq-overlay", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("mini-toggle", useUnmergedTree = true).performClick()
        settle()
        assertEquals(1, plays)
    }

    @Test
    fun F25_miniPlayer_loadingSpinnerAndHiddenWhenEmpty() {
        val track = fixtureTrack("l", title = "Loading Track")
        setPulseContent {
            Column {
                MiniPlayer(
                    active = track,
                    optimistic = null,
                    isPlaying = true,
                    loading = true,
                    favorites = emptySet(),
                    positionMs = 0L,
                    durationMs = 0L,
                    onOpen = {},
                    onToggleLike = {},
                    onTogglePlay = {},
                    onNext = {},
                )
                MiniPlayer(
                    active = null,
                    optimistic = null,
                    isPlaying = false,
                    loading = false,
                    favorites = emptySet(),
                    positionMs = 0L,
                    durationMs = 0L,
                    onOpen = {},
                    onToggleLike = {},
                    onTogglePlay = {},
                    onNext = {},
                    modifier = Modifier.testTag("empty-host"),
                )
            }
        }
        compose.onNodeWithTag("mini-spinner", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithText("\u275A\u275A", useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithTag("mini-eq-overlay", useUnmergedTree = true).assertExists()
        assertEquals(
            1,
            compose.onAllNodesWithTag("mini-player", useUnmergedTree = true).fetchSemanticsNodes().size,
        )
    }

    @Test
    fun F25_miniPlayer_progressTrackSitsInFlowBelowRow() {
        val track = fixtureTrack("flow", title = "Flow Track", artist = "Artist Flow")
        setPulseContent {
            MiniPlayer(
                active = track,
                optimistic = null,
                isPlaying = true,
                loading = false,
                favorites = emptySet(),
                positionMs = 250L,
                durationMs = 1000L,
                onOpen = {},
                onToggleLike = {},
                onTogglePlay = {},
                onNext = {},
            )
        }
        val row = compose.onNodeWithTag("mini-player", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val fill = compose.onNodeWithTag("mini-progress-fill", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        assertEquals(row.bottom.value, fill.top.value, 0.5f)
        assertEquals(MiniPlayerSpec.PROGRESS_HEIGHT_DP.toFloat(), (fill.bottom - fill.top).value, 0.5f)
        assertEquals(0.25f * (row.right - row.left).value, (fill.right - fill.left).value, 1f)
    }

    @Test
    fun F25_miniPlayer_controlsExpandVerticalTouchTargetBy10dp() {
        val track = fixtureTrack("slop", title = "Slop Track", artist = "Artist Slop")
        var likes = 0
        var plays = 0
        var nexts = 0
        setPulseContent {
            MiniPlayer(
                active = track,
                optimistic = null,
                isPlaying = true,
                loading = false,
                favorites = emptySet(),
                positionMs = 0L,
                durationMs = 1000L,
                onOpen = {},
                onToggleLike = { likes += 1 },
                onTogglePlay = { plays += 1 },
                onNext = { nexts += 1 },
            )
        }
        fun controlBounds(tag: String) =
            compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()
        fun tapAt(tag: String, offsetDp: Float) {
            val bounds = controlBounds(tag)
            val x = (bounds.left + bounds.right) / 2
            val y = if (offsetDp < 0f) bounds.top + offsetDp.dp else bounds.bottom + offsetDp.dp
            compose.onRoot().performTouchInput { click(Offset(x.toPx(), y.toPx())) }
            settle()
        }

        // TS MiniPlayer.tsx hitSlop={10}: 9dp outside fires, 11dp outside does not.
        tapAt("mini-like", -9f)
        assertEquals(1, likes)
        tapAt("mini-toggle", 9f)
        assertEquals(1, plays)
        tapAt("mini-next", -9f)
        assertEquals(1, nexts)

        tapAt("mini-like", -11f)
        assertEquals(1, likes)
        tapAt("mini-like", 11f)
        assertEquals(1, likes)
        tapAt("mini-toggle", -11f)
        assertEquals(1, plays)
        tapAt("mini-toggle", 11f)
        assertEquals(1, plays)
        tapAt("mini-next", -11f)
        assertEquals(1, nexts)
        tapAt("mini-next", 11f)
        assertEquals(1, nexts)
        assertEquals(10, MiniPlayerSpec.HIT_SLOP_VERTICAL_DP)
    }

    @Test
    fun F25_pulseMiniPlayer_envFlowsAndCommands() {
        val track = fixtureTrack("live", title = "Live Track", artist = "Live Artist")
        val controller = RecordingController(
            PlaybackSnapshot(
                currentTrack = track,
                isPlaying = true,
                positionMs = 500L,
                durationMs = 1000L,
            ),
        )
        val env = FakePlaybackEnv(controller = controller)
        var opened = 0
        setPulseContent {
            PulseMiniPlayer(env = env, onOpen = { opened += 1 })
        }
        compose.onNodeWithText("LIVE TRACK", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("\u2661", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("mini-like", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("mini-toggle", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("mini-next", useUnmergedTree = true).performClick()
        settle()
        assertEquals(listOf(track), env.toggledFavorites)
        assertEquals(listOf<AudioCommand>(AudioCommand.Pause, AudioCommand.SkipNext), controller.commands)
        compose.onNodeWithText("\u2665", useUnmergedTree = true).assertExists()

        // optimistic + tuning flows surface through the wrapper
        compose.runOnIdle {
            controller.setState(PlaybackSnapshot())
            env.tuning.value = true
            env.optimistic.value = fixtureTrack("planted-tune", title = "Planted Tune")
        }
        settle()
        compose.onNodeWithText("PLANTED TUNE", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("mini-tuning", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("mini-spinner", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("mini-player", useUnmergedTree = true).performClick()
        settle()
        assertEquals(1, opened)
    }

    @Test
    fun F25_toastHost_showsMessageIconAndAutoHides() {
        val controller = ToastController()
        setPulseContent { ToastHost(controller) }
        compose.runOnIdle { controller.show("SAVED TO CRATE", "heart") }
        settle()
        compose.onNodeWithTag("pulse-toast", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("SAVED TO CRATE", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("\u2665", useUnmergedTree = true).assertExists()

        advance(2000)
        compose.onNodeWithTag("pulse-toast", useUnmergedTree = true).assertExists()
        advance(500)
        compose.runOnIdle { assertNull(controller.current) }
        compose.onAllNodesWithTag("pulse-toast", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun F25_toastHost_iconGlyphMapping() {
        val controller = ToastController()
        setPulseContent { ToastHost(controller) }
        compose.runOnIdle { controller.show("ALREADY IN YOUR CRATES", "heart-outline", 500L) }
        settle()
        compose.onNodeWithText("\u2661", useUnmergedTree = true).assertExists()
        compose.runOnIdle { controller.show("COULD NOT ADD", "alert-outline", 500L) }
        settle()
        compose.onNodeWithText("!", useUnmergedTree = true).assertExists()
        controller.hide()
        advance(ToastSpec.HIDE_MS + 50)
        compose.onAllNodesWithTag("pulse-toast", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun F25_toastHost_keepsSnapshotDuringExitAndReplacementCancelsExit() {
        val controller = ToastController()
        setPulseContent { ToastHost(controller) }
        compose.runOnIdle { controller.show("FADING OUT", "heart", 5_000L) }
        settle()
        advance(400)
        compose.onNodeWithText("FADING OUT", useUnmergedTree = true).assertExists()

        // Explicit hide starts the 220ms exit, but the row must stay rendered
        // with the last toast snapshot while the pill fades/slides out.
        compose.runOnIdle { controller.hide() }
        settle()
        assertNull(controller.current)
        advance(100)
        compose.onNodeWithTag("pulse-toast", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("FADING OUT", useUnmergedTree = true).assertExists()

        // A replacement toast during the exit cancels the pending clear.
        compose.runOnIdle { controller.show("REPLACEMENT", "alert-outline", 5_000L) }
        settle()
        compose.onNodeWithText("REPLACEMENT", useUnmergedTree = true).assertExists()
        advance(ToastSpec.HIDE_MS + 50)
        compose.onNodeWithText("REPLACEMENT", useUnmergedTree = true).assertExists()

        // Auto-dismiss keeps the same mid-exit snapshot, then clears the row
        // only after the exit completes.
        compose.runOnIdle { controller.show("AUTO FADE", "heart", 600L) }
        settle()
        advance(600)
        assertNull(controller.current)
        advance(100)
        compose.onNodeWithTag("pulse-toast", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("AUTO FADE", useUnmergedTree = true).assertExists()
        advance(ToastSpec.HIDE_MS)
        compose.onAllNodesWithTag("pulse-toast", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun F25_toastHost_iconGlyphCoversShippedVocabularyDistinctly() {
        // Every icon name passed by a shipped toast caller must render its own
        // representative glyph instead of silently collapsing to the bullet.
        val expected = linkedMapOf(
            "heart-outline" to "\u2661",
            "heart" to "\u2665",
            "checkmark-circle" to "\u2713",
            "checkmark-circle-outline" to "\u2611",
            "alert-outline" to "!",
            "alert-circle-outline" to "\u26A0",
            "information-circle-outline" to "i",
            "refresh-outline" to "\u21BB",
            "create-outline" to "\u270E",
            "trash-outline" to "\uD83D\uDDD1",
            "play" to "\u25B6",
            "pause" to "\u23F8",
            "add" to "+",
            "add-circle" to "\u2295",
            "arrow-down-circle-outline" to "\u2913",
            "remove-outline" to "\u2296",
            "remove-circle-outline" to "\u2298",
            "bookmarks-outline" to "\u2691",
            "time-outline" to "\u25F7",
            "timer-outline" to "\u23F1",
            "sparkles" to "\u2726",
            "sparkles-outline" to "\u2727",
            "radio" to "\u25C9",
            "radio-outline" to "\u25CE",
            "desktop-outline" to "\u25AD",
            "pulse" to "\u223F",
            "folder-open-outline" to "\uD83D\uDCC2",
            "trending-up" to "\u2197",
            "volume-mute" to "\uD83D\uDD07",
        )
        val controller = ToastController()
        setPulseContent { ToastHost(controller) }
        val seen = mutableSetOf<String>()
        for ((icon, glyph) in expected) {
            compose.runOnIdle { controller.show("ICON CHECK", icon, 5_000L) }
            settle()
            val text = compose.onNodeWithTag("toast-icon", useUnmergedTree = true)
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString("") { it.text }
            assertEquals("glyph for $icon", glyph, text)
            assertTrue("$icon must not collapse to the bullet fallback", text != "\u2022")
            assertTrue("$icon glyph $text must be distinct", seen.add(text))
        }
        controller.hide()
        advance(ToastSpec.HIDE_MS + 50)
    }

    @Test
    fun F25_toastHost_omitsIconWhenMessageHasNone() {
        val controller = ToastController()
        setPulseContent { ToastHost(controller) }
        compose.runOnIdle { controller.show("NOTHING TO SHARE YET") }
        settle()
        compose.onNodeWithTag("pulse-toast", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("NOTHING TO SHARE YET", useUnmergedTree = true).assertExists()
        // TS Toast renders the Ionicons only when `toast.icon` is truthy —
        // no bullet or placeholder glyph when the caller omits an icon.
        compose.onAllNodesWithTag("toast-icon", useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithText("\u2022", useUnmergedTree = true).assertCountEquals(0)

        compose.runOnIdle { controller.show("SAVED TO CRATE", "heart", 500L) }
        settle()
        compose.onNodeWithTag("toast-icon", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("\u2665", useUnmergedTree = true).assertExists()
        controller.hide()
        advance(ToastSpec.HIDE_MS + 50)
        compose.onAllNodesWithTag("pulse-toast", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun F16_auraVisualizer_threeLayersAcrossAllModes() {
        val palette = PaletteMath.paletteFrom("#5B4BC4", "#8B7CF6", "k")
        setPulseContent {
            Column {
                AuraVisualizer(palette, 0.8, reduceMotion = true, dataSaver = false, modifier = Modifier.size(60.dp))
                AuraVisualizer(palette, 0.8, reduceMotion = false, dataSaver = true, modifier = Modifier.size(60.dp))
                AuraVisualizer(palette, 0.8, reduceMotion = false, dataSaver = false, modifier = Modifier.size(60.dp))
            }
        }
        compose.onAllNodesWithTag("aura-visualizer", useUnmergedTree = true).assertCountEquals(3)
        for (i in 0 .. 2) {
            compose.onAllNodesWithTag("aura-layer-$i", useUnmergedTree = true).assertCountEquals(3)
        }
    }

    @Test
    fun F27_parallaxArtwork_gateClosedPlainArt_openOversizedClipped() {
        val loader = object : PulseImageLoader {
            @androidx.compose.runtime.Composable
            override fun Render(uri: String, contentDescription: String?, modifier: Modifier) {
                Box(modifier = modifier.testTag(uri))
            }
        }
        setPulseContent {
            ProvidePulseImageLoader(loader) {
                Column {
                    ParallaxArtwork(
                        uri = "u-on",
                        seed = "s-one",
                        size = 96.dp,
                        scrollY = 1000.0,
                        visible = true,
                        reduceMotion = false,
                        dataSaver = false,
                    )
                    ParallaxArtwork(
                        uri = "u-off-hidden",
                        seed = "s-two",
                        size = 96.dp,
                        scrollY = 1000.0,
                        visible = false,
                        reduceMotion = false,
                        dataSaver = false,
                    )
                    ParallaxArtwork(
                        uri = "u-off-motion",
                        seed = "s-three",
                        size = 96.dp,
                        scrollY = 1000.0,
                        visible = true,
                        reduceMotion = true,
                        dataSaver = false,
                    )
                    ParallaxArtwork(
                        uri = "u-off-saver",
                        seed = "s-four",
                        size = 96.dp,
                        scrollY = 1000.0,
                        visible = true,
                        reduceMotion = false,
                        dataSaver = true,
                    )
                }
            }
        }
        val openBounds = compose.onNodeWithTag("u-on", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        assertEquals(136f, (openBounds.right - openBounds.left).value, 0.5f)
        listOf("u-off-hidden", "u-off-motion", "u-off-saver").forEach { uri ->
            val bounds = compose.onNodeWithTag(uri, useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            assertEquals(96f, (bounds.right - bounds.left).value, 0.5f)
        }
    }

    @Test
    fun F24_singAlong_karaokeActiveLineWordsAndTapSeek() {
        val lines = listOf(
            LrcLine(0L, "first line"),
            LrcLine(5000L, "second line words"),
            LrcLine(10000L, "third line"),
            LrcLine(15000L, "fourth line"),
        )
        val seeks = mutableListOf<Double>()
        setPulseContent {
            SingAlong(
                lines = lines,
                positionMs = 5200L,
                onSeek = { seeks += it },
                tint = "#FF4D00",
            )
        }
        compose.onNodeWithTag("singalong-scroll", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("singalong-active", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("karaoke-active-line", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("second line words", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("Jump to first line").performClick()
        settle()
        assertEquals(listOf(0.0), seeks)
    }

    private fun textLayoutForTag(tag: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    private fun boundsOf(tag: String) =
        compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()

    @Test
    fun F5_songRow_appliesMetaOverrideAtRenderBoundaryAndKeepsRawActions() {
        val track = fixtureTrack(
            id = "mo1",
            title = "provider song",
            artist = "Provider Artist",
            album = "Provider Album",
            artwork = "https://art/provider.jpg",
        )
        val rendered = mutableListOf<String>()
        val loader = object : PulseImageLoader {
            @androidx.compose.runtime.Composable
            override fun Render(uri: String, contentDescription: String?, modifier: Modifier) {
                rendered += uri
                Box(modifier)
            }
        }
        val override = PulseMetaOverride(
            title = "corrected title",
            artist = "Corrected Artist",
            album = "Corrected Album",
            artwork = "https://art/corrected.jpg",
        )
        val likes = mutableListOf<Track>()
        setPulseContent {
            ProvidePulseImageLoader(loader) {
                SongRow(
                    index = 0,
                    title = track.title,
                    artist = track.artist,
                    track = track,
                    metaOverrides = mapOf(recordingKey(track) to override),
                    showHeart = true,
                    onToggleLike = { likes += it },
                )
            }
        }
        settle()
        assertEquals(
            "CORRECTED TITLE",
            textLayoutForTag("track-title").layoutInput.text.text,
        )
        assertEquals(
            "CORRECTED ARTIST \u00B7 CORRECTED ALBUM",
            textLayoutForTag("track-subtitle").layoutInput.text.text,
        )
        assertEquals(listOf("https://art/corrected.jpg"), rendered)
        compose.onNodeWithTag("track-like", useUnmergedTree = true).performClick()
        settle()
        assertEquals(1, likes.size)
        assertTrue("actions must receive provider-native raw identity", likes.single() === track)
    }

    @Test
    fun F11_songRow_defaultShowsArtworkUppercaseTitleAndSubtitle() {
        val track = fixtureTrack(
            id = "t1",
            title = "night drive",
            artist = "Ravi",
            artwork = "https://art/1",
            album = "Midnight",
        )
        var presses = 0
        setPulseContent {
            SongRow(
                index = 0,
                title = track.title,
                artist = track.artist,
                track = track,
                onPress = { presses += 1 },
            )
        }
        val row = boundsOf("track-row")
        val rowHeight = (row.bottom - row.top).value
        assertTrue("row must respect 66dp min height: $rowHeight", rowHeight >= 66f - 0.6f)
        assertEquals(66, SongRowSpec.MIN_HEIGHT_DP)
        assertEquals(18, SongRowSpec.PADDING_HORIZONTAL_DP)
        assertEquals(11, SongRowSpec.PADDING_VERTICAL_DP)
        assertEquals(12, SongRowSpec.GAP_DP)
        assertEquals(1, SongRowSpec.DIVIDER_HEIGHT_DP)
        assertEquals("rgba(22,21,19,0.06)", SongRowSpec.RIPPLE_COLOR)
        assertEquals(280L, SongRowSpec.LONG_PRESS_TIMEOUT_MS)
        val art = boundsOf("track-artwork")
        assertEquals(44f, (art.right - art.left).value, 0.6f)
        assertEquals(44f, (art.bottom - art.top).value, 0.6f)
        assertEquals(18f, (art.left - row.left).value, 0.6f)
        assertEquals((rowHeight - 44f) / 2f, (art.top - row.top).value, 0.6f)

        compose.onAllNodesWithText("01", useUnmergedTree = true).assertCountEquals(0)
        val title = textLayoutForTag("track-title")
        assertEquals("NIGHT DRIVE", title.layoutInput.text.text)
        assertEquals(13.5f, title.layoutInput.style.fontSize.value, 0.01f)
        assertEquals(0.2f, title.layoutInput.style.letterSpacing.value, 0.01f)
        assertEquals(FontWeight.Bold, title.layoutInput.style.fontWeight)
        assertEquals(PulseColors.ink, title.layoutInput.style.color)
        val titleBounds = boundsOf("track-title")
        assertEquals(12f, (titleBounds.left - art.right).value, 0.6f)

        val sub = textLayoutForTag("track-subtitle")
        assertEquals("RAVI \u00B7 MIDNIGHT", sub.layoutInput.text.text)
        assertEquals(10f, sub.layoutInput.style.fontSize.value, 0.01f)
        assertEquals(0.4f, sub.layoutInput.style.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.ink40, sub.layoutInput.style.color)
        assertEquals(PulseFonts.spaceMono, sub.layoutInput.style.fontFamily)

        compose.onNodeWithTag("track-row", useUnmergedTree = true).performClick()
        settle()
        assertEquals(1, presses)
    }

    @Test
    fun F4_F11_songRow_activePlayingSwapsArtworkForInkEqBlock() {
        val track = fixtureTrack("t2", title = "live song", artist = "Live Artist")
        setPulseContent {
            SongRow(
                index = 0,
                title = track.title,
                artist = track.artist,
                track = track,
                isActive = true,
                isPlaying = true,
            )
        }
        compose.onNodeWithTag("track-artwork", useUnmergedTree = true).assertDoesNotExist()
        val row = boundsOf("track-row")
        val rowHeight = (row.bottom - row.top).value
        val eq = boundsOf("track-eq-block")
        assertEquals(44f, (eq.right - eq.left).value, 0.6f)
        assertEquals(44f, (eq.bottom - eq.top).value, 0.6f)
        assertEquals(18f, (eq.left - row.left).value, 0.6f)
        assertEquals((rowHeight - 44f) / 2f, (eq.top - row.top).value, 0.6f)

        val bars = boundsOf("equalizer-bars")
        assertEquals(18f, (bars.bottom - bars.top).value, 0.6f)
        assertEquals(11f, (eq.right - bars.right).value, 0.6f)
        assertEquals(11f, (eq.bottom - bars.bottom).value, 0.6f)

        val title = textLayoutForTag("track-title")
        assertEquals(PulseColors.orange, title.layoutInput.style.color)

        val bar0 = boundsOf("equalizer-bar-0")
        val bar1 = boundsOf("equalizer-bar-1")
        assertEquals(18f / 5.5f, (bar0.right - bar0.left).value, 0.5f)
        assertEquals(2.5f, (bar1.left - bar0.right).value, 0.5f)
        val before = (bar0.bottom - bar0.top).value
        advance(400)
        val after = (boundsOf("equalizer-bar-0").bottom - boundsOf("equalizer-bar-0").top).value
        assertTrue("bar should animate while playing: before=$before after=$after", kotlin.math.abs(after - before) > 0.05f)
    }

    @Test
    fun F4_songRow_activePausedEqBarsFreezeAtStaticScales() {
        val track = fixtureTrack("t2b", title = "paused song", artist = "Artist")
        setPulseContent {
            SongRow(
                index = 0,
                title = track.title,
                artist = track.artist,
                track = track,
                isActive = true,
                isPlaying = false,
            )
        }
        val barsBefore = boundsOf("equalizer-bars")
        val total = (barsBefore.bottom - barsBefore.top).value
        assertEquals(18f, total, 0.6f)
        val h0 = boundsOf("equalizer-bar-0").let { (it.bottom - it.top).value }
        val h1 = boundsOf("equalizer-bar-1").let { (it.bottom - it.top).value }
        val h2 = boundsOf("equalizer-bar-2").let { (it.bottom - it.top).value }
        assertEquals(0.3f, h0 / total, 0.08f)
        assertEquals(0.65f, h1 / total, 0.08f)
        assertEquals(0.45f, h2 / total, 0.08f)
        assertEquals(0f, (barsBefore.bottom - boundsOf("equalizer-bar-0").bottom).value, 0.6f)

        advance(500)
        val barsAfter = boundsOf("equalizer-bars")
        assertEquals(0f, (barsAfter.bottom - boundsOf("equalizer-bar-0").bottom).value, 0.6f)
        assertEquals(h1, boundsOf("equalizer-bar-1").let { (it.bottom - it.top).value }, 0.1f)
    }

    @Test
    fun F11_songRow_explicitPreviewDownloadReasonAndHeartParity() {
        val track = fixtureTrack("t3", title = "explicit track", artist = "Artist").copy(
            explicit = true,
            previewOnly = true,
            localUri = "file://cache/t3",
            isRecommended = true,
            reason = "Because you skipped",
        )
        var fav by mutableStateOf(false)
        val likes = mutableListOf<Track>()
        var presses = 0
        setPulseContent {
            SongRow(
                index = 0,
                title = track.title,
                artist = track.artist,
                track = track,
                showHeart = true,
                isFavorite = fav,
                onToggleLike = {
                    likes += it
                    fav = !fav
                },
                onPress = { presses += 1 },
            )
        }
        val badge = boundsOf("track-explicit")
        assertEquals(14f, (badge.right - badge.left).value, 0.6f)
        assertEquals(14f, (badge.bottom - badge.top).value, 0.6f)
        val badgeText = textLayoutForTag("track-explicit-text")
        assertEquals("E", badgeText.layoutInput.text.text)
        assertEquals(9f, badgeText.layoutInput.style.fontSize.value, 0.01f)
        assertEquals(PulseColors.paper, badgeText.layoutInput.style.color)
        val titleBounds = boundsOf("track-title")
        assertEquals(6f, (titleBounds.left - badge.right).value, 0.6f)

        boundsOf("track-preview")
        compose.onNodeWithText("PREVIEW", useUnmergedTree = true).assertExists()
        val preview = textLayoutForTag("track-preview-text")
        assertEquals(8.5f, preview.layoutInput.style.fontSize.value, 0.01f)
        assertEquals(1f, preview.layoutInput.style.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.ink40, preview.layoutInput.style.color)

        boundsOf("track-downloaded")
        val reason = textLayoutForTag("reason-chip-text")
        assertEquals("BECAUSE YOU SKIPPED", reason.layoutInput.text.text)
        assertEquals(8.5f, reason.layoutInput.style.fontSize.value, 0.01f)
        assertEquals(0.8f, reason.layoutInput.style.letterSpacing.value, 0.01f)
        assertEquals(FontWeight.Bold, reason.layoutInput.style.fontWeight)
        assertEquals(PulseColors.ink, reason.layoutInput.style.color)

        val sub = textLayoutForTag("track-subtitle")
        assertEquals("ARTIST", sub.layoutInput.text.text)
        boundsOf("track-like")
        assertEquals("\u2661", textLayoutForTag("track-like-glyph").layoutInput.text.text)
        compose.onNodeWithTag("track-like", useUnmergedTree = true).performClick()
        settle()
        assertEquals(listOf(track), likes)
        assertEquals("\u2665", textLayoutForTag("track-like-glyph").layoutInput.text.text)
        assertEquals(PulseColors.orange, textLayoutForTag("track-like-glyph").layoutInput.style.color)
        assertEquals(0, presses)
    }

    @Test
    fun F11_songRow_indexModeReasonLabelOverrideLongPress280AndTrailingOverride() {
        val track = fixtureTrack("t4", title = "indexed song", artist = "Artist").copy(
            isRecommended = true,
            reason = "track reason",
        )
        var presses = 0
        var longPresses = 0
        setPulseContent {
            SongRow(
                index = 0,
                title = track.title,
                artist = track.artist,
                track = track,
                showArtwork = false,
                isActive = true,
                subtitle = "custom subtitle",
                reasonLabel = "custom reason",
                showHeart = true,
                onPress = { presses += 1 },
                onLongPress = { longPresses += 1 },
                trailing = { Text("RIGHT SLOT", modifier = Modifier.testTag("custom-right")) },
            )
        }
        compose.onNodeWithTag("track-artwork", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("track-eq-block", useUnmergedTree = true).assertDoesNotExist()
        val index = boundsOf("track-index")
        assertEquals(24f, (index.right - index.left).value, 0.6f)
        val indexText = textLayoutForTag("track-index")
        assertEquals("01", indexText.layoutInput.text.text)
        assertEquals(10f, indexText.layoutInput.style.fontSize.value, 0.01f)
        assertEquals(FontWeight.Bold, indexText.layoutInput.style.fontWeight)
        assertEquals(PulseColors.orange, indexText.layoutInput.style.color)

        val sub = textLayoutForTag("track-subtitle")
        assertEquals("CUSTOM SUBTITLE", sub.layoutInput.text.text)
        assertEquals("CUSTOM REASON", textLayoutForTag("reason-chip-text").layoutInput.text.text)
        compose.onAllNodesWithText("TRACK REASON", useUnmergedTree = true).assertCountEquals(0)

        boundsOf("custom-right")
        compose.onNodeWithTag("track-like", useUnmergedTree = true).assertDoesNotExist()

        compose.onNodeWithTag("track-row", useUnmergedTree = true).performClick()
        settle()
        assertEquals(1, presses)
        compose.onNodeWithTag("track-row", useUnmergedTree = true)
            .performTouchInput { longClick(durationMillis = 300) }
        settle()
        assertEquals(1, presses)
        assertEquals(1, longPresses)
    }
}
