package com.tsf.music.core.audio

import kotlin.math.floor

/**
 * D42 — Haptic choreography pure spec, verbatim port of
 * `src/player/haptics.ts` + the genre-aware wave B B2 table.
 */
enum class HapticAction { BEAT_TICK, HEART_TAP, CRATE_GENERATE, BOOKMARK_SAVE }

enum class HapticGenreMode(val wire: String) {
    AUTO("auto"),
    UNIFORM("uniform"),
    OFF("off");

    companion object {
        /** Corrupted/unknown mode degrades honestly to AUTO. */
        fun parse(raw: String?): HapticGenreMode =
            entries.firstOrNull { it.wire == raw } ?: AUTO
    }
}

data class HapticTrackInput(
    val tempoClass: AudioTempoClass? = null,
    val genre: String? = null,
)

data class HapticsSettings(
    val reducedHaptics: Boolean = false,
    val lastBeatIndex: Int = -1,
    val genreMode: HapticGenreMode? = null,
)

sealed class HapticSpec {
    data class Impact(val style: String) : HapticSpec()
    data class Notification(val style: String) : HapticSpec()
}

data class HapticDecision(
    val spec: HapticSpec,
    val beatIndex: Int? = null,
)

data class HapticPatternSpec(
    val fireOn: List<Int>,
    val style: String,
    val disabled: Boolean,
)

object HapticsCore {
    private val GENRE_ALIASES: List<Pair<String, String>> = listOf(
        "lofi" to "lofi", "lo-fi" to "lofi", "chillhop" to "lofi", "chill-out" to "lofi", "downtempo" to "lofi",
        "ambient" to "ambient",
        "hip-hop" to "hiphop", "hip hop" to "hiphop", "hiphop" to "hiphop", "rap" to "hiphop",
        "trap" to "hiphop", "drill" to "hiphop",
        "edm" to "edm", "electronic" to "edm", "dance" to "edm", "house" to "edm",
        "techno" to "edm", "trance" to "edm", "dubstep" to "edm",
        "classical" to "classical", "orchestral" to "classical", "symphony" to "classical",
        "jazz" to "jazz",
        "bollywood" to "bollywood",
        "rock" to "rock", "punk" to "rock", "metal" to "rock", "grunge" to "rock",
        "pop" to "pop",
    )

    @Volatile
    private var hydrated: Boolean = false

    fun markHapticsHydrated() {
        hydrated = true
    }

    fun isHapticsHydrated(): Boolean = hydrated

    fun resetHapticsHydrationForTests() {
        hydrated = false
    }

    private fun genreFamily(genre: String?): String? {
        if (genre == null) return null
        val g = genre.lowercase().trim()
        if (g.isEmpty()) return null
        for ((alias, family) in GENRE_ALIASES) {
            if (g == alias) return family
        }
        for ((alias, family) in GENRE_ALIASES) {
            if (g.contains(alias)) return family
        }
        return null
    }

    fun hapticPattern(genre: String?, tempoClass: AudioTempoClass): HapticPatternSpec {
        val uniform = HapticPatternSpec(
            fireOn = listOf(0, 1, 2, 3),
            style = HapticsConfig.BEAT_STYLE[tempoClass.wire] ?: "light",
            disabled = false,
        )
        return when (genreFamily(genre)) {
            "edm", "hiphop" -> HapticPatternSpec(listOf(0), "heavy", false)
            "classical", "jazz" -> HapticPatternSpec(listOf(0, 1, 2, 3), "soft", false)
            "bollywood" -> HapticPatternSpec(listOf(0, 2), "medium", false)
            "lofi", "ambient" -> HapticPatternSpec(emptyList(), "soft", true)
            "rock", "pop" -> HapticPatternSpec(listOf(0, 1, 2, 3), "medium", false)
            else -> uniform
        }
    }

    fun hapticEvent(
        action: HapticAction,
        track: HapticTrackInput,
        elapsedMs: Double,
        settings: HapticsSettings,
    ): HapticDecision? {
        if (!hydrated) return null
        if (settings.reducedHaptics) return null
        return when (action) {
            HapticAction.BEAT_TICK -> {
                val mode = settings.genreMode ?: HapticGenreMode.AUTO
                if (mode == HapticGenreMode.OFF) return null
                val cls = track.tempoClass ?: AudioTempoClass.MID
                val interval = HapticsConfig.BEAT_INTERVAL_MS[cls.wire] ?: 667.0
                if (!(elapsedMs >= interval)) return null
                val beatIndex = floor(elapsedMs / interval).toInt()
                if (beatIndex <= settings.lastBeatIndex) return null
                if (mode == HapticGenreMode.AUTO) {
                    val pattern = hapticPattern(track.genre, cls)
                    if (pattern.disabled || pattern.fireOn.isEmpty()) return null
                    if (beatIndex % 4 !in pattern.fireOn) return null
                    return HapticDecision(HapticSpec.Impact(pattern.style), beatIndex)
                }
                val style = HapticsConfig.BEAT_STYLE[cls.wire] ?: "light"
                HapticDecision(HapticSpec.Impact(style), beatIndex)
            }
            HapticAction.HEART_TAP -> HapticDecision(HapticSpec.Impact("medium"))
            HapticAction.CRATE_GENERATE -> HapticDecision(HapticSpec.Notification("success"))
            HapticAction.BOOKMARK_SAVE -> HapticDecision(HapticSpec.Notification("success"))
        }
    }
}
