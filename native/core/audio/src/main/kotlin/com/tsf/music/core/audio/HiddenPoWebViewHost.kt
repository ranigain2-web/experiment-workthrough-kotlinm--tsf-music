package com.tsf.music.core.audio

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.tsf.music.core.network.PoWebViewConfig
import com.tsf.music.core.network.PoWebViewHost
import com.tsf.music.core.network.YT_PO_ALPHA
import com.tsf.music.core.network.YT_PO_BASE_URL
import com.tsf.music.core.network.YT_PO_MULTIPLE_WINDOWS
import com.tsf.music.core.network.YT_PO_ORIGIN_ALLOWLIST
import com.tsf.music.core.network.YT_PO_VIEW_SIZE_DP
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * A33 — exact origin allowlist check shared by the hidden WebView's
 * navigation + subresource gates. Only the scheme://host origins listed
 * in `YT_PO_ORIGIN_ALLOWLIST` (three origins) may load.
 */
fun isAllowedPoOrigin(url: String?): Boolean {
    if (url.isNullOrEmpty()) return false
    val uri = try {
        Uri.parse(url)
    } catch (t: CancellationException) {
        throw t
    } catch (t: Throwable) {
        AudioLog.warn("a33.origin.parse", t)
        return false
    }
    val scheme = uri.scheme?.lowercase() ?: return false
    val host = uri.host?.lowercase() ?: return false
    if (scheme != "https" && scheme != "http") return false
    // Match `new URL(url).origin`: reject non-default explicit ports and
    // normalize the default port (443 for https, 80 for http).
    val defaultPort = if (scheme == "https") 443 else 80
    val port = uri.port
    if (port != -1 && port != defaultPort) return false
    val origin = "$scheme://$host"
    return YT_PO_ORIGIN_ALLOWLIST.any { it.equals(origin, ignoreCase = true) }
}

/**
 * A33 — hidden 1×1 WebView PO-token minter. Runs the exact TS page engine
 * (`src/api/ytPoToken.tsx` → `assets/yt_po_page_engine.js`) on the
 * youtube.com origin, exposes the RN bridge as `ReactNativeWebView` via a
 * tiny JS shim into `AndroidPoBridge`, enforces the three-origin allowlist
 * for navigations + subresources, keeps multiple windows OFF and alpha at
 * 0.01. Any failed mint poisons the VM and triggers a full reload; every
 * failure resolves null so callers remain tokenless.
 */
class HiddenPoWebViewHost(
    context: Context,
    parent: ViewGroup? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onBlockedOrigin: (String) -> Unit = { url ->
        AudioLog.warn("a33.origin.blocked", SecurityException("blocked $url"))
    },
) : PoWebViewHost {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val requestSeq = AtomicLong(0L)
    private val _poisonCount = AtomicInteger(0)
    val poisonCount: Int get() = _poisonCount.get()

    @Volatile
    private var pageLive: Boolean = false
    @Volatile
    private var released: Boolean = false

    private data class Pending(
        val deferred: CompletableDeferred<JsonObject?>,
        val createdAt: Long,
    )

    private val pendingLock = Any()
    private val pending = LinkedHashMap<String, Pending>()

    private val json = Json { ignoreUnknownKeys = true; isLenient = false }

    val container: FrameLayout = FrameLayout(context)
    val webView: WebView = WebView(context)

    init {
        val density = context.resources.displayMetrics.density
        val sizePx = (YT_PO_VIEW_SIZE_DP * density).toInt().coerceAtLeast(1)
        container.addView(webView, FrameLayout.LayoutParams(sizePx, sizePx))
        container.alpha = YT_PO_ALPHA
        webView.alpha = YT_PO_ALPHA
        configureWebView(context)
        parent?.addView(container, FrameLayout.LayoutParams(sizePx, sizePx))
        loadMinterPage(context)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(context: Context) {
        val config: PoWebViewConfig = com.tsf.music.core.network.poWebViewConfig()
        webView.settings.javaScriptEnabled = config.javaScriptEnabled
        webView.settings.domStorageEnabled = config.domStorageEnabled
        webView.settings.setSupportMultipleWindows(config.supportMultipleWindows)
        webView.settings.javaScriptCanOpenWindowsAutomatically = false
        webView.settings.allowFileAccess = false
        webView.settings.allowContentAccess = false
        webView.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        webView.settings.setGeolocationEnabled(false)
        webView.settings.mediaPlaybackRequiresUserGesture = true
        webView.addJavascriptInterface(JsBridge(), "AndroidPoBridge")
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString()
                if (url != null && !isAllowedPoOrigin(url)) {
                    onBlockedOrigin(url)
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?,
            ): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                if (!isAllowedPoOrigin(url)) {
                    onBlockedOrigin(url)
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        403,
                        "Blocked origin",
                        emptyMap(),
                        ByteArrayInputStream(ByteArray(0)),
                    )
                }
                return null
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url != null && !isAllowedPoOrigin(url)) {
                    onBlockedOrigin(url)
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: android.webkit.WebResourceError?,
            ) {
                super.onReceivedError(view, request, error)
                val url = request?.url?.toString()
                AudioLog.warn(
                    "a33.pageError",
                    IllegalStateException("WebView error ${error?.errorCode} on $url"),
                )
                pageLive = false
                failAllPending()
            }
        }
    }

    private fun loadMinterPage(context: Context) {
        val engine = try {
            context.assets.open(PAGE_ENGINE_ASSET).bufferedReader().use { it.readText() }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("a33.pageEngine.asset", t)
            ""
        }
        if (engine.isEmpty()) return
        val html = buildPageHtml(engine)
        val loader = Runnable {
            if (released) return@Runnable
            pageLive = false
            webView.loadDataWithBaseURL(YT_PO_BASE_URL, html, "text/html", "utf-8", null)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) loader.run() else mainHandler.post(loader)
    }

    /** Exposes the hidden container to an Activity root (1x1 dp, alpha 0.01). */
    fun attachTo(parent: ViewGroup) {
        val run = Runnable {
            if (released) return@Runnable
            (container.parent as? ViewGroup)?.removeView(container)
            val density = container.resources.displayMetrics.density
            val sizePx = (YT_PO_VIEW_SIZE_DP * density).toInt().coerceAtLeast(1)
            parent.addView(container, FrameLayout.LayoutParams(sizePx, sizePx))
            container.alpha = YT_PO_ALPHA
            webView.alpha = YT_PO_ALPHA
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run.run() else mainHandler.post(run)
    }

    override fun isPageLive(): Boolean = pageLive && !released

    override suspend fun request(payload: JsonObject, timeoutMs: Long): JsonObject? {
        if (!isPageLive() || released) return null
        val reqId = "r${requestSeq.incrementAndGet()}_${clock()}"
        val message = buildJsonObject {
            for ((k, v) in payload) put(k, v)
            put("reqId", JsonPrimitive(reqId))
        }
        val deferred = CompletableDeferred<JsonObject?>()
        synchronized(pendingLock) {
            pending[reqId] = Pending(deferred, clock())
        }
        dispatchToPage(message)
        val result = try {
            withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) { deferred.await() }
        } finally {
            synchronized(pendingLock) { pending.remove(reqId) }
        }
        return result
    }

    private fun dispatchToPage(message: JsonObject) {
        val quoted = JsonPrimitive(message.toString()).toString()
        val js = "window.__ytOnMsg && window.__ytOnMsg($quoted); true;"
        val run = Runnable {
            if (released) return@Runnable
            webView.evaluateJavascript(js) { /* responses arrive via AndroidPoBridge */ }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run.run() else mainHandler.post(run)
    }

    override fun onPoisoned() {
        _poisonCount.incrementAndGet()
        pageLive = false
        failAllPending()
        AudioLog.warn("a33.poToken.poisoned", IllegalStateException("reloading poisoned VM"))
        val run = Runnable {
            if (released) return@Runnable
            webView.stopLoading()
            webView.reload()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run.run() else mainHandler.post(run)
    }

    private fun failAllPending() {
        val snapshot = synchronized(pendingLock) {
            val values = pending.values.toList()
            pending.clear()
            values
        }
        for (p in snapshot) p.deferred.complete(null)
    }

    private fun handleBridgeMessage(raw: String?) {
        if (raw.isNullOrEmpty()) return
        val obj = try {
            json.parseToJsonElement(raw) as? JsonObject
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            AudioLog.warn("a33.bridge.parse", t)
            return
        } ?: return
        val type = (obj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return
        if (type == "yt-page-live") {
            pageLive = true
            return
        }
        val reqId = (obj["reqId"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return
        val p = synchronized(pendingLock) { pending.remove(reqId) } ?: return
        if (type == "yt-error") {
            val error = (obj["error"] as? JsonPrimitive)?.content ?: "ytPoToken error"
            AudioLog.warn("a33.bridge.pageError", IllegalStateException(error))
            p.deferred.complete(null)
            return
        }
        if (type == "yt-session" || type == "yt-player-pot") {
            p.deferred.complete(obj)
        } else {
            AudioLog.warn("a33.bridge.unknownType", IllegalStateException(type))
            p.deferred.complete(null)
        }
    }

    private inner class JsBridge {
        @JavascriptInterface
        fun postMessage(raw: String?) {
            handleBridgeMessage(raw)
        }

        /**
         * A33 — the JS shim reports a failed bridge post here instead of
         * swallowing it. Keeps every minter failure observable (G8) while a
         * released/poisoned VM can never leave a silent catch behind.
         */
        @JavascriptInterface
        fun reportBridgeError(raw: String?) {
            AudioLog.warn("a33.bridge.shimError", IllegalStateException(raw ?: "bridge post failed"))
        }
    }

    fun release() {
        if (released) return
        released = true
        pageLive = false
        failAllPending()
        val run = Runnable {
            try {
                webView.removeJavascriptInterface("AndroidPoBridge")
                (container.parent as? ViewGroup)?.removeView(container)
                container.removeAllViews()
                webView.destroy()
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                AudioLog.warn("a33.release", t)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run.run() else mainHandler.post(run)
    }

    /** Keeps the hidden view attached to the window for real page execution. */
    fun attachedView(): View = container

    companion object {
        const val PAGE_ENGINE_ASSET: String = "yt_po_page_engine.js"

        /** Builds the exact minter HTML with the RN message bridge shim. */
        fun buildPageHtml(pageEngine: String): String =
            "<!doctype html><html><head><meta charset=\"utf-8\" /></head><body>" +
                "<script>window.ReactNativeWebView = { postMessage: function(s) { " +
                "try { AndroidPoBridge.postMessage(String(s)); } catch (e) { AndroidPoBridge.reportBridgeError(String(e)); } } };</script>" +
                "<script>$pageEngine</script></body></html>"
    }
}
