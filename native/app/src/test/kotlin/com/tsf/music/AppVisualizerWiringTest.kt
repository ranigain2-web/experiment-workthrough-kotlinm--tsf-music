package com.tsf.music

import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.feature.core.player.VisualizerSettings
import com.tsf.music.feature.core.player.VisualizerSpec
import com.tsf.music.feature.core.player.visualizerState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Issue #73 — the Player's pseudo-visualizer must receive real proxy
 * features from the shipped env (TS `Mindbeat.featuresForTrack` parity),
 * not the permanent `null` that pins every render to the calm wash.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class AppVisualizerWiringTest {

    @After
    fun tearDown() {
        TsfContainer.resetForTests()
        com.tsf.music.core.network.NetworkRuntime.fetchImpl = null
    }

    private fun track(
        id: String = "v1",
        title: String = "Kesariya",
        artist: String = "Arijit Singh",
    ) = Track(
        id = id,
        title = title,
        artist = artist,
        artwork = "https://art/$id",
        duration = 268.0,
        source = TrackSource.SAAVN,
        album = "Brahmastra",
        genre = "Bollywood",
    )

    @Test
    fun productionPlaybackEnvSuppliesRealVisualizerFeatures() {
        com.tsf.music.core.network.NetworkRuntime.fetchImpl =
            com.tsf.music.core.network.FetchFn { _, _, _ ->
                throw java.io.IOException("visualizer lab offline")
            }
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())

        val features = runtime.playback.visualizerFeatures(track())
        assertNotNull("production env must supply visualizer features (TS featuresForTrack parity)", features)
        val real = features!!

        val state = visualizerState(
            real,
            0.0,
            VisualizerSettings(reducedMotion = false, hasBakedFeatures = true),
        )
        assertNotEquals(
            "non-null features must leave the calm wash amplitude",
            VisualizerSpec.WASH_AMPLITUDE,
            state.amplitude,
            0.0,
        )
        assertNotEquals(
            "non-null features must leave the calm wash speed",
            VisualizerSpec.WASH_SPEED,
            state.speed,
            0.0,
        )
        assertEquals(real.valence, state.valenceBias, 1e-9)
    }

    @Test
    fun emptyTitleOrArtistStaysHonestNull() {
        com.tsf.music.core.network.NetworkRuntime.fetchImpl =
            com.tsf.music.core.network.FetchFn { _, _, _ ->
                throw java.io.IOException("visualizer lab offline")
            }
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())

        assertNull(runtime.playback.visualizerFeatures(track(title = "")))
        assertNull(runtime.playback.visualizerFeatures(track(artist = "   ")))
    }
}
