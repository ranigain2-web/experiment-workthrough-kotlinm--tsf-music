package com.tsf.music.feature.core.components

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import com.tsf.music.feature.core.PulseComposeBase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33], qualifiers = "w411dp-h1200dp")
class SkeletonTest : PulseComposeBase() {

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    private fun width(tag: String) = bounds(tag).let { (it.right - it.left).value }

    private fun height(tag: String) = bounds(tag).let { (it.bottom - it.top).value }

    private fun mainSource(relative: String): String {
        val file = File("src/main/kotlin/com/tsf/music/feature/core/$relative")
        assertTrue("missing source $relative", file.isFile)
        return file.readText()
    }

    @Test
    fun F29_screenSkeleton_exactGeometryAndDeterministicLoop() {
        setPulseContent { PulseScreenSkeleton() }

        compose.onNodeWithTag("lazy-screen-skeleton").assertExists()
        // Honesty law: a skeleton never renders fake text/rows content.
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).assertCountEquals(0)

        val root = bounds("lazy-screen-skeleton")
        // wrapped node sits after the 20dp horizontal / 24dp top padding
        assertEquals(20f, root.left.value, 0.6f)
        assertEquals(24f, root.top.value, 0.6f)
        assertEquals(411f - 40f, (root.right - root.left).value, 0.6f)

        // head: 44dp high, 72% of (411 - 2*20) content width, padded by 20/24
        val head = bounds("lazy-screen-skeleton-head")
        assertEquals(24f, head.top.value, 0.6f)
        assertEquals(20f, head.left.value, 0.6f)
        assertEquals(44f, (head.bottom - head.top).value, 0.6f)
        assertEquals(0.72f * (411f - 40f), (head.right - head.left).value, 0.6f)

        // four 18dp full-width rows, 14dp apart
        var previousBottom = head.bottom.value
        repeat(SkeletonSpec.SCREEN_ROW_COUNT) { index ->
            val row = bounds("lazy-screen-skeleton-row-$index")
            assertEquals(18f, (row.bottom - row.top).value, 0.6f)
            assertEquals(411f - 40f, (row.right - row.left).value, 0.6f)
            assertEquals(20f, row.left.value, 0.6f)
            assertEquals(14f, row.top.value - previousBottom, 0.6f)
            previousBottom = row.bottom.value
        }
        // the shimmer is a real infinite loop on the manual clock and leaves geometry untouched
        advance(SkeletonSpec.SCREEN_LEG_MS.toLong())
        advance(SkeletonSpec.SCREEN_LEG_MS.toLong())
        compose.onNodeWithTag("lazy-screen-skeleton").assertExists()
        assertEquals(44f, height("lazy-screen-skeleton-head"), 0.6f)
    }

    @Test
    fun F29_shelfSkeleton_twoRowsOfThree150BlocksWithOverflowAndBottomMargin() {
        setPulseContent { PulseShelfSkeleton() }

        compose.onNodeWithTag("shelf-skeleton").assertExists()
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).assertCountEquals(0)

        val root = bounds("shelf-skeleton")
        // wrapped node is inside the 18dp horizontal padding
        assertEquals(411f - 36f, (root.right - root.left).value, 0.6f)
        // 2*150 + 13 gap (16dp bottom margin is outside the wrapped node)
        assertEquals(2f * 150f + 13f, (root.bottom - root.top).value, 0.6f)

        for (row in 0 until 2) {
            for (col in 0 until 3) {
                val block = bounds("shelf-skeleton-block-$row-$col")
                // RN fixed 150x150 blocks never shrink; the 3rd overflows the row
                assertEquals(150f, (block.right - block.left).value, 0.6f)
                assertEquals(150f, (block.bottom - block.top).value, 0.6f)
                assertEquals(18f + col * (150f + 13f), block.left.value, 0.6f)
                assertEquals(row * (150f + 13f), block.top.value, 0.6f)
            }
        }
        assertEquals(494f, bounds("shelf-skeleton-block-0-2").right.value, 0.6f)

        advance(SkeletonSpec.SHELF_LEG_MS.toLong())
        advance(SkeletonSpec.SHELF_LEG_MS.toLong())
        compose.onNodeWithTag("shelf-skeleton").assertExists()
        assertEquals(150f, width("shelf-skeleton-block-1-2"), 0.6f)
    }

    @Test
    fun F29_skeletonPulse_specLiteralsEasingAndOpacityMapping() {
        assertEquals(44, SkeletonSpec.SCREEN_HEAD_HEIGHT_DP)
        assertEquals(18, SkeletonSpec.SCREEN_ROW_HEIGHT_DP)
        assertEquals(0.72f, SkeletonSpec.SCREEN_HEAD_WIDTH_FRACTION, 0.0f)
        assertEquals(4, SkeletonSpec.SCREEN_ROW_COUNT)
        assertEquals(20, SkeletonSpec.SCREEN_PADDING_H_DP)
        assertEquals(24, SkeletonSpec.SCREEN_PADDING_TOP_DP)
        assertEquals(14, SkeletonSpec.SCREEN_GAP_DP)
        assertEquals(2, SkeletonSpec.SCREEN_BLOCK_RADIUS_DP)
        assertEquals(0.3f, SkeletonSpec.SCREEN_MIN_OPACITY, 0.0f)
        assertEquals(0.75f, SkeletonSpec.SCREEN_MAX_OPACITY, 0.0f)
        assertEquals(850, SkeletonSpec.SCREEN_LEG_MS)

        assertEquals(2, SkeletonSpec.SHELF_ROW_COUNT)
        assertEquals(3, SkeletonSpec.SHELF_COLUMN_COUNT)
        assertEquals(150, SkeletonSpec.SHELF_BLOCK_DP)
        assertEquals(1.5f, SkeletonSpec.SHELF_BORDER_DP, 0.0f)
        assertEquals(18, SkeletonSpec.SHELF_PADDING_H_DP)
        assertEquals(13, SkeletonSpec.SHELF_GAP_DP)
        assertEquals(16, SkeletonSpec.SHELF_MARGIN_BOTTOM_DP)
        assertEquals(0.35f, SkeletonSpec.SHELF_MIN_OPACITY, 0.0f)
        assertEquals(0.7f, SkeletonSpec.SHELF_MAX_OPACITY, 0.0f)
        assertEquals(700, SkeletonSpec.SHELF_LEG_MS)

        // TS Animated.loop(sequence(a→b, b→a)): opacity interpolates min→max on each leg
        assertEquals(0.3f, SkeletonSpec.opacityAt(0f, 0.3f, 0.75f), 0.0f)
        assertEquals(0.525f, SkeletonSpec.opacityAt(0.5f, 0.3f, 0.75f), 1e-6f)
        assertEquals(0.75f, SkeletonSpec.opacityAt(1f, 0.3f, 0.75f), 0.0f)
        assertEquals(0.35f, SkeletonSpec.opacityAt(-2f, 0.35f, 0.7f), 0.0f)
        assertEquals(0.7f, SkeletonSpec.opacityAt(9f, 0.35f, 0.7f), 0.0f)

        // RN default easing inOut(ease) = cubic-bezier(0.42, 0, 0.58, 1)
        assertEquals(0f, SkeletonSpec.EASING.transform(0f), 1e-4f)
        assertEquals(0.5f, SkeletonSpec.EASING.transform(0.5f), 1e-3f)
        assertEquals(1f, SkeletonSpec.EASING.transform(1f), 1e-4f)
        var last = -1f
        for (step in 0..10) {
            val value = SkeletonSpec.EASING.transform(step / 10f)
            assertTrue("easing must be monotonic at $step: $value <= $last", value > last)
            last = value
        }

        // shipped wiring: infinite reverse tween per leg, no RNG, no text
        val source = mainSource("components/Skeletons.kt")
        assertTrue(source.contains("rememberInfiniteTransition"))
        assertTrue(source.contains("RepeatMode.Reverse"))
        assertTrue(source.contains("animationSpec = infiniteRepeatable("))
        assertTrue(source.contains("tween(durationMillis = legMs, easing = SkeletonSpec.EASING)"))
        assertTrue(source.contains("label = \"screen-skeleton\""))
        assertTrue(source.contains("label = \"shelf-skeleton\""))
        assertTrue(source.contains(".testTag(\"lazy-screen-skeleton\")"))
        assertFalse(source.contains("Random"))
        assertFalse(source.contains("MonoText("))
        assertFalse(source.contains("Text("))
    }

    @Test
    fun F29_whatsNewCopy_neverClaimsThirtyPercentUnheard() {
        val root = File("src/main/kotlin/com/tsf/music/feature/core")
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("expected feature:core sources", files.isNotEmpty())
        for (file in files) {
            val text = file.readText()
            assertFalse("${file.name} claims ≤30% unheard", text.contains("30% unheard"))
            assertFalse("${file.name} claims 30% unheard", text.contains("30% unheard"))
        }
    }
}
