package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.GenreExplorer as GenreCfg
import com.tsf.music.core.model.Track
import kotlinx.coroutines.CancellationException
import java.util.Locale

/**
 * F26 Genre Explorer play flow — exact copy + pure orchestration over the
 * app's existing clean-search and queue seams. Nothing here talks to a
 * catalog: the caller injects [GenrePlaySource]. Every toast reports a
 * RESOLVED count (the rows that actually entered the engine), never the
 * candidate count, and a cancellation is always rethrown (G3).
 */

const val GENRE_PLAY_ERROR_TOAST = "THE MAP IS QUIET RIGHT NOW — TRY AGAIN"

fun genrePlayQuery(genre: String): String = "$genre songs"

fun genreNoRowsToast(genre: String): String =
    "NO ${genre.uppercase(Locale.ROOT)} ROWS IN THE CATALOG YET"

fun genreCouldNotStartToast(genre: String): String =
    "COULD NOT START ${genre.uppercase(Locale.ROOT)} — NOTHING RESOLVED"

fun genreQueuedToast(genre: String, queued: Int): String =
    "${genre.uppercase(Locale.ROOT)} · $queued SONGS"

/**
 * Caller-owned clean catalog + playback seams. The shipped library carries no
 * network, no catalog and no test double — the app supplies its already-clean
 * search ladder and queue engine.
 */
interface GenrePlaySource {
    /** Clean search rows for [query], capped at [limit]; empty is honest. */
    suspend fun search(query: String, limit: Int): List<Track>

    /** Queue [rows] and return how many ACTUALLY entered the engine (0 = unresolved). */
    suspend fun playQueue(rows: List<Track>, startIndex: Int): Int
}

/**
 * Resolve one tapped genre through the clean search ladder and queue it.
 * Mirrors `playGenre` in `src/screens/GenreExplorer.tsx`:
 * - no rows → honest empty-catalog toast (never a fabricated queue);
 * - zero resolved rows → unresolved toast (never the candidate count);
 * - queued > 0 → toast with the resolved count;
 * - failures → honest quiet-map toast; `CancellationException` is rethrown.
 */
suspend fun playGenreSelection(genre: String, source: GenrePlaySource): String = try {
    val rows = source.search(genrePlayQuery(genre), GenreCfg.ROWS_PER_GENRE)
    if (rows.isEmpty()) {
        genreNoRowsToast(genre)
    } else {
        val queued = source.playQueue(rows, 0)
        if (queued <= 0) genreCouldNotStartToast(genre) else genreQueuedToast(genre, queued)
    }
} catch (e: CancellationException) {
    throw e
} catch (_: Throwable) {
    GENRE_PLAY_ERROR_TOAST
}
