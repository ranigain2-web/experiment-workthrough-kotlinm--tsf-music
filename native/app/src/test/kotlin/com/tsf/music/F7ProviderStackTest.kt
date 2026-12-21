package com.tsf.music

import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.tsf.music.core.designsystem.PulseTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.rules.RuleChain
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * F7 — provider stack order: the app renders navigation at the base, the
 * player as a full-screen overlay above it, the toast host above every
 * screen, the MiniPlayer above the tab bar, and the status bar is dark-ink
 * on paper (edge-to-edge). Fonts load from the bundled res/font set so
 * nothing renders before type is ready.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class F7ProviderStackTest {

    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(ComposeHostRule()).around(compose)

    @Before
    fun setUp() {
        com.tsf.music.core.network.NetworkRuntime.fetchImpl =
            com.tsf.music.core.network.FetchFn { _, _, _ -> throw java.io.IOException("f7 offline lab") }
    }

    @After
    fun tearDown() {
        com.tsf.music.core.network.NetworkRuntime.fetchImpl = null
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

    @Test
    fun F7_toastHostSitsAboveEveryScreenAndTheMiniPlayerAboveTheTabBar() {
        val runtime = bootGatelessRuntime()
        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()

        // Base: navigation (tab bar) + screen content.
        compose.onNodeWithTag("tab-home").assertExists()
        // The toast host composes at the root — above every screen.
        compose.onNodeWithTag("app-toast-host").assertExists()

        // The mini player slot is mounted above the tab bar (F8 law); with
        // an empty queue it composes nothing (miniDisplay's honest empty),
        // so the slot itself is locked at the source level.
        val appDir = File(System.getProperty("tsf.app.dir") ?: ".")
        val tsfApp = File(appDir, "src/main/kotlin/com/tsf/music/TsfApp.kt").readText()
        // The mini player is mounted through the scaffold's dedicated slot
        // (which composes it above the tab bar, F8) and opens the player.
        assertTrue(tsfApp.contains("miniPlayer = {"))
        assertTrue(tsfApp.contains("PulseMiniPlayer(env = env, onOpen = { navigate(TsfRoutes.PLAYER) })"))

        TsfContainer.resetForTests()
    }

    @Test
    fun F7_playerOverlayComposesAboveNavigationAndDismissesBackToIt() {
        val appDir = File(System.getProperty("tsf.app.dir") ?: ".")
        val tsfApp = File(appDir, "src/main/kotlin/com/tsf/music/TsfApp.kt").readText()
        // The player is a full-screen overlay ROUTE above the navigation shell
        // (F9: eager modal), reachable from the mini player slot and dismissed
        // back to the stack.
        assertTrue(tsfApp.contains("TsfRoutes.PLAYER"))
        assertTrue(tsfApp.contains("composable(TsfRoutes.PLAYER)"))
        assertTrue(tsfApp.contains("PlayerScreen("))
        assertTrue(tsfApp.contains("onDismiss = { navController.navigateUp() }"))
        assertTrue(
            "player overlay route must sit above the navigation content",
            tsfApp.indexOf("composable(TsfRoutes.PLAYER)") > tsfApp.indexOf("NavHost("),
        )
        // The mini player opens the overlay route.
        assertTrue(tsfApp.contains("onOpen = { navigate(TsfRoutes.PLAYER) }"))
    }

    @Test
    fun F7_statusBarIsDarkInkOnPaperAndFontsAreBundledBeforeFirstFrame() {
        val appDir = File(System.getProperty("tsf.app.dir") ?: ".")
        val main = File(appDir, "src/main/kotlin/com/tsf/music/MainActivity.kt").readText()
        // F11/F32 bridge: the app root surfaces every testTag to the
        // accessibility tree (resource-id) so the Maestro E2E lab can drive
        // the real app — locked here because it is part of the provider
        // stack the app ships.
        val tsfAppRoot = File(appDir, "src/main/kotlin/com/tsf/music/TsfApp.kt").readText()
        assertTrue(
            "the app root must surface testTags as resource-ids for the E2E lab",
            tsfAppRoot.contains("testTagsAsResourceId = true"),
        )
        // Edge-to-edge with light (dark-ink) system bars on the paper theme.
        assertTrue(main.contains("enableEdgeToEdge("))
        assertTrue(main.contains("SystemBarStyle.light("))
        // The app composes TsfApp inside the PulseTheme wrapper only after the
        // container graph is installed (fonts come from the bundled res/font
        // set — verified by FontResourcesTest — so first paint is typed).
        assertTrue(main.contains("PulseTheme {"))
        assertTrue(main.contains("PulseFontsGate {"))
        assertTrue(main.contains("TsfApp()"))
        assertTrue(main.contains("TsfContainer.init(applicationContext)"))
        // The theme wrapper lives exactly once — in MainActivity, above the
        // navigation stack; the toast host + onboarding overlays compose
        // AFTER the navigation content (above every screen).
        val tsfApp = File(appDir, "src/main/kotlin/com/tsf/music/TsfApp.kt").readText()
        assertEquals(1, Regex("PulseTheme \\{").findAll(main).count())
        assertEquals(0, Regex("PulseTheme \\{").findAll(tsfApp).count())
        assertTrue(tsfApp.contains("ToastHost(controller = toast, modifier = Modifier.testTag(\"app-toast-host\"))"))
        assertTrue(tsfApp.contains("AppWhatsNewOnboardingGate(runtime = runtime, toast = toast)"))
        assertTrue(
            "toast host must compose after the nav content (higher z-order)",
            tsfApp.indexOf("ToastHost(controller = toast") > tsfApp.indexOf("PulseScaffold("),
        )
    }

    @Test
    fun F7_appRendersNothingUntilFontsLoadThenMarksReady() {
        val gate = CompletableDeferred<Boolean>()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PulseTheme {
                PulseFontsGate(loadFonts = { gate.await() }) {
                    androidx.compose.material3.Text(
                        text = "BODY",
                        modifier = androidx.compose.ui.Modifier.testTag("body-content"),
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()

        // Nothing from the app may render while fonts are still loading.
        compose.onNodeWithTag("fonts-loading").assertExists()
        compose.onNodeWithTag("fonts-ready").assertDoesNotExist()
        compose.onNodeWithTag("body-content").assertDoesNotExist()

        gate.complete(true)
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()

        compose.onNodeWithTag("fonts-ready").assertExists()
        compose.onNodeWithTag("body-content").assertExists()
        compose.onNodeWithTag("fonts-loading").assertDoesNotExist()
    }
}
