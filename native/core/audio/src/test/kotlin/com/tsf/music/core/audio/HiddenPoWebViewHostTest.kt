package com.tsf.music.core.audio

import com.tsf.music.core.network.YT_PO_ALPHA
import com.tsf.music.core.network.YT_PO_BASE_URL
import com.tsf.music.core.network.YT_PO_MULTIPLE_WINDOWS
import com.tsf.music.core.network.YT_PO_ORIGIN_ALLOWLIST
import com.tsf.music.core.network.YT_PO_VIEW_SIZE_DP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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
}
