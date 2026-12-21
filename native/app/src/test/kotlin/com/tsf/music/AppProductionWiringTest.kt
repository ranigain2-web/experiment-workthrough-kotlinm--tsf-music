package com.tsf.music

import com.tsf.music.core.audio.Media3AudioEngine
import com.tsf.music.core.audio.PlaybackServiceCore
import com.tsf.music.core.audio.PlayerControllerCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Issues #24 + #9 — the app ships the real production graph: the real
 * Media3 audio engine, the real MINDBEAT ledger/store/bandit/session/
 * kill-switch, the real search engine deps, the real data sources, the real
 * playback env and every L5c surface's production caller.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class AppProductionWiringTest {

    @Test
    fun productionGraphInstantiatesEveryRealEngine() {
        com.tsf.music.core.network.NetworkRuntime.fetchImpl =
            com.tsf.music.core.network.FetchFn { _, _, _ -> throw java.io.IOException("wiring offline lab") }
        try {
            val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())

            // Real audio stack.
            assertTrue(runtime.audio.engine is Media3AudioEngine)
            assertNotNull(runtime.audio.engine.sessionPlayer)
            assertTrue(runtime.audio.controller is PlayerControllerCore)
            assertTrue(runtime.audio.serviceCore is PlaybackServiceCore)
            assertNotNull(runtime.audio.queueSaver)

            // Real ledger family over the shipped SQLite file.
            assertTrue(runtime.ledgerStore is SqliteLedgerStore)
            assertTrue(kotlinx.coroutines.runBlocking { runtime.ledgerStore.getEvents().isEmpty() })

            // Real bandit + kill switch + session brain.
            assertNotNull(runtime.bandit)
            assertNotNull(runtime.killSwitch)
            assertNotNull(runtime.session.state)

            // Real search engine deps + catalog + sources.
            assertTrue(runtime.searchDeps is AppSearchDeps)
            assertTrue(runtime.catalog is AppCatalogApi)
            assertTrue(runtime.homeSource is AppHomeSource)
            assertTrue(runtime.searchSource is AppSearchSource)
            assertTrue(runtime.librarySource is AppLibrarySource)
            assertTrue(runtime.crateSource is AppCrateSource)

            // Real playback env over the same engine the service drives.
            assertTrue(runtime.playback is AppPlaybackEnv)
            assertTrue(runtime.playback.controller is AppPlayerController)

            // Real content adapters + artwork pipeline.
            assertTrue(runtime.memoryService is com.tsf.music.feature.core.library.MemoryTagsService)
            assertTrue(runtime.bookmarks is com.tsf.music.feature.core.player.BookmarkService)
            assertTrue(runtime.paletteSource is AppPaletteSource)
            assertTrue(runtime.imageLoader is AppImageLoader)
            assertTrue(runtime.aiImageLoader is AppAiImageLoader)
            assertTrue(runtime.genreImageLoader is AppGenreImageLoader)
        } finally {
            TsfContainer.resetForTests()
            com.tsf.music.core.network.NetworkRuntime.fetchImpl = null
        }
    }

    @Test
    fun warmUpBootsLedgerKillSwitchBanditAndProfileSnapshot() {
        com.tsf.music.core.network.NetworkRuntime.fetchImpl =
            com.tsf.music.core.network.FetchFn { _, _, _ -> throw java.io.IOException("wiring offline lab") }
        try {
            val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
            kotlinx.coroutines.runBlocking { runtime.warmUp() }
            // The profile snapshot path is live and the warm boot is honest
            // about a cold ledger (an empty profile, never a fake one).
            assertEquals(0, runtime.profile.value.artists.size)
            assertEquals(false, runtime.brainDisabled)
        } finally {
            TsfContainer.resetForTests()
            com.tsf.music.core.network.NetworkRuntime.fetchImpl = null
        }
    }

    @Test
    fun serviceGraphDelegatesToTheSameControllerAndEngine() {
        val appDir = java.io.File(System.getProperty("tsf.app.dir") ?: ".")
        val service = java.io.File(appDir, "src/main/kotlin/com/tsf/music/TsfPlaybackService.kt").readText()
        // The MediaSessionService drives the SAME container audio graph:
        // one engine, one controller, one service core (G5 single owner).
        assertTrue(service.contains("TsfContainer.init(applicationContext)"))
        assertTrue(service.contains("MediaSession.Builder(this, audio.engine.sessionPlayer)"))
        assertTrue(service.contains("serviceCore.onTick("))
        assertTrue(service.contains("audio.engine.onPlaybackError"))
        assertTrue(service.contains("audio.engine.onQueueEnded"))
        val manifest = java.io.File(appDir, "src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:name=\".TsfPlaybackService\""))
        assertTrue(manifest.contains("android:foregroundServiceType=\"mediaPlayback\""))
    }
}
