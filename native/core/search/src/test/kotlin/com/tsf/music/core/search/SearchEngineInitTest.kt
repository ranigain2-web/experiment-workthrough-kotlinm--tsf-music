package com.tsf.music.core.search

import com.tsf.music.core.network.NetworkRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean

/**
 * P1 #37 — `initSearchEngine` must be a faithful port of
 * `src/api/music.ts:65-99`:
 *
 *   • default classifier vocab comes from MINDBEAT priors + ARTIST_SEEDS
 *   • recent searches seed the SymSpell lexicon
 *   • one shared in-flight init (concurrent callers await it)
 *   • a cancelled/failed init never poisons future calls
 */
class SearchEngineInitTest {
    private class InitDeps(
        private val recents: List<String> = emptyList(),
        private val onKvGet: suspend () -> Unit = {},
    ) : EngineDeps {
        override suspend fun <T> kvGet(key: String): T? {
            onKvGet()
            return null
        }

        override suspend fun kvSet(key: String, value: Any?) = Unit
        override suspend fun eventsSince(ts: Long): List<LearnEvent> = emptyList()
        override fun disabled(): Boolean = false
        override suspend fun recentSearches(): List<String> = recents
    }

    @BeforeEach
    fun setUp() {
        NetworkRuntime.resetForTests()
        resetSearchEngineInitForTests()
        resetLexiconForTests()
        registerArtistLexicon(emptyList())
        registerVibeVocab(emptyList())
    }

    @AfterEach
    fun tearDown() {
        resetSearchEngineInitForTests()
        resetLexiconForTests()
        clearSearchCaches()
        NetworkRuntime.resetForTests()
    }

    private suspend fun expectCancellation(block: suspend () -> Unit) {
        val thrown = try {
            block()
            null
        } catch (e: CancellationException) {
            e
        }
        assertNotNull(thrown, "expected CancellationException to propagate")
    }

    @Test
    @DisplayName("#37: fresh init seeds MOOD/GENRE priors, ARTIST_PRIORS + ARTIST_SEEDS, and recents")
    fun freshInitSeedsDefaultVocabAndRecents() = runBlocking {
        initSearchEngine(InitDeps(recents = listOf("kesariyaa")))

        // Default artist vocab: priors + seeds (no test-side registration).
        assertEquals("entity_artist", planSearch("arijit singh").kind)
        assertEquals("entity_artist", planSearch("badshah").kind)
        // Default vibe vocab: mood keys/words + genre keys.
        assertEquals("vibe", planSearch("sad").kind)
        assertEquals("vibe", planSearch("heartbreak").kind)
        assertEquals("vibe", planSearch("bollywood").kind)

        assertTrue(lexiconSize() > 0, "default init must build a non-empty lexicon")
        assertEquals("arijit", correctToken("arjit"))
        assertEquals("kesariyaa", correctToken("kesariya"))
    }

    @Test
    @DisplayName("#37: concurrent callers share one init and wait for it to finish")
    fun concurrentCallersAwaitSingleInit() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = async(Dispatchers.Default) {
            initSearchEngine(InitDeps(onKvGet = {
                entered.complete(Unit)
                release.await()
            }))
        }
        withTimeout(2_000) { entered.await() }

        val secondDone = AtomicBoolean(false)
        val second = async(Dispatchers.Default) {
            initSearchEngine()
            secondDone.set(true)
        }
        delay(150)
        assertFalse(secondDone.get(), "second init returned before the shared init completed")

        release.complete(Unit)
        withTimeout(2_000) { first.await() }
        withTimeout(2_000) { second.await() }
        assertTrue(secondDone.get())
        assertTrue(lexiconReady())
    }

    @Test
    @DisplayName("#37: a cancelled init does not poison the latch — the next init retries")
    fun cancelledInitDoesNotPoisonLatch() = runBlocking {
        expectCancellation {
            initSearchEngine(InitDeps(onKvGet = { throw CancellationException("kvGet-cancel") }))
        }

        initSearchEngine()
        assertTrue(lexiconReady(), "later init must rebuild after a cancelled one")
        assertEquals("entity_artist", planSearch("arijit singh").kind)
    }
}
