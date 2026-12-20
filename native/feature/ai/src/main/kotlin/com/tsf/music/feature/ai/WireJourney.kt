package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.Concert
import com.tsf.music.core.mindbeat.MoodJourney
import com.tsf.music.core.mindbeat.MoodJourneyResult
import com.tsf.music.core.mindbeat.MoodPoint
import com.tsf.music.core.model.Track
import kotlinx.coroutines.CancellationException
import java.util.Locale
import kotlin.math.roundToInt

/**
 * F23 Wire extras — verbatim copy + pure orchestration seams for the
 * concert-import card and the canned mood-journey rows. Every toast reports a
 * RESOLVED count from the caller's playback seam; failures are honest copy,
 * never fabricated tracks (G3).
 */

const val WIRE_CONCERT_TITLE = "JOIN A CONCERT"
const val WIRE_CONCERT_PLACEHOLDER = "PASTE THE CONCERT CODE…"
const val WIRE_CONCERT_IDLE = "JOIN THE ROOM"
const val WIRE_CONCERT_BUSY = "READING THE ROOM…"
const val WIRE_CONCERT_BAD_CODE = "THAT CODE DID NOT PARSE — ASK FOR A FRESH ONE"
const val WIRE_CONCERT_UNRESOLVED = "THE ROOM DID NOT RESOLVE — ASK FOR A FRESH CODE"

val WIRE_CONCERT_FOOTER: String =
    "NO SERVER — THE CODE IS THE ROOM · EACH PHONE STARTS ON ITS OWN CLOCK (±${Concert.CLOCK_DRIFT_MS}MS IS REAL)"

const val WIRE_JOURNEY_TITLE = "MOOD JOURNEY"
val WIRE_JOURNEY_SUB: String =
    "A BOUNDED DRIFT · ±${(MoodJourney.MAX_STEP * 100.0).roundToInt()}% A SONG"
const val WIRE_JOURNEY_BUSY = "PLOTTING THE DRIFT…"
const val WIRE_JOURNEY_OFF = "THE BRAIN IS SWITCHED OFF — JOURNEYS NEED IT ON"
const val WIRE_JOURNEY_UNFILLED = "THE CATALOG CANNOT FILL THIS JOURNEY YET"
const val WIRE_JOURNEY_UNRESOLVED = "COULD NOT START PLAYBACK — THE JOURNEY DID NOT RESOLVE"
const val WIRE_JOURNEY_FELL_THROUGH = "THE JOURNEY FELL THROUGH — TRY AGAIN"
const val WIRE_JOURNEY_FOOTER = "A SLOT THE CATALOG CANNOT FILL IS SKIPPED — NEVER FAKE-FILLED"

fun concertLateToast(queued: Int): String =
    "JOINED IN PROGRESS · $queued SONGS — THEY ARE AHEAD OF YOU"

fun concertQueuedToast(queued: Int): String =
    "CONCERT QUEUED · $queued SONGS · CLOCKS MAY DRIFT ±${Concert.CLOCK_DRIFT_MS}MS"

fun concertScheduledToast(delayMs: Long): String {
    val seconds = (delayMs + 999L) / 1000L
    return "THE ROOM STARTS IN ${seconds}S — KEEP THE APP OPEN"
}

fun wireJourneyDoneToast(queued: Int, skippedSlots: Int): String {
    val tail = if (skippedSlots > 0) "$skippedSlots SLOTS SKIPPED HONESTLY" else "ALL SLOTS FILLED"
    return "JOURNEY · $queued SONGS · $tail"
}

/** `journey-anxious` / `journey-flat` — the first word of the canned label. */
fun wireJourneyTag(label: String): String {
    val first = label.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
    return "journey-" + first.lowercase(Locale.ROOT)
}

/** `plan.delayMs > CONCERT.joinScheduleThresholdMs` — exactly on the bound joins now. */
fun concertNeedsSchedule(plan: ConcertStartPlan): Boolean =
    plan.delayMs > Concert.JOIN_SCHEDULE_THRESHOLD_MS

sealed interface ConcertJoinDecision {
    data object Invalid : ConcertJoinDecision

    data class Ready(
        val payload: ConcertPayload,
        val rows: List<Track>,
        val plan: ConcertStartPlan,
    ) : ConcertJoinDecision
}

/** Decode the pasted code, map rows explicitly, and compute the honest start plan. */
fun prepareConcertJoin(code: String, now: Long): ConcertJoinDecision {
    val payload = decodeConcert(code) ?: return ConcertJoinDecision.Invalid
    val rows = payload.tracks.map(::concertRowToTrack)
    return ConcertJoinDecision.Ready(
        payload = payload,
        rows = rows,
        plan = concertStartPlan(payload, now),
    )
}

/**
 * Starts (or finishes the scheduled start of) the room through the caller's
 * `playQueue(rows, startIndex)` seam and returns the honest toast: only the
 * count that ACTUALLY made it into the engine, or the unresolved copy on 0.
 */
suspend fun startConcertRoom(
    rows: List<Track>,
    late: Boolean,
    playQueue: suspend (List<Track>, Int) -> Int,
): String {
    val queued = try {
        playQueue(rows, 0)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        0
    }
    return when {
        queued <= 0 -> WIRE_CONCERT_UNRESOLVED
        late -> concertLateToast(queued)
        else -> concertQueuedToast(queued)
    }
}

/**
 * Runs one canned mood journey: the kill switch is awaited FRESH on every
 * press (never a mount-time snapshot), the journey loader is a caller seam,
 * and the completion toast reports the RESOLVED count plus honest skips.
 */
suspend fun runMoodJourney(
    from: MoodPoint,
    to: MoodPoint,
    isDisabled: suspend () -> Boolean,
    loadJourney: suspend (MoodPoint, MoodPoint) -> MoodJourneyResult,
    playQueue: suspend (List<Track>, Int) -> Int,
): String {
    return try {
        if (isDisabled()) {
            WIRE_JOURNEY_OFF
        } else {
            val result = loadJourney(from, to)
            if (result.tracks.isEmpty()) {
                WIRE_JOURNEY_UNFILLED
            } else {
                val queued = playQueue(result.tracks, 0)
                if (queued <= 0) {
                    WIRE_JOURNEY_UNRESOLVED
                } else {
                    wireJourneyDoneToast(queued, result.skippedSlots.size)
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        WIRE_JOURNEY_FELL_THROUGH
    }
}
