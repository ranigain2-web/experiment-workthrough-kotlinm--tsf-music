package com.tsf.music.feature.ai

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.emptyProfile
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TasteScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun profile() = emptyProfile(1_780_000_000_000L).apply {
        sessionCount = 4
        artists["arijit singh"] = AffinityEntry(4.2, 1_780_000_000_000L, 9)
        artists["pritam"] = AffinityEntry(2.0, 1_780_000_000_000L, 4)
        genres["bollywood"] = AffinityEntry(3.0, 1_780_000_000_000L, 8)
        genres["__mood_calm"] = AffinityEntry(9.9, 1_780_000_000_000L, 99)
    }

    @Test
    fun rendersBlendGlanceArtistsReasonsAndControls() {
        compose.setContent { PulseTheme { TasteScreen(profile(), TasteActions(
            onBack = {}, onShareDna = {}, onCreateBlend = {}, onExport = {},
            onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = {}, onMuteArtist = { _, _ -> }, onReset = {},
        )) } }

        compose.onNodeWithText("TASTE DNA").assertIsDisplayed()
        compose.onNodeWithTag("taste-blend-card").assertIsDisplayed()
        compose.onNodeWithTag("taste-share-dna").assertIsDisplayed()
        compose.onNodeWithTag("taste-create-blend").assertIsDisplayed()
        compose.onNodeWithTag("taste-blend-input").assertIsDisplayed()
        compose.onNodeWithTag("taste-glance").assertIsDisplayed()
        compose.onNodeWithTag("taste-artist-arijit singh").assertExists()
        compose.onNodeWithTag("taste-daypart-night").assertExists()
        compose.onNodeWithText("Moods & genres", ignoreCase = true).assertExists()
        compose.onNodeWithText("Languages", ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText("How TSF AI explains picks", ignoreCase = true).assertExists()
        for (i in 0..6) compose.onNodeWithTag("taste-reason-$i").assertExists()
        compose.onNodeWithTag("taste-disable-recs").assertExists()
        compose.onNodeWithTag("taste-export").assertExists()
        compose.onNodeWithTag("taste-data-saver").assertExists()
        compose.onNodeWithTag("taste-reset").assertExists()
    }

    @Test
    fun roundsExplorationPercentAndTitleCasesVisibleNames() {
        val p = profile().apply { exploration.epsilon = 0.235 }
        compose.setContent { PulseTheme { TasteScreen(p, TasteActions(
            onBack = {}, onShareDna = {}, onCreateBlend = {}, onExport = {},
            onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = {}, onMuteArtist = { _, _ -> }, onReset = {},
        )) } }

        compose.onNodeWithText("4 sessions learned · 2 artists · 24% exploration", ignoreCase = true).assertExists()
        compose.onNodeWithText("Exploration 24% — how often the engine risks a fresh find for you", ignoreCase = true).assertExists()
        compose.onNodeWithText("Arijit Singh", ignoreCase = true).assertExists()
        compose.onNodeWithText("Pritam", ignoreCase = true).assertExists()
        compose.onNodeWithText("Bollywood", ignoreCase = true).assertExists()
    }

    @Test
    fun interactionsReachTheWiredCallbacks() {
        val events = mutableListOf<String>()
        val actions = TasteActions(
            onBack = { events += "back" },
            onShareDna = { events += "share" },
            onCreateBlend = { events += "blend" },
            onExport = { events += "export" },
            onToggleRecommendations = { events += "recs" },
            onToggleDataSaver = { events += "saver" },
            onBoostArtist = { events += "boost:$it" },
            onMuteArtist = { name, muted -> events += "mute:$name:$muted" },
            onReset = { events += "reset" },
        )
        compose.setContent { PulseTheme { TasteScreen(profile(), actions) } }

        compose.onNodeWithTag("taste-back").performClick()
        compose.onNodeWithTag("taste-share-dna").performClick()
        compose.onNodeWithTag("taste-blend-input").performTextInput("friend-code")
        compose.onNodeWithTag("taste-create-blend").performClick()
        compose.onNodeWithTag("taste-boost-arijit singh").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("taste-mute-arijit singh").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("taste-disable-recs").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("taste-data-saver").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("taste-export").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("taste-reset").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(
            "reset waits for confirmation before firing",
            listOf("back", "share", "boost:arijit singh", "mute:arijit singh:true", "recs", "saver", "export"),
            events.filterNot { it == "blend" },
        )
        compose.onNodeWithText("Reset taste model?").assertExists()
        compose.onNodeWithTag("taste-reset-confirm").performClick()
        compose.waitForIdle()

        assertEquals(
            listOf("back", "share", "boost:arijit singh", "mute:arijit singh:true", "recs", "saver", "export", "reset"),
            events.filterNot { it == "blend" },
        )
        assertTrue("create-blend callback fired", "blend" in events)
    }

    @Test
    fun resetShowsExactTsAlertCopyAndCancelLeavesModelAlone() {
        val events = mutableListOf<String>()
        val actions = TasteActions(
            onBack = {}, onShareDna = {}, onCreateBlend = {}, onExport = {},
            onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = {}, onMuteArtist = { _, _ -> }, onReset = { events += "reset" },
        )
        compose.setContent { PulseTheme { TasteScreen(profile(), actions) } }

        compose.onNodeWithTag("taste-reset").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("taste-reset-dialog").assertExists()
        compose.onNodeWithText("Reset taste model?").assertExists()
        compose.onNodeWithText(
            "TSF AI forgets every artist, mood and daypart it learned. Your downloads, playlists and liked songs stay. Onboarding runs again on next launch.",
        ).assertExists()
        compose.onNodeWithTag("taste-reset-cancel").assertExists()
        compose.onNodeWithTag("taste-reset-confirm").assertExists()
        assertEquals("opening the alert must not reset anything", emptyList<String>(), events)

        compose.onNodeWithTag("taste-reset-cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("taste-reset-dialog").assertDoesNotExist()
        compose.onNodeWithText("Reset taste model?").assertDoesNotExist()
        assertEquals("Cancel dismisses without resetting", emptyList<String>(), events)
    }

    @Test
    fun resetConfirmAwaitsAsyncSeamAndSharesBusy() {
        val gate = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val actions = TasteActions(
            onBack = {}, onShareDna = {}, onCreateBlend = {}, onExport = {},
            onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = {}, onMuteArtist = { _, _ -> }, onReset = {},
            onResetAsync = {
                gate.await()
                events += "reset"
            },
        )
        compose.setContent { PulseTheme { TasteScreen(profile(), actions) } }

        compose.onNodeWithTag("taste-reset").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("taste-reset-confirm").performClick()
        compose.waitForIdle()
        // TS `act(...)` sets `busy` while reset runs; artist actions lock until done.
        compose.onNodeWithTag("taste-reset-dialog").assertDoesNotExist()
        compose.onNodeWithTag("taste-boost-arijit singh").performScrollTo().assertIsNotEnabled()
        assertEquals(emptyList<String>(), events)

        compose.runOnIdle { gate.complete(Unit) }
        compose.waitForIdle()
        compose.onNodeWithTag("taste-boost-arijit singh").assertIsEnabled()
        assertEquals(listOf("reset"), events)
    }

    @Test
    fun blendIgnoresBlankCodeAndShowsBusyLabelUntilDone() {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val actions = TasteActions(
            onBack = {}, onShareDna = {},
            onCreateBlend = {
                calls += 1
                if (calls == 1) gate.await()
            },
            onExport = {}, onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = {}, onMuteArtist = { _, _ -> }, onReset = {},
        )
        compose.setContent { PulseTheme { TasteScreen(profile(), actions) } }

        // TS guard: `if (!blendCode.trim() || blending) return`.
        compose.onNodeWithTag("taste-create-blend").performClick()
        compose.waitForIdle()
        assertEquals("blank code must not invoke the blend callback", 0, calls)

        compose.onNodeWithTag("taste-blend-input").performTextInput("friend-code")
        compose.onNodeWithTag("taste-create-blend").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("BLENDING…", ignoreCase = true).assertExists()
        compose.onNodeWithText("CREATE BLEND PLAYLIST", ignoreCase = true).assertDoesNotExist()
        assertEquals(1, calls)

        compose.onNodeWithTag("taste-create-blend").performClick()
        compose.waitForIdle()
        assertEquals("double submit while blending must be ignored", 1, calls)

        compose.runOnIdle { gate.complete(Unit) }
        compose.waitForIdle()
        compose.onNodeWithText("CREATE BLEND PLAYLIST", ignoreCase = true).assertExists()
        compose.onNodeWithText("BLENDING…", ignoreCase = true).assertDoesNotExist()

        compose.onNodeWithTag("taste-create-blend").performClick()
        compose.waitForIdle()
        assertEquals("button works again once blending finishes", 2, calls)
    }

    @Test
    fun blendFailureIsReportedNotThrownAndReleasesTheBusyLock() {
        var calls = 0
        val actions = TasteActions(
            onBack = {}, onShareDna = {},
            onCreateBlend = {
                calls += 1
                if (calls == 1) throw IllegalStateException("blend seam failed")
            },
            onExport = {}, onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = {}, onMuteArtist = { _, _ -> }, onReset = {},
        )
        compose.setContent { PulseTheme { TasteScreen(profile(), actions) } }

        compose.onNodeWithTag("taste-blend-input").performTextInput("friend-code")
        compose.onNodeWithTag("taste-create-blend").performClick()
        compose.waitForIdle()
        // TS createBlend catches failures (toasts the caller-side error) and
        // finally clears `blending`; the screen must never crash on a bad seam.
        compose.onNodeWithText("BLENDING…", ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText("CREATE BLEND PLAYLIST", ignoreCase = true).assertExists()
        assertEquals(1, calls)

        compose.onNodeWithTag("taste-create-blend").performClick()
        compose.waitForIdle()
        assertEquals("button remains usable after a failed blend", 2, calls)
    }

    private fun inputText(): String =
        compose.onNodeWithTag("taste-blend-input")
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test
    fun blendSuccessClearsPastedCodeForTheNextFriend() {
        val received = mutableListOf<String>()
        val actions = TasteActions(
            onBack = {}, onShareDna = {},
            onCreateBlend = { error("legacy seam must not run when a result seam is wired") },
            onCreateBlendResult = { code ->
                received += code
                true
            },
            onExport = {}, onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = {}, onMuteArtist = { _, _ -> }, onReset = {},
        )
        compose.setContent { PulseTheme { TasteScreen(profile(), actions) } }

        compose.onNodeWithTag("taste-blend-input").performTextInput("friend-code")
        compose.onNodeWithTag("taste-create-blend").performClick()
        compose.waitForIdle()

        assertEquals(listOf("friend-code"), received)
        assertEquals("a created blend clears the pasted code exactly like TS setBlendCode('')", "", inputText())
        compose.onNodeWithText("BLENDING…", ignoreCase = true).assertDoesNotExist()
        // The cleared field is blank, so pressing CREATE again is a guarded no-op.
        compose.onNodeWithTag("taste-create-blend").performClick()
        compose.waitForIdle()
        assertEquals("cleared blank code must not re-run the blend seam", 1, received.size)
    }

    @Test
    fun blendFailureKeepsPastedCodeForRetry() {
        val received = mutableListOf<String>()
        val actions = TasteActions(
            onBack = {}, onShareDna = {},
            onCreateBlend = { error("legacy seam must not run when a result seam is wired") },
            onCreateBlendResult = { code ->
                received += code
                false
            },
            onExport = {}, onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = {}, onMuteArtist = { _, _ -> }, onReset = {},
        )
        compose.setContent { PulseTheme { TasteScreen(profile(), actions) } }

        compose.onNodeWithTag("taste-blend-input").performTextInput("friend-code")
        compose.onNodeWithTag("taste-create-blend").performClick()
        compose.waitForIdle()

        assertEquals(listOf("friend-code"), received)
        assertEquals("an honest failure keeps the code for retry", "friend-code", inputText())
        compose.onNodeWithText("CREATE BLEND PLAYLIST", ignoreCase = true).assertExists()

        compose.onNodeWithTag("taste-create-blend").performClick()
        compose.waitForIdle()
        assertEquals("kept code can be retried", listOf("friend-code", "friend-code"), received)
    }

    @Test
    fun legacyBlendSeamWithoutSignalNeverClearsTheCodeOnAGuess() {
        val received = mutableListOf<String>()
        val actions = TasteActions(
            onBack = {}, onShareDna = {},
            onCreateBlend = { received += it },
            onExport = {}, onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = {}, onMuteArtist = { _, _ -> }, onReset = {},
        )
        compose.setContent { PulseTheme { TasteScreen(profile(), actions) } }

        compose.onNodeWithTag("taste-blend-input").performTextInput("friend-code")
        compose.onNodeWithTag("taste-create-blend").performClick()
        compose.waitForIdle()

        assertEquals(listOf("friend-code"), received)
        assertEquals("no success signal means the code is never cleared on a guess", "friend-code", inputText())
        compose.onNodeWithText("CREATE BLEND PLAYLIST", ignoreCase = true).assertExists()
    }

    @Test
    fun blendResultSeamFailureIsContainedAndKeepsTheCode() {
        var calls = 0
        val actions = TasteActions(
            onBack = {}, onShareDna = {},
            onCreateBlend = {},
            onCreateBlendResult = {
                calls += 1
                if (calls == 1) throw IllegalStateException("blend result seam failed")
                true
            },
            onExport = {}, onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = {}, onMuteArtist = { _, _ -> }, onReset = {},
        )
        compose.setContent { PulseTheme { TasteScreen(profile(), actions) } }

        compose.onNodeWithTag("taste-blend-input").performTextInput("friend-code")
        compose.onNodeWithTag("taste-create-blend").performClick()
        compose.waitForIdle()

        assertEquals("a throwing result seam is an honest failure, never a crash", 1, calls)
        assertEquals("failed seam keeps the pasted code", "friend-code", inputText())
        compose.onNodeWithText("BLENDING…", ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText("CREATE BLEND PLAYLIST", ignoreCase = true).assertExists()

        compose.onNodeWithTag("taste-create-blend").performClick()
        compose.waitForIdle()
        assertEquals("retry after a failed seam succeeds and clears", 2, calls)
        assertEquals("", inputText())
    }

    @Test
    fun hidesGenreAndLanguageHeadingsWhenBothListsAreEmpty() {
        compose.setContent { PulseTheme { TasteScreen(emptyProfile(1_780_000_000_000L), TasteActions(
            onBack = {}, onShareDna = {}, onCreateBlend = {}, onExport = {},
            onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = {}, onMuteArtist = { _, _ -> }, onReset = {},
        )) } }

        compose.onNodeWithText("Moods & genres", ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText("Languages", ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText("Your day, by sound", ignoreCase = true).assertExists()
    }

    @Test
    fun showsOnlyLanguageHeadingWhenGenresAreEmpty() {
        val p = profile().apply {
            genres.clear()
            languages["hindi"] = AffinityEntry(2.5, 1_780_000_000_000L, 4)
        }
        compose.setContent { PulseTheme { TasteScreen(p, TasteActions(
            onBack = {}, onShareDna = {}, onCreateBlend = {}, onExport = {},
            onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = {}, onMuteArtist = { _, _ -> }, onReset = {},
        )) } }

        compose.onNodeWithText("Moods & genres", ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText("Languages", ignoreCase = true).assertExists()
        compose.onNodeWithText("Hindi", ignoreCase = true).assertExists()
    }

    @Test
    fun rendersExactReasonFooterAndDataSaverCopy() {
        compose.setContent { PulseTheme { TasteScreen(profile(), TasteActions(
            onBack = {}, onShareDna = {}, onCreateBlend = {}, onExport = {},
            onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = {}, onMuteArtist = { _, _ -> }, onReset = {},
        ), dataSaver = false) } }

        compose.onNodeWithText(
            "Every line is backed by evidence the app actually has. No \"fans also like\" — there are no other fans, and fake social proof is banned.",
            ignoreCase = true,
        ).assertExists()
        compose.onNodeWithText(
            "Streaming at full 320 kbps. Turn on to use about a third of the data.",
            ignoreCase = true,
        ).performScrollTo().assertExists()
    }

    @Test
    fun artistBoostMuteLockWhileAsyncActionRuns() {
        val gate = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val actions = TasteActions(
            onBack = {}, onShareDna = {}, onCreateBlend = {}, onExport = {},
            onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = {}, onMuteArtist = { _, _ -> }, onReset = {},
            onBoostArtistAsync = { name ->
                gate.await()
                events += "boost:$name"
            },
            onMuteArtistAsync = { name, muted ->
                gate.await()
                events += "mute:$name:$muted"
            },
        )
        compose.setContent { PulseTheme { TasteScreen(profile(), actions) } }

        compose.onNodeWithTag("taste-boost-arijit singh").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("taste-boost-arijit singh").assertIsNotEnabled()
        compose.onNodeWithTag("taste-mute-arijit singh").assertIsNotEnabled()
        compose.onNodeWithTag("taste-mute-arijit singh").performClick()
        assertEquals(emptyList<String>(), events)

        compose.runOnIdle { gate.complete(Unit) }
        compose.waitForIdle()
        compose.onNodeWithTag("taste-boost-arijit singh").assertIsEnabled()
        compose.onNodeWithTag("taste-mute-arijit singh").assertIsEnabled()
        assertEquals(listOf("boost:arijit singh"), events)

        compose.onNodeWithTag("taste-mute-arijit singh").performClick()
        compose.waitForIdle()
        assertEquals(listOf("boost:arijit singh", "mute:arijit singh:true"), events)
    }

    @Test
    fun controlActionSharesBusyWithArtistButtonsUntilDone() {
        val gate = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val actions = TasteActions(
            onBack = {}, onShareDna = {}, onCreateBlend = {}, onExport = {},
            onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = { events += "boost:$it" },
            onMuteArtist = { name, muted -> events += "mute:$name:$muted" },
            onReset = {},
            onToggleRecommendationsAsync = {
                gate.await()
                events += "recs"
            },
        )
        compose.setContent { PulseTheme { TasteScreen(profile(), actions) } }

        compose.onNodeWithTag("taste-disable-recs").performScrollTo().performClick()
        compose.waitForIdle()
        // TS `busy` is shared by every artist action and `act(...)` control.
        compose.onNodeWithTag("taste-boost-arijit singh").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("taste-mute-arijit singh").assertIsNotEnabled()
        compose.onNodeWithTag("taste-boost-arijit singh").performClick()
        compose.waitForIdle()
        assertEquals(emptyList<String>(), events)

        compose.runOnIdle { gate.complete(Unit) }
        compose.waitForIdle()
        compose.onNodeWithTag("taste-boost-arijit singh").assertIsEnabled()
        compose.onNodeWithTag("taste-mute-arijit singh").assertIsEnabled()
        assertEquals(listOf("recs"), events)
        compose.onNodeWithTag("taste-boost-arijit singh").performClick()
        compose.waitForIdle()
        assertEquals(listOf("recs", "boost:arijit singh"), events)
    }

    @Test
    fun exportAwaitsItsSeamWithoutBlockingAndSurvivesFailure() {
        val gate = CompletableDeferred<Unit>()
        var exportCalls = 0
        val events = mutableListOf<String>()
        val actions = TasteActions(
            onBack = {}, onShareDna = {}, onCreateBlend = {}, onExport = {},
            onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = { events += "boost:$it" },
            onMuteArtist = { _, _ -> }, onReset = {},
            onExportAsync = {
                exportCalls += 1
                if (exportCalls == 1) gate.await()
                if (exportCalls == 2) throw IllegalStateException("disk full")
                events += "export:$exportCalls"
            },
        )
        compose.setContent { PulseTheme { TasteScreen(profile(), actions) } }

        compose.onNodeWithTag("taste-export").performScrollTo().performClick()
        compose.waitForIdle()
        // TS exportProfile is not part of `act`, so it never sets `busy`.
        compose.onNodeWithTag("taste-boost-arijit singh").performScrollTo().assertIsEnabled()
        compose.runOnIdle { gate.complete(Unit) }
        compose.waitForIdle()
        assertEquals(1, exportCalls)
        assertEquals(listOf("export:1"), events)

        // A throwing seam is an honest failure, never a crashed UI.
        compose.onNodeWithTag("taste-export").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(2, exportCalls)
        compose.onNodeWithTag("taste-boost-arijit singh").performScrollTo().assertIsEnabled()
        compose.onNodeWithTag("taste-boost-arijit singh").performClick()
        compose.waitForIdle()
        assertEquals(listOf("export:1", "boost:arijit singh"), events)
    }

    @Test
    fun dataSaverOnRendersHonestStreamCopy() {
        compose.setContent { PulseTheme { TasteScreen(profile(), TasteActions(
            onBack = {}, onShareDna = {}, onCreateBlend = {}, onExport = {},
            onToggleRecommendations = {}, onToggleDataSaver = {},
            onBoostArtist = {}, onMuteArtist = { _, _ -> }, onReset = {},
        ), dataSaver = true) } }

        compose.onNodeWithText(
            "Streaming at the catalog's native 96/160 kbps. Your mobile data says thanks.",
            ignoreCase = true,
        ).performScrollTo().assertExists()
    }
}
