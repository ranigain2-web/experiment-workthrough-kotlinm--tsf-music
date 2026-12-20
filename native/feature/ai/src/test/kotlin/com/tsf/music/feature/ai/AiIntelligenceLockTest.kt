package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.Boundaries
import com.tsf.music.core.mindbeat.Clusters
import com.tsf.music.core.mindbeat.Corrections
import com.tsf.music.core.mindbeat.ExplorationState
import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.PreferenceMoment
import com.tsf.music.core.mindbeat.ProxyStats
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.TempoDist
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.SourceSurface
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.Calendar

/** Deterministic fixtures — fixed local noon, no live clock, no mocks of shipped logic. */
private fun fixedNow(): Long = Calendar.getInstance().apply {
    clear()
    set(2026, 5, 15, 12, 0, 0) // 2026-06-15 local noon (DST-safe anchor)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis

private fun atHour(now: Long, hour: Int, daysAgo: Int): Long {
    val cal = Calendar.getInstance().apply { timeInMillis = now - daysAgo * 86_400_000L }
    cal.set(Calendar.HOUR_OF_DAY, hour)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    return cal.timeInMillis
}

private fun localMidnightOf(now: Long): Long = Calendar.getInstance().apply {
    timeInMillis = now
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis

private fun listen(
    id: String,
    title: String?,
    artist: String,
    ts: Long,
    listenedMs: Double,
    energy: Double = 0.5,
    valence: Double = 0.5,
    year: Int? = null,
): ListenRecord = ListenRecord(
    trackId = id,
    artist = artist,
    title = title,
    year = year,
    energy = energy,
    valence = valence,
    sessionId = "s1",
    surface = SourceSurface.USER_QUEUE,
    startedTs = ts,
    listenedMs = listenedMs,
    durationMs = 210_000.0,
    completionRatio = 0.9,
    grade = ListenGrade.COMPLETED,
    wasRecommended = false,
    explorationSlot = false,
)

private fun profile(
    artists: Map<String, Double> = emptyMap(),
    genres: Map<String, Double> = emptyMap(),
    energy: Double = 0.62,
    valence: Double = 0.48,
): TasteProfile = TasteProfile(
    builtAt = 1L,
    sessionCount = 3,
    artists = LinkedHashMap(artists.mapValues { AffinityEntry(it.value, 1000L, 3) }),
    genres = LinkedHashMap(genres.mapValues { AffinityEntry(it.value, 1000L, 3) }),
    languages = LinkedHashMap(),
    eras = LinkedHashMap(),
    proxy = ProxyStats(
        PreferenceMoment(energy, 0.2),
        PreferenceMoment(valence, 0.2),
        TempoDist(0.3, 0.5, 0.2),
    ),
    daypart = LinkedHashMap(),
    activities = LinkedHashMap(),
    skipProfiles = LinkedHashMap(),
    coplayTracks = LinkedHashMap(),
    coplayArtists = LinkedHashMap(),
    flowTracks = LinkedHashMap(),
    clusters = Clusters(),
    exploration = ExplorationState(0.2, 0, 0, 0L, 0),
    corrections = Corrections(),
    boundaries = Boundaries(),
)

class AiIntelligenceLockTest {

    // ── F21 · The Audit: local rewind (src/ai/wrapped.ts) ─────────────────

    @Test
    @DisplayName("F21 · 30-second stream boundary and honest 9/10 floor")
    fun wrapped30SecondRuleAndHonestFloor() {
        val now = fixedNow()
        val short = listen("a", "A", "X", atHour(now, 12, 1), 29_000.0)
        val exact = listen("b", "B", "X", atHour(now, 12, 1), 30_000.0)
        assertNull(buildWrapped(listOf(short), 30, now), "a 29s listen is not a stream")

        val filler = (0 until 9).map { listen("f$it", "F$it", "Y", atHour(now, 12, 1), 60_000.0) }
        val w = buildWrapped(listOf(short, exact) + filler, 30, now)!!
        assertEquals(10, w.streams, "29s excluded, 30s included")
        assertNotEquals("A", w.topTrack?.title, "the sub-30s row never enters rankings")

        val nine = (0 until 9).map { listen("n$it", "N$it", "X", atHour(now, 12, 1), 60_000.0) }
        assertNull(buildWrapped(nine, 30, now), "9 streams is an honest cold start")
    }

    @Test
    @DisplayName("F21 · range window excludes 31-day-old listens")
    fun wrappedRangeWindow() {
        val now = fixedNow()
        val old = listen("old", "Old", "OldArtist", atHour(now, 12, 31), 60_000.0)
        val fresh = (0 until 10).map { listen("t$it", "T$it", "Y", atHour(now, 12, 1), 60_000.0) }
        val w = buildWrapped(listOf(old) + fresh, 30, now)!!
        assertEquals("Y", w.topArtist!!.artist)
        assertFalse(w.topTracks.any { it.title == "Old" })
    }

    @Test
    @DisplayName("F21 · top lists rank by plays desc then name asc")
    fun wrappedDeterministicRanks() {
        val now = fixedNow()
        val listens = (0 until 6).map { listen("z", "Zed", "Beta", atHour(now, 12, 1), 60_000.0) } +
            (0 until 6).map { listen("y", "Yak", "Alpha", atHour(now, 12, 1), 60_000.0) }
        val w = buildWrapped(listens, 30, now)!!
        assertEquals("Alpha", w.topArtist!!.artist, "6-6 tie breaks by artist name")
        assertEquals("Yak", w.topTrack!!.title, "6-6 tie breaks by track title")
        assertEquals(w, buildWrapped(listens, 30, now), "pure function of its inputs")
    }

    @Test
    @DisplayName("F21 · midnight window pins both edges and stays honest when empty")
    fun wrappedMidnightEdges() {
        val now = fixedNow()
        val day = (0 until 11).map { listen("d$it", "Day$it", "Day Artist", atHour(now, 12, 0), 60_000.0) }
        val mids = listOf(
            listen("m0", "Midnight Zero", "Night", atHour(now, 0, 0), 60_000.0),
            listen("m2", "Night Two", "Night", atHour(now, 2, 0), 60_000.0),
            listen("m3", "Night Three", "Night", atHour(now, 3, 0), 60_000.0),
            listen("m4", "Four AM", "Night", atHour(now, 4, 0), 60_000.0),
        )
        val w = buildWrapped(day + mids, 30, now)!!
        assertEquals("Midnight Zero", w.midnight!!.title, "00:00-03:59 in, 04:00 out")
        assertFalse(w.topTracks.any { it.title == "Four AM" })

        val onlyDay = buildWrapped(day, 30, now)!!
        assertNull(onlyDay.midnight, "no midnight listening reports null, never fake zeros")
    }

    @Test
    @DisplayName("F21 · aura closed set, split boundary, and NaN fallback")
    fun wrappedAuraVocabulary() {
        assertEquals(AuraLabel.GOLDEN_HOUR, auraFor(0.9, 0.9))
        assertEquals(AuraLabel.RED_LINE, auraFor(0.9, 0.2))
        assertEquals(AuraLabel.SOFT_LANDING, auraFor(0.2, 0.9))
        assertEquals(AuraLabel.DEEP_FOG, auraFor(0.2, 0.2))
        assertEquals(AuraLabel.GOLDEN_HOUR, auraFor(0.5, 0.5), "split counts as the high side")
        assertEquals(AuraLabel.GOLDEN_HOUR, auraFor(Double.NaN, 0.9), "NaN falls back to the split")
        assertEquals(AuraLabel.SOFT_LANDING, auraFor(0.2, Double.NaN))

        val now = fixedNow()
        val garbage = (0 until 10).map {
            listen("g$it", "G$it", "X", atHour(now, 12, 1), 60_000.0, Double.NaN, 0.1)
        }
        val w = buildWrapped(garbage, 30, now)!!
        assertEquals(AuraLabel.DEEP_FOG, w.aura!!.label, "garbage rows never fake GOLDEN_HOUR")
    }

    @Test
    @DisplayName("F21 · streak counts consecutive active days and carries its own end")
    fun wrappedStreak() {
        val now = fixedNow()
        val listens = (0..2).map { listen("t$it", "T", "X", atHour(now, 12, it), 60_000.0) } +
            (0 until 7).map { listen("f$it", "F$it", "Y", atHour(now, 12, 1), 60_000.0) }
        val w = buildWrapped(listens, 30, now)!!
        assertEquals(3, w.streakDays, "today, yesterday, 2 days ago — the gap ends it")
        assertNotNull(w.streakEndTs)
        // TS anchors the walk at the LAST ACTIVE day at noon (DST-safe);
        // here that is today, never the day precision used by the DNA code.
        assertEquals(atHour(now, 12, 0), w.streakEndTs!!)
    }

    @Test
    @DisplayName("F21 · null titles never enter track/midnight aggregates (P0 compile regression)")
    fun wrappedNullTitleIsNotFabricated() {
        val now = fixedNow()
        val titled = (0 until 9).map { listen("t$it", "T$it", "X", atHour(now, 12, 1), 60_000.0) }
        val untitled = (0 until 3).map { listen("u$it", null, "Ghost", atHour(now, 0, 1), 60_000.0) }
        val w = buildWrapped(titled + untitled, 30, now)!!
        assertEquals(12, w.streams, "every 30s+ listen counts as a stream")
        assertEquals("X", w.topArtist!!.artist)
        assertNull(w.midnight, "TS `if (l.title)` excludes untitled rows from midnight")
        assertTrue(w.topTracks.all { it.title.isNotEmpty() }, "no empty/fabricated titles")
        assertFalse(w.topTracks.any { it.title == "Ghost" })
    }

    // ── F22 · Taste DNA (src/ai/tasteDna.ts) ───────────────────────────────

    @Test
    @DisplayName("F22 · encode/decode round-trip is lossless including Hindi artists")
    fun dnaRoundTrip() {
        val now = fixedNow()
        val dna = buildTasteDna(
            profile(
                artists = mapOf("arijit singh" to 4.219, "pritam" to 2.0, "श्रेया घोषाल" to 0.7),
                genres = mapOf("bollywood" to 3.0),
            ),
            now,
        )
        val code = encodeTasteDna(dna)
        assertEquals(dna, decodeTasteDna(code))
        assertTrue(code.none { it == '+' || it == '/' || it == '=' }, "base64url, no padded/unsafe digits")
    }

    @Test
    @DisplayName("F22 · payload is aggregates only — closed key set, no raw events or URLs")
    fun dnaPayloadPrivacy() {
        val dna = buildTasteDna(profile(artists = mapOf("arijit singh" to 4.2)), fixedNow())
        val raw = bytesToUtf8(b64urlToBytes(encodeTasteDna(dna)))
        for (key in listOf("\"v\"", "\"artists\"", "\"genres\"", "\"energy\"", "\"valence\"", "\"at\"")) {
            assertTrue(raw.contains(key), "closed key $key present")
        }
        for (leak in listOf("trackId", "session", "url", "http", "startedTs", "device")) {
            assertFalse(raw.contains(leak, ignoreCase = true), "no $leak in shareable DNA")
        }
        assertEquals(dna.at, localMidnightOf(fixedNow()), "build date has day precision only")
    }

    @Test
    @DisplayName("F22 · corrupt, blank, and wrong-version codes decode to null")
    fun dnaHonestDecodeFailure() {
        val dna = buildTasteDna(profile(artists = mapOf("arijit singh" to 4.2)), fixedNow())
        assertNull(decodeTasteDna(null))
        assertNull(decodeTasteDna(""))
        assertNull(decodeTasteDna("   "))
        assertNull(decodeTasteDna("%%%not-base64%%%"))
        assertNull(decodeTasteDna(encodeTasteDna(dna.copy(v = 99))))
        val noisy = encodeTasteDna(dna).chunked(4).joinToString("\n")
        assertEquals(dna, decodeTasteDna(noisy), "copy/paste whitespace tolerated")
    }

    @Test
    @DisplayName("F22 · build excludes __mood buckets and bounds both lists")
    fun dnaBuildBoundsAndMoodExclusion() {
        val many = (0 until 30).associate { "a$it" to (it + 0.5) }
        val p = profile(
            artists = many,
            genres = mapOf("__mood_calm" to 9.9, "bollywood" to 3.0, "pop" to 1.4),
        )
        val dna = buildTasteDna(p, fixedNow())
        assertEquals(20, dna.artists.size, "ARTIST_COUNT cap")
        assertEquals(2, dna.genres.size, "__mood excluded, GENRE_COUNT cap honoured")
        assertFalse(dna.genres.any { it.n.startsWith("__") })
        assertEquals("a29", dna.artists.first().n, "weight desc then name asc")
        assertEquals(localMidnightOf(fixedNow()), dna.at)
    }

    @Test
    @DisplayName("F22 · computeBlend is deterministic with truthful shared and bridge sets")
    fun dnaBlendDeterminism() {
        val mine = TasteDna(
            1,
            listOf(DnaArtist("Arijit Singh", 4.2), DnaArtist("Pritam", 2.0)),
            listOf(DnaArtist("bollywood", 3.0)), 0.62, 0.48, 100L,
        )
        val theirs = TasteDna(
            1,
            listOf(DnaArtist("arijit singh", 3.8), DnaArtist("Dua Lipa", 1.1)),
            listOf(DnaArtist("pop", 2.0)), 0.4, 0.6, 200L,
        )
        val blend = computeBlend(mine, theirs)
        assertEquals(blend, computeBlend(mine, theirs), "pure — same DNAs, same blend")
        assertEquals(1, blend.shared.size, "one normalized-name intersection")
        assertEquals("Arijit Singh", blend.shared[0].n)
        assertEquals(4.0, blend.shared[0].w, 1e-9, "rounded mean of 4.2 and 3.8")
        assertEquals(setOf("Pritam", "Dua Lipa"), blend.bridge.map { it.n }.toSet())
        assertEquals(0.51, blend.energy, 1e-9)
    }

    // ── F21 · Taste radar (src/ai/core/radar.ts) ───────────────────────────

    @Test
    @DisplayName("F21 · radar axes honour the 30-second gate and saturation clamps")
    fun radarAxesMath() {
        val now = fixedNow()
        val counted = listOf(
            listen("t1", "A", "X", atHour(now, 12, 1), 60_000.0, 0.8, 0.7, 2020),
            listen("t2", "B", "X", atHour(now, 12, 1), 60_000.0, 0.6, 0.5, 2010),
            listen("t3", "C", "Y", atHour(now, 12, 1), 29_000.0, 0.9, 0.9, 2000),
        )
        val axes = computeRadarAxes(profile(), counted, now)
        assertEquals(0.7, axes.energy, 1e-9, "sub-30s row excluded")
        assertEquals(0.6, axes.valence, 1e-9)
        assertEquals(1.0 / 25.0, axes.diversity, 1e-9, "only the two 30s+ rows count, both artist X")
        assertEquals(1.0, axes.discovery, 1e-9)
        assertEquals(1.0, axes.loyalty, 1e-9, "top artist share 1.0 / 0.5 saturation, clamped")
        assertEquals(2.0 / 6.0, axes.eraSpread, 1e-9)

        val empty = computeRadarAxes(profile(), listOf(listen("z", "Z", "X", now, 29_000.0)), now)
        assertEquals(RadarAxes(0.0, 0.0, 0.0, 0.0, 0.0, 0.0), empty)

        val text = radarShareText(axes)
        assertTrue(text.startsWith("MY TASTE RADAR — TSF MUSIC"))
        assertEquals(text, radarShareText(axes), "share text is deterministic")
        assertEquals("energy|valence|diversity|discovery|loyalty|eraSpread", RADAR_AXIS_ORDER.joinToString("|"))
        assertEquals(computeRadarAxesKey(axes), computeRadarAxesKey(axes))
    }

    @Test
    @DisplayName("radar geometry builds six spokes and frame/data edges deterministically")
    fun radarGeometryShape() {
        val g = radarGeometry(List(6) { 0.5 }, 200.0)
        assertEquals(6, g.frame.size)
        assertEquals(6, g.data.size)
        assertEquals(6, g.frameEdges.size)
        assertEquals(6, g.dataEdges.size)
        assertEquals(6, g.spokes.size)
        assertEquals(6, g.spokeLengths.size)
        assertEquals(100.0, g.center.x, 1e-9)
        assertEquals(100.0, g.center.y, 1e-9)
        assertEquals(g, radarGeometry(List(6) { 0.5 }, 200.0))
        val clamped = radarGeometry(listOf(-1.0, 2.0, Double.NaN, 0.5, 0.5, 0.5), 200.0)
        assertEquals(6, clamped.data.size, "out-of-range values still produce a full frame")
    }
}
