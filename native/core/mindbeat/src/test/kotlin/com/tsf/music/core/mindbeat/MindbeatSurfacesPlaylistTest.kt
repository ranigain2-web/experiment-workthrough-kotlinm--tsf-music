package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * Wave 4 L5c lock tests — C42 AI Playlist v2.
 *
 * Fixture catalog + 20-prompt corpus ported from `tests/ai/surfaces.test.ts`
 * and `tests/ai/corpus.ts` (`PROMPT_CORPUS`), plus regression locks for
 * P1 #4 (hunt floor), #5 (arc step bound) and #6 (variant modulo rotation).
 */
class MindbeatSurfacesPlaylistTest {
    private val fixtureArtists = listOf(
        "arijit singh", "shreya ghoshal", "pritam", "jubin nautiyal",
        "diljit dosanjh", "ap dhillon", "guru randhawa", "karan aujla",
        "eminem", "linkin park", "imagine dragons", "drake",
        "nusrat fateh ali khan", "kailash kher", "the weeknd", "kishore kumar",
    )

    private fun fixtureTrack(artist: String, i: Int, titleSuffix: String = ""): Track {
        val english = artist in setOf("the weeknd", "eminem", "linkin park", "imagine dragons", "drake")
        val first = artist.split(" ")[0]
        return Track(
            id = "fx-${artist.replace(Regex("\\s+"), "-")}-$i",
            title = "$first Track $i${if (titleSuffix.isEmpty()) "" else " $titleSuffix"}",
            artist = artist,
            artwork = "",
            duration = (200 + (i % 5) * 10).toDouble(),
            source = TrackSource.SAAVN,
            album = "$artist Album",
            previewOnly = false,
            language = if (english) "english" else "hindi",
            year = if (artist == "kishore kumar") 1985 else 2024,
        )
    }

    private val fixtures: List<Track> = fixtureArtists.flatMap { a ->
        (0 until 10).map { i -> fixtureTrack(a, i) }
    }

    private fun fixtureCatalog(): CatalogApi = object : CatalogApi {
        override suspend fun search(query: String, limit: Int): List<Track> {
            val lower = query.lowercase()
            val tokens = lower.split(Regex("\\s+")).filter { it.length > 2 }
            val scored = fixtures.map { t ->
                val hay = "${t.artist} ${t.title} ${t.album ?: ""} ${t.language ?: ""} ${t.year ?: ""}".lowercase()
                var s = 0
                for (w in tokens) if (hay.contains(w)) s += 2
                t to s
            }
            val hits = scored.filter { it.second > 0 }
                .sortedByDescending { it.second }
                .map { it.first }
            if (hits.isNotEmpty()) {
                // Round-robin across distinct artists for diversity, then cap.
                val byArtist = LinkedHashMap<String, MutableList<Track>>()
                for (t in hits) byArtist.getOrPut(t.artist) { mutableListOf() }.add(t)
                val out = mutableListOf<Track>()
                var i = 0
                while (out.size < limit) {
                    var added = false
                    for (arr in byArtist.values) {
                        if (i < arr.size) {
                            out.add(arr[i])
                            added = true
                            if (out.size >= limit) break
                        }
                    }
                    if (!added) break
                    i += 1
                }
                return out
            }
            val start = abs(query.length * 7) % fixtures.size
            return (fixtures.drop(start) + fixtures.take(start)).take(limit)
        }

        override suspend fun artistTracks(artist: String, limit: Int): List<Track> =
            fixtures.filter { it.artist == artist.lowercase() }.take(limit)

        override suspend fun trending(limit: Int): List<Track> = fixtures.take(limit)
    }

    private val corpus: List<Pair<String, List<String>>> = listOf(
        "sad but hopeful 90s Hindi for a long drive, no remixes" to listOf("remix"),
        "Punjabi gym bangers" to emptyList(),
        "chill gaane for late night drive" to emptyList(),
        "Arijit Singh heartbreak hits" to emptyList(),
        "90s Bollywood romantic classics" to emptyList(),
        "Eminem angry motivation" to emptyList(),
        "wedding dance party hindi" to emptyList(),
        "A R Rahman soulful classics" to emptyList(),
        "lofi beats for padhai" to emptyList(),
        "sufi calm meditation" to emptyList(),
        "English songs like Blinding Lights" to emptyList(),
        "happy punjabi morning playlist" to emptyList(),
        "devotional morning mantras" to emptyList(),
        "The Weeknd late night drive" to emptyList(),
        "old Kishore Kumar golden era" to emptyList(),
        "workout mix without sad songs" to listOf("sad"),
        "romantic dinner date hindi" to emptyList(),
        "focus coding instrumental" to emptyList(),
        "bina remix party hindi" to listOf("remix"),
        "sad songs for rainy day" to emptyList(),
    )

    @Test
    @DisplayName("C42: intent parser — negations first-class, Hinglish, multi-mood, word boundaries, synonym negation")
    fun c42IntentParser() {
        val rich = parseIntent("sad but hopeful 90s Hindi for a long drive, no remixes")
        assertTrue(rich.negations.any { it.contains("remix") }, "no remixes must bind negation")
        assertTrue(rich.moods.contains("sad"))
        assertTrue(rich.moods.contains("hopeful"))
        assertTrue(rich.languages.contains("hindi"))
        assertTrue(rich.eras.contains("90s"))
        assertTrue(rich.activities.contains("commute"))

        assertTrue(parseIntent("chill gaane for late night drive").moods.contains("chill"))
        val gym = parseIntent("gym ke liye punjabi bangers")
        assertTrue(gym.activities.contains("workout"))
        assertTrue(gym.languages.contains("punjabi"))
        assertTrue(parseIntent("padhai ke liye focus gaane").activities.contains("focus"))

        assertEquals(2, parseIntent("sad but hopeful songs").moods.size)

        // R6 / R6b / R13 / R14 / R15.
        val bina = parseIntent("bina remix party hindi")
        assertTrue(bina.negations.any { it.contains("remix") })
        assertTrue(bina.languages.contains("hindi"))
        assertTrue(bina.moods.contains("party"))
        val noHindi = parseIntent("english songs, no hindi")
        assertTrue(noHindi.languages.contains("english"))
        assertFalse(noHindi.languages.contains("hindi"))
        val midNeg = parseIntent("no sad songs party english")
        assertFalse(midNeg.moods.contains("sad"))
        assertTrue(midNeg.moods.contains("party"))
        assertTrue(midNeg.languages.contains("english"))
        val compound = parseIntent("workout mix without sad songs")
        assertTrue(compound.activities.contains("workout"))
        assertFalse(compound.moods.contains("sad"))
        assertTrue(compound.energyTarget == null || compound.energyTarget > 0.5)
        val noBollywood = parseIntent("party songs no bollywood")
        assertTrue(noBollywood.moods.contains("party"))
        assertFalse(noBollywood.languages.contains("hindi"))

        // R7: word boundaries.
        assertFalse(parseIntent("madhuri dixit hits").moods.contains("angry"))
        assertFalse(parseIntent("deepika padukone songs").activities.contains("focus"))

        // Caps: artists ≤4, moods ≤3, genres ≤3, languages ≤2, eras ≤1, activities ≤2.
        val cap = parseIntent("arijit singh pritam eminem drake adele happy sad chill romantic party workout focus hindi punjabi tamil english 90s 80s")
        assertTrue(cap.artists.size <= 4)
        assertTrue(cap.moods.size <= 3)
        assertTrue(cap.genres.size <= 3)
        assertTrue(cap.languages.size <= 2)
        assertTrue(cap.eras.size <= 1)
        assertTrue(cap.activities.size <= 2)
        assertTrue((cap.energyTarget ?: 0.5) in 0.05..0.95)
    }

    @Test
    @DisplayName("C42: planHunts always issues 5–8 deduped queries even for short prompts")
    fun c42PlanHuntsFloorAndCap() {
        val prompts = listOf(
            "sad songs", "arijit singh", "lofi", "party songs", "sad but hopeful 90s Hindi for a long drive, no remixes",
            "Arijit Singh heartbreak hits, no remixes", "workout mix without sad songs",
        )
        for (prompt in prompts) {
            val hunts = planHunts(parseIntent(prompt))
            assertTrue(hunts.size in 5..8, "'$prompt' produced ${hunts.size} hunts: $hunts")
            assertEquals(hunts.size, hunts.map { it.lowercase().trim() }.distinct().size, "duplicate hunts for '$prompt'")
            assertTrue(hunts.all { it.isNotBlank() })
        }
        val artist = planHunts(parseIntent("Arijit Singh heartbreak hits, no remixes"))
        assertTrue(artist.first().lowercase().contains("arijit singh"))
        assertTrue(artist.size <= 8)
    }

    @Test
    @DisplayName("C42: negation gate is P0 — no remixes / bina remix never survive to output (morphology-aware)")
    fun c42NegationGateEndToEnd() = runBlocking {
        val remixBait = fixtures.mapIndexed { i, t ->
            if (i % 3 == 0) t.copy(id = "fx-remix-$i", title = "${t.title} Remix") else t
        }
        val catalog = object : CatalogApi {
            override suspend fun search(query: String, limit: Int): List<Track> {
                val lower = query.lowercase()
                return remixBait.filter { lower.contains(it.artist.lowercase()) }.take(limit)
            }

            override suspend fun artistTracks(artist: String, limit: Int): List<Track> = emptyList()
            override suspend fun trending(limit: Int): List<Track> = emptyList()
        }
        val result = generatePlaylistV2(catalog, "Arijit Singh sad songs, no remixes")
        assertTrue(result.tracks.isNotEmpty())
        for (t in result.tracks) {
            assertFalse(Regex("remix", RegexOption.IGNORE_CASE).containsMatchIn(t.title))
        }

        // "no remixes" blocks singular "Remix" in title even with mixed bait.
        val bait = fixtures.take(12).mapIndexed { i, t ->
            if (i % 3 == 0) t.copy(id = "fx-r-$i", title = "${t.title} Remix") else t
        }
        val catalog2 = object : CatalogApi {
            override suspend fun search(query: String, limit: Int): List<Track> {
                val tokens = query.lowercase().split(Regex("\\s+")).filter { it.length > 2 }
                val hits = bait.filter { t ->
                    tokens.any { "${t.artist} ${t.title}".lowercase().contains(it) }
                }
                return (if (hits.isNotEmpty()) hits else bait).take(limit)
            }

            override suspend fun artistTracks(artist: String, limit: Int): List<Track> = emptyList()
            override suspend fun trending(limit: Int): List<Track> = emptyList()
        }
        val r2 = generatePlaylistV2(catalog2, "bina remix party hindi")
        assertTrue(r2.tracks.isNotEmpty())
        assertTrue(r2.tracks.all { !Regex("remix", RegexOption.IGNORE_CASE).containsMatchIn(it.title) })

        // 20-prompt corpus: every prompt yields a playlist; every banned token is honored.
        val fixtureCatalog = fixtureCatalog()
        var nonEmpty = 0
        for ((prompt, bannedList) in corpus) {
            val r = generatePlaylistV2(fixtureCatalog, prompt)
            if (r.tracks.isNotEmpty()) nonEmpty += 1
            for (t in r.tracks) {
                for (banned in bannedList) {
                    assertFalse(
                        "${t.title} ${t.album ?: ""}".lowercase().contains(banned.lowercase()),
                        "'$prompt' leaked banned '$banned': ${t.title}",
                    )
                }
            }
        }
        assertTrue(nonEmpty >= 18, "only $nonEmpty/20 corpus prompts yielded a playlist")
    }

    @Test
    @DisplayName("C42: 20-prompt corpus — ≥16/20 reach the 18-track floor and artist caps/ordering hold")
    fun c42CorpusFloorAndPolish() = runBlocking {
        val catalog = fixtureCatalog()
        var reached = 0
        for ((prompt, _) in corpus) {
            val result = generatePlaylistV2(catalog, prompt)
            if (result.tracks.size >= 18) reached += 1
        }
        assertTrue(reached >= 16, "only $reached/20 corpus prompts reached the 18-track floor")

        val result = generatePlaylistV2(catalog, "arijit singh diljit dosanjh eminem hits")
        assertTrue(result.tracks.isNotEmpty())
        val perArtist = result.tracks.groupingBy { it.artist }.eachCount()
        for ((artist, n) in perArtist) {
            assertTrue(n <= 5, "$artist appeared $n times")
        }
        for (i in 2 until result.tracks.size) {
            val a = result.tracks[i - 2].artist
            val b = result.tracks[i - 1].artist
            val c = result.tracks[i].artist
            assertFalse(a == b && b == c, "3 consecutive tracks by $a at $i")
        }
        // Corpus metadata artist expectations (≥5 rows ⇒ one expected artist present).
        val punjabi = generatePlaylistV2(catalog, "Punjabi gym bangers")
        if (punjabi.tracks.size >= 5) {
            val expected = setOf("diljit dosanjh", "ap dhillon", "guru randhawa", "karan aujla")
            assertTrue(punjabi.tracks.any { it.artist.lowercase() in expected }, "Punjabi gym bangers missed expected artists: ${punjabi.tracks.map { it.artist }.distinct()}")
        }
        val arijit = generatePlaylistV2(catalog, "Arijit Singh heartbreak hits")
        assertTrue(arijit.tracks.any { it.artist.lowercase().contains("arijit singh") })
    }

    @Test
    @DisplayName("C42: polish enforces adjacent energy step ≤0.25 whenever a feasible ordering exists")
    fun c42PolishEnergyStepBound() {
        // Pin synthetic features so energies are exact regardless of baked-table state.
        val energies = linkedMapOf(
            "low-1" to 0.20, "low-2" to 0.30, "mid-1" to 0.45,
            "mid-2" to 0.55, "high-1" to 0.80,
        )
        val rows = linkedMapOf<String, BakedFeatures>()
        val tracks = energies.entries.map { (id, e) ->
            val artist = "step-artist-$id"
            val title = "Step Track $id"
            rows[recordingKeyOf(title, artist)] = BakedFeatures(e = e, v = 0.5, d = 0.5)
            Track(
                id = id, title = title, artist = artist, artwork = "",
                duration = 200.0, source = TrackSource.SAAVN, album = "Step Album",
                language = "hindi", year = 2024,
            )
        }
        setFeatureTableForTests(MapFeatureTable("test", "2026-01-01", rows))
        try {
            val intent = parseIntent("sad songs")
            val items = scorePool(tracks, intent, tracks.mapIndexed { i, t -> t.id to i }.toMap())
            val out = polish(items, intent)
            assertEquals(5, out.size)
            for (i in 1 until out.size) {
                val a = estimateFeatures(artist = out[i - 1].artist, title = out[i - 1].title).energy
                val b = estimateFeatures(artist = out[i].artist, title = out[i].title).energy
                assertTrue(
                    abs(b - a) <= Cadence.AI_MAX_ENERGY_STEP + 1e-9,
                    "step $i ($a -> $b) exceeded 0.25 in ${out.map { it.id }}",
                )
            }
        } finally {
            resetFeatureTableForTests()
        }
    }

    @Test
    @DisplayName("C42: regenerate rotates pool head 3·variant modulo pool size (variant 11 == variant 1)")
    fun c42VariantRotationModulo() = runBlocking {
        val pool = (0 until 30).map { i ->
            Track(
                id = "pool-$i",
                title = "Pool Song $i",
                artist = "pool artist ${i % 6}",
                artwork = "",
                duration = 200.0,
                source = TrackSource.SAAVN,
                album = "Pool Album",
                language = "hindi",
                year = 2024,
            )
        }
        val catalog = object : CatalogApi {
            override suspend fun search(query: String, limit: Int): List<Track> {
                // Two hunts cover overlapping windows so the deduped pool
                // reaches 30 tracks despite the 20-row search cap.
                val offset = when (query) {
                    "arijit singh" -> 0
                    "top hits" -> 10
                    else -> 0
                }
                return pool.drop(offset).take(limit)
            }
            override suspend fun artistTracks(artist: String, limit: Int): List<Track> = pool.take(limit)
            override suspend fun trending(limit: Int): List<Track> = pool.take(limit)
        }
        val v0 = generatePlaylistV2(catalog, "arijit singh hits", variant = 0)
        val v1 = generatePlaylistV2(catalog, "arijit singh hits", variant = 1)
        val v11 = generatePlaylistV2(catalog, "arijit singh hits", variant = 11)
        assertEquals(v1.tracks.map { it.id }, v11.tracks.map { it.id }, "variant 11 must equal variant 1 (33 % 30 == 3)")
        assertNotEquals(v0.tracks.map { it.id }, v11.tracks.map { it.id }, "variant 11 must not alias variant 0")
        assertNotEquals(v0.tracks.take(5).map { it.id }, v1.tracks.take(5).map { it.id })
    }

    @Test
    @DisplayName("C42: narrate uses the name bank and reports TSF AI; stage callback runs all 5 phases")
    fun c42NarrateAndStages() = runBlocking {
        val catalog = fixtureCatalog()
        val stages = mutableListOf<String>()
        val sad = generatePlaylistV2(catalog, "sad hindi heartbreak", onStage = { stages.add(it.phase) })
        assertTrue(Regex("\\b(dard|aansu|heartbreak|nostalgia|bittersweet|broken strings)\\b", RegexOption.IGNORE_CASE).containsMatchIn(sad.name), sad.name)
        assertTrue(sad.description.contains("TSF AI"))
        val gym = generatePlaylistV2(catalog, "punjabi gym bangers")
        assertTrue(Regex("beast|pump|hustle|balle|nachle", RegexOption.IGNORE_CASE).containsMatchIn(gym.name), gym.name)
        assertEquals(listOf("understanding", "hunting", "curating", "polishing", "narrating", "done"), stages)
    }
}
