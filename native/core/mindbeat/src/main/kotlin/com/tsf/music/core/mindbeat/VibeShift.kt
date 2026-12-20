package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.ReasonCode
import com.tsf.music.core.model.Track
import kotlinx.coroutines.CancellationException
import java.util.Locale

/**
 * VIBE SHIFT (Task 28 · the felt-intelligence surface), ported verbatim
 * from `mindbeat.vibeShift()` in `src/ai/mindbeat.ts`.
 *
 * Affinity pool → seed-artist deep cuts (flagged + explained) → sound-alike
 * from seed. Empty array = not enough evidence yet.
 */

private fun primaryArtistOf(artist: String): String =
    artist.split(Regex(",|&"))[0].trim()

private fun vibeShiftReason(track: Track, detail: String?): Track = track.copy(
    isRecommended = true,
    reasonCode = ReasonCode.SOUND_ALIKE.wire,
    reason = reasonLine(ReasonCode.SOUND_ALIKE, detail?.takeIf { it.isNotBlank() }),
)

suspend fun vibeShift(
    api: CatalogApi,
    profile: TasteProfile,
    session: SessionState?,
    seed: Track?,
    excludeIds: Set<String>,
    now: Long,
    disabled: Boolean,
    soundAlike: (suspend (Track, Int) -> List<Track>)? = null,
): List<Track> {
    if (disabled) return emptyList()
    val energy = session?.let { sessionEnergyOf(it) } ?: 0.5
    val up = energy < 0.5
    val lo: Double
    val hi: Double
    if (up) {
        lo = 0.6
        hi = 0.98
    } else {
        lo = 0.08
        hi = 0.45
    }

    val artists = mutableListOf<String>()
    fun pushArtist(a: String?) {
        val name = primaryArtistOf(a ?: "")
        if (name.isNotEmpty() && artists.none { it.equals(name, ignoreCase = true) }) artists.add(name)
    }
    pushArtist(seed?.artist)
    for (entry in topArtists(profile, now, 4)) pushArtist(entry.artist)
    val seedArtist = seed?.let { primaryArtistOf(it.artist) }.orEmpty()

    val out = mutableListOf<Track>()
    for (a in artists) {
        if (out.size >= 3) break
        val rows = try {
            api.artistTracks(a, 14)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            emptyList()
        }
        for (t in rows) {
            if (out.size >= 3) break
            if (excludeIds.contains(t.id) || out.any { it.id == t.id }) continue
            val f = estimateFeatures(artist = t.artist, title = t.title, album = t.album)
            if (f.energy < lo || f.energy > hi) continue
            out.add(vibeShiftReason(t, seedArtist.ifEmpty { primaryArtistOf(t.artist) }))
        }
    }

    // Fallback ladder: affinity pool too narrow → seed-artist deep cuts,
    // still flagged + explained (never silent-empty when the catalog has rows).
    if (out.isEmpty() && seed != null) {
        val rows = try {
            api.artistTracks(seedArtist, 6)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            emptyList()
        }
        for (t in rows) {
            if (excludeIds.contains(t.id) || out.any { it.id == t.id }) continue
            out.add(vibeShiftReason(t, seedArtist.ifEmpty { primaryArtistOf(t.artist) }))
            if (out.size >= 3) break
        }
    }

    // New BOTTOM rung: sound-alike from the seed. Decorate rows exactly like
    // `buildSoundAlike` / TS `mindbeat.soundAlike()` even when the injected
    // callback returns raw catalog rows.
    if (out.isEmpty() && seed != null && soundAlike != null) {
        val rows = try {
            soundAlike(seed, 3)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            emptyList()
        }
        for (t in rows) {
            if (excludeIds.contains(t.id) || out.any { it.id == t.id }) continue
            out.add(vibeShiftReason(t, seedArtist.ifEmpty { primaryArtistOf(t.artist) }))
            if (out.size >= 3) break
        }
    }
    return out
}
