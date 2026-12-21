package com.tsf.music

import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.media3.session.MediaController
import com.tsf.music.core.audio.SharedPrefsKeyValueStore
import com.tsf.music.core.audio.persistQueueNow
import com.tsf.music.core.model.EventType
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.NetworkRuntime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.Duration

/**
 * #75 — real production wiring for [TsfPlaybackService]:
 * app boot connects via Media3 SessionToken/MediaController and restores the
 * persisted queue through `PlayerControllerCore.boot()`, while the actual
 * MediaSessionService runs its headless init, 1s tick, error recovery and
 * queue-end autoplay triggers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AppPlaybackServiceWiringTest {

    private var serviceController: ServiceController<TsfPlaybackService>? = null

    @Before
    fun setUp() {
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ -> throw IOException("service offline lab") }
    }

    @After
    fun tearDown() {
        serviceController?.destroy()
        serviceController = null
        TsfContainer.resetForTests()
        NetworkRuntime.fetchImpl = null
    }

    private fun serviceTrack(
        id: String,
        recommended: Boolean = false,
    ): Track = Track(
        id = id,
        title = "Song $id",
        artist = "Artist $id",
        artwork = "https://art/$id.jpg",
        duration = 200.0,
        source = TrackSource.SAAVN,
        artistId = "artist-$id",
        streamUrl = "https://stream/$id/audio.mp4",
        isRecommended = recommended,
    )

    private fun pumpUntil(timeoutMs: Long = 5_000L, condition: () -> Boolean) {
        val main = Shadows.shadowOf(Looper.getMainLooper())
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            main.idle()
            main.idleFor(Duration.ofMillis(25))
            Thread.sleep(10)
        }
        assertTrue("condition not met within ${timeoutMs}ms", condition())
    }

    @Test
    fun bootConnectsRealPlaybackServiceAndRestoresPersistedQueue() {
        val app = RuntimeEnvironment.getApplication()
        val persistedTracks = listOf(serviceTrack("svc-persist-1"), serviceTrack("svc-persist-2"))
        runBlocking {
            assertTrue(
                persistQueueNow(
                    SharedPrefsKeyValueStore(app, "tsf.store.v1"),
                    persistedTracks,
                    "svc-persist-1",
                ),
            )
        }

        val runtime = TsfContainer.init(app)
        assertTrue(runtime.audio.controller.ui.value.queue.isEmpty())

        val controller = Robolectric.buildService(
            TsfPlaybackService::class.java,
            Intent(app, TsfPlaybackService::class.java),
        ).create()
        serviceController = controller
        val binder = controller.get().onBind(Intent("androidx.media3.session.MediaSessionService"))
        assertNotNull("real MediaSessionService must expose its session binder", binder)
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, TsfPlaybackService::class.java),
            binder!!,
        )

        runBlocking { runtime.refreshAtBoot() }

        val restored = runtime.audio.controller.ui.value
        assertEquals(listOf("svc-persist-1", "svc-persist-2"), restored.queue.map { it.id })
        assertNull(restored.active)
        assertEquals("svc-persist-1", runtime.audio.controller.restoredActiveIdSnapshot)

        pumpUntil { runtime.playbackService.controller?.isConnected == true }
        val mediaController: MediaController? = runtime.playbackService.controller
        assertNotNull(mediaController)
        assertNull(runtime.playbackService.lastError)
        assertEquals(
            app.packageName,
            mediaController!!.connectedToken?.packageName,
        )
        assertEquals(1, mediaController.playbackState)
        assertTrue(Shadows.shadowOf(app).boundServiceConnections.isNotEmpty())
    }

    @Test
    fun realServiceLoopRunsHeadlessTickAndQueueEndedCallbacks() {
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        val main = Shadows.shadowOf(Looper.getMainLooper())
        val controller = Robolectric.buildService(TsfPlaybackService::class.java).create()
        serviceController = controller
        main.idle()
        pumpUntil { runtime.audio.serviceCore.headlessInitialized }

        val recommended = serviceTrack("svc-rec", recommended = true)
        runBlocking {
            runtime.audio.engine.add(listOf(recommended))
            runtime.audio.engine.skipTo(0)
        }

        // Advance the real 1s service loop past its first PLAYBACK_TICK_MS.
        main.idleFor(Duration.ofMillis(1_200))
        pumpUntil { runtime.audio.serviceCore.lastTrackId == "svc-rec" }
        assertEquals(1, runtime.audio.serviceCore.radioServedSnapshot)
        assertTrue(runtime.audio.serviceCore.radioListenRatioCount >= 1)
        assertEquals(200_000L, runtime.audio.controller.progress.value.durationMs)

        runtime.audio.engine.onQueueEnded?.invoke()
        pumpUntil { runtime.audio.serviceCore.radioServedSnapshot == 0 }
        assertTrue(
            runBlocking {
                runtime.ledgerStore.getEvents().any { it.type == EventType.STATION_ENDED }
            },
        )
    }

    @Test
    fun realServiceErrorCallbackSkipsDeadTrackThroughServiceCore() {
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        val main = Shadows.shadowOf(Looper.getMainLooper())
        val controller = Robolectric.buildService(TsfPlaybackService::class.java).create()
        serviceController = controller
        main.idle()

        runBlocking {
            runtime.audio.engine.add(
                listOf(serviceTrack("svc-dead"), serviceTrack("svc-next")),
            )
            runtime.audio.engine.skipTo(0)
        }
        assertEquals(0, runBlocking { runtime.audio.engine.getActiveIndex() })

        val onError = runtime.audio.engine.onPlaybackError
        assertNotNull("service must install engine error callback", onError)
        onError!!.invoke()

        pumpUntil { runBlocking { runtime.audio.engine.getActiveIndex() } == 1 }
        assertEquals(1, runBlocking { runtime.audio.engine.getActiveIndex() })
        assertFalse(runtime.audio.serviceCore.refreshing)
    }
}
