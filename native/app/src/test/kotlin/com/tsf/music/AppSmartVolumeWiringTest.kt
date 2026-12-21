package com.tsf.music

import com.tsf.music.core.audio.VolumeBus
import com.tsf.music.core.mindbeat.BakedFeatures
import com.tsf.music.core.mindbeat.MapFeatureTable
import com.tsf.music.core.mindbeat.recordingKeyOf
import com.tsf.music.core.mindbeat.resetFeatureTableForTests
import com.tsf.music.core.mindbeat.setFeatureTableForTests
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.NetworkRuntime
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * D24 production wiring gate:
 * - toggling Smart Volume OFF mid-track re-applies exactly 1.0 on VolumeBus
 *   and the player writer immediately (not at the next track transition),
 * - toggling ON mid-track re-applies the current track's energy curve
 *   immediately.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class AppSmartVolumeWiringTest {

    @Before
    fun setUp() {
        VolumeBus.resetForTests()
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ -> throw IOException("smart-volume offline lab") }
    }

    @After
    fun tearDown() {
        VolumeBus.resetForTests()
        resetFeatureTableForTests()
        NetworkRuntime.fetchImpl = null
        TsfContainer.resetForTests()
    }

    private suspend fun awaitUntil(
        timeoutMs: Long = 5_000L,
        condition: suspend () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(20L)
        }
    }

    private fun bangerTrack(): Track = Track(
        id = "sv-banger",
        title = "Club Banger",
        artist = "High Energy Artist",
        artwork = "https://art/sv-banger.jpg",
        duration = 200.0,
        source = TrackSource.SAAVN,
        artistId = "artist-sv",
        saavnId = "sv-banger",
        streamUrl = "https://stream/sv-banger/audio.mp4",
    )

    @Test
    fun smartVolumeToggleAppliesAndClearsInstantlyWhileTrackPlays() = runBlocking {
        val track = bangerTrack()
        setFeatureTableForTests(
            MapFeatureTable(
                "test",
                "2026-12-21",
                mapOf(recordingKeyOf(track.title, track.artist) to BakedFeatures(e = 1.0, v = 0.5, d = 0.5)),
            ),
        )
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        runtime.warmUp()
        runtime.setAppState("active")

        val originalWriter = VolumeBus.writer
        val writes = ArrayList<Double>()
        VolumeBus.writer = { value ->
            writes.add(value)
            originalWriter(value)
        }
        try {
            assertEquals(1, runtime.audio.controller.playQueue(listOf(track), 0))
            awaitUntil { runtime.audio.controller.ui.value.active?.id == track.id }
            // The active-track effect (audio application) is delivered through
            // the controller's transition channel after `active` flips, so
            // wait for the curve before asserting the applied bus state.
            awaitUntil {
                kotlin.math.abs(VolumeBus.currentSmartVolumeMultiplier() - 0.82) < 1e-9
            }
            assertEquals(0.82, VolumeBus.currentSmartVolumeMultiplier(), 1e-9)
            assertEquals(0.82, VolumeBus.currentWrittenVolume(), 1e-9)

            // OFF: store flips and the live multiplier + player writer become
            // exactly 1.0 in the same call, with no track transition.
            runtime.playback.setSmartVolume(false)
            assertEquals(false, runtime.store.getSmartVolumeSetting())
            assertEquals(1.0, VolumeBus.currentSmartVolumeMultiplier(), 1e-9)
            assertEquals(1.0, VolumeBus.currentWrittenVolume(), 1e-9)
            assertEquals(1.0, writes.last(), 1e-9)
            assertEquals(track.id, runtime.audio.controller.ui.value.active?.id)

            // ON: the current track's high-energy curve is restored immediately.
            runtime.playback.setSmartVolume(true)
            assertEquals(true, runtime.store.getSmartVolumeSetting())
            assertEquals(0.82, VolumeBus.currentSmartVolumeMultiplier(), 1e-9)
            assertEquals(0.82, VolumeBus.currentWrittenVolume(), 1e-9)
            assertEquals(0.82, writes.last(), 1e-9)
            assertEquals(track.id, runtime.audio.controller.ui.value.active?.id)
        } finally {
            VolumeBus.writer = originalWriter
        }
    }
}
