package com.tsf.music

import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.Corrections
import com.tsf.music.core.mindbeat.TrustKeys
import com.tsf.music.core.mindbeat.artistAffinity
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.mindbeat.topArtists
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.NetworkRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * App-level production playback feedback gates:
 * - #70: corrections normalize keys like TS, boost ×2, atomic writes, honest failure.
 * - #74: real playback transitions finalize listens into session/bandit/profile.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class AppPlaybackFeedbackTest {

    @Before
    fun setUp() {
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ -> throw IOException("feedback offline lab") }
    }

    @After
    fun tearDown() {
        TsfContainer.resetForTests()
        NetworkRuntime.fetchImpl = null
    }

    private fun boot(): TsfContainer.Runtime =
        TsfContainer.init(RuntimeEnvironment.getApplication())

    private suspend fun corrections(runtime: TsfContainer.Runtime): Corrections? =
        runtime.ledgerStore.getKV<Corrections>(TrustKeys.CORRECTIONS)

    @Test
    fun boostArtistNormalizesKeyWritesFactorTwoAndArtistAffinitySeesIt() = runBlocking {
        val runtime = boot()
        val now = System.currentTimeMillis()
        val profile = emptyProfile(now)
        profile.artists["arijit singh"] = AffinityEntry(
            w = 100.0,
            lastEventTs = now,
            evidenceCount = 5,
        )
        runtime.profile.value = profile

        assertTrue(runtime.playback.boostArtist("  Arijit Singh  "))
        val saved = corrections(runtime)!!
        assertEquals(2.0, saved.boosts["arijit singh"] ?: Double.NaN, 0.0)
        assertFalse(saved.boosts.containsKey("  Arijit Singh  "))
        assertEquals(
            kotlin.math.sqrt(100.0) * 2.0,
            artistAffinity(runtime.profile.value, "arijit singh", now),
            1e-9,
        )
    }

    @Test
    fun muteAndBoostUseNormalizedKeysAndMutedArtistIsFiltered() = runBlocking {
        val runtime = boot()
        val now = System.currentTimeMillis()
        val profile = emptyProfile(now)
        profile.artists["arijit singh"] = AffinityEntry(
            w = 100.0,
            lastEventTs = now,
            evidenceCount = 5,
        )
        runtime.profile.value = profile

        assertTrue(runtime.playback.muteArtist(" ARIJIT SINGH "))
        val muted = corrections(runtime)!!
        assertTrue("arijit singh" in muted.mutedArtists)
        assertFalse(" ARIJIT SINGH " in muted.mutedArtists)
        assertFalse(muted.boosts.containsKey("arijit singh"))
        assertTrue(topArtists(runtime.profile.value, now).none { it.artist == "arijit singh" })

        // Boost unmutes the same normalized key and stores the TS ×2 factor.
        assertTrue(runtime.playback.boostArtist("Arijit Singh"))
        val boosted = corrections(runtime)!!
        assertFalse("arijit singh" in boosted.mutedArtists)
        assertEquals(2.0, boosted.boosts["arijit singh"] ?: Double.NaN, 0.0)
        assertTrue(topArtists(runtime.profile.value, now).any { it.artist == "arijit singh" })
    }

    @Test
    fun correctionsWithoutRuntimeFailHonestly() = runBlocking {
        val runtime = boot()
        val unbound = AppPlaybackEnv(
            appContext = runtime.appContext,
            store = runtime.store,
            kv = runtime.kv,
            content = runtime.content,
            downloads = runtime.downloads,
            brainFlag = runtime.brainFlag,
            killSwitch = runtime.killSwitch,
            audio = runtime.audio,
            profile = runtime.profile,
            session = runtime.session,
            catalog = runtime.catalog,
        )
        assertFalse(unbound.boostArtist("Nobody"))
        assertFalse(unbound.muteArtist("Nobody"))
        assertNull(corrections(runtime))
    }

    @Test
    fun concurrentCorrectionsDoNotLoseUpdates() = runBlocking {
        val runtime = boot()
        val names = (0 until 12).map { "Artist $it" }
        coroutineScope {
            for (name in names) {
                launch(Dispatchers.Default) { runtime.playback.muteArtist(name) }
            }
        }
        val saved = corrections(runtime)!!
        for (name in names) {
            assertTrue("missing ${name.lowercase()}: ${saved.mutedArtists}", name.lowercase() in saved.mutedArtists)
        }
        assertEquals(names.size, saved.mutedArtists.size)
    }
}
