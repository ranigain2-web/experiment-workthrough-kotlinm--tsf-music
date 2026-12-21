package com.tsf.music.feature.ai

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.core.mindbeat.HistoricalDay
import com.tsf.music.core.mindbeat.HistoricalTrack
import com.tsf.music.core.mindbeat.SessionSnapshot
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Wave6bShellScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun premiumRendersHonestCopyRowsAndWiresCta() {
        val events = mutableListOf<String>()
        compose.setContent {
            PulseTheme {
                PremiumScreen(
                    onBack = { events += "back" },
                    onGetPremium = { events += "premium" },
                    onSeeYourSound = { events += "stats" },
                )
            }
        }

        compose.onNodeWithTag("ai-responsive").assertExists()
        compose.onNodeWithTag("premium-copy").assertIsDisplayed()
        compose.onNodeWithText(PREMIUM_HONEST_COPY).assertIsDisplayed()
        for (i in PREMIUM_FEATURES.indices) compose.onNodeWithTag("premium-feature-$i").assertExists()
        compose.onNodeWithTag("premium-cta").performScrollTo().performClick()
        compose.onNodeWithTag("premium-sound").performScrollTo().performClick()
        compose.onNodeWithTag("premium-back").performScrollTo().performClick()

        assertEquals(listOf("premium", "stats", "back"), events)
    }

    @Test
    fun genreBubblesTapThroughToTheCleanSearchSeam() {
        val taps = mutableListOf<String>()
        val bubbles = genreMapLayout(listOf("metal", "lofi", "bollywood"), 5).values.toList()
        compose.setContent {
            PulseTheme { GenreExplorerScreen(bubbles, { taps += it }, {}) }
        }
        compose.onNodeWithTag("ai-responsive").assertExists()
        compose.onNodeWithTag("genre-map-viewport").assertIsDisplayed()
        compose.onNodeWithTag("genre-metal").assertExists()
        compose.onNodeWithTag("genre-lofi").performClick()
        assertEquals("clean search receives the tapped genre", listOf("lofi"), taps)
    }

    @Test
    fun wireBusyPipelineLocksInputsAndShowsAudit() {
        val actions = mutableListOf<String>()
        val sound = WireSound(streams = 42, minutes = 90, streakDays = 3, skipRate = 0.25, topArtist = "Arijit Singh", topArtistPlays = 9)
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "", onPromptChange = { actions += "prompt" }, busy = true, stage = 2,
                    result = null, sound = sound, onRun = { actions += "run:$it" },
                    onShuffle = {}, onSave = {}, onPlay = {}, onOpenStats = { actions += "stats" },
                )
            }
        }
        compose.onNodeWithTag("ai-responsive").assertExists()
        compose.onNodeWithText(WIRE_HERO_KICKER).assertIsDisplayed()
        compose.onNodeWithTag("wire-vibe-input").assertIsDisplayed()
        for (i in WIRE_IDEAS.indices) compose.onNodeWithTag("wire-idea-$i").assertExists()
        for (i in WIRE_STAGES.indices) compose.onNodeWithTag("wire-stage-$i").assertExists()
        // Inputs are disabled while the pipeline runs — a tap must not
        // launch a second generation (parity with TS `disabled={busy}`).
        compose.onNodeWithTag("wire-idea-0").performScrollTo().performClick()
        compose.onNodeWithTag("wire-send").performScrollTo().performClick()
        assertTrue("no generation while busy", actions.isEmpty())
        compose.onNodeWithTag("wire-sound").performScrollTo().performClick()
        assertEquals(listOf("stats"), actions)
    }

    @Test
    fun wireDispatchWiresRunShuffleSaveAndPlay() {
        val actions = mutableListOf<String>()
        val result = WireResult("Midnight Wire", "Narrated locally from your ledger.", 25, "seed-1")
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "night drive", onPromptChange = {}, busy = false, stage = 5,
                    result = result, sound = null, onRun = { actions += "run:$it" },
                    onShuffle = { actions += "shuffle" }, onSave = { actions += "save" },
                    onPlay = { actions += "play" }, onOpenStats = {},
                )
            }
        }
        compose.onNodeWithTag("wire-dispatch").assertExists()
        compose.onNodeWithText("25 of 25 tracks", ignoreCase = true).assertExists()
        compose.onNodeWithTag("wire-idea-0").performScrollTo().performClick()
        compose.onNodeWithTag("wire-send").performScrollTo().performClick()
        assertEquals(listOf("run:${WIRE_IDEAS[0]}", "run:night drive"), actions.take(2))
        compose.onNodeWithTag("wire-shuffle").performScrollTo().performClick()
        compose.onNodeWithTag("wire-save").performScrollTo().performClick()
        compose.onNodeWithTag("wire-play").performScrollTo().performClick()
        assertEquals(listOf("shuffle", "save", "play"), actions.takeLast(3))
    }

    @Test
    fun statsRendersAuditRadarAndWiresNavigation() {
        val events = mutableListOf<String>()
        val summary = WrappedSummary(
            rangeDays = 30, streams = 10, minutes = 10,
            topArtist = ArtistPlay("Arijit Singh", 4), topTrack = null, midnight = null,
            aura = null, streakDays = 2, streakEndTs = null,
            topArtists = listOf(ArtistPlay("Arijit Singh", 4)), topTracks = emptyList(),
        )
        val audit = StatsAudit(minutes = 10, streams = 10, songs = 10, streakDays = 2, skipRate = 0.1, sessions = 1)
        val session = SessionSnapshot("s-shell", "FLOW", listOf("a", "b"), 2_000L, 2_000L)
        val dayTs = Calendar.getInstance().apply {
            clear()
            set(2025, Calendar.JUNE, 15, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val day = HistoricalDay(
            dayKey = "2025-06-15",
            dayStartTs = dayTs,
            minutes = 12.0,
            streams = 2,
            topTracks = listOf(HistoricalTrack("t1", "Kesariya", "Arijit Singh", 2)),
            topArtists = emptyList(),
        )
        compose.setContent {
            PulseTheme {
                StatsScreen(
                    audit = audit,
                    rewind = RewindView(RewindState.SUMMARY, summary),
                    radar = RadarAxes(0.7, 0.6, 0.4, 0.3, 0.5, 0.2),
                    topArtists = listOf(ArtistPlay("Arijit Singh", 4)),
                    onOpenTaste = { events += "taste" },
                    onShareRadar = { events += "share" },
                    onDecadeRadio = { events += "decade" },
                    sessions = listOf(session),
                    onResumeSessionById = { events += "resume:$it" },
                    timeMachine = day,
                )
            }
        }
        compose.onNodeWithTag("ai-responsive").assertExists()
        compose.onNodeWithText("THE 30-DAY AUDIT", ignoreCase = true).assertExists()
        compose.onNodeWithTag("stats-rewind").assertExists()
        compose.onNodeWithTag("stats-audit-box").assertExists()
        compose.onNodeWithTag("stats-radar").assertExists()
        compose.onNodeWithTag("stats-artist-0").assertExists()
        compose.onNodeWithTag("stats-taste").performClick()
        compose.onNodeWithTag("stats-radar-share").performScrollTo().performClick()
        compose.onNodeWithTag("resume-session-s-shell").performScrollTo().performClick()
        compose.onNodeWithTag("decade-radio-btn").performScrollTo().performClick()
        assertEquals(listOf("taste", "share", "resume:s-shell", "decade"), events)
    }

    @Test
    fun aiScreenOpensWireThroughSeamOnly() {
        var opens = 0
        compose.setContent {
            PulseTheme { AIScreen(onBack = {}, onOpenWire = { opens++ }) }
        }
        compose.onNodeWithTag("ai-responsive").assertExists()
        compose.onNodeWithTag("ai-deeplink-status").assertIsDisplayed()
        assertEquals("the thin route opens the Wire exactly once on entry", 1, opens)
        assertTrue(compose.onAllNodesWithTag("wire-vibe-input").fetchSemanticsNodes().isEmpty())
    }
}
