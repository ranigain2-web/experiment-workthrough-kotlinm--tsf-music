package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * Wave 4 L5c lock tests — C44 Surprise Me.
 *
 * The four constraints: energy within ±0.1 of session (sessionEnergyOf),
 * artistAffinity < 0.1, genre outside profile top-5, safety-gated. Seed is
 * deterministic `session.id:now`; honest null when nothing qualifies.
 */
class MindbeatSurpriseMeTest {
    private val now = 1_700_000_000_000L

    private fun affinity(w: Double, source: AffinitySource = AffinitySource.ORGANIC): AffinityEntry =
        AffinityEntry(w = w, lastEventTs = now, evidenceCount = 10, source = source)

    private fun fixtureProfile(): TasteProfile {
        val p = emptyProfile(now)
        p.sessionCount = 30
        p.artists["arijit singh"] = affinity(0.9, AffinitySource.HEART)
        p.artists["sonu nigam"] = affinity(0.85, AffinitySource.HEART)
        p.genres["bollywood"] = affinity(0.9)
        p.genres["pop"] = affinity(0.7)
        p.genres["punjabi"] = affinity(0.6)
        p.genres["rock"] = affinity(0.5)
        p.genres["classical"] = affinity(0.4)
        p.genres["jazz"] = affinity(0.15)
        p.genres["afrobeat"] = affinity(0.1)
        return p
    }

    private fun fixtureSession(): SessionState {
        val brain = SessionBrain(now - 600_000L, "session-42")
        repeat(6) { brain.state.energyTrajectory.add(0.5) }
        return brain.state
    }

    private fun track(
        id: String,
        artist: String,
        title: String,
        genre: String? = null,
        explicit: Boolean = false,
    ): Track = Track(
        id = id,
        title = title,
        artist = artist,
        artwork = "",
        duration = 200.0,
        source = TrackSource.SAAVN,
        genre = genre,
        explicit = explicit,
    )

    @Test
    @DisplayName("C44: the surprise meets all four constraints and seeded pick is deterministic")
    fun c44ConstraintsAndDeterminism() {
        val profile = fixtureProfile()
        val session = fixtureSession()
        val catalog = listOf(
            track("s1", "mystery jazz trio", "midnight wanderings", "jazz"),
            track("s2", "afrobeat collective", "lagos nights", "afrobeat"),
            track("b1", "some hitmaker", "chart topper", "bollywood"),
            track("b2", "arijit singh", "the usual", "ghazal"),
            track("b3", "sukhwinder singh", "too loud", "jazz"),
        )
        val pick = pickSurprise(profile, session, catalog, SurpriseOpts(now = now, seed = "fixed-seed-1"))
        assertNotNull(pick)
        val energy = estimateFeatures(artist = pick!!.artist, title = pick.title).energy
        val sessionEnergy = sessionEnergyOf(session)
        assertTrue(abs(energy - sessionEnergy) <= SURPRISE_ENERGY_BAND + 1e-9)
        assertTrue(artistAffinity(profile, pick.artist, now) < SURPRISE_AFFINITY_FLOOR)
        assertFalse(topGenres(profile, SURPRISE_TOP_GENRE_COUNT).contains((pick.genre ?: "").lowercase()))
        assertFalse(pick.explicit)

        val again = pickSurprise(profile, session, catalog, SurpriseOpts(now = now, seed = "fixed-seed-1"))
        assertEquals(pick.id, again?.id, "same seed → same pick")
    }

    @Test
    @DisplayName("C44: each constraint independently refuses bait (genre, affinity, energy, explicit, exclude)")
    fun c44MutationBaitRefusals() {
        val profile = fixtureProfile()
        val session = fixtureSession()

        // Only top-genre track is in band ⇒ honest null.
        assertNull(
            pickSurprise(
                profile,
                session,
                listOf(
                    track("b1", "some hitmaker", "chart topper", "bollywood"),
                    track("j1", "sukhwinder singh", "too loud", "jazz"),
                    track("j2", "prateek kuhad", "too quiet", "jazz"),
                ),
                SurpriseOpts(now = now, seed = "s"),
            ),
        )

        // Only familiar artist is in band ⇒ honest null.
        assertNull(
            pickSurprise(
                profile,
                session,
                listOf(
                    track("f1", "sonu nigam", "the usual", "ghazal"),
                    track("j1", "sukhwinder singh", "too loud", "jazz"),
                ),
                SurpriseOpts(now = now, seed = "s"),
            ),
        )

        // Explicit row is dropped by filterClean.
        assertNull(
            pickSurprise(
                profile,
                session,
                listOf(track("dirty", "mystery jazz trio", "unclean anthem", "jazz", explicit = true)),
                SurpriseOpts(now = now, seed = "s"),
            ),
        )

        // Queue exclusion wins even for the sole clean qualifying row.
        assertNull(
            pickSurprise(
                profile,
                session,
                listOf(track("s1", "mystery jazz trio", "midnight wanderings", "jazz")),
                SurpriseOpts(now = now, seed = "s", excludeIds = listOf("s1")),
            ),
        )

        // Empty catalog = honest null.
        assertNull(pickSurprise(profile, session, emptyList(), SurpriseOpts(now = now, seed = "s")))
    }

    @Test
    @DisplayName("C44: default seed is session.id:now via hashSeed+mulberry32; genre-less profile passes bubble")
    fun c44DefaultSeedAndGenrelessProfile() {
        val profile = fixtureProfile()
        val session = fixtureSession()
        val catalog = listOf(
            track("s1", "mystery jazz trio", "midnight wanderings", "jazz"),
            track("s2", "afrobeat collective", "lagos nights", "afrobeat"),
        )
        val a = pickSurprise(profile, session, catalog, SurpriseOpts(now = now))
        val b = pickSurprise(profile, session, catalog, SurpriseOpts(now = now))
        assertNotNull(a)
        assertEquals(a?.id, b?.id)
        val idx = kotlin.math.floor(seededRandom(hashSeed("${session.id}:$now"))() * 2).toInt()
        assertEquals(listOf("s1", "s2")[idx], a?.id)

        val genreless = fixtureProfile()
        genreless.genres.clear()
        val noGenre = track("sg", "mystery jazz trio", "midnight wanderings", null)
        assertEquals(
            noGenre.id,
            pickSurprise(genreless, session, listOf(noGenre), SurpriseOpts(now = now, seed = "s"))?.id,
        )

        assertEquals(listOf("bollywood", "pop", "punjabi", "rock", "classical"), topGenres(profile, 5))
        assertTrue(topGenres(profile, 6).contains("jazz"))
    }

}
