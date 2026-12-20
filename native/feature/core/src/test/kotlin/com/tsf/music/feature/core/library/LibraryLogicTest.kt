package com.tsf.music.feature.core.library

import com.tsf.music.core.model.Playlist
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.feature.core.player.Bookmark
import com.tsf.music.feature.core.player.BookmarkService
import com.tsf.music.feature.core.player.BookmarkSpec
import com.tsf.music.feature.core.player.BookmarksStore
import com.tsf.music.feature.core.player.PressVerdict
import com.tsf.music.feature.core.player.bookmarkIdOf
import com.tsf.music.feature.core.player.bookmarkTimeLabel
import com.tsf.music.feature.core.player.classifyPress
import com.tsf.music.feature.core.player.sanitizeBookmarkNote
import com.tsf.music.feature.core.player.snapBookmarkPosition
import com.tsf.music.feature.core.screens.LibrarySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * F19 / F20 pure locks — pinned-first playlist ordering, grid width,
 * artist timeline grouping, memory tags and audio bookmarks + services.
 */
class LibraryLogicTest {
    private fun track(id: String, year: Int? = null): Track = Track(
        id = id,
        title = "T-$id",
        artist = "A-$id",
        artwork = "",
        duration = 200.0,
        source = TrackSource.SAAVN,
        year = year,
    )

    private fun playlist(id: String, pinnedAt: Long? = null): Playlist = Playlist(
        id = id,
        name = id,
        createdAt = 0L,
        tracks = emptyList(),
        pinnedAt = pinnedAt,
    )

    @DisplayName("F19: sortPlaylistsPinnedFirst pinned lead newest pin first, unpinned keep order, no mutation")
    @Test
    fun f19_sortPlaylistsPinnedFirst() {
        val list = listOf(
            playlist("a"),
            playlist("b", 200L),
            playlist("c"),
            playlist("d", 100L),
            playlist("e", 300L),
        )
        val sorted = sortPlaylistsPinnedFirst(list)
        assertEquals(listOf("e", "b", "d", "a", "c"), sorted.map { it.id })
        assertEquals(listOf("a", "b", "c", "d", "e"), list.map { it.id })
        assertEquals(listOf("x", "y", "z"), sortPlaylistsPinnedFirst(listOf(playlist("x"), playlist("y"), playlist("z"))).map { it.id })
        assertTrue(sortPlaylistsPinnedFirst(emptyList()).isEmpty())
    }

    @DisplayName("F19: LibrarySpec grid cell width floor((frame-18*2-10)/2)")
    @Test
    fun f19_librarySpec() {
        assertEquals(10, LibrarySpec.GRID_GAP_DP)
        assertEquals(18, LibrarySpec.HORIZONTAL_PADDING_DP)
        assertEquals(182, LibrarySpec.gridCellWidth(411))
        assertEquals(157, LibrarySpec.gridCellWidth(360))
        assertEquals(27, LibrarySpec.gridCellWidth(100))
        assertEquals(0, LibrarySpec.gridCellWidth(46))
    }

    @DisplayName("F19: groupAlbumsByYear decades desc, unknown last, input order inside buckets")
    @Test
    fun f19_groupAlbumsByYear() {
        val grouped = groupAlbumsByYear(
            listOf(
                TimelineAlbum("a1", "Duniyadari", 1994),
                TimelineAlbum("a2", "Aashiqui", 1990),
                TimelineAlbum("a3", "Undated Live", null),
                TimelineAlbum("a4", "Retro", 1997),
                TimelineAlbum("a5", "Wax Cylinder", 5),
            ),
        )
        assertEquals(listOf("1990", TIMELINE_UNKNOWN), grouped.keys.toList())
        assertEquals(listOf("a1", "a2", "a4"), grouped.getValue("1990").map { it.id })
        assertEquals(listOf("a3", "a5"), grouped.getValue(TIMELINE_UNKNOWN).map { it.id })
        assertEquals(listOf("unknown"), groupAlbumsByYear(listOf(TimelineAlbum("x", "Mystery"))).keys.toList())
        assertEquals(emptyList<String>(), groupAlbumsByYear(emptyList()).keys.toList())
    }

    @DisplayName("F19: groupTracksByYear/Decade skip non-year<=1900 and order desc")
    @Test
    fun f19_trackTimelineGrouping() {
        val tracks = listOf(
            track("t1", 2005),
            track("t2", 1994),
            track("t3", 2008),
            track("t4", null),
            track("t5", 0),
        )
        val byYear = groupTracksByYear(tracks)
        assertEquals(listOf(2008, 2005, 1994), byYear.keys.toList())
        assertEquals(listOf("t3"), byYear.getValue(2008).map { it.id })
        assertEquals(listOf("t1"), byYear.getValue(2005).map { it.id })
        assertEquals(listOf("t2"), byYear.getValue(1994).map { it.id })

        val byDecade = groupTracksByDecade(tracks)
        assertEquals(listOf(2000, 1990), byDecade.keys.toList())
        assertEquals(listOf("t1", "t3"), byDecade.getValue(2000).map { it.id })
        assertEquals(listOf("t2"), byDecade.getValue(1990).map { it.id })

        assertEquals(listOf(2000, 1990), timelineDecades(listOf(2005, 1994, 2008, 1995, 0, 1900)))
        assertEquals(listOf(2010), timelineDecades(listOf(2012, 2019)))
        assertEquals(emptyList<Int>(), timelineDecades(listOf(0, 1900, 5)))
        assertTrue(groupTracksByDecade(listOf(track("a"), track("b"))).isEmpty())
        assertTrue(groupTracksByDecade(emptyList()).isEmpty())
        assertEquals(3, ArtistTimelineSpec.THIN_DECADE)
        assertEquals(60, ArtistTimelineSpec.MAX_TRACKS)
        assertEquals("unknown", TIMELINE_UNKNOWN)
    }

    @DisplayName("F20: attachMemory pure row - deterministic id, LITE nulls, blank no-ops")
    @Test
    fun f20_attachMemory() {
        val at = 1_756_400_123_456L
        val tag = attachMemory("saavn|video|abc", at, "rooftop, rain, this exact song")
        assertNotNull(tag)
        tag!!
        assertEquals("saavn|video|abc:1756400123", tag.id)
        assertEquals("saavn|video|abc", tag.recordingKey)
        assertEquals(at, tag.at)
        assertNull(tag.lat)
        assertNull(tag.lng)
        assertNull(tag.photoUri)
        assertEquals("rooftop, rain, this exact song", tag.note)

        assertNull(attachMemory("k", 1L, "   "))
        assertNull(attachMemory("k", 1L, ""))
        assertNull(attachMemory("", 1L, "note"))

        assertEquals(memoryTagId("k", 1_000_000L), memoryTagId("k", 1_000_999L))
        assertFalse(memoryTagId("k", 1_000_000L) == memoryTagId("k", 1_001_000L))
        assertEquals("k:1", memoryTagId("k", 1_000L))
        assertEquals("k:0", memoryTagId("k", -500L))
        val negativeAt = attachMemory("k", -500L, "clamped")!!
        assertEquals(0L, negativeAt.at)
        assertEquals("k:0", negativeAt.id)
    }

    @DisplayName("F20: sanitizeMemoryNote strips controls, collapses 3+ newlines, trims, 240 cap")
    @Test
    fun f20_sanitizeMemoryNote() {
        assertEquals("abc", sanitizeMemoryNote("a\u0007b\u001fc"))
        assertEquals("one\n\ntwo", sanitizeMemoryNote("one\n\n\n\ntwo"))
        assertEquals("padded", sanitizeMemoryNote("  padded  "))
        assertEquals(240, sanitizeMemoryNote("x".repeat(300)).length)
        assertEquals("", sanitizeMemoryNote(null))
        assertEquals(500, MEMORY_TAGS_CAP)
        assertEquals(240, MEMORY_TAGS_MAX_NOTE_CHARS)
        assertEquals(3, MEMORY_TAGS_PREVIEW_COUNT)
        assertEquals(3, attachmentPreviewCount())
    }

    private class FakeMemoryStore : MemoryTagsStore {
        val rows = LinkedHashMap<String, MemoryTag>()
        var fail = false
        override suspend fun get(id: String): MemoryTag? {
            if (fail) throw IllegalStateException("db down")
            return rows[id]
        }
        override suspend fun all(): List<MemoryTag> {
            if (fail) throw IllegalStateException("db down")
            return rows.values.toList()
        }
        override suspend fun put(tag: MemoryTag) {
            rows[tag.id] = tag.copy()
        }
        override suspend fun del(id: String) {
            rows.remove(id)
        }
    }

    @DisplayName("F20: MemoryTagsService attach/list newest-first/filter/remove/count and failure degrade")
    @Test
    fun f20_memoryTagsService_crud() = runBlocking {
        val store = FakeMemoryStore()
        val svc = MemoryTagsService(store)
        svc.attach("k1", 1_000L, "first")
        svc.attach("k1", 3_000L, "third")
        svc.attach("k2", 2_000L, "other song")
        assertEquals(listOf("third", "other song", "first"), svc.list().map { it.note })
        assertEquals(listOf("third", "first"), svc.list("k1").map { it.note })
        assertEquals(3, svc.count())

        val saved = svc.attach("k1", 10_000L, "gone soon")!!
        assertTrue(svc.remove(saved.id))
        assertFalse(svc.remove(saved.id))
        assertFalse(svc.remove(""))
        assertEquals(3, svc.count())

        store.fail = true
        assertEquals(emptyList<MemoryTag>(), svc.list())
        assertEquals(emptyList<MemoryTag>(), svc.list("k1"))
        assertEquals(0, svc.count())
    }

    @DisplayName("F20: MemoryTagsService re-tag keeps original at and returns the STORED row")
    @Test
    fun f20_memoryTagsService_retag() = runBlocking {
        val store = FakeMemoryStore()
        val svc = MemoryTagsService(store)
        val first = svc.attach("k", 1_000_500L, "typed in a hurry")!!
        assertEquals(1_000_500L, first.at)
        val retag = svc.attach("k", 1_000_900L, "the corrected memory")!!
        assertEquals(1_000_500L, retag.at)
        assertEquals("the corrected memory", retag.note)
        val rows = svc.list("k")
        assertEquals(1, rows.size)
        assertEquals(1_000_500L, rows[0].at)
        assertEquals(1_000_500L, store.rows.getValue("k:1000").at)
    }

    @DisplayName("F20: MemoryTagsService literal 500 cap evicts oldest, fresh always survives")
    @Test
    fun f20_memoryTagsService_cap500() = runBlocking {
        val store = FakeMemoryStore()
        val svc = MemoryTagsService(store)
        for (i in 0 until 500) {
            svc.attach("k$i", 1_000_000L + i * 1_000L, "m$i")
        }
        assertEquals(500, svc.count())
        val fresh = svc.attach("k-new", 999_999_999_999L, "the moment that matters")!!
        assertNotNull(fresh)
        assertEquals(500, svc.count())
        val newest = svc.list()
        assertEquals("the moment that matters", newest.first().note)
        assertNull(store.rows.values.firstOrNull { it.note == "m0" })
        assertNotNull(store.rows.values.firstOrNull { it.note == "m499" })

        // fresh row older than every stored moment still survives; skip consumes eviction
        val oldFresh = svc.attach("k-old", 500_000L, "older than every stored moment")!!
        assertEquals(500, svc.count())
        val all = store.rows.values.toList()
        assertNotNull(all.firstOrNull { it.note == "older than every stored moment" && it.id == oldFresh.id })
        assertNull(all.firstOrNull { it.note == "m1" })
    }

    @DisplayName("F20: bookmark pure helpers ids, snap, note trim/cap, labels, press classifier")
    @Test
    fun f20_bookmarkPure() {
        assertEquals(50, BookmarkSpec.PER_TRACK_CAP)
        assertEquals(500, BookmarkSpec.TOTAL_CAP)
        assertEquals(120, BookmarkSpec.MAX_NOTE_CHARS)
        assertEquals(550, BookmarkSpec.LONG_PRESS_MS)
        assertEquals(10, BookmarkSpec.MOVE_TOLERANCE_PX)
        assertEquals(1000, BookmarkSpec.SNAP_MS)
        assertEquals(14, BookmarkSpec.DOT_HIT_PX)
        // TS BOOKMARKS.dotDeletePx = 4 (narrow hold-to-DELETE radius, deliberately
        // distinct from the generous 14px tap-to-JUMP radius).
        assertEquals(4, BookmarkSpec.DOT_HOLD_PX)

        assertEquals("tum hi ho::arijit singh:65", bookmarkIdOf("tum hi ho::arijit singh", 65432.0))
        assertEquals("tum hi ho::arijit singh:65", bookmarkIdOf("tum hi ho::arijit singh", 65100.0))
        assertEquals("channa mereya::arijit singh:65", bookmarkIdOf("channa mereya::arijit singh", 65432.0))
        assertEquals("k:0", bookmarkIdOf("k", -40.0))

        assertEquals(65000.0, snapBookmarkPosition(65432.0))
        assertEquals(65000.0, snapBookmarkPosition(65001.0))
        assertEquals(66000.0, snapBookmarkPosition(65501.0))
        assertEquals(0.0, snapBookmarkPosition(-40.0))

        assertEquals("chorus drop here", sanitizeBookmarkNote("  chorus drop \u0007here "))
        assertEquals(120, sanitizeBookmarkNote("x".repeat(300)).length)
        assertEquals("", sanitizeBookmarkNote(null))

        assertEquals("0:00", bookmarkTimeLabel(0.0))
        assertEquals("0:00", bookmarkTimeLabel(-5.0))
        assertEquals("0:59", bookmarkTimeLabel(59000.0))
        assertEquals("1:05", bookmarkTimeLabel(65432.0))
        assertEquals("1:00", bookmarkTimeLabel(60000.0))

        assertEquals(PressVerdict.SCRUB, classifyPress(0.0, 0.0))
        assertEquals(PressVerdict.SCRUB, classifyPress(120.0, 0.0))
        assertEquals(PressVerdict.SCRUB, classifyPress(300.0, 80.0))
        assertEquals(PressVerdict.SCRUB, classifyPress(549.0, 0.0))
        assertEquals(PressVerdict.SCRUB, classifyPress(900.0, 11.0))
        assertEquals(PressVerdict.SCRUB, classifyPress(5000.0, 400.0))
        assertEquals(PressVerdict.BOOKMARK, classifyPress(550.0, 0.0))
        assertEquals(PressVerdict.BOOKMARK, classifyPress(1200.0, 3.0))
        assertEquals(PressVerdict.BOOKMARK, classifyPress(550.0, 10.0))
        assertEquals("scrub", PressVerdict.SCRUB.wire)
        assertEquals("bookmark", PressVerdict.BOOKMARK.wire)
    }

    private class FakeBookmarkStore : BookmarksStore {
        val rows = LinkedHashMap<String, Bookmark>()
        var fail = false
        override suspend fun forTrack(recordingKey: String): List<Bookmark> = rows.values.filter { it.recordingKey == recordingKey }
        override suspend fun all(): List<Bookmark> {
            if (fail) throw IllegalStateException("db down")
            return rows.values.toList()
        }
        override suspend fun put(b: Bookmark) {
            rows[b.id] = b.copy()
        }
        override suspend fun del(id: String) {
            rows.remove(id)
        }
    }

    @DisplayName("F20: BookmarkService CRUD, update keeps createdAt, honest null invalid")
    @Test
    fun f20_bookmarkService_crud() = runBlocking {
        val svc = BookmarkService(FakeBookmarkStore())
        svc.add("song::artist", 90000.0, "the drop", 1000L)
        svc.add("song::artist", 30000.0, "", 1001L)
        svc.add("other::artist", 10000.0, "", 1002L)
        val mine = svc.list("song::artist")
        assertEquals(listOf(30000.0, 90000.0), mine.map { it.positionMs })
        assertEquals(emptyList<Bookmark>(), svc.list("nothing::here"))
        assertEquals(3, svc.count())

        val again = svc.add("song::artist", 65400.0, "second", 9000L)!!
        assertEquals("second", again.note)
        assertEquals(65000.0, again.positionMs)
        assertEquals(9000L, again.createdAt)
        val updated = svc.add("song::artist", 65000.0, "updated", 9100L)!!
        assertEquals("updated", updated.note)
        assertEquals(9000L, updated.createdAt)
        assertEquals(4, svc.count())

        assertNull(svc.add("", 1000.0, "", 1000L))
        assertNull(svc.add("song::artist", -5.0, "", 1000L))
        assertNull(svc.add("song::artist", Double.NaN, "", 1000L))
    }

    @DisplayName("F20: BookmarkService per-track cap 50 and global cap 500 FIFO excluding fresh")
    @Test
    fun f20_bookmarkService_caps() = runBlocking {
        val store = FakeBookmarkStore()
        val svc = BookmarkService(store)
        for (i in 0 until 51) {
            svc.add("song::artist", (i * 10000).toDouble(), "n$i", 1000L + i)
        }
        val mine = svc.list("song::artist")
        assertEquals(50, mine.size)
        assertEquals(50, svc.count())
        assertNull(mine.firstOrNull { it.note == "n0" })
        assertNotNull(mine.firstOrNull { it.note == "n50" })

        val global = BookmarkService(FakeBookmarkStore())
        for (i in 0 until 495) {
            global.add("trackA$i::x", 1000.0, "", 1000L + i)
        }
        for (i in 0 until 10) {
            global.add("trackB$i::x", 1000.0, "", 2000L + i)
        }
        assertEquals(500, global.count())
        assertEquals(emptyList<Bookmark>(), global.list("trackA0::x"))
        assertEquals(emptyList<Bookmark>(), global.list("trackA4::x"))
        assertEquals(1, global.list("trackA5::x").size)
        assertEquals(1, global.list("trackB9::x").size)
    }

    private suspend fun assertCancellationPropagates(block: suspend () -> Unit) {
        var thrown: Throwable? = null
        try {
            block()
        } catch (t: Throwable) {
            thrown = t
        }
        assertTrue(
            thrown is CancellationException,
            "expected CancellationException to propagate, got $thrown",
        )
    }

    @DisplayName("F20: MemoryTagsService list/count never swallow CancellationException")
    @Test
    fun f20_memoryTagsService_cancellationPropagates() = runBlocking {
        val svc = MemoryTagsService(object : MemoryTagsStore {
            override suspend fun get(id: String): MemoryTag? = throw CancellationException("get-cancelled")
            override suspend fun all(): List<MemoryTag> = throw CancellationException("all-cancelled")
            override suspend fun put(tag: MemoryTag) = throw CancellationException("put-cancelled")
            override suspend fun del(id: String) = throw CancellationException("del-cancelled")
        })
        assertCancellationPropagates { svc.list() }
        assertCancellationPropagates { svc.list("k") }
        assertCancellationPropagates { svc.count() }
    }

    @DisplayName("F20: BookmarkService list/count never swallow CancellationException")
    @Test
    fun f20_bookmarkService_cancellationPropagates() = runBlocking {
        val svc = BookmarkService(object : BookmarksStore {
            override suspend fun forTrack(recordingKey: String): List<Bookmark> =
                throw CancellationException("forTrack-cancelled")
            override suspend fun all(): List<Bookmark> = throw CancellationException("all-cancelled")
            override suspend fun put(b: Bookmark) = throw CancellationException("put-cancelled")
            override suspend fun del(id: String) = throw CancellationException("del-cancelled")
        })
        assertCancellationPropagates { svc.list("k") }
        assertCancellationPropagates { svc.count() }
    }

    @DisplayName("F20: BookmarkService remove honesty and list/count failure degrade")
    @Test
    fun f20_bookmarkService_removeAndFailures() = runBlocking {
        val store = FakeBookmarkStore()
        val svc = BookmarkService(store)
        val bm = svc.add("song::artist", 65000.0, "", 1000L)!!
        assertTrue(svc.remove(bm.id))
        assertFalse(svc.remove(bm.id))
        assertFalse(svc.remove(""))
        assertEquals(emptyList<Bookmark>(), svc.list("song::artist"))

        store.fail = true
        assertEquals(emptyList<Bookmark>(), svc.list("song::artist"))
        assertEquals(0, svc.count())
    }
}
