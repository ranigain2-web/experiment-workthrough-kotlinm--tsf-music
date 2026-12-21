package com.tsf.music

import com.tsf.music.core.database.DatabaseRuntime
import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.AffinitySource
import com.tsf.music.core.mindbeat.ArtistCluster
import com.tsf.music.core.mindbeat.Arm
import com.tsf.music.core.mindbeat.BlockName
import com.tsf.music.core.mindbeat.BlockCell
import com.tsf.music.core.mindbeat.Boundaries
import com.tsf.music.core.mindbeat.Clusters
import com.tsf.music.core.mindbeat.Corrections
import com.tsf.music.core.mindbeat.ExplorationState
import com.tsf.music.core.mindbeat.MoodCell
import com.tsf.music.core.mindbeat.PreferenceMoment
import com.tsf.music.core.mindbeat.ProxyStats
import com.tsf.music.core.mindbeat.SkipProfileEntry
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.TempoDist
import com.tsf.music.core.search.ResolvedFragment
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * LedgerKV — the structure-preserving codec for the `mindbeat.db` KV table
 * (issue #64 root-cause fix).
 *
 * The old codec fell through to `JsonPrimitive(value.toString())` for every
 * value that was not a primitive, so `TasteProfile`/`Corrections` round-trips
 * returned `String`s (and `Int`s came back as `Long`s) — the call-site
 * checkcast then threw `ClassCastException`. This codec stores every value in
 * a type-tagged JSON envelope (`{"$":"Int","v":3}`), so decode reconstructs
 * the exact runtime type:
 *
 *  - primitives keep their width (`Int` stays `Int`, `Long` stays `Long`);
 *  - containers (`List`/`Set`/`Map`) carry enveloped elements, so
 *    `Map<String, ResolvedFragment>` and `Map<String, Arm>` rebuild as real
 *    data classes, not stringly-typed maps;
 *  - the shipped data classes (`TasteProfile`, `Corrections`, `Arm`,
 *    `ResolvedFragment`) have explicit symmetric mappers;
 *  - unknown/opaque values are tagged `Opaque` and decode back as `null`
 *    (never a silent `toString` string);
 *  - legacy untagged JSON (written by the pre-fix codec) decodes with the
 *    plain JSON→Kotlin mapping so primitive keys stay readable;
 *  - corrupt rows decode as `null` and report through the degraded seam —
 *    never throw (G8 law).
 */
object LedgerKvCodec {
    private const val TAG = "$"
    private const val VALUE = "v"
    private const val CLASS = "c"

    private val json = Json { ignoreUnknownKeys = true; isLenient = false }

    // ── Encode ──────────────────────────────────────────────────────────

    fun encode(value: Any?): String = when (value) {
        null -> "null"
        is Boolean -> envelope("Bool", JsonPrimitive(value))
        is Int -> envelope("Int", JsonPrimitive(value))
        is Long -> envelope("Long", JsonPrimitive(value))
        is Double -> if (value.isFinite()) envelope("Double", JsonPrimitive(value)) else envelope("Double", JsonNull)
        is Float -> if (value.isFinite()) envelope("Float", JsonPrimitive(value)) else envelope("Float", JsonNull)
        is String -> envelope("Str", JsonPrimitive(value))
        is JsonElement -> envelope("Json", value)
        is TasteProfile -> envelope("TasteProfile", profileToJson(value))
        is Corrections -> envelope("Corrections", correctionsToJson(value))
        is Arm -> envelope("Arm", armToJson(value))
        is ResolvedFragment -> envelope("ResolvedFragment", fragmentToJson(value))
        is Map<*, *> -> envelope(
            "Map",
            buildJsonObject {
                for ((k, v) in value) put(k?.toString() ?: "null", encodeElement(v))
            },
        )
        is Set<*> -> envelope("Set", buildJsonArray { for (v in value) add(encodeElement(v)) })
        is Iterable<*> -> envelope("List", buildJsonArray { for (v in value) add(encodeElement(v)) })
        is Array<*> -> envelope("List", buildJsonArray { for (v in value) add(encodeElement(v)) })
        is Enum<*> -> envelope("Enum", buildJsonObject {
            put(CLASS, value::class.java.name)
            put(VALUE, value.name)
        })
        else -> envelope("Opaque", buildJsonObject {
            put(CLASS, value::class.java.name)
            put(VALUE, value.toString())
        })
    }.toString()

    private fun encodeElement(value: Any?): JsonElement = try {
        Json.parseToJsonElement(encode(value))
    } catch (t: Throwable) {
        JsonNull
    }

    private fun envelope(tag: String, payload: JsonElement): JsonObject = buildJsonObject {
        put(TAG, tag)
        put(VALUE, payload)
    }

    // ── Decode ──────────────────────────────────────────────────────────

    /** Corrupt rows decode as null (reported, never thrown). */
    fun decode(raw: String?): Any? {
        if (raw == null) return null
        val element = try {
            json.parseToJsonElement(raw)
        } catch (t: Throwable) {
            DatabaseRuntime.degraded("ledger.kv.corruptJson", t)
            return null
        }
        return decodeElement(element)
    }

    private fun decodeElement(element: JsonElement): Any? = when (element) {
        JsonNull -> null
        is JsonPrimitive -> decodePrimitive(element)
        is JsonArray -> element.mapNotNull { decodeElement(it) }
        is JsonObject -> {
            val tag = (element[TAG] as? JsonPrimitive)?.content
            if (tag == null) {
                // Legacy untagged object — plain JSON map.
                element.entries.associate { (k, v) -> k to decodeElement(v) }
            } else {
                decodeTagged(tag, element)
            }
        }
    }

    /** Legacy / plain JSON primitive keeps the natural JVM type. */
    private fun decodePrimitive(p: JsonPrimitive): Any = when {
        p.isString -> p.content
        p.booleanOrNull != null -> p.booleanOrNull!!
        p.longOrNull != null -> p.longOrNull!!
        p.doubleOrNull != null -> p.doubleOrNull!!
        else -> p.content
    }

    private fun decodeTagged(tag: String, envelope: JsonObject): Any? {
        val payload = envelope[VALUE] ?: return null
        return when (tag) {
            "Bool" -> (payload as? JsonPrimitive)?.booleanOrNull
            "Int" -> (payload as? JsonPrimitive)?.intOrNull
            "Long" -> (payload as? JsonPrimitive)?.longOrNull
            "Double" -> (payload as? JsonPrimitive)?.doubleOrNull
            "Float" -> (payload as? JsonPrimitive)?.doubleOrNull?.toFloat()
            "Str" -> (payload as? JsonPrimitive)?.content
            "Json" -> payload
            "Map" -> (payload as? JsonObject)?.entries?.associate { (k, v) -> k to decodeElement(v) }
            "List" -> (payload as? JsonArray)?.mapNotNull { decodeElement(it) }
            "Set" -> (payload as? JsonArray)?.mapNotNull { decodeElement(it) }?.toCollection(LinkedHashSet())
            "TasteProfile" -> profileFromJson(payload as? JsonObject)
            "Corrections" -> correctionsFromJson(payload as? JsonObject)
            "Arm" -> armFromJson(payload as? JsonObject)
            "ResolvedFragment" -> fragmentFromJson(payload as? JsonObject)
            "Enum", "Opaque" -> {
                // Type information the caller cannot reconstruct honestly —
                // return null rather than a string that would ClassCastException.
                DatabaseRuntime.degraded(
                    "ledger.kv.$tag",
                    IllegalStateException("opaque value of ${(envelope[CLASS] as? JsonPrimitive)?.content ?: tag}"),
                )
                null
            }
            else -> null
        }
    }

    // ── Corrections codec ───────────────────────────────────────────────

    private fun correctionsToJson(c: Corrections): JsonObject = buildJsonObject {
        put("mutedArtists", buildJsonArray { for (a in c.mutedArtists) add(JsonPrimitive(a)) })
        put("mutedTracks", buildJsonArray { for (t in c.mutedTracks) add(JsonPrimitive(t)) })
        put("boosts", buildJsonObject { for ((k, v) in c.boosts) put(k, JsonPrimitive(v)) })
        put("wrongLabels", buildJsonArray { for (w in c.wrongLabels) add(JsonPrimitive(w)) })
    }

    private fun correctionsFromJson(o: JsonObject?): Corrections {
        val c = Corrections()
        if (o == null) return c
        (o["mutedArtists"] as? JsonArray)?.forEach { el ->
            (el as? JsonPrimitive)?.content?.let { c.mutedArtists.add(it) }
        }
        (o["mutedTracks"] as? JsonArray)?.forEach { el ->
            (el as? JsonPrimitive)?.content?.let { c.mutedTracks.add(it) }
        }
        (o["boosts"] as? JsonObject)?.forEach { (k, v) ->
            (v as? JsonPrimitive)?.doubleOrNull?.let { c.boosts[k] = it }
        }
        (o["wrongLabels"] as? JsonArray)?.forEach { el ->
            (el as? JsonPrimitive)?.content?.let { c.wrongLabels.add(it) }
        }
        return c
    }

    // ── Arm codec (bandit state under the same KV file) ─────────────────

    private fun armToJson(a: Arm): JsonObject = buildJsonObject {
        put("alpha", JsonPrimitive(a.alpha))
        put("beta", JsonPrimitive(a.beta))
        a.ts?.let { put("ts", JsonPrimitive(it)) }
    }

    private fun armFromJson(o: JsonObject?): Arm? {
        if (o == null) return null
        val alpha = (o["alpha"] as? JsonPrimitive)?.doubleOrNull ?: return null
        val beta = (o["beta"] as? JsonPrimitive)?.doubleOrNull ?: return null
        val ts = (o["ts"] as? JsonPrimitive)?.longOrNull
        return Arm(alpha, beta, ts)
    }

    // ── ResolvedFragment codec (search fragment memory) ─────────────────

    private fun fragmentToJson(f: ResolvedFragment): JsonObject = buildJsonObject {
        put("trackId", JsonPrimitive(f.trackId))
        f.saavnId?.let { put("saavnId", JsonPrimitive(it)) }
        put("title", JsonPrimitive(f.title))
        put("artist", JsonPrimitive(f.artist))
        put("at", JsonPrimitive(f.at))
    }

    private fun fragmentFromJson(o: JsonObject?): ResolvedFragment? {
        if (o == null) return null
        val trackId = (o["trackId"] as? JsonPrimitive)?.content ?: return null
        return ResolvedFragment(
            trackId = trackId,
            saavnId = (o["saavnId"] as? JsonPrimitive)?.content,
            title = (o["title"] as? JsonPrimitive)?.content ?: "",
            artist = (o["artist"] as? JsonPrimitive)?.content ?: "",
            at = (o["at"] as? JsonPrimitive)?.longOrNull ?: 0L,
        )
    }

    // ── TasteProfile codec (mirrors Trust.kt exportJSON shape) ─────────

    private fun affinityToJson(e: AffinityEntry): JsonObject = buildJsonObject {
        put("w", JsonPrimitive(e.w))
        put("lastEventTs", JsonPrimitive(e.lastEventTs))
        put("evidenceCount", JsonPrimitive(e.evidenceCount))
        put("source", JsonPrimitive(e.source.wire))
    }

    private fun affinityMapToJson(map: Map<String, AffinityEntry>): JsonObject = buildJsonObject {
        for ((key, entry) in map) put(key, affinityToJson(entry))
    }

    private fun doubleMapToJson(map: Map<String, Double>): JsonObject = buildJsonObject {
        for ((key, value) in map) put(key, JsonPrimitive(value))
    }

    private fun nestedDoubleMapToJson(map: Map<String, Map<String, Double>>): JsonObject = buildJsonObject {
        for ((key, inner) in map) put(key, doubleMapToJson(inner))
    }

    private fun profileToJson(p: TasteProfile): JsonObject = buildJsonObject {
        put("builtAt", JsonPrimitive(p.builtAt))
        put("sessionCount", JsonPrimitive(p.sessionCount))
        put("artists", affinityMapToJson(p.artists))
        put("genres", affinityMapToJson(p.genres))
        put("languages", affinityMapToJson(p.languages))
        put("eras", affinityMapToJson(p.eras))
        put("proxy", buildJsonObject {
            put("energyPref", buildJsonObject {
                put("mean", JsonPrimitive(p.proxy.energyPref.mean))
                put("std", JsonPrimitive(p.proxy.energyPref.std))
            })
            put("valencePref", buildJsonObject {
                put("mean", JsonPrimitive(p.proxy.valencePref.mean))
                put("std", JsonPrimitive(p.proxy.valencePref.std))
            })
            put("tempoDist", buildJsonObject {
                put("slow", JsonPrimitive(p.proxy.tempoDist.slow))
                put("mid", JsonPrimitive(p.proxy.tempoDist.mid))
                put("fast", JsonPrimitive(p.proxy.tempoDist.fast))
            })
        })
        put("daypart", buildJsonObject {
            for ((key, cell) in p.daypart) {
                put(
                    key,
                    buildJsonObject {
                        put("artistWeights", doubleMapToJson(cell.artistWeights))
                        put("genreWeights", doubleMapToJson(cell.genreWeights))
                        put("energyMean", JsonPrimitive(cell.energyMean))
                        put("energyStd", JsonPrimitive(cell.energyStd))
                        put("valenceMean", JsonPrimitive(cell.valenceMean))
                        put("valenceStd", JsonPrimitive(cell.valenceStd))
                        put("sessionCount", JsonPrimitive(cell.sessionCount))
                    },
                )
            }
        })
        put("activities", buildJsonObject {
            for ((key, value) in p.activities) put(key, plainToJson(value))
        })
        put("skipProfiles", buildJsonObject {
            for ((trackId, entry) in p.skipProfiles) {
                put(
                    trackId,
                    buildJsonObject {
                        put("buckets", buildJsonArray { for (b in entry.buckets) add(JsonPrimitive(b)) })
                        put("listens", JsonPrimitive(entry.listens))
                    },
                )
            }
        })
        put("coplayTracks", nestedDoubleMapToJson(p.coplayTracks))
        put("coplayArtists", nestedDoubleMapToJson(p.coplayArtists))
        put("flowTracks", nestedDoubleMapToJson(p.flowTracks))
        put("clusters", buildJsonObject {
            put("artistClusters", buildJsonArray {
                for (c in p.clusters.artistClusters) {
                    add(buildJsonObject {
                        put("id", JsonPrimitive(c.id))
                        put("label", JsonPrimitive(c.label))
                        put("artistIds", buildJsonArray { for (a in c.artistIds) add(JsonPrimitive(a)) })
                    })
                }
            })
            put("moodCells", buildJsonArray {
                for (m in p.clusters.moodCells) {
                    add(buildJsonObject {
                        put("id", JsonPrimitive(m.id))
                        put("label", JsonPrimitive(m.label))
                        put("energyCenter", JsonPrimitive(m.energyCenter))
                        put("valenceCenter", JsonPrimitive(m.valenceCenter))
                        put("trackIds", buildJsonArray { for (t in m.trackIds) add(JsonPrimitive(t)) })
                    })
                }
            })
        })
        put("exploration", buildJsonObject {
            put("epsilon", JsonPrimitive(p.exploration.epsilon))
            put("noveltyServed", JsonPrimitive(p.exploration.noveltyServed))
            put("noveltyConverted", JsonPrimitive(p.exploration.noveltyConverted))
            put("lastScheduleTs", JsonPrimitive(p.exploration.lastScheduleTs))
            put("crossLanguageStreak", JsonPrimitive(p.exploration.crossLanguageStreak))
        })
        put("corrections", correctionsToJson(p.corrections))
        put("boundaries", buildJsonObject {
            put("weekday", buildJsonObject {
                for ((block, offset) in p.boundaries.weekday) put(block.wire, JsonPrimitive(offset))
            })
            put("weekend", buildJsonObject {
                for ((block, offset) in p.boundaries.weekend) put(block.wire, JsonPrimitive(offset))
            })
        })
    }

    private fun plainToJson(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is Boolean -> JsonPrimitive(value)
        is Double -> JsonPrimitive(value)
        is Float -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is String -> JsonPrimitive(value)
        is Map<*, *> -> buildJsonObject { for ((k, v) in value) put(k?.toString() ?: "null", plainToJson(v)) }
        is Iterable<*> -> buildJsonArray { for (v in value) add(plainToJson(v)) }
        else -> JsonPrimitive(value.toString())
    }

    // Decode side — every field is defensive: missing/corrupt members fall
    // back to empty/zero defaults (G8), never throw, never fabricate.
    private fun profileFromJson(o: JsonObject?): TasteProfile? {
        if (o == null) return null
        val builtAt = (o["builtAt"] as? JsonPrimitive)?.longOrNull ?: 0L
        return TasteProfile(
            builtAt = builtAt,
            sessionCount = (o["sessionCount"] as? JsonPrimitive)?.intOrNull ?: 0,
            artists = affinityMapFromJson(o["artists"] as? JsonObject),
            genres = affinityMapFromJson(o["genres"] as? JsonObject),
            languages = affinityMapFromJson(o["languages"] as? JsonObject),
            eras = affinityMapFromJson(o["eras"] as? JsonObject),
            proxy = proxyFromJson(o["proxy"] as? JsonObject),
            daypart = blockCellMapFromJson(o["daypart"] as? JsonObject),
            activities = run {
                val out = LinkedHashMap<String, Map<String, Any?>>()
                (o["activities"] as? JsonObject)?.forEach { (k, v) ->
                    val inner = (decodeElement(v) as? Map<*, *>)
                        ?.entries?.associate { (ik, iv) -> ik.toString() to iv }
                        ?: emptyMap()
                    out[k] = inner
                }
                out
            },
            skipProfiles = (o["skipProfiles"] as? JsonObject)?.entries?.mapNotNull { (trackId, el) ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val buckets = (obj["buckets"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull } ?: emptyList()
                trackId to SkipProfileEntry(buckets.toMutableList(), (obj["listens"] as? JsonPrimitive)?.intOrNull ?: 0)
            }?.toMap(LinkedHashMap()) ?: LinkedHashMap(),
            coplayTracks = nestedDoubleMapFromJson(o["coplayTracks"] as? JsonObject),
            coplayArtists = nestedDoubleMapFromJson(o["coplayArtists"] as? JsonObject),
            flowTracks = nestedDoubleMapFromJson(o["flowTracks"] as? JsonObject),
            clusters = clustersFromJson(o["clusters"] as? JsonObject),
            exploration = explorationFromJson(o["exploration"] as? JsonObject),
            corrections = correctionsFromJson(o["corrections"] as? JsonObject),
            boundaries = boundariesFromJson(o["boundaries"] as? JsonObject),
        )
    }

    private fun affinityMapFromJson(o: JsonObject?): LinkedHashMap<String, AffinityEntry> {
        val out = LinkedHashMap<String, AffinityEntry>()
        o?.forEach { (key, el) ->
            val obj = el as? JsonObject ?: return@forEach
            out[key] = AffinityEntry(
                w = (obj["w"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                lastEventTs = (obj["lastEventTs"] as? JsonPrimitive)?.longOrNull ?: 0L,
                evidenceCount = (obj["evidenceCount"] as? JsonPrimitive)?.intOrNull ?: 0,
                source = AffinitySource.entries.firstOrNull {
                    it.wire == (obj["source"] as? JsonPrimitive)?.content
                } ?: AffinitySource.ORGANIC,
            )
        }
        return out
    }

    private fun proxyFromJson(o: JsonObject?): ProxyStats {
        val energy = (o?.get("energyPref") as? JsonObject) ?: JsonObject(emptyMap())
        val valence = (o?.get("valencePref") as? JsonObject) ?: JsonObject(emptyMap())
        val tempo = (o?.get("tempoDist") as? JsonObject) ?: JsonObject(emptyMap())
        return ProxyStats(
            energyPref = PreferenceMoment(
                (energy["mean"] as? JsonPrimitive)?.doubleOrNull ?: 0.5,
                (energy["std"] as? JsonPrimitive)?.doubleOrNull ?: 0.2,
            ),
            valencePref = PreferenceMoment(
                (valence["mean"] as? JsonPrimitive)?.doubleOrNull ?: 0.5,
                (valence["std"] as? JsonPrimitive)?.doubleOrNull ?: 0.2,
            ),
            tempoDist = TempoDist(
                (tempo["slow"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                (tempo["mid"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                (tempo["fast"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            ),
        )
    }

    private fun blockCellMapFromJson(o: JsonObject?): LinkedHashMap<String, BlockCell> {
        val out = LinkedHashMap<String, BlockCell>()
        o?.forEach { (key, el) ->
            val obj = el as? JsonObject ?: return@forEach
            out[key] = BlockCell(
                artistWeights = doubleMapFromJson(obj["artistWeights"] as? JsonObject),
                genreWeights = doubleMapFromJson(obj["genreWeights"] as? JsonObject),
                energyMean = (obj["energyMean"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                energyStd = (obj["energyStd"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                valenceMean = (obj["valenceMean"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                valenceStd = (obj["valenceStd"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                sessionCount = (obj["sessionCount"] as? JsonPrimitive)?.intOrNull ?: 0,
            )
        }
        return out
    }

    private fun doubleMapFromJson(o: JsonObject?): LinkedHashMap<String, Double> {
        val out = LinkedHashMap<String, Double>()
        o?.forEach { (k, v) -> (v as? JsonPrimitive)?.doubleOrNull?.let { out[k] = it } }
        return out
    }

    private fun nestedDoubleMapFromJson(o: JsonObject?): LinkedHashMap<String, MutableMap<String, Double>> {
        val out = LinkedHashMap<String, MutableMap<String, Double>>()
        o?.forEach { (k, v) ->
            (v as? JsonObject)?.let { out[k] = doubleMapFromJson(it) }
        }
        return out
    }

    private fun clustersFromJson(o: JsonObject?): Clusters {
        val clusters = Clusters()
        (o?.get("artistClusters") as? JsonArray)?.forEach { el ->
            val obj = el as? JsonObject ?: return@forEach
            clusters.artistClusters.add(
                ArtistCluster(
                    id = (obj["id"] as? JsonPrimitive)?.content ?: "",
                    label = (obj["label"] as? JsonPrimitive)?.content ?: "",
                    artistIds = (obj["artistIds"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList(),
                ),
            )
        }
        (o?.get("moodCells") as? JsonArray)?.forEach { el ->
            val obj = el as? JsonObject ?: return@forEach
            clusters.moodCells.add(
                MoodCell(
                    id = (obj["id"] as? JsonPrimitive)?.content ?: "",
                    label = (obj["label"] as? JsonPrimitive)?.content ?: "",
                    energyCenter = (obj["energyCenter"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                    valenceCenter = (obj["valenceCenter"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                    trackIds = (obj["trackIds"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList(),
                ),
            )
        }
        return clusters
    }

    private fun explorationFromJson(o: JsonObject?): ExplorationState = ExplorationState(
        epsilon = (o?.get("epsilon") as? JsonPrimitive)?.doubleOrNull ?: 0.0,
        noveltyServed = (o?.get("noveltyServed") as? JsonPrimitive)?.intOrNull ?: 0,
        noveltyConverted = (o?.get("noveltyConverted") as? JsonPrimitive)?.intOrNull ?: 0,
        lastScheduleTs = (o?.get("lastScheduleTs") as? JsonPrimitive)?.longOrNull ?: 0L,
        crossLanguageStreak = (o?.get("crossLanguageStreak") as? JsonPrimitive)?.intOrNull ?: 0,
    )

    private fun boundariesFromJson(o: JsonObject?): Boundaries {
        val b = Boundaries()
        (o?.get("weekday") as? JsonObject)?.forEach { (wire, v) ->
            BlockName.fromWire(wire)?.let { block -> b.weekday[block] = (v as? JsonPrimitive)?.intOrNull ?: 0 }
        }
        (o?.get("weekend") as? JsonObject)?.forEach { (wire, v) ->
            BlockName.fromWire(wire)?.let { block -> b.weekend[block] = (v as? JsonPrimitive)?.intOrNull ?: 0 }
        }
        return b
    }
}
