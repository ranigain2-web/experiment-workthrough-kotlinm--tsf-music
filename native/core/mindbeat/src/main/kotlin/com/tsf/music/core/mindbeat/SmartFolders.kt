package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.PlayCountEntry
import com.tsf.music.core.model.SafetyFilter
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * SMART AUTO-PLAYLISTS — exact port of `src/ai/smartFolders.ts`.
 *
 * Pure, deterministic predicates over the listener's own evidence:
 * Heavy Rotation (14d / ≥10 clean plays), Graveyard (>0.6 skip ratio
 * across ≥3 attempts in 90d), Forgotten Gems (hearted, stale >90d, with
 * honest play evidence), Recently Rescued (recents carrying `rescued`).
 *
 * Ledger rows fold by title bucket + nested-credit-set recording identity,
 * summing evidence across re-listings. Outputs pass through local
 * full-track enrichment, `filterClean` and `reconcileRecordings`.
 */

private const val SMART_FOLDER_DAY_MS: Long = 86_400_000L

private val SF_REJECTION_GRADES: Set<ListenGrade> = setOf(
    ListenGrade.INSTANT_REJECT,
    ListenGrade.EARLY_SKIP,
    ListenGrade.MID_SKIP,
)

private val SF_SKIP_GRADES: Set<ListenGrade> = setOf(
    ListenGrade.INSTANT_REJECT,
    ListenGrade.EARLY_SKIP,
    ListenGrade.MID_SKIP,
    ListenGrade.LATE_SKIP,
)

data class SmartFoldersResult(
    val heavyRotation: List<Track> = emptyList(),
    val forgottenGems: List<Track> = emptyList(),
    val graveyard: List<Track> = emptyList(),
    val recentlyRescued: List<Track> = emptyList(),
)

// ── Local recording-identity helpers (mirror `src/api/recording.ts`) ────

private val SF_ATTRIBUTION_NOISE = Regex(
    "\\s*[(\\[]\\s*(?:from\\s+[\"'][^)\"']{0,60}[\"']|feat\\.?\\s|ft\\.?\\s|with\\s|original motion picture[^)\\]]{0,40}|ost\\s)[^)\\]]*[)\\]]",
    RegexOption.IGNORE_CASE,
)
private val SF_DIACRITICS = Regex("[\\u0300-\\u036f]")
private val SF_NON_ALNUM = Regex("[^a-z0-9]+")
private val SF_CREDIT_SPLIT = Regex(",|&|\\bfeat\\.?\\b|\\bft\\.?\\b", RegexOption.IGNORE_CASE)

private fun sfNfkdStrip(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFKD).replace(SF_DIACRITICS, "")

private fun sfNormTitle(s: String): String =
    sfNfkdStrip(s.replace(SF_ATTRIBUTION_NOISE, " "))
        .lowercase(Locale.ROOT)
        .replace(SF_NON_ALNUM, "")
        .take(80)

private fun sfNormSeg(s: String): String =
    sfNfkdStrip(s)
        .lowercase(Locale.ROOT)
        .replace(SF_NON_ALNUM, "")
        .take(80)

private fun sfTitleKeyOf(title: String?): String = sfNormTitle(title ?: "")

private fun sfPrimaryArtistOf(artist: String?): String =
    ((artist ?: "").split(SF_CREDIT_SPLIT).firstOrNull() ?: "").trim()

private fun sfCreditSetOf(artist: String?): Set<String> {
    val src = if (!artist.isNullOrBlank()) listOf(artist) else emptyList()
    val out = linkedSetOf<String>()
    for (raw in src) {
        for (seg in raw.split(SF_CREDIT_SPLIT)) {
            val n = sfNormSeg(seg.trim())
            if (n.isNotEmpty()) out.add(n)
        }
    }
    return out
}

private fun sfCreditSetOf(track: Track): Set<String> {
    val full = track.artistsFull
    val src: List<String> = when {
        !full.isNullOrEmpty() -> full
        track.artist.isNotBlank() -> listOf(track.artist)
        else -> emptyList()
    }
    val out = linkedSetOf<String>()
    for (raw in src) {
        for (seg in raw.split(SF_CREDIT_SPLIT)) {
            val n = sfNormSeg(seg.trim())
            if (n.isNotEmpty()) out.add(n)
        }
    }
    return out
}

private fun sfPrimaryArtistOf(track: Track): String {
    val full = track.artistsFull
    val src = if (!full.isNullOrEmpty()) full[0] else track.artist
    return (src.split(SF_CREDIT_SPLIT).firstOrNull() ?: "").trim()
}

private fun sfNestedCredits(a: Set<String>, b: Set<String>): Boolean {
    if (a.isEmpty() || b.isEmpty()) return false
    val (small, big) = if (a.size <= b.size) a to b else b to a
    return small.all { big.contains(it) }
}

private fun sfSameCredits(
    a: Set<String>,
    b: Set<String>,
    primaryA: String?,
    primaryB: String?,
): Boolean {
    if (!sfNestedCredits(a, b)) return false
    if (a.size != b.size) {
        val aSmaller = a.size <= b.size
        val small = if (aSmaller) a else b
        if (small.size == 1) {
            val lone = small.first()
            val primaryBig = if (aSmaller) primaryB else primaryA
            if (!primaryBig.isNullOrEmpty() && sfNormSeg(primaryBig) != lone) return false
        }
    }
    return true
}

private fun sfCountTwins(a: Long?, b: Long?): Boolean {
    if (a == null || b == null) return false
    return a >= 100_000L && b >= 100_000L && abs(a - b) <= 1000L
}

private fun sfReconcileRecordings(tracks: List<Track>): List<Track> {
    data class Kept(val credits: Set<String>, val primary: String, val plays: Long?)
    val buckets = HashMap<String, MutableList<Kept>>()
    val out = ArrayList<Track>(tracks.size)
    for (t in tracks) {
        val title = sfTitleKeyOf(t.title)
        if (title.isEmpty()) {
            out.add(t)
            continue
        }
        val credits = sfCreditSetOf(t)
        val primary = sfPrimaryArtistOf(t)
        var drop = false
        for (kept in buckets[title] ?: emptyList()) {
            if (!sfNestedCredits(kept.credits, credits)) continue
            if (sfSameCredits(kept.credits, credits, kept.primary, primary)) {
                drop = true
                break
            }
            if (sfCountTwins(kept.plays, t.playCount)) {
                drop = true
                break
            }
        }
        if (drop) continue
        buckets.getOrPut(title) { mutableListOf() }.add(Kept(credits, primary, t.playCount))
        out.add(t)
    }
    return out
}

private fun sfCleanAndReconcile(tracks: List<Track>): List<Track> =
    sfReconcileRecordings(SafetyFilter.filterClean(tracks))

// ── Ledger fold + reconstruction ─────────────────────────────────────────

private class RecAgg(
    val key: String,
    val primary: String,
    val credits: Set<String>,
    var playsAll: Int = 0,
    var playsClean: Int = 0,
    var skips: Int = 0,
    var lastTs: Long = 0L,
    val sample: ListenRecord,
)

private fun foldByRecording(listens: List<ListenRecord>): List<RecAgg> {
    val buckets = LinkedHashMap<String, MutableList<RecAgg>>()
    for (l in listens) {
        val title = l.title
        if (title.isNullOrEmpty() || l.artist.isEmpty()) continue // identity needs both halves
        val key = sfTitleKeyOf(title)
        if (key.isEmpty()) continue
        val bucket = buckets.getOrPut(key) { mutableListOf() }
        val credits = sfCreditSetOf(l.artist)
        val primary = sfNormSeg(sfPrimaryArtistOf(l.artist))
        var merged: RecAgg? = null
        for (agg in bucket) {
            if (sfSameCredits(agg.credits, credits, agg.primary, primary)) {
                merged = agg
                break
            }
        }
        val target = merged ?: RecAgg(
            key = key,
            primary = primary,
            credits = credits,
            sample = l,
        ).also { bucket.add(it) }
        target.playsAll += 1
        if (l.grade !in SF_REJECTION_GRADES) target.playsClean += 1
        if (l.grade in SF_SKIP_GRADES) target.skips += 1
        if (l.startedTs > target.lastTs) target.lastTs = l.startedTs
    }
    return buckets.values.flatten()
}

private fun listenToTrack(l: ListenRecord): Track = Track(
    id = l.trackId,
    title = l.title ?: "Unknown",
    artist = l.artist,
    artwork = "",
    duration = Math.round(l.durationMs / 1000.0).toDouble(),
    source = TrackSource.SAAVN,
    previewOnly = false,
)

private fun enrichFromLocal(base: Track, fullTracks: List<Track>): Track {
    val byId = fullTracks.firstOrNull { it.id == base.id } ?: return base
    return base.copy(
        artwork = byId.artwork.takeIf { it.isNotEmpty() } ?: base.artwork,
        album = byId.album.takeIf { !it.isNullOrEmpty() } ?: base.album,
        saavnId = byId.saavnId.takeIf { !it.isNullOrEmpty() } ?: base.saavnId,
        encryptedUrl = byId.encryptedUrl.takeIf { !it.isNullOrEmpty() } ?: base.encryptedUrl,
        previewUrl = byId.previewUrl.takeIf { !it.isNullOrEmpty() } ?: base.previewUrl,
        has320 = byId.has320 ?: base.has320,
        explicit = byId.explicit,
    )
}

// ── Crates (TS `heavyRotation` / `theGraveyard` / `forgottenGems`) ───────

fun heavyRotation(
    listens: List<ListenRecord>,
    fullTracks: List<Track>,
    now: Long,
): List<Track> {
    val floorTs = now - SmartFolders.HEAVY_WINDOW_DAYS * SMART_FOLDER_DAY_MS
    val recent = listens.filter { it.startedTs >= floorTs }
    val out = mutableListOf<Track>()
    for (agg in foldByRecording(recent)) {
        if (agg.playsClean < SmartFolders.HEAVY_MIN_PLAYS) continue
        val t = enrichFromLocal(listenToTrack(agg.sample), fullTracks)
            .copy(playCount = agg.playsClean.toLong())
        out.add(t)
    }
    out.sortWith(
        compareByDescending<Track> { it.playCount ?: 0L }
            .thenBy { it.title.lowercase(Locale.ROOT) },
    )
    return sfCleanAndReconcile(out)
}

fun theGraveyard(
    listens: List<ListenRecord>,
    fullTracks: List<Track>,
    now: Long,
): List<Track> {
    val floorTs = now - SmartFolders.GRAVEYARD_WINDOW_DAYS * SMART_FOLDER_DAY_MS
    val recent = listens.filter { it.startedTs >= floorTs }
    val out = mutableListOf<Track>()
    for (agg in foldByRecording(recent)) {
        if (agg.playsAll < SmartFolders.GRAVEYARD_MIN_PLAYS) continue
        val ratio = agg.skips.toDouble() / agg.playsAll
        if (ratio <= SmartFolders.GRAVEYARD_SKIP_RATIO) continue
        val t = enrichFromLocal(listenToTrack(agg.sample), fullTracks)
            .copy(playCount = agg.playsAll.toLong())
        out.add(t)
    }
    out.sortWith(
        compareByDescending<Track> { it.playCount ?: 0L }
            .thenBy { it.title.lowercase(Locale.ROOT) },
    )
    return sfCleanAndReconcile(out)
}

fun forgottenGems(
    favorites: List<Track>,
    playCounts: Map<String, PlayCountEntry>,
    listens: List<ListenRecord>,
    now: Long,
): List<Track> {
    val cutoff = now - SmartFolders.FORGOTTEN_DAYS * SMART_FOLDER_DAY_MS
    val fold = foldByRecording(listens)
    fun lastLedgerTsFor(t: Track): Long {
        val key = sfTitleKeyOf(t.title)
        val credits = sfCreditSetOf(t)
        val primary = sfPrimaryArtistOf(t)
        for (agg in fold) {
            if (agg.key == key && sfSameCredits(agg.credits, credits, agg.primary, primary)) {
                return agg.lastTs
            }
        }
        return 0L
    }
    val out = mutableListOf<Pair<Track, Long>>()
    for (f in favorites) {
        val lastAt = playCounts[f.id]?.lastAt ?: 0L
        val lastLedger = lastLedgerTsFor(f)
        val lastPlayed = maxOf(lastAt, lastLedger)
        if (lastPlayed <= 0L) continue // no honest play evidence — unexplored, not forgotten
        if (lastPlayed >= cutoff) continue // played recently — not forgotten
        out.add(f to lastPlayed)
    }
    out.sortBy { it.second }
    return sfCleanAndReconcile(out.map { it.first })
}

fun recentlyRescued(recents: List<Track>): List<Track> =
    sfCleanAndReconcile(recents.filter { it.rescued })

/** The facade bundle (TS `buildSmartFolders`). */
fun buildSmartFolders(
    listens: List<ListenRecord>,
    favorites: List<Track>,
    playCounts: Map<String, PlayCountEntry>,
    recents: List<Track>,
    now: Long,
): SmartFoldersResult {
    val fullTracks = recents + playCounts.values.map { it.track } + favorites
    return SmartFoldersResult(
        heavyRotation = heavyRotation(listens, fullTracks, now),
        forgottenGems = forgottenGems(favorites, playCounts, listens, now),
        graveyard = theGraveyard(listens, fullTracks, now),
        recentlyRescued = recentlyRescued(recents),
    )
}
