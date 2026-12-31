package com.tsf.music

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.core.mindbeat.HistoricalArtist
import com.tsf.music.core.mindbeat.HistoricalDay
import com.tsf.music.core.mindbeat.HistoricalTrack
import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.SourceSurface
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Issues #90 / #95 — Stats must be reachable from the real app graph.
 *
 * The screen-level seams (`HomeScreen.onOpenStats`, `LibraryScreen.onOpenStats`)
 * were already wired and covered by `:feature:core` tests, but the shipped
 * `TsfApp` call sites never passed the callbacks, so both entry points fell
 * back to the default no-op. These tests compose the production
 * `TsfApp(runtime)` graph, click the real controls and require the Stats
 * screen to appear; direct-composable screen tests cannot catch this class of
 * integration defect.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class AppStatsNavigationWiringTest {

    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(ComposeHostRule()).around(compose)

    @Before
    fun setUp() {
        com.tsf.music.core.network.NetworkRuntime.fetchImpl =
            com.tsf.music.core.network.FetchFn { _, _, _ ->
                throw java.io.IOException("stats navigation offline lab")
            }
    }

    @After
    fun tearDown() {
        com.tsf.music.core.network.NetworkRuntime.fetchImpl = null
        TsfContainer.resetForTests()
    }

    private fun bootGatelessRuntime(): TsfContainer.Runtime {
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        runtime.kv.set(ONBOARDING_DONE_KEY, "1")
        kotlinx.coroutines.runBlocking {
            runtime.ledgerStore.setKV(ONBOARDING_DONE_LEDGER_KEY, "1")
        }
        runtime.store.markWhatsNewSeen()
        runtime.store.markWhatsNewDismissed()
        return runtime
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun homeAvatarOpensStatsFromTheRealAppGraph() {
        val runtime = bootGatelessRuntime()
        compose.setContent { PulseTheme { TsfApp(runtime) } }

        waitForTag("home-avatar")
        compose.onNodeWithTag("home-avatar").performClick()

        waitForTag("stats-taste")
        compose.onNodeWithTag("stats-back").assertExists()
    }

    @Test
    fun libraryYourSoundRowOpensStatsFromTheRealAppGraph() {
        val runtime = bootGatelessRuntime()
        // One crate keeps the zero-crate CTA out of this navigation lock.
        runtime.store.createPlaylist("One Crate")

        compose.setContent { PulseTheme { TsfApp(runtime) } }
        waitForTag("tab-library")
        compose.onNodeWithTag("tab-library").performClick()

        waitForTag("library-screen")
        waitForText("YOUR SOUND")
        compose.onNodeWithText("YOUR SOUND").performScrollTo()
        // performScrollTo parks the row against the bottom edge, underneath the
        // tab bar; scroll a little further so the real input tap lands on the row.
        compose.onNodeWithTag("library-screen").performTouchInput {
            swipeUp(startY = center.y, endY = center.y - 150f)
        }
        compose.waitForIdle()
        compose.onNodeWithText("YOUR SOUND").performClick()

        waitForTag("stats-taste")
        compose.onNodeWithTag("stats-back").assertExists()
    }

    @Test
    fun statsBackReturnsToThePreviousRoute() {
        val runtime = bootGatelessRuntime()
        compose.setContent { PulseTheme { TsfApp(runtime) } }

        waitForTag("home-avatar")
        compose.onNodeWithTag("home-avatar").performClick()
        waitForTag("stats-taste")
        compose.onNodeWithTag("stats-back").performClick()

        waitForTag("home-avatar")
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("stats-taste").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("home-avatar").assertExists()
    }

    @Test
    fun statsRendersLedgerTopSongsTimeMachineShareAndDecadeBrainGuard() {
        val runtime = bootGatelessRuntime()
        val now = runtime.now()
        val seeded = runBlocking { seedStatsData(runtime, now) }
        val shareHost = RecordingShareHost()
        compose.setContent { PulseTheme { TsfApp(runtime, shareHost = shareHost) } }

        waitForTag("home-avatar")
        compose.onNodeWithTag("home-avatar").performClick()
        waitForTag("stats-taste")
        waitForTag("stats-track-0")
        waitForTag("time-machine-card")

        // TOP SONGS come from the ledger listens actually seeded (30s rule).
        compose.onNodeWithText("TOP SONGS").assertExists()
        compose.onNodeWithTag("stats-track-title-0", useUnmergedTree = true)
            .assertTextEquals("TUM HI HO")
        compose.onNodeWithTag("stats-track-sub-0", useUnmergedTree = true)
            .assertTextEquals("ARIJIT SINGH · 3 STREAMS")
        compose.onNodeWithTag("stats-track-title-1", useUnmergedTree = true)
            .assertTextEquals("KESARIYA")
        compose.onNodeWithTag("stats-track-sub-1", useUnmergedTree = true)
            .assertTextEquals("ARIJIT SINGH · 2 STREAMS")
        compose.onNodeWithTag("stats-track-title-2", useUnmergedTree = true)
            .assertTextEquals("SHAPE OF YOU")
        compose.onNodeWithTag("stats-track-sub-2", useUnmergedTree = true)
            .assertTextEquals("ED SHEERAN · 1 STREAM")
        compose.onNodeWithTag("stats-track-8").assertExists()
        compose.onNodeWithTag("stats-track-9").assertDoesNotExist()
        compose.onNodeWithText("SHORT SKIP", useUnmergedTree = true).assertDoesNotExist()

        // Time Machine + Decade Radio come from the prior-year historical day.
        compose.onNodeWithTag("time-machine-title", useUnmergedTree = true)
            .assertTextEquals(seeded.timeMachineTitle)
        compose.onNodeWithTag("time-machine-sub", useUnmergedTree = true)
            .assertTextEquals("42 MIN · 7 STREAMS")
        compose.onNodeWithTag("time-machine-track-0", useUnmergedTree = true)
            .assertTextEquals("▸ CHANNA MEREYA — ARIJIT SINGH")
        compose.onNodeWithTag("time-machine-track-1", useUnmergedTree = true)
            .assertTextEquals("▸ GERUA — SHREYA GHOSHAL")
        compose.onNodeWithTag("decade-radio-btn").assertExists()
        compose.onNodeWithText(
            "PLAY THE SOUND OF ${seeded.timeMachineYear}",
            useUnmergedTree = true,
        ).assertExists()

        // Rewind share hands the complete wrapped text to the production share host.
        waitForTag("rewind-share-0")
        scrollStatsTo("rewind-share-0")
        compose.onNodeWithTag("rewind-share-0").performClick()
        compose.waitUntil(5_000) {
            shareHost.texts.any { it.contains("MY MONTH IN MUSIC · TSF REWIND") }
        }
        val rewindShare = shareHost.texts.first { it.contains("MY MONTH IN MUSIC · TSF REWIND") }
        assertTrue(rewindShare.uppercase().contains("ON REPEAT: TUM HI HO"))
        assertTrue(rewindShare.uppercase().contains("12 STREAMS · 12 MIN"))

        // Radar share reaches the same host with the complete radar payload.
        waitForTag("stats-radar-share")
        scrollStatsTo("stats-radar-share")
        compose.onNodeWithTag("stats-radar-share").performClick()
        compose.waitUntil(5_000) {
            shareHost.texts.any { it.contains("MY TASTE RADAR — TSF MUSIC") }
        }
        val radarShare = shareHost.texts.first { it.contains("MY TASTE RADAR — TSF MUSIC") }
        assertTrue(radarShare.contains("Energy "))
        assertTrue(radarShare.contains("Eras "))

        // Decade Radio honors the fresh kill switch and never navigates to playback.
        runtime.brainDisabled = true
        scrollStatsTo("decade-radio-btn")
        compose.onNodeWithTag("decade-radio-btn").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(
                "THE BRAIN IS SWITCHED OFF — DECADE RADIO NEEDS IT ON",
                useUnmergedTree = true,
            ).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("stats-taste").assertExists()
        compose.onNodeWithTag("stats-back").assertExists()
    }

    @Test
    fun decadeRadioReportsUnresolvedWhenPlaybackResolvesZeroRows() {
        val undecipherable = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        val body = """{"results":[{"id":"decade1","title":"Decade Song","image":"https://cdn/150x150.jpg","encrypted_media_url":"$undecipherable","duration":"200","more_info":{"artistMap":{"primary_artists":[{"name":"Decade Artist","id":"artist-decade1"}]},"release_date":"1994-01-01"}}]}"""
        com.tsf.music.core.network.NetworkRuntime.fetchImpl =
            com.tsf.music.core.network.FetchFn { url, _, _ ->
                val idx = url.indexOf('?')
                val params = if (idx < 0) emptyMap<String, String>() else url.substring(idx + 1)
                    .split('&')
                    .filter { it.isNotEmpty() }
                    .associate {
                        val eq = it.indexOf('=')
                        val k = if (eq < 0) it else it.substring(0, eq)
                        val v = if (eq < 0) "" else it.substring(eq + 1)
                        java.net.URLDecoder.decode(k, "UTF-8") to
                            java.net.URLDecoder.decode(v, "UTF-8")
                    }
                if (params["__call"] == "search.getResults") {
                    com.tsf.music.core.network.FetchResponse(200, body)
                } else {
                    com.tsf.music.core.network.FetchResponse(200, "{}")
                }
            }

        val runtime = bootGatelessRuntime()
        runBlocking { seedStatsData(runtime, runtime.now()) }
        compose.setContent { PulseTheme { TsfApp(runtime) } }

        waitForTag("home-avatar")
        compose.onNodeWithTag("home-avatar").performClick()
        waitForTag("stats-taste")
        waitForTag("time-machine-card")
        scrollStatsTo("decade-radio-btn")
        compose.onNodeWithTag("decade-radio-btn").performClick()

        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(
                "COULD NOT START PLAYBACK — THE DECADE DID NOT RESOLVE",
                useUnmergedTree = true,
            ).fetchSemanticsNodes().isNotEmpty()
        }
        org.junit.Assert.assertEquals(
            emptyList<String>(),
            runtime.audio.controller.ui.value.queue.map { it.id },
        )
    }

    private fun scrollStatsTo(tag: String) {
        val screen = compose.onNodeWithTag("stats-scroll")
        screen.performScrollToNode(hasTestTag(tag))
        // performScrollToNode parks the control against the bottom edge, under
        // the mini-player/tab-bar overlay; scroll it clear so the real tap lands.
        screen.performTouchInput {
            swipeUp(startY = center.y, endY = center.y - 120f)
        }
        compose.waitForIdle()
    }

    private data class SeededStats(
        val timeMachineYear: Int,
        val timeMachineTitle: String,
    )

    private fun listenRecord(
        id: String,
        title: String,
        artist: String,
        startedTs: Long,
        listenedMs: Double,
    ): ListenRecord = ListenRecord(
        trackId = id,
        artistId = "artist-$id",
        artist = artist,
        title = title,
        energy = 0.7,
        valence = 0.6,
        sessionId = "stats-seed-session",
        surface = SourceSurface.USER_QUEUE,
        startedTs = startedTs,
        listenedMs = listenedMs,
        durationMs = 200_000.0,
        completionRatio = 0.3,
        grade = ListenGrade.COMPLETED,
        wasRecommended = false,
        explorationSlot = false,
    )

    private suspend fun seedStatsData(runtime: TsfContainer.Runtime, now: Long): SeededStats {
        val base = now - 3_600_000L
        var startedTs = base
        fun nextTs(): Long {
            startedTs += 1_000L
            return startedTs
        }
        val listens = buildList {
            repeat(3) { add(listenRecord("ledger-1", "Tum Hi Ho", "Arijit Singh", nextTs(), 60_000.0)) }
            repeat(2) { add(listenRecord("ledger-2", "Kesariya", "Arijit Singh", nextTs(), 60_000.0)) }
            add(listenRecord("ledger-3", "Shape of You", "Ed Sheeran", nextTs(), 60_000.0))
            add(listenRecord("ledger-4", "Believer", "Imagine Dragons", nextTs(), 60_000.0))
            add(listenRecord("ledger-5", "Blinding Lights", "The Weeknd", nextTs(), 60_000.0))
            add(listenRecord("ledger-6", "Levitating", "Dua Lipa", nextTs(), 60_000.0))
            add(listenRecord("ledger-7", "Peaches", "Justin Bieber", nextTs(), 60_000.0))
            add(listenRecord("ledger-8", "Stay", "The Kid LAROI", nextTs(), 60_000.0))
            add(listenRecord("ledger-9", "Heat Waves", "Glass Animals", nextTs(), 60_000.0))
            add(listenRecord("short-skip", "Short Skip", "Nobody", nextTs(), 10_000.0))
        }
        listens.forEach { runtime.ledgerStore.appendListen(it) }

        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.YEAR, -1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val dayStartTs = cal.timeInMillis
        val year = cal.get(Calendar.YEAR)
        val monthDay = SimpleDateFormat("MMMM d", Locale.US).format(Date(dayStartTs))
        runtime.ledgerStore.upsertHistoricalDay(
            HistoricalDay(
                dayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(dayStartTs)),
                dayStartTs = dayStartTs,
                minutes = 42.0,
                streams = 7,
                topTracks = listOf(
                    HistoricalTrack("hist-1", "Channa Mereya", "Arijit Singh", 4),
                    HistoricalTrack("hist-2", "Gerua", "Shreya Ghoshal", 2),
                    HistoricalTrack("hist-3", "Kabira", "Tochi Raina", 1),
                ),
                topArtists = listOf(HistoricalArtist("Arijit Singh", 4)),
            ),
        )
        return SeededStats(
            timeMachineYear = year,
            timeMachineTitle = "$year · ${monthDay.uppercase(Locale.US)}",
        )
    }
}
