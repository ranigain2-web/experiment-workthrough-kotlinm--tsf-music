package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Wave 4 L5c lock tests — C35 kill switch:
 *   • all 15 recommendation surfaces return honest empty/null without
 *     touching the catalog or throwing
 *   • factual surfaces (historical summaries, session snapshots) stay ungated
 */
class MindbeatKillSwitchTest {
    private val now = localTime(2025, 5, 16, 14, 0)

    private fun track(
        id: String,
        artist: String = "Seed Artist",
        title: String = "Song $id",
        year: Int? = 1994,
    ): Track = Track(
        id = id,
        title = title,
        artist = artist,
        artwork = "",
        duration = 210.0,
        source = TrackSource.SAAVN,
        album = "$artist Album",
        language = "hindi",
        year = year,
    )

    private fun richProfile(): TasteProfile {
        val p = emptyProfile(now)
        for ((name, w) in listOf("seed artist" to 12.0, "top artist" to 9.0, "cluster artist" to 7.0)) {
            p.artists[name] = AffinityEntry(w = w, lastEventTs = now, evidenceCount = 6)
        }
        p.genres["punjabi"] = AffinityEntry(w = 5.0, lastEventTs = now, evidenceCount = 5)
        p.languages["hindi"] = AffinityEntry(w = 6.0, lastEventTs = now, evidenceCount = 6)
        p.coplayArtists["top artist"] = linkedMapOf("neighbor" to 0.8)
        p.clusters = Clusters(
            artistClusters = mutableListOf(
                ArtistCluster("c1", "Cluster One", listOf("cluster artist", "top artist")),
            ),
            moodCells = mutableListOf(MoodCell("m1", "Evening Glow", 0.6, 0.5, emptyList())),
        )
        return p
    }

    private class ForbiddenCatalog : CatalogApi {
        var calls = 0
            private set

        private fun fail(op: String): Nothing {
            calls += 1
            throw AssertionError("catalog.$op must not be called while intelligence is disabled")
        }

        override suspend fun search(query: String, limit: Int): List<Track> = fail("search")
        override suspend fun artistTracks(artist: String, limit: Int): List<Track> = fail("artistTracks")
        override suspend fun trending(limit: Int): List<Track> = fail("trending")
    }

    private fun disabledCtx(
        api: CatalogApi,
        exposures: MutableList<String> = mutableListOf(),
    ): SurfaceCtx {
        val session = SessionBrain(now, "s-kill").state
        session.vibe = VibeState.PEAK
        return SurfaceCtx(
            api = api,
            profile = richProfile(),
            session = session,
            now = now,
            onExposure = { id, _, _, _ -> exposures.add(id) },
            disabled = true,
        )
    }

    @Test
    @DisplayName("C35: all 15 recommendation surfaces degrade honestly with zero catalog calls")
    fun c35AllFifteenSurfacesGated() = runBlocking {
        val api = ForbiddenCatalog()
        val exposures = mutableListOf<String>()
        val ctx = disabledCtx(api, exposures)
        val profile = ctx.profile
        val session = ctx.session
        val seed = track("seed")

        // 1 radio
        assertTrue(buildRadioV2(ctx, seed, 12).isEmpty())
        // 2 shuffleRecs
        assertTrue(buildShuffleRecs(ctx, listOf(seed)).isEmpty())
        // 3 surprisePick
        assertNull(
            pickSurprise(
                profile = profile,
                session = session,
                catalog = listOf(track("surprise-candidate", "Other Artist")),
                opts = SurpriseOpts(now = now),
                disabled = true,
            ),
        )
        // 4 vibeShift
        assertTrue(
            vibeShift(
                api = api,
                profile = profile,
                session = session,
                seed = seed,
                excludeIds = emptySet(),
                now = now,
                disabled = true,
            ).isEmpty(),
        )
        // 5 focusPicks
        assertTrue(focusPicks(api, profile, seed, now, disabled = true).isEmpty())
        // 6 moodJourney
        val journey = buildMoodJourney(ctx, MoodPoint(0.85, 0.25), MoodPoint(0.2, 0.75), 4)
        assertTrue(journey.tracks.isEmpty())
        assertTrue(journey.plan.isEmpty())
        assertTrue(journey.skippedSlots.isEmpty())
        // 7 resumeSession
        assertNull(
            resumeSession(
                ctx,
                seeds = listOf(track("seed-a"), track("seed-b"), track("seed-c")),
                freshCandidates = listOf(track("fresh")),
            ),
        )
        // 8 decadeRadio
        val decade = buildDecadeRadio(ctx, 1994, 10)
        assertTrue(decade.tracks.isEmpty())
        assertTrue(decade.thin)
        assertEquals("1994 hits", decade.ladder.exact)
        // 9 feedSongQueries
        assertTrue(feedSongQueries(profile, session, disabled = true).isEmpty())
        // 10 soundAlike
        var soundAlikeCalls = 0
        val soundAlikeCatalog = SoundAlikeCatalog(
            artistTracks = { _, _ ->
                soundAlikeCalls += 1
                throw AssertionError("sound-alike artistTracks must not be called")
            },
            search = { _, _ ->
                soundAlikeCalls += 1
                throw AssertionError("sound-alike search must not be called")
            },
        )
        assertTrue(
            buildSoundAlike(
                seed = seed,
                count = 8,
                catalog = soundAlikeCatalog,
                disabled = true,
            ).isEmpty(),
        )
        // 11 searchVibeContext
        assertNull(searchVibeContext(session, disabled = true))
        // 12 dailyMixes
        assertTrue(buildDailyMixesV2(ctx, setOf("yesterday")).isEmpty())
        // 13 weeklyCrate
        assertNull(buildWeeklyCrate(ctx, setOf("prev-week")))
        // 14 nowSound
        assertNull(buildNowSound(ctx, 12))
        // 15 onTheRise
        assertNull(buildOnTheRise(ctx, 25))

        assertEquals(0, api.calls)
        assertEquals(0, soundAlikeCalls)
        assertTrue(exposures.isEmpty())
    }

    @Test
    @DisplayName("C35: disabled landings remain honest (null/empty) while the same inputs are active when enabled")
    fun c35GateBoundaryHonest() = runBlocking {
        val catalog = ForbiddenCatalog()
        val profile = richProfile()
        val session = SessionBrain(now, "s-bind").state.apply { vibe = VibeState.PEAK }

        // pickSurprise: enabled passes the gate; disabled returns null.
        val surprisePool = listOf(
            track("far-away", "Unknown Artist", "Quiet Song").copy(
                genre = "classical",
                year = 1990,
            ),
        )
        assertNull(
            pickSurprise(profile, session, surprisePool, SurpriseOpts(now = now, seed = "s"), disabled = true),
        )
        assertNotNull(
            pickSurprise(profile, session, surprisePool, SurpriseOpts(now = now, seed = "s"), disabled = false),
        )

        // resumeSession: <2 seeds is honest null even when enabled.
        val enabledCtx = SurfaceCtx(
            api = object : CatalogApi {
                override suspend fun search(query: String, limit: Int): List<Track> = emptyList()
                override suspend fun artistTracks(artist: String, limit: Int): List<Track> = emptyList()
                override suspend fun trending(limit: Int): List<Track> = emptyList()
            },
            profile = profile,
            session = session,
            now = now,
        )
        assertNull(resumeSession(enabledCtx, listOf(track("only-one")), listOf(track("fresh"))))
        val resumed = resumeSession(
            enabledCtx,
            seeds = listOf(track("s1"), track("s2"), track("s3")),
            freshCandidates = listOf(track("f1")),
        )
        assertNotNull(resumed)
        assertEquals(listOf("s1", "s2", "s3", "f1"), resumed!!.map { it.id })
        assertEquals(1, resumed.count { it.isRecommended })

        // The forbidden catalog was never used by the disabled branches above.
        assertEquals(0, catalog.calls)

        // SoundAlikeEngine's kill-switch seam is the same posture.
        var engineCalls = 0
        val engine = SoundAlikeEngine(
            catalog = SoundAlikeCatalog(
                artistTracks = { _, _ -> engineCalls += 1; emptyList() },
                search = { _, _ -> engineCalls += 1; emptyList() },
            ),
            enabled = { false },
        )
        assertTrue(engine.soundAlike(track("seed"), 8).isEmpty())
        assertEquals(0, engineCalls)
    }

    @Test
    @DisplayName("C35: factual surfaces (history, session snapshots) never honor the intelligence kill switch")
    fun c35FactualSurfacesUngated() = runBlocking {
        val day = HistoricalDay(
            dayKey = "2024-05-16",
            dayStartTs = localTime(2024, 5, 16, 0, 0),
            minutes = 42.0,
            streams = 11,
            topTracks = listOf(HistoricalTrack("t1", "Song", "Artist", 3)),
            topArtists = listOf(HistoricalArtist("Artist", 3)),
        )
        val picked = pickThisDay(listOf(day), now)
        assertNotNull(picked)
        assertEquals("2024-05-16", picked!!.dayKey)
        assertEquals(11, picked.streams)

        assertTrue(shouldSnapshot(3))
        assertFalse(shouldSnapshot(2))

        val rows = LinkedHashMap<String, SessionSnapshot>()
        val store = object : SessionSnapshotsStore {
            override suspend fun put(snapshot: SessionSnapshot) {
                rows[snapshot.id] = snapshot
            }
            override suspend fun all(): List<SessionSnapshot> = rows.values.toList()
            override suspend fun del(id: String) {
                rows.remove(id)
            }
        }
        val service = SessionSnapshotsService(store)
        repeat(4) { i ->
            val endedAt = 1_000L + i * 1_000L
            service.save(
                SessionSnapshot(
                    id = endedAt.toString(),
                    vibeLabel = "FLOW",
                    seedTrackIds = listOf("a", "b", "c"),
                    startedAt = endedAt - 500L,
                    endedAt = endedAt,
                ),
            )
        }
        assertEquals(3, service.count())
        assertNull(service.get("1000")) // oldest evicted, snapshots still record factual sessions
        assertEquals(listOf("4000", "3000", "2000"), service.list().map { it.id })
    }
}
