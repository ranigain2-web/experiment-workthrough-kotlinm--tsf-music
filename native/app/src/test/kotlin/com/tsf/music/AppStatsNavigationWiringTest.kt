package com.tsf.music

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.tsf.music.core.designsystem.PulseTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Issues #90 / #95 — Stats must be reachable from the real app graph.
 *
 * The screen-level seams (`HomeScreen.onOpenStats`, `LibraryScreen.onOpenStats`)
 * were already wired and covered by `:feature:core` tests, but the shipped
 * `TsfApp` call sites never passed the callbacks, so both entry points fell
 * back to the default no-op. These tests compose the production
 * `TsfApp(runtime)` graph, click the real controls and require the Stats
 * screen to appear; direct-composable screen tests cannot catch this class of
 * integration defect.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class AppStatsNavigationWiringTest {

    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(ComposeHostRule()).around(compose)

    @Before
    fun setUp() {
        com.tsf.music.core.network.NetworkRuntime.fetchImpl =
            com.tsf.music.core.network.FetchFn { _, _, _ ->
                throw java.io.IOException("stats navigation offline lab")
            }
    }

    @After
    fun tearDown() {
        com.tsf.music.core.network.NetworkRuntime.fetchImpl = null
        TsfContainer.resetForTests()
    }

    private fun bootGatelessRuntime(): TsfContainer.Runtime {
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        runtime.kv.set(ONBOARDING_DONE_KEY, "1")
        kotlinx.coroutines.runBlocking {
            runtime.ledgerStore.setKV(ONBOARDING_DONE_LEDGER_KEY, "1")
        }
        runtime.store.markWhatsNewSeen()
        runtime.store.markWhatsNewDismissed()
        return runtime
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun homeAvatarOpensStatsFromTheRealAppGraph() {
        val runtime = bootGatelessRuntime()
        compose.setContent { PulseTheme { TsfApp(runtime) } }

        waitForTag("home-avatar")
        compose.onNodeWithTag("home-avatar").performClick()

        waitForTag("stats-taste")
        compose.onNodeWithTag("stats-back").assertExists()
    }

    @Test
    fun libraryYourSoundRowOpensStatsFromTheRealAppGraph() {
        val runtime = bootGatelessRuntime()
        // One crate keeps the zero-crate CTA out of this navigation lock.
        runtime.store.createPlaylist("One Crate")

        compose.setContent { PulseTheme { TsfApp(runtime) } }
        waitForTag("tab-library")
        compose.onNodeWithTag("tab-library").performClick()

        waitForTag("library-screen")
        waitForText("YOUR SOUND")
        compose.onNodeWithText("YOUR SOUND").performScrollTo()
        // performScrollTo parks the row against the bottom edge, underneath the
        // tab bar; scroll a little further so the real input tap lands on the row.
        compose.onNodeWithTag("library-screen").performTouchInput {
            swipeUp(startY = center.y, endY = center.y - 150f)
        }
        compose.waitForIdle()
        compose.onNodeWithText("YOUR SOUND").performClick()

        waitForTag("stats-taste")
        compose.onNodeWithTag("stats-back").assertExists()
    }
}
