package com.tsf.music.feature.ai

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Dp
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private fun wireTrack(
    id: String,
    title: String,
    artist: String,
    artwork: String = "",
    album: String? = null,
    explicit: Boolean = false,
    previewOnly: Boolean = false,
    recommended: Boolean = false,
    reason: String? = null,
): Track = Track(
    id = id,
    title = title,
    artist = artist,
    artwork = artwork,
    duration = 180.0,
    source = TrackSource.SAAVN,
    album = album,
    explicit = explicit,
    previewOnly = previewOnly,
    isRecommended = recommended,
    reason = reason,
)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1600dp")
class WireDispatchFidelityTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun dispatchRendersTrackRowsCountAndQueuesFullListAtIndex() {
        val tracks = listOf(
            wireTrack("t1", "Tum Hi Ho", "Arijit Singh", album = "Aashiqui 2"),
            wireTrack(
                id = "t2",
                title = "Apna Bana Le",
                artist = "Sachin-Jigar",
                artwork = "https://art/t2.jpg",
                explicit = true,
                previewOnly = true,
                recommended = true,
                reason = "Because you played Arijit Singh",
            ),
            wireTrack("t3", "Kesariya", "Arijit Singh"),
        )
        val played = mutableListOf<Pair<List<Track>, Int>>()
        var openedPlayer = 0
        val result = WireResult(
            name = "Midnight Wire",
            description = "Narrated locally from your ledger.",
            trackCount = 99,
            artworkSeed = "seed-1",
            tracks = tracks,
        )
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "", onPromptChange = {}, busy = false, stage = 5,
                    result = result, sound = null, onRun = {}, onShuffle = {}, onSave = {},
                    onPlay = {}, onOpenStats = {}, onOpenPlayer = { openedPlayer += 1 },
                    playQueue = { rows, index ->
                        played += rows to index
                        rows.size
                    },
                )
            }
        }

        compose.onNodeWithText("3 of 25 tracks", ignoreCase = true).assertExists()
        assertEquals(3, compose.onAllNodesWithTag("track-row").fetchSemanticsNodes().size)
        compose.onNodeWithText("TUM HI HO", ignoreCase = true).assertExists()
        compose.onNodeWithText("ARIJIT SINGH · AASHIQUI 2", ignoreCase = true).assertExists()
        compose.onNodeWithText("BECAUSE YOU PLAYED ARIJIT SINGH", ignoreCase = true).assertExists()
        compose.onNodeWithText("PREVIEW", ignoreCase = true).assertExists()

        compose.onAllNodesWithTag("track-row")[1].performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 3_000) { played.size == 1 && openedPlayer == 1 }
        compose.waitForIdle()
        assertEquals(tracks, played.single().first)
        assertEquals("row press queues the full dispatch at the tapped index", 1, played.single().second)
        assertEquals("row press opens the Player after queueing, like TS", 1, openedPlayer)
    }

    @Test
    fun dispatchArtworkLoadsPhotoThroughSeamAndUsesHatchWhenNoUri() {
        val calls = mutableListOf<String>()
        val loader = object : AiImageLoader {
            @Composable
            override fun Render(uri: String, seed: String, size: Dp, modifier: Modifier) {
                calls += "$uri|$seed|${size.value}"
                Box(modifier.testTag("wire-photo"))
            }
        }
        val tracks = listOf(
            wireTrack("s1", "Photo One", "Artist", artwork = "https://art/one.jpg"),
            wireTrack("s2", "Hatch Two", "Artist", artwork = ""),
        )
        compose.setContent {
            PulseTheme {
                ProvideAiImageLoader(loader) {
                    WireScreen(
                        prompt = "", onPromptChange = {}, busy = false, stage = 5,
                        result = WireResult("Midnight Wire", "Narrated locally from your ledger.", 2, "seed-1", tracks),
                        sound = null, onRun = {}, onShuffle = {}, onSave = {},
                        onPlay = {}, onOpenStats = {},
                    )
                }
            }
        }

        compose.onNodeWithTag("wire-artwork").assertExists()
        compose.waitForIdle()
        assertTrue(
            "dispatch art uses first track artwork + id at 76dp: $calls",
            "https://art/one.jpg|s1|76.0" in calls,
        )
        assertTrue(
            "first track row uses its own artwork + id at 44dp: $calls",
            "https://art/one.jpg|s1|44.0" in calls,
        )
        assertTrue("empty artwork must not invoke the photo loader: $calls", calls.none { it.contains("s2") })
        assertEquals(
            "dispatch + one track row render a photo",
            2,
            compose.onAllNodesWithTag("wire-photo", useUnmergedTree = true).fetchSemanticsNodes().size,
        )
        assertTrue(
            "the empty-art track falls back to the hatch glyph",
            compose.onAllNodesWithText("♪", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun dispatchRowOpensPlayerImmediatelyWithoutWaitingForQueue() {
        val events = mutableListOf<String>()
        val gate = CompletableDeferred<Int>()
        val tracks = listOf(wireTrack("t1", "One", "A"), wireTrack("t2", "Two", "B"))
        val result = WireResult("Midnight Wire", "Narrated locally.", 2, "seed-1", tracks)
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "", onPromptChange = {}, busy = false, stage = 5,
                    result = result, sound = null, onRun = {}, onShuffle = {}, onSave = {},
                    onPlay = {}, onOpenStats = {},
                    onOpenPlayer = { events += "open" },
                    playQueue = { _, _ ->
                        events += "queue-start"
                        val queued = gate.await()
                        events += "queue-done"
                        queued
                    },
                )
            }
        }

        compose.onAllNodesWithTag("track-row")[0].performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(
            "TS calls playQueue without awaiting it, then navigates to Player",
            listOf("queue-start", "open"),
            events,
        )

        compose.runOnIdle { gate.complete(2) }
        compose.waitForIdle()
        assertEquals(listOf("queue-start", "open", "queue-done"), events)
    }

    @Test
    fun dispatchRowOpensPlayerEvenWhenQueueThrows() {
        val played = mutableListOf<Pair<List<Track>, Int>>()
        var openedPlayer = 0
        val tracks = listOf(wireTrack("t1", "One", "A"))
        val result = WireResult("Midnight Wire", "Narrated locally.", 1, "seed-1", tracks)
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "", onPromptChange = {}, busy = false, stage = 5,
                    result = result, sound = null, onRun = {}, onShuffle = {}, onSave = {},
                    onPlay = {}, onOpenStats = {},
                    onOpenPlayer = { openedPlayer += 1 },
                    playQueue = { rows, index ->
                        played += rows to index
                        throw IllegalStateException("engine offline")
                    },
                )
            }
        }

        compose.onAllNodesWithTag("track-row")[0].performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, played.size)
        assertEquals("queue seam failure must not reject the navigation", 1, openedPlayer)
    }

    @Test
    fun dispatchArtworkFallsBackToHatchGlyphWithoutLoader() {
        val tracks = listOf(wireTrack("s1", "Hatch One", "Artist", artwork = "https://art/one.jpg"))
        compose.setContent {
            PulseTheme {
                WireScreen(
                    prompt = "", onPromptChange = {}, busy = false, stage = 5,
                    result = WireResult("Midnight Wire", "Narrated locally from your ledger.", 1, "seed-1", tracks),
                    sound = null, onRun = {}, onShuffle = {}, onSave = {},
                    onPlay = {}, onOpenStats = {},
                )
            }
        }

        compose.onNodeWithTag("wire-artwork").assertExists()
        assertEquals(
            "no bitmap loader ⇒ dispatch art and track row art render the honest hatch glyph",
            2,
            compose.onAllNodesWithText("♪", useUnmergedTree = true).fetchSemanticsNodes().size,
        )
    }
}
