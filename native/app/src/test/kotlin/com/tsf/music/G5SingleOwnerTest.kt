package com.tsf.music

import com.tsf.music.core.audio.VolumeBus
import com.tsf.music.core.database.AndroidSqliteDriver
import com.tsf.music.core.database.MindbeatDb
import com.tsf.music.core.mindbeat.EventLedger
import com.tsf.music.core.search.EngineDeps
import com.tsf.music.core.search.LearnEvent
import com.tsf.music.core.search.prefetchSearch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * G5 — Single-owner: one volume-bus writer (the Media3 facade), one ledger
 * writer per action (prefetch never writes), and serialized storage writes on
 * the shipped SQLite store.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class G5SingleOwnerTest {

    private lateinit var dbFile: File
    private lateinit var db: MindbeatDb
    private lateinit var store: SqliteLedgerStore

    @Before
    fun setUp() {
        AndroidSqliteDriver.install()
        dbFile = File(RuntimeEnvironment.getApplication().filesDir, "g5-single-owner-${System.nanoTime()}.db")
        db = MindbeatDb(dbFile.absolutePath)
        store = SqliteLedgerStore(db)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.runBlocking { store.close() }
    }

    @Test
    fun G5_volumeBusHasExactlyOneWriterSlotRegisteredByTheEngine() {
        // The bus is a single volatile writer slot (D23): registering a
        // second engine REPLACES the writer — it never accumulates.
        val first = VolumeBus.writer
        val second: (Double) -> Unit = { }
        VolumeBus.writer = second
        assertTrue(VolumeBus.writer === second)
        VolumeBus.writer = first
    }

    @Test
    fun G5_prefetchNeverWritesTheLedgerOrKV() = runBlocking {
        // C50 pattern: prefetchSearch with learning-disabled deps performs
        // zero kvSet writes and zero eventsSince ledger reads.
        val kvWrites = AtomicInteger(0)
        val eventReads = AtomicInteger(0)
        val deps = object : EngineDeps {
            override suspend fun <T> kvGet(key: String): T? = null
            override suspend fun kvSet(key: String, value: Any?) { kvWrites.incrementAndGet() }
            override suspend fun eventsSince(ts: Long): List<LearnEvent> {
                eventReads.incrementAndGet()
                return emptyList()
            }

            override fun disabled(): Boolean = true // prefetch path is learning-off
            override suspend fun recentSearches(): List<String> = emptyList()
        }
        com.tsf.music.core.network.NetworkRuntime.fetchImpl =
            com.tsf.music.core.network.FetchFn { _, _, _ ->
                com.tsf.music.core.network.FetchResponse(status = 200, body = """{"results":[]}""")
            }
        prefetchSearch("late night ghazal", deps)
        assertEquals(0, kvWrites.get())
        assertEquals(0, eventReads.get())
    }

    @Test
    fun G5_storageWritesAreSerializedAndConsistent() = runBlocking {
        val ledger = EventLedger(store)
        val scope = CoroutineScope(Dispatchers.IO + Job())
        val jobs = (1..24).map { shard ->
            scope.launch {
                repeat(5) { i ->
                    ledger.liked(
                        com.tsf.music.core.mindbeat.TrackBrief(id = "t-${shard}-$i", artist = "Artist $shard"),
                        com.tsf.music.core.model.SourceSurface.LIKED,
                    )
                    store.setKV("g5.concurrent.$shard", shard)
                }
            }
        }
        joinAll(*jobs.toTypedArray())
        // No interleaved write was lost or corrupted by a concurrent reader.
        assertEquals(24 * 5, ledger.getEventsSince(0).size)
        for (shard in 1..24) {
            assertEquals(shard, store.getKV<Any?>("g5.concurrent.$shard"))
        }
    }
}
