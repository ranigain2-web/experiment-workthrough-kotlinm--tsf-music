package com.tsf.music.feature.ai

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.emptyProfile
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

        compose.onNodeWithText("Taste DNA").assertIsDisplayed()
        compose.onNodeWithTag("taste-blend-card").assertIsDisplayed()
        compose.onNodeWithTag("taste-share-dna").assertIsDisplayed()
        compose.onNodeWithTag("taste-create-blend").assertIsDisplayed()
        compose.onNodeWithTag("taste-blend-input").assertIsDisplayed()
        compose.onNodeWithTag("taste-glance").assertIsDisplayed()
        compose.onNodeWithTag("taste-artist-arijit singh").assertExists()
        compose.onNodeWithTag("taste-daypart-night").assertExists()
        compose.onNodeWithText("Moods & genres", ignoreCase = true).assertExists()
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
        compose.onNodeWithTag("taste-mute-arijit singh").performScrollTo().performClick()
        compose.onNodeWithTag("taste-export").performScrollTo().performClick()
        compose.onNodeWithTag("taste-reset").performScrollTo().performClick()

        assertEquals(
            listOf("back", "share", "boost:arijit singh", "mute:arijit singh:true", "export", "reset"),
            events.filterNot { it == "blend" },
        )
        assertTrue("create-blend callback fired", "blend" in events)
    }
}
