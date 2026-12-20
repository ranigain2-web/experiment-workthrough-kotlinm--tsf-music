package com.tsf.music.feature.ai

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.core.mindbeat.SessionSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StatsPresentationTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Composable
    private fun UnderTest(
        byHour: List<Int>? = null,
        sessions: List<SessionSnapshot> = emptyList(),
        resumeBusyId: String? = null,
        onResumeSessionById: (String) -> Unit = {},
        decadeYear: Int? = null,
        decadeBusy: Boolean = false,
        onResumeSession: () -> Unit = {},
        onDecadeRadio: () -> Unit = {},
        onOpenTaste: () -> Unit = {},
        onBack: () -> Unit = {},
    ) {
        StatsScreen(
            audit = StatsAudit(10, 10, 10, 2, 0.1, 1),
            rewind = RewindView(RewindState.EMPTY),
            radar = null,
            topArtists = emptyList(),
            onOpenTaste = onOpenTaste,
            onShareRadar = {},
            onResumeSession = onResumeSession,
            onDecadeRadio = onDecadeRadio,
            byHour = byHour,
            sessions = sessions,
            resumeBusyId = resumeBusyId,
            onResumeSessionById = onResumeSessionById,
            decadeYear = decadeYear,
            decadeBusy = decadeBusy,
            onBack = onBack,
        )
    }

    @Test
    fun topBarBackWiresAndShowsAuditLabel() {
        var backs = 0
        compose.setContent { PulseTheme { UnderTest(onBack = { backs += 1 }) } }
        compose.onNodeWithText("THE 30-DAY AUDIT").assertExists()
        compose.onNodeWithTag("stats-back").performClick()
        assertEquals(1, backs)
    }

    @Test
    fun listeningClockRenders24BarsAndOnlyFourHonestLabels() {
        val byHour = IntArray(24).also { it[2] = 3; it[12] = 8; it[23] = 5 }.toList()
        compose.setContent { PulseTheme { UnderTest(byHour = byHour) } }

        compose.onNodeWithTag("stats-clock").assertExists()
        compose.onNodeWithText("LISTENING CLOCK").assertExists()
        compose.onNodeWithText("STREAMS BY HOUR — 30S+ LISTENS ONLY").assertExists()
        for (h in 0 until 24) compose.onNodeWithTag("stats-clock-bar-$h").assertExists()
        for (h in listOf(0, 6, 12, 18)) compose.onNodeWithTag("stats-clock-label-$h").assertExists()
        for (h in listOf(1, 5, 7, 23)) {
            assertEquals(0, compose.onAllNodesWithTag("stats-clock-label-$h").fetchSemanticsNodes().size)
        }
    }

    @Test
    fun emptyClockIsHiddenInsteadOfShowingTwentyFourZeroBars() {
        compose.setContent { PulseTheme { UnderTest(byHour = IntArray(24).toList()) } }
        assertEquals(0, compose.onAllNodesWithTag("stats-clock").fetchSemanticsNodes().size)
    }

    private fun testSessions() = listOf(
        SessionSnapshot("s-new", "FLOW", listOf("a", "b", "c"), 2_000L, 2_000L),
        SessionSnapshot("s-old", "WARMUP", listOf("x", "y", "z"), 1_000L, 1_000L),
    )

    @Test
    fun sessionMemoryRowsResumeById() {
        val clicks = mutableListOf<String>()
        compose.setContent {
            PulseTheme { UnderTest(sessions = testSessions(), onResumeSessionById = { clicks += it }) }
        }
        compose.onNodeWithTag("stats-session-memory").assertExists()
        compose.onNodeWithText("FLOW · 3 TRACKS", substring = true).assertExists()
        compose.onNodeWithTag("resume-session-s-new").performScrollTo().performClick()
        compose.onNodeWithTag("resume-session-s-old").performScrollTo().performClick()
        assertEquals(listOf("s-new", "s-old"), clicks)
    }

    @Test
    fun sessionMemoryBusyLocksEveryRow() {
        val clicks = mutableListOf<String>()
        compose.setContent {
            PulseTheme {
                UnderTest(sessions = testSessions(), resumeBusyId = "s-new", onResumeSessionById = { clicks += it })
            }
        }
        compose.onNodeWithText("RESUMING…").assertExists()
        compose.onNodeWithTag("resume-session-s-old").performScrollTo().performClick()
        assertTrue("no second resume while one is in flight", clicks.isEmpty())
    }

    @Test
    fun decadeButtonShowsYearAndWiresOnce() {
        val clicks = mutableListOf<String>()
        compose.setContent {
            PulseTheme { UnderTest(decadeYear = 1994, onDecadeRadio = { clicks += "decade" }) }
        }
        compose.onNodeWithText("PLAY THE SOUND OF 1994").assertExists()
        compose.onNodeWithTag("stats-decade").performScrollTo().performClick()
        assertEquals(listOf("decade"), clicks)
    }

    @Test
    fun decadeBusyShowsDialingAndLocksInput() {
        val clicks = mutableListOf<String>()
        compose.setContent {
            PulseTheme { UnderTest(decadeBusy = true, onDecadeRadio = { clicks += "decade" }) }
        }
        compose.onNodeWithText("DIALING THE DECADE…").assertExists()
        compose.onNodeWithTag("stats-decade").performScrollTo().performClick()
        assertTrue("no second dial while the ladder runs", clicks.isEmpty())
    }

    @Test
    fun tasteDnaCardShowsCopyAndOpensTaste() {
        var opens = 0
        compose.setContent {
            PulseTheme { UnderTest(onOpenTaste = { opens += 1 }) }
        }
        compose.onNodeWithTag("stats-dna-card").performScrollTo().assertExists()
        compose.onNodeWithText("Taste DNA", ignoreCase = true).assertExists()
        compose.onNodeWithText(
            "See what MINDBEAT believes — and change it",
            ignoreCase = true,
        ).assertExists()
        compose.onNodeWithTag("stats-dna-card").performScrollTo().performClick()
        assertEquals(1, opens)
    }
}
