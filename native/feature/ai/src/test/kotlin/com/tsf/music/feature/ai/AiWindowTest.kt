package com.tsf.music.feature.ai

import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AiWindowTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun responsiveHostSuppliesClassAndLockedColumns() {
        compose.setContent {
            AiResponsive { windowClass, columns ->
                Text(text = "$windowClass/$columns")
            }
        }
        // Robolectric's default window is a compact phone; the host supplies
        // a real class plus the locked 2-column grid from :core:designsystem.
        compose.onNodeWithTag("ai-responsive").assertIsDisplayed()
        compose.onNodeWithText("COMPACT/2").assertIsDisplayed()
    }

    @Test
    fun sizeClassBoundariesAndInvalidFallbacks() {
        assertEquals(AiWindowSizeClass.COMPACT, windowSizeClassFor(Float.NaN))
        assertEquals(AiWindowSizeClass.COMPACT, windowSizeClassFor(-1f))
        assertEquals(AiWindowSizeClass.COMPACT, windowSizeClassFor(599f))
        assertEquals(AiWindowSizeClass.MEDIUM, windowSizeClassFor(600f))
        assertEquals(AiWindowSizeClass.MEDIUM, windowSizeClassFor(839f))
        assertEquals(AiWindowSizeClass.EXPANDED, windowSizeClassFor(840f))
    }
}
