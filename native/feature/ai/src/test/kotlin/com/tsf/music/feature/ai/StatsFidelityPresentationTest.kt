package com.tsf.music.feature.ai

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Dp
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.core.mindbeat.HistoricalDay
import com.tsf.music.core.mindbeat.HistoricalTrack
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import java.util.Calendar
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private fun fidelityTs(year: Int, monthZeroBased: Int, day: Int): Long =
    Calendar.getInstance().apply {
        clear()
        set(year, monthZeroBased, day, 12, 0, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

private fun fidelityTrack(id: String, title: String, artist: String): Track = Track(
    id = id,
    title = title,
    artist = artist,
    artwork = "",
    duration = 180.0,
    source = TrackSource.SAAVN,
)

private fun fidelitySummary(): WrappedSummary = WrappedSummary(
    rangeDays = 30,
    streams = 1234,
    minutes = 90,
    topArtist = ArtistPlay("Arijit Singh", 12),
    topTrack = TrackPlay("Kesariya", "Arijit Singh", 8),
    midnight = TrackPlay("Channa Mereya", "Arijit Singh", 3),
    aura = WrappedAura(AuraLabel.GOLDEN_HOUR, 0.62, 0.48),
    streakDays = 4,
    streakEndTs = fidelityTs(2026, Calendar.JUNE, 15),
    topArtists = listOf(ArtistPlay("Arijit Singh", 12)),
    topTracks = listOf(TrackPlay("Kesariya", "Arijit Singh", 8)),
)

private fun fidelityDay(): HistoricalDay {
    val ts = fidelityTs(2025, Calendar.JUNE, 15)
    return HistoricalDay(
        dayKey = "2025-06-15",
        dayStartTs = ts,
        minutes = 30.6,
        streams = 1,
        topTracks = listOf(
            HistoricalTrack("t1", "Channa Mereya", "Arijit Singh", 5),
            HistoricalTrack("t2", "Kesariya", "Arijit Singh", 4),
            HistoricalTrack("t3", "Apna Bana Le", "Arijit Singh", 3),
            HistoricalTrack("t4", "Fourth Song", "Someone", 1),
        ),
        topArtists = emptyList(),
    )
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h2400dp")
class StatsFidelityPresentationTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Composable
    private fun screen(
        audit: StatsAudit? = StatsAudit(10, 10, 10, 2, 0.1, 1),
        rewind: RewindView = RewindView(RewindState.EMPTY),
        radar: RadarAxes? = null,
        topArtists: List<ArtistPlay> = emptyList(),
        onOpenTaste: () -> Unit = {},
        onShareRadar: (String) -> Unit = {},
        onShareRadarAsync: suspend (String) -> Unit = { onShareRadar(it) },
        onDecadeRadio: () -> Unit = {},
        byHour: List<Int>? = null,
        sessions: List<com.tsf.music.core.mindbeat.SessionSnapshot> = emptyList(),
        resumeBusyId: String? = null,
        onResumeSessionById: (String) -> Unit = {},
        decadeBusy: Boolean = false,
        topTracks: List<StatsTopTrack> = emptyList(),
        onPlayTopTracks: (List<Track>, Int) -> Unit = { _, _ -> },
        onShareRewind: (String) -> Unit = {},
        onShareRewindAsync: suspend (String) -> Unit = { onShareRewind(it) },
        timeMachine: HistoricalDay? = null,
        timeMachineLoading: Boolean = false,
        onBack: () -> Unit = {},
        resolveArtistPhoto: suspend (String) -> String = { "" },
    ) {
        StatsScreen(
            audit = audit,
            rewind = rewind,
            radar = radar,
            topArtists = topArtists,
            onOpenTaste = onOpenTaste,
            onShareRadar = onShareRadar,
            onShareRadarAsync = onShareRadarAsync,
            onDecadeRadio = onDecadeRadio,
            byHour = byHour,
            sessions = sessions,
            resumeBusyId = resumeBusyId,
            onResumeSessionById = onResumeSessionById,
            decadeBusy = decadeBusy,
            topTracks = topTracks,
            onPlayTopTracks = onPlayTopTracks,
            onShareRewind = onShareRewind,
            onShareRewindAsync = onShareRewindAsync,
            timeMachine = timeMachine,
            timeMachineLoading = timeMachineLoading,
            onBack = onBack,
            resolveArtistPhoto = resolveArtistPhoto,
        )
    }

    @Test
    fun topArtistRowsResolveLivePhotosForFirstEightAndFallBackHonestly() {
        val calls = mutableListOf<String>()
        val renders = mutableListOf<String>()
        val loader = object : AiImageLoader {
            @Composable
            override fun Render(uri: String, seed: String, size: Dp, modifier: Modifier) {
                renders += "$uri|$seed|${size.value}"
                Box(modifier.testTag("stats-photo"))
            }
        }
        val artists = (1..9).map { ArtistPlay("Artist $it", 10 - it) }
        compose.setContent {
            PulseTheme {
                ProvideAiImageLoader(loader) {
                    screen(
                        topArtists = artists,
                        resolveArtistPhoto = { name ->
                            calls += name
                            when (name) {
                                "Artist 1" -> "https://cdn/artist-1.jpg"
                                "Artist 2" -> throw IllegalStateException("offline")
                                "Artist 3" -> "   "
                                else -> ""
                            }
                        },
                    )
                }
            }
        }
        compose.waitForIdle()

        assertEquals("TS resolves photos for top 8 artists only", (1..8).map { "Artist $it" }.toSet(), calls.toSet())
        assertEquals(8, calls.size)
        assertEquals(
            listOf("https://cdn/artist-1.jpg|Artist 1|44.0"),
            renders,
        )
        compose.onAllNodesWithTag("stats-photo", useUnmergedTree = true).assertCountEquals(1)
        // Lookup failure and blank results keep the initials stamp, never a crash.
        compose.onNodeWithText("A2").assertExists()
        compose.onNodeWithText("A3").assertExists()
        compose.onNodeWithTag("stats-artist-artwork-2").assertExists()
        // TS maps the whole topArtists list; only the photo lookup is capped at 8.
        compose.onNodeWithTag("stats-artist-8").assertExists()
        compose.onNodeWithTag("stats-artist-name-8").assertTextEquals("ARTIST 9")
    }

    @Test
    fun topSongRowsRenderTrackArtworkThroughTheImageLoader() {
        val renders = mutableListOf<String>()
        val loader = object : AiImageLoader {
            @Composable
            override fun Render(uri: String, seed: String, size: Dp, modifier: Modifier) {
                renders += "$uri|$seed|${size.value}"
                Box(modifier.testTag("stats-photo"))
            }
        }
        val withArt = fidelityTrack("t1", "Kesariya", "Arijit Singh").copy(artwork = "https://cdn/t1.jpg")
        val hatchOnly = fidelityTrack("t2", "Apna Bana Le", "Arijit Singh")
        compose.setContent {
            PulseTheme {
                ProvideAiImageLoader(loader) {
                    screen(
                        topTracks = listOf(
                            StatsTopTrack(withArt, 9),
                            StatsTopTrack(hatchOnly, 4),
                        ),
                    )
                }
            }
        }
        compose.waitForIdle()

        assertEquals(listOf("https://cdn/t1.jpg|t1|44.0"), renders)
        compose.onAllNodesWithTag("stats-photo", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithTag("stats-track-artwork-1", useUnmergedTree = true).assertExists()
    }

    @Test
    fun listeningClockSitsAfterTopArtistsAndBeforeTopSongs() {
        val byHour = IntArray(24).also { it[2] = 3; it[12] = 8 }.toList()
        compose.setContent {
            PulseTheme {
                screen(
                    byHour = byHour,
                    topArtists = listOf(ArtistPlay("Arijit Singh", 12)),
                    topTracks = listOf(
                        StatsTopTrack(fidelityTrack("t1", "Kesariya", "Arijit Singh"), 9),
                    ),
                )
            }
        }
        val artistTop = compose.onNodeWithTag("stats-artist-0").getUnclippedBoundsInRoot().top
        val clockTop = compose.onNodeWithTag("stats-clock").getUnclippedBoundsInRoot().top
        val songsTop = compose.onNodeWithTag("stats-track-0").getUnclippedBoundsInRoot().top
        assertTrue("TS order: Top artists before the listening clock", clockTop > artistTop)
        assertTrue("TS order: listening clock before Top songs", songsTop > clockTop)
    }

    @Test
    fun radarRendersSixAxisGeometryLabelsAndSharesDeterministicText() {
        val axes = RadarAxes(0.7, 0.6, 0.4, 0.3, 0.5, 0.2)
        val shared = mutableListOf<String>()
        compose.setContent {
            PulseTheme { screen(radar = axes, onShareRadar = { shared += it }) }
        }

        compose.onNodeWithTag("stats-radar").assertExists()
        compose.onNodeWithTag("taste-radar").assertExists()
        for (i in 0 until 6) {
            compose.onNodeWithTag("taste-radar-spoke-$i").assertExists()
            compose.onNodeWithTag("taste-radar-frame-$i").assertExists()
            compose.onNodeWithTag("taste-radar-data-$i").assertExists()
            compose.onNodeWithTag("taste-radar-dot-$i").assertExists()
            compose.onNodeWithTag("taste-radar-label-$i").assertExists()
        }
        for (label in listOf("ENERGY", "VIBE", "RANGE", "FINDS", "LOYALTY", "ERAS")) {
            compose.onNodeWithText(label).assertExists()
        }
        compose.onNodeWithText(STATS_RADAR_FOOT.format(10), ignoreCase = true).assertExists()
        compose.onNodeWithTag("stats-radar-share").performScrollTo().performClick()
        assertEquals(listOf(radarShareText(axes)), shared)
    }

    @Test
    fun radarShareShowsSharingAndLocksUntilCallbackCompletes() {
        val axes = RadarAxes(0.7, 0.6, 0.4, 0.3, 0.5, 0.2)
        val gate = CompletableDeferred<Unit>()
        val shared = mutableListOf<String>()
        compose.setContent {
            PulseTheme {
                screen(
                    radar = axes,
                    onShareRadarAsync = { text ->
                        gate.await()
                        shared += text
                    },
                )
            }
        }

        compose.onNodeWithTag("stats-radar-share").performScrollTo().performClick()
        compose.onNodeWithText("SHARING…").assertExists()
        compose.onNodeWithTag("stats-radar-share").assertIsNotEnabled()
        compose.onNodeWithTag("stats-radar-share").performClick()
        assertEquals(emptyList<String>(), shared)
        compose.runOnIdle { gate.complete(Unit) }
        compose.waitForIdle()
        compose.onNodeWithText("SHARE").assertExists()
        compose.onNodeWithTag("stats-radar-share").assertIsEnabled()
        assertEquals(listOf(radarShareText(axes)), shared)
    }

    @Test
    fun radarUnavailableAndColdRenderHonestCaptionsWithNoFakeChart() {
        compose.setContent { PulseTheme { screen(radar = null) } }
        compose.onNodeWithText(STATS_RADAR_UNAVAILABLE, ignoreCase = true).assertExists()
        assertEquals(0, compose.onAllNodesWithTag("taste-radar").fetchSemanticsNodes().size)
    }

    @Test
    fun radarAllZeroDoesNotDrawShape() {
        compose.setContent { PulseTheme { screen(radar = RadarAxes(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)) } }
        compose.onNodeWithText(STATS_RADAR_COLD, ignoreCase = true).assertExists()
        assertEquals(0, compose.onAllNodesWithTag("taste-radar").fetchSemanticsNodes().size)
    }

    @Test
    fun rewindSummaryDrawsFiveTruthfulCardsAndSharesTheSummaryText() {
        val summary = fidelitySummary()
        val shares = mutableListOf<String>()
        compose.setContent {
            PulseTheme {
                screen(
                    rewind = RewindView(RewindState.SUMMARY, summary),
                    onShareRewind = { shares += it },
                )
            }
        }

        compose.onNodeWithTag("stats-rewind").assertExists()
        for (i in 0 until 5) compose.onNodeWithTag("rewind-card-$i").assertExists()
        compose.onNodeWithTag("rewind-kicker-0").assertTextEquals("THE HEADLINER")
        compose.onNodeWithTag("rewind-title-0").assertTextEquals("ARIJIT SINGH")
        compose.onNodeWithTag("rewind-sub-0").assertTextEquals("12 STREAMS THIS MONTH")
        compose.onNodeWithTag("rewind-kicker-4").assertTextEquals("THE LEDGER")
        compose.onNodeWithTag("rewind-title-4").assertTextEquals("1,234 STREAMS")
        compose.onNodeWithTag("rewind-share-2").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("rewind-share-4").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf(wrappedShareText(summary), wrappedShareText(summary)), shares)
    }

    @Test
    fun rewindShareGuardPreventsStackedSheetsUntilTheHandoffCompletes() {
        val summary = fidelitySummary()
        val gate = CompletableDeferred<Unit>()
        val shares = mutableListOf<String>()
        compose.setContent {
            PulseTheme {
                screen(
                    rewind = RewindView(RewindState.SUMMARY, summary),
                    onShareRewindAsync = { text ->
                        gate.await()
                        shares += text
                    },
                )
            }
        }

        compose.onNodeWithTag("rewind-share-2").performScrollTo().performClick()
        compose.waitForIdle()
        // A second card's SHARE is a no-op while the first handoff is still open
        // (TS `busy.current` ref guards all five cards, not one per card).
        compose.onNodeWithTag("rewind-share-4").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(emptyList<String>(), shares)
        compose.runOnIdle { gate.complete(Unit) }
        compose.waitForIdle()
        assertEquals(listOf(wrappedShareText(summary)), shares)
        compose.onNodeWithTag("rewind-share-1").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf(wrappedShareText(summary), wrappedShareText(summary)), shares)
    }

    @Test
    fun rewindEmptyAndUnavailableStayDistinct() {
        compose.setContent {
            PulseTheme {
                screen(rewind = RewindView(RewindState.EMPTY))
            }
        }
        compose.onNodeWithTag("stats-rewind").assertExists()
        compose.onNodeWithText("NOT ENOUGH LISTENING YET", ignoreCase = true).assertExists()
        compose.onNodeWithText(
            "PLAY 10+ SONGS PAST THE 30-SECOND MARK AND THE REWIND WRITES ITSELF — LOCALLY, NEVER ON A SERVER",
            ignoreCase = true,
        ).assertExists()
    }

    @Test
    fun rewindUnavailableCopyIsNotTheEmptyState() {
        compose.setContent {
            PulseTheme {
                screen(rewind = RewindView(RewindState.UNAVAILABLE))
            }
        }
        compose.onNodeWithText("CAN'T READ THE LEDGER", ignoreCase = true).assertExists()
        compose.onNodeWithText(
            "YOUR REWIND IS SAFE ON THIS DEVICE — REOPEN YOUR SOUND TO TRY AGAIN",
            ignoreCase = true,
        ).assertExists()
    }

    @Test
    fun auditBoxFormatsMinutesAndRoundsSkipRate() {
        compose.setContent {
            PulseTheme {
                screen(
                    audit = StatsAudit(minutes = 90, streams = 10, songs = 10, streakDays = 4, skipRate = 0.195, sessions = 2),
                )
            }
        }
        compose.onNodeWithText("1h 30m").assertExists()
        compose.onNodeWithText("4-DAY STREAK · 20% SKIP RATE · 2 SESSIONS").assertExists()
    }

    @Test
    fun topArtistsShowRankInitialsPlaysAndOnlyOneTrophy() {
        compose.setContent {
            PulseTheme {
                screen(
                    topArtists = listOf(
                        ArtistPlay("Arijit Singh", 12),
                        ArtistPlay("Pritam", 1),
                    ),
                )
            }
        }
        compose.onNodeWithTag("stats-artist-0").assertExists()
        compose.onNodeWithTag("stats-artist-rank-0").assertTextEquals("01")
        compose.onNodeWithTag("stats-artist-artwork-0").assertExists()
        compose.onNodeWithText("AS").assertExists()
        compose.onNodeWithText("ARIJIT SINGH").assertExists()
        compose.onNodeWithText("12 STREAMS").assertExists()
        compose.onNodeWithTag("stats-artist-trophy-0").assertExists()
        compose.onNodeWithTag("stats-artist-trophy-1").assertDoesNotExist()
        compose.onNodeWithTag("stats-artist-rank-1").assertTextEquals("02")
        compose.onNodeWithText("1 STREAM").assertExists()
    }

    @Test
    fun topArtistsEmptyCopyAndTopSongsAbsentWhenEmpty() {
        compose.setContent { PulseTheme { screen(topArtists = emptyList(), topTracks = emptyList()) } }
        compose.onNodeWithTag("stats-empty-artists").assertExists()
        compose.onNodeWithText("PLAY SOME MUSIC TO BUILD YOUR TASTE PROFILE", ignoreCase = true).assertExists()
        compose.onNodeWithTag("stats-artist-0").assertDoesNotExist()
        compose.onNodeWithTag("stats-track-0").assertDoesNotExist()
    }

    @Test
    fun topSongsRenderAndPlayFullQueueAtIndex() {
        val t1 = fidelityTrack("t1", "Kesariya", "Arijit Singh")
        val t2 = fidelityTrack("t2", "Channa Mereya", "Arijit Singh")
        val plays = mutableListOf<Pair<List<Track>, Int>>()
        compose.setContent {
            PulseTheme {
                screen(
                    topTracks = listOf(StatsTopTrack(t1, 9), StatsTopTrack(t2, 1)),
                    onPlayTopTracks = { list, index -> plays += list to index },
                )
            }
        }
        compose.onNodeWithTag("stats-track-0").assertExists()
        compose.onNodeWithTag("stats-track-rank-0", useUnmergedTree = true).assertTextEquals("01")
        compose.onNodeWithText("KESARIYA").assertExists()
        compose.onNodeWithText("ARIJIT SINGH · 9 STREAMS").assertExists()
        compose.onNodeWithTag("stats-track-1").performScrollTo().performClick()
        assertEquals(listOf(listOf(t1, t2) to 1), plays)
    }

    @Test
    fun timeMachineShowsDayMinutesTopThreeTracksAndDecadeButton() {
        val clicks = mutableListOf<String>()
        compose.setContent {
            PulseTheme {
                screen(
                    timeMachine = fidelityDay(),
                    onDecadeRadio = { clicks += "decade" },
                )
            }
        }
        compose.onNodeWithTag("time-machine-card").assertExists()
        compose.onNodeWithText("2025 · JUNE 15", ignoreCase = true).assertExists()
        compose.onNodeWithText("31 MIN · 1 STREAM", ignoreCase = true).assertExists()
        for (i in 0 until 3) compose.onNodeWithTag("time-machine-track-$i").assertExists()
        compose.onNodeWithTag("time-machine-track-3").assertDoesNotExist()
        compose.onNodeWithTag("decade-radio-btn").performScrollTo().performClick()
        assertEquals(listOf("decade"), clicks)
    }

    @Test
    fun timeMachineBusyLocksDecadeButtonAndShowsDialing() {
        val clicks = mutableListOf<String>()
        compose.setContent {
            PulseTheme {
                screen(
                    timeMachine = fidelityDay(),
                    decadeBusy = true,
                    onDecadeRadio = { clicks += "decade" },
                )
            }
        }
        compose.onNodeWithText("DIALING THE DECADE…", ignoreCase = true).assertExists()
        compose.onNodeWithTag("decade-radio-btn").performScrollTo().performClick()
        assertEquals(emptyList<String>(), clicks)
    }

    @Test
    fun timeMachineHonestEmptyAndLoadingStates() {
        compose.setContent { PulseTheme { screen(timeMachine = null) } }
        compose.onNodeWithTag("time-machine-card").assertExists()
        compose.onNodeWithTag("time-machine-empty").assertExists()
        compose.onNodeWithTag("decade-radio-btn").assertDoesNotExist()
        compose.onNodeWithTag("stats-decade").assertDoesNotExist()
        compose.onNodeWithText(
            "NOT ENOUGH HISTORY YET — THIS CARD FILLS AS THE DAYS STACK UP",
            ignoreCase = true,
        ).assertExists()
    }

    @Test
    fun timeMachineLoadingHidesTheCard() {
        compose.setContent { PulseTheme { screen(timeMachineLoading = true) } }
        compose.onNodeWithTag("time-machine-card").assertDoesNotExist()
    }
}
