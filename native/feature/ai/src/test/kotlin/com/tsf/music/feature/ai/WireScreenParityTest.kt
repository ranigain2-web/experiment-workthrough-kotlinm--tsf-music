package com.tsf.music.feature.ai

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.tsf.music.core.designsystem.PulseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1600dp")
class WireScreenParityTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun sendTrimsPromptTracksVariantAndIdeaChipResetsIt() {
        val runs = mutableListOf<Pair<String, Int>>()
        var prompt by mutableStateOf("  night drive  ")
        var result by mutableStateOf<WireResult?>(null)
        val nextResult = WireResult("Midnight Wire", "Narrated locally.", 25, "seed-1")
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = prompt,
                    onPromptChange = { prompt = it },
                    busy = false,
                    stage = 5,
                    result = result,
                    sound = null,
                    onRun = {},
                    onRunVariant = { text, variant -> runs += text to variant },
                    onShuffle = {},
                    onSave = {},
                    onPlay = {},
                    onOpenStats = {},
                )
            }
        }

        compose.onNodeWithTag("wire-send").performClick()
        compose.runOnIdle { result = nextResult }
        compose.onNodeWithTag("wire-send").performClick()
        compose.onNodeWithTag("wire-idea-2").performScrollTo().performClick()
        compose.onNodeWithTag("wire-send").performScrollTo().performClick()
        assertEquals(
            listOf(
                "night drive" to 0,
                "night drive" to 1,
                WIRE_IDEAS[2] to 0,
                WIRE_IDEAS[2] to 1,
            ),
            runs,
        )
    }

    @Test
    fun variantAdvancesOnlyAfterAResultAndFailureLeavesItUnchanged() {
        val runs = mutableListOf<Pair<String, Int>>()
        var prompt by mutableStateOf("night drive")
        var busy by mutableStateOf(false)
        var result by mutableStateOf<WireResult?>(
            WireResult("Old Dispatch", "Earlier narration.", 25, "seed-0"),
        )
        val newResult = WireResult("New Dispatch", "Fresh narration.", 25, "seed-1")
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = prompt,
                    onPromptChange = { prompt = it },
                    busy = busy,
                    stage = 5,
                    result = result,
                    sound = null,
                    onRun = {},
                    onRunVariant = { text, variant ->
                        runs += text to variant
                        // Caller mirrors TS: clear the prior dispatch and go busy
                        // before the async generation settles.
                        result = null
                        busy = true
                    },
                    onShuffle = {},
                    onSave = {},
                    onPlay = {},
                    onOpenStats = {},
                )
            }
        }

        // A regeneration from an existing result asks for variant 1...
        compose.onNodeWithTag("wire-send").performClick()
        assertEquals(listOf("night drive" to 1), runs)

        // ...but a failed run (no result) must NOT commit variant 1.
        compose.runOnIdle {
            result = null
            busy = false
        }
        compose.waitForIdle()
        compose.onNodeWithTag("wire-send").performClick()
        assertEquals(listOf("night drive" to 1, "night drive" to 0), runs)

        // A successful run commits the pending variant only once a result lands.
        compose.runOnIdle {
            result = newResult
            busy = false
        }
        compose.waitForIdle()
        compose.onNodeWithTag("wire-send").performClick()
        assertEquals(
            listOf("night drive" to 1, "night drive" to 0, "night drive" to 1),
            runs,
        )
        compose.runOnIdle {
            result = newResult
            busy = false
        }
        compose.waitForIdle()
        compose.onNodeWithTag("wire-send").performClick()
        assertEquals(
            listOf(
                "night drive" to 1,
                "night drive" to 0,
                "night drive" to 1,
                "night drive" to 2,
            ),
            runs,
        )
    }

    @Test
    fun blankSendToastsFileAVibeFirstAndDoesNotRun() {
        val runs = mutableListOf<String>()
        val toasts = mutableListOf<String>()
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "   ",
                    onPromptChange = {},
                    busy = false,
                    stage = 5,
                    result = null,
                    sound = null,
                    onRun = { runs += it },
                    onShuffle = {},
                    onSave = {},
                    onPlay = {},
                    onOpenStats = {},
                    onToast = { toasts += it },
                )
            }
        }

        compose.onNodeWithTag("wire-send").performClick()
        assertEquals("blank prompt must never launch a generation", emptyList<String>(), runs)
        assertEquals(listOf(WIRE_EMPTY_PROMPT), toasts)
    }

    @Test
    fun imeGoSubmitsCurrentPromptAtDefaultVariant() {
        val runs = mutableListOf<Pair<String, Int>>()
        var prompt by mutableStateOf("")
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = prompt,
                    onPromptChange = { prompt = it },
                    busy = false,
                    stage = 5,
                    result = null,
                    sound = null,
                    onRun = {},
                    onRunVariant = { text, variant -> runs += text to variant },
                    onShuffle = {},
                    onSave = {},
                    onPlay = {},
                    onOpenStats = {},
                )
            }
        }

        compose.onNodeWithTag("wire-vibe-input").performTextInput("  night drive  ")
        compose.onNodeWithTag("wire-vibe-input").performImeAction()
        assertEquals(listOf("night drive" to 0), runs)
    }

    @Test
    fun ideaChipWritesThePromptFieldBeforeRunningIdea() {
        val events = mutableListOf<String>()
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "",
                    onPromptChange = { events += "prompt:$it" },
                    busy = false,
                    stage = 5,
                    result = null,
                    sound = null,
                    onRun = { events += "run:$it" },
                    onShuffle = {},
                    onSave = {},
                    onPlay = {},
                    onOpenStats = {},
                )
            }
        }

        compose.onNodeWithTag("wire-idea-2").performScrollTo().performClick()
        assertEquals(
            listOf("prompt:${WIRE_IDEAS[2]}", "run:${WIRE_IDEAS[2]}"),
            events,
        )
    }

    @Test
    fun dispatchCardPutsPlayInHeaderAndKeepsOnlyTwoActions() {
        var plays = 0
        val result = WireResult(
            name = "Midnight Wire",
            description = "Narrated locally from your ledger.",
            trackCount = 25,
            artworkSeed = "seed-1",
        )
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "",
                    onPromptChange = {},
                    busy = false,
                    stage = 5,
                    result = result,
                    sound = null,
                    onRun = {},
                    onShuffle = {},
                    onSave = {},
                    onPlay = { plays += 1 },
                    onOpenStats = {},
                )
            }
        }

        compose.onNodeWithText("MIDNIGHT WIRE").assertExists()
        compose.onNodeWithTag("wire-dispatch-header").assertExists()
        compose.onNodeWithTag("wire-dispatch-actions").assertExists()
        compose.onNode(
            hasTestTag("wire-play") and hasAnyAncestor(hasTestTag("wire-dispatch-header")),
            useUnmergedTree = true,
        ).assertExists()
        compose.onNode(
            hasTestTag("wire-play") and hasAnyAncestor(hasTestTag("wire-dispatch-actions")),
            useUnmergedTree = true,
        ).assertDoesNotExist()
        compose.onNode(
            hasTestTag("wire-shuffle") and hasAnyAncestor(hasTestTag("wire-dispatch-actions")),
            useUnmergedTree = true,
        ).assertExists()
        compose.onNode(
            hasTestTag("wire-save") and hasAnyAncestor(hasTestTag("wire-dispatch-actions")),
            useUnmergedTree = true,
        ).assertExists()
        compose.onNodeWithTag("wire-play").performScrollTo().performClick()
        assertEquals(1, plays)
    }

    @Test
    fun yourSoundFormatsAuditCellsAndArtistPlays() {
        val sound = WireSound(
            streams = 42,
            minutes = 90,
            streakDays = 3,
            skipRate = 0.6,
            topArtist = "Arijit Singh",
            topArtistPlays = 9,
        )
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "",
                    onPromptChange = {},
                    busy = false,
                    stage = 5,
                    result = null,
                    sound = sound,
                    onRun = {},
                    onShuffle = {},
                    onSave = {},
                    onPlay = {},
                    onOpenStats = {},
                )
            }
        }

        compose.onNodeWithText("42 STREAMS").assertExists()
        compose.onNodeWithTag("wire-sound-minutes", useUnmergedTree = true).assertTextEquals("1H 30M")
        compose.onNodeWithTag("wire-sound-streak", useUnmergedTree = true).assertTextEquals("3D")
        compose.onNodeWithTag("wire-sound-skip", useUnmergedTree = true).assertTextEquals("1%")
        compose.onNodeWithText("MINUTES").assertExists()
        compose.onNodeWithText("STREAK").assertExists()
        compose.onNodeWithText("SKIP RATE").assertExists()
        compose.onNodeWithTag("wire-sound-artist-plays", useUnmergedTree = true)
            .assertTextEquals("9 PLAYS · FULL AUDIT INSIDE")
    }

    @Test
    fun yourSoundWithoutLedgerShowsWarmingCopyAndZeros() {
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "",
                    onPromptChange = {},
                    busy = false,
                    stage = 5,
                    result = null,
                    sound = null,
                    onRun = {},
                    onShuffle = {},
                    onSave = {},
                    onPlay = {},
                    onOpenStats = {},
                )
            }
        }

        compose.onNodeWithText("LEDGER WARMING UP").assertExists()
        compose.onNodeWithTag("wire-sound-minutes", useUnmergedTree = true).assertTextEquals("0")
        compose.onNodeWithTag("wire-sound-streak", useUnmergedTree = true).assertTextEquals("0D")
        compose.onNodeWithTag("wire-sound-skip", useUnmergedTree = true).assertTextEquals("0%")
        compose.onNodeWithText("THE LEDGER IS LISTENING").assertExists()
        compose.onNodeWithTag("wire-sound-artist-plays", useUnmergedTree = true)
            .assertTextEquals("LEDGER WARMING UP — PLAY SOMETHING TO FILE DATA")
    }

    @Test
    fun soundFormattersMatchTsEdgeCases() {
        assertEquals("0", wireMinutesLabel(0))
        assertEquals("45", wireMinutesLabel(45))
        assertEquals("1H", wireMinutesLabel(60))
        assertEquals("1H 1M", wireMinutesLabel(61))
        assertEquals("2H", wireMinutesLabel(120))
        assertEquals(51, wireSkipPercent(50.6))
        assertEquals(1, wireSkipPercent(0.5))
        assertEquals(0, wireSkipPercent(0.49))
        assertEquals(0, wireSkipPercent(Double.NaN))
    }
}
