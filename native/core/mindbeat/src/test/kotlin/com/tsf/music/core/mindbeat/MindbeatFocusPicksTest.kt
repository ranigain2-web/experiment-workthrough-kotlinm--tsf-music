package com.tsf.music.core.mindbeat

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
 * Wave 4 L5c lock tests — C46 Focus Picks.
 *
 * Baked-gated pool (e ≤ 0.45), muted-artist pool/row filtering, search
 * fallback "lofi focus study instrumental" (requireBaked=false), and
 * never-smuggling of unbaked rows during the artist pool pass.
 */
class MindbeatFocusPicksTest {
    private val now = localTime(2025, 5, 16, 14, 0)

    @AfterEach
    fun tearDown() {
        resetFeatureTableForTests()
    }

    private fun pinFeatures(vararg rows: Triple<String, String, Double>) {
        val map = LinkedHashMap<String, BakedFeatures>()
        for ((title, artist, energy) in rows) {
            map[recordingKeyOf(title, artist)] = BakedFeatures(e = energy, v = 0.5, d = 0.5)
        }
        setFeatureTableForTests(MapFeatureTable("test", "2026-01-01", map))
    }

    private fun track(
        id: String,
        title: String,
        artist: String,
        explicit: Boolean = false,
    ): Track = Track(
        id = id,
        title = title,
        artist = artist,
        artwork = "",
        duration = 200.0,
        source = TrackSource.SAAVN,
        explicit = explicit,
    )

    private class FakeCatalog(
        private val artistFn: (String, Int) -> List<Track>,
        private val searchFn: (String, Int) -> List<Track>,
    ) : CatalogApi {
        val artistCalls = mutableListOf<Pair<String, Int>>()
        val searchCalls = mutableListOf<Pair<String, Int>>()

        override suspend fun search(query: String, limit: Int): List<Track> {
            searchCalls.add(query to limit)
            return searchFn(query, limit)
        }

        override suspend fun artistTracks(artist: String, limit: Int): List<Track> {
            artistCalls.add(artist to limit)
            return artistFn(artist, limit)
        }

        override suspend fun trending(limit: Int): List<Track> = emptyList()
    }

    @Test
    @DisplayName("C46: pool is seed-first then profile artists, muted removed, deduped case-insensitively")
    fun c46ArtistPool() {
        val pool = buildFocusArtistPool(
            FocusArtistInput(
                seedArtist = "Badshah",
                topArtists = listOf("Arijit Singh", "Pritam", "ARIJIT SINGH", "Dua Lipa"),
                mutedArtists = listOf("badshah", "DUA LIPA"),
            ),
        )
        assertEquals(listOf("Arijit Singh", "Pritam"), pool)

        assertTrue(isMutedRow("Badshah, Arijit Singh", listOf("badshah")))
        assertFalse(isMutedRow("Arijit Singh & Badshah", listOf("badshah")))
        assertFalse(isMutedRow("Shreya Ghoshal", emptyList()))
        assertEquals("Arijit Singh", primaryArtistOfRow("  Arijit Singh & Badshah"))
    }

    @Test
    @DisplayName("C46: baked-required pool admits only baked e≤0.45, clean rows; unbaked/banger/muted/explicit/dupe refused")
    fun c46BakedPoolCeiling() {
        pinFeatures(
            Triple("Calm One", "Seed Artist", 0.25),
            Triple("Calm Two", "Seed Artist", 0.45),
            Triple("Banger", "Seed Artist", 0.46),
            Triple("Top Pick", "Top Artist", 0.20),
        )
        val profile = emptyProfile(now)
        profile.artists["top artist"] = AffinityEntry(w = 6.0, lastEventTs = now, evidenceCount = 4)
        profile.corrections.mutedArtists.add("muted artist")

        val catalog = FakeCatalog(
            artistFn = { artist, _ ->
                when (artist.lowercase()) {
                    "seed artist" -> listOf(
                        track("c1", "Calm One", "Seed Artist"),
                        track("bad-energy", "Banger", "Seed Artist"),
                        track("unbaked", "Unbaked Mystery", "Seed Artist"),
                        track("explicit", "Calm One", "Seed Artist", explicit = true),
                        track("c1-dupe", "Calm One", "Seed Artist"),
                        track("m-me", "Calm Two", "Muted Artist"),
                    )
                    "top artist" -> listOf(
                        track("t1", "Top Pick", "Top Artist"),
                        track("c2", "Calm Two", "Seed Artist"),
                        track("too-baked", "Banger", "Top Artist"),
                    )
                    else -> emptyList()
                }
            },
            searchFn = { _, _ -> error("fallback must not run when pool is non-empty") },
        )
        val seed = track("seed", "Unbaked Seed", "Seed Artist")
        val out = runBlocking { focusPicks(catalog, profile, seed, now, disabled = false) }
        // Seed Artist pool is seed first → top artist. c2 is same recordingKey as Calm Two? No: c2 title Calm Two artist Seed Artist, not Top Artist → kept.
        assertEquals(listOf("c1", "t1", "c2"), out.map { it.id })
        assertTrue(catalog.searchCalls.isEmpty())
        for (t in out) {
            if (lookupBakedFeatures(title = t.title, artist = t.artist) == null) {
                throw AssertionError("unbaked row smuggled into pool pass: ${t.id}")
            }
        }
        assertFalse(out.any { it.explicit })
    }

    @Test
    @DisplayName("C46: dry pool falls back to exact lofi search with requireBaked=false while e>0.45 still refused")
    fun c46SearchFallback() {
        pinFeatures(
            Triple("Fallback Calm", "Fallback Artist", 0.30),
            Triple("Fallback Banger", "Fallback Artist", 0.90),
        )
        val catalog = FakeCatalog(
            artistFn = { _, _ ->
                listOf(
                    track("unbaked-a", "Unbaked Mystery", "Seed Artist"),
                    track("baked-loud", "Fallback Banger", "Seed Artist"),
                )
            },
            searchFn = { _, _ ->
                listOf(
                    track("fb-calm", "Fallback Calm", "Fallback Artist"),
                    track("fb-banger", "Fallback Banger", "Fallback Artist"),
                    track("fb-unbaked", "Unbaked Fallback", "Mystery Artist"),
                    track("fb-explicit", "Unbaked Fallback", "Other Artist", explicit = true),
                )
            },
        )
        val out = runBlocking {
            focusPicks(catalog, emptyProfile(now), track("seed", "x", "Seed Artist"), now, disabled = false)
        }
        assertEquals(listOf("fb-calm", "fb-unbaked"), out.map { it.id })
        assertEquals(listOf("lofi focus study instrumental" to Focus.PICKS_COUNT), catalog.searchCalls)
    }

    @Test
    @DisplayName("C46: kill switch returns empty without any catalog calls")
    fun c46KillSwitch() {
        val catalog = FakeCatalog(
            artistFn = { _, _ -> error("must not call artists when disabled") },
            searchFn = { _, _ -> error("must not search when disabled") },
        )
        val out = runBlocking {
            focusPicks(catalog, emptyProfile(now), track("seed", "x", "Seed Artist"), now, disabled = true)
        }
        assertTrue(out.isEmpty())
        assertTrue(catalog.artistCalls.isEmpty())
        assertTrue(catalog.searchCalls.isEmpty())
    }
}
