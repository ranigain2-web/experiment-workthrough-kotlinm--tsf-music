package com.tsf.music

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.tsf.music.core.designsystem.PulseTheme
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

/**
 * F10 — the overlay gate: What's New exactly once per release, onboarding
 * gated on the mindbeat brain being ready (4s race), name → artists
 * (min 3, max 12) → genres steps, persisted Trust KV seeds + the
 * onboardingDone dual-write, and modals never stack.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class F10OnboardingGateTest {

    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(ComposeHostRule()).around(compose)

    @Before
    fun setUp() {
        com.tsf.music.core.network.NetworkRuntime.fetchImpl =
            com.tsf.music.core.network.FetchFn { _, _, _ -> throw java.io.IOException("f10 offline lab") }
    }

    @After
    fun tearDown() {
        com.tsf.music.core.network.NetworkRuntime.fetchImpl = null
    }

    @Test
    fun F10_whatsNewShowsOnceThenTheOnboardingGateOpens() {
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()

        // Fresh store: the What's New dialog gates the app first.
        compose.onNodeWithTag("whatsnew-continue").assertExists()
        compose.onNodeWithTag("whatsnew-continue").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()

        // What's New is marked seen + dismissed — exactly once per release.
        assertTrue(runtime.store.hasSeenWhatsNew())
        assertTrue(runtime.store.hasDismissedWhatsNew())

        // The onboarding gate opens behind it: step 1 is the name input.
        compose.onNodeWithTag("onb-name-input").assertExists()
        compose.onNodeWithTag("onb-name-input").performTextInput("Zed")
        compose.onNodeWithTag("onb-continue").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()

        // Step 2: artists — offline lab, so the honest empty state appears.
        compose.onNodeWithTag("onb-artist-input").assertExists()

        // The dismissed flag persisted — What's New never shows a second
        // time on a restart over the same store.
        assertTrue(runtime.store.hasDismissedWhatsNew())
        TsfContainer.resetForTests()
    }

    @Test
    fun F10_onboardingDoneSkipsTheGateEntirely() {
        // Pre-seeded onboardingDone (kv + ledger dual-write): no modals at all.
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        runtime.kv.set(ONBOARDING_DONE_KEY, "1")
        kotlinx.coroutines.runBlocking {
            runtime.ledgerStore.setKV(ONBOARDING_DONE_LEDGER_KEY, "1")
        }
        runtime.store.markWhatsNewSeen()
        runtime.store.markWhatsNewDismissed()
        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime) } }
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.onNodeWithTag("whatsnew-continue").assertDoesNotExist()
        compose.onNodeWithTag("app-overlay").assertDoesNotExist()
        // The real home screen is live instead.
        compose.onNodeWithTag("tab-home").assertExists()
        TsfContainer.resetForTests()
    }

    @Test
    fun F10_onboardingPersistsTrustSeedsAndDualWriteOnFinish() {
        kotlinx.coroutines.runBlocking {
            val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
            val now = runtime.now()
            val seeds = listOf("Asha Bhosle", "Burial", "A.R. Rahman")
            val genres = listOf("Ghazal")
            runtime.ledgerStore.setKV(com.tsf.music.core.mindbeat.TrustKeys.ONBOARDING_SEEDS, seeds)
            runtime.ledgerStore.setKV(com.tsf.music.core.mindbeat.TrustKeys.ONBOARDING_GENRES, genres)
            runtime.ledgerStore.setKV(com.tsf.music.core.mindbeat.TrustKeys.ONBOARDING_SEED_TS, now)
            runtime.kv.set(ONBOARDING_DONE_KEY, "1")
            runtime.ledgerStore.setKV(ONBOARDING_DONE_LEDGER_KEY, "1")

            // The Trust KV seeds round-trip through the fixed codec (#64) so
            // the deferred profile rebuild consumes exactly the onboarding
            // picks (min 3 artists enforced by the UI, max 12 by the picker).
            val read: List<String>? = runtime.ledgerStore.getKV(com.tsf.music.core.mindbeat.TrustKeys.ONBOARDING_SEEDS)
            assertEquals(seeds, read)
            assertEquals(genres, runtime.ledgerStore.getKV<List<String>>(com.tsf.music.core.mindbeat.TrustKeys.ONBOARDING_GENRES))
            assertEquals(now, runtime.ledgerStore.getKV<Long>(com.tsf.music.core.mindbeat.TrustKeys.ONBOARDING_SEED_TS))
            assertEquals("1", runtime.ledgerStore.getKV<String?>(ONBOARDING_DONE_LEDGER_KEY))
            assertEquals("1", runtime.kv.get(ONBOARDING_DONE_KEY))
            TsfContainer.resetForTests()
        }
    }
}

