package com.tsf.music

import android.os.SystemClock
import android.util.Log

/**
 * F32 — `[TSF-PERF]` lab markers. The exact line format is consumed by
 * `scripts/e2e/parse_perf.py` (`[TSF-PERF] t=<elapsedRealtime ms>
 * event=<name>` with an optional ` detail=<text>`), and `t` uses the same
 * monotonic clock as logcat/am-start so request → audio pairs measure real
 * latency rather than wall-clock skew.
 */
object PerfMark {
    fun format(elapsedMs: Long, name: String, detail: String? = null): String =
        if (detail == null) {
            "[TSF-PERF] t=$elapsedMs event=$name"
        } else {
            "[TSF-PERF] t=$elapsedMs event=$name detail=$detail"
        }

    fun event(name: String, detail: String? = null) {
        Log.i("TSF-PERF", format(SystemClock.elapsedRealtime(), name, detail))
    }
}
