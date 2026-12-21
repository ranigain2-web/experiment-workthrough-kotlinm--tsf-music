package com.tsf.music.core.database

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * E10 — persisted `tsf.metaOverrides.v1` JSON map codec (TS
 * `src/storage/metaOverrides.ts`: `{ [recordingKey]: { title?, artist?,
 * album?, artwork?, updatedAt } }`). Corrupt payloads degrade honestly to an
 * empty map; only the four whitelisted display fields plus `updatedAt` are
 * ever encoded (streamUrl is unrepresentable).
 */
object MetaOverridesCodec {
    fun decode(raw: String?): Map<String, MetaOverride> {
        if (raw.isNullOrBlank()) return emptyMap()
        return try {
            val root = Json.parseToJsonElement(raw) as? JsonObject ?: return emptyMap()
            root.entries.associate { (key, el) ->
                val obj = el as? JsonObject
                key to MetaOverride(
                    title = (obj?.get("title") as? JsonPrimitive)?.content,
                    artist = (obj?.get("artist") as? JsonPrimitive)?.content,
                    album = (obj?.get("album") as? JsonPrimitive)?.content,
                    artwork = (obj?.get("artwork") as? JsonPrimitive)?.content,
                    updatedAt = (obj?.get("updatedAt") as? JsonPrimitive)?.longOrNull ?: 0L,
                )
            }
        } catch (t: Throwable) {
            DatabaseRuntime.degraded("metaOverrides.decode", t)
            emptyMap()
        }
    }

    fun encode(map: Map<String, MetaOverride>): String =
        buildJsonObject {
            for ((key, value) in map) {
                put(
                    key,
                    buildJsonObject {
                        value.title?.let { put("title", JsonPrimitive(it)) }
                        value.artist?.let { put("artist", JsonPrimitive(it)) }
                        value.album?.let { put("album", JsonPrimitive(it)) }
                        value.artwork?.let { put("artwork", JsonPrimitive(it)) }
                        put("updatedAt", JsonPrimitive(value.updatedAt))
                    },
                )
            }
        }.toString()
}
