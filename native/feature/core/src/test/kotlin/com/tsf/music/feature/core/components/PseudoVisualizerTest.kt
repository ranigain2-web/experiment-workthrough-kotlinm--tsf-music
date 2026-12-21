package com.tsf.music.feature.core.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.feature.core.PulseComposeBase
import com.tsf.music.feature.core.player.VisualizerFeatures
import com.tsf.music.feature.core.player.VisualizerTempoClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33], qualifiers = "w411dp-h1400dp")
class PseudoVisualizerTest : PulseComposeBase() {

    private val hot = VisualizerFeatures(0.9, 0.7, VisualizerTempoClass.FAST)

    @Test
    fun F11_pseudoVisualizer_24BarsGeometryAndAmplitudeHeight() {
        setPulseContent {
            Box(Modifier.size(320.dp)) {
                PseudoVisualizer(
                    features = hot,
                    tint = PulseColors.orange,
                    height = 320.dp,
                )
            }
        }
        settle()
        compose.onNodeWithTag("pseudo-visualizer", useUnmergedTree = true).assertExists()
        for (i in 0 until 24) {
            compose.onNodeWithTag("pseudo-visualizer-bar-$i", useUnmergedTree = true).assertExists()
        }
        compose.onAllNodesWithTag("pseudo-visualizer-bar-0", useUnmergedTree = true).assertCountEquals(1)

        val density = compose.density.density
        val wrap = compose.onNodeWithTag("pseudo-visualizer", useUnmergedTree = true).getUnclippedBoundsInRoot()
        // 24 bars × (3dp + 4dp) − 4dp = 164dp wide; height = art height.
        assertEquals(164f, (wrap.right - wrap.left).value, 0.5f)
        assertEquals(320f, (wrap.bottom - wrap.top).value, 0.5f)
        // TS wrap bottom: -12 inside an art-height card → top = +12dp.
        assertEquals(12f, wrap.top.value, 0.5f)

        // Bar layout height = amplitude dp: hot energy 0.9 at t=0 → 43.12dp.
        val bar = compose.onNodeWithTag("pseudo-visualizer-bar-0", useUnmergedTree = true).fetchSemanticsNode()
        assertEquals(3f, bar.size.width / density, 0.5f)
        assertEquals(43.12f, bar.size.height / density, 0.5f)

        // 24 bars with a 4dp gap fill the 164dp wrapper exactly.
        val first = compose.onNodeWithTag("pseudo-visualizer-bar-0", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val last = compose.onNodeWithTag("pseudo-visualizer-bar-23", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        assertEquals(24 * 3f + 23 * 4f, (last.right - first.left).value, 0.5f)
    }

    @Test
    fun F11_pseudoVisualizer_reducedMotionRendersFrozenRestFrame() {
        setPulseContent {
            Box(Modifier.size(320.dp)) {
                PseudoVisualizer(
                    features = hot,
                    height = 320.dp,
                    reduceMotion = true,
                )
            }
        }
        settle()
        val density = compose.density.density
        compose.onNodeWithTag("pseudo-visualizer", useUnmergedTree = true).assertExists()
        for (i in 0 until 24) {
            val bar = compose.onNodeWithTag("pseudo-visualizer-bar-$i", useUnmergedTree = true)
                .fetchSemanticsNode()
            // visualizerState(reducedMotion) amplitude = 0 → zero-height bars.
            assertEquals(0f, bar.size.height / density, 0.5f)
        }
        // Advancing the clock must not start loops or crash in frozen mode.
        advance(2_000)
        compose.onNodeWithTag("pseudo-visualizer", useUnmergedTree = true).assertExists()
        for (i in 0 until 24) {
            val bar = compose.onNodeWithTag("pseudo-visualizer-bar-$i", useUnmergedTree = true)
                .fetchSemanticsNode()
            assertEquals(0f, bar.size.height / density, 0.5f)
        }
    }

    @Test
    fun F11_pseudoVisualizer_noFeaturesFallsToCalmWashAndLiveBarsAnimate() {
        setPulseContent {
            Box(Modifier.size(320.dp)) {
                PseudoVisualizer(features = null, height = 320.dp)
            }
        }
        settle()
        val density = compose.density.density
        val washBar = compose.onNodeWithTag("pseudo-visualizer-bar-0", useUnmergedTree = true)
            .fetchSemanticsNode()
        // washAmplitude = 6px
        assertEquals(6f, washBar.size.height / density, 0.5f)
        // Calm wash still animates: scaleY moves off the 0.35 rest floor.
        val before = compose.onNodeWithTag("pseudo-visualizer-bar-0", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        advance(600)
        val after = compose.onNodeWithTag("pseudo-visualizer-bar-0", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        assertTrue(
            "live bar should animate (before=${before.bottom - before.top}, after=${after.bottom - after.top})",
            kotlin.math.abs((before.bottom - before.top).value - (after.bottom - after.top).value) > 0.01f ||
                kotlin.math.abs(before.top.value - after.top.value) > 0.01f,
        )
    }

    @Test
    fun F11_pseudoVisualizer_wrapperIsNotInteractive() {
        setPulseContent {
            Box(Modifier.size(320.dp)) {
                PseudoVisualizer(features = hot, height = 320.dp)
            }
        }
        settle()
        // No click semantics actions are exposed by the visualizer subtree.
        val node = compose.onNodeWithTag("pseudo-visualizer", useUnmergedTree = true).fetchSemanticsNode()
        assertTrue(
            "visualizer must not expose click actions",
            !node.config.contains(androidx.compose.ui.semantics.SemanticsActions.OnClick),
        )
    }
}
