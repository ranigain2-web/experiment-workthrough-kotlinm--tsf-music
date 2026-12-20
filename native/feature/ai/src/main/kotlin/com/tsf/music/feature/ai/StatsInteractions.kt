package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.DecadeRadioResult
import com.tsf.music.core.model.Track
import kotlinx.coroutines.CancellationException

/**
 * F21 Stats interactions — pure orchestration over the caller's stable seams.
 * Every toast reports an honest status or a RESOLVED count from [playQueue],
 * never the candidate count (G3). A cancellation is always rethrown — it is
 * never disguised as an honest failure. There is no shipped fake or backend
 * here: the app supplies the resolver, the decade dial and the playback seam.
 */

/**
 * Resume a remembered session. A null mix means its spine is gone (honest
 * loss); a zero resolved count means playback did not start. Only the rows
 * that actually entered the engine are reported.
 */
suspend fun resumeStatsSession(
    resolve: suspend () -> List<Track>?,
    playQueue: suspend (List<Track>, Int) -> Int,
): String = try {
    val mix = resolve()
    if (mix == null) {
        STATS_SESSION_LOST
    } else {
        val queued = playQueue(mix, 0)
        if (queued <= 0) STATS_SESSION_RESOLVE_FAILED else statsResumeToast(queued)
    }
} catch (e: CancellationException) {
    throw e
} catch (_: Throwable) {
    STATS_RESUME_FAILED
}

/**
 * One radar share handoff; a share-sheet failure resolves `false` like TS
 * `.catch(() => undefined)` and never leaves the caller's busy flag stuck.
 */
suspend fun shareRadarSafely(share: suspend (String) -> Unit, text: String): Boolean = try {
    share(text)
    true
} catch (e: CancellationException) {
    throw e
} catch (_: Throwable) {
    false
}

/**
 * One rewind-card share handoff. TS `shareWrappedNow` resolves an outcome and
 * never rejects, so a closed/unavailable sheet is swallowed here; a
 * cancellation is still rethrown and the caller's `finally` clears its busies.
 */
suspend fun shareRewindSafely(share: suspend (String) -> Unit, text: String): Boolean = try {
    share(text)
    true
} catch (e: CancellationException) {
    throw e
} catch (_: Throwable) {
    false
}

/**
 * Dial a decade through the shipped ladder/facade. The kill switch is checked
 * FRESH at every press (never a mount snapshot); a thin year, a zero resolved
 * count and undated rows are all reported honestly.
 */
suspend fun dialDecadeRadio(
    year: Int,
    isDisabled: suspend () -> Boolean,
    radio: suspend (Int) -> DecadeRadioResult,
    playQueue: suspend (List<Track>, Int) -> Int,
): String = try {
    if (isDisabled()) {
        STATS_BRAIN_OFF
    } else {
        val result = radio(year)
        if (result.tracks.isEmpty()) {
            statsDecadeThinToast(result.ladder.exact)
        } else {
            val queued = playQueue(result.tracks, 0)
            if (queued <= 0) {
                STATS_DECADE_RESOLVE_FAILED
            } else {
                statsDecadeToast(result.ladder, queued, statsUndatedCount(result.tracks), result.thin)
            }
        }
    }
} catch (e: CancellationException) {
    throw e
} catch (_: Throwable) {
    STATS_DECADE_ERROR
}
