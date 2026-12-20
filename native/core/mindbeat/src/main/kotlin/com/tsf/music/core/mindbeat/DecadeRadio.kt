package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.SafetyFilter
import com.tsf.music.core.model.Track
import kotlinx.coroutines.CancellationException

/**
 * DECADE RADIO (MAGNUM OPUS · F16) — deterministic search ladder for a year,
 * ported verbatim from `src/ai/decadeRadio.ts` plus `mindbeat.decadeRadio()`.
 */

data class QueryLadder(
    /** The exact-year rung, e.g. "1994 hits". */
    val exact: String,
    /** The decade rung, e.g. "90s hits". */
    val decade: String,
    /** The genre rung, e.g. "90s bollywood". */
    val genre: String,
    /** The decade bucket (1994 → 1990). */
    val decadeStart: Int,
)

data class DecadeRadioResult(
    val tracks: List<Track>,
    val thin: Boolean,
    val ladder: QueryLadder,
)

private fun decadeName(decadeStart: Int): String {
    val d2 = Math.floorDiv(decadeStart % 100, 10)
    return when (d2) {
        0 -> "00s"
        1 -> "10s"
        2 -> "20s"
        9 -> "90s"
        8 -> "80s"
        7 -> "70s"
        6 -> "60s"
        else -> "${decadeStart}s"
    }
}

/** THE LADDER (pure, deterministic): year in → the three search rungs. */
fun decadeQuery(year: Int): QueryLadder {
    val y = maxOf(DecadeRadio.MIN_YEAR, minOf(DecadeRadio.MAX_YEAR, year))
    val decadeStart = Math.floorDiv(y, 10) * 10
    val name = decadeName(decadeStart)
    return QueryLadder(
        exact = "$y hits",
        decade = "$name hits",
        genre = "$name bollywood",
        decadeStart = decadeStart,
    )
}

/**
 * Year filtering (pure): a row WITH a year must sit inside the decade; a
 * row WITHOUT one stays (dropping it would pretend we know something we do
 * not).
 */
fun inDecade(track: Track, decadeStart: Int): Boolean {
    val year = track.year
    if (year == null || year <= 0) return true
    return Math.floorDiv(year, 10) * 10 == decadeStart
}

fun inDecade(year: Int?, decadeStart: Int): Boolean {
    if (year == null || year <= 0) return true
    return Math.floorDiv(year, 10) * 10 == decadeStart
}

/**
 * Facade pipeline: walks the rungs through [SurfaceCtx.api], reconciles +
 * cleans at the merge point, filters rows by their own year metadata where
 * present, and reports thin years honestly. Kill switch → silent empty.
 */
suspend fun buildDecadeRadio(
    ctx: SurfaceCtx,
    year: Int,
    count: Int = DecadeRadio.DEFAULT_COUNT,
): DecadeRadioResult {
    val ladder = decadeQuery(year)
    if (ctx.disabled) return DecadeRadioResult(emptyList(), thin = true, ladder = ladder)
    val seen = HashSet<String>()
    val out = mutableListOf<Track>()
    for (rung in listOf(ladder.exact, ladder.decade, ladder.genre)) {
        if (out.size >= count) break
        val rows = try {
            ctx.api.search(rung, DecadeRadio.ROWS_PER_RUNG)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }
        val clean = SafetyFilter.filterClean(reconcileSoundAlikeRecordings(rows))
        for (track in clean) {
            if (out.size >= count) break
            if (!seen.add(track.id)) continue
            if (!inDecade(track, ladder.decadeStart)) continue
            out.add(track.copy(isRecommended = true))
        }
    }
    return DecadeRadioResult(
        tracks = out,
        thin = out.size < DecadeRadio.THIN_COUNT,
        ladder = ladder,
    )
}
