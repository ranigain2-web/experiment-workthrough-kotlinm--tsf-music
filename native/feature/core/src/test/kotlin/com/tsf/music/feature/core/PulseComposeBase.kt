package com.tsf.music.feature.core

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule

/**
 * Shared Robolectric/Compose harness. The test clock is driven manually so
 * debounces, toast auto-hide, timers and infinite transitions are all
 * deterministic.
 */
abstract class PulseComposeBase {
    @get:Rule
    val compose = createComposeRule()

    protected fun setPulseContent(content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent(content)
        settle()
    }

    protected fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    protected fun advance(ms: Long) {
        compose.mainClock.advanceTimeBy(ms)
        settle()
    }
}
