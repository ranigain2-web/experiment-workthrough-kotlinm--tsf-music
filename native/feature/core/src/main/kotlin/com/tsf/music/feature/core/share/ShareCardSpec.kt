package com.tsf.music.feature.core.share

/**
 * Share card — the PURE spec, mirroring `src/share/cardSpec.ts`. Everything
 * judgeable (platform mode, title sizing, lyric sanitizing, text fallback)
 * lives here so it can be locked without a device.
 */
enum class PulseSharePlatform { NATIVE, WEB }

enum class PulseShareMode { CARD, TEXT }

object ShareCardSpec {
    const val CARD_SIZE_DP = 540
    const val BORDER_WIDTH_DP = 3
    const val PADDING_DP = 24
    const val SHADOW_OFFSET_DP = 8
    const val ARTWORK_WAIT_TIMEOUT_MS = 2_000L
    const val ARTWORK_POLL_MS = 120L
    const val CAPTURE_SIZE_PX = 1080
    const val CAPTURE_QUALITY = 1
    const val CAPTURE_FORMAT = "png"
    const val CAPTURE_FILE_NAME = "tsf-share-card"
    const val SHARE_MIME = "image/png"
    const val SHARE_DIALOG_TITLE = "TSF MUSIC"

    /**
     * Native captures the card into a real image and hands it to the
     * share sheet. Web shares text deterministically (foreignObject
     * capture cannot be trusted with remote, CORS-tainting artwork).
     */
    fun shareMode(platform: PulseSharePlatform): PulseShareMode =
        if (platform == PulseSharePlatform.NATIVE) PulseShareMode.CARD else PulseShareMode.TEXT

    /** Archivo Black display size that survives 2 lines for any title length. */
    fun fitTitleSize(title: String?): Int {
        val n = (title ?: "").trim().length
        return when {
            n <= 18 -> 44
            n <= 30 -> 36
            n <= 44 -> 28
            else -> 24
        }
    }

    /**
     * A synced-lyric line safe to print on the card: LRC stamps
     * ([ar:..] [00:12.34]) stripped, whitespace collapsed, lines with no
     * letters (digits/punctuation/instrumental gaps) → null, 96-char hard cap.
     */
    fun sanitizeLyricLine(line: String?): String? {
        if (line.isNullOrEmpty()) return null
        var s = line
            .replace(Regex("\\[[^\\]]*\\]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (s.isEmpty()) return null
        // letters only — Latin, Latin-extended, Devanagari (Hindi lines)
        if (!Regex("[A-Za-z\\u00C0-\\u024F\\u0900-\\u097F]").containsMatchIn(s)) return null
        if (s.length > 96) s = s.take(93).trimEnd() + "\u2026"
        return s
    }

    /** The exact text-share message (v4.0.5 contract — never changed). */
    fun shareText(title: String, artist: String): String =
        "$title \u2014 $artist\nPlaying on TSF Music"
}
