package com.tsf.music

import com.tsf.music.core.database.KeyValueStore
import com.tsf.music.core.database.TsfStore
import com.tsf.music.core.mindbeat.EventLedger
import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.MemoryLedgerStore
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.RescueRung
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #88 — production smart crates through AppLibrarySource.smartCrates():
 * exact smartFolders.ts predicates, recording-identity fold, local
 * enrichment, seconds duration, hygiene and Recently Rescued without listens.
 */
class AppSmartCratesTest {

    private class MemoryKv : KeyValueStore {
        private val map = LinkedHashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun set(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }

    private val now = 1_750_000_000_000L
    private val day = 86_400_000L

    private fun track(
        id: String,
        title: String = "Song $id",
        artist: String = "Artist $id",
        genre: String? = null,
        duration: Double = 200.0,
    ): Track = Track(
        id = id,
        title = title,
        artist = artist,
        artwork = "https://art/$id.jpg",
        duration = duration,
        source = TrackSource.SAAVN,
        genre = genre,
    )

    private fun listen(
        id: String,
        title: String = "Song $id",
        artist: String = "Artist $id",
        startedTs: Long,
        grade: ListenGrade = ListenGrade.COMPLETED,
        durationMs: Double = 200_000.0,
    ): ListenRecord = ListenRecord(
        trackId = id,
        artistId = "artist-$id",
        artist = artist,
        title = title,
        energy = 0.5,
        valence = 0.5,
        sessionId = "sess-$id",
        surface = SourceSurface.USER_PLAYLIST,
        startedTs = startedTs,
        listenedMs = durationMs,
        durationMs = durationMs,
        completionRatio = 1.0,
        grade = grade,
        wasRecommended = false,
        explorationSlot = false,
    )

    private suspend fun append(store: MemoryLedgerStore, vararg rows: ListenRecord) {
        rows.forEach { store.appendListen(it) }
    }

    @Test
    fun heavyRotationRequiresTenCleanPlaysInsideFourteenDays() = runBlocking {
        val store = TsfStore(MemoryKv(), now = { now })
        val ledgerStore = MemoryLedgerStore()
        val source = AppLibrarySource(store, EventLedger(ledgerStore, now = { now }), now = { now })

        // 10 clean plays inside 14d -> IN.
        repeat(10) { i ->
            ledgerStore.appendListen(listen("a1", "Song A", "Artist A", now - 2 * day + i))
        }
        // 9 clean plays -> OUT.
        repeat(9) { i ->
            ledgerStore.appendListen(listen("b1", "Song B", "Artist B", now - 2 * day + i))
        }
        // 10 clean plays but 15d old -> OUT of the 14d window.
        repeat(10) { i ->
            ledgerStore.appendListen(listen("c1", "Song C", "Artist C", now - 15 * day + i))
        }
        // 3 plays + 10 skip-grade hits: skips are not plays -> OUT.
        repeat(3) { i ->
            ledgerStore.appendListen(listen("d1", "Song D", "Artist D", now - 2 * day + i))
        }
        repeat(10) { i ->
            ledgerStore.appendListen(
                listen("d1", "Song D", "Artist D", now - 2 * day + 100 + i, ListenGrade.INSTANT_REJECT),
            )
        }

        val heavy = source.smartCrates().heavyRotation
        assertEquals(listOf("a1"), heavy.map { it.id })
        assertEquals(10L, heavy.single().playCount)
    }

    @Test
    fun heavyRotationFoldsReListingsAndCreditReordersButRespectsSingletonGuard() = runBlocking {
        val store = TsfStore(MemoryKv(), now = { now })
        val ledgerStore = MemoryLedgerStore()
        val source = AppLibrarySource(store, EventLedger(ledgerStore, now = { now }), now = { now })

        // 6 + 4 re-listings of one recording (title suffix noise stripped).
        repeat(6) { i ->
            ledgerStore.appendListen(
                listen("saavn-1", "Tu Chahiye (From \"Movie\")", "Arijit Singh", now - 5 * day + i),
            )
        }
        repeat(4) { i ->
            ledgerStore.appendListen(
                listen("yt-9", "Tu Chahiye", "Arijit Singh", now - 4 * day + i),
            )
        }
        // Credit-reordered re-listings fold and sum: 6 + 4 = 10.
        repeat(6) { i ->
            ledgerStore.appendListen(
                listen("saavn-2", "Tum Hi Ho", "Arijit Singh, Mithoon", now - 5 * day + i),
            )
        }
        repeat(4) { i ->
            ledgerStore.appendListen(
                listen("saavn-3", "Tum Hi Ho", "Mithoon, Arijit Singh", now - 4 * day + i),
            )
        }
        // Singleton guard: featured same-title song never folds in -> 6+6 split.
        repeat(6) { i ->
            ledgerStore.appendListen(
                listen("saavn-4", "Kar Gayi Chull", "Badshah", now - 5 * day + i),
            )
        }
        repeat(6) { i ->
            ledgerStore.appendListen(
                listen("saavn-5", "Kar Gayi Chull", "Fazilpuria, Badshah", now - 4 * day + i),
            )
        }

        val heavy = source.smartCrates().heavyRotation
        assertEquals(2, heavy.size)
        assertEquals(setOf(10L), heavy.map { it.playCount }.toSet())
        assertTrue(heavy.none { it.title == "Kar Gayi Chull" })
    }

    @Test
    fun graveyardRequiresStrictRatioAbovePointSixAcrossThreeAttempts() = runBlocking {
        val store = TsfStore(MemoryKv(), now = { now })
        val ledgerStore = MemoryLedgerStore()
        val source = AppLibrarySource(store, EventLedger(ledgerStore, now = { now }), now = { now })

        // 2 skips / 3 attempts = 0.667 > 0.6 -> IN.
        append(
            ledgerStore,
            listen("dead-1", "Dead Song", "Artist D", now - 3 * day + 1, ListenGrade.MID_SKIP),
            listen("dead-1", "Dead Song", "Artist D", now - 3 * day + 2, ListenGrade.EARLY_SKIP),
            listen("dead-1", "Dead Song", "Artist D", now - 3 * day + 3, ListenGrade.COMPLETED),
        )
        // 3 skips / 5 = exactly 0.6 -> OUT (strictly greater).
        append(
            ledgerStore,
            listen("edge-1", "Edge Song", "Artist E", now - 3 * day + 1, ListenGrade.MID_SKIP),
            listen("edge-1", "Edge Song", "Artist E", now - 3 * day + 2, ListenGrade.MID_SKIP),
            listen("edge-1", "Edge Song", "Artist E", now - 3 * day + 3, ListenGrade.MID_SKIP),
            listen("edge-1", "Edge Song", "Artist E", now - 3 * day + 4, ListenGrade.COMPLETED),
            listen("edge-1", "Edge Song", "Artist E", now - 3 * day + 5, ListenGrade.COMPLETED),
        )
        // 1 skip / 3 = 0.333 -> OUT.
        append(
            ledgerStore,
            listen("low-1", "Fine Song", "Artist F", now - 3 * day + 1, ListenGrade.MID_SKIP),
            listen("low-1", "Fine Song", "Artist F", now - 3 * day + 2, ListenGrade.COMPLETED),
            listen("low-1", "Fine Song", "Artist F", now - 3 * day + 3, ListenGrade.COMPLETED),
        )
        // Only 2 attempts -> OUT.
        append(
            ledgerStore,
            listen("sparse-1", "Sparse Song", "Artist G", now - 3 * day + 1, ListenGrade.EARLY_SKIP),
            listen("sparse-1", "Sparse Song", "Artist G", now - 3 * day + 2, ListenGrade.EARLY_SKIP),
        )
        // Outside the 90-day window -> OUT.
        append(
            ledgerStore,
            listen("old-1", "Old Song", "Artist H", now - 100 * day + 1, ListenGrade.MID_SKIP),
            listen("old-1", "Old Song", "Artist H", now - 100 * day + 2, ListenGrade.EARLY_SKIP),
            listen("old-1", "Old Song", "Artist H", now - 100 * day + 3, ListenGrade.MID_SKIP),
        )

        val grave = source.smartCrates().graveyard
        assertEquals(listOf("dead-1"), grave.map { it.id })
        assertEquals(3L, grave.single().playCount)
    }

    @Test
    fun forgottenGemsNeedStaleHonestPlayEvidenceAndSingletonIdentity() = runBlocking {
        val kv = MemoryKv()
        var storeNow = now - 101 * day
        val store = TsfStore(kv, now = { storeNow })

        // Hearted with stale playCounts evidence -> IN.
        val g1 = track("g1", "Old Gem", "Artist G")
        store.toggleFavorite(g1)
        store.incrementPlayCount(g1) // lastAt = now - 101d

        // Hearted but played 89d ago -> OUT (fresh).
        storeNow = now - 89 * day
        val h1 = track("h1", "Fresh Heart", "Artist H")
        store.toggleFavorite(h1)
        store.incrementPlayCount(h1)

        // Hearted with no playCounts entry and no listens -> OUT (unexplored).
        storeNow = now
        val i1 = track("i1", "Unplayed Heart", "Artist I")
        store.toggleFavorite(i1)

        // Hearted + stale playCounts but a recent matching ledger listen -> OUT.
        storeNow = now - 110 * day
        val j1 = track("j1", "Ledger Saved", "Artist J")
        store.toggleFavorite(j1)
        store.incrementPlayCount(j1)
        storeNow = now

        // Hearted + stale playCounts + recent same-title FEATURED artist listen:
        // singleton guard must not let the other recording un-forget it -> IN.
        storeNow = now - 95 * day
        val k9 = track("k9", "Kar Gayi Chull", "Badshah")
        store.toggleFavorite(k9)
        store.incrementPlayCount(k9)
        storeNow = now

        // Oldest stale favorite: 100d old -> IN and sorts first.
        storeNow = now - 100 * day
        val l1 = track("l1", "Older Gem", "Artist L")
        store.toggleFavorite(l1)
        store.incrementPlayCount(l1)
        storeNow = now

        val ledgerStore = MemoryLedgerStore()
        append(
            ledgerStore,
            listen("j1", "Ledger Saved", "Artist J", now - 2 * day),
            listen("saavn-other", "Kar Gayi Chull", "Fazilpuria, Badshah", now - 1 * day),
        )
        val source = AppLibrarySource(store, EventLedger(ledgerStore, now = { now }), now = { now })

        val gems = source.smartCrates().forgottenGems
        // Stalest first: g1(101d), l1(100d), k9(95d).
        assertEquals(listOf("g1", "l1", "k9"), gems.map { it.id })
        assertFalse(gems.any { it.id == "h1" })
        assertFalse(gems.any { it.id == "i1" })
        assertFalse(gems.any { it.id == "j1" })
    }

    @Test
    fun recentlyRescuedWorksWithoutListensAndFiltersExplicitRows() = runBlocking {
        val store = TsfStore(MemoryKv(), now = { now })
        val ledgerStore = MemoryLedgerStore() // zero listens
        val source = AppLibrarySource(store, EventLedger(ledgerStore, now = { now }), now = { now })

        val rescuedOne = track("r1", "Rescued One", "Artist A").copy(
            rescued = true,
            rescueRung = RescueRung.YOUTUBE,
        )
        val normal = track("n1", "Normal", "Artist B")
        val rescuedExplicit = track("r2", "Rescued Explicit", "Artist C").copy(
            rescued = true,
            explicit = true,
            rescueRung = RescueRung.YOUTUBE,
        )
        val rescuedTwo = track("r3", "Rescued Two", "Artist D").copy(
            rescued = true,
            rescueRung = RescueRung.VARIANT,
        )
        // Push oldest first so recents order is [rescuedOne, normal, rescuedExplicit, rescuedTwo].
        store.pushRecent(rescuedTwo)
        store.pushRecent(rescuedExplicit)
        store.pushRecent(normal)
        store.pushRecent(rescuedOne)

        val crates = source.smartCrates()
        assertEquals(listOf("r1", "r3"), crates.recentlyRescued.map { it.id })
        assertTrue(crates.heavyRotation.isEmpty())
        assertTrue(crates.forgottenGems.isEmpty())
        assertTrue(crates.graveyard.isEmpty())
    }

    @Test
    fun ledgerRowsCarrySecondsDurationAndAreEnrichedFromLocalCopies() = runBlocking {
        val store = TsfStore(MemoryKv(), now = { now })
        val ledgerStore = MemoryLedgerStore()
        val source = AppLibrarySource(store, EventLedger(ledgerStore, now = { now }), now = { now })

        repeat(10) { i ->
            ledgerStore.appendListen(
                listen("saavn-777", "Banger", "Star Artist", now - 2 * day + i, durationMs = 200_000.0),
            )
        }
        val full = track("saavn-777", "Banger", "Star Artist").copy(
            artwork = "https://img/777.jpg",
            album = "Album 777",
            saavnId = "777",
            encryptedUrl = "encrypted://abc",
            previewUrl = "https://preview/abc.mp4",
            has320 = true,
        )
        store.toggleFavorite(full)

        val row = source.smartCrates().heavyRotation.single()
        assertEquals("saavn-777", row.id)
        assertEquals("seconds duration, never ms", 200.0, row.duration, 0.0)
        assertEquals("https://img/777.jpg", row.artwork)
        assertEquals("Album 777", row.album)
        assertEquals("777", row.saavnId)
        assertEquals("encrypted://abc", row.encryptedUrl)
        assertEquals("https://preview/abc.mp4", row.previewUrl)
        assertEquals(true, row.has320)
    }

    @Test
    fun explicitAndProfaneRowsNeverEnterHeavyRotationOrGraveyard() = runBlocking {
        val store = TsfStore(MemoryKv(), now = { now })
        val ledgerStore = MemoryLedgerStore()
        val source = AppLibrarySource(store, EventLedger(ledgerStore, now = { now }), now = { now })

        repeat(10) { i ->
            ledgerStore.appendListen(
                listen("hyg-exp", "Happy Clean Song", "Clean Artist", now - 2 * day + i),
            )
        }
        repeat(10) { i ->
            ledgerStore.appendListen(
                listen("hyg-title", "Fuck The System (Live)", "Clean Artist", now - 2 * day + i),
            )
        }
        store.toggleFavorite(
            track("hyg-exp", "Happy Clean Song", "Clean Artist").copy(explicit = true),
        )

        append(
            ledgerStore,
            listen("hyg-grv1", "Skip Bait", "Clean Artist", now - 3 * day + 1, ListenGrade.MID_SKIP),
            listen("hyg-grv1", "Skip Bait", "Clean Artist", now - 3 * day + 2, ListenGrade.EARLY_SKIP),
            listen("hyg-grv1", "Skip Bait", "Clean Artist", now - 3 * day + 3, ListenGrade.COMPLETED),
            listen("hyg-grv2", "Bitch Please (Skit)", "Other Artist", now - 3 * day + 1, ListenGrade.MID_SKIP),
            listen("hyg-grv2", "Bitch Please (Skit)", "Other Artist", now - 3 * day + 2, ListenGrade.EARLY_SKIP),
            listen("hyg-grv2", "Bitch Please (Skit)", "Other Artist", now - 3 * day + 3, ListenGrade.COMPLETED),
        )
        store.toggleFavorite(track("hyg-grv1", "Skip Bait", "Clean Artist").copy(explicit = true))

        val crates = source.smartCrates()
        assertTrue("explicit/profane rows must not enter Heavy Rotation: ${crates.heavyRotation}", crates.heavyRotation.isEmpty())
        assertTrue("explicit/profane rows must not enter Graveyard: ${crates.graveyard}", crates.graveyard.isEmpty())
    }

    @Test
    fun smartCratesCapEachCrateAtTwentyRows() = runBlocking {
        val store = TsfStore(MemoryKv(), now = { now })
        val ledgerStore = MemoryLedgerStore()
        val source = AppLibrarySource(store, EventLedger(ledgerStore, now = { now }), now = { now })

        for (t in 1..21) {
            repeat(10) { i ->
                ledgerStore.appendListen(
                    listen(
                        "cap-$t",
                        "Cap Song ${t.toString().padStart(2, '0')}",
                        "Cap Artist $t",
                        now - 2 * day + t * 100 + i,
                    ),
                )
            }
        }

        val heavy = source.smartCrates().heavyRotation
        assertEquals(20, heavy.size)
    }
}
