package com.tsf.music.feature.core.contracts

import com.tsf.music.core.model.Track
import com.tsf.music.core.network.recordingKey

/**
 * Local metadata correction (port of `MetaOverride` in
 * `src/storage/metaOverrides.ts`). Only the four display fields are ever
 * carried — a stream URL is unrepresentable by design.
 */
data class PulseMetaOverride(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val artwork: String? = null,
) {
    /** TS `sanitizeFields`: trim, drop blanks, keep exactly the whitelist. */
    fun sanitized(): PulseMetaOverride = PulseMetaOverride(
        title = title?.trim()?.takeIf { it.isNotEmpty() },
        artist = artist?.trim()?.takeIf { it.isNotEmpty() },
        album = album?.trim()?.takeIf { it.isNotEmpty() },
        artwork = artwork?.trim()?.takeIf { it.isNotEmpty() },
    )

    /** TS `allEmpty`: nothing whitelisted means restore/no-op, never a save. */
    fun isBlank(): Boolean = sanitized().let {
        it.title == null && it.artist == null && it.album == null && it.artwork == null
    }

    /**
     * Pure display resolver (TS `applyMetaOverride`): the provider row is
     * never mutated; only the corrected display fields are replaced.
     */
    fun apply(track: Track): Track {
        val clean = sanitized()
        return track.copy(
            title = clean.title ?: track.title,
            artist = clean.artist ?: track.artist,
            album = clean.album ?: track.album,
            artwork = clean.artwork ?: track.artwork,
        )
    }
}

/**
 * Render-boundary display lens (TS `applyMetaOverride(track, getMetaOverridesSync())`):
 * resolves by provider recording identity and returns the SAME track when no
 * override exists, so playback/ledger identity stays provider-native.
 */
fun applyMetaOverride(track: Track, overrides: Map<String, PulseMetaOverride>): Track {
    if (overrides.isEmpty()) return track
    val override = overrides[recordingKey(track)] ?: return track
    return override.apply(track)
}

/** TS `addTrackToPlaylist` returns false for an existing row, true when added. */
enum class PulsePlaylistAddResult { ADDED, ALREADY_PRESENT, FAILED }

/** Honest radio resolution, mirroring `startRadio` in PlayerScreen.tsx. */
sealed interface PulseRadioOutcome {
    data class Queued(val count: Int) : PulseRadioOutcome
    data object NoSongs : PulseRadioOutcome
    data object Failed : PulseRadioOutcome
}

/**
 * A screen-specific row injected at the top of the TrackMenu (TS
 * `extraActions`), e.g. "Go to song radio" / "Share" on the Player.
 */
data class PulseTrackMenuExtraAction(
    val icon: String,
    val label: String,
    val onPress: () -> Unit,
)
