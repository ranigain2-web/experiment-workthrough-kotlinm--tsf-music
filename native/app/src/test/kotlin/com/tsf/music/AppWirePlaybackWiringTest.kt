package com.tsf.music

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.feature.ai.ConcertTrackInput
import com.tsf.music.feature.ai.encodeConcert
import com.tsf.music.feature.core.components.ToastController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Issue #111 — production Wire concert-room wrapper must report the real
 * resolved queue count (D4 / WireJourney.startConcertRoom contract), not the
 * candidate count.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33], qualifiers = "w411dp-h1400dp")
class AppWirePlaybackWiringTest {

    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(ComposeHostRule()).around(compose)

    @Before
    fun setUp() {
        TsfContainer.resetForTests()
        com.tsf.music.core.network.NetworkRuntime.resetForTests()
        com.tsf.music.core.network.clearArtistCachesForTests()
        com.tsf.music.core.network.resetSaavnMemosForTests()
    }

    @After
    fun tearDown() {
        com.tsf.music.core.network.NetworkRuntime.fetchImpl = null
        TsfContainer.resetForTests()
        com.tsf.music.core.network.NetworkRuntime.resetForTests()
        com.tsf.music.core.network.clearArtistCachesForTests()
        com.tsf.music.core.network.resetSaavnMemosForTests()
    }

    @Test
    fun wireConcertImportReportsUnresolvedWhenPlaybackResolvesZeroRows() {
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        val now = runtime.now()
        // A valid concert code whose only row cannot resolve through the real
        // controller (no stream URL / no catalog refresh path) -> playQueue
        // returns 0 and the seam must emit the honest unresolved toast.
        val code = encodeConcert(
            playlist = listOf(
                ConcertTrackInput(
                    id = "c1",
                    title = "Room Song",
                    artist = "Room Artist",
                    source = "saavn",
                    saavnId = "missing1",
                ),
            ),
            startAt = now,
            now = now,
        )
        assertNotNull("concert code must encode", code)

        com.tsf.music.core.network.NetworkRuntime.fetchImpl =
            com.tsf.music.core.network.FetchFn { _, _, _ ->
                com.tsf.music.core.network.FetchResponse(200, "{}")
            }

        val toast = ToastController()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PulseTheme {
                TsfWireScreen(
                    runtime = runtime,
                    toast = toast,
                    onOpenStats = {},
                    onOpenPlayer = {},
                    onPlay = { _, _ -> },
                )
            }
        }
        settle()

        compose.onNodeWithTag("concert-import-input").performScrollTo().performTextInput(code!!)
        settle()
        compose.onNodeWithTag("concert-import-btn").performScrollTo().performClick()

        awaitCondition(10_000, "unresolved concert toast shown") {
            toast.current?.message == "THE ROOM DID NOT RESOLVE — ASK FOR A FRESH CODE"
        }
        assertEquals("THE ROOM DID NOT RESOLVE — ASK FOR A FRESH CODE", toast.current?.message)
        assertEquals(emptyList<String>(), runtime.audio.controller.ui.value.queue.map { it.id })
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun awaitCondition(
        timeoutMs: Long,
        description: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            compose.mainClock.advanceTimeBy(20L)
            compose.waitForIdle()
            if (condition()) return
            Thread.sleep(15L)
        }
        compose.mainClock.advanceTimeBy(20L)
        compose.waitForIdle()
        if (!condition()) throw AssertionError("Timed out waiting for $description")
    }
}
