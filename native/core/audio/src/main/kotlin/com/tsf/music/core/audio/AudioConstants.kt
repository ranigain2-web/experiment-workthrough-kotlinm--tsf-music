package com.tsf.music.core.audio

import kotlin.math.pow

/**
 * Wave 5 player/audio tuning literals — verbatim port of the player-owned
 * sections of `src/ai/core/constants.ts` (v5.3.0). House law ④: every magic
 * number lives here, not beside the algorithm. Values intentionally mirror
 * `com.tsf.music.core.mindbeat` constants where both modules observe them.
 */
object SmartVolume {
    const val HIGH_ENERGY: Double = 0.85
    const val LOW_ENERGY: Double = 0.3
    const val HIGH_FLOOR: Double = 0.82
    const val LOW_LIFT: Double = 1.05
    const val MIN: Double = 0.8
    const val MAX: Double = 1.05
    const val DEFAULT_ON: Boolean = true
}

object ReplayGain {
    const val TARGET_LUFS: Double = -14.0
    const val MAX_BOOST_DB: Double = 6.0
    const val MAX_CUT_DB: Double = 6.0

    /** `Math.pow(10, -6 / 20)` literal from the TS source. */
    val MIN_FACTOR: Double = 10.0.pow(-6.0 / 20.0)
    val MAX_FACTOR: Double = 10.0.pow(6.0 / 20.0)
}

object Crossfade {
    const val MAX_SECONDS: Int = 12
    val CHOICES_SECONDS: List<Int> = listOf(0, 2, 4, 6, 8, 12)
    const val DEFAULT_SECONDS: Int = 0
    const val BACK_JUMP_TOLERANCE_SEC: Double = 0.25
    const val CURVE: String = "cosine"
}

object PlaybackRate {
    val ALLOWED: List<Double> = listOf(0.75, 1.0, 1.25, 1.5, 2.0)
    const val DEFAULT_RATE: Double = 1.0
}

val VOLUME_FADE_PRECEDENCE: List<String> = listOf("sleep", "focus", "crossfade")

object VisualizerConfig {
    const val BAR_COUNT: Int = 24
    const val MIN_AMPLITUDE: Double = 14.0
    const val MAX_AMPLITUDE: Double = 46.0
    const val MIN_SPEED: Double = 0.8
    const val MAX_SPEED: Double = 1.6
    const val TEMPO_FAST_BONUS: Double = 0.15
    const val WASH_AMPLITUDE: Double = 6.0
    const val WASH_SPEED: Double = 0.6
    const val MIN_BAR_SCALE: Double = 0.35
    const val WAVE_PERIOD_MS: Double = 4000.0
    const val BREATH_DEPTH: Double = 0.2
    const val LOOP_BASE_MS: Double = 1100.0
    const val SPEED_FLOOR: Double = 0.1
    const val UP_STROKE_SHARE: Double = 0.42
}

object HapticsConfig {
    val BEAT_INTERVAL_MS: Map<String, Double> = mapOf("slow" to 857.0, "mid" to 667.0, "fast" to 500.0)
    val BEAT_STYLE: Map<String, String> = mapOf("slow" to "soft", "mid" to "light", "fast" to "light")
    const val FLOOR_INTERVAL_MS: Double = 500.0
}

object QueueVibeConfig {
    const val MISSING_ENERGY: Double = 0.5
    const val MIN_TRACKS: Int = 4
}

const val CADENCE_AI_MAX_ENERGY_STEP: Double = 0.25

object KaraokeConfig {
    const val TAIL_MS: Double = 6000.0
    const val ACTIVE_WORD_FONT_SIZE: Double = 28.0
    const val SUNG_DIM: Double = 0.75
    const val UPCOMING_LIFT: Double = 0.12
}

object KineticConfig {
    const val ACTIVE_FONT_SIZE: Double = 24.0
    const val INACTIVE_FONT_SIZE: Double = 14.0
    const val LINE_HEIGHT: Double = 40.0
    const val INACTIVE_OPACITY: Double = 0.38
}

object AudioTuning {
    const val YT_WORKER_CONCURRENCY: Int = 4
    const val YT_RETRY_WAIT_MS: Long = 1200L
    const val OPTIMISTIC_PLANT_TTL_MS: Long = 8000L
    const val PREV_SEEK_THRESHOLD_SEC: Double = 3.0
    const val HISTORY_LISTEN_RATIO_CAP: Int = 400
    const val RADIO_COUNT: Int = 10
    const val VIBE_CADENCE_BOUND: Double = 0.25
    const val HEART_GRADE: Double = 4.0
    const val PLAYBACK_TICK_MS: Long = 1000L
    const val HEARTBEAT_INTERVAL_MS: Long = 10_000L
}

object FocusConfig {
    val CHOICES_MINUTES: List<Int> = listOf(15, 25, 45)
    const val DEFAULT_MINUTES: Int = 25
    const val FADE_MS: Long = 8000L
    const val BREAK_MINUTES: Int = 5
    const val MAX_ENERGY: Double = 0.45
    const val PICKS_COUNT: Int = 12
}

object PrewarmConfig {
    const val AHEAD: Int = 2
    const val CAP: Int = 5
    const val TTL_MS: Long = 30_000L
    const val RANGE_BYTES: Int = 65_536
    const val RANGE_TTL_MS: Long = 30_000L
    const val RANGE_CAP: Int = 8
    const val MIN_SAVED_MS: Long = 500L
}

object ImagePrewarmConfig {
    const val AHEAD: Int = 5
    const val CAP: Int = 60
    const val TTL_MS: Long = 600_000L
    const val NET_REFRESH_MS: Long = 30_000L
}

object CinemaConfig {
    const val DURATION_MS: Long = 340L
    const val ARM_TTL_MS: Long = 600L
    const val CONSUME_RETRY_MS: Long = 150L
    const val LOAD_WAIT_MS: Long = 800L
    const val DOUBLE_TAP_WINDOW_MS: Long = 320L
}

object QueuePersistConfig {
    const val KEY: String = "tsf.queue.v1"
    const val MAX_TRACKS: Int = 50
    const val TTL_MS: Long = 24L * 60L * 60L * 1000L
    const val DEBOUNCE_MS: Long = 500L
    const val ACTIVE_BACKFILL: Int = 10
}

object SessionMemoryConfig {
    const val MAX_SNAPSHOTS: Int = 3
    const val MIN_TRACKS: Int = 3
    const val MAX_SEED_TRACKS: Int = 25
    const val FRESH_SHARE: Double = 0.3
    const val RESUME_COUNT: Int = 12
    const val ROWS_PER_ARTIST: Int = 12
}

/** D1 capability contract: full remote set + compact notification set. */
object PlayerCapabilities {
    val FULL: List<String> = listOf(
        "Play", "Pause", "SkipToNext", "SkipToPrevious", "SeekTo",
    )
    val COMPACT: List<String> = listOf("Play", "Pause", "SkipToNext")
}
