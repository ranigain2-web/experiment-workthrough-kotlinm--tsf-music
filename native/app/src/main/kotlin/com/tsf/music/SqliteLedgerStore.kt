package com.tsf.music

import com.tsf.music.core.database.MindbeatDb
import com.tsf.music.core.database.exec
import com.tsf.music.core.database.getInt
import com.tsf.music.core.database.queryAll
import com.tsf.music.core.database.queryOne
import com.tsf.music.core.mindbeat.DayKind
import com.tsf.music.core.mindbeat.BlockName
import com.tsf.music.core.mindbeat.HistoricalArtist
import com.tsf.music.core.mindbeat.HistoricalDay
import com.tsf.music.core.mindbeat.HistoricalLedgerStore
import com.tsf.music.core.mindbeat.HistoricalTrack
import com.tsf.music.core.mindbeat.LedgerEvent
import com.tsf.music.core.mindbeat.LedgerStore
import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.SessionRecord
import com.tsf.music.core.mindbeat.SessionWipingLedgerStore
import com.tsf.music.core.model.EventType
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.ReasonCode
import com.tsf.music.core.model.SourceSurface
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Production MINDBEAT ledger store over the real `mindbeat.db` SQLite file.
 * This is the shipped backend family (not MemoryLedgerStore): every event,
 * graded listen, session, KV entry and historical day is durable across app
 * restarts and serialized behind one mutex.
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
        try {
            db.connection.exec("ALTER TABLE listens ADD COLUMN year INTEGER")
        } catch (t: Throwable) {
            // Column already present on every open after the first — report
            // and continue, never abort the DB graph.
            android.util.Log.d("TsfLedger", "listens.year already present", t)
        }
    }

    private fun <T> encode(value: T): String = when (value) {
        null -> "null"
        is String -> json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(value))
        is Boolean -> json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(value))
        is Number -> json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(value))
        is JsonElement -> json.encodeToString(JsonElement.serializer(), value)
        else -> json.encodeToString(JsonElement.serializer(), anyToJson(value))
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> decode(raw: String?, expected: Class<T>? = null): T? {
        if (raw == null) return null
        val element = try {
            json.parseToJsonElement(raw)
        } catch (t: Throwable) {
            android.util.Log.w("TsfLedger", "corrupt kv value decoded as null", t)
            return null
        }
        val value: Any? = jsonToAny(element)
        if (expected != null && value != null && !expected.isInstance(value)) return null
        return value as? T
    }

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
                json.encodeToString(JsonElement.serializer(), anyToJson(event.payload)),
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
        val payload = (decodeMap(row.column("payload") as? String))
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

    private fun decodeMap(raw: String?): Map<String, Any?> {
        if (raw.isNullOrEmpty()) return emptyMap()
        val parsed = try {
            json.parseToJsonElement(raw)
        } catch (t: Throwable) {
            android.util.Log.w("TsfLedger", "corrupt event payload fallback to empty map", t)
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

    override suspend fun <T> getKV(key: String): T? = lock.withLock {
        decode(db.kvGet(key))
    }

    override suspend fun <T> setKV(key: String, value: T) = lock.withLock {
        db.kvSet(key, encode(value))
    }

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
            android.util.Log.w("TsfLedger", "corrupt historical tracks decode as empty", t)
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
            android.util.Log.w("TsfLedger", "corrupt historical artists decode as empty", t)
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

    private fun anyToJson(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is Boolean -> JsonPrimitive(value)
        is Double -> if (value.isFinite()) JsonPrimitive(value) else JsonNull
        is Float -> if (value.isFinite()) JsonPrimitive(value) else JsonNull
        is Number -> JsonPrimitive(value)
        is String -> JsonPrimitive(value)
        is Enum<*> -> JsonPrimitive(value.name)
        is Map<*, *> -> buildJsonObject {
            for ((k, v) in value) put(k?.toString() ?: "null", anyToJson(v))
        }
        is Iterable<*> -> buildJsonArray { for (v in value) add(anyToJson(v)) }
        is Array<*> -> buildJsonArray { for (v in value) add(anyToJson(v)) }
        else -> JsonPrimitive(value.toString())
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
}
