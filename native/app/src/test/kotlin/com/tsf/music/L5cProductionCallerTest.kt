package com.tsf.music

import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.mindbeat.feedSongQueries
import com.tsf.music.core.model.Track
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * Issue #9's last two production callers, locked end-to-end:
 * `feedSongQueries` feeds the home `EndlessFeedPager` ladder and
 * `focusPicks` flows through `AppPlaybackEnv.focusQueue` — the same seam
 * `PlayerScreen.armFocus` drives on the real graph.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class L5cProductionCallerTest {

    private val appDir = File(System.getProperty("tsf.app.dir") ?: ".")
    private val repoRoot = appDir.parentFile?.parentFile ?: File(".")

    private fun read(relative: String): String = File(repoRoot, relative).readText()

    @Test
    fun feedSongQueriesFeedTheHomePagerLadder() {
        // Production wiring: the home pager's FeedOptions carries the
        // mindbeat ladder over the live profile + session (C45), with the
        // shipped default ladder as the honest fallback.
        val sources = read("native/app/src/main/kotlin/com/tsf/music/AppSources.kt")
        assertTrue(
            "AppHomeSource must feed feedSongQueries into the EndlessFeedPager ladder",
            sources.contains("feedSongQueries(") &&
                sources.contains("songQueries = com.tsf.music.core.mindbeat.feedSongQueries("),
        )

        // Behavior through the production inputs: genre affinities produce a
        // personalized ladder; the kill switch empties it.
        val profile: TasteProfile = emptyProfile(1_700_000_000_000L).let { base ->
            base.copy(genres = linkedMapOf("ghazal" to AffinityEntry(1.4, 100L, 12)))
        }
        val session = com.tsf.music.core.mindbeat.SessionBrain(1_700_000_000_000L)
        val queries = feedSongQueries(profile, session.state, disabled = false)
        assertTrue("a warm ghazal profile must drive a ghazal feed ladder", queries.any { it.contains("ghazal") })
        assertTrue(
            "the kill switch must empty the ladder (default ladder falls back)",
            feedSongQueries(profile, session.state, disabled = true).isEmpty(),
        )
    }

    @Test
    fun focusPicksFlowThroughTheRealGraph() {
        com.tsf.music.core.network.NetworkRuntime.fetchImpl =
            com.tsf.music.core.network.FetchFn { _, _, _ -> throw java.io.IOException("l5c offline lab") }
        try {
            val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
            val seed = Track(
                id = "seed", title = "Seed Song", artist = "Seed Artist", artwork = "",
                duration = 200.0, source = com.tsf.music.core.model.TrackSource.SAAVN,
            )
            // Through the production path: the env seam PlayerScreen.armFocus
            // drives, over the real catalog + live profile. Offline the pool
            // is honestly empty (never fabricated).
            val picks = runBlocking { runtime.playback.focusQueue(seed) }
            assertTrue(picks.isEmpty())

            // The kill-switch path short-circuits before any catalog call.
            runtime.brainDisabled = true
            val gated = runBlocking { runtime.playback.focusQueue(seed) }
            assertTrue(gated.isEmpty())
        } finally {
            TsfContainer.resetForTests()
            com.tsf.music.core.network.NetworkRuntime.fetchImpl = null
        }

        // Source locks for the three seam pieces.
        val contracts = read(
            "native/feature/core/src/main/kotlin/com/tsf/music/feature/core/contracts/PulseContracts.kt",
        )
        assertTrue(contracts.contains("suspend fun focusQueue(seed: Track?): List<Track>"))
        val playerScreen = read(
            "native/feature/core/src/main/kotlin/com/tsf/music/feature/core/screens/PlayerScreen.kt",
        )
        assertTrue(
            "armFocus must source the focus session from the env seam",
            playerScreen.contains("env.focusQueue(active)"),
        )
        val env = read("native/app/src/main/kotlin/com/tsf/music/AppPlaybackEnv.kt")
        assertTrue(
            "AppPlaybackEnv must back focusQueue with the real mindbeat focusPicks",
            env.contains("focusPicks("),
        )
    }
}
