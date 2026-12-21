package com.tsf.music

import com.tsf.music.core.database.DatabaseRuntime
import com.tsf.music.core.database.MindbeatDb
import com.tsf.music.core.database.exec
import com.tsf.music.core.database.getInt
import com.tsf.music.core.database.queryAll
import com.tsf.music.core.database.queryOne
import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.AffinitySource
import com.tsf.music.core.mindbeat.Arm
import com.tsf.music.core.mindbeat.ArtistCluster
import com.tsf.music.core.mindbeat.BlockCell
import com.tsf.music.core.mindbeat.BlockName
import com.tsf.music.core.mindbeat.Boundaries
import com.tsf.music.core.mindbeat.Clusters
import com.tsf.music.core.mindbeat.Corrections
import com.tsf.music.core.mindbeat.DayKind
import com.tsf.music.core.mindbeat.ExplorationState
import com.tsf.music.core.mindbeat.HistoricalArtist
import com.tsf.music.core.mindbeat.HistoricalDay
import com.tsf.music.core.mindbeat.HistoricalLedgerStore
import com.tsf.music.core.mindbeat.HistoricalTrack
import com.tsf.music.core.mindbeat.LedgerEvent
import com.tsf.music.core.mindbeat.LedgerStore
import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.MoodCell
import com.tsf.music.core.mindbeat.PreferenceMoment
import com.tsf.music.core.mindbeat.ProxyStats
import com.tsf.music.core.mindbeat.SessionRecord
import com.tsf.music.core.mindbeat.SessionSnapshot
import com.tsf.music.core.mindbeat.SessionWipingLedgerStore
import com.tsf.music.core.mindbeat.SkipProfileEntry
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.TempoDist
import com.tsf.music.core.model.EventType
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.ReasonCode
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.search.ResolvedFragment
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Production MINDBEAT ledger store over the real `mindbeat.db` SQLite file.
 * This is the shipped backend family (not MemoryLedgerStore): every event,
 * graded listen, session, KV entry and historical day is durable across app
 * restarts and serialized behind one mutex.
 *
 * KV entries use a structure-preserving, type-tagged JSON envelope (P1 #64):
 * primitives keep their exact Kotlin type (Int vs Long vs Double), containers
 * keep map/list shapes, and domain data classes (TasteProfile, Corrections,
 * ResolvedFragment, Arm, SessionSnapshot) have explicit mappers. Corrupt or
 * legacy/untagged payloads decode to `null` through the degraded-reporting
 * seam instead of throwing `ClassCastException` at the caller.
 */
class SqliteLedgerStore(
    private val db: MindbeatDb,
) : HistoricalLedgerStore, SessionWipingLedgerStore {
    private val lock = Mutex()
    private val closed = AtomicBoolean(false)
    private val json = Json { ignoreUnknownKeys = true; isLenient = false }

    init {
        // Backward-compatible additive column: the Wave-5 schema omitted
        // `year`, but ListenRecord carries it for era-aware profile math.
        // Probe first (no noisy catch on every open); a genuine failure is
        // reported through the degraded seam and appendListen fails loudly.
        try {
            val hasYear = db.connection.queryAll("PRAGMA table_info(listens)") { row ->
                (row.column("name") as? String) ?: (row.column(2) as? String)
            }.contains("year")
            if (!hasYear) {
                db.connection.exec("ALTER TABLE listens ADD COLUMN year INTEGER")
            }
        } catch (t: Throwable) {
            DatabaseRuntime.degraded("mindbeat.listens.year", t)
        }
    }

    private fun degrade(stage: String, cause: Throwable) {
        DatabaseRuntime.degraded("mindbeat.$stage", cause)
    }

    // ── Typed KV codec (P1 #64) ─────────────────────────────────────────

    private fun encode(value: Any?): String =
        json.encodeToString(JsonElement.serializer(), encodeValue(value))

    private fun decode(raw: String?): Any? {
        if (raw == null) return null
        val element = try {
            json.parseToJsonElement(raw)
        } catch (t: Throwable) {
            degrade("kv.decode.parse", t)
            return null
        }
        return try {
            decodeValue(element)
        } catch (t: Throwable) {
            degrade("kv.decode.shape", t)
            null
        }
    }

    private fun markerObject(
        kind: String,
        build: JsonObjectBuilder.() -> Unit = {},
    ): JsonObject = buildJsonObject {
        put(KV_MARK, JsonPrimitive(KV_FORMAT))
        put(KV_KIND, JsonPrimitive(kind))
        build()
    }

    private fun classValue(name: String, fields: Map<String, Any?>): JsonObject = buildJsonObject {
        put(KV_MARK, JsonPrimitive(KV_FORMAT))
        put(KV_KIND, JsonPrimitive("class"))
        put(KV_CLASS, JsonPrimitive(name))
        put(
            KV_FIELDS,
            buildJsonObject {
                for ((key, value) in fields) put(key, encodeValue(value))
            },
        )
    }

    private fun encodeValue(value: Any?): JsonElement = when (value) {
        null -> markerObject("null")
        is JsonElement -> buildJsonObject {
            put(KV_MARK, JsonPrimitive(KV_FORMAT))
            put(KV_KIND, JsonPrimitive("json"))
            put(KV_VALUE, value)
        }
        is String -> markerObject("string") { put(KV_VALUE, JsonPrimitive(value)) }
        is Boolean -> markerObject("boolean") { put(KV_VALUE, JsonPrimitive(value)) }
        is Int -> markerObject("int") { put(KV_VALUE, JsonPrimitive(value)) }
        is Long -> markerObject("long") { put(KV_VALUE, JsonPrimitive(value)) }
        is Short -> markerObject("short") { put(KV_VALUE, JsonPrimitive(value.toInt())) }
        is Byte -> markerObject("byte") { put(KV_VALUE, JsonPrimitive(value.toInt())) }
        is Double -> markerObject("double") { put(KV_VALUE, doublePrimitive(value)) }
        is Float -> markerObject("float") { put(KV_VALUE, doublePrimitive(value.toDouble())) }
        is Char -> markerObject("char") { put(KV_VALUE, JsonPrimitive(value.toString())) }
        is Enum<*> -> buildJsonObject {
            put(KV_MARK, JsonPrimitive(KV_FORMAT))
            put(KV_KIND, JsonPrimitive("enum"))
            put(KV_CLASS, JsonPrimitive(value.javaClass.name))
            put(KV_VALUE, JsonPrimitive(value.name))
        }
        is TasteProfile -> classValue(
            "TasteProfile",
            linkedMapOf(
                "builtAt" to value.builtAt,
                "sessionCount" to value.sessionCount,
                "artists" to value.artists,
                "genres" to value.genres,
                "languages" to value.languages,
                "eras" to value.eras,
                "proxy" to value.proxy,
                "daypart" to value.daypart,
                "activities" to value.activities,
                "skipProfiles" to value.skipProfiles,
                "coplayTracks" to value.coplayTracks,
                "coplayArtists" to value.coplayArtists,
                "flowTracks" to value.flowTracks,
                "clusters" to value.clusters,
                "exploration" to value.exploration,
                "corrections" to value.corrections,
                "boundaries" to value.boundaries,
            ),
        )
        is AffinityEntry -> classValue(
            "AffinityEntry",
            linkedMapOf(
                "w" to value.w,
                "lastEventTs" to value.lastEventTs,
                "evidenceCount" to value.evidenceCount,
                "source" to value.source,
            ),
        )
        is BlockCell -> classValue(
            "BlockCell",
            linkedMapOf(
                "artistWeights" to value.artistWeights,
                "genreWeights" to value.genreWeights,
                "energyMean" to value.energyMean,
                "energyStd" to value.energyStd,
                "valenceMean" to value.valenceMean,
                "valenceStd" to value.valenceStd,
                "sessionCount" to value.sessionCount,
            ),
        )
        is MoodCell -> classValue(
            "MoodCell",
            linkedMapOf(
                "id" to value.id,
                "label" to value.label,
                "energyCenter" to value.energyCenter,
                "valenceCenter" to value.valenceCenter,
                "trackIds" to value.trackIds,
            ),
        )
        is ArtistCluster -> classValue(
            "ArtistCluster",
            linkedMapOf(
                "id" to value.id,
                "label" to value.label,
                "artistIds" to value.artistIds,
            ),
        )
        is SkipProfileEntry -> classValue(
            "SkipProfileEntry",
            linkedMapOf("buckets" to value.buckets, "listens" to value.listens),
        )
        is ExplorationState -> classValue(
            "ExplorationState",
            linkedMapOf(
                "epsilon" to value.epsilon,
                "noveltyServed" to value.noveltyServed,
                "noveltyConverted" to value.noveltyConverted,
                "lastScheduleTs" to value.lastScheduleTs,
                "crossLanguageStreak" to value.crossLanguageStreak,
            ),
        )
        is Corrections -> classValue(
            "Corrections",
            linkedMapOf(
                "mutedArtists" to value.mutedArtists,
                "mutedTracks" to value.mutedTracks,
                "boosts" to value.boosts,
                "wrongLabels" to value.wrongLabels,
            ),
        )
        is PreferenceMoment -> classValue(
            "PreferenceMoment",
            linkedMapOf("mean" to value.mean, "std" to value.std),
        )
        is TempoDist -> classValue(
            "TempoDist",
            linkedMapOf("slow" to value.slow, "mid" to value.mid, "fast" to value.fast),
        )
        is ProxyStats -> classValue(
            "ProxyStats",
            linkedMapOf(
                "energyPref" to value.energyPref,
                "valencePref" to value.valencePref,
                "tempoDist" to value.tempoDist,
            ),
        )
        is Clusters -> classValue(
            "Clusters",
            linkedMapOf(
                "artistClusters" to value.artistClusters,
                "moodCells" to value.moodCells,
            ),
        )
        is Boundaries -> classValue(
            "Boundaries",
            linkedMapOf("weekday" to value.weekday, "weekend" to value.weekend),
        )
        is ResolvedFragment -> classValue(
            "ResolvedFragment",
            linkedMapOf(
                "trackId" to value.trackId,
                "saavnId" to value.saavnId,
                "title" to value.title,
                "artist" to value.artist,
                "at" to value.at,
            ),
        )
        is Arm -> classValue(
            "Arm",
            linkedMapOf("alpha" to value.alpha, "beta" to value.beta, "ts" to value.ts),
        )
        is SessionSnapshot -> classValue(
            "SessionSnapshot",
            linkedMapOf(
                "id" to value.id,
                "vibeLabel" to value.vibeLabel,
                "seedTrackIds" to value.seedTrackIds,
                "startedAt" to value.startedAt,
                "endedAt" to value.endedAt,
            ),
        )
        is Map<*, *> -> markerObject("map") {
            put(
                KV_VALUE,
                buildJsonArray {
                    for ((key, entryValue) in value) {
                        add(
                            buildJsonArray {
                                add(encodeValue(key))
                                add(encodeValue(entryValue))
                            },
                        )
                    }
                },
            )
        }
        is Set<*> -> markerObject("set") {
            put(KV_VALUE, buildJsonArray { for (entry in value) add(encodeValue(entry)) })
        }
        is Iterable<*> -> markerObject("list") {
            put(KV_VALUE, buildJsonArray { for (entry in value) add(encodeValue(entry)) })
        }
        is Array<*> -> markerObject("array") {
            put(KV_VALUE, buildJsonArray { for (entry in value) add(encodeValue(entry)) })
        }
        else -> throw IllegalArgumentException(
            "SqliteLedgerStore KV cannot encode ${value.javaClass.name} without a typed mapper",
        )
    }

    private fun doublePrimitive(value: Double): JsonPrimitive = when {
        value.isNaN() -> JsonPrimitive("NaN")
        value == Double.POSITIVE_INFINITY -> JsonPrimitive("Infinity")
        value == Double.NEGATIVE_INFINITY -> JsonPrimitive("-Infinity")
        else -> JsonPrimitive(value)
    }

    private fun decodeValue(element: JsonElement): Any? {
        val obj = element as? JsonObject ?: failDecode("kv payload is not an object")
        val marker = (obj[KV_MARK] as? JsonPrimitive)?.contentOrNull
        if (marker != KV_FORMAT) failDecode("missing/unknown kv envelope marker")
        val kind = (obj[KV_KIND] as? JsonPrimitive)?.contentOrNull
            ?: failDecode("missing kv kind")
        return when (kind) {
            "null" -> null
            "string" -> needStringField(obj, KV_VALUE)
            "boolean" -> needBooleanField(obj, KV_VALUE)
            "int" -> needIntField(obj, KV_VALUE)
            "long" -> needLongField(obj, KV_VALUE)
            "short" -> needIntField(obj, KV_VALUE).toShort()
            "byte" -> needIntField(obj, KV_VALUE).toByte()
            "double" -> needDoubleField(obj, KV_VALUE)
            "float" -> needDoubleField(obj, KV_VALUE).toFloat()
            "char" -> needStringField(obj, KV_VALUE).single()
            "json" -> obj[KV_VALUE] ?: JsonNull
            "enum" -> decodeEnum(needStringField(obj, KV_CLASS), needStringField(obj, KV_VALUE))
            "list" -> decodeArray(obj, KV_VALUE).toMutableList()
            "array" -> decodeArray(obj, KV_VALUE).toTypedArray()
            "set" -> LinkedHashSet(decodeArray(obj, KV_VALUE))
            "map" -> decodeMap(obj)
            "class" -> decodeClass(
                needStringField(obj, KV_CLASS),
                needObjectField(obj, KV_FIELDS),
            )
            else -> failDecode("unknown kv kind $kind")
        }
    }

    private fun decodeArray(obj: JsonObject, field: String): List<Any?> {
        val array = obj[field] as? JsonArray ?: failDecode("$field is not an array")
        return array.map { decodeValue(it) }
    }

    private fun decodeMap(obj: JsonObject): MutableMap<Any?, Any?> {
        val array = obj[KV_VALUE] as? JsonArray ?: failDecode("map value is not an array")
        val out = LinkedHashMap<Any?, Any?>()
        for (entry in array) {
            val pair = entry as? JsonArray ?: failDecode("map entry is not a pair")
            if (pair.size != 2) failDecode("map entry must have 2 elements")
            out[decodeValue(pair[0])] = decodeValue(pair[1])
        }
        return out
    }

    private fun decodeEnum(className: String, entryName: String): Any = when (className) {
        AffinitySource::class.java.name ->
            AffinitySource.entries.firstOrNull { it.name == entryName }
                ?: failDecode("unknown AffinitySource $entryName")
        BlockName::class.java.name ->
            BlockName.entries.firstOrNull { it.name == entryName }
                ?: failDecode("unknown BlockName $entryName")
        DayKind::class.java.name ->
            DayKind.entries.firstOrNull { it.name == entryName }
                ?: failDecode("unknown DayKind $entryName")
        else -> failDecode("unmapped enum class $className")
    }

    private fun decodeClass(name: String, rawFields: JsonObject): Any {
        val fields = LinkedHashMap<String, Any?>()
        for ((key, value) in rawFields) fields[key] = decodeValue(value)
        return when (name) {
            "TasteProfile" -> TasteProfile(
                builtAt = needLong(fields, "builtAt"),
                sessionCount = needInt(fields, "sessionCount"),
                artists = stringMapOf(fields, "artists") { expectClass<AffinityEntry>(it, "artists") },
                genres = stringMapOf(fields, "genres") { expectClass<AffinityEntry>(it, "genres") },
                languages = stringMapOf(fields, "languages") { expectClass<AffinityEntry>(it, "languages") },
                eras = stringMapOf(fields, "eras") { expectClass<AffinityEntry>(it, "eras") },
                proxy = expectClass(fields["proxy"], "proxy"),
                daypart = stringMapOf(fields, "daypart") { expectClass<BlockCell>(it, "daypart") },
                activities = nestedStringMap(fields, "activities"),
                skipProfiles = stringMapOf(fields, "skipProfiles") {
                    expectClass<SkipProfileEntry>(it, "skipProfiles")
                },
                coplayTracks = nestedMutableDoubleMap(fields, "coplayTracks"),
                coplayArtists = nestedMutableDoubleMap(fields, "coplayArtists"),
                flowTracks = nestedMutableDoubleMap(fields, "flowTracks"),
                clusters = expectClass(fields["clusters"], "clusters"),
                exploration = expectClass(fields["exploration"], "exploration"),
                corrections = expectClass(fields["corrections"], "corrections"),
                boundaries = expectClass(fields["boundaries"], "boundaries"),
            )
            "AffinityEntry" -> AffinityEntry(
                w = needDouble(fields, "w"),
                lastEventTs = needLong(fields, "lastEventTs"),
                evidenceCount = needInt(fields, "evidenceCount"),
                source = expectClass(fields["source"], "source"),
            )
            "BlockCell" -> BlockCell(
                artistWeights = doubleMapOf(fields, "artistWeights"),
                genreWeights = doubleMapOf(fields, "genreWeights"),
                energyMean = needDouble(fields, "energyMean"),
                energyStd = needDouble(fields, "energyStd"),
                valenceMean = needDouble(fields, "valenceMean"),
                valenceStd = needDouble(fields, "valenceStd"),
                sessionCount = needInt(fields, "sessionCount"),
            )
            "MoodCell" -> MoodCell(
                id = needString(fields, "id"),
                label = needString(fields, "label"),
                energyCenter = needDouble(fields, "energyCenter"),
                valenceCenter = needDouble(fields, "valenceCenter"),
                trackIds = stringListOf(fields, "trackIds"),
            )
            "ArtistCluster" -> ArtistCluster(
                id = needString(fields, "id"),
                label = needString(fields, "label"),
                artistIds = stringListOf(fields, "artistIds"),
            )
            "SkipProfileEntry" -> SkipProfileEntry(
                buckets = intListOf(fields, "buckets"),
                listens = needInt(fields, "listens"),
            )
            "ExplorationState" -> ExplorationState(
                epsilon = needDouble(fields, "epsilon"),
                noveltyServed = needInt(fields, "noveltyServed"),
                noveltyConverted = needInt(fields, "noveltyConverted"),
                lastScheduleTs = needLong(fields, "lastScheduleTs"),
                crossLanguageStreak = needInt(fields, "crossLanguageStreak"),
            )
            "Corrections" -> Corrections(
                mutedArtists = stringListOf(fields, "mutedArtists"),
                mutedTracks = stringListOf(fields, "mutedTracks"),
                boosts = doubleMapOf(fields, "boosts"),
                wrongLabels = stringListOf(fields, "wrongLabels"),
            )
            "PreferenceMoment" -> PreferenceMoment(
                mean = needDouble(fields, "mean"),
                std = needDouble(fields, "std"),
            )
            "TempoDist" -> TempoDist(
                slow = needDouble(fields, "slow"),
                mid = needDouble(fields, "mid"),
                fast = needDouble(fields, "fast"),
            )
            "ProxyStats" -> ProxyStats(
                energyPref = expectClass(fields["energyPref"], "energyPref"),
                valencePref = expectClass(fields["valencePref"], "valencePref"),
                tempoDist = expectClass(fields["tempoDist"], "tempoDist"),
            )
            "Clusters" -> Clusters(
                artistClusters = decodeListField(fields, "artistClusters") {
                    expectClass<ArtistCluster>(it, "artistClusters")
                },
                moodCells = decodeListField(fields, "moodCells") { expectClass<MoodCell>(it, "moodCells") },
            )
            "Boundaries" -> Boundaries(
                weekday = blockMapOf(fields, "weekday"),
                weekend = blockMapOf(fields, "weekend"),
            )
            "ResolvedFragment" -> ResolvedFragment(
                trackId = needString(fields, "trackId"),
                saavnId = optionalString(fields, "saavnId"),
                title = needString(fields, "title"),
                artist = needString(fields, "artist"),
                at = needLong(fields, "at"),
            )
            "Arm" -> Arm(
                alpha = needDouble(fields, "alpha"),
                beta = needDouble(fields, "beta"),
                ts = optionalLong(fields, "ts"),
            )
            "SessionSnapshot" -> SessionSnapshot(
                id = needString(fields, "id"),
                vibeLabel = needString(fields, "vibeLabel"),
                seedTrackIds = stringListOf(fields, "seedTrackIds"),
                startedAt = needLong(fields, "startedAt"),
                endedAt = needLong(fields, "endedAt"),
            )
            else -> failDecode("unmapped class $name")
        }
    }

    private fun failDecode(message: String): Nothing = throw IllegalArgumentException(message)

    private fun needObjectField(obj: JsonObject, field: String): JsonObject =
        obj[field] as? JsonObject ?: failDecode("$field is not an object")

    private fun needStringField(obj: JsonObject, field: String): String =
        (obj[field] as? JsonPrimitive)?.contentOrNull ?: failDecode("$field is not a string")

    private fun needBooleanField(obj: JsonObject, field: String): Boolean {
        val primitive = obj[field] as? JsonPrimitive ?: failDecode("$field is not a boolean")
        return when (primitive.contentOrNull) {
            "true" -> true
            "false" -> false
            else -> failDecode("$field is not a boolean")
        }
    }

    private fun needIntField(obj: JsonObject, field: String): Int =
        (obj[field] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
            ?: failDecode("$field is not an Int")

    private fun needLongField(obj: JsonObject, field: String): Long =
        (obj[field] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
            ?: failDecode("$field is not a Long")

    private fun needDoubleField(obj: JsonObject, field: String): Double {
        val content = (obj[field] as? JsonPrimitive)?.contentOrNull
            ?: failDecode("$field is not a Double")
        return when (content) {
            "NaN" -> Double.NaN
            "Infinity" -> Double.POSITIVE_INFINITY
            "-Infinity" -> Double.NEGATIVE_INFINITY
            else -> content.toDoubleOrNull() ?: failDecode("$field is not a Double")
        }
    }

    private fun needString(fields: Map<String, Any?>, name: String): String =
        fields[name] as? String ?: failDecode("$name expected String")

    private fun optionalString(fields: Map<String, Any?>, name: String): String? {
        val value = fields[name] ?: return null
        return value as? String ?: failDecode("$name expected String?")
    }

    private fun needInt(fields: Map<String, Any?>, name: String): Int =
        fields[name] as? Int ?: failDecode("$name expected Int")

    private fun needLong(fields: Map<String, Any?>, name: String): Long =
        fields[name] as? Long ?: failDecode("$name expected Long")

    private fun optionalLong(fields: Map<String, Any?>, name: String): Long? {
        val value = fields[name] ?: return null
        return value as? Long ?: failDecode("$name expected Long?")
    }

    private fun needDouble(fields: Map<String, Any?>, name: String): Double =
        fields[name] as? Double ?: failDecode("$name expected Double")

    private inline fun <reified T> expectClass(value: Any?, name: String): T =
        value as? T ?: failDecode("$name expected ${T::class.java.simpleName}")

    private fun rawMapOf(fields: Map<String, Any?>, name: String): Map<*, *> =
        fields[name] as? Map<*, *> ?: failDecode("$name expected Map")

    private fun stringKeyed(raw: Map<*, *>, name: String): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        for ((key, value) in raw) {
            val stringKey = key as? String ?: failDecode("$name has a non-String key")
            out[stringKey] = value
        }
        return out
    }

    private fun <V> stringMapOf(
        fields: Map<String, Any?>,
        name: String,
        convert: (Any?) -> V,
    ): MutableMap<String, V> {
        val raw = stringKeyed(rawMapOf(fields, name), name)
        val out = LinkedHashMap<String, V>()
        for ((key, value) in raw) out[key] = convert(value)
        return out
    }

    private fun doubleMapOf(fields: Map<String, Any?>, name: String): MutableMap<String, Double> =
        stringMapOf(fields, name) { value ->
            value as? Double ?: failDecode("$name value expected Double")
        }

    private fun nestedMutableDoubleMap(
        fields: Map<String, Any?>,
        name: String,
    ): MutableMap<String, MutableMap<String, Double>> =
        stringMapOf(fields, name) { inner ->
            val rawInner = inner as? Map<*, *> ?: failDecode("$name inner expected Map")
            val out = LinkedHashMap<String, Double>()
            for ((key, value) in stringKeyed(rawInner, name)) {
                out[key] = value as? Double ?: failDecode("$name inner value expected Double")
            }
            out
        }

    private fun nestedStringMap(
        fields: Map<String, Any?>,
        name: String,
    ): MutableMap<String, Map<String, Any?>> =
        stringMapOf(fields, name) { inner ->
            val rawInner = inner as? Map<*, *> ?: failDecode("$name inner expected Map")
            LinkedHashMap(stringKeyed(rawInner, name))
        }

    private fun blockMapOf(fields: Map<String, Any?>, name: String): MutableMap<BlockName, Int> {
        val raw = rawMapOf(fields, name)
        val out = LinkedHashMap<BlockName, Int>()
        for ((key, value) in raw) {
            val block = key as? BlockName ?: failDecode("$name has a non-BlockName key")
            out[block] = value as? Int ?: failDecode("$name value expected Int")
        }
        return out
    }

    private fun <T> decodeListField(fields: Map<String, Any?>, name: String, convert: (Any?) -> T): MutableList<T> {
        val raw = fields[name] as? List<*> ?: failDecode("$name expected List")
        val out = ArrayList<T>(raw.size)
        for (entry in raw) out.add(convert(entry))
        return out
    }

    private fun stringListOf(fields: Map<String, Any?>, name: String): MutableList<String> =
        decodeListField(fields, name) { value ->
            value as? String ?: failDecode("$name entry expected String")
        }

    private fun intListOf(fields: Map<String, Any?>, name: String): MutableList<Int> =
        decodeListField(fields, name) { value ->
            value as? Int ?: failDecode("$name entry expected Int")
        }

    // ── Events ──────────────────────────────────────────────────────────

    override suspend fun appendEvents(events: List<LedgerEvent>) = lock.withLock {
        if (events.isEmpty()) return@withLock
        for (event in events) {
            db.connection.exec(
                "INSERT OR IGNORE INTO events (id, ts, type, sessionId, trackId, artistId, surface, payload) VALUES (?,?,?,?,?,?,?,?)",
                event.id,
                event.ts,
                event.type.wire,
                event.sessionId,
                event.trackId,
                event.artistId,
                event.surface?.wire,
                json.encodeToString(JsonElement.serializer(), eventPayloadToJson(event.payload)),
            )
        }
    }

    override suspend fun getEvents(sinceTs: Long?): List<LedgerEvent> = lock.withLock {
        val rows = if (sinceTs == null) {
            db.connection.queryAll(
                "SELECT id, ts, type, sessionId, trackId, artistId, surface, payload FROM events ORDER BY ts ASC, id ASC",
            ) { row -> parseEventRow(row) }
        } else {
            db.connection.queryAll(
                "SELECT id, ts, type, sessionId, trackId, artistId, surface, payload FROM events WHERE ts >= ? ORDER BY ts ASC, id ASC",
                sinceTs,
            ) { row -> parseEventRow(row) }
        }
        rows.filterNotNull()
    }

    private fun parseEventRow(row: com.tsf.music.core.database.SqliteRow): LedgerEvent? {
        val id = row.column("id") as? String ?: return null
        val typeWire = row.column("type") as? String ?: return null
        val type = EventType.entries.firstOrNull { it.wire == typeWire } ?: return null
        val surfaceWire = row.column("surface") as? String
        val payload = decodeMap(row.column("payload") as? String)
        return LedgerEvent(
            id = id,
            ts = (row.column("ts") as? Number)?.toLong() ?: 0L,
            type = type,
            sessionId = row.column("sessionId") as? String ?: "",
            trackId = row.column("trackId") as? String,
            artistId = row.column("artistId") as? String,
            surface = surfaceWire?.let { wire -> SourceSurface.entries.firstOrNull { it.wire == wire } },
            payload = payload,
        )
    }

    private fun eventPayloadToJson(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is Boolean -> JsonPrimitive(value)
        is Double -> if (value.isFinite()) JsonPrimitive(value) else JsonNull
        is Float -> if (value.isFinite()) JsonPrimitive(value) else JsonNull
        is Number -> JsonPrimitive(value)
        is String -> JsonPrimitive(value)
        is Enum<*> -> JsonPrimitive(value.name)
        is Map<*, *> -> buildJsonObject {
            for ((k, v) in value) put(k?.toString() ?: "null", eventPayloadToJson(v))
        }
        is Iterable<*> -> buildJsonArray { for (v in value) add(eventPayloadToJson(v)) }
        is Array<*> -> buildJsonArray { for (v in value) add(eventPayloadToJson(v)) }
        else -> JsonPrimitive(value.toString())
    }

    private fun decodeMap(raw: String?): Map<String, Any?> {
        if (raw.isNullOrEmpty()) return emptyMap()
        val parsed = try {
            json.parseToJsonElement(raw)
        } catch (t: Throwable) {
            degrade("events.payload.parse", t)
            JsonNull
        }
        val value = jsonToAny(parsed)
        return (value as? Map<*, *>)?.entries?.associate { (k, v) -> k.toString() to v } ?: emptyMap()
    }

    override suspend fun countEvents(): Int = lock.withLock {
        db.connection.queryOne("SELECT COUNT(*) AS n FROM events") { it.getInt(1) } ?: 0
    }

    override suspend fun deleteEventsBefore(cutoffTs: Long): Int = lock.withLock {
        val count = db.connection.queryOne("SELECT COUNT(*) AS n FROM events WHERE ts < ?", cutoffTs) { it.getInt(1) } ?: 0
        if (count > 0) db.connection.exec("DELETE FROM events WHERE ts < ?", cutoffTs)
        count
    }

    // ── Listens / sessions / historical ─────────────────────────────────

    override suspend fun appendListen(record: ListenRecord) = lock.withLock {
        db.connection.exec(
            """INSERT INTO listens (
                trackId, artistId, artist, title, language, genre, year, energy, valence,
                sessionId, surface, startedTs, listenedMs, durationMs, completionRatio,
                grade, skipBucket, wasRecommended, reasonCode, explorationSlot
            ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
            record.trackId,
            record.artistId,
            record.artist,
            record.title,
            record.language,
            record.genre,
            record.year?.toLong(),
            record.energy,
            record.valence,
            record.sessionId,
            record.surface.wire,
            record.startedTs,
            record.listenedMs,
            record.durationMs,
            record.completionRatio,
            record.grade.wire,
            record.skipBucket,
            if (record.wasRecommended) 1L else 0L,
            record.reasonCode?.wire,
            if (record.explorationSlot) 1L else 0L,
        )
    }

    override suspend fun getListens(sinceTs: Long?): List<ListenRecord> = lock.withLock {
        val rows = if (sinceTs == null) {
            db.connection.queryAll("SELECT * FROM listens ORDER BY startedTs ASC") { parseListenRow(it) }
        } else {
            db.connection.queryAll("SELECT * FROM listens WHERE startedTs >= ? ORDER BY startedTs ASC", sinceTs) { parseListenRow(it) }
        }
        rows.filterNotNull()
    }

    private fun parseListenRow(row: com.tsf.music.core.database.SqliteRow): ListenRecord? {
        val trackId = row.column("trackId") as? String ?: return null
        val surfaceWire = row.column("surface") as? String ?: SourceSurface.USER_QUEUE.wire
        val gradeWire = row.column("grade") as? String ?: ListenGrade.COMPLETED.wire
        val reasonWire = row.column("reasonCode") as? String
        return ListenRecord(
            trackId = trackId,
            artistId = row.column("artistId") as? String,
            artist = row.column("artist") as? String ?: "Unknown",
            title = row.column("title") as? String,
            language = row.column("language") as? String,
            genre = row.column("genre") as? String,
            year = (row.column("year") as? Number)?.toInt(),
            energy = (row.column("energy") as? Number)?.toDouble() ?: 0.5,
            valence = (row.column("valence") as? Number)?.toDouble() ?: 0.5,
            sessionId = row.column("sessionId") as? String ?: "",
            surface = SourceSurface.entries.firstOrNull { it.wire == surfaceWire } ?: SourceSurface.USER_QUEUE,
            startedTs = (row.column("startedTs") as? Number)?.toLong() ?: 0L,
            listenedMs = (row.column("listenedMs") as? Number)?.toDouble() ?: 0.0,
            durationMs = (row.column("durationMs") as? Number)?.toDouble() ?: 0.0,
            completionRatio = (row.column("completionRatio") as? Number)?.toDouble() ?: 0.0,
            grade = ListenGrade.entries.firstOrNull { it.wire == gradeWire } ?: ListenGrade.COMPLETED,
            skipBucket = (row.column("skipBucket") as? Number)?.toInt(),
            wasRecommended = (row.column("wasRecommended") as? Number)?.toInt() == 1,
            reasonCode = reasonWire?.let { wire -> ReasonCode.entries.firstOrNull { it.wire == wire } },
            explorationSlot = (row.column("explorationSlot") as? Number)?.toInt() == 1,
        )
    }

    override suspend fun deleteListensBefore(cutoffTs: Long): Int = lock.withLock {
        val count = db.connection.queryOne("SELECT COUNT(*) AS n FROM listens WHERE startedTs < ?", cutoffTs) { it.getInt(1) } ?: 0
        if (count > 0) db.connection.exec("DELETE FROM listens WHERE startedTs < ?", cutoffTs)
        count
    }

    override suspend fun upsertSession(session: SessionRecord) = lock.withLock {
        db.connection.exec(
            "INSERT OR REPLACE INTO sessions (id, startTs, endTs, daypart, dayKind, trackCount, totalListenMs) VALUES (?,?,?,?,?,?,?)",
            session.id,
            session.startTs,
            session.endTs,
            session.daypart.wire,
            session.dayKind.wire,
            session.trackCount.toLong(),
            session.totalListenMs,
        )
    }

    override suspend fun getSessions(sinceTs: Long?): List<SessionRecord> = lock.withLock {
        val rows = if (sinceTs == null) {
            db.connection.queryAll("SELECT * FROM sessions ORDER BY startTs ASC") { parseSessionRow(it) }
        } else {
            db.connection.queryAll("SELECT * FROM sessions WHERE startTs >= ? ORDER BY startTs ASC", sinceTs) { parseSessionRow(it) }
        }
        rows.filterNotNull()
    }

    private fun parseSessionRow(row: com.tsf.music.core.database.SqliteRow): SessionRecord? {
        val id = row.column("id") as? String ?: return null
        val daypart = BlockName.fromWire(row.column("daypart") as? String ?: BlockName.MORNING.wire) ?: BlockName.MORNING
        val dayKind = DayKind.entries.firstOrNull { it.wire == row.column("dayKind") } ?: DayKind.WEEKDAY
        return SessionRecord(
            id = id,
            startTs = (row.column("startTs") as? Number)?.toLong() ?: 0L,
            endTs = (row.column("endTs") as? Number)?.toLong(),
            daypart = daypart,
            dayKind = dayKind,
            trackCount = (row.column("trackCount") as? Number)?.toInt() ?: 0,
            totalListenMs = (row.column("totalListenMs") as? Number)?.toDouble() ?: 0.0,
        )
    }

    override suspend fun deleteSessionsBefore(cutoffTs: Long): Int = lock.withLock {
        val count = db.connection.queryOne("SELECT COUNT(*) AS n FROM sessions WHERE startTs < ?", cutoffTs) { it.getInt(1) } ?: 0
        if (count > 0) db.connection.exec("DELETE FROM sessions WHERE startTs < ?", cutoffTs)
        count
    }

    // ── KV ──────────────────────────────────────────────────────────────

    @Suppress("UNCHECKED_CAST")
    override suspend fun <T> getKV(key: String): T? = lock.withLock {
        decode(db.kvGet(key)) as T?
    }

    override suspend fun <T> setKV(key: String, value: T) = lock.withLock {
        db.kvSet(key, encode(value))
    }

    // ── Historical summary ──────────────────────────────────────────────

    override suspend fun upsertHistoricalDay(day: HistoricalDay) = lock.withLock {
        db.connection.exec(
            "INSERT OR REPLACE INTO historical_summary (dayKey, dayStartTs, minutes, streams, topTracks, topArtists) VALUES (?,?,?,?,?,?)",
            day.dayKey,
            day.dayStartTs,
            day.minutes,
            day.streams.toLong(),
            json.encodeToString(JsonElement.serializer(), tracksToJson(day.topTracks)),
            json.encodeToString(JsonElement.serializer(), artistsToJson(day.topArtists)),
        )
    }

    override suspend fun getHistoricalDays(sinceTs: Long?): List<HistoricalDay> = lock.withLock {
        val rows = if (sinceTs == null) {
            db.connection.queryAll("SELECT * FROM historical_summary ORDER BY dayStartTs ASC") { parseHistoricalRow(it) }
        } else {
            db.connection.queryAll(
                "SELECT * FROM historical_summary WHERE dayStartTs >= ? ORDER BY dayStartTs ASC",
                sinceTs,
            ) { parseHistoricalRow(it) }
        }
        rows.filterNotNull()
    }

    private fun parseHistoricalRow(row: com.tsf.music.core.database.SqliteRow): HistoricalDay? {
        val dayKey = row.column("dayKey") as? String ?: return null
        return HistoricalDay(
            dayKey = dayKey,
            dayStartTs = (row.column("dayStartTs") as? Number)?.toLong() ?: 0L,
            minutes = (row.column("minutes") as? Number)?.toDouble() ?: 0.0,
            streams = (row.column("streams") as? Number)?.toInt() ?: 0,
            topTracks = tracksFromJson(row.column("topTracks") as? String),
            topArtists = artistsFromJson(row.column("topArtists") as? String),
        )
    }

    override suspend fun deleteHistoricalDaysBefore(cutoffTs: Long): Int = lock.withLock {
        val count = db.connection.queryOne("SELECT COUNT(*) AS n FROM historical_summary WHERE dayStartTs < ?", cutoffTs) { it.getInt(1) } ?: 0
        if (count > 0) db.connection.exec("DELETE FROM historical_summary WHERE dayStartTs < ?", cutoffTs)
        count
    }

    override suspend fun close() {
        if (!closed.compareAndSet(false, true)) return
        lock.withLock { db.connection.close() }
    }

    private fun tracksToJson(tracks: List<HistoricalTrack>): JsonElement = buildJsonArray {
        for (t in tracks) add(buildJsonObject {
            put("id", JsonPrimitive(t.id))
            put("title", JsonPrimitive(t.title))
            put("artist", JsonPrimitive(t.artist))
            put("plays", JsonPrimitive(t.plays))
        })
    }

    private fun artistsToJson(artists: List<HistoricalArtist>): JsonElement = buildJsonArray {
        for (a in artists) add(buildJsonObject {
            put("name", JsonPrimitive(a.name))
            put("plays", JsonPrimitive(a.plays))
        })
    }

    private fun tracksFromJson(raw: String?): List<HistoricalTrack> {
        if (raw.isNullOrEmpty()) return emptyList()
        val element = try {
            json.parseToJsonElement(raw)
        } catch (t: Throwable) {
            degrade("historical.tracks.parse", t)
            JsonNull
        }
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = (obj["id"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            val title = (obj["title"] as? JsonPrimitive)?.content ?: ""
            val artist = (obj["artist"] as? JsonPrimitive)?.content ?: ""
            val plays = (obj["plays"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
            HistoricalTrack(id, title, artist, plays)
        }
    }

    private fun artistsFromJson(raw: String?): List<HistoricalArtist> {
        if (raw.isNullOrEmpty()) return emptyList()
        val element = try {
            json.parseToJsonElement(raw)
        } catch (t: Throwable) {
            degrade("historical.artists.parse", t)
            JsonNull
        }
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val name = (obj["name"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            val plays = (obj["plays"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
            HistoricalArtist(name, plays)
        }
    }

    private fun jsonToAny(element: JsonElement): Any? = when (element) {
        JsonNull -> null
        is JsonPrimitive -> when {
            element.isString -> element.content
            element.content == "true" -> true
            element.content == "false" -> false
            element.content.toLongOrNull() != null -> element.content.toLong()
            element.content.toDoubleOrNull() != null -> element.content.toDouble()
            else -> element.content
        }
        is JsonObject -> element.entries.associate { (k, v) -> k to jsonToAny(v) }
        is JsonArray -> element.map { jsonToAny(it) }
    }

    private companion object {
        const val KV_FORMAT = "kv1"
        const val KV_MARK = "\$tsf"
        const val KV_KIND = "k"
        const val KV_VALUE = "v"
        const val KV_CLASS = "c"
        const val KV_FIELDS = "f"
    }
}
