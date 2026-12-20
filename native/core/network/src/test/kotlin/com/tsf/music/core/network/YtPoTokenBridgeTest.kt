package com.tsf.music.core.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * A33 — behavioral locks for the PO-token bridge contract
 * (`src/api/ytPoToken.tsx`): single-flight session minting, 11h pair TTL,
 * 20s/12s timeouts, >=16-char tokens, failure => tokenless provider, and
 * poisoned VM reload signaling.
 */
class YtPoTokenBridgeTest {
    private val token16 = "0123456789abcdef"
    private val playerToken16 = "fedcba9876543210"

    private class FakeHost(var live: Boolean = true) : PoWebViewHost {
        val requests = mutableListOf<Pair<JsonObject, Long>>()
        var poisons = 0
        var handler: suspend (JsonObject, Long) -> JsonObject? = { _, _ -> null }

        override fun isPageLive(): Boolean = live

        override suspend fun request(payload: JsonObject, timeoutMs: Long): JsonObject? {
            requests += payload to timeoutMs
            return handler(payload, timeoutMs)
        }

        override fun onPoisoned() {
            poisons += 1
            live = false
        }
    }

    @AfterEach
    fun tearDown() {
        resetYtKillSwitch()
        resetYtSession()
        clearYtCaches()
        setPoTokenProvider(null)
        setYtFetch(null)
        NetworkRuntime.resetForTests()
    }

    private fun sessionResponse(visitor: String, webPot: String): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("yt-session"))
        put("visitorData", JsonPrimitive(visitor))
        put("webPot", JsonPrimitive(webPot))
    }

    private fun playerResponse(pot: String): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("yt-player-pot"))
        put("pot", JsonPrimitive(pot))
    }

    private fun typeOf(payload: JsonObject): String? =
        payload["type"]?.jsonPrimitive?.content

    @Test
    @DisplayName("A33: concurrent session mints share one in-flight request (single-flight)")
    fun a33SingleFlight() = runBlocking {
        val host = FakeHost()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        host.handler = { payload, _ ->
            if (typeOf(payload) == "yt-mint-session") {
                started.complete(Unit)
                gate.await()
                sessionResponse("visitor-1", token16)
            } else {
                null
            }
        }
        val bridge = YtPoTokenBridge(host)
        val first = async(Dispatchers.Default) { bridge.mintPair() }
        withTimeout(5_000) { started.await() }
        val second = async(Dispatchers.Default) { bridge.mintPair() }
        delay(100)
        assertEquals(1, host.requests.size, "second caller must wait on the in-flight mint, not start a second one")
        gate.complete(Unit)
        val p1 = withTimeout(5_000) { first.await() }
        val p2 = withTimeout(5_000) { second.await() }
        assertNotNull(p1)
        assertNotNull(p2)
        assertEquals("visitor-1", p1!!.visitorData)
        assertEquals(token16, p1.webPot)
        assertEquals("visitor-1", p2!!.visitorData)
        assertEquals(1, host.requests.size)
    }

    @Test
    @DisplayName("A33: session pair is cached for exactly 11h and refreshed after expiry")
    fun a33SessionTtl() = runBlocking {
        var now = 1_000_000L
        NetworkRuntime.now = { now }
        val host = FakeHost()
        var n = 0
        host.handler = { payload, _ ->
            if (typeOf(payload) == "yt-mint-session") {
                n += 1
                sessionResponse("visitor-$n", "token-$n-0123456789")
            } else {
                null
            }
        }
        val bridge = YtPoTokenBridge(host)
        val p1 = withTimeout(5_000) { bridge.mintPair() }!!
        assertEquals("visitor-1", p1.visitorData)
        now += YT_PO_PAIR_TTL_MS - 1
        val p2 = withTimeout(5_000) { bridge.mintPair() }!!
        assertEquals("visitor-1", p2.visitorData)
        assertEquals(1, host.requests.size)
        now += 1
        val p3 = withTimeout(5_000) { bridge.mintPair() }!!
        assertEquals("visitor-2", p3.visitorData)
        assertEquals(2, host.requests.size)
    }

    @Test
    @DisplayName("A33: session request timeout poisons the host and resolves null")
    fun a33SessionTimeout() = runBlocking {
        val host = FakeHost()
        host.handler = { _, _ -> awaitCancellation() }
        val bridge = YtPoTokenBridge(host, sessionTimeoutMs = 50L, playerTimeoutMs = 5_000L)
        val pair = withTimeout(5_000) { bridge.mintPair() }
        assertNull(pair)
        assertEquals(1, host.requests.size)
        assertEquals(50L, host.requests.single().second)
        assertEquals("yt-mint-session", typeOf(host.requests.single().first))
        assertEquals(1, host.poisons)
    }

    @Test
    @DisplayName("A33: player-pot timeout resolves null without poisoning; session failure poisons")
    fun a33PlayerTimeout() = runBlocking {
        val host = FakeHost()
        host.handler = { payload, _ ->
            when (typeOf(payload)) {
                "yt-mint-session" -> sessionResponse("visitor-1", token16)
                else -> awaitCancellation()
            }
        }
        val bridge = YtPoTokenBridge(host, sessionTimeoutMs = 5_000L, playerTimeoutMs = 50L)
        val pair = withTimeout(5_000) { bridge.mintPair() }!!
        val pot = withTimeout(5_000) { pair.mintPlayerPot("video-1") }
        assertNull(pot)
        assertEquals(2, host.requests.size)
        assertEquals("yt-mint-player", typeOf(host.requests[1].first))
        assertEquals(50L, host.requests[1].second)
        assertEquals(0, host.poisons, "player timeout matches TS: returns null, cached session survives")
        // The cached session is still usable after a player timeout.
        val again = withTimeout(5_000) { bridge.mintPair() }!!
        assertEquals("visitor-1", again.visitorData)
        assertEquals(2, host.requests.size)
    }

    @Test
    @DisplayName("A33: tokens shorter than 16 chars are rejected; valid tokens pass through")
    fun a33TokenLength() = runBlocking {
        val host = FakeHost()
        var token = "short"
        host.handler = { payload, _ ->
            when (typeOf(payload)) {
                "yt-mint-session" -> sessionResponse("visitor-1", token)
                "yt-mint-player" -> playerResponse(token)
                else -> null
            }
        }
        val bridge = YtPoTokenBridge(host)
        assertNull(withTimeout(5_000) { bridge.mintPair() })
        assertEquals(1, host.poisons)

        host.live = true
        token = token16
        val pair = withTimeout(5_000) { bridge.mintPair() }!!
        assertEquals(token16, pair.webPot)

        token = "short"
        assertNull(withTimeout(5_000) { pair.mintPlayerPot("video-1") })
        token = playerToken16
        assertEquals(playerToken16, withTimeout(5_000) { pair.mintPlayerPot("video-1") })
        assertEquals(1, host.poisons, "a short response token is rejected without poisoning the VM")
    }

    @Test
    @DisplayName("A33: failed host installs a null provider so YouTube requests go tokenless")
    fun a33FailureGoesTokenless() = runBlocking {
        NetworkRuntime.now = { 1_000_000L }
        val host = FakeHost(live = false)
        val bridge = YtPoTokenBridge(host)
        bridge.install()

        val bodies = mutableListOf<JsonObject>()
        NetworkRuntime.fetchImpl = FetchFn { url, init, _ ->
            if (url.contains("/player")) {
                init.body?.let { bodies += jsonObj(it) }
                FetchResponse(200, """{"playabilityStatus":{"status":"ERROR","reason":"stop"}}""")
            } else {
                FetchResponse(200, "{}")
            }
        }
        withTimeout(5_000) { ytResolveStream("po-tokenless") }
        val webRemix = bodies.firstOrNull {
            it.obj("context")?.obj("client")?.str("clientName") == "WEB_REMIX"
        }
        assertNotNull(webRemix)
        val client = webRemix!!.obj("context")!!.obj("client")!!
        assertNull(client.str("poToken"))
        assertNull(webRemix["serviceIntegrityDimensions"])
    }

    @Test
    @DisplayName("A33: live bridge attaches minted session/player PO tokens to WEB_REMIX requests")
    fun a33LiveBridgeAttachesTokens() = runBlocking {
        NetworkRuntime.now = { 2_000_000L }
        val host = FakeHost()
        host.handler = { payload, _ ->
            when (typeOf(payload)) {
                "yt-mint-session" -> sessionResponse("visitor-live", token16)
                "yt-mint-player" -> playerResponse(playerToken16)
                else -> null
            }
        }
        YtPoTokenBridge(host).install()

        val bodies = mutableListOf<JsonObject>()
        NetworkRuntime.fetchImpl = FetchFn { url, init, _ ->
            if (url.contains("/player")) {
                init.body?.let { bodies += jsonObj(it) }
                FetchResponse(200, """{"playabilityStatus":{"status":"ERROR","reason":"stop"}}""")
            } else {
                FetchResponse(200, "{}")
            }
        }
        withTimeout(5_000) { ytResolveStream("po-token-live") }
        val webRemix = bodies.firstOrNull {
            it.obj("context")?.obj("client")?.str("clientName") == "WEB_REMIX"
        }
        assertNotNull(webRemix)
        val webClient = webRemix!!.obj("context")!!.obj("client")!!
        assertEquals("visitor-live", webClient.str("visitorData"))
        assertEquals(playerToken16, webClient.str("poToken"))
        assertEquals(playerToken16, webRemix.obj("serviceIntegrityDimensions")?.str("poToken"))
    }
}
