package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.EventType
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.ReasonCode
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Wave 4 L5c lock tests — C15 explicit corrections:
 *   • Boost ×2 inside artistAffinity (reorders decide)
 *   • Mute blocks decide + Smart Shuffle + Focus Picks (and mute lookup)
 *   • NOT_FOR_ME applies the −1.0 artist bump and mutes the track immediately
 */
class MindbeatCorrectionsTest {
    private val now = localTime(2025, 5, 16, 14, 0)

    @AfterEach
    fun tearDown() {
        resetFeatureTableForTests()
    }

    private fun track(
        id: String,
        artist: String,
        title: String = "Song $id",
        explicit: Boolean = false,
    ): Track = Track(
        id = id,
        title = title,
        artist = artist,
        artwork = "",
        duration = 200.0,
        source = TrackSource.SAAVN,
        album = "$artist Album",
        language = "hindi",
        year = 2024,
        explicit = explicit,
    )

    private fun candidate(
        trackId: String,
        artist: String,
        energy: Double = 0.5,
    ): Candidate = Candidate(
        trackId = trackId,
        artist = artist,
        language = "hindi",
        features = TrackFeatures(
            energy = energy,
            valence = 0.5,
            tempoClass = TempoClass.MID,
            confidence = 0.6,
            source = FeatureSource.PRIOR,
        ),
        pool = CandidatePool.AFFINITY,
    )

    private fun ctx(
        surface: SourceSurface = SourceSurface.SMART_SHUFFLE,
        requested: Int = 8,
    ): DecisionContext = DecisionContext(
        surface = surface,
        block = BlockName.EVENING,
        dayKind = DayKind.WEEKDAY,
        seedTrackIds = listOf("seed"),
        seedArtists = listOf("seed artist"),
        requested = requested,
    )

    private fun listenOf(
        trackId: String,
        artist: String,
        ts: Long,
        ratio: Double = 1.0,
    ): ListenRecord {
        val durationMs = 200_000.0
        return ListenRecord(
            trackId = trackId,
            artist = artist,
            energy = 0.5,
            valence = 0.5,
            sessionId = "s-c15",
            surface = SourceSurface.USER_QUEUE,
            startedTs = ts,
            listenedMs = durationMs * ratio,
            durationMs = durationMs,
            completionRatio = ratio,
            grade = if (ratio >= 0.95) ListenGrade.COMPLETED else ListenGrade.EARLY_SKIP,
            wasRecommended = false,
            explorationSlot = false,
        )
    }

    private class FakeCatalog(
        private val artistFn: (String, Int) -> List<Track>,
        private val searchFn: (String, Int) -> List<Track> = { _, _ -> emptyList() },
    ) : CatalogApi {
        val artistCalls = mutableListOf<String>()
        val searchCalls = mutableListOf<String>()

        override suspend fun search(query: String, limit: Int): List<Track> {
            searchCalls.add(query)
            return searchFn(query, limit)
        }

        override suspend fun artistTracks(artist: String, limit: Int): List<Track> {
            artistCalls.add(artist)
            return artistFn(artist, limit)
        }

        override suspend fun trending(limit: Int): List<Track> = emptyList()
    }

    private fun pinFeatures(vararg rows: Triple<String, String, Double>) {
        val map = LinkedHashMap<String, BakedFeatures>()
        for ((title, artist, energy) in rows) {
            map[recordingKeyOf(title, artist)] = BakedFeatures(e = energy, v = 0.5, d = 0.5)
        }
        setFeatureTableForTests(MapFeatureTable("test", "2026-01-01", map))
    }

    @Test
    @DisplayName("C15: Boost ×2 inside artistAffinity doubles affinity and reorders decide")
    fun c15BoostDoublesArtistAffinity() {
        val clean = emptyProfile(now)
        clean.artists["alpha"] = AffinityEntry(1.0, now, 5)
        clean.artists["beta"] = AffinityEntry(1.0, now, 5)
        val baseBeta = artistAffinity(clean, "beta", now)
        val boosted = emptyProfile(now)
        boosted.artists.putAll(clean.artists.mapValues { (_, e) -> e.copy() })
        boosted.corrections.boosts["beta"] = 2.0
        assertEquals(baseBeta * 2.0, artistAffinity(boosted, "beta", now), 1e-12)
        assertEquals(artistAffinity(clean, "alpha", now), artistAffinity(boosted, "alpha", now), 1e-12)

        boosted.exploration.epsilon = 0.1
        val ranked = decide(
            listOf(candidate("c-alpha", "Alpha"), candidate("c-beta", "Beta")),
            ctx(),
            EngineDeps(boosted, SessionBrain(now, "s-c15").state, now),
        )
        assertEquals(listOf("c-beta", "c-alpha"), ranked.map { it.trackId })
    }

    @Test
    @DisplayName("C15: mute blocks decide, Smart Shuffle and Focus Picks end to end")
    fun c15MuteBlocksDecideShuffleFocus() = runBlocking {
        // ── decide: muted artist + muted track never rank ──────────────
        val profile = emptyProfile(now)
        profile.exploration.epsilon = 0.1
        profile.artists["allowed artist"] = AffinityEntry(4.0, now, 5)
        profile.artists["muted artist"] = AffinityEntry(9.0, now, 5)
        profile.corrections.mutedArtists.add("muted artist")
        profile.corrections.mutedTracks.add("t-muted")
        val session = SessionBrain(now, "s-c15").state
        val decided = decide(
            listOf(
                candidate("t-ok", "Allowed Artist"),
                candidate("t-muted-artist", "Muted Artist"),
                candidate("t-muted", "Allowed Artist"),
            ),
            ctx(requested = 3),
            EngineDeps(profile, session, now),
        )
        assertEquals(listOf("t-ok"), decided.map { it.trackId })
        assertTrue(decided.none { it.artist == "Muted Artist" || it.trackId == "t-muted" })

        // ── Smart Shuffle: both mutes filtered before serving ──────────
        profile.corrections.mutedTracks.add("s-muted-track")
        val shuffleCatalog = FakeCatalog(
            artistFn = { artist, _ ->
                if (artist == "Seed Artist") {
                    listOf(
                        track("s-muted-artist", "Muted Artist"),
                        track("s-muted-track", "Allowed Artist"),
                        track("s-ok", "Allowed Artist"),
                    )
                } else {
                    emptyList()
                }
            },
        )
        val shuffleCtx = SurfaceCtx(
            api = shuffleCatalog,
            profile = profile,
            session = session,
            now = now,
        )
        val picks = buildShuffleRecs(shuffleCtx, listOf(track("seed", "Seed Artist")))
        assertEquals(listOf("s-ok"), picks.map { it.id })
        assertFalse(shuffleCatalog.artistCalls.any { it.equals("Muted Artist", ignoreCase = true) },
            "muted artist must not be pooled: ${shuffleCatalog.artistCalls}")

        // ── Focus Picks: muted artist rows + muted track ids refused ───
        pinFeatures(
            Triple("Muted Row", "Allowed Artist", 0.25),
            Triple("Blocked Id", "Allowed Artist", 0.25),
            Triple("Calm Allowed", "Allowed Artist", 0.25),
        )
        val focusCatalog = FakeCatalog(
            artistFn = { artist, _ ->
                if (artist == "Seed Artist") {
                    listOf(
                        track("f-muted-artist", "Muted Artist", "Muted Row"),
                        track("f-muted-track", "Allowed Artist", "Blocked Id"),
                        track("f-ok", "Allowed Artist", "Calm Allowed"),
                    )
                } else {
                    error("unexpected artist fetch for $artist")
                }
            },
            searchFn = { _, _ -> error("fallback must not run when the pool has an allowed row") },
        )
        val focusProfile = emptyProfile(now)
        focusProfile.artists["muted artist"] = AffinityEntry(9.0, now, 5)
        focusProfile.corrections.mutedArtists.add("muted artist")
        focusProfile.corrections.mutedTracks.add("f-muted-track")
        val focused = focusPicks(
            focusCatalog,
            focusProfile,
            track("seed", "Seed Artist"),
            now,
            disabled = false,
        )
        assertEquals(listOf("f-ok"), focused.map { it.id })
        assertFalse(focusCatalog.artistCalls.any { it.equals("Muted Artist", ignoreCase = true) })
    }

    @Test
    @DisplayName("C15: NOT_FOR_ME bumps artist −1.0 and immediately blocks the track")
    fun c15NotForMeBumpAndImmediateBlock() = runBlocking {
        val listens = (0 until 6).map { i ->
            listenOf("t-like$i", "Arijit Singh", now - 86_400_000L + i * 240_000L)
        }
        val sessions = listOf(
            SessionRecord(
                id = "s-c15",
                startTs = now - 86_400_000L,
                endTs = now - 86_400_000L + listens.size * 200_000L,
                daypart = BlockName.EVENING,
                dayKind = DayKind.WEEKDAY,
                trackCount = listens.size,
                totalListenMs = listens.size * 200_000.0,
            ),
        )
        val clean = buildProfile(listens, emptyList(), sessions, BuildOptions(now = now))
        val nfm = LedgerEvent(
            id = "e-nfm",
            ts = now - 1_000L,
            type = EventType.NOT_FOR_ME,
            sessionId = "s-c15",
            trackId = "t-hate",
            payload = mapOf("artist" to "Arijit Singh", "surface" to "radio"),
        )
        val blocked = buildProfile(listens, listOf(nfm), sessions, BuildOptions(now = now))
        assertEquals(clean.artists["arijit singh"]!!.w - 1.0, blocked.artists["arijit singh"]!!.w, 1e-12)
        assertTrue(blocked.corrections.mutedTracks.contains("t-hate"))
        assertFalse(clean.corrections.mutedTracks.contains("t-hate"))

        // Immediate block: a candidate carrying the muted track id drops.
        blocked.exploration.epsilon = 0.1
        val ranked = decide(
            listOf(candidate("t-hate", "Arijit Singh"), candidate("t-fine", "Arijit Singh")),
            ctx(requested = 2),
            EngineDeps(blocked, SessionBrain(now, "s-c15").state, now),
        )
        assertEquals(listOf("t-fine"), ranked.map { it.trackId })

        // EventLedger.notForMe emits the signal; folding it mutes the id.
        val store = MemoryLedgerStore()
        val ledger = EventLedger(store, now = { now })
        ledger.init()
        ledger.notForMe("t-ledger", SourceSurface.RADIO, ReasonCode.FRESH_FIND.wire)
        val events = ledger.getEventsSince(0L)
        assertTrue(events.any { it.type == EventType.NOT_FOR_ME && it.trackId == "t-ledger" })
        val folded = buildProfile(listens, events, sessions, BuildOptions(now = now))
        assertTrue(folded.corrections.mutedTracks.contains("t-ledger"))
        assertEquals(clean.artists["arijit singh"]!!.w, folded.artists["arijit singh"]!!.w, 1e-12,
            "ledger.notForMe carries no artist payload, so no artist bump")
    }
}
