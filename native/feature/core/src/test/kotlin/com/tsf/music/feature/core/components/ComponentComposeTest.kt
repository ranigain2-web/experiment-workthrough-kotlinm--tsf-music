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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.model.AudioCommand
import com.tsf.music.core.model.PlaybackSnapshot
import com.tsf.music.feature.core.FakePlaybackEnv
import com.tsf.music.feature.core.PulseComposeBase
import com.tsf.music.feature.core.RecordingController
import com.tsf.music.feature.core.fixtureTrack
import com.tsf.music.feature.core.player.LrcLine
import com.tsf.music.feature.core.player.SingAlong
import com.tsf.music.feature.core.theme.AuraVisualizer
import com.tsf.music.feature.core.theme.PaletteMath
import com.tsf.music.feature.core.ui.PulseScaffold
import com.tsf.music.feature.core.ui.PulseTab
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
        settle()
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
}
