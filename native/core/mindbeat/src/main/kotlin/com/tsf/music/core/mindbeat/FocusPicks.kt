package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.SafetyFilter
import com.tsf.music.core.model.Track
import java.util.Locale

/**
 * FOCUS PICKS CORE (THE TEN · FEATURE 10) — the PURE decision half of the
 * focus playlist, ported verbatim from `src/ai/focusPicks.ts`, plus the
 * catalog-IO pipeline from `mindbeat.focusPicks()`.
 */

data class FocusArtistInput(
    val seedArtist: String? = null,
    val topArtists: List<String> = emptyList(),
    val mutedArtists: List<String> = emptyList(),
)

fun primaryArtistOfRow(artist: String): String = artist.split(Regex(",|&"))[0].trim()

/** The pool: seed first, then profile artists — deduped, MUTES REMOVED. */
fun buildFocusArtistPool(input: FocusArtistInput): List<String> {
    val muted = input.mutedArtists
        .map { it.trim().lowercase(Locale.ROOT) }
        .filter { it.isNotEmpty() }
        .toSet()
    val out = mutableListOf<String>()
    fun push(name: String?) {
        val n = (name ?: "").trim()
        if (n.isEmpty()) return
        if (muted.contains(n.lowercase(Locale.ROOT))) return
        if (out.any { it.lowercase(Locale.ROOT) == n.lowercase(Locale.ROOT) }) return
        out.add(n)
    }
    push(input.seedArtist)
    for (a in input.topArtists) push(a)
    return out
}

/** A row is out when its primary artist is muted (case-insensitive). */
fun isMutedRow(artist: String, mutedArtists: List<String>): Boolean {
    val muted = mutedArtists
        .map { it.trim().lowercase(Locale.ROOT) }
        .filter { it.isNotEmpty() }
        .toSet()
    return muted.contains(primaryArtistOfRow(artist).lowercase(Locale.ROOT))
}

/**
 * F10 — focus playlist pipeline: affinity pool only (seed artist + profile
 * top artists), baked energy ceiling, filterClean + reconcile, and the
 * vibe-search fallback ladder when the pool is dry.
 */
suspend fun focusPicks(
    api: CatalogApi,
    profile: TasteProfile,
    seed: Track?,
    now: Long,
    disabled: Boolean,
): List<Track> {
    if (disabled) return emptyList()
    val artists = buildFocusArtistPool(
        FocusArtistInput(
            seedArtist = seed?.artist,
            topArtists = topArtists(profile, now, 6).map { it.artist },
            mutedArtists = profile.corrections.mutedArtists,
        ),
    )
    val muted = profile.corrections.mutedArtists
    val mutedTrackIds = profile.corrections.mutedTracks.toSet()
    val out = mutableListOf<Track>()
    val seen = HashSet<String>()

    fun pushCalm(rows: List<Track>, requireBaked: Boolean) {
        for (t in SafetyFilter.filterClean(reconcileSoundAlikeRecordings(rows))) {
            if (out.size >= Focus.PICKS_COUNT) break
            if (t.id in mutedTrackIds) continue
            if (isMutedRow(t.artist, muted)) continue
            val key = recordingKeyOf(t.title, t.artist.split(Regex(",|&"))[0].trim())
            if (seen.contains(key) || out.any { it.id == t.id }) continue
            val f = lookupBakedFeatures(title = t.title, artist = t.artist)
            if (f != null) {
                if (f.e > Focus.MAX_ENERGY) continue
            } else if (requireBaked) {
                continue
            }
            seen.add(key)
            out.add(t)
        }
    }

    for (a in artists) {
        if (out.size >= Focus.PICKS_COUNT) break
        val rows = try {
            api.artistTracks(a, 10)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            emptyList()
        }
        pushCalm(rows, requireBaked = true)
    }
    if (out.isEmpty()) {
        val rows = try {
            api.search("lofi focus study instrumental", Focus.PICKS_COUNT)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            emptyList()
        }
        pushCalm(rows, requireBaked = false)
    }
    return out.take(Focus.PICKS_COUNT)
}
