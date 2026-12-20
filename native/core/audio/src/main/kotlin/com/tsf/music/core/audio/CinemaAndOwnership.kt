package com.tsf.music.core.audio

/**
 * D39/D40/D41 — Cinema flight, track ownership, and instant-tap mini
 * model, verbatim ports of `cinema.ts`, `trackOwnership.ts`, `miniModel.ts`.
 */
data class ArtRect(val x: Double, val y: Double, val width: Double, val height: Double)

data class CinemaFlight(val uri: String, val from: ArtRect, val armedAt: Long)

data class FlightPlan(val dx0: Double, val dy0: Double, val scale0: Double)

enum class FlightAction(val wire: String) {
    START("start"),
    WAIT("wait"),
    SKIP("skip"),
}

object CinemaCore {
    fun planCinemaFlight(from: ArtRect, to: ArtRect): FlightPlan {
        val scale0 = from.width / Math.max(1.0, to.width)
        return FlightPlan(
            dx0 = from.x + from.width / 2.0 - (to.x + to.width / 2.0),
            dy0 = from.y + from.height / 2.0 - (to.y + to.height / 2.0),
            scale0 = scale0,
        )
    }

    fun shouldFly(
        hasFlight: Boolean,
        expired: Boolean,
        reducedMotion: Boolean,
        artworkLoaded: Boolean,
    ): Boolean {
        if (!hasFlight) return false
        if (expired) return false
        if (reducedMotion) return false
        if (!artworkLoaded) return false
        return true
    }

    fun flightStartDecision(
        loaded: Boolean,
        failed: Boolean,
        reducedMotion: Boolean,
        expired: Boolean,
    ): FlightAction {
        if (failed) return FlightAction.SKIP
        if (expired) return FlightAction.SKIP
        if (reducedMotion) return FlightAction.SKIP
        if (!loaded) return FlightAction.WAIT
        return FlightAction.START
    }

    private var armed: CinemaFlight? = null
    private var lastArmAt: Long = 0L

    fun armFlight(uri: String, from: ArtRect, now: Long) {
        if (uri.isEmpty() || from.width <= 0.0 || from.height <= 0.0) return
        if (MiniModelCore.isDoubleTap(now, lastArmAt)) return
        lastArmAt = now
        armed = CinemaFlight(uri = uri, from = from, armedAt = now)
    }

    fun consumeFlight(now: Long): CinemaFlight? {
        val f = armed
        armed = null
        if (f == null) return null
        if (now - f.armedAt > CinemaConfig.ARM_TTL_MS) return null
        return f
    }

    fun resetForTests() {
        armed = null
        lastArmAt = 0L
    }
}

data class MiniDisplay<T>(val shown: T?, val tuning: Boolean)

object OwnershipCore {
    fun providerOwnsTransition(
        appState: String?,
        activeId: String?,
        prevTrackId: String?,
    ): Boolean {
        if (activeId.isNullOrEmpty()) return false
        if (activeId == prevTrackId) return false
        return appState == "active"
    }

    fun serviceOwnsTransition(appState: String?): Boolean = appState != "active"
}

object MiniModelCore {
    const val DOUBLE_TAP_MS: Long = 320L

    fun <T> miniDisplay(active: T?, optimistic: T?): MiniDisplay<T> {
        if (active != null) return MiniDisplay(active, tuning = false)
        if (optimistic != null) return MiniDisplay(optimistic, tuning = true)
        return MiniDisplay(null, tuning = false)
    }

    fun isDoubleTap(now: Long, lastAt: Long, windowMs: Long = DOUBLE_TAP_MS): Boolean {
        if (lastAt <= 0L) return false
        val gap = now - lastAt
        return gap >= 0L && gap <= windowMs
    }
}
