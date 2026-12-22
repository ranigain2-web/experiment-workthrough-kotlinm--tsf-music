package com.tsf.music

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.feature.core.share.PulseImageShareRequest
import com.tsf.music.feature.core.share.PulseImageShareResult
import com.tsf.music.feature.core.share.PulseShareCardData
import com.tsf.music.feature.core.share.PulseSharePlatform
import com.tsf.music.feature.core.share.ShareCardSpec
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.util.Base64
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Issues #100 / #101 — production share wiring:
 * - a real Android `PulseShareHost` renders the 1080×1080 PNG card, opens a
 *   native `ACTION_SEND` chooser and keeps the full text on the clipboard;
 * - the shipped `TsfApp` hands Player card/concert and Stats share payloads
 *   to the injected host untruncated, with the full text fallback path.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33], qualifiers = "w411dp-h1400dp")
class AppShareWiringTest {

    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(ComposeHostRule()).around(compose)

    @Before
    fun setUp() {
        TsfContainer.resetForTests()
        NetworkRuntime.resetForTests()
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ -> throw IOException("share wiring offline lab") }
    }

    @After
    fun tearDown() {
        TsfContainer.resetForTests()
        NetworkRuntime.resetForTests()
        NetworkRuntime.fetchImpl = null
    }

    private fun bootGatelessRuntime(): TsfContainer.Runtime {
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        runtime.kv.set(ONBOARDING_DONE_KEY, "1")
        runBlocking { runtime.ledgerStore.setKV(ONBOARDING_DONE_LEDGER_KEY, "1") }
        runtime.store.markWhatsNewSeen()
        runtime.store.markWhatsNewDismissed()
        return runtime
    }

    private fun shareTrack(id: String, title: String, artist: String, artwork: String = "") = Track(
        id = id,
        title = title,
        artist = artist,
        artwork = artwork,
        duration = 200.0,
        source = TrackSource.SAAVN,
        artistId = "artist-$id",
        saavnId = id,
        streamUrl = "https://stream/$id/audio.mp4",
        language = "hindi",
        genre = "pop",
        year = 2024,
    )

    private fun awaitActive(runtime: TsfContainer.Runtime, id: String) = runBlocking {
        withTimeout(10_000) {
            while (runtime.audio.controller.ui.value.active?.id != id) delay(20L)
        }
    }

    /**
     * Player + MiniPlayer contain infinite animations (Aura, equalizer),
     * so the production app test drives the Compose clock manually. This
     * helper advances frames while also yielding real time for the artwork
     * IO thread to complete.
     */
    private fun awaitTag(tag: String, timeoutMs: Long = 10_000) {
        awaitCondition(timeoutMs, "testTag=$tag") {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitCondition(
        timeoutMs: Long,
        description: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            compose.mainClock.advanceTimeBy(20L)
            compose.waitForIdle()
            if (condition()) return
            Thread.sleep(15L)
        }
        compose.mainClock.advanceTimeBy(20L)
        compose.waitForIdle()
        if (!condition()) throw AssertionError("Timed out waiting for $description")
    }

    @Test
    fun androidShareHostRendersPngSharesImageAndTextAndFallsBackToClipboard() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val launched = mutableListOf<Intent>()
        val statuses = mutableListOf<String>()
        val host = AndroidPulseShareHost(
            context = app,
            clipboard = clipboard,
            shareLauncher = { launched += it },
            statusSink = { statuses += it },
            artworkLoader = { null },
        )

        val fullText = "CONCERT CODE \u2014 start this queue together (\u00B1500ms clock drift is real):\n\n" +
            "A".repeat(240)
        assertTrue(host.shareText(fullText, "My Taste DNA \u00B7 TSF Music"))
        assertEquals(
            fullText,
            clipboard.primaryClip?.getItemAt(0)?.text?.toString(),
        )
        val chooser = launched.single()
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertEquals("My Taste DNA \u00B7 TSF Music", chooser.getStringExtra(Intent.EXTRA_TITLE))
        @Suppress("DEPRECATION")
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(send)
        assertEquals(Intent.ACTION_SEND, send!!.action)
        assertEquals("text/plain", send.type)
        assertEquals(fullText, send.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals("My Taste DNA \u00B7 TSF Music", send.getStringExtra(Intent.EXTRA_TITLE))
        assertEquals("My Taste DNA \u00B7 TSF Music", send.getStringExtra(Intent.EXTRA_SUBJECT))
        assertTrue(statuses.isEmpty())

        // Capture writes a real 1080×1080 PNG under cacheDir/share.
        val uri = host.captureCard(
            PulseShareCardData(
                title = "Kesariya",
                artist = "Arijit Singh",
                artwork = "",
                lyricLine = "Teri Aankhon Mein",
            ),
        )
        assertNotNull(uri)
        val capturedUri = uri!!
        assertTrue(capturedUri.startsWith("file://"))
        val file = File(Uri.parse(capturedUri).path!!)
        assertEquals("${ShareCardSpec.CAPTURE_FILE_NAME}.${ShareCardSpec.CAPTURE_FORMAT}", file.name)
        assertTrue("share PNG must be non-empty", file.length() > 0L)
        val decoded = BitmapFactory.decodeFile(file.absolutePath)
        assertNotNull("share card must decode as a PNG", decoded)
        assertEquals(1080, decoded!!.width)
        assertEquals(1080, decoded.height)
        decoded.recycle()

        // The image chooser receives a FileProvider content URI + image mime
        // type, proving the file:// capture result crosses the provider seam.
        launched.clear()
        assertEquals(
            PulseImageShareResult.SHARED,
            host.shareImage(PulseImageShareRequest(capturedUri)),
        )
        val imageChooser = launched.single()
        assertEquals(ShareCardSpec.SHARE_DIALOG_TITLE, imageChooser.getStringExtra(Intent.EXTRA_TITLE))
        @Suppress("DEPRECATION")
        val imageSend = imageChooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertEquals(Intent.ACTION_SEND, imageSend!!.action)
        assertEquals(ShareCardSpec.SHARE_MIME, imageSend.type)
        @Suppress("DEPRECATION")
        val stream = imageSend.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals("content", stream.scheme)
        assertEquals("${app.packageName}.share", stream.authority)
        assertTrue("content URI must address the captured card: $stream", stream.toString().endsWith("/tsf-share-card.png"))
        assertEquals(
            ShareCardSpec.SHARE_MIME,
            app.contentResolver.getType(stream),
        )
        assertTrue(imageSend.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(
            PulseImageShareResult.UNAVAILABLE,
            host.shareImage(PulseImageShareRequest("")),
        )
        assertEquals(
            PulseImageShareResult.UNAVAILABLE,
            host.shareImage(PulseImageShareRequest("file:///definitely/missing/tsf-share-card.png")),
        )
        launched.clear()

        // No share target: clipboard keeps the full payload and an honest
        // status is surfaced (never a silent truncation).
        val fallbackStatuses = mutableListOf<String>()
        val fallbackHost = AndroidPulseShareHost(
            context = app,
            clipboard = clipboard,
            shareLauncher = { throw IllegalStateException("no share target") },
            statusSink = { fallbackStatuses += it },
            artworkLoader = { null },
        )
        assertTrue(fallbackHost.shareText(fullText))
        assertEquals(
            AndroidPulseShareHost.CLIPBOARD_FALLBACK_STATUS,
            fallbackStatuses.single(),
        )
        assertEquals(
            fullText,
            clipboard.primaryClip?.getItemAt(0)?.text?.toString(),
        )

        val failedStatuses = mutableListOf<String>()
        val noFallbackHost = AndroidPulseShareHost(
            context = app,
            clipboard = null,
            shareLauncher = { throw IllegalStateException("no share target") },
            statusSink = { failedStatuses += it },
            artworkLoader = { null },
        )
        assertFalse(noFallbackHost.shareText(fullText))
        assertTrue(failedStatuses.isEmpty())
        assertEquals(PulseSharePlatform.NATIVE, host.platform)
    }

    @Test
    fun manifestRegistersFileProviderForShareCardCache() {
        val appDir = File(System.getProperty("tsf.app.dir") ?: ".")
        val manifest = File(appDir, "src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("androidx.core.content.FileProvider"))
        assertTrue(manifest.contains("android:authorities=\"\${applicationId}.share\""))
        assertTrue(manifest.contains("@xml/share_paths"))
        val paths = File(appDir, "src/main/res/xml/share_paths.xml").readText()
        assertTrue(paths.contains("<cache-path"))
        assertTrue(paths.contains("path=\"share/\""))
    }

    @Test
    fun productionAppPlayerShareUsesNativeCardCaptureAndFullConcertCode() {
        val artwork = ByteArrayOutputStream().also { out ->
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(0xFFECEADF.toInt())
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
        }.toByteArray()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/art.png") { exchange ->
            exchange.responseHeaders.add("Content-Type", "image/png")
            exchange.sendResponseHeaders(200, artwork.size.toLong())
            exchange.responseBody.use { it.write(artwork) }
        }
        server.start()
        try {
            val artworkUrl = "http://127.0.0.1:${server.address.port}/art.png"
            val runtime = bootGatelessRuntime()
            runBlocking { runtime.warmUp() }
            runtime.setAppState("active")
            val track = shareTrack("share-card-1", "Kesariya", "Arijit Singh", artworkUrl)
            runBlocking {
                runtime.audio.controller.playQueue(listOf(track), 0, SourceSurface.USER_QUEUE)
            }
            awaitActive(runtime, track.id)

            val host = RecordingShareHost()
            compose.mainClock.autoAdvance = false
            compose.setContent { PulseTheme { TsfApp(runtime, shareHost = host) } }
            compose.waitForIdle()
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            awaitTag("mini-player")
            compose.onNodeWithTag("mini-player").performClick()
            awaitTag("player-screen")
            awaitTag("player-share-btn")

            compose.onNodeWithTag("player-share-btn").performClick()
            awaitCondition(12_000, "card capture through the injected host") {
                host.images.isNotEmpty() || host.texts.isNotEmpty()
            }
            compose.waitForIdle()
            assertEquals(
                "expected the card capture path through the injected host, texts=${host.texts}",
                1,
                host.images.size,
            )
            assertEquals(
                PulseShareCardData(
                    title = "Kesariya",
                    artist = "Arijit Singh",
                    artwork = artworkUrl,
                    lyricLine = null,
                ),
                host.cards.single(),
            )
            assertEquals(listOf("file:///cache/tsf-share-card.png"), host.images.map { it.uri })
            assertTrue(host.texts.isEmpty())

            // SHARE AS CONCERT hands the complete untruncated message + code.
            compose.onNodeWithTag("player-queue-btn").performClick()
            awaitTag("queue-sheet")
            compose.onNodeWithTag("concert-share-btn").performClick()
            awaitCondition(10_000, "concert share through the injected host") {
                host.texts.any { it.startsWith("CONCERT CODE") }
            }
            compose.waitForIdle()
            val concert = host.texts.single { it.startsWith("CONCERT CODE") }
            val prefix =
                "CONCERT CODE \u2014 start this queue together (\u00B1500ms clock drift is real):\n\n"
            assertTrue("concert share keeps the complete message", concert.startsWith(prefix))
            val code = concert.removePrefix(prefix)
            assertTrue("concert code must not be truncated to 8 chars: $code", code.length > 8)
            val raw = String(Base64.getUrlDecoder().decode(code), Charsets.UTF_8)
            assertTrue(raw.startsWith("v1|"))
            assertTrue(raw.endsWith("|share-card-1"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun productionAppPlayerShareWithoutArtworkFallsBackToFullTextOnHost() {
        val runtime = bootGatelessRuntime()
        runBlocking { runtime.warmUp() }
        runtime.setAppState("active")
        val track = shareTrack("share-text-1", "Plain Song", "Plain Artist")
        runBlocking {
            runtime.audio.controller.playQueue(listOf(track), 0, SourceSurface.USER_QUEUE)
        }
        awaitActive(runtime, track.id)

        val host = RecordingShareHost()
        compose.mainClock.autoAdvance = false
        compose.setContent { PulseTheme { TsfApp(runtime, shareHost = host) } }
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        awaitTag("mini-player")
        compose.onNodeWithTag("mini-player").performClick()
        awaitTag("player-screen")
        awaitTag("player-share-btn")

        compose.onNodeWithTag("player-share-btn").performClick()
        awaitCondition(10_000, "full text share through the injected host") {
            host.texts.any { it == "Plain Song \u2014 Plain Artist\nPlaying on TSF Music" }
        }
        compose.waitForIdle()
        assertEquals(
            listOf("Plain Song \u2014 Plain Artist\nPlaying on TSF Music"),
            host.texts,
        )
        assertTrue(host.cards.isEmpty())
        assertTrue(host.images.isEmpty())
    }
}
