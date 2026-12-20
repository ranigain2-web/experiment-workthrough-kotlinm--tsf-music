package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.Concert as ConcertSpec
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.util.Calendar
import kotlin.math.floor

/**
 * F23 concert import — pure port of `src/ai/concert.ts` (MAGNUM OPUS F18).
 *
 * The code IS the room: playlist + synchronized start timestamp travel as ONE
 * base64url JSON code (v1). No server, no accounts. A `streamUrl` is
 * unrepresentable in [ConcertTrack] and stripped field-by-field by
 * [pickConcertTrack]; decode rejects any payload carrying a playback handle
 * under any name. Corrupt / wrong-version / oversized payloads decode to
 * `null` — an honest failure the UI toasts, never a fabricated room.
 *
 * The ±[ConcertSpec.CLOCK_DRIFT_MS] clock drift is real (two phones' clocks
 * differ); [concertStartPlan] discloses it and never hides a late join.
 */

data class ConcertTrack(
    val id: String,
    val title: String,
    val artist: String,
    val artwork: String? = null,
    val duration: Double? = null,
    /** Provider identifier (never a playback handle): saavn | itunes | youtube. */
    val source: String? = null,
    val saavnId: String? = null,
)

data class ConcertPayload(
    val v: Int,
    val startAt: Long,
    val at: Long,
    val tracks: List<ConcertTrack>,
)

data class ConcertStartPlan(
    val delayMs: Long,
    val late: Boolean,
)

/**
 * Loose input row accepted by [pickConcertTrack] / [encodeConcert].
 * Stream handles may exist on the way IN (a provider queue row carries them)
 * and are deliberately never copied into [ConcertTrack] or the payload.
 */
data class ConcertTrackInput(
    val id: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val artwork: String? = null,
    val duration: Double? = null,
    val source: String? = null,
    val saavnId: String? = null,
    val streamUrl: String? = null,
    val encryptedUrl: String? = null,
    val previewUrl: String? = null,
)

private val CONCERT_SOURCES = setOf("saavn", "itunes", "youtube")
private val CONCERT_HANDLE_KEYS = listOf("streamUrl", "encryptedUrl", "previewUrl")

private fun jsRound(x: Double): Double = floor(x + 0.5)

private fun localMidnight(now: Long): Long {
    val cal = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    return cal.timeInMillis
}

/** Convenience mapping for a queue [Track] — carries identifiers, never handles out. */
fun concertInputOf(track: Track): ConcertTrackInput = ConcertTrackInput(
    id = track.id,
    title = track.title,
    artist = track.artist,
    artwork = track.artwork,
    duration = track.duration,
    source = track.source.wire,
    saavnId = track.saavnId,
    streamUrl = track.streamUrl,
    encryptedUrl = track.encryptedUrl,
    previewUrl = track.previewUrl,
)

/**
 * THE STRIPPER: builds a [ConcertTrack] field-by-field with per-field caps.
 * A row without a nameable id/title/artist is refused; an unknown provider is
 * dropped (never laundered); a `saavnId` only rides on a `saavn` row.
 */
fun pickConcertTrack(t: ConcertTrackInput?): ConcertTrack? {
    if (t == null) return null
    val id = t.id
    val title = t.title
    val artist = t.artist
    if (id.isNullOrEmpty() || title.isNullOrEmpty() || artist.isNullOrEmpty()) return null
    val source = t.source?.takeIf { it in CONCERT_SOURCES }
    val artwork = t.artwork?.takeIf { it.isNotEmpty() }?.take(ConcertSpec.MAX_ARTWORK_CHARS)
    val duration = t.duration?.takeIf { it.isFinite() && it > 0.0 }?.let { jsRound(it) }
    return ConcertTrack(
        id = id.take(ConcertSpec.MAX_ID_CHARS),
        title = title.take(ConcertSpec.MAX_TITLE_CHARS),
        artist = artist.take(ConcertSpec.MAX_ARTIST_CHARS),
        artwork = artwork,
        duration = duration,
        source = source,
        saavnId = if (source == "saavn" && !t.saavnId.isNullOrEmpty()) {
            t.saavnId.take(ConcertSpec.MAX_ID_CHARS)
        } else {
            null
        },
    )
}

private fun concertJsonString(s: String): String = buildString {
    append('"')
    for (c in s) {
        when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            else -> if (c.code < 0x20) {
                append("\\u").append(c.code.toString(16).padStart(4, '0'))
            } else {
                append(c)
            }
        }
    }
    append('"')
}

private fun concertJsonNumber(x: Double): String {
    if (!x.isFinite()) return "null"
    if (x == 0.0) return "0"
    if (x == floor(x) && kotlin.math.abs(x) < 1e15) return x.toLong().toString()
    val text = x.toString()
    return if (text.endsWith(".0")) text.dropLast(2) else text
}

private fun concertPayloadJson(payload: ConcertPayload): String {
    val sb = StringBuilder()
    sb.append("{\"v\":").append(payload.v)
    sb.append(",\"startAt\":").append(payload.startAt)
    sb.append(",\"at\":").append(payload.at)
    sb.append(",\"tracks\":[")
    payload.tracks.forEachIndexed { index, t ->
        if (index > 0) sb.append(',')
        sb.append("{\"id\":").append(concertJsonString(t.id))
        sb.append(",\"title\":").append(concertJsonString(t.title))
        sb.append(",\"artist\":").append(concertJsonString(t.artist))
        if (t.artwork != null) sb.append(",\"artwork\":").append(concertJsonString(t.artwork))
        if (t.duration != null) sb.append(",\"duration\":").append(concertJsonNumber(t.duration))
        if (t.source != null) sb.append(",\"source\":").append(concertJsonString(t.source))
        if (t.source == "saavn" && !t.saavnId.isNullOrEmpty()) {
            sb.append(",\"saavnId\":").append(concertJsonString(t.saavnId))
        }
        sb.append('}')
    }
    sb.append("]}")
    return sb.toString()
}

/**
 * THE ENCODER (pure): rows are stripped + field-capped; > [ConcertSpec.MAX_TRACKS]
 * input rows or an empty room is a REFUSAL (`null`). The size gate runs on the
 * FINISHED base64url code so encode and decode agree on one bound.
 */
fun encodeConcert(
    playlist: List<ConcertTrackInput>,
    startAt: Long,
    now: Long = localMidnight(System.currentTimeMillis()),
): String? {
    if (playlist.size > ConcertSpec.MAX_TRACKS) return null
    val tracks = ArrayList<ConcertTrack>(playlist.size)
    for (row in playlist) {
        val picked = pickConcertTrack(row)
        if (picked != null) tracks.add(picked)
    }
    if (tracks.isEmpty()) return null
    val json = concertPayloadJson(
        ConcertPayload(v = ConcertSpec.VERSION, startAt = startAt, at = now, tracks = tracks),
    )
    val code = bytesToB64url(utf8Bytes(json))
    if (code.length > ConcertSpec.MAX_CODE_CHARS) return null
    return code
}

private val concertJson = Json { ignoreUnknownKeys = true }

private fun strictString(obj: JsonObject, key: String): String? {
    val el: JsonElement = obj[key] ?: return null
    if (el is JsonNull) return null
    val prim = el as? JsonPrimitive ?: return null
    if (!prim.isString) return null
    return prim.content
}

private fun strictNumber(obj: JsonObject, key: String): Double? {
    val el: JsonElement = obj[key] ?: return null
    if (el is JsonNull) return null
    val prim = el as? JsonPrimitive ?: return null
    if (prim.isString) return null
    return prim.doubleOrNull
}

private fun decodeConcertTrack(el: JsonElement): ConcertTrack? {
    val obj = el as? JsonObject ?: return null
    for (handle in CONCERT_HANDLE_KEYS) {
        if (obj.containsKey(handle)) return null
    }
    val id = strictString(obj, "id") ?: return null
    val title = strictString(obj, "title") ?: return null
    val artist = strictString(obj, "artist") ?: return null
    if (id.isEmpty() || title.isEmpty() || artist.isEmpty()) return null
    if (id.length > ConcertSpec.MAX_ID_CHARS) return null
    if (title.length > ConcertSpec.MAX_TITLE_CHARS) return null
    if (artist.length > ConcertSpec.MAX_ARTIST_CHARS) return null

    val artwork = if (obj.containsKey("artwork")) {
        val value = strictString(obj, "artwork") ?: return null
        if (value.length > ConcertSpec.MAX_ARTWORK_CHARS) return null
        value
    } else {
        null
    }

    val source = if (obj.containsKey("source")) {
        val value = strictString(obj, "source") ?: return null
        if (value !in CONCERT_SOURCES) return null
        value
    } else {
        null
    }

    val saavnId = if (obj.containsKey("saavnId")) {
        val value = strictString(obj, "saavnId") ?: return null
        if (value.length > ConcertSpec.MAX_ID_CHARS) return null
        value
    } else {
        null
    }

    val duration = strictNumber(obj, "duration")?.takeIf { it.isFinite() && it > 0.0 }

    return pickConcertTrack(
        ConcertTrackInput(
            id = id,
            title = title,
            artist = artist,
            artwork = artwork,
            duration = duration,
            source = source,
            saavnId = saavnId,
        ),
    )
}

private fun decodeConcertRaw(code: String): ConcertPayload? {
    val raw = bytesToUtf8(b64urlToBytes(code))
    val root = concertJson.parseToJsonElement(raw) as? JsonObject ?: return null
    val vNumber = strictNumber(root, "v") ?: return null
    if (!vNumber.isFinite() || vNumber != ConcertSpec.VERSION.toDouble()) return null
    val version = vNumber.toInt()

    val startAtNumber = strictNumber(root, "startAt") ?: return null
    if (!startAtNumber.isFinite()) return null
    if (startAtNumber < Long.MIN_VALUE.toDouble() || startAtNumber > Long.MAX_VALUE.toDouble()) return null
    val startAt = startAtNumber.toLong()

    val at = strictNumber(root, "at")?.takeIf { it.isFinite() }?.toLong() ?: 0L

    val tracksArr = root["tracks"] as? JsonArray ?: return null
    if (tracksArr.isEmpty() || tracksArr.size > ConcertSpec.MAX_TRACKS) return null
    val tracks = ArrayList<ConcertTrack>(tracksArr.size)
    for (el in tracksArr) {
        val track = decodeConcertTrack(el) ?: return null
        tracks.add(track)
    }
    return ConcertPayload(v = version, startAt = startAt, at = at, tracks = tracks)
}

/**
 * THE DECODER (pure, tolerant): any corruption / wrong version / over-cap code
 * or field / playback-handle key ⇒ `null`. The size gate runs BEFORE base64 or
 * JSON work; cancellation always propagates.
 */
fun decodeConcert(code: String?): ConcertPayload? {
    if (code.isNullOrEmpty()) return null
    if (code.length > ConcertSpec.MAX_CODE_CHARS) return null
    return try {
        decodeConcertRaw(code)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        // Corrupt base64 / malformed JSON / wrong types are an honest null,
        // never a crash and never a fabricated room (TS decodeConcert).
        null
    }
}

/**
 * THE RESOLVABLE MAP (pure): [ConcertTrack] → the `:core:model.Track` shape the
 * queue accepts, field-by-field. Absent source defaults to saavn; identifiers
 * (`source`, `saavnId`) ride along rescue-ready; no stream handle is produced.
 */
fun concertRowToTrack(t: ConcertTrack): Track = Track(
    id = t.id,
    title = t.title,
    artist = t.artist,
    artwork = t.artwork ?: "",
    duration = if (t.duration != null && t.duration > 0.0) t.duration else 0.0,
    source = when (t.source) {
        "itunes" -> TrackSource.ITUNES
        "youtube" -> TrackSource.YOUTUBE
        else -> TrackSource.SAAVN
    },
    saavnId = if (t.source == "saavn" && !t.saavnId.isNullOrEmpty()) t.saavnId else null,
    previewOnly = false,
)

/**
 * THE RECEIVER'S START PLAN: starts at max(now, startAt); a join more than
 * [ConcertSpec.CLOCK_DRIFT_MS] past the planned start is honestly `late`.
 */
fun concertStartPlan(payload: ConcertPayload, now: Long): ConcertStartPlan {
    val delta = payload.startAt - now
    return ConcertStartPlan(
        delayMs = maxOf(0L, delta),
        late = delta < -ConcertSpec.CLOCK_DRIFT_MS,
    )
}
