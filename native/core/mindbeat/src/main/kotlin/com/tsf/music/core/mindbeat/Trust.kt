package com.tsf.music.core.mindbeat

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Trust L6 (C48) — data controls and export, ported from the facade methods
 * `Mindbeat.setDisabled` / `isDisabled` / `resetProfile` / `exportJSON` in
 * `src/ai/mindbeat.ts`.
 *
 *   • kill switch persists `intelligenceDisabled` in the KV seam across
 *     restarts and cancels pending bandit writes on disable
 *   • resetProfile wipes onboarding seeds, corrections, events, listens,
 *     session aggregates, surface caches and the session brain
 *   • exportJSON contains profile + 180d listens + sessions only — never
 *     raw events, URLs, artwork links or device identifiers
 */

object TrustKeys {
    const val INTELLIGENCE_DISABLED: String = "intelligenceDisabled"
    const val ONBOARDING_SEEDS: String = "onboardingSeeds"
    const val ONBOARDING_GENRES: String = "onboardingGenres"
    const val ONBOARDING_SEED_TS: String = "onboardingSeedTs"
    const val CORRECTIONS: String = "corrections"
    const val PROFILE_SNAPSHOT: String = "profileSnapshot"
}

const val EXPORT_WINDOW_DAYS: Int = 180
private const val exportDayMs: Long = 86_400_000L

/**
 * Persistent intelligence kill switch. A fresh instance over the same store
 * models an app restart: [hydrate] and [isDisabled] read the persisted flag.
 */
class MindbeatKillSwitch(
    private val store: LedgerStore,
    /** Hook for `bandit.cancelPendingWrites()` on disable. */
    private val onDisabled: () -> Unit = {},
) {
    private var cached: Boolean = false

    /** Boot-time hydrate (TS `init`: `disabled = kvGet('intelligenceDisabled') === true`). */
    suspend fun hydrate(): Boolean {
        cached = store.getKV<Any?>(TrustKeys.INTELLIGENCE_DISABLED) == true
        return cached
    }

    /**
     * Kill switch: persist first, then cancel pending bandit work when
     * disabling. Never triggers the disable hook when turning intelligence
     * back on.
     */
    suspend fun setDisabled(off: Boolean) {
        cached = off
        store.setKV(TrustKeys.INTELLIGENCE_DISABLED, off)
        if (off) onDisabled()
    }

    /**
     * Read path. A cached `true` is terminal until explicitly cleared
     * (matching TS: `if (this.disabled) return true`), while `false` always
     * re-reads so an external/persisted change is observed.
     */
    suspend fun isDisabled(): Boolean {
        if (cached) return true
        cached = store.getKV<Any?>(TrustKeys.INTELLIGENCE_DISABLED) == true
        return cached
    }
}

/**
 * One-button model reset (§6.6). Mirrors `Mindbeat.resetProfile()`:
 * onboarding seeds/genres cleared, corrections reset, profile replaced with
 * [emptyProfile], raw events + listens deleted, session aggregates zeroed
 * (`endTs = startTs`), caches + session brain reset via callbacks.
 *
 * Unlike the TS best-effort try/catch wrappers, storage failures propagate
 * honestly (no silent fallback). The returned profile is the fresh model.
 */
suspend fun resetProfile(
    store: LedgerStore,
    now: Long,
    clearCaches: () -> Unit = {},
    resetSession: () -> Unit = {},
): TasteProfile {
    store.setKV(TrustKeys.ONBOARDING_SEEDS, emptyList<String>())
    store.setKV(TrustKeys.ONBOARDING_GENRES, emptyList<String>())
    store.setKV(TrustKeys.ONBOARDING_SEED_TS, now)
    store.setKV(TrustKeys.CORRECTIONS, Corrections())
    store.setKV<Any?>(TrustKeys.PROFILE_SNAPSHOT, null)

    val fresh = emptyProfile(now)
    // `delete*Before` is strict `<`: use now + 1 so nothing recorded up to
    // the reset instant survives, even on a same-millisecond boundary.
    val cutoff = now + 1
    store.deleteEventsBefore(cutoff)
    store.deleteListensBefore(cutoff)

    // Sessions + surface caches reset too — nothing pre-reset survives.
    val wiper = store as? SessionWipingLedgerStore
    if (wiper != null) {
        wiper.deleteSessionsBefore(cutoff)
    } else {
        for (session in store.getSessions()) {
            if (session.startTs < cutoff) {
                store.upsertSession(
                    session.copy(
                        trackCount = 0,
                        totalListenMs = 0.0,
                        endTs = session.startTs,
                    ),
                )
            }
        }
    }
    clearCaches()
    resetSession()
    return fresh
}

// ── Cold-start snapshot + deferred rebuild (C49) ───────────────────────

/** Persist the built aggregate profile for the next boot's instant read. */
suspend fun saveProfileSnapshot(store: LedgerStore, profile: TasteProfile) {
    store.setKV(TrustKeys.PROFILE_SNAPSHOT, profile)
}

/**
 * Instant boot profile: restore the persisted snapshot without scanning
 * the ledger (TS `init`: `this.profile = snapshot`). Falls back to an
 * empty profile when no valid snapshot exists yet.
 */
suspend fun loadProfileSnapshot(store: LedgerStore, now: Long): TasteProfile {
    val snapshot = store.getKV<TasteProfile>(TrustKeys.PROFILE_SNAPSHOT)
    return if (snapshot != null && snapshot.builtAt > 0L) snapshot else emptyProfile(now)
}

/**
 * Deferred full rebuild (TS `void this.rebuildProfile()`): runs off the
 * boot path on [scope], folds the 180-day ledger, persists the new
 * snapshot and reports it through [onProfile].
 */
fun deferProfileRebuild(
    store: LedgerStore,
    scope: CoroutineScope,
    now: Long,
    onProfile: (TasteProfile) -> Unit = {},
): Job = scope.launch {
    val cutoff = now - Retention.SESSION_DAYS * exportDayMs
    val listens = store.getListens(cutoff)
    val sessions = store.getSessions(cutoff)
    val events = store.getEvents(cutoff)
    val seeds = store.getKV<List<String>>(TrustKeys.ONBOARDING_SEEDS) ?: emptyList()
    val genres = store.getKV<List<String>>(TrustKeys.ONBOARDING_GENRES) ?: emptyList()
    val seedTs = store.getKV<Long>(TrustKeys.ONBOARDING_SEED_TS) ?: now
    val corrections = store.getKV<Corrections>(TrustKeys.CORRECTIONS)
    val profile = buildProfile(
        listens = listens,
        events = events,
        sessions = sessions,
        opts = BuildOptions(
            now = now,
            onboardingSeeds = seeds,
            onboardingGenres = genres,
            onboardingSeedTs = seedTs,
            corrections = corrections,
        ),
    )
    saveProfileSnapshot(store, profile)
    onProfile(profile)
}

// ── Export JSON (profile + 180d listens + sessions) ────────────────────

/** Facade read: 180-day listens + sessions window ending at [now]. */
suspend fun exportJSON(
    store: LedgerStore,
    profile: TasteProfile,
    now: Long = System.currentTimeMillis(),
): String {
    val cutoff = now - EXPORT_WINDOW_DAYS * exportDayMs
    val listens = store.getListens(cutoff)
    val sessions = store.getSessions(cutoff)
    return exportJSON(profile, listens, sessions, now)
}

/** Pure serializer — parseable JSON, deterministic pretty formatting. */
fun exportJSON(
    profile: TasteProfile,
    listens: List<ListenRecord>,
    sessions: List<SessionRecord>,
    exportedAt: Long,
): String {
    val root = buildJsonObject {
        put("profile", profileToJson(profile))
        put("listens", buildJsonArray { for (l in listens) add(listenToJson(l)) })
        put("sessions", buildJsonArray { for (s in sessions) add(sessionToJson(s)) })
        put("exportedAt", JsonPrimitive(isoUtc(exportedAt)))
    }
    return Json {
        prettyPrint = true
        prettyPrintIndent = "  "
    }.encodeToString(JsonElement.serializer(), root)
}

private fun isoUtc(ts: Long): String {
    val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
    fmt.timeZone = TimeZone.getTimeZone("UTC")
    return fmt.format(Date(ts))
}

private fun anyToJson(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is JsonElement -> value
    is Boolean -> JsonPrimitive(value)
    is Double -> if (value.isFinite()) JsonPrimitive(value) else JsonNull
    is Float -> if (value.isFinite()) JsonPrimitive(value) else JsonNull
    is Number -> JsonPrimitive(value)
    is String -> JsonPrimitive(value)
    is Map<*, *> -> buildJsonObject {
        for ((k, v) in value) put(k?.toString() ?: "null", anyToJson(v))
    }
    is Iterable<*> -> buildJsonArray { for (v in value) add(anyToJson(v)) }
    is Array<*> -> buildJsonArray { for (v in value) add(anyToJson(v)) }
    else -> JsonPrimitive(value.toString())
}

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
    put(
        "proxy",
        buildJsonObject {
            put(
                "energyPref",
                buildJsonObject {
                    put("mean", JsonPrimitive(p.proxy.energyPref.mean))
                    put("std", JsonPrimitive(p.proxy.energyPref.std))
                },
            )
            put(
                "valencePref",
                buildJsonObject {
                    put("mean", JsonPrimitive(p.proxy.valencePref.mean))
                    put("std", JsonPrimitive(p.proxy.valencePref.std))
                },
            )
            put(
                "tempoDist",
                buildJsonObject {
                    put("slow", JsonPrimitive(p.proxy.tempoDist.slow))
                    put("mid", JsonPrimitive(p.proxy.tempoDist.mid))
                    put("fast", JsonPrimitive(p.proxy.tempoDist.fast))
                },
            )
        },
    )
    put(
        "daypart",
        buildJsonObject {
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
        },
    )
    put(
        "activities",
        buildJsonObject {
            for ((key, value) in p.activities) put(key, anyToJson(value))
        },
    )
    put(
        "skipProfiles",
        buildJsonObject {
            for ((trackId, entry) in p.skipProfiles) {
                put(
                    trackId,
                    buildJsonObject {
                        put("buckets", buildJsonArray { for (b in entry.buckets) add(JsonPrimitive(b)) })
                        put("listens", JsonPrimitive(entry.listens))
                    },
                )
            }
        },
    )
    put("coplayTracks", nestedDoubleMapToJson(p.coplayTracks))
    put("coplayArtists", nestedDoubleMapToJson(p.coplayArtists))
    put("flowTracks", nestedDoubleMapToJson(p.flowTracks))
    put(
        "clusters",
        buildJsonObject {
            put(
                "artistClusters",
                buildJsonArray {
                    for (c in p.clusters.artistClusters) {
                        add(
                            buildJsonObject {
                                put("id", JsonPrimitive(c.id))
                                put("label", JsonPrimitive(c.label))
                                put("artistIds", buildJsonArray { for (a in c.artistIds) add(JsonPrimitive(a)) })
                            },
                        )
                    }
                },
            )
            put(
                "moodCells",
                buildJsonArray {
                    for (m in p.clusters.moodCells) {
                        add(
                            buildJsonObject {
                                put("id", JsonPrimitive(m.id))
                                put("label", JsonPrimitive(m.label))
                                put("energyCenter", JsonPrimitive(m.energyCenter))
                                put("valenceCenter", JsonPrimitive(m.valenceCenter))
                                put("trackIds", buildJsonArray { for (t in m.trackIds) add(JsonPrimitive(t)) })
                            },
                        )
                    }
                },
            )
        },
    )
    put(
        "exploration",
        buildJsonObject {
            put("epsilon", JsonPrimitive(p.exploration.epsilon))
            put("noveltyServed", JsonPrimitive(p.exploration.noveltyServed))
            put("noveltyConverted", JsonPrimitive(p.exploration.noveltyConverted))
            put("lastScheduleTs", JsonPrimitive(p.exploration.lastScheduleTs))
            put("crossLanguageStreak", JsonPrimitive(p.exploration.crossLanguageStreak))
        },
    )
    put(
        "corrections",
        buildJsonObject {
            put(
                "mutedArtists",
                buildJsonArray { for (a in p.corrections.mutedArtists) add(JsonPrimitive(a)) },
            )
            put(
                "mutedTracks",
                buildJsonArray { for (t in p.corrections.mutedTracks) add(JsonPrimitive(t)) },
            )
            put("boosts", doubleMapToJson(p.corrections.boosts))
            put(
                "wrongLabels",
                buildJsonArray { for (w in p.corrections.wrongLabels) add(JsonPrimitive(w)) },
            )
        },
    )
    put(
        "boundaries",
        buildJsonObject {
            put(
                "weekday",
                buildJsonObject {
                    for ((block, offset) in p.boundaries.weekday) {
                        put(block.wire, JsonPrimitive(offset))
                    }
                },
            )
            put(
                "weekend",
                buildJsonObject {
                    for ((block, offset) in p.boundaries.weekend) {
                        put(block.wire, JsonPrimitive(offset))
                    }
                },
            )
        },
    )
}

private fun listenToJson(l: ListenRecord): JsonObject = buildJsonObject {
    put("trackId", JsonPrimitive(l.trackId))
    l.artistId?.let { put("artistId", JsonPrimitive(it)) }
    put("artist", JsonPrimitive(l.artist))
    l.title?.let { put("title", JsonPrimitive(it)) }
    l.language?.let { put("language", JsonPrimitive(it)) }
    l.genre?.let { put("genre", JsonPrimitive(it)) }
    l.year?.let { put("year", JsonPrimitive(it)) }
    put("energy", JsonPrimitive(l.energy))
    put("valence", JsonPrimitive(l.valence))
    put("sessionId", JsonPrimitive(l.sessionId))
    put("surface", JsonPrimitive(l.surface.wire))
    put("startedTs", JsonPrimitive(l.startedTs))
    put("listenedMs", JsonPrimitive(l.listenedMs))
    put("durationMs", JsonPrimitive(l.durationMs))
    put("completionRatio", JsonPrimitive(l.completionRatio))
    put("grade", JsonPrimitive(l.grade.wire))
    l.skipBucket?.let { put("skipBucket", JsonPrimitive(it)) }
    put("wasRecommended", JsonPrimitive(l.wasRecommended))
    l.reasonCode?.let { put("reasonCode", JsonPrimitive(it.wire)) }
    put("explorationSlot", JsonPrimitive(l.explorationSlot))
}

private fun sessionToJson(s: SessionRecord): JsonObject = buildJsonObject {
    put("id", JsonPrimitive(s.id))
    put("startTs", JsonPrimitive(s.startTs))
    s.endTs?.let { put("endTs", JsonPrimitive(it)) }
    put("daypart", JsonPrimitive(s.daypart.wire))
    put("dayKind", JsonPrimitive(s.dayKind.wire))
    put("trackCount", JsonPrimitive(s.trackCount))
    put("totalListenMs", JsonPrimitive(s.totalListenMs))
}
