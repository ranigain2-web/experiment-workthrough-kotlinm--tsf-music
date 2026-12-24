package com.tsf.music

import com.tsf.music.core.database.KeyValueStore
import com.tsf.music.core.database.TsfStore
import com.tsf.music.core.mindbeat.CatalogApi
import com.tsf.music.core.mindbeat.SessionBrain
import com.tsf.music.core.mindbeat.SurfaceCtx
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.FetchResponse
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.core.network.clearArtistCachesForTests
import com.tsf.music.core.network.resetSaavnMemosForTests
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.URLDecoder

/**
 * Issue #110 — production `AppHomeSource` must prime a fresh `EndlessFeedPager`
 * with the loaded home edition (trending songs + newReleases/charts albums)
 * and drop the old pager on pull-to-refresh so its cursor/page ledger cannot
 * continue the previous feed (F17/A35).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class AppHomeFeedWiringTest {

    private val now = 1_750_000_000_000L

    // DES-ECB("38346591") of https://cdn.example.com/song_96.mp4
    private val encryptedUrl = "ID2ieOjCrwdZ1xQ7dJUnHIRTnJ7wtrF84nWBwalU1hKD8xWi/2ivew=="

    private class MemoryKv : KeyValueStore {
        private val map = LinkedHashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun set(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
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

    private fun row(id: String, title: String, artist: String): String = buildString {
        append("""{"id":"$id","title":"$title","image":"https://cdn/150x150.jpg",""")
        append(""""encrypted_media_url":"$encryptedUrl","duration":"200",""")
        append(""""more_info":{"artistMap":{"primary_artists":[{"name":"$artist","id":"artist-$id"}]}}}""")
    }

    private fun albumJson(id: String, title: String): String =
        """{"id":"$id","title":"$title","image":"https://cdn/150x150.jpg","subtitle":"Album Artist","song_count":10}"""

    private fun buildSource(): AppHomeSource {
        val catalog = AppCatalogApi()
        val flag = BrainFlag().also { it.disabled = true }
        val session = SessionBrain(now)
        val profile = MutableStateFlow(emptyProfile(now))
        return AppHomeSource(
            store = TsfStore(MemoryKv(), now = { now }),
            catalog = catalog,
            profile = profile,
            session = session,
            brainFlag = flag,
            kv = MemoryKv(),
            surfaceCtx = { days ->
                SurfaceCtx(
                    api = catalog,
                    profile = profile.value,
                    session = session.state,
                    now = now,
                    listens = emptyList(),
                    banditArms = emptyMap(),
                    disabled = true,
                )
            },
        )
    }

    @Before
    fun setUp() {
        NetworkRuntime.resetForTests()
        clearArtistCachesForTests()
        resetSaavnMemosForTests()
    }

    @After
    fun tearDown() {
        NetworkRuntime.fetchImpl = null
        NetworkRuntime.resetForTests()
        clearArtistCachesForTests()
        resetSaavnMemosForTests()
    }

    @Test
    fun productionHomePrimesFreshPagerAndRefreshResetsCursorAndPrimeSet() = runBlocking {
        val songPageRequests = mutableListOf<Int>()
        val albumPageRequests = mutableListOf<Int>()
        val fixedSongRows = (1..5).map { row("tr$it", "Trending Track $it", "Trending Artist $it") }
        val chartsJson =
            """[{"id":"chart1","title":"Top Chart","image":"https://cdn/150x150.jpg","count":5,"more_info":{"firstname":"TSF"}},{"id":"chart2","title":"Second Chart","image":"https://cdn/150x150.jpg","count":4,"more_info":{"firstname":"TSF"}}]"""
        val homepageJson = """{
            "new_albums":[${albumJson("fixedNew", "Fixed New Album")}],
            "featured_playlists":[{"id":"fixedFeat","listid":"fixedFeat","title":"Fixed Featured","subtitle":"Editors","count":8,"image":"https://cdn/150x150.jpg"}]
        }"""
        val fixedAlbumIds = listOf("fixedNew", "fixedFeat", "chart1", "chart2")

        NetworkRuntime.fetchImpl = FetchFn { url, _, _ ->
            val params = queryParams(url)
            when (params["__call"]) {
                "content.getCharts" -> FetchResponse(200, chartsJson)
                "content.getHomepageData" -> FetchResponse(200, homepageJson)
                "playlist.getDetails" -> {
                    val id = params["listid"].orEmpty()
                    val rows = when {
                        id == "chart1" -> fixedSongRows.joinToString(",")
                        id.startsWith("al-p") -> row("fresh-$id", "Album Track $id", "Album Artist")
                        else -> row("fixed-track-$id", "Fixed Shelf Track $id", "Fixed Artist")
                    }
                    FetchResponse(200, """{"list":[$rows]}""")
                }
                "search.getResults" -> {
                    val page = params["p"]?.toIntOrNull() ?: 1
                    songPageRequests += page
                    val rows = mutableListOf<String>()
                    if (page == 1) rows += fixedSongRows
                    rows += (1..6).map { row("p$page-$it", "Page $page Song $it", "Page $page Artist") }
                    FetchResponse(200, """{"results":[${rows.joinToString(",")}]}""")
                }
                "search.getAlbumResults" -> {
                    val page = params["p"]?.toIntOrNull() ?: 1
                    albumPageRequests += page
                    val rows = mutableListOf<String>()
                    if (page == 1) rows += fixedAlbumIds.map { albumJson(it, "Fixed Album $it") }
                    rows += (1..4).map { albumJson("al-p$page-$it", "Fresh Album $page-$it") }
                    FetchResponse(200, """{"results":[${rows.joinToString(",")}]}""")
                }
                else -> FetchResponse(200, "{}")
            }
        }

        val source = buildSource()
        val home = source.loadHome()
        assertEquals(
            "home edition carries the fixed trending tracks",
            (1..5).map { "saavn-tr$it" },
            home.trending.map { it.id },
        )
        assertTrue("newReleases carries homepage new album", home.newReleases.any { it.id == "fixedNew" })
        assertTrue("newReleases carries featured playlist", home.newReleases.any { it.id == "fixedFeat" })
        assertTrue("charts shelf carries fetched charts", home.charts.map { it.id }.containsAll(listOf("chart1", "chart2")))

        val firstSongs = source.loadFeedPage(0)
        assertEquals(
            "first feed page must skip primed trending tracks and return page-1 fresh songs",
            (1..6).map { "saavn-p1-$it" },
            firstSongs.tracks.map { it.id },
        )
        assertFalse("fixed trending rows never repeat in the feed", firstSongs.tracks.any { it.id.startsWith("saavn-tr") })

        val firstAlbums = source.loadFeedPage(1)
        assertEquals(
            "first album feed page must skip primed newReleases/charts albums",
            (1..4).map { "saavn-fresh-al-p1-$it" }.toSet(),
            firstAlbums.tracks.map { it.id }.toSet(),
        )
        assertFalse(
            "fixed-shelf album tracks never repeat in the feed",
            firstAlbums.tracks.any { it.id.contains("fixed") || it.id.startsWith("saavn-tr") },
        )

        val refreshed = source.refreshHome()
        assertEquals(
            "refresh reloads the home edition",
            (1..5).map { "saavn-tr$it" },
            refreshed.trending.map { it.id },
        )

        val afterRefreshSongs = source.loadFeedPage(0)
        assertEquals(
            "refresh must discard the old pager cursor and restart at page 1 with a freshly primed pager",
            (1..6).map { "saavn-p1-$it" },
            afterRefreshSongs.tracks.map { it.id },
        )
        assertFalse(
            "refreshed first feed page must not repeat fixed-shelf tracks",
            afterRefreshSongs.tracks.any { it.id.startsWith("saavn-tr") },
        )

        val afterRefreshAlbums = source.loadFeedPage(1)
        assertEquals(
            "refreshed pager primes fresh edition albums and restarts album page 1",
            (1..4).map { "saavn-fresh-al-p1-$it" }.toSet(),
            afterRefreshAlbums.tracks.map { it.id }.toSet(),
        )
        assertFalse(
            "refreshed album feed page must not repeat fixed-shelf albums",
            afterRefreshAlbums.tracks.any { it.id.contains("fixed") || it.id.startsWith("saavn-tr") },
        )
        assertEquals("song fetches must restart at page 1 after refresh", listOf(1, 1), songPageRequests)
        assertEquals("album fetches must restart at page 1 after refresh", listOf(1, 1), albumPageRequests)
    }
}
