package com.tsf.music

import com.tsf.music.core.model.CollectionKind
import com.tsf.music.core.model.Track
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.core.network.resetSaavnMemosForTests
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * #78 — :app best-effort wrappers must rethrow CancellationException while
 * still degrading to honest empty fallbacks (and reporting them) for real
 * provider failures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class AppCancellationPropagationTest {

    @Before
    fun setUp() {
        TsfContainer.resetForTests()
        NetworkRuntime.onBestEffortFailure = null
        resetSaavnMemosForTests()
    }

    @After
    fun tearDown() {
        TsfContainer.resetForTests()
        NetworkRuntime.fetchImpl = null
        NetworkRuntime.onBestEffortFailure = null
        resetSaavnMemosForTests()
    }

    private suspend fun expectCancellation(label: String, block: suspend () -> Unit) {
        try {
            block()
            fail("$label swallowed CancellationException")
        } catch (c: CancellationException) {
            assertEquals("cancelled-$label", c.message)
        }
    }

    @Test
    fun loadHomeSuggestionsLoadCollectionAndOnboardingSearchPropagateCancellation() = runBlocking {
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        val reported = mutableListOf<String>()
        NetworkRuntime.onBestEffortFailure = { stage, _ -> reported.add(stage) }
        var calls = 0
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ ->
            calls += 1
            throw CancellationException("cancelled-$calls")
        }

        expectCancellation("1") { runtime.homeSource.loadHome() }
        expectCancellation("2") { runtime.searchSource.suggestions("arijit") }
        expectCancellation("3") {
            runtime.crateSource.loadCollection(CollectionKind.ALBUM, "album-1", "Album One")
        }
        expectCancellation("4") { onboardingSearchArtistNames(runtime.catalog, "arijit") }
        expectCancellation("5") { onboardingTrendingArtistNames(runtime.catalog) }

        assertEquals(5, calls)
        assertTrue("cancellation must not be reported as best-effort failure: $reported", reported.isEmpty())
    }

    @Test
    fun realProviderFailuresStillUseHonestFallbacksAndReportStages() = runBlocking {
        val runtime = TsfContainer.init(RuntimeEnvironment.getApplication())
        val reported = mutableListOf<String>()
        NetworkRuntime.onBestEffortFailure = { stage, _ -> reported.add(stage) }
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ -> throw IOException("provider down") }

        assertTrue(runtime.searchSource.suggestions("arijit").isEmpty())
        val failingCatalog = object : com.tsf.music.core.mindbeat.CatalogApi {
            override suspend fun search(query: String, limit: Int): List<Track> =
                throw IOException("catalog search down")
            override suspend fun artistTracks(artist: String, limit: Int): List<Track> =
                throw IOException("catalog artist down")
            override suspend fun trending(limit: Int): List<Track> =
                throw IOException("catalog trending down")
        }
        assertEquals(
            emptyList<String>(),
            onboardingSearchArtistNames(failingCatalog, "arijit"),
        )
        assertEquals(emptyList<String>(), onboardingTrendingArtistNames(failingCatalog))
        assertEquals(
            listOf("search.suggestions", "onboarding.search.artists", "onboarding.trending.artists"),
            reported,
        )
    }
}
