package com.tsf.music.feature.core.library

import com.tsf.music.core.model.Playlist
import com.tsf.music.core.model.Track
import kotlin.math.floor

/**
 * Pinned-first crate ordering — exact port of
 * `src/storage/libraryOrder.ts` (v5.2.1 FIX-A3). Returns a new list;
 * never mutates the caller's order.
 */
fun sortPlaylistsPinnedFirst(list: List<Playlist>): List<Playlist> =
    list.sortedWith { a, b ->
        val pa = a.pinnedAt ?: 0L
        val pb = b.pinnedAt ?: 0L
        when {
            pa != 0L && pb != 0L -> pb.compareTo(pa) // newest pin leads
            pa != 0L -> -1
            pb != 0L -> 1
            else -> 0 // stable: unpinned rows keep caller order
        }
    }

/** Artist timeline pure core — port of `src/ai/artistTimeline.ts`. */
const val TIMELINE_UNKNOWN = "unknown"

object ArtistTimelineSpec {
    const val THIN_DECADE = 3
    const val MAX_TRACKS = 60
}

data class TimelineAlbum(
    val id: String,
    val title: String,
    val year: Int? = null,
)

fun groupAlbumsByYear(albums: List<TimelineAlbum>): LinkedHashMap<String, List<TimelineAlbum>> {
    val out = LinkedHashMap<String, MutableList<TimelineAlbum>>()
    for (album in albums) {
        val year = album.year
        val key = if (year != null && year > 1900) ((year / 10) * 10).toString() else TIMELINE_UNKNOWN
        out.getOrPut(key) { mutableListOf() }.add(album)
    }
    val keys = out.keys.sortedWith { x, y ->
        when {
            x == TIMELINE_UNKNOWN -> 1
            y == TIMELINE_UNKNOWN -> -1
            else -> y.toInt().compareTo(x.toInt())
        }
    }
    val sorted = LinkedHashMap<String, List<TimelineAlbum>>()
    for (k in keys) sorted[k] = out.getValue(k).toList()
    return sorted
}

fun groupTracksByYear(tracks: List<Track>): LinkedHashMap<Int, List<Track>> {
    val out = LinkedHashMap<Int, MutableList<Track>>()
    for (t in tracks) {
        val year = t.year
        if (year == null || year <= 1900) continue
        out.getOrPut(year) { mutableListOf() }.add(t)
    }
    val sorted = LinkedHashMap<Int, List<Track>>()
    for (k in out.keys.sortedDescending()) sorted[k] = out.getValue(k).toList()
    return sorted
}

fun groupTracksByDecade(tracks: List<Track>): LinkedHashMap<Int, List<Track>> {
    val out = LinkedHashMap<Int, MutableList<Track>>()
    for (t in tracks) {
        val year = t.year
        if (year == null || year <= 1900) continue
        val decade = floor(year / 10.0).toInt() * 10
        out.getOrPut(decade) { mutableListOf() }.add(t)
    }
    val sorted = LinkedHashMap<Int, List<Track>>()
    for (k in out.keys.sortedDescending()) sorted[k] = out.getValue(k).toList()
    return sorted
}

fun timelineDecades(years: List<Int>): List<Int> =
    years.filter { it > 1900 }
        .map { floor(it / 10.0).toInt() * 10 }
        .distinct()
        .sortedDescending()

/** Memory tags (F20 LITE) — pure contract port of `src/storage/memoryTags.ts`. */
data class MemoryTag(
    val id: String,
    val recordingKey: String,
    val lat: Double?,
    val lng: Double?,
    val at: Long,
    val photoUri: String?,
    val note: String,
)

const val MEMORY_TAGS_CAP = 500
const val MEMORY_TAGS_MAX_NOTE_CHARS = 240
const val MEMORY_TAGS_PREVIEW_COUNT = 3

fun attachmentPreviewCount(): Int = MEMORY_TAGS_PREVIEW_COUNT

fun memoryDateLabel(at: Long): String {
    val fmt = java.text.SimpleDateFormat("MMM d · HH:mm", java.util.Locale.US)
    return fmt.format(java.util.Date(at))
}

fun memoryTagId(recordingKey: String, at: Long): String =
    "$recordingKey:${maxOf(0L, Math.floorDiv(at, 1000L))}"

fun sanitizeMemoryNote(raw: String?): String =
    (raw ?: "")
        .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]"), "")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()
        .take(MEMORY_TAGS_MAX_NOTE_CHARS)

fun attachMemory(recordingKey: String, at: Long, note: String): MemoryTag? {
    val clean = sanitizeMemoryNote(note)
    if (recordingKey.isEmpty() || clean.isEmpty()) return null
    return MemoryTag(
        id = memoryTagId(recordingKey, at),
        recordingKey = recordingKey,
        lat = null,
        lng = null,
        at = maxOf(0L, at),
        photoUri = null,
        note = clean,
    )
}
