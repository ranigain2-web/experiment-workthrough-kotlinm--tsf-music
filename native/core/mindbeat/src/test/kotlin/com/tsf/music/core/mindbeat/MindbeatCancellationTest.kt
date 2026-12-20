package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.EventType
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * P1 #8 — suspend failure fallbacks must never swallow CancellationException.
 * Every catch that degrades on Throwable rethrows structured cancellation
 * first; these locks prove the propagation through each public seam.
 */
class MindbeatCancellationTest {
    private val now = localTime(2025, 5, 16, 14, 0)
    private val cancel = CancellationException("cancelled-for-test")

    private fun assertCancelled(block: suspend () -> Unit) = runBlocking {
        val thrown = try {
            block()
            null
        } catch (e: CancellationException) {
            e
        }
        assertNotNull(thrown, "expected CancellationException to propagate")
    }

    private fun track(id: String, artist: String = "artist-$id"): Track = Track(
        id = id,
        title = "Song $id",
        artist = artist,
        artwork = "",
        duration = 200.0,
        source = TrackSource.SAAVN,
        album = "$artist Album",
        language = "hindi",
        year = 2024,
    )

    private class ThrowingCatalog(
        private val onSearch: suspend (String, Int) -> List<Track> = { _, _ -> emptyList() },
        private val onArtist: suspend (String, Int) -> List<Track> = { _, _ -> emptyList() },
    ) : CatalogApi {
        override suspend fun search(query: String, limit: Int): List<Track> = onSearch(query, limit)
        override suspend fun artistTracks(artist: String, limit: Int): List<Track> = onArtist(artist, limit)
        override suspend fun trending(limit: Int): List<Track> = emptyList()
    }

    private fun profileWithOneMixAxis(): TasteProfile {
        val p = emptyProfile(now)
        p.clusters = Clusters(
            artistClusters = mutableListOf(
                ArtistCluster(
                    id = "c1",
                    label = "Cluster One",
                    artistIds = listOf("artist-a", "artist-b", "artist-c"),
                ),
            ),
            moodCells = mutableListOf(MoodCell("m1", "Evening Glow", 0.6, 0.5, emptyList())),
        )
        return p
    }

    @Test
    @DisplayName("#8: Surfaces searchCandidates/artistCandidates rethrow CancellationException")
    fun surfacesRethrowCancellation() {
        val api = ThrowingCatalog(
            onSearch = { _, _ -> throw cancel },
            onArtist = { _, _ -> throw cancel },
        )
        assertCancelled { searchCandidates(api, "sad songs", CandidatePool.AFFINITY) }
        assertCancelled { artistCandidates(api, "arijit singh", CandidatePool.AFFINITY) }
    }

    @Test
    @DisplayName("#8: NowSound / DailyMixes / OnTheRise caches rethrow CancellationException from build")
    fun surfaceCachesRethrowCancellation() {
        assertCancelled {
            NowSoundCache { now }.getOrBuild(force = true) { throw cancel }
        }
        assertCancelled {
            DailyMixesCache { now }.getOrBuild(0, force = true) { throw cancel }
        }
        assertCancelled {
            OnTheRiseCache { now }.getOrBuild(force = true) { throw cancel }
        }
    }

    @Test
    @DisplayName("#8: buildDailyMixesV2 rethrows CancellationException from fresh-pool search")
    fun dailyMixesSearchRethrowsCancellation() {
        val api = ThrowingCatalog(
            onArtist = { artist, limit ->
                (0 until minOf(limit, 8)).map { i -> track("${artist.replace(' ', '-')}-$i", artist) }
            },
            onSearch = { _, _ -> throw cancel },
        )
        val ctx = SurfaceCtx(
            api = api,
            profile = profileWithOneMixAxis(),
            session = SessionBrain(now).state,
            now = now,
        )
        assertCancelled { buildDailyMixesV2(ctx, emptySet()) }
    }

    @Test
    @DisplayName("#8: buildWeeklyCrate rethrows CancellationException across core/bridge/discovery pools")
    fun weeklyRethrowsCancellation() {
        val profile = profileWithOneMixAxis()
        fun ctx(api: CatalogApi): SurfaceCtx = SurfaceCtx(
            api = api,
            profile = profile,
            session = SessionBrain(now).state,
            now = now,
        )

        // Core pool (anchors' artistTracks).
        val coreCancel = ThrowingCatalog(onArtist = { _, _ -> throw cancel })
        assertCancelled { buildWeeklyCrate(ctx(coreCancel), emptySet()) }

        // Neighborhood pool (co-play neighbor artistTracks).
        val profileWithNeighbor = profileWithOneMixAxis()
        profileWithNeighbor.coplayArtists["artist-a"] = linkedMapOf("neighbor-one" to 5.0)
        val bridgeCancel = ThrowingCatalog(
            onArtist = { artist, _ ->
                if (artist == "neighbor-one") throw cancel else emptyList()
            },
        )
        assertCancelled {
            buildWeeklyCrate(
                SurfaceCtx(
                    api = bridgeCancel,
                    profile = profileWithNeighbor,
                    session = SessionBrain(now).state,
                    now = now,
                ),
                emptySet(),
            )
        }

        // Discovery pool (fresh search for anchors).
        val searchCancel = ThrowingCatalog(onSearch = { _, _ -> throw cancel })
        assertCancelled { buildWeeklyCrate(ctx(searchCancel), emptySet()) }
    }

    private class ThrowOnStore(
        val delegate: MemoryLedgerStore = MemoryLedgerStore(),
    ) : HistoricalLedgerStore by delegate {
        var throwOn: String? = null

        private fun check(op: String) {
            if (throwOn == op) throw CancellationException("cancel-$op")
        }

        override suspend fun appendEvents(events: List<LedgerEvent>) {
            check("appendEvents")
            delegate.appendEvents(events)
        }

        override suspend fun getEvents(sinceTs: Long?): List<LedgerEvent> {
            check("getEvents")
            return delegate.getEvents(sinceTs)
        }

        override suspend fun countEvents(): Int {
            check("countEvents")
            return delegate.countEvents()
        }

        override suspend fun deleteEventsBefore(cutoffTs: Long): Int {
            check("deleteEventsBefore")
            return delegate.deleteEventsBefore(cutoffTs)
        }

        override suspend fun appendListen(record: ListenRecord) {
            check("appendListen")
            delegate.appendListen(record)
        }

        override suspend fun getListens(sinceTs: Long?): List<ListenRecord> {
            check("getListens")
            return delegate.getListens(sinceTs)
        }

        override suspend fun deleteListensBefore(cutoffTs: Long): Int {
            check("deleteListensBefore")
            return delegate.deleteListensBefore(cutoffTs)
        }

        override suspend fun upsertSession(session: SessionRecord) {
            check("upsertSession")
            delegate.upsertSession(session)
        }

        override suspend fun getSessions(sinceTs: Long?): List<SessionRecord> {
            check("getSessions")
            return delegate.getSessions(sinceTs)
        }

        override suspend fun <T> getKV(key: String): T? {
            check("getKV")
            return delegate.getKV(key)
        }

        override suspend fun <T> setKV(key: String, value: T) {
            check("setKV")
            delegate.setKV(key, value)
        }

        override suspend fun upsertHistoricalDay(day: HistoricalDay) {
            check("upsertHistoricalDay")
            delegate.upsertHistoricalDay(day)
        }

        override suspend fun getHistoricalDays(sinceTs: Long?): List<HistoricalDay> {
            check("getHistoricalDays")
            return delegate.getHistoricalDays(sinceTs)
        }

        override suspend fun deleteHistoricalDaysBefore(cutoffTs: Long): Int {
            check("deleteHistoricalDaysBefore")
            return delegate.deleteHistoricalDaysBefore(cutoffTs)
        }

        override suspend fun close() {
            check("close")
            delegate.close()
        }
    }

    private suspend fun doomedStore(): ThrowOnStore {
        val store = ThrowOnStore()
        store.delegate.appendEvents(
            listOf(
                LedgerEvent(
                    id = "old-1",
                    ts = now - 100 * 86_400_000L,
                    type = EventType.TRACK_END,
                    sessionId = "s-old",
                    trackId = "t-old",
                    payload = mapOf("elapsedMs" to 120_000.0),
                ),
            ),
        )
        return store
    }

    @Test
    @DisplayName("#8: EventLedger rethrows CancellationException from store reads/writes during boot and compaction")
    fun ledgerRethrowsCancellation() = runBlocking {
        // init() replay-cache hydration
        val replay = ThrowOnStore()
        replay.throwOn = "getListens"
        assertCancelled { EventLedger(replay, { now }).init() }

        // recoverPartialListen() store read
        val recover = ThrowOnStore()
        recover.throwOn = "getEvents"
        assertCancelled { EventLedger(recover, { now }).init() }

        // maybeCompact() outer + history retention
        val compact = ThrowOnStore()
        compact.throwOn = "countEvents"
        assertCancelled { EventLedger(compact, { now }).init() }

        val retention = ThrowOnStore()
        retention.throwOn = "deleteHistoricalDaysBefore"
        assertCancelled { EventLedger(retention, { now }).init() }

        // foldDoomedEventsIntoHistory() listen join / upsert / watermark / outer
        val join = doomedStore()
        join.throwOn = "getListens"
        assertCancelled { EventLedger(join, { now }).init() }

        val upsert = doomedStore()
        upsert.throwOn = "upsertHistoricalDay"
        assertCancelled { EventLedger(upsert, { now }).init() }

        val watermark = doomedStore()
        watermark.throwOn = "setKV"
        assertCancelled { EventLedger(watermark, { now }).init() }

        val outer = doomedStore()
        outer.throwOn = "getKV"
        assertCancelled { EventLedger(outer, { now }).init() }

        // Sanity: no sabotage -> the same doomed event still compacts cleanly.
        val clean = doomedStore()
        EventLedger(clean, { now }).init()
        assertEquals(1, clean.delegate.getHistoricalDays().size)
        assertTrue(clean.delegate.getEvents().isEmpty())
    }

    @Test
    @DisplayName("#8: legacyRadio rethrows CancellationException from artist and search fallbacks")
    fun legacyRadioRethrowsCancellation() {
        val seed = track("seed", "seed artist").copy(title = "Midnight Echoes")
        val artistCancel = ThrowingCatalog(onArtist = { _, _ -> throw cancel })
        assertCancelled { legacyRadio(artistCancel, seed) }

        val searchCancel = ThrowingCatalog(
            onArtist = { _, _ -> emptyList() },
            onSearch = { _, _ -> throw cancel },
        )
        assertCancelled { legacyRadio(searchCancel, seed) }
    }
}
