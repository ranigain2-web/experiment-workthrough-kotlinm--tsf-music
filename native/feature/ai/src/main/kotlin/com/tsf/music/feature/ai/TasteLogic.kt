package com.tsf.music.feature.ai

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

/** Resolver seam for a friend's blend — a stable contract, never a shipped fake. */
fun interface BlendResolver {
    /** Tracks actually resolved, or null on failure. Never a candidate count. */
    fun resolve(artistNames: List<String>): Int?
}

/** Side-effect descriptions the screen renders; no hidden channel, no fabrication. */
sealed class TasteEffect {
    data object None : TasteEffect()
    data class Toast(val message: String) : TasteEffect()
    data class Share(val code: String, val title: String) : TasteEffect()
    data class Exported(val fileName: String, val json: String) : TasteEffect()
}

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

    fun createBlend(pastedCode: String): TasteEffect {
        if (pastedCode.isBlank()) return TasteEffect.None
        if (dnaCode() == null) {
            return TasteEffect.Toast("YOUR DNA IS TOO YOUNG TO BLEND — LISTEN A LITTLE FIRST")
        }
        val theirs = decodeTasteDna(pastedCode) ?: return TasteEffect.Toast("COULDN'T READ THAT CODE — ASK FOR A FRESH ONE")
        val blend = computeBlend(buildTasteDna(profile, now), theirs)
        val names = (blend.shared.map { it.n } + blend.bridge.map { it.n }).distinct()
        if (names.isEmpty()) return TasteEffect.Toast("NOTHING RESOLVED — CHECK YOUR CONNECTION AND RETRY")
        val added = resolver.resolve(names)
            ?: return TasteEffect.Toast("COULD NOT SAVE THE BLEND — TRY AGAIN")
        if (added <= 0) return TasteEffect.Toast("NOTHING RESOLVED — CHECK YOUR CONNECTION AND RETRY")
        val partial = blend.bridge.size > TasteDnaConfig.BRIDGE_PER_SIDE
        val suffix = if (partial) " · PARTIAL (TIME)" else ""
        return TasteEffect.Toast("BLEND CREATED · $added SONGS · ${blend.shared.size} SHARED$suffix")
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
        profile.corrections.boosts[name.trim().lowercase(Locale.ROOT)] = 2.0 // ×2 boost (C15)
        return TasteEffect.Toast("${titleCaseDisplay(name)} boosted")
    }

    fun setMuted(name: String, muted: Boolean): TasteEffect {
        val stored = profile.corrections.mutedArtists
        if (muted) {
            if (name !in stored) stored.add(name)
        } else {
            stored.remove(name)
        }
        return TasteEffect.Toast("${titleCaseDisplay(name)} ${if (muted) "muted" else "un-muted"}")
    }

    fun isMuted(name: String): Boolean = name in profile.corrections.mutedArtists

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

/**
 * `mindbeat.exportJSON()` parity: profile + 180d listens + 180d sessions +
 * exportedAt. Aggregates only — no raw events, no URLs, no device ids (C48/G6).
 */
fun exportTasteJson(
    profile: TasteProfile,
    listens: List<ListenRecord>,
    sessions: List<SessionRecord>,
    now: Long,
): String {
    val root = buildJsonObject {
        put("profile", buildJsonObject {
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
            })
            put("exploration", buildJsonObject {
                put("epsilon", finite(profile.exploration.epsilon))
                put("noveltyServed", profile.exploration.noveltyServed)
                put("noveltyConverted", profile.exploration.noveltyConverted)
            })
            put("corrections", buildJsonObject {
                put("mutedArtists", buildJsonArray { profile.corrections.mutedArtists.forEach { add(JsonPrimitive(it)) } })
                put("mutedTracks", buildJsonArray { profile.corrections.mutedTracks.forEach { add(JsonPrimitive(it)) } })
                put("boosts", buildJsonObject { profile.corrections.boosts.forEach { (k, v) -> put(k, finite(v)) } })
            })
            put("reasonLines", buildJsonArray { reasonLinesForTaste().forEach { add(JsonPrimitive(it)) } })
        })
        put("listens", buildJsonArray {
            listens.forEach { l ->
                add(buildJsonObject {
                    put("trackId", l.trackId)
                    put("artist", l.artist)
                    l.title?.let { put("title", it) }
                    l.year?.let { put("year", it) }
                    put("energy", finite(l.energy))
                    put("valence", finite(l.valence))
                    put("startedTs", l.startedTs)
                    put("listenedMs", finite(l.listenedMs))
                    put("completionRatio", finite(l.completionRatio))
                    put("grade", l.grade.wire)
                    put("surface", l.surface.wire)
                    put("wasRecommended", l.wasRecommended)
                    put("explorationSlot", l.explorationSlot)
                })
            }
        })
        put("sessions", buildJsonArray {
            sessions.forEach { s ->
                add(buildJsonObject {
                    put("id", s.id)
                    put("startTs", s.startTs)
                    s.endTs?.let { put("endTs", it) }
                    put("daypart", s.daypart.wire)
                    put("dayKind", s.dayKind.wire)
                    put("trackCount", s.trackCount)
                    put("totalListenMs", finite(s.totalListenMs))
                })
            }
        })
        put("exportedAt", isoUtc(now))
    }
    return exportJsonEncoder.encodeToString(root)
}

private val exportJsonEncoder = Json { prettyPrint = true }
