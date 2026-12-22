package com.tsf.music.feature.core.share

import com.tsf.music.core.model.Track
import kotlinx.coroutines.CancellationException

/**
 * The snapshot of the off-screen card passed to the native capture seam.
 * Mirrors the props rendered by `src/share/ShareCard.tsx`.
 */
data class PulseShareCardData(
    val title: String,
    val artist: String,
    val artwork: String,
    val lyricLine: String? = null,
)

/**
 * Native share-sheet request for a captured card PNG (TS captureRef
 * contract: 1080×1080 PNG, file name `tsf-share-card`, sheet titled
 * `TSF MUSIC`).
 */
data class PulseImageShareRequest(
    val uri: String,
    val mimeType: String = ShareCardSpec.SHARE_MIME,
    val dialogTitle: String = ShareCardSpec.SHARE_DIALOG_TITLE,
)

enum class PulseImageShareResult { SHARED, UNAVAILABLE, CANCELLED }

enum class PulseShareOutcome { CARD, TEXT, CANCEL }

/**
 * Platform seam for the capture → share-sheet handoff (view-shot +
 * expo-sharing on TS). The app layer owns the real Android implementation;
 * the feature package only orchestrates the documented contract.
 */
interface PulseShareHost {
    val platform: PulseSharePlatform get() = PulseSharePlatform.NATIVE
    /** Captures the off-screen card into a PNG URI; null means capture failed. */
    suspend fun captureCard(card: PulseShareCardData): String?
    /** Opens the native share sheet with the PNG. */
    suspend fun shareImage(request: PulseImageShareRequest): PulseImageShareResult
    /** Opens the platform text share; false means no share sheet was shown. */
    suspend fun shareText(text: String): Boolean

    /**
     * Opens the platform text share with an explicit title/subject (TS
     * `Share.share({ message, title })`, e.g. "My Taste DNA · TSF Music").
     * Hosts that only implement [shareText] still receive the full payload.
     */
    suspend fun shareText(text: String, title: String): Boolean = shareText(text)
}

/**
 * Capture + handoff orchestrator for the now-playing share card, mirroring
 * `shareNowPlaying` in `src/share/share.ts`.
 *
 * Contract:
 *   native  → wait for artwork settle → capture card → native share sheet.
 *             ANY capture-layer failure falls back to the v4.0.5 text share.
 *   web     → deterministic text share, never captures.
 *   cancel  → if a sheet was already shown, NEVER stack a text sheet.
 *   cancellation propagates from every suspend stage.
 */
suspend fun shareNowPlaying(
    active: Track?,
    lyricLine: String?,
    host: PulseShareHost,
    waitArtwork: (suspend () -> Boolean)? = null,
): PulseShareOutcome {
    suspend fun textFallback(): PulseShareOutcome {
        if (active == null) return PulseShareOutcome.CANCEL
        return try {
            if (host.shareText(ShareCardSpec.shareText(active.title, active.artist))) {
                PulseShareOutcome.TEXT
            } else {
                PulseShareOutcome.CANCEL
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            PulseShareOutcome.CANCEL
        }
    }

    if (ShareCardSpec.shareMode(host.platform) == PulseShareMode.TEXT) {
        return textFallback()
    }
    if (active == null) return textFallback()
    if (waitArtwork != null) {
        val artOk = waitArtwork()
        if (!artOk) return textFallback()
    }

    val uri = try {
        host.captureCard(
            PulseShareCardData(
                title = active.title,
                artist = active.artist,
                artwork = active.artwork,
                lyricLine = lyricLine,
            ),
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        // failed BEFORE any sheet was shown → the honest fallback path
        return textFallback()
    }
    if (uri.isNullOrBlank()) return textFallback()

    return try {
        when (host.shareImage(PulseImageShareRequest(uri))) {
            PulseImageShareResult.UNAVAILABLE -> textFallback()
            PulseImageShareResult.CANCELLED -> PulseShareOutcome.CANCEL
            PulseImageShareResult.SHARED -> PulseShareOutcome.CARD
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        // The sheet was already up — a dismissal, not a failure. Report the
        // truth and NEVER stack the text sheet under it.
        PulseShareOutcome.CANCEL
    }
}
