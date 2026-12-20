package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.ReasonCode
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Wave 4 L5c lock tests — C47 Vibe Shift ladder (P1 #7).
 *
 * Affinity pool → seed-artist deep cuts → sound-alike from seed; every
 * served row is flagged + explained, and cancellation propagates.
 */
class MindbeatSurfacesVibeShiftTest {
    private val now = localTime(2025, 5, 16, 14, 0)

    private fun track(
        id: String,
        artist: String,
        title: String = "Song $id",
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
    )

    private fun pinEnergy(vararg rows: Triple<String, String, Double>) {
        val map = LinkedHashMap<String, BakedFeatures>()
        for ((title, artist, energy) in rows) {
            map[recordingKeyOf(title, artist)] = BakedFeatures(e = energy, v = 0.5, d = 0.5)
        }
        setFeatureTableForTests(MapFeatureTable("test", "2026-01-01", map))
    }

    @AfterEach
    fun tearDown() {
        resetFeatureTableForTests()
    }

    @Test
    @DisplayName("C47: affinity pool rows are flagged + explained and capped at 3")
    fun c47AffinityPoolFlaggedAndExplained() = runBlocking {
        pinEnergy(
            Triple("Calm One", "Top Artist", 0.25),
            Triple("Calm Two", "Top Artist", 0.30),
            Triple("Calm Three", "Top Artist", 0.35),
            Triple("Calm Four", "Top Artist", 0.40),
        )
        val profile = emptyProfile(now)
        profile.artists["top artist"] = AffinityEntry(w = 10.0, lastEventTs = now, evidenceCount = 4)
        val calls = mutableListOf<Pair<String, Int>>()
        val api = object : CatalogApi {
            override suspend fun search(query: String, limit: Int): List<Track> = emptyList()
            override suspend fun artistTracks(artist: String, limit: Int): List<Track> {
                calls.add(artist to limit)
                if (artist.lowercase() != "top artist") return emptyList()
                return listOf(
                    track("a1", "Top Artist", "Calm One"),
                    track("a2", "Top Artist", "Calm Two"),
                    track("a3", "Top Artist", "Calm Three"),
                    track("a4", "Top Artist", "Calm Four"),
                )
            }
            override suspend fun trending(limit: Int): List<Track> = emptyList()
        }
        val out = vibeShift(
            api = api,
            profile = profile,
            session = SessionBrain(now).state, // energy 0.5 → downshift window 0.08..0.45
            seed = null,
            excludeIds = emptySet(),
            now = now,
            disabled = false,
        )
        assertEquals(3, out.size)
        assertEquals("top artist" to 14, calls.first())
        for (t in out) {
            assertTrue(t.isRecommended, "${t.id} must be flagged recommended")
            assertEquals(ReasonCode.SOUND_ALIKE.wire, t.reasonCode)
            assertEquals(reasonLine(ReasonCode.SOUND_ALIKE, "Top Artist"), t.reason)
        }
    }

    @Test
    @DisplayName("C47: narrow affinity falls back to seed-artist deep cuts (flagged + explained, exclude honored)")
    fun c47DeepCutsFallback() = runBlocking {
        pinEnergy(
            Triple("Deep One", "Seed Artist", 0.95),
            Triple("Deep Two", "Seed Artist", 0.95),
            Triple("Deep Three", "Seed Artist", 0.95),
            Triple("Deep Four", "Seed Artist", 0.95),
        )
        val calls = mutableListOf<Pair<String, Int>>()
        val api = object : CatalogApi {
            override suspend fun search(query: String, limit: Int): List<Track> = emptyList()
            override suspend fun artistTracks(artist: String, limit: Int): List<Track> {
                calls.add(artist to limit)
                if (artist != "Seed Artist") return emptyList()
                return listOf(
                    track("d1", "Seed Artist", "Deep One"),
                    track("d2", "Seed Artist", "Deep Two"),
                    track("d3", "Seed Artist", "Deep Three"),
                    track("d4", "Seed Artist", "Deep Four"),
                )
            }
            override suspend fun trending(limit: Int): List<Track> = emptyList()
        }
        val seed = track("seed", "Seed Artist, Featured", "Seed Song")
        val out = vibeShift(
            api = api,
            profile = emptyProfile(now),
            session = SessionBrain(now).state, // downshift window rejects 0.95 affinity rows
            seed = seed,
            excludeIds = setOf("d1"),
            now = now,
            disabled = false,
        )
        assertTrue(calls.contains("Seed Artist" to 14), "affinity ladder tried seed artist at 14: $calls")
        assertTrue(calls.contains("Seed Artist" to 6), "deep-cut ladder retried seed artist at 6: $calls")
        assertEquals(listOf("d2", "d3", "d4"), out.map { it.id })
        for (t in out) {
            assertTrue(t.isRecommended, "${t.id} must be flagged recommended")
            assertEquals(ReasonCode.SOUND_ALIKE.wire, t.reasonCode)
            assertEquals(reasonLine(ReasonCode.SOUND_ALIKE, "Seed Artist"), t.reason)
        }
    }

    @Test
    @DisplayName("C47: sound-alike bottom rung decorates raw callback rows with flag + reason and honors excludes")
    fun c47SoundAlikeRungDecorated() = runBlocking {
        val api = object : CatalogApi {
            override suspend fun search(query: String, limit: Int): List<Track> = emptyList()
            override suspend fun artistTracks(artist: String, limit: Int): List<Track> = emptyList()
            override suspend fun trending(limit: Int): List<Track> = emptyList()
        }
        val raw1 = track("raw-1", "Other Artist", "Raw One")
        val raw2 = track("raw-2", "Other Artist", "Raw Two")
        assertFalse(raw1.isRecommended)
        assertNull(raw1.reasonCode)
        assertNull(raw1.reason)
        var soundAlikeCount = -1
        val out = vibeShift(
            api = api,
            profile = emptyProfile(now),
            session = SessionBrain(now).state,
            seed = track("seed", "Seed Artist, Featured", "Seed Song"),
            excludeIds = setOf("raw-2"),
            now = now,
            disabled = false,
            soundAlike = { _, count ->
                soundAlikeCount = count
                listOf(raw1, raw2)
            },
        )
        assertEquals(3, soundAlikeCount)
        assertEquals(listOf("raw-1"), out.map { it.id })
        val t = out.single()
        assertTrue(t.isRecommended)
        assertEquals(ReasonCode.SOUND_ALIKE.wire, t.reasonCode)
        assertEquals(reasonLine(ReasonCode.SOUND_ALIKE, "Seed Artist"), t.reason)
    }

    @Test
    @DisplayName("C47: kill switch returns empty without catalog calls; CancellationException propagates")
    fun c47KillSwitchAndCancellation() = runBlocking {
        var calls = 0
        val disabledApi = object : CatalogApi {
            override suspend fun search(query: String, limit: Int): List<Track> {
                calls += 1
                return emptyList()
            }
            override suspend fun artistTracks(artist: String, limit: Int): List<Track> {
                calls += 1
                return emptyList()
            }
            override suspend fun trending(limit: Int): List<Track> = emptyList()
        }
        val gated = vibeShift(
            api = disabledApi,
            profile = emptyProfile(now),
            session = null,
            seed = track("seed", "Seed Artist", "Seed Song"),
            excludeIds = emptySet(),
            now = now,
            disabled = true,
        )
        assertTrue(gated.isEmpty())
        assertEquals(0, calls)

        val profile = emptyProfile(now)
        profile.artists["top artist"] = AffinityEntry(w = 10.0, lastEventTs = now, evidenceCount = 4)
        val cancel = CancellationException("vibe-shift-cancel")
        val cancellingApi = object : CatalogApi {
            override suspend fun search(query: String, limit: Int): List<Track> = emptyList()
            override suspend fun artistTracks(artist: String, limit: Int): List<Track> = throw cancel
            override suspend fun trending(limit: Int): List<Track> = emptyList()
        }
        val thrown = try {
            vibeShift(
                api = cancellingApi,
                profile = profile,
                session = SessionBrain(now).state,
                seed = null,
                excludeIds = emptySet(),
                now = now,
                disabled = false,
            )
            null
        } catch (e: CancellationException) {
            e
        }
        assertTrue(thrown === cancel, "CancellationException must propagate unchanged")
    }
}
