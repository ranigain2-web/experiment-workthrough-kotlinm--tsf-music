package com.tsf.music.core.audio

import androidx.media3.common.Player
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * P1 #84: canceling an in-flight crossfade (setting -> 0 or back-jump seek)
 * must restore the active stream volume to the current base gain and stop
 * the standby player, without clobbering higher-priority bus fades.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class Media3CrossfadeCancelTest {
    @Before
    fun setUp() {
        VolumeBus.resetForTests()
        AudioLog.resetForTests()
    }

    @After
    fun tearDown() {
        VolumeBus.resetForTests()
    }

    private fun standbyOf(engine: Media3AudioEngine): Player {
        val method = Media3AudioEngine::class.java.getDeclaredMethod("standbyPlayer")
        method.isAccessible = true
        return method.invoke(engine) as Player
    }

    @Test
    fun cancelRestoresActiveVolumeAndStopsStandbyOnSettingZeroAndSeekBack() = runBlocking {
        var crossfadeSeconds = 8
        val engine = Media3AudioEngine(
            RuntimeEnvironment.getApplication(),
            crossfadeSecondsProvider = { crossfadeSeconds },
        )
        try {
            engine.setup()
            // Higher-priority bus fade (sleep) must survive the cancel.
            VolumeBus.setFadeFactor("sleep", 0.5)
            val baseGain = VolumeBus.currentStreamGainFactor()
            assertEquals(0.5, baseGain, 1e-12)

            engine.add(
                listOf(
                    audioTrack("fade-a", duration = 200.0),
                    audioTrack("fade-b", duration = 200.0),
                ),
            )
            engine.skipTo(0, 195_000L)
            engine.updateCrossfade()

            val standby = standbyOf(engine)
            assertTrue("ramp must be in flight", engine.sessionPlayer.volume < baseGain.toFloat() - 1e-4f)
            assertTrue("standby must be audible during ramp", standby.volume > 0f)
            assertTrue(standby.playWhenReady)

            // Setting -> 0 cancels the ramp and restores the base stream gain.
            crossfadeSeconds = 0
            engine.updateCrossfade()
            assertEquals(baseGain.toFloat(), engine.sessionPlayer.volume, 1e-5f)
            assertEquals(0f, standby.volume, 0f)
            assertFalse(standby.playWhenReady)
            assertEquals(0, standby.mediaItemCount)

            // Back-jump: start a fresh ramp near the end, then seek past the
            // fade window; the cancel path must restore the active volume too.
            crossfadeSeconds = 8
            engine.skipTo(0, 195_000L)
            engine.updateCrossfade()
            assertTrue("fresh ramp must attenuate", engine.sessionPlayer.volume < baseGain.toFloat() - 1e-4f)
            engine.seekTo(1_000L)
            engine.updateCrossfade()
            assertEquals(baseGain.toFloat(), engine.sessionPlayer.volume, 1e-5f)
            assertEquals(0f, standby.volume, 0f)
            assertFalse(standby.playWhenReady)
            assertEquals(0, standby.mediaItemCount)
        } finally {
            engine.release()
        }
    }
}
