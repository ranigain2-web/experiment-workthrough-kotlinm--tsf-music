package com.tsf.music.core.audio

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** D39/D40/D41/D42 — cinema flight, ownership, mini display, haptics. */
class AudioCinemaHapticsTest {
    @BeforeEach
    fun reset() {
        CinemaCore.resetForTests()
        HapticsCore.resetHapticsHydrationForTests()
        VolumeBus.resetForTests()
    }

    @Test
    fun D39_cinema_flight_plan_decision_table_and_ttl() {
        val plan = CinemaCore.planCinemaFlight(
            ArtRect(0.0, 0.0, 100.0, 100.0),
            ArtRect(400.0, 400.0, 200.0, 200.0),
        )
        assertEquals(-450.0, plan.dx0, 1e-12)
        assertEquals(-450.0, plan.dy0, 1e-12)
        assertEquals(0.5, plan.scale0, 1e-12)
        assertEquals(340L, CinemaConfig.DURATION_MS)
        assertEquals(320L, CinemaConfig.DOUBLE_TAP_WINDOW_MS)

        assertTrue(CinemaCore.shouldFly(true, false, false, true))
        assertTrue(!CinemaCore.shouldFly(false, false, false, true))
        assertTrue(!CinemaCore.shouldFly(true, true, false, true))
        assertTrue(!CinemaCore.shouldFly(true, false, true, true))
        assertTrue(!CinemaCore.shouldFly(true, false, false, false))

        assertEquals(FlightAction.WAIT, CinemaCore.flightStartDecision(false, false, false, false))
        assertEquals(FlightAction.START, CinemaCore.flightStartDecision(true, false, false, false))
        assertEquals(FlightAction.SKIP, CinemaCore.flightStartDecision(true, false, true, false))
        assertEquals(FlightAction.SKIP, CinemaCore.flightStartDecision(true, true, false, false))
        assertEquals(FlightAction.SKIP, CinemaCore.flightStartDecision(true, false, false, true))

        val rect = ArtRect(0.0, 0.0, 40.0, 40.0)
        CinemaCore.armFlight("uri", rect, now = 1_000L)
        val consumed = CinemaCore.consumeFlight(1_000L)
        assertNotNull(consumed)
        assertNull(CinemaCore.consumeFlight(1_001L)) // consume once, never replay
        CinemaCore.armFlight("uri", rect, now = 5_000L)
        assertNull(CinemaCore.consumeFlight(5_000L + CinemaConfig.ARM_TTL_MS + 1L)) // stale
        CinemaCore.armFlight("first", rect, now = 10_000L)
        CinemaCore.armFlight("second", rect, now = 10_000L + 320L) // double-tap ignored
        assertEquals("first", CinemaCore.consumeFlight(10_001L)?.uri)
    }

    @Test
    fun D40_exactly_one_ownership_per_transition() {
        assertTrue(OwnershipCore.providerOwnsTransition("active", "a", null))
        assertTrue(!OwnershipCore.providerOwnsTransition("active", "a", "a"))
        assertTrue(!OwnershipCore.providerOwnsTransition("background", "a", null))
        assertTrue(!OwnershipCore.providerOwnsTransition("active", "", null))
        assertTrue(OwnershipCore.serviceOwnsTransition("background"))
        assertTrue(!OwnershipCore.serviceOwnsTransition("active"))
        // for a real transition exactly one of the two owns it
        for (state in listOf("active", "background", null)) {
            val provider = OwnershipCore.providerOwnsTransition(state, "a", "b")
            val service = OwnershipCore.serviceOwnsTransition(state)
            assertEquals(1, listOf(provider, service).count { it })
        }
    }

    @Test
    fun D41_mini_display_real_active_beats_optimistic_plant() {
        val real = MiniModelCore.miniDisplay("real", "planted")
        assertEquals("real", real.shown)
        assertEquals(false, real.tuning)
        val tuning = MiniModelCore.miniDisplay(null, "planted")
        assertEquals("planted", tuning.shown)
        assertEquals(true, tuning.tuning)
        assertTrue(MiniModelCore.miniDisplay<String>(null, null).shown == null)
        assertTrue(MiniModelCore.isDoubleTap(1_320L, 1_000L))
        assertTrue(!MiniModelCore.isDoubleTap(1_321L, 1_000L))
        assertTrue(!MiniModelCore.isDoubleTap(1_000L, 0L))
    }

    @Test
    fun D42_hydration_gate_genre_modes_and_beat_intervals() {
        val settings = HapticsSettings(lastBeatIndex = -1, genreMode = HapticGenreMode.UNIFORM)
        // silent until hydration settles
        assertNull(HapticsCore.hapticEvent(HapticAction.HEART_TAP, HapticTrackInput(), 0.0, settings))
        HapticsCore.markHapticsHydrated()
        assertTrue(HapticsCore.isHapticsHydrated())

        assertEquals(
            HapticSpec.Impact("medium"),
            HapticsCore.hapticEvent(HapticAction.HEART_TAP, HapticTrackInput(), 0.0, settings)?.spec,
        )
        assertEquals(
            HapticSpec.Notification("success"),
            HapticsCore.hapticEvent(HapticAction.CRATE_GENERATE, HapticTrackInput(), 0.0, settings)?.spec,
        )
        assertEquals(
            HapticSpec.Notification("success"),
            HapticsCore.hapticEvent(HapticAction.BOOKMARK_SAVE, HapticTrackInput(), 0.0, settings)?.spec,
        )
        assertNull(
            HapticsCore.hapticEvent(
                HapticAction.HEART_TAP,
                HapticTrackInput(),
                0.0,
                settings.copy(reducedHaptics = true),
            ),
        )

        assertEquals(857.0, HapticsConfig.BEAT_INTERVAL_MS["slow"])
        assertEquals(667.0, HapticsConfig.BEAT_INTERVAL_MS["mid"])
        assertEquals(500.0, HapticsConfig.BEAT_INTERVAL_MS["fast"])
        val mid = HapticTrackInput(tempoClass = AudioTempoClass.MID, genre = "pop")
        val beat = HapticsCore.hapticEvent(HapticAction.BEAT_TICK, mid, 667.0, settings)
        assertEquals(1, beat?.beatIndex)
        assertEquals(HapticSpec.Impact("light"), beat?.spec)
        assertNull(
            HapticsCore.hapticEvent(
                HapticAction.BEAT_TICK, mid, 667.0, settings.copy(lastBeatIndex = 1),
            ),
        )
        assertNull(
            HapticsCore.hapticEvent(
                HapticAction.BEAT_TICK, mid, 100.0, settings.copy(lastBeatIndex = -1),
            ),
        )

        val auto = settings.copy(genreMode = HapticGenreMode.AUTO)
        assertNull(HapticsCore.hapticEvent(
            HapticAction.BEAT_TICK,
            HapticTrackInput(AudioTempoClass.MID, "lofi"),
            667.0,
            auto,
        ))
        assertNull(HapticsCore.hapticEvent(
            HapticAction.BEAT_TICK,
            HapticTrackInput(AudioTempoClass.FAST, "edm"),
            500.0, // beatIndex 1, 1%4 not in EDM's [0]
            auto,
        ))
        assertEquals(
            HapticSpec.Impact("heavy"),
            HapticsCore.hapticEvent(
                HapticAction.BEAT_TICK,
                HapticTrackInput(AudioTempoClass.FAST, "edm"),
                2_000.0, // beatIndex 4, 4%4=0 → EDM fires heavy
                auto,
            )?.spec,
        )
        assertEquals(HapticGenreMode.AUTO, HapticGenreMode.parse("garbage-mode"))
        assertEquals(HapticGenreMode.OFF, HapticGenreMode.parse("off"))
        assertNull(HapticsCore.hapticEvent(
            HapticAction.BEAT_TICK, mid, 667.0,
            settings.copy(genreMode = HapticGenreMode.OFF),
        ))
        assertEquals(emptyList<Int>(), HapticsCore.hapticPattern("lofi", AudioTempoClass.MID).fireOn)
        assertEquals(listOf(0), HapticsCore.hapticPattern("edm", AudioTempoClass.FAST).fireOn)
        assertEquals(listOf(0, 2), HapticsCore.hapticPattern("bollywood", AudioTempoClass.MID).fireOn)
    }
}
