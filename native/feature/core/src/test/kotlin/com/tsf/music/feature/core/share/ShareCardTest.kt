package com.tsf.music.feature.core.share

import com.tsf.music.feature.core.fixtureTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * Wave 6a · F24 — the PULSE share card spec and capture/orchestration parity
 * with `src/share/cardSpec.ts`, `src/share/share.ts` and `tests/ai/share_card_locks.test.ts`.
 */
class ShareCardTest {

    private class FakeShareHost(
        override val platform: PulseSharePlatform = PulseSharePlatform.NATIVE,
        var captureResult: String? = "file:///cache/tsf-share-card.png",
        var captureError: Exception? = null,
        var imageResult: PulseImageShareResult = PulseImageShareResult.SHARED,
        var imageError: Exception? = null,
        var textResult: Boolean = true,
        var textError: Exception? = null,
    ) : PulseShareHost {
        var captureCalls = 0
        val cards = mutableListOf<PulseShareCardData>()
        val imageRequests = mutableListOf<PulseImageShareRequest>()
        val texts = mutableListOf<String>()

        override suspend fun captureCard(card: PulseShareCardData): String? {
            captureCalls += 1
            cards += card
            captureError?.let { throw it }
            return captureResult
        }

        override suspend fun shareImage(request: PulseImageShareRequest): PulseImageShareResult {
            imageRequests += request
            imageError?.let { throw it }
            return imageResult
        }

        override suspend fun shareText(text: String): Boolean {
            texts += text
            textError?.let { throw it }
            return textResult
        }
    }

    @Test
    @DisplayName("F24 share spec: platform mode, lyric sanitizing, title fit and exact text fallback")
    fun F24_shareSpecPlatformModeLyricSanitizeFitTitleAndText() {
        assertEquals(PulseShareMode.CARD, ShareCardSpec.shareMode(PulseSharePlatform.NATIVE))
        assertEquals(PulseShareMode.TEXT, ShareCardSpec.shareMode(PulseSharePlatform.WEB))

        // strips LRC timestamps + metadata tags
        assertEquals("Teri Aankhon Mein", ShareCardSpec.sanitizeLyricLine("[00:12.34] Teri Aankhon Mein"))
        assertEquals("Kesariya", ShareCardSpec.sanitizeLyricLine("[ar:Arijit Singh][00:05.00] Kesariya"))
        // multi-stamp chorus lines collapse cleanly
        assertEquals(
            "Chorus line",
            ShareCardSpec.sanitizeLyricLine("[00:10.00][01:40.00][03:02.50] Chorus line"),
        )
        // instrumental gaps and bare stamps → null (nothing to sing)
        assertNull(ShareCardSpec.sanitizeLyricLine("[00:12.34]"))
        assertNull(ShareCardSpec.sanitizeLyricLine("[instrumental]"))
        assertNull(ShareCardSpec.sanitizeLyricLine("12345"))
        assertNull(ShareCardSpec.sanitizeLyricLine("..."))
        assertNull(ShareCardSpec.sanitizeLyricLine(""))
        assertNull(ShareCardSpec.sanitizeLyricLine(null))
        // whitespace collapses; Devanagari lines survive
        assertEquals(
            "\u0939\u093F\u0902\u0926\u0940 \u0917\u0940\u0924",
            ShareCardSpec.sanitizeLyricLine("  [00:01.00]   \u0939\u093F\u0902\u0926\u0940    \u0917\u0940\u0924  "),
        )
        // 96-char hard cap with ellipsis
        val long = "a".repeat(120)
        val capped = ShareCardSpec.sanitizeLyricLine(long)!!
        assertTrue(capped.length <= 96)
        assertTrue(capped.endsWith("\u2026"))

        // title fit boundaries + monotonic step-down
        assertEquals(44, ShareCardSpec.fitTitleSize("Kesariya"))
        assertEquals(44, ShareCardSpec.fitTitleSize("x".repeat(18)))
        assertEquals(36, ShareCardSpec.fitTitleSize("x".repeat(19)))
        assertEquals(36, ShareCardSpec.fitTitleSize("x".repeat(30)))
        assertEquals(28, ShareCardSpec.fitTitleSize("x".repeat(31)))
        assertEquals(28, ShareCardSpec.fitTitleSize("x".repeat(44)))
        assertEquals(24, ShareCardSpec.fitTitleSize("x".repeat(45)))
        assertEquals(24, ShareCardSpec.fitTitleSize("x".repeat(80)))
        val sizes = listOf("", "x".repeat(18), "x".repeat(19), "x".repeat(30), "x".repeat(31), "x".repeat(44), "x".repeat(45))
            .map { ShareCardSpec.fitTitleSize(it) }
        for (i in 1 until sizes.size) assertTrue(sizes[i] <= sizes[i - 1])

        // v4.0.5 text contract — byte identical
        assertEquals(
            "Kesariya \u2014 Arijit Singh\nPlaying on TSF Music",
            ShareCardSpec.shareText("Kesariya", "Arijit Singh"),
        )
    }

    @Test
    @DisplayName("F24 share native: waits for artwork, captures the card and hands the PNG to the host")
    fun F24_shareNowPlayingNativeCapturesCardAndHandsOffPng() {
        val track = fixtureTrack("s1", title = "Kesariya", artist = "Arijit Singh", artwork = "https://art/s1.jpg")
        val host = FakeShareHost()
        var waits = 0
        val outcome = runBlocking {
            shareNowPlaying(track, "[00:12.34] Teri Aankhon Mein", host) {
                waits += 1
                true
            }
        }
        assertEquals(PulseShareOutcome.CARD, outcome)
        assertEquals(1, waits)
        assertEquals(1, host.captureCalls)
        assertEquals(
            PulseShareCardData(
                title = "Kesariya",
                artist = "Arijit Singh",
                artwork = "https://art/s1.jpg",
                lyricLine = "[00:12.34] Teri Aankhon Mein",
            ),
            host.cards.single(),
        )
        assertEquals(
            listOf(PulseImageShareRequest("file:///cache/tsf-share-card.png")),
            host.imageRequests,
        )
        assertTrue(host.texts.isEmpty())
    }

    @Test
    @DisplayName("F24 share web/text: deterministic text share, never captures")
    fun F24_shareNowPlayingTextModeSkipsCaptureAndUsesExactFallback() {
        val track = fixtureTrack("s2", title = "Song", artist = "Artist")
        val host = FakeShareHost(
            platform = PulseSharePlatform.WEB,
            captureResult = "should-not-be-used",
        )
        var waits = 0
        val outcome = runBlocking {
            shareNowPlaying(track, "[00:01.00] line", host) {
                waits += 1
                true
            }
        }
        assertEquals(PulseShareOutcome.TEXT, outcome)
        assertEquals(0, waits)
        assertEquals(0, host.captureCalls)
        assertTrue(host.imageRequests.isEmpty())
        assertEquals(listOf("Song \u2014 Artist\nPlaying on TSF Music"), host.texts)
    }

    @Test
    @DisplayName("F24 share fallback: no track cancels; missing artwork/capture/availability falls back to text")
    fun F24_shareNowPlayingArtworkTimeoutCaptureFailureAndUnavailableFallBackToText() {
        val track = fixtureTrack("s3", title = "Song", artist = "Artist", artwork = "https://art/s3.jpg")
        val expected = "Song \u2014 Artist\nPlaying on TSF Music"

        // No active track → cancel, no sheet, no capture.
        val emptyHost = FakeShareHost()
        assertEquals(PulseShareOutcome.CANCEL, runBlocking { shareNowPlaying(null, null, emptyHost) })
        assertEquals(0, emptyHost.captureCalls)
        assertTrue(emptyHost.texts.isEmpty())
        assertTrue(emptyHost.imageRequests.isEmpty())

        // Artwork did not settle within 2s → text fallback, never capture.
        val timeoutHost = FakeShareHost()
        val timedOut = runBlocking { shareNowPlaying(track, "line", timeoutHost) { false } }
        assertEquals(PulseShareOutcome.TEXT, timedOut)
        assertEquals(0, timeoutHost.captureCalls)
        assertEquals(listOf(expected), timeoutHost.texts)

        // Capture-layer failure before any sheet → exhaustive text fallback.
        val captureErrorHost = FakeShareHost(captureError = IllegalStateException("view-shot failed"))
        assertEquals(
            PulseShareOutcome.TEXT,
            runBlocking { shareNowPlaying(track, "line", captureErrorHost) { true } },
        )
        assertEquals(0, captureErrorHost.imageRequests.size)
        assertEquals(listOf(expected), captureErrorHost.texts)

        // Null/blank capture result also falls back.
        val nullCaptureHost = FakeShareHost(captureResult = null)
        assertEquals(
            PulseShareOutcome.TEXT,
            runBlocking { shareNowPlaying(track, "line", nullCaptureHost) { true } },
        )
        assertEquals(listOf(expected), nullCaptureHost.texts)
        val blankCaptureHost = FakeShareHost(captureResult = "   ")
        assertEquals(
            PulseShareOutcome.TEXT,
            runBlocking { shareNowPlaying(track, "line", blankCaptureHost) { true } },
        )
        assertEquals(listOf(expected), blankCaptureHost.texts)

        // Share sheet unavailable before showing → text fallback.
        val unavailableHost = FakeShareHost(imageResult = PulseImageShareResult.UNAVAILABLE)
        assertEquals(
            PulseShareOutcome.TEXT,
            runBlocking { shareNowPlaying(track, "line", unavailableHost) { true } },
        )
        assertEquals(listOf(expected), unavailableHost.texts)
    }

    @Test
    @DisplayName("F24 share dismiss: cancelled sheet or share exception never stacks a text sheet")
    fun F24_shareNowPlayingDismissCancelNeverStacksTextFallback() {
        val track = fixtureTrack("s4", title = "Song", artist = "Artist", artwork = "https://art/s4.jpg")

        val cancelledHost = FakeShareHost(imageResult = PulseImageShareResult.CANCELLED)
        assertEquals(
            PulseShareOutcome.CANCEL,
            runBlocking { shareNowPlaying(track, "line", cancelledHost) { true } },
        )
        assertEquals(1, cancelledHost.imageRequests.size)
        assertTrue(cancelledHost.texts.isEmpty())

        val throwingHost = FakeShareHost(imageError = IllegalStateException("sheet dismissed"))
        assertEquals(
            PulseShareOutcome.CANCEL,
            runBlocking { shareNowPlaying(track, "line", throwingHost) { true } },
        )
        assertEquals(1, throwingHost.imageRequests.size)
        assertTrue(throwingHost.texts.isEmpty())
    }

    @Test
    @DisplayName("F24 share text failure: false or thrown text handoff is an honest cancel")
    fun F24_shareNowPlayingTextShareFailureIsHonestCancel() {
        val track = fixtureTrack("s5", title = "Song", artist = "Artist")
        val falseHost = FakeShareHost(platform = PulseSharePlatform.WEB, textResult = false)
        assertEquals(PulseShareOutcome.CANCEL, runBlocking { shareNowPlaying(track, null, falseHost) })

        val errorHost = FakeShareHost(platform = PulseSharePlatform.WEB, textError = IllegalStateException("no share sheet"))
        assertEquals(PulseShareOutcome.CANCEL, runBlocking { shareNowPlaying(track, null, errorHost) })

        // Native fallback text failure is also honest cancel.
        val fallbackHost = FakeShareHost(captureResult = null, textResult = false)
        assertEquals(
            PulseShareOutcome.CANCEL,
            runBlocking { shareNowPlaying(track, null, fallbackHost) { true } },
        )
    }

    @Test
    @DisplayName("F24 share cancellation propagates from wait, capture, image and text stages")
    fun F24_shareNowPlayingCancellationPropagatesFromEveryStage() {
        val track = fixtureTrack("s6", title = "Song", artist = "Artist", artwork = "https://art/s6.jpg")

        val waitHost = FakeShareHost()
        assertThrows<CancellationException> {
            runBlocking {
                shareNowPlaying(track, "line", waitHost) { throw CancellationException("wait cancelled") }
            }
        }
        assertEquals(0, waitHost.captureCalls)
        assertTrue(waitHost.texts.isEmpty())

        val captureHost = FakeShareHost(captureError = CancellationException("capture cancelled"))
        assertThrows<CancellationException> {
            runBlocking { shareNowPlaying(track, "line", captureHost) { true } }
        }
        assertTrue(captureHost.imageRequests.isEmpty())
        assertTrue(captureHost.texts.isEmpty())

        val imageHost = FakeShareHost(imageError = CancellationException("share cancelled"))
        assertThrows<CancellationException> {
            runBlocking { shareNowPlaying(track, "line", imageHost) { true } }
        }
        assertTrue(imageHost.texts.isEmpty())

        val textHost = FakeShareHost(platform = PulseSharePlatform.WEB, textError = CancellationException("text cancelled"))
        assertThrows<CancellationException> {
            runBlocking { shareNowPlaying(track, "line", textHost) }
        }
        assertTrue(textHost.imageRequests.isEmpty())

        val fallbackTextHost = FakeShareHost(
            captureResult = null,
            textError = CancellationException("fallback cancelled"),
        )
        assertThrows<CancellationException> {
            runBlocking { shareNowPlaying(track, "line", fallbackTextHost) { true } }
        }
        assertFalse(fallbackTextHost.captureCalls == 0)
    }
}
