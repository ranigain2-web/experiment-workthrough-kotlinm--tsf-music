package com.tsf.music

import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.trackArmKey
import com.tsf.music.core.model.EventType
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.FetchResponse
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.feature.core.contracts.PulseRadioOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * Production MINDBEAT surface wiring (#81/#82):
 * - both production SurfaceCtx builders carry bandit arms + onExposure;
 * - hard vetoed arms exclude their track on real radio/shuffle calls;
 * - REC_EXPOSURE rows are persisted through the real EventLedger;
 * - the 7-day listen window reaches radio/shuffle for cross-session dedup.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class AppMindbeatSurfaceWiringTest {

    // DES-ECB("38346591") of https://cdn.example.com/song_96.mp4
    private val encryptedUrl = "ID2ieOjCrwdZ1xQ7dJUnHIRTnJ7wtrF84nWBwalU1hKD8xWi/2ivew=="

    // Catalog rows eligible for radio/shuffle after veto + 7-day dedupe.
    private val eligibleIds = setOf(
        "saavn-allowed1",
        "saavn-charlie1",
        "saavn-delta1",
        "saavn-echo1",
    )

    private fun row(id: String, title: String, artist: String): String =
        """{"id":"$id","title":"$title","image":"https://cdn/150x150.jpg",""" +
            """"encrypted_media_url":"$encryptedUrl","duration":"200",""" +
            """"more_info":{"artistMap":{"primary_artists":[{"name":"$artist","id":"artist-$id"}]}}}"""

    private fun catalogBody(): String = """
        {"results":[
            ${row("veto1", "Veto Song", "Artist A")},
            ${row("old1", "Old Song", "Artist A")},
            ${row("allowed1", "Allowed Song", "Artist A")},
            ${row("charlie1", "Charlie Song", "Artist B")},
            ${row("delta1", "Delta Song", "Artist C")},
            ${row("echo1", "Echo Song", "Artist D")}
        ]}
    """.trimIndent()

    @Before
    fun setUp() {
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ -> FetchResponse(200, catalogBody()) }
    }

    @After
    fun tearDown() {
        TsfContainer.resetForTests()
        NetworkRuntime.fetchImpl = null
    }

    private fun boot(): TsfContainer.Runtime {
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        runBlocking { runtime.warmUp() }
        return runtime
    }

    private fun seedTrack(id: String, artist: String = "Artist A", title: String = "Seed"): Track =
        Track(
            id = id,
            title = title,
            artist = artist,
            artwork = "https://art/$id.jpg",
            duration = 200.0,
            source = TrackSource.SAAVN,
            artistId = "artist-seed",
            saavnId = id,
            streamUrl = "https://stream/$id/audio.mp4",
        )

    private suspend fun seedOldListen(runtime: TsfContainer.Runtime, trackId: String, now: Long) {
        // 3 days ago: outside the <24h radio exclusion, inside the 7d blocklist.
        runtime.ledgerStore.appendListen(
            ListenRecord(
                trackId = trackId,
                artistId = "artist-old",
                artist = "Artist A",
                title = "Old Song",
                energy = 0.5,
                valence = 0.5,
                sessionId = "session-old",
                surface = SourceSurface.RADIO,
                startedTs = now - 3L * 86_400_000L,
                listenedMs = 200_000.0,
                durationMs = 200_000.0,
                completionRatio = 1.0,
                grade = ListenGrade.COMPLETED,
                wasRecommended = false,
                explorationSlot = false,
            ),
        )
    }

    private suspend fun awaitUntil(timeoutMs: Long = 5_000L, condition: suspend () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(20L)
        }
    }

    @Test
    fun productionSurfaceCtxCarriesBanditArmsExposuresAndSevenDayListens() = runBlocking {
        val runtime = boot()
        val now = System.currentTimeMillis()
        seedOldListen(runtime, "saavn-old1", now)
        // A hard-vetoed track arm: >75% reject rate with >=3 net evidence.
        runtime.bandit.bumpExternal(trackArmKey("saavn-veto1"), 0.0, 20.0)

        val ctx = runtime.surfaceCtx()
        assertNotNull("production SurfaceCtx must carry bandit arms", ctx.banditArms)
        assertNotNull("production SurfaceCtx must carry onExposure", ctx.onExposure)
        assertTrue(ctx.banditArms!!.containsKey(trackArmKey("saavn-veto1")))

        // Both production bridge providers use the real context builder.
        val radioSeed = seedTrack("seed-radio", "Seed Singer")
        val radioPicks = runtime.audio.bridge.radio(radioSeed, 12)
        val radioIds = radioPicks.map { it.id }
        assertEquals(
            "radio must serve the eligible pool only: $radioIds",
            eligibleIds,
            radioIds.toSet(),
        )
        assertEquals("radio must not duplicate picks: $radioIds", radioIds.size, radioIds.toSet().size)
        assertFalse("radio must exclude vetoed arm", "saavn-veto1" in radioIds)
        assertFalse("radio must exclude 7d listen", "saavn-old1" in radioIds)

        awaitUntil {
            runtime.ledgerStore.getEvents().any {
                it.type == EventType.REC_EXPOSURE &&
                    it.trackId in radioIds &&
                    it.surface == SourceSurface.RADIO
            }
        }

        val shufflePicks = runtime.audio.bridge.shuffleRecs(
            listOf(seedTrack("seed-a", "Seed Singer"), seedTrack("seed-b", "Other Singer")),
            null,
        )
        val shuffleIds = shufflePicks.map { it.id }
        assertEquals("small queue plan must serve one shuffle pick: $shuffleIds", 1, shuffleIds.size)
        assertTrue(
            "shuffle must serve an eligible candidate only: $shuffleIds",
            shuffleIds.all { it in eligibleIds },
        )
        assertFalse("shuffle must exclude vetoed arm", "saavn-veto1" in shuffleIds)
        assertFalse("shuffle must exclude 7d listen", "saavn-old1" in shuffleIds)

        awaitUntil {
            runtime.ledgerStore.getEvents().any {
                it.type == EventType.REC_EXPOSURE &&
                    it.trackId in shuffleIds &&
                    it.surface == SourceSurface.SMART_SHUFFLE
            }
        }
    }

    @Test
    fun shuffleEligibilityHoldsAcrossExplorationProfileSeeds() = runBlocking {
        val runtime = boot()
        val now = System.currentTimeMillis()
        seedOldListen(runtime, "saavn-old1", now)
        runtime.bandit.bumpExternal(trackArmKey("saavn-veto1"), 0.0, 20.0)
        runtime.scheduleProfileRebuild()
        awaitUntil { runtime.profile.value.artists.isNotEmpty() }

        val upcoming = listOf(seedTrack("seed-a", "Seed Singer"), seedTrack("seed-b", "Other Singer"))
        // builtAt seeds the ε-exploration stream (#93): 100/1000 used to pick
        // charlie1 instead of allowed1 while remaining a valid eligible pick.
        for (seed in listOf(100L, 1_000L, 123_456L, 1_234_567L)) {
            runtime.profile.value = runtime.profile.value.copy(builtAt = seed)
            val ids = runtime.audio.bridge.shuffleRecs(upcoming, null).map { it.id }
            assertEquals("seed=$seed plan must serve one pick: $ids", 1, ids.size)
            assertTrue("seed=$seed must serve only eligible candidates: $ids", ids.all { it in eligibleIds })
            assertFalse("seed=$seed must exclude vetoed arm: $ids", "saavn-veto1" in ids)
            assertFalse("seed=$seed must exclude 7d listen: $ids", "saavn-old1" in ids)
        }
    }

    @Test
    fun playbackEnvStartRadioUsesProductionCtxWithVetoAndSevenDayDedupe() = runBlocking {
        val runtime = boot()
        val now = System.currentTimeMillis()
        seedOldListen(runtime, "saavn-old1", now)
        runtime.bandit.bumpExternal(trackArmKey("saavn-veto1"), 0.0, 20.0)

        val outcome = runtime.playback.startRadio(seedTrack("seed-app", "Seed Singer"))
        assertTrue("startRadio must queue recommendations: $outcome", outcome is PulseRadioOutcome.Queued)
        val queuedIds = runtime.audio.controller.ui.value.queue.map { it.id }
        assertEquals(
            "radio queue must serve the eligible pool only: $queuedIds",
            eligibleIds,
            queuedIds.toSet(),
        )
        assertEquals("radio queue must not duplicate tracks: $queuedIds", queuedIds.size, queuedIds.toSet().size)
        assertFalse("radio queue must not include vetoed track", "saavn-veto1" in queuedIds)
        assertFalse("radio queue must not include a 7d listen", "saavn-old1" in queuedIds)

        awaitUntil {
            runtime.ledgerStore.getEvents().any {
                it.type == EventType.REC_EXPOSURE &&
                    it.trackId in queuedIds &&
                    it.surface == SourceSurface.RADIO
            }
        }
    }

    @Test
    fun startRadioReturnsFailureWhenNoActiveTrackAndNothingResolves() = runBlocking {
        val runtime = boot() // boots with the healthy catalogBody() from @Before
        assertTrue(runtime.audio.controller.ui.value.queue.isEmpty())

        val undecipherable = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        fun badRow(id: String, title: String, artist: String): String =
            """{"id":"$id","title":"$title","image":"https://cdn/150x150.jpg","encrypted_media_url":"$undecipherable","duration":"200","more_info":{"artistMap":{"primary_artists":[{"name":"$artist","id":"artist-$id"}]}}}"""
        // Switch to undecipherable rows AFTER boot so radio candidates exist but
        // PlayerControllerCore.playQueue() cannot resolve any of them (D4 => 0).
        val badBody = """{"results":[
                    ${badRow("allowed1", "Allowed Song", "Artist A")},
                    ${badRow("charlie1", "Charlie Song", "Artist B")},
                    ${badRow("delta1", "Delta Song", "Artist C")},
                    ${badRow("echo1", "Echo Song", "Artist D")}
                ]}""".trimIndent()
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            if (url.contains("__call=search.getResults")) {
                FetchResponse(200, badBody)
            } else {
                // no song.getDetails / no refresh path → unresolvable
                FetchResponse(200, "{}")
            }
        }

        val outcome = runtime.playback.startRadio(seedTrack("seed-app", "Seed Singer"))

        assertEquals(
            "startRadio must report honest failure when candidates existed but nothing resolved: $outcome",
            PulseRadioOutcome.Failed,
            outcome,
        )
        assertTrue(
            "engine queue must remain empty on zero-resolve radio start: ${runtime.audio.controller.ui.value.queue.map { it.id }}",
            runtime.audio.controller.ui.value.queue.isEmpty(),
        )
    }
    private suspend fun skipRecommended(runtime: TsfContainer.Runtime, id: String) {
        val rec = seedTrack(id, "Artist A", "Rec $id").copy(isRecommended = true)
        runtime.audio.bridge.trackStarted(rec, SourceSurface.SMART_SHUFFLE, wasRecommended = true)
        runtime.audio.bridge.trackFinished(true, "skip")
    }

    private suspend fun completeRecommended(runtime: TsfContainer.Runtime, id: String) {
        val rec = seedTrack(id, "Artist A", "Rec $id").copy(isRecommended = true)
        runtime.audio.bridge.trackStarted(rec, SourceSurface.SMART_SHUFFLE, wasRecommended = true)
        runtime.audio.bridge.heartbeat(200_000.0)
        runtime.audio.bridge.trackFinished(false, "end")
    }

    @Test
    fun productionShuffleForwardsHealFromAndTracksTwoStrikeRetreat() = runBlocking {
        val runtime = boot()
        val upcoming = (0 until 16).map { seedTrack("queue-$it", "Seed Singer", "Queue Song") }

        // #87 queue healing: the production bridge/provider must exclude the
        // skipped rec's artist from the very next batch.
        val skippedRec = seedTrack("skipped-rec", "Artist A", "Skipped Rec").copy(isRecommended = true)
        val healed = runtime.audio.bridge.shuffleRecs(upcoming, skippedRec)
        assertTrue(
            "healed batch must exclude the skipped artist: ${healed.map { it.id to it.artist }}",
            healed.isNotEmpty() && healed.none { it.artist == "Artist A" },
        )
        val baseline = runtime.audio.bridge.shuffleRecs(upcoming, null)
        assertEquals(
            "normal plan serves the fixture catalog: ${baseline.map { it.id }}",
            5,
            baseline.size,
        )

        // One bad recommended listen does not arm the 2-strike retreat.
        skipRecommended(runtime, "rec-bad-1")
        assertEquals(
            "a single strike must not arm retreat",
            5,
            runtime.audio.bridge.shuffleRecs(upcoming, null).size,
        )

        // Two consecutive early-skipped recommendations halve the cadence
        // (plan 5 -> 2) through the production seam.
        skipRecommended(runtime, "rec-bad-2")
        val retreating = runtime.audio.bridge.shuffleRecs(upcoming, null)
        assertEquals(
            "retreat cadence must halve through production wiring: ${retreating.map { it.id }}",
            2,
            retreating.size,
        )

        // A completed recommended listen resets the strike counter (TS parity).
        completeRecommended(runtime, "rec-good")
        assertEquals(
            "completed recommended listen must disarm retreat",
            5,
            runtime.audio.bridge.shuffleRecs(upcoming, null).size,
        )
    }

}
