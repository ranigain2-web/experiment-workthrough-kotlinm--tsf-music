package com.tsf.music.core.audio

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** D20 — real Media3 dual-player crossfade cancel paths (Robolectric). */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class AudioMedia3EngineTest {
    @Before
    fun setUp() {
        VolumeBus.resetForTests()
        AudioLog.resetForTests()
    }

    @After
    fun tearDown() {
        VolumeBus.resetForTests()
    }

    private fun invokePlayer(engine: Media3AudioEngine, name: String): ExoPlayer {
        val method = Media3AudioEngine::class.java.getDeclaredMethod(name)
        method.isAccessible = true
        return method.invoke(engine) as ExoPlayer
    }

    private fun updateCrossfade(engine: Media3AudioEngine) {
        val method = Media3AudioEngine::class.java.getDeclaredMethod("updateCrossfade")
        method.isAccessible = true
        method.invoke(engine)
    }

    @Test
    fun D20_canceling_crossfade_on_setting_zero_restores_active_base_volume() {
        var crossfadeSeconds = 2
        val engine = Media3AudioEngine(
            RuntimeEnvironment.getApplication(),
            crossfadeSecondsProvider = { crossfadeSeconds },
        )
        try {
            runBlocking {
                engine.add(listOf(audioTrack("a", duration = 1.0), audioTrack("b", duration = 1.0)))
                engine.skipTo(0)
            }
            val active = invokePlayer(engine, "activePlayer")
            val standby = invokePlayer(engine, "standbyPlayer")

            updateCrossfade(engine)
            assertEquals(0.70710678f, active.volume, 1e-4f)
            assertEquals(0.70710678f, standby.volume, 1e-4f)

            // Settings -> 0 while a ramp is active: cancel the ramp AND
            // restore the active player's stream volume to base gain.
            crossfadeSeconds = 0
            updateCrossfade(engine)

            assertEquals(1.0f, active.volume, 1e-4f)
            assertEquals(0f, standby.volume, 0f)
            assertFalse(standby.playWhenReady)
            assertEquals(0, standby.mediaItemCount)
        } finally {
            engine.release()
        }
    }

    @Test
    fun D20_backjump_canceling_crossfade_restores_base_keeping_higher_bus_fade() {
        var crossfadeSeconds = 2
        val engine = Media3AudioEngine(
            RuntimeEnvironment.getApplication(),
            crossfadeSecondsProvider = { crossfadeSeconds },
        )
        try {
            // Sleep owns a higher-precedence fade: the cancel restore must
            // return to that base, never blindly to 1.0.
            VolumeBus.setFadeFactor("sleep", 0.5)
            runBlocking {
                engine.add(listOf(audioTrack("a", duration = 10.0), audioTrack("b", duration = 10.0)))
                engine.skipTo(0)
                engine.seekTo(9_000L)
            }
            val active = invokePlayer(engine, "activePlayer")
            val standby = invokePlayer(engine, "standbyPlayer")

            updateCrossfade(engine)
            assertEquals((0.5 * 0.70710678).toFloat(), active.volume, 1e-4f)

            // Seek back before the fade window: remaining > fade cancels
            // the ramp and must restore the active stream gain immediately.
            runBlocking { engine.seekTo(0L) }
            updateCrossfade(engine)

            assertEquals(0.5f, active.volume, 1e-4f)
            assertEquals(0f, standby.volume, 0f)
            assertFalse(standby.playWhenReady)
            assertEquals(0, standby.mediaItemCount)
        } finally {
            engine.release()
        }
    }
}
