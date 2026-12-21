package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.PlayCountEntry
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * smartFolders.ts parity locks in :core:mindbeat: recording-identity fold,
 * literal thresholds/ratios, hygiene, enrichment seconds duration, and
 * forgotten-gem evidence (including ledger rescue beyond the 90d facade fetch).
 */
class SmartFoldersTest {
    private val now = 1_750_000_000_000L
    private val day = 86_400_000L

    private fun track(
        id: String = "saavn-1",
        title: String = "Song $id",
        artist: String = "Artist $id",
        explicit: Boolean = false,
        rescued: Boolean = false,
    ): Track = Track(
        id = id,
        title = title,
        artist = artist,
        artwork = "",
        duration = 200.0,
        source = TrackSource.SAAVN,
        explicit = explicit,
        rescued = rescued,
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

    @Test
    @DisplayName("heavyRotation folds re-listings and credit reorders, guards singletons, filters explicit")
    fun heavyRotationParity() {
        val relisted = buildList {
            repeat(6) { add(listen("saavn-1", "Tu Chahiye (From \"Movie\")", "Arijit Singh", now - 5 * day + it)) }
            repeat(4) { add(listen("yt-9", "Tu Chahiye", "Arijit Singh", now - 4 * day + it)) }
        }
        val heavy = heavyRotation(relisted, emptyList(), now)
        assertEquals(1, heavy.size)
        assertEquals(10L, heavy.single().playCount)
        assertEquals(200.0, heavy.single().duration, 0.0)

        val reordered = buildList {
            repeat(6) { add(listen("saavn-2", "Tum Hi Ho", "Arijit Singh, Mithoon", now - 5 * day + it)) }
            repeat(4) { add(listen("saavn-3", "Tum Hi Ho", "Mithoon, Arijit Singh", now - 4 * day + it)) }
        }
        val folded = heavyRotation(reordered, emptyList(), now)
        assertEquals(1, folded.size)
        assertEquals(10L, folded.single().playCount)

        val singleton = buildList {
            repeat(6) { add(listen("saavn-4", "Kar Gayi Chull", "Badshah", now - 5 * day + it)) }
            repeat(6) { add(listen("saavn-5", "Kar Gayi Chull", "Fazilpuria, Badshah", now - 4 * day + it)) }
        }
        assertTrue(heavyRotation(singleton, emptyList(), now).isEmpty())

        val explicitCopy = listOf(track("saavn-2", "Tum Hi Ho", "Arijit Singh, Mithoon", explicit = true))
        assertTrue(heavyRotation(reordered, explicitCopy, now).isEmpty())

        val profane = List(10) { listen("bad", "Fuck The System (Live)", "Clean Artist", now - 2 * day + it) }
        assertTrue(heavyRotation(profane, emptyList(), now).isEmpty())
    }

    @Test
    @DisplayName("theGraveyard requires >0.6 skip ratio across >=3 attempts and filters explicit/profane")
    fun graveyardParity() {
        val dead = listOf(
            listen("d1", "Dead Song", "Artist D", now - 3 * day, ListenGrade.MID_SKIP),
            listen("d1", "Dead Song", "Artist D", now - 3 * day + 1, ListenGrade.EARLY_SKIP),
            listen("d1", "Dead Song", "Artist D", now - 3 * day + 2, ListenGrade.COMPLETED),
        )
        val edge = listOf(
            listen("e1", "Edge Song", "Artist E", now - 3 * day, ListenGrade.MID_SKIP),
            listen("e1", "Edge Song", "Artist E", now - 3 * day + 1, ListenGrade.MID_SKIP),
            listen("e1", "Edge Song", "Artist E", now - 3 * day + 2, ListenGrade.MID_SKIP),
            listen("e1", "Edge Song", "Artist E", now - 3 * day + 3, ListenGrade.COMPLETED),
            listen("e1", "Edge Song", "Artist E", now - 3 * day + 4, ListenGrade.COMPLETED),
        )
        assertEquals(listOf("d1"), theGraveyard(dead, emptyList(), now).map { it.id })
        assertTrue(theGraveyard(edge, emptyList(), now).isEmpty())
        assertTrue(
            theGraveyard(dead, listOf(track("d1", "Dead Song", "Artist D", explicit = true)), now).isEmpty(),
        )
        val profane = List(3) { i ->
            listen("p1", "Bitch Please (Skit)", "Other", now - day + i, ListenGrade.MID_SKIP)
        }
        assertTrue(theGraveyard(profane, emptyList(), now).isEmpty())
    }

    @Test
    @DisplayName("forgottenGems uses ledger rescue, singleton guard, stalest-first and explicit filter")
    fun forgottenGemsParity() {
        val k1 = track("k1", "Ledger Gem", "Artist K")
        val staleListens = listOf(listen("k1", "Ledger Gem", "Artist K", now - 100 * day))
        assertEquals(listOf("Ledger Gem"), forgottenGems(listOf(k1), emptyMap(), staleListens, now).map { it.title })
        val freshListens = listOf(listen("k1", "Ledger Gem", "Artist K", now - 2 * day))
        assertTrue(forgottenGems(listOf(k1), emptyMap(), freshListens, now).isEmpty())

        val k9 = track("k9", "Kar Gayi Chull", "Badshah")
        val counts = mapOf("k9" to PlayCountEntry(k9, 1, now - 100 * day))
        val otherRecording = listOf(listen("saavn-2", "Kar Gayi Chull", "Fazilpuria, Badshah", now - day))
        assertEquals(listOf("k9"), forgottenGems(listOf(k9), counts, otherRecording, now).map { it.id })

        val g1 = track("g1", "91d Gem", "Artist G")
        val j1 = track("j1", "100d Gem", "Artist J")
        val x1 = track("x1", "Explicit Gem", "Artist X", explicit = true)
        val mixedCounts = mapOf(
            "g1" to PlayCountEntry(g1, 1, now - 91 * day),
            "j1" to PlayCountEntry(j1, 1, now - 100 * day),
            "x1" to PlayCountEntry(x1, 1, now - 120 * day),
        )
        assertEquals(
            listOf("100d Gem", "91d Gem"),
            forgottenGems(listOf(g1, j1, x1), mixedCounts, emptyList(), now).map { it.title },
        )
    }

    @Test
    @DisplayName("recentlyRescued filters explicit, preserves order, and bundle empty evidence is honest empty")
    fun rescuedAndBundleParity() {
        val recents = listOf(
            track("r1", "Rescued One", "A", rescued = true),
            track("n1", "Normal", "B"),
            track("r2", "Rescued Explicit", "C", explicit = true, rescued = true),
            track("r3", "Rescued Two", "D", rescued = true),
        )
        assertEquals(listOf("r1", "r3"), recentlyRescued(recents).map { it.id })

        val empty = buildSmartFolders(emptyList(), emptyList(), emptyMap(), emptyList(), now)
        assertTrue(empty.heavyRotation.isEmpty())
        assertTrue(empty.forgottenGems.isEmpty())
        assertTrue(empty.graveyard.isEmpty())
        assertTrue(empty.recentlyRescued.isEmpty())
    }

    @Test
    @DisplayName("ledger rows enrich display/stream fields from local full-track copies")
    fun enrichmentParity() {
        val listens = List(11) { listen("saavn-777", "Banger", "Star Artist", now - 2 * day + it) }
        val full = track("saavn-777", "Banger", "Star Artist").copy(
            artwork = "https://img/777.jpg",
            album = "Album 777",
            saavnId = "777",
            encryptedUrl = "encrypted://abc",
            previewUrl = "https://preview/abc.mp4",
            has320 = true,
        )
        val out = heavyRotation(listens, listOf(full), now).single()
        assertEquals("https://img/777.jpg", out.artwork)
        assertEquals("Album 777", out.album)
        assertEquals("777", out.saavnId)
        assertEquals("encrypted://abc", out.encryptedUrl)
        assertEquals("https://preview/abc.mp4", out.previewUrl)
        assertEquals(true, out.has320)
        assertEquals(200.0, out.duration, 0.0)
        assertFalse(out.title.isEmpty())
    }
}
