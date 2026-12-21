package com.tsf.music

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import com.tsf.music.core.database.StoreKeys
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.SessionBrain
import com.tsf.music.core.mindbeat.VibeState
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.feature.core.components.ToastController
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * #71 — Trust reset clears both onboarding markers, the stored name,
 * surface caches and the SessionBrain, and the onboarding gate opens again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class AppProfileResetTest {

    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(ComposeHostRule()).around(compose)

    @Before
    fun setUp() {
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ -> throw IOException("reset offline lab") }
    }

    @After
    fun tearDown() {
        TsfContainer.resetForTests()
        NetworkRuntime.fetchImpl = null
    }

    private fun oldListen(now: Long) = ListenRecord(
        trackId = "old-track",
        artist = "Old Artist",
        title = "Old Song",
        energy = 0.7,
        valence = 0.6,
        sessionId = "old-session",
        surface = SourceSurface.USER_QUEUE,
        startedTs = now - 1_000L,
        listenedMs = 200_000.0,
        durationMs = 200_000.0,
        completionRatio = 1.0,
        grade = ListenGrade.COMPLETED,
        wasRecommended = false,
        explorationSlot = false,
    )

    @Test
    fun resetClearsOnboardingMarkersCachesProfileAndSessionAndGateReopens() {
        runBlocking {
            val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
            val before = System.currentTimeMillis()
            runtime.store.markWhatsNewSeen()
            runtime.store.markWhatsNewDismissed()
            runtime.kv.set(ONBOARDING_DONE_KEY, "1")
            runtime.kv.set(USER_NAME_KEY, "Zed")
            runtime.ledgerStore.setKV(ONBOARDING_DONE_LEDGER_KEY, "1")
            runtime.ledgerStore.appendListen(oldListen(before))
            listOf(
                StoreKeys.CHARTS_CACHE,
                StoreKeys.HOME_FEED_CACHE,
                StoreKeys.DAILY_MIXES,
                StoreKeys.WEEKLY_CRATE,
            ).forEach { runtime.kv.set(it, "stale-cache") }
            runtime.profile.value = emptyProfile(before).also { p ->
                p.artists["Old Artist"] = AffinityEntry(10.0, before, 5)
                p.genres["Pop"] = AffinityEntry(5.0, before, 3)
            }
            runtime.session.push(oldListen(before))
            runtime.session.served("old-track", before)
            assertTrue(runtime.session.state.window.isNotEmpty())
            assertTrue(runtime.session.state.dedupSet.isNotEmpty())

            runtime.resetProfileAndOnboarding()

            assertNull("store onboardingDone marker must clear", runtime.kv.get(ONBOARDING_DONE_KEY))
            assertNull("stored user name must clear", runtime.kv.get(USER_NAME_KEY))
            assertNull(
                "ledger onboardingDone marker must clear",
                runtime.ledgerStore.getKV<String?>(ONBOARDING_DONE_LEDGER_KEY),
            )
            listOf(
                StoreKeys.CHARTS_CACHE,
                StoreKeys.HOME_FEED_CACHE,
                StoreKeys.DAILY_MIXES,
                StoreKeys.WEEKLY_CRATE,
            ).forEach { key ->
                assertNull("cache $key must clear on reset", runtime.kv.get(key))
            }
            assertTrue("profile must reset to empty", runtime.profile.value.artists.isEmpty())
            assertTrue("profile genres must reset to empty", runtime.profile.value.genres.isEmpty())
            assertTrue("ledger listens must clear", runtime.ledger.getListens(180).isEmpty())

            val fresh: SessionBrain = runtime.session
            assertTrue("session startTs must be fresh", fresh.state.startTs >= before)
            assertTrue("session window must reset", fresh.state.window.isEmpty())
            assertTrue("session artists must reset", fresh.state.sessionArtists.isEmpty())
            assertTrue("session genres must reset", fresh.state.sessionGenres.isEmpty())
            assertTrue("session energy must reset", fresh.state.energyTrajectory.isEmpty())
            assertTrue("session dedup must reset", fresh.state.dedupSet.isEmpty())
            assertEquals(VibeState.WARMUP, fresh.state.vibe)
            assertFalse(fresh.isDuplicate("old-track", before + 1_000L))

            // The onboarding gate composes against the reset state and reopens.
            compose.setContent {
                PulseTheme {
                    AppWhatsNewOnboardingGate(runtime, ToastController())
                }
            }
            compose.waitForIdle()
            compose.waitUntil(timeoutMillis = 5_000L) {
                compose.onAllNodesWithTag("onb-name-input").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("onb-name-input").assertExists()
        }
    }
}
