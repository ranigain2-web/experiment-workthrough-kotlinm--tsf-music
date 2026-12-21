package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.TasteDna as TasteDnaConfig
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.util.Calendar
import kotlin.math.floor

/** Aggregate-only, shareable taste summary. */
data class DnaArtist(val n: String, val w: Double)

data class TasteDna(
    val v: Int,
    val artists: List<DnaArtist>,
    val genres: List<DnaArtist>,
    val energy: Double,
    val valence: Double,
    val at: Long,
)

data class BridgeArtist(val n: String, val w: Double, val from: String)

data class TasteBlend(
    val shared: List<DnaArtist>,
    val bridge: List<BridgeArtist>,
    val energy: Double,
    val valence: Double,
)

private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

/** JS `Math.round(x * 100) / 100` — ties go toward +∞; non-finite propagates until JSON maps it to null. */
private fun round2(x: Double): Double = floor(x * 100.0 + 0.5) / 100.0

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

/** Aggregates only: bounded top artists/genres, rounded feature centers, day precision. */
fun buildTasteDna(profile: TasteProfile, now: Long = System.currentTimeMillis()): TasteDna {
    val artists = profile.artists.entries
        .sortedWith(compareByDescending<Map.Entry<String, com.tsf.music.core.mindbeat.AffinityEntry>> { it.value.w }.thenBy { it.key })
        .take(TasteDnaConfig.ARTIST_COUNT)
        .map { DnaArtist(it.key, round2(it.value.w)) }
    val genres = profile.genres.entries
        .filter { !it.key.startsWith("__") }
        .sortedWith(compareByDescending<Map.Entry<String, com.tsf.music.core.mindbeat.AffinityEntry>> { it.value.w }.thenBy { it.key })
        .take(TasteDnaConfig.GENRE_COUNT)
        .map { DnaArtist(it.key, round2(it.value.w)) }
    return TasteDna(
        v = TasteDnaConfig.VERSION,
        artists = artists,
        genres = genres,
        energy = round2(profile.proxy.energyPref.mean),
        valence = round2(profile.proxy.valencePref.mean),
        at = localMidnight(now),
    )
}

fun utf8Bytes(s: String): List<Int> {
    val out = ArrayList<Int>(s.length)
    var i = 0
    while (i < s.length) {
        var c = s[i].code
        if (c in 0xD800..0xDBFF && i + 1 < s.length) {
            val lo = s[i + 1].code
            if (lo in 0xDC00..0xDFFF) {
                c = 0x10000 + ((c - 0xD800) shl 10) + (lo - 0xDC00)
                i += 1
            }
        }
        when {
            c < 0x80 -> out.add(c)
            c < 0x800 -> {
                out.add(0xC0 or (c shr 6))
                out.add(0x80 or (c and 63))
            }
            c < 0x10000 -> {
                out.add(0xE0 or (c shr 12))
                out.add(0x80 or ((c shr 6) and 63))
                out.add(0x80 or (c and 63))
            }
            else -> {
                out.add(0xF0 or (c shr 18))
                out.add(0x80 or ((c shr 12) and 63))
                out.add(0x80 or ((c shr 6) and 63))
                out.add(0x80 or (c and 63))
            }
        }
        i += 1
    }
    return out
}

fun bytesToUtf8(bytes: List<Int>): String {
    val out = StringBuilder()
    var i = 0
    while (i < bytes.size) {
        val b = bytes[i] and 0xFF
        when {
            b < 0x80 -> {
                out.append(b.toChar())
                i += 1
            }
            b < 0xE0 -> {
                val b1 = bytes.getOrElse(i + 1) { 0 } and 63
                out.append((((b and 0x1F) shl 6) or b1).toChar())
                i += 2
            }
            b < 0xF0 -> {
                val b1 = bytes.getOrElse(i + 1) { 0 } and 63
                val b2 = bytes.getOrElse(i + 2) { 0 } and 63
                out.append((((b and 0x0F) shl 12) or (b1 shl 6) or b2).toChar())
                i += 3
            }
            else -> {
                val b1 = bytes.getOrElse(i + 1) { 0 } and 63
                val b2 = bytes.getOrElse(i + 2) { 0 } and 63
                val b3 = bytes.getOrElse(i + 3) { 0 } and 63
                val cp = ((b and 0x07) shl 18) or (b1 shl 12) or (b2 shl 6) or b3
                val hi = 0xD800 + ((cp - 0x10000) shr 10)
                val lo = 0xDC00 + ((cp - 0x10000) and 0x3FF)
                out.append(hi.toChar())
                out.append(lo.toChar())
                i += 4
            }
        }
    }
    return out.toString()
}

fun bytesToB64url(bytes: List<Int>): String {
    val out = StringBuilder()
    var i = 0
    while (i < bytes.size) {
        val b0 = bytes[i] and 0xFF
        val hasB1 = i + 1 < bytes.size
        val b1 = if (hasB1) bytes[i + 1] and 0xFF else 0
        val hasB2 = i + 2 < bytes.size
        val b2 = if (hasB2) bytes[i + 2] and 0xFF else 0
        out.append(B64_ALPHABET[b0 shr 2])
        out.append(B64_ALPHABET[((b0 and 3) shl 4) or (b1 shr 4)])
        if (!hasB1) break
        out.append(B64_ALPHABET[((b1 and 15) shl 2) or (b2 shr 6)])
        if (!hasB2) break
        out.append(B64_ALPHABET[b2 and 63])
        i += 3
    }
    return out.toString()
}

fun b64urlToBytes(s: String): List<Int> {
    val clean = s.replace(Regex("\\s+"), "")
    val out = ArrayList<Int>()
    var i = 0
    while (i < clean.length) {
        val chunk = clean.substring(i, minOf(i + 4, clean.length))
        val cs = IntArray(chunk.length) { idx ->
            val pos = B64_ALPHABET.indexOf(chunk[idx])
            if (pos < 0) throw IllegalArgumentException("bad base64")
            pos
        }
        val c0 = cs[0]
        val c1 = if (cs.size > 1) cs[1] else -1
        if (c1 < 0) {
            out.add((c0 shl 2) or 0)
            break
        }
        val b0 = (c0 shl 2) or (c1 shr 4)
        out.add(b0)
        val c2 = if (cs.size > 2) cs[2] else -1
        if (c2 < 0) break
        out.add(((c1 and 15) shl 4) or (c2 shr 2))
        val c3 = if (cs.size > 3) cs[3] else -1
        if (c3 < 0) break
        out.add(((c2 and 3) shl 6) or c3)
        i += 4
    }
    return out
}

private fun jsNumber(x: Double): String {
    if (!x.isFinite()) return "null"
    if (x == 0.0) return "0"
    if (x == Math.floor(x) && Math.abs(x) < 1e21) return x.toLong().toString()
    val text = x.toString()
    return if (text.endsWith(".0")) text.dropLast(2) else text
}

private fun jsonString(s: String): String = buildString {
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

private fun dnaToJson(dna: TasteDna): String {
    val sb = StringBuilder()
    sb.append("{\"v\":").append(dna.v)
    fun appendList(list: List<DnaArtist>) {
        sb.append('[')
        list.forEachIndexed { i, a ->
            if (i > 0) sb.append(',')
            sb.append("{\"n\":").append(jsonString(a.n)).append(",\"w\":").append(jsNumber(a.w)).append('}')
        }
        sb.append(']')
    }
    sb.append(",\"artists\":")
    appendList(dna.artists)
    sb.append(",\"genres\":")
    appendList(dna.genres)
    sb.append(",\"energy\":").append(jsNumber(dna.energy))
    sb.append(",\"valence\":").append(jsNumber(dna.valence))
    sb.append(",\"at\":").append(dna.at)
    sb.append('}')
    return sb.toString()
}

fun encodeTasteDna(dna: TasteDna): String = bytesToB64url(utf8Bytes(dnaToJson(dna)))

private val lenientJson = Json { isLenient = true; ignoreUnknownKeys = true }

private fun stringField(obj: JsonObject, key: String): String? {
    val el: JsonElement = obj[key] ?: return null
    if (el is JsonNull) return null
    val prim = el as? JsonPrimitive ?: return null
    if (!prim.isString) return null
    return prim.content
}

private fun numberField(obj: JsonObject, key: String): Double? {
    val el: JsonElement = obj[key] ?: return null
    if (el is JsonNull) return null
    val prim = el as? JsonPrimitive ?: return null
    if (prim.isString) return null
    return prim.doubleOrNull
}

/** Tolerant decode: whitespace tolerated; corrupt / wrong-version / malformed => null. */
fun decodeTasteDna(code: String?): TasteDna? {
    if (code.isNullOrBlank()) return null
    return try {
        val raw = bytesToUtf8(b64urlToBytes(code))
        val root = lenientJson.parseToJsonElement(raw) as? JsonObject ?: return null
        val version = (root["v"] as? JsonPrimitive)?.intOrNull
        if (version != TasteDnaConfig.VERSION) return null
        val artistsArr = root["artists"] as? JsonArray ?: return null
        val genresArr = root["genres"] as? JsonArray ?: return null

        fun clean(arr: JsonArray, limit: Int, dropMood: Boolean): List<DnaArtist> {
            val out = ArrayList<DnaArtist>()
            for (el in arr) {
                if (out.size >= limit) break
                val obj = el as? JsonObject ?: continue
                val name = stringField(obj, "n") ?: continue
                if (name.isEmpty() || name.length > 80) continue
                val w = numberField(obj, "w") ?: continue
                if (!w.isFinite() || w < 0.0) continue
                if (dropMood && name.startsWith("__")) continue
                out.add(DnaArtist(name, w))
            }
            return out
        }

        val energy = numberField(root, "energy")?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.5
        val valence = numberField(root, "valence")?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.5
        val at = numberField(root, "at")?.takeIf { it.isFinite() }?.toLong() ?: 0L
        TasteDna(
            v = TasteDnaConfig.VERSION,
            artists = clean(artistsArr, TasteDnaConfig.ARTIST_COUNT, false),
            genres = clean(genresArr, TasteDnaConfig.GENRE_COUNT, true),
            energy = energy,
            valence = valence,
            at = at,
        )
    } catch (e: CancellationException) {
        // Cancellation is never an honest "bad code" failure — propagate it.
        throw e
    } catch (_: Throwable) {
        // Corrupt / wrong-version / malformed codes are an honest null,
        // never a crash and never a fabricated blend (TS decodeTasteDna).
        null
    }
}

fun computeBlend(mine: TasteDna, theirs: TasteDna): TasteBlend {
    fun key(n: String): String = n.trim().lowercase()

    val mineKeys = LinkedHashMap<String, DnaArtist>()
    for (a in mine.artists) mineKeys[key(a.n)] = a
    val theirsKeys = LinkedHashMap<String, DnaArtist>()
    for (a in theirs.artists) theirsKeys[key(a.n)] = a

    val shared = ArrayList<DnaArtist>()
    for ((k, a) in mineKeys) {
        val b = theirsKeys[k]
        if (b != null) shared.add(DnaArtist(a.n, round2((a.w + b.w) / 2.0)))
    }
    shared.sortWith(compareByDescending<DnaArtist> { it.w }.thenBy { it.n })

    val mineSet = mineKeys.keys
    val theirsSet = theirsKeys.keys
    val bridgeMine = mine.artists
        .filter { key(it.n) !in theirsSet }
        .sortedWith(compareByDescending<DnaArtist> { it.w }.thenBy { it.n })
        .take(TasteDnaConfig.BRIDGE_PER_SIDE)
        .map { BridgeArtist(it.n, it.w, "mine") }
    val bridgeTheirs = theirs.artists
        .filter { key(it.n) !in mineSet }
        .sortedWith(compareByDescending<DnaArtist> { it.w }.thenBy { it.n })
        .take(TasteDnaConfig.BRIDGE_PER_SIDE)
        .map { BridgeArtist(it.n, it.w, "theirs") }

    val bridge = (bridgeMine + bridgeTheirs).sortedWith(
        compareByDescending<BridgeArtist> { it.w }
            .thenBy { it.n }
            .thenBy { if (it.from == "mine") 0 else 1 },
    )
    return TasteBlend(
        shared = shared,
        bridge = bridge,
        energy = round2((mine.energy + theirs.energy) / 2.0),
        valence = round2((mine.valence + theirs.valence) / 2.0),
    )
}
