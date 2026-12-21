package com.tsf.music

import com.tsf.music.core.audio.ReplayGainCore
import com.tsf.music.core.database.AndroidSqliteDriver
import com.tsf.music.core.database.MindbeatDb
import com.tsf.music.core.mindbeat.decay
import com.tsf.music.core.mindbeat.estimateFeatures
import com.tsf.music.core.network.NetworkRuntime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * G8 — Defensive parse: junk-prefix recovery, corrupt payload ⇒ null (never
 * a throw), NaN/garbage gain ⇒ 1.0, backward wall clock ⇒ rest at cap,
 * missing features ⇒ neutral 0.5, missing loudness ⇒ 0 dB. Every fallback
 * is the honest no-op.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class G8DefensiveParseTest {

    private lateinit var dbFile: File
    private lateinit var db: MindbeatDb
    private lateinit var store: SqliteLedgerStore
    private var savedFetch: com.tsf.music.core.network.FetchFn? = null

    @Before
    fun setUp() {
        AndroidSqliteDriver.install()
        dbFile = File(RuntimeEnvironment.getApplication().filesDir, "g8-defensive-${System.nanoTime()}.db")
        db = MindbeatDb(dbFile.absolutePath)
        store = SqliteLedgerStore(db)
        savedFetch = NetworkRuntime.fetchImpl
    }

    @After
    fun tearDown() {
        NetworkRuntime.fetchImpl = savedFetch
        kotlinx.coroutines.runBlocking { store.close() }
    }

    @Test
    fun G8_junkPrefixedJSONIsRecoveredFromTheFirstBrace() {
        // The SAAVN transport slices from the first { or [ — junk prefixes
        // are recovered, no JSON raises an honest error (A3 parity).
        NetworkRuntime.fetchImpl = com.tsf.music.core.network.FetchFn { _, _, _ ->
            com.tsf.music.core.network.FetchResponse(status = 200, body = "garbage-prefix{\"results\":[]}")
        }
        val tracks = kotlinx.coroutines.runBlocking {
            com.tsf.music.core.network.searchSaavn("ghazal", 5)
        }
        assertEquals(0, tracks.size)

        NetworkRuntime.fetchImpl = com.tsf.music.core.network.FetchFn { _, _, _ ->
            com.tsf.music.core.network.FetchResponse(status = 200, body = "no json at all")
        }
        val threw = runCatching {
            kotlinx.coroutines.runBlocking { com.tsf.music.core.network.searchSaavn("ghazal", 5) }
        }
        assertTrue("no-JSON raises the honest saavn error, never a silent row", threw.isFailure)
    }

    @Test
    fun G8_corruptLedgerKVPayloadDecodesAsNullNeverThrows() = kotlinx.coroutines.runBlocking {
        db.kvSet("corrupt.json", "{not valid")
        db.kvSet("corrupt.binary", "\u0000\u0001junk")
        assertNull(store.getKV<Any?>("corrupt.json"))
        assertNull(store.getKV<Any?>("corrupt.binary"))
        // The store keeps working after the corrupt reads.
        store.setKV("after.key", 7)
        assertEquals(7, store.getKV<Any?>("after.key"))
    }

    @Test
    fun G8_nanOrMissingGainFallsBackToUnity() {
        assertEquals(0.0, ReplayGainCore.computeGain(Double.NaN), 0.0)
        assertEquals(1.0, ReplayGainCore.replayGainFactor(Double.NaN), 0.0)
        assertEquals(1.0, ReplayGainCore.replayGainFactor(null), 0.0)
        assertEquals(1.0, ReplayGainCore.replayGainFactor(Double.POSITIVE_INFINITY), 0.0)
        // Smart volume is the same law: NaN energy is a no-op multiplier.
        assertEquals(1.0, com.tsf.music.core.audio.SmartVolumeCore.smartVolumeMultiplier(null), 0.0)
        assertEquals(1.0, com.tsf.music.core.audio.SmartVolumeCore.smartVolumeMultiplier(Double.NaN), 0.0)
    }

    @Test
    fun G8_missingLoudnessIsZeroDB() {
        assertEquals(0.0, ReplayGainCore.computeGain(null), 0.0)
        assertEquals(0.0, ReplayGainCore.computeAlbumGain(listOf(null, null, null)), 0.0)
    }

    @Test
    fun G8_backwardWallClockRestsAtCap() {
        // A negative age (clock moved back) clamps to zero decay — the weight
        // rests at its cap instead of being amplified by negative decay.
        assertEquals(1.0, decay(1.0, ageDays = -3.5, halfLifeDays = 30.0), 0.0)
        assertEquals(0.5, decay(0.5, ageDays = -100.0, halfLifeDays = 21.0), 0.0)
        // Forward clock decay still applies normally.
        assertTrue(decay(1.0, 30.0, 30.0) < 1.0)
    }

    @Test
    fun G8_missingFeaturesFallBackToNeutralHalf() {
        val features = estimateFeatures(artist = "totally unknown artist xyzzy", title = "plain untitled song")
        assertEquals(0.5, features.energy, 1e-9)
        assertEquals(0.5, features.valence, 1e-9)
        // The app's queue-vibe features table maps a missing energy to the
        // same fallback the neutral estimator returns (BakedAudioLookup miss
        // ⇒ null, caller applies the honest 0.5 prior).
        val track = com.tsf.music.core.model.Track(
            id = "unknown", title = "never heard", artist = "xyzzy", artwork = "",
            duration = 200.0, source = com.tsf.music.core.model.TrackSource.SAAVN,
        )
        assertNull(com.tsf.music.core.audio.BakedAudioLookup.energy(track))
        assertNull(com.tsf.music.core.audio.BakedAudioLookup.loudness(track))
        assertNotNull(features)
    }
}
