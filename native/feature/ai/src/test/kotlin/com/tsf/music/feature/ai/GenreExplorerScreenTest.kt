package com.tsf.music.feature.ai

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private fun screenTrack(id: String): Track =
    Track(id = id, title = "Song $id", artist = "Artist", artwork = "", duration = 180.0, source = TrackSource.SAAVN)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1600dp")
class GenreExplorerScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun bubbles() = listOf(
        GenreBubble("rock", 500.0, 500.0, 100.0, 0.5, 0.5),
        GenreBubble("pop", 520.0, 500.0, 100.0, 0.6, 0.6),
    )

    @Test
    fun rawTapHitsNearestBubbleThroughSharedTransform() {
        val taps = mutableListOf<String>()
        compose.setContent {
            PulseTheme {
                GenreExplorerScreen(bubbles(), { taps += it }, {}, artCache = mutableMapOf())
            }
        }
        compose.onNodeWithTag("genre-map-viewport").assertIsDisplayed()
        compose.onNodeWithTag("genre-pop").performTouchInput {
            down(center)
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("pop"), taps)
    }

    @Test
    fun dragPansWithHalfSpeedDampingAndNeverTaps() {
        val taps = mutableListOf<String>()
        compose.setContent {
            PulseTheme {
                GenreExplorerScreen(bubbles(), { taps += it }, {}, artCache = mutableMapOf())
            }
        }
        val before = compose.onNodeWithTag("genre-rock").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("genre-map-viewport").performTouchInput {
            down(center)
            moveBy(Offset(100f, 0f))
            up()
        }
        compose.waitForIdle()
        val after = compose.onNodeWithTag("genre-rock").fetchSemanticsNode().boundsInRoot
        assertTrue("drag must not classify as a tap", taps.isEmpty())
        // 100px drag × 0.15 damping = 15px pan regardless of density.
        assertEquals(15f, after.left - before.left, 0.5f)
        assertEquals(before.top, after.top, 0.5f)
    }

    @Test
    fun remainingFingerPansAfterOtherFingerLiftsMidGesture() {
        val taps = mutableListOf<String>()
        compose.setContent {
            PulseTheme {
                GenreExplorerScreen(bubbles(), { taps += it }, {}, artCache = mutableMapOf())
            }
        }
        val before = compose.onNodeWithTag("genre-rock").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("genre-map-viewport").performTouchInput {
            val start = Offset(20f, 20f)
            down(0, start)
            down(1, start + Offset(10f, 0f))
            up(0)
            moveTo(1, start + Offset(110f, 0f))
            up(1)
        }
        compose.waitForIdle()
        val after = compose.onNodeWithTag("genre-rock").fetchSemanticsNode().boundsInRoot
        assertTrue("lifting one finger must not classify a tap", taps.isEmpty())
        assertEquals(
            "remaining finger pans from its recorded down point",
            15f,
            after.left - before.left,
            0.5f,
        )
        assertEquals(before.top, after.top, 0.5f)
    }

    @Test
    fun holdPastTapMaxIsNotATap() {
        val taps = mutableListOf<String>()
        compose.setContent {
            PulseTheme {
                GenreExplorerScreen(bubbles(), { taps += it }, {}, artCache = mutableMapOf())
            }
        }
        compose.onNodeWithTag("genre-pop").performTouchInput {
            down(center)
            advanceEventTime(600)
            up()
        }
        compose.waitForIdle()
        assertTrue("a 600ms hold is not a tap", taps.isEmpty())
    }

    @Test
    fun pinchZoomScalesBubblesAndDoesNotTap() {
        val taps = mutableListOf<String>()
        // Near the map origin so the 2× zoomed bubble stays inside the viewport
        // (mapToScreen zooms around origin; a centered bubble would clip at the edge).
        val nearOrigin = listOf(GenreBubble("rock", 150.0, 150.0, 50.0, 0.5, 0.5))
        compose.setContent {
            PulseTheme {
                GenreExplorerScreen(nearOrigin, { taps += it }, {}, artCache = mutableMapOf())
            }
        }
        val before = compose.onNodeWithTag("genre-rock").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("genre-map-viewport").performTouchInput {
            val c = center
            down(0, c - Offset(50f, 0f))
            down(1, c + Offset(50f, 0f))
            moveTo(0, c - Offset(100f, 0f))
            moveTo(1, c + Offset(100f, 0f))
            up(0)
            up(1)
        }
        compose.waitForIdle()
        val after = compose.onNodeWithTag("genre-rock").fetchSemanticsNode().boundsInRoot
        assertTrue("pinch must never classify as a tap", taps.isEmpty())
        assertEquals("zoom doubles bubble width", 2.0, (after.width / before.width).toDouble(), 0.05)
        assertTrue(
            "zoom doubles bubble width (before=${before.width} after=${after.width})",
            after.width > before.width * 1.8f,
        )
    }

    @Test
    fun tapPlaysThroughCleanSearchAndReportsResolvedCount() {
        val toasts = mutableListOf<String>()
        val taps = mutableListOf<String>()
        val queries = mutableListOf<Pair<String, Int>>()
        val queuedRows = mutableListOf<List<Track>>()
        var seenStartIndex = -1
        val rows = listOf(screenTrack("1"), screenTrack("2"), screenTrack("3"))
        val source = object : GenrePlaySource {
            override suspend fun search(query: String, limit: Int): List<Track> {
                queries += query to limit
                return rows
            }

            override suspend fun playQueue(rows: List<Track>, startIndex: Int): Int {
                queuedRows += rows
                seenStartIndex = startIndex
                return 2
            }
        }
        compose.setContent {
            PulseTheme {
                GenreExplorerScreen(
                    bubbles(), { taps += it }, {},
                    artCache = mutableMapOf(), playSource = source, onToast = { toasts += it },
                )
            }
        }
        compose.onNodeWithTag("genre-pop").performTouchInput {
            down(center)
            up()
        }
        compose.waitUntil(timeoutMillis = 3_000) { toasts.size == 1 }
        compose.waitForIdle()
        assertEquals(listOf("POP · 2 SONGS"), toasts)
        assertEquals(listOf("pop songs" to 16), queries)
        assertEquals(listOf(rows), queuedRows)
        assertEquals(0, seenStartIndex)
        assertTrue("playSource replaces the shell callback", taps.isEmpty())
    }

    @Test
    fun busyLockIgnoresConcurrentTapsAndShowsLoading() {
        val toasts = mutableListOf<String>()
        val searches = mutableListOf<String>()
        val gate = CompletableDeferred<Int>()
        val source = object : GenrePlaySource {
            override suspend fun search(query: String, limit: Int): List<Track> {
                searches += query
                return listOf(screenTrack("1"))
            }

            override suspend fun playQueue(rows: List<Track>, startIndex: Int): Int = gate.await()
        }
        compose.setContent {
            PulseTheme {
                GenreExplorerScreen(
                    bubbles(), {}, {}, artCache = mutableMapOf(), playSource = source, onToast = { toasts += it },
                )
            }
        }
        compose.onNodeWithTag("genre-pop").performTouchInput {
            down(center)
            up()
        }
        compose.waitForIdle()
        compose.onNodeWithTag("genre-loading-pop").assertExists()
        assertTrue(toasts.isEmpty())

        compose.onNodeWithTag("genre-rock").performTouchInput {
            down(center)
            up()
        }
        compose.waitForIdle()
        assertEquals("a tap while busy must not launch a second fetch", listOf("pop songs"), searches)
        assertTrue(toasts.isEmpty())

        compose.runOnIdle { gate.complete(1) }
        compose.waitUntil(timeoutMillis = 3_000) { toasts.size == 1 }
        compose.waitForIdle()
        assertEquals(listOf("POP · 1 SONGS"), toasts)
        assertTrue(compose.onAllNodesWithTag("genre-loading-pop").fetchSemanticsNodes().isEmpty())

        compose.onNodeWithTag("genre-rock").performTouchInput {
            down(center)
            up()
        }
        compose.waitUntil(timeoutMillis = 3_000) { toasts.size == 2 }
        compose.waitForIdle()
        assertEquals(listOf("pop songs", "rock songs"), searches)
        assertEquals(listOf("POP · 1 SONGS", "ROCK · 1 SONGS"), toasts)
    }

    @Test
    fun tapFailureReportsQuietMapToast() {
        val toasts = mutableListOf<String>()
        val source = object : GenrePlaySource {
            override suspend fun search(query: String, limit: Int): List<Track> {
                throw IllegalStateException("offline")
            }

            override suspend fun playQueue(rows: List<Track>, startIndex: Int): Int = rows.size
        }
        compose.setContent {
            PulseTheme {
                GenreExplorerScreen(
                    bubbles(), {}, {}, artCache = mutableMapOf(), playSource = source, onToast = { toasts += it },
                )
            }
        }
        compose.onNodeWithTag("genre-pop").performTouchInput {
            down(center)
            up()
        }
        compose.waitUntil(timeoutMillis = 3_000) { toasts.size == 1 }
        compose.waitForIdle()
        assertEquals(listOf(GENRE_PLAY_ERROR_TOAST), toasts)
        assertTrue(compose.onAllNodesWithTag("genre-loading-pop").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun artProbesAfterCompositionOncePerGenreAndCachesMisses() {
        val cache = LinkedHashMap<String, String>()
        val calls = mutableListOf<String>()
        val source = object : GenreArtSource {
            override suspend fun searchArt(query: String, limit: Int): String? {
                calls += "search:$query:$limit"
                return when (query) {
                    "metal songs" -> "https://art/metal.jpg"
                    else -> null
                }
            }

            override suspend fun artistArt(genre: String, limit: Int): String? {
                calls += "artist:$genre:$limit"
                return when (genre) {
                    "lofi" -> "https://art/lofi.jpg"
                    else -> null
                }
            }
        }
        val custom = listOf(
            GenreBubble("metal", 250.0, 250.0, 100.0, 0.9, 0.3),
            GenreBubble("lofi", 550.0, 250.0, 100.0, 0.25, 0.5),
            GenreBubble("rock", 250.0, 550.0, 100.0, 0.75, 0.5),
            GenreBubble("sleep", 550.0, 550.0, 50.0, 0.12, 0.4),
        )
        compose.setContent {
            PulseTheme {
                GenreExplorerScreen(custom, {}, {}, artSource = source, artCache = cache)
            }
        }
        compose.waitUntil(timeoutMillis = 2_000) {
            cache.containsKey("metal") && cache.containsKey("lofi") && cache.containsKey("rock")
        }
        compose.waitForIdle()

        compose.onNodeWithTag("genre-art-metal").assertExists()
        compose.onNodeWithTag("genre-art-lofi").assertExists()
        assertTrue(compose.onAllNodesWithTag("genre-art-rock").fetchSemanticsNodes().isEmpty())
        // sleep's 50-unit radius renders at 34dp (<44dp artMinSize) — never probed
        assertFalse(cache.containsKey("sleep"))
        assertTrue(calls.none { it.contains("sleep") })
        assertEquals("https://art/metal.jpg", cache["metal"])
        assertEquals("https://art/lofi.jpg", cache["lofi"])
        assertEquals("", cache["rock"])
        assertEquals(
            listOf(
                "artist:lofi:1",
                "artist:rock:1",
                "search:lofi songs:3",
                "search:metal songs:3",
                "search:rock songs:3",
            ),
            calls.sorted(),
        )
    }
}
