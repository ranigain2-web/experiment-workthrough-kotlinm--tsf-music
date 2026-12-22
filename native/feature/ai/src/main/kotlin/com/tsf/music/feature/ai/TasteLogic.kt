package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.BlockName
import com.tsf.music.core.mindbeat.EXPORT_WINDOW_DAYS
import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.SessionRecord
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.mindbeat.TasteDna as TasteDnaConfig
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.reasonLine
import com.tsf.music.core.mindbeat.topArtists
import com.tsf.music.core.model.ReasonCode
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** The seven closed explanation lines shown on the Taste surface (TS TasteScreen). */
val TASTE_REASON_CODES: List<ReasonCode> = listOf(
    ReasonCode.BECAUSE_PLAYED,
    ReasonCode.BECAUSE_HEARTED,
    ReasonCode.NEIGHBOR,
    ReasonCode.FITS_BLOCK,
    ReasonCode.SESSION_CONTINUITY,
    ReasonCode.FRESH_FIND,
    ReasonCode.BACK_FOR_MORE,
)

fun reasonLinesForTaste(): List<String> = TASTE_REASON_CODES.map { reasonLine(it, "an artist") }

/**
 * Await one Taste surface action seam (TS `act(...)` / `exportProfile`).
 * TS awaits its handlers and always clears `busy` in `finally`; a failed
 * handler is an honest no-op at the screen level, while cancellation is
 * never disguised and is rethrown.
 */
internal suspend fun tasteActionSafely(action: suspend () -> Unit): Boolean = try {
    action()
    true
} catch (e: CancellationException) {
    throw e
} catch (_: Throwable) {
    false
}

/**
 * Await a Taste action seam that reports its own success. A throwing seam is an
 * honest `false`; cancellation is never disguised and is rethrown.
 */
internal suspend fun tasteActionResult(action: suspend () -> Boolean): Boolean = try {
    action()
} catch (e: CancellationException) {
    throw e
} catch (_: Throwable) {
    false
}

/** Resolved blend result: rows actually added plus whether the resolution time budget cut it short. */
data class BlendOutcome(val added: Int, val partial: Boolean = false)

/** Resolver seam for a friend's blend — a stable contract, never a shipped fake. */
fun interface BlendResolver {
    /** Tracks actually resolved, or null on failure. Never a candidate count. */
    fun resolve(artistNames: List<String>): Int?

    /** Extended result carrying the TS time-partial flag; defaults to a complete resolve(). */
    fun resolveOutcome(artistNames: List<String>): BlendOutcome? =
        resolve(artistNames)?.let { BlendOutcome(it, partial = false) }
}

/** Side-effect descriptions the screen renders; no hidden channel, no fabrication. */
sealed class TasteEffect {
    data object None : TasteEffect()
    data class Toast(val message: String, val blendCreated: Boolean = false) : TasteEffect()
    data class Share(val code: String, val title: String) : TasteEffect()
    data class Exported(val fileName: String, val json: String) : TasteEffect()
}

/**
 * True only for the TS `buildBlendPlaylist` `ok` branch toast. Every honest
 * failure (bad code / too young / nothing resolved / failed) stays false, so a
 * caller can clear the pasted code exactly like TS `setBlendCode('')`.
 */
fun TasteEffect.isBlendCreated(): Boolean = this is TasteEffect.Toast && blendCreated

/**
 * Taste surface controller — a pure state holder over the shipped
 * `:core:mindbeat` contracts. All copy is verbatim from `src/screens/TasteScreen.tsx`;
 * every toast reports an honest status or a RESOLVED count, never a candidate count (G3).
 */
class TasteController(
    initialProfile: TasteProfile,
    private val now: Long,
    private val listens: List<ListenRecord> = emptyList(),
    private val sessions: List<SessionRecord> = emptyList(),
    private val resolver: BlendResolver = BlendResolver { null },
) {
    var profile: TasteProfile = initialProfile
        private set
    var recommendationsOff: Boolean = false
        private set
    var dataSaver: Boolean = false
        private set

    fun dnaCode(): String? {
        val dna = buildTasteDna(profile, now)
        if (dna.artists.size < TasteDnaConfig.MIN_ARTISTS_FOR_SHARE) return null
        return encodeTasteDna(dna)
    }

    fun shareDna(): TasteEffect {
        val code = try {
            dnaCode()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return TasteEffect.Toast("COULD NOT READ YOUR DNA — TRY AGAIN")
        }
        return if (code == null) {
            TasteEffect.Toast("YOUR DNA IS TOO YOUNG TO SHARE — LISTEN A LITTLE FIRST")
        } else {
            TasteEffect.Share(code, "My Taste DNA · TSF Music")
        }
    }

    private sealed class BlendRequest {
        data object Blank : BlendRequest()
        data class Reject(val message: String) : BlendRequest()
        data class Ready(val names: List<String>, val shared: Int) : BlendRequest()
    }

    private fun blendRequest(pastedCode: String): BlendRequest {
        if (pastedCode.isBlank()) return BlendRequest.Blank
        if (dnaCode() == null) {
            return BlendRequest.Reject("YOUR DNA IS TOO YOUNG TO BLEND — LISTEN A LITTLE FIRST")
        }
        val theirs = decodeTasteDna(pastedCode)
            ?: return BlendRequest.Reject("COULDN'T READ THAT CODE — ASK FOR A FRESH ONE")
        val blend = computeBlend(buildTasteDna(profile, now), theirs)
        val names = blend.shared.map { it.n } + blend.bridge.map { it.n }
        if (names.isEmpty()) {
            return BlendRequest.Reject("NOTHING RESOLVED — CHECK YOUR CONNECTION AND RETRY")
        }
        return BlendRequest.Ready(names, blend.shared.size)
    }

    private fun blendToast(request: BlendRequest.Ready, outcome: BlendOutcome?): TasteEffect {
        if (outcome == null) return TasteEffect.Toast("COULD NOT SAVE THE BLEND — TRY AGAIN")
        if (outcome.added <= 0) return TasteEffect.Toast("NOTHING RESOLVED — CHECK YOUR CONNECTION AND RETRY")
        val suffix = if (outcome.partial) " · PARTIAL (TIME)" else ""
        return TasteEffect.Toast(
            "BLEND CREATED · ${outcome.added} SONGS · ${request.shared} SHARED$suffix",
            blendCreated = true,
        )
    }

    fun createBlend(pastedCode: String): TasteEffect = try {
        when (val request = blendRequest(pastedCode)) {
            BlendRequest.Blank -> TasteEffect.None
            is BlendRequest.Reject -> TasteEffect.Toast(request.message)
            is BlendRequest.Ready -> blendToast(request, resolver.resolveOutcome(request.names))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        TasteEffect.Toast("BLEND FAILED — TRY AGAIN")
    }

    /**
     * Suspend blend seam for the production catalog path (TS async
     * `buildBlendPlaylist`): validation and honest toast copy stay shared
     * with the synchronous controller path, while [resolve] owns catalog I/O
     * and playlist persistence.
     */
    suspend fun createBlend(
        pastedCode: String,
        resolve: suspend (List<String>) -> BlendOutcome?,
    ): TasteEffect = try {
        when (val request = blendRequest(pastedCode)) {
            BlendRequest.Blank -> TasteEffect.None
            is BlendRequest.Reject -> TasteEffect.Toast(request.message)
            is BlendRequest.Ready -> blendToast(request, resolve(request.names))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        TasteEffect.Toast("BLEND FAILED — TRY AGAIN")
    }

    fun exportJson(): TasteEffect = TasteEffect.Exported(
        "tsf-taste-profile.json",
        exportTasteJson(profile, listens, sessions, now),
    )

    fun toggleRecommendations(): TasteEffect {
        recommendationsOff = !recommendationsOff
        return TasteEffect.Toast(
            if (recommendationsOff) "Recommendations off — your music only" else "Recommendations back on"
        )
    }

    fun toggleDataSaver(): TasteEffect {
        dataSaver = !dataSaver
        return TasteEffect.Toast(
            if (dataSaver) "Data saver on — about a third of the data per song" else "Full quality restored — 320 kbps"
        )
    }

    fun boostArtist(name: String): TasteEffect {
        profile.corrections.boosts[artistKey(name)] = 2.0 // ×2 boost (C15)
        return TasteEffect.Toast("${titleCaseDisplay(name.trim())} boosted")
    }

    fun setMuted(name: String, muted: Boolean): TasteEffect {
        val key = artistKey(name)
        val stored = profile.corrections.mutedArtists
        if (muted) {
            if (key !in stored) stored.add(key)
        } else {
            stored.remove(key)
        }
        return TasteEffect.Toast("${titleCaseDisplay(name.trim())} ${if (muted) "muted" else "un-muted"}")
    }

    fun isMuted(name: String): Boolean = artistKey(name) in profile.corrections.mutedArtists

    private fun artistKey(name: String): String = name.trim().lowercase(Locale.ROOT)

    fun reset(): TasteEffect {
        profile = emptyProfile(now)
        return TasteEffect.Toast("Taste model reset — starting fresh")
    }

    fun topArtistsForUi(n: Int = 8): List<Pair<String, Double>> =
        topArtists(profile, now, n).map { it.artist to it.w }
}

/** JS `s.replace(/\b\w/g, c => c.toUpperCase())` — first word char after a boundary. */
internal fun titleCaseDisplay(s: String): String =
    Regex("\\b\\w").replace(s) { it.value.uppercase(Locale.ROOT) }

private const val TASTE_EXPORT_DAY_MS: Long = 86_400_000L

private fun finite(value: Double): JsonElement =
    if (value.isFinite()) JsonPrimitive(value) else JsonNull

private fun weightMap(map: Map<String, com.tsf.music.core.mindbeat.AffinityEntry>): JsonObject =
    buildJsonObject {
        map.forEach { (name, entry) ->
            put(name, buildJsonObject {
                put("w", finite(entry.w))
                put("lastEventTs", entry.lastEventTs)
                put("evidenceCount", entry.evidenceCount)
                put("source", entry.source.wire)
            })
        }
    }

private fun doubleMap(map: Map<String, Double>): JsonObject =
    buildJsonObject {
        map.forEach { (key, value) -> put(key, finite(value)) }
    }

private fun nestedDoubleMap(map: Map<String, Map<String, Double>>): JsonObject =
    buildJsonObject {
        map.forEach { (key, inner) -> put(key, doubleMap(inner)) }
    }

private fun anyToJson(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is JsonElement -> value
    is Boolean -> JsonPrimitive(value)
    is Double -> finite(value)
    is Float -> finite(value.toDouble())
    is Number -> JsonPrimitive(value)
    is String -> JsonPrimitive(value)
    is Map<*, *> -> buildJsonObject {
        value.forEach { (key, item) -> put(key?.toString() ?: "null", anyToJson(item)) }
    }
    is Iterable<*> -> buildJsonArray { value.forEach { add(anyToJson(it)) } }
    is Array<*> -> buildJsonArray { value.forEach { add(anyToJson(it)) } }
    else -> JsonPrimitive(value.toString())
}

private fun boundaryMap(map: Map<BlockName, Int>): JsonObject =
    buildJsonObject {
        map.forEach { (block, offset) -> put(block.wire, offset) }
    }

private fun isoUtc(now: Long): String {
    val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.ROOT).apply { timeInMillis = now }
    return String.format(
        Locale.ROOT,
        "%04d-%02d-%02dT%02d:%02d:%02d.%03dZ",
        cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH),
        cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), cal.get(Calendar.SECOND),
        cal.get(Calendar.MILLISECOND),
    )
}

private fun profileToExportJson(profile: TasteProfile): JsonObject = buildJsonObject {
    put("builtAt", profile.builtAt)
    put("sessionCount", profile.sessionCount)
    put("artists", weightMap(profile.artists))
    put("genres", weightMap(profile.genres))
    put("languages", weightMap(profile.languages))
    put("eras", weightMap(profile.eras))
    put("proxy", buildJsonObject {
        put("energyPref", buildJsonObject {
            put("mean", finite(profile.proxy.energyPref.mean))
            put("std", finite(profile.proxy.energyPref.std))
        })
        put("valencePref", buildJsonObject {
            put("mean", finite(profile.proxy.valencePref.mean))
            put("std", finite(profile.proxy.valencePref.std))
        })
        put("tempoDist", buildJsonObject {
            put("slow", finite(profile.proxy.tempoDist.slow))
            put("mid", finite(profile.proxy.tempoDist.mid))
            put("fast", finite(profile.proxy.tempoDist.fast))
        })
    })
    put("daypart", buildJsonObject {
        profile.daypart.forEach { (key, cell) ->
            put(key, buildJsonObject {
                put("artistWeights", doubleMap(cell.artistWeights))
                put("genreWeights", doubleMap(cell.genreWeights))
                put("energyMean", finite(cell.energyMean))
                put("energyStd", finite(cell.energyStd))
                put("valenceMean", finite(cell.valenceMean))
                put("valenceStd", finite(cell.valenceStd))
                put("sessionCount", cell.sessionCount)
            })
        }
    })
    put("activities", buildJsonObject {
        profile.activities.forEach { (key, value) -> put(key, anyToJson(value)) }
    })
    put("skipProfiles", buildJsonObject {
        profile.skipProfiles.forEach { (trackId, entry) ->
            put(trackId, buildJsonObject {
                put("buckets", buildJsonArray { entry.buckets.forEach { add(JsonPrimitive(it)) } })
                put("listens", entry.listens)
            })
        }
    })
    put("coplayTracks", nestedDoubleMap(profile.coplayTracks))
    put("coplayArtists", nestedDoubleMap(profile.coplayArtists))
    put("flowTracks", nestedDoubleMap(profile.flowTracks))
    put("clusters", buildJsonObject {
        put("artistClusters", buildJsonArray {
            profile.clusters.artistClusters.forEach { cluster ->
                add(buildJsonObject {
                    put("id", cluster.id)
                    put("label", cluster.label)
                    put("artistIds", buildJsonArray {
                        cluster.artistIds.forEach { add(JsonPrimitive(it)) }
                    })
                })
            }
        })
        put("moodCells", buildJsonArray {
            profile.clusters.moodCells.forEach { cell ->
                add(buildJsonObject {
                    put("id", cell.id)
                    put("label", cell.label)
                    put("energyCenter", finite(cell.energyCenter))
                    put("valenceCenter", finite(cell.valenceCenter))
                    put("trackIds", buildJsonArray {
                        cell.trackIds.forEach { add(JsonPrimitive(it)) }
                    })
                })
            }
        })
    })
    put("exploration", buildJsonObject {
        put("epsilon", finite(profile.exploration.epsilon))
        put("noveltyServed", profile.exploration.noveltyServed)
        put("noveltyConverted", profile.exploration.noveltyConverted)
        put("lastScheduleTs", profile.exploration.lastScheduleTs)
        put("crossLanguageStreak", profile.exploration.crossLanguageStreak)
    })
    put("corrections", buildJsonObject {
        put("mutedArtists", buildJsonArray {
            profile.corrections.mutedArtists.forEach { add(JsonPrimitive(it)) }
        })
        put("mutedTracks", buildJsonArray {
            profile.corrections.mutedTracks.forEach { add(JsonPrimitive(it)) }
        })
        put("boosts", doubleMap(profile.corrections.boosts))
        put("wrongLabels", buildJsonArray {
            profile.corrections.wrongLabels.forEach { add(JsonPrimitive(it)) }
        })
    })
    put("boundaries", buildJsonObject {
        put("weekday", boundaryMap(profile.boundaries.weekday))
        put("weekend", boundaryMap(profile.boundaries.weekend))
    })
}

private fun listenToExportJson(listen: ListenRecord): JsonObject = buildJsonObject {
    put("trackId", listen.trackId)
    listen.artistId?.let { put("artistId", it) }
    put("artist", listen.artist)
    listen.title?.let { put("title", it) }
    listen.language?.let { put("language", it) }
    listen.genre?.let { put("genre", it) }
    listen.year?.let { put("year", it) }
    put("energy", finite(listen.energy))
    put("valence", finite(listen.valence))
    put("sessionId", listen.sessionId)
    put("surface", listen.surface.wire)
    put("startedTs", listen.startedTs)
    put("listenedMs", finite(listen.listenedMs))
    put("durationMs", finite(listen.durationMs))
    put("completionRatio", finite(listen.completionRatio))
    put("grade", listen.grade.wire)
    listen.skipBucket?.let { put("skipBucket", it) }
    put("wasRecommended", listen.wasRecommended)
    listen.reasonCode?.let { put("reasonCode", it.wire) }
    put("explorationSlot", listen.explorationSlot)
}

private fun sessionToExportJson(session: SessionRecord): JsonObject = buildJsonObject {
    put("id", session.id)
    put("startTs", session.startTs)
    session.endTs?.let { put("endTs", it) }
    put("daypart", session.daypart.wire)
    put("dayKind", session.dayKind.wire)
    put("trackCount", session.trackCount)
    put("totalListenMs", finite(session.totalListenMs))
}

/**
 * `mindbeat.exportJSON()` parity: full profile + 180d listens + 180d sessions +
 * exportedAt. Aggregates only — no raw events, no URLs, no device ids (C48/G6).
 */
fun exportTasteJson(
    profile: TasteProfile,
    listens: List<ListenRecord>,
    sessions: List<SessionRecord>,
    now: Long,
): String {
    val cutoff = now - EXPORT_WINDOW_DAYS * TASTE_EXPORT_DAY_MS
    val visibleListens = listens.filter { it.startedTs >= cutoff }
    val visibleSessions = sessions.filter { it.startTs >= cutoff }
    val root = buildJsonObject {
        put("profile", profileToExportJson(profile))
        put("listens", buildJsonArray { visibleListens.forEach { add(listenToExportJson(it)) } })
        put("sessions", buildJsonArray { visibleSessions.forEach { add(sessionToExportJson(it)) } })
        put("exportedAt", isoUtc(now))
    }
    return exportJsonEncoder.encodeToString(root)
}

private val exportJsonEncoder = Json { prettyPrint = true }
