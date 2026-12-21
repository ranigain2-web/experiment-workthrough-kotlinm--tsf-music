package com.tsf.music

import com.tsf.music.core.network.NetworkRuntime
import kotlinx.coroutines.CancellationException

/**
 * Cancellation-safe fallback for suspend app wiring calls: real failures
 * degrade to [fallback] and are reported through NetworkRuntime, while
 * coroutine cancellation always propagates (never swallowed into an empty
 * result).
 */
internal suspend fun <T> bestEffortSuspend(
    stage: String,
    fallback: T,
    block: suspend () -> T,
): T = try {
    block()
} catch (c: CancellationException) {
    throw c
} catch (t: Throwable) {
    NetworkRuntime.bestEffortFailure(stage, t)
    fallback
}
