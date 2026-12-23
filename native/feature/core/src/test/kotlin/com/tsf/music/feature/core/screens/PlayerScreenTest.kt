package com.tsf.music.feature.core.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.tsf.music.core.designsystem.CssColor
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.designsystem.Windowing
import com.tsf.music.core.model.AudioCommand
import com.tsf.music.core.model.PlaybackSnapshot
import com.tsf.music.core.network.recordingKey
import com.tsf.music.feature.core.FakeBookmarkStore
import com.tsf.music.feature.core.FakeMemoryStore
import com.tsf.music.feature.core.FakePlaybackEnv
import com.tsf.music.feature.core.PulseComposeBase
import com.tsf.music.feature.core.components.ProvidePulseImageLoader
import com.tsf.music.feature.core.components.PulseImageLoader
import com.tsf.music.feature.core.components.ToastController
import com.tsf.music.feature.core.RecordingController
import com.tsf.music.feature.core.contracts.LyricsPayload
import com.tsf.music.feature.core.contracts.PulseHapticGenre
import com.tsf.music.feature.core.contracts.PulseMetaOverride
import com.tsf.music.feature.core.contracts.PulsePlayerSettings
import com.tsf.music.feature.core.contracts.PulseRadioOutcome
import com.tsf.music.feature.core.contracts.PulseRepeatMode
import com.tsf.music.feature.core.contracts.PulseSessionReadout
import com.tsf.music.feature.core.fixtureTrack
import com.tsf.music.feature.core.library.MemoryTagsService
import com.tsf.music.feature.core.library.memoryTagId
import com.tsf.music.feature.core.player.BookmarkService
import com.tsf.music.feature.core.player.VisualizerFeatures
import com.tsf.music.feature.core.player.VisualizerTempoClass
import com.tsf.music.feature.core.player.bookmarkIdOf
import com.tsf.music.feature.core.player.BookmarksStore
import com.tsf.music.feature.core.share.PulseImageShareRequest
import com.tsf.music.feature.core.share.PulseImageShareResult
import com.tsf.music.feature.core.share.PulseShareCardData
import com.tsf.music.feature.core.share.PulseShareHost
import com.tsf.music.feature.core.share.PulseSharePlatform
import com.tsf.music.feature.core.theme.PaletteMath
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33], qualifiers = "w411dp-h1400dp")
class PlayerScreenTest : PulseComposeBase() {

    private fun playerEnv(
        track: com.tsf.music.core.model.Track,
        isPlaying: Boolean = false,
        positionMs: Long = 30_000L,
        durationMs: Long = 200_000L,
        queue: List<com.tsf.music.core.model.Track> = listOf(track),
        favorites: Set<String> = emptySet(),
        features: Map<String, Double> = emptyMap(),
        lyricsPayload: LyricsPayload = LyricsPayload(miss = true),
    ): FakePlaybackEnv {
        val controller = RecordingController(
            PlaybackSnapshot(
                currentTrack = track,
                isPlaying = isPlaying,
                positionMs = positionMs,
                durationMs = durationMs,
            ),
        )
        return FakePlaybackEnv(
            controller = controller,
            initialFavorites = favorites,
            initialQueue = queue,
            features = features,
            lyricsPayload = lyricsPayload,
        )
    }

    private fun memoryService(): MemoryTagsService = MemoryTagsService(FakeMemoryStore())

    private class TestShareHost(
        override val platform: PulseSharePlatform = PulseSharePlatform.NATIVE,
        var captureResult: String? = "file:///cache/tsf-share-card.png",
        var captureError: Exception? = null,
        var captureGate: CompletableDeferred<Unit>? = null,
        var imageResult: PulseImageShareResult = PulseImageShareResult.SHARED,
        var imageError: Exception? = null,
        var textResult: Boolean = true,
        var textError: Exception? = null,
    ) : PulseShareHost {
        var captureCalls = 0
        val cards = mutableListOf<PulseShareCardData>()
        val images = mutableListOf<PulseImageShareRequest>()
        val texts = mutableListOf<String>()

        override suspend fun captureCard(card: PulseShareCardData): String? {
            captureCalls += 1
            cards += card
            captureGate?.await()
            captureError?.let { throw it }
            return captureResult
        }

        override suspend fun shareImage(request: PulseImageShareRequest): PulseImageShareResult {
            images += request
            imageError?.let { throw it }
            return imageResult
        }

        override suspend fun shareText(text: String): Boolean {
            texts += text
            textError?.let { throw it }
            return textResult
        }
    }

    private fun settledLoader(settleDelayMs: Long? = 0L): PulseImageLoader = object : PulseImageLoader {
        @androidx.compose.runtime.Composable
        override fun Render(uri: String, contentDescription: String?, modifier: Modifier) {
            Box(modifier.fillMaxSize().testTag("img-node"))
        }

        @androidx.compose.runtime.Composable
        override fun RenderSettled(
            uri: String,
            contentDescription: String?,
            modifier: Modifier,
            onSettled: (Boolean) -> Unit,
        ) {
            Box(modifier.fillMaxSize().testTag("img-node"))
            if (settleDelayMs != null) {
                LaunchedEffect(uri) {
                    if (settleDelayMs > 0L) delay(settleDelayMs)
                    onSettled(true)
                }
            }
        }
    }

    @Test
    fun F5_player_metaOverrideAppliesToHeaderArtworkShareAndLeavesQueueRaw() {
        val active = fixtureTrack(
            id = "mo1",
            title = "Raw Title",
            artist = "Raw Artist",
            album = "Raw Album",
            artwork = "https://art/raw.jpg",
        )
        val env = playerEnv(track = active, queue = listOf(active))
        val host = TestShareHost()
        val rendered = mutableListOf<String>()
        val loader = object : PulseImageLoader {
            @androidx.compose.runtime.Composable
            override fun Render(uri: String, contentDescription: String?, modifier: Modifier) {
                rendered += uri
                Box(modifier.fillMaxSize())
            }

            @androidx.compose.runtime.Composable
            override fun RenderSettled(
                uri: String,
                contentDescription: String?,
                modifier: Modifier,
                onSettled: (Boolean) -> Unit,
            ) {
                rendered += uri
                Box(modifier.fillMaxSize())
                LaunchedEffect(uri) { onSettled(true) }
            }
        }
        setPulseContent {
            ProvidePulseImageLoader(loader) {
                PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {}, shareHost = host)
            }
        }
        settle()
        compose.onNodeWithText("RAW TITLE").assertExists()
        compose.onNodeWithText("RAW ARTIST \u00B7 RAW ALBUM").assertExists()

        rendered.clear()
        env.metaOverridesFlow.value = mapOf(
            recordingKey(active) to PulseMetaOverride(
                title = "Fixed Title",
                artist = "Fixed Artist",
                album = "Fixed Album",
                artwork = "https://art/fixed.jpg",
            ),
        )
        settle()
        compose.onNodeWithText("FIXED TITLE").assertExists()
        compose.onAllNodesWithText("RAW TITLE").assertCountEquals(0)
        compose.onNodeWithText("FIXED ARTIST \u00B7 FIXED ALBUM").assertExists()
        assertTrue(
            "displayed artwork must use the override uri: $rendered",
            rendered.contains("https://art/fixed.jpg") && !rendered.contains("https://art/raw.jpg"),
        )

        compose.onNodeWithTag("player-like-btn").performScrollTo().performClick()
        settle()
        assertEquals(1, env.toggledFavorites.size)
        assertTrue("actions must keep provider-native identity", env.toggledFavorites.single() === active)

        compose.onNodeWithTag("player-share-btn").performClick()
        settle()
        settle()
        assertEquals(1, host.captureCalls)
        val card = host.cards.single()
        assertEquals("Fixed Title", card.title)
        assertEquals("Fixed Artist", card.artist)
        assertEquals("https://art/fixed.jpg", card.artwork)

        // Queue sheet stays provider-native per TS (only Player header/art/share use the lens).
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        compose.onNodeWithTag("queue-now-row").assertExists()
        compose.onNodeWithText("RAW TITLE").assertExists()
        compose.onNodeWithText("RAW ARTIST").assertExists()
    }

    @Test
    fun F5_player_shareTextModeUsesMetaOverrideTitleAndArtist() {
        val active = fixtureTrack("mo2", title = "Raw Text Song", artist = "Raw Text Artist")
        val env = playerEnv(track = active)
        env.metaOverridesFlow.value = mapOf(
            recordingKey(active) to PulseMetaOverride(
                title = "Fixed Text Song",
                artist = "Fixed Text Artist",
            ),
        )
        val host = TestShareHost(platform = PulseSharePlatform.WEB)
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {}, shareHost = host)
        }
        settle()
        compose.onNodeWithTag("player-share-btn").performClick()
        settle()
        assertEquals(0, host.captureCalls)
        assertEquals(
            listOf("Fixed Text Song \u2014 Fixed Text Artist\nPlaying on TSF Music"),
            host.texts,
        )
    }

    @Test
    fun F24_player_controlsProgressBookmarkDoubleTapShareAndDismiss() {
        val track = fixtureTrack("t1", title = "Song One", artist = "Artist One", album = "Album One")
        val env = playerEnv(track = track, favorites = setOf("t1"))
        val memoryService = memoryService()
        val bookmarkStore = FakeBookmarkStore()
        val bookmarks = BookmarkService(bookmarkStore)
        val clock = 500_000L
        val shares = mutableListOf<String>()
        var dismissed = 0
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService,
                onDismiss = { dismissed += 1 },
                bookmarks = bookmarks,
                now = { clock },
                onShare = { shares += it },
            )
        }
        settle()
        listOf(
            "player-screen",
            "player-wash",
            "player-dismiss",
            "player-queue-btn",
            "player-artwork",
            "player-like-btn",
            "progress-bar",
            "progress-fill",
            "player-shuffle",
            "player-prev",
            "player-toggle",
            "player-next",
            "player-repeat",
            "lyrics-card",
            "player-cast-btn",
            "player-share-btn",
            "player-save-btn",
            "player-focus-btn",
        ).forEach { tag -> compose.onNodeWithTag(tag).assertExists() }
        compose.onNodeWithText("SONG ONE").assertExists()
        compose.onNodeWithText("ARTIST ONE \u00B7 ALBUM ONE").assertExists()
        compose.onNodeWithText("0:30").assertExists()
        compose.onNodeWithText("-2:50").assertExists()

        compose.onNodeWithTag("player-prev").performScrollTo().performClick()
        settle()
        compose.onNodeWithTag("player-next").performScrollTo().performClick()
        settle()
        compose.onNodeWithTag("player-toggle").performScrollTo().performClick()
        settle()
        assertEquals(
            listOf(AudioCommand.SkipPrevious, AudioCommand.SkipNext, AudioCommand.Resume),
            env.controller.commands,
        )

        env.controller.setState(
            PlaybackSnapshot(
                currentTrack = track,
                isPlaying = true,
                positionMs = 30_000L,
                durationMs = 200_000L,
            ),
        )
        settle()
        compose.onNodeWithTag("player-toggle").performScrollTo().performClick()
        settle()
        assertEquals(AudioCommand.Pause, env.controller.commands.last())

        compose.onNodeWithTag("player-like-btn").performScrollTo().performClick()
        settle()
        assertEquals(listOf(track), env.toggledFavorites)

        compose.onNodeWithTag("progress-bar").performScrollTo().performTouchInput { click(center) }
        settle()
        assertEquals(1, env.seeks.size)
        assertEquals(100_000L, env.seeks.last())

        // F7: a still press-and-hold SAVES a bookmark at the press location
        // (30s of a 200s track = 15% across the bar).
        compose.onNodeWithTag("progress-bar").performScrollTo().performTouchInput {
            down(Offset(width * 0.15f, centerY))
            advanceEventTime(600L)
            up()
        }
        settle()
        settle()
        val bookmarkId = bookmarkIdOf("songone|artistone", 30_000.0)
        val saved = bookmarkStore.rows[bookmarkId]
        assertNotNull(saved)
        assertEquals(30_000.0, saved!!.positionMs, 0.0)
        assertEquals(clock, saved.createdAt)
        compose.onNodeWithText("BOOKMARK \u00B7 0:30").assertExists()
        compose.onNodeWithTag("bookmark-dot-$bookmarkId").performScrollTo().assertExists()
        val seeksBeforeDot = env.seeks.size
        compose.onNodeWithTag("bookmark-dot-$bookmarkId").performScrollTo().performClick()
        settle()
        assertEquals(seeksBeforeDot + 1, env.seeks.size)
        assertEquals(30_000L, env.seeks.last())

        val togglesBeforeArt = env.toggledFavorites.size
        compose.onNodeWithTag("player-artwork").performScrollTo().performClick()
        settle()
        assertEquals(togglesBeforeArt, env.toggledFavorites.size)
        compose.onNodeWithTag("player-artwork").performScrollTo().performClick()
        settle()
        assertEquals(togglesBeforeArt + 1, env.toggledFavorites.size)
        assertEquals(track, env.toggledFavorites.last())

        compose.onNodeWithTag("player-share-btn").performClick()
        settle()
        assertEquals(listOf("Song One \u2014 Artist One\nPlaying on TSF Music"), shares)
        compose.onNodeWithTag("player-cast-btn").performClick()
        settle()
        compose.onNodeWithText("NO CAST DEVICES NEARBY").assertExists()
        compose.onNodeWithTag("player-save-btn").performClick()
        settle()
        compose.onNodeWithTag("track-menu").assertExists()
        compose.onNodeWithTag("track-menu-play-next").performClick()
        settle()
        assertEquals(listOf(track), env.playNextCalls)
        compose.onNodeWithTag("track-menu").assertDoesNotExist()

        compose.onNodeWithTag("player-dismiss").performScrollTo().performClick()
        settle()
        assertEquals(1, dismissed)
    }

    @Test
    fun F24_progressBarStripedTrackAndBookmarkDotsOnBar() {
        val track = fixtureTrack("t1", title = "Song One", artist = "Artist One")
        val env = playerEnv(track = track, positionMs = 30_000L, durationMs = 200_000L)
        val store = FakeBookmarkStore()
        runBlocking { BookmarkService(store).add("songone|artistone", 100_000.0, "", 123L) }
        val bookmarks = BookmarkService(store)
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                bookmarks = bookmarks,
            )
        }
        settle()

        // Track: 2dp ink border on paper2, 90 hard ink stripes over the orange fill.
        compose.onNodeWithTag("progress-bar").assertExists()
        compose.onNodeWithTag("progress-fill").assertExists()
        compose.onAllNodesWithTag("progress-stripe", useUnmergedTree = true).assertCountEquals(90)

        // F7 — bookmark dot lives on the bar itself, not in a label chip row.
        val dotId = bookmarkIdOf("songone|artistone", 100_000.0)
        compose.onNodeWithTag("bookmark-dot-$dotId", useUnmergedTree = true).assertExists()

        // A quick tap within dotHitPx (14px) of the dot jumps to the bookmark
        // position rather than seeking the raw touch fraction.
        compose.onNodeWithTag("progress-bar").performScrollTo().performTouchInput {
            val dotX = width * 0.5f
            down(Offset(dotX + 6f, centerY))
            up()
        }
        settle()
        assertEquals(listOf(100_000L), env.seeks)
    }

    @Test
    fun F24_progressBarScrubDragShowsScrubLabelsAndSeeksOnRelease() {
        val track = fixtureTrack("t1", title = "Song One", artist = "Artist One")
        val env = playerEnv(track = track, positionMs = 30_000L, durationMs = 200_000L)
        val bookmarks = BookmarkService(FakeBookmarkStore())
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                bookmarks = bookmarks,
            )
        }
        settle()
        compose.onNodeWithText("0:30").assertExists()
        compose.onNodeWithText("-2:50").assertExists()

        // Drag scrub updates the labels live to the scrub position.
        compose.onNodeWithTag("progress-bar").performScrollTo().performTouchInput {
            down(Offset(width * 0.25f, centerY))
            moveTo(Offset(width * 0.75f, centerY))
        }
        settle()
        compose.onNodeWithText("2:30").assertExists()
        compose.onNodeWithText("-0:50").assertExists()
        compose.onNodeWithTag("progress-bar").performTouchInput { up() }
        settle()
        assertEquals(listOf(150_000L), env.seeks)

        // A long-held drag is still a scrub — travel gate wins over the hold.
        compose.onNodeWithTag("progress-bar").performTouchInput {
            down(Offset(width * 0.10f, centerY))
            moveTo(Offset(width * 0.60f, centerY), delayMillis = 50L)
            advanceEventTime(600L)
            up()
        }
        settle()
        assertEquals(listOf(150_000L, 120_000L), env.seeks)
    }

    @Test
    fun F24_progressBarLongPressSavesAtPressLocationAndHoldOnDotDeletes() {
        val track = fixtureTrack("t1", title = "Song One", artist = "Artist One")
        val env = playerEnv(track = track, positionMs = 30_000L, durationMs = 200_000L)
        val store = FakeBookmarkStore()
        val bookmarks = BookmarkService(store)
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                bookmarks = bookmarks,
                now = { 500_000L },
            )
        }
        settle()

        // Press-and-hold at 25% = 50s: saves there (never at the playback
        // position or as a seek).
        compose.onNodeWithTag("progress-bar").performScrollTo().performTouchInput {
            down(Offset(width * 0.25f, centerY))
            advanceEventTime(600L)
            up()
        }
        settle()
        settle()
        val savedId = bookmarkIdOf("songone|artistone", 50_000.0)
        val saved = store.rows[savedId]
        assertNotNull(saved)
        assertEquals(50_000.0, saved!!.positionMs, 0.0)
        assertEquals(500_000L, saved.createdAt)
        assertEquals(emptyList<Long>(), env.seeks)
        compose.onNodeWithText("BOOKMARK \u00B7 0:50").assertExists()
        compose.onNodeWithTag("bookmark-dot-$savedId", useUnmergedTree = true).assertExists()

        // Hold NEAR the dot but outside the narrow 4px delete radius (10px
        // away): saves a new bookmark there instead of silently destroying it.
        compose.onNodeWithTag("progress-bar").performTouchInput {
            val dotX = width * 0.25f
            down(Offset(dotX + 10f, centerY))
            advanceEventTime(600L)
            up()
        }
        settle()
        settle()
        assertNotNull(store.rows[savedId])
        val ids = store.rows.keys.toList()
        assertEquals(2, ids.size)
        val nearId = ids.first { it != savedId }
        assertTrue(nearId.startsWith("songone|artistone:"))

        // Hold ON the dot itself: removes it, reloads dots, toast says so,
        // and the gesture never seeks.
        compose.onNodeWithTag("progress-bar").performTouchInput {
            val dotX = width * 0.25f
            down(Offset(dotX + 2f, centerY))
            advanceEventTime(600L)
            up()
        }
        settle()
        settle()
        assertNull(store.rows[savedId])
        assertEquals(1, store.rows.size)
        assertEquals(emptyList<Long>(), env.seeks)
        compose.onNodeWithTag("bookmark-dot-$savedId", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("BOOKMARK REMOVED").assertExists()
    }

    @Test
    fun F24_progressBarHitSurfaceMatchesBarHitPaddingAndNegativeMargin() {
        val track = fixtureTrack("t1", title = "Song One", artist = "Artist One")
        val env = playerEnv(track = track, positionMs = 30_000L, durationMs = 200_000L)
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                bookmarks = BookmarkService(FakeBookmarkStore()),
            )
        }
        settle()
        compose.onNodeWithTag("progress-bar").performScrollTo()
        settle()

        // TS barHit: paddingVertical 8 + marginVertical -4 around the 14dp
        // track -> the track sits 4dp below the 18dp section margin (22dp
        // from the title rule) and the times row sits 11dp below the track
        // (4dp residual padding + 7dp times marginTop).
        val title = compose.onNodeWithTag("player-title-section").getUnclippedBoundsInRoot()
        val bar = compose.onNodeWithTag("progress-bar").getUnclippedBoundsInRoot()
        // The title-section tag sits inside its 14dp bottom padding; add it
        // back to reach the rule's outer bottom before the 22dp progress gap.
        val titleOuterBottom = title.bottom.value + PlayerArtworkSpec.TITLE_SECTION_PADDING_BOTTOM_DP
        assertEquals(22f, bar.top.value - titleOuterBottom, 0.6f)
        val time = compose.onNodeWithText("0:30").getUnclippedBoundsInRoot()
        assertEquals(11f, (time.top - bar.bottom).value, 0.6f)

        // The gesture surface extends 8dp beyond the track; taps 4dp above /
        // below the visible bar must still seek (the old padding-before-
        // pointerInput chain exposed only the 14dp track).
        val bounds = compose.onNodeWithTag("progress-bar").fetchSemanticsNode().boundsInRoot
        val density = compose.density.density
        val x = bounds.center.x
        compose.onRoot().performTouchInput {
            down(Offset(x, bounds.top - 4f * density))
            up()
        }
        settle()
        assertEquals(listOf(100_000L), env.seeks)
        compose.onRoot().performTouchInput {
            down(Offset(x, bounds.bottom + 4f * density))
            up()
        }
        settle()
        assertEquals(listOf(100_000L, 100_000L), env.seeks)
    }

    @Test
    fun F24_queueActionPressedOpacityAndButtonRoleMatchTS() {
        // Pure press-state alpha mapping from TS Pressable styles.
        assertEquals(1f, QueueActionSpec.alpha(enabled = true, pressed = false), 0f)
        assertEquals(0.6f, QueueActionSpec.alpha(enabled = true, pressed = true), 0f)
        assertEquals(0.4f, QueueActionSpec.alpha(enabled = false, pressed = false), 0f)
        assertEquals(0.4f, QueueActionSpec.alpha(enabled = false, pressed = true), 0f)

        val active = fixtureTrack("t0", title = "Active Song")
        val env = playerEnv(track = active, isPlaying = true, queue = listOf(active, fixtureTrack("u1")))
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        listOf("surprise-me-btn", "concert-share-btn").forEach { tag ->
            val role = compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.Role]
            assertEquals(tag, Role.Button, role)
        }
    }

    @Test
    fun F24_player_shuffleAndRepeatControlsDrivePlayerState() {
        val track = fixtureTrack("t1", title = "Song One")
        val env = playerEnv(track = track)
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
            )
        }
        settle()
        compose.onNodeWithTag("player-shuffle").performScrollTo().assertIsNotSelected()
        compose.onNodeWithTag("player-repeat").performScrollTo().assertIsNotSelected()
        compose.onNodeWithTag("player-repeat-one", useUnmergedTree = true).assertDoesNotExist()

        compose.onNodeWithTag("player-shuffle").performClick()
        settle()
        assertEquals(listOf(true), env.shuffleCalls)
        compose.onNodeWithTag("player-shuffle").assertIsSelected()
        compose.onNodeWithTag("player-shuffle").performClick()
        settle()
        assertEquals(listOf(true, false), env.shuffleCalls)
        compose.onNodeWithTag("player-shuffle").assertIsNotSelected()

        compose.onNodeWithTag("player-repeat").performClick()
        settle()
        assertEquals(listOf(PulseRepeatMode.QUEUE), env.repeatCalls)
        compose.onNodeWithTag("player-repeat").assertIsSelected()
        compose.onNodeWithTag("player-repeat-one", useUnmergedTree = true).assertDoesNotExist()

        compose.onNodeWithTag("player-repeat").performClick()
        settle()
        assertEquals(listOf(PulseRepeatMode.QUEUE, PulseRepeatMode.TRACK), env.repeatCalls)
        compose.onNodeWithTag("player-repeat").assertIsSelected()
        compose.onNodeWithTag("player-repeat-one", useUnmergedTree = true).assertExists()

        compose.onNodeWithTag("player-repeat").performClick()
        settle()
        assertEquals(
            listOf(PulseRepeatMode.QUEUE, PulseRepeatMode.TRACK, PulseRepeatMode.OFF),
            env.repeatCalls,
        )
        compose.onNodeWithTag("player-repeat").assertIsNotSelected()
        compose.onNodeWithTag("player-repeat-one", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun F24_player_singAlongKaraokeActiveLineAndTapSeek() {
        val track = fixtureTrack("sa", title = "Karaoke Song")
        val synced = "[00:01.00]Line one here\n" +
            "[00:04.00]Line two words\n" +
            "[00:08.00]Line three now\n" +
            "[00:12.00]Line four end"
        val env = playerEnv(
            track = track,
            isPlaying = true,
            positionMs = 2_000L,
            durationMs = 30_000L,
            lyricsPayload = LyricsPayload(synced = synced),
        )
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
            )
        }
        settle()
        compose.onNodeWithText("SING ALONG").assertExists()
        compose.onNodeWithTag("singalong-scroll").assertExists()
        compose.onNodeWithTag("singalong-active").assertExists()
        compose.onNodeWithTag("karaoke-active-line", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("SYNCED \u00B7 TAP ANY LINE TO JUMP THERE").assertExists()

        compose.onNodeWithTag("singalong-active").performScrollTo().performClick()
        settle()
        assertEquals(listOf(1_000L), env.seeks)
    }

    @Test
    fun F24_player_lyricsExcerptThreeLinesAndStoryLine() {
        val track = fixtureTrack("ex", title = "Excerpt Song")
        val plain = "[00:01]Excerpt line one\n" +
            "[00:02]Excerpt line two\n" +
            "[00:03]Excerpt line three\n" +
            "[00:04]Excerpt line four"
        val env = playerEnv(
            track = track,
            lyricsPayload = LyricsPayload(plain = plain),
        )
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                story = "Recorded in one take.",
            )
        }
        settle()
        compose.onNodeWithText("LYRICS \u00B7 VIA LRCLIB").assertExists()
        compose.onNodeWithTag("lyrics-excerpt").assertExists()
        compose.onNodeWithText(
            "Excerpt line one\nExcerpt line two\nExcerpt line three",
        ).assertExists()
        compose.onAllNodesWithText("Excerpt line four").assertCountEquals(0)
        compose.onNodeWithTag("song-story-line").assertExists()
        compose.onNodeWithText("Recorded in one take.", substring = true).assertExists()
        compose.onNodeWithTag("singalong-scroll").assertDoesNotExist()
    }

    @Test
    fun F24_player_lyricsMissTapRetriesFetch() {
        val track = fixtureTrack("miss", title = "No Lyrics Song")
        val env = playerEnv(
            track = track,
            lyricsPayload = LyricsPayload(miss = true),
        )
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
            )
        }
        settle()
        compose.onNodeWithTag("lyrics-miss-retry").performScrollTo().assertExists()
        compose.onNodeWithText(
            "NO LYRICS FILED \u00B7 INSTRUMENTAL OR OFF-DESK \u2014 TAP TO RETRY",
        ).assertExists()
        val before = env.lyricsFetches
        assertEquals(1, before) // one LaunchedEffect fetch on load
        compose.onNodeWithTag("lyrics-miss-retry").performScrollTo().performClick()
        settle()
        settle()
        assertEquals(before + 1, env.lyricsFetches)
    }

    @Test
    fun F24_player_memoryTagsChipEditorSavePreviewDelete() {
        val track = fixtureTrack("mem", title = "Memory Song")
        val store = FakeMemoryStore()
        val service = MemoryTagsService(store)
        val clock = 1_750_000_000_000L
        val first = runBlocking {
            service.attach("memorysong|artistmem", 1_700_000_000_000L, "first note")
        }!!
        val env = playerEnv(track = track)
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = service,
                onDismiss = {},
                now = { clock },
            )
        }
        settle()
        settle()
        compose.onNodeWithTag("memory-chip").performScrollTo().assertExists()
        compose.onNodeWithText("MEMORIES \u00B7 1").assertExists()
        compose.onNodeWithTag("memory-list").assertDoesNotExist()

        compose.onNodeWithTag("memory-chip").performScrollTo().performClick()
        settle()
        compose.onNodeWithTag("memory-list").performScrollTo().assertExists()
        compose.onNodeWithTag("memory-row-${first.id}").performScrollTo().assertExists()
        compose.onNodeWithText("first note").assertExists()
        compose.onNodeWithTag("memory-del-${first.id}").assertExists()

        compose.onNodeWithTag("memory-tag-btn").performScrollTo().performClick()
        settle()
        compose.onNodeWithTag("memory-tag-editor").performScrollTo().assertExists()
        compose.onNodeWithTag("memory-tag-input").performTextInput("second note")
        settle()
        compose.onNodeWithTag("memory-tag-save").performScrollTo().performClick()
        settle()
        settle()
        val secondId = memoryTagId("memorysong|artistmem", clock)
        assertEquals(2, store.rows.size)
        assertEquals("second note", store.rows[secondId]?.note)
        compose.onNodeWithTag("memory-tag-editor").assertDoesNotExist()
        compose.onNodeWithText("MEMORIES \u00B7 2").assertExists()
        compose.onNodeWithText("MOMENT TAGGED \u00B7 LIVES ON THIS DEVICE ONLY").assertExists()
        compose.onNodeWithTag("memory-row-$secondId").performScrollTo().assertExists()
        compose.onNodeWithText("second note").assertExists()

        compose.onNodeWithTag("memory-del-${first.id}").performScrollTo().performClick()
        settle()
        settle()
        assertEquals(1, store.rows.size)
        compose.onNodeWithTag("memory-row-${first.id}").assertDoesNotExist()
        compose.onNodeWithText("first note").assertDoesNotExist()
        compose.onNodeWithText("MEMORIES \u00B7 1").assertExists()

        compose.onNodeWithTag("memory-tag-btn").performScrollTo().performClick()
        settle()
        compose.onNodeWithTag("memory-tag-input").performTextInput("discarded note")
        compose.onNodeWithTag("memory-tag-cancel").performScrollTo().performClick()
        settle()
        compose.onNodeWithTag("memory-tag-editor").assertDoesNotExist()
        assertEquals(1, store.rows.size)
    }

    private fun allEqualFeatures(tracks: List<com.tsf.music.core.model.Track>): Map<String, Double> =
        tracks.associate { it.id to 0.5 }

    @Test
    fun F24_player_queueSheetVibeSurpriseConcertSpeedCrossfadeAndRemove() {
        val active = fixtureTrack("t0", title = "Active Song")
        val upNext = (1..5).map { fixtureTrack("u$it", title = "Up Next $it") }
        val queue = listOf(active) + upNext
        val env = playerEnv(
            track = active,
            queue = queue,
            features = allEqualFeatures(queue),
        )
        val clock = 1_700_000_000_000L
        val shares = mutableListOf<String>()
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                now = { clock },
                onShare = { shares += it },
            )
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        compose.onNodeWithTag("queue-sheet").assertExists()
        compose.onNodeWithTag("queue-close").assertExists()
        compose.onNodeWithTag("queue-pill-smart-shuffle").assertExists()
        compose.onNodeWithTag("queue-pill-autoplay").assertExists()
        compose.onNodeWithTag("sleep-pill-btn").assertExists()
        compose.onNodeWithTag("vibe-sort-btn").assertExists()
        compose.onNodeWithTag("surprise-me-btn").assertExists()
        compose.onNodeWithTag("concert-share-btn").assertExists()
        listOf(
            "speed-chip-0.75", "speed-chip-1", "speed-chip-1.25", "speed-chip-1.5", "speed-chip-2",
            "crossfade-chip-0", "crossfade-chip-2", "crossfade-chip-4",
            "crossfade-chip-6", "crossfade-chip-8", "crossfade-chip-12",
        ).forEach { tag -> compose.onNodeWithTag(tag).assertExists() }
        compose.onNodeWithTag("queue-row-u1").assertExists()
        compose.onNodeWithTag("queue-remove-u1").assertExists()
        compose.onNodeWithText("6 TRACKS \u00B7 SMART SHUFFLE OFF").assertExists()

        compose.onNodeWithTag("queue-pill-smart-shuffle").performClick()
        settle()
        compose.onNodeWithText("6 TRACKS \u00B7 SMART SHUFFLE ON").assertExists()
        compose.onNodeWithTag("queue-pill-smart-shuffle").performClick()
        settle()
        compose.onNodeWithText("6 TRACKS \u00B7 SMART SHUFFLE OFF").assertExists()
        compose.onNodeWithTag("queue-pill-autoplay").performClick()
        settle()

        val surprisePick = fixtureTrack("surprise", title = "Surprise Song")
        env.surprise = surprisePick
        compose.onNodeWithTag("surprise-me-btn").performClick()
        settle()
        settle()
        assertEquals(
            listOf(listOf(active, surprisePick, upNext[0], upNext[1], upNext[2], upNext[3], upNext[4])),
            env.replacedQueues,
        )
        compose.onNodeWithText("PLAYING A SURPRISE PICK \u2014 SEE IF IT STICKS").assertExists()
        compose.onNodeWithText("7 TRACKS \u00B7 SMART SHUFFLE OFF").assertExists()
        compose.onNodeWithTag("queue-row-surprise").assertExists()

        val beforeVibe = env.replacedQueues.size
        compose.onNodeWithTag("vibe-sort-btn").performClick()
        settle()
        settle()
        assertEquals(beforeVibe + 1, env.replacedQueues.size)
        val sorted = env.replacedQueues.last()
        assertEquals(7, sorted.size)
        assertEquals(env.queue.value.map { it.id }.sorted(), sorted.map { it.id }.sorted())
        compose.onNodeWithText("SHUFFLED BY VIBE \u00B7 7 TRACKS").assertExists()

        val queueForShare = env.queue.value
        compose.onNodeWithTag("concert-share-btn").performClick()
        settle()
        val expectedCode = ConcertSpec.encode(
            queueForShare,
            clock + ConcertSpec.SHARE_LEAD_IN_MS,
        )!!
        assertEquals(
            listOf(
                "CONCERT CODE \u2014 start this queue together (\u00B1500ms clock drift is real):\n\n$expectedCode",
            ),
            shares,
        )

        compose.onNodeWithTag("speed-chip-1.5").performClick()
        settle()
        compose.onNodeWithTag("speed-chip-2").performClick()
        settle()
        assertEquals(listOf(1.5, 2.0), env.rates)
        compose.onNodeWithTag("crossfade-chip-4").performClick()
        settle()
        compose.onNodeWithTag("crossfade-chip-12").performClick()
        settle()
        assertEquals(listOf(4, 12), env.crossfades)

        compose.onNodeWithTag("queue-remove-u2").performScrollTo().performClick()
        settle()
        assertEquals(listOf("u2"), env.removed)
        compose.onNodeWithTag("queue-row-u2").assertDoesNotExist()

        compose.onNodeWithTag("queue-close").performClick()
        settle()
        compose.onNodeWithTag("queue-sheet").assertDoesNotExist()
    }

    @Test
    fun F24_player_queueSheetNowRowRecommendedMarkerPillSwitchesAndEngineNotes() {
        val active = fixtureTrack("t0", title = "Active Song", artist = "Artist Zero")
        val plain = fixtureTrack("u1", title = "Up Next 1", artist = "Artist One")
        val recommended = fixtureTrack(
            "u2",
            title = "Recommended Track",
            artist = "Artist Two",
            isRecommended = true,
        )
        val env = playerEnv(
            track = active,
            isPlaying = true,
            queue = listOf(active, plain, recommended),
        )
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
            )
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()

        // NOW row: active track with equalizer + title/artist above NEXT UP.
        compose.onNodeWithTag("queue-now-row").assertExists()
        compose.onAllNodesWithTag("equalizer-bars").assertCountEquals(1)
        compose.onAllNodesWithText("ACTIVE SONG").assertCountEquals(2)
        compose.onNodeWithText("ARTIST ZERO").assertExists()
        compose.onNodeWithTag("queue-row-t0").assertDoesNotExist()
        compose.onNodeWithText("NEXT UP").assertExists()

        // Recommended rows carry the sparkle marker; plain rows do not.
        compose.onNodeWithText("\u2726 RECOMMENDED TRACK").assertExists()
        compose.onNodeWithText("UP NEXT 1").assertExists()
        compose.onNodeWithText("\u2726 UP NEXT 1").assertDoesNotExist()

        // Pills render 8dp square switches and expose selection state.
        listOf(
            "queue-pill-smart-shuffle-switch",
            "queue-pill-autoplay-switch",
            "sleep-pill-btn-switch",
        ).forEach { tag -> compose.onNodeWithTag(tag, useUnmergedTree = true).assertExists() }
        compose.onNodeWithTag("queue-pill-smart-shuffle").assertIsNotSelected()
        compose.onNodeWithTag("queue-pill-autoplay").assertIsSelected()
        compose.onNodeWithTag("sleep-pill-btn").assertIsNotSelected()
        compose.onNodeWithTag("queue-pill-smart-shuffle").performClick()
        settle()
        compose.onNodeWithTag("queue-pill-smart-shuffle").assertIsSelected()

        // Engine limitation notes stay honest under the chip rows.
        compose.onNodeWithText("PITCH STAYS NATURAL \u00B7 ENGINE TIME-STRETCH").assertExists()
        compose.onNodeWithText("VOLUME FADE AT TRACK END \u00B7 NO AUDIO OVERLAP").assertExists()
    }

    @Test
    fun F24_player_queueSheetSettingsHydrateFromProvider() {
        val active = fixtureTrack("t0", title = "Active Song")
        val env = playerEnv(track = active, queue = listOf(active, fixtureTrack("u1"))).apply {
            settings = PulsePlayerSettings(
                smartShuffle = true,
                autoplay = false,
                smartVolume = false,
                reducedHaptics = true,
                hapticGenre = PulseHapticGenre.UNIFORM,
            )
        }
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        assertEquals(1, env.loadSettingsCalls)
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        compose.onNodeWithText("2 TRACKS \u00B7 SMART SHUFFLE ON").assertExists()
        compose.onNodeWithTag("queue-pill-smart-shuffle").assertIsSelected()
        compose.onNodeWithTag("queue-pill-autoplay").assertIsNotSelected()
        compose.onNodeWithTag("queue-pill-smart-volume").assertIsNotSelected()
        compose.onNodeWithTag("queue-pill-haptics").assertIsNotSelected()
        compose.onNodeWithText("GENRE UNIFORM", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("queue-pill-haptic-genre").assertIsSelected()
        listOf(
            "queue-pill-smart-volume-switch",
            "queue-pill-haptics-switch",
            "queue-pill-haptic-genre-switch",
        ).forEach { tag ->
            compose.onNodeWithTag(tag, useUnmergedTree = true).assertExists()
        }
    }

    @Test
    fun F24_player_queueSheetSettingsHydrateRateAndCrossfadeFromProvider() {
        val active = fixtureTrack("t0", title = "Active Song")
        val env = playerEnv(track = active, queue = listOf(active, fixtureTrack("u1"))).apply {
            settings = PulsePlayerSettings(
                playbackRate = 1.25,
                crossfadeSeconds = 6,
            )
        }
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        assertEquals(1, env.loadSettingsCalls)
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        compose.onNodeWithTag("speed-chip-1.25").assertIsSelected()
        compose.onNodeWithTag("speed-chip-1").assertIsNotSelected()
        compose.onNodeWithTag("crossfade-chip-6").assertIsSelected()
        compose.onNodeWithTag("crossfade-chip-0").assertIsNotSelected()
    }

    @Test
    fun F24_player_queueSheetSettingsNormalizeProviderRateAndCrossfade() {
        val active = fixtureTrack("t0", title = "Active Song")
        val env = playerEnv(track = active, queue = listOf(active, fixtureTrack("u1"))).apply {
            settings = PulsePlayerSettings(
                playbackRate = 3.0,
                crossfadeSeconds = 99,
            )
        }
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        compose.onNodeWithTag("speed-chip-2").assertIsSelected()
        compose.onNodeWithTag("crossfade-chip-12").assertIsSelected()
    }

    @Test
    fun F24_player_queueSheetSettingsFollowProviderSubscriptionUpdates() {
        val active = fixtureTrack("t0", title = "Active Song")
        val env = playerEnv(track = active, queue = listOf(active, fixtureTrack("u1")))
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        compose.onNodeWithTag("speed-chip-1").assertIsSelected()
        compose.onNodeWithTag("crossfade-chip-0").assertIsSelected()
        runBlocking {
            env.setPlaybackRate(1.5)
            env.setCrossfadeSeconds(8)
        }
        settle()
        compose.onNodeWithTag("speed-chip-1.5").assertIsSelected()
        compose.onNodeWithTag("speed-chip-1").assertIsNotSelected()
        compose.onNodeWithTag("crossfade-chip-8").assertIsSelected()
        compose.onNodeWithTag("crossfade-chip-0").assertIsNotSelected()
    }

    @Test
    fun F24_player_queueSheetSettingsDefaultsAndTogglesPersist() {
        val active = fixtureTrack("t0", title = "Active Song")
        val env = playerEnv(track = active, queue = listOf(active, fixtureTrack("u1")))
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        compose.onNodeWithText("2 TRACKS \u00B7 SMART SHUFFLE OFF").assertExists()
        compose.onNodeWithTag("queue-pill-smart-shuffle").assertIsNotSelected()
        compose.onNodeWithTag("queue-pill-autoplay").assertIsSelected()
        compose.onNodeWithTag("queue-pill-smart-volume").assertIsSelected()
        compose.onNodeWithTag("queue-pill-haptics").assertIsSelected()
        compose.onNodeWithText("GENRE AUTO", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("queue-pill-haptic-genre").assertIsSelected()

        // Smart Shuffle: optimistic pill/kicker + toast + provider write.
        compose.onNodeWithTag("queue-pill-smart-shuffle").performClick()
        settle()
        assertEquals(listOf(true), env.smartShuffleWrites)
        compose.onNodeWithTag("queue-pill-smart-shuffle").assertIsSelected()
        compose.onNodeWithText("2 TRACKS \u00B7 SMART SHUFFLE ON").assertExists()
        compose.onNodeWithText(
            "SMART SHUFFLE ON \u2014 TSF AI IS MIXING IN PICKS",
            useUnmergedTree = true,
        ).assertExists()
        compose.onNodeWithTag("queue-pill-smart-shuffle").performClick()
        settle()
        assertEquals(listOf(true, false), env.smartShuffleWrites)
        compose.onNodeWithTag("queue-pill-smart-shuffle").assertIsNotSelected()
        compose.onNodeWithText("2 TRACKS \u00B7 SMART SHUFFLE OFF").assertExists()
        compose.onNodeWithText("SMART SHUFFLE OFF", useUnmergedTree = true).assertExists()

        // Autoplay toggles both ways with its TS copy.
        compose.onNodeWithTag("queue-pill-autoplay").performClick()
        settle()
        assertEquals(listOf(false), env.autoplayWrites)
        compose.onNodeWithTag("queue-pill-autoplay").assertIsNotSelected()
        compose.onNodeWithText("AUTOPLAY OFF", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("queue-pill-autoplay").performClick()
        settle()
        assertEquals(listOf(false, true), env.autoplayWrites)
        compose.onNodeWithTag("queue-pill-autoplay").assertIsSelected()
        compose.onNodeWithText(
            "AUTOPLAY ON \u2014 RADIO KEEPS THE MUSIC GOING",
            useUnmergedTree = true,
        ).assertExists()

        // Smart Volume defaults ON (TS SMART_VOLUME.defaultOn), flips OFF.
        compose.onNodeWithTag("queue-pill-smart-volume").performClick()
        settle()
        assertEquals(listOf(false), env.smartVolumeWrites)
        compose.onNodeWithTag("queue-pill-smart-volume").assertIsNotSelected()

        // Haptics pill is ACTIVE while full haptics is on; press reduces it.
        compose.onNodeWithTag("queue-pill-haptics").performClick()
        settle()
        assertEquals(listOf(true), env.reducedHapticsWrites)
        compose.onNodeWithTag("queue-pill-haptics").assertIsNotSelected()

        // Genre cycles auto → uniform → off → auto, toast each step.
        compose.onNodeWithTag("queue-pill-haptic-genre").performClick()
        settle()
        compose.onNodeWithText("GENRE UNIFORM", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("queue-pill-haptic-genre").assertIsSelected()
        compose.onNodeWithText("GENRE HAPTICS \u00B7 UNIFORM", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("queue-pill-haptic-genre").performClick()
        settle()
        compose.onNodeWithText("GENRE OFF", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("queue-pill-haptic-genre").assertIsNotSelected()
        compose.onNodeWithText("GENRE HAPTICS \u00B7 OFF", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("queue-pill-haptic-genre").performClick()
        settle()
        compose.onNodeWithText("GENRE AUTO", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("queue-pill-haptic-genre").assertIsSelected()
        compose.onNodeWithText("GENRE HAPTICS \u00B7 AUTO", useUnmergedTree = true).assertExists()
        assertEquals(
            listOf(PulseHapticGenre.UNIFORM, PulseHapticGenre.OFF, PulseHapticGenre.AUTO),
            env.hapticGenreWrites,
        )
    }

    @Test
    fun F24_player_queueSheetSettingsLoadFailureFallsBackToDefaults() {
        val active = fixtureTrack("t0", title = "Active Song")
        val env = playerEnv(track = active, queue = listOf(active, fixtureTrack("u1"))).apply {
            settings = PulsePlayerSettings(
                smartShuffle = true,
                autoplay = false,
                smartVolume = false,
                reducedHaptics = true,
                hapticGenre = PulseHapticGenre.OFF,
            )
            loadSettingsError = IllegalStateException("store offline")
        }
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        assertEquals(1, env.loadSettingsCalls)
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        compose.onNodeWithText("2 TRACKS \u00B7 SMART SHUFFLE OFF").assertExists()
        compose.onNodeWithTag("queue-pill-smart-shuffle").assertIsNotSelected()
        compose.onNodeWithTag("queue-pill-autoplay").assertIsSelected()
        compose.onNodeWithTag("queue-pill-smart-volume").assertIsSelected()
        compose.onNodeWithTag("queue-pill-haptics").assertIsSelected()
        compose.onNodeWithText("GENRE AUTO", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("queue-pill-haptic-genre").assertIsSelected()
    }

    @Test
    fun F24_player_queueSheetSettingWriteFailureHonestAndCancellationPropagates() {
        val active = fixtureTrack("t0", title = "Active Song")
        val env = playerEnv(track = active, queue = listOf(active, fixtureTrack("u1")))
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()

        // Cancellation is not a save failure: it propagates without an alert.
        env.settingWriteError = kotlinx.coroutines.CancellationException("cancelled")
        compose.onNodeWithTag("queue-pill-smart-shuffle").performClick()
        settle()
        assertEquals(listOf(true), env.smartShuffleWrites)
        compose.onNodeWithTag("queue-pill-smart-shuffle").assertIsSelected()
        compose.onNodeWithText("COULD NOT SAVE SMART SHUFFLE", useUnmergedTree = true)
            .assertDoesNotExist()

        // A real write failure keeps the optimistic pill and says so honestly.
        env.settingWriteError = IllegalStateException("disk full")
        compose.onNodeWithTag("queue-pill-smart-shuffle").performClick()
        settle()
        assertEquals(listOf(true, false), env.smartShuffleWrites)
        compose.onNodeWithTag("queue-pill-smart-shuffle").assertIsNotSelected()
        compose.onNodeWithText("COULD NOT SAVE SMART SHUFFLE", useUnmergedTree = true)
            .assertExists()
    }

    @Test
    fun F24_player_queueSheetReadsKillSwitchOnEveryOpen() {
        val active = fixtureTrack("t0", title = "Active Song")
        val env = playerEnv(track = active, queue = listOf(active, fixtureTrack("u1")))
        env.intelDisabled = true
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
            )
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        settle()
        assertEquals(1, env.intelligenceChecks)
        compose.onNodeWithTag("surprise-me-btn").assertDoesNotExist()
        compose.onNodeWithTag("concert-share-btn").assertExists()
        compose.onNodeWithTag("queue-close").performClick()
        settle()

        env.intelDisabled = false
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        settle()
        assertEquals(2, env.intelligenceChecks)
        compose.onNodeWithTag("surprise-me-btn").assertExists()
        compose.onNodeWithTag("queue-close").performClick()
        settle()

        // A failed kill-switch read fails open: no invented restriction.
        env.intelDisabled = true
        env.failIntelligenceCheck = true
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        settle()
        assertEquals(3, env.intelligenceChecks)
        compose.onNodeWithTag("surprise-me-btn").assertExists()
    }

    @Test
    fun F24_player_queueBelowFourHidesVibeSortAndExplainsWhy() {
        val active = fixtureTrack("t0", title = "Active")
        val queue = listOf(active) + (1..3).map { fixtureTrack("u$it") }
        val env = playerEnv(track = active, queue = queue)
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
            )
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        compose.onNodeWithTag("vibe-sort-btn").assertDoesNotExist()
        compose.onNodeWithText(
            "QUEUE 3/4 \u2014 SHUFFLE BY VIBE NEEDS 4 UPCOMING TRACKS",
        ).assertExists()
        compose.onNodeWithTag("surprise-me-btn").assertExists()
        compose.onNodeWithTag("concert-share-btn").assertExists()
    }

    @Test
    fun F24_player_emptyQueueExplainsNoSurprisesOrShares() {
        val active = fixtureTrack("t0", title = "Active")
        val env = playerEnv(track = active, queue = emptyList())
        val shares = mutableListOf<String>()
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                onShare = { shares += it },
            )
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        compose.onNodeWithTag("vibe-sort-btn").assertDoesNotExist()
        compose.onNodeWithText(
            "QUEUE 0/4 \u2014 SHUFFLE BY VIBE NEEDS 4 UPCOMING TRACKS",
        ).assertExists()
        compose.onNodeWithText("NOTHING QUEUED \u2014 SONGS YOU ADD WILL APPEAR HERE").assertExists()
        val emptyLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("NOTHING QUEUED \u2014 SONGS YOU ADD WILL APPEAR HERE")
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(emptyLayouts) }
        val emptyStyle = emptyLayouts.single().layoutInput.style
        assertEquals(10f, emptyStyle.fontSize.value, 0.01f)
        assertEquals(0.6f, emptyStyle.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.ink60, emptyStyle.color)
        assertEquals(TextAlign.Center, emptyLayouts.single().layoutInput.style.textAlign)
        compose.onAllNodesWithTag("queue-row-t0").assertCountEquals(0)

        compose.onNodeWithTag("concert-share-btn").performClick()
        settle()
        compose.onNodeWithText("NOTHING TO SHARE YET \u2014 QUEUE SOME SONGS").assertExists()
        assertTrue(shares.isEmpty())
    }

    @Test
    fun F24_player_concertShareRejectsQueueOver50Songs() {
        val tracks = (0..50).map { fixtureTrack("q$it", title = "Queue $it") }
        val env = playerEnv(track = tracks.first(), queue = tracks)
        val shares = mutableListOf<String>()
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                onShare = { shares += it },
            )
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        compose.onNodeWithTag("concert-share-btn").performClick()
        settle()
        compose.onNodeWithText(
            "THE ROOM IS FULL \u2014 CONCERT CODES CARRY 50 SONGS",
        ).assertExists()
        assertTrue(shares.isEmpty())
    }

    @Test
    fun F24_player_vibeStripSpecLabelsPercentAndDot() {
        assertEquals("WARMING UP", PlayerVibeSpec.label("WARMUP"))
        assertEquals("IN FLOW", PlayerVibeSpec.label("FLOW"))
        assertEquals("PEAK", PlayerVibeSpec.label("PEAK"))
        assertEquals("WINDING DOWN", PlayerVibeSpec.label("WIND_DOWN"))
        assertEquals("NOT FEELING IT", PlayerVibeSpec.label("SKIP_STORM"))
        assertEquals("EXPLORING", PlayerVibeSpec.label("EXPLORING"))
        assertEquals("CUSTOM MOOD", PlayerVibeSpec.label("CUSTOM MOOD"))
        assertEquals(43, PlayerVibeSpec.energyPercent(0.426))
        assertEquals(43, PlayerVibeSpec.energyPercent(0.425))
        assertEquals(0, PlayerVibeSpec.energyPercent(0.0))
        assertEquals(100, PlayerVibeSpec.energyPercent(1.0))
        assertEquals(
            "VIBE \u00B7 WINDING DOWN \u00B7 E 83%",
            PlayerVibeSpec.line(PulseSessionReadout("WIND_DOWN", 0.83, 2)),
        )
        assertEquals(
            PulseColors.acid,
            PlayerVibeSpec.dotColor(PulseSessionReadout("FLOW", 0.5, 1)),
        )
        assertEquals(
            PulseColors.ink16,
            PlayerVibeSpec.dotColor(PulseSessionReadout("WARMUP", 0.0, 0)),
        )
    }

    @Test
    fun F24_player_vibeStripReadoutLabelsRefreshOnIntervalAndTrackChange() {
        val t1 = fixtureTrack("v1", title = "Vibe One")
        val t2 = fixtureTrack("v2", title = "Vibe Two")
        val u1 = fixtureTrack("v-u1", title = "Up Next")
        val env = playerEnv(track = t1, queue = listOf(t1, u1))
        env.sessionReadoutValue = PulseSessionReadout("WARMUP", 0.424, 0)
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        assertEquals(1, env.sessionReadoutCalls)
        listOf("player-vibe-strip", "player-vibe-dot", "player-vibe-shift-btn").forEach { tag ->
            compose.onNodeWithTag(tag).assertExists()
        }
        compose.onNodeWithText("VIBE \u00B7 WARMING UP \u00B7 E 42%").assertExists()
        compose.onNodeWithText("SHIFT \u25B8", useUnmergedTree = true).assertExists()

        val root = compose.onNodeWithTag("player-screen").getUnclippedBoundsInRoot()
        val toggle = compose.onNodeWithTag("player-toggle").getUnclippedBoundsInRoot()
        val strip = compose.onNodeWithTag("player-vibe-strip").getUnclippedBoundsInRoot()
        val dot = compose.onNodeWithTag("player-vibe-dot").getUnclippedBoundsInRoot()
        val button = compose.onNodeWithTag("player-vibe-shift-btn").getUnclippedBoundsInRoot()
        assertEquals(root.left.value + 24f, strip.left.value, 0.5f)
        assertEquals(root.right.value - 24f, strip.right.value, 0.5f)
        assertEquals(toggle.bottom.value + 14f, strip.top.value, 1.5f)
        assertEquals(8f, (dot.right - dot.left).value, 0.5f)
        assertEquals(8f, (dot.bottom - dot.top).value, 0.5f)
        assertEquals(strip.left.value + 12f, dot.left.value, 0.5f)
        assertEquals(strip.right.value - 12f, button.right.value, 0.5f)

        val labelLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("VIBE \u00B7 WARMING UP \u00B7 E 42%")
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(labelLayouts) }
        val labelStyle = labelLayouts.single().layoutInput.style
        assertEquals(9f, labelStyle.fontSize.value, 0.01f)
        assertEquals(1.2f, labelStyle.letterSpacing.value, 0.01f)
        assertEquals(FontWeight.Bold, labelStyle.fontWeight)
        assertEquals(PulseColors.ink, labelStyle.color)
        val labelBounds = compose.onNodeWithText("VIBE \u00B7 WARMING UP \u00B7 E 42%")
            .getUnclippedBoundsInRoot()
        assertEquals(dot.right.value + 8f, labelBounds.left.value, 0.5f)

        // 20s refresh: old readout until the interval elapses, then fresh.
        env.sessionReadoutValue = PulseSessionReadout("WIND_DOWN", 0.83, 4)
        advance(15_000)
        assertEquals(1, env.sessionReadoutCalls)
        compose.onNodeWithText("VIBE \u00B7 WARMING UP \u00B7 E 42%").assertExists()
        advance(6_000)
        assertEquals(2, env.sessionReadoutCalls)
        compose.onNodeWithText("VIBE \u00B7 WINDING DOWN \u00B7 E 83%").assertExists()

        // Track change refreshes immediately and restarts the 20s cadence.
        env.sessionReadoutValue = PulseSessionReadout("FLOW", 0.67, 5)
        env.controller.setState(
            PlaybackSnapshot(
                currentTrack = t2,
                isPlaying = true,
                positionMs = 0L,
                durationMs = 200_000L,
            ),
        )
        settle()
        settle()
        assertEquals(3, env.sessionReadoutCalls)
        compose.onNodeWithText("VIBE \u00B7 IN FLOW \u00B7 E 67%").assertExists()
        env.sessionReadoutValue = PulseSessionReadout("PEAK", 0.91, 6)
        advance(15_000)
        assertEquals(3, env.sessionReadoutCalls)
        advance(6_000)
        assertEquals(4, env.sessionReadoutCalls)
        compose.onNodeWithText("VIBE \u00B7 PEAK \u00B7 E 91%").assertExists()
    }

    @Test
    fun F24_player_vibeStripReadoutFailureKeepsLastKnownAndCancellationStopsRefresh() {
        val active = fixtureTrack("vf", title = "Vibe Failure")
        val env = playerEnv(track = active)
        env.sessionReadoutValue = PulseSessionReadout("FLOW", 0.4, 2)
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        assertEquals(1, env.sessionReadoutCalls)
        compose.onNodeWithText("VIBE \u00B7 IN FLOW \u00B7 E 40%").assertExists()

        // An ordinary read failure keeps the last known honest readout.
        env.sessionReadoutError = IllegalStateException("brain offline")
        advance(21_000)
        assertEquals(2, env.sessionReadoutCalls)
        compose.onNodeWithText("VIBE \u00B7 IN FLOW \u00B7 E 40%").assertExists()

        // Cancellation terminates the refresh effect instead of looping.
        env.sessionReadoutError = kotlinx.coroutines.CancellationException("cancelled")
        advance(21_000)
        assertEquals(3, env.sessionReadoutCalls)
        compose.onNodeWithText("VIBE \u00B7 IN FLOW \u00B7 E 40%").assertExists()
        advance(21_000)
        assertEquals(3, env.sessionReadoutCalls)
    }

    @Test
    fun F24_player_vibeShiftEnqueuesPicksAndToastsDirection() {
        val active = fixtureTrack("s-active", title = "Active")
        val u1 = fixtureTrack("s-u1")
        val u2 = fixtureTrack("s-u2")
        val p1 = fixtureTrack("p1")
        val p2 = fixtureTrack("p2")
        val env = playerEnv(track = active, queue = listOf(active, u1, u2)).apply {
            sessionReadoutValue = PulseSessionReadout("FLOW", 0.42, 3)
            vibeShiftResult = listOf(p1, p2)
            queueVibeShiftResult = 2
        }
        val toastController = ToastController()
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                toast = toastController,
            )
        }
        settle()
        compose.onNodeWithTag("player-vibe-shift-btn").performClick()
        settle()
        settle()
        assertEquals(1, env.vibeShiftCalls)
        assertEquals(listOf(active), env.vibeShiftSeeds)
        assertEquals(listOf(setOf("s-active", "s-u1", "s-u2")), env.vibeShiftExcludes)
        assertEquals(listOf(listOf(p1, p2)), env.queuedVibeTracks)
        assertEquals("VIBE SHIFTED \u00B7 2 SONGS \u00B7 ENERGY UP", toastController.current?.message)
        assertEquals("sparkles", toastController.current?.icon)
        compose.onNodeWithText("SHIFT \u25B8", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("SHIFTING\u2026", useUnmergedTree = true).assertDoesNotExist()

        // TS strict `energy < 0.5`: exactly 0.5 winds down.
        val p3 = fixtureTrack("p3")
        env.sessionReadoutValue = PulseSessionReadout("PEAK", 0.5, 5)
        env.vibeShiftResult = listOf(p3)
        env.queueVibeShiftResult = 1
        advance(21_000)
        compose.onNodeWithTag("player-vibe-shift-btn").performClick()
        settle()
        settle()
        assertEquals(2, env.vibeShiftCalls)
        assertEquals(listOf(p3), env.queuedVibeTracks.last())
        assertEquals("VIBE SHIFTED \u00B7 1 SONGS \u00B7 WINDING DOWN", toastController.current?.message)
    }

    @Test
    fun F24_player_vibeShiftEmptyPicksShowsNoSessionToast() {
        val active = fixtureTrack("s-empty", title = "Active")
        val env = playerEnv(track = active).apply {
            sessionReadoutValue = PulseSessionReadout("WARMUP", 0.1, 0)
            vibeShiftResult = emptyList()
        }
        val toastController = ToastController()
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                toast = toastController,
            )
        }
        settle()
        compose.onNodeWithTag("player-vibe-shift-btn").performClick()
        settle()
        settle()
        assertEquals(1, env.vibeShiftCalls)
        assertTrue(env.queuedVibeTracks.isEmpty())
        assertEquals(
            "NOT ENOUGH SESSION YET \u2014 PLAY OR LIKE A FEW SONGS FIRST",
            toastController.current?.message,
        )
        assertEquals("sparkles-outline", toastController.current?.icon)
        compose.onNodeWithText("SHIFT \u25B8", useUnmergedTree = true).assertExists()
    }

    @Test
    fun F24_player_vibeShiftBusyStateGuardsSecondTap() {
        val active = fixtureTrack("s-busy", title = "Active")
        val pick = fixtureTrack("p-busy")
        val gate = CompletableDeferred<Unit>()
        val env = playerEnv(track = active).apply {
            sessionReadoutValue = PulseSessionReadout("FLOW", 0.3, 2)
            vibeShiftResult = listOf(pick)
            vibeShiftGate = gate
        }
        val toastController = ToastController()
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                toast = toastController,
            )
        }
        settle()
        compose.onNodeWithTag("player-vibe-shift-btn").performClick()
        settle()
        settle()
        assertEquals(1, env.vibeShiftCalls)
        compose.onNodeWithText("SHIFTING\u2026", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("SHIFT \u25B8", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("player-vibe-shift-btn").performClick()
        settle()
        assertEquals(1, env.vibeShiftCalls)

        gate.complete(Unit)
        settle()
        settle()
        assertEquals(listOf(listOf(pick)), env.queuedVibeTracks)
        assertEquals("VIBE SHIFTED \u00B7 1 SONGS \u00B7 ENERGY UP", toastController.current?.message)
        compose.onNodeWithText("SHIFT \u25B8", useUnmergedTree = true).assertExists()
    }

    @Test
    fun F24_player_vibeShiftFailuresHonestAndCancellationNotSwallowed() {
        val active = fixtureTrack("s-err", title = "Active")
        val env = playerEnv(track = active).apply {
            sessionReadoutValue = PulseSessionReadout("FLOW", 0.3, 2)
        }
        val toastController = ToastController()
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                toast = toastController,
            )
        }
        settle()

        // Cancellation is not an alert: no toast and the busy state clears.
        env.vibeShiftError = kotlinx.coroutines.CancellationException("cancelled")
        compose.onNodeWithTag("player-vibe-shift-btn").performClick()
        settle()
        settle()
        assertEquals(1, env.vibeShiftCalls)
        assertNull(toastController.current)
        compose.onNodeWithText("SHIFT \u25B8", useUnmergedTree = true).assertExists()

        // Provider failure -> honest alert toast.
        env.vibeShiftError = IllegalStateException("catalog offline")
        compose.onNodeWithTag("player-vibe-shift-btn").performClick()
        settle()
        settle()
        assertEquals(2, env.vibeShiftCalls)
        assertEquals("COULD NOT QUEUE THE SHIFT", toastController.current?.message)
        assertEquals("alert-outline", toastController.current?.icon)
        compose.onNodeWithText("SHIFT \u25B8", useUnmergedTree = true).assertExists()

        // Queue returning 0 -> same honest alert toast.
        toastController.hide()
        env.vibeShiftError = null
        env.vibeShiftResult = listOf(fixtureTrack("p"))
        env.queueVibeShiftResult = 0
        compose.onNodeWithTag("player-vibe-shift-btn").performClick()
        settle()
        settle()
        assertEquals(3, env.vibeShiftCalls)
        assertEquals(1, env.queuedVibeTracks.size)
        assertEquals("COULD NOT QUEUE THE SHIFT", toastController.current?.message)
        assertEquals("alert-outline", toastController.current?.icon)
        compose.onNodeWithText("SHIFT \u25B8", useUnmergedTree = true).assertExists()

        // Queue throwing -> same honest alert toast.
        toastController.hide()
        env.queueVibeShiftError = IllegalStateException("engine unavailable")
        compose.onNodeWithTag("player-vibe-shift-btn").performClick()
        settle()
        settle()
        assertEquals(4, env.vibeShiftCalls)
        assertEquals(2, env.queuedVibeTracks.size)
        assertEquals("COULD NOT QUEUE THE SHIFT", toastController.current?.message)
        assertEquals("alert-outline", toastController.current?.icon)
        compose.onNodeWithText("SHIFT \u25B8", useUnmergedTree = true).assertExists()
    }

    @Test
    fun F24_player_vibeShiftNoActiveTrackIsNoOp() {
        val env = FakePlaybackEnv(initialQueue = listOf(fixtureTrack("queued")))
        env.sessionReadoutValue = PulseSessionReadout("FLOW", 0.6, 2)
        val toastController = ToastController()
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                toast = toastController,
            )
        }
        settle()
        assertEquals(1, env.sessionReadoutCalls)
        compose.onNodeWithText("VIBE \u00B7 IN FLOW \u00B7 E 60%").assertExists()
        compose.onNodeWithTag("player-vibe-shift-btn").performClick()
        settle()
        settle()
        assertEquals(0, env.vibeShiftCalls)
        assertTrue(env.queuedVibeTracks.isEmpty())
        assertNull(toastController.current)
    }

    @Test
    fun F24_player_sleepSheetArmsTicksPauseAndCanTurnOff() {
        val active = fixtureTrack("sleep", title = "Sleep Song")
        val env = playerEnv(track = active, isPlaying = true)
        var clock = 1_000_000L
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                now = { clock },
            )
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        compose.onNodeWithTag("sleep-pill-btn").performClick()
        settle()
        compose.onNodeWithTag("sleep-sheet").assertExists()
        listOf("sleep-option-15", "sleep-option-30", "sleep-option-45", "sleep-option-60", "sleep-off")
            .forEach { tag -> compose.onNodeWithTag(tag).assertExists() }
        compose.onNodeWithText("THE QUEUE WAVES GOODNIGHT \u2014 NO SUDDEN SILENCE").assertExists()

        compose.onNodeWithTag("sleep-option-30").performClick()
        settle()
        settle()
        // TS keeps the sheet open after arming: live countdown subtitle and
        // the selected option stays highlighted until the user closes it.
        compose.onNodeWithTag("sleep-sheet").assertExists()
        compose.onNodeWithText("MUSIC STOPS IN 30 MIN \u00B7 FADES THE LAST 8S").assertExists()
        compose.onNodeWithTag("sleep-option-30").assertIsSelected()
        compose.onNodeWithTag("sleep-sheet-close").performClick()
        settle()
        compose.onNodeWithTag("sleep-sheet").assertDoesNotExist()
        compose.onNodeWithText("SLEEP \u00B7 30M").assertExists()

        val start = clock
        clock = start + 30 * 60_000L - 1_000L
        advance(300)
        assertTrue(env.controller.commands.isEmpty())

        clock = start + 30 * 60_000L
        advance(300)
        settle()
        assertEquals(listOf<AudioCommand>(AudioCommand.Pause), env.controller.commands)
        compose.onNodeWithText("SLEEP").assertExists()
        compose.onNodeWithText("SLEEP \u00B7 30M").assertDoesNotExist()

        compose.onNodeWithTag("sleep-pill-btn").performClick()
        settle()
        compose.onNodeWithTag("sleep-sheet").assertExists()
        compose.onNodeWithTag("sleep-off").performClick()
        settle()
        compose.onNodeWithText("THE QUEUE WAVES GOODNIGHT \u2014 NO SUDDEN SILENCE").assertExists()
        compose.onNodeWithTag("sleep-off").assertIsNotSelected()
        clock = start + 31 * 60_000L
        advance(300)
        assertEquals(listOf<AudioCommand>(AudioCommand.Pause), env.controller.commands)
    }

    @Test
    fun F24_player_focusArmsPicksQueueFadesBreaksSkipsAndCancels() {
        val active = fixtureTrack("f0", title = "Focus Song")
        val pick = fixtureTrack("pick", title = "Calm Pick")
        val env = playerEnv(track = active, queue = emptyList())
        env.focusQueuePicks = listOf(pick)
        var clock = 10_000_000L
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                now = { clock },
            )
        }
        settle()
        compose.onNodeWithTag("player-focus-btn").performClick()
        settle()
        compose.onNodeWithTag("focus-sheet").assertExists()
        listOf("focus-option-15", "focus-option-45").forEach { tag ->
            compose.onNodeWithTag(tag).assertExists()
        }
        compose.onNodeWithTag("focus-option-25").performClick()
        settle()
        settle()
        assertEquals(1, env.focusCalls)
        assertEquals(0, env.surpriseCalls)
        assertEquals(listOf(listOf(pick)), env.replacedQueues)
        compose.onNodeWithTag("focus-mode").assertExists()
        compose.onNodeWithTag("focus-toggle").assertExists()
        compose.onNodeWithTag("focus-cancel").assertExists()
        compose.onNodeWithTag("focus-skip-break").assertDoesNotExist()
        compose.onNodeWithText("FOCUS \u2014 FIND YOUR RHYTHM").assertExists()
        compose.onNodeWithText("FOCUS \u00B7 25 MIN \u2014 FIND YOUR RHYTHM").assertExists()
        compose.onNodeWithTag("player-queue-btn").assertDoesNotExist()

        compose.onNodeWithTag("focus-toggle").performClick()
        settle()
        assertEquals(AudioCommand.Resume, env.controller.commands.last())

        val endAt = clock + 25 * 60_000L
        clock = endAt - 4_000L
        advance(600)
        compose.onNodeWithText("WINDING THE VOLUME DOWN\u2026").assertExists()
        assertTrue(env.controller.commands.none { it == AudioCommand.Pause })

        clock = endAt
        advance(600)
        settle()
        assertEquals(1, env.controller.commands.count { it == AudioCommand.Pause })
        compose.onNodeWithTag("focus-skip-break").assertExists()
        compose.onNodeWithText("BREAK \u2014 BREATHE").assertExists()
        compose.onNodeWithText("WINDING THE VOLUME DOWN\u2026").assertDoesNotExist()

        compose.onNodeWithTag("focus-skip-break").performClick()
        settle()
        compose.onNodeWithTag("focus-mode").assertDoesNotExist()
        compose.onNodeWithTag("player-queue-btn").assertExists()
        assertEquals(1, env.controller.commands.count { it == AudioCommand.Pause })

        compose.onNodeWithTag("player-focus-btn").performClick()
        settle()
        compose.onNodeWithTag("focus-option-15").performClick()
        settle()
        settle()
        compose.onNodeWithTag("focus-mode").assertExists()
        compose.onNodeWithTag("focus-cancel").performClick()
        settle()
        compose.onNodeWithTag("focus-mode").assertDoesNotExist()
        compose.onNodeWithTag("player-queue-btn").assertExists()
        compose.onNodeWithText("FOCUS CANCELLED \u2014 VOLUME AND UI RESTORED").assertExists()
    }

    @Test
    fun F24_player_focusArmsEvenWhenFocusCatalogFails() {
        val active = fixtureTrack("f1", title = "Focus Song")
        val env = playerEnv(track = active, queue = emptyList())
        env.failFocus = true
        val clock = 20_000_000L
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                now = { clock },
            )
        }
        settle()
        compose.onNodeWithTag("player-focus-btn").performClick()
        settle()
        compose.onNodeWithTag("focus-option-25").performClick()
        settle()
        settle()
        // The focus session sources its queue through the mindbeat
        // focusQueue seam; a failed catalog is honest — no queue replace,
        // the timer still arms.
        assertEquals(1, env.focusCalls)
        assertEquals(0, env.surpriseCalls)
        assertTrue(env.replacedQueues.isEmpty())
        compose.onNodeWithTag("focus-mode").assertExists()
        compose.onNodeWithText("FOCUS \u00B7 25 MIN \u2014 FIND YOUR RHYTHM").assertExists()
        compose.onNodeWithTag("focus-cancel").performClick()
        settle()
        compose.onNodeWithTag("focus-mode").assertDoesNotExist()
        compose.onNodeWithText("FOCUS CANCELLED \u2014 VOLUME AND UI RESTORED").assertExists()
    }

    @Test
    fun F24_player_backdropWashGradientAndAuraBackdrop() {
        val active = fixtureTrack("b1", title = "Backdrop Song", artist = "Backdrop Artist", artwork = "https://art/b1.jpg")
        val env = playerEnv(track = active, features = mapOf("b1" to 0.8))
        val rendered = mutableListOf<String>()
        val loader = object : PulseImageLoader {
            @androidx.compose.runtime.Composable
            override fun Render(uri: String, contentDescription: String?, modifier: Modifier) {
                rendered += uri
                Box(modifier.fillMaxSize().testTag("img-node"))
            }
        }
        setPulseContent {
            ProvidePulseImageLoader(loader) {
                PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
            }
        }
        settle()
        val root = compose.onNodeWithTag("player-screen").getUnclippedBoundsInRoot()
        val rootW = (root.right - root.left).value
        val rootH = (root.bottom - root.top).value
        assertTrue("root height $rootH", rootH > 1000f)

        // 14% artwork wash fills the backdrop (was a 300dp ink16 box) and
        // pulls the active artwork through the image seam.
        val wash = compose.onNodeWithTag("player-wash").getUnclippedBoundsInRoot()
        assertEquals(root.left.value, wash.left.value, 0.5f)
        assertEquals(root.top.value, wash.top.value, 0.5f)
        assertEquals(rootW, (wash.right - wash.left).value, 0.5f)
        assertEquals(rootH, (wash.bottom - wash.top).value, 0.5f)
        val imgs = compose.onAllNodesWithTag("img-node", useUnmergedTree = true).fetchSemanticsNodes()
        // Off-screen share card art + hero artwork + full-screen wash.
        assertEquals(3, imgs.size)
        val heights = imgs.map { it.boundsInRoot.height }
        assertTrue("expected full-screen wash image, heights=$heights", heights.max() > heights.min() * 2f)
        assertEquals(listOf(active.artwork, active.artwork, active.artwork), rendered)

        // Full-screen [paper, wash, paper] gradient layer exists at 0/0.45/1.
        compose.onNodeWithTag("player-gradient").assertExists()
        val gradient = compose.onNodeWithTag("player-gradient").getUnclippedBoundsInRoot()
        assertEquals(root.left.value, gradient.left.value, 0.5f)
        assertEquals(root.top.value, gradient.top.value, 0.5f)
        assertEquals(rootW, (gradient.right - gradient.left).value, 0.5f)
        assertEquals(rootH, (gradient.bottom - gradient.top).value, 0.5f)

        // Aura is one screen-sized backdrop layer, not nested inside the art.
        compose.onAllNodesWithTag("aura-visualizer", useUnmergedTree = true).assertCountEquals(1)
        val aura = compose.onNodeWithTag("aura-visualizer", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(root.left.value, aura.left.value, 0.5f)
        assertEquals(root.top.value, aura.top.value, 0.5f)
        assertEquals(rootW, (aura.right - aura.left).value, 0.5f)
        assertEquals(rootH, (aura.bottom - aura.top).value, 0.5f)

        // Exact backdrop contract: 14% wash + [paper, wash@0.55, paper] at 0/0.45/1.
        assertEquals(0.14f, PlayerBackdropSpec.ART_WASH_ALPHA, 0f)
        val washHex = "#5B4BC4"
        assertEquals(
            listOf(
                PulseColors.paper,
                CssColor.parse(PaletteMath.withAlpha(washHex, 0.55)),
                PulseColors.paper,
            ),
            PlayerBackdropSpec.gradientColors(washHex),
        )
        assertEquals(listOf(0f, 0.45f, 1f), PlayerBackdropSpec.GRADIENT_LOCATIONS)
    }

    @Test
    fun F11_player_pseudoVisualizerMountedBehindArtFromEnvFeatures() {
        val active = fixtureTrack("v1", title = "Visualizer Song", artist = "Visualizer Artist", artwork = "https://art/v1.jpg")
        val env = playerEnv(track = active, features = mapOf("v1" to 0.8))
        env.visualizerFeaturesValue = VisualizerFeatures(0.9, 0.7, VisualizerTempoClass.FAST)
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()

        assertEquals(listOf(active), env.visualizerFeaturesCalls)
        compose.onAllNodesWithTag("pseudo-visualizer", useUnmergedTree = true).assertCountEquals(1)
        for (i in 0 until 24) {
            compose.onNodeWithTag("pseudo-visualizer-bar-$i", useUnmergedTree = true).assertExists()
        }
        val density = compose.density.density
        val art = compose.onNodeWithTag("player-artwork").getUnclippedBoundsInRoot()
        val viz = compose.onNodeWithTag("pseudo-visualizer", useUnmergedTree = true).getUnclippedBoundsInRoot()
        // Wrapper sits behind the art card: left aligned, +12dp peek below.
        assertEquals(art.left.value, viz.left.value, 0.5f)
        assertEquals(art.top.value + 12f, viz.top.value, 0.5f)
        assertEquals(art.bottom.value + 12f, viz.bottom.value, 0.5f)
        assertEquals(164f, (viz.right - viz.left).value, 0.5f)
        assertEquals((art.bottom - art.top).value, (viz.bottom - viz.top).value, 0.5f)
        // Hot baked features → 43.12dp bar amplitude at elapsedMs=0.
        val bar = compose.onNodeWithTag("pseudo-visualizer-bar-0", useUnmergedTree = true).fetchSemanticsNode()
        assertEquals(43.12f, bar.size.height / density, 0.5f)
    }

    @Test
    fun F11_player_pseudoVisualizerCalmWashWhenFeaturesMissingOrFailing() {
        val active = fixtureTrack("v2", title = "No Baked Song", artist = "No Baked Artist")
        val env = playerEnv(track = active)
        env.visualizerFeaturesValue = null
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        assertEquals(listOf(active), env.visualizerFeaturesCalls)
        compose.onAllNodesWithTag("pseudo-visualizer", useUnmergedTree = true).assertCountEquals(1)
        val density = compose.density.density
        val calmBar = compose.onNodeWithTag("pseudo-visualizer-bar-0", useUnmergedTree = true)
            .fetchSemanticsNode()
        assertEquals(6f, calmBar.size.height / density, 0.5f)
    }

    @Test
    fun F11_player_pseudoVisualizerSeamFailureFallsBackCalm() {
        val active = fixtureTrack("v3", title = "Broken Seam Song", artist = "Broken Seam Artist")
        val env = playerEnv(track = active)
        env.visualizerFeaturesError = IllegalStateException("features unavailable")
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        assertEquals(listOf(active), env.visualizerFeaturesCalls)
        compose.onAllNodesWithTag("pseudo-visualizer", useUnmergedTree = true).assertCountEquals(1)
        val density = compose.density.density
        val calmBar = compose.onNodeWithTag("pseudo-visualizer-bar-0", useUnmergedTree = true)
            .fetchSemanticsNode()
        assertEquals(6f, calmBar.size.height / density, 0.5f)
    }

    @Test
    fun F11_player_pseudoVisualizerSkipsFeatureLookupWhenTitleOrArtistEmpty() {
        val active = fixtureTrack("v4", title = "", artist = "Artist")
        val env = playerEnv(track = active)
        env.visualizerFeaturesValue = VisualizerFeatures(0.9, 0.7, VisualizerTempoClass.FAST)
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        // TS PlayerScreen effect guard: !active?.title || !active?.artist → null.
        assertTrue(env.visualizerFeaturesCalls.isEmpty())
        compose.onAllNodesWithTag("pseudo-visualizer", useUnmergedTree = true).assertCountEquals(1)
        val density = compose.density.density
        val calmBar = compose.onNodeWithTag("pseudo-visualizer-bar-0", useUnmergedTree = true)
            .fetchSemanticsNode()
        assertEquals(6f, calmBar.size.height / density, 0.5f)
    }

    @Test
    fun F24_player_focusLayoutClockArtTitleAndControls() {
        val active = fixtureTrack("f0", title = "Focus Song", artist = "Focus Artist", artwork = "https://art/f0.jpg")
        val env = playerEnv(track = active, queue = emptyList())
        env.surprise = fixtureTrack("pick", title = "Calm Pick")
        val clock = 10_000_000L
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {}, now = { clock })
        }
        settle()
        compose.onNodeWithTag("player-focus-btn").performClick()
        settle()
        compose.onNodeWithTag("focus-option-25").performClick()
        settle()
        settle()
        compose.onNodeWithTag("focus-mode").assertExists()

        // Kicker: orange 9.5sp bold letterSpacing 3, centered row.
        val kickerLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("FOCUS \u2014 FIND YOUR RHYTHM").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(kickerLayouts)
        }
        val kickerStyle = kickerLayouts.single().layoutInput.style
        assertEquals(9.5f, kickerStyle.fontSize.value, 0.01f)
        assertEquals(3f, kickerStyle.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.orange, kickerStyle.color)

        // Clock: 64sp display, lineHeight 72, letterSpacing 1 (was 46sp).
        val clockLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("focus-clock").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(clockLayouts)
        }
        val clockStyle = clockLayouts.single().layoutInput.style
        assertEquals(64f, clockStyle.fontSize.value, 0.01f)
        assertEquals(72f, clockStyle.lineHeight.value, 0.01f)
        assertEquals(1f, clockStyle.letterSpacing.value, 0.01f)

        // Art is 0.72x artSize (was 0.70x) and carries the TITLE · ARTIST line.
        val root = compose.onNodeWithTag("player-screen").getUnclippedBoundsInRoot()
        val rootW = (root.right - root.left).value
        val rootH = (root.bottom - root.top).value
        val artSize = Windowing.playerArtSize(rootW.toDouble(), rootH.toDouble()).toFloat()
        val art = compose.onNodeWithTag("focus-artwork").getUnclippedBoundsInRoot()
        assertEquals(artSize * 0.72f, (art.right - art.left).value, 1.5f)
        assertEquals(artSize * 0.72f, (art.bottom - art.top).value, 1.5f)
        compose.onNodeWithText("FOCUS SONG \u00B7 FOCUS ARTIST").assertExists()
        compose.onNodeWithTag("focus-toggle").assertExists()
        compose.onNodeWithTag("focus-cancel").assertExists()

        // Even in focus mode the aura stays a single full-screen backdrop.
        compose.onAllNodesWithTag("aura-visualizer", useUnmergedTree = true).assertCountEquals(1)
        val aura = compose.onNodeWithTag("aura-visualizer", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(rootW, (aura.right - aura.left).value, 0.5f)
        assertEquals(rootH, (aura.bottom - aura.top).value, 0.5f)
    }

    @Test
    fun F24_player_artworkStampTitleSectionAndHeartBurst() {
        val active = fixtureTrack("x1", title = "Big Title", artist = "Artist X", album = "Album X")
        val env = playerEnv(track = active)
        var clock = 1_000_000L
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {}, now = { clock })
        }
        settle()

        // Rotated acid stamp: 58dp, 2dp ink border, top/right -14dp, TSF/320/KBPS.
        compose.onNodeWithTag("player-artwork-stamp", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("TSF\n320\nKBPS", useUnmergedTree = true).assertExists()
        val art = compose.onNodeWithTag("player-artwork").getUnclippedBoundsInRoot()
        val stamp = compose.onNodeWithTag("player-artwork-stamp", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(58f, (stamp.right - stamp.left).value, 0.5f)
        assertEquals(58f, (stamp.bottom - stamp.top).value, 0.5f)
        assertEquals(art.top.value - 14f, stamp.top.value, 1.5f)
        assertEquals(art.right.value + 14f, stamp.right.value, 1.5f)

        // Title section: 28sp/28 lineHeight display title, 40dp like button.
        val titleLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("BIG TITLE").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(titleLayouts)
        }
        val titleStyle = titleLayouts.single().layoutInput.style
        assertEquals(28f, titleStyle.fontSize.value, 0.01f)
        assertEquals(28f, titleStyle.lineHeight.value, 0.01f)
        assertEquals(-0.2f, titleStyle.letterSpacing.value, 0.01f)
        assertEquals(PulseFonts.display, titleStyle.fontFamily)
        compose.onNodeWithTag("player-title-section").assertExists()
        val like = compose.onNodeWithTag("player-like-btn").getUnclippedBoundsInRoot()
        assertEquals(40f, (like.right - like.left).value, 0.5f)
        assertEquals(40f, (like.bottom - like.top).value, 0.5f)

        // Single tap arms the double-tap window but never bursts.
        compose.onNodeWithTag("player-artwork").performClick()
        settle()
        compose.onNodeWithTag("player-art-burst", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(0, env.toggledFavorites.size)

        // Second tap inside 320ms likes + shows the orange heart burst for 640ms.
        clock += 100L
        compose.onNodeWithTag("player-artwork").performClick()
        settle()
        assertEquals(1, env.toggledFavorites.size)
        compose.onNodeWithTag("player-art-burst", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithText("\u2665", useUnmergedTree = true).assertCountEquals(2)
        advance(700L)
        compose.onNodeWithTag("player-art-burst", useUnmergedTree = true).assertDoesNotExist()
        compose.onAllNodesWithText("\u2665", useUnmergedTree = true).assertCountEquals(1)

        // Unliking double-tap snapshots the pre-toggle state: broken-heart burst.
        clock += 1000L
        compose.onNodeWithTag("player-artwork").performClick()
        settle()
        clock += 100L
        compose.onNodeWithTag("player-artwork").performClick()
        settle()
        assertEquals(2, env.toggledFavorites.size)
        compose.onNodeWithTag("player-art-burst", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("\uD83D\uDC94", useUnmergedTree = true).assertExists()
        advance(700L)
        compose.onNodeWithTag("player-art-burst", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun F24_player_artworkStampShowsSaverBadge() {
        val env = playerEnv(track = fixtureTrack("s1", title = "Saver Song"))
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {}, dataSaver = true)
        }
        settle()
        compose.onNodeWithTag("player-artwork-stamp", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("TSF\n96\nSAVER", useUnmergedTree = true).assertExists()
    }

    @Test
    fun F24_player_topBarScrollPaddingAndControlsChrome() {
        val env = playerEnv(track = fixtureTrack("t1", title = "Song One", artist = "Artist One"))
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        val root = compose.onNodeWithTag("player-screen").getUnclippedBoundsInRoot()
        val rootW = (root.right - root.left).value

        // Top bar is full-bleed (scroll padding 24 cancelled by -24 margins),
        // 18dp inner padding, 38dp paper chev/list buttons.
        val top = compose.onNodeWithTag("player-top-row").getUnclippedBoundsInRoot()
        assertEquals(root.left.value, top.left.value, 0.5f)
        assertEquals(root.right.value, top.right.value, 0.5f)
        val dismiss = compose.onNodeWithTag("player-dismiss").getUnclippedBoundsInRoot()
        assertEquals(38f, (dismiss.right - dismiss.left).value, 0.5f)
        assertEquals(38f, (dismiss.bottom - dismiss.top).value, 0.5f)
        assertEquals(root.left.value + 18f, dismiss.left.value, 0.5f)
        val queueBtn = compose.onNodeWithTag("player-queue-btn").getUnclippedBoundsInRoot()
        assertEquals(38f, (queueBtn.right - queueBtn.left).value, 0.5f)
        assertEquals(38f, (queueBtn.bottom - queueBtn.top).value, 0.5f)
        assertEquals(root.right.value - 18f, queueBtn.right.value, 0.5f)

        // Kicker: 9sp bold ink60 letterSpacing 2.2 with nested orange TSF MUSIC.
        val kickerLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("NOW PLAYING \u00B7 TSF MUSIC").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(kickerLayouts)
        }
        val kicker = kickerLayouts.single()
        val kickerStyle = kicker.layoutInput.style
        assertEquals(9f, kickerStyle.fontSize.value, 0.01f)
        assertEquals(2.2f, kickerStyle.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.ink60, kickerStyle.color)
        val kickerText = kicker.layoutInput.text
        assertTrue(
            "expected orange TSF MUSIC span, spans=${kickerText.spanStyles}",
            kickerText.spanStyles.any { span ->
                kickerText.text.substring(span.start, span.end) == "TSF MUSIC" &&
                    span.item.color == PulseColors.orange
            },
        )

        // Main scroll content sits inside 24dp horizontal gutters.
        val progress = compose.onNodeWithTag("progress-bar").getUnclippedBoundsInRoot()
        assertEquals(root.left.value + 24f, progress.left.value, 0.5f)
        assertEquals(root.right.value - 24f, progress.right.value, 0.5f)
        assertEquals(rootW - 48f, (progress.right - progress.left).value, 0.5f)
        val lyrics = compose.onNodeWithTag("lyrics-card").getUnclippedBoundsInRoot()
        assertEquals(root.left.value + 24f, lyrics.left.value, 0.5f)
        assertEquals(root.right.value - 24f, lyrics.right.value, 0.5f)

        // Controls are 42dp square chrome around a 66dp ink play button.
        listOf("player-shuffle", "player-prev", "player-next", "player-repeat").forEach { tag ->
            val b = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertEquals(tag, 42f, (b.right - b.left).value, 0.5f)
            assertEquals(tag, 42f, (b.bottom - b.top).value, 0.5f)
        }
        val toggle = compose.onNodeWithTag("player-toggle").getUnclippedBoundsInRoot()
        assertEquals(66f, (toggle.right - toggle.left).value, 0.5f)
        assertEquals(66f, (toggle.bottom - toggle.top).value, 0.5f)
    }

    @Test
    fun F24_player_lyricsStoryMemoryAndTagStyling() {
        val track = fixtureTrack("ls", title = "Story Song", artist = "Artist S")
        val plain = "[00:01]Excerpt line one\n" +
            "[00:02]Excerpt line two\n" +
            "[00:03]Excerpt line three\n" +
            "[00:04]Excerpt line four"
        val env = playerEnv(track = track, lyricsPayload = LyricsPayload(plain = plain))
        val service = MemoryTagsService(FakeMemoryStore())
        runBlocking { service.attach("storysong|artists", 1_700_000_000_000L, "first note") }
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = service,
                onDismiss = {},
                story = "Recorded in one take.",
            )
        }
        settle()
        settle()

        // Excerpt: 14.5sp semibold, lineHeight 21 (was 14/20 regular).
        val excerptLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("lyrics-excerpt").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(excerptLayouts)
        }
        val excerptStyle = excerptLayouts.single().layoutInput.style
        assertEquals(14.5f, excerptStyle.fontSize.value, 0.01f)
        assertEquals(21f, excerptStyle.lineHeight.value, 0.01f)
        assertEquals(FontWeight.SemiBold, excerptStyle.fontWeight)
        assertEquals(PulseFonts.archivo, excerptStyle.fontFamily)
        // Plain-lyrics metadata row (was omitted for excerpts).
        val metaLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("PLAIN LYRICS \u00B7 ON DEVICE LOOKUP").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(metaLayouts)
        }
        val metaStyle = metaLayouts.single().layoutInput.style
        assertEquals(9.5f, metaStyle.fontSize.value, 0.01f)
        assertEquals(0.8f, metaStyle.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.ink40, metaStyle.color)

        // Song story: italic 12.5/18 ink78 regular (was boxed 12.5/17 ink).
        val storyText = compose.onNodeWithText("\u201CRecorded in one take.\u201D", useUnmergedTree = true)
        val storyLayouts = mutableListOf<TextLayoutResult>()
        storyText.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(storyLayouts) }
        val storyStyle = storyLayouts.single().layoutInput.style
        assertEquals(12.5f, storyStyle.fontSize.value, 0.01f)
        assertEquals(18f, storyStyle.lineHeight.value, 0.01f)
        assertEquals(FontStyle.Italic, storyStyle.fontStyle)
        assertEquals(PulseColors.ink78, storyStyle.color)
        assertEquals(PulseFonts.archivo, storyStyle.fontFamily)

        // Memory list row: note 11.5/16 ink78, editor input min 44dp and
        // CANCEL / TAG IT pushed to the two ends of the padded card.
        compose.onNodeWithTag("memory-chip").performScrollTo().performClick()
        settle()
        compose.onNodeWithTag("memory-row-storysong|artists:1700000000").performScrollTo().assertExists()
        val noteLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("first note").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(noteLayouts)
        }
        val noteStyle = noteLayouts.single().layoutInput.style
        assertEquals(11.5f, noteStyle.fontSize.value, 0.01f)
        assertEquals(16f, noteStyle.lineHeight.value, 0.01f)
        assertEquals(PulseColors.ink78, noteStyle.color)
        assertEquals(PulseFonts.archivo, noteStyle.fontFamily)

        compose.onNodeWithTag("memory-tag-btn").performScrollTo().performClick()
        settle()
        val editor = compose.onNodeWithTag("memory-tag-editor").getUnclippedBoundsInRoot()
        val inputBox = compose.onNodeWithTag("memory-tag-input-box").getUnclippedBoundsInRoot()
        assertTrue("input height ${inputBox.bottom - inputBox.top}", (inputBox.bottom - inputBox.top).value >= 44f)
        val cancel = compose.onNodeWithTag("memory-tag-cancel").getUnclippedBoundsInRoot()
        val save = compose.onNodeWithTag("memory-tag-save").getUnclippedBoundsInRoot()
        assertEquals(editor.left.value + 10f, cancel.left.value, 1.5f)
        assertEquals(editor.right.value - 10f, save.right.value, 1.5f)
    }

    @Test
    fun F24_player_footChromeAndFetchingLyricsState() {
        val env = playerEnv(
            track = fixtureTrack("ft", title = "Fetch Song", artist = "Artist F"),
            lyricsPayload = LyricsPayload(),
        )
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        val root = compose.onNodeWithTag("player-screen").getUnclippedBoundsInRoot()

        // Fetching state keeps the semibold excerpt typography in ink40 with
        // its own metadata row (was a missing metadata line + 13.5 regular).
        val placeholderLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("lyrics-placeholder").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(placeholderLayouts)
        }
        val placeholderStyle = placeholderLayouts.single().layoutInput.style
        assertEquals(14.5f, placeholderStyle.fontSize.value, 0.01f)
        assertEquals(21f, placeholderStyle.lineHeight.value, 0.01f)
        assertEquals(PulseColors.ink40, placeholderStyle.color)
        assertEquals(FontWeight.SemiBold, placeholderStyle.fontWeight)
        compose.onNodeWithText("FETCHING FROM THE LYRICS DESK\u2026").assertExists()

        // Foot: full-width paper bar, 24dp side padding, ink60 8.5sp bold
        // labels letterSpacing 1.4 (was 10sp ink with 12dp padding).
        val foot = compose.onNodeWithTag("player-foot").getUnclippedBoundsInRoot()
        assertEquals(root.left.value, foot.left.value, 0.5f)
        assertEquals(root.right.value, foot.right.value, 0.5f)
        val cast = compose.onNodeWithTag("player-cast-btn").getUnclippedBoundsInRoot()
        val focus = compose.onNodeWithTag("player-focus-btn").getUnclippedBoundsInRoot()
        assertEquals(root.left.value + 24f, cast.left.value, 1.5f)
        assertEquals(root.right.value - 24f, focus.right.value, 1.5f)
        val castLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("CAST", useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(castLayouts)
        }
        val castStyle = castLayouts.single().layoutInput.style
        assertEquals(8.5f, castStyle.fontSize.value, 0.01f)
        assertEquals(1.4f, castStyle.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.ink60, castStyle.color)
        assertEquals(FontWeight.Bold, castStyle.fontWeight)
    }

    @Test
    fun F24_player_queueSheetChromePillsEngineRowsAndRowTypography() {
        val active = fixtureTrack("t0", title = "Active Song", artist = "Artist Zero")
        val upNext = (1..4).map { fixtureTrack("u$it", title = "Queue Song $it", artist = "Artist $it") }
        val all = listOf(active) + upNext
        val env = playerEnv(track = active, isPlaying = true, queue = all, features = allEqualFeatures(all))
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()

        val root = compose.onNodeWithTag("player-screen").getUnclippedBoundsInRoot()
        val sheet = compose.onNodeWithTag("queue-sheet").getUnclippedBoundsInRoot()
        assertEquals(root.left.value, sheet.left.value, 0.5f)
        assertEquals(root.right.value, sheet.right.value, 0.5f)
        assertEquals(root.bottom.value, sheet.bottom.value, 0.5f)
        assertEquals((root.bottom - root.top).value * 0.78f, (sheet.bottom - sheet.top).value, 2f)

        // 3dp ink top rule then 16dp sheet padding-top before the header row.
        val topRule = compose.onNodeWithTag("queue-top-rule").getUnclippedBoundsInRoot()
        assertEquals(sheet.top.value, topRule.top.value, 0.5f)
        assertEquals(3f, (topRule.bottom - topRule.top).value, 0.5f)
        val header = compose.onNodeWithTag("queue-header").getUnclippedBoundsInRoot()
        assertEquals(sheet.top.value + 3f + 16f, header.top.value, 1.5f)

        // 38dp square close button hugging the 20dp sheet gutter.
        val close = compose.onNodeWithTag("queue-close").getUnclippedBoundsInRoot()
        assertEquals(38f, (close.right - close.left).value, 0.5f)
        assertEquals(38f, (close.bottom - close.top).value, 0.5f)
        assertEquals(sheet.right.value - 20f, close.right.value, 1.5f)

        // Header title 18sp Archivo Black uppercase, kicker 9.5 ink60 ls 0.8.
        val titleLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("THE QUEUE").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(titleLayouts)
        }
        val titleStyle = titleLayouts.single().layoutInput.style
        assertEquals(18f, titleStyle.fontSize.value, 0.01f)
        assertEquals(PulseFonts.display, titleStyle.fontFamily)
        val kickerLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("5 TRACKS \u00B7 SMART SHUFFLE OFF")
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(kickerLayouts) }
        val kickerStyle = kickerLayouts.single().layoutInput.style
        assertEquals(9.5f, kickerStyle.fontSize.value, 0.01f)
        assertEquals(0.8f, kickerStyle.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.ink60, kickerStyle.color)

        // Pills wrap row: paddingVertical 12, 8dp gaps, 13dp pill gutter,
        // 8dp switches and 10sp bold labels ls 0.8.
        val pills = compose.onNodeWithTag("queue-pills").getUnclippedBoundsInRoot()
        assertEquals(header.bottom.value, pills.top.value, 1.5f)
        val pill = compose.onNodeWithTag("queue-pill-smart-shuffle").getUnclippedBoundsInRoot()
        assertEquals(pills.top.value + 12f, pill.top.value, 1.5f)
        assertEquals(sheet.left.value + 20f, pill.left.value, 1.5f)
        val pillNext = compose.onNodeWithTag("queue-pill-autoplay").getUnclippedBoundsInRoot()
        assertEquals(pill.right.value + 8f, pillNext.left.value, 1.5f)
        val switchBounds = compose.onNodeWithTag("queue-pill-smart-shuffle-switch", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        assertEquals(8f, (switchBounds.right - switchBounds.left).value, 0.5f)
        assertEquals(8f, (switchBounds.bottom - switchBounds.top).value, 0.5f)
        assertEquals(pill.left.value + 13f, switchBounds.left.value, 1.5f)
        val pillLabelLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("SMART SHUFFLE", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(pillLabelLayouts) }
        val pillLabelStyle = pillLabelLayouts.single().layoutInput.style
        assertEquals(10f, pillLabelStyle.fontSize.value, 0.01f)
        assertEquals(0.8f, pillLabelStyle.letterSpacing.value, 0.01f)
        assertEquals(FontWeight.Bold, pillLabelStyle.fontWeight)
        assertEquals(PulseColors.ink, pillLabelStyle.color)

        // Action buttons hug the 20dp gutter, wrap content width, marginTop 12.
        val vibeSort = compose.onNodeWithTag("vibe-sort-btn").getUnclippedBoundsInRoot()
        assertEquals(sheet.left.value + 20f, vibeSort.left.value, 1.5f)
        assertEquals(pills.bottom.value + 12f, vibeSort.top.value, 1.5f)
        assertTrue("vibe-sort width ${(vibeSort.right - vibeSort.left)}", (vibeSort.right - vibeSort.left).value < 220f)
        val vibeLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("SHUFFLE BY VIBE", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(vibeLayouts) }
        val vibeStyle = vibeLayouts.single().layoutInput.style
        assertEquals(9f, vibeStyle.fontSize.value, 0.01f)
        assertEquals(1.6f, vibeStyle.letterSpacing.value, 0.01f)
        assertEquals(FontWeight.Bold, vibeStyle.fontWeight)
        val surprise = compose.onNodeWithTag("surprise-me-btn").getUnclippedBoundsInRoot()
        assertEquals(sheet.left.value + 20f, surprise.left.value, 1.5f)
        assertTrue("surprise width ${(surprise.right - surprise.left)}", (surprise.right - surprise.left).value < 240f)
        val concert = compose.onNodeWithTag("concert-share-btn").getUnclippedBoundsInRoot()
        assertEquals(sheet.left.value + 20f, concert.left.value, 1.5f)
        assertTrue("concert width ${(concert.right - concert.left)}", (concert.right - concert.left).value < 260f)

        // Engine rows: 20 sheet + 16 row gutter = 36dp; labels 8.5 ink60 ls 2,
        // chips 9.5 bold, limitation notes 7.5 ink40 ls 0.6.
        val speedChip = compose.onNodeWithTag("speed-chip-0.75").getUnclippedBoundsInRoot()
        assertEquals(sheet.left.value + 36f, speedChip.left.value, 1.5f)
        val speedLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("SPEED", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(speedLayouts) }
        val speedStyle = speedLayouts.single().layoutInput.style
        assertEquals(8.5f, speedStyle.fontSize.value, 0.01f)
        assertEquals(2f, speedStyle.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.ink60, speedStyle.color)
        assertEquals(FontWeight.Bold, speedStyle.fontWeight)
        val chipLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("0.75\u00D7", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(chipLayouts) }
        val chipStyle = chipLayouts.single().layoutInput.style
        assertEquals(9.5f, chipStyle.fontSize.value, 0.01f)
        assertEquals(FontWeight.Bold, chipStyle.fontWeight)
        // TS `${r}×`: whole-number rates drop the `.0` ("1×", not "1.0×").
        compose.onNodeWithText("1\u00D7", useUnmergedTree = true).assertExists()
        val noteLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("PITCH STAYS NATURAL \u00B7 ENGINE TIME-STRETCH")
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(noteLayouts) }
        val noteStyle = noteLayouts.single().layoutInput.style
        assertEquals(7.5f, noteStyle.fontSize.value, 0.01f)
        assertEquals(0.6f, noteStyle.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.ink40, noteStyle.color)
        compose.onNodeWithText("TRANSITION", useUnmergedTree = true).assertExists()

        // NOW row: 40dp ink EQ block on the 20dp gutter.
        val eqBlock = compose.onNodeWithTag("queue-eq-block").getUnclippedBoundsInRoot()
        assertEquals(40f, (eqBlock.right - eqBlock.left).value, 0.5f)
        assertEquals(40f, (eqBlock.bottom - eqBlock.top).value, 0.5f)
        assertEquals(sheet.left.value + 20f, eqBlock.left.value, 1.5f)

        // NEXT UP section label 9.5 bold ink60 ls 2.2 beside a 2dp ink rule.
        val nextLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("NEXT UP").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(nextLayouts)
        }
        val nextStyle = nextLayouts.single().layoutInput.style
        assertEquals(9.5f, nextStyle.fontSize.value, 0.01f)
        assertEquals(2.2f, nextStyle.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.ink60, nextStyle.color)
        val rule = compose.onNodeWithTag("queue-next-rule").getUnclippedBoundsInRoot()
        assertEquals(2f, (rule.bottom - rule.top).value, 0.5f)
        assertTrue("next rule width ${(rule.right - rule.left)}", (rule.right - rule.left).value > 120f)

        // Queue row: 9dp vertical padding, 12dp gaps, 22dp index column,
        // 40dp artwork, 12.5 bold uppercase title ls 0.2, 9.5 ink40 artist.
        val row = compose.onNodeWithTag("queue-row-u1").getUnclippedBoundsInRoot()
        assertEquals(sheet.left.value + 20f, row.left.value, 1.5f)
        val indexBounds = compose.onNodeWithText("01").getUnclippedBoundsInRoot()
        assertEquals(22f, (indexBounds.right - indexBounds.left).value, 0.5f)
        assertEquals(row.left.value, indexBounds.left.value, 0.5f)
        val qTitleBounds = compose.onNodeWithText("QUEUE SONG 1").getUnclippedBoundsInRoot()
        val qArtistBounds = compose.onNodeWithText("ARTIST 1").getUnclippedBoundsInRoot()
        assertEquals(row.top.value + 9f, qTitleBounds.top.value, 1f)
        assertEquals(row.bottom.value - 9f, qArtistBounds.bottom.value, 1f)
        assertEquals(row.left.value + 86f, qTitleBounds.left.value, 1f)
        assertEquals(qTitleBounds.bottom.value + 2f, qArtistBounds.top.value, 1f)
        val qTitleLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("QUEUE SONG 1").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(qTitleLayouts)
        }
        val qTitleStyle = qTitleLayouts.single().layoutInput.style
        assertEquals(12.5f, qTitleStyle.fontSize.value, 0.01f)
        assertEquals(0.2f, qTitleStyle.letterSpacing.value, 0.01f)
        assertEquals(FontWeight.Bold, qTitleStyle.fontWeight)
        assertEquals(PulseColors.ink, qTitleStyle.color)
        val qArtistLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("ARTIST 1").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(qArtistLayouts)
        }
        val qArtistStyle = qArtistLayouts.single().layoutInput.style
        assertEquals(9.5f, qArtistStyle.fontSize.value, 0.01f)
        assertEquals(PulseColors.ink40, qArtistStyle.color)
        val indexLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("01").performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(indexLayouts)
        }
        val indexStyle = indexLayouts.single().layoutInput.style
        assertEquals(10f, indexStyle.fontSize.value, 0.01f)
        assertEquals(FontWeight.Bold, indexStyle.fontWeight)
        assertEquals(PulseColors.ink40, indexStyle.color)
    }

    @Test
    fun F24_player_sleepAndFocusSheetChromeParity() {
        val active = fixtureTrack("sf", title = "Sheet Song")
        val env = playerEnv(track = active, isPlaying = true)
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        val root = compose.onNodeWithTag("player-screen").getUnclippedBoundsInRoot()

        // Open queue → sleep timer from the pill.
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        compose.onNodeWithTag("sleep-pill-btn").performClick()
        settle()

        // sleepSheet: bottom-anchored paper sheet, 3dp ink top rule,
        // 16/20/24 padding (not a centered shadowed dialog).
        val sleepSheet = compose.onNodeWithTag("sleep-sheet").getUnclippedBoundsInRoot()
        assertEquals(root.left.value, sleepSheet.left.value, 0.5f)
        assertEquals(root.right.value, sleepSheet.right.value, 0.5f)
        assertEquals(root.bottom.value, sleepSheet.bottom.value, 0.5f)
        val sleepTopRule = compose.onNodeWithTag("sleep-sheet-top-rule").getUnclippedBoundsInRoot()
        assertEquals(sleepSheet.top.value, sleepTopRule.top.value, 0.5f)
        assertEquals(3f, (sleepTopRule.bottom - sleepTopRule.top).value, 0.5f)
        val sleepHeader = compose.onNodeWithTag("sleep-sheet-header").getUnclippedBoundsInRoot()
        assertEquals(sleepSheet.top.value + 3f + 16f, sleepHeader.top.value, 1.5f)
        val sleepClose = compose.onNodeWithTag("sleep-sheet-close").getUnclippedBoundsInRoot()
        assertEquals(38f, (sleepClose.right - sleepClose.left).value, 0.5f)
        assertEquals(38f, (sleepClose.bottom - sleepClose.top).value, 0.5f)
        assertEquals(root.right.value - 20f, sleepClose.right.value, 1.5f)

        // Header title 18sp Archivo Black uppercase, subtitle 9.5 ink60
        // ls 0.8 sitting 3dp under the title.
        val sleepTitle = compose.onNodeWithTag("sleep-sheet-title").getUnclippedBoundsInRoot()
        val sleepTitleLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("sleep-sheet-title")
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(sleepTitleLayouts) }
        val sleepTitleStyle = sleepTitleLayouts.single().layoutInput.style
        assertEquals(18f, sleepTitleStyle.fontSize.value, 0.01f)
        assertEquals(PulseFonts.display, sleepTitleStyle.fontFamily)
        val sleepSubBounds = compose.onNodeWithTag("sleep-sheet-subtitle").getUnclippedBoundsInRoot()
        assertEquals(sleepTitle.bottom.value + 3f, sleepSubBounds.top.value, 1.5f)
        val sleepSubLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("sleep-sheet-subtitle")
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(sleepSubLayouts) }
        val sleepSubStyle = sleepSubLayouts.single().layoutInput.style
        assertEquals(9.5f, sleepSubStyle.fontSize.value, 0.01f)
        assertEquals(0.8f, sleepSubStyle.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.ink60, sleepSubStyle.color)

        // sleepOpts: paddingTop 14, wrap gap 8, options 2dp ink borders with
        // 14×10 padding and 11sp bold labels (TURN OFF in ink40).
        val opt15 = compose.onNodeWithTag("sleep-option-15").getUnclippedBoundsInRoot()
        assertEquals(root.left.value + 20f, opt15.left.value, 1.5f)
        assertEquals(sleepHeader.bottom.value + 14f, opt15.top.value, 1.5f)
        val opt30 = compose.onNodeWithTag("sleep-option-30").getUnclippedBoundsInRoot()
        assertEquals(opt15.right.value + 8f, opt30.left.value, 1.5f)
        compose.onNodeWithTag("sleep-option-15").assertIsNotSelected()
        compose.onNodeWithTag("sleep-off").assertIsNotSelected()
        val optLabelLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("15 MIN", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(optLabelLayouts) }
        val optLabelStyle = optLabelLayouts.single().layoutInput.style
        assertEquals(11f, optLabelStyle.fontSize.value, 0.01f)
        assertEquals(FontWeight.Bold, optLabelStyle.fontWeight)
        assertEquals(PulseColors.ink, optLabelStyle.color)
        val offLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("TURN OFF", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(offLayouts) }
        val offStyle = offLayouts.single().layoutInput.style
        assertEquals(11f, offStyle.fontSize.value, 0.01f)
        assertEquals(PulseColors.ink40, offStyle.color)

        // Arming keeps the sheet open and lights the selected option.
        compose.onNodeWithTag("sleep-option-30").performClick()
        settle()
        compose.onNodeWithText("MUSIC STOPS IN 30 MIN \u00B7 FADES THE LAST 8S").assertExists()
        compose.onNodeWithTag("sleep-option-30").assertIsSelected()
        compose.onNodeWithTag("sleep-sheet-close").performClick()
        settle()
        compose.onNodeWithTag("sleep-sheet").assertDoesNotExist()
        compose.onNodeWithTag("queue-close").performClick()
        settle()

        // Focus sheet shares the same bottom-sheet chrome; default 25 MIN
        // is the acid-selected option.
        compose.onNodeWithTag("player-focus-btn").performClick()
        settle()
        val focusSheet = compose.onNodeWithTag("focus-sheet").getUnclippedBoundsInRoot()
        assertEquals(root.left.value, focusSheet.left.value, 0.5f)
        assertEquals(root.right.value, focusSheet.right.value, 0.5f)
        assertEquals(root.bottom.value, focusSheet.bottom.value, 0.5f)
        val focusTopRule = compose.onNodeWithTag("focus-sheet-top-rule").getUnclippedBoundsInRoot()
        assertEquals(3f, (focusTopRule.bottom - focusTopRule.top).value, 0.5f)
        val focusHeader = compose.onNodeWithTag("focus-sheet-header").getUnclippedBoundsInRoot()
        assertEquals(focusSheet.top.value + 3f + 16f, focusHeader.top.value, 1.5f)
        val focusClose = compose.onNodeWithTag("focus-sheet-close").getUnclippedBoundsInRoot()
        assertEquals(38f, (focusClose.right - focusClose.left).value, 0.5f)
        assertEquals(root.right.value - 20f, focusClose.right.value, 1.5f)
        val focusTitleLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("focus-sheet-title")
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(focusTitleLayouts) }
        val focusTitleStyle = focusTitleLayouts.single().layoutInput.style
        assertEquals(18f, focusTitleStyle.fontSize.value, 0.01f)
        assertEquals(PulseFonts.display, focusTitleStyle.fontFamily)
        compose.onNodeWithText(
            "QUEUES CALM MUSIC (WHEN THE CATALOG HAS SOME) AND STRIPS THE SCREEN \u2014 AT ZERO THE VOLUME FADES TO SILENCE",
        ).assertExists()
        val focusOpt15 = compose.onNodeWithTag("focus-option-15").getUnclippedBoundsInRoot()
        assertEquals(root.left.value + 20f, focusOpt15.left.value, 1.5f)
        assertEquals(focusHeader.bottom.value + 14f, focusOpt15.top.value, 1.5f)
        val focusOpt25 = compose.onNodeWithTag("focus-option-25").getUnclippedBoundsInRoot()
        assertEquals(focusOpt15.right.value + 8f, focusOpt25.left.value, 1.5f)
        compose.onNodeWithTag("focus-option-15").assertIsNotSelected()
        compose.onNodeWithTag("focus-option-25").assertIsSelected()
        compose.onNodeWithTag("focus-sheet-close").performClick()
        settle()
        compose.onNodeWithTag("focus-sheet").assertDoesNotExist()
    }

    @Test
    fun F24_player_shareCardMountsOffScreenWithCurrentSyncedLyric() {
        val track = fixtureTrack("sc1", title = "Kesariya", artist = "Arijit Singh", artwork = "https://art/sc1.jpg")
        val synced = "[00:01.00] Pehli line\n" +
            "[00:15.00] Teri Aankhon Mein\n" +
            "[00:45.00] Teesri line\n" +
            "[01:00.00] Chauthi line"
        val env = playerEnv(
            track = track,
            positionMs = 30_000L,
            lyricsPayload = LyricsPayload(synced = synced),
        )
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()

        val root = compose.onNodeWithTag("player-screen").getUnclippedBoundsInRoot()
        val card = compose.onNodeWithTag("share-card").getUnclippedBoundsInRoot()
        assertEquals(540f, (card.right - card.left).value, 0.5f)
        assertEquals(540f, (card.bottom - card.top).value, 0.5f)
        assertTrue("share card must sit off-screen, card=$card root=$root", card.right <= root.left)

        compose.onNodeWithTag("share-card-brand", useUnmergedTree = true).assertTextEquals("TSF MUSIC")
        compose.onNodeWithTag("share-card-state", useUnmergedTree = true).assertTextEquals("NOW PLAYING")
        compose.onNodeWithTag("share-card-lyric-kicker", useUnmergedTree = true)
            .assertTextEquals("THE LINE RIGHT NOW")
        compose.onNodeWithTag("share-card-lyric", useUnmergedTree = true)
            .assertTextEquals("Teri Aankhon Mein")
        compose.onNodeWithTag("share-card-title", useUnmergedTree = true).assertTextEquals("Kesariya")
        compose.onNodeWithTag("share-card-artist", useUnmergedTree = true).assertTextEquals("Arijit Singh")
        compose.onNodeWithTag("share-card-foot", useUnmergedTree = true)
            .assertTextEquals("SHARED FROM TSF MUSIC")
    }

    @Test
    fun F24_player_shareWaitsForArtworkThenHandsCardToNativeHost() {
        val track = fixtureTrack("sc2", title = "Kesariya", artist = "Arijit Singh", artwork = "https://art/sc2.jpg")
        val synced = "[00:01.00] Pehli line\n" +
            "[00:15.00] Teri Aankhon Mein\n" +
            "[00:45.00] Teesri line\n" +
            "[01:00.00] Chauthi line"
        val env = playerEnv(
            track = track,
            positionMs = 30_000L,
            lyricsPayload = LyricsPayload(synced = synced),
        )
        val host = TestShareHost()
        val textShares = mutableListOf<String>()
        setPulseContent {
            ProvidePulseImageLoader(settledLoader(settleDelayMs = 240L)) {
                PlayerScreen(
                    env = env,
                    memoryService = memoryService(),
                    onDismiss = {},
                    onShare = { textShares += it },
                    shareHost = host,
                )
            }
        }
        settle()
        compose.onNodeWithTag("player-share-btn").performClick()
        settle()
        // Artwork has not settled yet: no capture, no text fallback.
        assertEquals(0, host.captureCalls)
        assertTrue(host.texts.isEmpty())
        assertTrue(textShares.isEmpty())

        advance(480)
        settle()
        assertEquals(1, host.captureCalls)
        assertEquals(
            PulseShareCardData(
                title = "Kesariya",
                artist = "Arijit Singh",
                artwork = "https://art/sc2.jpg",
                lyricLine = "Teri Aankhon Mein",
            ),
            host.cards.single(),
        )
        assertEquals(
            listOf(PulseImageShareRequest("file:///cache/tsf-share-card.png")),
            host.images,
        )
        assertTrue(host.texts.isEmpty())
        assertTrue(textShares.isEmpty())
    }

    @Test
    fun F24_player_shareArtworkTimeoutAndCaptureFailureFallBackToExactText() {
        val track = fixtureTrack("sc3", title = "Song One", artist = "Artist One", artwork = "https://art/sc3.jpg")
        val env = playerEnv(track = track)
        val host = TestShareHost()
        val textShares = mutableListOf<String>()
        setPulseContent {
            ProvidePulseImageLoader(settledLoader(settleDelayMs = null)) {
                PlayerScreen(
                    env = env,
                    memoryService = memoryService(),
                    onDismiss = {},
                    onShare = { textShares += it },
                    shareHost = host,
                )
            }
        }
        settle()
        compose.onNodeWithTag("player-share-btn").performClick()
        settle()
        // Artwork never settles: wait up to 2s then fall back to text.
        advance(1_900)
        assertEquals(0, host.captureCalls)
        assertTrue(host.texts.isEmpty())
        advance(300)
        settle()
        assertEquals(0, host.captureCalls)
        assertTrue(host.images.isEmpty())
        assertEquals(listOf("Song One \u2014 Artist One\nPlaying on TSF Music"), host.texts)
        assertTrue(textShares.isEmpty())
    }

    @Test
    fun F24_player_shareNoArtworkFallsBackToExactText() {
        val plain = fixtureTrack("sc4", title = "Plain Song", artist = "Plain Artist")
        val env = playerEnv(track = plain)
        val host = TestShareHost()
        setPulseContent {
            ProvidePulseImageLoader(settledLoader(settleDelayMs = 0L)) {
                PlayerScreen(
                    env = env,
                    memoryService = memoryService(),
                    onDismiss = {},
                    shareHost = host,
                )
            }
        }
        settle()
        compose.onNodeWithTag("player-share-btn").performClick()
        settle()
        settle()
        assertEquals(0, host.captureCalls)
        assertEquals(listOf("Plain Song \u2014 Plain Artist\nPlaying on TSF Music"), host.texts)
    }

    @Test
    fun F24_player_shareCaptureFailureFallsBackToExactText() {
        val artTrack = fixtureTrack("sc5", title = "Art Song", artist = "Art Artist", artwork = "https://art/sc5.jpg")
        val env = playerEnv(track = artTrack)
        val failingHost = TestShareHost(captureError = IllegalStateException("view-shot failed"))
        setPulseContent {
            ProvidePulseImageLoader(settledLoader(settleDelayMs = 0L)) {
                PlayerScreen(
                    env = env,
                    memoryService = memoryService(),
                    onDismiss = {},
                    shareHost = failingHost,
                )
            }
        }
        settle()
        settle()
        compose.onNodeWithTag("player-share-btn").performClick()
        settle()
        settle()
        assertEquals(1, failingHost.captureCalls)
        assertTrue(failingHost.images.isEmpty())
        assertEquals(listOf("Art Song \u2014 Art Artist\nPlaying on TSF Music"), failingHost.texts)
    }

    @Test
    fun F24_player_shareBusyLockPreventsStackedSharesAndCancellationClearsIt() {
        val track = fixtureTrack("sc6", title = "Busy Song", artist = "Busy Artist", artwork = "https://art/sc6.jpg")
        val env = playerEnv(track = track)
        val gate = CompletableDeferred<Unit>()
        val host = TestShareHost(captureGate = gate)
        setPulseContent {
            ProvidePulseImageLoader(settledLoader(settleDelayMs = 0L)) {
                PlayerScreen(
                    env = env,
                    memoryService = memoryService(),
                    onDismiss = {},
                    shareHost = host,
                )
            }
        }
        settle()
        compose.onNodeWithTag("player-share-btn").performClick()
        settle()
        assertEquals(1, host.captureCalls)
        compose.onNodeWithTag("player-share-btn").performClick()
        settle()
        assertEquals(1, host.captureCalls)

        gate.complete(Unit)
        settle()
        settle()
        assertEquals(1, host.captureCalls)
        assertEquals(1, host.images.size)

        // A cancelled host share propagates cancellation, never stacks the
        // text fallback and always releases the busy lock.
        host.captureGate = null
        host.captureError = kotlinx.coroutines.CancellationException("cancelled")
        compose.onNodeWithTag("player-share-btn").performClick()
        settle()
        settle()
        assertEquals(2, host.captureCalls)
        assertEquals(1, host.images.size)
        assertTrue(host.texts.isEmpty())

        host.captureError = null
        compose.onNodeWithTag("player-share-btn").performClick()
        settle()
        settle()
        assertEquals(3, host.captureCalls)
        assertEquals(2, host.images.size)
    }

    @Test
    fun F24_player_saveMenuRadioShareExtrasAndHonestOutcomes() {
        val track = fixtureTrack("rm1", title = "Radio Song", artist = "Radio Artist")
        val env = playerEnv(track = track)
        env.radioOutcome = PulseRadioOutcome.Queued(7)
        val shares = mutableListOf<String>()
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                onShare = { shares += it },
            )
        }
        settle()

        compose.onNodeWithTag("player-save-btn").performClick()
        settle()
        compose.onNodeWithText("GO TO SONG RADIO", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("track-menu-extra-1").assertExists()
        compose.onAllNodesWithText("SHARE", useUnmergedTree = true).assertCountEquals(2)
        val radioTop = compose.onNodeWithTag("track-menu-extra-0").getUnclippedBoundsInRoot().top.value
        val shareTop = compose.onNodeWithTag("track-menu-extra-1").getUnclippedBoundsInRoot().top.value
        val editTop = compose.onNodeWithTag("track-menu-edit-info").getUnclippedBoundsInRoot().top.value
        assertTrue(radioTop < shareTop && shareTop < editTop)

        compose.onNodeWithTag("track-menu-extra-0").performClick()
        settle()
        assertEquals(listOf(track), env.radioCalls)
        compose.onNodeWithText("RADIO STARTED \u00B7 7 SONGS").assertExists()
        compose.onNodeWithTag("track-menu").assertDoesNotExist()

        // Busy toast + label while the station resolves; reopen the menu mid-flight.
        val gate = CompletableDeferred<Unit>()
        env.radioGate = gate
        env.radioOutcome = PulseRadioOutcome.NoSongs
        compose.onNodeWithTag("player-save-btn").performClick()
        settle()
        compose.onNodeWithTag("track-menu-extra-0").performClick()
        settle()
        assertEquals(2, env.radioCalls.size)
        compose.onNodeWithText("BUILDING YOUR RADIO\u2026").assertExists()
        compose.onNodeWithTag("player-save-btn").performClick()
        settle()
        compose.onNodeWithText("BUILDING RADIO\u2026", useUnmergedTree = true).assertExists()
        gate.complete(Unit)
        settle()
        compose.onNodeWithText("NOT ENOUGH SONGS FOR A RADIO").assertExists()
        compose.onNodeWithText("GO TO SONG RADIO", useUnmergedTree = true).assertExists()

        // Ordinary failure is honest too.
        env.radioGate = null
        env.radioError = IllegalStateException("network down")
        compose.onNodeWithTag("track-menu-extra-0").performClick()
        settle()
        compose.onNodeWithText("COULD NOT START PLAYBACK \u2014 THE RADIO DID NOT RESOLVE").assertExists()

        // Share extra uses the exact text fallback contract.
        compose.onNodeWithTag("player-save-btn").performClick()
        settle()
        compose.onNodeWithTag("track-menu-extra-1").performClick()
        settle()
        assertEquals(listOf("Radio Song \u2014 Radio Artist\nPlaying on TSF Music"), shares)
        compose.onNodeWithTag("track-menu").assertDoesNotExist()
    }

    @Test
    fun F24_player_queueNowEqBarsFreezeWhenPausedAndAnimateWhenPlaying() {
        val active = fixtureTrack("t0", title = "Now Playing Song", artist = "Now Artist")
        val env = playerEnv(
            track = active,
            isPlaying = false,
            queue = listOf(active, fixtureTrack("u1")),
        )
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()

        // TS EqualizerBars(playing={isPlaying}) in the queue NOW row: paused
        // renders static resting scales, never the looping animation.
        val bars = compose.onNodeWithTag("equalizer-bars", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val total = (bars.bottom - bars.top).value
        assertEquals(16f, total, 0.6f)
        fun barHeights(): List<Float> = (0..2).map { i ->
            val b = compose.onNodeWithTag("equalizer-bar-$i", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            (b.bottom - b.top).value
        }
        val paused = barHeights()
        assertEquals(total * 0.3f, paused[0], 0.5f)
        assertEquals(total * 0.65f, paused[1], 0.5f)
        assertEquals(total * 0.45f, paused[2], 0.5f)
        advance(420)
        val later = barHeights()
        for (i in 0..2) {
            assertTrue(
                "paused EQ bar $i must stay static: ${paused[i]} -> ${later[i]}",
                kotlin.math.abs(later[i] - paused[i]) < 0.35f,
            )
        }

        // Resuming playback re-arms the loops.
        env.controller.setState(
            PlaybackSnapshot(
                currentTrack = active,
                isPlaying = true,
                positionMs = 30_000L,
                durationMs = 200_000L,
            ),
        )
        settle()
        advance(420)
        val playing = barHeights()
        assertTrue(
            "playing EQ bars should animate from resting: $paused -> $playing",
            playing.indices.any { kotlin.math.abs(playing[it] - paused[it]) > 0.5f },
        )
    }

    @Test
    fun F24_player_surpriseMeShowsPickingAndDisablesWhileBusy() {
        val active = fixtureTrack("t0", title = "Active Song")
        val env = playerEnv(
            track = active,
            isPlaying = true,
            queue = listOf(active, fixtureTrack("u1")),
        )
        env.surprise = fixtureTrack("pick", title = "Surprise Pick")
        val gate = CompletableDeferred<Unit>()
        env.surpriseGate = gate
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        compose.onNodeWithText("\u2728 SURPRISE ME", useUnmergedTree = true).assertExists()

        compose.onNodeWithTag("surprise-me-btn").performClick()
        settle()
        // TS: busy -> label PICKING…, disabled + 0.4 opacity, no re-entry.
        compose.onNodeWithText("PICKING\u2026", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("\u2728 SURPRISE ME", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("surprise-me-btn").assertIsNotEnabled()
        assertEquals(1, env.surpriseCalls)
        assertTrue(env.replacedQueues.isEmpty())

        gate.complete(Unit)
        settle()
        settle()
        assertEquals(1, env.surpriseCalls)
        compose.onNodeWithText("\u2728 SURPRISE ME", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("PICKING\u2026", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("PLAYING A SURPRISE PICK \u2014 SEE IF IT STICKS").assertExists()
        assertEquals(
            listOf(listOf("t0", "pick", "u1")),
            env.replacedQueues.map { queued -> queued.map { it.id } },
        )
    }

    @Test
    fun F24_player_focusClosesSheetOptimisticallyAndReplacesExistingQueue() {
        val active = fixtureTrack("f0", title = "Focus Song")
        val queued = fixtureTrack("q1", title = "Queued Song")
        val pick = fixtureTrack("pick", title = "Calm Pick")
        val env = playerEnv(track = active, queue = listOf(active, queued))
        env.focusQueuePicks = listOf(pick)
        val gate = CompletableDeferred<Unit>()
        env.focusGate = gate
        setPulseContent {
            PlayerScreen(env = env, memoryService = memoryService(), onDismiss = {})
        }
        settle()
        compose.onNodeWithTag("player-focus-btn").performClick()
        settle()
        compose.onNodeWithTag("focus-sheet").assertExists()

        compose.onNodeWithTag("focus-option-25").performClick()
        settle()
        // TS setShowFocus(false) happens before awaiting focusPicks, and no
        // timer is armed until the picks resolve.
        compose.onNodeWithTag("focus-sheet").assertDoesNotExist()
        compose.onNodeWithTag("focus-mode").assertDoesNotExist()
        assertTrue(env.replacedQueues.isEmpty())

        gate.complete(Unit)
        settle()
        settle()
        compose.onNodeWithTag("focus-mode").assertExists()
        // TS playQueue(picks, 0) always runs when picks exist — even when the
        // user already had tracks queued.
        assertEquals(listOf(listOf(pick)), env.replacedQueues)
        assertEquals(listOf(pick), env.queue.value)
    }

    @Test
    fun F24_player_focusClockRefreshesWhileArmed() {
        val active = fixtureTrack("f0", title = "Focus Song")
        val env = playerEnv(track = active, queue = emptyList())
        var clock = 10_000_000L
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                now = { clock },
            )
        }
        settle()
        compose.onNodeWithTag("player-focus-btn").performClick()
        settle()
        compose.onNodeWithTag("focus-option-25").performClick()
        settle()
        settle()
        compose.onNodeWithTag("focus-mode").assertExists()
        compose.onNodeWithTag("focus-clock").assertTextEquals("25:00")

        clock += 61_000L
        advance(1_000L)
        compose.onNodeWithTag("focus-clock").assertTextEquals("23:59")
        clock += 1_000L
        advance(1_000L)
        compose.onNodeWithTag("focus-clock").assertTextEquals("23:58")
    }

    @Test
    fun F24_player_sleepCountdownRefreshesPillAndSheetSubtitle() {
        val active = fixtureTrack("sleep", title = "Sleep Song")
        val env = playerEnv(track = active, isPlaying = true)
        var clock = 1_700_000_000_000L
        setPulseContent {
            PlayerScreen(
                env = env,
                memoryService = memoryService(),
                onDismiss = {},
                now = { clock },
            )
        }
        settle()
        compose.onNodeWithTag("player-queue-btn").performClick()
        settle()
        compose.onNodeWithTag("sleep-pill-btn").performClick()
        settle()
        compose.onNodeWithTag("sleep-option-30").performClick()
        settle()
        settle()
        compose.onNodeWithText("MUSIC STOPS IN 30 MIN \u00B7 FADES THE LAST 8S").assertExists()
        compose.onNodeWithText("SLEEP \u00B7 30M").assertExists()

        clock += 60_000L
        advance(5_000L)
        compose.onNodeWithText("MUSIC STOPS IN 29 MIN \u00B7 FADES THE LAST 8S").assertExists()
        compose.onNodeWithText("SLEEP \u00B7 29M").assertExists()
        compose.onNodeWithText("SLEEP \u00B7 30M").assertDoesNotExist()
        assertTrue(env.controller.commands.isEmpty())
    }
}
