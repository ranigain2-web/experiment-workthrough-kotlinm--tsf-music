package com.tsf.music.core.audio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * D35/D36/D37 — session timers and playback rate cores. Verbatim port of
 * `src/player/sleepTimer.ts`, `focus.ts`, and `playbackRate.ts`.
 */

/** Injectable interval scheduler; pure tests drive ticks manually. */
interface IntervalScheduler {
    fun schedule(intervalMs: Long, fn: () -> Unit): Any
    fun cancel(handle: Any)
}

class DefaultIntervalScheduler : IntervalScheduler {
    private val exec = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "tsf-audio-timer").apply { isDaemon = true }
    }
    private val futures = java.util.Collections.synchronizedMap(HashMap<Any, ScheduledFuture<*>>())

    override fun schedule(intervalMs: Long, fn: () -> Unit): Any {
        val id = Any()
        futures[id] = exec.scheduleAtFixedRate(
            {
                try {
                    fn()
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    AudioLog.warn("timer.interval", t)
                }
            },
            intervalMs,
            intervalMs,
            TimeUnit.MILLISECONDS,
        )
        return id
    }

    override fun cancel(handle: Any) {
        futures.remove(handle)?.cancel(false)
    }
}

/**
 * Shared production one-shot timer for the controller's optimistic-plant TTL.
 * Best-effort callbacks report failures through [AudioLog]; cancellation is
 * never swallowed.
 */
object DefaultControllerTimer {
    private val exec = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "tsf-audio-controller-timer").apply { isDaemon = true }
    }
    private val lock = Any()
    private val futures = HashMap<Any, ScheduledFuture<*>>()

    fun setTimer(fn: () -> Unit, delayMs: Long): Any {
        val id = Any()
        synchronized(lock) {
            futures[id] = exec.schedule({
                val future = synchronized(lock) { futures.remove(id) }
                if (future != null) {
                    try {
                        fn()
                    } catch (t: CancellationException) {
                        throw t
                    } catch (t: Throwable) {
                        AudioLog.warn("timer.timeout", t)
                    }
                }
            }, delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        }
        return id
    }

    fun clearTimer(handle: Any) {
        val future = synchronized(lock) { futures.remove(handle) }
        future?.cancel(false)
    }
}

data class SleepTimerState(
    val endAt: Long? = null,
    val minutes: Int? = null,
)

class SleepTimerCore(
    private val now: () -> Long,
    private val onPause: () -> Unit,
    private val scheduler: IntervalScheduler = DefaultIntervalScheduler(),
) {
    private var endAt: Long? = null
    private var minutes: Int? = null
    private var tickHandle: Any? = null
    private val listeners = LinkedHashSet<(SleepTimerState) -> Unit>()

    fun state(): SleepTimerState = SleepTimerState(endAt, minutes)

    private fun notifyListeners() {
        val s = state()
        listeners.forEach { it(s) }
    }

    private fun clearTimers() {
        val h = tickHandle
        if (h != null) {
            scheduler.cancel(h)
            tickHandle = null
        }
    }

    private fun fire() {
        clearTimers()
        try {
            onPause()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("sleepTimer.pause", t)
        } finally {
            // Cancellation must propagate, but the armed latch, fade factor
            // and listeners are always cleared so the timer cannot stay stuck.
            VolumeBus.clearFadeFactor("sleep")
            endAt = null
            minutes = null
            notifyListeners()
        }
    }

    fun arm(mins: Int) {
        clearTimers()
        VolumeBus.clearFadeFactor("sleep")
        minutes = mins
        endAt = now() + mins * 60_000L
        notifyListeners()
        tickHandle = scheduler.schedule(FocusConfig.FADE_MS / 16L) {
            tick()
        }
    }

    /** One engine tick at the current wall clock. */
    fun tick() {
        val ending = endAt
        if (ending == null) {
            clearTimers()
            return
        }
        val remaining = ending - now()
        if (remaining <= 0L) {
            fire()
            return
        }
        if (remaining <= FocusConfig.FADE_MS) {
            VolumeBus.setFadeFactor("sleep", remaining.toDouble() / FocusConfig.FADE_MS)
        }
    }

    fun cancel() {
        clearTimers()
        VolumeBus.clearFadeFactor("sleep")
        endAt = null
        minutes = null
        notifyListeners()
    }

    fun subscribe(fn: (SleepTimerState) -> Unit): () -> Unit {
        listeners.add(fn)
        return { listeners.remove(fn) }
    }

    fun resetForTests() {
        clearTimers()
        VolumeBus.clearFadeFactor("sleep")
        endAt = null
        minutes = null
        listeners.clear()
    }
}

enum class FocusPhase(val wire: String) {
    FOCUS("focus"),
    BREAK("break"),
}

data class FocusState(
    val endAt: Long? = null,
    val minutes: Int? = null,
    val phase: FocusPhase? = null,
    val fading: Boolean = false,
)

class FocusCore(
    private val now: () -> Long,
    private val onPause: suspend () -> Unit,
    private val onPlay: suspend () -> Unit,
    private val onHapticSuccess: suspend () -> Unit,
    private val scheduler: IntervalScheduler = DefaultIntervalScheduler(),
    private val scope: CoroutineScope,
) {
    private var endAt: Long? = null
    private var minutes: Int? = null
    private var phase: FocusPhase? = null
    private var fading: Boolean = false
    private var tickHandle: Any? = null
    private var finishing: Boolean = false
    private val listeners = LinkedHashSet<(FocusState) -> Unit>()

    fun state(): FocusState = FocusState(endAt, minutes, phase, fading)

    private fun notifyListeners() {
        val s = state()
        listeners.forEach { it(s) }
    }

    private fun clearTimers() {
        val h = tickHandle
        if (h != null) {
            scheduler.cancel(h)
            tickHandle = null
        }
    }

    private fun armTicker() {
        clearTimers()
        tickHandle = scheduler.schedule(500L) {
            this@FocusCore.scope.launch {
                try {
                    focusTick(now())
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    AudioLog.warn("focus.tick", t)
                }
            }
        }
    }

    private suspend fun hapticPulse() {
        try {
            onHapticSuccess()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("focus.haptic", t)
        }
    }

    private suspend fun finishPhase() {
        if (finishing) return
        finishing = true
        try {
            clearTimers()
            fading = false
            hapticPulse()
            if (phase == FocusPhase.FOCUS) {
                try {
                    onPause()
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    AudioLog.warn("focus.pause", t)
                }
                VolumeBus.clearFadeFactor("focus")
                phase = FocusPhase.BREAK
                minutes = FocusConfig.BREAK_MINUTES
                endAt = focusEndAt(FocusConfig.BREAK_MINUTES, now())
                notifyListeners()
                armTicker()
            } else {
                VolumeBus.clearFadeFactor("focus")
                phase = null
                minutes = null
                endAt = null
                notifyListeners()
            }
        } finally {
            finishing = false
        }
    }

    suspend fun focusTick(nowMs: Long) {
        val ending = endAt ?: return
        val remaining = ending - nowMs
        if (remaining <= 0L) {
            finishPhase()
            return
        }
        if (phase == FocusPhase.FOCUS && remaining <= FocusConfig.FADE_MS) {
            fading = true
            VolumeBus.setFadeFactor("focus", focusFadeFactor(remaining))
            notifyListeners()
        }
    }

    fun arm(mins: Int, @Suppress("UNUSED_PARAMETER") wasPlaying: Boolean = false) {
        clearTimers()
        VolumeBus.clearFadeFactor("focus")
        phase = FocusPhase.FOCUS
        minutes = Math.max(1, mins)
        endAt = focusEndAt(minutes!!, now())
        fading = false
        notifyListeners()
        armTicker()
    }

    suspend fun cancel(resumePlayback: Boolean = false) {
        clearTimers()
        VolumeBus.clearFadeFactor("focus")
        phase = null
        minutes = null
        endAt = null
        fading = false
        notifyListeners()
        if (resumePlayback) {
            try {
                onPlay()
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                AudioLog.warn("focus.resume", t)
            }
        }
    }

    suspend fun skipPhase() {
        if (phase == null) return
        finishPhase()
    }

    fun ownsFade(): Boolean = phase != null && VolumeBus.ownsFade("focus")

    fun subscribe(fn: (FocusState) -> Unit): () -> Unit {
        listeners.add(fn)
        return { listeners.remove(fn) }
    }

    fun resetForTests() {
        clearTimers()
        VolumeBus.clearFadeFactor("focus")
        phase = null
        minutes = null
        endAt = null
        fading = false
        finishing = false
        listeners.clear()
    }

    companion object {
        fun focusFadeFactor(remainingMs: Long): Double {
            if (!(FocusConfig.FADE_MS > 0L)) return 1.0
            if (remainingMs >= FocusConfig.FADE_MS) return 1.0
            if (remainingMs <= 0L) return 0.0
            return Math.max(0.0, Math.min(1.0, remainingMs.toDouble() / FocusConfig.FADE_MS))
        }

        fun focusEndAt(minutes: Int, now: Long): Long =
            now + Math.max(1, minutes).toLong() * 60_000L
    }
}

/**
 * D37 — playback rate core: nearest allowed snap, persisted key
 * `tsf.playbackRate.v1`, one-shot idempotent boot read, apply to player.
 */
class PlaybackRateCore(
    private val readSetting: () -> Double?,
    private val writeSetting: (Double) -> Unit,
    private val applyToPlayer: (Double) -> Unit,
) {
    private var rate: Double = PlaybackRate.DEFAULT_RATE
    private var booted: Boolean = false
    private val listeners = LinkedHashSet<(Double) -> Unit>()

    fun currentRate(): Double = rate

    fun setPlaybackRate(v: Double) {
        rate = nearestAllowedRate(v)
        try {
            writeSetting(rate)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("playbackRate.persist", t)
        }
        applySafely()
        listeners.forEach { it(rate) }
    }

    private fun applySafely() {
        try {
            applyToPlayer(rate)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("playbackRate.apply", t)
        }
    }

    fun subscribe(fn: (Double) -> Unit): () -> Unit {
        listeners.add(fn)
        return { listeners.remove(fn) }
    }

    fun initPlaybackRate() {
        if (booted) return
        val v = try {
            readSetting()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("playbackRate.read", t)
            null
        }
        if (v != null && v.isFinite()) {
            rate = nearestAllowedRate(v)
            applySafely()
        }
        booted = true
    }

    fun reapplyPlaybackRate() {
        applySafely()
    }

    fun resetForTests() {
        rate = PlaybackRate.DEFAULT_RATE
        booted = false
        listeners.clear()
    }

    companion object {
        const val KEY: String = "tsf.playbackRate.v1"

        fun nearestAllowedRate(v: Any?): Double {
            val n = if (v is Number && v.toDouble().isFinite()) v.toDouble() else PlaybackRate.DEFAULT_RATE
            var best = PlaybackRate.ALLOWED[0]
            var bestDist = Double.POSITIVE_INFINITY
            for (r in PlaybackRate.ALLOWED) {
                val d = Math.abs(r - n)
                if (d < bestDist) {
                    bestDist = d
                    best = r
                }
            }
            return best
        }
    }
}
