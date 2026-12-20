package com.tsf.music.core.audio

import java.util.logging.Level
import java.util.logging.Logger

/**
 * Observable best-effort failure reporting for the audio module. Every
 * non-fatal catch in `:core:audio` routes here with a stable stage label so
 * failures are never silent (test observers can inject a sink).
 */
object AudioLog {
    @Volatile
    var observer: ((stage: String, cause: Throwable) -> Unit)? = null

    private val logger: Logger = Logger.getLogger("com.tsf.music.core.audio")

    fun warn(stage: String, cause: Throwable) {
        observer?.invoke(stage, cause)
            ?: logger.log(Level.FINE, "audio best-effort failure: $stage", cause)
    }

    fun resetForTests() {
        observer = null
    }
}
