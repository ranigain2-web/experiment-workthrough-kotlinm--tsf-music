package com.tsf.music.feature.core.player

/** Session sleep timer state — port of `sleepTimer.ts`. */
data class SleepTimerState(
    val endAt: Long? = null,
    val minutes: Int? = null,
)

object SleepTimerSpec {
    const val FADE_MS = 8000.0
    val CHOICES_MINUTES = listOf(15, 30, 45, 60)
}

/** Linear fade factor over the final 8 seconds: clamp(remaining / 8000). */
fun sleepFadeFactor(remainingMs: Double): Double {
    if (!(SleepTimerSpec.FADE_MS > 0.0)) return 1.0
    if (remainingMs >= SleepTimerSpec.FADE_MS) return 1.0
    if (remainingMs <= 0.0) return 0.0
    return maxOf(0.0, minOf(1.0, remainingMs / SleepTimerSpec.FADE_MS))
}

class SleepTimerEngine(
    private val now: () -> Long = { System.currentTimeMillis() },
    private val onFire: suspend () -> Unit = {},
) {
    var state: SleepTimerState = SleepTimerState()
        private set

    fun arm(minutes: Int) {
        state = SleepTimerState(
            endAt = now() + minutes * 60_000L,
            minutes = minutes,
        )
    }

    fun cancel() {
        state = SleepTimerState()
    }

    fun fadeFactor(): Double {
        val end = state.endAt ?: return 1.0
        return sleepFadeFactor((end - now()).toDouble())
    }

    /** Advance the timer; returns true when it fired (pauses playback). */
    suspend fun tick(): Boolean {
        val end = state.endAt ?: return false
        if (now() >= end) {
            state = SleepTimerState()
            onFire()
            return true
        }
        return false
    }
}

enum class FocusPhase { FOCUS, BREAK }

data class FocusState(
    val endAt: Long? = null,
    val minutes: Int? = null,
    val phase: FocusPhase? = null,
    val fading: Boolean = false,
)

object FocusModeSpec {
    val CHOICES_MINUTES = listOf(15, 25, 45)
    const val DEFAULT_MINUTES = 25
    const val FADE_MS = 8000.0
    const val BREAK_MINUTES = 5
    const val MAX_ENERGY = 0.45
    const val PICKS_COUNT = 12
}

class FocusEngine(
    private val now: () -> Long = { System.currentTimeMillis() },
    private val onPause: suspend () -> Unit = {},
    private val onFade: (Double) -> Unit = {},
    private val onFadeCleared: () -> Unit = {},
) {
    var state: FocusState = FocusState()
        private set

    /** Single-owner guard: a tick racing skipPhase must not double-fire the phase end. */
    private var finishing = false

    fun arm(minutes: Int) {
        onFadeCleared()
        state = FocusState(
            endAt = focusEndAt(minutes, now()),
            minutes = maxOf(1, minutes),
            phase = FocusPhase.FOCUS,
            fading = false,
        )
    }

    fun cancel() {
        onFadeCleared()
        state = FocusState()
    }

    suspend fun skipPhase() {
        if (state.phase == null) return
        finishPhase()
    }

    suspend fun tick() {
        val s = state
        val end = s.endAt ?: return
        val remaining = (end - now()).toDouble()
        if (remaining <= 0.0) {
            finishPhase()
            return
        }
        if (s.phase == FocusPhase.FOCUS && remaining <= FocusModeSpec.FADE_MS) {
            state = s.copy(fading = true)
            onFade(focusFadeFactor(remaining))
        }
    }

    private suspend fun finishPhase() {
        if (finishing) return // a tick racing skipPhase must not double-fire
        finishing = true
        try {
            val s = state
            onFadeCleared()
            if (s.phase == FocusPhase.FOCUS) {
                onPause()
                state = FocusState(
                    endAt = focusEndAt(FocusModeSpec.BREAK_MINUTES, now()),
                    minutes = FocusModeSpec.BREAK_MINUTES,
                    phase = FocusPhase.BREAK,
                    fading = false,
                )
            } else {
                state = FocusState()
            }
        } finally {
            finishing = false
        }
    }

    fun fadeFactor(): Double {
        val s = state
        if (s.phase != FocusPhase.FOCUS) return 1.0
        val end = s.endAt ?: return 1.0
        return focusFadeFactor((end - now()).toDouble())
    }
}
