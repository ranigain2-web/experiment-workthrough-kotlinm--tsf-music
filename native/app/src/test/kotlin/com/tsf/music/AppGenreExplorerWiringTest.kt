package com.tsf.music

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.FetchResponse
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.core.network.clearArtistCachesForTests
import com.tsf.music.core.network.resetSaavnMemosForTests
import com.tsf.music.feature.core.components.ToastController
import java.net.URLDecoder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Issue #109 — production Genre Explorer must resolve its algorithmic search
 * through `AppCatalogApi.search`, which passes provider rows through
 * [com.tsf.music.core.model.SafetyFilter.filterClean] (A45 / F26).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33], qualifiers = "w411dp-h1400dp")
class AppGenreExplorerWiringTest {

    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(ComposeHostRule()).around(compose)

    // DES-ECB("38346591") of https://cdn.example.com/song_96.mp4
    private val encryptedUrl = "ID2ieOjCrwdZ1xQ7dJUnHIRTnJ7wtrF84nWBwalU1hKD8xWi/2ivew=="

    @Before
    fun setUp() {
        TsfContainer.resetForTests()
        NetworkRuntime.resetForTests()
        clearArtistCachesForTests()
        resetSaavnMemosForTests()
    }

    @After
    fun tearDown() {
        TsfContainer.resetForTests()
        NetworkRuntime.resetForTests()
        clearArtistCachesForTests()
        resetSaavnMemosForTests()
        NetworkRuntime.fetchImpl = null
    }

    private fun queryParams(url: String): Map<String, String> {
        val idx = url.indexOf('?')
        if (idx < 0) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in url.substring(idx + 1).split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val k = if (eq < 0) pair else pair.substring(0, eq)
            val v = if (eq < 0) "" else pair.substring(eq + 1)
            out[URLDecoder.decode(k, "UTF-8")] = URLDecoder.decode(v, "UTF-8")
        }
        return out
    }

    private fun row(
        id: String,
        title: String,
        artist: String,
        explicit: Boolean = false,
    ): String = buildString {
        append("""{"id":"$id","title":"$title","image":"https://cdn/150x150.jpg",""")
        append(""""encrypted_media_url":"$encryptedUrl","duration":"200",""")
        append(""""more_info":{"artistMap":{"primary_artists":[{"name":"$artist","id":"artist-$id"}]}""")
        if (explicit) append(""","explicit_content":"1"""")
        append("}}")
    }

    @Test
    fun productionGenreExplorerQueuesOnlyCleanRowsAndToastsResolvedCount() {
        val queries = mutableListOf<String>()
        val unsafeIds = setOf("saavn-explicit1", "saavn-blocked1")
        val body = """{"results":[
            ${row("clean1", "Clean Song", "Clean Artist")},
            ${row("explicit1", "Explicit Song", "Clean Artist", explicit = true)},
            ${row("blocked1", "Fuck Song", "Clean Artist")}
        ]}"""
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            val params = queryParams(url)
            if (params["__call"] == "search.getResults") {
                queries += params["q"].orEmpty()
                FetchResponse(200, body)
            } else {
                FetchResponse(200, "{}")
            }
        }

        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        val toast = ToastController()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PulseTheme {
                TsfGenreExplorerScreen(runtime = runtime, toast = toast, onBack = {})
            }
        }
        settle()
        compose.onNodeWithTag("genre-pop").performClick()
        awaitCondition(10_000, "queue populated and resolved toast shown") {
            runtime.audio.controller.ui.value.queue.isNotEmpty() &&
                toast.current != null
        }

        assertEquals(listOf("pop songs"), queries)
        val queuedIds = runtime.audio.controller.ui.value.queue.map { it.id }
        assertEquals(listOf("saavn-clean1"), queuedIds)
        assertFalse("explicit row must never be queued", queuedIds.any { it in unsafeIds })
        assertFalse("blocklisted row must never be queued", "saavn-blocked1" in queuedIds)
        assertNotNull(toast.current)
        assertEquals("POP · 1 SONGS", toast.current?.message)
    }

    @Test
    fun productionGenreExplorerReportsUnresolvedWhenQueueResolvesZeroRows() {
        val queries = mutableListOf<String>()
        // encrypted_media_url is present (so search mapping keeps the row) but
        // its ciphertext decrypts to a non-http value → mapped streamUrl is null.
        // buildPlayable cannot resolve it (no song.getDetails / no usable URL),
        // so PlayerControllerCore.playQueue returns 0 (D4 honest-failure path).
        val undecipherable = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        val body = """{"results":[
            {"id":"clean1","title":"Clean Song","image":"https://cdn/150x150.jpg",
             "encrypted_media_url":"$undecipherable","duration":"200",
             "more_info":{"artistMap":{"primary_artists":[{"name":"Clean Artist","id":"artist-clean1"}]}}}
        ]}"""
        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            val params = queryParams(url)
            if (params["__call"] == "search.getResults") {
                queries += params["q"].orEmpty()
                FetchResponse(200, body)
            } else {
                // no song.getDetails / no refresh path → unresolvable
                FetchResponse(200, "{}")
            }
        }

        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        val toast = ToastController()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PulseTheme {
                TsfGenreExplorerScreen(runtime = runtime, toast = toast, onBack = {})
            }
        }
        settle()
        compose.onNodeWithTag("genre-pop").performClick()
        awaitCondition(10_000, "unresolved toast shown") { toast.current != null }

        assertEquals(listOf("pop songs"), queries)
        // The row was a valid candidate, but nothing resolved into the engine.
        assertEquals(emptyList<String>(), runtime.audio.controller.ui.value.queue.map { it.id })
        assertNotNull(toast.current)
        assertEquals("COULD NOT START POP — NOTHING RESOLVED", toast.current?.message)
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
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
}
