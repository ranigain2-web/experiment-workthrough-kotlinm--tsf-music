package com.tsf.music.feature.core

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import com.tsf.music.feature.core.components.ToastController
import com.tsf.music.feature.core.components.ToastHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class ComposeRuntimeProbeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun toastAutoHideWithMainClock() {
        val controller = ToastController()
        compose.mainClock.autoAdvance = false
        compose.setContent { ToastHost(controller) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(50)
        controller.show("TEMP", null, 100L)
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        println("after frame current=${controller.current?.message} textNodes=" + compose.onAllNodesWithText("TEMP", useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.mainClock.advanceTimeBy(60)
        compose.waitForIdle()
        println("after 60 current=${controller.current?.message} toastNodes=" + compose.onAllNodesWithTag("pulse-toast", useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.onAllNodesWithText("TEMP", useUnmergedTree = true).fetchSemanticsNodes().let { assertEquals(1, it.size) }
        compose.mainClock.advanceTimeBy(50)
        compose.waitForIdle()
        println("after 110 current=${controller.current?.message} textNodes=" + compose.onAllNodesWithText("TEMP", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertNull(controller.current)
    }

    @Test
    fun toastAutoHideAfterExplicitDuration() {
        val controller = ToastController()
        compose.mainClock.autoAdvance = false
        compose.setContent { ToastHost(controller) }
        compose.waitForIdle()
        controller.show("AUTO", null, 3000L)
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        assertEquals(
            1,
            compose.onAllNodesWithTag("pulse-toast", useUnmergedTree = true).fetchSemanticsNodes().size,
        )
        assertEquals(
            1,
            compose.onAllNodesWithText("AUTO", useUnmergedTree = true).fetchSemanticsNodes().size,
        )
        assertNotNull(controller.current)

        compose.mainClock.advanceTimeBy(3000L)
        compose.waitForIdle()
        assertNull(controller.current)
    }
}
