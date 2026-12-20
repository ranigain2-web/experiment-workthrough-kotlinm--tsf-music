package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.EventType
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.ReasonCode
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * Wave 4 L6 lock tests — C48 trust:
 *   • exportJSON = profile + 180d listens + sessions aggregates only; no raw
 *     events, URLs, or device ids survive into the export
 *   • kill switch persists across restarts and cancels pending writes on off
 *   • resetProfile wipes events/listens/sessions/caches/corrections
 */
class MindbeatTrustTest {
    private val now = localTime(2025, 5, 16, 14, 0)
    private val dayMs = 86_400_000L

    private fun track(id: String, artist: String = "Arijit Singh"): Track = Track(
        id = id,
        title = "Song $id",
        artist = artist,
        artwork = "https://art.example/$id.jpg",
        duration = 210.0,
        source = TrackSource.SAAVN,
        album = "Album",
        language = "hindi",
        year = 2024,
    )

    private fun listenOf(
        id: String,
        ts: Long,
        grade: ListenGrade = ListenGrade.COMPLETED,
    ): ListenRecord = ListenRecord(
        trackId = id,
        artistId = "artist-1",
        artist = "Arijit Singh",
        title = "Song $id",
        language = "hindi",
        genre = "romantic",
        year = 2024,
        energy = 0.42,
        valence = 0.66,
        sessionId = "sess-$id",
        surface = SourceSurface.DAILY_MIX,
        startedTs = ts,
        listenedMs = 205_000.0,
        durationMs = 210_000.0,
        completionRatio = 0.976,
        grade = grade,
        skipBucket = 7,
        wasRecommended = true,
        reasonCode = ReasonCode.FLOW_NEXT,
        explorationSlot = true,
    )

    private fun sessionOf(
        id: String,
        startTs: Long,
        endTs: Long,
        trackCount: Int = 9,
        totalListenMs: Double = 1_800_000.0,
    ): SessionRecord = SessionRecord(
        id = id,
        startTs = startTs,
        endTs = endTs,
        daypart = BlockName.EVENING,
        dayKind = DayKind.WEEKDAY,
        trackCount = trackCount,
        totalListenMs = totalListenMs,
    )

    // ── C48: export ─────────────────────────────────────────────────────

    @Test
    @DisplayName("C48: exportJSON carries profile + 180d listens/sessions only — no raw events, URLs or device ids")
    fun c48ExportWindowAndNoSensitiveLeak() = runBlocking {
        val store = MemoryLedgerStore()

        // Raw events deliberately contain URLs + a device id — none may leak.
        store.appendEvents(
            listOf(
                LedgerEvent(
                    id = "raw-event-1",
                    ts = now - 2 * dayMs,
                    type = EventType.TRACK_START,
                    sessionId = "sess-fresh",
                    trackId = "t-fresh",
                    payload = mapOf(
                        "streamUrl" to "https://cdn.example.invalid/secret-stream?token=abc123",
                        "artwork" to "https://art.example/t-fresh.jpg",
                        "deviceId" to "device-xyz-42",
                    ),
                ),
            ),
        )

        // 180-day window: 181d excluded, exact boundary + recent included.
        store.appendListen(listenOf("t-old", now - 181 * dayMs))
        store.appendListen(listenOf("t-boundary", now - 180 * dayMs))
        store.appendListen(listenOf("t-fresh", now - 10 * dayMs, ListenGrade.REPLAY))
        store.upsertSession(sessionOf("sess-old", now - 190 * dayMs, now - 189 * dayMs))
        store.upsertSession(sessionOf("sess-fresh", now - 5 * dayMs, now - 5 * dayMs + 600_000))

        val profile = emptyProfile(now)
        profile.sessionCount = 23
        profile.artists["arijit singh"] = AffinityEntry(4.25, now - dayMs, 7, AffinitySource.HEART)
        profile.genres["romantic"] = AffinityEntry(1.5, now - dayMs, 3)
        profile.proxy.energyPref.mean = 0.61
        profile.proxy.tempoDist.fast = 0.42
        profile.daypart["evening|weekday"] = BlockCell(
            artistWeights = mutableMapOf("arijit singh" to 3.5),
            genreWeights = mutableMapOf("romantic" to 1.25),
            energyMean = 0.55,
            energyStd = 0.12,
            valenceMean = 0.62,
            valenceStd = 0.1,
            sessionCount = 4,
        )
        profile.activities["workout"] = mapOf("confidence" to 0.8, "lastObservedTs" to now - 1000L)
        profile.skipProfiles["t-fresh"] = SkipProfileEntry(MutableList(10) { it }, listens = 3)
        profile.coplayTracks["t-fresh"] = mutableMapOf("t-next" to 0.75)
        profile.coplayArtists["arijit singh"] = mutableMapOf("mithoon" to 0.5)
        profile.flowTracks["t-fresh"] = mutableMapOf("t-next" to 0.4)
        profile.clusters = Clusters(
            artistClusters = mutableListOf(ArtistCluster("c1", "Arijit Singh", listOf("arijit singh"))),
            moodCells = mutableListOf(MoodCell("m1", "Romantic", 0.5, 0.7, listOf("t-fresh"))),
        )
        profile.corrections.mutedArtists.add("muted act")
        profile.corrections.mutedTracks.add("t-muted")
        profile.corrections.boosts["arijit singh"] = 2.0
        profile.corrections.wrongLabels.add("FLOW")
        profile.boundaries.weekday[BlockName.EVENING] = -15

        val raw = exportJSON(store, profile, now)

        val root = Json.parseToJsonElement(raw).jsonObject
        assertEquals(setOf("profile", "listens", "sessions", "exportedAt"), root.keys)
        assertEquals(
            now,
            Instant.parse(root.getValue("exportedAt").jsonPrimitive.content).toEpochMilli(),
        )

        val lists = root.getValue("listens").jsonArray
        assertEquals(2, lists.size)
        val exportedIds = lists.map { it.jsonObject.getValue("trackId").jsonPrimitive.content }
        assertEquals(listOf("t-boundary", "t-fresh"), exportedIds)
        val freshListen = lists[1].jsonObject
        assertEquals("REPLAY", freshListen.getValue("grade").jsonPrimitive.content)
        assertEquals("daily_mix", freshListen.getValue("surface").jsonPrimitive.content)
        assertEquals("FLOW_NEXT", freshListen.getValue("reasonCode").jsonPrimitive.content)
        assertEquals(7, freshListen.getValue("skipBucket").jsonPrimitive.int)
        assertTrue(freshListen.getValue("wasRecommended").jsonPrimitive.boolean)
        assertEquals(0.976, freshListen.getValue("completionRatio").jsonPrimitive.content.toDouble(), 1e-9)

        val exportedSessions = root.getValue("sessions").jsonArray
        assertEquals(1, exportedSessions.size)
        val session = exportedSessions[0].jsonObject
        assertEquals("sess-fresh", session.getValue("id").jsonPrimitive.content)
        assertEquals("evening", session.getValue("daypart").jsonPrimitive.content)
        assertEquals("weekday", session.getValue("dayKind").jsonPrimitive.content)
        assertEquals(9, session.getValue("trackCount").jsonPrimitive.int)
        assertEquals(1_800_000.0, session.getValue("totalListenMs").jsonPrimitive.content.toDouble(), 1e-9)

        val exportedProfile = root.getValue("profile").jsonObject
        assertEquals(now, exportedProfile.getValue("builtAt").jsonPrimitive.long)
        assertEquals(23, exportedProfile.getValue("sessionCount").jsonPrimitive.int)
        val artistEntry = exportedProfile.getValue("artists").jsonObject.getValue("arijit singh").jsonObject
        assertEquals(4.25, artistEntry.getValue("w").jsonPrimitive.content.toDouble(), 1e-9)
        assertEquals(7, artistEntry.getValue("evidenceCount").jsonPrimitive.int)
        assertEquals("heart", artistEntry.getValue("source").jsonPrimitive.content)
        assertEquals(
            0.61,
            exportedProfile.getValue("proxy").jsonObject
                .getValue("energyPref").jsonObject
                .getValue("mean").jsonPrimitive.content.toDouble(),
            1e-9,
        )
        val daypartCell = exportedProfile.getValue("daypart").jsonObject
            .getValue("evening|weekday").jsonObject
        assertEquals(4, daypartCell.getValue("sessionCount").jsonPrimitive.int)
        assertEquals(
            0.8,
            exportedProfile.getValue("activities").jsonObject
                .getValue("workout").jsonObject
                .getValue("confidence").jsonPrimitive.content.toDouble(),
            1e-9,
        )
        assertEquals(
            listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9),
            exportedProfile.getValue("skipProfiles").jsonObject
                .getValue("t-fresh").jsonObject
                .getValue("buckets").jsonArray
                .map { it.jsonPrimitive.int },
        )
        assertEquals(
            "c1",
            exportedProfile.getValue("clusters").jsonObject
                .getValue("artistClusters").jsonArray[0].jsonObject
                .getValue("id").jsonPrimitive.content,
        )
        val corrections = exportedProfile.getValue("corrections").jsonObject
        assertEquals(
            listOf("muted act"),
            corrections.getValue("mutedArtists").jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(
            listOf("t-muted"),
            corrections.getValue("mutedTracks").jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(
            2.0,
            corrections.getValue("boosts").jsonObject
                .getValue("arijit singh").jsonPrimitive.content.toDouble(),
            1e-9,
        )
        assertEquals(
            listOf("FLOW"),
            corrections.getValue("wrongLabels").jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(
            -15,
            exportedProfile.getValue("boundaries").jsonObject
                .getValue("weekday").jsonObject
                .getValue("evening").jsonPrimitive.int,
        )

        // No raw events, no URLs, no device ids anywhere in the payload.
        val body = raw.replace(Regex("\\s+"), "")
        assertFalse(body.contains("\"events\""))
        assertFalse(body.contains("raw-event-1"))
        assertFalse(body.contains("https://"))
        assertFalse(body.contains("secret-stream"))
        assertFalse(body.contains("device-xyz-42"))
        assertFalse(body.contains("deviceId"))
        assertFalse(body.contains("streamUrl"))
        assertFalse(body.contains("artwork"))
        assertFalse(raw.contains("\"url\":"))

        // The pure overload is deterministic for the same inputs and timestamp.
        val pure = exportJSON(
            profile,
            listOf(listenOf("t-boundary", now - 180 * dayMs), listenOf("t-fresh", now - 10 * dayMs, ListenGrade.REPLAY)),
            listOf(sessionOf("sess-fresh", now - 5 * dayMs, now - 5 * dayMs + 600_000)),
            now,
        )
        assertEquals(raw, pure)
    }

    // ── C48: kill switch ────────────────────────────────────────────────

    @Test
    @DisplayName("C48: kill switch persists intelligenceDisabled across restarts and cancels pending writes on disable")
    fun c48KillSwitchPersistsAcrossRestarts() = runBlocking {
        val store = MemoryLedgerStore()
        var cancels = 0
        val first = MindbeatKillSwitch(store, onDisabled = { cancels += 1 })
        assertFalse(first.hydrate())
        assertFalse(first.isDisabled())

        first.setDisabled(true)
        assertEquals(1, cancels)
        assertEquals(true, store.getKV<Any?>(TrustKeys.INTELLIGENCE_DISABLED))
        assertTrue(first.isDisabled())

        // A fresh instance over the same store models an app restart.
        val restart = MindbeatKillSwitch(store, onDisabled = { cancels += 1 })
        assertTrue(restart.hydrate())
        assertTrue(restart.isDisabled())
        val restartReadOnly = MindbeatKillSwitch(store)
        assertTrue(restartReadOnly.isDisabled()) // read path without explicit hydrate

        // Re-enabling persists false and does not trigger the disable hook.
        first.setDisabled(false)
        assertEquals(1, cancels)
        assertEquals(false, store.getKV<Any?>(TrustKeys.INTELLIGENCE_DISABLED))
        assertFalse(first.isDisabled())
        val restartAfterEnable = MindbeatKillSwitch(store)
        assertFalse(restartAfterEnable.hydrate())
        assertFalse(restartAfterEnable.isDisabled())

        // A cached false re-reads the persisted flag when another writer flips it.
        store.setKV(TrustKeys.INTELLIGENCE_DISABLED, true)
        assertTrue(first.isDisabled())
        // Disabling through the restart instance fires its own hook.
        assertTrue(restart.isDisabled())
        restart.setDisabled(true)
        assertEquals(2, cancels)

        // Corrupt/non-boolean persisted values degrade to enabled (=== true).
        store.setKV<Any?>(TrustKeys.INTELLIGENCE_DISABLED, "not-a-bool")
        assertFalse(MindbeatKillSwitch(store).hydrate())
    }

    // ── C48: reset ──────────────────────────────────────────────────────

    @Test
    @DisplayName("C48: resetProfile wipes events, listens, sessions, onboarding, corrections and every cache")
    fun c48ResetWipesEverything() = runBlocking {
        val store = MemoryLedgerStore()
        val oldTrack = track("t-old")

        // Seed events + listens (including one stamped exactly at reset `now`).
        store.appendEvents(
            listOf(
                LedgerEvent(
                    id = "e-old",
                    ts = now - 5_000,
                    type = EventType.TRACK_LIKE,
                    sessionId = "s-old",
                    trackId = "t-old",
                    payload = mapOf("artist" to "Arijit Singh"),
                ),
                LedgerEvent(
                    id = "e-now",
                    ts = now,
                    type = EventType.TRACK_DOWNLOAD,
                    sessionId = "s-old",
                    trackId = "t-old",
                    payload = mapOf("artist" to "Arijit Singh"),
                ),
            ),
        )
        store.appendListen(listenOf("t-old", now - 5_000))
        store.appendListen(listenOf("t-now", now))
        store.upsertSession(sessionOf("s-old", now - 60_000, now - 30_000))
        store.upsertSession(sessionOf("s-now", now, now + 1000))

        // Seed persisted onboarding/corrections/snapshot KV.
        store.setKV(TrustKeys.ONBOARDING_SEEDS, listOf("arijit singh"))
        store.setKV(TrustKeys.ONBOARDING_GENRES, listOf("romantic"))
        store.setKV(TrustKeys.ONBOARDING_SEED_TS, 123L)
        store.setKV(
            TrustKeys.CORRECTIONS,
            Corrections(
                mutedArtists = mutableListOf("muted"),
                mutedTracks = mutableListOf("t-muted"),
                boosts = mutableMapOf("arijit singh" to 2.0),
                wrongLabels = mutableListOf("FLOW"),
            ),
        )
        store.setKV<Any?>(TrustKeys.PROFILE_SNAPSHOT, mapOf("builtAt" to 1L))

        // Seed all surface caches with pre-reset entries.
        val mixes = DailyMixesCache { now }
        val nowSound = NowSoundCache { now }
        val rise = OnTheRiseCache { now }
        val soundAlike = SoundAlikeCache { now }
        val lyricMood = LyricMoodCache()
        mixes.getOrBuild(0, force = true) {
            listOf(DailyMixV2("mix-1", "Mix", "sub", "", emptyList(), "c", "m"))
        }
        nowSound.getOrBuild(force = true) { NowSoundCard("now-1", "Now", "sub", BlockName.EVENING, emptyList()) }
        rise.getOrBuild(force = true) { OnTheRiseCard("rise-1", "Rise", "sub", emptyList()) }
        soundAlike.put("seed-key", listOf(oldTrack))
        lyricMood.put("recording-key", 0.18)
        assertNotNull(mixes.peek())
        assertNotNull(nowSound.peek())
        assertNotNull(rise.peek())
        assertNotNull(soundAlike.peek())
        assertEquals(1, lyricMood.snapshot().size)

        var cacheWipes = 0
        var sessionResets = 0
        var resetBrain: SessionBrain? = SessionBrain(now)
        val fresh = resetProfile(
            store = store,
            now = now,
            clearCaches = {
                cacheWipes += 1
                mixes.clear()
                nowSound.clear()
                rise.clear()
                soundAlike.clear()
                lyricMood.clear()
            },
            resetSession = {
                sessionResets += 1
                resetBrain = SessionBrain(now)
            },
        )

        // Every stored trace is gone.
        assertTrue(store.getEvents().isEmpty())
        assertTrue(store.getListens().isEmpty())
        assertTrue(store.getSessions().isEmpty())
        assertEquals(listOf<String>(), store.getKV<Any?>(TrustKeys.ONBOARDING_SEEDS))
        assertEquals(listOf<String>(), store.getKV<Any?>(TrustKeys.ONBOARDING_GENRES))
        assertEquals(now, store.getKV<Any?>(TrustKeys.ONBOARDING_SEED_TS))
        assertNull(store.getKV<Any?>(TrustKeys.PROFILE_SNAPSHOT))
        val persistedCorrections = store.getKV<Corrections>(TrustKeys.CORRECTIONS)
        assertNotNull(persistedCorrections)
        assertTrue(persistedCorrections!!.mutedArtists.isEmpty())
        assertTrue(persistedCorrections.mutedTracks.isEmpty())
        assertTrue(persistedCorrections.boosts.isEmpty())
        assertTrue(persistedCorrections.wrongLabels.isEmpty())

        // Fresh profile is empty and cold.
        assertEquals(now, fresh.builtAt)
        assertEquals(0, fresh.sessionCount)
        assertTrue(fresh.artists.isEmpty())
        assertTrue(fresh.genres.isEmpty())
        assertTrue(fresh.corrections.mutedArtists.isEmpty())
        assertTrue(fresh.corrections.boosts.isEmpty())

        // Caches and session brain were reset through the callbacks.
        assertEquals(1, cacheWipes)
        assertEquals(1, sessionResets)
        assertNull(mixes.peek())
        assertNull(nowSound.peek())
        assertNull(rise.peek())
        assertNull(soundAlike.peek())
        assertTrue(lyricMood.snapshot().isEmpty())
        assertNotNull(resetBrain)
        assertEquals(now, resetBrain!!.state.startTs)
        assertEquals(0, resetBrain!!.state.window.size)

        // Fallback path: a store without the optional reverse-wipe capability
        // zeroes session aggregates instead of leaving pre-reset evidence.
        val legacyBacking = MemoryLedgerStore()
        legacyBacking.upsertSession(sessionOf("legacy-s", now - 1000, now - 500, trackCount = 7, totalListenMs = 999.0))
        val legacyStore = object : LedgerStore by legacyBacking {}
        resetProfile(legacyStore, now)
        val legacySessions = legacyBacking.getSessions()
        assertEquals(1, legacySessions.size)
        assertEquals(0, legacySessions[0].trackCount)
        assertEquals(0.0, legacySessions[0].totalListenMs, 1e-9)
        assertEquals(legacySessions[0].startTs, legacySessions[0].endTs)
    }
}
