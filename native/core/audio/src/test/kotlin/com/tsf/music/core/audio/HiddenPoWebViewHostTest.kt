package com.tsf.music.core.audio

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import com.tsf.music.core.network.YT_PO_ALPHA
import com.tsf.music.core.network.YT_PO_BASE_URL
import com.tsf.music.core.network.YT_PO_MULTIPLE_WINDOWS
import com.tsf.music.core.network.YT_PO_ORIGIN_ALLOWLIST
import com.tsf.music.core.network.YT_PO_VIEW_SIZE_DP
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A33 — hidden WebView PO-token host constraints (Robolectric for real Uri parsing). */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class HiddenPoWebViewHostTest {
    @Test
    fun A33_origin_allowlist_is_exactly_three_origins() {
        assertEquals(3, YT_PO_ORIGIN_ALLOWLIST.size)
        assertEquals("https://www.youtube.com", YT_PO_BASE_URL)
        assertEquals(1, YT_PO_VIEW_SIZE_DP)
        assertEquals(0.01f, YT_PO_ALPHA)
        assertFalse(YT_PO_MULTIPLE_WINDOWS)

        assertTrue(isAllowedPoOrigin("https://www.youtube.com/embed/abc"))
        assertTrue(isAllowedPoOrigin("https://youtube.com"))
        assertTrue(isAllowedPoOrigin("https://jnn-pa.googleapis.com/youtubei/v1/player"))
        assertTrue(isAllowedPoOrigin("HTTPS://WWW.YOUTUBE.COM/path")) // case-insensitive
        assertTrue(isAllowedPoOrigin("https://www.youtube.com:443/embed/abc")) // default port normalized
        assertFalse(isAllowedPoOrigin("http://www.youtube.com"))
        assertFalse(isAllowedPoOrigin("https://www.youtube.com:444/embed/abc"))
        assertFalse(isAllowedPoOrigin("https://youtube.com:8443/watch?v=1"))
        assertFalse(isAllowedPoOrigin("https://www.youtube.com:abc/"))
        assertFalse(isAllowedPoOrigin("https://evil.example"))
        assertFalse(isAllowedPoOrigin("https://www.youtube.com.evil.test"))
        assertFalse(isAllowedPoOrigin("javascript:alert(1)"))
        assertFalse(isAllowedPoOrigin(""))
        assertFalse(isAllowedPoOrigin(null))
    }

    @Test
    fun A33_hidden_shim_reports_failures_and_runs_the_real_engine() {
        val html = HiddenPoWebViewHost.buildPageHtml("window.__ytEngine = true;")
        assertTrue(html.contains("window.ReactNativeWebView"))
        assertTrue(html.contains("window.__ytEngine = true;"))
        assertTrue(html.contains("AndroidPoBridge.postMessage(String(s))"))
        assertTrue(html.contains("AndroidPoBridge.reportBridgeError(String(e))"))
        assertFalse(html.contains("catch (e) {}"))
        assertEquals("yt_po_page_engine.js", HiddenPoWebViewHost.PAGE_ENGINE_ASSET)
    }

    private fun request(url: String): WebResourceRequest = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame(): Boolean = true
        override fun isRedirect(): Boolean = false
        override fun hasGesture(): Boolean = false
        override fun getMethod(): String = "GET"
        override fun getRequestHeaders(): MutableMap<String, String> = mutableMapOf()
    }

    private fun postBridge(bridge: Any, json: String) {
        val method = bridge.javaClass.getDeclaredMethod("postMessage", String::class.java)
        method.isAccessible = true
        method.invoke(bridge, json)
    }

    @Test
    fun A33_hidden_webview_is_1dp_alpha_001_locked_down_and_uses_real_engine() {
        val app = RuntimeEnvironment.getApplication()
        val blocked = mutableListOf<String>()
        val host = HiddenPoWebViewHost(app, onBlockedOrigin = { blocked += it })
        try {
            val density = app.resources.displayMetrics.density
            val expected = (YT_PO_VIEW_SIZE_DP * density).toInt().coerceAtLeast(1)
            val lp = host.webView.layoutParams
            assertNotNull(lp)
            assertEquals(expected, lp.width)
            assertEquals(expected, lp.height)
            assertEquals(YT_PO_ALPHA, host.container.alpha, 0f)
            assertEquals(YT_PO_ALPHA, host.webView.alpha, 0f)

            val settings = host.webView.settings
            assertTrue(settings.javaScriptEnabled)
            assertTrue(settings.domStorageEnabled)
            assertFalse(settings.supportMultipleWindows())
            assertFalse(settings.javaScriptCanOpenWindowsAutomatically)
            assertFalse(settings.allowFileAccess)
            assertFalse(settings.allowContentAccess)
            assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, settings.mixedContentMode)

            val shadow = shadowOf(host.webView)
            val loaded = shadow.lastLoadDataWithBaseURL
            assertNotNull(loaded)
            assertEquals(YT_PO_BASE_URL, loaded.baseUrl)
            assertTrue("real page engine asset is loaded", loaded.data.contains("GenerateIT"))
            assertTrue(loaded.data.contains("11 * 60 * 60 * 1000"))
            assertTrue(loaded.data.contains("mint produced empty token"))
            assertNotNull(shadow.getJavascriptInterface("AndroidPoBridge"))

            val client = shadow.webViewClient
            assertNotNull(client)
            val blockedReq = request("https://evil.example/steal")
            assertTrue(client.shouldOverrideUrlLoading(host.webView, blockedReq))
            assertEquals(listOf("https://evil.example/steal"), blocked)
            val blockedRes = client.shouldInterceptRequest(host.webView, blockedReq)
            assertNotNull(blockedRes)
            assertEquals(403, blockedRes!!.statusCode)

            val allowedReq = request("https://www.youtube.com/embed/abc")
            assertFalse(client.shouldOverrideUrlLoading(host.webView, allowedReq))
            assertNull(client.shouldInterceptRequest(host.webView, allowedReq))
        } finally {
            host.release()
        }
    }

    @Test
    fun A33_bridge_roundtrip_page_live_poison_reload_and_release() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val host = HiddenPoWebViewHost(app, clock = { 123L })
        try {
            val shadow = shadowOf(host.webView)
            val bridge = shadow.getJavascriptInterface("AndroidPoBridge")
            assertNotNull(bridge)
            assertFalse(host.isPageLive())

            postBridge(bridge!!, """{"type":"yt-page-live"}""")
            assertTrue(host.isPageLive())

            val pending = async {
                host.request(
                    buildJsonObject { put("type", JsonPrimitive("yt-mint-session")) },
                    5_000L,
                )
            }
            yield()
            val js = shadow.lastEvaluatedJavascript
            assertTrue(js.contains("__ytOnMsg"))
            assertTrue(js.contains("r1_123"))
            postBridge(
                bridge,
                """{"type":"yt-session","reqId":"r1_123","visitorData":"visitor-1","webPot":"0123456789abcdef"}""",
            )
            val response = withTimeout(5_000L) { pending.await() }
            assertNotNull(response)
            assertEquals("visitor-1", response!!["visitorData"]?.let { (it as JsonPrimitive).content })

            val failing = async {
                host.request(
                    buildJsonObject { put("type", JsonPrimitive("yt-mint-player")) },
                    5_000L,
                )
            }
            yield()
            host.onPoisoned()
            assertEquals(1, host.poisonCount)
            assertFalse(host.isPageLive())
            assertEquals(1, shadow.reloadInvocations)
            assertNull(withTimeout(5_000L) { failing.await() })
        } finally {
            host.release()
            host.release()
        }
        val shadow = shadowOf(host.webView)
        assertTrue(shadow.wasDestroyCalled())
        assertNull(shadow.getJavascriptInterface("AndroidPoBridge"))
    }
}
