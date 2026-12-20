package com.tsf.music.feature.core.player

/**
 * PULSE motion literals locked by F4: transform-only pressables, sheet
 * springs, ticker linear scroll, equalizer bars, MINDBEAT 5×540ms stages.
 * No blur views anywhere (potato-phone rule).
 */
object PulseMotionSpec {
    const val PRESS_SCALE = 0.965f
    const val PRESS_SCALE_MS = 110
    const val PRESS_SPRING_SPEED = 22f
    const val PRESS_SPRING_BOUNCINESS = 6f
    const val BRUTAL_PRESS_OFFSET_DP = 2
    const val BRUTAL_PRESS_IN_MS = 100
    const val BRUTAL_PRESS_OUT_MS = 120
    const val SHEET_MIN_MS = 400
    const val SHEET_MAX_MS = 500
    const val SHEET_EASING = "cubic-bezier(.3,.9,.3,1)"
    const val TICKER_DURATION_MS = 26_000
    const val TICKER_EASING = "linear"
    const val EQ_BAR_MS = 900
    const val EQ_BARS = 3
    const val MINDBEAT_STAGES = 5
    const val MINDBEAT_STAGE_MS = 540
    const val MINDBEAT_TOTAL_MS = 2700
    const val ALLOWS_BLUR = false

    fun sheetDurationMs(open: Boolean): Int = if (open) SHEET_MAX_MS else SHEET_MIN_MS
}
